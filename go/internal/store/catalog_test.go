package store_test

import (
	"context"
	"net/http"
	"path/filepath"
	"testing"

	"github.com/agonie0v0/melokeep/internal/model"
	"github.com/agonie0v0/melokeep/internal/store"
)

func TestFolderPrefixCaseSensitiveIsolatesSiblingDirectories(t *testing.T) {
	st := openTestStore(t)
	ctx := context.Background()

	root := store.RootRecord{
		ID:            "root-cs",
		CanonicalPath: filepath.Join(t.TempDir(), "music-cs"),
		PathCaseMode:  "sensitive",
		Enabled:       true,
		Healthy:       true,
	}
	if err := st.UpsertRoot(ctx, root); err != nil {
		t.Fatalf("UpsertRoot: %v", err)
	}

	seed := []store.AssetRecord{
		{ID: "a-rock-1", RootID: root.ID, RelPath: "Rock/song1.mp3", PathKey: "Rock/song1.mp3", Folder: "Rock", Name: "song1.mp3", Status: "active"},
		{ID: "a-rock-sub", RootID: root.ID, RelPath: "Rock/Sub/song2.mp3", PathKey: "Rock/Sub/song2.mp3", Folder: "Rock/Sub", Name: "song2.mp3", Status: "active"},
		{ID: "a-rock-missing", RootID: root.ID, RelPath: "Rock/ghost.mp3", PathKey: "Rock/ghost.mp3", Folder: "Rock", Name: "ghost.mp3", Status: "missing"},
		{ID: "a-rock-deleted", RootID: root.ID, RelPath: "Rock/old.mp3", PathKey: "Rock/old.mp3#deleted:a-rock-deleted", Folder: "Rock", Name: "old.mp3", Status: "deleted"},
		{ID: "a-lower-rock", RootID: root.ID, RelPath: "rock/song3.mp3", PathKey: "rock/song3.mp3", Folder: "rock", Name: "song3.mp3", Status: "active"},
		{ID: "a-upper-rock", RootID: root.ID, RelPath: "ROCK/song4.mp3", PathKey: "ROCK/song4.mp3", Folder: "ROCK", Name: "song4.mp3", Status: "active"},
		{ID: "a-rock2", RootID: root.ID, RelPath: "Rock2/song5.mp3", PathKey: "Rock2/song5.mp3", Folder: "Rock2", Name: "song5.mp3", Status: "active"},
		{ID: "a-rock-alt", RootID: root.ID, RelPath: "Rock_alt/song6.mp3", PathKey: "Rock_alt/song6.mp3", Folder: "Rock_alt", Name: "song6.mp3", Status: "active"},
		{ID: "a-rock-file", RootID: root.ID, RelPath: "Rock.mp3", PathKey: "Rock.mp3", Folder: "", Name: "Rock.mp3", Status: "active"},
	}
	for _, a := range seed {
		if _, err := st.UpsertAsset(ctx, a, 0, false); err != nil {
			t.Fatalf("UpsertAsset(%s): %v", a.ID, err)
		}
	}

	// Even if caller passes empty or wrong caseMode, store resolves path_case_mode from roots table.
	listed, err := st.ListAssetsByFolderPrefix(ctx, root.ID, "insensitive", "Rock")
	if err != nil {
		t.Fatalf("ListAssetsByFolderPrefix(Rock): %v", err)
	}
	gotIDs := make(map[string]bool, len(listed))
	for _, a := range listed {
		gotIDs[a.ID] = true
	}
	if len(listed) != 3 || !gotIDs["a-rock-1"] || !gotIDs["a-rock-sub"] || !gotIDs["a-rock-missing"] {
		t.Fatalf("expected only non-deleted Rock/* assets, got %+v", listed)
	}

	lowerListed, err := st.ListAssetsByFolderPrefix(ctx, root.ID, "", "rock")
	if err != nil {
		t.Fatalf("ListAssetsByFolderPrefix(rock): %v", err)
	}
	if len(lowerListed) != 1 || lowerListed[0].ID != "a-lower-rock" {
		t.Fatalf("expected only a-lower-rock for folder 'rock', got %+v", lowerListed)
	}

	// SoftDeleteAssetsByFolder on "Rock" must NOT touch "rock", "ROCK", "Rock2", "Rock_alt", or "Rock.mp3".
	deletedIDs, err := st.SoftDeleteAssetsByFolder(ctx, root.ID, "sensitive", "Rock")
	if err != nil {
		t.Fatalf("SoftDeleteAssetsByFolder(Rock): %v", err)
	}
	if len(deletedIDs) != 3 {
		t.Fatalf("expected 3 deleted IDs under Rock, got %v", deletedIDs)
	}
	for _, id := range []string{"a-rock-1", "a-rock-sub", "a-rock-missing"} {
		a, ok, err := st.GetAsset(ctx, id)
		if err != nil || !ok || a.Status != "deleted" {
			t.Fatalf("expected %s deleted, got ok=%v status=%q err=%v", id, ok, a.Status, err)
		}
	}
	for _, survivor := range []string{"a-lower-rock", "a-upper-rock", "a-rock2", "a-rock-alt", "a-rock-file"} {
		a, ok, err := st.GetAsset(ctx, survivor)
		if err != nil || !ok || a.Status != "active" {
			t.Fatalf("expected sibling %s untouched/active, got ok=%v status=%q err=%v", survivor, ok, a.Status, err)
		}
	}

	// RelocateFolderAssets on "rock" must NOT move "ROCK".
	if err := st.RelocateFolderAssets(ctx, root.ID, "sensitive", "rock", root.ID, "sensitive", "Indie"); err != nil {
		t.Fatalf("RelocateFolderAssets(rock -> Indie): %v", err)
	}
	moved, ok, err := st.GetAsset(ctx, "a-lower-rock")
	if err != nil || !ok || moved.RelPath != "Indie/song3.mp3" || moved.PathKey != "Indie/song3.mp3" || moved.Folder != "Indie" {
		t.Fatalf("expected a-lower-rock relocated to Indie, got %+v ok=%v err=%v", moved, ok, err)
	}
	upper, ok, err := st.GetAsset(ctx, "a-upper-rock")
	if err != nil || !ok || upper.RelPath != "ROCK/song4.mp3" || upper.Folder != "ROCK" {
		t.Fatalf("expected a-upper-rock untouched, got %+v ok=%v err=%v", upper, ok, err)
	}
}

