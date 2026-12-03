package store_test

import (
	"context"
	"encoding/json"
	"strings"
	"testing"
	"time"

	"github.com/agonie0v0/melokeep/internal/model"
	"github.com/agonie0v0/melokeep/internal/store"
)

func TestDeviceTokensAndMediaSecretPersistence(t *testing.T) {
	ctx := context.Background()
	dbPath := store.DefaultDBPath(t.TempDir())
	st, err := store.Open(ctx, store.Options{Path: dbPath})
	if err != nil {
		t.Fatalf("store.Open: %v", err)
	}

	now := time.Now().UTC().Unix()
	rec := model.DeviceToken{
		ID:             "0123456789abcdef",
		TokenHash:      "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
		CredentialHash: "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
		UserID:         "admin",
		DeviceName:     "Pixel 8",
		CreatedAt:      now,
		LastUsedAt:     now,
		ExpiresAt:      now + 3600,
	}
	if err := st.PutDeviceToken(ctx, rec); err != nil {
		t.Fatalf("PutDeviceToken: %v", err)
	}

	// Verify durable_records holds the hashed token and credential hash without plaintext secrets.
	rawRow, ok, err := st.GetDurableRecord(ctx, store.NamespaceAuthDeviceToken, rec.ID)
	if err != nil || !ok {
		t.Fatalf("GetDurableRecord: ok=%v err=%v", ok, err)
	}
	if !strings.Contains(rawRow.BodyJSON, rec.TokenHash) || !strings.Contains(rawRow.BodyJSON, rec.CredentialHash) || !strings.Contains(rawRow.BodyJSON, "Pixel 8") {
		t.Fatalf("unexpected stored device token JSON: %s", rawRow.BodyJSON)
	}

	got, ok, err := st.FindDeviceTokenByHash(ctx, rec.TokenHash)
	if err != nil || !ok || got.ID != rec.ID || got.DeviceName != "Pixel 8" || got.CredentialHash != rec.CredentialHash {
		t.Fatalf("FindDeviceTokenByHash: got=%+v ok=%v err=%v", got, ok, err)
	}

	if err := st.TouchDeviceToken(ctx, rec.ID, now+120); err != nil {
		t.Fatalf("TouchDeviceToken: %v", err)
	}
	touched, ok, err := st.GetDeviceToken(ctx, rec.ID)
	if err != nil || !ok || touched.LastUsedAt != now+120 {
		t.Fatalf("expected updated LastUsedAt=%d, got=%+v ok=%v err=%v", now+120, touched, ok, err)
	}

	// Ensure media secret is created once and survives store reopen.
	sec1, err := st.EnsureAuthMediaSecret(ctx)
	if err != nil || len(sec1) != 32 {
		t.Fatalf("EnsureAuthMediaSecret: len=%d err=%v", len(sec1), err)
	}
	if err := st.RememberAuthMediaUser(ctx, "admin"); err != nil {
		t.Fatalf("RememberAuthMediaUser: %v", err)
	}
	_ = st.Close()

	st2, err := store.Open(ctx, store.Options{Path: dbPath})
	if err != nil {
		t.Fatalf("reopen store: %v", err)
	}
	defer st2.Close()

	sec2, err := st2.EnsureAuthMediaSecret(ctx)
	if err != nil || string(sec2) != string(sec1) {
		t.Fatalf("media secret changed across reopen: %x vs %x (err=%v)", sec2, sec1, err)
	}
	users, err := st2.AuthMediaSecretUsers(ctx)
	if err != nil || len(users) != 1 || users[0] != "admin" {
		t.Fatalf("unexpected persisted media users: %v err=%v", users, err)
	}

	list, err := st2.ListDeviceTokens(ctx, "admin")
	if err != nil || len(list) != 1 || list[0].ID != rec.ID {
		t.Fatalf("ListDeviceTokens after reopen: %+v err=%v", list, err)
	}

	deleted, err := st2.DeleteDeviceToken(ctx, rec.ID)
	if err != nil || !deleted {
		t.Fatalf("DeleteDeviceToken: deleted=%v err=%v", deleted, err)
	}
	if _, ok, err := st2.GetDeviceToken(ctx, rec.ID); err != nil || ok {
		t.Fatalf("expected deleted token absent, ok=%v err=%v", ok, err)
	}
}

