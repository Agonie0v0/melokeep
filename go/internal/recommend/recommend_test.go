package recommend

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/agonie0v0/melokeep/internal/config"
	"github.com/agonie0v0/melokeep/internal/model"
	"github.com/agonie0v0/melokeep/internal/navidrome"
	"github.com/agonie0v0/melokeep/internal/store"
	"github.com/agonie0v0/melokeep/internal/transport"
)

type fakeAI struct {
	mu         sync.Mutex
	configured bool
	calls      int
	replyFn    func(callIdx int, sys, user string) (string, error)
}

func (f *fakeAI) DirectComplete(ctx context.Context, systemPromptText, userPromptText string) (string, bool, error) {
	f.mu.Lock()
	f.calls++
	idx := f.calls
	configured := f.configured
	fn := f.replyFn
	f.mu.Unlock()
	if !configured {
		return "", false, nil
	}
	if fn == nil {
		return "", true, nil
	}
	out, err := fn(idx, systemPromptText, userPromptText)
	return out, true, err
}

type fakeProvider struct {
	id         string
	engineName string
	searchFn   func(ctx context.Context, opts model.SearchOptions) ([]model.ProviderTrack, error)
	resolveFn  func(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error)
}

func (p *fakeProvider) ID() string         { return p.id }
func (p *fakeProvider) EngineName() string { return p.engineName }
func (p *fakeProvider) Capabilities() model.Capability {
	return model.Capability{Tier: "plugin", Search: true}
}
func (p *fakeProvider) Search(ctx context.Context, opts model.SearchOptions, emit func(model.ProviderTrack) error) (model.SearchSummary, error) {
	rows, err := p.searchFn(ctx, opts)
	if err != nil {
		return model.SearchSummary{}, err
	}
	count := 0
	for _, r := range rows {
		if opts.Limit > 0 && count >= opts.Limit {
			break
		}
		if emit != nil {
			if eErr := emit(r); eErr != nil {
				return model.SearchSummary{Count: count}, eErr
			}
		}
		count++
	}
	return model.SearchSummary{Count: count}, nil
}
func (p *fakeProvider) Resolve(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error) {
	if p.resolveFn != nil {
		return p.resolveFn(ctx, track, policy)
	}
	br := 320
	sz := int64(4 * 1024 * 1024)
	return []model.ResolvedMedia{{
		VariantID: "default-mp3-320",
		URL:       "https://cdn.example.com/audio/" + url.PathEscape(track.SourceID) + ".mp3",
		Codec:     "mp3",
		Bitrate:   &br,
		SizeBytes: &sz,
		Variant: model.MediaVariant{
			VariantID:    "default-mp3-320",
			Label:        "MP3 320k",
			Codec:        "mp3",
			Bitrate:      &br,
			Availability: "verified",
			Evidence:     "resolved",
			Protocol:     "http",
			SizeBytes:    &sz,
		},
	}}, nil
}

type fakeCatalog struct {
	providers []model.Provider
}

func (c *fakeCatalog) Get(idOrEngine string) (model.Provider, bool) {
	for _, p := range c.providers {
		if strings.EqualFold(p.ID(), idOrEngine) || strings.EqualFold(p.EngineName(), idOrEngine) {
			return p, true
		}
	}
	return nil, false
}

func (c *fakeCatalog) AvailableSources() []model.AvailableSourceDTO {
	out := make([]model.AvailableSourceDTO, 0, len(c.providers))
	for _, p := range c.providers {
		out = append(out, model.AvailableSourceDTO{
			ID:         p.ID(),
			Label:      p.ID(),
			EngineName: p.EngineName(),
			Origin:     "plugin",
			Capability: &model.SourceCapabilityDTO{Search: true},
		})
	}
	return out
}

type fakeNavidrome struct {
	enabled bool
	starred []model.TrackDTO
}

func (n *fakeNavidrome) Settings() navidrome.Settings {
	return navidrome.Settings{Enabled: n.enabled}
}
func (n *fakeNavidrome) GetAlbums(ctx context.Context, offset, size int, sortBy string) (navidrome.AlbumsPageDTO, error) {
	return navidrome.AlbumsPageDTO{}, nil
}
func (n *fakeNavidrome) GetAlbum(ctx context.Context, id string) (navidrome.AlbumDetailDTO, error) {
	return navidrome.AlbumDetailDTO{}, nil
}
func (n *fakeNavidrome) GetStarredSongs(ctx context.Context, limit int) ([]model.TrackDTO, error) {
	return n.starred, nil
}

func openRecommendTestStore(t *testing.T) *store.Store {
	t.Helper()
	st, err := store.Open(context.Background(), store.Options{
		Path: filepath.Join(t.TempDir(), "go", "melokeep.db"),
	})
	if err != nil {
		t.Fatalf("open store: %v", err)
	}
	t.Cleanup(func() { _ = st.Close() })
	return st
}

