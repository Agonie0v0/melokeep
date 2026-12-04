package dockerupdate

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/agonie0v0/melokeep/internal/model"
)

func TestExtractContainerIDAndNormalizeImageRef(t *testing.T) {
	wantID := "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
	mountInfo := "123 100 0:45 /docker/containers/" + wantID + "/resolv.conf /etc/resolv.conf rw - ext4 /dev/sda1 rw\n"
	if got := ExtractContainerIDFromMountInfo(mountInfo); got != wantID {
		t.Fatalf("ExtractContainerIDFromMountInfo = %q, want %q", got, wantID)
	}

	cgroup := "0::/system.slice/docker-" + wantID + ".scope\n"
	if got := ExtractContainerIDFromCgroup(cgroup); got != wantID {
		t.Fatalf("ExtractContainerIDFromCgroup = %q, want %q", got, wantID)
	}

	if got := NormalizeImageRef("ghcr.io/agonie0v0/melokeep"); got != "ghcr.io/agonie0v0/melokeep:latest" {
		t.Fatalf("NormalizeImageRef untagged = %q", got)
	}
	if got := NormalizeImageRef("127.0.0.1:5000/melokeep"); got != "127.0.0.1:5000/melokeep:latest" {
		t.Fatalf("NormalizeImageRef registry port untagged = %q", got)
	}
	repo, tag := SplitImageRef("127.0.0.1:5000/melokeep:v1.2.3")
	if repo != "127.0.0.1:5000/melokeep" || tag != "v1.2.3" {
		t.Fatalf("SplitImageRef = (%q, %q)", repo, tag)
	}
}

func TestProbePriorityAndPermissionErrors(t *testing.T) {
	ctx := context.Background()

	// 1. Webhook takes highest priority.
	mWebhook := NewManager(Options{
		WebhookURL: "https://hooks.example.com/update",
	})
	st := mWebhook.Probe(ctx)
	if !st.Supported || st.Mode != "webhook" {
		t.Fatalf("expected webhook mode supported, got %+v", st)
	}

	// 2. Missing socket in container returns mode=none with compose mount guide.
	mMissing := NewManager(Options{
		InContainer: true,
		SocketPath:  filepath.Join(t.TempDir(), "nonexistent.sock"),
	})
	st = mMissing.Probe(ctx)
	if st.Supported || st.Mode != "none" || st.Reason != ReasonSocketMissing {
		t.Fatalf("expected missing socket reason, got %+v", st)
	}

	// 3. Socket exists but returns 403 Forbidden -> mode=docker_socket, supported=false, ReasonSocketPermDenied.
	permSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusForbidden)
	}))
	defer permSrv.Close()
	mPerm := NewManager(Options{
		InContainer: true,
		SocketPath:  permSrv.URL,
	})
	st = mPerm.Probe(ctx)
	if st.Supported || st.Mode != "docker_socket" || st.Reason != ReasonSocketPermDenied {
		t.Fatalf("expected permission denied reason, got %+v", st)
	}

	// 4. Disabled via AllowSelfUpdate=false.
	allowFalse := false
	mDisabled := NewManager(Options{
		InContainer:     true,
		SocketPath:      permSrv.URL,
		AllowSelfUpdate: &allowFalse,
	})
	st = mDisabled.Probe(ctx)
	if st.Supported || st.Mode != "none" {
		t.Fatalf("expected disabled self update to report mode=none, got %+v", st)
	}
}

func TestManagerStartUpToDateAndRecreate(t *testing.T) {
	ctx := context.Background()
	selfID := "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789"

	var mu sync.Mutex
	pulledImageSHA := "sha256:old-image"
	var helperCreated bool
	var helperStarted bool
	var helperImage string
	var helperCmd []any
	blockPull := make(chan struct{})
	close(blockPull)

	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case r.Method == http.MethodGet && r.URL.Path == "/_ping":
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte("OK"))
		case r.Method == http.MethodGet && r.URL.Path == "/containers/"+selfID+"/json":
			_ = json.NewEncoder(w).Encode(map[string]any{
				"Id":    selfID,
				"Name":  "/melokeep",
				"Image": "sha256:old-image",
				"Config": map[string]any{
					"Image": "ghcr.io/agonie0v0/melokeep:latest",
				},
			})
		case r.Method == http.MethodPost && r.URL.Path == "/images/create":
			mu.Lock()
			ch := blockPull
			mu.Unlock()
			<-ch
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte(`{"status":"Downloading","id":"layer1","progressDetail":{"current":50,"total":100}}` + "\n"))
			_, _ = w.Write([]byte(`{"status":"Pull complete","id":"layer1","progressDetail":{"current":100,"total":100}}` + "\n"))
		case r.Method == http.MethodGet && strings.HasPrefix(r.URL.Path, "/images/"):
			mu.Lock()
			sha := pulledImageSHA
			mu.Unlock()
			_ = json.NewEncoder(w).Encode(map[string]any{"Id": sha})
		case r.Method == http.MethodPost && r.URL.Path == "/containers/create":
			var body map[string]any
			_ = json.NewDecoder(r.Body).Decode(&body)
			mu.Lock()
			helperCreated = true
			helperImage, _ = body["Image"].(string)
			helperCmd, _ = body["Cmd"].([]any)
			mu.Unlock()
			w.WriteHeader(http.StatusCreated)
			_ = json.NewEncoder(w).Encode(map[string]any{"Id": "helper-123"})
		case r.Method == http.MethodPost && r.URL.Path == "/containers/helper-123/start":
			mu.Lock()
			helperStarted = true
			mu.Unlock()
			w.WriteHeader(http.StatusNoContent)
		default:
			http.NotFound(w, r)
		}
	}))
	defer srv.Close()

	mountFile := filepath.Join(t.TempDir(), "mountinfo")
	_ = os.WriteFile(mountFile, []byte("/docker/containers/"+selfID+"/hostname\n"), 0o644)

	mgr := NewManager(Options{
		InContainer:   true,
		SocketPath:    srv.URL,
		MountInfoPath: mountFile,
	})

	// Case 1: Image SHA unchanged -> stage="up_to_date" without creating helper container.
	if _, err := mgr.Start(ctx, ""); err != nil {
		t.Fatalf("Start up_to_date: %v", err)
	}
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		st := mgr.Status(ctx)
		if !st.InProgress {
			if st.Stage != "up_to_date" || st.Progress != 100 {
				t.Fatalf("expected stage=up_to_date progress=100, got %+v", st)
			}
			break
		}
		time.Sleep(15 * time.Millisecond)
	}
	mu.Lock()
	if helperCreated {
		t.Fatalf("helper container should not be created when image is already up_to_date")
	}
	// Case 2: Image SHA updated -> spawns helper container using selfCont.Image and transitions to stage="restarting".
	pulledImageSHA = "sha256:new-image"
	gate := make(chan struct{})
	blockPull = gate
	mu.Unlock()

	if _, err := mgr.Start(ctx, ""); err != nil {
		t.Fatalf("Start recreate: %v", err)
	}
	// Concurrent Start while in_progress must return 409 Conflict.
	if _, err := mgr.Start(ctx, ""); err == nil {
		t.Fatalf("expected 409 conflict on concurrent Start")
	}
	close(gate)

	for time.Now().Before(time.Now().Add(3 * time.Second)) {
		st := mgr.Status(ctx)
		if st.Stage == "restarting" {
			break
		}
		time.Sleep(15 * time.Millisecond)
	}
	stFinal := mgr.Status(ctx)
	if stFinal.Stage != "restarting" {
		t.Fatalf("expected stage=restarting, got %+v", stFinal)
	}
	mu.Lock()
	defer mu.Unlock()
	if !helperCreated || !helperStarted || len(helperCmd) == 0 {
		t.Fatalf("expected helper created and started, created=%v started=%v cmd=%v", helperCreated, helperStarted, helperCmd)
	}
	if helperImage != "sha256:old-image" {
		t.Fatalf("expected helper container to use verified selfCont.Image %q, got %q", "sha256:old-image", helperImage)
	}
}

