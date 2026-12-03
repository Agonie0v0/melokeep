package app

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/agonie0v0/melokeep/internal/files"
	"github.com/agonie0v0/melokeep/internal/model"
	"github.com/agonie0v0/melokeep/internal/navidrome"
	"github.com/agonie0v0/melokeep/internal/store"
	"github.com/agonie0v0/melokeep/internal/transport"
)

func TestNavidromeDeleteSongCleansProgressPlaylistAndCollections(t *testing.T) {
	ctx := context.Background()
	tmp := t.TempDir()
	st, err := store.Open(ctx, store.Options{Path: store.DefaultDBPath(filepath.Join(tmp, "data"))})
	if err != nil {
		t.Fatalf("store.Open: %v", err)
	}
	t.Cleanup(func() { _ = st.Close() })

	musicRoot := filepath.Join(tmp, "music")
	songDir := filepath.Join(musicRoot, "Artist")
	if err := os.MkdirAll(songDir, 0o755); err != nil {
		t.Fatalf("mkdir songDir: %v", err)
	}
	songPath := filepath.Join(songDir, "track.wav")
	songBytes := []byte("RIFF\x00\x00\x00\x00WAVEfmt ")
	if err := os.WriteFile(songPath, songBytes, 0o644); err != nil {
		t.Fatalf("write song: %v", err)
	}

	regRoot, rootRec, err := files.RegisterRoot(musicRoot, "root-nav")
	if err != nil {
		t.Fatalf("RegisterRoot: %v", err)
	}
	if err := st.UpsertRoot(ctx, rootRec); err != nil {
		t.Fatalf("UpsertRoot: %v", err)
	}
	coord := files.NewCoordinator(st, files.NewAssetLockManager(2*time.Second), []files.Root{regRoot})

	asset, err := st.UpsertAsset(ctx, store.AssetRecord{
		RootID:   regRoot.ID,
		RelPath:  "Artist/track.wav",
		PathKey:  files.ComputePathKey(regRoot.CaseMode, "Artist/track.wav"),
		Folder:   "Artist",
		Name:     "track.wav",
		Status:   "active",
		Editable: true,
		Size:     int64(len(songBytes)),
		Title:    "Shared Song",
	}, 0, true)
	if err != nil {
		t.Fatalf("UpsertAsset: %v", err)
	}

	const navSongID = "song-42"
	const survivorNavID = "other-99"

	// Mock Subsonic Navidrome server serving getSong and startScan.
	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		switch r.URL.Path {
		case "/rest/getSong.view":
			_ = json.NewEncoder(w).Encode(map[string]any{
				"subsonic-response": map[string]any{
					"status": "ok",
					"song": map[string]any{
						"id":     navSongID,
						"title":  "Shared Song",
						"artist": "Artist",
						"path":   "/remote-music/Artist/track.wav",
						"size":   len(songBytes),
						"suffix": "wav",
					},
				},
			})
		case "/rest/startScan.view":
			_ = json.NewEncoder(w).Encode(map[string]any{
				"subsonic-response": map[string]any{
					"status":     "ok",
					"scanStatus": map[string]any{"scanning": true, "count": 1},
				},
			})
		default:
			http.NotFound(w, r)
		}
	}))
	t.Cleanup(ts.Close)

	pool := transport.NewPool(transport.WithAllowTestLoopback(true))
	navClient, err := navidrome.NewClient(pool, st, navidrome.Settings{
		Enabled:         true,
		URL:             ts.URL,
		Username:        "admin",
		Password:        "secret",
		DeleteEnabled:   true,
		MusicRoot:       regRoot.CanonicalPath,
		ServerMusicRoot: "/remote-music",
	}, nil)
	if err != nil {
		t.Fatalf("navidrome.NewClient: %v", err)
	}

	// Seed favorites, track_dto, playback_progress, main playlist, and collections.
	for _, tid := range []string{"navidrome-" + navSongID, "asset:" + asset.ID, "local-" + asset.ID} {
		if _, err := st.PutDurableRecord(ctx, "favorite", tid, `{"id":"`+tid+`"}`, 0); err != nil {
			t.Fatalf("put favorite %s: %v", tid, err)
		}
		if _, err := st.PutDurableRecord(ctx, "track_dto", tid, `{"id":"`+tid+`"}`, 0); err != nil {
			t.Fatalf("put track_dto %s: %v", tid, err)
		}
	}
	for _, rec := range []store.PlaybackProgressRecord{
		{TrackKey: "navidrome:" + navSongID, RawTrackID: "navidrome-" + navSongID, Source: "navidrome", SourceID: navSongID, PositionMS: 25000, DurationMS: 180000, ClientUpdatedAt: 1000, UpdatedAt: 1000},
		{TrackKey: "asset:" + asset.ID, RawTrackID: "asset:" + asset.ID, Source: "local", SourceID: asset.ID, PositionMS: 25000, DurationMS: 180000, ClientUpdatedAt: 1000, UpdatedAt: 1000},
		{TrackKey: "navidrome:" + survivorNavID, RawTrackID: "navidrome-" + survivorNavID, Source: "navidrome", SourceID: survivorNavID, PositionMS: 50000, DurationMS: 240000, ClientUpdatedAt: 1000, UpdatedAt: 1000},
	} {
		if _, _, err := st.UpsertPlaybackProgress(ctx, rec); err != nil {
			t.Fatalf("UpsertPlaybackProgress(%s): %v", rec.TrackKey, err)
		}
	}
	mainBody, _ := json.Marshal([]model.TrackDTO{
		{ID: "navidrome-" + navSongID, Title: "Nav Target"},
		{ID: "asset:" + asset.ID, Title: "Asset Target"},
		{ID: "local-" + asset.ID, Title: "Local Target"},
		{ID: "navidrome-" + survivorNavID, Title: "Survivor"},
	})
	if _, err := st.PutDurableRecord(ctx, "playlist", "main", string(mainBody), 0); err != nil {
		t.Fatalf("put main playlist: %v", err)
	}
	col, err := st.CreateCollection(ctx, store.CreateCollectionParams{
		Name:     "Nav Cleanup Col",
		Kind:     "playlist",
		OwnerKey: "web_admin:admin",
	})
	if err != nil {
		t.Fatalf("CreateCollection: %v", err)
	}
	for _, ref := range []model.PublicRef{
		{PublicID: "navidrome-" + navSongID, Kind: "navidrome", TargetID: navSongID, Source: "navidrome", SourceID: navSongID},
		{PublicID: "asset:" + asset.ID, Kind: "asset", TargetID: asset.ID, Source: "local", SourceID: asset.ID},
		{PublicID: "local-" + asset.ID, Kind: "asset", TargetID: asset.ID, Source: "local", SourceID: asset.ID},
		{PublicID: "navidrome-" + survivorNavID, Kind: "navidrome", TargetID: survivorNavID, Source: "navidrome", SourceID: survivorNavID},
	} {
		if err := st.PutPublicRef(ctx, ref, ""); err != nil {
			t.Fatalf("PutPublicRef(%s): %v", ref.PublicID, err)
		}
	}
	if _, err := st.AddCollectionItems(ctx, col.ID, []string{
		"navidrome-" + navSongID,
		"asset:" + asset.ID,
		"local-" + asset.ID,
		"navidrome-" + survivorNavID,
	}, 1); err != nil {
		t.Fatalf("AddCollectionItems: %v", err)
	}

	gw := &navidromeGatewayAdapter{
		client: navClient,
		app: &App{
			Store: st,
			Files: coord,
		},
	}

	preview, err := gw.DeletePreview(ctx, navSongID)
	if err != nil {
		t.Fatalf("DeletePreview: %v", err)
	}
	rev, _ := preview["revision"].(string)
	if rev == "" {
		t.Fatalf("expected non-empty delete revision: %+v", preview)
	}

	res, err := gw.DeleteSong(ctx, navSongID, rev)
	if err != nil {
		t.Fatalf("DeleteSong: %v", err)
	}
	if res["deleted"] != true {
		t.Fatalf("expected deleted=true, got %+v", res)
	}

	// Physical file & asset soft-deleted.
	if _, err := os.Stat(songPath); !os.IsNotExist(err) {
		t.Fatalf("expected song file removed, statErr=%v", err)
	}
	if gotA, ok, _ := st.GetAsset(ctx, asset.ID); !ok || gotA.Status != "deleted" {
		t.Fatalf("expected asset soft-deleted, got ok=%v status=%q", ok, gotA.Status)
	}

	// Both navidrome:<ident> and asset:<assetID> playback_progress records removed; survivor preserved.
	if _, found, err := st.GetPlaybackProgress(ctx, "navidrome:"+navSongID); err != nil || found {
		t.Fatalf("expected navidrome:%s playback_progress deleted, found=%v err=%v", navSongID, found, err)
	}
	if _, found, err := st.GetPlaybackProgress(ctx, "asset:"+asset.ID); err != nil || found {
		t.Fatalf("expected asset:%s playback_progress deleted, found=%v err=%v", asset.ID, found, err)
	}
	if _, found, err := st.GetPlaybackProgress(ctx, "navidrome:"+survivorNavID); err != nil || !found {
		t.Fatalf("expected survivor playback_progress preserved, found=%v err=%v", found, err)
	}

	// Favorites & track_dto removed.
	for _, tid := range []string{"navidrome-" + navSongID, "asset:" + asset.ID, "local-" + asset.ID} {
		if _, ok, _ := st.GetDurableRecord(ctx, "favorite", tid); ok {
			t.Fatalf("expected favorite %s deleted", tid)
		}
		if _, ok, _ := st.GetDurableRecord(ctx, "track_dto", tid); ok {
			t.Fatalf("expected track_dto %s deleted", tid)
		}
	}

	// Main playlist cleaned; survivor preserved.
	mainRec, ok, err := st.GetDurableRecord(ctx, "playlist", "main")
	if err != nil || !ok {
		t.Fatalf("expected main playlist present: ok=%v err=%v", ok, err)
	}
	var mainList []model.TrackDTO
	if err := json.Unmarshal([]byte(mainRec.BodyJSON), &mainList); err != nil {
		t.Fatalf("decode main playlist: %v", err)
	}
	if len(mainList) != 1 || mainList[0].ID != "navidrome-"+survivorNavID {
		t.Fatalf("expected only survivor in main playlist, got %+v", mainList)
	}

	// Collection refs cleaned and compacted; survivor preserved.
	_, colItems, ok, err := st.GetCollection(ctx, col.ID)
	if err != nil || !ok {
		t.Fatalf("GetCollection: ok=%v err=%v", ok, err)
	}
	if len(colItems) != 1 || colItems[0].PublicID != "navidrome-"+survivorNavID || colItems[0].Position != 0 {
		t.Fatalf("expected only survivor compacted at position 0, got %+v", colItems)
	}
}
