package auth_test

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/agonie0v0/melokeep/internal/auth"
	"github.com/agonie0v0/melokeep/internal/model"
	"github.com/agonie0v0/melokeep/internal/store"
)

func TestCSRFAndSessionCookie(t *testing.T) {
	reqNoCSRF := httptest.NewRequest(http.MethodPut, "/api/config", nil)
	err := auth.CheckCSRF(reqNoCSRF)
	if de, ok := model.AsDomainError(err); !ok || de.HTTPStatus() != 403 || de.Detail != "请求来源校验失败" {
		t.Fatalf("expected 403 CSRF error, got %v", err)
	}
	reqCSRF := httptest.NewRequest(http.MethodPut, "/api/config", nil)
	reqCSRF.Header.Set(auth.CSRFHeaderName, auth.CSRFHeaderValue)
	if err := auth.CheckCSRF(reqCSRF); err != nil {
		t.Fatalf("expected valid CSRF header, got %v", err)
	}

	sm := auth.NewSessionManager()
	if _, err := sm.ValidateRequest(reqCSRF); err == nil {
		t.Fatal("expected 401 when cookie is absent")
	} else if de, _ := model.AsDomainError(err); de.HTTPStatus() != 401 {
		t.Fatalf("expected 401, got %d", de.HTTPStatus())
	}

	tok, err := sm.Create("admin")
	if err != nil {
		t.Fatal(err)
	}
	rec := httptest.NewRecorder()
	auth.SetSessionCookie(rec, tok, false)
	cookies := rec.Result().Cookies()
	if len(cookies) != 1 || cookies[0].Name != "melokeep_session" || !cookies[0].HttpOnly || cookies[0].Path != "/api" || cookies[0].SameSite != http.SameSiteStrictMode {
		t.Fatalf("unexpected session cookie attributes: %+v", cookies)
	}

	reqAuth := httptest.NewRequest(http.MethodGet, "/api/config", nil)
	reqAuth.AddCookie(cookies[0])
	actor, err := sm.ValidateRequest(reqAuth)
	if err != nil || !actor.Authenticated || !actor.Has(auth.PermAdmin) {
		t.Fatalf("expected valid admin actor, got %+v err=%v", actor, err)
	}
}

func TestLoginRateLimiter8FailuresPer300s(t *testing.T) {
	limiter := auth.NewLoginRateLimiter()
	for i := 0; i < 8; i++ {
		if err := limiter.Allow("127.0.0.1"); err != nil {
			t.Fatalf("unexpected limit at attempt %d: %v", i+1, err)
		}
		limiter.RecordFailure("127.0.0.1")
	}
	err := limiter.Allow("127.0.0.1")
	de, ok := model.AsDomainError(err)
	if !ok || de.HTTPStatus() != 429 || de.RetryAfter != 300 || de.Detail != "登录失败次数过多，请 5 分钟后再试" {
		t.Fatalf("expected 429 rate limit with RetryAfter=300, got %v", err)
	}
	limiter.Reset("127.0.0.1")
	if err := limiter.Allow("127.0.0.1"); err != nil {
		t.Fatalf("expected reset to clear rate limit, got %v", err)
	}
}

