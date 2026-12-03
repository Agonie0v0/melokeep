package store

import (
	"context"
	"crypto/rand"
	"crypto/subtle"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net/http"
	"sort"
	"strings"
	"time"

	"github.com/agonie0v0/melokeep/internal/model"
)

const (
	NamespaceAuthDeviceToken     = "auth_device_token"
	NamespaceAuthCredentialEpoch = "auth_credential_epoch"
)

type storedDeviceToken struct {
	ID             string `json:"id"`
	TokenHash      string `json:"token_hash"`
	CredentialHash string `json:"credential_hash,omitempty"`
	UserID         string `json:"user_id"`
	DeviceName     string `json:"device_name"`
	CreatedAt      int64  `json:"created_at"`
	LastUsedAt     int64  `json:"last_used_at"`
	ExpiresAt      int64  `json:"expires_at"`
}

func (r storedDeviceToken) toModel() model.DeviceToken {
	return model.DeviceToken{
		ID:             r.ID,
		TokenHash:      r.TokenHash,
		CredentialHash: r.CredentialHash,
		UserID:         r.UserID,
		DeviceName:     r.DeviceName,
		CreatedAt:      r.CreatedAt,
		LastUsedAt:     r.LastUsedAt,
		ExpiresAt:      r.ExpiresAt,
	}
}

func storedDeviceTokenFromModel(rec model.DeviceToken) storedDeviceToken {
	return storedDeviceToken{
		ID:             rec.ID,
		TokenHash:      rec.TokenHash,
		CredentialHash: rec.CredentialHash,
		UserID:         rec.UserID,
		DeviceName:     rec.DeviceName,
		CreatedAt:      rec.CreatedAt,
		LastUsedAt:     rec.LastUsedAt,
		ExpiresAt:      rec.ExpiresAt,
	}
}

// PutDeviceToken persists a hashed device token record into durable_records.
func (s *Store) PutDeviceToken(ctx context.Context, rec model.DeviceToken) error {
	if strings.TrimSpace(rec.ID) == "" || strings.TrimSpace(rec.TokenHash) == "" {
		return model.NewError(model.ErrInvalidInput, http.StatusBadRequest, "设备令牌标识或摘要不能为空")
	}
	raw, err := json.Marshal(storedDeviceTokenFromModel(rec))
	if err != nil {
		return err
	}
	_, err = s.PutDurableRecord(ctx, NamespaceAuthDeviceToken, rec.ID, string(raw), 0)
	return err
}

// GetDeviceToken retrieves a persisted device token record by ID.
func (s *Store) GetDeviceToken(ctx context.Context, id string) (model.DeviceToken, bool, error) {
	if strings.TrimSpace(id) == "" {
		return model.DeviceToken{}, false, nil
	}
	rec, ok, err := s.GetDurableRecord(ctx, NamespaceAuthDeviceToken, id)
	if err != nil || !ok {
		return model.DeviceToken{}, false, err
	}
	var stored storedDeviceToken
	if err := json.Unmarshal([]byte(rec.BodyJSON), &stored); err != nil {
		return model.DeviceToken{}, false, err
	}
	return stored.toModel(), true, nil
}

// FindDeviceTokenByHash looks up a device token record matching tokenHash in constant time.
func (s *Store) FindDeviceTokenByHash(ctx context.Context, tokenHash string) (model.DeviceToken, bool, error) {
	tokenHash = strings.TrimSpace(tokenHash)
	if tokenHash == "" {
		return model.DeviceToken{}, false, nil
	}
	rows, err := s.reader.QueryContext(ctx, `
		SELECT body_json FROM durable_records WHERE namespace = ?
	`, NamespaceAuthDeviceToken)
	if err != nil {
		return model.DeviceToken{}, false, err
	}
	defer rows.Close()

	var matched model.DeviceToken
	var found bool
	targetBytes := []byte(tokenHash)
	for rows.Next() {
		var bodyJSON string
		if err := rows.Scan(&bodyJSON); err != nil {
			return model.DeviceToken{}, false, err
		}
		var stored storedDeviceToken
		if json.Unmarshal([]byte(bodyJSON), &stored) != nil || stored.TokenHash == "" {
			continue
		}
		if len(stored.TokenHash) == len(targetBytes) && subtle.ConstantTimeCompare([]byte(stored.TokenHash), targetBytes) == 1 {
			matched = stored.toModel()
			found = true
		}
	}
	if err := rows.Err(); err != nil {
		return model.DeviceToken{}, false, err
	}
	return matched, found, nil
}

