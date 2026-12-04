import {
  normalizeUrlPathAndQuery,
  type PlaybackBufferState,
} from "./playback-buffer.ts";
import {
  sanitizePreloadMode,
  sanitizePreloadPercent,
  sanitizePreloadSizeMb,
  type PreloadMode,
} from "./preferences.ts";
import { trackSize } from "./results.ts";
import type { Track } from "./types.ts";

const KIB = 1024;
const MIB = 1024 * KIB;
export const AUTO_PRELOAD_MAX_BYTES = 25 * MIB;
const DEFAULT_ESTIMATED_TRACK_BYTES = 8 * MIB;
const DEFAULT_LOSSY_BITRATE_KBPS = 192;
const DEFAULT_LOSSLESS_BITRATE_KBPS = 950;

const LOSSLESS_CODEC_RE =
  /^(flac|alac|ape|wav|aiff|aif|wv|tta|tak|pcm|dsf|dff)$/i;

export interface PreloadBudgetInput {
  mode: PreloadMode;
  sizeMb?: number;
  percent?: number;
  totalSizeBytes?: number | null;
  durationSec?: number | null;
  bitrateKbps?: number | null;
  codec?: string | null;
}

export interface BufferStabilityInput {
  hasActiveAudio: boolean;
  isBuffering: boolean;
  isLocalCached: boolean;
  currentTimeSec: number;
  bufferedSec: number;
  durationSec: number;
}

export interface CachedPreloadTrack {
  trackId: string;
  sourceUrl: string;
  blobUrl: string;
  byteLength: number;
  mimeType: string;
  codec: string | null;
  bitrate: number | null;
  previewOnly: boolean;
}

export interface PreloadScheduleParams {
  preloadMode: PreloadMode;
  preloadSizeMb: number;
  preloadPercent: number;
  currentTrack: Track | null;
  activeAudioUrl: string | null;
  nextTrack: Track | null;
  bufferState: PlaybackBufferState;
  currentTimeSec: number;
  durationSec: number;
  canPlayCodec?: (codec: string | null | undefined) => boolean;
}

export interface PlaybackPreloaderDeps {
  fetchFn?: typeof fetch;
  createObjectURL?: (blob: Blob) => string;
  revokeObjectURL?: (url: string) => void;
}

export function isSafePreloadUrl(
  url: string | null | undefined,
): url is string {
  if (typeof url !== "string") return false;
  const trimmed = url.trim();
  if (!trimmed) return false;
  if (trimmed.startsWith("/") && !trimmed.startsWith("//")) return true;
  try {
    const parsed = new URL(trimmed);
    return parsed.protocol === "http:" || parsed.protocol === "https:";
  } catch {
    return false;
  }
}

export function normalizePreloadUrlKey(url: string | null | undefined): string {
  return normalizeUrlPathAndQuery(url);
}

export function estimateTrackTotalBytes(input: {
  totalSizeBytes?: number | null;
  durationSec?: number | null;
  bitrateKbps?: number | null;
  codec?: string | null;
}): number {
  if (
    typeof input.totalSizeBytes === "number" &&
    Number.isFinite(input.totalSizeBytes) &&
    input.totalSizeBytes > 0
  ) {
    return Math.round(input.totalSizeBytes);
  }
  const dur =
    typeof input.durationSec === "number" &&
    Number.isFinite(input.durationSec) &&
    input.durationSec > 0
      ? input.durationSec
      : 0;
  if (dur > 0) {
    const rawKbps =
      typeof input.bitrateKbps === "number" &&
      Number.isFinite(input.bitrateKbps) &&
      input.bitrateKbps > 0
        ? input.bitrateKbps
        : LOSSLESS_CODEC_RE.test((input.codec || "").trim())
          ? DEFAULT_LOSSLESS_BITRATE_KBPS
          : DEFAULT_LOSSY_BITRATE_KBPS;
    const estimated = Math.round((dur * rawKbps * 1000) / 8);
    if (estimated > 0) return estimated;
  }
  return DEFAULT_ESTIMATED_TRACK_BYTES;
}

export function computePreloadBudgetBytes(input: PreloadBudgetInput): number {
  const mode = sanitizePreloadMode(input.mode);
  if (mode === "metadata") return 0;
  if (mode === "auto") return AUTO_PRELOAD_MAX_BYTES;
  if (mode === "fixed_mb") {
    return sanitizePreloadSizeMb(input.sizeMb) * MIB;
  }
  const pct = sanitizePreloadPercent(input.percent);
  const totalBytes = estimateTrackTotalBytes({
    totalSizeBytes: input.totalSizeBytes,
    durationSec: input.durationSec,
    bitrateKbps: input.bitrateKbps,
    codec: input.codec,
  });
  return Math.max(1, Math.round(totalBytes * (pct / 100)));
}

