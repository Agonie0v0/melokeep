import test from "node:test";
import assert from "node:assert/strict";
import {
  clearAllPlaybackProgress,
  deletePlaybackProgress,
  listPlaybackProgress,
  lookupPlaybackProgress,
  savePlaybackProgress,
} from "../src/api.ts";
import {
  DEFAULT_CONTINUE_LISTENING_PREFS,
  DEFAULT_MIN_RECORD_POSITION_SEC,
  DEFAULT_RESUME_MIN_DURATION_SEC,
  MIN_RECORD_POSITION_OPTIONS,
  RESUME_MIN_DURATION_OPTIONS,
  buildPlayableTrackFromProgress,
  decideManualSwitchProgressAction,
  effectiveResumeMinDurationSec,
  filterVisibleContinueListeningItems,
  formatMinRecordPositionLabel,
  formatProgressClock,
  formatRemainingClock,
  formatResumeMinDurationLabel,
  formatResumeMinDurationShortLabel,
  isContinueListeningFeatureEnabled,
  isSameTrackExplicitResume,
  isSyncableWebTrack,
  isTrackEligibleForWebProgress,
  normalizeContinueListeningPrefs,
  resolveProgressCoverUrl,
  sanitizeMinRecordPositionSec,
  sanitizeResumeMinDurationSec,
  shouldAutoResumeProgress,
  shouldExplicitResumeProgress,
  shouldMarkProgressCompleted,
  shouldRecordWebProgress,
  updateContinueListeningPrefs,
} from "../src/playback-progress.ts";

function makeProgressItem(overrides = {}) {
  return {
    track_key: "navidrome:song-1",
    track_id: "navidrome-song-1",
    source: "navidrome",
    source_id: "song-1",
    title: "夜曲",
    artist: "周杰伦",
    album: "十一月的萧邦",
    cover: "/api/navidrome/cover/song-1",
    position_ms: 45000,
    duration_ms: 240000,
    completed: false,
    client_updated_at: 1791623400000,
    updated_at: 1791623400,
    ...overrides,
  };
}

test("resume duration constants, defaults, labels, and sanitizers clamp and reject invalid inputs", () => {
  assert.deepEqual(
    [...RESUME_MIN_DURATION_OPTIONS],
    [-1, 0, 180, 300, 600, 1800],
  );
  assert.equal(DEFAULT_RESUME_MIN_DURATION_SEC, 600);
  assert.deepEqual([...MIN_RECORD_POSITION_OPTIONS], [15, 30, 60]);
  assert.equal(DEFAULT_MIN_RECORD_POSITION_SEC, 30);
  assert.deepEqual(DEFAULT_CONTINUE_LISTENING_PREFS, {
    enabled: true,
    resumeMinDurationSec: 600,
    lastActiveResumeMinDurationSec: 600,
    showEntry: true,
    autoResumeOnPlay: true,
    recordOnManualSkip: false,
    minRecordPositionSec: 30,
  });

  assert.equal(sanitizeResumeMinDurationSec(-1), -1);
  assert.equal(sanitizeResumeMinDurationSec(-99), -1);
  assert.equal(sanitizeResumeMinDurationSec(-0.4), 0);
  assert.equal(sanitizeResumeMinDurationSec(0), 0);
  assert.equal(sanitizeResumeMinDurationSec(180), 180);
  assert.equal(sanitizeResumeMinDurationSec("300"), 300);
  assert.equal(sanitizeResumeMinDurationSec(599.6), 600);
  assert.equal(sanitizeResumeMinDurationSec(1800), 1800);
  assert.equal(sanitizeResumeMinDurationSec(7200), 3600);

  assert.equal(sanitizeResumeMinDurationSec(null), 600);
  assert.equal(sanitizeResumeMinDurationSec(undefined, 180), 180);
  assert.equal(sanitizeResumeMinDurationSec("", 300), 300);
  assert.equal(sanitizeResumeMinDurationSec("   ", 600), 600);
  assert.equal(sanitizeResumeMinDurationSec(true, 180), 180);
  assert.equal(sanitizeResumeMinDurationSec(NaN, 180), 180);
  assert.equal(sanitizeResumeMinDurationSec({}, -1), -1);

  assert.equal(sanitizeMinRecordPositionSec(1), 5);
  assert.equal(sanitizeMinRecordPositionSec(5), 5);
  assert.equal(sanitizeMinRecordPositionSec("15"), 15);
  assert.equal(sanitizeMinRecordPositionSec(30.4), 30);
  assert.equal(sanitizeMinRecordPositionSec(600), 300);
  assert.equal(sanitizeMinRecordPositionSec(null), 30);
  assert.equal(sanitizeMinRecordPositionSec("", 15), 15);
  assert.equal(sanitizeMinRecordPositionSec(true, 60), 60);

  assert.equal(formatResumeMinDurationLabel(-1), "关闭");
  assert.equal(formatResumeMinDurationLabel(0), "全部音频");
  assert.equal(formatResumeMinDurationLabel(180), "≥3 分钟");
  assert.equal(formatResumeMinDurationLabel(300), "≥5 分钟");
  assert.equal(formatResumeMinDurationLabel(600), "≥10 分钟");
  assert.equal(formatResumeMinDurationLabel(1800), "≥30 分钟");

  assert.equal(formatResumeMinDurationShortLabel(-1), "关闭");
  assert.equal(formatResumeMinDurationShortLabel(0), "全部");
  assert.equal(formatResumeMinDurationShortLabel(180), "≥3分");
  assert.equal(formatResumeMinDurationShortLabel(300), "≥5分");
  assert.equal(formatResumeMinDurationShortLabel(600), "≥10分");
  assert.equal(formatResumeMinDurationShortLabel(1800), "≥30分");

  assert.equal(formatMinRecordPositionLabel(15), "15秒");
  assert.equal(formatMinRecordPositionLabel(30), "30秒");
  assert.equal(formatMinRecordPositionLabel(60), "60秒");
});

