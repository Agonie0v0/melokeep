package httpapi

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"

	"github.com/agonie0v0/melokeep/internal/auth"
	"github.com/agonie0v0/melokeep/internal/model"
)

func TestSystemUpdateApplyTargetImageValidation(t *testing.T) {
	selfID := "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789"
	validDigest := "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

	var mu sync.Mutex
	currentConfigImage := "127.0.0.1:5000/ops/melokeep:v1.0.0"
	var pulledRefs []string

	dockerSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case r.Method == http.MethodGet && r.URL.Path == "/_ping":
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte("OK"))
		case r.Method == http.MethodGet && r.URL.Path == "/containers/"+selfID+"/json":
			mu.Lock()
			cfgImg := currentConfigImage
			mu.Unlock()
			_ = json.NewEncoder(w).Encode(map[string]any{
				"Id":     selfID,
				"Name":   "/melokeep",
				"Image":  "sha256:same-sha",
				"Config": map[string]any{"Image": cfgImg},
			})
		case r.Method == http.MethodPost && r.URL.Path == "/images/create":
			mu.Lock()
			pulledRefs = append(pulledRefs, r.URL.Query().Get("fromImage")+":"+r.URL.Query().Get("tag"))
			mu.Unlock()
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte(`{"status":"Pull complete","id":"l1"}` + "\n"))
		case r.Method == http.MethodGet && strings.HasPrefix(r.URL.Path, "/images/"):
			_ = json.NewEncoder(w).Encode(map[string]any{"Id": "sha256:same-sha"})
		default:
			http.NotFound(w, r)
		}
	}))
	defer dockerSrv.Close()

	t.Setenv("MELOKEEP_DOCKER_SOCKET", dockerSrv.URL)
	t.Setenv("MELOKEEP_CONTAINER_ID", selfID)
	t.Setenv("MELOKEEP_UPDATE_WEBHOOK_URL", "")

	newApplyServer := func(t *testing.T) *Server {
		t.Helper()
		srv, _, _ := newTestServer(t, func(d *Dependencies, _ string) {
			d.BuildInfo = model.BuildInfoDTO{Version: "v1.0.0", InContainer: true}
		})
		return srv
	}

	callApply := func(srv *Server, payload any) *httptest.ResponseRecorder {
		raw, _ := json.Marshal(payload)
		req := httptest.NewRequest(http.MethodPost, "/api/system/update/apply", bytes.NewReader(raw))
		req.Header.Set("Content-Type", "application/json")
		req.Header.Set("X-MeloKeep-Request", "1")
		rec := httptest.NewRecorder()
		srv.ServeHTTP(rec, req)
		return rec
	}

	// 1. Malformed target_image -> 400 Bad Request, never pulls.
	srvBad := newApplyServer(t)
	badImages := []string{
		"   ",
		"ghcr.io/agonie0v0/melokeep:latest\n--privileged",
		"ghcr.io/agonie0v0/melokeep:latest evil",
		"ghcr.io/agonie0v0/../melokeep:latest",
		"ghcr.io/agonie0v0/melokeep:-badtag",
		"ghcr.io/agonie0v0/melokeep@sha256:short",
		validDigest,
	}
	for _, img := range badImages {
		rec := callApply(srvBad, map[string]any{"target_image": img})
		if rec.Code != http.StatusBadRequest {
			t.Fatalf("expected 400 for malformed target_image %q, got %d %s", img, rec.Code, rec.Body.String())
		}
	}

	// 2. Third-party malicious repository -> 403 Forbidden, never pulls.
	evilImages := []string{
		"evil.example/attacker/pwn:latest",
		"alpine:latest",
		"ghcr.io/attacker/melokeep:latest",
		"ghcr.io/agonie0v0/melokeep-evil:latest",
		"127.0.0.1:5000/other/melokeep:v2",
		"127.0.0.1:5001/ops/melokeep:v2",
	}
	for _, img := range evilImages {
		rec := callApply(srvBad, map[string]any{"target_image": img})
		if rec.Code != http.StatusForbidden {
			t.Fatalf("expected 403 for third-party target_image %q, got %d %s", img, rec.Code, rec.Body.String())
		}
	}

	mu.Lock()
	if len(pulledRefs) != 0 {
		t.Fatalf("expected no Docker pulls for rejected target_images, got %v", pulledRefs)
	}
	mu.Unlock()

	// 3. Authorized same-repo tag, same-repo digest, official whitelist tag & digest -> 202 Accepted.
	allowedImages := []string{
		"127.0.0.1:5000/ops/melokeep:v1.1.0",
		"127.0.0.1:5000/ops/melokeep@" + validDigest,
		"ghcr.io/agonie0v0/melokeep:v2.0.0",
		"ghcr.io/agonie0v0/melokeep@" + validDigest,
	}
	for _, img := range allowedImages {
		srv := newApplyServer(t)
		rec := callApply(srv, map[string]any{"target_image": img})
		if rec.Code != http.StatusAccepted {
			t.Fatalf("expected 202 for authorized target_image %q, got %d %s", img, rec.Code, rec.Body.String())
		}
	}

	// 4. Non-admin / ReadOnlyAI actors are rejected with 403.
	srvPerm := newApplyServer(t)
	roAI := auth.WebAdminActor("admin")
	roAI.ReadOnlyAI = true
	for _, actor := range []auth.Actor{
		auth.UnauthenticatedActor(),
		auth.ChannelActor("telegram", "u1", auth.PermRead),
		roAI,
	} {
		req := httptest.NewRequest(http.MethodPost, "/api/system/update/apply", bytes.NewReader([]byte(`{}`)))
		req.Header.Set("Content-Type", "application/json")
		req = req.WithContext(withActor(req.Context(), actor))
		rec := httptest.NewRecorder()
		srvPerm.handleSystemUpdateApply(rec, req)
		if rec.Code != http.StatusForbidden {
			t.Fatalf("expected 403 for actor %+v, got %d", actor, rec.Code)
		}
	}
}
