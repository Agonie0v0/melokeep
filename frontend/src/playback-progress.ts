import type { Track } from "./types.ts";

export interface PlaybackProgressItem {
  track_key: string;
  track_id: string;
  source: string;
  source_id: string;
  title: string;
  artist: string;
  album: string;
  cover: string;
  position_ms: number;
  duration_ms: number;
  completed: boolean;
  client_updated_at: number;
  updated_at: number;
}

export interface PlaybackProgressUpsertPayload {
  track_id: string;
  source?: string;
  source_id?: string;
  title?: string;
  artist?: string;
  album?: string;
  cover?: string;
  position_ms: number;
  duration_ms: number;
  completed?: boolean;
  client_updated_at?: number;
}

export interface PlaybackProgressListResponse {
  items: PlaybackProgressItem[];
}

export interface PlaybackProgressLookupResponse {
  found: boolean;
  track_key: string;
  item: PlaybackProgressItem | null;
}

export interface PlaybackProgressWriteResponse {
  ok: boolean;
  ignored?: boolean;
  item: PlaybackProgressItem | null;
}

export interface PlaybackProgressDeleteResponse {
  ok: boolean;
  deleted: boolean;
  deleted_count?: number;
  track_key: string;
}

export interface ContinueListeningPrefs {
  enabled: boolean;
  resumeMinDurationSec: number;
  lastActiveResumeMinDurationSec: number;
  showEntry: boolean;
  autoResumeOnPlay: boolean;
  recordOnManualSkip: boolean;
  minRecordPositionSec: number;
}

export const RESUME_MIN_DURATION_OPTIONS = [
  -1, 0, 180, 300, 600, 1800,
] as const;
export const DEFAULT_RESUME_MIN_DURATION_SEC = 600;
export const RESUME_MIN_DURATION_MAX_SEC = 3600;

export const MIN_RECORD_POSITION_OPTIONS = [15, 30, 60] as const;
export const DEFAULT_MIN_RECORD_POSITION_SEC = 30;
export const MIN_RECORD_POSITION_MIN_SEC = 5;
export const MIN_RECORD_POSITION_MAX_SEC = 300;

const PROGRESS_REPORT_MIN_DELTA_MS = 3000;
const MIN_AUTO_RESUME_POSITION_MS = 5000;

export const DEFAULT_CONTINUE_LISTENING_PREFS: ContinueListeningPrefs = {
  enabled: true,
  resumeMinDurationSec: DEFAULT_RESUME_MIN_DURATION_SEC,
  lastActiveResumeMinDurationSec: DEFAULT_RESUME_MIN_DURATION_SEC,
  showEntry: true,
  autoResumeOnPlay: true,
  recordOnManualSkip: false,
  minRecordPositionSec: DEFAULT_MIN_RECORD_POSITION_SEC,
};

export function formatResumeMinDurationLabel(seconds: number): string {
  const clean = sanitizeResumeMinDurationSec(seconds);
  if (clean < 0) return "关闭";
  if (clean === 0) return "全部音频";
  if (clean % 60 === 0) return `≥${clean / 60} 分钟`;
  return `≥${clean} 秒`;
}

export function formatResumeMinDurationShortLabel(seconds: number): string {
  const clean = sanitizeResumeMinDurationSec(seconds);
  if (clean < 0) return "关闭";
  if (clean === 0) return "全部";
  if (clean % 60 === 0) return `≥${clean / 60}分`;
  return `≥${clean}秒`;
}

export function formatMinRecordPositionLabel(seconds: number): string {
  const clean = sanitizeMinRecordPositionSec(seconds);
  return `${clean}秒`;
}

function parseOptionalNumeric(value: unknown): number | undefined {
  if (
    value === null ||
    value === undefined ||
    typeof value === "boolean" ||
    typeof value === "object"
  ) {
    return undefined;
  }
  if (typeof value === "string" && value.trim() === "") {
    return undefined;
  }
  const n = Number(value);
  return Number.isFinite(n) ? n : undefined;
}

