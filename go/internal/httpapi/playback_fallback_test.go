package httpapi

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"

	"github.com/agonie0v0/melokeep/internal/auth"
	"github.com/agonie0v0/melokeep/internal/config"
	"github.com/agonie0v0/melokeep/internal/model"
	"github.com/agonie0v0/melokeep/internal/provider"
	"github.com/agonie0v0/melokeep/internal/store"
)

func seedFallbackTestTrack(t *testing.T, st *store.Store, sid, source, rootSource, sourceID, title, artist string) {
	t.Helper()
	ctx := context.Background()
	trID, err := st.UpsertProviderTrack(ctx, store.ProviderTrackRecord{
		Source:     source,
		Locator:    sourceID,
		RootSource: rootSource,
		Title:      title,
		Artist:     artist,
		Album:      "测试专辑",
		DurationMS: 240000,
	}, []model.MediaVariant{{
		VariantID:    "orig-v1",
		Label:        "MP3 320k",
		Codec:        "mp3",
		Availability: "resolved",
	}})
	if err != nil {
		t.Fatalf("UpsertProviderTrack: %v", err)
	}
	if err := st.PutPublicRef(ctx, model.PublicRef{
		PublicID: sid,
		Kind:     "candidate",
		TargetID: trID,
		Source:   source,
		SourceID: sourceID,
	}, ""); err != nil {
		t.Fatalf("PutPublicRef: %v", err)
	}
}

