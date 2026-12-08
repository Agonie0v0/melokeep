import test from "node:test";
import assert from "node:assert/strict";
import {
  DEFAULT_PLAYER_PREFS,
  DEFAULT_PLAYBACK_RATE,
  DEFAULT_PRELOAD_MODE,
  DEFAULT_PRELOAD_PERCENT,
  DEFAULT_PRELOAD_SIZE_MB,
  LARGE_LYRICS_FONT_SIZE,
  LYRICS_ACTIVE_COLOR_PRESETS,
  PLAYBACK_RATE_MAX,
  PLAYBACK_RATE_MIN,
  PLAYBACK_RATE_STEP,
  PRELOAD_PERCENT_MAX,
  PRELOAD_PERCENT_MIN,
  PRELOAD_SIZE_MB_MAX,
  PRELOAD_SIZE_MB_MIN,
  formatPlaybackRate,
  loadInitialPlayerPrefs,
  normalizePlayerPrefs,
  parsePlayerPreferences,
  playerPrefsFromDTO,
  playerPrefsToDTO,
  sanitizeLocalPlayer,
  sanitizeLyricsActiveColor,
  sanitizeLyricsAlign,
  sanitizeLyricsFontSize,
  sanitizeLyricsInactiveOpacity,
  sanitizePlaybackRate,
  sanitizePreloadMode,
  sanitizePreloadPercent,
  sanitizePreloadSizeMb,
  saveLocalPlayerPrefs,
  toPlayerPreferences,
} from "../src/preferences.ts";

test("player preferences defaults and lyric color presets match specification", () => {
  assert.equal(DEFAULT_PLAYER_PREFS.lyricsFontSize, 24);
  assert.equal(DEFAULT_PLAYER_PREFS.lyricsActiveColor, "");
  assert.equal(DEFAULT_PLAYER_PREFS.lyricsInactiveOpacity, 0.45);
  assert.equal(DEFAULT_PLAYER_PREFS.lyricsAlign, "center");
  assert.equal(DEFAULT_PLAYER_PREFS.playbackRate, 1);
  assert.equal(DEFAULT_PLAYER_PREFS.continueListeningEnabled, true);
  assert.equal(DEFAULT_PLAYER_PREFS.resumeMinDurationSec, 600);
  assert.equal(DEFAULT_PLAYER_PREFS.lastActiveResumeMinDurationSec, 600);
  assert.equal(DEFAULT_PLAYER_PREFS.continueListeningShowEntry, true);
  assert.equal(DEFAULT_PLAYER_PREFS.continueListeningAutoResume, true);
  assert.equal(DEFAULT_PLAYER_PREFS.continueListeningRecordOnSkip, false);
  assert.equal(DEFAULT_PLAYER_PREFS.continueListeningMinPositionSec, 30);
  assert.equal(DEFAULT_PLAYER_PREFS.preloadMode, "auto");
  assert.equal(DEFAULT_PLAYER_PREFS.preloadSizeMb, 20);
  assert.equal(DEFAULT_PLAYER_PREFS.preloadPercent, 30);
  assert.equal(DEFAULT_PRELOAD_MODE, "auto");
  assert.equal(DEFAULT_PRELOAD_SIZE_MB, 20);
  assert.equal(PRELOAD_SIZE_MB_MIN, 1);
  assert.equal(PRELOAD_SIZE_MB_MAX, 500);
  assert.equal(DEFAULT_PRELOAD_PERCENT, 30);
  assert.equal(PRELOAD_PERCENT_MIN, 5);
  assert.equal(PRELOAD_PERCENT_MAX, 100);
  assert.equal(DEFAULT_PLAYBACK_RATE, 1);
  assert.equal(PLAYBACK_RATE_MIN, 0.5);
  assert.equal(PLAYBACK_RATE_MAX, 3);
  assert.equal(PLAYBACK_RATE_STEP, 0.05);
  assert.deepEqual(
    LYRICS_ACTIVE_COLOR_PRESETS.map((p) => p.color),
    ["", "#FFFFFF", "#F59E0B", "#38BDF8", "#34D399", "#FB7185"],
  );
});

