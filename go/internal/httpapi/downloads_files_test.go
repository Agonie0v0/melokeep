package httpapi

import (
	"bytes"
	"context"
	"encoding/binary"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"testing"

	"github.com/agonie0v0/melokeep/internal/auth"
	"github.com/agonie0v0/melokeep/internal/files"
	"github.com/agonie0v0/melokeep/internal/model"
	"github.com/agonie0v0/melokeep/internal/store"
)

func seedAssetWithAllRefs(t *testing.T, st *store.Store, rootID, caseMode, musicRoot, relPath string) (store.AssetRecord, string, string) {
	t.Helper()
	ctx := context.Background()
	absPath := filepath.Join(musicRoot, filepath.FromSlash(relPath))
	if err := os.MkdirAll(filepath.Dir(absPath), 0o755); err != nil {
		t.Fatalf("mkdir: %v", err)
	}
	if err := os.WriteFile(absPath, []byte("RIFF\x00\x00\x00\x00WAVEfmt "), 0o644); err != nil {
		t.Fatalf("write audio: %v", err)
	}
	folder := filepath.ToSlash(filepath.Dir(relPath))
	if folder == "." {
		folder = ""
	}
	asset, err := st.UpsertAsset(ctx, store.AssetRecord{
		RootID:   rootID,
		RelPath:  relPath,
		PathKey:  files.ComputePathKey(caseMode, relPath),
		Folder:   folder,
		Name:     filepath.Base(relPath),
		Status:   "active",
		Editable: true,
		Size:     16,
		Title:    "Track " + filepath.Base(relPath),
	}, 0, true)
	if err != nil {
		t.Fatalf("UpsertAsset: %v", err)
	}
	if err := st.PutPublicRef(ctx, model.PublicRef{
		PublicID: "asset:" + asset.ID,
		Kind:     "asset",
		TargetID: asset.ID,
		Source:   "local",
		SourceID: asset.ID,
	}, ""); err != nil {
		t.Fatalf("PutPublicRef: %v", err)
	}
	for _, tid := range []string{"asset:" + asset.ID, "local-" + asset.ID} {
		if _, err := st.PutDurableRecord(ctx, durableNamespaceFavorite, tid, `{"id":"`+tid+`"}`, 0); err != nil {
			t.Fatalf("put favorite %s: %v", tid, err)
		}
		if _, err := st.PutDurableRecord(ctx, "track_dto", tid, `{"id":"`+tid+`"}`, 0); err != nil {
			t.Fatalf("put track_dto %s: %v", tid, err)
		}
	}
	playlistBody, _ := json.Marshal([]model.TrackDTO{
		{ID: "asset:" + asset.ID, Title: "Deleted Track"},
		{ID: "local-" + asset.ID, Title: "Deleted Legacy Track"},
		{ID: "asset:keep-me", Title: "Survivor Track"},
	})
	if _, err := st.PutDurableRecord(ctx, durableNamespacePlaylist, mainPlaylistID, string(playlistBody), 0); err != nil {
		t.Fatalf("put main playlist: %v", err)
	}
	col, err := st.CreateCollection(ctx, store.CreateCollectionParams{
		Name:     "Cleanup Playlist",
		Kind:     "playlist",
		OwnerKey: "anonymous:web:anonymous",
	})
	if err != nil {
		t.Fatalf("CreateCollection: %v", err)
	}
	if _, err := st.AddCollectionItems(ctx, col.ID, []string{"asset:" + asset.ID}, 1); err != nil {
		t.Fatalf("AddCollectionItems: %v", err)
	}
	if _, _, err := st.UpsertPlaybackProgress(ctx, store.PlaybackProgressRecord{
		TrackKey:        "asset:" + asset.ID,
		RawTrackID:      "asset:" + asset.ID,
		Source:          "local",
		SourceID:        asset.ID,
		Title:           asset.Title,
		PositionMS:      42000,
		DurationMS:      180000,
		ClientUpdatedAt: 1000,
		UpdatedAt:       1000,
	}); err != nil {
		t.Fatalf("UpsertPlaybackProgress: %v", err)
	}
	return asset, absPath, col.ID
}