func TestPlaybackCrossSourceFallbackAndStreamEffectiveSource(t *testing.T) {
	audioPayload := []byte("ID3-BACKUP-SOURCE-AUDIO-BYTES-0123456789")
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "audio/mpeg")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(audioPayload)
	}))
	defer upstream.Close()

	var backupProxyHits atomic.Int32
	backupProxy := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		backupProxyHits.Add(1)
		req, err := http.NewRequestWithContext(r.Context(), r.Method, r.URL.String(), nil)
		if err != nil {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			w.WriteHeader(http.StatusBadGateway)
			return
		}
		defer resp.Body.Close()
		for k, vv := range resp.Header {
			for _, v := range vv {
				w.Header().Add(k, v)
			}
		}
		w.WriteHeader(resp.StatusCode)
		_, _ = io.Copy(w, resp.Body)
	}))
	defer backupProxy.Close()

	var primaryResolveCalls atomic.Int32
	primaryProv := &stubProvider{
		id:         "PrimarySrc",
		engineName: "PrimarySrc",
		resolveFn: func(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error) {
			primaryResolveCalls.Add(1)
			return nil, errors.New("primary source offline")
		},
	}
	backupProv := &stubProvider{
		id:         "BackupSrc",
		engineName: "BackupSrc",
		searchFn: func(ctx context.Context, opts model.SearchOptions, emit func(model.ProviderTrack) error) (model.SearchSummary, error) {
			_ = emit(model.ProviderTrack{
				Source:     "BackupSrc",
				RootSource: "BackupSrc",
				SourceID:   "bk-101",
				Title:      "夜曲",
				Artist:     "周杰伦",
				Album:      "十一月的萧邦",
				Duration:   226,
			})
			return model.SearchSummary{Count: 1}, nil
		},
		resolveFn: func(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error) {
			br := 999
			sz := int64(28 * 1024 * 1024)
			return []model.ResolvedMedia{{
				VariantID: "bk-flac",
				URL:       upstream.URL + "/backup.flac",
				Codec:     "flac",
				Bitrate:   &br,
				SizeBytes: &sz,
				Variant: model.MediaVariant{
					VariantID:    "bk-flac",
					Label:        "FLAC 无损",
					Codec:        "flac",
					Bitrate:      &br,
					Lossless:     true,
					Availability: "verified",
					Evidence:     "resolved",
					SizeBytes:    &sz,
				},
			}}, nil
		},
	}

	srv, st, _ := newTestServer(t, func(d *Dependencies, _ string) {
		reg, err := provider.NewRegistry([]provider.Entry{
			{
				Provider: primaryProv,
				Meta:     provider.Metadata{Label: "主音源", Category: "综合"},
			},
			{
				Provider: backupProv,
				Meta:     provider.Metadata{Label: "备用中文音源", Category: "综合"},
			},
		})
		if err != nil {
			t.Fatalf("NewRegistry: %v", err)
		}
		d.Providers = reg
		rt := config.DefaultRuntimeConfig()
		rt.Sources = []string{"PrimarySrc", "BackupSrc"}
		rt.SourceSettings = map[string]model.SourceSettingDTO{
			// Unreachable proxy on PrimarySrc ensures handleStream would fail if it did not switch to EffectiveSource.
			"PrimarySrc": {Proxy: "http://127.0.0.1:1"},
			"BackupSrc":  {Proxy: backupProxy.URL},
		}
		d.InitialSnapshot = config.NewSnapshot(rt, d.Budgets)
	})

	sid := "fb-track-1"
	seedFallbackTestTrack(t, st, sid, "PrimarySrc", "PrimarySrc", "prim-1", "夜曲", "周杰伦")

	// 1. POST /api/tracks/{sid}/playback triggers fallback -> returns ready DTO with BackupSrc metadata.
	pbReq := httptest.NewRequest(http.MethodPost, "/api/tracks/"+sid+"/playback", nil)
	pbReq.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
	pbRec := httptest.NewRecorder()
	srv.ServeHTTP(pbRec, pbReq)
	if pbRec.Code != http.StatusOK {
		t.Fatalf("POST /playback failed: status=%d body=%s", pbRec.Code, pbRec.Body.String())
	}

	var dto model.TrackDTO
	if err := json.Unmarshal(pbRec.Body.Bytes(), &dto); err != nil {
		t.Fatalf("decode TrackDTO: %v", err)
	}
	if dto.ID != sid {
		t.Fatalf("expected dto.ID=%q preserved, got %q", sid, dto.ID)
	}
	if dto.Source != "BackupSrc" || dto.RootSource != "BackupSrc" {
		t.Fatalf("expected fallback source BackupSrc, got source=%q root=%q", dto.Source, dto.RootSource)
	}
	if dto.Playback.State != "ready" || dto.Playback.URL == nil || *dto.Playback.URL != "/api/stream/"+sid {
		t.Fatalf("unexpected playback DTO: %+v", dto.Playback)
	}
	wantDetail := "原音源不可用，已自动切换至 备用中文音源"
	if dto.Playback.Detail == nil || *dto.Playback.Detail != wantDetail {
		t.Fatalf("expected detail %q, got %v", wantDetail, dto.Playback.Detail)
	}
	if len(dto.Qualities) == 0 || dto.Qualities[0].Codec != "flac" || dto.SizeBytes == nil || *dto.SizeBytes != 28*1024*1024 {
		t.Fatalf("expected updated qualities and size_bytes from fallback, got qualities=%+v size=%v", dto.Qualities, dto.SizeBytes)
	}

	// Verify fallback switch log was pushed.
	foundLog := false
	for _, lg := range srv.deps.Logs.List() {
		if strings.Contains(lg.Message, "自动兜底切换音源：《夜曲》 PrimarySrc -> BackupSrc") {
			foundLog = true
			break
		}
	}
	if !foundLog {
		t.Fatalf("expected fallback log entry, got logs=%+v", srv.deps.Logs.List())
	}

	// 2. GET /api/stream/{sid} uses cached fallback + EffectiveSource (BackupSrc) proxy!
	stReq := httptest.NewRequest(http.MethodGet, "/api/stream/"+sid, nil)
	stRec := httptest.NewRecorder()
	srv.ServeHTTP(stRec, stReq)
	if stRec.Code != http.StatusOK || !bytes.Equal(stRec.Body.Bytes(), audioPayload) {
		t.Fatalf("GET /api/stream failed: status=%d body=%q", stRec.Code, stRec.Body.String())
	}
	if backupProxyHits.Load() < 1 {
		t.Fatalf("expected stream proxy to route via EffectiveSource BackupSrc proxy, hits=%d", backupProxyHits.Load())
	}

	// 3. Direct GET /api/stream/{sid} without prior /playback (different track) also triggers fallback cleanly.
	sidDirect := "fb-track-direct"
	seedFallbackTestTrack(t, st, sidDirect, "PrimarySrc", "PrimarySrc", "prim-direct", "夜曲", "周杰伦")
	directReq := httptest.NewRequest(http.MethodGet, "/api/stream/"+sidDirect, nil)
	directRec := httptest.NewRecorder()
	srv.ServeHTTP(directRec, directReq)
	if directRec.Code != http.StatusOK || !bytes.Equal(directRec.Body.Bytes(), audioPayload) {
		t.Fatalf("direct GET /api/stream fallback failed: status=%d body=%q", directRec.Code, directRec.Body.String())
	}
}