// TouchDeviceToken updates LastUsedAt for an existing device token when newer.
func (s *Store) TouchDeviceToken(ctx context.Context, id string, lastUsedAt int64) error {
	if strings.TrimSpace(id) == "" {
		return nil
	}
	nowMS := time.Now().UTC().UnixMilli()
	return s.WithTx(ctx, func(tx *sql.Tx) error {
		var bodyJSON string
		err := tx.QueryRowContext(ctx, `
			SELECT body_json FROM durable_records WHERE namespace = ? AND id = ?
		`, NamespaceAuthDeviceToken, id).Scan(&bodyJSON)
		if errors.Is(err, sql.ErrNoRows) {
			return nil
		}
		if err != nil {
			return err
		}
		var stored storedDeviceToken
		if err := json.Unmarshal([]byte(bodyJSON), &stored); err != nil {
			return nil
		}
		if lastUsedAt <= stored.LastUsedAt {
			return nil
		}
		stored.LastUsedAt = lastUsedAt
		raw, err := json.Marshal(stored)
		if err != nil {
			return err
		}
		_, err = tx.ExecContext(ctx, `
			UPDATE durable_records
			SET body_json = ?, revision = revision + 1, updated_at = ?
			WHERE namespace = ? AND id = ?
		`, string(raw), nowMS, NamespaceAuthDeviceToken, id)
		return err
	})
}

// ListDeviceTokens returns persisted device tokens (filtered by userID when non-empty).
func (s *Store) ListDeviceTokens(ctx context.Context, userID string) ([]model.DeviceToken, error) {
	rows, err := s.reader.QueryContext(ctx, `
		SELECT body_json FROM durable_records WHERE namespace = ?
	`, NamespaceAuthDeviceToken)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	out := make([]model.DeviceToken, 0)
	for rows.Next() {
		var bodyJSON string
		if err := rows.Scan(&bodyJSON); err != nil {
			return nil, err
		}
		var stored storedDeviceToken
		if json.Unmarshal([]byte(bodyJSON), &stored) != nil || stored.ID == "" {
			continue
		}
		if userID != "" && stored.UserID != userID {
			continue
		}
		out = append(out, stored.toModel())
	}
	if err := rows.Err(); err != nil {
		return nil, err
	}
	sort.Slice(out, func(i, j int) bool {
		if out[i].CreatedAt != out[j].CreatedAt {
			return out[i].CreatedAt > out[j].CreatedAt
		}
		return out[i].ID < out[j].ID
	})
	return out, nil
}

// DeleteDeviceToken removes a persisted device token by ID and reports whether it existed.
func (s *Store) DeleteDeviceToken(ctx context.Context, id string) (bool, error) {
	if strings.TrimSpace(id) == "" {
		return false, nil
	}
	var deleted bool
	err := s.WithTx(ctx, func(tx *sql.Tx) error {
		res, err := tx.ExecContext(ctx, `
			DELETE FROM durable_records WHERE namespace = ? AND id = ?
		`, NamespaceAuthDeviceToken, id)
		if err != nil {
			return err
		}
		n, _ := res.RowsAffected()
		deleted = n > 0
		return nil
	})
	return deleted, err
}

type authMediaSecretPayload struct {
	SecretHex string   `json:"secret_hex"`
	Users     []string `json:"users,omitempty"`
}

func parseAuthMediaSecretPayload(bodyJSON string) ([]byte, []string, bool) {
	var p authMediaSecretPayload
	if json.Unmarshal([]byte(bodyJSON), &p) != nil || len(p.SecretHex) != 64 {
		return nil, nil, false
	}
	raw, err := hex.DecodeString(p.SecretHex)
	if err != nil || len(raw) != 32 {
		return nil, nil, false
	}
	return raw, p.Users, true
}

