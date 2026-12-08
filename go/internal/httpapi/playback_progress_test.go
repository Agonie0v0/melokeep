package httpapi

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
	"time"

	"github.com/agonie0v0/melokeep/internal/auth"
	"github.com/agonie0v0/melokeep/internal/model"
	"github.com/agonie0v0/melokeep/internal/store"
)

func putProgressRaw(t *testing.T, srv *Server, body any) (int, map[string]any, []byte) {
	t.Helper()
	raw, err := json.Marshal(body)
	if err != nil {
		t.Fatalf("marshal body: %v", err)
	}
	req := httptest.NewRequest(http.MethodPut, "/api/playback/progress", bytes.NewReader(raw))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
	rec := httptest.NewRecorder()
	srv.ServeHTTP(rec, req)
	var out map[string]any
	_ = json.Unmarshal(rec.Body.Bytes(), &out)
	return rec.Code, out, rec.Body.Bytes()
}

func TestPlaybackProgressNormalizationAndCrossClientSync(t *testing.T) {
	srv, st, _ := newTestServer(t, nil)
	ctx := context.Background()

	// Seed an asset so public_ref kind="asset" can be tested.
	assetRec, err := st.UpsertAsset(ctx, store.AssetRecord{
		ID:       "a",
		RootID:   "root-1",
		RelPath:  "audiobooks/ch1.mp3",
		PathKey:  "audiobooks/ch1.mp3",
		Name:     "ch1.mp3",
		Status:   "active",
		Editable: true,
	}, 0, false)
	if err != nil {
		t.Fatalf("UpsertAsset: %v", err)
	}
	if err := st.PutPublicRef(ctx, model.PublicRef{
		PublicID: "pub-asset-alias",
		Kind:     "asset",
		TargetID: assetRec.ID,
		Source:   "local",
		SourceID: assetRec.ID,
	}, ""); err != nil {
		t.Fatalf("PutPublicRef asset: %v", err)
	}

	// Seed a provider track with two distinct PublicIDs pointing to the same (source, locator).
	ptID, err := st.UpsertProviderTrack(ctx, store.ProviderTrackRecord{
		ID:         "pt-shared-1",
		Source:     "bilibili",
		Locator:    "BV1xx411c7mD",
		Title:      "Podcast Episode 1",
		Artist:     "Host",
		Album:      "Season 1",
		DurationMS: 600000,
	}, nil)
	if err != nil {
		t.Fatalf("UpsertProviderTrack: %v", err)
	}
	for _, pubID := range []string{"pub-1", "pub-2"} {
		if err := st.PutPublicRef(ctx, model.PublicRef{
			PublicID: pubID,
			Kind:     "track",
			TargetID: ptID,
			Source:   "bilibili",
			SourceID: "BV1xx411c7mD",
		}, ""); err != nil {
			t.Fatalf("PutPublicRef %s: %v", pubID, err)
		}
	}

	// 1. Navidrome canonicalization across web (navidrome-1), mobile (1 + source=navidrome), mk:navidrome-1, navidrome:1.
	code, writeOut, _ := putProgressRaw(t, srv, map[string]any{
		"track_id":          "navidrome-1",
		"title":             "Track One",
		"artist":            "Artist One",
		"album":             "Album One",
		"cover":             "/api/navidrome/cover/1",
		"position_ms":       42000,
		"duration_ms":       240000,
		"client_updated_at": 1000,
	})
	if code != http.StatusOK {
		t.Fatalf("PUT navidrome-1 status=%d body=%v", code, writeOut)
	}
	item, _ := writeOut["item"].(map[string]any)
	if writeOut["ignored"] != false || item["track_key"] != "navidrome:1" || item["track_id"] != "navidrome-1" ||
		item["source"] != "navidrome" || item["source_id"] != "1" {
		t.Fatalf("unexpected navidrome write item: %v", writeOut)
	}

	for _, tc := range []struct {
		query string
	}{
		{"track_id=1&source=navidrome"},
		{"track_id=navidrome:1"},
		{"track_id=mk:navidrome-1"},
		{"track_id=navidrome-1"},
	} {
		rec := httptest.NewRecorder()
		srv.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/api/playback/progress/lookup?"+tc.query, nil))
		if rec.Code != http.StatusOK {
			t.Fatalf("lookup %s status=%d", tc.query, rec.Code)
		}
		var lk model.PlaybackProgressLookupDTO
		if err := json.Unmarshal(rec.Body.Bytes(), &lk); err != nil {
			t.Fatalf("decode lookup %s: %v", tc.query, err)
		}
		if !lk.Found || lk.TrackKey != "navidrome:1" || lk.Item == nil ||
			lk.Item.TrackID != "navidrome-1" || lk.Item.Source != "navidrome" ||
			lk.Item.SourceID != "1" || lk.Item.PositionMS != 42000 {
			t.Fatalf("lookup %s mismatch: %+v", tc.query, lk)
		}
	}

	// 2. Local asset canonicalization across mk:asset:a, asset:a, local-a, and public_ref(kind="asset").
	code, _, _ = putProgressRaw(t, srv, map[string]any{
		"track_id":          "mk:asset:a",
		"source":            "local",
		"title":             "Local Ch1",
		"position_ms":       15000,
		"duration_ms":       120000,
		"client_updated_at": 1000,
	})
	if code != http.StatusOK {
		t.Fatalf("PUT mk:asset:a status=%d", code)
	}
	for _, tid := range []string{"asset:a", "local-a", "mk:asset:a", "pub-asset-alias"} {
		rec := httptest.NewRecorder()
		srv.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/api/playback/progress/lookup?track_id="+url.QueryEscape(tid), nil))
		var lk model.PlaybackProgressLookupDTO
		if err := json.Unmarshal(rec.Body.Bytes(), &lk); err != nil {
			t.Fatalf("decode asset lookup %s: %v", tid, err)
		}
		if !lk.Found || lk.TrackKey != "asset:a" || lk.Item == nil ||
			lk.Item.TrackID != "asset:a" || lk.Item.Source != "local" ||
			lk.Item.SourceID != "a" || lk.Item.PositionMS != 15000 {
			t.Fatalf("asset lookup %s mismatch: %+v", tid, lk)
		}
	}

	// 3. Online track across changing PublicIDs (pub-1 -> pub-2 / mk:pub-2) + fallback (source, source_id).
	code, writeOut, _ = putProgressRaw(t, srv, map[string]any{
		"track_id":          "pub-1",
		"source":            "melokeep",
		"title":             "Podcast Episode 1",
		"position_ms":       120000,
		"duration_ms":       600000,
		"client_updated_at": 2000,
	})
	if code != http.StatusOK {
		t.Fatalf("PUT pub-1 status=%d", code)
	}
	if gotItem := writeOut["item"].(map[string]any); gotItem["track_key"] != "provider:bilibili:BV1xx411c7mD" ||
		gotItem["source"] != "bilibili" || gotItem["source_id"] != "BV1xx411c7mD" {
		t.Fatalf("unexpected online write item: %v", writeOut)
	}
	for _, query := range []string{
		"track_id=pub-2",
		"track_id=mk:pub-2&source=melokeep",
		"track_id=stale-unregistered-pub&source=bilibili&source_id=BV1xx411c7mD",
		"track_id=provider:bilibili:BV1xx411c7mD",
	} {
		rec := httptest.NewRecorder()
		srv.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/api/playback/progress/lookup?"+query, nil))
		var lk model.PlaybackProgressLookupDTO
		if err := json.Unmarshal(rec.Body.Bytes(), &lk); err != nil {
			t.Fatalf("decode online lookup %s: %v", query, err)
		}
		if !lk.Found || lk.TrackKey != "provider:bilibili:BV1xx411c7mD" || lk.Item == nil || lk.Item.PositionMS != 120000 {
			t.Fatalf("online lookup %s mismatch: %+v", query, lk)
		}
	}

	// 4. Fallback > 512 bytes truncation and melokeep source exclusion.
	longID := strings.Repeat("x", 600)
	code, writeOut, _ = putProgressRaw(t, srv, map[string]any{
		"track_id":    longID,
		"source":      "melokeep",
		"source_id":   longID,
		"position_ms": 8000,
		"duration_ms": 60000,
	})
	if code != http.StatusOK {
		t.Fatalf("PUT longID status=%d", code)
	}
	if gotItem := writeOut["item"].(map[string]any); len(gotItem["track_key"].(string)) != 512 ||
		strings.HasPrefix(gotItem["track_key"].(string), "provider:melokeep:") {
		t.Fatalf("expected 512-byte fallback without provider:melokeep prefix, got %v", gotItem["track_key"])
	}
}

