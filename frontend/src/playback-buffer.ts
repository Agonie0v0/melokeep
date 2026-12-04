export interface TimeRangesLike {
  length: number;
  start(index: number): number;
  end(index: number): number;
}

export interface ResourceTimingEntryLike {
  name: string;
  transferSize?: number;
  duration?: number;
  responseStart?: number;
  responseEnd?: number;
  encodedBodySize?: number;
  decodedBodySize?: number;
  initiatorType?: string;
}

export interface AudioElementLike {
  buffered?: TimeRangesLike | null;
  currentTime: number;
  duration: number;
  paused: boolean;
  ended: boolean;
  readyState: number;
  src?: string;
  getAttribute?: (name: string) => string | null;
}

export interface PlaybackBufferState {
  bufferedSec: number;
  bufferedPct: number;
  networkBytesPerSec: number;
  isBuffering: boolean;
  isLocalCached: boolean;
  hasActiveAudio: boolean;
}

export interface BufferedSpeedEstimateInput {
  prevBufferedSec: number;
  nextBufferedSec: number;
  elapsedMs: number;
  bitrateKbps?: number | null;
  totalSizeBytes?: number | null;
  durationSec?: number | null;
}

export interface ActiveAudioMeta {
  url: string | null;
  isLocalCached?: boolean;
  bitrateKbps?: number | null;
  totalSizeBytes?: number | null;
  durationSec?: number | null;
}

export interface PlaybackBufferStatusDisplay {
  text: string;
  tone: "cached" | "buffering" | "downloading" | "buffered";
  title: string;
}

const DEFAULT_FALLBACK_BITRATE_KBPS = 192;
const STALL_TIMEOUT_MS = 2000;
const RESOURCE_PRIORITY_WINDOW_MS = 1500;
const WATCHDOG_INTERVAL_MS = 500;

export const INITIAL_PLAYBACK_BUFFER_STATE: PlaybackBufferState = {
  bufferedSec: 0,
  bufferedPct: 0,
  networkBytesPerSec: 0,
  isBuffering: false,
  isLocalCached: false,
  hasActiveAudio: false,
};

function parseComparableUrl(rawUrl: string | null | undefined): {
  pathAndQuery: string;
  origin: string | null;
} | null {
  if (typeof rawUrl !== "string") return null;
  const trimmed = rawUrl.trim();
  if (!trimmed) return null;
  const lower = trimmed.toLowerCase();
  if (
    lower.startsWith("blob:") ||
    lower.startsWith("data:") ||
    lower.startsWith("javascript:")
  ) {
    return null;
  }
  const hasExplicitOrigin = /^[a-z][a-z0-9+.-]*:\/\//i.test(trimmed);
  try {
    const parsed = new URL(trimmed, "http://localhost");
    return {
      pathAndQuery: `${parsed.pathname}${parsed.search}`,
      origin: hasExplicitOrigin ? parsed.origin : null,
    };
  } catch {
    return { pathAndQuery: trimmed, origin: null };
  }
}

export function normalizeUrlPathAndQuery(
  url: string | null | undefined,
): string {
  return parseComparableUrl(url)?.pathAndQuery ?? "";
}

export function computeBufferedEndSec(
  buffered: TimeRangesLike | null | undefined,
  currentTime: number,
  duration?: number,
): number {
  if (!buffered || !Number.isFinite(buffered.length) || buffered.length <= 0) {
    return 0;
  }
  const cur = Number.isFinite(currentTime) && currentTime > 0 ? currentTime : 0;
  let bestEnd = 0;

  for (let i = 0; i < buffered.length; i++) {
    let start: number;
    let end: number;
    try {
      start = buffered.start(i);
      end = buffered.end(i);
    } catch {
      continue;
    }
    if (!Number.isFinite(start) || !Number.isFinite(end) || end < start) {
      continue;
    }
    if (start <= cur + 0.5 && end >= cur - 0.25) {
      bestEnd = Math.max(bestEnd, end);
    }
  }

  if (
    typeof duration === "number" &&
    Number.isFinite(duration) &&
    duration > 0
  ) {
    return Math.min(duration, Math.max(0, bestEnd));
  }
  return Math.max(0, bestEnd);
}

