package httpapi

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	stdpath "path"
	"regexp"
	"strconv"
	"strings"

	"github.com/agonie0v0/melokeep/internal/auth"
	"github.com/agonie0v0/melokeep/internal/config"
	"github.com/agonie0v0/melokeep/internal/model"
)

type actorCtxKey struct{}

func withActor(ctx context.Context, actor auth.Actor) context.Context {
	return context.WithValue(ctx, actorCtxKey{}, actor)
}

func actorFromRequest(r *http.Request) auth.Actor {
	if r != nil {
		if a, ok := r.Context().Value(actorCtxKey{}).(auth.Actor); ok {
			return a
		}
	}
	return auth.UnauthenticatedActor()
}

func writeJSON(w http.ResponseWriter, status int, payload any) {
	data, err := json.Marshal(payload)
	if err != nil {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(http.StatusInternalServerError)
		_, _ = w.Write([]byte(`{"detail":"响应编码失败"}`))
		return
	}
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Content-Length", strconv.Itoa(len(data)))
	w.WriteHeader(status)
	_, _ = w.Write(data)
}

func writeError(w http.ResponseWriter, status int, detail any) {
	writeJSON(w, status, model.ErrorDTO{Detail: detail})
}

var inlineURLRe = regexp.MustCompile(`https?://[^\s"'<>]+`)

func redactTextURLs(text string) string {
	if text == "" || (!strings.Contains(text, "http://") && !strings.Contains(text, "https://")) {
		return text
	}
	return inlineURLRe.ReplaceAllStringFunc(text, func(raw string) string {
		return config.RedactURL(raw)
	})
}

func writeDomainError(w http.ResponseWriter, err error) {
	if err == nil {
		return
	}
	if de, ok := model.AsDomainError(err); ok {
		if de.RetryAfter > 0 {
			w.Header().Set("Retry-After", strconv.Itoa(de.RetryAfter))
		}
		detail := de.Detail
		if detail == "" {
			detail = "请求处理失败"
		}
		writeError(w, de.HTTPStatus(), redactTextURLs(detail))
		return
	}
	writeError(w, http.StatusInternalServerError, "内部服务错误")
}

var errBodyTooLarge = errors.New("request body too large")

func readBoundedBody(w http.ResponseWriter, r *http.Request, maxBytes int64) ([]byte, error) {
	if maxBytes <= 0 {
		maxBytes = int64(config.DefaultResourceBudgets().DefaultJSONMaxBytes)
	}
	if r.ContentLength > maxBytes {
		return nil, errBodyTooLarge
	}
	limited := http.MaxBytesReader(w, r.Body, maxBytes)
	data, err := io.ReadAll(limited)
	if err != nil {
		var maxErr *http.MaxBytesError
		if errors.As(err, &maxErr) {
			return nil, errBodyTooLarge
		}
		return nil, err
	}
	return data, nil
}

func decodeJSON(w http.ResponseWriter, r *http.Request, maxBytes int64, dst any) bool {
	data, err := readBoundedBody(w, r, maxBytes)
	if err != nil {
		if errors.Is(err, errBodyTooLarge) {
			writeError(w, http.StatusRequestEntityTooLarge, "请求体大小超出限制")
			return false
		}
		writeError(w, http.StatusBadRequest, "读取请求体失败")
		return false
	}
	if len(bytes.TrimSpace(data)) == 0 {
		writeJSONValidationError(w, "EOF while parsing a value")
		return false
	}
	dec := json.NewDecoder(bytes.NewReader(data))
	if err := dec.Decode(dst); err != nil {
		writeJSONValidationError(w, err.Error())
		return false
	}
	// Ensure no trailing garbage after the first JSON value.
	var extra any
	if err := dec.Decode(&extra); !errors.Is(err, io.EOF) {
		writeJSONValidationError(w, "Extra data")
		return false
	}
	return true
}

func decodeJSONOptional(w http.ResponseWriter, r *http.Request, maxBytes int64, dst any) (present bool, ok bool) {
	data, err := readBoundedBody(w, r, maxBytes)
	if err != nil {
		if errors.Is(err, errBodyTooLarge) {
			writeError(w, http.StatusRequestEntityTooLarge, "请求体大小超出限制")
			return false, false
		}
		writeError(w, http.StatusBadRequest, "读取请求体失败")
		return false, false
	}
	trimmed := bytes.TrimSpace(data)
	if len(trimmed) == 0 || bytes.Equal(trimmed, []byte("null")) {
		return false, true
	}
	dec := json.NewDecoder(bytes.NewReader(trimmed))
	if err := dec.Decode(dst); err != nil {
		writeJSONValidationError(w, err.Error())
		return true, false
	}
	var extra any
	if err := dec.Decode(&extra); !errors.Is(err, io.EOF) {
		writeJSONValidationError(w, "Extra data")
		return true, false
	}
	return true, true
}