func drainJobEvents(t *testing.T, svc *Service, jobID string) ([]Event, DoneEventPayload) {
	t.Helper()
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	sub, err := svc.Subscribe(ctx, jobID, 0, "")
	if err != nil {
		t.Fatalf("subscribe: %v", err)
	}
	defer sub.Close()

	var events []Event
	var donePayload DoneEventPayload
	for {
		ev, err := sub.Next(ctx)
		if err == io.EOF {
			break
		}
		if err != nil {
			t.Fatalf("sub.Next: %v", err)
		}
		if ev.Keepalive {
			continue
		}
		events = append(events, ev)
		if ev.Type == "done" {
			if uErr := json.Unmarshal(ev.Data, &donePayload); uErr != nil {
				t.Fatalf("unmarshal done: %v", uErr)
			}
		}
	}
	return events, donePayload
}

func TestScoreCandidateMatch(t *testing.T) {
	cov := "https://img.example.com/cover.jpg"
	exact := model.ProviderTrack{
		Title:    "晴天 (Live)",
		Artist:   "周杰伦",
		Duration: 269,
		Cover:    &cov,
		Variants: []model.MediaVariant{{VariantID: "v1", Lossless: true}},
	}
	if score, ok := ScoreCandidateMatch("晴天", "周杰伦", exact); !ok || score < 70 {
		t.Fatalf("expected high score for matching song (Live penalized moderately), got score=%d ok=%v", score, ok)
	}

	djCover := model.ProviderTrack{
		Title:    "晴天 (DJ版翻唱)",
		Artist:   "某某翻唱",
		Duration: 180,
	}
	if score, ok := ScoreCandidateMatch("晴天", "周杰伦", djCover); ok {
		t.Fatalf("expected DJ cover to be rejected, got score=%d ok=%v", score, ok)
	}

	wrongSong := model.ProviderTrack{
		Title:    "七里香",
		Artist:   "周杰伦",
		Duration: 299,
	}
	if score, ok := ScoreCandidateMatch("晴天", "周杰伦", wrongSong); ok {
		t.Fatalf("expected different title to be rejected, got score=%d ok=%v", score, ok)
	}

	// Same title but completely mismatched artist must be rejected (score=0, ok=false).
	wrongArtist := model.ProviderTrack{
		Title:    "错过",
		Artist:   "陈楚生",
		Duration: 260,
		Cover:    &cov,
		Variants: []model.MediaVariant{{VariantID: "v1", Lossless: true}},
	}
	if score, ok := ScoreCandidateMatch("错过", "六哲", wrongArtist); ok || score != 0 {
		t.Fatalf("expected different artist for same title to be rejected with score=0, got score=%d ok=%v", score, ok)
	}

	emptyArtist := model.ProviderTrack{
		Title:    "错过",
		Artist:   "",
		Duration: 260,
	}
	if score, ok := ScoreCandidateMatch("错过", "六哲", emptyArtist); ok || score != 0 {
		t.Fatalf("expected empty artist when candidate artist specified to be rejected with score=0, got score=%d ok=%v", score, ok)
	}
}

func TestRecordHistoryDedupeAndCap(t *testing.T) {
	st := openRecommendTestStore(t)
	now := time.Date(2026, 11, 26, 10, 0, 0, 0, time.UTC)
	svc := NewService(Options{
		Store: st,
		Now:   func() time.Time { return now },
	})
	defer svc.Close()

	ctx := context.Background()
	cnt, err := svc.RecordHistory(ctx, HistoryReportRequest{
		TrackID: "mk:1",
		Title:   "Midnight City",
		Artist:  "M83",
		Source:  "melokeep",
	})
	if err != nil || cnt != 1 {
		t.Fatalf("first RecordHistory: cnt=%d err=%v", cnt, err)
	}

	// Same song within 2 minutes deduplicates.
	now = now.Add(30 * time.Second)
	cnt, err = svc.RecordHistory(ctx, HistoryReportRequest{
		Title:    "Midnight City",
		Artist:   "M83",
		Genre:    "Synthwave",
		PlayedMS: 45000,
	})
	if err != nil || cnt != 1 {
		t.Fatalf("dedupe RecordHistory: cnt=%d err=%v", cnt, err)
	}

	list, err := svc.ListHistory(ctx, 10)
	if err != nil || len(list) != 1 || list[0].Genre != "Synthwave" || list[0].PlayedMS != 45000 {
		t.Fatalf("unexpected history list after dedupe: %+v err=%v", list, err)
	}

	// Cap at maxHistoryEntries (200).
	var batch []HistoryEntry
	for i := 0; i < 210; i++ {
		batch = append(batch, HistoryEntry{
			Title:    fmt.Sprintf("Track %d", i),
			Artist:   fmt.Sprintf("Artist %d", i),
			PlayedAt: now.Add(time.Duration(i+1) * time.Minute).UnixMilli(),
		})
	}
	cnt, err = svc.RecordHistory(ctx, HistoryReportRequest{Items: batch})
	if err != nil || cnt != maxHistoryEntries {
		t.Fatalf("expected history capped at %d, got cnt=%d err=%v", maxHistoryEntries, cnt, err)
	}
}