func TestPlaybackProgressUnsyncableValidationClampCompletionAndStaleWrite(t *testing.T) {
	srv, _, _ := newTestServer(t, nil)

	// 1. Missing / empty track_id returns 400 on lookup, PUT, DELETE.
	for _, tc := range []struct {
		method string
		path   string
		body   any
	}{
		{http.MethodGet, "/api/playback/progress/lookup", nil},
		{http.MethodGet, "/api/playback/progress/lookup?track_id=", nil},
		{http.MethodDelete, "/api/playback/progress", nil},
		{http.MethodDelete, "/api/playback/progress?track_id=%20%20", nil},
	} {
		req := httptest.NewRequest(tc.method, tc.path, nil)
		req.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
		rec := httptest.NewRecorder()
		srv.ServeHTTP(rec, req)
		if rec.Code != http.StatusBadRequest {
			t.Fatalf("expected 400 for %s %s, got %d %s", tc.method, tc.path, rec.Code, rec.Body.String())
		}
	}
	code, _, _ := putProgressRaw(t, srv, map[string]any{"track_id": "   ", "position_ms": 1000, "duration_ms": 10000})
	if code != http.StatusBadRequest {
		t.Fatalf("expected 400 for blank track_id on PUT, got %d", code)
	}

	// 2. Unsyncable prefixes (device:, radio_, mk:) are gracefully skipped.
	for _, tid := range []string{"device:local-1", "mk:device:local-2", "radio_fm_1", "mk:"} {
		code, putOut, rawBody := putProgressRaw(t, srv, map[string]any{
			"track_id":    tid,
			"position_ms": 30000,
			"duration_ms": 120000,
		})
		if code != http.StatusOK || putOut["ok"] != true || putOut["ignored"] != true || putOut["item"] != nil {
			t.Fatalf("PUT unsyncable %q unexpected: %d %s", tid, code, string(rawBody))
		}

		lkRec := httptest.NewRecorder()
		srv.ServeHTTP(lkRec, httptest.NewRequest(http.MethodGet, "/api/playback/progress/lookup?track_id="+url.QueryEscape(tid), nil))
		var lk map[string]any
		_ = json.Unmarshal(lkRec.Body.Bytes(), &lk)
		if lkRec.Code != http.StatusOK || lk["found"] != false || lk["track_key"] != "" || lk["item"] != nil {
			t.Fatalf("lookup unsyncable %q unexpected: %d %s", tid, lkRec.Code, lkRec.Body.String())
		}

		delReq := httptest.NewRequest(http.MethodDelete, "/api/playback/progress?track_id="+url.QueryEscape(tid), nil)
		delReq.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
		delRec := httptest.NewRecorder()
		srv.ServeHTTP(delRec, delReq)
		var delOut map[string]any
		_ = json.Unmarshal(delRec.Body.Bytes(), &delOut)
		if delRec.Code != http.StatusOK || delOut["ok"] != true || delOut["deleted"] != false || delOut["track_key"] != "" {
			t.Fatalf("DELETE unsyncable %q unexpected: %d %s", tid, delRec.Code, delRec.Body.String())
		}
	}

	// 3. Stale client_updated_at must not overwrite newer record; valid newer write backfills empty metadata.
	code, _, _ = putProgressRaw(t, srv, map[string]any{
		"track_id":          "navidrome-99",
		"title":             "Long Podcast",
		"artist":            "Speaker",
		"album":             "Series",
		"cover":             "/api/navidrome/cover/99",
		"position_ms":       50000,
		"duration_ms":       300000,
		"client_updated_at": 5000,
	})
	if code != http.StatusOK {
		t.Fatalf("PUT initial failed: %d", code)
	}
	code, staleOut, _ := putProgressRaw(t, srv, map[string]any{
		"track_id":          "99",
		"source":            "navidrome",
		"title":             "Old Title",
		"position_ms":       12000,
		"duration_ms":       300000,
		"client_updated_at": 4000,
	})
	if code != http.StatusOK || staleOut["ignored"] != true {
		t.Fatalf("expected stale write ignored, got %d %v", code, staleOut)
	}
	if staleOut["item"].(map[string]any)["position_ms"] != float64(50000) ||
		staleOut["item"].(map[string]any)["title"] != "Long Podcast" {
		t.Fatalf("stale write modified existing item: %v", staleOut)
	}

	// 4. Negative position clamped & near-end auto-completion zeroes position_ms.
	code, negOut, _ := putProgressRaw(t, srv, map[string]any{
		"track_id":          "asset:short-clip",
		"position_ms":       -100,
		"duration_ms":       -50,
		"client_updated_at": 100,
	})
	if code != http.StatusOK {
		t.Fatalf("PUT negative clamp failed: %d", code)
	}
	if negItem := negOut["item"].(map[string]any); negItem["position_ms"] != float64(0) || negItem["duration_ms"] != float64(0) || negItem["completed"] != false {
		t.Fatalf("unexpected negative clamp item: %v", negItem)
	}

	// Short track (<15s) at 99% does NOT auto-complete unless completed=true.
	code, shortOut, _ := putProgressRaw(t, srv, map[string]any{
		"track_id":          "asset:short-10s",
		"position_ms":       9900,
		"duration_ms":       10000,
		"client_updated_at": 100,
	})
	if code != http.StatusOK || shortOut["item"].(map[string]any)["completed"] != false {
		t.Fatalf("expected <15s track not auto-completed, got %v", shortOut)
	}

	// Track >= 15s within 5s of end (or >= 98%) auto-completes and zeroes position_ms.
	code, doneOut, _ := putProgressRaw(t, srv, map[string]any{
		"track_id":          "navidrome-99",
		"position_ms":       350000, // exceeds duration 300000 -> clamped -> >= 98% -> completed=true, pos=0
		"duration_ms":       0,      // backfilled to 300000 from existing record
		"client_updated_at": 6000,
	})
	if code != http.StatusOK || doneOut["ignored"] != false {
		t.Fatalf("PUT completion failed: %d %v", code, doneOut)
	}
	doneItem := doneOut["item"].(map[string]any)
	if doneItem["completed"] != true || doneItem["position_ms"] != float64(0) ||
		doneItem["duration_ms"] != float64(300000) || doneItem["title"] != "Long Podcast" {
		t.Fatalf("unexpected auto-completed item: %v", doneItem)
	}
}