func TestRunHelperSwapAndRollback(t *testing.T) {
	ctx := context.Background()
	targetID := "11223344556677889900aabbccddeeff11223344556677889900aabbccddeeff"

	t.Run("successful swap stops renames creates starts and removes rollback", func(t *testing.T) {
		var mu sync.Mutex
		var events []string
		var createdConfig map[string]any

		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			mu.Lock()
			defer mu.Unlock()
			switch {
			case r.Method == http.MethodGet && r.URL.Path == "/containers/"+targetID+"/json":
				events = append(events, "inspect")
				_ = json.NewEncoder(w).Encode(map[string]any{
					"Id":    targetID,
					"Name":  "/melokeep",
					"Image": "sha256:old",
					"Config": map[string]any{
						"Image":    "ghcr.io/agonie0v0/melokeep:latest",
						"Hostname": "112233445566",
						"Env":      []string{"MELOKEEP_PORT=8765"},
					},
					"HostConfig": map[string]any{
						"Binds": []string{"/host/data:/data", "/host/music:/music"},
					},
					"NetworkSettings": map[string]any{
						"Networks": map[string]any{
							"bridge":     map[string]any{},
							"custom_net": map[string]any{"Aliases": []string{"melokeep"}},
						},
					},
				})
			case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/stop":
				events = append(events, "stop_old")
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/rename":
				name := r.URL.Query().Get("name")
				if strings.HasPrefix(name, "melokeep-rollback-") {
					events = append(events, "rename_to_rollback")
				} else {
					events = append(events, "rename_to_"+name)
				}
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodPost && r.URL.Path == "/containers/create":
				events = append(events, "create_new:"+r.URL.Query().Get("name"))
				_ = json.NewDecoder(r.Body).Decode(&createdConfig)
				w.WriteHeader(http.StatusCreated)
				_ = json.NewEncoder(w).Encode(map[string]any{"Id": "new-container-999"})
			case r.Method == http.MethodPost && r.URL.Path == "/networks/custom_net/connect":
				events = append(events, "connect_custom_net")
				w.WriteHeader(http.StatusOK)
			case r.Method == http.MethodPost && r.URL.Path == "/containers/new-container-999/start":
				events = append(events, "start_new")
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodGet && r.URL.Path == "/containers/new-container-999/json":
				if len(events) == 0 || events[len(events)-1] != "inspect_new" {
					events = append(events, "inspect_new")
				}
				_ = json.NewEncoder(w).Encode(map[string]any{
					"Id": "new-container-999",
					"State": map[string]any{
						"Status":  "running",
						"Running": true,
					},
				})
			case r.Method == http.MethodDelete && r.URL.Path == "/containers/"+targetID:
				events = append(events, "remove_old")
				w.WriteHeader(http.StatusNoContent)
			default:
				http.NotFound(w, r)
			}
		}))
		defer srv.Close()

		err := RunHelper(ctx, HelperOptions{
			SocketPath:         srv.URL,
			TargetID:           targetID,
			TargetImage:        "ghcr.io/agonie0v0/melokeep:latest",
			HealthWaitTimeout:  2 * time.Second,
			HealthPollInterval: 5 * time.Millisecond,
			StableRunningTime:  15 * time.Millisecond,
		})
		if err != nil {
			t.Fatalf("RunHelper failed: %v", err)
		}

		wantOrder := []string{
			"inspect",
			"stop_old",
			"rename_to_rollback",
			"create_new:melokeep",
			"connect_custom_net",
			"start_new",
			"inspect_new",
			"remove_old",
		}
		if !slices.Equal(events, wantOrder) {
			t.Fatalf("unexpected helper lifecycle order:\ngot:  %v\nwant: %v", events, wantOrder)
		}
		if hn, _ := createdConfig["Hostname"].(string); hn != "" {
			t.Fatalf("expected short container ID hostname cleared on new container, got %q", hn)
		}
	})

	t.Run("failure to start new container rolls back to original container", func(t *testing.T) {
		var mu sync.Mutex
		var events []string

		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			mu.Lock()
			defer mu.Unlock()
			switch {
			case r.Method == http.MethodGet && r.URL.Path == "/containers/"+targetID+"/json":
				events = append(events, "inspect")
				_ = json.NewEncoder(w).Encode(map[string]any{
					"Id":     targetID,
					"Name":   "/melokeep",
					"Config": map[string]any{"Image": "ghcr.io/agonie0v0/melokeep:latest"},
				})
			case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/stop":
				events = append(events, "stop_old")
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/rename":
				name := r.URL.Query().Get("name")
				if strings.HasPrefix(name, "melokeep-rollback-") {
					events = append(events, "rename_to_rollback")
				} else if name == "melokeep" {
					events = append(events, "rollback_rename_orig")
				}
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodPost && r.URL.Path == "/containers/create":
				events = append(events, "create_new")
				w.WriteHeader(http.StatusCreated)
				_ = json.NewEncoder(w).Encode(map[string]any{"Id": "broken-new-id"})
			case r.Method == http.MethodPost && r.URL.Path == "/containers/broken-new-id/start":
				events = append(events, "start_new_fail")
				w.WriteHeader(http.StatusInternalServerError)
				_, _ = w.Write([]byte(`{"message":"port bind conflict"}`))
			case r.Method == http.MethodDelete && r.URL.Path == "/containers/broken-new-id":
				events = append(events, "remove_broken_new")
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/start":
				events = append(events, "rollback_start_old")
				w.WriteHeader(http.StatusNoContent)
			default:
				http.NotFound(w, r)
			}
		}))
		defer srv.Close()

		err := RunHelper(ctx, HelperOptions{
			SocketPath:  srv.URL,
			TargetID:    targetID,
			TargetImage: "ghcr.io/agonie0v0/melokeep:latest",
		})
		if err == nil {
			t.Fatalf("expected RunHelper error when new container fails to start")
		}
		wantOrder := []string{
			"inspect",
			"stop_old",
			"rename_to_rollback",
			"create_new",
			"start_new_fail",
			"remove_broken_new",
			"rollback_rename_orig",
			"rollback_start_old",
		}
		if !slices.Equal(events, wantOrder) {
			t.Fatalf("unexpected rollback sequence:\ngot:  %v\nwant: %v", events, wantOrder)
		}
	})
}

