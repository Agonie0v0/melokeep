package httpapi

import (
	"net/http"
	"net/http/httptest"
	"testing"
	"testing/fstest"
)

func TestGlobalSecurityHeaders(t *testing.T) {
	srv, err := NewServer(Dependencies{
		FrontendFS: fstest.MapFS{
			"index.html": &fstest.MapFile{Data: []byte("<html>ok</html>")},
		},
	})
	if err != nil {
		t.Fatal(err)
	}

	// API responses carry nosniff + no-referrer.
	apiRec := httptest.NewRecorder()
	srv.ServeHTTP(apiRec, httptest.NewRequest(http.MethodGet, "/api/health", nil))
	if got := apiRec.Header().Get("X-Content-Type-Options"); got != "nosniff" {
		t.Fatalf("expected nosniff on API response, got %q", got)
	}
	if got := apiRec.Header().Get("Referrer-Policy"); got != "no-referrer" {
		t.Fatalf("expected no-referrer on API response, got %q", got)
	}

	// The HTML shell additionally carries anti-framing headers.
	htmlRec := httptest.NewRecorder()
	srv.ServeHTTP(htmlRec, httptest.NewRequest(http.MethodGet, "/", nil))
	if got := htmlRec.Header().Get("X-Frame-Options"); got != "SAMEORIGIN" {
		t.Fatalf("expected X-Frame-Options SAMEORIGIN on HTML, got %q", got)
	}
	if got := htmlRec.Header().Get("Content-Security-Policy"); got != "frame-ancestors 'self'" {
		t.Fatalf("expected CSP frame-ancestors on HTML, got %q", got)
	}
	if got := htmlRec.Header().Get("X-Content-Type-Options"); got != "nosniff" {
		t.Fatalf("expected nosniff on HTML, got %q", got)
	}
}