test("lyric style sanitizers clamp, trim, and reject invalid values", () => {
  assert.equal(sanitizeLyricsFontSize(10), 14);
  assert.equal(sanitizeLyricsFontSize(40), 32);
  assert.equal(sanitizeLyricsFontSize(22.6), 23);
  assert.equal(sanitizeLyricsFontSize(""), 24);
  assert.equal(sanitizeLyricsFontSize(NaN, 20), 20);
  assert.equal(sanitizeLyricsFontSize(true), 24);

  assert.equal(sanitizeLyricsActiveColor(""), "");
  assert.equal(sanitizeLyricsActiveColor("   "), "");
  assert.equal(sanitizeLyricsActiveColor("  #38bdf8  "), "#38bdf8");
  assert.equal(sanitizeLyricsActiveColor("red", "#FFFFFF"), "#FFFFFF");
  assert.equal(sanitizeLyricsActiveColor("#123", ""), "");
  assert.equal(sanitizeLyricsActiveColor("javascript:1", ""), "");

  assert.equal(sanitizeLyricsInactiveOpacity(0.05), 0.2);
  assert.equal(sanitizeLyricsInactiveOpacity(1.2), 0.9);
  assert.equal(sanitizeLyricsInactiveOpacity(0.300000004), 0.3);
  assert.equal(sanitizeLyricsInactiveOpacity("", 0.5), 0.5);
  assert.equal(sanitizeLyricsInactiveOpacity(null, 0.45), 0.45);

  assert.equal(sanitizeLyricsAlign("left"), "left");
  assert.equal(sanitizeLyricsAlign("center"), "center");
  assert.equal(sanitizeLyricsAlign("right"), "center");
  assert.equal(sanitizeLyricsAlign(undefined, "left"), "left");
});

test("parsePlayerPreferences and toPlayerPreferences handle DTO round-trip and legacy large_lyrics", () => {
  const legacyOnly = parsePlayerPreferences({
    volume: 0.8,
    large_lyrics: true,
  });
  assert.equal(legacyOnly.volume, 0.8);
  assert.equal(legacyOnly.largeLyrics, true);
  assert.equal(legacyOnly.lyricsFontSize, LARGE_LYRICS_FONT_SIZE);

  const customized = parsePlayerPreferences({
    volume: 0.5,
    shuffle: true,
    repeat: false,
    follow_lyrics: false,
    lyrics_font_size: 30,
    lyrics_active_color: " #F59E0B ",
    lyrics_inactive_opacity: 0.72,
    lyrics_align: "left",
  });
  assert.deepEqual(customized, {
    volume: 0.5,
    shuffle: true,
    repeat: false,
    playbackRate: 1,
    continueListeningEnabled: true,
    resumeMinDurationSec: 600,
    lastActiveResumeMinDurationSec: 600,
    continueListeningShowEntry: true,
    continueListeningAutoResume: true,
    continueListeningRecordOnSkip: false,
    continueListeningMinPositionSec: 30,
    follow: false,
    largeLyrics: true,
    lyricsFontSize: 30,
    lyricsActiveColor: "#F59E0B",
    lyricsInactiveOpacity: 0.72,
    lyricsAlign: "left",
    preloadMode: "auto",
    preloadSizeMb: 20,
    preloadPercent: 30,
  });

  assert.deepEqual(toPlayerPreferences(customized), {
    volume: 0.5,
    shuffle: true,
    repeat: false,
    playback_rate: 1,
    resume_min_duration_sec: 600,
    continue_listening_enabled: true,
    continue_listening_show_entry: true,
    continue_listening_auto_resume: true,
    continue_listening_record_on_skip: false,
    continue_listening_min_position_sec: 30,
    follow_lyrics: false,
    large_lyrics: true,
    lyrics_font_size: 30,
    lyrics_active_color: "#F59E0B",
    lyrics_inactive_opacity: 0.72,
    lyrics_align: "left",
    preload_mode: "auto",
    preload_size_mb: 20,
    preload_percent: 30,
  });

  const customSpeed = parsePlayerPreferences({
    volume: 0.5,
    shuffle: true,
    repeat: false,
    playback_rate: 1.75,
    resume_min_duration_sec: 300,
    continue_listening_enabled: true,
    continue_listening_show_entry: false,
    continue_listening_auto_resume: false,
    continue_listening_record_on_skip: true,
    continue_listening_min_position_sec: 60,
    follow_lyrics: false,
    lyrics_font_size: 30,
    lyrics_active_color: " #F59E0B ",
    lyrics_inactive_opacity: 0.72,
    lyrics_align: "left",
    preload_mode: "fixed_mb",
    preload_size_mb: 64,
    preload_percent: 45,
  });
  assert.deepEqual(customSpeed, {
    volume: 0.5,
    shuffle: true,
    repeat: false,
    playbackRate: 1.75,
    continueListeningEnabled: true,
    resumeMinDurationSec: 300,
    lastActiveResumeMinDurationSec: 300,
    continueListeningShowEntry: false,
    continueListeningAutoResume: false,
    continueListeningRecordOnSkip: true,
    continueListeningMinPositionSec: 60,
    follow: false,
    largeLyrics: true,
    lyricsFontSize: 30,
    lyricsActiveColor: "#F59E0B",
    lyricsInactiveOpacity: 0.72,
    lyricsAlign: "left",
    preloadMode: "fixed_mb",
    preloadSizeMb: 64,
    preloadPercent: 45,
  });
  assert.deepEqual(toPlayerPreferences(customSpeed), {
    volume: 0.5,
    shuffle: true,
    repeat: false,
    playback_rate: 1.75,
    resume_min_duration_sec: 300,
    continue_listening_enabled: true,
    continue_listening_show_entry: false,
    continue_listening_auto_resume: false,
    continue_listening_record_on_skip: true,
    continue_listening_min_position_sec: 60,
    follow_lyrics: false,
    large_lyrics: true,
    lyrics_font_size: 30,
    lyrics_active_color: "#F59E0B",
    lyrics_inactive_opacity: 0.72,
    lyrics_align: "left",
    preload_mode: "fixed_mb",
    preload_size_mb: 64,
    preload_percent: 45,
  });

  // Explicit empty color from server clears previously selected custom color.
  const resetFromServer = parsePlayerPreferences(
    {
      lyrics_font_size: 24,
      lyrics_active_color: "",
      lyrics_inactive_opacity: 0.45,
      lyrics_align: "center",
    },
    customized,
  );
  assert.equal(resetFromServer.lyricsActiveColor, "");
  assert.equal(resetFromServer.lyricsFontSize, 24);
  assert.equal(resetFromServer.largeLyrics, false);
  assert.equal(resetFromServer.lyricsAlign, "center");

  // Invalid server fields preserve fallback instead of throwing.
  const invalidFallback = parsePlayerPreferences(
    {
      playback_rate: "bad",
      resume_min_duration_sec: "bad",
      lyrics_font_size: "bad",
      lyrics_active_color: "not-hex",
      lyrics_inactive_opacity: -Infinity,
      lyrics_align: "justify",
    },
    customSpeed,
  );
  assert.equal(invalidFallback.playbackRate, 1.75);
  assert.equal(invalidFallback.resumeMinDurationSec, 300);
  assert.equal(invalidFallback.lyricsFontSize, 30);
  assert.equal(invalidFallback.lyricsActiveColor, "#F59E0B");
  assert.equal(invalidFallback.lyricsInactiveOpacity, 0.72);
  assert.equal(invalidFallback.lyricsAlign, "left");
});