func TestParseAndValidateTargetImage(t *testing.T) {
	validDigest := "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

	t.Run("rejects malformed syntax whitespace control chars and injection", func(t *testing.T) {
		badRefs := []string{
			"",
			"   ",
			"ghcr.io/agonie0v0/melokeep:latest ",
			" ghcr.io/agonie0v0/melokeep:latest",
			"ghcr.io/agonie0v0/melokeep:latest\n--privileged",
			"ghcr.io/agonie0v0/melokeep:latest\r\nX-Inject: 1",
			"ghcr.io/agonie0v0/melokeep:latest\x00",
			"ghcr.io/agonie0v0/melokeep:latest evil",
			"https://ghcr.io/agonie0v0/melokeep:latest",
			"ghcr.io\\agonie0v0\\melokeep:latest",
			"ghcr.io/agonie0v0/../melokeep:latest",
			"ghcr.io/agonie0v0/./melokeep:latest",
			"ghcr.io/Agonie0v0/melokeep:latest",
			"ghcr.io/agonie0v0/melokeep:",
			"ghcr.io/agonie0v0/melokeep:-badtag",
			"ghcr.io/agonie0v0/melokeep:.badtag",
			"ghcr.io/agonie0v0/melokeep:a..b",
			"ghcr.io/agonie0v0/melokeep:bad?query=1",
			"ghcr.io/agonie0v0/melokeep:bad#frag",
			"ghcr.io/agonie0v0/melokeep@",
			"ghcr.io/agonie0v0/melokeep@sha256:short",
			"ghcr.io/agonie0v0/melokeep@sha256:0123456789ABCDEF0123456789abcdef0123456789abcdef0123456789abcdef",
			"user@ghcr.io/agonie0v0/melokeep@" + validDigest,
			"127.0.0.1:99999/melokeep:v1",
			"127.0.0.1:/melokeep:v1",
			"[::1]:/melokeep:v1",
			validDigest,
		}
		for _, ref := range badRefs {
			_, err := ValidateTargetImage(ref, "ghcr.io/agonie0v0/melokeep:latest")
			if err == nil {
				t.Fatalf("expected invalid image ref %q to be rejected", ref)
			}
			de, ok := model.AsDomainError(err)
			if !ok || de.HTTPStatus() != http.StatusBadRequest {
				t.Fatalf("expected 400 Bad Request for %q, got %v", ref, err)
			}
		}
	})

	t.Run("rejects third-party repositories with 403", func(t *testing.T) {
		cases := []struct {
			current string
			target  string
		}{
			{"ghcr.io/agonie0v0/melokeep:latest", "alpine:latest"},
			{"ghcr.io/agonie0v0/melokeep:latest", "busybox"},
			{"ghcr.io/agonie0v0/melokeep:latest", "evil.example/attacker/pwn:latest"},
			{"ghcr.io/agonie0v0/melokeep:latest", "ghcr.io/attacker/melokeep:latest"},
			{"ghcr.io/agonie0v0/melokeep:latest", "ghcr.io/agonie0v0/melokeep-evil:latest"},
			{"ghcr.io/agonie0v0/melokeep:latest", "ghcr.io/agonie0v0/melokeep/sub:latest"},
			{"127.0.0.1:5000/ops/melokeep:v1", "127.0.0.1:5000/ops/other:v2"},
			{"127.0.0.1:5000/ops/melokeep:v1", "127.0.0.1:5001/ops/melokeep:v2"},
			{"", "docker.io/attacker/melokeep:latest"},
		}
		for _, tc := range cases {
			_, err := ValidateTargetImage(tc.target, tc.current)
			if err == nil {
				t.Fatalf("expected third-party ref %q (current=%q) to be rejected", tc.target, tc.current)
			}
			de, ok := model.AsDomainError(err)
			if !ok || de.HTTPStatus() != http.StatusForbidden {
				t.Fatalf("expected 403 Forbidden for %q, got %v", tc.target, err)
			}
		}
	})

	t.Run("allows official whitelist and same-repository tags or digests", func(t *testing.T) {
		cases := []struct {
			current  string
			target   string
			wantNorm string
		}{
			{"ghcr.io/agonie0v0/melokeep:v1.0", "ghcr.io/agonie0v0/melokeep", "ghcr.io/agonie0v0/melokeep:latest"},
			{"ghcr.io/agonie0v0/melokeep:v1.0", "ghcr.io/agonie0v0/melokeep:v2.0.1", "ghcr.io/agonie0v0/melokeep:v2.0.1"},
			{"ghcr.io/agonie0v0/melokeep:v1.0", "GHCR.IO/agonie0v0/melokeep:v2.0.1", "ghcr.io/agonie0v0/melokeep:v2.0.1"},
			{"ghcr.io/agonie0v0/melokeep:v1.0", "ghcr.io/agonie0v0/melokeep@" + validDigest, "ghcr.io/agonie0v0/melokeep@" + validDigest},
			{"ghcr.io/agonie0v0/melokeep:v1.0", "ghcr.io/agonie0v0/melokeep:v2.0@" + validDigest, "ghcr.io/agonie0v0/melokeep:v2.0@" + validDigest},
			{"127.0.0.1:5000/ops/melokeep:v1", "127.0.0.1:5000/ops/melokeep:v2", "127.0.0.1:5000/ops/melokeep:v2"},
			{"127.0.0.1:5000/ops/melokeep:v1", "127.0.0.1:5000/ops/melokeep@" + validDigest, "127.0.0.1:5000/ops/melokeep@" + validDigest},
			{"127.0.0.1:5000/ops/melokeep:v1", "ghcr.io/agonie0v0/melokeep:v2", "ghcr.io/agonie0v0/melokeep:v2"},
			{"myorg/melokeep:v1", "docker.io/myorg/melokeep:v2", "docker.io/myorg/melokeep:v2"},
			{"docker.io/myorg/melokeep:v1", "index.docker.io/myorg/melokeep:v2", "docker.io/myorg/melokeep:v2"},
		}
		for _, tc := range cases {
			got, err := ValidateTargetImage(tc.target, tc.current)
			if err != nil {
				t.Fatalf("expected target %q (current=%q) allowed, got err: %v", tc.target, tc.current, err)
			}
			if got.Normalized != tc.wantNorm {
				t.Fatalf("ValidateTargetImage(%q) normalized = %q, want %q", tc.target, got.Normalized, tc.wantNorm)
			}
		}

		from, tag := SplitImageRef("ghcr.io/agonie0v0/melokeep:v2.0@" + validDigest)
		if from != "ghcr.io/agonie0v0/melokeep" || tag != validDigest {
			t.Fatalf("SplitImageRef tag+digest = (%q, %q)", from, tag)
		}
	})
}