func TestDeviceTokenLifecycleAndBearerPriority(t *testing.T) {
	ctx := context.Background()
	sm := auth.NewSessionManager()

	rawTok, rec, err := sm.CreateDeviceToken(ctx, "admin", "iPhone 15")
	if err != nil {
		t.Fatalf("CreateDeviceToken: %v", err)
	}
	if len(rec.ID) != 16 || rawTok == "" || rec.TokenHash == rawTok {
		t.Fatalf("unexpected device token metadata: raw=%q rec=%+v", rawTok, rec)
	}
	ttl := rec.ExpiresAt - rec.CreatedAt
	if ttl != int64(auth.DefaultDeviceTokenTTL.Seconds()) {
		t.Fatalf("expected 90d ttl, got %d", ttl)
	}

	// Bearer takes precedence over cookie: an invalid Bearer must reject even with valid cookie.
	cookieTok, err := sm.Create("admin")
	if err != nil {
		t.Fatal(err)
	}
	badBearerReq := httptest.NewRequest(http.MethodGet, "/api/config", nil)
	badBearerReq.Header.Set("Authorization", "Bearer invalid-token")
	badBearerReq.AddCookie(&http.Cookie{Name: auth.SessionCookieName, Value: cookieTok})
	if _, err := sm.ValidateRequest(badBearerReq); err == nil {
		t.Fatal("expected invalid Bearer to fail even when valid cookie is present")
	}

	validBearerReq := httptest.NewRequest(http.MethodGet, "/api/config", nil)
	validBearerReq.Header.Set("Authorization", "bearer "+rawTok)
	actor, err := sm.ValidateRequest(validBearerReq)
	if err != nil || !actor.Authenticated || actor.UserID != "admin" {
		t.Fatalf("expected valid Bearer actor, got %+v err=%v", actor, err)
	}

	list, err := sm.ListDeviceTokens(ctx, "admin")
	if err != nil || len(list) != 1 || list[0].ID != rec.ID {
		t.Fatalf("ListDeviceTokens: %+v err=%v", list, err)
	}

	revoked, err := sm.RevokeBearerToken(ctx, rawTok)
	if err != nil || !revoked {
		t.Fatalf("RevokeBearerToken: revoked=%v err=%v", revoked, err)
	}
	if _, ok, err := sm.ValidateBearerToken(ctx, rawTok); err != nil || ok {
		t.Fatalf("expected revoked token invalid, ok=%v err=%v", ok, err)
	}

	// Verify 90-day expiry cleanup.
	baseNow := time.Unix(1700000000, 0).UTC()
	sm.SetClock(func() time.Time { return baseNow })
	expRaw, _, err := sm.CreateDeviceToken(ctx, "admin", "Tablet")
	if err != nil {
		t.Fatal(err)
	}
	sm.SetClock(func() time.Time { return baseNow.Add(auth.DefaultDeviceTokenTTL - time.Second) })
	if _, ok, err := sm.ValidateBearerToken(ctx, expRaw); err != nil || !ok {
		t.Fatalf("expected token valid right before 90d expiry, ok=%v err=%v", ok, err)
	}
	sm.SetClock(func() time.Time { return baseNow.Add(auth.DefaultDeviceTokenTTL) })
	if _, ok, err := sm.ValidateBearerToken(ctx, expRaw); err != nil || ok {
		t.Fatalf("expected token expired at 90d boundary, ok=%v err=%v", ok, err)
	}
}

func TestMediaTokenSignVerifyAndCrossRestart(t *testing.T) {
	ctx := context.Background()
	dbPath := store.DefaultDBPath(t.TempDir())
	st, err := store.Open(ctx, store.Options{Path: dbPath})
	if err != nil {
		t.Fatalf("store.Open: %v", err)
	}
	defer st.Close()

	baseNow := time.Unix(1700000000, 0).UTC()
	sm1 := auth.NewSessionManagerWithStore(st)
	sm1.SetClock(func() time.Time { return baseNow })
	tok, exp := sm1.SignMediaToken("alice", 0)
	parts := strings.Split(tok, ".")
	if len(parts) != 2 || parts[0] != strconv.FormatInt(exp, 10) || len(parts[1]) != 64 {
		t.Fatalf("unexpected media token format: %q exp=%d", tok, exp)
	}
	if exp != baseNow.Add(auth.DefaultMediaTokenTTL).Unix() {
		t.Fatalf("expected 12h default media ttl, got exp=%d", exp)
	}

	uid, ok := sm1.VerifyMediaToken(tok)
	if !ok || uid != "alice" {
		t.Fatalf("VerifyMediaToken failed: uid=%q ok=%v", uid, ok)
	}

	// Tampered timestamp or signature must fail.
	tamperedExp := strconv.FormatInt(exp+10, 10) + "." + parts[1]
	if _, ok := sm1.VerifyMediaToken(tamperedExp); ok {
		t.Fatal("expected tampered expiry to fail verification")
	}
	tamperedSig := parts[0] + "." + strings.Repeat("0", 64)
	if _, ok := sm1.VerifyMediaToken(tamperedSig); ok {
		t.Fatal("expected tampered signature to fail verification")
	}

	// Expired token must fail when clock passes expiry.
	sm1.SetClock(func() time.Time { return baseNow.Add(auth.DefaultMediaTokenTTL) })
	if _, ok := sm1.VerifyMediaToken(tok); ok {
		t.Fatal("expected expired media token to fail verification")
	}

	// Simulate restart with a fresh SessionManager bound to the same persistent store.
	sm1.SetClock(func() time.Time { return baseNow })
	freshTok, _ := sm1.SignMediaToken("alice", time.Hour)
	sm2 := auth.NewSessionManagerWithStore(st)
	sm2.SetClock(func() time.Time { return baseNow.Add(30 * time.Minute) })
	uid2, ok2 := sm2.VerifyMediaToken(freshTok)
	if !ok2 || uid2 != "alice" {
		t.Fatalf("expected cross-restart media token verification to succeed, got uid=%q ok=%v", uid2, ok2)
	}

	// In-memory manager with distinct random secret must reject token.
	memOnly := auth.NewSessionManager()
	memOnly.SetClock(func() time.Time { return baseNow })
	if _, ok := memOnly.VerifyMediaToken(freshTok); ok {
		t.Fatal("expected isolated in-memory manager to reject token")
	}
}

