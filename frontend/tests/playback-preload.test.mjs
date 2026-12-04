import test from "node:test";
import assert from "node:assert/strict";
import {
  AUTO_PRELOAD_MAX_BYTES,
  computePreloadBudgetBytes,
  createPlaybackPreloader,
  isCurrentTrackBufferStable,
  isSafePreloadUrl,
} from "../src/playback-preload.ts";

function makeTrack(id, overrides = {}) {
  return {
    id,
    source: "navidrome",
    source_id: id,
    title: `Track ${id}`,
    artist: "Artist",
    album: "Album",
    duration: 200,
    cover: null,
    qualities: [],
    playback: {
      state: "ready",
      url: `/api/navidrome/stream/${id}`,
      codec: "mp3",
      bitrate: 320,
      detail: null,
      preview_only: false,
    },
    ...overrides,
  };
}

function stableBuffer(overrides = {}) {
  return {
    bufferedSec: 30,
    bufferedPct: 20,
    networkBytesPerSec: 1_000_000,
    isBuffering: false,
    isLocalCached: false,
    hasActiveAudio: true,
    ...overrides,
  };
}

function makeStreamResponse(
  chunks,
  {
    status = 200,
    contentType = "audio/mpeg",
    contentLength = null,
    onCancel = null,
  } = {},
) {
  let index = 0;
  const body = new ReadableStream({
    pull(controller) {
      if (index < chunks.length) {
        controller.enqueue(chunks[index++]);
      } else {
        controller.close();
      }
    },
    cancel() {
      onCancel?.();
    },
  });
  const headers = new Headers({ "Content-Type": contentType });
  if (contentLength !== null) {
    headers.set("Content-Length", String(contentLength));
  }
  return new Response(body, { status, headers });
}

test("computePreloadBudgetBytes and isCurrentTrackBufferStable handle all modes and edge cases", () => {
  assert.equal(computePreloadBudgetBytes({ mode: "metadata" }), 0);
  assert.equal(
    computePreloadBudgetBytes({ mode: "auto" }),
    AUTO_PRELOAD_MAX_BYTES,
  );
  assert.equal(
    computePreloadBudgetBytes({ mode: "fixed_mb", sizeMb: 12 }),
    12 * 1024 * 1024,
  );
  assert.equal(
    computePreloadBudgetBytes({ mode: "fixed_mb", sizeMb: 999 }),
    500 * 1024 * 1024,
  );
  assert.equal(
    computePreloadBudgetBytes({
      mode: "percent",
      percent: 25,
      totalSizeBytes: 8_000_000,
    }),
    2_000_000,
  );
  // Estimate from duration (200s) and bitrate (320 kbps => 8,000,000 bytes), 50% => 4,000,000 bytes.
  assert.equal(
    computePreloadBudgetBytes({
      mode: "percent",
      percent: 50,
      durationSec: 200,
      bitrateKbps: 320,
    }),
    4_000_000,
  );

  assert.equal(
    isCurrentTrackBufferStable({
      hasActiveAudio: false,
      isBuffering: false,
      isLocalCached: false,
      currentTimeSec: 0,
      bufferedSec: 30,
      durationSec: 200,
    }),
    false,
  );
  assert.equal(
    isCurrentTrackBufferStable({
      hasActiveAudio: true,
      isBuffering: true,
      isLocalCached: false,
      currentTimeSec: 0,
      bufferedSec: 30,
      durationSec: 200,
    }),
    false,
  );
  assert.equal(
    isCurrentTrackBufferStable({
      hasActiveAudio: true,
      isBuffering: false,
      isLocalCached: false,
      currentTimeSec: 10,
      bufferedSec: 24,
      durationSec: 200,
    }),
    false,
  );
  assert.equal(
    isCurrentTrackBufferStable({
      hasActiveAudio: true,
      isBuffering: false,
      isLocalCached: false,
      currentTimeSec: 10,
      bufferedSec: 25,
      durationSec: 200,
    }),
    true,
  );
  // Short track (< 15s remaining) triggers stability at >= 95% buffered.
  assert.equal(
    isCurrentTrackBufferStable({
      hasActiveAudio: true,
      isBuffering: false,
      isLocalCached: false,
      currentTimeSec: 5,
      bufferedSec: 9.5,
      durationSec: 10,
    }),
    true,
  );

  assert.equal(isSafePreloadUrl("/api/navidrome/stream/1"), true);
  assert.equal(isSafePreloadUrl("https://cdn.example.com/1.mp3"), true);
  assert.equal(isSafePreloadUrl("blob:https://app.local/1"), false);
  assert.equal(isSafePreloadUrl("javascript:alert(1)"), false);
  assert.equal(isSafePreloadUrl("//evil.com/x.mp3"), false);
});