func writeJSONValidationError(w http.ResponseWriter, msg string) {
	writeError(w, http.StatusUnprocessableEntity, []map[string]any{
		{
			"type":  "json_invalid",
			"loc":   []any{"body", 1},
			"msg":   "JSON decode error",
			"input": map[string]any{},
			"ctx":   map[string]any{"error": msg},
		},
	})
}

type trustedProxyMatcher struct {
	ips   []net.IP
	cidrs []*net.IPNet
}

func parseTrustedProxies(entries []string) trustedProxyMatcher {
	var m trustedProxyMatcher
	for _, raw := range entries {
		s := strings.TrimSpace(raw)
		if s == "" {
			continue
		}
		if strings.Contains(s, "/") {
			if _, ipNet, err := net.ParseCIDR(s); err == nil && ipNet != nil {
				m.cidrs = append(m.cidrs, ipNet)
			}
			continue
		}
		if ip := net.ParseIP(s); ip != nil {
			m.ips = append(m.ips, ip)
		}
	}
	return m
}

func (m trustedProxyMatcher) matches(ip net.IP) bool {
	if ip == nil {
		return false
	}
	for _, cand := range m.ips {
		if cand.Equal(ip) {
			return true
		}
	}
	for _, n := range m.cidrs {
		if n.Contains(ip) {
			return true
		}
	}
	return false
}

func extractRemoteIP(remoteAddr string) net.IP {
	host := strings.TrimSpace(remoteAddr)
	if host == "" {
		return nil
	}
	if h, _, err := net.SplitHostPort(host); err == nil {
		host = h
	}
	host = strings.Trim(host, "[]")
	return net.ParseIP(host)
}

// sessionCookieSecure decides the Secure attribute for the session cookie of
// this request: it honours the configured CookieSecure flag, and additionally
// treats the cookie as Secure when the request demonstrably arrived over HTTPS
// — i.e. the direct peer is a configured trusted proxy and it reports
// X-Forwarded-Proto: https. X-Forwarded-Proto from an untrusted peer is ignored.
func (s *Server) sessionCookieSecure(r *http.Request) bool {
	if s.deps.CookieSecure {
		return true
	}
	if r == nil {
		return false
	}
	remoteIP := extractRemoteIP(r.RemoteAddr)
	if remoteIP == nil || !s.trustedProxies.matches(remoteIP) {
		return false
	}
	return strings.EqualFold(strings.TrimSpace(r.Header.Get("X-Forwarded-Proto")), "https")
}

// loginRateLimitKey scopes login rate limiting to (source IP, attempted
// username) instead of IP alone, so behind a shared NAT/reverse proxy one
// attacker's failures no longer lock out legitimate logins for a different
// username from the same IP. The username is hashed so raw usernames are
// not used as limiter keys.
func loginRateLimitKey(ip, username string) string {
	sum := sha256.Sum256([]byte(strings.TrimSpace(username)))
	return ip + "|u:" + hex.EncodeToString(sum[:8])
}

func (s *Server) clientIP(r *http.Request) string {
	remoteIP := extractRemoteIP(r.RemoteAddr)
	if remoteIP != nil && s.trustedProxies.matches(remoteIP) {
		if xff := strings.TrimSpace(r.Header.Get("X-Forwarded-For")); xff != "" {
			parts := strings.Split(xff, ",")
			var leftmostValid net.IP
			for i := len(parts) - 1; i >= 0; i-- {
				cand := net.ParseIP(strings.TrimSpace(parts[i]))
				if cand == nil {
					continue
				}
				leftmostValid = cand
				if !s.trustedProxies.matches(cand) {
					return cand.String()
				}
			}
			if leftmostValid != nil {
				return leftmostValid.String()
			}
		}
		if xri := strings.TrimSpace(r.Header.Get("X-Real-IP")); xri != "" {
			if cand := net.ParseIP(xri); cand != nil {
				return cand.String()
			}
		}
	}
	if remoteIP != nil {
		return remoteIP.String()
	}
	if r.RemoteAddr != "" {
		return r.RemoteAddr
	}
	return "unknown"
}

func isAPIPath(path string) bool {
	return path == "/api" || strings.HasPrefix(path, "/api/")
}

func isAPIOrExternalPath(path string) bool {
	return isAPIPath(path) ||
		path == "/bot" || strings.HasPrefix(path, "/bot/") ||
		path == "/downloads" || strings.HasPrefix(path, "/downloads/")
}