func TestPlaybackProgressListBatchDeleteAndAuthCSRF(t *testing.T) {
	srv, _, _ := newTestServer(t, nil)

	// Empty list returns [] rather than null.
	emptyRec := httptest.NewRecorder()
	srv.ServeHTTP(emptyRec, httptest.NewRequest(http.MethodGet, "/api/playback/progress", nil))
	if emptyRec.Code != http.StatusOK || strings.TrimSpace(emptyRec.Body.String()) != `{"items":[]}` {
		t.Fatalf("expected empty items array JSON, got %d %s", emptyRec.Code, emptyRec.Body.String())
	}

	// Seed 3 records: one completed, two unfinished.
	_, _, _ = putProgressRaw(t, srv, map[string]any{"track_id": "navidrome-done", "position_ms": 1000, "duration_ms": 60000, "completed": true})
	_, _, _ = putProgressRaw(t, srv, map[string]any{"track_id": "asset:one", "position_ms": 12000, "duration_ms": 60000})
	_, _, _ = putProgressRaw(t, srv, map[string]any{"track_id": "navidrome-two", "position_ms": 22000, "duration_ms": 60000})

	// unfinished_only=1 excludes completed track.
	unfinRec := httptest.NewRecorder()
	srv.ServeHTTP(unfinRec, httptest.NewRequest(http.MethodGet, "/api/playback/progress?unfinished_only=1", nil))
	var unfinDTO model.PlaybackProgressListDTO
	if err := json.Unmarshal(unfinRec.Body.Bytes(), &unfinDTO); err != nil {
		t.Fatalf("decode unfinished list: %v", err)
	}
	if len(unfinDTO.Items) != 2 {
		t.Fatalf("expected 2 unfinished items, got %d (%+v)", len(unfinDTO.Items), unfinDTO.Items)
	}

	// track_ids batch query preserves non-empty input order and skips unknown/unsyncable.
	batchRec := httptest.NewRecorder()
	srv.ServeHTTP(batchRec, httptest.NewRequest(http.MethodGet, "/api/playback/progress?track_ids=local-one,,device:x,missing-x,mk:navidrome-two", nil))
	var batchDTO model.PlaybackProgressListDTO
	if err := json.Unmarshal(batchRec.Body.Bytes(), &batchDTO); err != nil {
		t.Fatalf("decode batch list: %v", err)
	}
	if len(batchDTO.Items) != 2 || batchDTO.Items[0].TrackKey != "asset:one" || batchDTO.Items[1].TrackKey != "navidrome:two" {
		t.Fatalf("unexpected batch order/result: %+v", batchDTO.Items)
	}

	// Delete removes record.
	delReq := httptest.NewRequest(http.MethodDelete, "/api/playback/progress?track_id=mk:asset:one", nil)
	delReq.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
	delRec := httptest.NewRecorder()
	srv.ServeHTTP(delRec, delReq)
	var delDTO model.PlaybackProgressDeleteDTO
	_ = json.Unmarshal(delRec.Body.Bytes(), &delDTO)
	if delRec.Code != http.StatusOK || !delDTO.OK || !delDTO.Deleted || delDTO.TrackKey != "asset:one" {
		t.Fatalf("unexpected delete response: %d %s", delRec.Code, delRec.Body.String())
	}

	// Auth & CSRF enforcement.
	authSrv, _, _ := newTestServer(t, func(d *Dependencies, _ string) {
		d.AuthEnabled = true
		d.AuthUserDigest = sha256.Sum256([]byte("admin"))
		d.AuthPassDigest = sha256.Sum256([]byte("secret-pass"))
	})

	// GET without auth -> 401.
	for _, path := range []string{"/api/playback/progress", "/api/playback/progress/lookup?track_id=navidrome-1"} {
		rec := httptest.NewRecorder()
		authSrv.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, path, nil))
		if rec.Code != http.StatusUnauthorized {
			t.Fatalf("expected 401 for unauthenticated GET %s, got %d", path, rec.Code)
		}
	}

	// PUT/DELETE without CSRF and without Bearer -> 403.
	for _, tc := range []struct {
		method string
		path   string
		body   string
	}{
		{http.MethodPut, "/api/playback/progress", `{"track_id":"navidrome-1","position_ms":1000,"duration_ms":20000}`},
		{http.MethodDelete, "/api/playback/progress?track_id=navidrome-1", ""},
	} {
		req := httptest.NewRequest(tc.method, tc.path, strings.NewReader(tc.body))
		rec := httptest.NewRecorder()
		authSrv.ServeHTTP(rec, req)
		if rec.Code != http.StatusForbidden {
			t.Fatalf("expected 403 missing CSRF for %s %s, got %d %s", tc.method, tc.path, rec.Code, rec.Body.String())
		}
	}

	// App login to get Bearer token -> works without CSRF header.
	loginReq := httptest.NewRequest(http.MethodPost, "/api/auth/login", strings.NewReader(`{"username":"admin","password":"secret-pass","client_type":"app","device_name":"iPhone"}`))
	loginReq.Header.Set("Content-Type", "application/json")
	loginReq.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
	loginRec := httptest.NewRecorder()
	authSrv.ServeHTTP(loginRec, loginReq)
	if loginRec.Code != http.StatusOK {
		t.Fatalf("app login status=%d %s", loginRec.Code, loginRec.Body.String())
	}
	var loginBody map[string]any
	_ = json.Unmarshal(loginRec.Body.Bytes(), &loginBody)
	token, _ := loginBody["token"].(string)
	if token == "" {
		t.Fatalf("expected non-empty bearer token: %v", loginBody)
	}

	putBearer := httptest.NewRequest(http.MethodPut, "/api/playback/progress", strings.NewReader(`{"track_id":"navidrome-1","position_ms":15000,"duration_ms":90000}`))
	putBearer.Header.Set("Content-Type", "application/json")
	putBearer.Header.Set("Authorization", "Bearer "+token)
	putBearerRec := httptest.NewRecorder()
	authSrv.ServeHTTP(putBearerRec, putBearer)
	if putBearerRec.Code != http.StatusOK {
		t.Fatalf("bearer PUT failed: %d %s", putBearerRec.Code, putBearerRec.Body.String())
	}

	getBearer := httptest.NewRequest(http.MethodGet, "/api/playback/progress/lookup?track_id=1&source=navidrome", nil)
	getBearer.Header.Set("Authorization", "Bearer "+token)
	getBearerRec := httptest.NewRecorder()
	authSrv.ServeHTTP(getBearerRec, getBearer)
	if getBearerRec.Code != http.StatusOK || !strings.Contains(getBearerRec.Body.String(), `"found":true`) {
		t.Fatalf("bearer lookup failed: %d %s", getBearerRec.Code, getBearerRec.Body.String())
	}

	// Web session cookie + CSRF header works on PUT/GET/DELETE.
	webLoginReq := httptest.NewRequest(http.MethodPost, "/api/auth/login", strings.NewReader(`{"username":"admin","password":"secret-pass"}`))
	webLoginReq.Header.Set("Content-Type", "application/json")
	webLoginReq.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
	webLoginRec := httptest.NewRecorder()
	authSrv.ServeHTTP(webLoginRec, webLoginReq)
	if webLoginRec.Code != http.StatusOK {
		t.Fatalf("web login status=%d %s", webLoginRec.Code, webLoginRec.Body.String())
	}
	var sessionCookie *http.Cookie
	for _, c := range webLoginRec.Result().Cookies() {
		if c.Name == auth.SessionCookieName && c.Path == "/api" && c.Value != "" {
			sessionCookie = c
			break
		}
	}
	if sessionCookie == nil {
		t.Fatal("expected session cookie from web login")
	}

	// Cookie-authenticated PUT without CSRF header -> 403.
	cookieNoCSRF := httptest.NewRequest(http.MethodPut, "/api/playback/progress", strings.NewReader(`{"track_id":"asset:web-1","position_ms":25000,"duration_ms":90000}`))
	cookieNoCSRF.Header.Set("Content-Type", "application/json")
	cookieNoCSRF.AddCookie(sessionCookie)
	cookieNoCSRFRec := httptest.NewRecorder()
	authSrv.ServeHTTP(cookieNoCSRFRec, cookieNoCSRF)
	if cookieNoCSRFRec.Code != http.StatusForbidden {
		t.Fatalf("expected 403 for cookie PUT without CSRF, got %d %s", cookieNoCSRFRec.Code, cookieNoCSRFRec.Body.String())
	}

	webPut := httptest.NewRequest(http.MethodPut, "/api/playback/progress", strings.NewReader(`{"track_id":"asset:web-1","position_ms":25000,"duration_ms":90000}`))
	webPut.Header.Set("Content-Type", "application/json")
	webPut.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
	webPut.AddCookie(sessionCookie)
	webPutRec := httptest.NewRecorder()
	authSrv.ServeHTTP(webPutRec, webPut)
	if webPutRec.Code != http.StatusOK {
		t.Fatalf("web cookie PUT failed: %d %s", webPutRec.Code, webPutRec.Body.String())
	}

	webDel := httptest.NewRequest(http.MethodDelete, "/api/playback/progress?track_id=asset:web-1", nil)
	webDel.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
	webDel.AddCookie(sessionCookie)
	webDelRec := httptest.NewRecorder()
	authSrv.ServeHTTP(webDelRec, webDel)
	if webDelRec.Code != http.StatusOK || !strings.Contains(webDelRec.Body.String(), `"deleted":true`) {
		t.Fatalf("web cookie DELETE failed: %d %s", webDelRec.Code, webDelRec.Body.String())
	}

	// ReadOnly mode rejects PUT/DELETE with 403.
	roSrv, _, _ := newTestServer(t, func(d *Dependencies, _ string) {
		d.ReadOnly = true
	})
	roCode, _, _ := putProgressRaw(t, roSrv, map[string]any{"track_id": "navidrome-1", "position_ms": 1000, "duration_ms": 20000})
	if roCode != http.StatusForbidden {
		t.Fatalf("expected 403 on PUT in ReadOnly mode, got %d", roCode)
	}
	roDelReq := httptest.NewRequest(http.MethodDelete, "/api/playback/progress?track_id=navidrome-1", nil)
	roDelReq.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
	roDelRec := httptest.NewRecorder()
	roSrv.ServeHTTP(roDelRec, roDelReq)
	if roDelRec.Code != http.StatusForbidden {
		t.Fatalf("expected 403 on DELETE in ReadOnly mode, got %d", roDelRec.Code)
	}
}