test("continue listening enabled switch and -1 duration threshold maintain single source of truth", () => {
  // Start from default (enabled: true, 600s), change threshold to 300s
  const step1 = updateContinueListeningPrefs(DEFAULT_CONTINUE_LISTENING_PREFS, {
    resumeMinDurationSec: 300,
  });
  assert.equal(step1.enabled, true);
  assert.equal(step1.resumeMinDurationSec, 300);
  assert.equal(step1.lastActiveResumeMinDurationSec, 300);
  assert.equal(isContinueListeningFeatureEnabled(step1), true);
  assert.equal(effectiveResumeMinDurationSec(step1), 300);

  // Selecting -1 (关闭) disables master switch and remembers 300s
  const step2 = updateContinueListeningPrefs(step1, {
    resumeMinDurationSec: -1,
  });
  assert.equal(step2.enabled, false);
  assert.equal(step2.resumeMinDurationSec, -1);
  assert.equal(step2.lastActiveResumeMinDurationSec, 300);
  assert.equal(isContinueListeningFeatureEnabled(step2), false);
  assert.equal(effectiveResumeMinDurationSec(step2), -1);

  // Turning master switch back ON restores remembered 300s
  const step3 = updateContinueListeningPrefs(step2, { enabled: true });
  assert.equal(step3.enabled, true);
  assert.equal(step3.resumeMinDurationSec, 300);
  assert.equal(step3.lastActiveResumeMinDurationSec, 300);

  // Turning master switch OFF sets -1 and remembers 0 (全部) too
  const allAudio = updateContinueListeningPrefs(step3, {
    resumeMinDurationSec: 0,
  });
  const offFromAll = updateContinueListeningPrefs(allAudio, { enabled: false });
  assert.equal(offFromAll.enabled, false);
  assert.equal(offFromAll.resumeMinDurationSec, -1);
  assert.equal(offFromAll.lastActiveResumeMinDurationSec, 0);
  const onFromAll = updateContinueListeningPrefs(offFromAll, { enabled: true });
  assert.equal(onFromAll.enabled, true);
  assert.equal(onFromAll.resumeMinDurationSec, 0);

  // Clicking a non-negative threshold while disabled auto-enables master switch
  const reEnabledByChip = updateContinueListeningPrefs(offFromAll, {
    resumeMinDurationSec: 1800,
  });
  assert.equal(reEnabledByChip.enabled, true);
  assert.equal(reEnabledByChip.resumeMinDurationSec, 1800);
  assert.equal(reEnabledByChip.lastActiveResumeMinDurationSec, 1800);

  // Legacy hydration with only resumeMinDurationSec: -1 maps to disabled + lastActive 600
  const legacyDisabled = normalizeContinueListeningPrefs({
    resumeMinDurationSec: -1,
  });
  assert.equal(legacyDisabled.enabled, false);
  assert.equal(legacyDisabled.resumeMinDurationSec, -1);
  assert.equal(legacyDisabled.lastActiveResumeMinDurationSec, 600);
  const legacyRestored = updateContinueListeningPrefs(legacyDisabled, {
    enabled: true,
  });
  assert.equal(legacyRestored.enabled, true);
  assert.equal(legacyRestored.resumeMinDurationSec, 600);
});