export function formatNetworkSpeed(bytesPerSec: number): string {
  if (!Number.isFinite(bytesPerSec) || bytesPerSec <= 0) {
    return "0 KB/s";
  }
  const KIB = 1024;
  const MIB = 1024 * KIB;
  const GIB = 1024 * MIB;
  if (bytesPerSec >= GIB) {
    return `${(bytesPerSec / GIB).toFixed(2)} GB/s`;
  }
  if (bytesPerSec >= MIB) {
    return `${(bytesPerSec / MIB).toFixed(1)} MB/s`;
  }
  if (bytesPerSec >= KIB) {
    return `${Math.round(bytesPerSec / KIB)} KB/s`;
  }
  return `${Math.round(bytesPerSec)} B/s`;
}

export function extractResourceTransferSpeed(
  entry: ResourceTimingEntryLike | null | undefined,
  activeUrlPathAndQuery: string,
): number | null {
  if (!entry || !activeUrlPathAndQuery) return null;
  if (
    entry.initiatorType === "fetch" ||
    entry.initiatorType === "xmlhttprequest"
  ) {
    return null;
  }
  const activeUrl = parseComparableUrl(activeUrlPathAndQuery);
  const entryUrl = parseComparableUrl(entry.name);
  if (!activeUrl || !entryUrl) return null;
  if (entryUrl.pathAndQuery !== activeUrl.pathAndQuery) return null;
  if (
    activeUrl.origin &&
    entryUrl.origin &&
    activeUrl.origin !== entryUrl.origin
  ) {
    return null;
  }

  const transferSize = entry.transferSize;
  if (
    typeof transferSize !== "number" ||
    !Number.isFinite(transferSize) ||
    transferSize <= 0
  ) {
    return null;
  }
  if (
    entry.encodedBodySize === 0 &&
    entry.decodedBodySize === 0 &&
    transferSize < 512
  ) {
    return null;
  }

  const rawDurationMs =
    typeof entry.duration === "number" &&
    Number.isFinite(entry.duration) &&
    entry.duration > 0
      ? entry.duration
      : typeof entry.responseEnd === "number" &&
          typeof entry.responseStart === "number" &&
          Number.isFinite(entry.responseEnd) &&
          Number.isFinite(entry.responseStart) &&
          entry.responseEnd > entry.responseStart
        ? entry.responseEnd - entry.responseStart
        : 0;
  if (rawDurationMs <= 0) return null;

  const durationSec = Math.max(rawDurationMs / 1000, 0.001);
  return transferSize / durationSec;
}

export function estimateBufferedSpeed(
  input: BufferedSpeedEstimateInput,
): number {
  const {
    prevBufferedSec,
    nextBufferedSec,
    elapsedMs,
    bitrateKbps,
    totalSizeBytes,
    durationSec,
  } = input;
  if (
    !Number.isFinite(prevBufferedSec) ||
    !Number.isFinite(nextBufferedSec) ||
    !Number.isFinite(elapsedMs) ||
    nextBufferedSec <= prevBufferedSec ||
    elapsedMs <= 0
  ) {
    return 0;
  }

  let mediaBytesPerSec: number;
  if (
    typeof totalSizeBytes === "number" &&
    Number.isFinite(totalSizeBytes) &&
    totalSizeBytes > 0 &&
    typeof durationSec === "number" &&
    Number.isFinite(durationSec) &&
    durationSec > 0
  ) {
    mediaBytesPerSec = totalSizeBytes / durationSec;
  } else if (
    typeof bitrateKbps === "number" &&
    Number.isFinite(bitrateKbps) &&
    bitrateKbps > 0
  ) {
    mediaBytesPerSec = (bitrateKbps * 1000) / 8;
  } else {
    mediaBytesPerSec = (DEFAULT_FALLBACK_BITRATE_KBPS * 1000) / 8;
  }

  const deltaBufferedSec = nextBufferedSec - prevBufferedSec;
  const elapsedSec = Math.max(elapsedMs / 1000, 0.05);
  return Math.round((deltaBufferedSec * mediaBytesPerSec) / elapsedSec);
}

export function formatPlaybackBufferStatus(
  state: PlaybackBufferState,
): PlaybackBufferStatusDisplay | null {
  if (!state.hasActiveAudio) return null;
  if (state.isLocalCached) {
    return {
      text: "已缓存",
      tone: "cached",
      title: "下一曲已完整缓存在本地，不消耗额外流量",
    };
  }
  const speedText = formatNetworkSpeed(state.networkBytesPerSec);
  const pct = Math.round(Math.min(100, Math.max(0, state.bufferedPct || 0)));
  if (state.isBuffering) {
    return {
      text: `缓冲中 · ${speedText}`,
      tone: "buffering",
      title: `正在缓冲音频 · 已缓冲 ${pct}% · 当前网速 ${speedText}`,
    };
  }
  if (state.networkBytesPerSec > 0) {
    return {
      text: `↓ ${speedText}`,
      tone: "downloading",
      title: `正在流式缓冲 · 已缓冲 ${pct}% · 当前网速 ${speedText}`,
    };
  }
  if (pct > 0) {
    return {
      text: `已缓冲 ${pct}%`,
      tone: "buffered",
      title: `本地已缓冲 ${pct}%`,
    };
  }
  return null;
}

