package httpapi

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestLoginRateLimitKeyScopesByUsername(t *testing.T) {
	a := loginRateLimitKey("203.0.113.7", "admin")
	b := loginRateLimitKey("203.0.113.7", "alice")
	c := loginRateLimitKey("198.51.100.9", "admin")
	if a == b {
		t.Fatal("different usernames from one IP must get different limiter keys")
	}
	if a == c {
		t.Fatal("same username from different IPs must get different limiter keys")
	}
	if !strings.HasPrefix(a, "203.0.113.7|u:") {
		t.Fatalf("key must keep the IP prefix for observability, got %q", a)
	}
	if strings.Contains(a, "admin") {
		t.Fatalf("key must not embed the raw username, got %q", a)
	}
	if loginRateLimitKey("203.0.113.7", " admin ") != a {
		t.Fatal("username must be trimmed before hashing")
	}
}

func TestClientIPHonoursXRealIPOnlyFromTrustedProxy(t *testing.T) {
	trusted, err := NewServer(Dependencies{TrustedProxies: []string{"10.0.0.1"}})
	if err != nil {
		t.Fatal(err)
	}
	newReq := func(remoteAddr, realIP string) *http.Request {
		r := httptest.NewRequest(http.MethodPost, "/api/auth/login", nil)
		r.RemoteAddr = remoteAddr
		if realIP != "" {
			r.Header.Set("X-Real-IP", realIP)
		}
		return r
	}
	if got := trusted.clientIP(newReq("10.0.0.1:8080", "203.0.113.7")); got != "203.0.113.7" {
		t.Fatalf("trusted proxy X-Real-IP must be honoured, got %q", got)
	}
	if got := trusted.clientIP(newReq("192.168.1.50:8080", "203.0.113.7")); got != "192.168.1.50" {
		t.Fatalf("untrusted peer X-Real-IP must be ignored, got %q", got)
	}
}