func TestDailyRecommendAIMode8020StreamCacheAndRefresh(t *testing.T) {
	st := openRecommendTestStore(t)
	ctx := context.Background()

	// Seed 10 favorite library tracks (should cap at 20% = 6 familiar library slots for target=30).
	var navStarred []model.TrackDTO
	for i := 1; i <= 10; i++ {
		navStarred = append(navStarred, model.TrackDTO{
			ID:     fmt.Sprintf("navidrome-fav-%d", i),
			Source: "navidrome",
			Title:  fmt.Sprintf("Library Fav %d", i),
			Artist: fmt.Sprintf("Fav Artist %d", i),
		})
	}
	// Add 10 history entries.
	var histItems []HistoryEntry
	for i := 1; i <= 10; i++ {
		histItems = append(histItems, HistoryEntry{
			Title:  fmt.Sprintf("Recent Song %d", i),
			Artist: fmt.Sprintf("Fav Artist %d", i),
			Genre:  "Dream Pop",
		})
	}

	ai := &fakeAI{
		configured: true,
		replyFn: func(callIdx int, sys, user string) (string, error) {
			var cands []candSpec
			offset := (callIdx - 1) * 100
			for i := 1; i <= 36; i++ {
				cands = append(cands, candSpec{
					Title:    fmt.Sprintf("Online Hit %d", offset+i),
					Artist:   fmt.Sprintf("Indie Band %d", offset+i),
					Reason:   fmt.Sprintf("与你常听的 Dream Pop 契合 #%d", offset+i),
					Category: "discover",
				})
			}
			for i := 1; i <= 8; i++ {
				cands = append(cands, candSpec{
					Title:    fmt.Sprintf("Library Fav %d", i),
					Artist:   fmt.Sprintf("Fav Artist %d", i),
					Reason:   "曲库常听红心延展",
					Category: "familiar",
				})
			}
			payload := map[string]any{
				"curator_note": fmt.Sprintf("今日为你精选第 %d 批梦幻流行与全网新声", callIdx),
				"style_tags":   []string{"#DreamPop", "合成器", "深夜循环"},
				"candidates":   cands,
			}
			raw, _ := json.Marshal(payload)
			return "```json\n" + string(raw) + "\n```", nil
		},
	}

	var searchCalls atomic.Int32
	prov := &fakeProvider{
		id:         "open-music",
		engineName: "open-music",
		searchFn: func(ctx context.Context, opts model.SearchOptions) ([]model.ProviderTrack, error) {
			searchCalls.Add(1)
			kw := strings.TrimSpace(opts.Keyword)
			// Parse "Online Hit N Indie Band N"
			if strings.HasPrefix(kw, "Online Hit ") {
				parts := strings.Split(kw, " ")
				if len(parts) >= 6 {
					num := parts[2]
					return []model.ProviderTrack{{
						SourceID: "src-" + num,
						Title:    "Online Hit " + num,
						Artist:   "Indie Band " + num,
						Album:    "Album " + num,
						Duration: 215,
					}}, nil
				}
			}
			return nil, nil
		},
	}

	var prewarmMu sync.Mutex
	prewarmed := make(map[string][]model.ResolvedMedia)

	fixedNow := time.Date(2026, 11, 26, 9, 0, 0, 0, time.Local)
	svc := NewService(Options{
		Store:     st,
		Providers: &fakeCatalog{providers: []model.Provider{prov}},
		AI:        ai,
		Navidrome: &fakeNavidrome{enabled: true, starred: navStarred},
		Now:       func() time.Time { return fixedNow },
		OnMediaResolved: func(sid, revision string, media []model.ResolvedMedia) {
			prewarmMu.Lock()
			prewarmed[sid+"|"+revision] = media
			prewarmMu.Unlock()
		},
	})
	defer svc.Close()

	if _, err := svc.RecordHistory(ctx, HistoryReportRequest{Items: histItems}); err != nil {
		t.Fatalf("RecordHistory: %v", err)
	}

	snap := config.NewSnapshot(config.RuntimeConfig{Sources: []string{"open-music"}}, config.DefaultResourceBudgets())
	started, err := svc.StartDaily(ctx, snap, DailyStartRequest{})
	if err != nil {
		t.Fatalf("StartDaily: %v", err)
	}
	if started.Status != "generating" || started.JobID == "" {
		t.Fatalf("expected generating job, got %+v", started)
	}

	events, done := drainJobEvents(t, svc, started.JobID)
	if len(done.Daily.Items) != 30 {
		t.Fatalf("expected 30 tracks, got %d", len(done.Daily.Items))
	}
	if done.Daily.Mode != "ai" || done.Daily.RefreshSeq != 1 {
		t.Fatalf("expected mode=ai seq=1, got mode=%s seq=%d", done.Daily.Mode, done.Daily.RefreshSeq)
	}
	if len(done.Daily.StyleTags) != 3 || done.Daily.StyleTags[0] != "DreamPop" {
		t.Fatalf("unexpected style_tags: %+v", done.Daily.StyleTags)
	}

	// Verify SSE item order matches final snapshot and check 80/20 split (24 discover + 6 familiar).
	var streamedIDs []string
	for _, ev := range events {
		if ev.Type == "item" {
			var ip ItemEventPayload
			if err := json.Unmarshal(ev.Data, &ip); err != nil {
				t.Fatalf("unmarshal item: %v", err)
			}
			streamedIDs = append(streamedIDs, ip.Item.Track.ID)
		}
	}
	if len(streamedIDs) != 30 {
		t.Fatalf("expected 30 SSE item events, got %d", len(streamedIDs))
	}
	familiarCnt, discoverCnt := 0, 0
	for i, it := range done.Daily.Items {
		if it.Track.ID != streamedIDs[i] {
			t.Fatalf("order mismatch at %d: sse=%s final=%s", i, streamedIDs[i], it.Track.ID)
		}
		if it.Category == "familiar" {
			familiarCnt++
		} else {
			discoverCnt++
		}
		// Verify online items are persisted in store for downstream playback/download and pre-warmed.
		if !it.InLibrary {
			if _, _, ok, err := st.GetPublicRef(ctx, it.Track.ID); err != nil || !ok {
				t.Fatalf("missing PublicRef for online track %s: ok=%v err=%v", it.Track.ID, ok, err)
			}
			if it.Track.Playback.State != "ready" || it.Track.Playback.URL == nil || len(it.Track.Qualities) == 0 {
				t.Fatalf("expected verified ready playback and qualities for online track, got playback=%+v qualities=%d", it.Track.Playback, len(it.Track.Qualities))
			}
			prewarmMu.Lock()
			_, warmed := prewarmed[it.Track.ID+"|"+snap.Revision]
			prewarmMu.Unlock()
			if !warmed {
				t.Fatalf("expected OnMediaResolved cache pre-warm for track %s", it.Track.ID)
			}
		}
	}
	if familiarCnt != 6 || discoverCnt != 24 {
		t.Fatalf("expected 24 discover / 6 familiar (80/20), got discover=%d familiar=%d", discoverCnt, familiarCnt)
	}

	// Second StartDaily without Force must hit cache instantaneously (no new job, no AI call).
	prevSearchCalls := searchCalls.Load()
	cachedResp, err := svc.StartDaily(ctx, snap, DailyStartRequest{Force: false})
	if err != nil {
		t.Fatalf("cached StartDaily: %v", err)
	}
	if cachedResp.Status != "ready" || cachedResp.JobID != "" || len(cachedResp.Items) != 30 {
		t.Fatalf("expected instant cached ready response, got status=%s job=%s len=%d", cachedResp.Status, cachedResp.JobID, len(cachedResp.Items))
	}
	if searchCalls.Load() != prevSearchCalls {
		t.Fatalf("expected 0 provider searches on cache hit")
	}

	// Manual refresh (Force=true) must increment RefreshSeq and avoid repeating batch 1 tracks.
	batch1Keys := make(map[string]bool, 30)
	for _, it := range done.Daily.Items {
		batch1Keys[TrackNormKey(it.Track.Title, it.Track.Artist)] = true
	}
	refreshed, err := svc.StartDaily(ctx, snap, DailyStartRequest{Force: true})
	if err != nil {
		t.Fatalf("refresh StartDaily: %v", err)
	}
	if refreshed.Status != "generating" || refreshed.RefreshSeq != 2 {
		t.Fatalf("expected generating seq=2, got status=%s seq=%d", refreshed.Status, refreshed.RefreshSeq)
	}
	_, done2 := drainJobEvents(t, svc, refreshed.JobID)
	if len(done2.Daily.Items) != 30 {
		t.Fatalf("expected 30 tracks after refresh, got %d", len(done2.Daily.Items))
	}
	for _, it := range done2.Daily.Items {
		if batch1Keys[TrackNormKey(it.Track.Title, it.Track.Artist)] {
			t.Fatalf("refreshed batch repeated track from batch 1: %s - %s", it.Track.Title, it.Track.Artist)
		}
	}
}