func TestCredentialFingerprintRotationSessionBoundMediaTokenAndMediaReadActor(t *testing.T) {
	ctx := context.Background()
	dbPath := store.DefaultDBPath(t.TempDir())
	st, err := store.Open(ctx, store.Options{Path: dbPath})
	if err != nil {
		t.Fatalf("store.Open: %v", err)
	}
	defer st.Close()

	// 1. MediaReadActor grants ONLY PermRead (never PermAdmin or write permissions).
	ma := auth.MediaReadActor("admin")
	if !ma.Authenticated || ma.Kind != auth.ActorMediaRead || !ma.Has(auth.PermRead) {
		t.Fatalf("unexpected MediaReadActor: %+v", ma)
	}
	for _, forbidden := range []auth.Permission{auth.PermAdmin, auth.PermLocalWrite, auth.PermExternalWrite, auth.PermMaintenance} {
		if ma.Has(forbidden) {
			t.Fatalf("MediaReadActor must not have permission %s", forbidden)
		}
	}

	// 2. Credential fingerprint changes when either user or pass changes.
	fp1 := auth.ComputeCredentialFingerprintFromStrings("admin", "pass-1")
	fp2 := auth.ComputeCredentialFingerprintFromStrings("admin", "pass-2")
	fp3 := auth.ComputeCredentialFingerprintFromStrings("alice", "pass-1")
	if fp1 == "" || fp1 == fp2 || fp1 == fp3 || fp2 == fp3 {
		t.Fatalf("expected distinct non-empty fingerprints: %q %q %q", fp1, fp2, fp3)
	}
	if auth.ComputeCredentialFingerprint([32]byte{}, [32]byte{}) != "" {
		t.Fatal("expected empty fingerprint for zero digests")
	}

	// 3. Session-bound media_token for Web session revokes immediately on Delete.
	sm := auth.NewSessionManagerWithStore(st)
	sm.SetCredentialFingerprint(fp1)
	webTok, err := sm.Create("admin")
	if err != nil {
		t.Fatal(err)
	}
	uid, webSID, ok := sm.ValidateSession(webTok)
	if !ok || uid != "admin" || webSID == "" {
		t.Fatalf("ValidateSession failed: uid=%q sid=%q ok=%v", uid, webSID, ok)
	}
	webMT, _ := sm.SignMediaTokenForSession("admin", auth.MediaSessionWeb, webSID, time.Hour)
	if gotUID, valid := sm.VerifyMediaToken(webMT); !valid || gotUID != "admin" {
		t.Fatalf("expected web media_token valid before logout, got uid=%q valid=%v", gotUID, valid)
	}
	sm.Delete(webTok)
	if _, valid := sm.VerifyMediaToken(webMT); valid {
		t.Fatal("expected web media_token to become invalid immediately after web logout")
	}

	// 4. Device-bound media_token survives restart with same credentials, revokes immediately on delete or credential rotation.
	rawDev, rec, err := sm.CreateDeviceToken(ctx, "admin", "Phone")
	if err != nil {
		t.Fatal(err)
	}
	if rec.CredentialHash != fp1 {
		t.Fatalf("expected device token CredentialHash=%q, got %q", fp1, rec.CredentialHash)
	}
	devMT, _ := sm.SignMediaTokenForSession("admin", auth.MediaSessionDevice, rec.ID, time.Hour)
	unboundMT, _ := sm.SignMediaToken("admin", time.Hour)

	// Same credentials after restart -> valid.
	smSame := auth.NewSessionManagerWithStore(st)
	smSame.SetCredentialFingerprint(fp1)
	if _, valid, err := smSame.ValidateBearerToken(ctx, rawDev); err != nil || !valid {
		t.Fatalf("expected device token valid with same credentials, valid=%v err=%v", valid, err)
	}
	if gotUID, valid := smSame.VerifyMediaToken(devMT); !valid || gotUID != "admin" {
		t.Fatalf("expected device media_token valid after restart with same credentials, uid=%q valid=%v", gotUID, valid)
	}

	// Rotated password -> device token, device media_token, and unbound media_token all fail immediately.
	smRotated := auth.NewSessionManagerWithStore(st)
	smRotated.SetCredentialFingerprint(fp2)
	if _, valid, err := smRotated.ValidateBearerToken(ctx, rawDev); err != nil || valid {
		t.Fatalf("expected device token rejected after password rotation, valid=%v err=%v", valid, err)
	}
	if _, valid := smRotated.VerifyMediaToken(devMT); valid {
		t.Fatal("expected device media_token rejected after password rotation")
	}
	if _, valid := smRotated.VerifyMediaToken(unboundMT); valid {
		t.Fatal("expected unbound media_token rejected after password rotation")
	}

	// Revoking the device token invalidates its device-bound media_token immediately even under original credentials.
	if deleted, err := smSame.DeleteDeviceToken(ctx, rec.ID); err != nil || !deleted {
		t.Fatalf("DeleteDeviceToken failed: deleted=%v err=%v", deleted, err)
	}
	if _, valid := smSame.VerifyMediaToken(devMT); valid {
		t.Fatal("expected device media_token invalid immediately after device revocation")
	}
}