test("playback rate sanitizer and formatter handle clamping, rounding, and invalid inputs", () => {
  assert.equal(sanitizePlaybackRate(1), 1);
  assert.equal(sanitizePlaybackRate(1.25), 1.25);
  assert.equal(sanitizePlaybackRate(2.5), 2.5);
  assert.equal(sanitizePlaybackRate("1.5"), 1.5);
  assert.equal(sanitizePlaybackRate(" 2.25 "), 2.25);
  assert.equal(sanitizePlaybackRate(0.1), 0.5);
  assert.equal(sanitizePlaybackRate(-3), 0.5);
  assert.equal(sanitizePlaybackRate(5), 3);
  assert.equal(sanitizePlaybackRate(3.01), 3);
  assert.equal(sanitizePlaybackRate(1.234), 1.23);
  assert.equal(sanitizePlaybackRate(1.235), 1.24);
  assert.equal(sanitizePlaybackRate(1.30000004), 1.3);

  assert.equal(sanitizePlaybackRate(null), 1);
  assert.equal(sanitizePlaybackRate(undefined), 1);
  assert.equal(sanitizePlaybackRate(""), 1);
  assert.equal(sanitizePlaybackRate("   ", 1.5), 1.5);
  assert.equal(sanitizePlaybackRate(true), 1);
  assert.equal(sanitizePlaybackRate(false, 2), 2);
  assert.equal(sanitizePlaybackRate(NaN, 1.25), 1.25);
  assert.equal(sanitizePlaybackRate(Infinity, 1.25), 1.25);
  assert.equal(sanitizePlaybackRate(-Infinity, 1.25), 1.25);
  assert.equal(sanitizePlaybackRate("fast", 0.75), 0.75);
  assert.equal(sanitizePlaybackRate({}, 1.5), 1.5);
  assert.equal(sanitizePlaybackRate([], 1.5), 1.5);

  assert.equal(formatPlaybackRate(1), "1x");
  assert.equal(formatPlaybackRate(1.0), "1x");
  assert.equal(formatPlaybackRate(1.5), "1.5x");
  assert.equal(formatPlaybackRate(1.25), "1.25x");
  assert.equal(formatPlaybackRate(3), "3x");
  assert.equal(formatPlaybackRate(0.5), "0.5x");
  assert.equal(formatPlaybackRate(0.1), "0.5x");
  assert.equal(formatPlaybackRate(4.2), "3x");
  assert.equal(formatPlaybackRate(1.500001), "1.5x");
});

