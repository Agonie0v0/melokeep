import test from "node:test";
import assert from "node:assert/strict";
import {
  deletePlaybackProgress,
  listPlaybackProgress,
  lookupPlaybackProgress,
  savePlaybackProgress,
} from "../src/api.ts";
import {
  DEFAULT_RESUME_MIN_DURATION_SEC,
  RESUME_MIN_DURATION_OPTIONS,
  buildPlayableTrackFromProgress,
  formatProgressClock,
  formatRemainingClock,
  formatResumeMinDurationLabel,
  isSyncableWebTrack,
  resolveProgressCoverUrl,
  sanitizeResumeMinDurationSec,
  shouldAutoResumeProgress,
  shouldMarkProgressCompleted,
  shouldReportWebProgress,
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

test("resume duration constants and sanitizer clamp and reject invalid inputs", () => {
  assert.deepEqual([...RESUME_MIN_DURATION_OPTIONS], [0, 180, 300, 600, -1]);
  assert.equal(DEFAULT_RESUME_MIN_DURATION_SEC, 0);

  assert.equal(sanitizeResumeMinDurationSec(-1), -1);
  assert.equal(sanitizeResumeMinDurationSec(-99), -1);
  assert.equal(sanitizeResumeMinDurationSec(-0.4), 0);
  assert.equal(sanitizeResumeMinDurationSec(0), 0);
  assert.equal(sanitizeResumeMinDurationSec(180), 180);
  assert.equal(sanitizeResumeMinDurationSec("300"), 300);
  assert.equal(sanitizeResumeMinDurationSec(599.6), 600);
  assert.equal(sanitizeResumeMinDurationSec(7200), 3600);

  assert.equal(sanitizeResumeMinDurationSec(null), 0);
  assert.equal(sanitizeResumeMinDurationSec(undefined, 180), 180);
  assert.equal(sanitizeResumeMinDurationSec("", 300), 300);
  assert.equal(sanitizeResumeMinDurationSec("   ", 600), 600);
  assert.equal(sanitizeResumeMinDurationSec(true, 180), 180);
  assert.equal(sanitizeResumeMinDurationSec(NaN, 180), 180);
  assert.equal(sanitizeResumeMinDurationSec({}, -1), -1);

  assert.equal(formatResumeMinDurationLabel(0), "全部音频");
  assert.equal(formatResumeMinDurationLabel(180), "≥3 分钟");
  assert.equal(formatResumeMinDurationLabel(300), "≥5 分钟");
  assert.equal(formatResumeMinDurationLabel(600), "≥10 分钟");
  assert.equal(formatResumeMinDurationLabel(-1), "关闭自动续播");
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
});

test("shouldMarkProgressCompleted and shouldReportWebProgress match backend and throttle rules", () => {
  assert.equal(shouldMarkProgressCompleted(0, 0), false);
  assert.equal(shouldMarkProgressCompleted(8, 10), false);
  assert.equal(shouldMarkProgressCompleted(10, 10), true);
  assert.equal(shouldMarkProgressCompleted(10, 15), true);
  assert.equal(shouldMarkProgressCompleted(294, 300), true);
  assert.equal(shouldMarkProgressCompleted(293, 300), false);

  assert.equal(shouldReportWebProgress(4.9, 0, false), false);
  assert.equal(shouldReportWebProgress(5, 0, false), true);
  assert.equal(shouldReportWebProgress(7.9, 5000, false), false);
  assert.equal(shouldReportWebProgress(8, 5000, false), true);
  assert.equal(shouldReportWebProgress(1.5, 5000, false), false);
  assert.equal(shouldReportWebProgress(0.9, 0, true), false);
  assert.equal(shouldReportWebProgress(1, 0, true), true);
  assert.equal(shouldReportWebProgress(12, 12000, true), true);
  assert.equal(shouldReportWebProgress(0, 120000, true, true), true);
  assert.equal(shouldReportWebProgress(0.4, 0, true, true), true);
  assert.equal(shouldReportWebProgress(-0.1, 0, true, true), false);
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
      return new Response(
        JSON.stringify({
          ok: true,
          deleted: true,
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
  } finally {
    globalThis.fetch = prevFetch;
  }
});