func assertAssetRefsCleaned(t *testing.T, st *store.Store, assetID, absPath, colID string) {
	t.Helper()
	ctx := context.Background()
	if _, err := os.Stat(absPath); !os.IsNotExist(err) {
		t.Fatalf("expected physical file removed: %s (err=%v)", absPath, err)
	}
	if got, ok, err := st.GetAsset(ctx, assetID); err != nil || !ok || got.Status != "deleted" {
		t.Fatalf("expected asset soft-deleted, got ok=%v status=%q err=%v", ok, got.Status, err)
	}
	if _, found, err := st.GetPlaybackProgress(ctx, "asset:"+assetID); err != nil || found {
		t.Fatalf("expected playback_progress deleted for asset:%s, found=%v err=%v", assetID, found, err)
	}
	for _, tid := range []string{"asset:" + assetID, "local-" + assetID} {
		if _, ok, _ := st.GetDurableRecord(ctx, durableNamespaceFavorite, tid); ok {
			t.Fatalf("expected favorite %s deleted", tid)
		}
		if _, ok, _ := st.GetDurableRecord(ctx, "track_dto", tid); ok {
			t.Fatalf("expected track_dto %s deleted", tid)
		}
	}
	rec, ok, err := st.GetDurableRecord(ctx, durableNamespacePlaylist, mainPlaylistID)
	if err != nil || !ok {
		t.Fatalf("expected main playlist present, ok=%v err=%v", ok, err)
	}
	var list []model.TrackDTO
	if err := json.Unmarshal([]byte(rec.BodyJSON), &list); err != nil {
		t.Fatalf("decode main playlist: %v", err)
	}
	if len(list) != 1 || list[0].ID != "asset:keep-me" {
		t.Fatalf("expected only survivor in main playlist, got %+v", list)
	}
	if _, items, _, err := st.GetCollection(ctx, colID); err != nil || len(items) != 0 {
		t.Fatalf("expected collection refs cleaned, got items=%+v err=%v", items, err)
	}
}

func TestDeleteLibraryFileCleansPlaybackProgressAndRefs(t *testing.T) {
	srv, st, musicRoot := newTestServer(t, nil)
	ctx := context.Background()
	regRoot, rootRec, err := files.RegisterRoot(musicRoot, "root-1")
	if err != nil {
		t.Fatalf("RegisterRoot: %v", err)
	}
	if err := st.UpsertRoot(ctx, rootRec); err != nil {
		t.Fatalf("UpsertRoot: %v", err)
	}
	srv.deps.Files.UpdateRoots([]files.Root{regRoot})

	asset, absPath, colID := seedAssetWithAllRefs(t, st, regRoot.ID, regRoot.CaseMode, musicRoot, "Artist/single.wav")

	req := httptest.NewRequest(http.MethodDelete, "/api/files?path="+url.QueryEscape("asset:"+asset.ID), nil)
	req.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
	rec := httptest.NewRecorder()
	srv.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("DELETE /api/files failed: %d %s", rec.Code, rec.Body.String())
	}

	assertAssetRefsCleaned(t, st, asset.ID, absPath, colID)
}

func TestLegacyDeleteFileCleansAssetAndPlaybackProgress(t *testing.T) {
	srv, st, musicRoot := newTestServer(t, nil)
	ctx := context.Background()
	regRoot, rootRec, err := files.RegisterRoot(musicRoot, "root-1")
	if err != nil {
		t.Fatalf("RegisterRoot: %v", err)
	}
	if err := st.UpsertRoot(ctx, rootRec); err != nil {
		t.Fatalf("UpsertRoot: %v", err)
	}
	srv.deps.Files.UpdateRoots([]files.Root{regRoot})

	asset, absPath, colID := seedAssetWithAllRefs(t, st, regRoot.ID, regRoot.CaseMode, musicRoot, "LegacyDir/old.wav")

	targetURL := "/api/file?d=" + url.QueryEscape(musicRoot) + "&rel=" + url.QueryEscape("LegacyDir/old.wav")
	req := httptest.NewRequest(http.MethodDelete, targetURL, nil)
	req.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
	rec := httptest.NewRecorder()
	srv.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("DELETE /api/file failed: %d %s", rec.Code, rec.Body.String())
	}

	assertAssetRefsCleaned(t, st, asset.ID, absPath, colID)

	// Deleting an untracked audio file via legacy endpoint still succeeds cleanly.
	untrackedPath := filepath.Join(musicRoot, "untracked.wav")
	if err := os.WriteFile(untrackedPath, []byte("RIFF\x00\x00\x00\x00WAVEfmt "), 0o644); err != nil {
		t.Fatalf("write untracked: %v", err)
	}
	req2 := httptest.NewRequest(http.MethodDelete, "/api/file?d="+url.QueryEscape(musicRoot)+"&rel=untracked.wav", nil)
	req2.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
	rec2 := httptest.NewRecorder()
	srv.ServeHTTP(rec2, req2)
	if rec2.Code != http.StatusOK {
		t.Fatalf("DELETE untracked /api/file failed: %d %s", rec2.Code, rec2.Body.String())
	}
	if _, err := os.Stat(untrackedPath); !os.IsNotExist(err) {
		t.Fatalf("expected untracked file removed, statErr=%v", err)
	}
}

