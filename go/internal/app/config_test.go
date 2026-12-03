package app_test

import (
	"context"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"

	"github.com/agonie0v0/melokeep/internal/app"
)

func TestDefaultListenHostIsLoopbackAndNonLoopbackRequiresAuth(t *testing.T) {
	ctx := context.Background()
	tmp := t.TempDir()
	dataDir := filepath.Join(tmp, "data")
	musicRoot := filepath.Join(tmp, "music")

	// Default host must be 127.0.0.1 and allow no-auth loopback startup.
	defCfg := app.LoadConfig(nil, app.ConfigOverrides{
		DataDir:   dataDir,
		MusicRoot: musicRoot,
	})
	if defCfg.Host != "127.0.0.1" {
		t.Fatalf("expected default Host=127.0.0.1, got %q", defCfg.Host)
	}
	if defCfg.ConfigError != "" {
		t.Fatalf("unexpected ConfigError on default loopback: %s", defCfg.ConfigError)
	}

	// Other loopback hosts without auth are also allowed.
	for _, h := range []string{"localhost", "127.0.0.1", "127.0.1.5", "::1", "[::1]"} {
		c := app.LoadConfig([]string{"MELOKEEP_HOST=" + h}, app.ConfigOverrides{
			DataDir:   dataDir,
			MusicRoot: musicRoot,
		})
		if c.ConfigError != "" {
			t.Fatalf("expected loopback host %q to allow no-auth, got ConfigError=%q", h, c.ConfigError)
		}
	}

	// Non-loopback hosts without auth must be blocked by ConfigError.
	for _, h := range []string{"0.0.0.0", "::", "192.168.1.20", "example.com"} {
		c := app.LoadConfig([]string{"MELOKEEP_HOST=" + h}, app.ConfigOverrides{
			DataDir:   dataDir,
			MusicRoot: musicRoot,
		})
		if c.ConfigError == "" {
			t.Fatalf("expected ConfigError blocking non-loopback host %q without auth", h)
		}
		if _, err := app.New(ctx, c); err == nil {
			t.Fatalf("expected app.New to block non-loopback host %q without auth", h)
		}
	}

	// Direct app.Config construction with non-loopback host and no auth must also fail.
	if _, err := app.New(ctx, app.Config{
		Host:       "0.0.0.0",
		DataDir:    dataDir,
		MusicRoots: []string{musicRoot},
	}); err == nil {
		t.Fatal("expected direct app.New with Host=0.0.0.0 and no auth to fail")
	}

	// Explicit MELOKEEP_ALLOW_INSECURE_NO_AUTH=1 unlocks non-loopback no-auth.
	insecureCfg := app.LoadConfig([]string{
		"MELOKEEP_HOST=0.0.0.0",
		"MELOKEEP_ALLOW_INSECURE_NO_AUTH=1",
	}, app.ConfigOverrides{
		DataDir:   filepath.Join(tmp, "data-insecure"),
		MusicRoot: filepath.Join(tmp, "music-insecure"),
	})
	if insecureCfg.ConfigError != "" {
		t.Fatalf("expected MELOKEEP_ALLOW_INSECURE_NO_AUTH=1 to clear ConfigError, got %q", insecureCfg.ConfigError)
	}
	a1, err := app.New(ctx, insecureCfg)
	if err != nil {
		t.Fatalf("app.New with MELOKEEP_ALLOW_INSECURE_NO_AUTH=1 failed: %v", err)
	}
	_ = a1.Close()

	// Test AllowTestLoopback also allows non-loopback no-auth in test harnesses.
	testBypassCfg := app.LoadConfig([]string{"MELOKEEP_HOST=0.0.0.0"}, app.ConfigOverrides{
		DataDir:   filepath.Join(tmp, "data-bypass"),
		MusicRoot: filepath.Join(tmp, "music-bypass"),
	})
	testBypassCfg.AllowTestLoopback = true
	a2, err := app.New(ctx, testBypassCfg)
	if err != nil {
		t.Fatalf("app.New with AllowTestLoopback=true failed: %v", err)
	}
	_ = a2.Close()

	// Non-loopback host WITH valid credentials must succeed.
	authCfg := app.LoadConfig([]string{
		"MELOKEEP_HOST=0.0.0.0",
		"MELOKEEP_USER=admin",
		"MELOKEEP_PASS=VeryStrongPassphrase!2026",
	}, app.ConfigOverrides{
		DataDir:   filepath.Join(tmp, "data-auth"),
		MusicRoot: filepath.Join(tmp, "music-auth"),
	})
	if authCfg.ConfigError != "" {
		t.Fatalf("unexpected ConfigError with valid auth on 0.0.0.0: %q", authCfg.ConfigError)
	}
	a3, err := app.New(ctx, authCfg)
	if err != nil {
		t.Fatalf("app.New with valid auth on 0.0.0.0 failed: %v", err)
	}
	_ = a3.Close()
}