func TestPreferencesResumeMinDurationSecSanitizationAndPersistence(t *testing.T) {
	srv, _, _ := newTestServer(t, nil)

	putPrefs := func(body string) model.UIPreferencesDTO {
		t.Helper()
		req := httptest.NewRequest(http.MethodPut, "/api/preferences", strings.NewReader(body))
		req.Header.Set("Content-Type", "application/json")
		req.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
		rec := httptest.NewRecorder()
		srv.ServeHTTP(rec, req)
		if rec.Code != http.StatusOK {
			t.Fatalf("PUT /api/preferences status=%d %s", rec.Code, rec.Body.String())
		}
		var out model.UIPreferencesDTO
		if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
			t.Fatalf("decode prefs: %v", err)
		}
		return out
	}

	// < -1 clamps to -1 (disabled).
	p1 := putPrefs(`{"player":{"resume_min_duration_sec":-42}}`)
	if p1.Player == nil || p1.Player.ResumeMinDurationSec == nil || *p1.Player.ResumeMinDurationSec != -1 {
		t.Fatalf("expected -1, got %+v", p1.Player)
	}

	// > 3600 clamps to 3600.
	p2 := putPrefs(`{"player":{"resume_min_duration_sec":9999}}`)
	if p2.Player == nil || p2.Player.ResumeMinDurationSec == nil || *p2.Player.ResumeMinDurationSec != 3600 {
		t.Fatalf("expected 3600, got %+v", p2.Player)
	}

	// Valid preset 300 persists across partial updates and GET /api/preferences.
	_ = putPrefs(`{"player":{"resume_min_duration_sec":300}}`)
	_ = putPrefs(`{"player":{"volume":0.8}}`)

	getRec := httptest.NewRecorder()
	srv.ServeHTTP(getRec, httptest.NewRequest(http.MethodGet, "/api/preferences", nil))
	if getRec.Code != http.StatusOK {
		t.Fatalf("GET /api/preferences status=%d", getRec.Code)
	}
	var got model.UIPreferencesDTO
	if err := json.Unmarshal(getRec.Body.Bytes(), &got); err != nil {
		t.Fatalf("decode GET prefs: %v", err)
	}
	if got.Player == nil || got.Player.ResumeMinDurationSec == nil || *got.Player.ResumeMinDurationSec != 300 ||
		got.Player.Volume == nil || *got.Player.Volume != 0.8 {
		t.Fatalf("unexpected persisted preferences: %+v", got.Player)
	}
}