func TestFolderPrefixCaseInsensitiveMatchesMixedCaseAndIsolatesSiblings(t *testing.T) {
	st := openTestStore(t)
	ctx := context.Background()

	root := store.RootRecord{
		ID:            "root-ci",
		CanonicalPath: filepath.Join(t.TempDir(), "music-ci"),
		PathCaseMode:  "insensitive",
		Enabled:       true,
		Healthy:       true,
	}
	if err := st.UpsertRoot(ctx, root); err != nil {
		t.Fatalf("UpsertRoot: %v", err)
	}

	seed := []store.AssetRecord{
		{ID: "a-jazz-1", RootID: root.ID, RelPath: "Jazz/song1.mp3", PathKey: "jazz/song1.mp3", Folder: "Jazz", Name: "song1.mp3", Status: "active"},
		{ID: "a-jazz-sub", RootID: root.ID, RelPath: "jazz/Sub/song2.mp3", PathKey: "jazz/sub/song2.mp3", Folder: "jazz/Sub", Name: "song2.mp3", Status: "active"},
		{ID: "a-jazz2", RootID: root.ID, RelPath: "Jazz2/song3.mp3", PathKey: "jazz2/song3.mp3", Folder: "Jazz2", Name: "song3.mp3", Status: "active"},
	}
	for _, a := range seed {
		if _, err := st.UpsertAsset(ctx, a, 0, false); err != nil {
			t.Fatalf("UpsertAsset(%s): %v", a.ID, err)
		}
	}

	listed, err := st.ListAssetsByFolderPrefix(ctx, root.ID, "", "JAZZ")
	if err != nil {
		t.Fatalf("ListAssetsByFolderPrefix(JAZZ): %v", err)
	}
	if len(listed) != 2 {
		t.Fatalf("expected 2 Jazz assets, got %+v", listed)
	}

	deletedIDs, err := st.SoftDeleteAssetsByFolder(ctx, root.ID, "", "JAZZ")
	if err != nil {
		t.Fatalf("SoftDeleteAssetsByFolder(JAZZ): %v", err)
	}
	if len(deletedIDs) != 2 {
		t.Fatalf("expected 2 deleted Jazz IDs, got %v", deletedIDs)
	}
	if a, ok, _ := st.GetAsset(ctx, "a-jazz2"); !ok || a.Status != "active" {
		t.Fatalf("expected Jazz2 sibling preserved, got ok=%v status=%q", ok, a.Status)
	}
}