test("isSyncableWebTrack excludes blank, device:, mk:device:, radio_, and device source", () => {
  assert.equal(isSyncableWebTrack(null), false);
  assert.equal(isSyncableWebTrack(undefined), false);
  assert.equal(isSyncableWebTrack({ id: "" }), false);
  assert.equal(isSyncableWebTrack({ id: "   " }), false);
  assert.equal(isSyncableWebTrack({ id: "mk:" }), false);
  assert.equal(isSyncableWebTrack({ id: "device:local-1" }), false);
  assert.equal(isSyncableWebTrack({ id: "mk:device:local-1" }), false);
  assert.equal(isSyncableWebTrack({ id: "radio_fm_1" }), false);
  assert.equal(isSyncableWebTrack({ id: "mk:radio_fm_1" }), false);
  assert.equal(isSyncableWebTrack({ id: "abc", source: "device" }), false);

  assert.equal(isSyncableWebTrack({ id: "navidrome-123" }), true);
  assert.equal(isSyncableWebTrack({ id: "asset:a1" }), true);
  assert.equal(isSyncableWebTrack({ id: "trk-pub-1", source: "qq" }), true);
});

test("shouldAutoResumeProgress enforces threshold, completion, near-start, and near-end rules", () => {
  assert.equal(shouldAutoResumeProgress(makeProgressItem(), 240, -1), false);
  assert.equal(shouldAutoResumeProgress(null, 240, 0), false);
  assert.equal(
    shouldAutoResumeProgress(makeProgressItem({ completed: true }), 240, 0),
    false,
  );
  assert.equal(
    shouldAutoResumeProgress(makeProgressItem({ position_ms: 4999 }), 240, 0),
    false,
  );
  assert.equal(
    shouldAutoResumeProgress(makeProgressItem({ position_ms: 5000 }), 240, 0),
    true,
  );

  // Near-end guards: remaining < 5000ms or ratio >= 0.98
  assert.equal(
    shouldAutoResumeProgress(
      makeProgressItem({ position_ms: 235001, duration_ms: 240000 }),
      240,
      0,
    ),
    false,
  );
  assert.equal(
    shouldAutoResumeProgress(
      makeProgressItem({ position_ms: 980000, duration_ms: 1000000 }),
      1000,
      0,
    ),
    false,
  );
  assert.equal(
    shouldAutoResumeProgress(
      makeProgressItem({ position_ms: 970000, duration_ms: 1000000 }),
      1000,
      0,
    ),
    true,
  );

  // Duration threshold: when resumeMinDurationSec > 0, unknown (0) or shorter duration must not resume
  assert.equal(
    shouldAutoResumeProgress(
      makeProgressItem({ position_ms: 30000, duration_ms: 0 }),
      0,
      180,
    ),
    false,
  );
  assert.equal(
    shouldAutoResumeProgress(
      makeProgressItem({ position_ms: 30000, duration_ms: 0 }),
      0,
      0,
    ),
    true,
  );
  assert.equal(
    shouldAutoResumeProgress(
      makeProgressItem({ position_ms: 30000, duration_ms: 179000 }),
      179,
      180,
    ),
    false,
  );
  assert.equal(
    shouldAutoResumeProgress(
      makeProgressItem({ position_ms: 30000, duration_ms: 0 }),
      180,
      180,
    ),
    true,
  );

  // ContinueListeningPrefs overload enforces enabled && autoResumeOnPlay && threshold
  const longItem = makeProgressItem({
    position_ms: 45000,
    duration_ms: 900000,
  });
  assert.equal(
    shouldAutoResumeProgress(longItem, 900, DEFAULT_CONTINUE_LISTENING_PREFS),
    true,
  );
  assert.equal(
    shouldAutoResumeProgress(longItem, 900, {
      ...DEFAULT_CONTINUE_LISTENING_PREFS,
      autoResumeOnPlay: false,
    }),
    false,
  );
  assert.equal(
    shouldAutoResumeProgress(longItem, 900, {
      ...DEFAULT_CONTINUE_LISTENING_PREFS,
      enabled: false,
      resumeMinDurationSec: -1,
    }),
    false,
  );
  // Short song blocked under default 600s threshold
  assert.equal(
    shouldAutoResumeProgress(
      makeProgressItem({ position_ms: 45000, duration_ms: 240000 }),
      240,
      DEFAULT_CONTINUE_LISTENING_PREFS,
    ),
    false,
  );

  // Explicit click from continue listening list resumes regardless of autoResumeOnPlay
  assert.equal(shouldExplicitResumeProgress(longItem, 900), true);
  assert.equal(
    shouldExplicitResumeProgress(makeProgressItem({ completed: true }), 900),
    false,
  );
  assert.equal(
    shouldExplicitResumeProgress(
      makeProgressItem({ position_ms: 896000, duration_ms: 900000 }),
      900,
    ),
    false,
  );
});

