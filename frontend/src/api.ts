import type {
  PlaybackProgressDeleteResponse,
  PlaybackProgressListResponse,
  PlaybackProgressLookupResponse,
  PlaybackProgressUpsertPayload,
  PlaybackProgressWriteResponse,
} from "./playback-progress.ts";
import type {
  DailyRecommendation,
  DailyRecommendSeed,
  DeleteDownloadResult,
  ListeningHistoryPayload,
  SelfUpdateStatus,
  SystemUpdateSettings,
} from "./types";

export class ApiError extends Error {
  status: number;

  constructor(message: string, status: number) {
    super(message);
    this.status = status;
  }
}

function formatApiDetail(detail: unknown): string {
  if (typeof detail === "string") return detail;
  if (Array.isArray(detail)) {
    const parts = detail
      .map((item) => {
        if (typeof item === "string") return item;
        if (item && typeof item === "object") {
          const obj = item as Record<string, unknown>;
          return String(obj.msg || obj.message || obj.detail || "");
        }
        return "";
      })
      .filter(Boolean);
    if (parts.length) return parts.join("；");
  }
  if (detail && typeof detail === "object") {
    const obj = detail as Record<string, unknown>;
    if (typeof obj.detail === "string") return obj.detail;
    if (typeof obj.message === "string") return obj.message;
    try {
      return JSON.stringify(detail);
    } catch {
      return "";
    }
  }
  return "";
}

export async function api<T>(
  path: string,
  method = "GET",
  body?: unknown,
  signal?: AbortSignal,
): Promise<T> {
  const isFormData =
    typeof FormData !== "undefined" && body instanceof FormData;
  const headers: Record<string, string> = { "X-MeloKeep-Request": "1" };
  if (!isFormData) {
    headers["Content-Type"] = "application/json";
  }
  const response = await fetch(`/api${path}`, {
    method,
    credentials: "same-origin",
    headers,
    body:
      body === undefined ? undefined : isFormData ? body : JSON.stringify(body),
    signal,
  });
  const data = await response
    .json()
    .catch(() => ({ detail: "服务未返回有效数据，请检查服务状态" }));
  if (!response.ok) {
    if (response.status === 401 && typeof window !== "undefined")
      window.dispatchEvent(new Event("melokeep-login"));
    throw new ApiError(
      formatApiDetail(data.detail) || `请求失败 (${response.status})`,
      response.status,
    );
  }
  return data as T;
}

export function downloadDeletePath(
  id: string,
  options?: { deleteFile?: boolean; hasFile?: boolean },
): string {
  const base = `/downloads/${encodeURIComponent(id)}`;
  return options?.deleteFile && options?.hasFile
    ? `${base}?delete_file=1`
    : base;
}

export function deleteDownloadJob(
  id: string,
  options?: { deleteFile?: boolean; hasFile?: boolean },
): Promise<DeleteDownloadResult> {
  return api<DeleteDownloadResult>(downloadDeletePath(id, options), "DELETE");
}

export interface NavidromeArchiveRequest {
  song_ids?: string[];
  all?: boolean;
  query?: string;
  album_id?: string;
}

export function navidromeSingleDownloadUrl(ident: string): string {
  return `/api/navidrome/download/${encodeURIComponent(ident)}`;
}