func isStateChangingMethod(method string) bool {
	switch method {
	case http.MethodPost, http.MethodPut, http.MethodPatch, http.MethodDelete:
		return true
	default:
		return false
	}
}

func isAuthExemptAPIPath(path string) bool {
	switch path {
	case "/api/health", "/api/auth/status", "/api/auth/login":
		return true
	default:
		return false
	}
}

func isMediaStreamPath(rawPath string) bool {
	if rawPath == "" || strings.Contains(rawPath, "..") {
		return false
	}
	cleanPath := stdpath.Clean(rawPath)
	if cleanPath != rawPath {
		return false
	}
	if strings.HasPrefix(cleanPath, "/api/stream/") ||
		strings.HasPrefix(cleanPath, "/api/navidrome/stream/") ||
		strings.HasPrefix(cleanPath, "/api/navidrome/download/") ||
		strings.HasPrefix(cleanPath, "/api/navidrome/cover/") {
		return true
	}
	switch cleanPath {
	case "/api/files/audio", "/api/files/cover", "/api/files/content", "/api/artists/avatar":
		return true
	default:
		return false
	}
}

// isMediaTokenPath reports whether a media_token query parameter may authorize
// this path. It is isMediaStreamPath minus the download endpoints:
// /api/files/content serves arbitrary-type files as attachments and
// /api/navidrome/download/ serves whole-track downloads — both are downloads,
// not streaming, and must require full session/Bearer auth. A media_token ends
// up in player URLs, proxy logs and browser history, so it must only ever
// grant streaming/playback access.
func isMediaTokenPath(rawPath string) bool {
	if !isMediaStreamPath(rawPath) {
		return false
	}
	cleanPath := stdpath.Clean(rawPath)
	if cleanPath == "/api/files/content" || strings.HasPrefix(cleanPath, "/api/navidrome/download/") {
		return false
	}
	return true
}

func parseCORSOrigin(raw string, allowConfigNormalization bool) (canon, scheme, host string, ok bool) {
	origin := raw
	if allowConfigNormalization {
		origin = strings.TrimRight(strings.TrimSpace(raw), "/")
	} else {
		if strings.TrimSpace(raw) != raw {
			return "", "", "", false
		}
	}
	if origin == "" || strings.ContainsAny(origin, "\r\n*") {
		return "", "", "", false
	}
	u, err := url.Parse(origin)
	if err != nil || u.User != nil || u.Path != "" || u.RawQuery != "" || u.Fragment != "" {
		return "", "", "", false
	}
	scheme = strings.ToLower(u.Scheme)
	host = strings.ToLower(u.Hostname())
	if host == "" {
		return "", "", "", false
	}
	switch scheme {
	case "http", "https", "capacitor", "ionic":
	default:
		return "", "", "", false
	}
	port := u.Port()
	if port != "" {
		p, pErr := strconv.Atoi(port)
		if pErr != nil || p <= 0 || p > 65535 {
			return "", "", "", false
		}
		if (scheme == "http" && p == 80) || (scheme == "https" && p == 443) {
			port = ""
		}
	}
	hostPart := host
	if strings.Contains(hostPart, ":") {
		hostPart = "[" + hostPart + "]"
	}
	canon = scheme + "://" + hostPart
	if port != "" {
		canon += ":" + port
	}
	return canon, scheme, host, true
}

func parseAllowedCORSOrigins(entries []string) map[string]struct{} {
	if len(entries) == 0 {
		return nil
	}
	allowed := make(map[string]struct{}, len(entries))
	for _, raw := range entries {
		if canon, _, _, ok := parseCORSOrigin(raw, true); ok {
			allowed[canon] = struct{}{}
		}
	}
	if len(allowed) == 0 {
		return nil
	}
	return allowed
}

func (s *Server) isAllowedCORSOrigin(raw string) bool {
	canon, scheme, host, ok := parseCORSOrigin(raw, false)
	if !ok {
		return false
	}
	if (scheme == "capacitor" || scheme == "ionic") && host == "localhost" {
		return true
	}
	if len(s.allowedCORSOrigins) > 0 {
		_, listed := s.allowedCORSOrigins[canon]
		return listed
	}
	return false
}