func TestManagerStartRejectsUntrustedImageAndHelperPrefersSelfImage(t *testing.T) {
	ctx := context.Background()
	selfID := "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"

	t.Run("rejects third-party target_image synchronously without pulling", func(t *testing.T) {
		var pullCalled bool
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			switch {
			case r.Method == http.MethodGet && r.URL.Path == "/_ping":
				w.WriteHeader(http.StatusOK)
			case r.Method == http.MethodGet && r.URL.Path == "/containers/"+selfID+"/json":
				_ = json.NewEncoder(w).Encode(map[string]any{
					"Id":     selfID,
					"Name":   "/melokeep",
					"Image":  "sha256:verified-self",
					"Config": map[string]any{"Image": "ghcr.io/agonie0v0/melokeep:v1"},
				})
			case r.Method == http.MethodPost && r.URL.Path == "/images/create":
				pullCalled = true
				w.WriteHeader(http.StatusOK)
			default:
				http.NotFound(w, r)
			}
		}))
		defer srv.Close()

		mgr := NewManager(Options{
			InContainer:     true,
			SocketPath:      srv.URL,
			SelfContainerID: selfID,
		})

		_, err := mgr.Start(ctx, "evil.io/pwn/root:latest")
		if err == nil {
			t.Fatalf("expected error for evil third-party image")
		}
		de, ok := model.AsDomainError(err)
		if !ok || de.HTTPStatus() != http.StatusForbidden {
			t.Fatalf("expected 403 Forbidden, got %v", err)
		}
		if pullCalled {
			t.Fatalf("PullImage must not be called for rejected target_image")
		}
		if st := mgr.Status(ctx); st.InProgress {
			t.Fatalf("manager must not remain InProgress after rejected Start: %+v", st)
		}
	})

	t.Run("helper strictly uses selfCont.Image and never falls back to targetImage on create failure", func(t *testing.T) {
		var mu sync.Mutex
		var createImages []string

		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			switch {
			case r.Method == http.MethodGet && r.URL.Path == "/_ping":
				w.WriteHeader(http.StatusOK)
			case r.Method == http.MethodGet && r.URL.Path == "/containers/"+selfID+"/json":
				_ = json.NewEncoder(w).Encode(map[string]any{
					"Id":     selfID,
					"Name":   "/melokeep",
					"Image":  "sha256:verified-self-only",
					"Config": map[string]any{"Image": "ghcr.io/agonie0v0/melokeep:v1"},
				})
			case r.Method == http.MethodPost && r.URL.Path == "/images/create":
				w.WriteHeader(http.StatusOK)
				_, _ = w.Write([]byte(`{"status":"Pull complete"}` + "\n"))
			case r.Method == http.MethodGet && strings.HasPrefix(r.URL.Path, "/images/"):
				_ = json.NewEncoder(w).Encode(map[string]any{"Id": "sha256:new-pulled-image"})
			case r.Method == http.MethodPost && r.URL.Path == "/containers/create":
				var body map[string]any
				_ = json.NewDecoder(r.Body).Decode(&body)
				mu.Lock()
				img, _ := body["Image"].(string)
				createImages = append(createImages, img)
				mu.Unlock()
				w.WriteHeader(http.StatusInternalServerError)
				_, _ = w.Write([]byte(`{"message":"create failed"}`))
			default:
				http.NotFound(w, r)
			}
		}))
		defer srv.Close()

		mgr := NewManager(Options{
			InContainer:     true,
			SocketPath:      srv.URL,
			SelfContainerID: selfID,
		})
		if _, err := mgr.Start(ctx, "ghcr.io/agonie0v0/melokeep:v2"); err != nil {
			t.Fatalf("Start failed: %v", err)
		}
		deadline := time.Now().Add(3 * time.Second)
		for time.Now().Before(deadline) {
			st := mgr.Status(ctx)
			if !st.InProgress && st.Stage == "failed" {
				break
			}
			time.Sleep(15 * time.Millisecond)
		}
		mu.Lock()
		defer mu.Unlock()
		if len(createImages) != 1 || createImages[0] != "sha256:verified-self-only" {
			t.Fatalf("expected single CreateContainer attempt with selfCont.Image only, got %v", createImages)
		}
	})

	t.Run("selectHelperImage degrades only when selfCont.Image is empty", func(t *testing.T) {
		img, err := selectHelperImage(ContainerInspect{
			Image:  "sha256:running-self",
			Config: map[string]any{"Image": "ghcr.io/agonie0v0/melokeep:v1"},
		}, "ghcr.io/agonie0v0/melokeep:v2")
		if err != nil || img != "sha256:running-self" {
			t.Fatalf("selectHelperImage with self Image = (%q, %v)", img, err)
		}

		imgFallbackCfg, err := selectHelperImage(ContainerInspect{
			Image:  "",
			Config: map[string]any{"Image": "ghcr.io/agonie0v0/melokeep:v1"},
		}, "ghcr.io/agonie0v0/melokeep:v2")
		if err != nil || imgFallbackCfg != "ghcr.io/agonie0v0/melokeep:v1" {
			t.Fatalf("selectHelperImage empty self Image fallback = (%q, %v)", imgFallbackCfg, err)
		}

		imgFallbackTarget, err := selectHelperImage(ContainerInspect{
			Image: "",
		}, "ghcr.io/agonie0v0/melokeep:v2")
		if err != nil || imgFallbackTarget != "ghcr.io/agonie0v0/melokeep:v2" {
			t.Fatalf("selectHelperImage empty self & config fallback = (%q, %v)", imgFallbackTarget, err)
		}
	})
}