func TestPlaybackProgressCoverSanitization(t *testing.T) {
	cases := []struct {
		name string
		in   string
		want string
	}{
		{name: "blank", in: "   ", want: ""},
		{name: "bare_navidrome_id", in: "mf-123", want: "mf-123"},
		{name: "relative_local_cover_strip_media_token", in: "/api/files/cover?path=asset%3Aa1&v=42&media_token=exp.sig", want: "/api/files/cover?path=asset%3Aa1&v=42"},
		{name: "relative_navidrome_cover_strip_media_token", in: "/api/navidrome/cover/c1?media_token=exp.sig", want: "/api/navidrome/cover/c1"},
		{name: "absolute_melokeep_cover_strip_origin_and_token", in: "http://192.168.1.20:8090/api/files/cover?path=asset%3Aa1&v=42&media_token=exp.sig", want: "/api/files/cover?path=asset%3Aa1&v=42"},
		{name: "subsonic_get_cover_art_with_auth", in: "https://navidrome.local/rest/getCoverArt.view?id=al-9&u=admin&t=deadbeef&s=saltsalt&v=1.16.1&c=MeloKeep&f=json", want: "/api/navidrome/cover/al-9"},
		{name: "external_cdn_preserves_signed_query", in: "https://i1.hdslb.com/bfs/archive/abc.jpg?t=123&s=xyz", want: "https://i1.hdslb.com/bfs/archive/abc.jpg?t=123&s=xyz"},
		{name: "external_url_strip_media_token_only", in: "https://cdn.example.com/art.jpg?foo=1&media_token=tok", want: "https://cdn.example.com/art.jpg?foo=1"},
	}
	for _, tc := range cases {
		if got := sanitizePlaybackProgressCover(tc.in); got != tc.want {
			t.Errorf("%s: sanitizePlaybackProgressCover(%q) = %q, want %q", tc.name, tc.in, got, tc.want)
		}
	}

	srv, _, _ := newTestServer(t, nil)
	code, out, _ := putProgressRaw(t, srv, map[string]any{
		"track_id":          "asset:cov-1",
		"title":             "Cover Track",
		"cover":             "https://10.0.0.8:8090/api/files/cover?path=asset%3Acov-1&v=99&media_token=1700000000.deadbeef",
		"position_ms":       18000,
		"duration_ms":       120000,
		"client_updated_at": 1000,
	})
	if code != http.StatusOK {
		t.Fatalf("PUT failed: %d %v", code, out)
	}
	if item := out["item"].(map[string]any); item["cover"] != "/api/files/cover?path=asset%3Acov-1&v=99" {
		t.Fatalf("expected sanitized cover persisted, got %v", item["cover"])
	}

	// Empty cover after sanitizing auth-only Subsonic URL without id preserves existing cover.
	code, out2, _ := putProgressRaw(t, srv, map[string]any{
		"track_id":          "asset:cov-1",
		"cover":             "https://navidrome.local/rest/getCoverArt.view?u=admin&t=deadbeef&s=salt",
		"position_ms":       25000,
		"duration_ms":       120000,
		"client_updated_at": 2000,
	})
	if code != http.StatusOK {
		t.Fatalf("PUT 2 failed: %d %v", code, out2)
	}
	if item := out2["item"].(map[string]any); item["cover"] != "/api/files/cover?path=asset%3Acov-1&v=99" {
		t.Fatalf("expected existing sanitized cover preserved, got %v", item["cover"])
	}
}