export function sanitizeResumeMinDurationSec(
  value: unknown,
  fallback: number = DEFAULT_RESUME_MIN_DURATION_SEC,
): number {
  const n = parseOptionalNumeric(value);
  if (n === undefined) return fallback;
  const rounded = Math.round(n);
  if (rounded <= -1) return -1;
  if (rounded === 0) return 0;
  return Math.min(RESUME_MIN_DURATION_MAX_SEC, rounded);
}

export function sanitizeMinRecordPositionSec(
  value: unknown,
  fallback: number = DEFAULT_MIN_RECORD_POSITION_SEC,
): number {
  const n = parseOptionalNumeric(value);
  if (n === undefined) return fallback;
  const rounded = Math.round(n);
  return Math.min(
    MIN_RECORD_POSITION_MAX_SEC,
    Math.max(MIN_RECORD_POSITION_MIN_SEC, rounded),
  );
}

function parseOptionalResumeMinDurationSec(value: unknown): number | undefined {
  const n = parseOptionalNumeric(value);
  if (n === undefined) return undefined;
  const rounded = Math.round(n);
  if (rounded <= -1) return -1;
  if (rounded === 0) return 0;
  return Math.min(RESUME_MIN_DURATION_MAX_SEC, rounded);
}

function parseOptionalActiveResumeMinDurationSec(
  value: unknown,
): number | undefined {
  const parsed = parseOptionalResumeMinDurationSec(value);
  return parsed !== undefined && parsed >= 0 ? parsed : undefined;
}

export function isContinueListeningFeatureEnabled(
  prefs: Pick<ContinueListeningPrefs, "enabled" | "resumeMinDurationSec">,
): boolean {
  return prefs.enabled && prefs.resumeMinDurationSec >= 0;
}

export function effectiveResumeMinDurationSec(
  prefs: Pick<ContinueListeningPrefs, "enabled" | "resumeMinDurationSec">,
): number {
  return isContinueListeningFeatureEnabled(prefs)
    ? sanitizeResumeMinDurationSec(prefs.resumeMinDurationSec)
    : -1;
}

