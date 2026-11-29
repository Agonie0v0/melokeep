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
  track_key: string;
}

export const RESUME_MIN_DURATION_OPTIONS = [0, 180, 300, 600, -1] as const;
export const DEFAULT_RESUME_MIN_DURATION_SEC = 0;
export const RESUME_MIN_DURATION_MAX_SEC = 3600;

export function formatResumeMinDurationLabel(seconds: number): string {
  const clean = sanitizeResumeMinDurationSec(seconds);
  if (clean < 0) return "关闭自动续播";
  if (clean === 0) return "全部音频";
  if (clean % 60 === 0) return `≥${clean / 60} 分钟`;
  return `≥${clean} 秒`;
}

export function sanitizeResumeMinDurationSec(
  value: unknown,
  fallback: number = DEFAULT_RESUME_MIN_DURATION_SEC,
): number {
  if (
    value === null ||
    value === undefined ||
    typeof value === "boolean" ||
    typeof value === "object"
  ) {
    return fallback;
  }
  if (typeof value === "string" && value.trim() === "") {
    return fallback;
  }
  const n = Number(value);
  if (!Number.isFinite(n)) return fallback;
  const rounded = Math.round(n);
  if (rounded <= -1) return -1;
  if (rounded === 0) return 0;
  return Math.min(RESUME_MIN_DURATION_MAX_SEC, rounded);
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

export function shouldAutoResumeProgress(
  item: PlaybackProgressItem | null | undefined,
  durationSec: number,
  resumeMinDurationSec: number,
): boolean {
  if (resumeMinDurationSec < 0) return false;
  if (!item || item.completed) return false;
  if (!Number.isFinite(item.position_ms) || item.position_ms < 5000) {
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

export function shouldReportWebProgress(
  positionSec: number,
  lastReportedMs: number,
  force = false,
  explicitSeek = false,
): boolean {
  if (!Number.isFinite(positionSec) || positionSec < 0) return false;
  if (explicitSeek) {
    return true;
  }
  if (force) {
    return positionSec >= 1;
  }
  const posMs = positionSec * 1000;
  const baselineMs = Number.isFinite(lastReportedMs) ? lastReportedMs : 0;
  return posMs >= 5000 && Math.abs(posMs - baselineMs) >= 3000;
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