export function isCurrentTrackBufferStable(
  input: BufferStabilityInput,
): boolean {
  if (!input.hasActiveAudio || input.isBuffering) return false;
  if (input.isLocalCached) return true;
  const cur =
    Number.isFinite(input.currentTimeSec) && input.currentTimeSec > 0
      ? input.currentTimeSec
      : 0;
  const buffered =
    Number.isFinite(input.bufferedSec) && input.bufferedSec > 0
      ? input.bufferedSec
      : 0;
  const duration =
    Number.isFinite(input.durationSec) && input.durationSec > 0
      ? input.durationSec
      : 0;
  const aheadSec = Math.max(0, buffered - cur);
  const ratio = duration > 0 ? buffered / duration : 0;
  return aheadSec >= 15 || ratio >= 0.95;
}

function defaultMimeForCodec(codec: string | null | undefined): string {
  const clean = (codec || "").trim().toLowerCase();
  const table: Record<string, string> = {
    flac: "audio/flac",
    mp3: "audio/mpeg",
    m4a: "audio/mp4",
    mp4: "audio/mp4",
    ogg: "audio/ogg",
    opus: "audio/ogg;codecs=opus",
    wav: "audio/wav",
    aac: "audio/aac",
  };
  return table[clean] || "application/octet-stream";
}

function isDisallowedContentType(contentType: string): boolean {
  const lower = contentType.trim().toLowerCase();
  return (
    lower.startsWith("text/") ||
    lower.startsWith("application/json") ||
    lower.startsWith("application/xml") ||
    lower.startsWith("application/xhtml")
  );
}