test("isTrackEligibleForWebProgress and shouldRecordWebProgress enforce enabled, duration, and min position without 1s force bypass", () => {
  const defaultPrefs = DEFAULT_CONTINUE_LISTENING_PREFS; // enabled: true, >=600s, minPos: 30s
  const allAudioPrefs = { ...defaultPrefs, resumeMinDurationSec: 0 };
  const disabledPrefs = {
    ...defaultPrefs,
    enabled: false,
    resumeMinDurationSec: -1,
  };

  assert.equal(isTrackEligibleForWebProgress(240, defaultPrefs), false);
  assert.equal(isTrackEligibleForWebProgress(599, defaultPrefs), false);
  assert.equal(isTrackEligibleForWebProgress(0, defaultPrefs), false);
  assert.equal(isTrackEligibleForWebProgress(600, defaultPrefs), true);
  assert.equal(isTrackEligibleForWebProgress(1800, defaultPrefs), true);
  assert.equal(isTrackEligibleForWebProgress(180, allAudioPrefs), true);
  assert.equal(isTrackEligibleForWebProgress(0, allAudioPrefs), true);
  assert.equal(isTrackEligibleForWebProgress(1800, disabledPrefs), false);

  assert.equal(shouldMarkProgressCompleted(0, 0), false);
  assert.equal(shouldMarkProgressCompleted(8, 10), false);
  assert.equal(shouldMarkProgressCompleted(10, 10), true);
  assert.equal(shouldMarkProgressCompleted(10, 15), true);
  assert.equal(shouldMarkProgressCompleted(294, 300), true);
  assert.equal(shouldMarkProgressCompleted(293, 300), false);

  // Short listens (1s, 5s, 29.9s) are strictly blocked even when force=true
  assert.equal(shouldRecordWebProgress(1, 1200, 0, defaultPrefs, true), false);
  assert.equal(shouldRecordWebProgress(5, 1200, 0, defaultPrefs, true), false);
  assert.equal(
    shouldRecordWebProgress(29.9, 1200, 0, defaultPrefs, true),
    false,
  );
  assert.equal(shouldRecordWebProgress(1, 1200, 0, allAudioPrefs, true), false);
  assert.equal(shouldRecordWebProgress(5, 1200, 0, allAudioPrefs, true), false);

  // Short songs (< 600s) are strictly blocked even at 120s with force=true
  assert.equal(shouldRecordWebProgress(120, 240, 0, defaultPrefs, true), false);
  assert.equal(
    shouldRecordWebProgress(120, 240, 0, defaultPrefs, false),
    false,
  );

  // Disabled feature blocks everything
  assert.equal(
    shouldRecordWebProgress(120, 1200, 0, disabledPrefs, true),
    false,
  );

  // Eligible long track >= 30s passes initial write and respects 3s periodic delta
  assert.equal(shouldRecordWebProgress(30, 1200, 0, defaultPrefs, false), true);
  assert.equal(
    shouldRecordWebProgress(32.9, 1200, 30000, defaultPrefs, false),
    false,
  );
  assert.equal(
    shouldRecordWebProgress(33, 1200, 30000, defaultPrefs, false),
    true,
  );
  assert.equal(
    shouldRecordWebProgress(30.5, 1200, 30000, defaultPrefs, true),
    true,
  );

  // Custom minRecordPositionSec = 15s
  const min15Prefs = { ...defaultPrefs, minRecordPositionSec: 15 };
  assert.equal(shouldRecordWebProgress(14.9, 1200, 0, min15Prefs, true), false);
  assert.equal(shouldRecordWebProgress(15, 1200, 0, min15Prefs, false), true);
});