export function parseContentDispositionFilename(
  header: string | null | undefined,
  fallback = "navidrome-tracks.zip",
): string {
  if (!header) return fallback;
  const utf8Match = header.match(
    /filename\*\s*=\s*(?:UTF-8|utf-8)?''([^;\r\n]+)/i,
  );
  if (utf8Match?.[1]) {
    try {
      const decoded = decodeURIComponent(utf8Match[1].trim())
        .replace(/[/\\?%*:|"<>]/g, "_")
        .trim();
      if (decoded) return decoded;
    } catch {
      /* Ignore malformed percent-encoding and try plain filename=. */
    }
  }
  const plainMatch =
    header.match(/filename\s*=\s*"([^"\r\n]+)"/i) ||
    header.match(/filename\s*=\s*([^;\r\n]+)/i);
  if (plainMatch?.[1]) {
    const cleaned = plainMatch[1]
      .trim()
      .replace(/^["']|["']$/g, "")
      .replace(/[/\\?%*:|"<>]/g, "_")
      .trim();
    if (cleaned) return cleaned;
  }
  return fallback;
}

export function triggerBlobDownload(blob: Blob, filename: string) {
  if (typeof document === "undefined" || typeof URL === "undefined") return;
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = filename;
  link.style.display = "none";
  document.body.appendChild(link);
  link.click();
  link.remove();
  if (typeof window !== "undefined") {
    window.setTimeout(() => URL.revokeObjectURL(url), 1000);
  } else {
    URL.revokeObjectURL(url);
  }
}

export function triggerUrlDownload(url: string) {
  if (typeof document === "undefined") return;
  const link = document.createElement("a");
  link.href = url;
  link.download = "";
  link.style.display = "none";
  document.body.appendChild(link);
  link.click();
  link.remove();
}

export async function downloadNavidromeArchive(
  req: NavidromeArchiveRequest,
  fallbackFilename = "navidrome-tracks.zip",
): Promise<string> {
  const response = await fetch("/api/navidrome/downloads/archive", {
    method: "POST",
    credentials: "same-origin",
    headers: {
      "X-MeloKeep-Request": "1",
      "Content-Type": "application/json",
    },
    body: JSON.stringify(req),
  });
  if (!response.ok) {
    if (response.status === 401 && typeof window !== "undefined") {
      window.dispatchEvent(new Event("melokeep-login"));
    }
    const data = await response
      .json()
      .catch(() => ({ detail: "打包下载失败，请检查服务状态" }));
    throw new ApiError(
      formatApiDetail((data as Record<string, unknown>)?.detail) ||
        `下载失败 (${response.status})`,
      response.status,
    );
  }
  const blob = await response.blob();
  const filename = parseContentDispositionFilename(
    response.headers.get("Content-Disposition"),
    fallbackFilename,
  );
  triggerBlobDownload(blob, filename);
  return filename;
}

export function applySystemUpdate(): Promise<SelfUpdateStatus> {
  return api<SelfUpdateStatus>("/system/update/apply", "POST");
}

export function fetchSystemUpdateStatus(): Promise<SelfUpdateStatus> {
  return api<SelfUpdateStatus>("/system/update/status");
}

export function saveSystemUpdateSettings(payload: {
  github_token?: string;
  clear_github_token?: boolean;
}): Promise<SystemUpdateSettings> {
  return api<SystemUpdateSettings>("/system/update/settings", "PUT", payload);
}

export interface SystemHealthResponse {
  ok: boolean;
  backend?: string;
  engine?: string;
  version?: string;
  commit?: string;
  ref?: string;
  build_time?: string;
  sources?: number;
  in_container?: boolean;
  boot_id?: string;
}

export interface RestartRecoveryBaseline {
  bootId?: string;
  version?: string;
  commit?: string;
  hasHealthBaseline?: boolean;
}

export interface RestartRecoveryState {
  sawDowntime: boolean;
  observedBootId?: string;
}

export function isDowntimeStatusError(err: unknown): boolean {
  if (err instanceof ApiError) {
    return err.status >= 500;
  }
  return true;
}

function hasHealthBuildChanged(
  baseline: RestartRecoveryBaseline | null | undefined,
  health: SystemHealthResponse,
): boolean {
  const prevVersion = (baseline?.version || "").trim();
  const nextVersion = (health.version || "").trim();
  if (prevVersion && nextVersion && prevVersion !== nextVersion) {
    return true;
  }
  const prevCommit = (baseline?.commit || "").trim();
  const nextCommit = (health.commit || "").trim();
  if (prevCommit && nextCommit && prevCommit !== nextCommit) {
    return true;
  }
  return false;
}

export function isServerRestartRecovered(
  baseline: RestartRecoveryBaseline | null | undefined,
  health: SystemHealthResponse | null,
  state: RestartRecoveryState,
): boolean {
  if (!health || health.ok !== true) {
    state.sawDowntime = true;
    return false;
  }
  const prevBootId = (baseline?.bootId || "").trim();
  const nextBootId = (health.boot_id || "").trim();

  if (prevBootId) {
    if (nextBootId) {
      return nextBootId !== prevBootId;
    }
    return state.sawDowntime || hasHealthBuildChanged(baseline, health);
  }

  if (baseline?.hasHealthBaseline) {
    if (nextBootId) {
      return true;
    }
    if (hasHealthBuildChanged(baseline, health)) {
      return true;
    }
    return state.sawDowntime;
  }

  if (hasHealthBuildChanged(baseline, health)) {
    return true;
  }
  const observedBootId = (state.observedBootId || "").trim();
  if (nextBootId) {
    if (observedBootId) {
      return nextBootId !== observedBootId;
    }
    if (state.sawDowntime) {
      return true;
    }
    state.observedBootId = nextBootId;
    return false;
  }
  if (observedBootId) {
    return state.sawDowntime;
  }
  return state.sawDowntime;
}

export interface FetchSystemHealthOptions {
  timeoutMs?: number;
  signal?: AbortSignal;
}

const DEFAULT_HEALTH_TIMEOUT_MS = 5000;

export async function fetchSystemHealth(
  options?: FetchSystemHealthOptions,
): Promise<SystemHealthResponse | null> {
  const rawTimeoutMs = options?.timeoutMs;
  const timeoutMs =
    rawTimeoutMs === undefined || !Number.isFinite(rawTimeoutMs)
      ? DEFAULT_HEALTH_TIMEOUT_MS
      : rawTimeoutMs;
  const externalSignal = options?.signal;
  if (externalSignal?.aborted || timeoutMs <= 0) {
    return null;
  }

  const controller = new AbortController();
  const onExternalAbort = () => {
    controller.abort();
  };
  if (externalSignal) {
    externalSignal.addEventListener("abort", onExternalAbort, { once: true });
    if (externalSignal.aborted) {
      externalSignal.removeEventListener("abort", onExternalAbort);
      return null;
    }
  }
  const timer = setTimeout(() => {
    controller.abort();
  }, timeoutMs);

  try {
    const response = await fetch("/api/health", {
      method: "GET",
      cache: "no-store",
      credentials: "same-origin",
      headers: { "X-MeloKeep-Request": "1" },
      signal: controller.signal,
    });
    if (!response.ok || controller.signal.aborted) return null;
    const data = (await response.json().catch(() => null)) as
      (Partial<SystemHealthResponse> & { ok?: unknown }) | null;
    if (controller.signal.aborted || !data || data.ok !== true) return null;
    return {
      ok: true,
      backend: typeof data.backend === "string" ? data.backend : undefined,
      engine: typeof data.engine === "string" ? data.engine : undefined,
      version: typeof data.version === "string" ? data.version : undefined,
      commit: typeof data.commit === "string" ? data.commit : undefined,
      ref: typeof data.ref === "string" ? data.ref : undefined,
      build_time:
        typeof data.build_time === "string" ? data.build_time : undefined,
      sources: typeof data.sources === "number" ? data.sources : undefined,
      in_container:
        typeof data.in_container === "boolean" ? data.in_container : undefined,
      boot_id:
        typeof data.boot_id === "string" && data.boot_id.trim()
          ? data.boot_id.trim()
          : undefined,
    };
  } catch {
    return null;
  } finally {
    clearTimeout(timer);
    if (externalSignal) {
      externalSignal.removeEventListener("abort", onExternalAbort);
    }
  }
}

export async function checkSystemHealth(
  options?: FetchSystemHealthOptions,
): Promise<boolean> {
  const health = await fetchSystemHealth(options);
  return health?.ok === true;
}

export function fetchDailyRecommendation(
  signal?: AbortSignal,
): Promise<DailyRecommendation> {
  return api<DailyRecommendation>(
    "/recommendations/daily",
    "GET",
    undefined,
    signal,
  );
}

export function startDailyRecommendation(
  payload: { force?: boolean; seeds?: DailyRecommendSeed[] } = {},
  signal?: AbortSignal,
): Promise<DailyRecommendation> {
  return api<DailyRecommendation>(
    "/recommendations/daily/start",
    "POST",
    payload,
    signal,
  );
}

export function cancelDailyRecommendationJob(
  jobId: string,
): Promise<{ cancelled: boolean }> {
  return api<{ cancelled: boolean }>(
    `/recommendations/daily/jobs/${encodeURIComponent(jobId)}`,
    "DELETE",
  );
}

export function dailyRecommendationEventsUrl(jobId: string): string {
  return `/api/recommendations/daily/jobs/${encodeURIComponent(jobId)}/events`;
}

export function reportListeningHistory(
  payload: ListeningHistoryPayload,
): Promise<{ ok: boolean; count: number }> {
  return api<{ ok: boolean; count: number }>(
    "/recommendations/history",
    "POST",
    payload,
  );
}

export function listPlaybackProgress(
  options: {
    limit?: number;
    unfinishedOnly?: boolean;
    trackIds?: string[];
    source?: string;
  } = {},
  signal?: AbortSignal,
): Promise<PlaybackProgressListResponse> {
  const params = new URLSearchParams();
  if (options.unfinishedOnly !== undefined) {
    params.set("unfinished_only", options.unfinishedOnly ? "1" : "0");
  }
  if (options.limit !== undefined) {
    params.set("limit", String(options.limit));
  }
  if (options.trackIds?.length) {
    params.set("track_ids", options.trackIds.join(","));
  }
  if (options.source) {
    params.set("source", options.source);
  }
  const query = params.toString();
  return api<PlaybackProgressListResponse>(
    query ? `/playback/progress?${query}` : "/playback/progress",
    "GET",
    undefined,
    signal,
  );
}

export function lookupPlaybackProgress(
  params: {
    track_id: string;
    source?: string;
    source_id?: string;
  },
  signal?: AbortSignal,
): Promise<PlaybackProgressLookupResponse> {
  const query = new URLSearchParams();
  query.set("track_id", params.track_id);
  if (params.source) query.set("source", params.source);
  if (params.source_id) query.set("source_id", params.source_id);
  return api<PlaybackProgressLookupResponse>(
    `/playback/progress/lookup?${query.toString()}`,
    "GET",
    undefined,
    signal,
  );
}

export async function savePlaybackProgress(
  payload: PlaybackProgressUpsertPayload,
  opts?: { keepalive?: boolean; signal?: AbortSignal },
): Promise<PlaybackProgressWriteResponse> {
  if (opts?.keepalive) {
    const response = await fetch("/api/playback/progress", {
      method: "PUT",
      credentials: "same-origin",
      headers: {
        "Content-Type": "application/json",
        "X-MeloKeep-Request": "1",
      },
      keepalive: true,
      body: JSON.stringify(payload),
      signal: opts.signal,
    });
    const data = (await response.json().catch(() => ({
      ok: response.ok,
      item: null,
    }))) as PlaybackProgressWriteResponse;
    if (!response.ok) {
      throw new ApiError(
        formatApiDetail((data as unknown as Record<string, unknown>)?.detail) ||
          `请求失败 (${response.status})`,
        response.status,
      );
    }
    return data;
  }
  return api<PlaybackProgressWriteResponse>(
    "/playback/progress",
    "PUT",
    payload,
    opts?.signal,
  );
}

export function deletePlaybackProgress(params: {
  track_id: string;
  source?: string;
  source_id?: string;
}): Promise<PlaybackProgressDeleteResponse> {
  const query = new URLSearchParams();
  query.set("track_id", params.track_id);
  if (params.source) query.set("source", params.source);
  if (params.source_id) query.set("source_id", params.source_id);
  return api<PlaybackProgressDeleteResponse>(
    `/playback/progress?${query.toString()}`,
    "DELETE",
  );
}

export function clearAllPlaybackProgress(): Promise<PlaybackProgressDeleteResponse> {
  return api<PlaybackProgressDeleteResponse>(
    "/playback/progress?all=true",
    "DELETE",
  );
}