func TestPlaybackProgressHTTPFastClockClampAndZeroTimestampProtection(t *testing.T) {
	srv, _, _ := newTestServer(t, nil)

	nowMS := time.Now().UTC().UnixMilli()
	farFutureMS := nowMS + 24*time.Hour.Milliseconds()

	// 1. Fast-clock client (+24h) is clamped to server time and does not permanently block normal clients.
	code, fastOut, _ := putProgressRaw(t, srv, map[string]any{
		"track_id":          "navidrome-clock-1",
		"title":             "Clock Test",
		"position_ms":       30000,
		"duration_ms":       300000,
		"client_updated_at": farFutureMS,
	})
	if code != http.StatusOK || fastOut["ignored"] != false {
		t.Fatalf("fast-clock PUT failed: code=%d body=%v", code, fastOut)
	}
	fastItem := fastOut["item"].(map[string]any)
	clampedTS := int64(fastItem["client_updated_at"].(float64))
	serverUpdatedTS := int64(fastItem["updated_at"].(float64))
	if clampedTS != serverUpdatedTS {
		t.Fatalf("expected far-future client_updated_at clamped to server updated_at (%d), got %d", serverUpdatedTS, clampedTS)
	}

	// 2. Normal-clock client writing immediately afterwards succeeds.
	normalTS := time.Now().UTC().UnixMilli() + 1000
	code, normalOut, _ := putProgressRaw(t, srv, map[string]any{
		"track_id":          "navidrome-clock-1",
		"position_ms":       55000,
		"duration_ms":       300000,
		"client_updated_at": normalTS,
	})
	if code != http.StatusOK || normalOut["ignored"] != false {
		t.Fatalf("normal-clock PUT after fast-clock PUT should succeed: code=%d body=%v", code, normalOut)
	}
	if normalOut["item"].(map[string]any)["position_ms"] != float64(55000) {
		t.Fatalf("expected position_ms=55000, got %v", normalOut["item"])
	}

	// 3. Explicit client_updated_at=0 MUST NOT bypass stale protection.
	code, zeroOut, _ := putProgressRaw(t, srv, map[string]any{
		"track_id":          "navidrome-clock-1",
		"position_ms":       5000,
		"duration_ms":       300000,
		"client_updated_at": 0,
	})
	if code != http.StatusOK || zeroOut["ignored"] != true {
		t.Fatalf("expected client_updated_at=0 ignored, got code=%d body=%v", code, zeroOut)
	}
	if zeroOut["item"].(map[string]any)["position_ms"] != float64(55000) {
		t.Fatalf("client_updated_at=0 mutated position_ms: %v", zeroOut["item"])
	}

	// 4. Omitting client_updated_at MUST also NOT bypass stale protection.
	code, omittedOut, _ := putProgressRaw(t, srv, map[string]any{
		"track_id":    "navidrome-clock-1",
		"position_ms": 8000,
		"duration_ms": 300000,
	})
	if code != http.StatusOK || omittedOut["ignored"] != true {
		t.Fatalf("expected omitted client_updated_at ignored, got code=%d body=%v", code, omittedOut)
	}
	if omittedOut["item"].(map[string]any)["position_ms"] != float64(55000) {
		t.Fatalf("omitted client_updated_at mutated position_ms: %v", omittedOut["item"])
	}
}