export function normalizeContinueListeningPrefs(
  raw: Partial<ContinueListeningPrefs> | null | undefined,
  fallback: ContinueListeningPrefs = DEFAULT_CONTINUE_LISTENING_PREFS,
): ContinueListeningPrefs {
  const fallbackLastActive =
    parseOptionalActiveResumeMinDurationSec(
      fallback.lastActiveResumeMinDurationSec,
    ) ??
    parseOptionalActiveResumeMinDurationSec(fallback.resumeMinDurationSec) ??
    DEFAULT_RESUME_MIN_DURATION_SEC;
  const fallbackEnabled =
    typeof fallback.enabled === "boolean"
      ? fallback.enabled &&
        sanitizeResumeMinDurationSec(fallback.resumeMinDurationSec) >= 0
      : DEFAULT_CONTINUE_LISTENING_PREFS.enabled;
  const fallbackThreshold = fallbackEnabled
    ? sanitizeResumeMinDurationSec(
        fallback.resumeMinDurationSec,
        fallbackLastActive,
      )
    : -1;
  const cleanFallback: ContinueListeningPrefs = {
    enabled: fallbackEnabled,
    resumeMinDurationSec: fallbackThreshold,
    lastActiveResumeMinDurationSec:
      fallbackThreshold >= 0 ? fallbackThreshold : fallbackLastActive,
    showEntry:
      typeof fallback.showEntry === "boolean"
        ? fallback.showEntry
        : DEFAULT_CONTINUE_LISTENING_PREFS.showEntry,
    autoResumeOnPlay:
      typeof fallback.autoResumeOnPlay === "boolean"
        ? fallback.autoResumeOnPlay
        : DEFAULT_CONTINUE_LISTENING_PREFS.autoResumeOnPlay,
    recordOnManualSkip:
      typeof fallback.recordOnManualSkip === "boolean"
        ? fallback.recordOnManualSkip
        : DEFAULT_CONTINUE_LISTENING_PREFS.recordOnManualSkip,
    minRecordPositionSec: sanitizeMinRecordPositionSec(
      fallback.minRecordPositionSec,
      DEFAULT_MIN_RECORD_POSITION_SEC,
    ),
  };

  if (!raw || typeof raw !== "object") {
    return { ...cleanFallback };
  }

  const hasEnabled = typeof raw.enabled === "boolean";
  const parsedThreshold = parseOptionalResumeMinDurationSec(
    raw.resumeMinDurationSec,
  );
  const parsedLastActive = parseOptionalActiveResumeMinDurationSec(
    raw.lastActiveResumeMinDurationSec,
  );
  const remembered =
    parsedLastActive ??
    (cleanFallback.resumeMinDurationSec >= 0
      ? cleanFallback.resumeMinDurationSec
      : cleanFallback.lastActiveResumeMinDurationSec);

  let enabled = cleanFallback.enabled;
  let resumeMinDurationSec = cleanFallback.resumeMinDurationSec;
  let lastActiveResumeMinDurationSec = remembered;

  if (hasEnabled && parsedThreshold !== undefined) {
    if (!raw.enabled || parsedThreshold < 0) {
      enabled = false;
      resumeMinDurationSec = -1;
      lastActiveResumeMinDurationSec =
        parsedLastActive ??
        (parsedThreshold >= 0 ? parsedThreshold : remembered);
    } else {
      enabled = true;
      resumeMinDurationSec = parsedThreshold;
      lastActiveResumeMinDurationSec = parsedThreshold;
    }
  } else if (parsedThreshold !== undefined) {
    if (parsedThreshold < 0) {
      enabled = false;
      resumeMinDurationSec = -1;
      lastActiveResumeMinDurationSec = remembered;
    } else {
      enabled = true;
      resumeMinDurationSec = parsedThreshold;
      lastActiveResumeMinDurationSec = parsedThreshold;
    }
  } else if (hasEnabled) {
    if (!raw.enabled) {
      enabled = false;
      resumeMinDurationSec = -1;
      lastActiveResumeMinDurationSec = remembered;
    } else {
      const restored =
        cleanFallback.resumeMinDurationSec >= 0
          ? cleanFallback.resumeMinDurationSec
          : remembered;
      enabled = true;
      resumeMinDurationSec = restored;
      lastActiveResumeMinDurationSec = restored;
    }
  } else if (parsedLastActive !== undefined && !enabled) {
    lastActiveResumeMinDurationSec = parsedLastActive;
  }

  return {
    enabled,
    resumeMinDurationSec,
    lastActiveResumeMinDurationSec,
    showEntry:
      typeof raw.showEntry === "boolean"
        ? raw.showEntry
        : cleanFallback.showEntry,
    autoResumeOnPlay:
      typeof raw.autoResumeOnPlay === "boolean"
        ? raw.autoResumeOnPlay
        : cleanFallback.autoResumeOnPlay,
    recordOnManualSkip:
      typeof raw.recordOnManualSkip === "boolean"
        ? raw.recordOnManualSkip
        : cleanFallback.recordOnManualSkip,
    minRecordPositionSec: sanitizeMinRecordPositionSec(
      raw.minRecordPositionSec,
      cleanFallback.minRecordPositionSec,
    ),
  };
}