func readStoredEpochSetting(t *testing.T, ctx context.Context, st *store.Store) (fingerprint, epoch string, ok bool) {
	t.Helper()
	rec, found, err := st.GetSetting(ctx, store.NamespaceAuthCredentialEpoch)
	if err != nil {
		t.Fatalf("GetSetting(%s): %v", store.NamespaceAuthCredentialEpoch, err)
	}
	if !found {
		return "", "", false
	}
	var payload struct {
		Fingerprint string `json:"fingerprint"`
		Epoch       string `json:"epoch"`
	}
	if err := json.Unmarshal([]byte(rec.BodyJSON), &payload); err != nil {
		t.Fatalf("unmarshal epoch setting %q: %v", rec.BodyJSON, err)
	}
	return payload.Fingerprint, payload.Epoch, true
}

func TestSyncAuthCredentialEpochLifecycleAndPurge(t *testing.T) {
	ctx := context.Background()
	dbPath := store.DefaultDBPath(t.TempDir())
	st, err := store.Open(ctx, store.Options{Path: dbPath})
	if err != nil {
		t.Fatalf("store.Open: %v", err)
	}

	fpA := strings.Repeat("a", 64)
	fpB := strings.Repeat("b", 64)
	fpOld := strings.Repeat("9", 64)
	now := time.Now().UTC().Unix()

	// 1. Fresh DB with no auth configured is a pure no-op (no setting written).
	epEmpty, rotated, purged, err := st.SyncAuthCredentialEpoch(ctx, "")
	if err != nil || epEmpty != "" || rotated || purged != 0 {
		t.Fatalf("fresh no-auth sync: ep=%q rotated=%v purged=%d err=%v", epEmpty, rotated, purged, err)
	}
	if _, _, ok := readStoredEpochSetting(t, ctx, st); ok {
		t.Fatal("expected no auth_credential_epoch row for fresh unauthenticated DB")
	}

	// 2. v1.0.32 upgrade simulation: existing device tokens (one matching fpA, one stale) without epoch row.
	devA := model.DeviceToken{
		ID:             "dev-v1032-a",
		TokenHash:      strings.Repeat("1", 64),
		CredentialHash: fpA,
		UserID:         "admin",
		DeviceName:     "OldPhoneA",
		CreatedAt:      now,
		LastUsedAt:     now,
		ExpiresAt:      now + 3600,
	}
	devStale := model.DeviceToken{
		ID:             "dev-v1032-stale",
		TokenHash:      strings.Repeat("2", 64),
		CredentialHash: fpOld,
		UserID:         "admin",
		DeviceName:     "StalePhone",
		CreatedAt:      now,
		LastUsedAt:     now,
		ExpiresAt:      now + 3600,
	}
	if err := st.PutDeviceToken(ctx, devA); err != nil {
		t.Fatal(err)
	}
	if err := st.PutDeviceToken(ctx, devStale); err != nil {
		t.Fatal(err)
	}

	ep1, rotated, purged, err := st.SyncAuthCredentialEpoch(ctx, fpA)
	if err != nil || ep1 != fpA || rotated || purged != 1 {
		t.Fatalf("v1.0.32 upgrade sync: ep=%q rotated=%v purged=%d err=%v", ep1, rotated, purged, err)
	}
	if gotFP, gotEp, ok := readStoredEpochSetting(t, ctx, st); !ok || gotFP != fpA || gotEp != fpA {
		t.Fatalf("unexpected seeded epoch setting: ok=%v fp=%q ep=%q", ok, gotFP, gotEp)
	}
	if _, ok, err := st.GetDeviceToken(ctx, devA.ID); err != nil || !ok {
		t.Fatalf("expected matching v1.0.32 token preserved, ok=%v err=%v", ok, err)
	}
	if _, ok, err := st.GetDeviceToken(ctx, devStale.ID); err != nil || ok {
		t.Fatalf("expected stale mismatched token purged, ok=%v err=%v", ok, err)
	}

	// 3. Normal restart with same fpA across DB reopen reuses persisted epoch without purging.
	_ = st.Close()
	st, err = store.Open(ctx, store.Options{Path: dbPath})
	if err != nil {
		t.Fatalf("reopen store: %v", err)
	}
	defer st.Close()

	epSame, rotated, purged, err := st.SyncAuthCredentialEpoch(ctx, fpA)
	if err != nil || epSame != fpA || rotated || purged != 0 {
		t.Fatalf("same-cred restart sync: ep=%q rotated=%v purged=%d err=%v", epSame, rotated, purged, err)
	}
	if _, ok, err := st.GetDeviceToken(ctx, devA.ID); err != nil || !ok {
		t.Fatalf("expected devA preserved across restart, ok=%v err=%v", ok, err)
	}

	// 4. PassA -> PassB generates a non-deterministic random epoch and physically purges devA.
	epB, rotated, purged, err := st.SyncAuthCredentialEpoch(ctx, fpB)
	if err != nil || !rotated || purged != 1 {
		t.Fatalf("PassA->PassB sync: ep=%q rotated=%v purged=%d err=%v", epB, rotated, purged, err)
	}
	if !strings.HasPrefix(epB, "ep-") || len(epB) != 35 || epB == fpA || epB == fpB {
		t.Fatalf("expected random ep-<32hex> epoch on rotation, got %q", epB)
	}
	if list, err := st.ListDeviceTokens(ctx, ""); err != nil || len(list) != 0 {
		t.Fatalf("expected all PassA device tokens physically purged, got %+v err=%v", list, err)
	}

	// Seed PassB token bound to epB and verify normal restart keeps it.
	devB := model.DeviceToken{
		ID:             "dev-b",
		TokenHash:      strings.Repeat("3", 64),
		CredentialHash: epB,
		UserID:         "admin",
		DeviceName:     "PhoneB",
		CreatedAt:      now,
		LastUsedAt:     now,
		ExpiresAt:      now + 3600,
	}
	if err := st.PutDeviceToken(ctx, devB); err != nil {
		t.Fatal(err)
	}
	epBSame, rotated, purged, err := st.SyncAuthCredentialEpoch(ctx, fpB)
	if err != nil || epBSame != epB || rotated || purged != 0 {
		t.Fatalf("PassB same restart: ep=%q rotated=%v purged=%d err=%v", epBSame, rotated, purged, err)
	}

	// 5. PassB -> PassA rollback mints a brand-new random epoch != fpA and != epB, purging devB.
	epA2, rotated, purged, err := st.SyncAuthCredentialEpoch(ctx, fpA)
	if err != nil || !rotated || purged != 1 {
		t.Fatalf("PassB->PassA rollback sync: ep=%q rotated=%v purged=%d err=%v", epA2, rotated, purged, err)
	}
	if !strings.HasPrefix(epA2, "ep-") || epA2 == fpA || epA2 == epB {
		t.Fatalf("expected fresh random epoch on rollback, got %q (fpA=%q epB=%q)", epA2, fpA, epB)
	}
	if list, err := st.ListDeviceTokens(ctx, ""); err != nil || len(list) != 0 {
		t.Fatalf("expected devB purged on rollback, got %+v err=%v", list, err)
	}

	// 6. PassA -> NoAuth -> NoAuth -> PassA purges tokens on disable and rotates again on re-enable.
	devA2 := model.DeviceToken{
		ID:             "dev-a2",
		TokenHash:      strings.Repeat("4", 64),
		CredentialHash: epA2,
		UserID:         "admin",
		DeviceName:     "PhoneA2",
		CreatedAt:      now,
		LastUsedAt:     now,
		ExpiresAt:      now + 3600,
	}
	if err := st.PutDeviceToken(ctx, devA2); err != nil {
		t.Fatal(err)
	}
	epNoAuth, rotated, purged, err := st.SyncAuthCredentialEpoch(ctx, "")
	if err != nil || !rotated || purged != 1 {
		t.Fatalf("PassA->NoAuth sync: ep=%q rotated=%v purged=%d err=%v", epNoAuth, rotated, purged, err)
	}
	if !strings.HasPrefix(epNoAuth, "ep-") || epNoAuth == epA2 {
		t.Fatalf("expected fresh random epoch when disabling auth, got %q", epNoAuth)
	}
	if gotFP, gotEp, ok := readStoredEpochSetting(t, ctx, st); !ok || gotFP != "" || gotEp != epNoAuth {
		t.Fatalf("unexpected no-auth epoch setting: ok=%v fp=%q ep=%q", ok, gotFP, gotEp)
	}
	if list, err := st.ListDeviceTokens(ctx, ""); err != nil || len(list) != 0 {
		t.Fatalf("expected devA2 purged when disabling auth, got %+v err=%v", list, err)
	}

	// Repeating NoAuth is idempotent.
	epNoAuth2, rotated, purged, err := st.SyncAuthCredentialEpoch(ctx, "")
	if err != nil || epNoAuth2 != epNoAuth || rotated || purged != 0 {
		t.Fatalf("repeated NoAuth sync should be no-op: ep=%q rotated=%v purged=%d err=%v", epNoAuth2, rotated, purged, err)
	}

	// Re-enabling PassA mints yet another distinct random epoch.
	epA3, rotated, purged, err := st.SyncAuthCredentialEpoch(ctx, fpA)
	if err != nil || !rotated || purged != 0 {
		t.Fatalf("NoAuth->PassA sync: ep=%q rotated=%v purged=%d err=%v", epA3, rotated, purged, err)
	}
	if !strings.HasPrefix(epA3, "ep-") || epA3 == fpA || epA3 == epA2 || epA3 == epNoAuth {
		t.Fatalf("expected fresh distinct random epoch on re-enable, got %q", epA3)
	}

	// 7. Corrupted epoch setting fails closed by rotating and purging.
	if err := st.PutDeviceToken(ctx, model.DeviceToken{
		ID:             "dev-a3",
		TokenHash:      strings.Repeat("5", 64),
		CredentialHash: epA3,
		UserID:         "admin",
		DeviceName:     "PhoneA3",
		CreatedAt:      now,
		LastUsedAt:     now,
		ExpiresAt:      now + 3600,
	}); err != nil {
		t.Fatal(err)
	}
	if _, err := st.PutSetting(ctx, store.NamespaceAuthCredentialEpoch, `{"fingerprint":"`+fpA+`","epoch":""}`, 0); err != nil {
		t.Fatal(err)
	}
	epRecovered, rotated, purged, err := st.SyncAuthCredentialEpoch(ctx, fpA)
	if err != nil || !rotated || purged != 1 || !strings.HasPrefix(epRecovered, "ep-") || epRecovered == epA3 {
		t.Fatalf("corrupt epoch record must fail closed: ep=%q rotated=%v purged=%d err=%v", epRecovered, rotated, purged, err)
	}
}