export function createPlaybackPreloader(deps: PlaybackPreloaderDeps = {}) {
  const fetchFn =
    deps.fetchFn ??
    ((...args: Parameters<typeof fetch>) => globalThis.fetch(...args));
  const createObjectURL =
    deps.createObjectURL ??
    ((blob: Blob) => globalThis.URL.createObjectURL(blob));
  const revokeObjectURL =
    deps.revokeObjectURL ??
    ((url: string) => globalThis.URL.revokeObjectURL(url));

  let cachedEntry: CachedPreloadTrack | null = null;
  let inUseBlobUrl: string | null = null;
  let inFlight: {
    trackId: string;
    url: string;
    budgetBytes: number;
    controller: AbortController;
  } | null = null;
  const completedBudgets = new Map<string, number>();
  const knownContentLengths = new Map<string, number>();

  function revokeSafely(url: string | null | undefined) {
    if (!url) return;
    try {
      revokeObjectURL(url);
    } catch {
      /* Ignore URL cleanup failures. */
    }
  }

  function evictCachedEntry() {
    if (!cachedEntry) return;
    revokeSafely(cachedEntry.blobUrl);
    cachedEntry = null;
  }

  function abortInFlight() {
    if (!inFlight) return;
    const current = inFlight;
    inFlight = null;
    try {
      current.controller.abort();
    } catch {
      /* Ignore abort errors. */
    }
  }

  function releaseActiveBlob() {
    if (!inUseBlobUrl) return;
    const url = inUseBlobUrl;
    inUseBlobUrl = null;
    revokeSafely(url);
  }

  function matchesExpectedUrl(
    cachedUrl: string,
    expectedUrl: string | null | undefined,
  ): boolean {
    if (!expectedUrl) return true;
    return (
      normalizePreloadUrlKey(cachedUrl) === normalizePreloadUrlKey(expectedUrl)
    );
  }

  function getCachedTrack(
    trackId: string,
    expectedUrl?: string | null,
  ): CachedPreloadTrack | null {
    if (!cachedEntry || cachedEntry.trackId !== trackId) return null;
    if (!matchesExpectedUrl(cachedEntry.sourceUrl, expectedUrl)) return null;
    return cachedEntry;
  }

  function claimCachedBlob(
    trackId: string,
    expectedUrl?: string | null,
  ): CachedPreloadTrack | null {
    const match = getCachedTrack(trackId, expectedUrl);
    if (!match) return null;
    cachedEntry = null;
    if (inUseBlobUrl && inUseBlobUrl !== match.blobUrl) {
      revokeSafely(inUseBlobUrl);
    }
    inUseBlobUrl = match.blobUrl;
    return match;
  }

  async function runPreload(params: {
    track: Track;
    url: string;
    preloadMode: PreloadMode;
    preloadPercent: number;
    initialBudgetBytes: number;
    controller: AbortController;
    attemptKey: string;
  }) {
    const {
      track,
      url,
      preloadMode,
      preloadPercent,
      initialBudgetBytes,
      controller,
      attemptKey,
    } = params;
    let reader: ReadableStreamDefaultReader<Uint8Array> | null = null;
    try {
      const response = await fetchFn(url, {
        signal: controller.signal,
        credentials: "same-origin",
      });
      if (controller.signal.aborted || inFlight?.controller !== controller) {
        return;
      }
      if (!response.ok) {
        completedBudgets.set(
          attemptKey,
          Math.max(completedBudgets.get(attemptKey) ?? 0, initialBudgetBytes),
        );
        return;
      }
      const headerType = response.headers.get("Content-Type") || "";
      if (headerType && isDisallowedContentType(headerType)) {
        completedBudgets.set(
          attemptKey,
          Math.max(completedBudgets.get(attemptKey) ?? 0, initialBudgetBytes),
        );
        return;
      }

      const rawLen = Number(response.headers.get("Content-Length") || "");
      const contentLength = Number.isFinite(rawLen) && rawLen > 0 ? rawLen : 0;
      if (contentLength > 0) {
        knownContentLengths.set(attemptKey, contentLength);
      }
      const effectiveBudget =
        preloadMode === "percent" && contentLength > 0
          ? computePreloadBudgetBytes({
              mode: "percent",
              percent: preloadPercent,
              totalSizeBytes: contentLength,
            })
          : initialBudgetBytes;

      if (!response.body) {
        const buf = new Uint8Array(await response.arrayBuffer());
        if (controller.signal.aborted || inFlight?.controller !== controller) {
          return;
        }
        if (buf.byteLength > 0 && buf.byteLength <= effectiveBudget) {
          const mimeType =
            headerType.split(";")[0]?.trim() ||
            defaultMimeForCodec(track.playback?.codec);
          const blob = new Blob([buf], { type: mimeType });
          const blobUrl = createObjectURL(blob);
          if (cachedEntry && cachedEntry.blobUrl !== blobUrl) {
            evictCachedEntry();
          }
          cachedEntry = {
            trackId: track.id,
            sourceUrl: url,
            blobUrl,
            byteLength: buf.byteLength,
            mimeType,
            codec: track.playback?.codec ?? null,
            bitrate: track.playback?.bitrate ?? null,
            previewOnly: Boolean(track.playback?.preview_only),
          };
          completedBudgets.set(attemptKey, Infinity);
        } else {
          completedBudgets.set(
            attemptKey,
            Math.max(completedBudgets.get(attemptKey) ?? 0, effectiveBudget),
          );
        }
        return;
      }

      reader = response.body.getReader();
      const chunks: Uint8Array[] = [];
      let bytesRead = 0;
      let isComplete = false;

      while (true) {
        if (controller.signal.aborted || inFlight?.controller !== controller) {
          await reader.cancel().catch(() => {});
          return;
        }
        const { done, value } = await reader.read();
        if (done) {
          isComplete = true;
          break;
        }
        if (value && value.byteLength > 0) {
          chunks.push(value);
          bytesRead += value.byteLength;
          const reachedExactEof =
            contentLength > 0 && bytesRead === contentLength;
          if (bytesRead >= effectiveBudget && !reachedExactEof) {
            await reader.cancel().catch(() => {});
            completedBudgets.set(
              attemptKey,
              Math.max(completedBudgets.get(attemptKey) ?? 0, effectiveBudget),
            );
            return;
          }
        }
      }

      if (
        !isComplete ||
        bytesRead <= 0 ||
        controller.signal.aborted ||
        inFlight?.controller !== controller
      ) {
        return;
      }

      const mimeType =
        headerType.split(";")[0]?.trim() ||
        defaultMimeForCodec(track.playback?.codec);
      const blob = new Blob(chunks as BlobPart[], { type: mimeType });
      const blobUrl = createObjectURL(blob);
      if (cachedEntry && cachedEntry.blobUrl !== blobUrl) {
        evictCachedEntry();
      }
      cachedEntry = {
        trackId: track.id,
        sourceUrl: url,
        blobUrl,
        byteLength: bytesRead,
        mimeType,
        codec: track.playback?.codec ?? null,
        bitrate: track.playback?.bitrate ?? null,
        previewOnly: Boolean(track.playback?.preview_only),
      };
      completedBudgets.set(attemptKey, Infinity);
    } catch (error) {
      if (
        controller.signal.aborted ||
        (error instanceof Error && error.name === "AbortError")
      ) {
        return;
      }
      completedBudgets.set(
        attemptKey,
        Math.max(completedBudgets.get(attemptKey) ?? 0, initialBudgetBytes),
      );
    } finally {
      if (reader) {
        try {
          reader.releaseLock();
        } catch {
          /* Ignore lock release failures. */
        }
      }
      if (inFlight?.controller === controller) {
        inFlight = null;
      }
    }
  }

  function schedule(params: PreloadScheduleParams) {
    const mode = sanitizePreloadMode(params.preloadMode);
    if (mode === "metadata") {
      abortInFlight();
      return;
    }

    const { currentTrack, activeAudioUrl, nextTrack, bufferState } = params;
    if (!currentTrack || !nextTrack) {
      abortInFlight();
      return;
    }

    // Never re-download the currently playing track.
    if (nextTrack.id === currentTrack.id) {
      abortInFlight();
      return;
    }

    if (
      nextTrack.pay_required ||
      (typeof nextTrack.episodes === "number" && nextTrack.episodes !== 0)
    ) {
      abortInFlight();
      return;
    }

    const stable = isCurrentTrackBufferStable({
      hasActiveAudio: bufferState.hasActiveAudio,
      isBuffering: bufferState.isBuffering,
      isLocalCached: bufferState.isLocalCached,
      currentTimeSec: params.currentTimeSec,
      bufferedSec: bufferState.bufferedSec,
      durationSec: params.durationSec,
    });
    if (!stable) {
      abortInFlight();
      return;
    }

    if (
      nextTrack.playback?.state !== "ready" ||
      !isSafePreloadUrl(nextTrack.playback.url)
    ) {
      abortInFlight();
      return;
    }
    if (
      params.canPlayCodec &&
      nextTrack.playback.codec &&
      !params.canPlayCodec(nextTrack.playback.codec)
    ) {
      abortInFlight();
      return;
    }

    const targetUrl = nextTrack.playback.url.trim();
    const targetKey = normalizePreloadUrlKey(targetUrl);
    const activeKey = normalizePreloadUrlKey(activeAudioUrl);
    if (activeKey && targetKey && activeKey === targetKey) {
      abortInFlight();
      return;
    }

    if (getCachedTrack(nextTrack.id, targetUrl)) {
      abortInFlight();
      return;
    }

    const attemptKey = `${nextTrack.id}|${targetKey || targetUrl}`;
    const knownSize =
      trackSize(nextTrack) ?? knownContentLengths.get(attemptKey);
    const budgetBytes = computePreloadBudgetBytes({
      mode,
      sizeMb: params.preloadSizeMb,
      percent: params.preloadPercent,
      totalSizeBytes: knownSize,
      durationSec: nextTrack.duration,
      bitrateKbps: nextTrack.playback.bitrate,
      codec: nextTrack.playback.codec,
    });
    if (budgetBytes <= 0) {
      abortInFlight();
      return;
    }

    if (
      inFlight &&
      inFlight.trackId === nextTrack.id &&
      inFlight.url === targetUrl &&
      inFlight.budgetBytes === budgetBytes
    ) {
      return;
    }

    const alreadyAttemptedBudget = completedBudgets.get(attemptKey) ?? 0;
    if (alreadyAttemptedBudget >= budgetBytes) {
      abortInFlight();
      return;
    }

    abortInFlight();
    const controller = new AbortController();
    inFlight = {
      trackId: nextTrack.id,
      url: targetUrl,
      budgetBytes,
      controller,
    };

    void runPreload({
      track: nextTrack,
      url: targetUrl,
      preloadMode: mode,
      preloadPercent: params.preloadPercent,
      initialBudgetBytes: budgetBytes,
      controller,
      attemptKey,
    });
  }

  function destroy() {
    abortInFlight();
    evictCachedEntry();
    releaseActiveBlob();
    completedBudgets.clear();
    knownContentLengths.clear();
  }

  return {
    schedule,
    abortInFlight,
    getCachedTrack,
    claimCachedBlob,
    releaseActiveBlob,
    destroy,
    getInFlightTrackId: () => inFlight?.trackId ?? null,
    hasActiveBlob: () => Boolean(inUseBlobUrl),
  };
}

export const playbackPreloader = createPlaybackPreloader();
