package app

import (
	"context"
	"crypto/sha256"
	"fmt"
	"io/fs"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/agonie0v0/melokeep/internal/config"
	"github.com/agonie0v0/melokeep/internal/model"
)

const DefaultVersion = "1.0.0-go"

// Config defines all assembly options for running a single MeloKeep instance.
type Config struct {
	Host                string
	Port                int
	DataDir             string
	MusicRoots          []string
	StaticDir           string
	FrontendFS          fs.FS
	ReadOnly            bool
	EngineVersion       string
	BuildInfo           model.BuildInfoDTO
	AuthUser            string
	AuthPass            string
	CookieSecure        bool
	TrustedProxies      []string
	CORSOrigins         []string
	AllowInsecureNoAuth bool
	ConfigError         string
	ConfigWarning       string

	PythonPath        string
	HelperDir         string
	FFmpegPath        string
	FFprobePath       string
	FpcalcPath        string
	AllowTestLoopback bool
	AllowBlockedWrite bool
	ProviderEndpoints map[string]string
	WatchTickInterval time.Duration
	Budgets           config.ResourceBudgets

	nonLoopbackNoAuthOnly bool
}

// ConfigOverrides supplies explicit CLI flag overrides on top of environment variables.
type ConfigOverrides struct {
	Host      string
	Port      int
	DataDir   string
	MusicRoot string
	StaticDir string
	ReadOnly  *bool
	AuthUser  string
	AuthPass  string
}