test("filterVisibleContinueListeningItems filters by enabled, showEntry, duration threshold, and completion", () => {
  const items = [
    makeProgressItem({
      track_key: "navidrome:short-song",
      duration_ms: 240000,
      position_ms: 45000,
    }),
    makeProgressItem({
      track_key: "navidrome:unknown-dur",
      duration_ms: 0,
      position_ms: 45000,
    }),
    makeProgressItem({
      track_key: "navidrome:podcast-10m",
      duration_ms: 600000,
      position_ms: 120000,
    }),
    makeProgressItem({
      track_key: "navidrome:audiobook-40m",
      duration_ms: 2400000,
      position_ms: 600000,
    }),
    makeProgressItem({
      track_key: "navidrome:completed-book",
      duration_ms: 2400000,
      position_ms: 2400000,
      completed: true,
    }),
    makeProgressItem({
      track_key: "navidrome:zero-pos",
      duration_ms: 2400000,
      position_ms: 0,
    }),
  ];

  // Default 600s keeps only >=10m unfinished with pos > 0
  assert.deepEqual(
    filterVisibleContinueListeningItems(
      items,
      DEFAULT_CONTINUE_LISTENING_PREFS,
    ).map((i) => i.track_key),
    ["navidrome:podcast-10m", "navidrome:audiobook-40m"],
  );

  // 1800s keeps only >=30m
  assert.deepEqual(
    filterVisibleContinueListeningItems(items, {
      ...DEFAULT_CONTINUE_LISTENING_PREFS,
      resumeMinDurationSec: 1800,
    }).map((i) => i.track_key),
    ["navidrome:audiobook-40m"],
  );

  // 0 (all audio) keeps short + unknown duration unfinished items too
  assert.deepEqual(
    filterVisibleContinueListeningItems(items, {
      ...DEFAULT_CONTINUE_LISTENING_PREFS,
      resumeMinDurationSec: 0,
    }).map((i) => i.track_key),
    [
      "navidrome:short-song",
      "navidrome:unknown-dur",
      "navidrome:podcast-10m",
      "navidrome:audiobook-40m",
    ],
  );

  // Hidden when showEntry is false or feature disabled
  assert.deepEqual(
    filterVisibleContinueListeningItems(items, {
      ...DEFAULT_CONTINUE_LISTENING_PREFS,
      showEntry: false,
    }),
    [],
  );
  assert.deepEqual(
    filterVisibleContinueListeningItems(items, {
      ...DEFAULT_CONTINUE_LISTENING_PREFS,
      enabled: false,
      resumeMinDurationSec: -1,
    }),
    [],
  );
});