export function updateContinueListeningPrefs(
  current: ContinueListeningPrefs,
  patch: Partial<ContinueListeningPrefs>,
): ContinueListeningPrefs {
  const base = normalizeContinueListeningPrefs(current);
  const hasPatchEnabled = typeof patch.enabled === "boolean";
  const patchThreshold = parseOptionalResumeMinDurationSec(
    patch.resumeMinDurationSec,
  );
  const patchLastActive = parseOptionalActiveResumeMinDurationSec(
    patch.lastActiveResumeMinDurationSec,
  );
  const remembered =
    patchLastActive ??
    (base.resumeMinDurationSec >= 0
      ? base.resumeMinDurationSec
      : base.lastActiveResumeMinDurationSec);

  let enabled = base.enabled;
  let resumeMinDurationSec = base.resumeMinDurationSec;
  let lastActiveResumeMinDurationSec = remembered;

  if (patchThreshold !== undefined && !hasPatchEnabled) {
    if (patchThreshold < 0) {
      enabled = false;
      resumeMinDurationSec = -1;
      lastActiveResumeMinDurationSec = remembered;
    } else {
      enabled = true;
      resumeMinDurationSec = patchThreshold;
      lastActiveResumeMinDurationSec = patchThreshold;
    }
  } else if (hasPatchEnabled && patchThreshold === undefined) {
    if (!patch.enabled) {
      enabled = false;
      resumeMinDurationSec = -1;
      lastActiveResumeMinDurationSec = remembered;
    } else {
      const restored =
        base.resumeMinDurationSec >= 0 ? base.resumeMinDurationSec : remembered;
      enabled = true;
      resumeMinDurationSec = restored;
      lastActiveResumeMinDurationSec = restored;
    }
  } else if (hasPatchEnabled && patchThreshold !== undefined) {
    if (!patch.enabled || patchThreshold < 0) {
      enabled = false;
      resumeMinDurationSec = -1;
      lastActiveResumeMinDurationSec =
        patchLastActive ?? (patchThreshold >= 0 ? patchThreshold : remembered);
    } else {
      enabled = true;
      resumeMinDurationSec = patchThreshold;
      lastActiveResumeMinDurationSec = patchThreshold;
    }
  }

  return {
    enabled,
    resumeMinDurationSec,
    lastActiveResumeMinDurationSec,
    showEntry:
      typeof patch.showEntry === "boolean" ? patch.showEntry : base.showEntry,
    autoResumeOnPlay:
      typeof patch.autoResumeOnPlay === "boolean"
        ? patch.autoResumeOnPlay
        : base.autoResumeOnPlay,
    recordOnManualSkip:
      typeof patch.recordOnManualSkip === "boolean"
        ? patch.recordOnManualSkip
        : base.recordOnManualSkip,
    minRecordPositionSec: sanitizeMinRecordPositionSec(
      patch.minRecordPositionSec,
      base.minRecordPositionSec,
    ),
  };
}

export function isSyncableWebTrack(
  track: (Pick<Track, "id"> & { source?: string | null }) | null | undefined,
): boolean {
  const raw = (track?.id || "").trim();
  if (!raw) return false;
  const source = (track?.source || "").trim().toLowerCase();
  if (source === "device") return false;
  const normalized = raw.startsWith("mk:") ? raw.slice(3).trim() : raw;
  if (!normalized) return false;
  return !normalized.startsWith("device:") && !normalized.startsWith("radio_");
}

export function isTrackEligibleForWebProgress(
  durationSec: number,
  prefs: ContinueListeningPrefs,
): boolean {
  const threshold = effectiveResumeMinDurationSec(prefs);
  if (threshold < 0) return false;
  if (threshold === 0) return true;
  return Number.isFinite(durationSec) && durationSec >= threshold;
}

export function shouldRecordWebProgress(
  positionSec: number,
  durationSec: number,
  lastReportedMs: number,
  prefs: ContinueListeningPrefs,
  force = false,
): boolean {
  if (!Number.isFinite(positionSec) || positionSec < 0) return false;
  if (!isTrackEligibleForWebProgress(durationSec, prefs)) return false;

  const minPosSec = sanitizeMinRecordPositionSec(prefs.minRecordPositionSec);
  if (positionSec < minPosSec) return false;

  if (force) return true;

  const posMs = positionSec * 1000;
  const baselineMs = Number.isFinite(lastReportedMs) ? lastReportedMs : 0;
  return (
    baselineMs <= 0 ||
    Math.abs(posMs - baselineMs) >= PROGRESS_REPORT_MIN_DELTA_MS
  );
}

