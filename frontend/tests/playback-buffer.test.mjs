import test from "node:test";
import assert from "node:assert/strict";
import {
  INITIAL_PLAYBACK_BUFFER_STATE,
  computeBufferedEndSec,
  createPlaybackBufferStore,
  estimateBufferedSpeed,
  extractResourceTransferSpeed,
  formatNetworkSpeed,
  formatPlaybackBufferStatus,
  normalizeUrlPathAndQuery,
} from "../src/playback-buffer.ts";

function makeRanges(pairs) {
  return {
    length: pairs.length,
    start: (i) => pairs[i][0],
    end: (i) => pairs[i][1],
  };
}

test("computeBufferedEndSec handles empty, discontiguous ranges, tolerance, and duration clamp", () => {
  assert.equal(computeBufferedEndSec(null, 10, 180), 0);
  assert.equal(computeBufferedEndSec(makeRanges([]), 10, 180), 0);

  const multi = makeRanges([
    [0, 22],
    [60, 95],
    [130, 195],
  ]);
  assert.equal(computeBufferedEndSec(multi, 5, 180), 22);
  assert.equal(computeBufferedEndSec(multi, 60, 180), 95);
  assert.equal(computeBufferedEndSec(multi, 40, 180), 0);
  assert.equal(computeBufferedEndSec(multi, 140, 180), 180);
  assert.equal(computeBufferedEndSec(makeRanges([[0.2, 14]]), 0, 100), 14);
  assert.equal(computeBufferedEndSec(makeRanges([[0, 12]]), 0, 0), 12);

  const throwingRanges = {
    length: 1,
    start() {
      throw new Error("boom");
    },
    end() {
      return 10;
    },
  };
  assert.equal(computeBufferedEndSec(throwingRanges, 0, 100), 0);
});

test("formatNetworkSpeed formats B/s, KB/s, MB/s, GB/s, and invalid values", () => {
  assert.equal(formatNetworkSpeed(0), "0 KB/s");
  assert.equal(formatNetworkSpeed(-100), "0 KB/s");
  assert.equal(formatNetworkSpeed(NaN), "0 KB/s");
  assert.equal(formatNetworkSpeed(512), "512 B/s");
  assert.equal(formatNetworkSpeed(256 * 1024), "256 KB/s");
  assert.equal(formatNetworkSpeed(1.4 * 1024 * 1024), "1.4 MB/s");
  assert.equal(formatNetworkSpeed(1.25 * 1024 * 1024 * 1024), "1.25 GB/s");
});

test("extractResourceTransferSpeed extracts exact speed for matching audio entries only", () => {
  assert.equal(
    normalizeUrlPathAndQuery(
      "https://music.local/api/navidrome/stream/s1?q=flac",
    ),
    "/api/navidrome/stream/s1?q=flac",
  );
  assert.equal(normalizeUrlPathAndQuery("blob:https://music.local/123"), "");

  const active = "/api/navidrome/stream/s1?format=raw";
  const matched = extractResourceTransferSpeed(
    {
      name: "https://app.example.com/api/navidrome/stream/s1?format=raw",
      transferSize: 1024 * 1024,
      duration: 500,
      initiatorType: "audio",
    },
    active,
  );
  assert.equal(matched, 2 * 1024 * 1024);

  // Ignores fetch preload traffic, zero transferSize, mismatched query, and tiny 304 probes.
  assert.equal(
    extractResourceTransferSpeed(
      {
        name: "https://app.example.com/api/navidrome/stream/s1?format=raw",
        transferSize: 524288,
        duration: 250,
        initiatorType: "fetch",
      },
      active,
    ),
    null,
  );
  assert.equal(
    extractResourceTransferSpeed(
      {
        name: "https://app.example.com/api/navidrome/stream/s1?format=raw",
        transferSize: 0,
        duration: 250,
      },
      active,
    ),
    null,
  );
  assert.equal(
    extractResourceTransferSpeed(
      {
        name: "https://app.example.com/api/navidrome/stream/s2?format=raw",
        transferSize: 524288,
        duration: 250,
      },
      active,
    ),
    null,
  );
  assert.equal(
    extractResourceTransferSpeed(
      {
        name: "https://app.example.com/api/navidrome/stream/s1?format=raw",
        transferSize: 280,
        encodedBodySize: 0,
        decodedBodySize: 0,
        duration: 10,
      },
      active,
    ),
    null,
  );
});

test("estimateBufferedSpeed estimates bytes/sec from buffered growth", () => {
  // 320 kbps = 40,000 B/s; +10s audio buffered in 500ms => 800,000 B/s.
  assert.equal(
    estimateBufferedSpeed({
      prevBufferedSec: 5,
      nextBufferedSec: 15,
      elapsedMs: 500,
      bitrateKbps: 320,
    }),
    800_000,
  );

  // Total size 10,000,000 bytes over 200s = 50,000 B/s; +4s in 1000ms => 200,000 B/s.
  assert.equal(
    estimateBufferedSpeed({
      prevBufferedSec: 0,
      nextBufferedSec: 4,
      elapsedMs: 1000,
      totalSizeBytes: 10_000_000,
      durationSec: 200,
    }),
    200_000,
  );

  assert.equal(
    estimateBufferedSpeed({
      prevBufferedSec: 10,
      nextBufferedSec: 10,
      elapsedMs: 500,
    }),
    0,
  );
});