func TestDailyRecommendRuleFallbackAndColdStart(t *testing.T) {
	st := openRecommendTestStore(t)
	ctx := context.Background()

	itunesSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		term := r.URL.Query().Get("term")
		var results []map[string]any
		for i := 1; i <= 10; i++ {
			results = append(results, map[string]any{
				"trackName":  fmt.Sprintf("%s Song %d", term, i),
				"artistName": fmt.Sprintf("%s Artist %d", term, i),
			})
		}
		_ = json.NewEncoder(w).Encode(map[string]any{"results": results})
	}))
	defer itunesSrv.Close()

	prov := &fakeProvider{
		id:         "fallback-src",
		engineName: "fallback-src",
		searchFn: func(ctx context.Context, opts model.SearchOptions) ([]model.ProviderTrack, error) {
			kw := strings.TrimSpace(opts.Keyword)
			var out []model.ProviderTrack
			for i := 1; i <= 5; i++ {
				out = append(out, model.ProviderTrack{
					SourceID: kw + "-" + fmt.Sprint(i),
					Title:    kw,
					Artist:   "",
					Duration: 200,
				})
			}
			// If exact term contains " Song ", synthesize exact matching track for candidate.
			if idx := strings.Index(kw, " Song "); idx > 0 {
				parts := strings.SplitN(kw, " Song ", 2)
				rest := strings.Fields(parts[1])
				if len(rest) >= 1 {
					title := parts[0] + " Song " + rest[0]
					artist := parts[0] + " Artist " + rest[0]
					out = []model.ProviderTrack{{
						SourceID: title,
						Title:    title,
						Artist:   artist,
						Duration: 220,
					}}
				}
			}
			return out, nil
		},
	}

	pool := transport.NewPool(transport.WithAllowTestLoopback(true))
	defer pool.CloseAll()

	svc := NewService(Options{
		Store:           st,
		Providers:       &fakeCatalog{providers: []model.Provider{prov}},
		Transport:       pool,
		AI:              &fakeAI{configured: false},
		ITunesSearchURL: itunesSrv.URL,
	})
	defer svc.Close()

	snap := config.NewSnapshot(config.RuntimeConfig{Sources: []string{"fallback-src"}}, config.DefaultResourceBudgets())
	started, err := svc.StartDaily(ctx, snap, DailyStartRequest{})
	if err != nil {
		t.Fatalf("StartDaily cold start: %v", err)
	}
	_, done := drainJobEvents(t, svc, started.JobID)
	if done.Daily.Mode != "rule" {
		t.Fatalf("expected mode=rule when AI unconfigured, got %s", done.Daily.Mode)
	}
	if len(done.Daily.Items) != 30 {
		t.Fatalf("expected 30 tracks on cold-start rule mode, got %d", len(done.Daily.Items))
	}
}