func (s *Server) applyCORSHeaders(w http.ResponseWriter, r *http.Request) {
	origin := r.Header.Get("Origin")
	if origin == "" || !s.isAllowedCORSOrigin(origin) {
		return
	}
	h := w.Header()
	h.Set("Access-Control-Allow-Origin", origin)
	h.Set("Vary", "Origin")
	h.Set("Access-Control-Allow-Credentials", "true")
	h.Set("Access-Control-Allow-Methods", "GET, POST, PUT, PATCH, DELETE, OPTIONS")
	h.Set("Access-Control-Allow-Headers", "Content-Type, Authorization, X-MeloKeep-Request, Range")
	h.Set("Access-Control-Expose-Headers", "Content-Length, Content-Range, Accept-Ranges, Retry-After")
}

func (s *Server) authenticateAPIRequest(r *http.Request) (auth.Actor, error) {
	if s.deps.Sessions == nil {
		return auth.UnauthenticatedActor(), model.NewError(model.ErrUnauthorized, http.StatusUnauthorized, "登录已失效，请重新登录")
	}
	a, err := s.deps.Sessions.ValidateRequest(r)
	if err == nil {
		return a, nil
	}
	if (r.Method == http.MethodGet || r.Method == http.MethodHead) && isMediaTokenPath(r.URL.Path) {
		if mediaTok := strings.TrimSpace(r.URL.Query().Get("media_token")); mediaTok != "" {
			if userID, ok := s.deps.Sessions.VerifyMediaToken(mediaTok); ok {
				return auth.MediaReadActor(userID), nil
			}
		}
	}
	return auth.UnauthenticatedActor(), err
}

func (s *Server) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	defer func() {
		if rec := recover(); rec != nil {
			if s.deps.Logs != nil {
				s.deps.Logs.Push("error", redactTextURLs(fmt.Sprintf("HTTP panic: %v", rec)), "system", "")
			}
			writeError(w, http.StatusInternalServerError, "内部服务错误")
		}
	}()

	// Global security headers for every response (some media/file endpoints
	// set the same nosniff value themselves; Set is idempotent).
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("Referrer-Policy", "no-referrer")

	s.applyCORSHeaders(w, r)
	if r.Method == http.MethodOptions {
		w.WriteHeader(http.StatusNoContent)
		return
	}

	path := r.URL.Path

	// Check route matching before serving SPA fallback so unknown /api/*, /bot/*, /downloads/*
	// always return JSON 404 (or 405 if another method exists) rather than SPA HTML.
	_, pattern := s.mux.Handler(r)
	if isAPIOrExternalPath(path) && (pattern == "" || pattern == "/" || pattern == "GET /") {
		if s.hasAnyMethodForPath(path) {
			writeError(w, http.StatusMethodNotAllowed, "Method Not Allowed")
			return
		}
		writeError(w, http.StatusNotFound, "Not Found")
		return
	}

	// CSRF enforcement for state-changing /api/* requests without Bearer auth.
	if isAPIPath(path) && isStateChangingMethod(r.Method) {
		if _, hasBearer := auth.ExtractBearerToken(r); !hasBearer {
			if err := auth.CheckCSRF(r); err != nil {
				writeDomainError(w, err)
				return
			}
		}
	}

	// Auth middleware for /api/* except health/auth status/login.
	var actor auth.Actor
	if isAPIPath(path) && !isAuthExemptAPIPath(path) {
		if s.deps.AuthEnabled {
			a, err := s.authenticateAPIRequest(r)
			if err != nil {
				writeDomainError(w, err)
				return
			}
			actor = a
		} else {
			actor = auth.AnonymousWebActor()
		}
	} else if s.deps.AuthEnabled {
		if s.deps.Sessions != nil {
			if a, err := s.deps.Sessions.ValidateRequest(r); err == nil {
				actor = a
			} else {
				actor = auth.UnauthenticatedActor()
			}
		} else {
			actor = auth.UnauthenticatedActor()
		}
	} else {
		actor = auth.AnonymousWebActor()
	}

	s.mux.ServeHTTP(w, r.WithContext(withActor(r.Context(), actor)))
}

func (s *Server) hasAnyMethodForPath(reqPath string) bool {
	for _, route := range s.routes {
		if matchRoutePattern(route.Path, reqPath) {
			return true
		}
	}
	return false
}

func matchRoutePattern(pattern, actual string) bool {
	if pattern == actual {
		return true
	}
	pSegs := strings.Split(strings.Trim(pattern, "/"), "/")
	aSegs := strings.Split(strings.Trim(actual, "/"), "/")
	if len(pSegs) != len(aSegs) {
		return false
	}
	for i := range pSegs {
		if strings.HasPrefix(pSegs[i], "{") && strings.HasSuffix(pSegs[i], "}") {
			if aSegs[i] == "" {
				return false
			}
			continue
		}
		if pSegs[i] != aSegs[i] {
			return false
		}
	}
	return true
}
