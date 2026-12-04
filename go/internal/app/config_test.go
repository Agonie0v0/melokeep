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

func TestShortPasswordWarnsButStillStarts(t *testing.T) {
	tmp := t.TempDir()
	// Helper-level behaviour.
	if w := app.WeakPasswordWarning("short123"); w == "" {
		t.Fatal("expected weak-password warning for a short password")
	}
	if w := app.WeakPasswordWarning("VeryStrongPassphrase!2026"); w != "" {
		t.Fatalf("expected no warning for a long password, got %q", w)
	}
	if w := app.WeakPasswordWarning(""); w != "" {
		t.Fatalf("expected no warning for an empty password, got %q", w)
	}
	if w := app.WeakPasswordWarning("change_me_please"); w != "" {
		t.Fatalf("placeholder passwords are a hard error, not a warning, got %q", w)
	}

	// A short real password must NOT fail config loading (backward compatibility
	// for existing deployments); it only produces a startup warning.
	cfg := app.LoadConfig([]string{
		"MELOKEEP_USER=admin",
		"MELOKEEP_PASS=short123",
	}, app.ConfigOverrides{
		DataDir:   filepath.Join(tmp, "data"),
		MusicRoot: filepath.Join(tmp, "music"),
	})
	if cfg.ConfigError != "" {
		t.Fatalf("short password must not fail startup, got ConfigError %q", cfg.ConfigError)
	}
	if cfg.ConfigWarning == "" {
		t.Fatal("expected ConfigWarning for a short password")
	}
	a, err := app.New(context.Background(), cfg)
	if err != nil {
		t.Fatalf("app.New with short password must succeed: %v", err)
	}
	_ = a.Close()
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

func TestLoadConfigLegacyPrefixPrecedence(t *testing.T) {
	tmp := t.TempDir()
	dataDir := filepath.Join(tmp, "data")
	musicRoot := filepath.Join(tmp, "music")

	// Startup using MUSICDL_* credentials alone must succeed cleanly.
	musicdlCfg := app.LoadConfig([]string{
		"MUSICDL_HOST=0.0.0.0",
		"MUSICDL_PORT=9123",
		"MUSICDL_DATA_DIR=" + dataDir,
		"MUSICDL_FILE_ROOT=" + musicRoot,
		"MUSICDL_USER=musicdl-admin",
		"MUSICDL_PASS=VeryStrongMusicdlPass!2026",
	}, app.ConfigOverrides{})
	if musicdlCfg.ConfigError != "" {
		t.Fatalf("unexpected ConfigError with MUSICDL_* credentials: %s", musicdlCfg.ConfigError)
	}
	if musicdlCfg.Host != "0.0.0.0" || musicdlCfg.Port != 9123 ||
		musicdlCfg.DataDir != dataDir || !reflect.DeepEqual(musicdlCfg.MusicRoots, []string{musicRoot}) ||
		musicdlCfg.AuthUser != "musicdl-admin" || musicdlCfg.AuthPass != "VeryStrongMusicdlPass!2026" {
		t.Fatalf("unexpected LoadConfig from MUSICDL_*: %+v", musicdlCfg)
	}

	// Verify 3-tier precedence: MELOKEEP_* > MELODOCK_* > MUSICDL_*.
	mixedCfg := app.LoadConfig([]string{
		"MUSICDL_HOST=192.168.1.10",
		"MELODOCK_HOST=192.168.1.20",
		"MELOKEEP_HOST=127.0.0.1",
		"MUSICDL_USER=dl-user",
		"MELODOCK_USER=dock-user",
		"MELOKEEP_USER=keep-user",
		"MUSICDL_PASS=dl-pass-1234567890",
		"MELODOCK_PASS=dock-pass-12345678",
		"MUSICDL_PORT=9333",
	}, app.ConfigOverrides{})
	if mixedCfg.ConfigError != "" {
		t.Fatalf("unexpected ConfigError with mixed legacy prefixes: %s", mixedCfg.ConfigError)
	}
	if mixedCfg.Host != "127.0.0.1" || mixedCfg.Port != 9333 ||
		mixedCfg.AuthUser != "keep-user" || mixedCfg.AuthPass != "dock-pass-12345678" {
		t.Fatalf("unexpected precedence result: %+v", mixedCfg)
	}
}

func TestMergeDotEnvLegacyPrefixesAndProcessPrecedence(t *testing.T) {
	tmp := t.TempDir()
	dotenvPath := filepath.Join(tmp, ".env")
	dotenvContent := strings.Join([]string{
		"MUSICDL_USER=dotenv-dl-user",
		"MELODOCK_USER=dotenv-dock-user",
		"MUSICDL_PASS=dotenv-dl-pass-1234",
		"MELODOCK_PASS=dotenv-dock-pass-1234",
		"MELOKEEP_PASS=dotenv-keep-pass-1234",
		"MUSICDL_PORT=9456",
		"MELOKEEP_BIND=127.0.0.1",
		"MUSICDL_HOST=0.0.0.0",
		"MUSICDL_PASS_FILE=/tmp/should-be-skipped-pass.txt",
		"PUID=0",
		"LD_PRELOAD=/tmp/evil.so",
		"PATH=/tmp/evil",
	}, "\n")
	if err := os.WriteFile(dotenvPath, []byte(dotenvContent), 0o600); err != nil {
		t.Fatal(err)
	}

	// 1. Empty process env: .env legacy entries are normalized to MELOKEEP_* with MELOKEEP_* > MELODOCK_* > MUSICDL_*.
	merged := app.MergeDotEnv(nil, dotenvPath)
	mergedMap := make(map[string]string, len(merged))
	for _, kv := range merged {
		if k, v, ok := strings.Cut(kv, "="); ok {
			mergedMap[k] = v
		}
	}
	if mergedMap["MELOKEEP_USER"] != "dotenv-dock-user" {
		t.Fatalf("expected MELODOCK_USER to beat MUSICDL_USER in .env, got %q", mergedMap["MELOKEEP_USER"])
	}
	if mergedMap["MELOKEEP_PASS"] != "dotenv-keep-pass-1234" {
		t.Fatalf("expected MELOKEEP_PASS to beat MELODOCK_PASS and MUSICDL_PASS in .env, got %q", mergedMap["MELOKEEP_PASS"])
	}
	if mergedMap["MELOKEEP_PORT"] != "9456" {
		t.Fatalf("expected MUSICDL_PORT mapped to MELOKEEP_PORT=9456, got %q", mergedMap["MELOKEEP_PORT"])
	}
	if mergedMap["MELOKEEP_BIND"] != "127.0.0.1" {
		t.Fatalf("expected MELOKEEP_BIND=127.0.0.1, got %q", mergedMap["MELOKEEP_BIND"])
	}
	if _, exists := mergedMap["MELOKEEP_HOST"]; exists {
		t.Fatalf("expected MUSICDL_HOST not to shadow MELOKEEP_BIND inside .env")
	}
	if _, exists := mergedMap["MELOKEEP_PASS_FILE"]; exists {
		t.Fatalf("expected MUSICDL_PASS_FILE not to conflict with MELOKEEP_PASS inside .env")
	}
	for _, forbidden := range []string{"MUSICDL_USER", "MELODOCK_USER", "MUSICDL_PASS", "MELODOCK_PASS", "MUSICDL_PORT", "PUID", "LD_PRELOAD", "PATH"} {
		if _, exists := mergedMap[forbidden]; exists {
			t.Fatalf("unexpected non-canonical or forbidden key %q in merged env", forbidden)
		}
	}

	// 2. Process env with MUSICDL_USER / MELODOCK_USER must not be overridden by .env MELOKEEP_USER or MELODOCK_USER.
	dotenvKeepUser := filepath.Join(tmp, ".env.keep")
	if err := os.WriteFile(dotenvKeepUser, []byte("MELOKEEP_USER=dotenv-user\nMELOKEEP_PASS=dotenv-pass-123456\nMELOKEEP_HOST=0.0.0.0\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	mergedMusicdl := app.MergeDotEnv([]string{"MUSICDL_USER=proc-musicdl-user", "MUSICDL_BIND=127.0.0.1"}, dotenvKeepUser)
	cfgMusicdl := app.LoadConfig(mergedMusicdl, app.ConfigOverrides{})
	if cfgMusicdl.ConfigError != "" || cfgMusicdl.AuthUser != "proc-musicdl-user" || cfgMusicdl.AuthPass != "dotenv-pass-123456" || cfgMusicdl.Host != "127.0.0.1" {
		t.Fatalf("expected process MUSICDL_* to win over .env MELOKEEP_*, got err=%q cfg=%+v", cfgMusicdl.ConfigError, cfgMusicdl)
	}

	// 3. Process env with both MELOKEEP_USER and MUSICDL_USER preserves MELOKEEP_USER.
	mergedBoth := app.MergeDotEnv([]string{"MUSICDL_USER=proc-musicdl-user", "MELOKEEP_USER=proc-melokeep-user"}, dotenvKeepUser)
	cfgBoth := app.LoadConfig(mergedBoth, app.ConfigOverrides{})
	if cfgBoth.AuthUser != "proc-melokeep-user" || cfgBoth.AuthPass != "dotenv-pass-123456" {
		t.Fatalf("expected process MELOKEEP_USER to beat MUSICDL_USER and .env, got %+v", cfgBoth)
	}

	// 4. Process MUSICDL_PASS_FILE must not collide with .env MELOKEEP_PASS.
	passFile := filepath.Join(tmp, "musicdl-pass.txt")
	if err := os.WriteFile(passFile, []byte("from-musicdl-secret-file-123456\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	mergedPassFile := app.MergeDotEnv([]string{"MUSICDL_USER=admin", "MUSICDL_PASS_FILE=" + passFile}, dotenvKeepUser)
	cfgPassFile := app.LoadConfig(mergedPassFile, app.ConfigOverrides{})
	if cfgPassFile.ConfigError != "" || cfgPassFile.AuthPass != "from-musicdl-secret-file-123456" {
		t.Fatalf("expected process MUSICDL_PASS_FILE to win cleanly over .env MELOKEEP_PASS, got err=%q pass=%q", cfgPassFile.ConfigError, cfgPassFile.AuthPass)
	}
}
