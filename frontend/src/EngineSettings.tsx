import { useEffect, useMemo, useState, type CSSProperties } from "react";
import { Check, Gauge, History, Search, Trash2 } from "lucide-react";
import { api } from "./api";
import {
  DEFAULT_CONTINUE_LISTENING_PREFS,
  MIN_RECORD_POSITION_OPTIONS,
  RESUME_MIN_DURATION_OPTIONS,
  effectiveResumeMinDurationSec,
  formatMinRecordPositionLabel,
  formatResumeMinDurationLabel,
  formatResumeMinDurationShortLabel,
  isContinueListeningFeatureEnabled,
  normalizeContinueListeningPrefs,
  sanitizeMinRecordPositionSec,
  type ContinueListeningPrefs,
} from "./playback-progress";
import { PluginSettings } from "./PluginSettings";
import {
  DEFAULT_PRELOAD_MODE,
  DEFAULT_PRELOAD_PERCENT,
  DEFAULT_PRELOAD_SIZE_MB,
  PRELOAD_PERCENT_MAX,
  PRELOAD_PERCENT_MIN,
  PRELOAD_SIZE_MB_MAX,
  PRELOAD_SIZE_MB_MIN,
  sanitizePreloadMode,
  sanitizePreloadPercent,
  sanitizePreloadSizeMb,
  type LocalPlayerState,
  type PreloadMode,
} from "./preferences";
import {
  SOURCE_FILTER_ALL,
  SOURCE_FILTER_SELECTED,
  availableSourceCategory,
  filterAvailableSources,
  isPluginSource,
  selectOnlySourceKeys,
  sourceEngineKey,
} from "./plugin-utils";
import { SourceDisclosure } from "./SourceDisclosure";
import { SourceFilterBar } from "./SourceFilterBar";
import type { AvailableSource } from "./types";

type JsonObject = Record<string, unknown>;
interface EngineConfig {
  music_sources: string[];
  global_client_cfg: JsonObject;
  proxy_url: string;
  proxy_scope: string;
  proxy_sources: string[];
  request_timeout: number;
  default_threads: number;
  download_layout: string;
  lyrics_mode: string;
  cookies: Record<string, string | JsonObject>;
}

const PRELOAD_MODE_OPTIONS: ReadonlyArray<{
  id: PreloadMode;
  title: string;
  badge?: string;
  desc: string;
}> = [
  {
    id: "auto",
    title: "自动",
    badge: "推荐",
    desc: "上限 25 MB，兼顾秒播与省流",
  },
  {
    id: "fixed_mb",
    title: "固定大小 MB",
    desc: "按固定兆字节预拉下一首",
  },
  {
    id: "percent",
    title: "曲目百分比",
    desc: "按曲目大小比例预拉下一首",
  },
  {
    id: "metadata",
    title: "仅元数据省流",
    desc: "不后台预拉下一首音频",
  },
];

const PRELOAD_SIZE_MB_PRESETS = [5, 10, 20, 50, 100] as const;
const PRELOAD_PERCENT_PRESETS = [15, 30, 50, 100] as const;

function PreloadBudgetControl({
  inputId,
  label,
  sliderAriaLabel,
  numberAriaLabel,
  presetGroupLabel,
  unit,
  min,
  max,
  value,
  presets,
  sanitize,
  onCommit,
}: {
  inputId: string;
  label: string;
  sliderAriaLabel: string;
  numberAriaLabel: string;
  presetGroupLabel: string;
  unit: string;
  min: number;
  max: number;
  value: number;
  presets: readonly number[];
  sanitize: (raw: unknown) => number;
  onCommit: (next: number, debounceMs: number) => void;
}) {
  const [draft, setDraft] = useState<string | null>(null);
  const rangePct = ((value - min) / (max - min)) * 100;
  const displayUnitValue = unit === "%" ? `${value}%` : `${value} ${unit}`;

  return (
    <div className="preload-budget-panel">
      <div className="preload-budget-head">
        <label htmlFor={inputId}>{label}</label>
        <strong>{displayUnitValue}</strong>
      </div>
      <div className="preload-budget-controls">
        <input
          type="range"
          aria-label={sliderAriaLabel}
          min={min}
          max={max}
          step={1}
          value={value}
          style={{ "--progress": `${rangePct}%` } as CSSProperties}
          onChange={(e) => {
            setDraft(null);
            onCommit(sanitize(e.target.value), 180);
          }}
        />
        <div className="preload-budget-number">
          <input
            id={inputId}
            type="number"
            aria-label={numberAriaLabel}
            min={min}
            max={max}
            step={1}
            value={draft ?? String(value)}
            onChange={(e) => {
              const raw = e.target.value;
              setDraft(raw);
              if (raw.trim() === "") return;
              const num = Number(raw);
              if (Number.isFinite(num) && num >= min && num <= max) {
                onCommit(sanitize(num), 180);
              }
            }}
            onBlur={() => {
              if (draft === null) return;
              const committed = draft.trim() === "" ? value : sanitize(draft);
              setDraft(null);
              onCommit(committed, 0);
            }}
          />
          <span>{unit}</span>
        </div>
      </div>
      <div
        className="preload-presets"
        role="group"
        aria-label={presetGroupLabel}
      >
        {presets.map((preset) => (
          <button
            key={preset}
            type="button"
            className={`preload-preset-chip ${value === preset ? "active" : ""}`}
            aria-pressed={value === preset}
            onClick={() => {
              setDraft(null);
              onCommit(preset, 0);
            }}
          >
            {unit === "%" ? `${preset}%` : `${preset} ${unit}`}
          </button>
        ))}
      </div>
    </div>
  );
}