test("playbackPreloader never preloads current track or metadata mode or unstable buffers", async () => {
  const fetched = [];
  const preloader = createPlaybackPreloader({
    fetchFn: async (url) => {
      fetched.push(String(url));
      return makeStreamResponse([new Uint8Array(64)]);
    },
    createObjectURL: () => "blob:mock/1",
    revokeObjectURL: () => {},
  });

  const t1 = makeTrack("t1");
  const t1DuplicateUrl = makeTrack("t2", {
    playback: { ...t1.playback, url: "/api/navidrome/stream/t1" },
  });

  preloader.schedule({
    preloadMode: "metadata",
    preloadSizeMb: 20,
    preloadPercent: 30,
    currentTrack: t1,
    activeAudioUrl: t1.playback.url,
    nextTrack: makeTrack("t2"),
    bufferState: stableBuffer(),
    currentTimeSec: 5,
    durationSec: 200,
  });

  // Same track ID must never be preloaded.
  preloader.schedule({
    preloadMode: "auto",
    preloadSizeMb: 20,
    preloadPercent: 30,
    currentTrack: t1,
    activeAudioUrl: t1.playback.url,
    nextTrack: t1,
    bufferState: stableBuffer(),
    currentTimeSec: 5,
    durationSec: 200,
  });

  // Different track ID sharing the exact same active stream URL must never be re-fetched.
  preloader.schedule({
    preloadMode: "auto",
    preloadSizeMb: 20,
    preloadPercent: 30,
    currentTrack: t1,
    activeAudioUrl: t1.playback.url,
    nextTrack: t1DuplicateUrl,
    bufferState: stableBuffer(),
    currentTimeSec: 5,
    durationSec: 200,
  });

  // Unstable buffer (< 15s ahead) must not fetch.
  preloader.schedule({
    preloadMode: "auto",
    preloadSizeMb: 20,
    preloadPercent: 30,
    currentTrack: t1,
    activeAudioUrl: t1.playback.url,
    nextTrack: makeTrack("t2"),
    bufferState: stableBuffer({ bufferedSec: 12 }),
    currentTimeSec: 5,
    durationSec: 200,
  });

  await new Promise((r) => setTimeout(r, 20));
  assert.deepEqual(fetched, []);
  preloader.destroy();
});