func TestSearchPlayableProviderMatchFallbacksAndPrewarm(t *testing.T) {
	ctx := context.Background()
	cov := "https://img.example.com/c.jpg"

	// 1. High-score bad source fails Resolve -> falls back to lower-score playable source, fills qualities/size, prewarms cache.
	badHighScore := &fakeProvider{
		id:         "bad-high",
		engineName: "bad-high",
		searchFn: func(ctx context.Context, opts model.SearchOptions) ([]model.ProviderTrack, error) {
			return []model.ProviderTrack{{
				SourceID: "bh-1",
				Title:    "晴天",
				Artist:   "周杰伦",
				Cover:    &cov,
				Duration: 269,
				Variants: []model.MediaVariant{{VariantID: "v-flac", Lossless: true}},
			}}, nil
		},
		resolveFn: func(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error) {
			return nil, fmt.Errorf("upstream timeout")
		},
	}
	goodBackup := &fakeProvider{
		id:         "good-backup",
		engineName: "good-backup",
		searchFn: func(ctx context.Context, opts model.SearchOptions) ([]model.ProviderTrack, error) {
			return []model.ProviderTrack{{
				SourceID: "gb-1",
				Title:    "晴天 (Live)",
				Artist:   "周杰伦",
				Duration: 270,
			}}, nil
		},
		resolveFn: func(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error) {
			br := 320
			sz := int64(5 * 1024 * 1024)
			return []model.ResolvedMedia{{
				VariantID: "gb-v1",
				URL:       "https://cdn.example.com/gb-1.mp3",
				Codec:     "mp3",
				Bitrate:   &br,
				SizeBytes: &sz,
				Variant:   model.MediaVariant{VariantID: "gb-v1", Label: "MP3 320k", Codec: "mp3", Bitrate: &br, SizeBytes: &sz},
			}}, nil
		},
	}

	var warmedSID, warmedRev string
	var warmedMedia []model.ResolvedMedia
	svc := NewService(Options{
		Providers: &fakeCatalog{providers: []model.Provider{badHighScore, goodBackup}},
		OnMediaResolved: func(sid, revision string, media []model.ResolvedMedia) {
			warmedSID = sid
			warmedRev = revision
			warmedMedia = media
		},
	})
	defer svc.Close()

	snap := config.NewSnapshot(config.RuntimeConfig{Sources: []string{"bad-high", "good-backup"}}, config.DefaultResourceBudgets())
	providers := svc.resolveSearchProviders(snap)
	health := newSourceHealthTracker()

	tr, _, ok := svc.searchPlayableProviderMatch(ctx, snap, providers, health, candSpec{Title: "晴天", Artist: "周杰伦"})
	if !ok {
		t.Fatalf("expected fallback to good-backup to succeed")
	}
	if tr.Source != "good-backup" || tr.PublicID == "" || tr.SizeBytes == nil || *tr.SizeBytes != 5*1024*1024 || len(tr.Variants) != 1 {
		t.Fatalf("unexpected matched fallback track: %+v", tr)
	}
	if warmedSID != tr.PublicID || warmedRev != snap.Revision || len(warmedMedia) != 1 {
		t.Fatalf("expected OnMediaResolved prewarm for %s@%s, got sid=%s rev=%s media=%d", tr.PublicID, snap.Revision, warmedSID, warmedRev, len(warmedMedia))
	}
}