test("decideManualSwitchProgressAction prevents recording unwanted skips and revokes session temp progress", () => {
  const defaultPrefs = DEFAULT_CONTINUE_LISTENING_PREFS; // recordOnManualSkip: false
  const recordSkipPrefs = { ...defaultPrefs, recordOnManualSkip: true };

  // Default: skipping mid-track without session report -> noop (never records)
  assert.deepEqual(
    decideManualSwitchProgressAction({
      positionSec: 45,
      durationSec: 1200,
      lastReportedMs: 0,
      hadPriorUnfinishedRemote: false,
      reportedUnfinishedThisSession: false,
      prefs: defaultPrefs,
    }),
    { type: "noop" },
  );

  // Default: skipping mid-track AFTER session wrote temporary progress (no prior remote) -> revoke!
  assert.deepEqual(
    decideManualSwitchProgressAction({
      positionSec: 45,
      durationSec: 1200,
      lastReportedMs: 40000,
      hadPriorUnfinishedRemote: false,
      reportedUnfinishedThisSession: true,
      prefs: defaultPrefs,
    }),
    { type: "revoke" },
  );

  // Default: skipping track that already had prior unfinished remote progress -> noop (do NOT delete prior record)
  assert.deepEqual(
    decideManualSwitchProgressAction({
      positionSec: 120,
      durationSec: 1200,
      lastReportedMs: 115000,
      hadPriorUnfinishedRemote: true,
      reportedUnfinishedThisSession: true,
      prefs: defaultPrefs,
    }),
    { type: "noop" },
  );

  // Near-end on eligible track -> complete even when recordOnManualSkip is false
  assert.deepEqual(
    decideManualSwitchProgressAction({
      positionSec: 1196,
      durationSec: 1200,
      lastReportedMs: 1180000,
      hadPriorUnfinishedRemote: false,
      reportedUnfinishedThisSession: true,
      prefs: defaultPrefs,
    }),
    { type: "complete" },
  );

  // Near-end on short ineligible song without prior/session progress -> noop
  assert.deepEqual(
    decideManualSwitchProgressAction({
      positionSec: 237,
      durationSec: 240,
      lastReportedMs: 0,
      hadPriorUnfinishedRemote: false,
      reportedUnfinishedThisSession: false,
      prefs: defaultPrefs,
    }),
    { type: "noop" },
  );

  // recordOnManualSkip: true still enforces duration & minRecordPositionSec gates
  assert.deepEqual(
    decideManualSwitchProgressAction({
      positionSec: 10,
      durationSec: 1200,
      lastReportedMs: 0,
      hadPriorUnfinishedRemote: false,
      reportedUnfinishedThisSession: false,
      prefs: recordSkipPrefs,
    }),
    { type: "noop" },
  );
  assert.deepEqual(
    decideManualSwitchProgressAction({
      positionSec: 45,
      durationSec: 240,
      lastReportedMs: 0,
      hadPriorUnfinishedRemote: false,
      reportedUnfinishedThisSession: false,
      prefs: recordSkipPrefs,
    }),
    { type: "noop" },
  );
  assert.deepEqual(
    decideManualSwitchProgressAction({
      positionSec: 45,
      durationSec: 1200,
      lastReportedMs: 0,
      hadPriorUnfinishedRemote: false,
      reportedUnfinishedThisSession: false,
      prefs: recordSkipPrefs,
    }),
    { type: "report" },
  );

  // Explicit resume on the SAME track (e.g. paused after >30s then clicked in ContinueListeningBar) must NOT revoke!
  const sameTrackItem = makeProgressItem({
    track_key: "navidrome:book-1",
    track_id: "navidrome-book-1",
    source: "navidrome",
    source_id: "book-1",
    position_ms: 45000,
    duration_ms: 1200000,
    completed: false,
  });
  assert.equal(
    isSameTrackExplicitResume({
      currentTrack: {
        id: "navidrome-book-1",
        source: "navidrome",
        source_id: "book-1",
      },
      currentTrackKey: "navidrome:book-1",
      nextTrack: buildPlayableTrackFromProgress(sameTrackItem),
      resumeItem: sameTrackItem,
    }),
    true,
  );
  // Matches by trackKey or (source, source_id) even if track.id differs
  assert.equal(
    isSameTrackExplicitResume({
      currentTrack: { id: "temp-online-1", source: "qq", source_id: "abc" },
      currentTrackKey: "provider:qq:abc",
      nextTrack: { id: "temp-online-2", source: "qq", source_id: "abc" },
      resumeItem: makeProgressItem({
        track_key: "provider:qq:abc",
        track_id: "temp-online-2",
        source: "qq",
        source_id: "abc",
        position_ms: 45000,
      }),
    }),
    true,
  );
  // Different track or missing/completed resumeItem returns false
  assert.equal(
    isSameTrackExplicitResume({
      currentTrack: {
        id: "navidrome-book-1",
        source: "navidrome",
        source_id: "book-1",
      },
      currentTrackKey: "navidrome:book-1",
      nextTrack: {
        id: "navidrome-book-2",
        source: "navidrome",
        source_id: "book-2",
      },
      resumeItem: makeProgressItem({
        track_key: "navidrome:book-2",
        track_id: "navidrome-book-2",
        source_id: "book-2",
        position_ms: 45000,
      }),
    }),
    false,
  );
  assert.equal(
    isSameTrackExplicitResume({
      currentTrack: { id: "navidrome-book-1" },
      nextTrack: { id: "navidrome-book-1" },
      resumeItem: null,
    }),
    false,
  );
  assert.equal(
    isSameTrackExplicitResume({
      currentTrack: { id: "navidrome-book-1" },
      nextTrack: { id: "navidrome-book-1" },
      resumeItem: makeProgressItem({
        track_id: "navidrome-book-1",
        completed: true,
      }),
    }),
    false,
  );
  assert.deepEqual(
    decideManualSwitchProgressAction({
      positionSec: 45,
      durationSec: 1200,
      lastReportedMs: 45000,
      hadPriorUnfinishedRemote: false,
      reportedUnfinishedThisSession: true,
      isSameTrackExplicitResume: true,
      prefs: defaultPrefs,
    }),
    { type: "noop" },
  );
});