// EnsureAuthMediaSecret loads or atomically creates the persistent 32-byte HMAC secret in settings.
func (s *Store) EnsureAuthMediaSecret(ctx context.Context) ([]byte, error) {
	if rec, ok, err := s.GetSetting(ctx, NamespaceAuthMediaSecret); err != nil {
		return nil, err
	} else if ok {
		if secret, _, valid := parseAuthMediaSecretPayload(rec.BodyJSON); valid {
			return secret, nil
		}
	}

	var secret []byte
	nowMS := time.Now().UTC().UnixMilli()
	err := s.WithTx(ctx, func(tx *sql.Tx) error {
		var existingJSON string
		err := tx.QueryRowContext(ctx, `
			SELECT body_json FROM settings WHERE namespace = ?
		`, NamespaceAuthMediaSecret).Scan(&existingJSON)
		if err == nil {
			if existingSecret, _, valid := parseAuthMediaSecretPayload(existingJSON); valid {
				secret = existingSecret
				return nil
			}
		} else if !errors.Is(err, sql.ErrNoRows) {
			return err
		}

		buf := make([]byte, 32)
		if _, rErr := rand.Read(buf); rErr != nil {
			return rErr
		}
		payload, mErr := json.Marshal(authMediaSecretPayload{
			SecretHex: hex.EncodeToString(buf),
		})
		if mErr != nil {
			return mErr
		}
		if _, eErr := tx.ExecContext(ctx, `
			INSERT INTO settings(namespace, body_json, revision, updated_at)
			VALUES(?, ?, 1, ?)
			ON CONFLICT(namespace) DO UPDATE SET
				body_json = excluded.body_json,
				revision = settings.revision + 1,
				updated_at = excluded.updated_at
		`, NamespaceAuthMediaSecret, string(payload), nowMS); eErr != nil {
			return eErr
		}
		secret = buf
		return nil
	})
	return secret, err
}

// AuthMediaSecretUsers returns the persisted list of user IDs that have been issued media tokens.
func (s *Store) AuthMediaSecretUsers(ctx context.Context) ([]string, error) {
	rec, ok, err := s.GetSetting(ctx, NamespaceAuthMediaSecret)
	if err != nil || !ok {
		return nil, err
	}
	_, users, valid := parseAuthMediaSecretPayload(rec.BodyJSON)
	if !valid {
		return nil, nil
	}
	return users, nil
}

// RememberAuthMediaUser ensures userID is recorded alongside the persisted media secret for restart-safe verification.
func (s *Store) RememberAuthMediaUser(ctx context.Context, userID string) error {
	if _, err := s.EnsureAuthMediaSecret(ctx); err != nil {
		return err
	}
	nowMS := time.Now().UTC().UnixMilli()
	return s.WithTx(ctx, func(tx *sql.Tx) error {
		var bodyJSON string
		err := tx.QueryRowContext(ctx, `
			SELECT body_json FROM settings WHERE namespace = ?
		`, NamespaceAuthMediaSecret).Scan(&bodyJSON)
		if err != nil {
			return err
		}
		var p authMediaSecretPayload
		if err := json.Unmarshal([]byte(bodyJSON), &p); err != nil || len(p.SecretHex) != 64 {
			return nil
		}
		for _, u := range p.Users {
			if u == userID {
				return nil
			}
		}
		if len(p.Users) >= 32 {
			p.Users = append(p.Users[1:], userID)
		} else {
			p.Users = append(p.Users, userID)
		}
		raw, err := json.Marshal(p)
		if err != nil {
			return err
		}
		_, err = tx.ExecContext(ctx, `
			UPDATE settings SET body_json = ?, revision = revision + 1, updated_at = ?
			WHERE namespace = ?
		`, string(raw), nowMS, NamespaceAuthMediaSecret)
		return err
	})
}

type authCredentialEpochPayload struct {
	Fingerprint string `json:"fingerprint"`
	Epoch       string `json:"epoch"`
}

func parseAuthCredentialEpochPayload(bodyJSON string) (authCredentialEpochPayload, bool) {
	var p authCredentialEpochPayload
	if json.Unmarshal([]byte(bodyJSON), &p) != nil {
		return authCredentialEpochPayload{}, false
	}
	p.Fingerprint = strings.TrimSpace(p.Fingerprint)
	p.Epoch = strings.TrimSpace(p.Epoch)
	if p.Epoch == "" {
		return authCredentialEpochPayload{}, false
	}
	return p, true
}

func constantTimeEqual(a, b string) bool {
	if len(a) != len(b) {
		return false
	}
	return subtle.ConstantTimeCompare([]byte(a), []byte(b)) == 1
}

