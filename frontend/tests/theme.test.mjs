import test from "node:test";
import assert from "node:assert/strict";
import {
  DEFAULT_APPEARANCE,
  DEFAULT_GLASS_OPACITY,
  GLASS_OPACITY_MAX,
  GLASS_OPACITY_MIN,
  GLASS_OPACITY_PRESETS,
  THEME_PRESETS,
  applyAppearanceToDOM,
  isLiquidGlassPreset,
  loadInitialAppearance,
  resolveAppearanceTokens,
  sanitizeGlassOpacity,
} from "../src/theme-presets.ts";
import {
  parseAppearancePreferences,
  toAppearancePreferences,
} from "../src/preferences.ts";
import { playbackClock } from "../src/playback-clock.ts";

test("theme presets cover 5 light and 5 dark themes with valid hex previews", () => {
  const lights = THEME_PRESETS.filter((p) => p.scheme === "light");
  const darks = THEME_PRESETS.filter((p) => p.scheme === "dark");
  assert.equal(lights.length, 5);
  assert.equal(darks.length, 5);
  for (const preset of THEME_PRESETS) {
    for (const color of Object.values(preset.preview)) {
      assert.match(color, /^#[0-9a-fA-F]{6}$/);
    }
  }

  const liquidGlass = THEME_PRESETS.find((p) => p.id === "liquid-glass");
  assert.deepEqual(liquidGlass, {
    id: "liquid-glass",
    name: "液态琉璃",
    subtitle: "澄澈水光 · 镜面折射",
    scheme: "light",
    preview: {
      bg: "#e9f2fb",
      surface: "#f7fbff",
      accent: "#0071e3",
      ink: "#0b1628",
    },
    material: "liquid-glass",
  });

  const liquidDark = THEME_PRESETS.find((p) => p.id === "liquid-dark");
  assert.deepEqual(liquidDark, {
    id: "liquid-dark",
    name: "暗夜琉璃",
    subtitle: "深海晶透 · 冰银折光",
    scheme: "dark",
    preview: {
      bg: "#07101f",
      surface: "#10203a",
      accent: "#38bdf8",
      ink: "#f4f8ff",
    },
    material: "liquid-glass",
  });

  assert.equal(isLiquidGlassPreset("liquid-glass"), true);
  assert.equal(isLiquidGlassPreset("liquid-dark"), true);
  assert.equal(isLiquidGlassPreset("pure-light"), false);
  assert.equal(isLiquidGlassPreset("obsidian"), false);
  assert.equal(isLiquidGlassPreset("unknown"), false);
});

test("resolveAppearanceTokens maps system/light/dark modes to bound presets", () => {
  const custom = {
    ...DEFAULT_APPEARANCE,
    lightPreset: "liquid-glass",
    darkPreset: "liquid-dark",
  };
  assert.deepEqual(resolveAppearanceTokens(custom, false), {
    resolvedScheme: "light",
    activePreset: "liquid-glass",
  });
  assert.deepEqual(resolveAppearanceTokens(custom, true), {
    resolvedScheme: "dark",
    activePreset: "liquid-dark",
  });
  assert.deepEqual(
    resolveAppearanceTokens({ ...custom, mode: "dark" }, false),
    {
      resolvedScheme: "dark",
      activePreset: "liquid-dark",
    },
  );
  assert.deepEqual(
    resolveAppearanceTokens({ ...custom, mode: "light" }, true),
    {
      resolvedScheme: "light",
      activePreset: "liquid-glass",
    },
  );
});

test("loadInitialAppearance restores liquid-glass presets and rejects mismatched schemes", () => {
  const prevStorage = globalThis.localStorage;
  const store = new Map([
    ["melokeep-theme", "dark"],
    [
      "melokeep-appearance",
      JSON.stringify({
        lightPreset: "liquid-glass",
        darkPreset: "liquid-dark",
        customAccent: "#0071e3",
        ambientGlow: false,
        density: "compact",
        glassOpacity: 0.86,
      }),
    ],
  ]);
  globalThis.localStorage = {
    getItem: (key) => store.get(key) ?? null,
    setItem: (key, val) => store.set(key, String(val)),
  };
  try {
    assert.deepEqual(loadInitialAppearance(), {
      mode: "dark",
      lightPreset: "liquid-glass",
      darkPreset: "liquid-dark",
      customAccent: "#0071e3",
      ambientGlow: false,
      density: "compact",
      glassOpacity: 0.86,
    });

    store.set(
      "melokeep-appearance",
      JSON.stringify({
        lightPreset: "liquid-dark",
        darkPreset: "liquid-glass",
        glassOpacity: 1.5,
      }),
    );
    const sanitized = loadInitialAppearance();
    assert.equal(sanitized.lightPreset, DEFAULT_APPEARANCE.lightPreset);
    assert.equal(sanitized.darkPreset, DEFAULT_APPEARANCE.darkPreset);
    assert.equal(sanitized.glassOpacity, GLASS_OPACITY_MAX);
  } finally {
    globalThis.localStorage = prevStorage;
  }
});

test("sanitizeGlassOpacity clamps, rounds, and falls back safely", () => {
  assert.equal(DEFAULT_GLASS_OPACITY, 0.7);
  assert.equal(GLASS_OPACITY_PRESETS.length, 3);
  assert.equal(sanitizeGlassOpacity(0.1), GLASS_OPACITY_MIN);
  assert.equal(sanitizeGlassOpacity(1.5), GLASS_OPACITY_MAX);
  assert.equal(sanitizeGlassOpacity(0.556), 0.56);
  assert.equal(sanitizeGlassOpacity(0.86), 0.86);
  assert.equal(sanitizeGlassOpacity(Number.NaN), DEFAULT_GLASS_OPACITY);
  assert.equal(sanitizeGlassOpacity(null), DEFAULT_GLASS_OPACITY);
  assert.equal(sanitizeGlassOpacity(""), DEFAULT_GLASS_OPACITY);
});

test("applyAppearanceToDOM writes dataset attributes, contrast-safe accent, and glass opacity tokens", () => {
  const prevDocument = globalThis.document;
  const props = new Map();
  const root = {
    dataset: {},
    style: {
      setProperty: (key, value) => props.set(key, value),
      removeProperty: (key) => props.delete(key),
    },
  };
  globalThis.document = { documentElement: root };
  try {
    applyAppearanceToDOM(
      {
        ...DEFAULT_APPEARANCE,
        mode: "light",
        lightPreset: "liquid-glass",
        darkPreset: "liquid-dark",
        customAccent: "",
        ambientGlow: true,
        density: "modern",
        glassOpacity: 0.7,
      },
      true,
    );
    assert.deepEqual(root.dataset, {
      theme: "light",
      preset: "liquid-glass",
      density: "modern",
      ambient: "on",
    });
    assert.equal(props.get("--lg-opacity"), "0.7");
    assert.equal(props.get("--lg-opacity-strong"), "0.86");
    assert.equal(props.get("--lg-opacity-subtle"), "0.56");
    assert.equal(props.get("--lg-opacity-header"), "0.76");
    assert.equal(props.get("--lg-opacity-player"), "0.8");
    assert.equal(props.has("--accent"), false);

    applyAppearanceToDOM(
      {
        ...DEFAULT_APPEARANCE,
        mode: "dark",
        lightPreset: "liquid-glass",
        darkPreset: "liquid-dark",
        customAccent: "#10b981",
        ambientGlow: false,
        density: "compact",
        glassOpacity: 0.5,
      },
      false,
    );
    assert.deepEqual(root.dataset, {
      theme: "dark",
      preset: "liquid-dark",
      density: "compact",
      ambient: "off",
    });
    assert.equal(props.get("--accent"), "#10b981");
    assert.equal(props.get("--on-accent"), "#071324");
    assert.match(props.get("--soft") ?? "", /^color-mix\(/);
    assert.equal(props.get("--lg-opacity"), "0.5");
    assert.equal(props.get("--lg-opacity-strong"), "0.66");
    assert.equal(props.get("--lg-opacity-subtle"), "0.36");
    assert.equal(props.get("--lg-opacity-header"), "0.56");
    assert.equal(props.get("--lg-opacity-player"), "0.6");

    applyAppearanceToDOM(
      {
        ...DEFAULT_APPEARANCE,
        mode: "dark",
        darkPreset: "liquid-dark",
        customAccent: "#2563eb",
      },
      true,
    );
    assert.equal(props.get("--accent"), "#2563eb");
    assert.equal(props.get("--on-accent"), "#ffffff");

    applyAppearanceToDOM(
      {
        ...DEFAULT_APPEARANCE,
        mode: "light",
        lightPreset: "pure-light",
        darkPreset: "obsidian",
        customAccent: "",
      },
      false,
    );
    assert.equal(props.has("--accent"), false);
    assert.equal(props.has("--on-accent"), false);
    assert.equal(props.has("--lg-opacity"), false);
    assert.equal(props.has("--lg-opacity-strong"), false);
    assert.equal(props.has("--lg-opacity-subtle"), false);
    assert.equal(props.has("--lg-opacity-header"), false);
    assert.equal(props.has("--lg-opacity-player"), false);
  } finally {
    globalThis.document = prevDocument;
  }
});

test("appearance preferences round-trip preserves liquid-glass, liquid-dark, and glassOpacity bounds", () => {
  const state = {
    mode: "system",
    lightPreset: "liquid-glass",
    darkPreset: "liquid-dark",
    customAccent: "#38bdf8",
    ambientGlow: true,
    density: "compact",
    glassOpacity: 0.86,
  };
  const dto = toAppearancePreferences(state);
  assert.equal(dto.glass_opacity, 0.86);
  assert.deepEqual(parseAppearancePreferences(dto), state);

  const invalid = parseAppearancePreferences({
    mode: "light",
    light_preset: "liquid-dark",
    dark_preset: "liquid-glass",
    glass_opacity: 0.1,
  });
  assert.equal(invalid.lightPreset, DEFAULT_APPEARANCE.lightPreset);
  assert.equal(invalid.darkPreset, DEFAULT_APPEARANCE.darkPreset);
  assert.equal(invalid.glassOpacity, GLASS_OPACITY_MIN);

  const high = parseAppearancePreferences({
    glass_opacity: 1.4,
  });
  assert.equal(high.glassOpacity, GLASS_OPACITY_MAX);
});

test("playbackClock throttles sub-50ms jitter and resets cleanly on zero", () => {
  let calls = 0;
  const unsub = playbackClock.subscribe(() => {
    calls += 1;
  });
  playbackClock.set(0);
  const startCalls = calls;
  playbackClock.set(1.0);
  assert.equal(playbackClock.get(), 1.0);
  assert.equal(calls, startCalls + 1);

  playbackClock.set(1.02);
  assert.equal(playbackClock.get(), 1.0);
  assert.equal(calls, startCalls + 1);

  playbackClock.set(1.2);
  assert.equal(playbackClock.get(), 1.2);
  assert.equal(calls, startCalls + 2);

  playbackClock.set(0);
  assert.equal(playbackClock.get(), 0);
  assert.equal(calls, startCalls + 3);
  unsub();
});