func TestRunHelperNetworkSanitizationHealthCheckAndRollback(t *testing.T) {
	ctx := context.Background()
	targetID := "11223344556677889900aabbccddeeff11223344556677889900aabbccddeeff"

	t.Run("skips primary NetworkMode sanitizes extra EndpointConfig and waits for healthy", func(t *testing.T) {
		var mu sync.Mutex
		var events []string
		var createBody map[string]any
		var connectedNets []string
		var extraConnectBody map[string]any
		inspectNewCalls := 0

		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			mu.Lock()
			defer mu.Unlock()
			switch {
			case r.Method == http.MethodGet && r.URL.Path == "/containers/"+targetID+"/json":
				events = append(events, "inspect_old")
				_ = json.NewEncoder(w).Encode(map[string]any{
					"Id":    targetID,
					"Name":  "/melokeep",
					"Image": "sha256:old",
					"Config": map[string]any{
						"Image": "ghcr.io/agonie0v0/melokeep:v1",
					},
					"HostConfig": map[string]any{
						"NetworkMode": "melokeep_default",
					},
					"NetworkSettings": map[string]any{
						"Networks": map[string]any{
							"melokeep_default": map[string]any{
								"Aliases":    []string{"melokeep", "112233445566"},
								"EndpointID": "old-ep-primary",
								"NetworkID":  "old-net-primary",
								"Gateway":    "172.18.0.1",
								"IPAddress":  "172.18.0.2",
								"MacAddress": "02:42:ac:12:00:02",
							},
							"proxy_net": map[string]any{
								"Aliases":           []string{"melokeep-proxy", "112233445566"},
								"Links":             []string{"nav:nav"},
								"IPAMConfig":        map[string]any{"IPv4Address": "10.10.0.5"},
								"DriverOpts":        map[string]any{"com.docker.network.endpoint.ifname": "eth1"},
								"EndpointID":        "old-ep-proxy",
								"NetworkID":         "old-net-proxy",
								"Gateway":           "10.10.0.1",
								"IPAddress":         "10.10.0.5",
								"IPPrefixLen":       24,
								"IPv6Gateway":       "fe80::1",
								"GlobalIPv6Address": "fd00::5",
								"MacAddress":        "02:42:0a:0a:00:05",
								"DNSNames":          []string{"melokeep", "112233445566"},
							},
						},
					},
				})
			case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/stop":
				events = append(events, "stop_old")
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/rename":
				events = append(events, "rename_old")
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodPost && r.URL.Path == "/containers/create":
				events = append(events, "create_new")
				_ = json.NewDecoder(r.Body).Decode(&createBody)
				w.WriteHeader(http.StatusCreated)
				_ = json.NewEncoder(w).Encode(map[string]any{"Id": "new-healthy-1"})
			case r.Method == http.MethodPost && strings.HasPrefix(r.URL.Path, "/networks/") && strings.HasSuffix(r.URL.Path, "/connect"):
				netName := strings.TrimSuffix(strings.TrimPrefix(r.URL.Path, "/networks/"), "/connect")
				connectedNets = append(connectedNets, netName)
				events = append(events, "connect:"+netName)
				_ = json.NewDecoder(r.Body).Decode(&extraConnectBody)
				w.WriteHeader(http.StatusOK)
			case r.Method == http.MethodPost && r.URL.Path == "/containers/new-healthy-1/start":
				events = append(events, "start_new")
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodGet && r.URL.Path == "/containers/new-healthy-1/json":
				inspectNewCalls++
				healthStatus := "starting"
				if inspectNewCalls >= 3 {
					healthStatus = "healthy"
				}
				events = append(events, "health:"+healthStatus)
				_ = json.NewEncoder(w).Encode(map[string]any{
					"Id": "new-healthy-1",
					"State": map[string]any{
						"Status":  "running",
						"Running": true,
						"Health":  map[string]any{"Status": healthStatus},
					},
				})
			case r.Method == http.MethodDelete && r.URL.Path == "/containers/"+targetID:
				events = append(events, "remove_old")
				w.WriteHeader(http.StatusNoContent)
			default:
				http.NotFound(w, r)
			}
		}))
		defer srv.Close()

		err := RunHelper(ctx, HelperOptions{
			SocketPath:         srv.URL,
			TargetID:           targetID,
			TargetImage:        "ghcr.io/agonie0v0/melokeep:v2",
			HealthWaitTimeout:  2 * time.Second,
			HealthPollInterval: 5 * time.Millisecond,
			StableRunningTime:  15 * time.Millisecond,
		})
		if err != nil {
			t.Fatalf("RunHelper failed: %v", err)
		}

		// Primary network must NOT be connected via /networks/.../connect.
		if !slices.Equal(connectedNets, []string{"proxy_net"}) {
			t.Fatalf("expected only extra network proxy_net connected, got %v", connectedNets)
		}

		// Primary network static alias must be preserved cleanly in NetworkingConfig without runtime fields.
		netCfg, _ := createBody["NetworkingConfig"].(map[string]any)
		eps, _ := netCfg["EndpointsConfig"].(map[string]any)
		primaryEP, _ := eps["melokeep_default"].(map[string]any)
		if primaryEP == nil {
			t.Fatalf("expected melokeep_default static EndpointConfig in NetworkingConfig, got %v", createBody["NetworkingConfig"])
		}
		for _, forbidden := range []string{"EndpointID", "NetworkID", "Gateway", "IPAddress", "MacAddress"} {
			if _, exists := primaryEP[forbidden]; exists {
				t.Fatalf("primary EndpointConfig leaked runtime field %s: %v", forbidden, primaryEP)
			}
		}

		// Extra network EndpointConfig must retain static fields and strip all runtime fields.
		epCfg, _ := extraConnectBody["EndpointConfig"].(map[string]any)
		if epCfg == nil {
			t.Fatalf("missing EndpointConfig in ConnectNetwork request: %v", extraConnectBody)
		}
		for _, forbidden := range []string{
			"EndpointID", "NetworkID", "Gateway", "IPAddress", "IPPrefixLen",
			"IPv6Gateway", "GlobalIPv6Address", "MacAddress", "DNSNames",
		} {
			if _, exists := epCfg[forbidden]; exists {
				t.Fatalf("ConnectNetwork EndpointConfig leaked runtime field %s: %v", forbidden, epCfg)
			}
		}
		aliases, _ := epCfg["Aliases"].([]any)
		if len(aliases) != 1 || aliases[0] != "melokeep-proxy" {
			t.Fatalf("expected sanitized Aliases [melokeep-proxy] without old short ID, got %v", epCfg["Aliases"])
		}
		if _, ok := epCfg["Links"]; !ok {
			t.Fatalf("expected Links preserved in EndpointConfig, got %v", epCfg)
		}
		if ipam, _ := epCfg["IPAMConfig"].(map[string]any); ipam["IPv4Address"] != "10.10.0.5" {
			t.Fatalf("expected IPAMConfig preserved, got %v", epCfg["IPAMConfig"])
		}
		if optsMap, _ := epCfg["DriverOpts"].(map[string]any); optsMap["com.docker.network.endpoint.ifname"] != "eth1" {
			t.Fatalf("expected DriverOpts preserved, got %v", epCfg["DriverOpts"])
		}

		// Old container must only be removed AFTER health reached healthy.
		wantEvents := []string{
			"inspect_old", "stop_old", "rename_old", "create_new",
			"connect:proxy_net", "start_new",
			"health:starting", "health:starting", "health:healthy",
			"remove_old",
		}
		if !slices.Equal(events, wantEvents) {
			t.Fatalf("unexpected events:\ngot:  %v\nwant: %v", events, wantEvents)
		}
	})

	t.Run("ConnectNetwork failure triggers rollback without starting new container", func(t *testing.T) {
		var mu sync.Mutex
		var events []string

		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			mu.Lock()
			defer mu.Unlock()
			switch {
			case r.Method == http.MethodGet && r.URL.Path == "/containers/"+targetID+"/json":
				events = append(events, "inspect_old")
				_ = json.NewEncoder(w).Encode(map[string]any{
					"Id":     targetID,
					"Name":   "/melokeep",
					"Config": map[string]any{"Image": "ghcr.io/agonie0v0/melokeep:v1"},
					"NetworkSettings": map[string]any{
						"Networks": map[string]any{
							"extra_net": map[string]any{"Aliases": []string{"melokeep"}},
						},
					},
				})
			case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/stop":
				events = append(events, "stop_old")
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/rename":
				if r.URL.Query().Get("name") == "melokeep" {
					events = append(events, "rollback_rename_old")
				} else {
					events = append(events, "rename_to_rollback")
				}
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodPost && r.URL.Path == "/containers/create":
				events = append(events, "create_new")
				w.WriteHeader(http.StatusCreated)
				_ = json.NewEncoder(w).Encode(map[string]any{"Id": "new-netfail-1"})
			case r.Method == http.MethodPost && r.URL.Path == "/networks/extra_net/connect":
				events = append(events, "connect_fail")
				w.WriteHeader(http.StatusForbidden)
				_, _ = w.Write([]byte(`{"message":"network attach denied"}`))
			case r.Method == http.MethodPost && r.URL.Path == "/containers/new-netfail-1/start":
				events = append(events, "unexpected_start_new")
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodDelete && r.URL.Path == "/containers/new-netfail-1":
				events = append(events, "remove_new")
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/start":
				events = append(events, "rollback_start_old")
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodDelete && r.URL.Path == "/containers/"+targetID:
				events = append(events, "unexpected_remove_old")
				w.WriteHeader(http.StatusNoContent)
			default:
				http.NotFound(w, r)
			}
		}))
		defer srv.Close()

		err := RunHelper(ctx, HelperOptions{
			SocketPath:         srv.URL,
			TargetID:           targetID,
			TargetImage:        "ghcr.io/agonie0v0/melokeep:v2",
			HealthWaitTimeout:  500 * time.Millisecond,
			HealthPollInterval: 5 * time.Millisecond,
		})
		if err == nil || !strings.Contains(err.Error(), "extra_net") {
			t.Fatalf("expected ConnectNetwork rollback error, got %v", err)
		}
		want := []string{
			"inspect_old", "stop_old", "rename_to_rollback", "create_new",
			"connect_fail", "remove_new", "rollback_rename_old", "rollback_start_old",
		}
		if !slices.Equal(events, want) {
			t.Fatalf("unexpected rollback events:\ngot:  %v\nwant: %v", events, want)
		}
	})

	failureScenarios := []struct {
		name       string
		newState   func(poll int) map[string]any
		wantErrSub string
	}{
		{
			name: "unhealthy healthcheck triggers stop remove and rollback",
			newState: func(poll int) map[string]any {
				if poll == 1 {
					return map[string]any{
						"Status":  "running",
						"Running": true,
						"Health":  map[string]any{"Status": "starting"},
					}
				}
				return map[string]any{
					"Status":  "running",
					"Running": true,
					"Health":  map[string]any{"Status": "unhealthy", "FailingStreak": 3},
				}
			},
			wantErrSub: "unhealthy",
		},
		{
			name: "new container exits after start triggers rollback",
			newState: func(poll int) map[string]any {
				if poll == 1 {
					return map[string]any{"Status": "running", "Running": true}
				}
				return map[string]any{"Status": "exited", "Running": false, "ExitCode": 1}
			},
			wantErrSub: "异常退出",
		},
		{
			name: "new container restarting loop triggers rollback",
			newState: func(poll int) map[string]any {
				return map[string]any{"Status": "restarting", "Running": false, "Restarting": true, "ExitCode": 2}
			},
			wantErrSub: "重启循环",
		},
		{
			name: "healthcheck starting timeout triggers rollback",
			newState: func(poll int) map[string]any {
				return map[string]any{
					"Status":  "running",
					"Running": true,
					"Health":  map[string]any{"Status": "starting"},
				}
			},
			wantErrSub: "超时",
		},
	}

	for _, sc := range failureScenarios {
		t.Run(sc.name, func(t *testing.T) {
			var mu sync.Mutex
			var events []string
			polls := 0

			srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				mu.Lock()
				defer mu.Unlock()
				switch {
				case r.Method == http.MethodGet && r.URL.Path == "/containers/"+targetID+"/json":
					events = append(events, "inspect_old")
					_ = json.NewEncoder(w).Encode(map[string]any{
						"Id":     targetID,
						"Name":   "/melokeep",
						"Config": map[string]any{"Image": "ghcr.io/agonie0v0/melokeep:v1"},
					})
				case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/stop":
					events = append(events, "stop_old")
					w.WriteHeader(http.StatusNoContent)
				case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/rename":
					if r.URL.Query().Get("name") == "melokeep" {
						events = append(events, "rollback_rename_old")
					} else {
						events = append(events, "rename_to_rollback")
					}
					w.WriteHeader(http.StatusNoContent)
				case r.Method == http.MethodPost && r.URL.Path == "/containers/create":
					events = append(events, "create_new")
					w.WriteHeader(http.StatusCreated)
					_ = json.NewEncoder(w).Encode(map[string]any{"Id": "new-bad-1"})
				case r.Method == http.MethodPost && r.URL.Path == "/containers/new-bad-1/start":
					events = append(events, "start_new")
					w.WriteHeader(http.StatusNoContent)
				case r.Method == http.MethodGet && r.URL.Path == "/containers/new-bad-1/json":
					polls++
					_ = json.NewEncoder(w).Encode(map[string]any{
						"Id":    "new-bad-1",
						"State": sc.newState(polls),
					})
				case r.Method == http.MethodPost && r.URL.Path == "/containers/new-bad-1/stop":
					events = append(events, "stop_new")
					w.WriteHeader(http.StatusNoContent)
				case r.Method == http.MethodDelete && r.URL.Path == "/containers/new-bad-1":
					events = append(events, "remove_new")
					w.WriteHeader(http.StatusNoContent)
				case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/start":
					events = append(events, "rollback_start_old")
					w.WriteHeader(http.StatusNoContent)
				case r.Method == http.MethodDelete && r.URL.Path == "/containers/"+targetID:
					events = append(events, "unexpected_remove_old")
					w.WriteHeader(http.StatusNoContent)
				default:
					http.NotFound(w, r)
				}
			}))
			defer srv.Close()

			err := RunHelper(ctx, HelperOptions{
				SocketPath:         srv.URL,
				TargetID:           targetID,
				TargetImage:        "ghcr.io/agonie0v0/melokeep:v2",
				HealthWaitTimeout:  60 * time.Millisecond,
				HealthPollInterval: 10 * time.Millisecond,
				StableRunningTime:  40 * time.Millisecond,
			})
			if err == nil || !strings.Contains(err.Error(), sc.wantErrSub) {
				t.Fatalf("expected error containing %q, got %v", sc.wantErrSub, err)
			}
			want := []string{
				"inspect_old", "stop_old", "rename_to_rollback", "create_new",
				"start_new", "stop_new", "remove_new", "rollback_rename_old", "rollback_start_old",
			}
			if !slices.Equal(events, want) {
				t.Fatalf("unexpected rollback sequence:\ngot:  %v\nwant: %v", events, want)
			}
		})
	}

	t.Run("RunHelper refuses unauthorized third-party image before stopping old container", func(t *testing.T) {
		stopped := false
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			switch {
			case r.Method == http.MethodGet && r.URL.Path == "/containers/"+targetID+"/json":
				_ = json.NewEncoder(w).Encode(map[string]any{
					"Id":     targetID,
					"Name":   "/melokeep",
					"Config": map[string]any{"Image": "ghcr.io/agonie0v0/melokeep:v1"},
				})
			case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/stop":
				stopped = true
				w.WriteHeader(http.StatusNoContent)
			default:
				http.NotFound(w, r)
			}
		}))
		defer srv.Close()

		err := RunHelper(ctx, HelperOptions{
			SocketPath:  srv.URL,
			TargetID:    targetID,
			TargetImage: "evil.io/attacker/root:latest",
		})
		if err == nil {
			t.Fatalf("expected RunHelper to reject unauthorized third-party image")
		}
		if stopped {
			t.Fatalf("old container must not be stopped when TargetImage is unauthorized")
		}
	})
}

