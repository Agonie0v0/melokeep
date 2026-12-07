import { useRef } from "react";
import { Check, Monitor, Moon, RotateCcw, Sparkles, Sun } from "lucide-react";
import {
  ACCENT_SWATCHES,
  GLASS_OPACITY_MAX,
  GLASS_OPACITY_MIN,
  GLASS_OPACITY_PRESETS,
  THEME_PRESETS,
  isLiquidGlassPreset,
  type AppearanceController,
} from "./theme";

const modes = [
  ["system", "跟随系统", Monitor],
  ["light", "浅色", Sun],
  ["dark", "深色", Moon],
] as const;

export function ThemePicker({
  controller,
  openMore,
}: {
  controller: AppearanceController;
  openMore?: () => void;
}) {
  const menu = useRef<HTMLDivElement>(null);
  const {
    appearance,
    activePreset,
    setMode,
    selectPreset,
    setCustomAccent,
    setAmbientGlow,
    setDensity,
    setGlassOpacity,
    resetAppearance,
  } = controller;
  const Icon = modes.find(([value]) => value === appearance.mode)![2];
  const isLiquid = isLiquidGlassPreset(activePreset);
  const opacityPct = Math.round(appearance.glassOpacity * 100);
  const sliderPct =
    ((appearance.glassOpacity - GLASS_OPACITY_MIN) /
      (GLASS_OPACITY_MAX - GLASS_OPACITY_MIN)) *
    100;

  return (
    <>
      <button
        type="button"
        className="icon-button theme-toggle"
        aria-label="切换主题"
        title="切换主题与外观"
        popoverTarget="theme-picker"
      >
        <Icon aria-hidden="true" />
      </button>
      <div ref={menu} id="theme-picker" popover="auto" className="theme-picker">
        <div className="theme-picker-section">
          <div className="theme-picker-title">外观模式</div>
          <div role="group" aria-label="界面主题" className="theme-mode-group">
            {modes.map(([value, label, OptionIcon]) => (
              <button
                key={value}
                type="button"
                aria-pressed={appearance.mode === value}
                onClick={() => {
                  setMode(value);
                  menu.current?.hidePopover();
                }}
              >
                <OptionIcon aria-hidden="true" />
                <span>{label}</span>
                {appearance.mode === value && <Check aria-hidden="true" />}
              </button>
            ))}
          </div>
        </div>

        <div className="theme-picker-section">
          <div className="theme-picker-title-row">
            <span className="theme-picker-title">精选色板</span>
            <button
              type="button"
              className="theme-reset-mini"
              title="恢复默认外观"
              onClick={resetAppearance}
            >
              <RotateCcw aria-hidden="true" />
              重置
            </button>
          </div>
          <div
            role="group"
            aria-label="主题色板"
            className="theme-preset-mini-grid"
          >
            {THEME_PRESETS.map((preset) => {
              const selected = activePreset === preset.id;
              return (
                <button
                  key={preset.id}
                  type="button"
                  className={`theme-swatch-card ${selected ? "active" : ""}`}
                  aria-pressed={selected}
                  title={`${preset.name}（${preset.subtitle}）`}
                  onClick={() => selectPreset(preset.id)}
                >
                  <span
                    className="theme-swatch-preview"
                    data-material={preset.material}
                    style={{
                      background: preset.preview.bg,
                      borderColor: preset.preview.accent,
                    }}
                  >
                    <i
                      style={{ background: preset.preview.surface }}
                      aria-hidden="true"
                    />
                    <em
                      style={{ background: preset.preview.accent }}
                      aria-hidden="true"
                    />
                  </span>
                  <span className="theme-swatch-name">{preset.name}</span>
                </button>
              );
            })}
          </div>
        </div>

        <div className="theme-picker-section">
          <div className="theme-picker-title-row">
            <span className="theme-picker-title">主题强调色</span>
            {appearance.customAccent && (
              <button
                type="button"
                className="theme-reset-mini"
                onClick={() => setCustomAccent("")}
              >
                跟随色板
              </button>
            )}
          </div>
          <div className="accent-swatch-row">
            {ACCENT_SWATCHES.map((sw) => (
              <button
                key={sw.color}
                type="button"
                className={`accent-dot ${appearance.customAccent.toLowerCase() === sw.color.toLowerCase() ? "active" : ""}`}
                style={{ backgroundColor: sw.color }}
                aria-label={`强调色 ${sw.label}`}
                title={sw.label}
                onClick={() => setCustomAccent(sw.color)}
              />
            ))}
            <label
              className={`accent-custom-pick ${
                appearance.customAccent &&
                !ACCENT_SWATCHES.some(
                  (sw) =>
                    sw.color.toLowerCase() ===
                    appearance.customAccent.toLowerCase(),
                )
                  ? "active"
                  : ""
              }`}
              title="自定义强调色"
            >
              <input
                type="color"
                aria-label="自定义强调色"
                value={
                  appearance.customAccent ||
                  THEME_PRESETS.find((p) => p.id === activePreset)?.preview
                    .accent ||
                  "#2563eb"
                }
                onChange={(e) => setCustomAccent(e.target.value)}
              />
              <span>自定义</span>
            </label>
          </div>
        </div>

        {isLiquid && (
          <div className="theme-picker-section theme-glass-opacity-section">
            <div className="theme-picker-title-row">
              <span className="theme-picker-title">玻璃透明度</span>
              <span className="theme-glass-opacity-val">{opacityPct}%</span>
            </div>
            <div
              className="theme-glass-opacity-slider"
              style={
                {
                  "--lg-range-pct": `${sliderPct.toFixed(1)}%`,
                } as React.CSSProperties
              }
            >
              <input
                type="range"
                min={Math.round(GLASS_OPACITY_MIN * 100)}
                max={Math.round(GLASS_OPACITY_MAX * 100)}
                step={1}
                aria-label="玻璃透明度"
                value={opacityPct}
                onChange={(e) => setGlassOpacity(Number(e.target.value) / 100)}
              />
            </div>
            <div className="theme-glass-opacity-scale" aria-hidden="true">
              <span>更通透</span>
              <span>更实体</span>
            </div>
            <div
              className="theme-glass-opacity-presets"
              role="group"
              aria-label="玻璃透明度预设"
            >
              {GLASS_OPACITY_PRESETS.map((preset) => {
                const active =
                  Math.abs(appearance.glassOpacity - preset.value) < 0.005;
                return (
                  <button
                    key={preset.label}
                    type="button"
                    className={`theme-glass-preset-btn ${active ? "active" : ""}`}
                    aria-pressed={active}
                    title={`${preset.label}（${Math.round(preset.value * 100)}%）`}
                    onClick={() =>
                      setGlassOpacity(preset.value, { immediate: true })
                    }
                  >
                    {preset.label}
                  </button>
                );
              })}
            </div>
          </div>
        )}

        <div className="theme-picker-section theme-picker-toggles">
          <button
            type="button"
            className="theme-toggle-pill"
            aria-pressed={appearance.ambientGlow}
            title={
              appearance.ambientGlow
                ? "动态封面流光：已开启"
                : "动态封面流光：已关闭"
            }
            onClick={() => setAmbientGlow(!appearance.ambientGlow)}
          >
            <Sparkles aria-hidden="true" />
            <span className="theme-toggle-label">动态封面流光</span>
            <span className="theme-switch-track" aria-hidden="true">
              <span className="theme-switch-thumb" />
            </span>
          </button>
          <div className="theme-density-row">
            <span className="theme-density-label">界面密度</span>
            <div
              className="theme-density-switch"
              role="group"
              aria-label="界面密度"
            >
              <button
                type="button"
                aria-pressed={appearance.density === "modern"}
                onClick={() => setDensity("modern")}
              >
                标准
              </button>
              <button
                type="button"
                aria-pressed={appearance.density === "compact"}
                onClick={() => setDensity("compact")}
              >
                紧凑
              </button>
            </div>
          </div>
        </div>

        {openMore && (
          <button
            type="button"
            className="theme-picker-more"
            onClick={() => {
              menu.current?.hidePopover();
              openMore();
            }}
          >
            打开完整外观设置…
          </button>
        )}
      </div>
    </>
  );
}