func TestPreferencesContinueListeningFieldsClampAndCompat(t *testing.T) {
	srv, _, _ := newTestServer(t, nil)

	putPrefs := func(body string) (model.UIPreferencesDTO, string) {
		t.Helper()
		req := httptest.NewRequest(http.MethodPut, "/api/preferences", strings.NewReader(body))
		req.Header.Set("Content-Type", "application/json")
		req.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
		rec := httptest.NewRecorder()
		srv.ServeHTTP(rec, req)
		if rec.Code != http.StatusOK {
			t.Fatalf("PUT /api/preferences status=%d %s", rec.Code, rec.Body.String())
		}
		var out model.UIPreferencesDTO
		if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
			t.Fatalf("decode prefs: %v", err)
		}
		return out, rec.Body.String()
	}

	getPrefs := func() (model.UIPreferencesDTO, string) {
		t.Helper()
		rec := httptest.NewRecorder()
		srv.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/api/preferences", nil))
		if rec.Code != http.StatusOK {
			t.Fatalf("GET /api/preferences status=%d %s", rec.Code, rec.Body.String())
		}
		var out model.UIPreferencesDTO
		if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
			t.Fatalf("decode GET prefs: %v", err)
		}
		return out, rec.Body.String()
	}

	// 1. Legacy client sends only resume_min_duration_sec = -1; new fields stay omitted.
	pLegacy, rawLegacy := putPrefs(`{"player":{"resume_min_duration_sec":-1}}`)
	if pLegacy.Player == nil || pLegacy.Player.ResumeMinDurationSec == nil || *pLegacy.Player.ResumeMinDurationSec != -1 {
		t.Fatalf("expected legacy resume_min_duration_sec=-1, got %+v", pLegacy.Player)
	}
	if pLegacy.Player.ContinueListeningEnabled != nil || pLegacy.Player.ContinueListeningMinPositionSec != nil {
		t.Fatalf("legacy write should not invent new fields: %s", rawLegacy)
	}

	// 2. Clamp boundaries for continue_listening_min_position_sec: <5 -> 5, >300 -> 300.
	pLow, _ := putPrefs(`{"player":{"continue_listening_min_position_sec":0}}`)
	if pLow.Player == nil || pLow.Player.ContinueListeningMinPositionSec == nil || *pLow.Player.ContinueListeningMinPositionSec != 5 {
		t.Fatalf("expected min_position_sec clamped to 5, got %+v", pLow.Player)
	}
	pNeg, _ := putPrefs(`{"player":{"continue_listening_min_position_sec":-12}}`)
	if pNeg.Player.ContinueListeningMinPositionSec == nil || *pNeg.Player.ContinueListeningMinPositionSec != 5 {
		t.Fatalf("expected negative min_position_sec clamped to 5, got %+v", pNeg.Player)
	}
	pHigh, _ := putPrefs(`{"player":{"continue_listening_min_position_sec":999}}`)
	if pHigh.Player.ContinueListeningMinPositionSec == nil || *pHigh.Player.ContinueListeningMinPositionSec != 300 {
		t.Fatalf("expected >300 min_position_sec clamped to 300, got %+v", pHigh.Player)
	}

	// 3. Write all 5 new fields + resume_min_duration_sec (including explicit false values).
	pFull, rawFull := putPrefs(`{
		"player": {
			"resume_min_duration_sec": 600,
			"continue_listening_enabled": true,
			"continue_listening_show_entry": false,
			"continue_listening_auto_resume": true,
			"continue_listening_record_on_skip": false,
			"continue_listening_min_position_sec": 30
		}
	}`)
	if pFull.Player == nil ||
		pFull.Player.ResumeMinDurationSec == nil || *pFull.Player.ResumeMinDurationSec != 600 ||
		pFull.Player.ContinueListeningEnabled == nil || *pFull.Player.ContinueListeningEnabled != true ||
		pFull.Player.ContinueListeningShowEntry == nil || *pFull.Player.ContinueListeningShowEntry != false ||
		pFull.Player.ContinueListeningAutoResume == nil || *pFull.Player.ContinueListeningAutoResume != true ||
		pFull.Player.ContinueListeningRecordOnSkip == nil || *pFull.Player.ContinueListeningRecordOnSkip != false ||
		pFull.Player.ContinueListeningMinPositionSec == nil || *pFull.Player.ContinueListeningMinPositionSec != 30 {
		t.Fatalf("unexpected full continue-listening prefs: %+v raw=%s", pFull.Player, rawFull)
	}
	if !strings.Contains(rawFull, `"continue_listening_show_entry":false`) ||
		!strings.Contains(rawFull, `"continue_listening_record_on_skip":false`) {
		t.Fatalf("explicit false booleans must serialize in JSON: %s", rawFull)
	}

	// 4. Partial update toggling continue_listening_enabled=false without resume_min_duration_sec
	// preserves existing resume_min_duration_sec and other fields without breaking legacy clients.
	pToggle, rawToggle := putPrefs(`{"player":{"continue_listening_enabled":false}}`)
	if pToggle.Player.ContinueListeningEnabled == nil || *pToggle.Player.ContinueListeningEnabled != false ||
		pToggle.Player.ResumeMinDurationSec == nil || *pToggle.Player.ResumeMinDurationSec != 600 ||
		pToggle.Player.ContinueListeningShowEntry == nil || *pToggle.Player.ContinueListeningShowEntry != false ||
		pToggle.Player.ContinueListeningAutoResume == nil || *pToggle.Player.ContinueListeningAutoResume != true ||
		pToggle.Player.ContinueListeningRecordOnSkip == nil || *pToggle.Player.ContinueListeningRecordOnSkip != false ||
		pToggle.Player.ContinueListeningMinPositionSec == nil || *pToggle.Player.ContinueListeningMinPositionSec != 30 {
		t.Fatalf("partial disable mutated unrelated fields: %+v raw=%s", pToggle.Player, rawToggle)
	}

	// 5. Updating another unrelated player preference preserves all 6 continue-listening fields across GET.
	_, _ = putPrefs(`{"player":{"volume":0.75,"continue_listening_record_on_skip":true,"continue_listening_min_position_sec":60}}`)
	got, rawGot := getPrefs()
	if got.Player == nil ||
		got.Player.Volume == nil || *got.Player.Volume != 0.75 ||
		got.Player.ResumeMinDurationSec == nil || *got.Player.ResumeMinDurationSec != 600 ||
		got.Player.ContinueListeningEnabled == nil || *got.Player.ContinueListeningEnabled != false ||
		got.Player.ContinueListeningShowEntry == nil || *got.Player.ContinueListeningShowEntry != false ||
		got.Player.ContinueListeningAutoResume == nil || *got.Player.ContinueListeningAutoResume != true ||
		got.Player.ContinueListeningRecordOnSkip == nil || *got.Player.ContinueListeningRecordOnSkip != true ||
		got.Player.ContinueListeningMinPositionSec == nil || *got.Player.ContinueListeningMinPositionSec != 60 {
		t.Fatalf("unexpected persisted prefs on GET: %+v raw=%s", got.Player, rawGot)
	}

	// 6. Explicitly sending both continue_listening_enabled=false and resume_min_duration_sec=-1 persists both.
	pDisabledBoth, _ := putPrefs(`{"player":{"continue_listening_enabled":false,"resume_min_duration_sec":-1}}`)
	if pDisabledBoth.Player.ContinueListeningEnabled == nil || *pDisabledBoth.Player.ContinueListeningEnabled != false ||
		pDisabledBoth.Player.ResumeMinDurationSec == nil || *pDisabledBoth.Player.ResumeMinDurationSec != -1 {
		t.Fatalf("expected both disabled fields persisted, got %+v", pDisabledBoth.Player)
	}
}