func TestRunHelperRollbackErrorReporting(t *testing.T) {
	ctx := context.Background()
	targetID := "11223344556677889900aabbccddeeff11223344556677889900aabbccddeeff"

	type rollbackFailureConfig struct {
		failStopNew       bool
		failRemoveNew     bool
		failRollbackName  bool
		failRollbackStart bool
	}

	runWithRollbackConfig := func(t *testing.T, cfg rollbackFailureConfig) (error, []string) {
		t.Helper()
		var mu sync.Mutex
		var events []string

		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			mu.Lock()
			defer mu.Unlock()
			switch {
			case r.Method == http.MethodGet && r.URL.Path == "/containers/"+targetID+"/json":
				events = append(events, "inspect_old")
				_ = json.NewEncoder(w).Encode(map[string]any{
					"Id":     targetID,
					"Name":   "/melokeep",
					"Config": map[string]any{"Image": "ghcr.io/agonie0v0/melokeep:v1"},
				})
			case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/stop":
				events = append(events, "stop_old")
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/rename":
				if r.URL.Query().Get("name") == "melokeep" {
					if cfg.failRollbackName {
						events = append(events, "rollback_rename_fail")
						w.WriteHeader(http.StatusConflict)
						_, _ = w.Write([]byte(`{"message":"name melokeep already in use"}`))
						return
					}
					events = append(events, "rollback_rename_old")
				} else {
					events = append(events, "rename_to_rollback")
				}
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodPost && r.URL.Path == "/containers/create":
				events = append(events, "create_new")
				w.WriteHeader(http.StatusCreated)
				_ = json.NewEncoder(w).Encode(map[string]any{"Id": "new-unhealthy-1"})
			case r.Method == http.MethodPost && r.URL.Path == "/containers/new-unhealthy-1/start":
				events = append(events, "start_new")
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodGet && r.URL.Path == "/containers/new-unhealthy-1/json":
				_ = json.NewEncoder(w).Encode(map[string]any{
					"Id": "new-unhealthy-1",
					"State": map[string]any{
						"Status":  "running",
						"Running": true,
						"Health":  map[string]any{"Status": "unhealthy", "FailingStreak": 2},
					},
				})
			case r.Method == http.MethodPost && r.URL.Path == "/containers/new-unhealthy-1/stop":
				if cfg.failStopNew {
					events = append(events, "stop_new_fail")
					w.WriteHeader(http.StatusInternalServerError)
					_, _ = w.Write([]byte(`{"message":"stop new timeout"}`))
					return
				}
				events = append(events, "stop_new")
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodDelete && r.URL.Path == "/containers/new-unhealthy-1":
				if cfg.failRemoveNew {
					events = append(events, "remove_new_fail")
					w.WriteHeader(http.StatusInternalServerError)
					_, _ = w.Write([]byte(`{"message":"remove device busy"}`))
					return
				}
				events = append(events, "remove_new")
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/start":
				if cfg.failRollbackStart {
					events = append(events, "rollback_start_fail")
					w.WriteHeader(http.StatusInternalServerError)
					_, _ = w.Write([]byte(`{"message":"old container start failed"}`))
					return
				}
				events = append(events, "rollback_start_old")
				w.WriteHeader(http.StatusNoContent)
			default:
				http.NotFound(w, r)
			}
		}))
		defer srv.Close()

		err := RunHelper(ctx, HelperOptions{
			SocketPath:         srv.URL,
			TargetID:           targetID,
			TargetImage:        "ghcr.io/agonie0v0/melokeep:v2",
			HealthWaitTimeout:  200 * time.Millisecond,
			HealthPollInterval: 5 * time.Millisecond,
		})
		return err, events
	}

	t.Run("clean rollback reports old container restored", func(t *testing.T) {
		err, events := runWithRollbackConfig(t, rollbackFailureConfig{})
		if err == nil {
			t.Fatalf("expected error after unhealthy new container")
		}
		if errors.Unwrap(err) == nil {
			t.Fatalf("expected wrapped runErr, got %v", err)
		}
		msg := err.Error()
		if !strings.Contains(msg, "新容器启动或健康校验失败，已回滚恢复旧容器") {
			t.Fatalf("expected clean rollback message, got %q", msg)
		}
		if !strings.Contains(msg, "unhealthy") {
			t.Fatalf("expected original unhealthy cause preserved, got %q", msg)
		}
		want := []string{
			"inspect_old", "stop_old", "rename_to_rollback", "create_new",
			"start_new", "stop_new", "remove_new", "rollback_rename_old", "rollback_start_old",
		}
		if !slices.Equal(events, want) {
			t.Fatalf("unexpected events:\ngot:  %v\nwant: %v", events, want)
		}
	})

	t.Run("old container StartContainer failure reports both update and rollback errors without claiming recovery", func(t *testing.T) {
		err, events := runWithRollbackConfig(t, rollbackFailureConfig{
			failRollbackStart: true,
		})
		if err == nil {
			t.Fatalf("expected error when rollback StartContainer fails")
		}
		if errors.Unwrap(err) == nil {
			t.Fatalf("expected wrapped runErr, got %v", err)
		}
		msg := err.Error()
		for _, wantSub := range []string{
			"新容器启动或健康校验失败，且回滚恢复旧容器失败",
			"服务可能已停机",
			"old container start failed",
			"unhealthy",
		} {
			if !strings.Contains(msg, wantSub) {
				t.Fatalf("expected error %q to contain %q", msg, wantSub)
			}
		}
		for _, forbidden := range []string{"已回滚恢复旧容器", "旧容器已重新启动"} {
			if strings.Contains(msg, forbidden) {
				t.Fatalf("error %q must NOT falsely claim %q", msg, forbidden)
			}
		}
		want := []string{
			"inspect_old", "stop_old", "rename_to_rollback", "create_new",
			"start_new", "stop_new", "remove_new", "rollback_rename_old", "rollback_start_fail",
		}
		if !slices.Equal(events, want) {
			t.Fatalf("unexpected events:\ngot:  %v\nwant: %v", events, want)
		}
	})

	t.Run("RemoveContainer and RenameContainer failures still start old container and report anomalies", func(t *testing.T) {
		err, events := runWithRollbackConfig(t, rollbackFailureConfig{
			failStopNew:      true,
			failRemoveNew:    true,
			failRollbackName: true,
		})
		if err == nil {
			t.Fatalf("expected error when cleanup/rename fail during rollback")
		}
		if errors.Unwrap(err) == nil {
			t.Fatalf("expected wrapped runErr, got %v", err)
		}
		msg := err.Error()
		for _, wantSub := range []string{
			"旧容器已重新启动但回滚清理/重命名存在异常",
			"stop new timeout",
			"remove device busy",
			"name melokeep already in use",
			"unhealthy",
		} {
			if !strings.Contains(msg, wantSub) {
				t.Fatalf("expected error %q to contain %q", msg, wantSub)
			}
		}
		for _, forbidden := range []string{"已回滚恢复旧容器", "回滚恢复旧容器失败"} {
			if strings.Contains(msg, forbidden) {
				t.Fatalf("error %q must NOT contain %q", msg, forbidden)
			}
		}
		want := []string{
			"inspect_old", "stop_old", "rename_to_rollback", "create_new",
			"start_new", "stop_new_fail", "remove_new_fail", "rollback_rename_fail", "rollback_start_old",
		}
		if !slices.Equal(events, want) {
			t.Fatalf("unexpected events:\ngot:  %v\nwant: %v", events, want)
		}
	})

	t.Run("rename to rollback failure reports when restarting old container also fails", func(t *testing.T) {
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			switch {
			case r.Method == http.MethodGet && r.URL.Path == "/containers/"+targetID+"/json":
				_ = json.NewEncoder(w).Encode(map[string]any{
					"Id":     targetID,
					"Name":   "/melokeep",
					"Config": map[string]any{"Image": "ghcr.io/agonie0v0/melokeep:v1"},
				})
			case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/stop":
				w.WriteHeader(http.StatusNoContent)
			case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/rename":
				w.WriteHeader(http.StatusInternalServerError)
				_, _ = w.Write([]byte(`{"message":"rename locked"}`))
			case r.Method == http.MethodPost && r.URL.Path == "/containers/"+targetID+"/start":
				w.WriteHeader(http.StatusInternalServerError)
				_, _ = w.Write([]byte(`{"message":"restart old denied"}`))
			default:
				http.NotFound(w, r)
			}
		}))
		defer srv.Close()

		err := RunHelper(ctx, HelperOptions{
			SocketPath:  srv.URL,
			TargetID:    targetID,
			TargetImage: "ghcr.io/agonie0v0/melokeep:v2",
		})
		if err == nil {
			t.Fatalf("expected error when rename to rollback and restart both fail")
		}
		msg := err.Error()
		for _, wantSub := range []string{"重命名旧容器为回滚备份失败", "回滚恢复旧容器失败", "restart old denied", "rename locked"} {
			if !strings.Contains(msg, wantSub) {
				t.Fatalf("expected error %q to contain %q", msg, wantSub)
			}
		}
		if strings.Contains(msg, "已重新启动旧容器") {
			t.Fatalf("error %q must NOT claim old container was restarted", msg)
		}
	})
}

