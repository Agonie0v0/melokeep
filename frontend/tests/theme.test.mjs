import test from "node:test";
import assert from "node:assert/strict";
import {
  DEFAULT_APPEARANCE,
  THEME_PRESETS,
  applyAppearanceToDOM,
  isLiquidGlassPreset,
  loadInitialAppearance,
  resolveAppearanceTokens,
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
    });

    store.set(
      "melokeep-appearance",
      JSON.stringify({
        lightPreset: "liquid-dark",
        darkPreset: "liquid-glass",
      }),
    );
    const sanitized = loadInitialAppearance();
    assert.equal(sanitized.lightPreset, DEFAULT_APPEARANCE.lightPreset);
    assert.equal(sanitized.darkPreset, DEFAULT_APPEARANCE.darkPreset);
  } finally {
    globalThis.localStorage = prevStorage;
  }
});

test("applyAppearanceToDOM writes dataset attributes and contrast-safe accent tokens", () => {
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
      },
      true,
    );
    assert.deepEqual(root.dataset, {
      theme: "light",
      preset: "liquid-glass",
      density: "modern",
      ambient: "on",
    });
    assert.equal(props.size, 0);

    applyAppearanceToDOM(
      {
        ...DEFAULT_APPEARANCE,
        mode: "dark",
        lightPreset: "liquid-glass",
        darkPreset: "liquid-dark",
        customAccent: "#10b981",
        ambientGlow: false,
        density: "compact",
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
        mode: "dark",
        darkPreset: "liquid-dark",
        customAccent: "",
      },
      true,
    );
    assert.equal(props.has("--accent"), false);
    assert.equal(props.has("--on-accent"), false);
  } finally {
    globalThis.document = prevDocument;
  }
});

test("appearance preferences round-trip preserves liquid-glass and liquid-dark", () => {
  const state = {
    mode: "system",
    lightPreset: "liquid-glass",
    darkPreset: "liquid-dark",
    customAccent: "#38bdf8",
    ambientGlow: true,
    density: "compact",
  };
  const dto = toAppearancePreferences(state);
  assert.deepEqual(parseAppearancePreferences(dto), state);

  const invalid = parseAppearancePreferences({
    mode: "light",
    light_preset: "liquid-dark",
    dark_preset: "liquid-glass",
  });
  assert.equal(invalid.lightPreset, DEFAULT_APPEARANCE.lightPreset);
  assert.equal(invalid.darkPreset, DEFAULT_APPEARANCE.darkPreset);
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