func TestPlaybackFallbackRejectsArtistMismatch(t *testing.T) {
	primaryProv := &stubProvider{
		id:         "PrimarySrc",
		engineName: "PrimarySrc",
		resolveFn: func(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error) {
			return nil, model.NewError(model.ErrUnavailable, http.StatusBadGateway, "primary failed")
		},
	}
	wrongArtistProv := &stubProvider{
		id:         "BackupSrc",
		engineName: "BackupSrc",
		searchFn: func(ctx context.Context, opts model.SearchOptions, emit func(model.ProviderTrack) error) (model.SearchSummary, error) {
			// Same title "错过", wrong artist "陈楚生" (expected "六哲") -> must be rejected!
			_ = emit(model.ProviderTrack{
				Source:     "BackupSrc",
				RootSource: "BackupSrc",
				SourceID:   "wrong-artist-1",
				Title:      "错过",
				Artist:     "陈楚生",
				Duration:   250,
				Variants:   []model.MediaVariant{{VariantID: "v1", Lossless: true}},
			})
			return model.SearchSummary{Count: 1}, nil
		},
		resolveFn: func(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error) {
			t.Fatalf("unexpected Resolve call for rejected artist mismatch candidate")
			return nil, nil
		},
	}

	srv, st, _ := newTestServer(t, func(d *Dependencies, _ string) {
		reg, err := provider.NewRegistry([]provider.Entry{
			{Provider: primaryProv, Meta: provider.Metadata{Label: "主音源"}},
			{Provider: wrongArtistProv, Meta: provider.Metadata{Label: "备用音源"}},
		})
		if err != nil {
			t.Fatalf("NewRegistry: %v", err)
		}
		d.Providers = reg
		rt := config.DefaultRuntimeConfig()
		rt.Sources = []string{"PrimarySrc", "BackupSrc"}
		d.InitialSnapshot = config.NewSnapshot(rt, d.Budgets)
	})

	sid := "mismatch-track-1"
	seedFallbackTestTrack(t, st, sid, "PrimarySrc", "PrimarySrc", "prim-miss", "错过", "六哲")

	pbReq := httptest.NewRequest(http.MethodPost, "/api/tracks/"+sid+"/playback", nil)
	pbReq.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
	pbRec := httptest.NewRecorder()
	srv.ServeHTTP(pbRec, pbReq)
	if pbRec.Code == http.StatusOK {
		t.Fatalf("expected /playback to fail when only mismatched artist exists, got 200: %s", pbRec.Body.String())
	}

	stReq := httptest.NewRequest(http.MethodGet, "/api/stream/"+sid, nil)
	stRec := httptest.NewRecorder()
	srv.ServeHTTP(stRec, stReq)
	if stRec.Code == http.StatusOK {
		t.Fatalf("expected /stream to fail when only mismatched artist exists, got 200")
	}
}