func TestSelfUpdateWarningAndDigestPinningPreserved(t *testing.T) {
	// Default stays enabled (existing compose deployments rely on it);
	// explicit opt-out still works.
	m := NewManager(Options{})
	if !m.isSelfUpdateAllowed() {
		t.Fatal("self-update must remain allowed by default when not explicitly disabled")
	}
	t.Setenv("MELOKEEP_ALLOW_DOCKER_SELF_UPDATE", "0")
	if m.isSelfUpdateAllowed() {
		t.Fatal("explicit MELOKEEP_ALLOW_DOCKER_SELF_UPDATE=0 must disable self-update")
	}

	// The host-root warning is attached only for docker_socket mode.
	dto := withSelfUpdateWarning(model.SelfUpdateStatusDTO{Mode: "docker_socket", Supported: true})
	if dto.Warning == "" {
		t.Fatal("expected host-root warning for docker_socket self-update status")
	}
	if dto := withSelfUpdateWarning(model.SelfUpdateStatusDTO{Mode: "webhook", Supported: true}); dto.Warning != "" {
		t.Fatalf("webhook mode must not carry the docker.sock warning, got %q", dto.Warning)
	}

	// A user-configured @sha256: digest is preserved end-to-end (never required,
	// never stripped): parsing, validation, normalization and pull splitting.
	digest := "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
	ref := "ghcr.io/agonie0v0/melokeep@" + digest
	parsed, err := ValidateTargetImage(ref, "")
	if err != nil {
		t.Fatalf("digest-pinned official image must be allowed: %v", err)
	}
	if parsed.Digest != digest || !strings.Contains(parsed.Normalized, "@"+digest) {
		t.Fatalf("digest must be preserved, got %+v", parsed)
	}
	if got := NormalizeImageRef(ref); got != ref {
		t.Fatalf("NormalizeImageRef must not alter a digest-pinned ref, got %q", got)
	}
}

func TestDefaultHealthWaitTimeout(t *testing.T) {
	if DefaultHealthWaitTimeout != 120*time.Second {
		t.Fatalf("DefaultHealthWaitTimeout = %v, want %v", DefaultHealthWaitTimeout, 120*time.Second)
	}
}