function PreloadSettingsSection({
  preloadMode,
  preloadSizeMb,
  preloadPercent,
  onChangePreloadPrefs,
}: {
  preloadMode: PreloadMode;
  preloadSizeMb: number;
  preloadPercent: number;
  onChangePreloadPrefs?: (
    patch: Partial<
      Pick<LocalPlayerState, "preloadMode" | "preloadSizeMb" | "preloadPercent">
    >,
    options?: { debounceMs?: number },
  ) => void;
}) {
  const cleanMode = sanitizePreloadMode(preloadMode);
  const cleanSizeMb = sanitizePreloadSizeMb(preloadSizeMb);
  const cleanPercent = sanitizePreloadPercent(preloadPercent);

  return (
    <section
      className="settings-section settings-preload"
      aria-labelledby="preload-settings-title"
    >
      <div className="preload-settings-head">
        <div>
          <h2 id="preload-settings-title">
            <Gauge size={17} aria-hidden="true" />
            <span>播放器预加载</span>
            <small>即时生效</small>
          </h2>
          <p className="setting-help">
            当前曲目稳定缓冲后在后台预拉下一首音频，切歌更流畅且绝不重复下载当前正在播放的曲目。
          </p>
        </div>
      </div>

      <div
        className="preload-mode-grid"
        role="group"
        aria-label="播放器预加载模式"
      >
        {PRELOAD_MODE_OPTIONS.map((option) => {
          const active = cleanMode === option.id;
          return (
            <button
              key={option.id}
              type="button"
              className={`preload-mode-card ${active ? "active" : ""}`}
              aria-pressed={active}
              onClick={() =>
                onChangePreloadPrefs?.(
                  { preloadMode: option.id },
                  { debounceMs: 0 },
                )
              }
            >
              <div className="preload-mode-card-top">
                <strong>{option.title}</strong>
                {option.badge && (
                  <span className="preload-mode-badge">{option.badge}</span>
                )}
              </div>
              <span>{option.desc}</span>
            </button>
          );
        })}
      </div>

      {cleanMode === "fixed_mb" && (
        <PreloadBudgetControl
          inputId="preload-size-mb-input"
          label="每首下一曲预加载上限"
          sliderAriaLabel="预加载大小滑块"
          numberAriaLabel="预加载大小（MB）"
          presetGroupLabel="常用大小预设"
          unit="MB"
          min={PRELOAD_SIZE_MB_MIN}
          max={PRELOAD_SIZE_MB_MAX}
          value={cleanSizeMb}
          presets={PRELOAD_SIZE_MB_PRESETS}
          sanitize={sanitizePreloadSizeMb}
          onCommit={(next, debounceMs) =>
            onChangePreloadPrefs?.({ preloadSizeMb: next }, { debounceMs })
          }
        />
      )}

      {cleanMode === "percent" && (
        <PreloadBudgetControl
          inputId="preload-percent-input"
          label="每首下一曲预加载比例"
          sliderAriaLabel="预加载百分比滑块"
          numberAriaLabel="预加载百分比（%）"
          presetGroupLabel="常用比例预设"
          unit="%"
          min={PRELOAD_PERCENT_MIN}
          max={PRELOAD_PERCENT_MAX}
          value={cleanPercent}
          presets={PRELOAD_PERCENT_PRESETS}
          sanitize={sanitizePreloadPercent}
          onCommit={(next, debounceMs) =>
            onChangePreloadPrefs?.({ preloadPercent: next }, { debounceMs })
          }
        />
      )}

      <p className="setting-help preload-mode-note">
        {cleanMode === "auto"
          ? "当前曲目超前缓冲 ≥ 15 秒或 ≥ 95% 且播放稳定时，自动后台预拉下一首（上限 25 MB）；完整读取后缓存为本地 Blob 地址以秒播（最多保留 1 首），发生卡顿立即中止让出带宽。"
          : cleanMode === "fixed_mb"
            ? `每次最多预拉 ${cleanSizeMb} MB（范围 1–500 MB）；若下一曲整曲小于该上限将完整缓存，切歌时可直接本地秒播。`
            : cleanMode === "percent"
              ? `按下一曲实际或估算大小的 ${cleanPercent}% 预拉片段（范围 5%–100%）；设为 100% 时可尽量完整缓存整首音频。`
              : '省流模式下播放器仅预读取音频时长等基础元数据（preload="metadata"），不会在后台拉取下一首音频。'}
      </p>
    </section>
  );
}