func TestTrackVersionsDoesNotImplicitlyFallback(t *testing.T) {
	var backupSearchCalls atomic.Int32
	primaryProv := &stubProvider{
		id:         "PrimarySrc",
		engineName: "PrimarySrc",
		resolveFn: func(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error) {
			return nil, model.NewError(model.ErrUnavailable, http.StatusBadGateway, "primary source down")
		},
	}
	backupProv := &stubProvider{
		id:         "BackupSrc",
		engineName: "BackupSrc",
		searchFn: func(ctx context.Context, opts model.SearchOptions, emit func(model.ProviderTrack) error) (model.SearchSummary, error) {
			backupSearchCalls.Add(1)
			_ = emit(model.ProviderTrack{
				Source:     "BackupSrc",
				RootSource: "BackupSrc",
				SourceID:   "bk-1",
				Title:      "晴天",
				Artist:     "周杰伦",
				Duration:   269,
			})
			return model.SearchSummary{Count: 1}, nil
		},
		resolveFn: func(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error) {
			return []model.ResolvedMedia{{VariantID: "v1", URL: "https://cdn.example.com/qingtian.mp3", Codec: "mp3"}}, nil
		},
	}

	srv, st, _ := newTestServer(t, func(d *Dependencies, _ string) {
		reg, err := provider.NewRegistry([]provider.Entry{
			{Provider: primaryProv, Meta: provider.Metadata{Label: "主音源"}},
			{Provider: backupProv, Meta: provider.Metadata{Label: "备用音源"}},
		})
		if err != nil {
			t.Fatalf("NewRegistry: %v", err)
		}
		d.Providers = reg
		rt := config.DefaultRuntimeConfig()
		rt.Sources = []string{"PrimarySrc", "BackupSrc"}
		d.InitialSnapshot = config.NewSnapshot(rt, d.Budgets)
	})

	sid := "versions-no-fallback"
	seedFallbackTestTrack(t, st, sid, "PrimarySrc", "PrimarySrc", "prim-ver", "晴天", "周杰伦")

	// First call /playback so fallback gets cached in resolveCache.
	pbReq := httptest.NewRequest(http.MethodPost, "/api/tracks/"+sid+"/playback", nil)
	pbReq.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
	pbRec := httptest.NewRecorder()
	srv.ServeHTTP(pbRec, pbReq)
	if pbRec.Code != http.StatusOK {
		t.Fatalf("expected /playback fallback 200, got %d %s", pbRec.Code, pbRec.Body.String())
	}

	callsBeforeVersions := backupSearchCalls.Load()

	// POST /api/tracks/{sid}/versions (refresh=true) must strictly hit PrimarySrc and NOT return fallback or query BackupSrc.
	verReq := httptest.NewRequest(http.MethodPost, "/api/tracks/"+sid+"/versions", nil)
	verReq.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
	verRec := httptest.NewRecorder()
	srv.ServeHTTP(verRec, verReq)
	if verRec.Code == http.StatusOK {
		t.Fatalf("expected /versions to fail without implicit fallback, got 200: %s", verRec.Body.String())
	}
	if backupSearchCalls.Load() != callsBeforeVersions {
		t.Fatalf("expected /versions not to trigger cross-source search, before=%d after=%d", callsBeforeVersions, backupSearchCalls.Load())
	}
}