export function shouldExplicitResumeProgress(
  item: PlaybackProgressItem | null | undefined,
  durationSec: number,
): boolean {
  if (!item || item.completed) return false;
  if (!Number.isFinite(item.position_ms) || item.position_ms <= 0) {
    return false;
  }

  const trackDurationMs =
    Number.isFinite(durationSec) && durationSec > 0
      ? Math.round(durationSec * 1000)
      : 0;
  const itemDurationMs =
    Number.isFinite(item.duration_ms) && item.duration_ms > 0
      ? item.duration_ms
      : 0;
  const effectiveDurationMs = Math.max(trackDurationMs, itemDurationMs);

  if (effectiveDurationMs > 0) {
    const remainingMs = effectiveDurationMs - item.position_ms;
    if (remainingMs < 5000 || item.position_ms / effectiveDurationMs >= 0.98) {
      return false;
    }
  }

  return true;
}

export function shouldAutoResumeProgress(
  item: PlaybackProgressItem | null | undefined,
  durationSec: number,
  prefsOrMinDuration: ContinueListeningPrefs | number,
): boolean {
  let resumeMinDurationSec: number;
  if (typeof prefsOrMinDuration === "number") {
    resumeMinDurationSec = sanitizeResumeMinDurationSec(prefsOrMinDuration);
  } else {
    if (
      !isContinueListeningFeatureEnabled(prefsOrMinDuration) ||
      !prefsOrMinDuration.autoResumeOnPlay
    ) {
      return false;
    }
    resumeMinDurationSec = sanitizeResumeMinDurationSec(
      prefsOrMinDuration.resumeMinDurationSec,
    );
  }

  if (resumeMinDurationSec < 0) return false;
  if (!item || item.completed) return false;
  if (
    !Number.isFinite(item.position_ms) ||
    item.position_ms < MIN_AUTO_RESUME_POSITION_MS
  ) {
    return false;
  }

  const trackDurationMs =
    Number.isFinite(durationSec) && durationSec > 0
      ? Math.round(durationSec * 1000)
      : 0;
  const itemDurationMs =
    Number.isFinite(item.duration_ms) && item.duration_ms > 0
      ? item.duration_ms
      : 0;
  const effectiveDurationMs = Math.max(trackDurationMs, itemDurationMs);

  if (resumeMinDurationSec > 0) {
    if (
      effectiveDurationMs === 0 ||
      effectiveDurationMs < resumeMinDurationSec * 1000
    ) {
      return false;
    }
  }

  if (effectiveDurationMs > 0) {
    const remainingMs = effectiveDurationMs - item.position_ms;
    if (remainingMs < 5000 || item.position_ms / effectiveDurationMs >= 0.98) {
      return false;
    }
  }

  return true;
}

export function filterVisibleContinueListeningItems(
  items: readonly PlaybackProgressItem[],
  prefs: ContinueListeningPrefs,
): PlaybackProgressItem[] {
  if (!isContinueListeningFeatureEnabled(prefs) || !prefs.showEntry) {
    return [];
  }
  const threshold = effectiveResumeMinDurationSec(prefs);
  return items.filter((item) => {
    if (!item || item.completed) return false;
    if (!Number.isFinite(item.position_ms) || item.position_ms <= 0) {
      return false;
    }
    if (threshold > 0) {
      if (
        !Number.isFinite(item.duration_ms) ||
        item.duration_ms < threshold * 1000
      ) {
        return false;
      }
    }
    return true;
  });
}

export type TrackSwitchProgressAction =
  | { type: "complete" }
  | { type: "report" }
  | { type: "revoke" }
  | { type: "noop" };