func TestSearchPlayableProviderMatchFullPreferredOverPreview(t *testing.T) {
	ctx := context.Background()
	cov := "https://img.example.com/c.jpg"

	previewHigh := &fakeProvider{
		id:         "preview-high",
		engineName: "preview-high",
		searchFn: func(ctx context.Context, opts model.SearchOptions) ([]model.ProviderTrack, error) {
			return []model.ProviderTrack{{
				SourceID: "p-1",
				Title:    "夜曲",
				Artist:   "周杰伦",
				Cover:    &cov,
				Duration: 225,
				Variants: []model.MediaVariant{{VariantID: "pv", Lossless: true}},
			}}, nil
		},
		resolveFn: func(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error) {
			return []model.ResolvedMedia{{
				VariantID:   "pv",
				URL:         "https://cdn.example.com/preview-30s.mp3",
				Codec:       "mp3",
				PreviewOnly: true,
				Variant:     model.MediaVariant{VariantID: "pv", Codec: "mp3", PreviewOnly: true},
			}}, nil
		},
	}
	fullLower := &fakeProvider{
		id:         "full-lower",
		engineName: "full-lower",
		searchFn: func(ctx context.Context, opts model.SearchOptions) ([]model.ProviderTrack, error) {
			return []model.ProviderTrack{{
				SourceID: "f-1",
				Title:    "夜曲 (Live)",
				Artist:   "周杰伦",
				Duration: 230,
			}}, nil
		},
		resolveFn: func(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error) {
			return []model.ResolvedMedia{{
				VariantID:   "fv",
				URL:         "https://cdn.example.com/full.flac",
				Codec:       "flac",
				PreviewOnly: false,
				Variant:     model.MediaVariant{VariantID: "fv", Codec: "flac", Lossless: true, PreviewOnly: false},
			}}, nil
		},
	}

	svc := NewService(Options{
		Providers: &fakeCatalog{providers: []model.Provider{previewHigh, fullLower}},
	})
	defer svc.Close()

	snap := config.NewSnapshot(config.RuntimeConfig{Sources: []string{"preview-high", "full-lower"}}, config.DefaultResourceBudgets())
	providers := svc.resolveSearchProviders(snap)
	health := newSourceHealthTracker()

	tr, _, ok := svc.searchPlayableProviderMatch(ctx, snap, providers, health, candSpec{Title: "夜曲", Artist: "周杰伦"})
	if !ok {
		t.Fatalf("expected playable match")
	}
	if tr.Source != "full-lower" || len(tr.Variants) == 0 || tr.Variants[0].PreviewOnly {
		t.Fatalf("expected full version from full-lower to be preferred over preview, got source=%s variants=%+v", tr.Source, tr.Variants)
	}
}