test("playbackPreloader caches full tracks in 1-slot LRU Blob cache, revokes evicted URLs, and stops at budget", async () => {
  const revoked = [];
  let blobSeq = 0;
  let canceledCount = 0;

  const preloader = createPlaybackPreloader({
    fetchFn: async (url) => {
      if (String(url).includes("/t2")) {
        return makeStreamResponse([new Uint8Array(512), new Uint8Array(512)], {
          contentLength: 1024,
        });
      }
      if (String(url).includes("/t3")) {
        return makeStreamResponse([new Uint8Array(1024)], {
          contentLength: 1024,
        });
      }
      // Large 3 MiB stream (> 1 MiB budget)
      return makeStreamResponse(
        [
          new Uint8Array(700 * 1024),
          new Uint8Array(700 * 1024),
          new Uint8Array(700 * 1024),
        ],
        {
          contentLength: 2100 * 1024,
          onCancel: () => {
            canceledCount += 1;
          },
        },
      );
    },
    createObjectURL: () => `blob:mock/${++blobSeq}`,
    revokeObjectURL: (u) => {
      revoked.push(u);
    },
  });

  const t1 = makeTrack("t1");
  const t2 = makeTrack("t2");
  const t3 = makeTrack("t3");
  const tBig = makeTrack("tbig");

  // 1) Preload t2 completely -> cached as blob:mock/1.
  preloader.schedule({
    preloadMode: "auto",
    preloadSizeMb: 20,
    preloadPercent: 30,
    currentTrack: t1,
    activeAudioUrl: t1.playback.url,
    nextTrack: t2,
    bufferState: stableBuffer(),
    currentTimeSec: 5,
    durationSec: 200,
  });
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(preloader.getCachedTrack("t2")?.blobUrl, "blob:mock/1");

  // 2) Preload t3 completely -> LRU evicts blob:mock/1 via revokeObjectURL.
  preloader.schedule({
    preloadMode: "auto",
    preloadSizeMb: 20,
    preloadPercent: 30,
    currentTrack: t1,
    activeAudioUrl: t1.playback.url,
    nextTrack: t3,
    bufferState: stableBuffer(),
    currentTimeSec: 5,
    durationSec: 200,
  });
  await new Promise((r) => setTimeout(r, 30));
  assert.deepEqual(revoked, ["blob:mock/1"]);
  assert.equal(preloader.getCachedTrack("t3")?.blobUrl, "blob:mock/2");

  // 3) Claim t3 for playback -> moves ownership to active blob, cleared from standby cache.
  const claimed = preloader.claimCachedBlob("t3", t3.playback.url);
  assert.equal(claimed?.blobUrl, "blob:mock/2");
  assert.equal(preloader.getCachedTrack("t3"), null);
  assert.equal(preloader.hasActiveBlob(), true);

  // 4) Preload oversized track under 1 MB fixed_mb budget -> stops gracefully without Blob cache.
  preloader.schedule({
    preloadMode: "fixed_mb",
    preloadSizeMb: 1,
    preloadPercent: 30,
    currentTrack: t3,
    activeAudioUrl: t3.playback.url,
    nextTrack: tBig,
    bufferState: stableBuffer({ isLocalCached: true }),
    currentTimeSec: 0,
    durationSec: 200,
  });
  await new Promise((r) => setTimeout(r, 40));
  assert.equal(canceledCount, 1);
  assert.equal(preloader.getCachedTrack("tbig"), null);

  // 5) Destroy revokes active blob URL too.
  preloader.destroy();
  assert.deepEqual(revoked, ["blob:mock/1", "blob:mock/2"]);
});

test("playbackPreloader aborts immediately on metadata switch or buffering stall", async () => {
  let aborted = false;
  const preloader = createPlaybackPreloader({
    fetchFn: (_url, init) =>
      new Promise((_resolve, reject) => {
        init?.signal?.addEventListener("abort", () => {
          aborted = true;
          reject(new DOMException("Aborted", "AbortError"));
        });
      }),
    createObjectURL: () => "blob:mock/unused",
    revokeObjectURL: () => {},
  });

  const t1 = makeTrack("t1");
  const t2 = makeTrack("t2");

  preloader.schedule({
    preloadMode: "auto",
    preloadSizeMb: 20,
    preloadPercent: 30,
    currentTrack: t1,
    activeAudioUrl: t1.playback.url,
    nextTrack: t2,
    bufferState: stableBuffer(),
    currentTimeSec: 5,
    durationSec: 200,
  });
  assert.equal(preloader.getInFlightTrackId(), "t2");

  // Switching to metadata aborts immediately.
  preloader.schedule({
    preloadMode: "metadata",
    preloadSizeMb: 20,
    preloadPercent: 30,
    currentTrack: t1,
    activeAudioUrl: t1.playback.url,
    nextTrack: t2,
    bufferState: stableBuffer(),
    currentTimeSec: 5,
    durationSec: 200,
  });
  assert.equal(aborted, true);
  assert.equal(preloader.getInFlightTrackId(), null);

  // Also aborts on buffering stall.
  aborted = false;
  preloader.schedule({
    preloadMode: "auto",
    preloadSizeMb: 20,
    preloadPercent: 30,
    currentTrack: t1,
    activeAudioUrl: t1.playback.url,
    nextTrack: t2,
    bufferState: stableBuffer(),
    currentTimeSec: 5,
    durationSec: 200,
  });
  preloader.abortInFlight();
  assert.equal(aborted, true);
  preloader.destroy();
});