func TestLocalCoverSecurityHeadersEmbeddedAndSidecar(t *testing.T) {
	srv, _, musicRoot := newTestServer(t, nil)

	// 1. Sidecar PNG cover next to audio file.
	pngBytes := []byte{0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 1, 0, 0, 0, 1}
	sidecarAudio := filepath.Join(musicRoot, "sidecar.wav")
	if err := os.WriteFile(sidecarAudio, []byte("RIFF\x00\x00\x00\x00WAVEfmt "), 0o644); err != nil {
		t.Fatalf("write sidecar audio: %v", err)
	}
	if err := os.WriteFile(filepath.Join(musicRoot, "sidecar.png"), pngBytes, 0o644); err != nil {
		t.Fatalf("write sidecar png: %v", err)
	}
	recSidecar := httptest.NewRecorder()
	srv.ServeHTTP(recSidecar, httptest.NewRequest(http.MethodGet, "/api/files/cover?path=sidecar.wav", nil))
	if recSidecar.Code != http.StatusOK {
		t.Fatalf("sidecar cover status=%d body=%s", recSidecar.Code, recSidecar.Body.String())
	}
	if got := recSidecar.Header().Get("X-Content-Type-Options"); got != "nosniff" {
		t.Fatalf("sidecar cover missing nosniff header, got %q", got)
	}
	if got := recSidecar.Header().Get("Content-Security-Policy"); got != "default-src 'none'" {
		t.Fatalf("sidecar cover missing CSP header, got %q", got)
	}
	if got := recSidecar.Header().Get("Content-Type"); got != "image/png" {
		t.Fatalf("sidecar cover Content-Type=%q, want image/png", got)
	}

	// 2. Embedded JPEG cover inside MP3 ID3v2.3 APIC frame.
	jpgBytes := []byte{0xff, 0xd8, 0xff, 0xe0, 0, 16, 'J', 'F', 'I', 'F', 0, 1, 1, 0, 0, 1, 0xff, 0xd9}
	var apic bytes.Buffer
	apic.WriteByte(0)
	apic.WriteString("image/jpeg")
	apic.WriteByte(0)
	apic.WriteByte(3)
	apic.WriteString("Cover")
	apic.WriteByte(0)
	apic.Write(jpgBytes)
	var id3Frame bytes.Buffer
	id3Frame.WriteString("APIC")
	_ = binary.Write(&id3Frame, binary.BigEndian, uint32(apic.Len()))
	id3Frame.Write([]byte{0, 0})
	id3Frame.Write(apic.Bytes())
	n := id3Frame.Len()
	synchsafe := [4]byte{byte((n >> 21) & 0x7f), byte((n >> 14) & 0x7f), byte((n >> 7) & 0x7f), byte(n & 0x7f)}
	var mp3Buf bytes.Buffer
	mp3Buf.WriteString("ID3")
	mp3Buf.Write([]byte{3, 0, 0})
	mp3Buf.Write(synchsafe[:])
	mp3Buf.Write(id3Frame.Bytes())

	embAudio := filepath.Join(musicRoot, "embedded.mp3")
	if err := os.WriteFile(embAudio, mp3Buf.Bytes(), 0o644); err != nil {
		t.Fatalf("write embedded mp3: %v", err)
	}
	recEmb := httptest.NewRecorder()
	srv.ServeHTTP(recEmb, httptest.NewRequest(http.MethodGet, "/api/files/cover?path=embedded.mp3", nil))
	if recEmb.Code != http.StatusOK {
		t.Fatalf("embedded cover status=%d body=%s", recEmb.Code, recEmb.Body.String())
	}
	if got := recEmb.Header().Get("X-Content-Type-Options"); got != "nosniff" {
		t.Fatalf("embedded cover missing nosniff header, got %q", got)
	}
	if got := recEmb.Header().Get("Content-Security-Policy"); got != "default-src 'none'" {
		t.Fatalf("embedded cover missing CSP header, got %q", got)
	}
	if got := recEmb.Header().Get("Content-Type"); got != "image/jpeg" {
		t.Fatalf("embedded cover Content-Type=%q, want image/jpeg", got)
	}
}