test("resolveProgressCoverUrl normalizes bare Navidrome coverArtId while preserving URLs", () => {
  assert.equal(
    resolveProgressCoverUrl({
      source: "navidrome",
      track_key: "navidrome:song-1",
      cover: "mf-123",
    }),
    "/api/navidrome/cover/mf-123",
  );
  assert.equal(
    resolveProgressCoverUrl({
      source: "",
      track_key: "navidrome:song-2",
      cover: "al/456 78",
    }),
    "/api/navidrome/cover/al%2F456%2078",
  );
  assert.equal(
    resolveProgressCoverUrl({
      source: "navidrome",
      track_key: "navidrome:song-1",
      cover: "/api/navidrome/cover/mf-123",
    }),
    "/api/navidrome/cover/mf-123",
  );
  assert.equal(
    resolveProgressCoverUrl({
      source: "navidrome",
      track_key: "navidrome:song-1",
      cover: "https://cdn.example.com/cover.jpg",
    }),
    "https://cdn.example.com/cover.jpg",
  );
  assert.equal(
    resolveProgressCoverUrl({
      source: "navidrome",
      track_key: "navidrome:song-1",
      cover: "data:image/png;base64,AAA",
    }),
    "data:image/png;base64,AAA",
  );
  assert.equal(
    resolveProgressCoverUrl({
      source: "navidrome",
      track_key: "navidrome:song-1",
      cover: "blob:https://app.local/123",
    }),
    "blob:https://app.local/123",
  );
  assert.equal(
    resolveProgressCoverUrl({
      source: "navidrome",
      track_key: "navidrome:song-1",
      cover: "   ",
    }),
    null,
  );
  assert.equal(
    resolveProgressCoverUrl({
      source: "local",
      track_key: "asset:a1",
      cover: "mf-123",
    }),
    "mf-123",
  );

  const navWithBareCover = buildPlayableTrackFromProgress(
    makeProgressItem({ cover: "mf-999" }),
  );
  assert.equal(navWithBareCover.cover, "/api/navidrome/cover/mf-999");
});

test("formatProgressClock and formatRemainingClock format timestamps cleanly", () => {
  assert.equal(formatProgressClock(-100), "00:00");
  assert.equal(formatProgressClock(NaN), "00:00");
  assert.equal(formatProgressClock(5999), "00:05");
  assert.equal(formatProgressClock(125400), "02:05");
  assert.equal(formatProgressClock(3661000), "61:01");

  assert.equal(formatRemainingClock(45000, 0), "");
  assert.equal(formatRemainingClock(45000, 240000), "03:15");
  assert.equal(formatRemainingClock(250000, 240000), "00:00");
});

test("buildPlayableTrackFromProgress maps navidrome, local asset, and online tracks accurately", () => {
  const navTrack = buildPlayableTrackFromProgress(makeProgressItem());
  assert.equal(navTrack.id, "navidrome-song-1");
  assert.equal(navTrack.source, "navidrome");
  assert.equal(navTrack.source_id, "song-1");
  assert.equal(navTrack.duration, 240);
  assert.equal(navTrack.cover, "/api/navidrome/cover/song-1");
  assert.equal(navTrack.playback.state, "ready");
  assert.equal(navTrack.playback.url, "/api/navidrome/stream/song-1");

  const localTrack = buildPlayableTrackFromProgress(
    makeProgressItem({
      track_key: "asset:asset-99",
      track_id: "asset:asset-99",
      source: "local",
      source_id: "asset-99",
      cover: "",
      duration_ms: 185000,
    }),
  );
  assert.equal(localTrack.id, "asset:asset-99");
  assert.equal(localTrack.source, "local");
  assert.equal(localTrack.source_id, "asset-99");
  assert.equal(localTrack.duration, 185);
  assert.equal(localTrack.cover, null);
  assert.equal(localTrack.playback.state, "ready");
  assert.equal(
    localTrack.playback.url,
    "/api/files/audio?path=asset%3Aasset-99",
  );

  const onlineTrack = buildPlayableTrackFromProgress(
    makeProgressItem({
      track_key: "provider:qq:001abc",
      track_id: "pub-track-42",
      source: "qq",
      source_id: "001abc",
      cover: "https://example.com/c.jpg",
      duration_ms: 210000,
    }),
  );
  assert.equal(onlineTrack.id, "pub-track-42");
  assert.equal(onlineTrack.source, "qq");
  assert.equal(onlineTrack.source_id, "001abc");
  assert.equal(onlineTrack.duration, 210);
  assert.equal(onlineTrack.cover, "https://example.com/c.jpg");
  assert.equal(onlineTrack.playback.state, "pending");
  assert.equal(onlineTrack.playback.url, null);
});