// LoadConfig resolves canonical MELOKEEP_* / MELODOCK_* / MUSICDL_* environment variables
// and applies explicit CLI overrides.
func LoadConfig(environ []string, ov ConfigOverrides) Config {
	raw := make(map[string]string, len(environ))
	for _, kv := range environ {
		idx := strings.IndexByte(kv, '=')
		if idx <= 0 {
			continue
		}
		raw[kv[:idx]] = kv[idx+1:]
	}
	env := config.CanonicalEnv(raw)

	var cfgErrors []string
	authUser, userErr := readAuthSecret(env, "MELOKEEP_USER", "MELOKEEP_AUTH_USER", "MELOKEEP_USERNAME")
	if userErr != nil {
		cfgErrors = append(cfgErrors, userErr.Error())
	}
	authPass, passErr := readAuthSecret(env, "MELOKEEP_PASS", "MELOKEEP_AUTH_PASS", "MELOKEEP_PASSWORD")
	if passErr != nil {
		cfgErrors = append(cfgErrors, passErr.Error())
	}

	buildInfo := CurrentBuildInfo()
	cfg := Config{
		Host:                firstNonEmpty(ov.Host, env["MELOKEEP_HOST"], env["MELOKEEP_BIND"], "127.0.0.1"),
		Port:                8765,
		DataDir:             firstNonEmpty(ov.DataDir, env["MELOKEEP_DATA_DIR"], "data"),
		StaticDir:           firstNonEmpty(ov.StaticDir, env["MELOKEEP_STATIC_DIR"]),
		EngineVersion:       buildInfo.Version,
		BuildInfo:           buildInfo,
		AuthUser:            firstNonEmpty(ov.AuthUser, authUser),
		AuthPass:            firstNonEmpty(ov.AuthPass, authPass),
		CookieSecure:        parseBool(env["MELOKEEP_COOKIE_SECURE"]),
		AllowInsecureNoAuth: parseBool(env["MELOKEEP_ALLOW_INSECURE_NO_AUTH"]),
		PythonPath:          firstNonEmpty(env["MELOKEEP_PYTHON"], env["PYTHON_BIN"]),
		HelperDir:           firstNonEmpty(env["MELOKEEP_HELPER_DIR"]),
		FFmpegPath:          firstNonEmpty(env["MELOKEEP_FFMPEG"], env["FFMPEG_BIN"]),
		FFprobePath:         firstNonEmpty(env["MELOKEEP_FFPROBE"], env["FFPROBE_BIN"]),
		FpcalcPath:          firstNonEmpty(env["MELOKEEP_FPCALC"], env["FPCALC_BIN"]),
		ReadOnly:            parseBool(env["MELOKEEP_READ_ONLY"]),
		Budgets:             config.DefaultResourceBudgets(),
	}
	authUserTrim := strings.TrimSpace(cfg.AuthUser)
	authPassTrim := strings.TrimSpace(cfg.AuthPass)
	if len(cfgErrors) == 0 && ((authUserTrim == "") != (authPassTrim == "")) {
		cfgErrors = append(cfgErrors, "MELOKEEP_USER 与 MELOKEEP_PASS 必须同时设置；拒绝以半配置认证启动")
	}
	if len(cfgErrors) == 0 && authPassTrim != "" && IsPlaceholderPassword(authPassTrim) {
		cfgErrors = append(cfgErrors, "MELOKEEP_PASS 不能使用示例占位符密码，请改用你自己的强密码（推荐至少16位）后再启动")
	}
	if len(cfgErrors) == 0 {
		// Backward compatibility: these conditions must not break an existing
		// deployment — warn loudly at startup instead of failing.
		var warnings []string
		if w := WeakPasswordWarning(authPassTrim); w != "" {
			warnings = append(warnings, w)
		}
		if authUserTrim != "" && authPassTrim != "" && !IsLoopbackHost(cfg.Host) && !cfg.CookieSecure {
			warnings = append(warnings, "服务监听非回环地址且已启用登录，但会话 Cookie 未启用 Secure（MELOKEEP_COOKIE_SECURE 未设置）：明文 HTTP 下登录口令与会话 Cookie 可被局域网嗅探；请通过 HTTPS 反向代理访问并设置 MELOKEEP_COOKIE_SECURE=1，或确保仅在受信任内网使用")
		}
		cfg.ConfigWarning = strings.Join(warnings, "；")
	}
	if len(cfgErrors) == 0 && authUserTrim == "" && authPassTrim == "" && !IsLoopbackHost(cfg.Host) && !cfg.AllowInsecureNoAuth {
		cfgErrors = append(cfgErrors, fmt.Sprintf("监听非回环地址 %q 时必须同时设置 MELOKEEP_USER 与 MELOKEEP_PASS；如确认仅在受信任内网运行，可显式设置 MELOKEEP_ALLOW_INSECURE_NO_AUTH=1", cfg.Host))
		cfg.nonLoopbackNoAuthOnly = true
	}
	if len(cfgErrors) > 0 {
		cfg.ConfigError = strings.Join(cfgErrors, "; ")
	}
	if ov.ReadOnly != nil {
		cfg.ReadOnly = *ov.ReadOnly
	}
	if pStr := strings.TrimSpace(env["MELOKEEP_PORT"]); pStr != "" {
		if p, err := strconv.Atoi(pStr); err == nil && p > 0 && p <= 65535 {
			cfg.Port = p
		}
	}
	if ov.Port > 0 && ov.Port <= 65535 {
		cfg.Port = ov.Port
	}
	rootVal := firstNonEmpty(ov.MusicRoot, env["MELOKEEP_FILE_ROOT"], env["MELOKEEP_DOWNLOAD_DIR"], "melokeep_outputs")
	for _, part := range strings.Split(rootVal, string(os.PathListSeparator)) {
		if p := strings.TrimSpace(part); p != "" {
			cfg.MusicRoots = append(cfg.MusicRoots, p)
		}
	}
	if len(cfg.MusicRoots) == 0 {
		cfg.MusicRoots = []string{"melokeep_outputs"}
	}
	if tp := strings.TrimSpace(env["MELOKEEP_TRUSTED_PROXIES"]); tp != "" {
		for _, part := range strings.Split(tp, ",") {
			if p := strings.TrimSpace(part); p != "" {
				cfg.TrustedProxies = append(cfg.TrustedProxies, p)
			}
		}
	}
	if co := strings.TrimSpace(env["MELOKEEP_CORS_ORIGINS"]); co != "" {
		for _, part := range strings.Split(co, ",") {
			if p := strings.TrimSpace(part); p != "" {
				cfg.CORSOrigins = append(cfg.CORSOrigins, p)
			}
		}
	}
	return cfg
}