func TestSearchPlayableProviderMatchDemotesBadSourceAfter3FailuresAndSkipsUnplayable(t *testing.T) {
	ctx := context.Background()
	cov := "https://img.example.com/c.jpg"

	var badResolveCalls atomic.Int32
	var badFailMode atomic.Bool
	badFailMode.Store(true)

	badSrc := &fakeProvider{
		id:         "bad-src",
		engineName: "bad-src",
		searchFn: func(ctx context.Context, opts model.SearchOptions) ([]model.ProviderTrack, error) {
			return []model.ProviderTrack{{
				SourceID: "b-" + opts.Keyword,
				Title:    strings.TrimSuffix(opts.Keyword, " Singer"),
				Artist:   "Singer",
				Cover:    &cov,
				Duration: 200,
				Variants: []model.MediaVariant{{VariantID: "v-lossless", Lossless: true}},
			}}, nil
		},
		resolveFn: func(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error) {
			badResolveCalls.Add(1)
			if badFailMode.Load() {
				return []model.ResolvedMedia{{VariantID: "dead", URL: ""}}, nil // invalid empty URL
			}
			return []model.ResolvedMedia{{VariantID: "ok", URL: "https://cdn.example.com/recovered.mp3", Codec: "mp3"}}, nil
		},
	}
	goodSrc := &fakeProvider{
		id:         "good-src",
		engineName: "good-src",
		searchFn: func(ctx context.Context, opts model.SearchOptions) ([]model.ProviderTrack, error) {
			return []model.ProviderTrack{{
				SourceID: "g-" + opts.Keyword,
				Title:    strings.TrimSuffix(opts.Keyword, " Singer") + " (Live)",
				Artist:   "Singer",
				Duration: 200,
			}}, nil
		},
		resolveFn: func(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error) {
			return []model.ResolvedMedia{{VariantID: "g-ok", URL: "https://cdn.example.com/good.mp3", Codec: "mp3"}}, nil
		},
	}

	svc := NewService(Options{
		Providers: &fakeCatalog{providers: []model.Provider{badSrc, goodSrc}},
	})
	defer svc.Close()

	snap := config.NewSnapshot(config.RuntimeConfig{Sources: []string{"bad-src", "good-src"}}, config.DefaultResourceBudgets())
	providers := svc.resolveSearchProviders(snap)
	health := newSourceHealthTracker()

	// 3 consecutive failures on bad-src should demote it.
	for i := 1; i <= 3; i++ {
		tr, _, ok := svc.searchPlayableProviderMatch(ctx, snap, providers, health, candSpec{
			Title:  fmt.Sprintf("Song%d", i),
			Artist: "Singer",
		})
		if !ok || tr.Source != "good-src" {
			t.Fatalf("iteration %d: expected fallback to good-src, got ok=%v source=%s", i, ok, tr.Source)
		}
	}
	if !health.isDemoted("bad-src") {
		t.Fatalf("expected bad-src to be demoted after 3 consecutive failures")
	}

	// 4th query: good-src should be probed first and bad-src should NOT be probed at all!
	beforeCalls := badResolveCalls.Load()
	tr4, _, ok := svc.searchPlayableProviderMatch(ctx, snap, providers, health, candSpec{
		Title:  "Song4",
		Artist: "Singer",
	})
	if !ok || tr4.Source != "good-src" {
		t.Fatalf("expected 4th query to succeed on good-src, got ok=%v source=%s", ok, tr4.Source)
	}
	if badResolveCalls.Load() != beforeCalls {
		t.Fatalf("expected demoted bad-src to be ordered after healthy good-src and skipped, calls=%d -> %d", beforeCalls, badResolveCalls.Load())
	}

	// Verify recording a success resets failure streak.
	health.recordSuccess("bad-src")
	if health.isDemoted("bad-src") {
		t.Fatalf("expected recordSuccess to clear demotion")
	}

	// Verify all-unplayable skips track cleanly without putting dead tracks into daily recommendations.
	st := openRecommendTestStore(t)
	deadAI := &fakeAI{
		configured: true,
		replyFn: func(callIdx int, sys, user string) (string, error) {
			var cands []candSpec
			cands = append(cands, candSpec{Title: "Dead Song", Artist: "Singer", Reason: "dead", Category: "discover"})
			for i := 1; i <= 10; i++ {
				cands = append(cands, candSpec{Title: fmt.Sprintf("Alive Song %d", i), Artist: "Singer", Reason: "alive", Category: "discover"})
			}
			raw, _ := json.Marshal(map[string]any{
				"curator_note": "test",
				"style_tags":   []string{"Pop"},
				"candidates":   cands,
			})
			return string(raw), nil
		},
	}
	onlyDeadForDeadSong := &fakeProvider{
		id:         "mixed-src",
		engineName: "mixed-src",
		searchFn: func(ctx context.Context, opts model.SearchOptions) ([]model.ProviderTrack, error) {
			if strings.Contains(opts.Keyword, "Dead Song") {
				return []model.ProviderTrack{{SourceID: "dead-1", Title: "Dead Song", Artist: "Singer", Duration: 180}}, nil
			}
			if strings.Contains(opts.Keyword, "Alive Song") {
				title := strings.TrimSuffix(opts.Keyword, " Singer")
				return []model.ProviderTrack{{SourceID: "alive-" + title, Title: title, Artist: "Singer", Duration: 180}}, nil
			}
			// Step 3 discovery: include one unplayable track and playable tracks
			if opts.Keyword == "Pop" {
				return []model.ProviderTrack{
					{SourceID: "step3-dead", Title: "Step3 Dead", Artist: "Singer", Duration: 180},
					{SourceID: "step3-alive", Title: "Step3 Alive", Artist: "Singer", Duration: 180},
				}, nil
			}
			return nil, nil
		},
		resolveFn: func(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error) {
			if strings.Contains(track.SourceID, "dead") {
				return nil, fmt.Errorf("dead link")
			}
			return []model.ResolvedMedia{{VariantID: "v1", URL: "https://cdn.example.com/" + url.PathEscape(track.SourceID) + ".mp3", Codec: "mp3"}}, nil
		},
	}
	svcAllDeadCheck := NewService(Options{
		Store:       st,
		Providers:   &fakeCatalog{providers: []model.Provider{onlyDeadForDeadSong}},
		AI:          deadAI,
		TargetCount: 5,
	})
	defer svcAllDeadCheck.Close()

	snapMixed := config.NewSnapshot(config.RuntimeConfig{Sources: []string{"mixed-src"}}, config.DefaultResourceBudgets())
	started, err := svcAllDeadCheck.StartDaily(ctx, snapMixed, DailyStartRequest{})
	if err != nil {
		t.Fatalf("StartDaily mixed: %v", err)
	}
	_, done := drainJobEvents(t, svcAllDeadCheck, started.JobID)
	if len(done.Daily.Items) != 5 {
		t.Fatalf("expected 5 playable items, got %d", len(done.Daily.Items))
	}
	for _, it := range done.Daily.Items {
		if strings.Contains(it.Track.Title, "Dead") {
			t.Fatalf("unplayable dead track leaked into daily items: %+v", it.Track)
		}
	}
}