export interface PlaybackBufferStoreDeps {
  now?: () => number;
}

export function createPlaybackBufferStore(deps: PlaybackBufferStoreDeps = {}) {
  const now = deps.now ?? (() => Date.now());
  const listeners = new Set<() => void>();
  let snapshot: PlaybackBufferState = INITIAL_PLAYBACK_BUFFER_STATE;

  let activePathAndQuery = "";
  let activeCompareUrl = "";
  let activeBitrateKbps: number | null = null;
  let activeTotalSizeBytes: number | null = null;
  let activeDurationSec = 0;

  let lastGrowthAtMs = 0;
  let lastBufferedSampleSec = 0;
  let lastBufferedSampleAtMs = 0;
  let lastResourceSpeedAtMs = 0;
  let stalledExplicitly = false;

  let lastCurrentTimeSec = 0;
  let lastPaused = true;
  let lastEnded = false;
  let lastReadyState = 0;

  let observer: PerformanceObserver | null = null;
  let watchdogId: ReturnType<typeof setInterval> | null = null;

  function emit(next: PlaybackBufferState) {
    if (
      next.bufferedSec === snapshot.bufferedSec &&
      next.bufferedPct === snapshot.bufferedPct &&
      next.networkBytesPerSec === snapshot.networkBytesPerSec &&
      next.isBuffering === snapshot.isBuffering &&
      next.isLocalCached === snapshot.isLocalCached &&
      next.hasActiveAudio === snapshot.hasActiveAudio
    ) {
      return;
    }
    snapshot = next;
    for (const listener of listeners) {
      listener();
    }
  }

  function stopWatchdog() {
    if (watchdogId !== null) {
      clearInterval(watchdogId);
      watchdogId = null;
    }
  }

  function ensureWatchdog() {
    if (
      watchdogId !== null ||
      !snapshot.hasActiveAudio ||
      snapshot.isLocalCached ||
      typeof setInterval !== "function"
    ) {
      return;
    }
    watchdogId = setInterval(() => {
      tickWatchdog();
    }, WATCHDOG_INTERVAL_MS);
  }

  function computePct(bufferedSec: number, durationSec: number): number {
    if (!(durationSec > 0)) return 0;
    const raw = (bufferedSec / durationSec) * 100;
    const clamped = Math.min(100, Math.max(0, raw));
    return Math.round(clamped * 10) / 10;
  }

  function isPlaybackHungry(): boolean {
    if (
      !snapshot.hasActiveAudio ||
      snapshot.isLocalCached ||
      lastPaused ||
      lastEnded
    ) {
      return false;
    }
    const isFullyBuffered =
      activeDurationSec > 0 &&
      (snapshot.bufferedPct >= 99 ||
        snapshot.bufferedSec >= activeDurationSec - 0.5);
    if (isFullyBuffered) return false;
    const aheadSec = Math.max(0, snapshot.bufferedSec - lastCurrentTimeSec);
    return lastReadyState < 3 || aheadSec < 1.5;
  }

  function tickWatchdog() {
    if (!snapshot.hasActiveAudio || snapshot.isLocalCached) {
      stopWatchdog();
      return;
    }
    const currentNow = now();
    const idleMs = lastGrowthAtMs > 0 ? currentNow - lastGrowthAtMs : 0;
    if (idleMs >= STALL_TIMEOUT_MS) {
      const nextBuffering = stalledExplicitly || isPlaybackHungry();
      emit({
        ...snapshot,
        networkBytesPerSec: 0,
        isBuffering: nextBuffering,
      });
    }
  }

  function handlePerformanceEntries(
    entries: readonly ResourceTimingEntryLike[],
  ) {
    if (
      !snapshot.hasActiveAudio ||
      snapshot.isLocalCached ||
      !activeCompareUrl ||
      !entries.length
    ) {
      return;
    }
    const currentNow = now();
    let matchedSpeed: number | null = null;
    for (const entry of entries) {
      const speed = extractResourceTransferSpeed(entry, activeCompareUrl);
      if (speed !== null && Number.isFinite(speed) && speed > 0) {
        matchedSpeed = speed;
      }
    }
    if (matchedSpeed !== null) {
      lastResourceSpeedAtMs = currentNow;
      lastGrowthAtMs = currentNow;
      stalledExplicitly = false;
      emit({
        ...snapshot,
        networkBytesPerSec: Math.round(matchedSpeed),
        isBuffering: false,
      });
      ensureWatchdog();
    }
  }

  function startObserver(): () => void {
    if (observer || typeof PerformanceObserver === "undefined") {
      return () => stopObserver();
    }
    try {
      const instance = new PerformanceObserver((list) => {
        handlePerformanceEntries(
          list.getEntries() as unknown as ResourceTimingEntryLike[],
        );
      });
      instance.observe({ type: "resource", buffered: false });
      observer = instance;
    } catch {
      observer = null;
    }
    return () => stopObserver();
  }

  function stopObserver() {
    if (observer) {
      try {
        observer.disconnect();
      } catch {
        /* Ignore observer cleanup errors. */
      }
      observer = null;
    }
    stopWatchdog();
  }

  function setActiveAudio(meta: ActiveAudioMeta) {
    if (!meta.url || !meta.url.trim()) {
      reset();
      return;
    }
    const currentNow = now();
    const isLocalCached = Boolean(meta.isLocalCached);
    const dur =
      typeof meta.durationSec === "number" &&
      Number.isFinite(meta.durationSec) &&
      meta.durationSec > 0
        ? meta.durationSec
        : 0;

    activeCompareUrl = isLocalCached ? "" : meta.url.trim();
    activePathAndQuery = isLocalCached
      ? ""
      : normalizeUrlPathAndQuery(meta.url);
    activeBitrateKbps =
      typeof meta.bitrateKbps === "number" &&
      Number.isFinite(meta.bitrateKbps) &&
      meta.bitrateKbps > 0
        ? meta.bitrateKbps
        : null;
    activeTotalSizeBytes =
      typeof meta.totalSizeBytes === "number" &&
      Number.isFinite(meta.totalSizeBytes) &&
      meta.totalSizeBytes > 0
        ? meta.totalSizeBytes
        : null;
    activeDurationSec = dur;

    lastGrowthAtMs = currentNow;
    lastBufferedSampleSec = isLocalCached ? dur : 0;
    lastBufferedSampleAtMs = currentNow;
    lastResourceSpeedAtMs = 0;
    stalledExplicitly = false;
    lastCurrentTimeSec = 0;
    lastPaused = false;
    lastEnded = false;
    lastReadyState = isLocalCached ? 4 : 0;

    if (isLocalCached) {
      stopWatchdog();
      emit({
        bufferedSec: dur,
        bufferedPct: dur > 0 ? 100 : 0,
        networkBytesPerSec: 0,
        isBuffering: false,
        isLocalCached: true,
        hasActiveAudio: true,
      });
      return;
    }

    emit({
      bufferedSec: 0,
      bufferedPct: 0,
      networkBytesPerSec: 0,
      isBuffering: false,
      isLocalCached: false,
      hasActiveAudio: true,
    });
    if (activePathAndQuery) {
      ensureWatchdog();
    }
  }

  function syncFromAudio(
    audio: AudioElementLike | null | undefined,
    options: { event?: string; durationSec?: number } = {},
  ) {
    if (!audio) return;
    const rawSrc =
      audio.getAttribute?.("src") ??
      (typeof audio.src === "string" ? audio.src : "");
    if (!rawSrc && !snapshot.hasActiveAudio) {
      return;
    }

    const currentNow = now();
    const curTime =
      Number.isFinite(audio.currentTime) && audio.currentTime > 0
        ? audio.currentTime
        : 0;
    const dur =
      Number.isFinite(audio.duration) && audio.duration > 0
        ? audio.duration
        : typeof options.durationSec === "number" &&
            Number.isFinite(options.durationSec) &&
            options.durationSec > 0
          ? options.durationSec
          : activeDurationSec;
    if (dur > 0) {
      activeDurationSec = dur;
    }

    lastCurrentTimeSec = curTime;
    lastPaused = Boolean(audio.paused);
    lastEnded = Boolean(audio.ended);
    lastReadyState = Number.isFinite(audio.readyState) ? audio.readyState : 0;

    if (snapshot.isLocalCached) {
      const cachedSec = dur > 0 ? dur : snapshot.bufferedSec;
      emit({
        bufferedSec: cachedSec,
        bufferedPct: dur > 0 ? 100 : 0,
        networkBytesPerSec: 0,
        isBuffering: false,
        isLocalCached: true,
        hasActiveAudio: true,
      });
      return;
    }

    const eventName = options.event ?? "";
    const rawBufferedEnd = computeBufferedEndSec(audio.buffered, curTime, dur);
    const bufferedSec = Math.round(rawBufferedEnd * 100) / 100;
    const bufferedPct = computePct(bufferedSec, dur);

    if (eventName === "seeked") {
      lastBufferedSampleSec = bufferedSec;
      lastBufferedSampleAtMs = currentNow;
    }

    let nextSpeed = snapshot.networkBytesPerSec;
    let nextBuffering = snapshot.isBuffering;

    const grew = bufferedSec > lastBufferedSampleSec + 0.05;
    if (grew) {
      const elapsedMs = currentNow - lastBufferedSampleAtMs;
      const resourceFresh =
        lastResourceSpeedAtMs > 0 &&
        currentNow - lastResourceSpeedAtMs <= RESOURCE_PRIORITY_WINDOW_MS;
      if (!resourceFresh && elapsedMs > 0) {
        const estimated = estimateBufferedSpeed({
          prevBufferedSec: lastBufferedSampleSec,
          nextBufferedSec: bufferedSec,
          elapsedMs,
          bitrateKbps: activeBitrateKbps,
          totalSizeBytes: activeTotalSizeBytes,
          durationSec: dur,
        });
        if (estimated > 0) {
          nextSpeed = estimated;
        }
      }
      lastBufferedSampleSec = bufferedSec;
      lastBufferedSampleAtMs = currentNow;
      lastGrowthAtMs = currentNow;
      stalledExplicitly = false;
      nextBuffering = false;
    } else if (bufferedSec < lastBufferedSampleSec - 0.5) {
      lastBufferedSampleSec = bufferedSec;
      lastBufferedSampleAtMs = currentNow;
    }

    if (
      eventName === "playing" ||
      eventName === "canplay" ||
      eventName === "loadeddata"
    ) {
      stalledExplicitly = false;
      nextBuffering = false;
    } else if (
      lastGrowthAtMs > 0 &&
      currentNow - lastGrowthAtMs >= STALL_TIMEOUT_MS
    ) {
      nextSpeed = 0;
      if (stalledExplicitly || isPlaybackHungry()) {
        nextBuffering = true;
      }
    }

    emit({
      bufferedSec,
      bufferedPct,
      networkBytesPerSec: nextSpeed,
      isBuffering: nextBuffering,
      isLocalCached: false,
      hasActiveAudio: true,
    });
    ensureWatchdog();
  }

  function markBuffering(audio?: AudioElementLike | null) {
    if (!snapshot.hasActiveAudio || snapshot.isLocalCached) return;
    if (audio) {
      lastCurrentTimeSec =
        Number.isFinite(audio.currentTime) && audio.currentTime > 0
          ? audio.currentTime
          : lastCurrentTimeSec;
      lastPaused = Boolean(audio.paused);
      lastEnded = Boolean(audio.ended);
      lastReadyState = Number.isFinite(audio.readyState)
        ? audio.readyState
        : lastReadyState;
    }
    stalledExplicitly = true;
    emit({
      ...snapshot,
      networkBytesPerSec: 0,
      isBuffering: true,
    });
  }

  function reset() {
    stopWatchdog();
    activePathAndQuery = "";
    activeCompareUrl = "";
    activeBitrateKbps = null;
    activeTotalSizeBytes = null;
    activeDurationSec = 0;
    lastGrowthAtMs = 0;
    lastBufferedSampleSec = 0;
    lastBufferedSampleAtMs = 0;
    lastResourceSpeedAtMs = 0;
    stalledExplicitly = false;
    lastCurrentTimeSec = 0;
    lastPaused = true;
    lastEnded = false;
    lastReadyState = 0;
    emit(INITIAL_PLAYBACK_BUFFER_STATE);
  }

  return {
    get: (): PlaybackBufferState => snapshot,
    subscribe: (listener: () => void) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    startObserver,
    stopObserver,
    handlePerformanceEntries,
    setActiveAudio,
    syncFromAudio,
    markBuffering,
    tickWatchdog,
    reset,
  };
}

export const playbackBuffer = createPlaybackBufferStore();
