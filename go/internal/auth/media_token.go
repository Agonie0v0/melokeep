package auth

import (
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"strconv"
	"strings"
	"time"
)

type mediaUserStore interface {
	AuthMediaSecretUsers(ctx context.Context) ([]string, error)
	RememberAuthMediaUser(ctx context.Context, userID string) error
}

func deriveMediaSigningKey(baseSecret []byte, credFingerprint string) []byte {
	if credFingerprint == "" {
		return baseSecret
	}
	mac := hmac.New(sha256.New, baseSecret)
	_, _ = mac.Write([]byte("melokeep-media-key-v2\x00"))
	_, _ = mac.Write([]byte(credFingerprint))
	return mac.Sum(nil)
}

func computeMediaHMAC(secret []byte, expUnix int64, userID string) []byte {
	mac := hmac.New(sha256.New, secret)
	_, _ = mac.Write([]byte(fmt.Sprintf("%d:%s", expUnix, userID)))
	return mac.Sum(nil)
}

func computeBoundMediaHMAC(secret []byte, expUnix int64, sessionKind, sessionID, userID string) []byte {
	mac := hmac.New(sha256.New, secret)
	_, _ = mac.Write([]byte(fmt.Sprintf("v2:%d:%s:%s:%s", expUnix, sessionKind, sessionID, userID)))
	return mac.Sum(nil)
}

func appendUniqueUser(dst []string, userID string) ([]string, bool) {
	for _, existing := range dst {
		if existing == userID {
			return dst, false
		}
	}
	if len(dst) >= 64 {
		dst = append(dst[1:], userID)
	} else {
		dst = append(dst, userID)
	}
	return dst, true
}

func (m *SessionManager) ensureMediaSecretAndUsers(ctx context.Context, refreshFromStore bool) ([]byte, []string) {
	if ctx == nil {
		ctx = context.Background()
	}
	m.mu.RLock()
	cachedSecret := m.mediaSecret
	cachedUsers := append([]string(nil), m.mediaUsers...)
	st := m.store
	m.mu.RUnlock()

	if len(cachedSecret) == 32 && !refreshFromStore {
		return cachedSecret, cachedUsers
	}

	var loadedSecret []byte
	var loadedUsers []string
	if st != nil {
		if sec, err := st.EnsureAuthMediaSecret(ctx); err == nil && len(sec) == 32 {
			loadedSecret = sec
		}
		if us, ok := st.(mediaUserStore); ok {
			if persistedUsers, err := us.AuthMediaSecretUsers(ctx); err == nil {
				loadedUsers = append(loadedUsers, persistedUsers...)
			}
		}
		if tokens, err := st.ListDeviceTokens(ctx, ""); err == nil {
			for _, rec := range tokens {
				loadedUsers, _ = appendUniqueUser(loadedUsers, rec.UserID)
			}
		}
	}

	m.mu.Lock()
	defer m.mu.Unlock()
	if len(m.mediaSecret) != 32 {
		if len(loadedSecret) == 32 {
			m.mediaSecret = loadedSecret
		} else {
			buf := make([]byte, 32)
			_, _ = rand.Read(buf)
			m.mediaSecret = buf
		}
	}
	for _, u := range loadedUsers {
		m.mediaUsers, _ = appendUniqueUser(m.mediaUsers, u)
	}
	secretCopy := append([]byte(nil), m.mediaSecret...)
	usersCopy := append([]string(nil), m.mediaUsers...)
	return secretCopy, usersCopy
}

func (m *SessionManager) rememberMediaUser(ctx context.Context, userID string) {
	m.mu.Lock()
	var added bool
	m.mediaUsers, added = appendUniqueUser(m.mediaUsers, userID)
	st := m.store
	m.mu.Unlock()

	if added && userID != "" && st != nil {
		if us, ok := st.(mediaUserStore); ok {
			_ = us.RememberAuthMediaUser(ctx, userID)
		}
	}
}

// SignMediaTokenForSession generates a short-lived HMAC-SHA256 media token bound to
// either an active web session (sessionKind=MediaSessionWeb) or a persistent device token
// (sessionKind=MediaSessionDevice) in the format "<expUnix>.<kind><sessionID>.<hmacHex>".
// Revoking/logging out the bound session or rotating credentials invalidates the token immediately.
func (m *SessionManager) SignMediaTokenForSession(userID, sessionKind, sessionID string, ttl time.Duration) (string, int64) {
	sessionKind = strings.TrimSpace(sessionKind)
	sessionID = strings.TrimSpace(sessionID)
	if sessionKind == "" || sessionID == "" {
		return m.SignMediaToken(userID, ttl)
	}
	if ttl <= 0 {
		ttl = DefaultMediaTokenTTL
	}
	userID = strings.TrimSpace(userID)
	ctx := context.Background()
	baseSecret, _ := m.ensureMediaSecretAndUsers(ctx, false)
	key := deriveMediaSigningKey(baseSecret, m.CredentialFingerprint())

	expiresAt := m.currentTime().UTC().Add(ttl).Unix()
	sig := computeBoundMediaHMAC(key, expiresAt, sessionKind, sessionID, userID)
	return fmt.Sprintf("%d.%s%s.%s", expiresAt, sessionKind, sessionID, hex.EncodeToString(sig)), expiresAt
}