func generateCredentialEpoch() (string, error) {
	var buf [16]byte
	if _, err := rand.Read(buf[:]); err != nil {
		return "", err
	}
	return "ep-" + hex.EncodeToString(buf[:]), nil
}

func upsertAuthCredentialEpochTx(ctx context.Context, tx *sql.Tx, payload authCredentialEpochPayload, nowMS int64) error {
	raw, err := json.Marshal(payload)
	if err != nil {
		return err
	}
	_, err = tx.ExecContext(ctx, `
		INSERT INTO settings(namespace, body_json, revision, updated_at)
		VALUES(?, ?, 1, ?)
		ON CONFLICT(namespace) DO UPDATE SET
			body_json = excluded.body_json,
			revision = settings.revision + 1,
			updated_at = excluded.updated_at
	`, NamespaceAuthCredentialEpoch, string(raw), nowMS)
	return err
}

func (s *Store) hasLegacyAuthState(ctx context.Context) (bool, error) {
	var count int
	if err := s.reader.QueryRowContext(ctx, `
		SELECT COUNT(1) FROM durable_records WHERE namespace = ?
	`, NamespaceAuthDeviceToken).Scan(&count); err != nil {
		return false, err
	}
	if count > 0 {
		return true, nil
	}
	var dummy int
	err := s.reader.QueryRowContext(ctx, `
		SELECT 1 FROM settings WHERE namespace = ?
	`, NamespaceAuthMediaSecret).Scan(&dummy)
	if err == nil {
		return true, nil
	}
	if errors.Is(err, sql.ErrNoRows) {
		return false, nil
	}
	return false, err
}

func hasLegacyAuthStateTx(ctx context.Context, tx *sql.Tx) (bool, error) {
	var count int
	if err := tx.QueryRowContext(ctx, `
		SELECT COUNT(1) FROM durable_records WHERE namespace = ?
	`, NamespaceAuthDeviceToken).Scan(&count); err != nil {
		return false, err
	}
	if count > 0 {
		return true, nil
	}
	var dummy int
	err := tx.QueryRowContext(ctx, `
		SELECT 1 FROM settings WHERE namespace = ?
	`, NamespaceAuthMediaSecret).Scan(&dummy)
	if err == nil {
		return true, nil
	}
	if errors.Is(err, sql.ErrNoRows) {
		return false, nil
	}
	return false, err
}

func purgeMismatchedDeviceTokensTx(ctx context.Context, tx *sql.Tx, keepEpoch string) (int, error) {
	rows, err := tx.QueryContext(ctx, `
		SELECT id, body_json FROM durable_records WHERE namespace = ?
	`, NamespaceAuthDeviceToken)
	if err != nil {
		return 0, err
	}
	var idsToDelete []string
	for rows.Next() {
		var id, bodyJSON string
		if scanErr := rows.Scan(&id, &bodyJSON); scanErr != nil {
			_ = rows.Close()
			return 0, scanErr
		}
		var stored storedDeviceToken
		if json.Unmarshal([]byte(bodyJSON), &stored) != nil || keepEpoch == "" || !constantTimeEqual(stored.CredentialHash, keepEpoch) {
			idsToDelete = append(idsToDelete, id)
		}
	}
	if err := rows.Err(); err != nil {
		_ = rows.Close()
		return 0, err
	}
	if err := rows.Close(); err != nil {
		return 0, err
	}

	purged := 0
	for _, id := range idsToDelete {
		res, delErr := tx.ExecContext(ctx, `
			DELETE FROM durable_records WHERE namespace = ? AND id = ?
		`, NamespaceAuthDeviceToken, id)
		if delErr != nil {
			return purged, delErr
		}
		if n, _ := res.RowsAffected(); n > 0 {
			purged += int(n)
		}
	}
	return purged, nil
}