type ContinueListeningPatch = Partial<
  Pick<
    LocalPlayerState,
    | "continueListeningEnabled"
    | "resumeMinDurationSec"
    | "continueListeningShowEntry"
    | "continueListeningAutoResume"
    | "continueListeningRecordOnSkip"
    | "continueListeningMinPositionSec"
  >
>;

function ContinueListeningSettingsSection({
  prefs,
  recordCount = 0,
  onChangePrefs,
  onClearAll,
}: {
  prefs: ContinueListeningPrefs;
  recordCount?: number;
  onChangePrefs?: (
    patch: ContinueListeningPatch,
    options?: { debounceMs?: number },
  ) => void;
  onClearAll?: () => void;
}) {
  const cleanPrefs = normalizeContinueListeningPrefs(prefs);
  const featureEnabled = isContinueListeningFeatureEnabled(cleanPrefs);
  const effectiveThreshold = effectiveResumeMinDurationSec(cleanPrefs);
  const thresholdOptions: number[] = RESUME_MIN_DURATION_OPTIONS.includes(
    effectiveThreshold as (typeof RESUME_MIN_DURATION_OPTIONS)[number],
  )
    ? [...RESUME_MIN_DURATION_OPTIONS]
    : [...RESUME_MIN_DURATION_OPTIONS, effectiveThreshold];
  const minPosSec = sanitizeMinRecordPositionSec(
    cleanPrefs.minRecordPositionSec,
  );
  const minPosOptions: number[] = MIN_RECORD_POSITION_OPTIONS.includes(
    minPosSec as (typeof MIN_RECORD_POSITION_OPTIONS)[number],
  )
    ? [...MIN_RECORD_POSITION_OPTIONS]
    : [...MIN_RECORD_POSITION_OPTIONS, minPosSec].sort((a, b) => a - b);

  return (
    <section
      className="settings-section settings-continue-listening"
      aria-labelledby="continue-listening-settings-title"
    >
      <div className="preload-settings-head">
        <div>
          <h2 id="continue-listening-settings-title">
            <History size={17} aria-hidden="true" />
            <span>继续收听与断点续播</span>
            <small>即时生效</small>
          </h2>
          <p className="setting-help">
            默认仅对 ≥10
            分钟的长音频（有声书、播客等）记录与续播进度，手动提前切歌默认不写入断点，避免误记。
          </p>
        </div>
      </div>

      <div className="continue-settings-list">
        <label className="continue-setting-row">
          <span className="continue-setting-copy">
            <strong>启用继续收听与进度同步</strong>
            <small>
              关闭后停止跨端读写播放进度，并自动隐藏「继续收听」板块
            </small>
          </span>
          <span className="appearance-switch">
            <input
              type="checkbox"
              aria-label="启用继续收听与进度同步"
              checked={featureEnabled}
              onChange={(e) =>
                onChangePrefs?.(
                  { continueListeningEnabled: e.target.checked },
                  { debounceMs: 0 },
                )
              }
            />
            <span className="appearance-switch-slider" aria-hidden="true" />
          </span>
        </label>

        <div className="continue-setting-block">
          <div className="continue-setting-block-head">
            <span className="continue-setting-copy">
              <strong>生效音频时长门槛</strong>
              <small>
                仅对达到该时长的音频同步与展示断点；选择「关闭」等价于关闭总开关
              </small>
            </span>
            <span className="continue-setting-value">
              {formatResumeMinDurationLabel(effectiveThreshold)}
            </span>
          </div>
          <div
            className="preload-presets"
            role="group"
            aria-label="生效音频时长门槛"
          >
            {thresholdOptions.map((sec) => {
              const active = effectiveThreshold === sec;
              return (
                <button
                  key={sec}
                  type="button"
                  className={`preload-preset-chip ${active ? "active" : ""}`}
                  aria-pressed={active}
                  onClick={() =>
                    onChangePrefs?.(
                      { resumeMinDurationSec: sec },
                      { debounceMs: 0 },
                    )
                  }
                >
                  {formatResumeMinDurationShortLabel(sec)}
                </button>
              );
            })}
          </div>
        </div>

        {featureEnabled && (
          <>
            <label className="continue-setting-row">
              <span className="continue-setting-copy">
                <strong>显示继续收听板块</strong>
                <small>在音乐库与播放页空态展示「继续收听」快捷卡片</small>
              </span>
              <span className="appearance-switch">
                <input
                  type="checkbox"
                  aria-label="显示继续收听板块"
                  checked={cleanPrefs.showEntry}
                  onChange={(e) =>
                    onChangePrefs?.(
                      { continueListeningShowEntry: e.target.checked },
                      { debounceMs: 0 },
                    )
                  }
                />
                <span className="appearance-switch-slider" aria-hidden="true" />
              </span>
            </label>

            <label className="continue-setting-row">
              <span className="continue-setting-copy">
                <strong>普通点播自动跳转断点</strong>
                <small>
                  从搜索、歌单或音乐库点播时自动续播；从「继续收听」点入始终续播
                </small>
              </span>
              <span className="appearance-switch">
                <input
                  type="checkbox"
                  aria-label="普通点播自动跳转断点"
                  checked={cleanPrefs.autoResumeOnPlay}
                  onChange={(e) =>
                    onChangePrefs?.(
                      { continueListeningAutoResume: e.target.checked },
                      { debounceMs: 0 },
                    )
                  }
                />
                <span className="appearance-switch-slider" aria-hidden="true" />
              </span>
            </label>

            <label className="continue-setting-row">
              <span className="continue-setting-copy">
                <strong>手动切歌时保存进度</strong>
                <small>
                  关闭时提前点下一首或换歌不会写入断点，并自动撤销本次临时进度
                </small>
              </span>
              <span className="appearance-switch">
                <input
                  type="checkbox"
                  aria-label="手动切歌时保存进度"
                  checked={cleanPrefs.recordOnManualSkip}
                  onChange={(e) =>
                    onChangePrefs?.(
                      { continueListeningRecordOnSkip: e.target.checked },
                      { debounceMs: 0 },
                    )
                  }
                />
                <span className="appearance-switch-slider" aria-hidden="true" />
              </span>
            </label>

            <div className="continue-setting-block">
              <div className="continue-setting-block-head">
                <span className="continue-setting-copy">
                  <strong>最短有效收听时长</strong>
                  <small>
                    播放满该时长后才开始写入断点（暂停、切后台与拖动进度同样受此门槛约束）
                  </small>
                </span>
                <span className="continue-setting-value">
                  {formatMinRecordPositionLabel(minPosSec)}
                </span>
              </div>
              <div
                className="preload-presets"
                role="group"
                aria-label="最短有效收听时长"
              >
                {minPosOptions.map((sec) => {
                  const active = minPosSec === sec;
                  return (
                    <button
                      key={sec}
                      type="button"
                      className={`preload-preset-chip ${active ? "active" : ""}`}
                      aria-pressed={active}
                      onClick={() =>
                        onChangePrefs?.(
                          { continueListeningMinPositionSec: sec },
                          { debounceMs: 0 },
                        )
                      }
                    >
                      {formatMinRecordPositionLabel(sec)}
                    </button>
                  );
                })}
              </div>
            </div>
          </>
        )}

        <div className="continue-setting-footer">
          <span className="continue-setting-copy">
            <strong>清理服务端断点</strong>
            <small>
              {recordCount > 0
                ? `当前已同步 ${recordCount} 条未播完记录，清空后跨端生效`
                : "清除服务端保存的全部继续收听与断点进度记录"}
            </small>
          </span>
          <button
            type="button"
            className="secondary continue-clear-btn"
            disabled={!onClearAll}
            onClick={() => onClearAll?.()}
          >
            <Trash2 size={14} aria-hidden="true" />
            <span>清空全部继续收听记录</span>
          </button>
        </div>
      </div>
    </section>
  );
}