func TestPlaybackFallbackPrioritizesLocalLibraryAsset(t *testing.T) {
	var backupSearchCalls atomic.Int32
	primaryProv := &stubProvider{
		id:         "PrimarySrc",
		engineName: "PrimarySrc",
		resolveFn: func(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error) {
			return nil, model.NewError(model.ErrUnavailable, http.StatusBadGateway, "primary offline")
		},
	}
	backupProv := &stubProvider{
		id:         "BackupSrc",
		engineName: "BackupSrc",
		searchFn: func(ctx context.Context, opts model.SearchOptions, emit func(model.ProviderTrack) error) (model.SearchSummary, error) {
			backupSearchCalls.Add(1)
			return model.SearchSummary{}, nil
		},
	}

	srv, st, musicRoot := newTestServer(t, func(d *Dependencies, _ string) {
		reg, err := provider.NewRegistry([]provider.Entry{
			{Provider: primaryProv, Meta: provider.Metadata{Label: "主音源"}},
			{Provider: backupProv, Meta: provider.Metadata{Label: "备用音源"}},
		})
		if err != nil {
			t.Fatalf("NewRegistry: %v", err)
		}
		d.Providers = reg
		rt := config.DefaultRuntimeConfig()
		rt.Sources = []string{"PrimarySrc", "BackupSrc"}
		d.InitialSnapshot = config.NewSnapshot(rt, d.Budgets)
	})

	localAudioBytes := []byte("fLaC-LOCAL-LIBRARY-FALLBACK-AUDIO-CONTENT")
	localRel := "jay/yequ.flac"
	localAbs := filepath.Join(musicRoot, filepath.FromSlash(localRel))
	if err := os.MkdirAll(filepath.Dir(localAbs), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(localAbs, localAudioBytes, 0o644); err != nil {
		t.Fatal(err)
	}
	if _, err := st.UpsertAsset(context.Background(), store.AssetRecord{
		RootID:   "root-1",
		RelPath:  localRel,
		Size:     int64(len(localAudioBytes)),
		MTimeNS:  1000,
		Title:    "夜曲",
		Artist:   "周杰伦",
		Album:    "十一月的萧邦",
		Editable: true,
	}, 0, true); err != nil {
		t.Fatalf("UpsertAsset: %v", err)
	}

	sid := "local-fb-1"
	seedFallbackTestTrack(t, st, sid, "PrimarySrc", "PrimarySrc", "prim-loc", "夜曲", "周杰伦")

	pbReq := httptest.NewRequest(http.MethodPost, "/api/tracks/"+sid+"/playback", nil)
	pbReq.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
	pbRec := httptest.NewRecorder()
	srv.ServeHTTP(pbRec, pbReq)
	if pbRec.Code != http.StatusOK {
		t.Fatalf("expected /playback local fallback 200, got %d %s", pbRec.Code, pbRec.Body.String())
	}

	var dto model.TrackDTO
	if err := json.Unmarshal(pbRec.Body.Bytes(), &dto); err != nil {
		t.Fatalf("decode TrackDTO: %v", err)
	}
	if dto.ID != sid || dto.Source != "local" {
		t.Fatalf("expected id=%q source=local, got id=%q source=%q", sid, dto.ID, dto.Source)
	}
	if dto.Playback.State != "ready" || dto.Playback.URL == nil || *dto.Playback.URL != "/api/stream/"+sid {
		t.Fatalf("unexpected playback DTO: %+v", dto.Playback)
	}
	wantDetail := "原音源不可用，已自动切换至本地曲库播放"
	if dto.Playback.Detail == nil || *dto.Playback.Detail != wantDetail {
		t.Fatalf("expected detail %q, got %v", wantDetail, dto.Playback.Detail)
	}
	if backupSearchCalls.Load() != 0 {
		t.Fatalf("expected local library fallback to run BEFORE cross-source search, got search calls=%d", backupSearchCalls.Load())
	}

	// Stream endpoint serves the local file bytes directly!
	stReq := httptest.NewRequest(http.MethodGet, "/api/stream/"+sid, nil)
	stRec := httptest.NewRecorder()
	srv.ServeHTTP(stRec, stReq)
	if stRec.Code != http.StatusOK || !bytes.Equal(stRec.Body.Bytes(), localAudioBytes) {
		t.Fatalf("GET /api/stream local fallback failed: code=%d body=%q", stRec.Code, stRec.Body.String())
	}
}

func TestPlaybackCrossSourceFallbackPrefersFullOverPreviewAndHandlesEmptyResolve(t *testing.T) {
	primaryProv := &stubProvider{
		id:         "PrimarySrc",
		engineName: "PrimarySrc",
		resolveFn: func(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error) {
			// Primary returns nil error but no valid HTTP URL -> must still trigger fallback.
			return []model.ResolvedMedia{{VariantID: "empty", URL: ""}}, nil
		},
	}
	previewProv := &stubProvider{
		id:         "PreviewSrc",
		engineName: "PreviewSrc",
		searchFn: func(ctx context.Context, opts model.SearchOptions, emit func(model.ProviderTrack) error) (model.SearchSummary, error) {
			cov := "https://img.example.com/c.jpg"
			_ = emit(model.ProviderTrack{
				Source:     "PreviewSrc",
				RootSource: "PreviewSrc",
				SourceID:   "pv-1",
				Title:      "稻香",
				Artist:     "周杰伦",
				Cover:      &cov,
				Duration:   223,
				Variants:   []model.MediaVariant{{VariantID: "v-pv", Lossless: true}},
			})
			return model.SearchSummary{Count: 1}, nil
		},
		resolveFn: func(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error) {
			return []model.ResolvedMedia{{
				VariantID:   "v-pv",
				URL:         "https://cdn.example.com/preview-30s.mp3",
				Codec:       "mp3",
				PreviewOnly: true,
				Variant:     model.MediaVariant{VariantID: "v-pv", Codec: "mp3", PreviewOnly: true},
			}}, nil
		},
	}
	fullProv := &stubProvider{
		id:         "FullSrc",
		engineName: "FullSrc",
		searchFn: func(ctx context.Context, opts model.SearchOptions, emit func(model.ProviderTrack) error) (model.SearchSummary, error) {
			_ = emit(model.ProviderTrack{
				Source:     "FullSrc",
				RootSource: "FullSrc",
				SourceID:   "fl-1",
				Title:      "稻香 (Live)",
				Artist:     "周杰伦",
				Duration:   225,
			})
			return model.SearchSummary{Count: 1}, nil
		},
		resolveFn: func(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error) {
			return []model.ResolvedMedia{{
				VariantID:   "v-fl",
				URL:         "https://cdn.example.com/full.flac",
				Codec:       "flac",
				PreviewOnly: false,
				Variant:     model.MediaVariant{VariantID: "v-fl", Codec: "flac", Lossless: true},
			}}, nil
		},
	}

	srv, st, _ := newTestServer(t, func(d *Dependencies, _ string) {
		reg, err := provider.NewRegistry([]provider.Entry{
			{Provider: primaryProv, Meta: provider.Metadata{Label: "主音源"}},
			{Provider: previewProv, Meta: provider.Metadata{Label: "试听源"}},
			{Provider: fullProv, Meta: provider.Metadata{Label: "完整源"}},
		})
		if err != nil {
			t.Fatalf("NewRegistry: %v", err)
		}
		d.Providers = reg
		rt := config.DefaultRuntimeConfig()
		rt.Sources = []string{"PrimarySrc", "PreviewSrc", "FullSrc"}
		d.InitialSnapshot = config.NewSnapshot(rt, d.Budgets)
	})

	sid := "empty-resolve-full-pref"
	seedFallbackTestTrack(t, st, sid, "PrimarySrc", "PrimarySrc", "prim-empty", "稻香", "周杰伦")

	pbReq := httptest.NewRequest(http.MethodPost, "/api/tracks/"+sid+"/playback", nil)
	pbReq.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
	pbRec := httptest.NewRecorder()
	srv.ServeHTTP(pbRec, pbReq)
	if pbRec.Code != http.StatusOK {
		t.Fatalf("expected /playback fallback 200, got %d %s", pbRec.Code, pbRec.Body.String())
	}

	var dto model.TrackDTO
	if err := json.Unmarshal(pbRec.Body.Bytes(), &dto); err != nil {
		t.Fatalf("decode TrackDTO: %v", err)
	}
	if dto.Source != "FullSrc" || dto.Playback.PreviewOnly {
		t.Fatalf("expected full version from FullSrc preferred over preview, got source=%q preview=%v", dto.Source, dto.Playback.PreviewOnly)
	}
	wantDetail := "原音源不可用，已自动切换至 完整源"
	if dto.Playback.Detail == nil || *dto.Playback.Detail != wantDetail {
		t.Fatalf("expected detail %q, got %v", wantDetail, dto.Playback.Detail)
	}
}