func TestPlaceholderPasswordsBlockedByConfigError(t *testing.T) {
	ctx := context.Background()
	tmp := t.TempDir()
	placeholders := []string{
		"请改成你自己的密码",
		"请改成你自己的强密码",
		"请替换为至少16位的随机密码",
		"change_me_please",
		"CHANGE_ME_PLEASE",
	}
	for _, pass := range placeholders {
		cfg := app.LoadConfig([]string{
			"MELOKEEP_USER=admin",
			"MELOKEEP_PASS=" + pass,
		}, app.ConfigOverrides{
			DataDir:   filepath.Join(tmp, "data"),
			MusicRoot: filepath.Join(tmp, "music"),
		})
		if cfg.ConfigError == "" {
			t.Fatalf("expected placeholder password %q to trigger ConfigError", pass)
		}
		cfg.AllowTestLoopback = true
		if _, err := app.New(ctx, cfg); err == nil {
			t.Fatalf("expected app.New to reject placeholder password %q even with AllowTestLoopback", pass)
		}
		if _, err := app.New(ctx, app.Config{
			DataDir:    filepath.Join(tmp, "data"),
			MusicRoots: []string{filepath.Join(tmp, "music")},
			AuthUser:   "admin",
			AuthPass:   pass,
		}); err == nil {
			t.Fatalf("expected direct app.New to reject placeholder password %q", pass)
		}
	}
}

func TestMergeDotEnvAndCORSOriginsConfig(t *testing.T) {
	tmp := t.TempDir()
	dotenvPath := filepath.Join(tmp, ".env")
	dotenvContent := strings.Join([]string{
		"\ufeff# MeloKeep local .env",
		"MELOKEEP_USER=dotenv-user",
		"MELOKEEP_PASS=\"s3cr#t-strong-password-1234\"",
		"MELOKEEP_HOST=0.0.0.0",
		"MELOKEEP_PORT=9876 # inline comment",
		"export MELOKEEP_CORS_ORIGINS='http://localhost:5173, http://127.0.0.1:5173'",
		"PUID=0",
		"LD_PRELOAD=/tmp/evil.so",
		"PATH=/tmp/evil",
	}, "\n")
	if err := os.WriteFile(dotenvPath, []byte(dotenvContent), 0o600); err != nil {
		t.Fatal(err)
	}

	procEnv := []string{
		"MELOKEEP_USER=proc-admin",
		"MELOKEEP_HOST=127.0.0.1",
	}
	merged := app.MergeDotEnv(procEnv, dotenvPath)
	mergedMap := make(map[string]string, len(merged))
	for _, kv := range merged {
		if k, v, ok := strings.Cut(kv, "="); ok {
			mergedMap[k] = v
		}
	}
	if mergedMap["MELOKEEP_USER"] != "proc-admin" {
		t.Fatalf("process env MELOKEEP_USER must not be overridden, got %q", mergedMap["MELOKEEP_USER"])
	}
	if mergedMap["MELOKEEP_HOST"] != "127.0.0.1" {
		t.Fatalf("process env MELOKEEP_HOST must not be overridden, got %q", mergedMap["MELOKEEP_HOST"])
	}
	if mergedMap["MELOKEEP_PASS"] != "s3cr#t-strong-password-1234" {
		t.Fatalf("expected quoted MELOKEEP_PASS with # preserved, got %q", mergedMap["MELOKEEP_PASS"])
	}
	if mergedMap["MELOKEEP_PORT"] != "9876" {
		t.Fatalf("expected inline comment stripped from MELOKEEP_PORT, got %q", mergedMap["MELOKEEP_PORT"])
	}
	for _, forbidden := range []string{"PUID", "LD_PRELOAD", "PATH"} {
		if _, exists := mergedMap[forbidden]; exists {
			t.Fatalf("non-MELOKEEP variable %q must not be imported from .env", forbidden)
		}
	}

	cfg := app.LoadConfig(merged, app.ConfigOverrides{})
	if cfg.ConfigError != "" {
		t.Fatalf("unexpected ConfigError: %s", cfg.ConfigError)
	}
	if cfg.Host != "127.0.0.1" || cfg.Port != 9876 || cfg.AuthUser != "proc-admin" || cfg.AuthPass != "s3cr#t-strong-password-1234" {
		t.Fatalf("unexpected merged config: %+v", cfg)
	}
	wantCORS := []string{"http://localhost:5173", "http://127.0.0.1:5173"}
	if !reflect.DeepEqual(cfg.CORSOrigins, wantCORS) {
		t.Fatalf("CORSOrigins = %v, want %v", cfg.CORSOrigins, wantCORS)
	}

	// Process MELOKEEP_PASS_FILE must not collide with MELOKEEP_PASS in .env.
	passFile := filepath.Join(tmp, "pass.txt")
	if err := os.WriteFile(passFile, []byte("from-secret-file-123456\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	mergedFile := app.MergeDotEnv([]string{"MELOKEEP_USER=admin", "MELOKEEP_PASS_FILE=" + passFile}, dotenvPath)
	cfgFile := app.LoadConfig(mergedFile, app.ConfigOverrides{})
	if cfgFile.ConfigError != "" || cfgFile.AuthPass != "from-secret-file-123456" {
		t.Fatalf("expected MELOKEEP_PASS_FILE to win cleanly over .env MELOKEEP_PASS, got err=%q pass=%q", cfgFile.ConfigError, cfgFile.AuthPass)
	}

	// Process MELOKEEP_BIND must not be shadowed by .env MELOKEEP_HOST.
	mergedBind := app.MergeDotEnv([]string{"MELOKEEP_BIND=127.0.0.1"}, dotenvPath)
	cfgBind := app.LoadConfig(mergedBind, app.ConfigOverrides{})
	if cfgBind.Host != "127.0.0.1" {
		t.Fatalf("expected process MELOKEEP_BIND=127.0.0.1 not shadowed by .env MELOKEEP_HOST=0.0.0.0, got %q", cfgBind.Host)
	}
}