// DiscoverStaticFS locates frontend/dist automatically unless an explicit FS or static directory is supplied.
func DiscoverStaticFS(explicit string) (fs.FS, string) {
	var candidates []string
	if strings.TrimSpace(explicit) != "" {
		candidates = append(candidates, explicit)
	}
	if exe, err := os.Executable(); err == nil {
		exeDir := filepath.Dir(exe)
		candidates = append(candidates,
			filepath.Join(exeDir, "frontend", "dist"),
			filepath.Join(exeDir, "..", "frontend", "dist"),
			filepath.Join(exeDir, "..", "..", "frontend", "dist"),
		)
	}
	if wd, err := os.Getwd(); err == nil {
		candidates = append(candidates,
			filepath.Join(wd, "frontend", "dist"),
			filepath.Join(wd, "..", "frontend", "dist"),
			filepath.Join(wd, "..", "..", "frontend", "dist"),
		)
	}
	for _, c := range candidates {
		abs, err := filepath.Abs(c)
		if err != nil {
			continue
		}
		if st, err := os.Stat(filepath.Join(abs, "index.html")); err == nil && !st.IsDir() {
			return os.DirFS(abs), abs
		}
	}
	return nil, ""
}

// DiscoverHelperDir locates helpers/ containing mutagen/tagger.py.
func DiscoverHelperDir(explicit string) string {
	var candidates []string
	if strings.TrimSpace(explicit) != "" {
		candidates = append(candidates, explicit)
	}
	if exe, err := os.Executable(); err == nil {
		exeDir := filepath.Dir(exe)
		candidates = append(candidates,
			filepath.Join(exeDir, "helpers"),
			filepath.Join(exeDir, "..", "helpers"),
			filepath.Join(exeDir, "..", "..", "helpers"),
		)
	}
	if wd, err := os.Getwd(); err == nil {
		candidates = append(candidates,
			filepath.Join(wd, "helpers"),
			filepath.Join(wd, "..", "helpers"),
			filepath.Join(wd, "..", "..", "helpers"),
		)
	}
	for _, c := range candidates {
		abs, err := filepath.Abs(c)
		if err != nil {
			continue
		}
		if _, err := os.Stat(filepath.Join(abs, "mutagen", "tagger.py")); err == nil {
			return abs
		}
	}
	return ""
}