test("playback progress API helpers send aligned query params, CSRF headers, and keepalive", async () => {
  const prevFetch = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (url, init) => {
    calls.push({ url: String(url), init });
    if (String(url).includes("/lookup")) {
      return new Response(
        JSON.stringify({
          found: true,
          track_key: "navidrome:song-1",
          item: makeProgressItem(),
        }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      );
    }
    if (
      String(url).startsWith("/api/playback/progress?") &&
      init?.method === "GET"
    ) {
      return new Response(JSON.stringify({ items: [makeProgressItem()] }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      });
    }
    if (init?.method === "PUT") {
      return new Response(
        JSON.stringify({ ok: true, ignored: false, item: makeProgressItem() }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      );
    }
    if (init?.method === "DELETE") {
      if (String(url).includes("all=true")) {
        return new Response(
          JSON.stringify({
            ok: true,
            deleted: true,
            deleted_count: 3,
            track_key: "",
          }),
          { status: 200, headers: { "Content-Type": "application/json" } },
        );
      }
      return new Response(
        JSON.stringify({
          ok: true,
          deleted: true,
          deleted_count: 1,
          track_key: "navidrome:song-1",
        }),
        { status: 200, headers: { "Content-Type": "application/json" } },
      );
    }
    return new Response("{}", { status: 404 });
  };

  try {
    const listed = await listPlaybackProgress({
      unfinishedOnly: true,
      limit: 20,
    });
    assert.equal(listed.items.length, 1);
    assert.equal(
      calls[0].url,
      "/api/playback/progress?unfinished_only=1&limit=20",
    );

    const lookedUp = await lookupPlaybackProgress({
      track_id: "navidrome-song-1",
      source: "navidrome",
      source_id: "song-1",
    });
    assert.equal(lookedUp.found, true);
    assert.equal(
      calls[1].url,
      "/api/playback/progress/lookup?track_id=navidrome-song-1&source=navidrome&source_id=song-1",
    );

    const payload = {
      track_id: "navidrome-song-1",
      source: "navidrome",
      source_id: "song-1",
      position_ms: 45000,
      duration_ms: 240000,
    };
    const saved = await savePlaybackProgress(payload);
    assert.equal(saved.ok, true);
    assert.equal(calls[2].init.method, "PUT");
    assert.equal(calls[2].init.keepalive, undefined);

    const keepaliveSaved = await savePlaybackProgress(payload, {
      keepalive: true,
    });
    assert.equal(keepaliveSaved.ok, true);
    assert.equal(calls[3].url, "/api/playback/progress");
    assert.equal(calls[3].init.method, "PUT");
    assert.equal(calls[3].init.keepalive, true);
    assert.equal(calls[3].init.credentials, "same-origin");
    assert.equal(calls[3].init.headers["X-MeloKeep-Request"], "1");
    assert.equal(calls[3].init.headers["Content-Type"], "application/json");
    assert.equal(calls[3].init.body, JSON.stringify(payload));

    const deleted = await deletePlaybackProgress({
      track_id: "navidrome-song-1",
      source: "navidrome",
      source_id: "song-1",
    });
    assert.equal(deleted.deleted, true);
    assert.equal(calls[4].init.method, "DELETE");
    assert.equal(
      calls[4].url,
      "/api/playback/progress?track_id=navidrome-song-1&source=navidrome&source_id=song-1",
    );

    const cleared = await clearAllPlaybackProgress();
    assert.equal(cleared.ok, true);
    assert.equal(cleared.deleted, true);
    assert.equal(cleared.deleted_count, 3);
    assert.equal(calls[5].init.method, "DELETE");
    assert.equal(calls[5].url, "/api/playback/progress?all=true");
    assert.equal(calls[5].init.headers["X-MeloKeep-Request"], "1");
  } finally {
    globalThis.fetch = prevFetch;
  }
});