func TestCredentialEpochPreventsRollbackResurrectionForDeviceAndMediaTokens(t *testing.T) {
	ctx := context.Background()
	st, err := store.Open(ctx, store.Options{Path: store.DefaultDBPath(t.TempDir())})
	if err != nil {
		t.Fatalf("store.Open: %v", err)
	}
	defer st.Close()

	fpA := auth.ComputeCredentialFingerprintFromStrings("admin", "pass-A-strong")
	fpB := auth.ComputeCredentialFingerprintFromStrings("admin", "pass-B-strong")

	// 1. Simulate v1.0.32 database state (no auth_credential_epoch record yet):
	// device token and media tokens created directly under fpA.
	smLegacy := auth.NewSessionManagerWithStore(st)
	smLegacy.SetCredentialFingerprint(fpA)
	rawTokA, recA, err := smLegacy.CreateDeviceToken(ctx, "admin", "LegacyPhoneA")
	if err != nil {
		t.Fatalf("CreateDeviceToken legacy: %v", err)
	}
	devMTA, _ := smLegacy.SignMediaTokenForSession("admin", auth.MediaSessionDevice, recA.ID, time.Hour)
	unboundMTA, _ := smLegacy.SignMediaToken("admin", time.Hour)

	// 2. First v1.0.33 startup with PassA keeps v1.0.32 device & media tokens valid.
	epA1, rotated, purged, err := st.SyncAuthCredentialEpoch(ctx, fpA)
	if err != nil || rotated || purged != 0 || epA1 != fpA {
		t.Fatalf("v1.0.32 upgrade sync failed: ep=%q rotated=%v purged=%d err=%v", epA1, rotated, purged, err)
	}
	smA1 := auth.NewSessionManagerWithStore(st)
	smA1.SetCredentialEpoch(epA1)
	if smA1.CredentialEpoch() != epA1 || smA1.CredentialFingerprint() != epA1 {
		t.Fatalf("expected epoch getters consistent: %q vs %q", smA1.CredentialEpoch(), smA1.CredentialFingerprint())
	}
	if _, valid, err := smA1.ValidateBearerToken(ctx, rawTokA); err != nil || !valid {
		t.Fatalf("expected v1.0.32 device token valid after upgrade, valid=%v err=%v", valid, err)
	}
	if _, valid := smA1.VerifyMediaToken(devMTA); !valid {
		t.Fatal("expected v1.0.32 device media_token valid after upgrade")
	}
	if _, valid := smA1.VerifyMediaToken(unboundMTA); !valid {
		t.Fatal("expected v1.0.32 unbound media_token valid after upgrade")
	}

	// 3. PassA -> PassB: physically purges PassA token and invalidates all PassA tokens.
	epB, rotated, purged, err := st.SyncAuthCredentialEpoch(ctx, fpB)
	if err != nil || !rotated || purged != 1 || !strings.HasPrefix(epB, "ep-") {
		t.Fatalf("PassA->PassB sync failed: ep=%q rotated=%v purged=%d err=%v", epB, rotated, purged, err)
	}
	smB := auth.NewSessionManagerWithStore(st)
	smB.SetCredentialEpoch(epB)
	if _, valid, err := smB.ValidateBearerToken(ctx, rawTokA); err != nil || valid {
		t.Fatalf("expected PassA device token invalid under PassB, valid=%v err=%v", valid, err)
	}
	if _, valid := smB.VerifyMediaToken(devMTA); valid {
		t.Fatal("expected PassA device media_token invalid under PassB")
	}
	if _, valid := smB.VerifyMediaToken(unboundMTA); valid {
		t.Fatal("expected PassA unbound media_token invalid under PassB")
	}

	// 4. PassB -> PassA rollback: generates a brand-new random epoch != fpA; even if an attacker
	// or partial backup re-inserts recA into DB, old PassA device & media tokens stay permanently dead.
	epA2, rotated, purged, err := st.SyncAuthCredentialEpoch(ctx, fpA)
	if err != nil || !rotated || purged != 0 || !strings.HasPrefix(epA2, "ep-") || epA2 == fpA || epA2 == epB {
		t.Fatalf("PassB->PassA rollback sync failed: ep=%q rotated=%v purged=%d err=%v", epA2, rotated, purged, err)
	}
	if err := st.PutDeviceToken(ctx, recA); err != nil {
		t.Fatalf("manual re-insert recA: %v", err)
	}
	smA2 := auth.NewSessionManagerWithStore(st)
	smA2.SetCredentialEpoch(epA2)
	if _, valid, err := smA2.ValidateBearerToken(ctx, rawTokA); err != nil || valid {
		t.Fatalf("expected re-inserted PassA device token permanently rejected after rollback, valid=%v err=%v", valid, err)
	}
	if _, valid := smA2.VerifyMediaToken(devMTA); valid {
		t.Fatal("expected old PassA device media_token permanently rejected after rollback")
	}
	if _, valid := smA2.VerifyMediaToken(unboundMTA); valid {
		t.Fatal("expected old PassA unbound media_token permanently rejected after rollback")
	}

	// Fresh token issued after rollback binds to epA2 and survives normal restart.
	rawTokA2, recA2, err := smA2.CreateDeviceToken(ctx, "admin", "NewPhoneA2")
	if err != nil {
		t.Fatalf("CreateDeviceToken post-rollback: %v", err)
	}
	if recA2.CredentialHash != epA2 {
		t.Fatalf("expected new token bound to epA2=%q, got %q", epA2, recA2.CredentialHash)
	}
	devMTA2, _ := smA2.SignMediaTokenForSession("admin", auth.MediaSessionDevice, recA2.ID, time.Hour)
	unboundMTA2, _ := smA2.SignMediaToken("admin", time.Hour)

	// 5. PassA -> NoAuth -> PassA: purges devices on disable and permanently prevents resurrection.
	epNoAuth, rotated, purged, err := st.SyncAuthCredentialEpoch(ctx, "")
	if err != nil || !rotated || purged != 2 || !strings.HasPrefix(epNoAuth, "ep-") {
		t.Fatalf("PassA->NoAuth sync failed: ep=%q rotated=%v purged=%d err=%v", epNoAuth, rotated, purged, err)
	}
	epA3, rotated, purged, err := st.SyncAuthCredentialEpoch(ctx, fpA)
	if err != nil || !rotated || purged != 0 || !strings.HasPrefix(epA3, "ep-") || epA3 == epA2 || epA3 == epNoAuth {
		t.Fatalf("NoAuth->PassA sync failed: ep=%q rotated=%v purged=%d err=%v", epA3, rotated, purged, err)
	}
	if err := st.PutDeviceToken(ctx, recA2); err != nil {
		t.Fatalf("manual re-insert recA2: %v", err)
	}
	smA3 := auth.NewSessionManagerWithStore(st)
	smA3.SetCredentialEpoch(epA3)
	if _, valid, err := smA3.ValidateBearerToken(ctx, rawTokA2); err != nil || valid {
		t.Fatalf("expected PassA device token permanently rejected after NoAuth cycle, valid=%v err=%v", valid, err)
	}
	if _, valid := smA3.VerifyMediaToken(devMTA2); valid {
		t.Fatal("expected PassA device media_token permanently rejected after NoAuth cycle")
	}
	if _, valid := smA3.VerifyMediaToken(unboundMTA2); valid {
		t.Fatal("expected PassA unbound media_token permanently rejected after NoAuth cycle")
	}
}