func TestPlaybackProgressDeleteAllReadOnlyAndSingleCompat(t *testing.T) {
	srv, _, _ := newTestServer(t, nil)

	doDelete := func(s *Server, path string) (int, model.PlaybackProgressDeleteDTO, string) {
		t.Helper()
		req := httptest.NewRequest(http.MethodDelete, path, nil)
		req.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
		rec := httptest.NewRecorder()
		s.ServeHTTP(rec, req)
		var dto model.PlaybackProgressDeleteDTO
		_ = json.Unmarshal(rec.Body.Bytes(), &dto)
		return rec.Code, dto, rec.Body.String()
	}

	// 1. Clear on empty table succeeds with deleted=false, deleted_count=0, track_key="".
	for _, query := range []string{"all=true", "all=TRUE", "all=1"} {
		code, dto, raw := doDelete(srv, "/api/playback/progress?"+query)
		if code != http.StatusOK || !dto.OK || dto.Deleted || dto.DeletedCount != 0 || dto.TrackKey != "" {
			t.Fatalf("empty clear (%s) unexpected: code=%d dto=%+v raw=%s", query, code, dto, raw)
		}
	}

	// 2. all=false / all=0 without track_id still fails with 400.
	for _, query := range []string{"all=false", "all=0"} {
		code, _, raw := doDelete(srv, "/api/playback/progress?"+query)
		if code != http.StatusBadRequest {
			t.Fatalf("expected 400 for %s without track_id, got %d %s", query, code, raw)
		}
	}

	// 3. Seed 3 tracks, delete 1 by track_id, verify single delete compatibility and remaining 2 intact.
	_, _, _ = putProgressRaw(t, srv, map[string]any{"track_id": "navidrome-10", "position_ms": 40000, "duration_ms": 600000})
	_, _, _ = putProgressRaw(t, srv, map[string]any{"track_id": "asset:ep-2", "position_ms": 90000, "duration_ms": 900000})
	_, _, _ = putProgressRaw(t, srv, map[string]any{"track_id": "provider:bilibili:BV9", "position_ms": 5000, "duration_ms": 600000, "completed": true})

	code, singleDTO, raw := doDelete(srv, "/api/playback/progress?track_id=navidrome-10")
	if code != http.StatusOK || !singleDTO.OK || !singleDTO.Deleted || singleDTO.DeletedCount != 1 || singleDTO.TrackKey != "navidrome:10" {
		t.Fatalf("single delete unexpected: code=%d dto=%+v raw=%s", code, singleDTO, raw)
	}
	// Deleting non-existent single track returns deleted=false, deleted_count=0.
	code, missDTO, raw := doDelete(srv, "/api/playback/progress?track_id=navidrome-10")
	if code != http.StatusOK || !missDTO.OK || missDTO.Deleted || missDTO.DeletedCount != 0 || missDTO.TrackKey != "navidrome:10" {
		t.Fatalf("single delete miss unexpected: code=%d dto=%+v raw=%s", code, missDTO, raw)
	}

	// 4. DELETE ?all=true clears all remaining records (including completed) and reports exact count.
	code, allDTO, raw := doDelete(srv, "/api/playback/progress?all=true")
	if code != http.StatusOK || !allDTO.OK || !allDTO.Deleted || allDTO.DeletedCount != 2 || allDTO.TrackKey != "" {
		t.Fatalf("clear all unexpected: code=%d dto=%+v raw=%s", code, allDTO, raw)
	}
	listRec := httptest.NewRecorder()
	srv.ServeHTTP(listRec, httptest.NewRequest(http.MethodGet, "/api/playback/progress", nil))
	if listRec.Code != http.StatusOK || strings.TrimSpace(listRec.Body.String()) != `{"items":[]}` {
		t.Fatalf("expected empty progress list after clear all, got %d %s", listRec.Code, listRec.Body.String())
	}

	// 5. Subsequent clear with all=1 returns deleted=false, deleted_count=0.
	code, againDTO, raw := doDelete(srv, "/api/playback/progress?all=1")
	if code != http.StatusOK || !againDTO.OK || againDTO.Deleted || againDTO.DeletedCount != 0 || againDTO.TrackKey != "" {
		t.Fatalf("second clear unexpected: code=%d dto=%+v raw=%s", code, againDTO, raw)
	}

	// 6. ReadOnly mode rejects DELETE ?all=true with 403 and preserves stored records.
	roSrv, roStore, _ := newTestServer(t, func(d *Dependencies, _ string) {
		d.ReadOnly = true
	})
	if _, _, err := roStore.UpsertPlaybackProgress(context.Background(), store.PlaybackProgressRecord{
		TrackKey:        "navidrome:ro-1",
		RawTrackID:      "navidrome-ro-1",
		Source:          "navidrome",
		SourceID:        "ro-1",
		PositionMS:      35000,
		DurationMS:      600000,
		ClientUpdatedAt: 1000,
		UpdatedAt:       1000,
	}); err != nil {
		t.Fatalf("seed readonly store: %v", err)
	}
	code, _, raw = doDelete(roSrv, "/api/playback/progress?all=true")
	if code != http.StatusForbidden {
		t.Fatalf("expected 403 on DELETE ?all=true in ReadOnly mode, got %d %s", code, raw)
	}
	if _, found, err := roStore.GetPlaybackProgress(context.Background(), "navidrome:ro-1"); err != nil || !found {
		t.Fatalf("readonly clear-all should not remove record: found=%v err=%v", found, err)
	}
}