// SyncAuthCredentialEpoch reconciles the current credential fingerprint against the persisted
// credential epoch in settings["auth_credential_epoch"].
//
// Rules:
//   - No persisted record & currentFingerprint != "": seed {fingerprint: fp, epoch: fp} for
//     seamless upgrades from v1.0.32 while purging any stale tokens whose CredentialHash != fp.
//   - No persisted record & currentFingerprint == "": no-op when no legacy auth state exists;
//     otherwise mint a random epoch with fingerprint "" and purge all historical device tokens.
//   - Persisted record matches currentFingerprint: reuse stored.Epoch without touching tokens.
//   - Persisted record differs from currentFingerprint (password/username change, rollback to
//     prior credentials, disabling auth, or re-enabling auth) or is corrupted: atomically mint a
//     fresh non-deterministic random epoch ("ep-" + 16 random bytes hex), persist it, and
//     physically purge all auth_device_token rows that do not belong to the new epoch.
func (s *Store) SyncAuthCredentialEpoch(ctx context.Context, currentFingerprint string) (epoch string, rotated bool, purged int, err error) {
	if ctx == nil {
		ctx = context.Background()
	}
	currentFingerprint = strings.TrimSpace(currentFingerprint)

	// Fast read-only path avoids acquiring a write transaction on normal restarts.
	if rec, ok, gErr := s.GetSetting(ctx, NamespaceAuthCredentialEpoch); gErr != nil {
		return "", false, 0, gErr
	} else if ok {
		if stored, valid := parseAuthCredentialEpochPayload(rec.BodyJSON); valid && constantTimeEqual(stored.Fingerprint, currentFingerprint) {
			return stored.Epoch, false, 0, nil
		}
	} else if currentFingerprint == "" {
		hasLegacy, lErr := s.hasLegacyAuthState(ctx)
		if lErr != nil {
			return "", false, 0, lErr
		}
		if !hasLegacy {
			return "", false, 0, nil
		}
	}

	nowMS := time.Now().UTC().UnixMilli()
	err = s.WithTx(ctx, func(tx *sql.Tx) error {
		var existingJSON string
		qErr := tx.QueryRowContext(ctx, `
			SELECT body_json FROM settings WHERE namespace = ?
		`, NamespaceAuthCredentialEpoch).Scan(&existingJSON)

		switch {
		case errors.Is(qErr, sql.ErrNoRows):
			if currentFingerprint == "" {
				hasLegacy, lErr := hasLegacyAuthStateTx(ctx, tx)
				if lErr != nil {
					return lErr
				}
				if !hasLegacy {
					return nil
				}
				newEpoch, rErr := generateCredentialEpoch()
				if rErr != nil {
					return rErr
				}
				if wErr := upsertAuthCredentialEpochTx(ctx, tx, authCredentialEpochPayload{
					Fingerprint: "",
					Epoch:       newEpoch,
				}, nowMS); wErr != nil {
					return wErr
				}
				n, pErr := purgeMismatchedDeviceTokensTx(ctx, tx, newEpoch)
				if pErr != nil {
					return pErr
				}
				epoch = newEpoch
				rotated = true
				purged = n
				return nil
			}
			if wErr := upsertAuthCredentialEpochTx(ctx, tx, authCredentialEpochPayload{
				Fingerprint: currentFingerprint,
				Epoch:       currentFingerprint,
			}, nowMS); wErr != nil {
				return wErr
			}
			n, pErr := purgeMismatchedDeviceTokensTx(ctx, tx, currentFingerprint)
			if pErr != nil {
				return pErr
			}
			epoch = currentFingerprint
			rotated = false
			purged = n
			return nil

		case qErr != nil:
			return qErr

		default:
			stored, valid := parseAuthCredentialEpochPayload(existingJSON)
			if valid && constantTimeEqual(stored.Fingerprint, currentFingerprint) {
				epoch = stored.Epoch
				rotated = false
				purged = 0
				return nil
			}
			newEpoch, rErr := generateCredentialEpoch()
			if rErr != nil {
				return rErr
			}
			for newEpoch == stored.Epoch || (currentFingerprint != "" && newEpoch == currentFingerprint) {
				newEpoch, rErr = generateCredentialEpoch()
				if rErr != nil {
					return rErr
				}
			}
			if wErr := upsertAuthCredentialEpochTx(ctx, tx, authCredentialEpochPayload{
				Fingerprint: currentFingerprint,
				Epoch:       newEpoch,
			}, nowMS); wErr != nil {
				return wErr
			}
			n, pErr := purgeMismatchedDeviceTokensTx(ctx, tx, newEpoch)
			if pErr != nil {
				return pErr
			}
			epoch = newEpoch
			rotated = true
			purged = n
			return nil
		}
	})
	return epoch, rotated, purged, err
}