func TestSyncAuthCredentialEpochLegacyUpgradeDirectlyToNoAuth(t *testing.T) {
	ctx := context.Background()
	st, err := store.Open(ctx, store.Options{Path: store.DefaultDBPath(t.TempDir())})
	if err != nil {
		t.Fatalf("store.Open: %v", err)
	}
	defer st.Close()

	fpA := strings.Repeat("a", 64)
	now := time.Now().UTC().Unix()
	if err := st.PutDeviceToken(ctx, model.DeviceToken{
		ID:             "legacy-dev-1",
		TokenHash:      strings.Repeat("6", 64),
		CredentialHash: fpA,
		UserID:         "admin",
		DeviceName:     "LegacyPhone",
		CreatedAt:      now,
		LastUsedAt:     now,
		ExpiresAt:      now + 3600,
	}); err != nil {
		t.Fatal(err)
	}

	// Upgrading from v1.0.32 directly into no-auth mode must purge legacy tokens and record an epoch
	// so re-enabling PassA later cannot resurrect legacy tokens.
	epNoAuth, rotated, purged, err := st.SyncAuthCredentialEpoch(ctx, "")
	if err != nil || !rotated || purged != 1 || !strings.HasPrefix(epNoAuth, "ep-") {
		t.Fatalf("legacy->NoAuth sync: ep=%q rotated=%v purged=%d err=%v", epNoAuth, rotated, purged, err)
	}
	epReenable, rotated, purged, err := st.SyncAuthCredentialEpoch(ctx, fpA)
	if err != nil || !rotated || purged != 0 || !strings.HasPrefix(epReenable, "ep-") || epReenable == fpA || epReenable == epNoAuth {
		t.Fatalf("legacy->NoAuth->PassA sync: ep=%q rotated=%v purged=%d err=%v", epReenable, rotated, purged, err)
	}
}