test("playbackPreloader refines percent budget by Content-Length, avoids retry loops, and rejects HTML/404 responses", async () => {
  let fetchCount = 0;
  let canceledCount = 0;
  const preloader = createPlaybackPreloader({
    fetchFn: async (url) => {
      fetchCount += 1;
      if (String(url).includes("/bad-html")) {
        return makeStreamResponse([new Uint8Array(64)], {
          status: 200,
          contentType: "text/html; charset=utf-8",
        });
      }
      if (String(url).includes("/missing")) {
        return makeStreamResponse([], { status: 404 });
      }
      // 3000-byte song with Content-Length: 3000; 50% budget => 1500 bytes.
      return makeStreamResponse(
        [new Uint8Array(1000), new Uint8Array(1000), new Uint8Array(1000)],
        {
          contentLength: 3000,
          onCancel: () => {
            canceledCount += 1;
          },
        },
      );
    },
    createObjectURL: () => "blob:mock/refined",
    revokeObjectURL: () => {},
  });

  const t1 = makeTrack("t1");
  const tPercent = makeTrack("t-pct", { duration: 100 });
  const tHtml = makeTrack("t-html", {
    playback: {
      state: "ready",
      url: "/api/navidrome/stream/bad-html",
      codec: "mp3",
      bitrate: 320,
      detail: null,
      preview_only: false,
    },
  });
  const tMissing = makeTrack("t-miss", {
    playback: {
      state: "ready",
      url: "/api/navidrome/stream/missing",
      codec: "mp3",
      bitrate: 320,
      detail: null,
      preview_only: false,
    },
  });

  preloader.schedule({
    preloadMode: "percent",
    preloadSizeMb: 20,
    preloadPercent: 50,
    currentTrack: t1,
    activeAudioUrl: t1.playback.url,
    nextTrack: tPercent,
    bufferState: stableBuffer(),
    currentTimeSec: 5,
    durationSec: 200,
  });
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(canceledCount, 1);
  assert.equal(preloader.getCachedTrack("t-pct"), null);
  const countAfterFirst = fetchCount;

  // Subsequent ticks with same budget must not re-fetch.
  preloader.schedule({
    preloadMode: "percent",
    preloadSizeMb: 20,
    preloadPercent: 50,
    currentTrack: t1,
    activeAudioUrl: t1.playback.url,
    nextTrack: tPercent,
    bufferState: stableBuffer(),
    currentTimeSec: 6,
    durationSec: 200,
  });
  await new Promise((r) => setTimeout(r, 20));
  assert.equal(fetchCount, countAfterFirst);

  // Rejects HTML & 404 cleanly without caching.
  preloader.schedule({
    preloadMode: "auto",
    preloadSizeMb: 20,
    preloadPercent: 30,
    currentTrack: t1,
    activeAudioUrl: t1.playback.url,
    nextTrack: tHtml,
    bufferState: stableBuffer(),
    currentTimeSec: 6,
    durationSec: 200,
  });
  await new Promise((r) => setTimeout(r, 20));
  assert.equal(preloader.getCachedTrack("t-html"), null);

  preloader.schedule({
    preloadMode: "auto",
    preloadSizeMb: 20,
    preloadPercent: 30,
    currentTrack: t1,
    activeAudioUrl: t1.playback.url,
    nextTrack: tMissing,
    bufferState: stableBuffer(),
    currentTimeSec: 6,
    durationSec: 200,
  });
  await new Promise((r) => setTimeout(r, 20));
  assert.equal(preloader.getCachedTrack("t-miss"), null);

  preloader.destroy();
});