func TestFolderPrefixSpecialCharactersAndInvalidRootPrefix(t *testing.T) {
	st := openTestStore(t)
	ctx := context.Background()

	root := store.RootRecord{
		ID:            "root-special",
		CanonicalPath: filepath.Join(t.TempDir(), "music-special"),
		PathCaseMode:  "sensitive",
		Enabled:       true,
		Healthy:       true,
	}
	if err := st.UpsertRoot(ctx, root); err != nil {
		t.Fatalf("UpsertRoot: %v", err)
	}
	for _, a := range []store.AssetRecord{
		{ID: "a-under", RootID: root.ID, RelPath: "Rock_1/a.mp3", PathKey: "Rock_1/a.mp3", Folder: "Rock_1", Name: "a.mp3", Status: "active"},
		{ID: "a-other", RootID: root.ID, RelPath: "RockX1/b.mp3", PathKey: "RockX1/b.mp3", Folder: "RockX1", Name: "b.mp3", Status: "active"},
		{ID: "a-pct", RootID: root.ID, RelPath: "100%/c.mp3", PathKey: "100%/c.mp3", Folder: "100%", Name: "c.mp3", Status: "active"},
		{ID: "a-num", RootID: root.ID, RelPath: "1000/d.mp3", PathKey: "1000/d.mp3", Folder: "1000", Name: "d.mp3", Status: "active"},
	} {
		if _, err := st.UpsertAsset(ctx, a, 0, false); err != nil {
			t.Fatalf("UpsertAsset(%s): %v", a.ID, err)
		}
	}

	gotUnder, err := st.ListAssetsByFolderPrefix(ctx, root.ID, "sensitive", "Rock_1")
	if err != nil || len(gotUnder) != 1 || gotUnder[0].ID != "a-under" {
		t.Fatalf("expected only Rock_1/a.mp3, got %+v err=%v", gotUnder, err)
	}
	gotPct, err := st.ListAssetsByFolderPrefix(ctx, root.ID, "sensitive", "100%")
	if err != nil || len(gotPct) != 1 || gotPct[0].ID != "a-pct" {
		t.Fatalf("expected only 100%%/c.mp3, got %+v err=%v", gotPct, err)
	}

	for _, bad := range []string{"", ".", "/", "   "} {
		if _, err := st.ListAssetsByFolderPrefix(ctx, root.ID, "sensitive", bad); err == nil {
			t.Fatalf("expected 400 error for ListAssetsByFolderPrefix(%q)", bad)
		} else if de, ok := model.AsDomainError(err); !ok || de.HTTPStatus() != http.StatusBadRequest {
			t.Fatalf("expected 400 domain error for %q, got %v", bad, err)
		}
		if _, err := st.SoftDeleteAssetsByFolder(ctx, root.ID, "sensitive", bad); err == nil {
			t.Fatalf("expected 400 error for SoftDeleteAssetsByFolder(%q)", bad)
		}
	}
}
