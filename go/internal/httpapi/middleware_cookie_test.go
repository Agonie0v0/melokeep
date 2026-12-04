package httpapi

import (
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestSessionCookieSecureDerivation(t *testing.T) {
	newReq := func(remoteAddr, proto string) *http.Request {
		r := httptest.NewRequest(http.MethodPost, "/api/auth/login", nil)
		r.RemoteAddr = remoteAddr
		if proto != "" {
			r.Header.Set("X-Forwarded-Proto", proto)
		}
		return r
	}

	trusted, err := NewServer(Dependencies{TrustedProxies: []string{"10.0.0.1"}})
	if err != nil {
		t.Fatal(err)
	}
	cases := []struct {
		name string
		srv  *Server
		req  *http.Request
		want bool
	}{
		{"trusted proxy with https proto", trusted, newReq("10.0.0.1:8443", "https"), true},
		{"trusted proxy with http proto", trusted, newReq("10.0.0.1:8080", "http"), false},
		{"trusted proxy without proto header", trusted, newReq("10.0.0.1:8080", ""), false},
		{"untrusted peer claiming https", trusted, newReq("192.168.1.50:8080", "https"), false},
	}
	for _, tc := range cases {
		if got := tc.srv.sessionCookieSecure(tc.req); got != tc.want {
			t.Fatalf("%s: sessionCookieSecure = %v, want %v", tc.name, got, tc.want)
		}
	}

	// Configured CookieSecure always wins, regardless of proxy headers.
	configured, err := NewServer(Dependencies{CookieSecure: true})
	if err != nil {
		t.Fatal(err)
	}
	if !configured.sessionCookieSecure(newReq("192.168.1.50:8080", "")) {
		t.Fatal("configured CookieSecure must always produce a Secure cookie")
	}
}