// DiscoverPython locates a runnable Python interpreter (preferring one with mutagen/requests).
func DiscoverPython(explicit string) string {
	if trimmed := strings.TrimSpace(explicit); trimmed != "" {
		return trimmed
	}

	var candidates []string
	seen := make(map[string]struct{})
	addCandidate := func(p string) {
		p = strings.TrimSpace(p)
		if p == "" {
			return
		}
		key := p
		if runtime.GOOS == "windows" {
			key = strings.ToLower(p)
		}
		if _, ok := seen[key]; ok {
			return
		}
		seen[key] = struct{}{}
		candidates = append(candidates, p)
	}

	var baseDirs []string
	if wd, err := os.Getwd(); err == nil && wd != "" {
		baseDirs = append(baseDirs, wd)
	}
	if exe, err := os.Executable(); err == nil && exe != "" {
		baseDirs = append(baseDirs, filepath.Dir(exe))
	}
	venvRelPaths := []string{
		filepath.Join(".venv", "bin", "python"),
		filepath.Join(".venv", "bin", "python3"),
	}
	if runtime.GOOS == "windows" {
		venvRelPaths = []string{
			filepath.Join(".venv", "Scripts", "python.exe"),
		}
	}
	for _, base := range baseDirs {
		for _, up := range []string{".", "..", filepath.Join("..", ".."), filepath.Join("..", "..", "..")} {
			for _, rel := range venvRelPaths {
				cand := filepath.Join(base, up, rel)
				if _, err := os.Stat(cand); err == nil {
					if abs, err := filepath.Abs(cand); err == nil {
						addCandidate(abs)
					} else {
						addCandidate(cand)
					}
				}
			}
		}
	}

	names := []string{"python3", "python"}
	if runtime.GOOS == "windows" {
		names = []string{"python", "python3"}
	}
	for _, name := range names {
		if p, err := exec.LookPath(name); err == nil {
			addCandidate(p)
		}
	}

	if runtime.GOOS == "windows" {
		if pyLauncher, err := exec.LookPath("py"); err == nil {
			ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
			out, oErr := exec.CommandContext(ctx, pyLauncher, "-0p").Output()
			cancel()
			if oErr == nil {
				for _, rawLine := range strings.Split(string(out), "\n") {
					line := strings.TrimSpace(rawLine)
					idx := strings.Index(line, `:\`)
					if idx < 1 {
						continue
					}
					drive := line[idx-1]
					if !((drive >= 'A' && drive <= 'Z') || (drive >= 'a' && drive <= 'z')) {
						continue
					}
					exePath := strings.TrimSpace(line[idx-1:])
					if _, sErr := os.Stat(exePath); sErr == nil {
						addCandidate(exePath)
					}
				}
			}
		}
	}

	probePython := func(exe, snippet string) bool {
		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		return exec.CommandContext(ctx, exe, "-c", snippet).Run() == nil
	}

	for _, cand := range candidates {
		if probePython(cand, "import mutagen, requests") {
			return cand
		}
	}
	for _, cand := range candidates {
		if probePython(cand, "import sys") {
			return cand
		}
	}
	if runtime.GOOS == "windows" {
		return "python"
	}
	return "python3"
}

func digestCred(v string) [32]byte {
	if v == "" {
		return [32]byte{}
	}
	return sha256.Sum256([]byte(v))
}

func firstNonEmpty(vals ...string) string {
	for _, v := range vals {
		if s := strings.TrimSpace(v); s != "" {
			return s
		}
	}
	return ""
}

func readAuthSecret(env map[string]string, primary string, aliases ...string) (string, error) {
	names := append([]string{primary}, aliases...)
	for _, name := range names {
		val := strings.TrimSpace(env[name])
		filePath := strings.TrimSpace(env[name+"_FILE"])
		if val != "" && filePath != "" {
			return "", fmt.Errorf("%s 与 %s_FILE 不能同时设置", name, name)
		}
		if filePath != "" {
			raw, err := os.ReadFile(filePath)
			if err != nil {
				return "", fmt.Errorf("无法读取 %s_FILE: %w", name, err)
			}
			if trimmed := strings.TrimSpace(string(raw)); trimmed != "" {
				return trimmed, nil
			}
			continue
		}
		if val != "" {
			return val, nil
		}
	}
	return "", nil
}

func parseBool(v string) bool {
	switch strings.ToLower(strings.TrimSpace(v)) {
	case "1", "true", "yes", "on":
		return true
	default:
		return false
	}
}

// RecommendedMinPasswordLength is the recommended minimum length for MELOKEEP_PASS.
// Shorter passwords still start (existing deployments must keep working unchanged);
// LoadConfig/app.New surface a loud startup warning instead of failing.
const RecommendedMinPasswordLength = 16

// WeakPasswordWarning returns a startup warning when a non-empty configured
// password is shorter than RecommendedMinPasswordLength, or "" when it is not.
func WeakPasswordWarning(pass string) string {
	trimmed := strings.TrimSpace(pass)
	if trimmed == "" || IsPlaceholderPassword(trimmed) {
		return ""
	}
	if utf8.RuneCountInString(trimmed) >= RecommendedMinPasswordLength {
		return ""
	}
	return fmt.Sprintf("MELOKEEP_PASS 长度不足 %d 位，口令过短容易被爆破；服务将继续启动，但强烈建议改用至少 %d 位的强密码", RecommendedMinPasswordLength, RecommendedMinPasswordLength)
}

// IsPlaceholderPassword reports whether pass matches any publicly shipped placeholder password.
func IsPlaceholderPassword(pass string) bool {
	trimmed := strings.TrimSpace(pass)
	switch trimmed {
	case "请改成你自己的密码", "请改成你自己的强密码", "请替换为至少16位的随机密码":
		return true
	}
	return strings.EqualFold(trimmed, "change_me_please")
}

// IsLoopbackHost reports whether host refers to a local loopback interface (localhost, 127.0.0.0/8, ::1).
func IsLoopbackHost(host string) bool {
	h := strings.TrimSpace(host)
	h = strings.TrimPrefix(h, "[")
	h = strings.TrimSuffix(h, "]")
	if idx := strings.IndexByte(h, '%'); idx >= 0 {
		h = h[:idx]
	}
	if h == "" {
		return true
	}
	if strings.EqualFold(h, "localhost") {
		return true
	}
	ip := net.ParseIP(h)
	return ip != nil && ip.IsLoopback()
}

const maxDotEnvBytes = 1 << 20

// MergeDotEnv reads a lightweight dotenv file at dotenvPath and appends unset
// MELOKEEP_* (or legacy MELODOCK_* / MUSICDL_* mapped to MELOKEEP_*) variables
// to a copy of environ without overriding any existing process variable.
func MergeDotEnv(environ []string, dotenvPath string) []string {
	out := make([]string, len(environ))
	copy(out, environ)
	if strings.TrimSpace(dotenvPath) == "" {
		return out
	}
	info, err := os.Stat(dotenvPath)
	if err != nil || info.IsDir() || info.Size() > maxDotEnvBytes {
		return out
	}
	raw, err := os.ReadFile(dotenvPath)
	if err != nil {
		return out
	}

	rawExisting := make(map[string]string, len(environ))
	for _, kv := range environ {
		idx := strings.IndexByte(kv, '=')
		if idx <= 0 {
			continue
		}
		rawExisting[strings.ToUpper(kv[:idx])] = kv[idx+1:]
	}
	existing := config.CanonicalEnv(rawExisting)

	parsed := parseDotEnv(string(raw))
	// Process prefixes in precedence order so MELOKEEP_* > MELODOCK_* > MUSICDL_* wins per suffix.
	prefixes := []string{"MELOKEEP_", "MELODOCK_", "MUSICDL_"}
	for _, prefix := range prefixes {
		for _, kv := range parsed {
			if !strings.HasPrefix(kv.key, prefix) {
				continue
			}
			suffix := kv.key[len(prefix):]
			if suffix == "" {
				continue
			}
			target := "MELOKEEP_" + suffix
			if _, exists := existing[target]; exists {
				continue
			}
			// Avoid shadowing host alias already set in process environment.
			if target == "MELOKEEP_HOST" && strings.TrimSpace(existing["MELOKEEP_BIND"]) != "" {
				continue
			}
			if target == "MELOKEEP_BIND" && strings.TrimSpace(existing["MELOKEEP_HOST"]) != "" {
				continue
			}
			// Avoid creating a SECRET vs SECRET_FILE conflict with an explicit process env var.
			if strings.HasSuffix(target, "_FILE") {
				base := strings.TrimSuffix(target, "_FILE")
				if strings.TrimSpace(existing[base]) != "" {
					continue
				}
			} else if strings.TrimSpace(existing[target+"_FILE"]) != "" {
				continue
			}
			existing[target] = kv.val
			out = append(out, target+"="+kv.val)
		}
	}
	return out
}

type dotEnvEntry struct {
	key string
	val string
}

func isValidEnvKey(key string) bool {
	if key == "" {
		return false
	}
	for i := 0; i < len(key); i++ {
		c := key[i]
		ok := (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_'
		if !ok {
			return false
		}
	}
	return true
}

func parseDotEnv(content string) []dotEnvEntry {
	content = strings.TrimPrefix(content, "\ufeff")
	lines := strings.Split(content, "\n")
	out := make([]dotEnvEntry, 0, len(lines))
	for _, rawLine := range lines {
		line := strings.TrimSpace(strings.TrimSuffix(rawLine, "\r"))
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		if strings.HasPrefix(line, "export ") || strings.HasPrefix(line, "export\t") {
			line = strings.TrimSpace(line[len("export"):])
		}
		eq := strings.IndexByte(line, '=')
		if eq <= 0 {
			continue
		}
		key := strings.TrimSpace(line[:eq])
		if !isValidEnvKey(key) {
			continue
		}
		rawVal := strings.TrimSpace(line[eq+1:])
		val := parseDotEnvValue(rawVal)
		out = append(out, dotEnvEntry{key: key, val: val})
	}
	return out
}

func parseDotEnvValue(raw string) string {
	if raw == "" {
		return ""
	}
	if raw[0] == '"' {
		var b strings.Builder
		for i := 1; i < len(raw); i++ {
			c := raw[i]
			if c == '\\' && i+1 < len(raw) {
				i++
				switch raw[i] {
				case 'n':
					b.WriteByte('\n')
				case 'r':
					b.WriteByte('\r')
				case 't':
					b.WriteByte('\t')
				case '"':
					b.WriteByte('"')
				case '\\':
					b.WriteByte('\\')
				default:
					b.WriteByte('\\')
					b.WriteByte(raw[i])
				}
				continue
			}
			if c == '"' {
				return b.String()
			}
			b.WriteByte(c)
		}
		return b.String()
	}
	if raw[0] == '\'' {
		if end := strings.IndexByte(raw[1:], '\''); end >= 0 {
			return raw[1 : 1+end]
		}
		return raw[1:]
	}
	for i := 0; i < len(raw); i++ {
		if raw[i] == '#' && i > 0 && (raw[i-1] == ' ' || raw[i-1] == '\t') {
			return strings.TrimSpace(raw[:i])
		}
	}
	return strings.TrimSpace(raw)
}