func TestStep3DiscoverySkipsUnplayableTracks(t *testing.T) {
	ctx := context.Background()
	st := openRecommendTestStore(t)

	itunesSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode(map[string]any{"results": []any{}})
	}))
	defer itunesSrv.Close()

	prov := &fakeProvider{
		id:         "step3-src",
		engineName: "step3-src",
		searchFn: func(ctx context.Context, opts model.SearchOptions) ([]model.ProviderTrack, error) {
			return []model.ProviderTrack{
				{SourceID: "dead-s3-1", Title: opts.Keyword + " Dead", Artist: "Artist A", Duration: 180},
				{SourceID: "ok-s3-1", Title: opts.Keyword + " Playable", Artist: "Artist B", Duration: 210},
			}, nil
		},
		resolveFn: func(ctx context.Context, track model.ProviderTrack, policy model.QualityPolicy) ([]model.ResolvedMedia, error) {
			if strings.HasPrefix(track.SourceID, "dead-") {
				return nil, fmt.Errorf("resolve failed")
			}
			return []model.ResolvedMedia{{
				VariantID: "v1",
				URL:       "https://cdn.example.com/" + url.PathEscape(track.SourceID) + ".mp3",
				Codec:     "mp3",
			}}, nil
		},
	}

	pool := transport.NewPool(transport.WithAllowTestLoopback(true))
	defer pool.CloseAll()

	var prewarmCount atomic.Int32
	svc := NewService(Options{
		Store:           st,
		Providers:       &fakeCatalog{providers: []model.Provider{prov}},
		Transport:       pool,
		AI:              &fakeAI{configured: false},
		ITunesSearchURL: itunesSrv.URL,
		TargetCount:     3,
		OnMediaResolved: func(sid, revision string, media []model.ResolvedMedia) {
			prewarmCount.Add(1)
		},
	})
	defer svc.Close()

	snap := config.NewSnapshot(config.RuntimeConfig{Sources: []string{"step3-src"}}, config.DefaultResourceBudgets())
	started, err := svc.StartDaily(ctx, snap, DailyStartRequest{})
	if err != nil {
		t.Fatalf("StartDaily step3: %v", err)
	}
	_, done := drainJobEvents(t, svc, started.JobID)
	if len(done.Daily.Items) != 3 {
		t.Fatalf("expected 3 items from step3 discovery, got %d", len(done.Daily.Items))
	}
	for _, it := range done.Daily.Items {
		if strings.Contains(it.Track.Title, "Dead") {
			t.Fatalf("step3 dead track leaked into daily items: %+v", it.Track)
		}
		if it.Track.Playback.State != "ready" {
			t.Fatalf("expected step3 track ready after verifyPlayableTrack, got %s", it.Track.Playback.State)
		}
	}
	if prewarmCount.Load() < 3 {
		t.Fatalf("expected OnMediaResolved prewarm in step3, got %d", prewarmCount.Load())
	}
}
