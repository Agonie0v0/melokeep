package files

import (
	"context"
	"database/sql"
	"errors"
	"net/http"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"testing"
	"time"

	"github.com/agonie0v0/melokeep/internal/model"
	"github.com/agonie0v0/melokeep/internal/store"
)

func openTestStore(t *testing.T) *store.Store {
	t.Helper()
	dbPath := filepath.Join(t.TempDir(), "go", "melokeep.db")
	st, err := store.Open(context.Background(), store.Options{Path: dbPath})
	if err != nil {
		t.Fatalf("open store: %v", err)
	}
	t.Cleanup(func() { _ = st.Close() })
	return st
}

func registerTestRoot(t *testing.T, st *store.Store, dir string) Root {
	t.Helper()
	root, rec, err := RegisterRoot(dir, "")
	if err != nil {
		t.Fatalf("register root: %v", err)
	}
	if err := st.UpsertRoot(context.Background(), rec); err != nil {
		t.Fatalf("upsert root: %v", err)
	}
	return root
}

func TestPathValidationPrefixAndInternalProtection(t *testing.T) {
	base := t.TempDir()
	musicDir := filepath.Join(base, "music")
	siblingDir := filepath.Join(base, "music_evil")
	if err := os.MkdirAll(musicDir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.MkdirAll(siblingDir, 0o755); err != nil {
		t.Fatal(err)
	}
	evilFile := filepath.Join(siblingDir, "hack.flac")
	if err := os.WriteFile(evilFile, []byte("evil"), 0o644); err != nil {
		t.Fatal(err)
	}

	canon, err := CanonicalizeRoot(musicDir)
	if err != nil {
		t.Fatal(err)
	}
	root := Root{ID: "r1", CanonicalPath: canon, CaseMode: "sensitive"}

	// Sibling directory sharing string prefix must be rejected.
	if _, err := ValidatePath([]Root{root}, evilFile, ValidateOptions{MustExist: true}); err == nil {
		t.Fatalf("expected sibling prefix directory escape to be rejected")
	}

	// Internal directories must be rejected when AllowInternal=false.
	internal := filepath.Join(canon, ".melokeep-history", "op1", "song.flac")
	if err := os.MkdirAll(filepath.Dir(internal), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(internal, []byte("bak"), 0o644); err != nil {
		t.Fatal(err)
	}
	if _, err := ValidatePath([]Root{root}, internal, ValidateOptions{MustExist: true}); err == nil {
		t.Fatalf("expected internal history path to be rejected")
	}

	// Valid audio path inside root succeeds.
	good := filepath.Join(canon, "Artist", "song.flac")
	if err := os.MkdirAll(filepath.Dir(good), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(good, []byte("flacdata"), 0o644); err != nil {
		t.Fatal(err)
	}
	vp, err := ValidatePath([]Root{root}, good, ValidateOptions{MustExist: true, AudioOnly: true})
	if err != nil {
		t.Fatalf("valid path failed: %v", err)
	}
	if vp.RelPath != "Artist/song.flac" || vp.Folder != "Artist" {
		t.Fatalf("unexpected ValidatedPath: %+v", vp)
	}
}

func TestLinkNoReplaceDoesNotOverwriteExisting(t *testing.T) {
	dir := t.TempDir()
	stage := filepath.Join(dir, "stage.flac")
	target := filepath.Join(dir, "target.flac")
	if err := os.WriteFile(stage, []byte("new"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(target, []byte("existing"), 0o644); err != nil {
		t.Fatal(err)
	}
	err := LinkNoReplace(stage, target)
	de, ok := model.AsDomainError(err)
	if !ok || de.Code != model.ErrConflict {
		t.Fatalf("expected ErrConflict on existing target, got %v", err)
	}
	got, _ := os.ReadFile(target)
	if string(got) != "existing" {
		t.Fatalf("existing target was overwritten")
	}
}

func TestAssetLockManagerReadWriteSemantics(t *testing.T) {
	locks := NewAssetLockManager(120 * time.Millisecond)

	rel1, err := locks.AcquireRead("a1")
	if err != nil {
		t.Fatal(err)
	}
	rel2, err := locks.AcquireRead("a1")
	if err != nil {
		t.Fatal(err)
	}

	// While readers hold the asset, AcquireWrite times out with retryable ErrConflict without killing readers.
	wErr := func() error {
		_, err := locks.AcquireWrite(context.Background(), "a1")
		return err
	}()
	de, ok := model.AsDomainError(wErr)
	if !ok || de.Code != model.ErrConflict || !de.Retryable {
		t.Fatalf("expected retryable conflict when playback active, got %v", wErr)
	}

	rel1()
	rel2()

	wRel, err := locks.AcquireWrite(context.Background(), "a1")
	if err != nil {
		t.Fatalf("expected write lock after readers released: %v", err)
	}
	if !locks.IsWriteActive("a1") {
		t.Fatalf("expected IsWriteActive true")
	}
	if _, rErr := locks.AcquireRead("a1"); rErr == nil {
		t.Fatalf("expected AcquireRead to fail while writer active")
	}
	wRel()
	if locks.IsWriteActive("a1") {
		t.Fatalf("expected IsWriteActive false after release")
	}
}

func TestCoordinatorMoveEditRestoreAndCrashRecoveryMatrix(t *testing.T) {
	ctx := context.Background()
	st := openTestStore(t)
	rootDir := filepath.Join(t.TempDir(), "library")
	if err := os.MkdirAll(rootDir, 0o755); err != nil {
		t.Fatal(err)
	}
	root := registerTestRoot(t, st, rootDir)
	coord := NewCoordinator(st, NewAssetLockManager(200*time.Millisecond), []Root{root})

	srcPath := filepath.Join(root.CanonicalPath, "Inbox", "track.flac")
	lrcPath := filepath.Join(root.CanonicalPath, "Inbox", "track.lrc")
	if err := os.MkdirAll(filepath.Dir(srcPath), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(srcPath, []byte("ORIGINAL_AUDIO_BYTES"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(lrcPath, []byte("[00:01.00]orig"), 0o644); err != nil {
		t.Fatal(err)
	}

	asset, err := st.UpsertAsset(ctx, store.AssetRecord{
		RootID:   root.ID,
		RelPath:  "Inbox/track.flac",
		PathKey:  ComputePathKey(root.CaseMode, "Inbox/track.flac"),
		Folder:   "Inbox",
		Name:     "track.flac",
		Status:   "active",
		Editable: true,
		Size:     20,
		Title:    "OldTitle",
	}, 0, true)
	if err != nil {
		t.Fatal(err)
	}

	// 1. Fault-injection at each phase before DB commit: planned, prepared, file_published.
	for _, phase := range []string{"planned", "prepared", "file_published"} {
		sentinel := errors.New("simulated crash at " + phase)
		dstFail := filepath.Join(root.CanonicalPath, "Artist", "track-"+phase+".flac")
		_, err := coord.Execute(ctx, OperationRequest{
			Kind:             "move",
			AssetID:          asset.ID,
			ExpectedRevision: asset.Revision,
			SourcePath:       srcPath,
			TargetPath:       dstFail,
			Mutator: func(_ context.Context, stage string) ([]SidecarOutput, error) {
				if err := os.WriteFile(stage, []byte("MUTATED_AUDIO_BYTES"), 0o644); err != nil {
					return nil, err
				}
				return nil, nil
			},
			HookAfterPhase: func(p string) error {
				if p == phase {
					return sentinel
				}
				return nil
			},
		})
		if !errors.Is(err, sentinel) {
			t.Fatalf("phase %s: expected sentinel crash, got %v", phase, err)
		}

		rep, rErr := coord.RecoverOnStartup(ctx)
		if rErr != nil {
			t.Fatalf("phase %s recover: %v", phase, rErr)
		}
		if rep.NeedsAttentionOps != 0 || rep.PausedOps == 0 {
			t.Fatalf("phase %s unexpected recovery report: %+v", phase, rep)
		}
		raw, _ := os.ReadFile(srcPath)
		if string(raw) != "ORIGINAL_AUDIO_BYTES" {
			t.Fatalf("phase %s corrupted source bytes: %q", phase, string(raw))
		}
		if _, stErr := os.Lstat(dstFail); !errors.Is(stErr, os.ErrNotExist) {
			t.Fatalf("phase %s leaked target file %s", phase, dstFail)
		}
	}

	// 2. Normal move + tag mutation + sidecar + restore.
	dstOK := filepath.Join(root.CanonicalPath, "Indie", "track-new.flac")
	res, err := coord.Execute(ctx, OperationRequest{
		Kind:             "move",
		AssetID:          asset.ID,
		ExpectedRevision: asset.Revision,
		SourcePath:       srcPath,
		TargetPath:       dstOK,
		NewTitle:         "NewTitle",
		BackupDays:       7,
		Mutator: func(_ context.Context, stage string) ([]SidecarOutput, error) {
			if err := os.WriteFile(stage, []byte("UPDATED_AUDIO_BYTES"), 0o644); err != nil {
				return nil, err
			}
			return nil, nil
		},
	})
	if err != nil {
		t.Fatalf("normal move failed: %v", err)
	}
	if _, err := os.Lstat(srcPath); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("expected old source removed after move")
	}
	if got, _ := os.ReadFile(dstOK); string(got) != "UPDATED_AUDIO_BYTES" {
		t.Fatalf("unexpected moved audio: %q", string(got))
	}
	if gotLrc, _ := os.ReadFile(filepath.Join(root.CanonicalPath, "Indie", "track-new.lrc")); string(gotLrc) != "[00:01.00]orig" {
		t.Fatalf("expected sidecar moved cleanly, got %q", string(gotLrc))
	}

	// Restore reverts back to Inbox/track.flac with ORIGINAL_AUDIO_BYTES.
	restRes, err := coord.Restore(ctx, res.OperationID)
	if err != nil {
		t.Fatalf("restore failed: %v", err)
	}
	if restRes.State != "cleaned" {
		t.Fatalf("expected restore state cleaned, got %s", restRes.State)
	}
	if got, _ := os.ReadFile(srcPath); string(got) != "ORIGINAL_AUDIO_BYTES" {
		t.Fatalf("restore did not recover original bytes: %q", string(got))
	}
	if _, err := os.Lstat(dstOK); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("restore did not clean moved target")
	}
}

func TestRecoveryProtectsExternallyModifiedTarget(t *testing.T) {
	ctx := context.Background()
	st := openTestStore(t)
	rootDir := filepath.Join(t.TempDir(), "library")
	_ = os.MkdirAll(rootDir, 0o755)
	root := registerTestRoot(t, st, rootDir)
	coord := NewCoordinator(st, nil, []Root{root})

	srcPath := filepath.Join(root.CanonicalPath, "a.flac")
	dstPath := filepath.Join(root.CanonicalPath, "b.flac")
	_ = os.WriteFile(srcPath, []byte("ORIG"), 0o644)

	sentinel := errors.New("crash after file_published")
	_, _ = coord.Execute(ctx, OperationRequest{
		Kind:       "move",
		SourcePath: srcPath,
		TargetPath: dstPath,
		Mutator: func(_ context.Context, stage string) ([]SidecarOutput, error) {
			return nil, os.WriteFile(stage, []byte("NEW"), 0o644)
		},
		HookAfterPhase: func(p string) error {
			if p == "file_published" {
				return sentinel
			}
			return nil
		},
	})

	// External process edits dstPath after crash!
	_ = os.WriteFile(dstPath, []byte("EXTERNAL_EDIT"), 0o644)

	rep, err := coord.RecoverOnStartup(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if rep.NeedsAttentionOps != 1 {
		t.Fatalf("expected 1 needs_attention op on external tamper, got %+v", rep)
	}
	if got, _ := os.ReadFile(dstPath); string(got) != "EXTERNAL_EDIT" {
		t.Fatalf("recovery overwrote externally modified file!")
	}
}

func TestRecoveryCommittedRollsForwardCleanup(t *testing.T) {
	ctx := context.Background()
	st := openTestStore(t)
	rootDir := filepath.Join(t.TempDir(), "library")
	_ = os.MkdirAll(rootDir, 0o755)
	root := registerTestRoot(t, st, rootDir)
	coord := NewCoordinator(st, nil, []Root{root})

	srcPath := filepath.Join(root.CanonicalPath, "old.flac")
	dstPath := filepath.Join(root.CanonicalPath, "new.flac")
	_ = os.WriteFile(srcPath, []byte("DATA"), 0o644)

	asset, err := st.UpsertAsset(ctx, store.AssetRecord{
		RootID: root.ID, RelPath: "old.flac", PathKey: ComputePathKey(root.CaseMode, "old.flac"),
		Folder: "", Name: "old.flac", Status: "active", Editable: true, Size: 4,
	}, 0, true)
	if err != nil {
		t.Fatal(err)
	}

	sentinel := errors.New("crash right after DB commit")
	_, _ = coord.Execute(ctx, OperationRequest{
		Kind:             "move",
		AssetID:          asset.ID,
		ExpectedRevision: asset.Revision,
		SourcePath:       srcPath,
		TargetPath:       dstPath,
		HookAfterPhase: func(p string) error {
			if p == "committed" {
				return sentinel
			}
			return nil
		},
	})

	rep, err := coord.RecoverOnStartup(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if rep.CleanedCommittedOps != 1 {
		t.Fatalf("expected committed op to roll forward cleanup, got %+v", rep)
	}
	if _, err := os.Lstat(srcPath); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("expected old source cleaned up after committed recovery")
	}
	gotAsset, ok, _ := st.GetAsset(ctx, asset.ID)
	if !ok || gotAsset.RelPath != "new.flac" {
		t.Fatalf("committed DB mapping must not revert, got %+v", gotAsset)
	}
}

func TestWindowsOpenHandlePauseProtection(t *testing.T) {
	if runtime.GOOS != "windows" {
		t.Skip("Windows sharing violation test only runs on Windows")
	}
	ctx := context.Background()
	st := openTestStore(t)
	rootDir := filepath.Join(t.TempDir(), "library")
	_ = os.MkdirAll(rootDir, 0o755)
	root := registerTestRoot(t, st, rootDir)
	coord := NewCoordinator(st, nil, []Root{root})
	coord.maxRetries = 2

	target := filepath.Join(root.CanonicalPath, "playing.flac")
	_ = os.WriteFile(target, []byte("PLAYING_ORIGINAL"), 0o644)

	// Open without FILE_SHARE_DELETE to simulate external media player lock on Windows.
	h, err := os.Open(target)
	if err != nil {
		t.Fatal(err)
	}
	defer h.Close()

	_, execErr := coord.Execute(ctx, OperationRequest{
		Kind:       "edit",
		SourcePath: target,
		TargetPath: target,
		Mutator: func(_ context.Context, stage string) ([]SidecarOutput, error) {
			return nil, os.WriteFile(stage, []byte("NEW_TAGS"), 0o644)
		},
	})
	de, ok := model.AsDomainError(execErr)
	if !ok || de.Code != model.ErrConflict || !de.Retryable {
		t.Fatalf("expected retryable ErrConflict when Windows file handle busy, got %v", execErr)
	}
	if got, _ := os.ReadFile(target); string(got) != "PLAYING_ORIGINAL" {
		t.Fatalf("original file was altered despite busy lock")
	}
}

func TestDownloadPublishAndBackupExpiry(t *testing.T) {
	ctx := context.Background()
	st := openTestStore(t)
	rootDir := filepath.Join(t.TempDir(), "library")
	_ = os.MkdirAll(rootDir, 0o755)
	root := registerTestRoot(t, st, rootDir)
	coord := NewCoordinator(st, nil, []Root{root})

	trID, _ := st.UpsertProviderTrack(ctx, store.ProviderTrackRecord{
		Source: "AudiusMusicClient", Locator: "audius-1", Title: "晨风序曲", Artist: "独立乐手",
	}, nil)
	_ = st.PutPublicRef(ctx, model.PublicRef{PublicID: "cand-1", Kind: "track", TargetID: trID}, "")
	dlRes, err := st.CreateDownload(ctx, store.CreateDownloadParams{
		ActorKey: "web_admin:1", PublicID: "cand-1", TrackID: trID,
		QualityID: "flac", QualityLabel: "FLAC", DedupeKey: "AudiusMusicClient:audius-1:flac",
	})
	if err != nil {
		t.Fatal(err)
	}
	dlPub, err := st.CompareAndSetDownload(ctx, store.CASDownloadParams{
		ID:               dlRes.Download.ID,
		ExpectedRevision: dlRes.Download.Revision,
		AllowedStates:    []model.DownloadStatus{model.DownloadQueued},
		NewState:         model.DownloadPublishing,
	})
	if err != nil {
		t.Fatal(err)
	}

	tmpPart := filepath.Join(t.TempDir(), "dl.part")
	_ = os.WriteFile(tmpPart, []byte("FLAC_BYTES"), 0o644)
	dstPath := filepath.Join(root.CanonicalPath, "AudiusMusicClient", "晨风序曲 - 独立乐手.flac")
	lrcDst := filepath.Join(root.CanonicalPath, "AudiusMusicClient", "晨风序曲 - 独立乐手.lrc")

	res, err := coord.Execute(ctx, OperationRequest{
		Kind:       "download_publish",
		SourcePath: tmpPart,
		TargetPath: dstPath,
		NewTitle:   "晨风序曲",
		NewArtist:  "独立乐手",
		Editable:   true,
		DownloadPublish: &DownloadPublishSpec{
			DownloadID:       dlPub.ID,
			ExpectedRevision: dlPub.Revision,
			TrackID:          trID,
			PublicID:         "cand-1",
			Source:           "AudiusMusicClient",
			SourceID:         "audius-1",
			ActorKey:         "web_admin:1",
			SidecarOutputs: []SidecarOutput{
				{Role: "sidecar_lrc", TargetPath: lrcDst, Data: []byte("[00:00]晨风序曲")},
			},
			AutoOrganize: &store.AutoOrganizeJobSpec{
				Action:   "both",
				OwnerKey: "web_admin:1",
				Items:    []store.LibraryItemInput{{Name: "晨风序曲 - 独立乐手.flac", OriginalPath: dstPath, TargetPath: dstPath}},
			},
		},
	})
	if err != nil {
		t.Fatalf("download_publish failed: %v", err)
	}
	if res.State != "cleaned" || res.Asset == nil {
		t.Fatalf("unexpected download_publish result: %+v", res)
	}
	dlAfter, ok, _ := st.GetDownload(ctx, dlRes.Download.ID)
	if !ok || dlAfter.Status != model.DownloadComplete {
		t.Fatalf("expected download complete, got %+v", dlAfter)
	}
	if _, err := os.Stat(lrcDst); err != nil {
		t.Fatalf("expected sidecar lrc published: %v", err)
	}

	// Create expired backup op and verify ExpireBackups cleans it up.
	expiredOp, err := st.CreateFileOperation(ctx, store.CreateFileOperationParams{
		Operation: model.FileOperation{Kind: "edit", State: "cleaned"},
		ExpiresAt: func() *int64 { v := time.Now().UTC().Add(-time.Hour).UnixMilli(); return &v }(),
	})
	if err != nil {
		t.Fatal(err)
	}
	expDir := filepath.Join(root.CanonicalPath, ".melokeep-history", expiredOp.ID)
	_ = os.MkdirAll(expDir, 0o755)
	_ = os.WriteFile(filepath.Join(expDir, "old.flac"), []byte("bak"), 0o644)
	n, err := coord.ExpireBackups(ctx, time.Now())
	if err != nil || n != 1 {
		t.Fatalf("expected 1 expired backup cleaned, got %d (%v)", n, err)
	}
	if _, err := os.Lstat(expDir); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("expected expired backup dir removed")
	}
}

func TestCoordinatorHistoryDirDisableBackupAndPurge(t *testing.T) {
	ctx := context.Background()
	tmp := t.TempDir()
	rootDir := filepath.Join(tmp, "music")
	historyDir := filepath.Join(tmp, "data", "go", "history")
	if err := os.MkdirAll(rootDir, 0o755); err != nil {
		t.Fatal(err)
	}
	st, err := store.Open(ctx, store.Options{Path: filepath.Join(tmp, "melokeep.db")})
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()

	root, rec, err := RegisterRoot(rootDir, "r-hist")
	if err != nil {
		t.Fatal(err)
	}
	_ = st.UpsertRoot(ctx, rec)
	coord := NewCoordinator(st, NewAssetLockManager(2*time.Second), []Root{root})
	coord.SetHistoryDir(historyDir)

	// 1. With backups enabled + SetHistoryDir, backups stay outside musicRoot and Restore still works.
	srcPath := filepath.Join(rootDir, "raw.flac")
	_ = os.WriteFile(srcPath, []byte("original-flac-bytes"), 0o644)
	dstPath := filepath.Join(rootDir, "library", "organized.flac")
	_ = os.MkdirAll(filepath.Dir(dstPath), 0o755)
	res, err := coord.Execute(ctx, OperationRequest{
		Kind:       "move",
		SourcePath: srcPath,
		TargetPath: dstPath,
		BackupDays: 7,
		Mutator: func(_ context.Context, stagePath string) ([]SidecarOutput, error) {
			return nil, os.WriteFile(stagePath, []byte("tagged-flac-bytes"), 0o644)
		},
	})
	if err != nil {
		t.Fatalf("Execute with historyDir: %v", err)
	}
	if _, err := os.Lstat(filepath.Join(rootDir, ".melokeep-history")); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("expected no .melokeep-history inside musicRoot when historyDir is configured")
	}
	if _, err := os.Stat(filepath.Join(historyDir, res.OperationID, "raw.flac")); err != nil {
		t.Fatalf("expected backup inside data historyDir: %v", err)
	}
	if _, err := coord.Restore(ctx, res.OperationID); err != nil {
		t.Fatalf("Restore from historyDir failed: %v", err)
	}
	if got, _ := os.ReadFile(srcPath); string(got) != "original-flac-bytes" {
		t.Fatalf("unexpected restored bytes: %q", string(got))
	}

	// 2. DisableBackup leaves zero history artifacts for both move and in-place edit.
	entriesBefore, _ := os.ReadDir(historyDir)
	dstNoBak := filepath.Join(rootDir, "library", "no-backup.flac")
	if _, err := coord.Execute(ctx, OperationRequest{
		Kind:          "move",
		SourcePath:    srcPath,
		TargetPath:    dstNoBak,
		DisableBackup: true,
	}); err != nil {
		t.Fatalf("Execute move DisableBackup: %v", err)
	}
	if _, err := coord.Execute(ctx, OperationRequest{
		Kind:          "edit",
		SourcePath:    dstNoBak,
		TargetPath:    dstNoBak,
		DisableBackup: true,
		Mutator: func(_ context.Context, stagePath string) ([]SidecarOutput, error) {
			return nil, os.WriteFile(stagePath, []byte("edited-in-place"), 0o644)
		},
	}); err != nil {
		t.Fatalf("Execute edit DisableBackup: %v", err)
	}
	entriesAfter, _ := os.ReadDir(historyDir)
	if len(entriesAfter) != len(entriesBefore) {
		t.Fatalf("expected no extra backup retained when DisableBackup=true, before=%d after=%d", len(entriesBefore), len(entriesAfter))
	}

	// 3. PurgeAllBackups clears historyDir and empty legacy .processing/.partial/.melokeep-history dirs.
	_ = os.MkdirAll(filepath.Join(rootDir, ".processing", "empty-sub"), 0o755)
	_ = os.MkdirAll(filepath.Join(rootDir, ".partial"), 0o755)
	removed, freed, err := coord.PurgeAllBackups(ctx)
	if err != nil || removed < 1 || freed == 0 {
		t.Fatalf("PurgeAllBackups unexpected result: removed=%d freed=%d err=%v", removed, freed, err)
	}
	if rem, _ := os.ReadDir(historyDir); len(rem) != 0 {
		t.Fatalf("expected empty historyDir after purge, got %d entries", len(rem))
	}
	for _, legacyDir := range []string{".processing", ".partial", ".melokeep-history"} {
		if _, err := os.Lstat(filepath.Join(rootDir, legacyDir)); !errors.Is(err, os.ErrNotExist) {
			t.Fatalf("expected empty legacy dir %s removed", legacyDir)
		}
	}
}

func TestResolveManagedDir(t *testing.T) {
	base := t.TempDir()
	rootDir := filepath.Join(base, "music")
	nestedRootDir := filepath.Join(rootDir, "vip")
	outsideDir := filepath.Join(base, "music_outside")
	if err := os.MkdirAll(nestedRootDir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.MkdirAll(outsideDir, 0o755); err != nil {
		t.Fatal(err)
	}
	canonRoot, err := CanonicalizeRoot(rootDir)
	if err != nil {
		t.Fatal(err)
	}
	canonNested, err := CanonicalizeRoot(nestedRootDir)
	if err != nil {
		t.Fatal(err)
	}
	roots := []Root{
		{ID: "r-main", CanonicalPath: canonRoot, CaseMode: "sensitive"},
		{ID: "r-vip", CanonicalPath: canonNested, CaseMode: "sensitive"},
	}

	// 1. Empty roots -> ErrUnavailable.
	if _, _, err := ResolveManagedDir(nil, "incoming", ""); err == nil {
		t.Fatal("expected error for empty roots")
	} else if de, ok := model.AsDomainError(err); !ok || de.Code != model.ErrUnavailable {
		t.Fatalf("expected ErrUnavailable, got %v", err)
	}

	// 2. Empty / blank raw -> ErrInvalidInput.
	if _, _, err := ResolveManagedDir(roots, "   ", canonRoot); err == nil {
		t.Fatal("expected error for blank path")
	} else if de, ok := model.AsDomainError(err); !ok || de.Code != model.ErrInvalidInput {
		t.Fatalf("expected ErrInvalidInput, got %v", err)
	}

	// 3. Root directory itself (absolute and ".").
	for _, raw := range []string{canonRoot, "."} {
		matched, resolved, err := ResolveManagedDir(roots, raw, canonRoot)
		if err != nil {
			t.Fatalf("ResolveManagedDir(%q) failed: %v", raw, err)
		}
		if matched.ID != "r-main" || resolved != canonRoot {
			t.Fatalf("ResolveManagedDir(%q) = (%s, %q), want (r-main, %q)", raw, matched.ID, resolved, canonRoot)
		}
	}

	// 4. Relative subdirectory & nested relative path (empty defaultRoot falls back to roots[0]).
	for _, tc := range []struct {
		raw      string
		wantRoot string
		wantDir  string
	}{
		{"待刮削", "r-main", filepath.Join(canonRoot, "待刮削")},
		{"incoming/new", "r-main", filepath.Join(canonRoot, "incoming", "new")},
		{filepath.Join(canonRoot, "待刮削", "batch"), "r-main", filepath.Join(canonRoot, "待刮削", "batch")},
		{filepath.Join(canonNested, "lossless"), "r-vip", filepath.Join(canonNested, "lossless")},
		{"vip/lossless", "r-vip", filepath.Join(canonNested, "lossless")},
	} {
		matched, resolved, err := ResolveManagedDir(roots, tc.raw, "")
		if err != nil {
			t.Fatalf("ResolveManagedDir(%q) unexpected error: %v", tc.raw, err)
		}
		if matched.ID != tc.wantRoot || resolved != tc.wantDir {
			t.Fatalf("ResolveManagedDir(%q) = (%s, %q), want (%s, %q)", tc.raw, matched.ID, resolved, tc.wantRoot, tc.wantDir)
		}
	}

	// 5. Existing valid directory succeeds.
	existingSub := filepath.Join(canonRoot, "existing_sub")
	if err := os.MkdirAll(existingSub, 0o755); err != nil {
		t.Fatal(err)
	}
	if _, resolved, err := ResolveManagedDir(roots, "existing_sub", canonRoot); err != nil || resolved != existingSub {
		t.Fatalf("expected existing subdir %q, got %q err=%v", existingSub, resolved, err)
	}

	// 6. Traversal and outside-root paths must fail with ErrInvalidInput.
	for _, bad := range []string{
		"../music_outside",
		"sub/../../music_outside",
		filepath.Join(canonRoot, "..", "music_outside"),
		outsideDir,
	} {
		if _, _, err := ResolveManagedDir(roots, bad, canonRoot); err == nil {
			t.Fatalf("expected traversal/outside path %q to be rejected", bad)
		} else if de, ok := model.AsDomainError(err); !ok || de.Code != model.ErrInvalidInput {
			t.Fatalf("expected ErrInvalidInput for %q, got %v", bad, err)
		}
	}

	// 7. Internal .melokeep-* directories must fail with ErrForbidden.
	for _, internal := range []string{
		".melokeep-history",
		".melokeep-stage",
		"sub/.melokeep-tmp",
	} {
		if _, _, err := ResolveManagedDir(roots, internal, canonRoot); err == nil {
			t.Fatalf("expected internal path %q to be rejected", internal)
		} else if de, ok := model.AsDomainError(err); !ok || de.Code != model.ErrForbidden {
			t.Fatalf("expected ErrForbidden for %q, got %v", internal, err)
		}
	}

	// 8. Existing regular file at target path must fail with ErrInvalidInput.
	regularFile := filepath.Join(canonRoot, "not_a_dir.txt")
	if err := os.WriteFile(regularFile, []byte("file"), 0o644); err != nil {
		t.Fatal(err)
	}
	if _, _, err := ResolveManagedDir(roots, "not_a_dir.txt", canonRoot); err == nil {
		t.Fatal("expected regular file target to be rejected")
	} else if de, ok := model.AsDomainError(err); !ok || de.Code != model.ErrInvalidInput {
		t.Fatalf("expected ErrInvalidInput for regular file, got %v", err)
	}
}

func TestCheckDirWritableAndNearestAncestor(t *testing.T) {
	base := t.TempDir()
	rootDir := filepath.Join(base, "music")
	outsideDir := filepath.Join(base, "outside")
	if err := os.MkdirAll(rootDir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.MkdirAll(outsideDir, 0o755); err != nil {
		t.Fatal(err)
	}
	canon, err := CanonicalizeRoot(rootDir)
	if err != nil {
		t.Fatal(err)
	}
	root := Root{ID: "r-perm", CanonicalPath: canon, CaseMode: "sensitive"}

	// 1. Blank and "." rejected with ErrInvalidInput 400.
	for _, bad := range []string{"", "   ", "."} {
		err := CheckDirWritable(bad)
		if de, ok := model.AsDomainError(err); !ok || de.Code != model.ErrInvalidInput || de.HTTPStatus() != http.StatusBadRequest {
			t.Fatalf("CheckDirWritable(%q): expected 400 ErrInvalidInput, got %v", bad, err)
		}
	}

	// 2. Writable empty dir passes and cleans up write probe file.
	writableDir := filepath.Join(canon, "writable")
	if err := os.MkdirAll(writableDir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := CheckDirWritable(writableDir); err != nil {
		t.Fatalf("CheckDirWritable(writableDir) failed: %v", err)
	}
	entries, err := os.ReadDir(writableDir)
	if err != nil {
		t.Fatal(err)
	}
	if len(entries) != 0 {
		t.Fatalf("expected probe file cleaned up, remaining entries=%d", len(entries))
	}

	// 3. Non-existent dir returns ErrNotFound 404.
	missingDir := filepath.Join(canon, "missing-dir")
	if err := CheckDirWritable(missingDir); err == nil {
		t.Fatal("expected missing dir error")
	} else if de, ok := model.AsDomainError(err); !ok || de.Code != model.ErrNotFound || de.HTTPStatus() != http.StatusNotFound {
		t.Fatalf("expected 404 ErrNotFound for missing dir, got %v", err)
	}

	// 4. Regular file returns ErrInvalidInput 400.
	regFile := filepath.Join(canon, "not_a_dir.txt")
	if err := os.WriteFile(regFile, []byte("data"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := CheckDirWritable(regFile); err == nil {
		t.Fatal("expected regular file error")
	} else if de, ok := model.AsDomainError(err); !ok || de.Code != model.ErrInvalidInput || de.HTTPStatus() != http.StatusBadRequest {
		t.Fatalf("expected 400 ErrInvalidInput for regular file, got %v", err)
	}

	// 5. CheckNearestWritableAncestor succeeds for root and nested non-existent subdirs without creating them.
	if err := CheckNearestWritableAncestor(canon, canon); err != nil {
		t.Fatalf("CheckNearestWritableAncestor(canon, canon) failed: %v", err)
	}
	nested := filepath.Join(canon, "待刮削", "level2", "level3")
	if err := CheckNearestWritableAncestor(canon, nested); err != nil {
		t.Fatalf("CheckNearestWritableAncestor nested failed: %v", err)
	}
	if _, err := os.Lstat(filepath.Join(canon, "待刮削")); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("expected CheckNearestWritableAncestor not to create nested dirs, lstat err=%v", err)
	}

	// 6. Outside root returns ErrForbidden 403.
	if err := CheckNearestWritableAncestor(canon, outsideDir); err == nil {
		t.Fatal("expected outside root to fail")
	} else if de, ok := model.AsDomainError(err); !ok || de.Code != model.ErrForbidden || de.HTTPStatus() != http.StatusForbidden {
		t.Fatalf("expected 403 ErrForbidden for outside root, got %v", err)
	}

	// 7. Unix permission checks (0o000 / 0o500).
	if runtime.GOOS != "windows" && os.Geteuid() != 0 {
		assertPermErr := func(label string, err error, wantPath string) {
			t.Helper()
			if err == nil {
				t.Fatalf("%s: expected permission error, got nil", label)
			}
			if !errors.Is(err, os.ErrPermission) {
				t.Fatalf("%s: expected os.ErrPermission in chain, got %v", label, err)
			}
			de, ok := model.AsDomainError(err)
			if !ok || de.Code != model.ErrForbidden || de.HTTPStatus() != http.StatusForbidden {
				t.Fatalf("%s: expected 403 ErrForbidden, got %v", label, err)
			}
			if !strings.Contains(de.Detail, wantPath) || !strings.Contains(de.Detail, "UID:GID=") || !strings.Contains(de.Detail, "PUID/PGID") {
				t.Fatalf("%s: expected path (%s), UID:GID, and PUID/PGID hint in detail %q", label, wantPath, de.Detail)
			}
		}

		lockedDir := filepath.Join(canon, "locked-dir")
		if err := os.MkdirAll(lockedDir, 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.Chmod(lockedDir, 0o000); err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { _ = os.Chmod(lockedDir, 0o755) })

		roDir := filepath.Join(canon, "ro-dir")
		if err := os.MkdirAll(roDir, 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.Chmod(roDir, 0o500); err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { _ = os.Chmod(roDir, 0o755) })

		// ResolveManagedDir remains a pure path/symlink validator on 0o500 dir itself.
		if _, resolvedRO, err := ResolveManagedDir([]Root{root}, roDir, canon); err != nil || resolvedRO != roDir {
			t.Fatalf("expected ResolveManagedDir(roDir) to succeed without write probe, got dir=%q err=%v", resolvedRO, err)
		}

		// 0o000 checks.
		assertPermErr("CheckDirWritable(0o000)", CheckDirWritable(lockedDir), lockedDir)
		assertPermErr("CheckNearestWritableAncestor(0o000/sub)", CheckNearestWritableAncestor(canon, filepath.Join(lockedDir, "sub")), lockedDir)
		_, vpErr := ValidatePath([]Root{root}, filepath.Join(lockedDir, "track.flac"), ValidateOptions{MustExist: false})
		assertPermErr("ValidatePath(0o000)", vpErr, lockedDir)
		_, _, rmErr := ResolveManagedDir([]Root{root}, filepath.Join(lockedDir, "sub"), canon)
		assertPermErr("ResolveManagedDir(0o000/sub)", rmErr, lockedDir)

		// 0o500 checks.
		assertPermErr("CheckDirWritable(0o500)", CheckDirWritable(roDir), roDir)
		assertPermErr("CheckNearestWritableAncestor(0o500/nested)", CheckNearestWritableAncestor(canon, filepath.Join(roDir, "nested", "sub")), roDir)

		// CopyFileDurable and WriteFileDurable permission errors.
		srcFile := filepath.Join(writableDir, "src.flac")
		if err := os.WriteFile(srcFile, []byte("AUDIO-PAYLOAD"), 0o644); err != nil {
			t.Fatal(err)
		}
		_, _, copyErrDirect := CopyFileDurable(srcFile, filepath.Join(roDir, "out.flac"))
		assertPermErr("CopyFileDurable(openfile 0o500)", copyErrDirect, roDir)
		_, _, copyErrMkdir := CopyFileDurable(srcFile, filepath.Join(roDir, "newsub", "out.flac"))
		assertPermErr("CopyFileDurable(mkdirall 0o500)", copyErrMkdir, filepath.Join(roDir, "newsub"))
		_, writeErr := WriteFileDurable(filepath.Join(roDir, "note.lrc"), []byte("[00:00]test"))
		assertPermErr("WriteFileDurable(0o500)", writeErr, roDir)
	}
}

func TestCoordinatorDeleteBackupRevisionAndRestore(t *testing.T) {
	ctx := context.Background()
	tmp := t.TempDir()
	rootDir := filepath.Join(tmp, "music")
	historyDir := filepath.Join(tmp, "data", "go", "history")
	if err := os.MkdirAll(rootDir, 0o755); err != nil {
		t.Fatal(err)
	}
	st := openTestStore(t)
	root := registerTestRoot(t, st, rootDir)
	coord := NewCoordinator(st, NewAssetLockManager(2*time.Second), []Root{root})
	coord.SetHistoryDir(historyDir)

	srcPath := filepath.Join(root.CanonicalPath, "Inbox", "gone.flac")
	lrcPath := filepath.Join(root.CanonicalPath, "Inbox", "gone.lrc")
	if err := os.MkdirAll(filepath.Dir(srcPath), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(srcPath, []byte("DELETE_ME_AUDIO"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(lrcPath, []byte("[00:01.00]gone"), 0o644); err != nil {
		t.Fatal(err)
	}
	asset, err := st.UpsertAsset(ctx, store.AssetRecord{
		RootID: root.ID, RelPath: "Inbox/gone.flac", PathKey: ComputePathKey(root.CaseMode, "Inbox/gone.flac"),
		Folder: "Inbox", Name: "gone.flac", Status: "active", Editable: true, Size: 15, Title: "Gone",
	}, 0, true)
	if err != nil {
		t.Fatal(err)
	}

	// Stale revision must be rejected and the file left untouched.
	if _, err := coord.Execute(ctx, OperationRequest{
		Kind: "delete", AssetID: asset.ID, ExpectedRevision: asset.Revision + 9, SourcePath: srcPath,
	}); err == nil {
		t.Fatalf("expected revision conflict on delete")
	} else if de, ok := model.AsDomainError(err); !ok || de.Code != model.ErrConflict {
		t.Fatalf("expected ErrConflict on stale revision delete, got %v", err)
	}
	if _, err := os.Lstat(srcPath); err != nil {
		t.Fatalf("file must survive rejected delete: %v", err)
	}

	res, err := coord.Execute(ctx, OperationRequest{
		Kind: "delete", AssetID: asset.ID, ExpectedRevision: asset.Revision, SourcePath: srcPath,
	})
	if err != nil {
		t.Fatalf("delete failed: %v", err)
	}
	for _, p := range []string{srcPath, lrcPath} {
		if _, err := os.Lstat(p); !errors.Is(err, os.ErrNotExist) {
			t.Fatalf("expected %s removed after delete", p)
		}
	}
	// Verified backups of audio + sidecar must exist in the history dir.
	for _, name := range []string{"gone.flac", "gone.lrc"} {
		if _, err := os.Stat(filepath.Join(historyDir, res.OperationID, name)); err != nil {
			t.Fatalf("expected delete backup %s in history: %v", name, err)
		}
	}
	if got, ok, _ := st.GetAsset(ctx, asset.ID); !ok || got.Status != "deleted" {
		t.Fatalf("expected asset soft-deleted, got %+v ok=%v", got, ok)
	}

	// Restore brings back file + sidecar with original bytes and reactivates the asset.
	if _, err := coord.Restore(ctx, res.OperationID); err != nil {
		t.Fatalf("restore of delete failed: %v", err)
	}
	if got, _ := os.ReadFile(srcPath); string(got) != "DELETE_ME_AUDIO" {
		t.Fatalf("restored audio mismatch: %q", string(got))
	}
	if got, _ := os.ReadFile(lrcPath); string(got) != "[00:01.00]gone" {
		t.Fatalf("restored sidecar mismatch: %q", string(got))
	}
	if got, ok, _ := st.GetAsset(ctx, asset.ID); !ok || got.Status != "active" || got.RelPath != "Inbox/gone.flac" {
		t.Fatalf("expected asset reactivated at original path, got %+v ok=%v", got, ok)
	}
}

func TestCoordinatorRestoreDeleteGuardsExistingFiles(t *testing.T) {
	ctx := context.Background()

	runCase := func(t *testing.T, occupySidecarOnly bool) {
		t.Helper()
		tmp := t.TempDir()
		rootDir := filepath.Join(tmp, "music")
		historyDir := filepath.Join(tmp, "data", "go", "history")
		if err := os.MkdirAll(rootDir, 0o755); err != nil {
			t.Fatal(err)
		}
		st := openTestStore(t)
		root := registerTestRoot(t, st, rootDir)
		coord := NewCoordinator(st, NewAssetLockManager(2*time.Second), []Root{root})
		coord.SetHistoryDir(historyDir)

		srcPath := filepath.Join(root.CanonicalPath, "Inbox", "track.flac")
		lrcPath := filepath.Join(root.CanonicalPath, "Inbox", "track.lrc")
		if err := os.MkdirAll(filepath.Dir(srcPath), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(srcPath, []byte("ORIGINAL_AUDIO"), 0o644); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(lrcPath, []byte("[00:01.00]original"), 0o644); err != nil {
			t.Fatal(err)
		}
		asset, err := st.UpsertAsset(ctx, store.AssetRecord{
			RootID: root.ID, RelPath: "Inbox/track.flac", PathKey: ComputePathKey(root.CaseMode, "Inbox/track.flac"),
			Folder: "Inbox", Name: "track.flac", Status: "active", Editable: true, Size: 14, Title: "Track",
		}, 0, true)
		if err != nil {
			t.Fatal(err)
		}

		res, err := coord.Execute(ctx, OperationRequest{
			Kind: "delete", AssetID: asset.ID, ExpectedRevision: asset.Revision, SourcePath: srcPath,
		})
		if err != nil {
			t.Fatalf("delete failed: %v", err)
		}

		occupiedPath := srcPath
		occupiedContent := "NEWER_AUDIO"
		absentPath := lrcPath
		if occupySidecarOnly {
			occupiedPath = lrcPath
			occupiedContent = "[00:01.00]newer"
			absentPath = srcPath
		}
		if err := os.MkdirAll(filepath.Dir(occupiedPath), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(occupiedPath, []byte(occupiedContent), 0o644); err != nil {
			t.Fatal(err)
		}

		_, err = coord.Restore(ctx, res.OperationID)
		if err == nil {
			t.Fatalf("expected ErrConflict when restoring delete over existing file %s", occupiedPath)
		}
		de, ok := model.AsDomainError(err)
		if !ok || de.Code != model.ErrConflict || de.HTTPStatus() != http.StatusConflict {
			t.Fatalf("expected 409 ErrConflict, got %v", err)
		}
		if got, rErr := os.ReadFile(occupiedPath); rErr != nil || string(got) != occupiedContent {
			t.Fatalf("existing file at %s was overwritten or unreadable: got=%q err=%v", occupiedPath, string(got), rErr)
		}
		if _, stErr := os.Lstat(absentPath); !errors.Is(stErr, os.ErrNotExist) {
			t.Fatalf("sibling %s should remain absent after aborted restore, got err=%v", absentPath, stErr)
		}
		if got, ok, _ := st.GetAsset(ctx, asset.ID); !ok || got.Status != "deleted" {
			t.Fatalf("expected asset to stay deleted after aborted restore, got %+v ok=%v", got, ok)
		}
	}

	t.Run("audio_exists", func(t *testing.T) {
		runCase(t, false)
	})
	t.Run("sidecar_exists", func(t *testing.T) {
		runCase(t, true)
	})
}

func TestTrashFolderMovesTreeIntoHistoryAndExpires(t *testing.T) {
	ctx := context.Background()
	tmp := t.TempDir()
	rootDir := filepath.Join(tmp, "music")
	historyDir := filepath.Join(tmp, "data", "go", "history")
	if err := os.MkdirAll(rootDir, 0o755); err != nil {
		t.Fatal(err)
	}
	st := openTestStore(t)
	root := registerTestRoot(t, st, rootDir)
	coord := NewCoordinator(st, NewAssetLockManager(2*time.Second), []Root{root})
	coord.SetHistoryDir(historyDir)

	albumDir := filepath.Join(root.CanonicalPath, "Singer", "Album")
	if err := os.MkdirAll(filepath.Join(albumDir, "Disc2"), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(albumDir, "song.flac"), []byte("ALBUM_AUDIO"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(albumDir, "notes.txt"), []byte("not audio"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(albumDir, "Disc2", "song2.flac"), []byte("DISC2_AUDIO"), 0o644); err != nil {
		t.Fatal(err)
	}

	opID, err := coord.TrashFolder(ctx, root, albumDir, "Singer/Album")
	if err != nil {
		t.Fatalf("TrashFolder failed: %v", err)
	}
	if _, err := os.Lstat(albumDir); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("expected source folder gone after trash")
	}
	// Whole tree, including non-audio files, must be preserved under history/<opID>/.
	for rel, want := range map[string]string{
		"song.flac":        "ALBUM_AUDIO",
		"notes.txt":        "not audio",
		"Disc2/song2.flac": "DISC2_AUDIO",
	} {
		got, err := os.ReadFile(filepath.Join(historyDir, opID, "Album", filepath.FromSlash(rel)))
		if err != nil || string(got) != want {
			t.Fatalf("trashed file %s: got %q err=%v", rel, string(got), err)
		}
	}
	op, ok, err := coord.loadOperationByID(ctx, opID)
	if err != nil || !ok || op.Operation.Kind != "delete" || op.Operation.State != "cleaned" || len(op.Files) != 1 || op.Files[0].Role != "folder" {
		t.Fatalf("expected cleaned folder-delete operation record, got %+v ok=%v err=%v", op.Operation, ok, err)
	}

	// Once the backup retention expires, ExpireBackups removes the trashed tree.
	past := time.Now().UTC().Add(-time.Hour).UnixMilli()
	if err := st.WithTx(ctx, func(tx *sql.Tx) error {
		_, err := tx.ExecContext(ctx, `UPDATE file_operations SET expires_at = ? WHERE id = ?`, past, opID)
		return err
	}); err != nil {
		t.Fatalf("force expiry: %v", err)
	}
	n, err := coord.ExpireBackups(ctx, time.Now())
	if err != nil || n != 1 {
		t.Fatalf("expected 1 expired trash operation, got %d (%v)", n, err)
	}
	if _, err := os.Lstat(filepath.Join(historyDir, opID)); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("expected trashed tree removed after expiry")
	}
}

func TestDisableBackupStillProtectsOperationItself(t *testing.T) {
	ctx := context.Background()
	st := openTestStore(t)
	rootDir := filepath.Join(t.TempDir(), "library")
	if err := os.MkdirAll(rootDir, 0o755); err != nil {
		t.Fatal(err)
	}
	root := registerTestRoot(t, st, rootDir)
	coord := NewCoordinator(st, NewAssetLockManager(200*time.Millisecond), []Root{root})

	srcPath := filepath.Join(root.CanonicalPath, "a.flac")
	dstPath := filepath.Join(root.CanonicalPath, "b.flac")
	if err := os.WriteFile(srcPath, []byte("TRANSIENT_ORIGINAL"), 0o644); err != nil {
		t.Fatal(err)
	}

	// A crash after publishing a DisableBackup move must still roll back from the
	// operation-period backup, even though no backup is retained on success.
	sentinel := errors.New("crash after publish with DisableBackup")
	_, err := coord.Execute(ctx, OperationRequest{
		Kind:          "move",
		SourcePath:    srcPath,
		TargetPath:    dstPath,
		DisableBackup: true,
		HookAfterPhase: func(p string) error {
			if p == "file_published" {
				return sentinel
			}
			return nil
		},
	})
	if !errors.Is(err, sentinel) {
		t.Fatalf("expected sentinel crash, got %v", err)
	}
	rep, err := coord.RecoverOnStartup(ctx)
	if err != nil {
		t.Fatalf("recover: %v", err)
	}
	if rep.NeedsAttentionOps != 0 {
		t.Fatalf("expected clean rollback from transient backup, got %+v", rep)
	}
	if got, _ := os.ReadFile(srcPath); string(got) != "TRANSIENT_ORIGINAL" {
		t.Fatalf("source not restored from transient backup: %q", string(got))
	}
	if _, err := os.Lstat(dstPath); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("expected published target rolled back")
	}
}

func TestUnindexedFileOperationsUsePathLock(t *testing.T) {
	ctx := context.Background()
	st := openTestStore(t)
	rootDir := filepath.Join(t.TempDir(), "library")
	if err := os.MkdirAll(rootDir, 0o755); err != nil {
		t.Fatal(err)
	}
	root := registerTestRoot(t, st, rootDir)
	coord := NewCoordinator(st, NewAssetLockManager(150*time.Millisecond), []Root{root})

	loosePath := filepath.Join(root.CanonicalPath, "loose.flac")
	if err := os.WriteFile(loosePath, []byte("LOOSE_AUDIO"), 0o644); err != nil {
		t.Fatal(err)
	}

	// Hold the path-keyed write lock: an unindexed delete must now conflict
	// instead of running lock-free.
	key := "path:" + root.ID + ":" + ComputePathKey(root.CaseMode, "loose.flac")
	release, err := coord.Locks().AcquireWrite(ctx, key)
	if err != nil {
		t.Fatalf("acquire path lock: %v", err)
	}
	_, err = coord.Execute(ctx, OperationRequest{Kind: "delete", SourcePath: loosePath})
	if err == nil {
		release()
		t.Fatalf("expected lock conflict for unindexed delete while path lock held")
	} else if de, ok := model.AsDomainError(err); !ok || de.Code != model.ErrConflict {
		release()
		t.Fatalf("expected ErrConflict for locked unindexed file, got %v", err)
	}
	if _, err := os.Lstat(loosePath); err != nil {
		release()
		t.Fatalf("file must survive lock-rejected delete: %v", err)
	}
	release()

	if _, err := coord.Execute(ctx, OperationRequest{Kind: "delete", SourcePath: loosePath}); err != nil {
		t.Fatalf("unindexed delete after lock release failed: %v", err)
	}
	if _, err := os.Lstat(loosePath); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("expected unindexed file deleted after lock release")
	}
}

func TestRecoverOnStartupSweepsStaleCaseTemps(t *testing.T) {
	ctx := context.Background()
	st := openTestStore(t)
	rootDir := filepath.Join(t.TempDir(), "library")
	if err := os.MkdirAll(rootDir, 0o755); err != nil {
		t.Fatal(err)
	}
	root := registerTestRoot(t, st, rootDir)
	coord := NewCoordinator(st, nil, []Root{root})

	// Orphan whose original never came back: must be restored, not deleted.
	orphan := filepath.Join(root.CanonicalPath, "lost.flac.melokeep-case-deadop")
	if err := os.WriteFile(orphan, []byte("ONLY_COPY"), 0o644); err != nil {
		t.Fatal(err)
	}
	// Orphan whose original is back in place: duplicate, must be removed.
	dupeOrig := filepath.Join(root.CanonicalPath, "dupe.flac")
	dupeTmp := dupeOrig + ".melokeep-case-deadop"
	if err := os.WriteFile(dupeOrig, []byte("CURRENT"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(dupeTmp, []byte("CURRENT"), 0o644); err != nil {
		t.Fatal(err)
	}
	// Unrelated files must be untouched.
	keep := filepath.Join(root.CanonicalPath, "keep.flac")
	if err := os.WriteFile(keep, []byte("KEEP"), 0o644); err != nil {
		t.Fatal(err)
	}

	if _, err := coord.RecoverOnStartup(ctx); err != nil {
		t.Fatalf("RecoverOnStartup: %v", err)
	}
	if got, _ := os.ReadFile(filepath.Join(root.CanonicalPath, "lost.flac")); string(got) != "ONLY_COPY" {
		t.Fatalf("expected orphan restored to original path, got %q", string(got))
	}
	if _, err := os.Lstat(orphan); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("expected orphan temp path gone after restore")
	}
	if _, err := os.Lstat(dupeTmp); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("expected duplicate case temp removed")
	}
	if got, _ := os.ReadFile(dupeOrig); string(got) != "CURRENT" {
		t.Fatalf("original must be untouched, got %q", string(got))
	}
	if got, _ := os.ReadFile(keep); string(got) != "KEEP" {
		t.Fatalf("unrelated file must be untouched, got %q", string(got))
	}
}

func TestDurableWritesAreAtomicAndLeaveNoTemps(t *testing.T) {
	dir := t.TempDir()
	src := filepath.Join(dir, "src.flac")
	dst := filepath.Join(dir, "dst.flac")
	if err := os.WriteFile(src, []byte("NEW_CONTENT"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(dst, []byte("OLD"), 0o644); err != nil {
		t.Fatal(err)
	}

	hash, n, err := CopyFileDurable(src, dst)
	if err != nil {
		t.Fatalf("CopyFileDurable: %v", err)
	}
	wantHash, _, _ := HashFileSHA256(src)
	if hash != wantHash || n != int64(len("NEW_CONTENT")) {
		t.Fatalf("unexpected copy result hash=%s n=%d", hash, n)
	}
	if got, _ := os.ReadFile(dst); string(got) != "NEW_CONTENT" {
		t.Fatalf("dst not replaced: %q", string(got))
	}

	// A failed copy (source is a directory) must leave the existing dst
	// byte-identical - the old O_TRUNC implementation destroyed it.
	if _, _, err := CopyFileDurable(dir, dst); err == nil {
		t.Fatalf("expected copy from directory to fail")
	}
	if got, _ := os.ReadFile(dst); string(got) != "NEW_CONTENT" {
		t.Fatalf("failed copy truncated dst: %q", string(got))
	}

	wHash, err := WriteFileDurable(dst, []byte("WRITTEN"))
	if err != nil {
		t.Fatalf("WriteFileDurable: %v", err)
	}
	if wHash == "" {
		t.Fatalf("expected hash from WriteFileDurable")
	}
	if got, _ := os.ReadFile(dst); string(got) != "WRITTEN" {
		t.Fatalf("dst not written: %q", string(got))
	}

	entries, err := os.ReadDir(dir)
	if err != nil {
		t.Fatal(err)
	}
	for _, e := range entries {
		if strings.HasPrefix(e.Name(), ".melokeep-tmp-") {
			t.Fatalf("leftover temp file after durable writes: %s", e.Name())
		}
	}
}

func TestExecuteDeleteDisableBackupLeavesNoHistory(t *testing.T) {
	ctx := context.Background()
	tmp := t.TempDir()
	rootDir := filepath.Join(tmp, "music")
	historyDir := filepath.Join(tmp, "data", "go", "history")
	if err := os.MkdirAll(rootDir, 0o755); err != nil {
		t.Fatal(err)
	}
	st := openTestStore(t)
	root := registerTestRoot(t, st, rootDir)
	coord := NewCoordinator(st, NewAssetLockManager(2*time.Second), []Root{root})
	coord.SetHistoryDir(historyDir)

	srcPath := filepath.Join(root.CanonicalPath, "Inbox", "no-retain.flac")
	lrcPath := filepath.Join(root.CanonicalPath, "Inbox", "no-retain.lrc")
	if err := os.MkdirAll(filepath.Dir(srcPath), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(srcPath, []byte("NO_RETAIN_AUDIO"), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(lrcPath, []byte("[00:00.00]no retain"), 0o644); err != nil {
		t.Fatal(err)
	}
	asset, err := st.UpsertAsset(ctx, store.AssetRecord{
		RootID: root.ID, RelPath: "Inbox/no-retain.flac", PathKey: ComputePathKey(root.CaseMode, "Inbox/no-retain.flac"),
		Folder: "Inbox", Name: "no-retain.flac", Status: "active", Editable: true, Size: 15, Title: "No Retain",
	}, 0, true)
	if err != nil {
		t.Fatal(err)
	}

	res, err := coord.Execute(ctx, OperationRequest{
		Kind:             "delete",
		AssetID:          asset.ID,
		ExpectedRevision: asset.Revision,
		SourcePath:       srcPath,
		BackupDays:       0,
		DisableBackup:    true,
	})
	if err != nil {
		t.Fatalf("delete with DisableBackup failed: %v", err)
	}
	if _, err := os.Lstat(srcPath); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("expected audio deleted, got err=%v", err)
	}
	if _, err := os.Lstat(lrcPath); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("expected sidecar deleted, got err=%v", err)
	}
	if entries, rErr := os.ReadDir(historyDir); rErr == nil && len(entries) != 0 {
		t.Fatalf("expected zero entries in historyDir when DisableBackup=true, got %d", len(entries))
	} else if rErr != nil && !errors.Is(rErr, os.ErrNotExist) {
		t.Fatalf("readdir historyDir: %v", rErr)
	}
	if _, err := os.Lstat(filepath.Join(root.CanonicalPath, ".melokeep-history")); !errors.Is(err, os.ErrNotExist) {
		t.Fatalf("expected no .melokeep-history inside root, got err=%v", err)
	}
	var expiresAt sql.NullInt64
	if err := st.Reader().QueryRowContext(ctx, `SELECT expires_at FROM file_operations WHERE id = ?`, res.OperationID).Scan(&expiresAt); err != nil {
		t.Fatalf("query file_operations: %v", err)
	}
	if expiresAt.Valid {
		t.Fatalf("expected NULL expires_at when DisableBackup=true, got %d", expiresAt.Int64)
	}
	if _, err := coord.Restore(ctx, res.OperationID); err == nil {
		t.Fatalf("expected Restore rejected when backup was disabled")
	}
}

func TestDeleteFolderRespectsBackupDays(t *testing.T) {
	ctx := context.Background()

	t.Run("backup_days_0_removes_without_history", func(t *testing.T) {
		tmp := t.TempDir()
		rootDir := filepath.Join(tmp, "music")
		historyDir := filepath.Join(tmp, "data", "go", "history")
		if err := os.MkdirAll(rootDir, 0o755); err != nil {
			t.Fatal(err)
		}
		st := openTestStore(t)
		root := registerTestRoot(t, st, rootDir)
		coord := NewCoordinator(st, NewAssetLockManager(2*time.Second), []Root{root})
		coord.SetHistoryDir(historyDir)

		albumDir := filepath.Join(root.CanonicalPath, "Singer", "Album")
		if err := os.MkdirAll(albumDir, 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(filepath.Join(albumDir, "song.flac"), []byte("AUDIO"), 0o644); err != nil {
			t.Fatal(err)
		}

		opID, err := coord.DeleteFolder(ctx, root, albumDir, "Singer/Album", 0)
		if err != nil {
			t.Fatalf("DeleteFolder(0) failed: %v", err)
		}
		if _, err := os.Lstat(albumDir); !errors.Is(err, os.ErrNotExist) {
			t.Fatalf("expected albumDir deleted, got err=%v", err)
		}
		if entries, rErr := os.ReadDir(historyDir); rErr == nil && len(entries) != 0 {
			t.Fatalf("expected zero entries in historyDir when backupDays=0, got %d", len(entries))
		} else if rErr != nil && !errors.Is(rErr, os.ErrNotExist) {
			t.Fatalf("readdir historyDir: %v", rErr)
		}
		if _, err := os.Lstat(filepath.Join(root.CanonicalPath, ".melokeep-history")); !errors.Is(err, os.ErrNotExist) {
			t.Fatalf("expected no .melokeep-history inside root, got err=%v", err)
		}
		var state string
		var expiresAt sql.NullInt64
		if err := st.Reader().QueryRowContext(ctx, `SELECT state, expires_at FROM file_operations WHERE id = ?`, opID).Scan(&state, &expiresAt); err != nil {
			t.Fatalf("query op: %v", err)
		}
		if state != "cleaned" || expiresAt.Valid {
			t.Fatalf("expected cleaned state and NULL expires_at, got state=%q expiresAt=%+v", state, expiresAt)
		}
	})

	t.Run("backup_days_3_retains_with_custom_expiry", func(t *testing.T) {
		tmp := t.TempDir()
		rootDir := filepath.Join(tmp, "music")
		historyDir := filepath.Join(tmp, "data", "go", "history")
		if err := os.MkdirAll(rootDir, 0o755); err != nil {
			t.Fatal(err)
		}
		st := openTestStore(t)
		root := registerTestRoot(t, st, rootDir)
		coord := NewCoordinator(st, NewAssetLockManager(2*time.Second), []Root{root})
		coord.SetHistoryDir(historyDir)

		albumDir := filepath.Join(root.CanonicalPath, "Singer", "Album")
		if err := os.MkdirAll(albumDir, 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(filepath.Join(albumDir, "song.flac"), []byte("AUDIO3"), 0o644); err != nil {
			t.Fatal(err)
		}

		before := time.Now().UTC()
		opID, err := coord.DeleteFolder(ctx, root, albumDir, "Singer/Album", 3)
		if err != nil {
			t.Fatalf("DeleteFolder(3) failed: %v", err)
		}
		if got, err := os.ReadFile(filepath.Join(historyDir, opID, "Album", "song.flac")); err != nil || string(got) != "AUDIO3" {
			t.Fatalf("expected trashed song in historyDir, got %q err=%v", string(got), err)
		}
		var expiresAt sql.NullInt64
		if err := st.Reader().QueryRowContext(ctx, `SELECT expires_at FROM file_operations WHERE id = ?`, opID).Scan(&expiresAt); err != nil {
			t.Fatalf("query op: %v", err)
		}
		if !expiresAt.Valid {
			t.Fatalf("expected non-null expires_at for backupDays=3")
		}
		minExp := before.Add(71 * time.Hour).UnixMilli()
		maxExp := time.Now().UTC().Add(73 * time.Hour).UnixMilli()
		if expiresAt.Int64 < minExp || expiresAt.Int64 > maxExp {
			t.Fatalf("expected expires_at ~3d ahead (%d..%d), got %d", minExp, maxExp, expiresAt.Int64)
		}
	})
}