test("formatPlaybackBufferStatus formats cached, buffering, downloading, and buffered states", () => {
  assert.equal(formatPlaybackBufferStatus(INITIAL_PLAYBACK_BUFFER_STATE), null);
  assert.equal(
    formatPlaybackBufferStatus({
      bufferedSec: 180,
      bufferedPct: 100,
      networkBytesPerSec: 0,
      isBuffering: false,
      isLocalCached: true,
      hasActiveAudio: true,
    })?.text,
    "已缓存",
  );
  assert.equal(
    formatPlaybackBufferStatus({
      bufferedSec: 12,
      bufferedPct: 10,
      networkBytesPerSec: 0,
      isBuffering: true,
      isLocalCached: false,
      hasActiveAudio: true,
    })?.text,
    "缓冲中 · 0 KB/s",
  );
  assert.equal(
    formatPlaybackBufferStatus({
      bufferedSec: 45,
      bufferedPct: 25,
      networkBytesPerSec: 1.4 * 1024 * 1024,
      isBuffering: false,
      isLocalCached: false,
      hasActiveAudio: true,
    })?.text,
    "↓ 1.4 MB/s",
  );
  assert.equal(
    formatPlaybackBufferStatus({
      bufferedSec: 122,
      bufferedPct: 68,
      networkBytesPerSec: 0,
      isBuffering: false,
      isLocalCached: false,
      hasActiveAudio: true,
    })?.text,
    "已缓冲 68%",
  );
});

test("playbackBuffer store handles ResourceTiming, buffered fallback, 2s stall watchdog, waiting, and local cache", () => {
  let fakeNow = 10_000;
  const store = createPlaybackBufferStore({ now: () => fakeNow });
  let notifications = 0;
  const unsubscribe = store.subscribe(() => {
    notifications += 1;
  });

  try {
    const snap0 = store.get();
    assert.equal(store.get(), snap0);

    store.setActiveAudio({
      url: "/api/navidrome/stream/song-1",
      bitrateKbps: 320,
      durationSec: 200,
    });
    assert.equal(store.get().hasActiveAudio, true);
    assert.equal(store.get().isLocalCached, false);

    // PerformanceObserver Range response overrides buffered estimate.
    store.handlePerformanceEntries([
      {
        name: "http://localhost/api/navidrome/stream/song-1",
        transferSize: 1_500_000,
        duration: 1000,
      },
    ]);
    assert.equal(store.get().networkBytesPerSec, 1_500_000);
    assert.equal(store.get().isBuffering, false);

    // Sync buffered position without resetting recent resource speed.
    fakeNow += 500;
    store.syncFromAudio(
      {
        src: "/api/navidrome/stream/song-1",
        buffered: makeRanges([[0, 50]]),
        currentTime: 10,
        duration: 200,
        paused: false,
        ended: false,
        readyState: 4,
      },
      { event: "progress" },
    );
    assert.equal(store.get().bufferedSec, 50);
    assert.equal(store.get().bufferedPct, 25);
    assert.equal(store.get().networkBytesPerSec, 1_500_000);

    // When ResourceTiming is stale (> 1.5s), buffered increment drives speed estimate.
    fakeNow += 2000;
    store.syncFromAudio(
      {
        src: "/api/navidrome/stream/song-1",
        buffered: makeRanges([[0, 60]]),
        currentTime: 59,
        duration: 200,
        paused: false,
        ended: false,
        readyState: 2,
      },
      { event: "progress" },
    );
    assert.equal(store.get().bufferedPct, 30);
    assert.ok(store.get().networkBytesPerSec > 0);

    // After 2s with no buffer growth and low ahead buffer (< 1.5s), speed zeroes and isBuffering becomes true.
    fakeNow += 2100;
    store.tickWatchdog();
    assert.equal(store.get().networkBytesPerSec, 0);
    assert.equal(store.get().isBuffering, true);

    // Recovery via playing event + growth clears isBuffering.
    fakeNow += 400;
    store.syncFromAudio(
      {
        src: "/api/navidrome/stream/song-1",
        buffered: makeRanges([[0, 90]]),
        currentTime: 60,
        duration: 200,
        paused: false,
        ended: false,
        readyState: 4,
      },
      { event: "playing" },
    );
    assert.equal(store.get().isBuffering, false);

    // Explicit waiting/stalled immediately sets speed to 0 and isBuffering=true.
    store.markBuffering();
    assert.equal(store.get().networkBytesPerSec, 0);
    assert.equal(store.get().isBuffering, true);

    // Local cached track stays 100% buffered with 0 network speed and never triggers buffering.
    store.setActiveAudio({
      url: "/api/navidrome/stream/song-2",
      isLocalCached: true,
      durationSec: 180,
    });
    assert.equal(store.get().isLocalCached, true);
    assert.equal(store.get().bufferedPct, 100);
    assert.equal(store.get().networkBytesPerSec, 0);
    assert.equal(store.get().isBuffering, false);
    fakeNow += 5000;
    store.tickWatchdog();
    assert.equal(store.get().isBuffering, false);

    store.reset();
    assert.deepEqual(store.get(), INITIAL_PLAYBACK_BUFFER_STATE);
    assert.ok(notifications > 0);
  } finally {
    unsubscribe();
  }
});