export function isSameTrackExplicitResume(params: {
  currentTrack:
    | (Pick<Track, "id"> & {
        source?: string | null;
        source_id?: string | null;
      })
    | null
    | undefined;
  currentTrackKey?: string;
  nextTrack:
    | (Pick<Track, "id"> & {
        source?: string | null;
        source_id?: string | null;
      })
    | null
    | undefined;
  resumeItem: PlaybackProgressItem | null | undefined;
}): boolean {
  const { currentTrack, currentTrackKey, nextTrack, resumeItem } = params;
  if (
    !resumeItem ||
    resumeItem.completed ||
    !Number.isFinite(resumeItem.position_ms) ||
    resumeItem.position_ms <= 0
  ) {
    return false;
  }
  const curKey = (currentTrackKey || "").trim();
  const resumeKey = (resumeItem.track_key || "").trim();
  if (curKey && resumeKey && curKey === resumeKey) {
    return true;
  }
  const curId = (currentTrack?.id || "").trim();
  const nextId = (nextTrack?.id || "").trim();
  const resumeId = (resumeItem.track_id || "").trim();
  if (curId && (curId === nextId || curId === resumeId)) {
    return true;
  }
  const curSrc = (currentTrack?.source || "").trim().toLowerCase();
  const curSrcId = (currentTrack?.source_id || "").trim();
  if (curSrc && curSrcId) {
    const nextSrc = (nextTrack?.source || "").trim().toLowerCase();
    const nextSrcId = (nextTrack?.source_id || "").trim();
    if (curSrc === nextSrc && curSrcId === nextSrcId) {
      return true;
    }
    const resumeSrc = (resumeItem.source || "").trim().toLowerCase();
    const resumeSrcId = (resumeItem.source_id || "").trim();
    if (curSrc === resumeSrc && curSrcId === resumeSrcId) {
      return true;
    }
  }
  return false;
}

export function decideManualSwitchProgressAction(params: {
  positionSec: number;
  durationSec: number;
  ended?: boolean;
  lastReportedMs: number;
  hadPriorUnfinishedRemote: boolean;
  reportedUnfinishedThisSession: boolean;
  isSameTrackExplicitResume?: boolean;
  prefs: ContinueListeningPrefs;
}): TrackSwitchProgressAction {
  const {
    positionSec,
    durationSec,
    ended = false,
    lastReportedMs,
    hadPriorUnfinishedRemote,
    reportedUnfinishedThisSession,
    isSameTrackExplicitResume: sameTrackResume = false,
    prefs,
  } = params;
  if (sameTrackResume) {
    return { type: "noop" };
  }
  const completed =
    ended || shouldMarkProgressCompleted(positionSec, durationSec);

  if (completed) {
    if (
      isContinueListeningFeatureEnabled(prefs) &&
      (isTrackEligibleForWebProgress(durationSec, prefs) ||
        hadPriorUnfinishedRemote ||
        reportedUnfinishedThisSession)
    ) {
      return { type: "complete" };
    }
    return { type: "noop" };
  }

  if (!prefs.recordOnManualSkip) {
    if (reportedUnfinishedThisSession && !hadPriorUnfinishedRemote) {
      return { type: "revoke" };
    }
    return { type: "noop" };
  }

  if (
    shouldRecordWebProgress(
      positionSec,
      durationSec,
      lastReportedMs,
      prefs,
      true,
    )
  ) {
    return { type: "report" };
  }
  return { type: "noop" };
}

export function shouldMarkProgressCompleted(
  positionSec: number,
  durationSec: number,
): boolean {
  if (
    !Number.isFinite(positionSec) ||
    !Number.isFinite(durationSec) ||
    durationSec <= 0 ||
    positionSec < 0
  ) {
    return false;
  }
  if (positionSec >= durationSec) return true;
  return (
    durationSec >= 15 &&
    (durationSec - positionSec <= 5 || positionSec / durationSec >= 0.98)
  );
}

export function resolveProgressCoverUrl(
  item: Pick<PlaybackProgressItem, "cover" | "source"> &
    Partial<Pick<PlaybackProgressItem, "track_key" | "track_id">>,
): string | null {
  const rawCover = (item.cover || "").trim();
  if (!rawCover) return null;

  const source = (item.source || "").trim().toLowerCase();
  const trackKey = (item.track_key || "").trim();
  const trackId = (item.track_id || "").trim();
  const isNavidrome =
    source === "navidrome" ||
    trackKey.startsWith("navidrome:") ||
    trackId.startsWith("navidrome-") ||
    trackId.startsWith("navidrome:");

  if (isNavidrome) {
    const lower = rawCover.toLowerCase();
    const isUrlLike =
      rawCover.startsWith("/") ||
      lower.startsWith("http://") ||
      lower.startsWith("https://") ||
      lower.startsWith("data:") ||
      lower.startsWith("blob:");
    if (!isUrlLike) {
      return `/api/navidrome/cover/${encodeURIComponent(rawCover)}`;
    }
  }

  return rawCover;
}