test("playback rate DTO round-trip clamps out-of-range values", () => {
  const clampedHigh = parsePlayerPreferences({ playback_rate: 9 });
  assert.equal(clampedHigh.playbackRate, 3);
  assert.equal(toPlayerPreferences(clampedHigh).playback_rate, 3);

  const clampedLow = parsePlayerPreferences({ playback_rate: 0.2 });
  assert.equal(clampedLow.playbackRate, 0.5);
  assert.equal(toPlayerPreferences(clampedLow).playback_rate, 0.5);

  const rounded = parsePlayerPreferences({ playback_rate: 1.666 });
  assert.equal(rounded.playbackRate, 1.67);
  assert.equal(toPlayerPreferences(rounded).playback_rate, 1.67);
});

test("localStorage player preferences sanitize legacy and corrupted payloads", () => {
  const prevStorage = globalThis.localStorage;
  const store = new Map();
  globalThis.localStorage = {
    getItem: (k) => (store.has(k) ? store.get(k) : null),
    setItem: (k, v) => store.set(k, String(v)),
    removeItem: (k) => store.delete(k),
  };
  try {
    store.set(
      "melokeep-player",
      JSON.stringify({ volume: 0.9, largeLyrics: true }),
    );
    const loadedLegacy = loadInitialPlayerPrefs();
    assert.equal(loadedLegacy.largeLyrics, true);
    assert.equal(loadedLegacy.lyricsFontSize, 28);
    assert.equal(loadedLegacy.lyricsAlign, "center");
    assert.equal(loadedLegacy.playbackRate, 1);

    saveLocalPlayerPrefs(
      normalizePlayerPrefs({
        playbackRate: 99,
        lyricsFontSize: 99,
        lyricsActiveColor: "#34D399",
        lyricsInactiveOpacity: 0.1,
        lyricsAlign: "left",
      }),
    );
    const reloaded = loadInitialPlayerPrefs();
    assert.equal(reloaded.playbackRate, 3);
    assert.equal(reloaded.lyricsFontSize, 32);
    assert.equal(reloaded.largeLyrics, true);
    assert.equal(reloaded.lyricsActiveColor, "#34D399");
    assert.equal(reloaded.lyricsInactiveOpacity, 0.2);
    assert.equal(reloaded.lyricsAlign, "left");

    store.set("melokeep-player", JSON.stringify({ playbackRate: 0.1 }));
    assert.equal(loadInitialPlayerPrefs().playbackRate, 0.5);

    store.set("melokeep-player", JSON.stringify({ playbackRate: "invalid" }));
    assert.equal(loadInitialPlayerPrefs().playbackRate, 1);

    store.set("melokeep-player", "{broken json");
    assert.deepEqual(loadInitialPlayerPrefs(), DEFAULT_PLAYER_PREFS);

    saveLocalPlayerPrefs(normalizePlayerPrefs({ resumeMinDurationSec: -1 }));
    assert.equal(loadInitialPlayerPrefs().resumeMinDurationSec, -1);

    saveLocalPlayerPrefs(normalizePlayerPrefs({ resumeMinDurationSec: 9999 }));
    assert.equal(loadInitialPlayerPrefs().resumeMinDurationSec, 3600);
  } finally {
    globalThis.localStorage = prevStorage;
  }
});