// SignMediaToken generates a short-lived HMAC-SHA256 media token in the format "<expUnix>.<hmacHex>".
// When ttl <= 0, DefaultMediaTokenTTL (12h) is used.
func (m *SessionManager) SignMediaToken(userID string, ttl time.Duration) (string, int64) {
	if ttl <= 0 {
		ttl = DefaultMediaTokenTTL
	}
	userID = strings.TrimSpace(userID)
	ctx := context.Background()
	baseSecret, _ := m.ensureMediaSecretAndUsers(ctx, false)
	m.rememberMediaUser(ctx, userID)
	key := deriveMediaSigningKey(baseSecret, m.CredentialFingerprint())

	expiresAt := m.currentTime().UTC().Add(ttl).Unix()
	sig := computeMediaHMAC(key, expiresAt, userID)
	return fmt.Sprintf("%d.%s", expiresAt, hex.EncodeToString(sig)), expiresAt
}

// VerifyMediaToken verifies a media token formatted as either
// "<expUnix>.<kind><sessionID>.<hmacHex>" (session-bound, revocable) or
// "<expUnix>.<hmacHex>" (legacy/unbound) and returns the signed userID.
func (m *SessionManager) VerifyMediaToken(token string) (string, bool) {
	token = strings.TrimSpace(token)
	if token == "" {
		return "", false
	}
	parts := strings.Split(token, ".")
	if len(parts) != 2 && len(parts) != 3 {
		return "", false
	}
	expStr := parts[0]
	sigHex := parts[len(parts)-1]
	if expStr == "" || len(sigHex) != 64 {
		return "", false
	}
	expUnix, err := strconv.ParseInt(expStr, 10, 64)
	if err != nil || expUnix <= 0 {
		return "", false
	}
	nowTime := m.currentTime().UTC()
	nowUnix := nowTime.Unix()
	if expUnix <= nowUnix {
		return "", false
	}
	sigBytes, err := hex.DecodeString(sigHex)
	if err != nil || len(sigBytes) != sha256.Size {
		return "", false
	}

	ctx := context.Background()
	credFP := m.CredentialFingerprint()

	if len(parts) == 3 {
		binding := parts[1]
		if len(binding) < 2 {
			return "", false
		}
		sessionKind := binding[:1]
		sessionID := binding[1:]
		var boundUserID string
		switch sessionKind {
		case MediaSessionWeb:
			entry, ok := m.lookupWebSessionByID(sessionID, nowTime)
			if !ok {
				return "", false
			}
			boundUserID = entry.UserID
		case MediaSessionDevice:
			rec, ok, gErr := m.GetDeviceToken(ctx, sessionID)
			if gErr != nil || !ok || rec.ExpiresAt <= nowUnix {
				return "", false
			}
			if !credentialFingerprintMatches(credFP, rec.CredentialHash) {
				return "", false
			}
			boundUserID = rec.UserID
		default:
			return "", false
		}

		verifyBound := func(baseSecret []byte) bool {
			key := deriveMediaSigningKey(baseSecret, credFP)
			expected := computeBoundMediaHMAC(key, expUnix, sessionKind, sessionID, boundUserID)
			return hmac.Equal(expected, sigBytes)
		}
		baseSecret, _ := m.ensureMediaSecretAndUsers(ctx, false)
		if verifyBound(baseSecret) {
			return boundUserID, true
		}
		m.mu.RLock()
		hasStore := m.store != nil
		m.mu.RUnlock()
		if hasStore {
			baseSecret, _ = m.ensureMediaSecretAndUsers(ctx, true)
			if verifyBound(baseSecret) {
				return boundUserID, true
			}
		}
		return "", false
	}

	matchUsers := func(baseSecret []byte, users []string) (string, bool) {
		key := deriveMediaSigningKey(baseSecret, credFP)
		for _, u := range users {
			expected := computeMediaHMAC(key, expUnix, u)
			if hmac.Equal(expected, sigBytes) {
				return u, true
			}
		}
		for _, fallback := range []string{"admin", "anonymous", ""} {
			expected := computeMediaHMAC(key, expUnix, fallback)
			if hmac.Equal(expected, sigBytes) {
				return fallback, true
			}
		}
		return "", false
	}

	baseSecret, users := m.ensureMediaSecretAndUsers(ctx, false)
	if uid, ok := matchUsers(baseSecret, users); ok {
		return uid, true
	}

	// Refresh known users/secret from store once in case another instance issued a token.
	m.mu.RLock()
	hasStore := m.store != nil
	m.mu.RUnlock()
	if hasStore {
		baseSecret, users = m.ensureMediaSecretAndUsers(ctx, true)
		if uid, ok := matchUsers(baseSecret, users); ok {
			return uid, true
		}
	}
	return "", false
}