export function formatProgressClock(ms: number): string {
  const totalSec = Number.isFinite(ms) && ms > 0 ? Math.floor(ms / 1000) : 0;
  const mins = Math.floor(totalSec / 60);
  const secs = totalSec % 60;
  return `${String(mins).padStart(2, "0")}:${String(secs).padStart(2, "0")}`;
}

export function formatRemainingClock(
  positionMs: number,
  durationMs: number,
): string {
  if (!Number.isFinite(durationMs) || durationMs <= 0) return "";
  const cleanPos =
    Number.isFinite(positionMs) && positionMs > 0 ? positionMs : 0;
  return formatProgressClock(Math.max(0, durationMs - cleanPos));
}

export function buildPlayableTrackFromProgress(
  item: PlaybackProgressItem,
): Track {
  const rawTrackId = (item.track_id || "").trim();
  const trackKey = (item.track_key || "").trim();
  const source = (item.source || "").trim();
  const sourceId = (item.source_id || "").trim();
  const duration =
    Number.isFinite(item.duration_ms) && item.duration_ms > 0
      ? item.duration_ms / 1000
      : 0;
  const cover = resolveProgressCoverUrl(item);

  const isNavidrome =
    source === "navidrome" ||
    trackKey.startsWith("navidrome:") ||
    rawTrackId.startsWith("navidrome-") ||
    rawTrackId.startsWith("navidrome:");

  if (isNavidrome) {
    const navId =
      sourceId ||
      rawTrackId.replace(/^navidrome[-:]/, "") ||
      trackKey.replace(/^navidrome:/, "");
    const id = rawTrackId || (navId ? `navidrome-${navId}` : trackKey);
    return {
      id,
      source: "navidrome",
      source_id: navId,
      title: item.title || "未知曲目",
      artist: item.artist || "",
      album: item.album || "",
      duration,
      cover,
      qualities: [],
      playback: navId
        ? {
            state: "ready",
            url: `/api/navidrome/stream/${encodeURIComponent(navId)}`,
            codec: null,
            bitrate: null,
            detail: "Navidrome",
            preview_only: false,
          }
        : {
            state: "pending",
            url: null,
            codec: null,
            bitrate: null,
            detail: null,
            preview_only: false,
          },
    };
  }

  const isLocal =
    source === "local" ||
    trackKey.startsWith("asset:") ||
    rawTrackId.startsWith("asset:") ||
    rawTrackId.startsWith("local-");

  if (isLocal) {
    const assetId =
      sourceId ||
      rawTrackId.replace(/^(?:asset:|local-)/, "") ||
      trackKey.replace(/^asset:/, "");
    const assetToken = assetId ? `asset:${assetId}` : rawTrackId || trackKey;
    return {
      id: rawTrackId || assetToken,
      source: "local",
      source_id: assetId,
      title: item.title || "未知曲目",
      artist: item.artist || "",
      album: item.album || "",
      duration,
      cover,
      qualities: [],
      playback: assetToken
        ? {
            state: "ready",
            url: `/api/files/audio?path=${encodeURIComponent(assetToken)}`,
            codec: null,
            bitrate: null,
            detail: "音乐库文件",
            preview_only: false,
          }
        : {
            state: "pending",
            url: null,
            codec: null,
            bitrate: null,
            detail: null,
            preview_only: false,
          },
    };
  }

  return {
    id: rawTrackId || trackKey,
    source: source || "online",
    source_id: sourceId,
    title: item.title || "未知曲目",
    artist: item.artist || "",
    album: item.album || "",
    duration,
    cover,
    qualities: [],
    playback: {
      state: "pending",
      url: null,
      codec: null,
      bitrate: null,
      detail: null,
      preview_only: false,
    },
  };
}