export function EngineSettings({
  sources,
  saved,
  preloadMode = DEFAULT_PRELOAD_MODE,
  preloadSizeMb = DEFAULT_PRELOAD_SIZE_MB,
  preloadPercent = DEFAULT_PRELOAD_PERCENT,
  onChangePreloadPrefs,
  continueListeningPrefs = DEFAULT_CONTINUE_LISTENING_PREFS,
  continueListeningCount = 0,
  onChangeContinueListeningPrefs,
  onClearAllContinueListening,
}: {
  sources: AvailableSource[];
  saved: () => Promise<void>;
  preloadMode?: PreloadMode;
  preloadSizeMb?: number;
  preloadPercent?: number;
  onChangePreloadPrefs?: (
    patch: Partial<
      Pick<LocalPlayerState, "preloadMode" | "preloadSizeMb" | "preloadPercent">
    >,
    options?: { debounceMs?: number },
  ) => void;
  continueListeningPrefs?: ContinueListeningPrefs;
  continueListeningCount?: number;
  onChangeContinueListeningPrefs?: (
    patch: ContinueListeningPatch,
    options?: { debounceMs?: number },
  ) => void;
  onClearAllContinueListening?: () => void;
}) {
  const [config, setConfig] = useState<EngineConfig | null>(null);
  const [error, setError] = useState("");
  const [message, setMessage] = useState("");
  const [busy, setBusy] = useState(false);
  const [proxyQuery, setProxyQuery] = useState("");
  const [proxyCategory, setProxyCategory] = useState(SOURCE_FILTER_ALL);
  const [sourceQuery, setSourceQuery] = useState("");
  const [sourceCategory, setSourceCategory] = useState(SOURCE_FILTER_ALL);
  const globalKeys = ["work_dir", "search_size_per_source"];

  const availableCategories = useMemo(
    () => new Set(sources.map((source) => availableSourceCategory(source))),
    [sources],
  );
  const effectiveProxyCategory =
    proxyCategory === SOURCE_FILTER_ALL ||
    proxyCategory === SOURCE_FILTER_SELECTED ||
    availableCategories.has(proxyCategory)
      ? proxyCategory
      : SOURCE_FILTER_ALL;
  const effectiveSourceCategory =
    sourceCategory === SOURCE_FILTER_ALL ||
    sourceCategory === SOURCE_FILTER_SELECTED ||
    availableCategories.has(sourceCategory)
      ? sourceCategory
      : SOURCE_FILTER_ALL;

  useEffect(() => {
    if (effectiveProxyCategory !== proxyCategory) {
      setProxyCategory(SOURCE_FILTER_ALL);
    }
  }, [effectiveProxyCategory, proxyCategory]);

  useEffect(() => {
    if (effectiveSourceCategory !== sourceCategory) {
      setSourceCategory(SOURCE_FILTER_ALL);
    }
  }, [effectiveSourceCategory, sourceCategory]);

  const proxySources = config?.proxy_sources ?? [];
  const musicSources = config?.music_sources ?? [];

  const filteredProxySources = useMemo(
    () =>
      filterAvailableSources(sources, {
        query: proxyQuery,
        category: effectiveProxyCategory,
        selectedKeys: proxySources,
      }),
    [sources, proxyQuery, effectiveProxyCategory, proxySources],
  );

  const filteredMusicSources = useMemo(
    () =>
      filterAvailableSources(sources, {
        query: sourceQuery,
        category: effectiveSourceCategory,
        selectedKeys: musicSources,
      }),
    [sources, sourceQuery, effectiveSourceCategory, musicSources],
  );
  function hydrate(raw: EngineConfig) {
    const globalCfg =
      raw?.global_client_cfg && typeof raw.global_client_cfg === "object"
        ? raw.global_client_cfg
        : {};
    const value: EngineConfig = {
      music_sources: Array.isArray(raw?.music_sources) ? raw.music_sources : [],
      global_client_cfg: globalCfg,
      proxy_url: raw?.proxy_url ?? "",
      proxy_scope: raw?.proxy_scope ?? "none",
      proxy_sources: Array.isArray(raw?.proxy_sources) ? raw.proxy_sources : [],
      request_timeout: Number(raw?.request_timeout ?? 30),
      default_threads: Number(raw?.default_threads ?? 4),
      download_layout: raw?.download_layout ?? "source",
      lyrics_mode: raw?.lyrics_mode ?? "both",
      cookies:
        raw?.cookies && typeof raw.cookies === "object" ? raw.cookies : {},
    };
    setConfig(value);
  }
  useEffect(() => {
    let active = true;
    void api<EngineConfig>("/engine/config")
      .then((value) => {
        if (active) hydrate(value);
      })
      .catch((e: Error) => {
        if (active) setError(e.message);
      });
    return () => {
      active = false;
    };
  }, []);
  function updateGlobal(key: string, value: unknown) {
    setConfig(
      (current) =>
        current && {
          ...current,
          global_client_cfg: { ...current.global_client_cfg, [key]: value },
        },
    );
  }
  const cookieText = (value: string | JsonObject | undefined) =>
    typeof value === "string"
      ? value
      : Object.entries(value || {})
          .map(([key, val]) => `${key}=${val}`)
          .join("; ");
  if (!config)
    return (
      <div className="engine-settings-stack engine-settings">
        <section className="settings-section">
          <p role={error ? "alert" : "status"}>
            {error || "正在读取完整设置…"}
          </p>
          {error && (
            <button
              type="button"
              className="secondary"
              onClick={() => {
                setError("");
                void api<EngineConfig>("/engine/config")
                  .then(hydrate)
                  .catch((e: Error) => setError(e.message));
              }}
            >
              重新读取设置
            </button>
          )}
        </section>
        <PreloadSettingsSection
          preloadMode={preloadMode}
          preloadSizeMb={preloadSizeMb}
          preloadPercent={preloadPercent}
          onChangePreloadPrefs={onChangePreloadPrefs}
        />
        <ContinueListeningSettingsSection
          prefs={continueListeningPrefs}
          recordCount={continueListeningCount}
          onChangePrefs={onChangeContinueListeningPrefs}
          onClearAll={onClearAllContinueListening}
        />
        <PluginSettings onChanged={saved} />
      </div>
    );
  return (
    <div className="engine-settings-stack engine-settings">
      <form
        className="settings-form"
        onChange={() => setMessage("")}
        onSubmit={async (event) => {
          event.preventDefault();
          setError("");
          setMessage("");
          setBusy(true);
          try {
            const payload = {
              ...config,
              global_client_cfg: Object.fromEntries(
                Object.entries(config.global_client_cfg).filter(([key]) =>
                  globalKeys.includes(key),
                ),
              ),
            };
            const result = await api<{
              source_errors?: Record<string, string>;
            }>("/engine/config", "PUT", payload);
            hydrate(await api<EngineConfig>("/engine/config"));
            await saved();
            const unavailable = Object.entries(result.source_errors || {});
            setMessage(
              unavailable.length
                ? `设置已保存，${unavailable.length} 个音源暂不可用，其他音源已生效。${unavailable.map(([name, hint]) => `${sources.find((s) => sourceEngineKey(s) === name)?.label || name}：${hint}`).join("；")}`
                : "全部设置已保存并生效",
            );
          } catch (e) {
            setError((e as Error).message);
          } finally {
            setBusy(false);
          }
        }}
      >
        <section className="settings-section settings-basics">
          <h2>基础设置</h2>
          <div className="field-row">
            <label className="field-sm">
              下载目录
              <input
                value={String(config.global_client_cfg.work_dir || "")}
                onChange={(e) => updateGlobal("work_dir", e.target.value)}
                placeholder="例如：待刮削 或 /music/待刮削"
                title="支持相对路径（如 待刮削）或挂载目录内路径（如 /music/待刮削），容器更新重启后会保留"
                required
              />
            </label>
            <label className="field-sm">
              目录组织
              <select
                aria-label="目录组织"
                value={config.download_layout}
                onChange={(e) =>
                  setConfig({ ...config, download_layout: e.target.value })
                }
              >
                {[
                  ["source", "按音源"],
                  ["artist", "按歌手"],
                  ["artist_album", "歌手 / 专辑"],
                  ["flat", "全部平铺"],
                ].map(([id, label]) => (
                  <option key={id} value={id}>
                    {label}
                  </option>
                ))}
              </select>
            </label>
            <label className="field-sm">
              歌词保存
              <select
                aria-label="歌词保存"
                value={config.lyrics_mode}
                onChange={(e) =>
                  setConfig({ ...config, lyrics_mode: e.target.value })
                }
              >
                {[
                  ["both", "LRC 文件与嵌入"],
                  ["lrc", "LRC 文件"],
                  ["embed", "嵌入音频"],
                  ["none", "不保存"],
                ].map(([id, label]) => (
                  <option key={id} value={id}>
                    {label}
                  </option>
                ))}
              </select>
            </label>
          </div>
          <div className="field-row">
            {[["search_size_per_source", "每个音源结果数", 1, 50]].map(
              ([key, label, min, max]) => (
                <label key={key} className="field-xs">
                  {label}
                  <input
                    type="number"
                    min={min}
                    max={max}
                    required
                    value={Number(config.global_client_cfg[key] ?? min)}
                    onChange={(e) =>
                      updateGlobal(String(key), Number(e.target.value))
                    }
                  />
                </label>
              ),
            )}
            <label className="field-xs">
              默认下载并发数
              <input
                type="number"
                min="1"
                max="4"
                required
                value={config.default_threads}
                onChange={(e) =>
                  setConfig({
                    ...config,
                    default_threads: Number(e.target.value),
                  })
                }
              />
            </label>
            <label className="field-xs">
              请求超时
              <span className="field-unit" aria-hidden="true">
                （秒）
              </span>
              <input
                type="number"
                min="0"
                max="300"
                required
                aria-label="请求超时"
                placeholder="0 不限"
                title="单位：秒，0 表示不限"
                value={config.request_timeout}
                onChange={(e) =>
                  setConfig({
                    ...config,
                    request_timeout: Number(e.target.value),
                  })
                }
              />
            </label>
          </div>
          <p className="setting-help">
            下载目录支持相对路径（如 待刮削）或挂载音乐根目录内路径（如
            /music/待刮削），容器更新重启后会保留生效。
          </p>
        </section>
        <section className="settings-section settings-proxy">
          <h2>项目代理</h2>
          <div className="field-row">
            <label className="field-lg">
              项目 HTTP / HTTPS 代理
              <input
                value={config.proxy_url}
                onChange={(e) =>
                  setConfig({ ...config, proxy_url: e.target.value })
                }
                placeholder="留空不使用代理"
              />
            </label>
            <label className="field-sm">
              音源代理作用范围
              <select
                aria-label="音源代理作用范围"
                value={config.proxy_scope}
                onChange={(e) =>
                  setConfig({ ...config, proxy_scope: e.target.value })
                }
              >
                <option value="none">音源不使用代理</option>
                <option value="all">全部音源</option>
                <option value="selected">仅指定音源</option>
              </select>
            </label>
          </div>
          {config.proxy_scope === "selected" && (
            <SourceDisclosure
              summary={`代理音源 · 已选 ${config.proxy_sources.length} 个`}
            >
              <SourceFilterBar
                sources={sources}
                selectedKeys={config.proxy_sources}
                query={proxyQuery}
                onQueryChange={setProxyQuery}
                category={effectiveProxyCategory}
                onCategoryChange={setProxyCategory}
                filteredSources={filteredProxySources}
                onSelectKeys={(next) =>
                  setConfig({ ...config, proxy_sources: next })
                }
                selectedLabel="已选代理"
                clearLabel="清空代理选择"
                disabled={busy}
                extraActions={
                  <button
                    type="button"
                    className="secondary"
                    disabled={busy}
                    onClick={() =>
                      setConfig({
                        ...config,
                        proxy_sources: selectOnlySourceKeys(
                          sources
                            .filter((source) => source.proxy_recommended)
                            .map((source) => sourceEngineKey(source)),
                        ),
                      })
                    }
                  >
                    选择推荐音源
                  </button>
                }
              />
              {filteredProxySources.length ? (
                <fieldset className="source-picker">
                  <legend>使用全局代理的音源</legend>
                  {filteredProxySources.map((source) => {
                    const name = sourceEngineKey(source);
                    const pluginOrigin = isPluginSource(source);
                    return (
                      <label className="check-label" key={source.id}>
                        <input
                          type="checkbox"
                          checked={config.proxy_sources.includes(name)}
                          onChange={(e) =>
                            setConfig({
                              ...config,
                              proxy_sources: e.target.checked
                                ? selectOnlySourceKeys([
                                    ...config.proxy_sources,
                                    name,
                                  ])
                                : config.proxy_sources.filter(
                                    (v) => v !== name,
                                  ),
                            })
                          }
                        />
                        <span>{source.label}</span>
                        <small
                          className={`origin-badge ${pluginOrigin ? "is-plugin" : "is-builtin"}`}
                        >
                          {pluginOrigin ? "自定义插件" : "内置开放源"}
                        </small>
                        {source.proxy_recommended && <small>推荐代理</small>}
                      </label>
                    );
                  })}
                </fieldset>
              ) : (
                <div className="source-filter-empty" role="status">
                  <Search aria-hidden="true" />
                  <div>
                    <strong>没有符合筛选条件的代理音源</strong>
                    <p>可以清空搜索词或切换分类，查看全部可用音源。</p>
                  </div>
                  <button
                    type="button"
                    className="secondary"
                    onClick={() => {
                      setProxyQuery("");
                      setProxyCategory(SOURCE_FILTER_ALL);
                    }}
                  >
                    重置筛选
                  </button>
                </div>
              )}
            </SourceDisclosure>
          )}
        </section>
        <section className="settings-section settings-sources">
          <h2>全部音源与账号设置</h2>
          <SourceDisclosure
            summary={`搜索音源与账号 · 已选 ${config.music_sources.length} / ${sources.length} 个`}
          >
            <SourceFilterBar
              sources={sources}
              selectedKeys={config.music_sources}
              query={sourceQuery}
              onQueryChange={setSourceQuery}
              category={effectiveSourceCategory}
              onCategoryChange={setSourceCategory}
              filteredSources={filteredMusicSources}
              onSelectKeys={(next) =>
                setConfig({ ...config, music_sources: next })
              }
              selectedLabel="已启用"
              disabled={busy}
            />
            {filteredMusicSources.length ? (
              <div className="source-settings-grid">
                {filteredMusicSources.map((source) => {
                  const name = sourceEngineKey(source);
                  const pluginOrigin = isPluginSource(source);
                  return (
                    <details key={source.id} className="source-setting">
                      <summary>
                        <span className="source-setting-heading">
                          <span>{source.label}</span>
                          <span
                            className={`origin-badge ${pluginOrigin ? "is-plugin" : "is-builtin"}`}
                          >
                            {pluginOrigin ? "自定义插件" : "内置开放源"}
                          </span>
                          {source.category && (
                            <span className="origin-badge">
                              {source.category}
                            </span>
                          )}
                          {pluginOrigin && source.version && (
                            <span className="origin-badge">
                              v{source.version}
                            </span>
                          )}
                        </span>
                        <label
                          className="check-label"
                          onClick={(e) => e.stopPropagation()}
                        >
                          <input
                            type="checkbox"
                            aria-label={`启用 ${source.label}`}
                            checked={config.music_sources.includes(name)}
                            onChange={(e) =>
                              setConfig({
                                ...config,
                                music_sources: e.target.checked
                                  ? selectOnlySourceKeys([
                                      ...config.music_sources,
                                      name,
                                    ])
                                  : config.music_sources.filter(
                                      (v) => v !== name,
                                    ),
                              })
                            }
                          />
                        </label>
                      </summary>
                      {source.description && (
                        <p className="setting-help">{source.description}</p>
                      )}
                      {source.capability?.note && (
                        <p className="setting-help" role="status">
                          {source.capability.note}
                        </p>
                      )}
                      {source.init_error && (
                        <p className="setting-help" role="status">
                          暂不可用：{source.init_error}。补全配置后再次保存。
                        </p>
                      )}
                      {pluginOrigin && (
                        <p className="setting-help">
                          此音源由自定义 JS
                          插件提供，插件专属参数与内网白名单请在下方「自定义 JS
                          音源插件」面板配置。
                        </p>
                      )}
                      <label className="field-xl">
                        Cookie / API Key
                        <textarea
                          aria-label="Cookie"
                          spellCheck={false}
                          autoComplete="off"
                          value={cookieText(config.cookies[name])}
                          onChange={(e) =>
                            setConfig({
                              ...config,
                              cookies: {
                                ...config.cookies,
                                [name]: e.target.value,
                              },
                            })
                          }
                          placeholder="未配置；如 Jamendo 可填写 client_id=你的应用ID"
                        />
                      </label>
                      <div className="field-row">
                        <label className="field-sm">
                          音源代理
                          <select
                            aria-label="音源代理"
                            value={
                              config.proxy_scope === "all" ||
                              (config.proxy_scope === "selected" &&
                                config.proxy_sources.includes(name))
                                ? "project"
                                : "direct"
                            }
                            onChange={(e) => {
                              const selected =
                                config.proxy_scope === "all"
                                  ? sources.map((s) => sourceEngineKey(s))
                                  : config.proxy_scope === "selected"
                                    ? config.proxy_sources
                                    : [];
                              setConfig({
                                ...config,
                                proxy_scope: "selected",
                                proxy_sources:
                                  e.target.value === "project"
                                    ? [...new Set([...selected, name])]
                                    : selected.filter((v) => v !== name),
                              });
                            }}
                          >
                            <option value="direct">不使用代理</option>
                            <option value="project">使用项目代理</option>
                          </select>
                        </label>
                      </div>
                    </details>
                  );
                })}
              </div>
            ) : (
              <div className="source-filter-empty" role="status">
                <Search aria-hidden="true" />
                <div>
                  <strong>没有符合筛选条件的音源</strong>
                  <p>可以清空搜索词或切换分类，查看全部可用音源。</p>
                </div>
                <button
                  type="button"
                  className="secondary"
                  onClick={() => {
                    setSourceQuery("");
                    setSourceCategory(SOURCE_FILTER_ALL);
                  }}
                >
                  重置筛选
                </button>
              </div>
            )}
          </SourceDisclosure>
        </section>
        <div className="settings-save settings-sticky-bar">
          <button
            className="primary"
            disabled={busy || !config.music_sources.length}
          >
            <Check />
            {busy ? "正在保存…" : "保存设置"}
          </button>
          {error && <p role="alert">{error}</p>}
          {message && <p role="status">{message}</p>}
          {!config.music_sources.length && (
            <p role="status">请选择至少一个音源后保存。</p>
          )}
        </div>
      </form>
      <PreloadSettingsSection
        preloadMode={preloadMode}
        preloadSizeMb={preloadSizeMb}
        preloadPercent={preloadPercent}
        onChangePreloadPrefs={onChangePreloadPrefs}
      />
      <ContinueListeningSettingsSection
        prefs={continueListeningPrefs}
        recordCount={continueListeningCount}
        onChangePrefs={onChangeContinueListeningPrefs}
        onClearAll={onClearAllContinueListening}
      />
      <PluginSettings onChanged={saved} />
    </div>
  );
}