test("resume_min_duration_sec and continue listening DTO round-trip preserve linkage and clamp bounds", () => {
  const disabled = parsePlayerPreferences({ resume_min_duration_sec: -1 });
  assert.equal(disabled.continueListeningEnabled, false);
  assert.equal(disabled.resumeMinDurationSec, -1);
  assert.equal(disabled.lastActiveResumeMinDurationSec, 600);
  const disabledDto = toPlayerPreferences(disabled);
  assert.equal(disabledDto.continue_listening_enabled, false);
  assert.equal(disabledDto.resume_min_duration_sec, -1);

  const disabledByFlag = parsePlayerPreferences({
    continue_listening_enabled: false,
    resume_min_duration_sec: 300,
  });
  assert.equal(disabledByFlag.continueListeningEnabled, false);
  assert.equal(disabledByFlag.resumeMinDurationSec, -1);
  assert.equal(disabledByFlag.lastActiveResumeMinDurationSec, 300);
  assert.equal(toPlayerPreferences(disabledByFlag).resume_min_duration_sec, -1);
  assert.equal(
    toPlayerPreferences(disabledByFlag).continue_listening_enabled,
    false,
  );

  const restoredByFlag = parsePlayerPreferences(
    { continue_listening_enabled: true },
    disabledByFlag,
  );
  assert.equal(restoredByFlag.continueListeningEnabled, true);
  assert.equal(restoredByFlag.resumeMinDurationSec, 300);

  const clampedLow = parsePlayerPreferences({
    resume_min_duration_sec: -20,
    continue_listening_min_position_sec: 1,
  });
  assert.equal(clampedLow.continueListeningEnabled, false);
  assert.equal(clampedLow.resumeMinDurationSec, -1);
  assert.equal(clampedLow.continueListeningMinPositionSec, 5);
  assert.equal(toPlayerPreferences(clampedLow).resume_min_duration_sec, -1);
  assert.equal(
    toPlayerPreferences(clampedLow).continue_listening_min_position_sec,
    5,
  );

  const clampedHigh = parsePlayerPreferences({
    resume_min_duration_sec: 9999,
    continue_listening_min_position_sec: 999,
  });
  assert.equal(clampedHigh.continueListeningEnabled, true);
  assert.equal(clampedHigh.resumeMinDurationSec, 3600);
  assert.equal(clampedHigh.continueListeningMinPositionSec, 300);
  assert.equal(toPlayerPreferences(clampedHigh).resume_min_duration_sec, 3600);
  assert.equal(
    toPlayerPreferences(clampedHigh).continue_listening_min_position_sec,
    300,
  );
});

test("preload preference sanitizers and DTO helpers clamp, normalize, and handle legacy payloads", () => {
  assert.equal(sanitizePreloadMode("AUTO"), "auto");
  assert.equal(sanitizePreloadMode("  fixed_mb "), "fixed_mb");
  assert.equal(sanitizePreloadMode("percent"), "percent");
  assert.equal(sanitizePreloadMode("METADATA"), "metadata");
  assert.equal(sanitizePreloadMode("invalid", "percent"), "percent");
  assert.equal(sanitizePreloadMode(123), "auto");

  assert.equal(sanitizePreloadSizeMb(0), 1);
  assert.equal(sanitizePreloadSizeMb(-50), 1);
  assert.equal(sanitizePreloadSizeMb(999), 500);
  assert.equal(sanitizePreloadSizeMb("42.6"), 43);
  assert.equal(sanitizePreloadSizeMb(""), 20);
  assert.equal(sanitizePreloadSizeMb("   ", 50), 50);
  assert.equal(sanitizePreloadSizeMb(true, 30), 30);
  assert.equal(sanitizePreloadSizeMb(NaN, 35), 35);

  assert.equal(sanitizePreloadPercent(1), 5);
  assert.equal(sanitizePreloadPercent(150), 100);
  assert.equal(sanitizePreloadPercent("65.4"), 65);
  assert.equal(sanitizePreloadPercent(null, 40), 40);
  assert.equal(sanitizePreloadPercent(false, 40), 40);
  assert.equal(sanitizePreloadPercent({}, 40), 40);

  const sanitized = sanitizeLocalPlayer({
    preloadMode: "invalid",
    preloadSizeMb: 0,
    preloadPercent: 200,
  });
  assert.equal(sanitized.preloadMode, "auto");
  assert.equal(sanitized.preloadSizeMb, 1);
  assert.equal(sanitized.preloadPercent, 100);

  const fromDto = playerPrefsFromDTO({
    preload_mode: "  PERCENT ",
    preload_size_mb: 800,
    preload_percent: 2,
  });
  assert.equal(fromDto.preloadMode, "percent");
  assert.equal(fromDto.preloadSizeMb, 500);
  assert.equal(fromDto.preloadPercent, 5);

  const dto = playerPrefsToDTO(fromDto);
  assert.equal(dto.preload_mode, "percent");
  assert.equal(dto.preload_size_mb, 500);
  assert.equal(dto.preload_percent, 5);

  // Legacy DTO without preload fields cleanly inherits fallback/defaults.
  const legacyDto = playerPrefsFromDTO({ volume: 0.4 }, fromDto);
  assert.equal(legacyDto.volume, 0.4);
  assert.equal(legacyDto.preloadMode, "percent");
  assert.equal(legacyDto.preloadSizeMb, 500);
  assert.equal(legacyDto.preloadPercent, 5);
});
