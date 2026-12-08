import { Cover, Button, ConfirmDialog, Modal, SongTitle } from "./components";
import { SettingsWorkspace, type SettingsTab } from "./SettingsWorkspace";
import { Navigation } from "./Navigation";
import { DailyRecommend } from "./DailyRecommend";
import { AIAssistant } from "./AIAssistant";
import { ThemePicker } from "./ThemePicker";
import { RuntimeLogs } from "./RuntimeLogs";
import { LibraryWorkspace, type LibraryTab } from "./LibraryWorkspace";
import { processingLabels } from "./LibrarySettings";
import { PlaylistLibrary } from "./PlaylistLibrary";
import { PlayerDock } from "./PlayerDock";
import { NowPlayingStage, type SleepTimerState } from "./NowPlayingStage";
import { playbackBuffer } from "./playback-buffer";
import { playbackClock } from "./playback-clock";
import { playbackPreloader } from "./playback-preload";
import { useAppearance } from "./theme";
import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  useTransition,
} from "react";
import {
  ArrowLeft,
  ArrowUpCircle,
  AudioLines,
  Check,
  Search,
  ListChecks,
  ListMusic,
  Download,
  GripVertical,
  Heart,
  Play,
  Pause,
  Volume2,
  VolumeX,
  Plus,
  X,
  ArrowRight,
  LogOut,
  History,
  Trash2,
  Github,
  SlidersHorizontal,
  Eye,
  EyeOff,
  CircleAlert,
  RotateCcw,
  CheckCircle2,
  AlertTriangle,
  Info,
} from "lucide-react";
import {
  ApiError,
  api,
  clearAllPlaybackProgress,
  deleteDownloadJob,
  deletePlaybackProgress,
  listPlaybackProgress,
  lookupPlaybackProgress,
  reportListeningHistory,
  savePlaybackProgress,
} from "./api";
import {
  buildPlayableTrackFromProgress,
  decideManualSwitchProgressAction,
  effectiveResumeMinDurationSec,
  filterVisibleContinueListeningItems,
  formatProgressClock,
  isContinueListeningFeatureEnabled,
  isSameTrackExplicitResume,
  isSyncableWebTrack,
  isTrackEligibleForWebProgress,
  shouldAutoResumeProgress,
  shouldExplicitResumeProgress,
  shouldMarkProgressCompleted,
  shouldRecordWebProgress,
  updateContinueListeningPrefs,
  type ContinueListeningPrefs,
  type PlaybackProgressItem,
  type PlaybackProgressUpsertPayload,
} from "./playback-progress";
import { shouldReportWebListeningHistory } from "./daily-utils";
import {
  countDeletableDownloadFiles,
  formatDownloadRemovalError,
  formatDownloadRemovalNotice,
  getDownloadProcessingAction,
  hasDeletableDownloadFile,
  removeDownloadJobsBatch,
} from "./download-utils";
import {
  buildBatchDownloadPayloads,
  chunkArray,
  formatEpisodeBadge,
  getEpisodeNumber,
  getFreeEpisodeBounds,
  isCollectionTrack,
  isPayRequiredTrack,
  selectEpisodeRange,
  shouldUseBatchDownloadModal,
  splitDownloadableTracks,
} from "./audiobook-utils";
import { formatLibraryRefreshNotice, inferToastTone } from "./library-utils";
import { playbackErrorMessage } from "./playback-errors";
import {
  buildShuffledTracks,
  playbackSignature,
  resolvePlaybackStep,
} from "./playback-queue";
import {
  formatFileSizeBytes,
  formatFriendlyQuality,
  resolveTrackDisplaySize,
  selectResults,
  trackSize,
} from "./results";
import { parseLrc, clock, type LyricLine } from "./lyrics";
import {
  DEFAULT_PLAYER_PREFS,
  extractContinueListeningPrefs,
  fetchServerPreferences,
  getDirtyPreferenceKeys,
  getPreferencesMutationSeq,
  loadInitialPlayerPrefs,
  normalizePlayerPrefs,
  parsePlayerPreferences,
  sanitizeLyricsFontSize,
  sanitizePlaybackRate,
  saveLocalPlayerPrefs,
  scheduleSavePreferences,
  subscribePreferencesPatch,
  toAppearancePreferences,
  toPlayerPreferences,
  type LocalPlayerState,
  type NavidromeViewPreferences,
  type UIPreferences,
} from "./preferences";
import { updateTargetKey, updateTargetLabel } from "./UpdateSettings";
import {
  SOURCE_FILTER_ALL,
  availableSourceCategory,
  getAvailableSourceCategoryBuckets,
  isPluginSource,
  pickPlaylistImportSource,
  sourceEngineKey,
} from "./plugin-utils";
import { QuickSourceModal } from "./QuickSourceModal";
import type {
  BatchQualityPolicy,
  EpisodePage,
  Track,
  Config,
  DownloadJob,
  LibraryFile,
  LibraryFilesPage,
  LibraryRefreshResult,
  SourceStatus,
  SavedPlaylist,
  PlaylistSummary,
  SystemUpdateInfo,
} from "./types";

interface EpisodeContext {
  parent: Track;
  page: number;
  pageSize: number;
  total: number;
  hasMore: boolean;
  loading: boolean;
  loadingAll: boolean;
  savedTracks: Track[];
  savedSourceFilter: string;
}

interface BatchDownloadState {
  title: string;
  isAudiobook: boolean;
  parentTrack: Track | null;
  items: Track[];
  totalEpisodes: number;
  loading: boolean;
  loadedPages: number;
  loadedCount: number;
  error: string;
  preferredQuality: BatchQualityPolicy;
  audiobookLayout: boolean;
  skipAutoOrganize: boolean;
  bookTitle: string;
  rangeStart: string;
  rangeEnd: string;
  submitting: boolean;
  submitDone: number;
  submitTotal: number;
}

const views = {
  search: "搜索音乐",
  daily: "每日推荐",
  assistant: "AI 助手",
  player: "正在播放",
  import: "歌单导入",
  playlists: "歌单",
  queue: "下载队列",
  favorites: "我的收藏",
  files: "音乐库",
  logs: "运行日志",
  settings: "设置",
} as const;
type View = keyof typeof views;
const LYRICS_OFFSET_STORAGE_KEY = "melokeep-lyrics-offset";
function loadInitialLyricsOffsetMs(): number {
  try {
    const raw = Number(localStorage.getItem(LYRICS_OFFSET_STORAGE_KEY) || "0");
    if (!Number.isFinite(raw)) return 0;
    return Math.max(-2000, Math.min(2000, Math.round(raw / 100) * 100));
  } catch {
    return 0;
  }
}

type PitchAudioElement = HTMLAudioElement & {
  preservesPitch?: boolean;
  mozPreservesPitch?: boolean;
  webkitPreservesPitch?: boolean;
};

const AUDIO_MEDIA_TYPES: Record<string, string> = {
  flac: "audio/flac",
  mp3: "audio/mpeg",
  m4a: "audio/mp4",
  ogg: "audio/ogg",
  wav: "audio/wav",
  opus: "audio/ogg;codecs=opus",
  aac: "audio/aac",
  mp4: "audio/mp4",
};

function canPlayAudioCodec(
  element: HTMLAudioElement | null,
  codec: string | null | undefined,
): boolean {
  if (!codec) return true;
  if (!element) return true;
  return Boolean(element.canPlayType(AUDIO_MEDIA_TYPES[codec] || ""));
}

function applyAudioPlaybackRate(
  element: HTMLAudioElement | null,
  rate: number,
) {
  if (!element) return;
  const clean = sanitizePlaybackRate(rate);
  element.defaultPlaybackRate = clean;
  element.playbackRate = clean;
  const pitchElement = element as PitchAudioElement;
  if ("preservesPitch" in pitchElement) {
    pitchElement.preservesPitch = true;
  }
  if ("mozPreservesPitch" in pitchElement) {
    pitchElement.mozPreservesPitch = true;
  }
  if ("webkitPreservesPitch" in pitchElement) {
    pitchElement.webkitPreservesPitch = true;
  }
}

export function App() {
  const appearanceCtrl = useAppearance();
  const [sleepTimer, setSleepTimer] = useState<SleepTimerState | null>(null);
  const sleepTimerHandleRef = useRef<ReturnType<typeof setTimeout> | null>(
    null,
  );
  const sleepStopAfterCurrentRef = useRef(false);
  const handleSetSleepTimer = useCallback(
    (minutes: number, stopAfterCurrent = false) => {
      if (sleepTimerHandleRef.current !== null) {
        clearTimeout(sleepTimerHandleRef.current);
        sleepTimerHandleRef.current = null;
      }
      sleepStopAfterCurrentRef.current = stopAfterCurrent;
      if (!stopAfterCurrent && minutes <= 0) {
        setSleepTimer(null);
        setNotice("已关闭睡眠定时");
        return;
      }
      if (stopAfterCurrent) {
        setSleepTimer({ endsAtMs: 0, stopAfterCurrent: true });
        setNotice("已设置：播完本首后停止播放");
        return;
      }
      const cleanMinutes = Math.max(1, Math.round(minutes));
      const endsAtMs = Date.now() + cleanMinutes * 60_000;
      setSleepTimer({ endsAtMs, stopAfterCurrent: false });
      sleepTimerHandleRef.current = setTimeout(() => {
        sleepTimerHandleRef.current = null;
        sleepStopAfterCurrentRef.current = false;
        audio.current?.pause();
        setSleepTimer(null);
        setNotice("睡眠定时已结束，已停止播放");
      }, cleanMinutes * 60_000);
      setNotice(`已开启睡眠定时：${cleanMinutes} 分钟后暂停播放`);
    },
    [],
  );
  useEffect(() => {
    return () => {
      if (sleepTimerHandleRef.current !== null) {
        clearTimeout(sleepTimerHandleRef.current);
        sleepTimerHandleRef.current = null;
      }
    };
  }, []);
  const [lyricsOffsetMs, setLyricsOffsetMs] = useState<number>(
    loadInitialLyricsOffsetMs,
  );
  const handleChangeLyricsOffsetMs = useCallback((nextOffset: number) => {
    const clamped = Math.max(
      -2000,
      Math.min(2000, Math.round(nextOffset / 100) * 100),
    );
    setLyricsOffsetMs(clamped);
    try {
      localStorage.setItem(LYRICS_OFFSET_STORAGE_KEY, String(clamped));
    } catch {
      /* Storage is optional. */
    }
  }, []);
  const [drawerOpen, setDrawerOpen] = useState(false);
  const [drawerTab, setDrawerTab] = useState<"lyrics" | "queue">("lyrics");
  const [recentSearches, setRecentSearches] = useState<string[]>(() => {
    try {
      const saved: unknown = JSON.parse(
        localStorage.getItem("melokeep-searches") || "[]",
      );
      return Array.isArray(saved)
        ? saved.filter((v): v is string => typeof v === "string").slice(0, 8)
        : [];
    } catch {
      return [];
    }
  });
  const searchInput = useRef<HTMLInputElement>(null);
  const [view, setView] = useState<View>("search"),
    [returnView, setReturnView] = useState<View>("search"),
    [query, setQuery] = useState(""),
    [tracks, setTracks] = useState<Track[]>([]),
    [searching, setSearching] = useState(false),
    [statuses, setStatuses] = useState<Record<string, SourceStatus>>({}),
    [firstMs, setFirstMs] = useState<number | null>(null);
  const [isNavPending, startNavTransition] = useTransition();
  const [pendingNavView, setPendingNavView] = useState<View | null>(null);
  const navActiveView = isNavPending && pendingNavView ? pendingNavView : view;
  const navCollectionActive = ["playlists", "favorites", "import"].includes(
    navActiveView,
  );
  const [config, setConfig] = useState<Config | null>(null),
    [showQuickSources, setShowQuickSources] = useState(false),
    [searchCategoryFilter, setSearchCategoryFilter] =
      useState<string>(SOURCE_FILTER_ALL),
    [sourceFilter, setSourceFilter] = useState("all"),
    [filter, setFilter] = useState("all"),
    [sort, setSort] = useState("relevance"),
    [selected, setSelected] = useState<Set<string>>(new Set());
  const sources = config?.available_sources ?? [];
  const enabledSearchSources = useMemo(
    () => sources.filter((s) => Boolean(config?.sources.includes(s.id))),
    [sources, config?.sources],
  );
  const searchCategoryBuckets = useMemo(
    () => getAvailableSourceCategoryBuckets(enabledSearchSources, []),
    [enabledSearchSources],
  );
  const searchCategorySourceIds = useMemo(() => {
    const map = new Map<string, Set<string>>();
    for (const s of enabledSearchSources) {
      const category = availableSourceCategory(s);
      let ids = map.get(category);
      if (!ids) {
        ids = new Set<string>();
        map.set(category, ids);
      }
      ids.add(s.id);
    }
    return map;
  }, [enabledSearchSources]);
  const playlistSources = useMemo(
    () => sources.filter((s) => Boolean(s.capability?.playlist)),
    [sources],
  );
  const hasPluginSource = useMemo(
    () => sources.some((s) => isPluginSource(s)),
    [sources],
  );
  const sourceLabel = (id: string, playlistContext = false) =>
    id === "navidrome"
      ? "Navidrome"
      : id === "custom"
        ? "自建歌单"
        : id === "local"
          ? playlistContext
            ? "自建歌单"
            : "本地音乐"
          : sources.find((s) => s.id === id)?.label || id;
  useEffect(() => {
    if (view !== "player") setReturnView(view);
  }, [view]);
  const [favorites, setFavorites] = useState<Track[]>([]),
    [playlist, setPlaylist] = useState<Track[]>([]),
    [jobs, setJobs] = useState<DownloadJob[]>([]),
    [files, setFiles] = useState<LibraryFile[]>([]);
  const [filesCursor, setFilesCursor] = useState<string | null>(null);
  const [filesIndexing, setFilesIndexing] = useState(false);
  const [filesLoadingMore, setFilesLoadingMore] = useState(false);
  const [filesRefreshing, setFilesRefreshing] = useState(false);
  const filesRefreshingRef = useRef(false);
  const [libraryFolders, setLibraryFolders] = useState<
    { root: string; folder: string }[] | undefined
  >(undefined);
  const libraryFiltersRef = useRef({
    query: "",
    root: "",
    folder: "",
    sort: "title",
  });
  const libraryGenRef = useRef(0);
  const libraryFilterTimerRef = useRef<ReturnType<typeof setTimeout> | null>(
    null,
  );
  async function loadLibraryFiles(
    options: {
      cursor?: string | null;
      filters?: { query: string; root: string; folder: string; sort: string };
      rescan?: boolean;
    } = {},
  ) {
    const filters = options.filters ?? libraryFiltersRef.current;
    libraryFiltersRef.current = filters;
    const cursor = options.cursor ?? null;
    const generation = ++libraryGenRef.current;
    if (cursor) setFilesLoadingMore(true);
    const params = new URLSearchParams({
      limit: "100",
      sort: filters.sort || "title",
    });
    if (filters.query) params.set("query", filters.query);
    if (filters.root) params.set("root", filters.root);
    if (filters.folder) params.set("folder", filters.folder);
    if (cursor) params.set("cursor", cursor);
    if (options.rescan) params.set("rescan", "1");
    try {
      const page = await api<LibraryFilesPage>(
        `/library/files?${params.toString()}`,
      );
      if (generation !== libraryGenRef.current) return false;
      setFiles((previous) => {
        if (!cursor) return page.items;
        const seen = new Set(previous.map((item) => item.path));
        return [
          ...previous,
          ...page.items.filter((item) => !seen.has(item.path)),
        ];
      });
      setFilesCursor(page.next_cursor);
      setFilesIndexing(page.indexing);
      if (Array.isArray(page.folders)) {
        setLibraryFolders(page.folders);
      }
      return true;
    } catch (error) {
      if (generation !== libraryGenRef.current) return false;
      if (error instanceof ApiError && error.status === 409 && cursor) {
        setFilesCursor(null);
        return await loadLibraryFiles({ cursor: null, filters });
      }
      fail(error);
      return false;
    } finally {
      if (cursor && generation === libraryGenRef.current) {
        setFilesLoadingMore(false);
      }
    }
  }
  async function refreshLibraryFiles() {
    if (filesRefreshingRef.current) return;
    filesRefreshingRef.current = true;
    setFilesRefreshing(true);
    try {
      let summaryNotice = "";
      let useRescanFallback = false;
      try {
        const res = await api<LibraryRefreshResult>("/library/refresh", "POST");
        summaryNotice = formatLibraryRefreshNotice(res);
      } catch (err) {
        if (
          err instanceof ApiError &&
          (err.status === 404 || err.status === 405)
        ) {
          useRescanFallback = true;
        } else {
          throw err;
        }
      }
      const loaded = await loadLibraryFiles({
        cursor: null,
        rescan: useRescanFallback,
      });
      if (loaded) {
        setNotice(summaryNotice || "已重新扫描并刷新音乐库");
      }
    } catch (err) {
      fail(err);
    } finally {
      filesRefreshingRef.current = false;
      setFilesRefreshing(false);
    }
  }
  const [savedPlaylists, setSavedPlaylists] = useState<PlaylistSummary[]>([]),
    [activePlaylist, setActivePlaylist] = useState<SavedPlaylist | null>(null),
    [importName, setImportName] = useState("");
  const [remotePlaylists, setRemotePlaylists] = useState<PlaylistSummary[]>([]);
  const [remotePlaylistError, setRemotePlaylistError] = useState("");
  const [playlistRefresh, setPlaylistRefresh] = useState(0);
  const allPlaylists = [...savedPlaylists, ...remotePlaylists];
  const [selectedJobs, setSelectedJobs] = useState<string[]>([]);
  const [queueStatus, setQueueStatus] = useState("all");
  const [selectedFiles, setSelectedFiles] = useState<string[]>([]);
  const [assistantTracks, setAssistantTracks] = useState<Track[]>([]);
  const [libraryTab, setLibraryTab] = useState<LibraryTab>("local");
  const [libraryJobFocus, setLibraryJobFocus] = useState<{
    id: string;
    key: number;
  } | null>(null);
  const libraryJobFocusSeqRef = useRef(0);
  function openLibraryJob(jobId: string) {
    const cleanId = jobId.trim();
    if (!cleanId) return;
    libraryJobFocusSeqRef.current += 1;
    setLibraryJobFocus({ id: cleanId, key: libraryJobFocusSeqRef.current });
    setLibraryTab("jobs");
    setView("files");
  }
  const [settingsTab, setSettingsTab] = useState<SettingsTab>("engine");
  const [updateInfo, setUpdateInfo] = useState<SystemUpdateInfo | null>(null);
  const [checkingUpdate, setCheckingUpdate] = useState(false);
  const [updateError, setUpdateError] = useState("");
  const [dismissedUpdate, setDismissedUpdate] = useState(() => {
    try {
      return localStorage.getItem("melokeep-dismissed-update") || "";
    } catch {
      return "";
    }
  });
  const [dismissedPluginHint, setDismissedPluginHint] = useState(() => {
    try {
      return localStorage.getItem("melokeep-dismissed-plugin-hint") === "1";
    } catch {
      return false;
    }
  });
  const updateAutoChecked = useRef(false);
  const collectionView = ["playlists", "favorites", "import"].includes(view);
  function openSettings(tab: SettingsTab = "engine") {
    setSettingsTab(tab);
    setView("settings");
  }
  const [managing, setManaging] = useState(false);
  const [managementError, setManagementError] = useState("");
  const [queueManaging, setQueueManaging] = useState(false);
  const [queueSelected, setQueueSelected] = useState<Set<string>>(new Set());
  const [queueSaving, setQueueSaving] = useState(false);
  const queueWritePending = useRef(false);
  const [confirmation, setConfirmation] = useState<{
    title: string;
    description: string;
    deleteFilesDescription?: string;
    downloadDeleteFileCount?: number;
    run: () => Promise<void>;
  } | null>(null);
  const [deleteDownloadFiles, setDeleteDownloadFiles] = useState(false);
  const deleteDownloadFilesRef = useRef(false);
  function setDeleteDownloadFilesSynced(next: boolean) {
    deleteDownloadFilesRef.current = next;
    setDeleteDownloadFiles(next);
  }
  const [initialPlayer] = useState<LocalPlayerState>(() =>
    loadInitialPlayerPrefs(),
  );
  const [serverNavOrder, setServerNavOrder] = useState<string[] | null>(null);
  const [serverTreeWidth, setServerTreeWidth] = useState<number | null>(null);
  const [serverNavidromeView, setServerNavidromeView] =
    useState<NavidromeViewPreferences | null>(null);
  const [current, setCurrent] = useState<Track | null>(null),
    [playing, setPlaying] = useState(false),
    [loadingPlay, setLoadingPlay] = useState(false),
    [duration, setDuration] = useState(0),
    [volume, setVolume] = useState(initialPlayer.volume),
    [shuffle, setShuffle] = useState(initialPlayer.shuffle),
    [repeat, setRepeat] = useState(initialPlayer.repeat),
    [playbackRate, setPlaybackRate] = useState(initialPlayer.playbackRate),
    [continueListeningEnabled, setContinueListeningEnabled] = useState(
      initialPlayer.continueListeningEnabled,
    ),
    [resumeMinDurationSec, setResumeMinDurationSec] = useState(
      initialPlayer.resumeMinDurationSec,
    ),
    [lastActiveResumeMinDurationSec, setLastActiveResumeMinDurationSec] =
      useState(initialPlayer.lastActiveResumeMinDurationSec),
    [continueListeningShowEntry, setContinueListeningShowEntry] = useState(
      initialPlayer.continueListeningShowEntry,
    ),
    [continueListeningAutoResume, setContinueListeningAutoResume] = useState(
      initialPlayer.continueListeningAutoResume,
    ),
    [continueListeningRecordOnSkip, setContinueListeningRecordOnSkip] =
      useState(initialPlayer.continueListeningRecordOnSkip),
    [continueListeningMinPositionSec, setContinueListeningMinPositionSec] =
      useState(initialPlayer.continueListeningMinPositionSec);
  const [continueListening, setContinueListening] = useState<
    PlaybackProgressItem[]
  >([]);
  const continueListeningPrefs = useMemo(
    () =>
      extractContinueListeningPrefs({
        continueListeningEnabled,
        resumeMinDurationSec,
        lastActiveResumeMinDurationSec,
        continueListeningShowEntry,
        continueListeningAutoResume,
        continueListeningRecordOnSkip,
        continueListeningMinPositionSec,
      }),
    [
      continueListeningEnabled,
      resumeMinDurationSec,
      lastActiveResumeMinDurationSec,
      continueListeningShowEntry,
      continueListeningAutoResume,
      continueListeningRecordOnSkip,
      continueListeningMinPositionSec,
    ],
  );
  const refreshContinueListeningRef = useRef<() => Promise<void>>(
    async () => {},
  );
  const [lyricText, setLyricText] = useState(""),
    [lines, setLines] = useState<LyricLine[]>([]),
    [follow, setFollow] = useState(initialPlayer.follow),
    [largeLyrics, setLargeLyrics] = useState(initialPlayer.largeLyrics),
    [lyricsFontSize, setLyricsFontSize] = useState(
      initialPlayer.lyricsFontSize,
    ),
    [lyricsActiveColor, setLyricsActiveColor] = useState(
      initialPlayer.lyricsActiveColor,
    ),
    [lyricsInactiveOpacity, setLyricsInactiveOpacity] = useState(
      initialPlayer.lyricsInactiveOpacity,
    ),
    [lyricsAlign, setLyricsAlign] = useState(initialPlayer.lyricsAlign),
    [preloadMode, setPreloadMode] = useState(initialPlayer.preloadMode),
    [preloadSizeMb, setPreloadSizeMb] = useState(initialPlayer.preloadSizeMb),
    [preloadPercent, setPreloadPercent] = useState(
      initialPlayer.preloadPercent,
    );
  const playerPrefsRef = useRef<LocalPlayerState>(initialPlayer);
  const lastLocalPrefAtRef = useRef(0);
  playerPrefsRef.current = {
    volume,
    shuffle,
    repeat,
    playbackRate,
    continueListeningEnabled,
    resumeMinDurationSec,
    lastActiveResumeMinDurationSec,
    continueListeningShowEntry,
    continueListeningAutoResume,
    continueListeningRecordOnSkip,
    continueListeningMinPositionSec,
    follow,
    largeLyrics,
    lyricsFontSize,
    lyricsActiveColor,
    lyricsInactiveOpacity,
    lyricsAlign,
    preloadMode,
    preloadSizeMb,
    preloadPercent,
  };
  function getContinueListeningPrefs(): ContinueListeningPrefs {
    return extractContinueListeningPrefs(playerPrefsRef.current);
  }
  useEffect(() => {
    return subscribePreferencesPatch((patch) => {
      lastLocalPrefAtRef.current = Date.now();
      if (patch.navigation_order?.length) {
        setServerNavOrder(patch.navigation_order);
      }
      if (patch.library_tree_width !== undefined) {
        setServerTreeWidth(patch.library_tree_width);
      }
      if (patch.navidrome_view) {
        setServerNavidromeView((prev) => ({
          ...prev,
          ...patch.navidrome_view,
        }));
      }
    });
  }, []);
  const updatePlayerPrefs = useCallback(
    (
      patch: Partial<LocalPlayerState>,
      options: { debounceMs?: number } = {},
    ) => {
      const prevContinue = extractContinueListeningPrefs(
        playerPrefsRef.current,
      );
      const wasContinueEnabled =
        isContinueListeningFeatureEnabled(prevContinue);
      const hasContinuePatch =
        patch.continueListeningEnabled !== undefined ||
        patch.resumeMinDurationSec !== undefined ||
        patch.lastActiveResumeMinDurationSec !== undefined ||
        patch.continueListeningShowEntry !== undefined ||
        patch.continueListeningAutoResume !== undefined ||
        patch.continueListeningRecordOnSkip !== undefined ||
        patch.continueListeningMinPositionSec !== undefined;
      const merged: Partial<LocalPlayerState> = {
        ...playerPrefsRef.current,
        ...patch,
      };
      if (hasContinuePatch) {
        const nextContinue = updateContinueListeningPrefs(prevContinue, {
          ...(patch.continueListeningEnabled !== undefined
            ? { enabled: patch.continueListeningEnabled }
            : {}),
          ...(patch.resumeMinDurationSec !== undefined
            ? { resumeMinDurationSec: patch.resumeMinDurationSec }
            : {}),
          ...(patch.lastActiveResumeMinDurationSec !== undefined
            ? {
                lastActiveResumeMinDurationSec:
                  patch.lastActiveResumeMinDurationSec,
              }
            : {}),
          ...(patch.continueListeningShowEntry !== undefined
            ? { showEntry: patch.continueListeningShowEntry }
            : {}),
          ...(patch.continueListeningAutoResume !== undefined
            ? { autoResumeOnPlay: patch.continueListeningAutoResume }
            : {}),
          ...(patch.continueListeningRecordOnSkip !== undefined
            ? { recordOnManualSkip: patch.continueListeningRecordOnSkip }
            : {}),
          ...(patch.continueListeningMinPositionSec !== undefined
            ? { minRecordPositionSec: patch.continueListeningMinPositionSec }
            : {}),
        });
        merged.continueListeningEnabled = nextContinue.enabled;
        merged.resumeMinDurationSec = nextContinue.resumeMinDurationSec;
        merged.lastActiveResumeMinDurationSec =
          nextContinue.lastActiveResumeMinDurationSec;
        merged.continueListeningShowEntry = nextContinue.showEntry;
        merged.continueListeningAutoResume = nextContinue.autoResumeOnPlay;
        merged.continueListeningRecordOnSkip = nextContinue.recordOnManualSkip;
        merged.continueListeningMinPositionSec =
          nextContinue.minRecordPositionSec;
      }
      if (
        patch.lyricsFontSize !== undefined &&
        patch.largeLyrics === undefined
      ) {
        merged.largeLyrics = sanitizeLyricsFontSize(patch.lyricsFontSize) >= 28;
      } else if (
        patch.largeLyrics !== undefined &&
        patch.lyricsFontSize === undefined
      ) {
        merged.lyricsFontSize = patch.largeLyrics ? 28 : 24;
      }
      const next = normalizePlayerPrefs(merged, playerPrefsRef.current);
      playerPrefsRef.current = next;
      if (patch.volume !== undefined) setVolume(next.volume);
      if (patch.shuffle !== undefined) setShuffle(next.shuffle);
      if (patch.repeat !== undefined) setRepeat(next.repeat);
      if (patch.playbackRate !== undefined) setPlaybackRate(next.playbackRate);
      if (hasContinuePatch) {
        setContinueListeningEnabled(next.continueListeningEnabled);
        setResumeMinDurationSec(next.resumeMinDurationSec);
        setLastActiveResumeMinDurationSec(next.lastActiveResumeMinDurationSec);
        setContinueListeningShowEntry(next.continueListeningShowEntry);
        setContinueListeningAutoResume(next.continueListeningAutoResume);
        setContinueListeningRecordOnSkip(next.continueListeningRecordOnSkip);
        setContinueListeningMinPositionSec(
          next.continueListeningMinPositionSec,
        );
        const nowContinueEnabled = isContinueListeningFeatureEnabled(
          extractContinueListeningPrefs(next),
        );
        if (!nowContinueEnabled) {
          if (seekReportTimerRef.current !== null) {
            clearTimeout(seekReportTimerRef.current);
            seekReportTimerRef.current = null;
          }
          setContinueListening([]);
        } else if (!wasContinueEnabled) {
          void refreshContinueListeningRef.current();
        }
      }
      if (patch.follow !== undefined) setFollow(next.follow);
      if (
        patch.largeLyrics !== undefined ||
        patch.lyricsFontSize !== undefined
      ) {
        setLargeLyrics(next.largeLyrics);
        setLyricsFontSize(next.lyricsFontSize);
      }
      if (patch.lyricsActiveColor !== undefined) {
        setLyricsActiveColor(next.lyricsActiveColor);
      }
      if (patch.lyricsInactiveOpacity !== undefined) {
        setLyricsInactiveOpacity(next.lyricsInactiveOpacity);
      }
      if (patch.lyricsAlign !== undefined) {
        setLyricsAlign(next.lyricsAlign);
      }
      if (patch.preloadMode !== undefined) {
        setPreloadMode(next.preloadMode);
      }
      if (patch.preloadSizeMb !== undefined) {
        setPreloadSizeMb(next.preloadSizeMb);
      }
      if (patch.preloadPercent !== undefined) {
        setPreloadPercent(next.preloadPercent);
      }
      saveLocalPlayerPrefs(next);
      lastLocalPrefAtRef.current = Date.now();
      const defaultDebounce =
        patch.volume !== undefined ||
        patch.playbackRate !== undefined ||
        patch.lyricsFontSize !== undefined ||
        patch.lyricsInactiveOpacity !== undefined ||
        patch.lyricsActiveColor !== undefined ||
        patch.preloadSizeMb !== undefined ||
        patch.preloadPercent !== undefined
          ? 180
          : 0;
      scheduleSavePreferences(
        {
          player: toPlayerPreferences(next),
        },
        { debounceMs: options.debounceMs ?? defaultDebounce },
      );
    },
    [],
  );
  const [notice, setNotice] = useState(""),
    [toastPaused, setToastPaused] = useState(false),
    [authEnabled, setAuthEnabled] = useState(false),
    [loginRequired, setLoginRequired] = useState(false),
    [loginUser, setLoginUser] = useState(""),
    [loginPass, setLoginPass] = useState(""),
    [loginError, setLoginError] = useState(""),
    [loginBusy, setLoginBusy] = useState(false),
    [showLoginPassword, setShowLoginPassword] = useState(false),
    [busy, setBusy] = useState(false);
  const [qualityTracks, setQualityTracks] = useState<Track[] | null>(null),
    [qualities, setQualities] = useState<Record<string, string>>({}),
    [episodeContext, setEpisodeContext] = useState<EpisodeContext | null>(null),
    [epRangeStart, setEpRangeStart] = useState("1"),
    [epRangeEnd, setEpRangeEnd] = useState("100"),
    [batchDownload, setBatchDownload] = useState<BatchDownloadState | null>(
      null,
    ),
    [showPlaylist, setShowPlaylist] = useState(false),
    [playlistModalTracks, setPlaylistModalTracks] = useState<Track[] | null>(
      null,
    ),
    [targetPlaylistId, setTargetPlaylistId] = useState(""),
    [newPlaylistName, setNewPlaylistName] = useState(""),
    [importSource, setImportSource] = useState(""),
    [importId, setImportId] = useState("");
  useEffect(() => {
    setImportSource((current) => pickPlaylistImportSource(sources, current));
  }, [sources]);
  const audio = useRef<HTMLAudioElement>(null),
    playGeneration = useRef(0),
    searchGeneration = useRef(0),
    episodeLoadSeq = useRef(0),
    batchDownloadSeqRef = useRef(0),
    batchDownloadAbortRef = useRef<AbortController | null>(null),
    searchJob = useRef<string | null>(null),
    eventSource = useRef<EventSource | null>(null),
    startTime = useRef(0),
    currentRef = useRef<Track | null>(null),
    playbackQueue = useRef<Track[]>([]),
    playingFromQueue = useRef(false),
    shuffleOrderRef = useRef<{
      signature: string;
      tracks: Track[];
      cursor: number;
    }>({
      signature: "",
      tracks: [],
      cursor: -1,
    }),
    bufferingRef = useRef(false),
    activeAudioUrlRef = useRef<string | null>(null),
    historyReportedRef = useRef<string | null>(null),
    nextRef = useRef<() => void>(() => {}),
    draggedQueueIdRef = useRef<string | null>(null),
    loginRequiredRef = useRef(false),
    progressListSeqRef = useRef(0),
    lastProgressListRefreshAtRef = useRef(0),
    seekReportTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null),
    autoAdvanceEndedTrackIdRef = useRef<string | null>(null),
    manualSeekSeqRef = useRef(0),
    remoteSyncSeqRef = useRef(0),
    clientUpdatedAtRef = useRef(0),
    progressSyncRef = useRef<{
      generation: number;
      track: Track | null;
      trackKey: string;
      lastReportedMs: number;
      lastSyncedUpdatedAt: number;
      manualSeek: boolean;
      pendingManualSeekFlush: boolean;
      pendingResumeItem: PlaybackProgressItem | null;
      explicitResume: boolean;
      hadPriorUnfinishedRemote: boolean;
      reportedUnfinishedThisSession: boolean;
      inFlightSavePromise: Promise<unknown> | null;
      lookupSettled: boolean;
      metadataReady: boolean;
      autoResumeApplied: boolean;
      skipAutoResume: boolean;
      completedReported: boolean;
    }>({
      generation: 0,
      track: null,
      trackKey: "",
      lastReportedMs: 0,
      lastSyncedUpdatedAt: 0,
      manualSeek: false,
      pendingManualSeekFlush: false,
      pendingResumeItem: null,
      explicitResume: false,
      hadPriorUnfinishedRemote: false,
      reportedUnfinishedThisSession: false,
      inFlightSavePromise: null,
      lookupSettled: true,
      metadataReady: false,
      autoResumeApplied: false,
      skipAutoResume: false,
      completedReported: false,
    });
  loginRequiredRef.current = loginRequired;
  const refreshContinueListening = useCallback(async () => {
    if (loginRequiredRef.current) return;
    if (
      !isContinueListeningFeatureEnabled(
        extractContinueListeningPrefs(playerPrefsRef.current),
      )
    ) {
      setContinueListening([]);
      return;
    }
    const seq = ++progressListSeqRef.current;
    try {
      const res = await listPlaybackProgress({
        unfinishedOnly: true,
        limit: 20,
      });
      if (
        seq === progressListSeqRef.current &&
        !loginRequiredRef.current &&
        isContinueListeningFeatureEnabled(
          extractContinueListeningPrefs(playerPrefsRef.current),
        )
      ) {
        lastProgressListRefreshAtRef.current = Date.now();
        setContinueListening(Array.isArray(res?.items) ? res.items : []);
      }
    } catch {
      /* Keep current list on transient failures. */
    }
  }, []);
  refreshContinueListeningRef.current = refreshContinueListening;
  useEffect(() => {
    if (!shuffle) {
      shuffleOrderRef.current = { signature: "", tracks: [], cursor: -1 };
    }
  }, [shuffle]);
  useEffect(() => {
    const shortcut = (event: KeyboardEvent) => {
      if (
        loginRequired ||
        document.querySelector(
          'dialog[open], [role="dialog"][aria-modal="true"]',
        )
      )
        return;
      if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === "k") {
        event.preventDefault();
        setView("search");
        requestAnimationFrame(() => searchInput.current?.focus());
      } else if (
        event.code === "Space" &&
        !(
          event.target instanceof HTMLElement &&
          (event.target.closest(
            "input,textarea,select,button,a,summary,[role=button]",
          ) ||
            event.target.isContentEditable)
        )
      ) {
        event.preventDefault();
        const element = audio.current;
        if (currentRef.current && element) {
          if (element.paused)
            void element.play().catch((error) => {
              reportPlayback(
                currentRef.current!,
                "failed",
                "play",
                error.message,
              );
              fail(error);
            });
          else element.pause();
        }
      }
    };
    window.addEventListener("keydown", shortcut);
    return () => window.removeEventListener("keydown", shortcut);
  }, [loginRequired]);
  const fail = (error: unknown) =>
    setNotice(error instanceof Error ? error.message : String(error));
  const checkSystemUpdate = useCallback(async (force = false) => {
    setCheckingUpdate(true);
    setUpdateError("");
    try {
      const data = await api<SystemUpdateInfo>(
        force ? "/system/update?force=1" : "/system/update",
      );
      setUpdateInfo(data);
    } catch (error) {
      setUpdateError(error instanceof Error ? error.message : String(error));
    } finally {
      setCheckingUpdate(false);
    }
  }, []);
  const updateKey = updateTargetKey(updateInfo);
  const hasActiveUpdate = Boolean(
    updateInfo?.has_update && updateKey && updateKey !== dismissedUpdate,
  );
  function dismissUpdate(key: string) {
    setDismissedUpdate(key);
    try {
      localStorage.setItem("melokeep-dismissed-update", key);
    } catch {
      /* Storage is optional. */
    }
    lastLocalPrefAtRef.current = Date.now();
    scheduleSavePreferences({ dismissed_update: key });
  }
  const applyServerPreferences = useCallback(
    (prefs: Awaited<ReturnType<typeof fetchServerPreferences>>) => {
      const dirtyKeys = getDirtyPreferenceKeys();
      const pendingFlush: UIPreferences = {};
      if (dirtyKeys.has("appearance")) {
        pendingFlush.appearance = toAppearancePreferences(
          appearanceCtrl.appearance,
        );
      }
      if (dirtyKeys.has("navigation_order")) {
        try {
          const navRaw = localStorage.getItem("melokeep-navigation");
          const parsed: unknown = navRaw ? JSON.parse(navRaw) : null;
          if (Array.isArray(parsed) && parsed.length) {
            pendingFlush.navigation_order = parsed;
          }
        } catch {
          /* Storage is optional. */
        }
      }
      if (dirtyKeys.has("player")) {
        pendingFlush.player = toPlayerPreferences(playerPrefsRef.current);
      }
      if (dirtyKeys.has("library_tree_width")) {
        try {
          const raw = localStorage.getItem("melokeep-library-tree-width");
          const w = Number(raw);
          pendingFlush.library_tree_width =
            raw && Number.isFinite(w) && w >= 200 && w <= 480
              ? Math.round(w)
              : 0;
        } catch {
          /* Storage is optional. */
        }
      }
      if (dirtyKeys.has("navidrome_view")) {
        try {
          const navMode = localStorage.getItem("melokeep-navidrome-mode");
          const navLayout = localStorage.getItem("melokeep-navidrome-layout");
          if (navMode || navLayout) {
            pendingFlush.navidrome_view = {
              ...(navMode ? { mode: navMode } : {}),
              ...(navLayout ? { layout: navLayout } : {}),
            };
          }
        } catch {
          /* Storage is optional. */
        }
      }
      if (dirtyKeys.has("dismissed_update")) {
        try {
          pendingFlush.dismissed_update =
            localStorage.getItem("melokeep-dismissed-update") || "";
        } catch {
          /* Storage is optional. */
        }
      }

      const hasServerData = Boolean(
        prefs.appearance ||
        prefs.navigation_order?.length ||
        prefs.player ||
        prefs.library_tree_width !== undefined ||
        prefs.navidrome_view ||
        prefs.dismissed_update !== undefined,
      );
      if (hasServerData) {
        if (prefs.appearance && !dirtyKeys.has("appearance")) {
          appearanceCtrl.hydrateFromServer(prefs.appearance);
        }
        if (
          prefs.navigation_order?.length &&
          !dirtyKeys.has("navigation_order")
        ) {
          setServerNavOrder(prefs.navigation_order);
        }
        if (prefs.player && !dirtyKeys.has("player")) {
          const wasContinueEnabled = isContinueListeningFeatureEnabled(
            extractContinueListeningPrefs(playerPrefsRef.current),
          );
          const nextPlayer = parsePlayerPreferences(
            prefs.player,
            playerPrefsRef.current,
          );
          playerPrefsRef.current = nextPlayer;
          setVolume(nextPlayer.volume);
          setShuffle(nextPlayer.shuffle);
          setRepeat(nextPlayer.repeat);
          setPlaybackRate(nextPlayer.playbackRate);
          setContinueListeningEnabled(nextPlayer.continueListeningEnabled);
          setResumeMinDurationSec(nextPlayer.resumeMinDurationSec);
          setLastActiveResumeMinDurationSec(
            nextPlayer.lastActiveResumeMinDurationSec,
          );
          setContinueListeningShowEntry(nextPlayer.continueListeningShowEntry);
          setContinueListeningAutoResume(
            nextPlayer.continueListeningAutoResume,
          );
          setContinueListeningRecordOnSkip(
            nextPlayer.continueListeningRecordOnSkip,
          );
          setContinueListeningMinPositionSec(
            nextPlayer.continueListeningMinPositionSec,
          );
          setFollow(nextPlayer.follow);
          setLargeLyrics(nextPlayer.largeLyrics);
          setLyricsFontSize(nextPlayer.lyricsFontSize);
          setLyricsActiveColor(nextPlayer.lyricsActiveColor);
          setLyricsInactiveOpacity(nextPlayer.lyricsInactiveOpacity);
          setLyricsAlign(nextPlayer.lyricsAlign);
          setPreloadMode(nextPlayer.preloadMode);
          setPreloadSizeMb(nextPlayer.preloadSizeMb);
          setPreloadPercent(nextPlayer.preloadPercent);
          saveLocalPlayerPrefs(nextPlayer);
          const nowContinueEnabled = isContinueListeningFeatureEnabled(
            extractContinueListeningPrefs(nextPlayer),
          );
          if (!nowContinueEnabled) {
            setContinueListening([]);
          } else if (!wasContinueEnabled) {
            void refreshContinueListeningRef.current();
          }
        }
        if (
          typeof prefs.library_tree_width === "number" &&
          !dirtyKeys.has("library_tree_width")
        ) {
          setServerTreeWidth(prefs.library_tree_width);
        }
        if (prefs.navidrome_view && !dirtyKeys.has("navidrome_view")) {
          setServerNavidromeView(prefs.navidrome_view);
        }
        if (
          typeof prefs.dismissed_update === "string" &&
          !dirtyKeys.has("dismissed_update")
        ) {
          setDismissedUpdate(prefs.dismissed_update);
          try {
            localStorage.setItem(
              "melokeep-dismissed-update",
              prefs.dismissed_update,
            );
          } catch {
            /* Storage is optional. */
          }
        }
        if (Object.keys(pendingFlush).length > 0) {
          scheduleSavePreferences(pendingFlush);
        }
        return;
      }

      // Migrate pre-existing non-default localStorage preferences on first server sync.
      const patch: UIPreferences = { ...pendingFlush };
      try {
        const curApp = appearanceCtrl.appearance;
        if (
          !patch.appearance &&
          (curApp.mode !== "system" ||
            curApp.lightPreset !== "pure-light" ||
            curApp.darkPreset !== "obsidian" ||
            curApp.customAccent !== "" ||
            !curApp.ambientGlow ||
            curApp.density !== "modern")
        ) {
          patch.appearance = toAppearancePreferences(curApp);
        }
        const navRaw = localStorage.getItem("melokeep-navigation");
        if (!patch.navigation_order && navRaw) {
          const parsed: unknown = JSON.parse(navRaw);
          if (Array.isArray(parsed) && parsed.length) {
            patch.navigation_order = parsed;
          }
        }
        const treeW = Number(
          localStorage.getItem("melokeep-library-tree-width"),
        );
        if (
          patch.library_tree_width === undefined &&
          Number.isFinite(treeW) &&
          treeW >= 200 &&
          treeW <= 480
        ) {
          patch.library_tree_width = Math.round(treeW);
        }
        const navMode = localStorage.getItem("melokeep-navidrome-mode");
        const navLayout = localStorage.getItem("melokeep-navidrome-layout");
        if (!patch.navidrome_view && (navMode || navLayout)) {
          patch.navidrome_view = {
            ...(navMode ? { mode: navMode } : {}),
            ...(navLayout ? { layout: navLayout } : {}),
          };
        }
        const dismissed = localStorage.getItem("melokeep-dismissed-update");
        if (patch.dismissed_update === undefined && dismissed) {
          patch.dismissed_update = dismissed;
        }
        const curPlayer = playerPrefsRef.current;
        if (
          !patch.player &&
          (curPlayer.volume !== DEFAULT_PLAYER_PREFS.volume ||
            curPlayer.shuffle !== DEFAULT_PLAYER_PREFS.shuffle ||
            curPlayer.repeat !== DEFAULT_PLAYER_PREFS.repeat ||
            curPlayer.playbackRate !== DEFAULT_PLAYER_PREFS.playbackRate ||
            curPlayer.continueListeningEnabled !==
              DEFAULT_PLAYER_PREFS.continueListeningEnabled ||
            curPlayer.resumeMinDurationSec !==
              DEFAULT_PLAYER_PREFS.resumeMinDurationSec ||
            curPlayer.continueListeningShowEntry !==
              DEFAULT_PLAYER_PREFS.continueListeningShowEntry ||
            curPlayer.continueListeningAutoResume !==
              DEFAULT_PLAYER_PREFS.continueListeningAutoResume ||
            curPlayer.continueListeningRecordOnSkip !==
              DEFAULT_PLAYER_PREFS.continueListeningRecordOnSkip ||
            curPlayer.continueListeningMinPositionSec !==
              DEFAULT_PLAYER_PREFS.continueListeningMinPositionSec ||
            curPlayer.follow !== DEFAULT_PLAYER_PREFS.follow ||
            curPlayer.largeLyrics !== DEFAULT_PLAYER_PREFS.largeLyrics ||
            curPlayer.lyricsFontSize !== DEFAULT_PLAYER_PREFS.lyricsFontSize ||
            curPlayer.lyricsActiveColor !==
              DEFAULT_PLAYER_PREFS.lyricsActiveColor ||
            curPlayer.lyricsInactiveOpacity !==
              DEFAULT_PLAYER_PREFS.lyricsInactiveOpacity ||
            curPlayer.lyricsAlign !== DEFAULT_PLAYER_PREFS.lyricsAlign ||
            curPlayer.preloadMode !== DEFAULT_PLAYER_PREFS.preloadMode ||
            curPlayer.preloadSizeMb !== DEFAULT_PLAYER_PREFS.preloadSizeMb ||
            curPlayer.preloadPercent !== DEFAULT_PLAYER_PREFS.preloadPercent)
        ) {
          patch.player = toPlayerPreferences(curPlayer);
        }
      } catch {
        /* Storage is optional. */
      }
      if (Object.keys(patch).length > 0) {
        scheduleSavePreferences(patch);
      }
    },
    [appearanceCtrl],
  );
  async function load() {
    const prefSeq = getPreferencesMutationSeq();
    const progressSeq = ++progressListSeqRef.current;
    const shouldFetchProgress = isContinueListeningFeatureEnabled(
      extractContinueListeningPrefs(playerPrefsRef.current),
    );
    const [cfg, favs, list, downloads, collections, serverPrefs, progressRes] =
      await Promise.all([
        api<Config>("/config"),
        api<Track[]>("/favorites"),
        api<Track[]>("/playlist"),
        api<DownloadJob[]>("/downloads?limit=500"),
        api<PlaylistSummary[]>("/playlists"),
        fetchServerPreferences().catch(() => null),
        shouldFetchProgress
          ? listPlaybackProgress({ unfinishedOnly: true, limit: 20 }).catch(
              () => null,
            )
          : Promise.resolve(null),
      ]);
    setConfig(cfg);
    setFavorites(favs);
    setPlaylist(list);
    setJobs(downloads);
    setSavedPlaylists(collections);
    if (progressRes && progressSeq === progressListSeqRef.current) {
      lastProgressListRefreshAtRef.current = Date.now();
      setContinueListening(
        Array.isArray(progressRes.items) ? progressRes.items : [],
      );
    } else if (
      !shouldFetchProgress &&
      progressSeq === progressListSeqRef.current
    ) {
      setContinueListening([]);
    }
    if (serverPrefs && getPreferencesMutationSeq() === prefSeq) {
      applyServerPreferences(serverPrefs);
    }
    if (!updateAutoChecked.current) {
      updateAutoChecked.current = true;
      void checkSystemUpdate(false);
    }
  }
  useEffect(() => {
    if (loginRequired) return;
    const onVisible = () => {
      if (document.visibilityState !== "visible") return;
      if (Date.now() - lastLocalPrefAtRef.current < 1000) return;
      const prefSeq = getPreferencesMutationSeq();
      void fetchServerPreferences()
        .then((prefs) => {
          if (getPreferencesMutationSeq() === prefSeq) {
            applyServerPreferences(prefs);
          }
        })
        .catch(() => {});
    };
    document.addEventListener("visibilitychange", onVisible);
    return () => document.removeEventListener("visibilitychange", onVisible);
  }, [loginRequired, applyServerPreferences]);
  useEffect(() => {
    const login = () => {
      searchGeneration.current++;
      eventSource.current?.close();
      eventSource.current = null;
      searchJob.current = null;
      if (seekReportTimerRef.current !== null) {
        clearTimeout(seekReportTimerRef.current);
        seekReportTimerRef.current = null;
      }
      loginRequiredRef.current = true;
      playbackPreloader.abortInFlight();
      setContinueListening([]);
      setSearching(false);
      setAuthEnabled(true);
      setLoginRequired(true);
    };
    window.addEventListener("melokeep-login", login);
    api<{ authenticated: boolean; required?: boolean }>("/auth/status")
      .then((status) => {
        setAuthEnabled(Boolean(status.required));
        if (status.authenticated) load().catch(fail);
        else {
          loginRequiredRef.current = true;
          setLoginRequired(true);
        }
      })
      .catch(fail);
    const stopBufferObserver = playbackBuffer.startObserver();
    return () => {
      window.removeEventListener("melokeep-login", login);
      eventSource.current?.close();
      batchDownloadAbortRef.current?.abort();
      stopBufferObserver();
      playbackBuffer.reset();
      playbackPreloader.destroy();
      if (searchJob.current)
        void api(`/search/jobs/${searchJob.current}`, "DELETE").catch(() => {});
    };
  }, []);
  useEffect(() => {
    if (!notice) {
      setToastPaused(false);
    }
  }, [notice]);
  useEffect(() => {
    if (!notice || toastPaused) return;
    const timer = setTimeout(() => setNotice(""), 6500);
    return () => clearTimeout(timer);
  }, [notice, toastPaused]);
  const hasActiveDownloads = jobs.some((job) =>
    ["queued", "resolving", "downloading", "enriching"].includes(job.status),
  );
  useEffect(() => {
    if (loginRequired) return;
    const controller = new AbortController();
    let timer: ReturnType<typeof setTimeout>;
    let running = false;
    async function poll() {
      if (running || controller.signal.aborted) return;
      clearTimeout(timer);
      running = true;
      try {
        if (!document.hidden) {
          const next = await api<DownloadJob[]>(
            "/downloads?limit=500",
            "GET",
            undefined,
            controller.signal,
          );
          if (!controller.signal.aborted)
            setJobs((previous) =>
              JSON.stringify(previous) === JSON.stringify(next)
                ? previous
                : next,
            );
        }
      } catch {
        /* The next poll recovers transient network failures. */
      } finally {
        running = false;
        if (!controller.signal.aborted)
          timer = setTimeout(
            () => void poll(),
            document.hidden ? 30000 : hasActiveDownloads ? 1500 : 15000,
          );
      }
    }
    const resume = () => {
      if (!document.hidden) void poll();
    };
    timer = setTimeout(() => void poll(), hasActiveDownloads ? 1500 : 15000);
    document.addEventListener("visibilitychange", resume);
    return () => {
      controller.abort();
      clearTimeout(timer);
      document.removeEventListener("visibilitychange", resume);
    };
  }, [loginRequired, hasActiveDownloads]);
  useEffect(() => {
    if (view === "files") void loadLibraryFiles({ cursor: null });
  }, [view]);
  useEffect(() => {
    const element = audio.current;
    if (!element) return;
    element.volume = volume;
  }, [volume]);
  useEffect(() => {
    applyAudioPlaybackRate(audio.current, playbackRate);
  }, [playbackRate]);
  currentRef.current = current;
  const favIds = useMemo(
    () => new Set(favorites.map((t) => t.id)),
    [favorites],
  );
  const tableTracks =
    view === "favorites"
      ? favorites
      : view === "playlists"
        ? activePlaylist?.tracks || []
        : tracks;
  const effectiveSearchCategory =
    view === "search" &&
    !episodeContext &&
    searchCategoryBuckets.length > 1 &&
    searchCategoryFilter !== SOURCE_FILTER_ALL &&
    searchCategorySourceIds.has(searchCategoryFilter)
      ? searchCategoryFilter
      : SOURCE_FILTER_ALL;
  useEffect(() => {
    if (
      searchCategoryFilter !== SOURCE_FILTER_ALL &&
      (searchCategoryBuckets.length <= 1 ||
        !searchCategorySourceIds.has(searchCategoryFilter))
    ) {
      setSearchCategoryFilter(SOURCE_FILTER_ALL);
    }
  }, [
    searchCategoryBuckets.length,
    searchCategoryFilter,
    searchCategorySourceIds,
  ]);
  useEffect(() => {
    if (
      view === "search" &&
      !episodeContext &&
      sourceFilter !== "all" &&
      enabledSearchSources.length > 0 &&
      !enabledSearchSources.some((s) => s.id === sourceFilter)
    ) {
      setSourceFilter("all");
    }
  }, [view, episodeContext, sourceFilter, enabledSearchSources]);
  const activeSearchCategoryIds =
    effectiveSearchCategory !== SOURCE_FILTER_ALL
      ? (searchCategorySourceIds.get(effectiveSearchCategory) ?? null)
      : null;
  const categoryFilteredTracks = useMemo(() => {
    if (!activeSearchCategoryIds) return tableTracks;
    return tableTracks.filter((track) =>
      activeSearchCategoryIds.has(track.source),
    );
  }, [tableTracks, activeSearchCategoryIds]);
  const visibleSearchSources = useMemo(() => {
    if (!activeSearchCategoryIds) return enabledSearchSources;
    return enabledSearchSources.filter((s) =>
      activeSearchCategoryIds.has(s.id),
    );
  }, [enabledSearchSources, activeSearchCategoryIds]);
  function handleSelectSearchCategory(nextCategory: string) {
    setSearchCategoryFilter(nextCategory);
    if (nextCategory === SOURCE_FILTER_ALL) return;
    if (sourceFilter !== "all") {
      const allowed = searchCategorySourceIds.get(nextCategory);
      if (!allowed || !allowed.has(sourceFilter)) {
        setSourceFilter("all");
      }
    }
  }
  const display = useMemo(
    () =>
      selectResults(categoryFilteredTracks, sourceFilter, filter, false, sort),
    [categoryFilteredTracks, sourceFilter, filter, sort],
  );
  const lastSearch = useRef("");
  const hasSearchStateToReset = Boolean(
    query.trim() ||
    tracks.length ||
    searching ||
    episodeContext ||
    sourceFilter !== "all" ||
    searchCategoryFilter !== SOURCE_FILTER_ALL ||
    filter !== "all" ||
    sort !== "relevance" ||
    selected.size > 0 ||
    Object.keys(statuses).length > 0,
  );
  function resetSearchView() {
    searchGeneration.current++;
    episodeLoadSeq.current++;
    eventSource.current?.close();
    if (searchJob.current) {
      void api(`/search/jobs/${searchJob.current}`, "DELETE").catch(() => {});
    }
    searchJob.current = null;
    eventSource.current = null;
    lastSearch.current = "";
    setQuery("");
    setTracks([]);
    setStatuses({});
    setSearching(false);
    setFirstMs(null);
    setEpisodeContext(null);
    setSourceFilter("all");
    setSearchCategoryFilter(SOURCE_FILTER_ALL);
    setFilter("all");
    setSort("relevance");
    setSelected(new Set());
    searchInput.current?.focus();
  }
  async function search(keyword = query) {
    if (!keyword.trim() || !config) return;
    ++episodeLoadSeq.current;
    setEpisodeContext(null);
    setSearchCategoryFilter(SOURCE_FILTER_ALL);
    const generation = ++searchGeneration.current;
    eventSource.current?.close();
    const previousJob = searchJob.current;
    searchJob.current = null;
    setView("search");
    setQuery(keyword);
    setTracks([]);
    setSelected(new Set());
    setStatuses(
      Object.fromEntries(
        config.sources.map((id) => [id, { state: "searching" }]),
      ),
    );
    setSearching(true);
    setFirstMs(null);
    startTime.current = performance.now();
    try {
      if (previousJob) await api(`/search/jobs/${previousJob}`, "DELETE");
      if (generation !== searchGeneration.current) return;
      const { id } = await api<{ id: string }>("/search/jobs", "POST", {
        keyword,
        sources: config.sources,
        refresh: lastSearch.current === keyword.trim(),
      });
      lastSearch.current = keyword.trim();
      if (generation !== searchGeneration.current) {
        void api(`/search/jobs/${id}`, "DELETE").catch(() => {});
        return;
      }
      searchJob.current = id;
      const events = new EventSource(`/api/search/jobs/${id}/events`, {
        withCredentials: true,
      });
      eventSource.current = events;
      const receive = (event: MessageEvent) => {
        if (generation !== searchGeneration.current) return;
        const track: Track = JSON.parse(event.data);
        setTracks((previous) => {
          const index = previous.findIndex((t) => t.id === track.id);
          if (index === -1) return [...previous, track];
          const next = [...previous];
          next[index] = track;
          return next;
        });
        setFirstMs(
          (previous) =>
            previous ?? Math.round(performance.now() - startTime.current),
        );
      };
      events.addEventListener("candidate", receive as EventListener);
      events.addEventListener("track", receive as EventListener);
      events.addEventListener("source", (event) => {
        if (generation !== searchGeneration.current) return;
        const value = JSON.parse((event as MessageEvent).data);
        setStatuses((previous) => ({ ...previous, [value.id]: value.status }));
      });
      const finish = (detail = "本次搜索已结束，音源未返回结果") => {
        if (generation !== searchGeneration.current) return;
        setSearching(false);
        searchJob.current = null;
        eventSource.current = null;
        setStatuses((previous) =>
          Object.fromEntries(
            Object.entries(previous).map(([id, status]) => [
              id,
              status.state === "searching"
                ? { state: "stopped", detail }
                : status,
            ]),
          ),
        );
        events.close();
      };
      events.addEventListener("done", () => finish());
      events.addEventListener("error", (event) => {
        if (generation !== searchGeneration.current) return;
        const hasPayload =
          "data" in event &&
          String((event as MessageEvent).data || "").trim() !== "";
        const detail = hasPayload
          ? JSON.parse(String((event as MessageEvent).data)).detail
          : "搜索连接已断开，请重新搜索";
        finish(detail);
        setNotice(detail);
        void api(`/search/jobs/${id}`, "DELETE").catch(() => {});
      });
    } catch (error) {
      if (generation === searchGeneration.current) {
        setSearching(false);
        fail(error);
      }
    }
  }
  function maybeReportListeningHistory(
    positionSec: number,
    durationSec: number,
  ) {
    const track = currentRef.current;
    if (!track) return;
    const reportKey = `${playGeneration.current}:${track.id}`;
    if (historyReportedRef.current === reportKey) return;
    if (!shouldReportWebListeningHistory(positionSec, durationSec)) return;
    historyReportedRef.current = reportKey;
    void reportListeningHistory({
      track_id: track.id,
      title: track.title,
      artist: track.artist,
      album: track.album || undefined,
      source: track.source || undefined,
      duration_ms:
        Number.isFinite(durationSec) && durationSec > 0
          ? Math.round(durationSec * 1000)
          : undefined,
      played_ms: Math.round(positionSec * 1000),
      played_at: Math.floor(Date.now() / 1000),
    }).catch(() => {});
  }
  function reportPlayback(
    track: Track,
    event: "started" | "failed" | "stalled" | "recovered",
    stage: "prepare" | "format" | "play" | "media" | "buffer",
    detail = "",
  ) {
    const element = audio.current;
    void api("/playback/events", "POST", {
      track_id: track.id,
      event,
      stage,
      detail: detail.slice(0, 2000),
      code: element?.error?.code || 0,
      network_state: element?.networkState || 0,
      ready_state: element?.readyState || 0,
      position: Math.max(
        0,
        Number.isFinite(element?.currentTime) ? element!.currentTime : 0,
      ),
      browser: navigator.userAgent.slice(0, 300),
    }).catch(() => {});
  }
  function nextClientUpdatedAt(): number {
    const now = Date.now();
    const next =
      now > clientUpdatedAtRef.current ? now : clientUpdatedAtRef.current + 1;
    clientUpdatedAtRef.current = next;
    return next;
  }
  function maybeApplyAutoResume(generation: number) {
    const sync = progressSyncRef.current;
    if (
      sync.generation !== generation ||
      playGeneration.current !== generation ||
      sync.skipAutoResume ||
      sync.manualSeek ||
      sync.autoResumeApplied ||
      !sync.metadataReady ||
      !sync.pendingResumeItem
    ) {
      return;
    }
    const element = audio.current;
    const track = sync.track;
    if (!element || !track || !element.getAttribute("src")) return;

    const item = sync.pendingResumeItem;
    const durSec =
      Number.isFinite(element.duration) && element.duration > 0
        ? element.duration
        : track.duration || 0;
    const prefs = getContinueListeningPrefs();
    const canResume = sync.explicitResume
      ? shouldExplicitResumeProgress(item, durSec)
      : shouldAutoResumeProgress(item, durSec, prefs);
    if (!canResume) {
      return;
    }

    const maxTargetSec = durSec > 1 ? durSec - 1 : item.position_ms / 1000;
    const targetSec = Math.max(
      0,
      Math.min(item.position_ms / 1000, maxTargetSec),
    );
    if (element.currentTime > targetSec && element.currentTime >= 5) {
      return;
    }

    const targetPosMs = Math.round(targetSec * 1000);
    sync.autoResumeApplied = true;
    sync.lastReportedMs = targetPosMs;
    element.currentTime = targetSec;
    playbackClock.set(targetSec);
    setNotice(`已同步续播至 ${formatProgressClock(targetPosMs)}`);
  }
  function sendProgressReport(options: {
    track: Track;
    generation: number;
    positionSec: number;
    durationSec: number;
    completed: boolean;
    keepalive?: boolean;
    refreshList?: boolean;
  }) {
    if (
      loginRequiredRef.current ||
      !isSyncableWebTrack(options.track) ||
      !isContinueListeningFeatureEnabled(getContinueListeningPrefs())
    ) {
      return;
    }
    const durMs =
      Number.isFinite(options.durationSec) && options.durationSec > 0
        ? Math.round(options.durationSec * 1000)
        : 0;
    const posMs = options.completed
      ? 0
      : Math.max(0, Math.round(options.positionSec * 1000));
    const payload: PlaybackProgressUpsertPayload = {
      track_id: options.track.id,
      source: options.track.source || undefined,
      source_id: options.track.source_id || undefined,
      title: options.track.title || undefined,
      artist: options.track.artist || undefined,
      album: options.track.album || undefined,
      cover: options.track.cover || undefined,
      position_ms: posMs,
      duration_ms: durMs,
      completed: options.completed,
      client_updated_at: nextClientUpdatedAt(),
    };
    const sync = progressSyncRef.current;
    if (sync.generation === options.generation) {
      sync.lastReportedMs = posMs;
      sync.pendingManualSeekFlush = false;
      if (options.completed) {
        sync.completedReported = true;
        sync.reportedUnfinishedThisSession = false;
        sync.hadPriorUnfinishedRemote = false;
      } else {
        sync.reportedUnfinishedThisSession = true;
      }
    }
    const savePromise = savePlaybackProgress(payload, {
      keepalive: options.keepalive,
    })
      .then((res) => {
        if (
          res?.item &&
          !res.ignored &&
          progressSyncRef.current.generation === options.generation
        ) {
          progressSyncRef.current.trackKey =
            res.item.track_key || progressSyncRef.current.trackKey;
          progressSyncRef.current.lastSyncedUpdatedAt = Math.max(
            progressSyncRef.current.lastSyncedUpdatedAt,
            res.item.updated_at || 0,
          );
        }
        if (options.refreshList && !options.keepalive) {
          void refreshContinueListening();
        }
      })
      .catch(() => {})
      .finally(() => {
        if (
          progressSyncRef.current.generation === options.generation &&
          progressSyncRef.current.inFlightSavePromise === savePromise
        ) {
          progressSyncRef.current.inFlightSavePromise = null;
        }
      });
    if (sync.generation === options.generation) {
      sync.inFlightSavePromise = savePromise;
    }
  }
  function flushCurrentProgress(
    keepalive: boolean,
    options: {
      refreshList?: boolean;
      minDeltaMs?: number;
      explicitSeek?: boolean;
    } = {},
  ) {
    if (seekReportTimerRef.current !== null) {
      clearTimeout(seekReportTimerRef.current);
      seekReportTimerRef.current = null;
    }
    const sync = progressSyncRef.current;
    const track = sync.track || currentRef.current;
    const element = audio.current;
    const prefs = getContinueListeningPrefs();
    if (
      loginRequiredRef.current ||
      !isContinueListeningFeatureEnabled(prefs) ||
      !track ||
      !isSyncableWebTrack(track) ||
      sync.generation !== playGeneration.current ||
      sync.completedReported ||
      !element?.getAttribute("src")
    ) {
      return;
    }
    const posSec = Number.isFinite(element.currentTime)
      ? element.currentTime
      : playbackClock.get();
    const durSec =
      Number.isFinite(element.duration) && element.duration > 0
        ? element.duration
        : track.duration || 0;
    const completed =
      element.ended || shouldMarkProgressCompleted(posSec, durSec);
    if (completed) {
      if (
        isTrackEligibleForWebProgress(durSec, prefs) ||
        sync.hadPriorUnfinishedRemote ||
        sync.reportedUnfinishedThisSession
      ) {
        sendProgressReport({
          track,
          generation: sync.generation,
          positionSec: 0,
          durationSec: durSec,
          completed: true,
          keepalive,
          refreshList: options.refreshList ?? !keepalive,
        });
      } else {
        sync.completedReported = true;
      }
      return;
    }
    const explicitSeek = Boolean(
      (options.explicitSeek || sync.pendingManualSeekFlush) && durSec > 0,
    );
    if (
      !shouldRecordWebProgress(posSec, durSec, sync.lastReportedMs, prefs, true)
    ) {
      return;
    }
    const posMs = Math.round(posSec * 1000);
    const minDeltaMs = options.minDeltaMs ?? 500;
    if (
      !explicitSeek &&
      sync.lastReportedMs > 0 &&
      Math.abs(posMs - sync.lastReportedMs) < minDeltaMs
    ) {
      return;
    }
    sendProgressReport({
      track,
      generation: sync.generation,
      positionSec: posSec,
      durationSec: durSec,
      completed: false,
      keepalive,
      refreshList: options.refreshList ?? !keepalive,
    });
  }
  function handleOutgoingTrackBeforePlay(options: {
    isAutoAdvance: boolean;
    nextTrack: Track;
    resumeItem?: PlaybackProgressItem;
  }) {
    if (seekReportTimerRef.current !== null) {
      clearTimeout(seekReportTimerRef.current);
      seekReportTimerRef.current = null;
    }
    const sync = progressSyncRef.current;
    const track = sync.track || currentRef.current;
    const element = audio.current;
    if (
      loginRequiredRef.current ||
      !track ||
      !isSyncableWebTrack(track) ||
      sync.generation !== playGeneration.current ||
      sync.completedReported ||
      !element?.getAttribute("src")
    ) {
      return;
    }
    const sameTrackResume = isSameTrackExplicitResume({
      currentTrack: track,
      currentTrackKey: sync.trackKey,
      nextTrack: options.nextTrack,
      resumeItem: options.resumeItem,
    });
    if (sameTrackResume) {
      return;
    }
    const prefs = getContinueListeningPrefs();
    const posSec = Number.isFinite(element.currentTime)
      ? element.currentTime
      : playbackClock.get();
    const durSec =
      Number.isFinite(element.duration) && element.duration > 0
        ? element.duration
        : track.duration || 0;

    if (options.isAutoAdvance) {
      if (element.ended || shouldMarkProgressCompleted(posSec, durSec)) {
        if (
          isContinueListeningFeatureEnabled(prefs) &&
          (isTrackEligibleForWebProgress(durSec, prefs) ||
            sync.hadPriorUnfinishedRemote ||
            sync.reportedUnfinishedThisSession)
        ) {
          sendProgressReport({
            track,
            generation: sync.generation,
            positionSec: 0,
            durationSec: durSec,
            completed: true,
            keepalive: false,
            refreshList: true,
          });
        } else {
          sync.completedReported = true;
        }
      }
      return;
    }

    const action = decideManualSwitchProgressAction({
      positionSec: posSec,
      durationSec: durSec,
      ended: element.ended,
      lastReportedMs: sync.lastReportedMs,
      hadPriorUnfinishedRemote: sync.hadPriorUnfinishedRemote,
      reportedUnfinishedThisSession: sync.reportedUnfinishedThisSession,
      isSameTrackExplicitResume: sameTrackResume,
      prefs,
    });

    if (action.type === "complete") {
      sendProgressReport({
        track,
        generation: sync.generation,
        positionSec: 0,
        durationSec: durSec,
        completed: true,
        keepalive: false,
        refreshList: true,
      });
      return;
    }

    if (action.type === "revoke") {
      const revokedTrackKey = sync.trackKey;
      const inFlight = sync.inFlightSavePromise;
      sync.reportedUnfinishedThisSession = false;
      sync.lastReportedMs = 0;
      sync.completedReported = true;
      setContinueListening((previous) =>
        previous.filter((entry) =>
          revokedTrackKey
            ? entry.track_key !== revokedTrackKey && entry.track_id !== track.id
            : entry.track_id !== track.id,
        ),
      );
      const waitBeforeDelete = inFlight
        ? inFlight.catch(() => {})
        : Promise.resolve();
      void waitBeforeDelete.then(() =>
        deletePlaybackProgress({
          track_id: track.id,
          source: track.source || undefined,
          source_id: track.source_id || undefined,
        })
          .catch(() => {})
          .finally(() => {
            void refreshContinueListening();
          }),
      );
      return;
    }

    if (action.type === "report") {
      const posMs = Math.round(posSec * 1000);
      if (
        !sync.pendingManualSeekFlush &&
        sync.lastReportedMs > 0 &&
        Math.abs(posMs - sync.lastReportedMs) < 500
      ) {
        return;
      }
      sendProgressReport({
        track,
        generation: sync.generation,
        positionSec: posSec,
        durationSec: durSec,
        completed: false,
        keepalive: false,
        refreshList: true,
      });
    }
  }
  function maybeReportPlaybackProgress(
    positionSec: number,
    durationSec: number,
  ) {
    const sync = progressSyncRef.current;
    const track = sync.track || currentRef.current;
    const prefs = getContinueListeningPrefs();
    if (
      loginRequiredRef.current ||
      !isContinueListeningFeatureEnabled(prefs) ||
      !track ||
      !isSyncableWebTrack(track) ||
      sync.generation !== playGeneration.current ||
      sync.completedReported
    ) {
      return;
    }
    if (shouldMarkProgressCompleted(positionSec, durationSec)) {
      if (
        isTrackEligibleForWebProgress(durationSec, prefs) ||
        sync.hadPriorUnfinishedRemote ||
        sync.reportedUnfinishedThisSession
      ) {
        sendProgressReport({
          track,
          generation: sync.generation,
          positionSec: 0,
          durationSec,
          completed: true,
          refreshList: true,
        });
      } else {
        sync.completedReported = true;
      }
      return;
    }
    if (!sync.lookupSettled) return;
    if (
      !shouldRecordWebProgress(
        positionSec,
        durationSec,
        sync.lastReportedMs,
        prefs,
        false,
      )
    ) {
      return;
    }
    sendProgressReport({
      track,
      generation: sync.generation,
      positionSec,
      durationSec,
      completed: false,
    });
  }
  async function syncCurrentTrackRemoteProgress(
    track: Track,
    generation: number,
    element: HTMLAudioElement,
  ) {
    if (
      loginRequiredRef.current ||
      !isContinueListeningFeatureEnabled(getContinueListeningPrefs()) ||
      !isSyncableWebTrack(track) ||
      !element.getAttribute("src") ||
      element.ended
    ) {
      return;
    }
    const checkSeq = ++remoteSyncSeqRef.current;
    const manualSeekAtStart = manualSeekSeqRef.current;
    try {
      const resp = await lookupPlaybackProgress({
        track_id: track.id,
        source: track.source || undefined,
        source_id: track.source_id || undefined,
      });
      const sync = progressSyncRef.current;
      if (
        checkSeq !== remoteSyncSeqRef.current ||
        manualSeekSeqRef.current !== manualSeekAtStart ||
        sync.generation !== generation ||
        playGeneration.current !== generation ||
        !element.getAttribute("src") ||
        element.ended
      ) {
        return;
      }
      if (!resp.found || !resp.item) return;
      const item = resp.item;
      if (item.track_key) {
        sync.trackKey = item.track_key;
      }
      const currentMs = Math.round((element.currentTime || 0) * 1000);
      const durSec =
        Number.isFinite(element.duration) && element.duration > 0
          ? element.duration
          : track.duration || 0;
      const prefs = getContinueListeningPrefs();
      if (
        !item.completed &&
        item.position_ms > 0 &&
        item.updated_at > sync.lastSyncedUpdatedAt
      ) {
        sync.hadPriorUnfinishedRemote = true;
      }
      if (
        item.updated_at > sync.lastSyncedUpdatedAt &&
        Math.abs(item.position_ms - currentMs) >= 3000 &&
        shouldAutoResumeProgress(item, durSec, prefs)
      ) {
        const maxTargetSec = durSec > 1 ? durSec - 1 : item.position_ms / 1000;
        const targetSec = Math.max(
          0,
          Math.min(item.position_ms / 1000, maxTargetSec),
        );
        const targetPosMs = Math.round(targetSec * 1000);
        sync.lastSyncedUpdatedAt = item.updated_at;
        sync.lastReportedMs = targetPosMs;
        element.currentTime = targetSec;
        playbackClock.set(targetSec);
        setNotice(`已同步续播至 ${formatProgressClock(targetPosMs)}`);
      } else {
        sync.lastSyncedUpdatedAt = Math.max(
          sync.lastSyncedUpdatedAt,
          item.updated_at || 0,
        );
      }
    } catch {
      /* Ignore transient lookup errors during foreground/resume sync. */
    }
  }
  const progressHandlersRef = useRef({
    flushHidden: () => {},
    syncVisible: () => {},
  });
  progressHandlersRef.current = {
    flushHidden: () => {
      flushCurrentProgress(true);
    },
    syncVisible: () => {
      if (
        loginRequiredRef.current ||
        !isContinueListeningFeatureEnabled(getContinueListeningPrefs())
      ) {
        return;
      }
      if (Date.now() - lastProgressListRefreshAtRef.current >= 2000) {
        void refreshContinueListening();
      }
      const element = audio.current;
      const track = currentRef.current;
      if (
        track &&
        element &&
        element.getAttribute("src") &&
        !element.ended &&
        progressSyncRef.current.generation === playGeneration.current
      ) {
        void syncCurrentTrackRemoteProgress(
          track,
          playGeneration.current,
          element,
        );
      }
    },
  };
  useEffect(() => {
    const onVisibilityChange = () => {
      if (document.visibilityState === "hidden") {
        progressHandlersRef.current.flushHidden();
      } else if (document.visibilityState === "visible") {
        progressHandlersRef.current.syncVisible();
      }
    };
    const onPageHide = () => {
      progressHandlersRef.current.flushHidden();
    };
    document.addEventListener("visibilitychange", onVisibilityChange);
    window.addEventListener("pagehide", onPageHide);
    window.addEventListener("beforeunload", onPageHide);
    return () => {
      document.removeEventListener("visibilitychange", onVisibilityChange);
      window.removeEventListener("pagehide", onPageHide);
      window.removeEventListener("beforeunload", onPageHide);
      if (seekReportTimerRef.current !== null) {
        clearTimeout(seekReportTimerRef.current);
        seekReportTimerRef.current = null;
      }
    };
  }, []);
  async function play(
    track: Track,
    context: Track[] = [track],
    fromQueue = false,
    preserveShuffle = false,
    options?: {
      skipAutoResume?: boolean;
      autoAdvance?: boolean;
      resumeItem?: PlaybackProgressItem;
    },
  ) {
    handleOutgoingTrackBeforePlay({
      isAutoAdvance: Boolean(options?.autoAdvance),
      nextTrack: track,
      resumeItem: options?.resumeItem,
    });
    progressSyncRef.current.completedReported = true;
    audio.current?.pause();
    playbackPreloader.abortInFlight();
    activeAudioUrlRef.current = null;
    // load() can discard the queued pause event; keep failed preparation in sync.
    setPlaying(false);
    audio.current?.removeAttribute("src");
    audio.current?.load();
    playbackPreloader.releaseActiveBlob();
    playbackBuffer.reset();

    const skipAutoResume =
      Boolean(options?.skipAutoResume) ||
      (autoAdvanceEndedTrackIdRef.current !== null &&
        autoAdvanceEndedTrackIdRef.current === track.id);
    autoAdvanceEndedTrackIdRef.current = null;
    playbackQueue.current = context;
    playingFromQueue.current = fromQueue;
    if (shuffle && !preserveShuffle) {
      const tracks = buildShuffledTracks(context, track.id);
      shuffleOrderRef.current = {
        signature: playbackSignature(context, fromQueue),
        tracks,
        cursor: 0,
      };
    } else if (!shuffle) {
      shuffleOrderRef.current = { signature: "", tracks: [], cursor: -1 };
    }
    const generation = ++playGeneration.current;
    historyReportedRef.current = null;
    const clPrefs = getContinueListeningPrefs();
    const featureEnabled = isContinueListeningFeatureEnabled(clPrefs);
    const explicitResumeItem = options?.resumeItem ?? null;
    const isExplicitResume = Boolean(
      explicitResumeItem &&
      !explicitResumeItem.completed &&
      explicitResumeItem.position_ms > 0,
    );
    const syncable = !loginRequiredRef.current && isSyncableWebTrack(track);
    const shouldLookup =
      syncable && !skipAutoResume && (featureEnabled || isExplicitResume);
    progressSyncRef.current = {
      generation,
      track,
      trackKey: explicitResumeItem?.track_key || "",
      lastReportedMs: 0,
      lastSyncedUpdatedAt: explicitResumeItem?.updated_at || 0,
      manualSeek: false,
      pendingManualSeekFlush: false,
      pendingResumeItem: isExplicitResume ? explicitResumeItem : null,
      explicitResume: isExplicitResume,
      hadPriorUnfinishedRemote: isExplicitResume,
      reportedUnfinishedThisSession: false,
      inFlightSavePromise: null,
      lookupSettled: !shouldLookup,
      metadataReady: false,
      autoResumeApplied: false,
      skipAutoResume,
      completedReported: false,
    };
    currentRef.current = track;
    bufferingRef.current = false;
    setCurrent(track);
    setLoadingPlay(true);
    setLyricText("正在获取歌词…");
    setLines([]);
    playbackClock.set(0);
    setDuration(track.duration);
    if (shouldLookup) {
      void lookupPlaybackProgress({
        track_id: track.id,
        source: track.source || undefined,
        source_id: track.source_id || undefined,
      })
        .then((resp) => {
          const sync = progressSyncRef.current;
          if (
            sync.generation !== generation ||
            playGeneration.current !== generation
          ) {
            return;
          }
          sync.lookupSettled = true;
          sync.trackKey =
            resp.track_key || resp.item?.track_key || sync.trackKey;
          if (resp.found && resp.item) {
            if (!resp.item.completed && resp.item.position_ms > 0) {
              sync.hadPriorUnfinishedRemote = true;
            }
            sync.lastSyncedUpdatedAt = Math.max(
              sync.lastSyncedUpdatedAt,
              resp.item.updated_at || 0,
            );
            if (
              !sync.pendingResumeItem ||
              (resp.item.updated_at || 0) >=
                (sync.pendingResumeItem.updated_at || 0)
            ) {
              if (
                !sync.explicitResume ||
                (!resp.item.completed && resp.item.position_ms > 0)
              ) {
                sync.pendingResumeItem = resp.item;
              }
            }
            maybeApplyAutoResume(generation);
          }
        })
        .catch(() => {
          if (progressSyncRef.current.generation === generation) {
            progressSyncRef.current.lookupSettled = true;
          }
        });
    }
    void api<{ text: string }>(`/tracks/${track.id}/lyrics`)
      .then(({ text }) => {
        if (generation !== playGeneration.current) return;
        const parsed = parseLrc(text);
        setLines(parsed);
        setLyricText(parsed.length ? "" : text || "此音源暂无歌词");
      })
      .catch((error) => {
        if (generation === playGeneration.current)
          setLyricText(error instanceof Error ? error.message : "歌词加载失败");
      });
    let stage: "prepare" | "format" | "play" = "prepare";
    try {
      const prepared =
        track.source === "navidrome" &&
        track.playback?.state === "ready" &&
        !!track.playback?.url
          ? track
          : await api<Track>(`/tracks/${track.id}/playback`, "POST");
      if (generation !== playGeneration.current) return false;
      if (progressSyncRef.current.generation === generation) {
        progressSyncRef.current.track = prepared;
      }
      setCurrent(prepared);
      setTracks((previous) =>
        previous.map((item) => (item.id === prepared.id ? prepared : item)),
      );
      if (prepared.playback.state !== "ready" || !prepared.playback.url)
        throw new Error(
          prepared.playback.detail || "曲目暂不可试听，请更换音源",
        );
      if (
        prepared.source !== track.source &&
        prepared.playback?.detail?.trim()
      ) {
        setNotice(prepared.playback.detail.trim());
      }
      const element = audio.current!;
      stage = "format";
      if (!canPlayAudioCodec(element, prepared.playback.codec))
        throw new Error(
          prepared.source === "local"
            ? "浏览器不支持该音频格式，可以下载到本机后播放"
            : "浏览器不支持该试听格式，请选择其他音源",
        );
      const cached = playbackPreloader.claimCachedBlob(
        prepared.id,
        prepared.playback.url,
      );
      activeAudioUrlRef.current = prepared.playback.url;
      playbackBuffer.setActiveAudio({
        url: prepared.playback.url,
        isLocalCached: Boolean(cached),
        bitrateKbps: prepared.playback.bitrate,
        totalSizeBytes: trackSize(prepared),
        durationSec: prepared.duration,
      });
      element.src = cached ? cached.blobUrl : prepared.playback.url;
      element.load();
      applyAudioPlaybackRate(element, playerPrefsRef.current.playbackRate);
      stage = "play";
      await element.play();
      return true;
    } catch (error) {
      if (generation === playGeneration.current) {
        if (
          stage === "prepare" &&
          error instanceof ApiError &&
          error.status === 404 &&
          track.source !== "navidrome" &&
          track.source !== "local"
        ) {
          reportPlayback(
            track,
            "failed",
            stage,
            `${error.name}: ${error.message}`,
          );
          setNotice(
            track.title
              ? `「${track.title}」的在线试听链接已失效，请重新搜索该曲目后播放`
              : "该在线曲目的试听链接已失效，请重新搜索后播放",
          );
          return false;
        }
        const message = playbackErrorMessage(error);
        if (!message) return false;
        reportPlayback(
          track,
          "failed",
          stage,
          error instanceof Error
            ? `${error.name}: ${error.message}`
            : String(error),
        );
        setNotice(message);
      }
      return false;
    } finally {
      if (generation === playGeneration.current) setLoadingPlay(false);
    }
  }
  async function playSequence(
    index: number,
    list: Track[],
    fromQueue: boolean,
    direction = 1,
    canonicalList?: Track[],
    options?: { autoAdvance?: boolean },
  ) {
    // Try each entry at most once; an unavailable song must not block the queue.
    for (let attempted = 0; attempted < list.length; attempted++) {
      if (canonicalList) {
        shuffleOrderRef.current.cursor = index;
      }
      const generation = playGeneration.current + 1;
      if (
        await play(
          list[index],
          canonicalList ?? list,
          fromQueue,
          Boolean(canonicalList),
          { autoAdvance: Boolean(options?.autoAdvance) || attempted > 0 },
        )
      )
        return;
      if (generation !== playGeneration.current) return;
      index += direction;
      if (index < 0 || index >= list.length) {
        if (!repeat) return;
        index = (index + list.length) % list.length;
      }
    }
  }
  function seek(seconds: number) {
    if (audio.current?.src && audio.current.readyState > 0) {
      const dur =
        Number.isFinite(audio.current.duration) && audio.current.duration > 0
          ? audio.current.duration
          : duration;
      const clamped = Math.max(0, dur > 0 ? Math.min(seconds, dur) : seconds);
      audio.current.currentTime = clamped;
      playbackClock.set(clamped);
      manualSeekSeqRef.current += 1;
      const sync = progressSyncRef.current;
      if (sync.generation === playGeneration.current && sync.track) {
        sync.manualSeek = true;
        sync.pendingManualSeekFlush = true;
        sync.pendingResumeItem = null;
        sync.completedReported = false;
        if (seekReportTimerRef.current !== null) {
          clearTimeout(seekReportTimerRef.current);
          seekReportTimerRef.current = null;
        }
        if (
          isSyncableWebTrack(sync.track) &&
          !loginRequiredRef.current &&
          isContinueListeningFeatureEnabled(getContinueListeningPrefs())
        ) {
          const targetGeneration = sync.generation;
          seekReportTimerRef.current = setTimeout(() => {
            seekReportTimerRef.current = null;
            if (progressSyncRef.current.generation !== targetGeneration) return;
            flushCurrentProgress(false, {
              refreshList: true,
              minDeltaMs: 0,
              explicitSeek: true,
            });
          }, 800);
        }
      }
    }
  }
  async function toggle() {
    if (!current) return;
    if (audio.current?.paused) {
      if (!audio.current.src) {
        await play(current, playbackQueue.current, playingFromQueue.current);
        return;
      }
      const element = audio.current;
      void syncCurrentTrackRemoteProgress(
        current,
        playGeneration.current,
        element,
      );
      await element.play().catch((error) => {
        const message = playbackErrorMessage(error);
        if (!message) return;
        reportPlayback(
          current,
          "failed",
          "play",
          `${error.name}: ${error.message}`,
        );
        setNotice(message);
      });
    } else audio.current?.pause();
  }
  function step(direction: number, options?: { auto?: boolean }) {
    const resolution = resolvePlaybackStep({
      direction,
      autoAdvance: options?.auto,
      current,
      fromQueue: playingFromQueue.current,
      contextTracks: playbackQueue.current,
      playlistTracks: playlist,
      repeat,
      shuffle,
      shuffleState: shuffleOrderRef.current,
    });
    if (!resolution) return;
    if (resolution.nextShuffleState) {
      shuffleOrderRef.current = resolution.nextShuffleState;
    }
    void playSequence(
      resolution.index,
      resolution.list,
      resolution.fromQueue,
      direction >= 0 ? 1 : -1,
      resolution.canonicalList,
      { autoAdvance: Boolean(options?.auto) },
    );
  }
  nextRef.current = () => step(1, { auto: true });
  const preloadRuntimeRef = useRef({
    playlist,
    repeat,
    shuffle,
    preloadMode,
    preloadSizeMb,
    preloadPercent,
    duration,
  });
  preloadRuntimeRef.current = {
    playlist,
    repeat,
    shuffle,
    preloadMode,
    preloadSizeMb,
    preloadPercent,
    duration,
  };
  const evaluateNextTrackPreload = useCallback(() => {
    const rt = preloadRuntimeRef.current;
    const activeTrack = currentRef.current;
    if (!activeTrack || rt.preloadMode === "metadata") {
      playbackPreloader.abortInFlight();
      return;
    }
    const resolution = resolvePlaybackStep({
      direction: 1,
      autoAdvance: true,
      current: activeTrack,
      fromQueue: playingFromQueue.current,
      contextTracks: playbackQueue.current,
      playlistTracks: rt.playlist,
      repeat: rt.repeat,
      shuffle: rt.shuffle,
      shuffleState: shuffleOrderRef.current,
    });
    const isReshuffleWrap = Boolean(
      rt.shuffle &&
      resolution?.nextShuffleState?.cursor === 0 &&
      shuffleOrderRef.current.signature ===
        playbackSignature(
          resolution.canonicalList ?? resolution.list,
          resolution.fromQueue,
        ) &&
      shuffleOrderRef.current.cursor >= 0,
    );
    const nextTrack =
      !resolution || isReshuffleWrap
        ? null
        : (resolution.list[resolution.index] ?? null);
    const element = audio.current;
    const dur =
      Number.isFinite(element?.duration) && (element?.duration ?? 0) > 0
        ? element!.duration
        : activeTrack.duration || rt.duration || 0;
    playbackPreloader.schedule({
      preloadMode: rt.preloadMode,
      preloadSizeMb: rt.preloadSizeMb,
      preloadPercent: rt.preloadPercent,
      currentTrack: activeTrack,
      activeAudioUrl: activeAudioUrlRef.current,
      nextTrack,
      bufferState: playbackBuffer.get(),
      currentTimeSec: element?.currentTime || 0,
      durationSec: dur,
      canPlayCodec: (codec) => canPlayAudioCodec(audio.current, codec),
    });
  }, []);
  useEffect(() => {
    if (preloadMode === "metadata") {
      playbackPreloader.abortInFlight();
    } else {
      evaluateNextTrackPreload();
    }
  }, [
    preloadMode,
    preloadSizeMb,
    preloadPercent,
    current,
    playlist,
    shuffle,
    repeat,
    evaluateNextTrackPreload,
  ]);
  async function favorite(track: Track) {
    try {
      const exists = favIds.has(track.id);
      await api(`/favorites/${track.id}`, exists ? "DELETE" : "PUT");
      setFavorites((previous) =>
        exists
          ? previous.filter((t) => t.id !== track.id)
          : [track, ...previous],
      );
    } catch (error) {
      fail(error);
    }
  }
  async function savePlaybackQueue(
    next: Track[],
    options: { silent?: boolean } = {},
  ) {
    const { silent = false } = options;
    if (queueWritePending.current) {
      if (!silent) setNotice("播放列表正在保存，请稍后再试");
      return false;
    }
    queueWritePending.current = true;
    if (!silent) setQueueSaving(true);
    try {
      await api(
        "/playlist",
        "PUT",
        next.map((t) => t.id),
      );
      setPlaylist(next);
      return true;
    } finally {
      queueWritePending.current = false;
      if (!silent) setQueueSaving(false);
    }
  }
  async function addToPlaylist(items: Track[]) {
    try {
      const next = [
        ...playlist,
        ...items.filter((t) => !playlist.some((p) => p.id === t.id)),
      ].slice(0, 1000);
      if (!(await savePlaybackQueue(next))) return;
      setNotice(`已加入播放列表，共 ${next.length} 首`);
    } catch (error) {
      fail(error);
    }
  }
  async function playNextInQueue(track: Track) {
    try {
      const withoutTarget = playlist.filter((t) => t.id !== track.id);
      const curIdx = current
        ? withoutTarget.findIndex((t) => t.id === current.id)
        : -1;
      const insertAt = curIdx >= 0 ? curIdx + 1 : 0;
      const next = [
        ...withoutTarget.slice(0, insertAt),
        track,
        ...withoutTarget.slice(insertAt),
      ].slice(0, 1000);
      if (shuffle && shuffleOrderRef.current.tracks.length) {
        const state = shuffleOrderRef.current;
        const filteredShuffle = state.tracks.filter((t) => t.id !== track.id);
        const activeIdx = current
          ? filteredShuffle.findIndex((t) => t.id === current.id)
          : -1;
        const sIdx =
          activeIdx >= 0
            ? activeIdx + 1
            : Math.max(0, Math.min(state.cursor + 1, filteredShuffle.length));
        shuffleOrderRef.current = {
          ...state,
          signature: playbackSignature(next, playingFromQueue.current),
          tracks: [
            ...filteredShuffle.slice(0, sIdx),
            track,
            ...filteredShuffle.slice(sIdx),
          ],
          cursor: activeIdx >= 0 ? activeIdx : state.cursor,
        };
      }
      if (!(await savePlaybackQueue(next, { silent: true }))) return;
      setNotice(`已安排下一首播放：${track.title}`);
    } catch (error) {
      fail(error);
    }
  }
  async function removeFromPlaylist(ids: string[]) {
    const removed = new Set(ids);
    const next = playlist.filter((t) => !removed.has(t.id));
    try {
      if (!(await savePlaybackQueue(next))) return;
      setQueueSelected(new Set());
      if (!next.length) setQueueManaging(false);
      setNotice(
        `已从播放列表移除 ${playlist.length - next.length} 首，音乐文件保留`,
      );
    } catch (error) {
      fail(error);
    }
  }
  function normalizeEpisodePage(
    raw: EpisodePage | Track[],
    fallbackPage: number,
    fallbackPageSize: number,
  ): EpisodePage {
    if (Array.isArray(raw)) {
      return {
        items: raw,
        page: fallbackPage,
        page_size: raw.length || fallbackPageSize,
        total: raw.length,
        has_more: false,
      };
    }
    return {
      items: Array.isArray(raw.items) ? raw.items : [],
      page: raw.page || fallbackPage,
      page_size: raw.page_size || fallbackPageSize,
      total: typeof raw.total === "number" ? raw.total : 0,
      has_more: Boolean(raw.has_more),
    };
  }
  async function openEpisodes(parent: Track) {
    const seq = ++episodeLoadSeq.current;
    searchGeneration.current++;
    eventSource.current?.close();
    eventSource.current = null;
    if (searchJob.current) {
      void api(`/search/jobs/${searchJob.current}`, "DELETE").catch(() => {});
      searchJob.current = null;
    }
    setSearching(false);
    const savedTracks = episodeContext ? episodeContext.savedTracks : tracks;
    const savedSourceFilter = episodeContext
      ? episodeContext.savedSourceFilter
      : sourceFilter;
    const initialTotal =
      parent.episodes && parent.episodes > 0 ? parent.episodes : 0;
    setEpisodeContext({
      parent,
      page: 1,
      pageSize: 100,
      total: initialTotal,
      hasMore: false,
      loading: true,
      loadingAll: false,
      savedTracks,
      savedSourceFilter,
    });
    setView("search");
    setSearchCategoryFilter(SOURCE_FILTER_ALL);
    setSourceFilter("all");
    setFilter("all");
    setSort("relevance");
    setSelected(new Set());
    try {
      const raw = await api<EpisodePage | Track[]>(
        `/tracks/${parent.id}/episodes?page=1&page_size=100`,
      );
      if (seq !== episodeLoadSeq.current) return;
      const pageData = normalizeEpisodePage(raw, 1, 100);
      setTracks(pageData.items);
      const freeBounds = getFreeEpisodeBounds(pageData.items);
      const lastEp = pageData.items.length
        ? getEpisodeNumber(
            pageData.items[pageData.items.length - 1],
            pageData.items.length - 1,
          )
        : 100;
      setEpRangeStart(
        freeBounds.freeCount > 0 ? String(freeBounds.start) : "1",
      );
      setEpRangeEnd(
        freeBounds.freeCount > 0 ? String(freeBounds.end) : String(lastEp),
      );
      setEpisodeContext((prev) =>
        prev
          ? {
              ...prev,
              page: pageData.page || 1,
              pageSize: pageData.page_size || 100,
              total: pageData.total > 0 ? pageData.total : initialTotal,
              hasMore: Boolean(pageData.has_more) && pageData.items.length > 0,
              loading: false,
            }
          : null,
      );
    } catch (error) {
      if (seq !== episodeLoadSeq.current) return;
      setEpisodeContext(null);
      setSourceFilter(savedSourceFilter);
      fail(error);
    }
  }
  function returnFromEpisodes() {
    if (!episodeContext) return;
    episodeLoadSeq.current++;
    setTracks(episodeContext.savedTracks);
    setSourceFilter(episodeContext.savedSourceFilter);
    setFilter("all");
    setSort("relevance");
    setSelected(new Set());
    setEpisodeContext(null);
  }
  async function loadNextEpisodesPage() {
    if (
      !episodeContext ||
      episodeContext.loading ||
      episodeContext.loadingAll ||
      !episodeContext.hasMore
    ) {
      return;
    }
    const seq = episodeLoadSeq.current;
    const { parent, page, pageSize } = episodeContext;
    const nextPage = page + 1;
    setEpisodeContext((prev) => (prev ? { ...prev, loading: true } : null));
    try {
      const raw = await api<EpisodePage | Track[]>(
        `/tracks/${parent.id}/episodes?page=${nextPage}&page_size=${pageSize}`,
      );
      if (seq !== episodeLoadSeq.current) return;
      const pageData = normalizeEpisodePage(raw, nextPage, pageSize);
      setTracks((prev) => {
        const seen = new Set(prev.map((item) => item.id));
        const additions = pageData.items.filter((item) => !seen.has(item.id));
        return additions.length ? [...prev, ...additions] : prev;
      });
      setEpisodeContext((prev) =>
        prev
          ? {
              ...prev,
              page: pageData.page || nextPage,
              total: pageData.total > 0 ? pageData.total : prev.total,
              hasMore: Boolean(pageData.has_more) && pageData.items.length > 0,
              loading: false,
            }
          : null,
      );
    } catch (error) {
      if (seq !== episodeLoadSeq.current) return;
      setEpisodeContext((prev) => (prev ? { ...prev, loading: false } : null));
      fail(error);
    }
  }
  async function loadAllEpisodes() {
    if (
      !episodeContext ||
      episodeContext.loading ||
      episodeContext.loadingAll ||
      !episodeContext.hasMore
    ) {
      return;
    }
    const seq = episodeLoadSeq.current;
    const { parent, pageSize } = episodeContext;
    const seenIds = new Set(tracks.map((item) => item.id));
    let nextPage = episodeContext.page + 1;
    let hasMore: boolean = episodeContext.hasMore;
    setEpisodeContext((prev) => (prev ? { ...prev, loadingAll: true } : null));
    try {
      while (hasMore && nextPage <= 30) {
        if (seq !== episodeLoadSeq.current) return;
        const raw = await api<EpisodePage | Track[]>(
          `/tracks/${parent.id}/episodes?page=${nextPage}&page_size=${pageSize}`,
        );
        if (seq !== episodeLoadSeq.current) return;
        const pageData = normalizeEpisodePage(raw, nextPage, pageSize);
        const uniqueNew = pageData.items.filter(
          (item) => !seenIds.has(item.id),
        );
        for (const item of uniqueNew) seenIds.add(item.id);
        if (uniqueNew.length) {
          setTracks((prev) => {
            const existing = new Set(prev.map((t) => t.id));
            const additions = uniqueNew.filter(
              (item) => !existing.has(item.id),
            );
            return additions.length ? [...prev, ...additions] : prev;
          });
        }
        hasMore =
          Boolean(pageData.has_more) &&
          pageData.items.length > 0 &&
          uniqueNew.length > 0;
        const resolvedPage = pageData.page || nextPage;
        setEpisodeContext((prev) =>
          prev
            ? {
                ...prev,
                page: resolvedPage,
                total: pageData.total > 0 ? pageData.total : prev.total,
                hasMore,
              }
            : null,
        );
        if (!hasMore) break;
        nextPage++;
      }
      if (hasMore && seq === episodeLoadSeq.current) {
        setNotice("已加载前 30 页分集，可继续点击「加载下一页」");
      }
    } catch (error) {
      if (seq === episodeLoadSeq.current) fail(error);
    } finally {
      if (seq === episodeLoadSeq.current) {
        setEpisodeContext((prev) =>
          prev ? { ...prev, loadingAll: false } : null,
        );
      }
    }
  }
  function applyEpisodeRangeSelection() {
    if (!tracks.length) return;
    const rawStart = Number.parseInt(epRangeStart, 10);
    const rawEnd = Number.parseInt(epRangeEnd, 10);
    const start = Number.isFinite(rawStart) && rawStart > 0 ? rawStart : 1;
    const end =
      Number.isFinite(rawEnd) && rawEnd > 0
        ? rawEnd
        : getEpisodeNumber(tracks[tracks.length - 1], tracks.length - 1);
    const matched = selectEpisodeRange(tracks, start, end);
    if (!matched.length) {
      setSelected(new Set());
      setNotice(
        `当前已加载分集中没有第 ${Math.min(start, end)}–${Math.max(start, end)} 集`,
      );
      return;
    }
    const { downloadable, payBlocked } = splitDownloadableTracks(matched);
    setSelected(new Set(downloadable.map((item) => item.id)));
    if (!downloadable.length && payBlocked.length) {
      setNotice(
        `第 ${Math.min(start, end)}–${Math.max(start, end)} 集共 ${payBlocked.length} 集均需付费或登录权限，未勾选下载（可在线试听）`,
      );
    } else if (payBlocked.length) {
      setNotice(
        `已勾选区间内 ${downloadable.length} 集免费章节（已跳过 ${payBlocked.length} 集付费/需登录章节）`,
      );
    }
  }
  function closeBatchDownload() {
    if (batchDownload?.submitting) return;
    batchDownloadSeqRef.current++;
    batchDownloadAbortRef.current?.abort();
    batchDownloadAbortRef.current = null;
    setBatchDownload(null);
  }
  const episodeFreeStats = useMemo(
    () => (episodeContext ? getFreeEpisodeBounds(tracks) : null),
    [episodeContext, tracks],
  );
  const batchFreeStats = useMemo(
    () => (batchDownload ? getFreeEpisodeBounds(batchDownload.items) : null),
    [batchDownload],
  );
  const batchMatchedItems = useMemo(() => {
    if (!batchDownload) return [];
    if (!batchDownload.isAudiobook) return batchDownload.items;
    const rawStart = Number.parseInt(batchDownload.rangeStart, 10);
    const rawEnd = Number.parseInt(batchDownload.rangeEnd, 10);
    if (!Number.isFinite(rawStart) || !Number.isFinite(rawEnd)) return [];
    if (rawStart <= 0 && rawEnd <= 0) return [];
    return selectEpisodeRange(batchDownload.items, rawStart, rawEnd);
  }, [batchDownload]);
  const { downloadable: freeMatchedItems, payBlocked: paidSkippedInRange } =
    useMemo(
      () => splitDownloadableTracks(batchMatchedItems),
      [batchMatchedItems],
    );
  const { downloadable: freeBatchItems } = useMemo(
    () => splitDownloadableTracks(batchDownload?.items ?? []),
    [batchDownload],
  );
  async function startWholeBookDownload(parent: Track) {
    const seq = ++batchDownloadSeqRef.current;
    batchDownloadAbortRef.current?.abort();
    batchDownloadAbortRef.current = null;
    const bookTitle = parent.album || parent.title;
    const canReuseLoaded = Boolean(
      episodeContext &&
      episodeContext.parent.id === parent.id &&
      !episodeContext.hasMore &&
      !episodeContext.loading &&
      !episodeContext.loadingAll &&
      tracks.length > 0,
    );
    if (canReuseLoaded) {
      const totalEp =
        episodeContext!.total > 0 ? episodeContext!.total : tracks.length;
      const freeBounds = getFreeEpisodeBounds(tracks);
      setBatchDownload({
        title: `下载整部：${parent.title}`,
        isAudiobook: true,
        parentTrack: parent,
        items: tracks,
        totalEpisodes: totalEp,
        loading: false,
        loadedPages: episodeContext!.page,
        loadedCount: tracks.length,
        error: "",
        preferredQuality: "highest",
        audiobookLayout: true,
        skipAutoOrganize: true,
        bookTitle,
        rangeStart: String(freeBounds.start),
        rangeEnd: String(
          freeBounds.freeCount > 0 ? freeBounds.end : tracks.length,
        ),
        submitting: false,
        submitDone: 0,
        submitTotal: 0,
      });
      return;
    }
    const controller = new AbortController();
    batchDownloadAbortRef.current = controller;
    let knownTotal =
      parent.episodes && parent.episodes > 0 ? parent.episodes : 0;
    setBatchDownload({
      title: `下载整部：${parent.title}`,
      isAudiobook: true,
      parentTrack: parent,
      items: [],
      totalEpisodes: knownTotal,
      loading: true,
      loadedPages: 0,
      loadedCount: 0,
      error: "",
      preferredQuality: "highest",
      audiobookLayout: true,
      skipAutoOrganize: true,
      bookTitle,
      rangeStart: "1",
      rangeEnd: String(knownTotal > 0 ? knownTotal : 1),
      submitting: false,
      submitDone: 0,
      submitTotal: 0,
    });
    const allItems: Track[] = [];
    const seenIds = new Set<string>();
    let page = 1;
    let hasMore = true;
    try {
      while (hasMore && page <= 50) {
        if (seq !== batchDownloadSeqRef.current || controller.signal.aborted) {
          return;
        }
        const raw = await api<EpisodePage | Track[]>(
          `/tracks/${parent.id}/episodes?page=${page}&page_size=100`,
          "GET",
          undefined,
          controller.signal,
        );
        if (seq !== batchDownloadSeqRef.current || controller.signal.aborted) {
          return;
        }
        const pageData = normalizeEpisodePage(raw, page, 100);
        let added = 0;
        for (const item of pageData.items) {
          if (!seenIds.has(item.id)) {
            seenIds.add(item.id);
            allItems.push(item);
            added++;
          }
        }
        if (pageData.total > 0) knownTotal = pageData.total;
        hasMore =
          Boolean(pageData.has_more) && pageData.items.length > 0 && added > 0;
        setBatchDownload((prev) =>
          prev
            ? {
                ...prev,
                loadedPages: page,
                loadedCount: allItems.length,
                totalEpisodes: knownTotal > 0 ? knownTotal : prev.totalEpisodes,
              }
            : null,
        );
        if (!hasMore) break;
        page++;
      }
      if (seq !== batchDownloadSeqRef.current || controller.signal.aborted) {
        return;
      }
      batchDownloadAbortRef.current = null;
      if (!allItems.length) {
        setBatchDownload((prev) =>
          prev
            ? {
                ...prev,
                loading: false,
                error: "未获取到可下载的分集曲目，请稍后重试",
              }
            : null,
        );
        return;
      }
      const finalTotal = knownTotal > 0 ? knownTotal : allItems.length;
      const freeBounds = getFreeEpisodeBounds(allItems);
      setBatchDownload((prev) =>
        prev
          ? {
              ...prev,
              items: allItems,
              totalEpisodes: finalTotal,
              loading: false,
              loadedCount: allItems.length,
              rangeStart: String(freeBounds.start),
              rangeEnd: String(
                freeBounds.freeCount > 0 ? freeBounds.end : allItems.length,
              ),
            }
          : null,
      );
    } catch (error) {
      if (seq !== batchDownloadSeqRef.current || controller.signal.aborted) {
        return;
      }
      batchDownloadAbortRef.current = null;
      setBatchDownload((prev) =>
        prev
          ? {
              ...prev,
              loading: false,
              error: error instanceof Error ? error.message : String(error),
            }
          : null,
      );
    }
  }
  async function submitBatchDownload() {
    if (!batchDownload || batchDownload.submitting || batchDownload.loading) {
      return;
    }
    const targets = batchDownload.isAudiobook
      ? freeMatchedItems
      : freeBatchItems;
    if (!targets.length) return;
    const payloads = buildBatchDownloadPayloads(targets, {
      preferredQuality: batchDownload.preferredQuality,
      audiobookLayout: batchDownload.audiobookLayout,
      skipAutoOrganize: batchDownload.skipAutoOrganize,
      bookTitle: batchDownload.bookTitle.trim(),
      totalEpisodes:
        batchDownload.totalEpisodes > 0
          ? batchDownload.totalEpisodes
          : targets.length,
    });
    const chunks = chunkArray(payloads, 200);
    setBatchDownload((prev) =>
      prev
        ? {
            ...prev,
            submitting: true,
            submitDone: 0,
            submitTotal: payloads.length,
            error: "",
          }
        : null,
    );
    let queued = 0;
    try {
      for (const chunk of chunks) {
        await api<DownloadJob[]>("/downloads", "POST", chunk);
        queued += chunk.length;
        setBatchDownload((prev) =>
          prev ? { ...prev, submitDone: queued } : null,
        );
      }
      const refreshed = await api<DownloadJob[]>("/downloads?limit=500");
      setJobs(refreshed);
      const isBook = batchDownload.isAudiobook;
      setBatchDownload(null);
      setNotice(
        isBook ? `已加入 ${queued} 集下载任务` : `已加入 ${queued} 首下载任务`,
      );
    } catch (error) {
      if (queued > 0) {
        await api<DownloadJob[]>("/downloads?limit=500")
          .then(setJobs)
          .catch(() => {});
      }
      setBatchDownload((prev) =>
        prev
          ? {
              ...prev,
              submitting: false,
              error: error instanceof Error ? error.message : String(error),
            }
          : null,
      );
    }
  }
  async function chooseDownload(items: Track[]) {
    const skippedLibraryCount = items.filter(
      (track) => track.source === "navidrome" || track.source === "local",
    ).length;
    const remoteItems = items.filter(
      (track) => track.source !== "navidrome" && track.source !== "local",
    );
    if (!remoteItems.length) {
      if (items.some((track) => track.source === "navidrome")) {
        setNotice("Navidrome 已提供原文件，可通过曲目旁的下载按钮保存到本机。");
      } else if (items.some((track) => track.source === "local")) {
        setNotice("歌曲已在音乐库中，可在音乐文件页下载到本机");
      } else {
        setNotice("请先选择曲目");
      }
      return;
    }
    const { downloadable, payBlocked } = splitDownloadableTracks(remoteItems);
    if (!downloadable.length) {
      setNotice(
        "该内容需要对应音源的付费或登录权限，请先在插件设置中配置有效凭证；免费章节可直接下载",
      );
      return;
    }
    if (skippedLibraryCount > 0 && payBlocked.length > 0) {
      setNotice(
        `已自动跳过 ${skippedLibraryCount} 首本地/Navidrome 曲目及 ${payBlocked.length} 首付费/需登录曲目`,
      );
    } else if (payBlocked.length > 0) {
      setNotice(`已自动跳过 ${payBlocked.length} 首付费/需登录曲目`);
    } else if (skippedLibraryCount > 0) {
      setNotice(
        `已自动跳过 ${skippedLibraryCount} 首已在本地/Navidrome 的曲目`,
      );
    }
    if (downloadable.length === 1 && isCollectionTrack(downloadable[0])) {
      await startWholeBookDownload(downloadable[0]);
      return;
    }
    const inEpisodeView = Boolean(view === "search" && episodeContext);
    if (shouldUseBatchDownloadModal(downloadable, inEpisodeView)) {
      const bookTitle = inEpisodeView
        ? episodeContext!.parent.album || episodeContext!.parent.title
        : downloadable[0]?.album || "";
      const totalEpisodes = inEpisodeView
        ? episodeContext!.total > 0
          ? episodeContext!.total
          : downloadable.length
        : downloadable.length;
      const epNumbers = downloadable.map((t, idx) => getEpisodeNumber(t, idx));
      const minEp = epNumbers.length ? Math.min(...epNumbers) : 1;
      const maxEp = epNumbers.length
        ? Math.max(...epNumbers)
        : downloadable.length;
      batchDownloadSeqRef.current++;
      batchDownloadAbortRef.current?.abort();
      batchDownloadAbortRef.current = null;
      setBatchDownload({
        title: inEpisodeView
          ? `下载分集：${episodeContext!.parent.title}`
          : `批量下载（${downloadable.length} 首）`,
        isAudiobook: inEpisodeView,
        parentTrack: inEpisodeView ? episodeContext!.parent : null,
        items: downloadable,
        totalEpisodes,
        loading: false,
        loadedPages: 0,
        loadedCount: downloadable.length,
        error: "",
        preferredQuality: "highest",
        audiobookLayout: inEpisodeView,
        skipAutoOrganize: inEpisodeView,
        bookTitle,
        rangeStart: String(minEp),
        rangeEnd: String(maxEp),
        submitting: false,
        submitDone: 0,
        submitTotal: 0,
      });
      return;
    }
    items = downloadable;
    const canProbeSize = items.length <= 8;
    const needsVersionResolve = (t: Track) => !t.qualities.length;
    const needsSizeProbe = (t: Track) =>
      canProbeSize &&
      t.qualities.length > 0 &&
      t.qualities.every(
        (q) =>
          (typeof q.size_bytes !== "number" || q.size_bytes <= 0) &&
          !q.size_label?.trim(),
      ) &&
      !t.qualities.some((q) => q.evidence === "engine");
    try {
      if (skippedLibraryCount === 0 && payBlocked.length === 0) {
        if (items.some(needsVersionResolve)) {
          setNotice("正在确认可下载音质…");
        } else if (items.some(needsSizeProbe)) {
          setNotice("正在获取音质文件大小…");
        }
      }
      const prepared: Track[] = [];
      for (let offset = 0; offset < items.length; offset += 4) {
        prepared.push(
          ...(await Promise.all(
            items.slice(offset, offset + 4).map((t) => {
              if (needsVersionResolve(t)) {
                return api<Track>(`/tracks/${t.id}/versions`, "POST");
              }
              if (needsSizeProbe(t)) {
                return api<Track>(`/tracks/${t.id}/versions`, "POST")
                  .then((next) => (next.qualities.length ? next : t))
                  .catch(() => t);
              }
              return t;
            }),
          )),
        );
      }
      items = prepared;
      const resolved = new Map(items.map((t) => [t.id, t]));
      setTracks((previous) => previous.map((t) => resolved.get(t.id) || t));
      setFavorites((previous) => previous.map((t) => resolved.get(t.id) || t));
      setCurrent((previous) =>
        previous ? resolved.get(previous.id) || previous : null,
      );
    } catch (error) {
      fail(error);
      return;
    }
    setQualityTracks(items);
    setQualities(
      Object.fromEntries(
        items.map((t) => [
          t.id,
          t.qualities.find((q) => q.lossless)?.id || t.qualities[0]?.id || "",
        ]),
      ),
    );
  }
  async function download() {
    if (!qualityTracks) return;
    setBusy(true);
    let queued = 0;
    try {
      for (let offset = 0; offset < qualityTracks.length; offset += 200) {
        const created = await api<DownloadJob[]>(
          "/downloads",
          "POST",
          qualityTracks.slice(offset, offset + 200).map((track) => ({
            track_id: track.id,
            quality_id: qualities[track.id],
          })),
        );
        queued += created.length;
        setJobs((previous) => [...created, ...previous]);
      }
      setQualityTracks(null);
      setNotice(`已加入 ${queued} 首下载任务`);
    } catch (error) {
      if (queued) setQualityTracks(qualityTracks.slice(queued));
      fail(error);
    } finally {
      setBusy(false);
    }
  }
  async function importList() {
    setBusy(true);
    try {
      const id = importId.trim();
      const result = await api<{ playlist: SavedPlaylist; detail: string }>(
        "/playlist/import",
        "POST",
        { source: importSource, id, name: importName.trim() },
      );
      setActivePlaylist(result.playlist);
      resetCollectionFilters();
      setView("playlists");
      setNotice(result.detail);
      setImportId("");
      setImportName("");
      await refreshPlaylists();
    } catch (error) {
      fail(error);
    } finally {
      setBusy(false);
    }
  }
  function resetCollectionFilters() {
    setSearchCategoryFilter(SOURCE_FILTER_ALL);
    setSourceFilter("all");
    setFilter("all");
    setSort("relevance");
    setSelected(new Set());
  }
  async function refreshPlaylists() {
    setSavedPlaylists(await api<PlaylistSummary[]>("/playlists"));
  }
  const remotePlaylistId =
    activePlaylist?.source === "navidrome" ? activePlaylist.id : null;
  useEffect(() => {
    if (view !== "playlists" || loginRequired || !config) return;
    const abort = new AbortController();
    let timer: ReturnType<typeof setTimeout>;
    async function sync() {
      try {
        const lists = await api<PlaylistSummary[]>(
          "/navidrome/playlists",
          "GET",
          undefined,
          abort.signal,
        );
        if (!abort.signal.aborted) {
          setRemotePlaylists(lists);
          setRemotePlaylistError("");
          if (remotePlaylistId) {
            if (lists.some((list) => list.id === remotePlaylistId)) {
              const updated = await api<SavedPlaylist>(
                `/navidrome/playlists/${encodeURIComponent(remotePlaylistId.slice(10))}`,
                "GET",
                undefined,
                abort.signal,
              );
              if (!abort.signal.aborted)
                setActivePlaylist((current) =>
                  current?.id === remotePlaylistId ? updated : current,
                );
            } else {
              setActivePlaylist((current) =>
                current?.id === remotePlaylistId ? null : current,
              );
            }
          }
        }
      } catch (error) {
        if (!abort.signal.aborted)
          setRemotePlaylistError((error as Error).message);
      } finally {
        if (!abort.signal.aborted) timer = setTimeout(() => void sync(), 60000);
      }
    }
    void sync();
    return () => {
      abort.abort();
      clearTimeout(timer);
    };
  }, [view, loginRequired, !!config, playlistRefresh, remotePlaylistId]);
  function openAddToPlaylistModal(items: Track[]) {
    setPlaylistModalTracks(items);
    setTargetPlaylistId(items.length ? savedPlaylists[0]?.id || "new" : "new");
    setNewPlaylistName("");
    if (items.every((track) => track.source === "navidrome"))
      void api<PlaylistSummary[]>("/navidrome/playlists")
        .then(setRemotePlaylists)
        .catch(fail);
  }
  async function submitAddToSavedPlaylist() {
    if (!playlistModalTracks) return;
    setBusy(true);
    try {
      const track_ids = playlistModalTracks.map((t) => t.id);
      let updated: SavedPlaylist;
      if (
        targetPlaylistId === "new-navidrome" ||
        targetPlaylistId.startsWith("navidrome:")
      ) {
        if (playlistModalTracks.some((track) => track.source !== "navidrome"))
          throw new Error(
            "Navidrome 歌单只能加入已经在 Navidrome 曲库中的歌曲",
          );
        const creating = targetPlaylistId === "new-navidrome";
        updated = await api<SavedPlaylist>(
          creating
            ? "/navidrome/playlists"
            : `/navidrome/playlists/${encodeURIComponent(targetPlaylistId.slice(10))}/tracks`,
          "POST",
          {
            ...(creating ? { name: newPlaylistName.trim() } : {}),
            song_ids: playlistModalTracks.map((track) => track.source_id),
          },
        );
        setRemotePlaylists(
          await api<PlaylistSummary[]>("/navidrome/playlists"),
        );
        setPlaylistRefresh((value) => value + 1);
      } else if (targetPlaylistId === "new") {
        const name = newPlaylistName.trim();
        if (!name) {
          setNotice("请输入新歌单名称");
          return;
        }
        updated = await api<SavedPlaylist>("/playlists", "POST", {
          name,
          track_ids,
        });
      } else {
        updated = await api<SavedPlaylist>(
          `/playlists/${targetPlaylistId}/tracks`,
          "POST",
          { track_ids },
        );
      }
      await refreshPlaylists();
      if (activePlaylist?.id === updated.id || !playlistModalTracks.length) {
        setActivePlaylist(updated);
        resetCollectionFilters();
        setView("playlists");
      }
      setPlaylistModalTracks(null);
      setNewPlaylistName("");
      setNotice(updated.detail || `已加入歌单“${updated.name}”`);
    } catch (error) {
      fail(error);
    } finally {
      setBusy(false);
    }
  }
  async function openPlaylist(id: string) {
    try {
      setActivePlaylist(
        await api<SavedPlaylist>(
          id.startsWith("navidrome:")
            ? `/navidrome/playlists/${encodeURIComponent(id.slice(10))}`
            : `/playlists/${encodeURIComponent(id)}`,
        ),
      );
      resetCollectionFilters();
    } catch (error) {
      fail(error);
    }
  }
  async function playCollection(items: Track[]) {
    if (!items.length) {
      setNotice("此歌单暂无曲目");
      return;
    }
    const queued = items.slice(0, 1000);
    setPlaylist(queued);
    void savePlaybackQueue(queued, { silent: true }).catch((error) => {
      fail(error);
    });
    if (shuffle) {
      const tracks = buildShuffledTracks(queued);
      shuffleOrderRef.current = {
        signature: playbackSignature(queued, true),
        tracks,
        cursor: 0,
      };
      await playSequence(0, tracks, true, 1, queued);
      return;
    }
    await playSequence(0, queued, true);
  }
  async function removeCollectionTrack(track: Track) {
    if (!activePlaylist || activePlaylist.read_only) return;
    const currentList = activePlaylist;
    if (currentList.source === "navidrome") {
      if (track.playlist_index === undefined || !currentList.revision) {
        setNotice("请先同步歌单，再移除歌曲");
        return;
      }
      setManagementError("");
      setConfirmation({
        title: "从 Navidrome 歌单移除歌曲",
        description: `从“${currentList.name}”移除“${track.title}”？此操作同步到 Navidrome，音乐文件会保留。`,
        run: async () => {
          setManaging(true);
          try {
            const updated = await api<SavedPlaylist>(
              `/navidrome/playlists/${encodeURIComponent(currentList.id.slice(10))}/tracks/remove`,
              "POST",
              {
                indexes: [track.playlist_index],
                revision: currentList.revision,
              },
            );
            setActivePlaylist((current) =>
              current?.id === updated.id ? updated : current,
            );
            setSelected(
              (previous) =>
                new Set([...previous].filter((id) => id !== track.id)),
            );
            setRemotePlaylists(
              await api<PlaylistSummary[]>("/navidrome/playlists"),
            );
            setConfirmation(null);
            setNotice("已从 Navidrome 歌单移除，音乐文件保留");
          } catch (error) {
            setManagementError((error as Error).message);
          } finally {
            setManaging(false);
          }
        },
      });
      return;
    }
    try {
      setActivePlaylist(
        await api<SavedPlaylist>(
          `/playlists/${activePlaylist.id}/tracks/${track.id}`,
          "DELETE",
        ),
      );
      setSelected(
        (previous) => new Set([...previous].filter((s) => s !== track.id)),
      );
      await refreshPlaylists();
    } catch (error) {
      fail(error);
    }
  }
  const selection = tableTracks.filter((t) => selected.has(t.id));
  const selectedToggle = (id: string) =>
    setSelected((previous) => {
      const next = new Set(previous);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  const statusLabels: Record<string, string> = {
    queued: "排队中",
    resolving: "解析中",
    downloading: "下载中",
    enriching: "写入标签",
    complete: "已完成",
    failed: "失败",
    paused: "已暂停",
    cancelled: "已取消",
  };
  const visibleJobs = jobs.filter(
    (job) => queueStatus === "all" || job.status === queueStatus,
  );
  const chosenJobs = visibleJobs.filter((job) => selectedJobs.includes(job.id));
  const stopped = (job: DownloadJob) =>
    ["complete", "failed", "paused", "cancelled"].includes(job.status);
  function removeDeletedTracks(deletedTrackIds: Set<string>) {
    if (deletedTrackIds.size === 0) return;
    playbackQueue.current = playbackQueue.current.filter(
      (track) => !deletedTrackIds.has(track.id),
    );
    shuffleOrderRef.current = {
      ...shuffleOrderRef.current,
      tracks: shuffleOrderRef.current.tracks.filter(
        (track) => !deletedTrackIds.has(track.id),
      ),
    };
    setPlaylist((previous) =>
      previous.filter((track) => !deletedTrackIds.has(track.id)),
    );
    setFavorites((previous) =>
      previous.filter((track) => !deletedTrackIds.has(track.id)),
    );
    setActivePlaylist((previous) =>
      previous
        ? {
            ...previous,
            tracks: previous.tracks.filter(
              (track) => !deletedTrackIds.has(track.id),
            ),
          }
        : null,
    );
    if (currentRef.current && deletedTrackIds.has(currentRef.current.id)) {
      ++playGeneration.current;
      if (seekReportTimerRef.current !== null) {
        clearTimeout(seekReportTimerRef.current);
        seekReportTimerRef.current = null;
      }
      progressSyncRef.current.track = null;
      progressSyncRef.current.completedReported = true;
      audio.current?.pause();
      audio.current?.removeAttribute("src");
      audio.current?.load();
      setCurrent(null);
      setLoadingPlay(false);
    }
    setContinueListening((previous) =>
      previous.filter((item) => !deletedTrackIds.has(item.track_id)),
    );
  }
  async function manageJobs(
    action: string,
    targets: DownloadJob[],
    options?: { deleteFile?: boolean },
  ) {
    if (!targets.length) {
      setDeleteDownloadFilesSynced(false);
      setConfirmation(null);
      return;
    }
    setManaging(true);
    setManagementError("");
    if (action === "remove") {
      const deleteFile = options?.deleteFile === true;
      let shouldRefreshLibrary = false;
      try {
        const summary = await removeDownloadJobsBatch(
          targets,
          deleteFile,
          (job, shouldDeleteFile) =>
            deleteDownloadJob(job.id, {
              deleteFile: shouldDeleteFile,
              hasFile: hasDeletableDownloadFile(job),
            }),
          (removedId) =>
            setSelectedJobs((previous) =>
              previous.filter((id) => id !== removedId),
            ),
        );
        shouldRefreshLibrary =
          summary.deletedTrackIds.size > 0 || summary.deletedFileCount > 0;
        if (summary.deletedTrackIds.size > 0) {
          removeDeletedTracks(summary.deletedTrackIds);
          void refreshPlaylists().catch(() => {});
          setPlaylistRefresh((value) => value + 1);
        }
        if (
          summary.deletedFilePaths.size > 0 ||
          summary.deletedTrackIds.size > 0
        ) {
          const pathsToRemove = new Set(summary.deletedFilePaths);
          for (const file of files) {
            if (file.track && summary.deletedTrackIds.has(file.track.id)) {
              pathsToRemove.add(file.path);
            }
          }
          if (pathsToRemove.size > 0) {
            setSelectedFiles((previous) =>
              previous.filter((path) => !pathsToRemove.has(path)),
            );
          }
        }
        if (summary.removedCount > 0) {
          setNotice(
            formatDownloadRemovalNotice(
              summary.removedCount,
              deleteFile,
              summary.deletedFileCount,
            ),
          );
        }
        if (summary.errors.length > 0) {
          setManagementError(formatDownloadRemovalError(summary.errors));
        }
        setDeleteDownloadFilesSynced(false);
        setConfirmation(null);
      } catch (error) {
        setManagementError((error as Error).message);
        setDeleteDownloadFilesSynced(false);
        setConfirmation(null);
      } finally {
        await Promise.all([
          api<DownloadJob[]>("/downloads?limit=500").then(setJobs).catch(fail),
          shouldRefreshLibrary
            ? loadLibraryFiles({ cursor: null })
            : Promise.resolve(),
        ]);
        setManaging(false);
      }
      return;
    }
    try {
      for (const job of targets) {
        await api(
          `/downloads/${job.id}/${action === "resume" && job.status === "cancelled" ? "retry" : action}`,
          "POST",
        );
      }
      setNotice("下载任务已更新");
      setConfirmation(null);
    } catch (error) {
      setManagementError((error as Error).message);
      setConfirmation(null);
    } finally {
      await api<DownloadJob[]>("/downloads?limit=500")
        .then(setJobs)
        .catch(fail);
      setManaging(false);
    }
  }
  function confirmRemoval(targets: DownloadJob[]) {
    setManagementError("");
    const fileCount = countDeletableDownloadFiles(targets);
    setDeleteDownloadFilesSynced(false);
    setConfirmation({
      title: "移除下载记录",
      description: `移除 ${targets.length} 条记录及未完成的临时文件。已下载的音乐文件会保留。`,
      deleteFilesDescription:
        fileCount > 0
          ? `移除 ${targets.length} 条记录及未完成的临时文件，并从磁盘永久删除 ${fileCount} 个已下载的本地音频文件。`
          : undefined,
      downloadDeleteFileCount: fileCount,
      run: () =>
        manageJobs("remove", targets, {
          deleteFile: deleteDownloadFilesRef.current,
        }),
    });
  }
  function confirmFileDeletion(targets: LibraryFile[]) {
    setManagementError("");
    setConfirmation({
      title: "删除音乐文件",
      description: `将从音乐库所在磁盘永久删除 ${targets.length} 个文件，无法撤销。${targets
        .slice(0, 3)
        .map((file) => file.name)
        .join("、")}${targets.length > 3 ? "…" : ""}`,
      run: async () => {
        setManaging(true);
        try {
          const deletedTrackIds = new Set<string>();
          for (const file of targets) {
            if (file.track) deletedTrackIds.add(file.track.id);
          }
          if (targets.length === 1) {
            const res = await api<{ track_ids?: string[] }>(
              `/files?path=${encodeURIComponent(targets[0].path)}`,
              "DELETE",
            );
            for (const tid of res?.track_ids ?? []) deletedTrackIds.add(tid);
          } else {
            const res = await api<{
              track_ids?: string[];
              failed?: string[];
            }>("/files/batch-delete", "POST", {
              files: targets.map((file) => file.path),
            });
            for (const tid of res?.track_ids ?? []) deletedTrackIds.add(tid);
            if (res?.failed?.length) {
              setNotice(`部分文件删除失败：${res.failed.join("；")}`);
            }
          }
          removeDeletedTracks(deletedTrackIds);
          const removedPaths = new Set(targets.map((file) => file.path));
          setSelectedFiles((previous) =>
            previous.filter((path) => !removedPaths.has(path)),
          );
          setConfirmation(null);
          setNotice("音乐文件已删除");
        } catch (error) {
          setManagementError((error as Error).message);
          setConfirmation(null);
        } finally {
          await loadLibraryFiles({ cursor: null });
          await api<DownloadJob[]>("/downloads?limit=500")
            .then(setJobs)
            .catch(fail);
          setManaging(false);
        }
      },
    });
  }
  const playbackCodec = current?.playback.codec?.toLowerCase() ?? "";
  const isPlaybackLossless = [
    "flac",
    "alac",
    "ape",
    "wav",
    "aiff",
    "aif",
    "wv",
    "dsf",
    "dff",
  ].includes(playbackCodec);
  const playbackBitrateText =
    current?.playback.bitrate &&
    !(isPlaybackLossless && current.playback.bitrate === 999)
      ? ` ${current.playback.bitrate} kbps`
      : isPlaybackLossless
        ? " 无损"
        : "";
  const playbackLabel =
    current?.playback.state === "ready"
      ? `${current.playback.preview_only ? "片段试听 · " : ""}${current.playback.codec?.toUpperCase()}${playbackBitrateText}`
      : loadingPlay
        ? "正在准备试听"
        : current?.playback.detail || "尚未播放";
  const queueSelection = playlist.filter((track) =>
    queueSelected.has(track.id),
  );
  function toggleQueueSelection(id: string) {
    setQueueSelected((previous) => {
      const next = new Set(previous);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  }
  function toggleQueueManaging() {
    setQueueManaging((prev) => !prev);
    setQueueSelected(new Set());
  }
  function handleQueueDrop(targetId: string) {
    const sourceId = draggedQueueIdRef.current;
    draggedQueueIdRef.current = null;
    if (!sourceId || sourceId === targetId || queueManaging || queueSaving)
      return;
    const fromIdx = playlist.findIndex((t) => t.id === sourceId);
    const toIdx = playlist.findIndex((t) => t.id === targetId);
    if (fromIdx < 0 || toIdx < 0) return;
    const next = [...playlist];
    const [moved] = next.splice(fromIdx, 1);
    next.splice(toIdx, 0, moved);
    setPlaylist(next);
    void savePlaybackQueue(next, { silent: true }).catch(fail);
  }
  const renderQueueList = (withInlineToggle: boolean) => (
    <div className="playback-list" aria-busy={queueSaving}>
      {withInlineToggle && !!playlist.length && !queueManaging && (
        <div className="playback-list-toolbar queue-modal-top-bar">
          <button
            type="button"
            className="icon-button queue-manage-btn"
            disabled={queueSaving}
            aria-label="批量管理"
            aria-pressed={false}
            title="批量管理"
            onClick={toggleQueueManaging}
          >
            <ListChecks />
          </button>
        </div>
      )}
      {queueManaging && !!playlist.length && (
        <div className="playback-list-toolbar playback-list-actions">
          <label className="playback-list-select">
            <input
              type="checkbox"
              aria-label="全选播放列表"
              checked={queueSelection.length === playlist.length}
              ref={(input) => {
                if (input)
                  input.indeterminate =
                    queueSelection.length > 0 &&
                    queueSelection.length < playlist.length;
              }}
              disabled={queueSaving}
              onChange={(event) =>
                setQueueSelected(
                  new Set(
                    event.target.checked ? playlist.map((t) => t.id) : [],
                  ),
                )
              }
            />
            全选
          </label>
          <span className="playback-list-count" aria-live="polite">
            已选 {queueSelection.length} / {playlist.length} 首
          </span>
          <button
            type="button"
            className="playback-list-remove"
            disabled={queueSaving || !queueSelection.length}
            onClick={() =>
              void removeFromPlaylist(queueSelection.map((track) => track.id))
            }
          >
            <Trash2 aria-hidden="true" />
            {queueSaving ? "正在移除…" : `移除所选（${queueSelection.length}）`}
          </button>
          {withInlineToggle && (
            <button
              type="button"
              className="icon-button queue-manage-btn active"
              disabled={queueSaving}
              aria-label="完成"
              aria-pressed={true}
              title="完成"
              onClick={toggleQueueManaging}
            >
              <Check />
            </button>
          )}
        </div>
      )}
      <div className="playlist-items">
        {playlist.length ? (
          playlist.map((track) => (
            <div
              className={`playlist-item ${current?.id === track.id ? "active" : ""}`}
              key={track.id}
              draggable={!queueManaging && !queueSaving && playlist.length > 1}
              onDragStart={(e) => {
                if (queueManaging || queueSaving) return;
                draggedQueueIdRef.current = track.id;
                e.dataTransfer.effectAllowed = "move";
              }}
              onDragOver={(e) => {
                if (
                  !queueManaging &&
                  draggedQueueIdRef.current &&
                  draggedQueueIdRef.current !== track.id
                ) {
                  e.preventDefault();
                }
              }}
              onDrop={(e) => {
                e.preventDefault();
                handleQueueDrop(track.id);
              }}
              onDragEnd={() => {
                draggedQueueIdRef.current = null;
              }}
            >
              {!queueManaging && playlist.length > 1 && (
                <span
                  className="np-queue-drag-handle"
                  aria-hidden="true"
                  title="拖拽调整播放顺序"
                >
                  <GripVertical size={14} />
                </span>
              )}
              {queueManaging && (
                <label className="playback-list-select">
                  <input
                    type="checkbox"
                    aria-label={`选择待播曲目 ${track.title}`}
                    checked={queueSelected.has(track.id)}
                    disabled={queueSaving}
                    onChange={() => toggleQueueSelection(track.id)}
                  />
                </label>
              )}
              <button
                className="playlist-song"
                disabled={queueManaging && queueSaving}
                aria-label={
                  queueManaging ? `切换选择 ${track.title}` : undefined
                }
                aria-pressed={
                  queueManaging ? queueSelected.has(track.id) : undefined
                }
                onClick={() =>
                  queueManaging
                    ? toggleQueueSelection(track.id)
                    : void play(track, playlist, true)
                }
              >
                <Cover track={track} />
                <span>
                  <strong>{track.title}</strong>
                  <small>{track.artist}</small>
                </span>
              </button>
              {!queueManaging && (
                <Button
                  label={`移除 ${track.title}`}
                  disabled={queueSaving}
                  onClick={() => void removeFromPlaylist([track.id])}
                >
                  <X />
                </Button>
              )}
            </div>
          ))
        ) : (
          <p className="empty">选择搜索结果，加入待播列表。</p>
        )}
      </div>
    </div>
  );
  const volumeControl = (
    <div className="player-extras">
      <Button
        label={volume ? "静音" : "取消静音"}
        active={volume === 0}
        onClick={() => updatePlayerPrefs({ volume: volume ? 0 : 0.65 })}
      >
        {volume ? <Volume2 /> : <VolumeX />}
      </Button>
      <input
        type="range"
        min="0"
        max="1"
        step=".01"
        value={volume}
        style={
          {
            "--progress": `${Math.round(volume * 100)}%`,
          } as React.CSSProperties
        }
        onChange={(e) => updatePlayerPrefs({ volume: Number(e.target.value) })}
        aria-label="音量"
        aria-valuetext={`${Math.round(volume * 100)}%`}
      />
      <span className="volume-value" aria-hidden="true">
        {Math.round(volume * 100)}%
      </span>
    </div>
  );
  const selectableDisplay = display.filter(
    (t) => isCollectionTrack(t) || !isPayRequiredTrack(t),
  );
  const trackTable = (
    <>
      <section className="results">
        {view === "search" && episodeContext && (
          <div
            className="episode-context-bar"
            role="region"
            aria-label="分集导航与选集"
          >
            <div className="episode-context-top">
              <div className="episode-context-title">
                <button
                  type="button"
                  className="episode-back-btn"
                  onClick={returnFromEpisodes}
                >
                  <ArrowLeft />
                  返回搜索结果
                </button>
                <div className="episode-book-meta">
                  <strong>{episodeContext.parent.title}</strong>
                  <span>
                    {episodeContext.loading && !tracks.length
                      ? "正在加载分集…"
                      : episodeContext.total > 0
                        ? `已加载 ${tracks.length} / ${episodeContext.total} 集`
                        : `已加载 ${tracks.length} 集`}
                    {episodeFreeStats && episodeFreeStats.paidCount > 0
                      ? ` · 可免费下载 ${episodeFreeStats.freeCount} 集（付费 ${episodeFreeStats.paidCount} 集仅支持试听/需凭证）`
                      : ""}
                  </span>
                </div>
              </div>
              <div className="episode-context-actions">
                {(episodeContext.hasMore ||
                  episodeContext.loading ||
                  episodeContext.loadingAll) && (
                  <>
                    <button
                      type="button"
                      className="secondary"
                      disabled={
                        !episodeContext.hasMore ||
                        episodeContext.loading ||
                        episodeContext.loadingAll
                      }
                      onClick={() => void loadNextEpisodesPage()}
                    >
                      {episodeContext.loading ? "加载中…" : "加载下一页"}
                    </button>
                    <button
                      type="button"
                      className="secondary"
                      disabled={
                        !episodeContext.hasMore ||
                        episodeContext.loading ||
                        episodeContext.loadingAll
                      }
                      onClick={() => void loadAllEpisodes()}
                    >
                      {episodeContext.loadingAll ? "正在拉取全部…" : "加载全部"}
                    </button>
                  </>
                )}
                <button
                  type="button"
                  className="secondary"
                  disabled={!selection.length || episodeContext.loading}
                  onClick={() => void chooseDownload(selection)}
                >
                  下载已选 ({selection.length})
                </button>
                <button
                  type="button"
                  className="primary"
                  disabled={episodeContext.loading}
                  onClick={() =>
                    void startWholeBookDownload(episodeContext.parent)
                  }
                >
                  下载整部
                </button>
              </div>
            </div>
            <div className="episode-range-controls">
              <span>快速选集：第</span>
              <div className="episode-range-inputs">
                <input
                  type="number"
                  min={1}
                  step={1}
                  inputMode="numeric"
                  aria-label="起始集数"
                  value={epRangeStart}
                  onChange={(e) => setEpRangeStart(e.target.value)}
                />
                <span>至</span>
                <input
                  type="number"
                  min={1}
                  step={1}
                  inputMode="numeric"
                  aria-label="结束集数"
                  value={epRangeEnd}
                  onChange={(e) => setEpRangeEnd(e.target.value)}
                />
                <span>集</span>
              </div>
              <button
                type="button"
                className="secondary"
                disabled={!tracks.length || episodeContext.loading}
                onClick={applyEpisodeRangeSelection}
              >
                勾选该区间
              </button>
              <button
                type="button"
                className="secondary"
                disabled={!tracks.length || episodeContext.loading}
                onClick={() => {
                  const { downloadable, payBlocked } =
                    splitDownloadableTracks(tracks);
                  setSelected(new Set(downloadable.map((t) => t.id)));
                  if (!downloadable.length && payBlocked.length) {
                    setNotice(
                      `当前已加载的 ${payBlocked.length} 集均需付费或登录权限；仍可直接点击单集试听`,
                    );
                  } else if (payBlocked.length) {
                    setNotice(
                      `已勾选 ${downloadable.length} 集免费章节（已自动跳过 ${payBlocked.length} 集付费/需登录章节）`,
                    );
                  }
                }}
              >
                全选已加载
              </button>
            </div>
          </div>
        )}
        <div className="result-tools">
          <strong>
            {view === "favorites"
              ? "收藏曲目"
              : view === "playlists"
                ? "歌单曲目"
                : view === "search" && episodeContext
                  ? "分集目录"
                  : "搜索结果"}{" "}
            <span>{display.length}</span>
          </strong>
          <div className="filter-group" role="group" aria-label="音质筛选">
            {[
              ["all", "全部"],
              ["lossless", "仅无损"],
              ["lossy", "普通音质"],
              ["mp3", "MP3"],
              ["unknown", "音质未知"],
            ].map(([id, label]) => (
              <button
                key={id}
                className={filter === id ? "active" : ""}
                aria-pressed={filter === id}
                onClick={() => setFilter(id)}
              >
                {label}
              </button>
            ))}
          </div>
          <select
            aria-label="结果排序"
            value={sort}
            onChange={(e) => setSort(e.target.value)}
          >
            <option value="relevance">
              {view === "playlists"
                ? "歌单曲序"
                : view === "favorites"
                  ? "收藏顺序"
                  : "相关度"}
            </option>
            <option value="name">曲名</option>
            <option value="artist">歌手</option>
            <option value="source">音源</option>
            <option value="size-desc">大小：大到小</option>
            <option value="size-asc">大小：小到大</option>
            <option value="quality-desc">品质：高到低</option>
            <option value="quality-asc">品质：低到高</option>
            <option value="duration-asc">时长：短到长</option>
            <option value="duration-desc">时长：长到短</option>
          </select>
        </div>
        <table className="track-table">
          <thead>
            <tr>
              <th className="col-check">
                <input
                  aria-label="全选当前结果"
                  type="checkbox"
                  checked={
                    selectableDisplay.length > 0 &&
                    selectableDisplay.every((t) => selected.has(t.id))
                  }
                  onChange={(e) => {
                    if (!e.target.checked) {
                      setSelected(new Set());
                      return;
                    }
                    if (!selectableDisplay.length && display.length > 0) {
                      setNotice(
                        "当前结果均需付费或登录权限；仍可直接点击试听或单独勾选加入歌单",
                      );
                      setSelected(new Set());
                      return;
                    }
                    setSelected(new Set(selectableDisplay.map((t) => t.id)));
                    const blockedCount =
                      display.length - selectableDisplay.length;
                    if (blockedCount > 0) {
                      setNotice(
                        `已全选 ${selectableDisplay.length} 首可下载曲目（已跳过 ${blockedCount} 首付费/需登录曲目）`,
                      );
                    }
                  }}
                />
              </th>
              <th className="col-title">曲目</th>
              <th className="col-artist">歌手</th>
              <th className="col-album">专辑</th>
              <th className="col-source">音源</th>
              <th className="col-versions">音质版本</th>
              <th className="col-meta">时长 / 大小</th>
              <th className="col-actions">操作</th>
            </tr>
          </thead>
          <tbody>
            {display.map((track, index) => {
              const primaryQuality = track.qualities[0];
              const primaryFriendly = primaryQuality
                ? formatFriendlyQuality(primaryQuality, track)
                : null;
              const extraCount = Math.max(0, track.qualities.length - 1);
              const sizeText = resolveTrackDisplaySize(track);
              const isPaywallRow =
                !isCollectionTrack(track) && isPayRequiredTrack(track);
              return (
                <tr
                  key={`${track.id}:${index}`}
                  className={`${selected.has(track.id) ? "selected" : ""} ${current?.id === track.id ? "current" : ""}`}
                >
                  <td className="col-check">
                    <input
                      type="checkbox"
                      aria-label={`选择 ${track.title}`}
                      checked={selected.has(track.id)}
                      onChange={() => selectedToggle(track.id)}
                    />
                  </td>
                  <td className="col-title">
                    <div className="track">
                      <Cover
                        track={track}
                        playing={playing && current?.id === track.id}
                        onPlay={() => void play(track, display)}
                      />
                      <div className="song-copy">
                        <div className="song-title-row">
                          {view === "search" && episodeContext && (
                            <span className="episode-index-badge">
                              #{getEpisodeNumber(track, index)}
                            </span>
                          )}
                          <SongTitle
                            className="song-name"
                            track={track}
                            onPlay={() => void play(track, display)}
                          />
                          {isPaywallRow && (
                            <span className="pay-required-badge">
                              需登录 / 付费
                            </span>
                          )}
                        </div>
                        {isCollectionTrack(track) && (
                          <div className="episode-inline-actions">
                            <span className="episode-badge">
                              {formatEpisodeBadge(track.episodes)}
                            </span>
                            <button
                              type="button"
                              className="text-button episode-action-link"
                              onClick={() => void openEpisodes(track)}
                            >
                              查看分集
                            </button>
                            <button
                              type="button"
                              className="text-button episode-action-link"
                              onClick={() => void startWholeBookDownload(track)}
                            >
                              下载整部
                            </button>
                          </div>
                        )}
                        <div
                          className="song-meta mobile-only"
                          title={`${track.artist} / ${track.album}`}
                        >
                          {track.artist || "未知歌手"} ·{" "}
                          {track.album || "未知专辑"}
                        </div>
                      </div>
                    </div>
                  </td>
                  <td
                    className="col-artist"
                    data-label="歌手"
                    title={track.artist || "未知歌手"}
                  >
                    <span>{track.artist || "未知歌手"}</span>
                  </td>
                  <td
                    className="col-album"
                    data-label="专辑"
                    title={track.album || "未知专辑"}
                  >
                    <span>{track.album || "—"}</span>
                  </td>
                  <td className="track-source col-source" data-label="音源">
                    <span className="source-inline">
                      {sourceLabel(track.source)}
                    </span>
                  </td>
                  <td
                    className="track-versions col-versions"
                    data-label="音质版本"
                  >
                    {track.source === "navidrome" ? (
                      <span className="quality-inline">
                        {track.playback.codec?.toUpperCase() || "原格式"}
                      </span>
                    ) : isCollectionTrack(track) ? (
                      <button
                        type="button"
                        className="quality quality-collection"
                        aria-label={`整部下载 ${track.title}`}
                        title="点击配置整部下载（免逐集预解析）"
                        onClick={() => void startWholeBookDownload(track)}
                      >
                        <span className="quality-inline is-collection">
                          整部合集
                        </span>
                      </button>
                    ) : isPaywallRow ? (
                      <button
                        type="button"
                        className="quality quality-paywall"
                        aria-label={`${track.title} 需登录或付费`}
                        title="付费或需登录内容，请先在插件设置中配置有效凭证"
                        onClick={() =>
                          setNotice(
                            "该内容需要对应音源的付费或登录权限，请先在插件设置中配置有效凭证；免费章节可直接下载",
                          )
                        }
                      >
                        <span className="quality-inline is-paywall">
                          需登录 / 付费
                        </span>
                      </button>
                    ) : (
                      <button
                        className="quality"
                        aria-label={`选择 ${track.title} 下载版本`}
                        title={
                          track.qualities.length
                            ? track.qualities
                                .map(
                                  (q) => formatFriendlyQuality(q, track).title,
                                )
                                .join(" / ")
                            : "点击查看可用音质"
                        }
                        onClick={() => chooseDownload([track])}
                      >
                        {primaryQuality && primaryFriendly ? (
                          <>
                            <span
                              className={`quality-inline ${primaryFriendly.isLossless ? "is-lossless" : ""}`}
                              title={
                                primaryQuality.evidence === "engine"
                                  ? [
                                      primaryFriendly.title,
                                      primaryFriendly.subtitle,
                                      "已确认可用版本",
                                    ]
                                      .filter(Boolean)
                                      .join(" · ")
                                  : [
                                      primaryFriendly.title,
                                      primaryFriendly.subtitle,
                                      primaryFriendly.needsLogin
                                        ? "需要账号权限"
                                        : "点击选择并确认下载音质",
                                    ]
                                      .filter(Boolean)
                                      .join(" · ")
                              }
                            >
                              {primaryFriendly.title}
                            </span>
                            {extraCount > 0 && (
                              <span className="quality-more">
                                · +{extraCount}
                              </span>
                            )}
                          </>
                        ) : (
                          <span className="quality-inline is-pending">
                            音质待确认
                          </span>
                        )}
                      </button>
                    )}
                  </td>
                  <td className="col-meta" data-label="时长 / 大小">
                    <div className="meta-stack">
                      <span className="duration">
                        {track.duration ? clock(track.duration) : "—"}
                      </span>
                      <small className="track-size">{sizeText}</small>
                    </div>
                  </td>
                  <td className="track-action col-actions">
                    <div className="row-action-cluster">
                      <button
                        className="row-play"
                        aria-label={`播放 ${track.title}`}
                        title="播放"
                        onClick={() => void play(track, display)}
                      >
                        <Play />
                        <span>播放</span>
                      </button>
                      <button
                        className={`icon-button favorite ${favIds.has(track.id) ? "on" : ""}`}
                        aria-label={`收藏 ${track.title}`}
                        title={favIds.has(track.id) ? "取消收藏" : "收藏"}
                        aria-pressed={favIds.has(track.id)}
                        onClick={() => void favorite(track)}
                      >
                        <Heart />
                        <span>收藏</span>
                      </button>
                      {track.source === "navidrome" ? (
                        <a
                          className="icon-button"
                          aria-label={`下载 ${track.title}`}
                          title="下载 Navidrome 原文件"
                          href={`/api/navidrome/stream/${encodeURIComponent(track.source_id)}`}
                          download={`${track.title}.${track.playback.codec || "audio"}`}
                        >
                          <Download />
                          <span>下载</span>
                        </a>
                      ) : (
                        <button
                          className="icon-button"
                          aria-label={`下载 ${track.title}`}
                          disabled={isPaywallRow}
                          title={
                            isCollectionTrack(track)
                              ? "整部下载"
                              : isPaywallRow
                                ? "付费或需登录内容，请先在插件设置中配置有效凭证"
                                : "下载"
                          }
                          onClick={() =>
                            isCollectionTrack(track)
                              ? void startWholeBookDownload(track)
                              : void chooseDownload([track])
                          }
                        >
                          <Download />
                          <span>下载</span>
                        </button>
                      )}
                      <button
                        className="icon-button"
                        aria-label={`加入播放列表 ${track.title}`}
                        title="加入待播"
                        onClick={() => void addToPlaylist([track])}
                      >
                        <Plus />
                        <span>待播</span>
                      </button>
                      {view === "playlists" && !activePlaylist?.read_only && (
                        <Button
                          label={`移出歌单 ${track.title}`}
                          onClick={() => void removeCollectionTrack(track)}
                        >
                          <Trash2 />
                          <span>移出</span>
                        </Button>
                      )}
                    </div>
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
        {view === "search" &&
          (searching || Boolean(episodeContext?.loading)) &&
          !display.length && (
            <div className="shimmer-list" aria-hidden="true">
              <div className="shimmer-row" />
              <div className="shimmer-row" />
              <div className="shimmer-row" />
              <div className="shimmer-row" />
            </div>
          )}
        {!display.length &&
          !(
            view === "search" &&
            (searching || Boolean(episodeContext?.loading))
          ) && (
            <div className="empty">
              {view === "favorites"
                ? "还没有收藏，点击曲目旁的爱心保存。"
                : tableTracks.length
                  ? "没有符合筛选条件的曲目。"
                  : view === "playlists"
                    ? "歌单暂无可用曲目，可在上方查看未导入原因。"
                    : episodeContext
                      ? "该有声书暂无分集。"
                      : "输入歌曲、歌手或专辑开始搜索。"}
            </div>
          )}
      </section>
      {view === "search" && (firstMs !== null || searching) && (
        <div className="result-foot">
          <span>
            {firstMs !== null
              ? `首个结果 ${(firstMs / 1000).toFixed(2)} 秒`
              : "正在搜索…"}
          </span>
        </div>
      )}
      <div className="selection-bar">
        <span>
          已选择 <b>{selection.length}</b> 首
        </span>
        <div>
          <button onClick={() => setSelected(new Set())}>取消选择</button>
          <button
            className="secondary"
            aria-label="加入播放列表"
            disabled={!selection.length}
            onClick={() => void addToPlaylist(selection)}
          >
            <Plus />
            加入待播
          </button>
          <button
            className="secondary"
            disabled={!selection.length}
            onClick={() => openAddToPlaylistModal(selection)}
          >
            <ListMusic />
            加入歌单
          </button>
          <button
            className="secondary"
            disabled={!selection.length || selection.length > 30}
            onClick={() => {
              setAssistantTracks(selection);
              setView("assistant");
            }}
          >
            交给 AI 助手
          </button>
          <button
            className="primary"
            disabled={!selection.length}
            onClick={() => chooseDownload(selection)}
          >
            <Download />
            批量下载
          </button>
        </div>
      </div>
    </>
  );
  const confirmClearAllContinueListening = useCallback(() => {
    setManagementError("");
    setConfirmation({
      title: "清空全部继续收听记录",
      description:
        "将清除服务端保存的全部播放进度与断点记录（跨端生效），清空后无法恢复，确定继续吗？",
      run: async () => {
        setManaging(true);
        setManagementError("");
        try {
          const res = await clearAllPlaybackProgress();
          setContinueListening([]);
          const sync = progressSyncRef.current;
          sync.lastReportedMs = 0;
          sync.lastSyncedUpdatedAt = 0;
          sync.hadPriorUnfinishedRemote = false;
          sync.reportedUnfinishedThisSession = false;
          sync.pendingResumeItem = null;
          setConfirmation(null);
          const count =
            typeof res?.deleted_count === "number" ? res.deleted_count : 0;
          setNotice(
            count > 0
              ? `已清空全部继续收听记录（共 ${count} 条）`
              : "已清空全部继续收听记录",
          );
        } catch (error) {
          setManagementError(
            error instanceof Error ? error.message : String(error),
          );
        } finally {
          setManaging(false);
        }
      },
    });
  }, []);
  const visibleContinueListening = useMemo(
    () =>
      filterVisibleContinueListeningItems(
        continueListening,
        continueListeningPrefs,
      ),
    [continueListening, continueListeningPrefs],
  );
  const activeContinueListeningProps =
    isContinueListeningFeatureEnabled(continueListeningPrefs) &&
    continueListeningPrefs.showEntry &&
    visibleContinueListening.length > 0
      ? {
          items: visibleContinueListening,
          resumeMinDurationSec: effectiveResumeMinDurationSec(
            continueListeningPrefs,
          ),
          onResume: (item: PlaybackProgressItem) => {
            const playable = buildPlayableTrackFromProgress(item);
            void play(playable, [playable], false, false, { resumeItem: item });
          },
          onDismiss: (item: PlaybackProgressItem) => {
            setContinueListening((previous) =>
              previous.filter((entry) =>
                item.track_key
                  ? entry.track_key !== item.track_key
                  : entry.track_id !== item.track_id,
              ),
            );
            void deletePlaybackProgress({
              track_id: item.track_id || item.track_key,
              source: item.source || undefined,
              source_id: item.source_id || undefined,
            })
              .then(() => {
                const sync = progressSyncRef.current;
                const sameTrack =
                  (sync.trackKey && sync.trackKey === item.track_key) ||
                  (sync.track?.id && sync.track.id === item.track_id);
                if (sameTrack) {
                  sync.lastReportedMs = 0;
                  sync.lastSyncedUpdatedAt = 0;
                  sync.hadPriorUnfinishedRemote = false;
                  sync.reportedUnfinishedThisSession = false;
                  sync.pendingResumeItem = null;
                }
              })
              .catch((error) => {
                void refreshContinueListening();
                fail(error);
              });
          },
          onChangeResumeMinDurationSec: (seconds: number) => {
            updatePlayerPrefs(
              { resumeMinDurationSec: seconds },
              { debounceMs: 0 },
            );
          },
          onClearAll: confirmClearAllContinueListening,
          onOpenSettings: () => {
            openSettings("engine");
            requestAnimationFrame(() => {
              document
                .getElementById("continue-listening-settings-title")
                ?.scrollIntoView({ behavior: "smooth", block: "start" });
            });
          },
        }
      : undefined;
  return (
    <>
      <audio
        ref={audio}
        preload={preloadMode === "metadata" ? "metadata" : "auto"}
        onProgress={() => {
          const element = audio.current;
          const dur =
            Number.isFinite(element?.duration) && element!.duration > 0
              ? element!.duration
              : currentRef.current?.duration || 0;
          playbackBuffer.syncFromAudio(element, {
            event: "progress",
            durationSec: dur,
          });
          evaluateNextTrackPreload();
        }}
        onLoadedData={() => {
          const element = audio.current;
          const dur =
            Number.isFinite(element?.duration) && element!.duration > 0
              ? element!.duration
              : currentRef.current?.duration || 0;
          playbackBuffer.syncFromAudio(element, {
            event: "loadeddata",
            durationSec: dur,
          });
          evaluateNextTrackPreload();
        }}
        onCanPlay={() => {
          const element = audio.current;
          const dur =
            Number.isFinite(element?.duration) && element!.duration > 0
              ? element!.duration
              : currentRef.current?.duration || 0;
          playbackBuffer.syncFromAudio(element, {
            event: "canplay",
            durationSec: dur,
          });
          evaluateNextTrackPreload();
        }}
        onSeeked={() => {
          const element = audio.current;
          const dur =
            Number.isFinite(element?.duration) && element!.duration > 0
              ? element!.duration
              : currentRef.current?.duration || 0;
          playbackBuffer.syncFromAudio(element, {
            event: "seeked",
            durationSec: dur,
          });
          evaluateNextTrackPreload();
        }}
        onEmptied={() => {
          if (!audio.current?.getAttribute("src")) {
            activeAudioUrlRef.current = null;
            playbackBuffer.reset();
            playbackPreloader.releaseActiveBlob();
          }
        }}
        onTimeUpdate={() => {
          const element = audio.current;
          const pos = element?.currentTime || 0;
          playbackClock.set(pos);
          const dur =
            Number.isFinite(element?.duration) && element!.duration > 0
              ? element!.duration
              : currentRef.current?.duration || 0;
          playbackBuffer.syncFromAudio(element, {
            event: "timeupdate",
            durationSec: dur,
          });
          evaluateNextTrackPreload();
          maybeReportListeningHistory(pos, dur);
          maybeReportPlaybackProgress(pos, dur);
        }}
        onDurationChange={() =>
          setDuration(
            Number.isFinite(audio.current?.duration)
              ? audio.current!.duration
              : currentRef.current?.duration || 0,
          )
        }
        onLoadedMetadata={() => {
          applyAudioPlaybackRate(
            audio.current,
            playerPrefsRef.current.playbackRate,
          );
          const sync = progressSyncRef.current;
          if (sync.generation === playGeneration.current) {
            sync.metadataReady = true;
            maybeApplyAutoResume(sync.generation);
          }
        }}
        onPlay={() => {
          applyAudioPlaybackRate(
            audio.current,
            playerPrefsRef.current.playbackRate,
          );
          setPlaying(true);
        }}
        onPlaying={() => {
          if (currentRef.current)
            reportPlayback(
              currentRef.current,
              bufferingRef.current ? "recovered" : "started",
              bufferingRef.current ? "buffer" : "play",
            );
          bufferingRef.current = false;
          const element = audio.current;
          const dur =
            Number.isFinite(element?.duration) && element!.duration > 0
              ? element!.duration
              : currentRef.current?.duration || 0;
          playbackBuffer.syncFromAudio(element, {
            event: "playing",
            durationSec: dur,
          });
          evaluateNextTrackPreload();
        }}
        onWaiting={() => {
          playbackBuffer.markBuffering(audio.current);
          playbackPreloader.abortInFlight();
        }}
        onStalled={() => {
          playbackBuffer.markBuffering(audio.current);
          playbackPreloader.abortInFlight();
          if (
            currentRef.current &&
            audio.current?.getAttribute("src") &&
            !bufferingRef.current
          ) {
            bufferingRef.current = true;
            reportPlayback(
              currentRef.current,
              "stalled",
              "buffer",
              "浏览器未能继续获取音频，等待网络恢复",
            );
          }
        }}
        onPause={() => {
          setPlaying(false);
          const element = audio.current;
          if (
            element &&
            !element.ended &&
            element.getAttribute("src") &&
            !progressSyncRef.current.completedReported
          ) {
            flushCurrentProgress(false, {
              refreshList: true,
              minDeltaMs: 300,
            });
          }
        }}
        onEnded={() => {
          const element = audio.current;
          const dur =
            Number.isFinite(element?.duration) && element!.duration > 0
              ? element!.duration
              : currentRef.current?.duration || 0;
          const pos = Math.max(element?.currentTime || 0, dur);
          maybeReportListeningHistory(pos, dur);
          const endedTrack = currentRef.current;
          const endedPrefs = getContinueListeningPrefs();
          if (
            endedTrack &&
            isSyncableWebTrack(endedTrack) &&
            !progressSyncRef.current.completedReported &&
            progressSyncRef.current.generation === playGeneration.current &&
            isContinueListeningFeatureEnabled(endedPrefs) &&
            (isTrackEligibleForWebProgress(dur, endedPrefs) ||
              progressSyncRef.current.hadPriorUnfinishedRemote ||
              progressSyncRef.current.reportedUnfinishedThisSession)
          ) {
            sendProgressReport({
              track: endedTrack,
              generation: playGeneration.current,
              positionSec: 0,
              durationSec: dur,
              completed: true,
              refreshList: true,
            });
          } else if (
            progressSyncRef.current.generation === playGeneration.current
          ) {
            progressSyncRef.current.completedReported = true;
          }
          if (sleepStopAfterCurrentRef.current) {
            sleepStopAfterCurrentRef.current = false;
            setSleepTimer(null);
            setNotice("睡眠定时已结束，已停止播放");
            return;
          }
          autoAdvanceEndedTrackIdRef.current = endedTrack?.id ?? null;
          try {
            nextRef.current();
          } finally {
            autoAdvanceEndedTrackIdRef.current = null;
          }
        }}
        onError={() => {
          if (!audio.current?.getAttribute("src") || !currentRef.current)
            return;
          playbackPreloader.abortInFlight();
          playbackBuffer.reset();
          const code = audio.current.error?.code || 0;
          const reason =
            (
              {
                1: "播放请求被中止",
                2: "音频网络请求失败或传输中断",
                3: "音频解码失败，内容损坏或编码不支持",
                4: "音频地址不可用或浏览器不支持该格式",
              } as Record<number, string>
            )[code] || "未知媒体错误";
          reportPlayback(
            currentRef.current,
            "failed",
            "media",
            `${reason}；${audio.current.error?.message || "浏览器未提供更多信息"}`,
          );
          setLoadingPlay(false);
          setPlaying(false);
          setNotice(`${reason}，请查看运行日志或重新试听`);
        }}
      />
      <div className="app">
        <aside className="sidebar">
          <div className="brand">
            <span className="brand-mark">
              <AudioLines aria-hidden="true" />
            </span>
            <span className="brand-name">MeloKeep</span>
          </div>
          <div className="sidebar-capsules">
            <Navigation
              active={navCollectionActive ? "playlists" : navActiveView}
              change={(name) => {
                setPendingNavView(name);
                startNavTransition(() => {
                  setView(name);
                  setLibraryJobFocus(null);
                  if (name === "playlists")
                    setPlaylistRefresh((value) => value + 1);
                  setSearchCategoryFilter(SOURCE_FILTER_ALL);
                  setSourceFilter("all");
                  setSelected(new Set());
                });
              }}
              downloads={
                jobs.filter(
                  (job) => !["complete", "cancelled"].includes(job.status),
                ).length
              }
              hasUpdate={hasActiveUpdate}
              serverOrder={serverNavOrder}
              onOrderSave={(next) =>
                scheduleSavePreferences({ navigation_order: next })
              }
            />
          </div>
          <div className="sidebar-bottom">
            <a
              className="icon-button project-link"
              href="https://github.com/Agonie0v0/melokeep"
              target="_blank"
              rel="noopener noreferrer"
              aria-label="项目地址（在新标签页打开）"
              title="GitHub 项目地址"
            >
              <Github aria-hidden="true" />
            </a>
            <ThemePicker
              controller={appearanceCtrl}
              openMore={() => openSettings("appearance")}
            />
            <button
              className="icon-button nav-order-toggle"
              aria-label="调整导航顺序"
              title="调整导航顺序"
              popoverTarget="navigation-order"
            >
              <SlidersHorizontal aria-hidden="true" />
            </button>
            {authEnabled && (
              <button
                className="icon-button logout"
                aria-label="退出登录"
                title="退出登录"
                onClick={() =>
                  void api("/auth/logout", "POST")
                    .then(() => api<{ required: boolean }>("/auth/status"))
                    .then((s) => {
                      setAuthEnabled(Boolean(s.required));
                      if (s.required) {
                        setLoginPass("");
                        setLoginError("");
                        setShowLoginPassword(false);
                        setLoginRequired(true);
                      } else {
                        setNotice("当前未启用登录认证");
                      }
                    })
                    .catch(fail)
                }
              >
                <LogOut aria-hidden="true" />
              </button>
            )}
          </div>
        </aside>
        <main className="workspace">
          {hasActiveUpdate &&
            view !== "player" &&
            !(view === "settings" && settingsTab === "update") && (
              <div className="update-banner" role="status">
                <div className="update-banner-text">
                  <ArrowUpCircle aria-hidden="true" />
                  <span>
                    发现新版本 <strong>{updateTargetLabel(updateInfo)}</strong>
                    {updateInfo?.ahead_by
                      ? `（落后 ${updateInfo.ahead_by} 个提交）`
                      : ""}
                  </span>
                </div>
                <div className="update-banner-actions">
                  <button
                    type="button"
                    className="secondary"
                    onClick={() => openSettings("update")}
                  >
                    查看更新日志
                  </button>
                  <button
                    type="button"
                    className="update-banner-dismiss"
                    aria-label="忽略此版本更新提示"
                    onClick={() => dismissUpdate(updateKey)}
                  >
                    忽略此版本
                  </button>
                </div>
              </div>
            )}
          {view !== "player" && view !== "assistant" && (
            <h1 className="sr-only">
              {collectionView ? views.playlists : views[view]}
            </h1>
          )}
          {collectionView && (
            <nav className="library-tabs collection-tabs" aria-label="歌单分类">
              <button
                aria-current={view === "playlists" ? "page" : undefined}
                onClick={() => {
                  setView("playlists");
                  setSearchCategoryFilter(SOURCE_FILTER_ALL);
                  setSelected(new Set());
                }}
              >
                <ListMusic />
                我的歌单 · {allPlaylists.length}
              </button>
              <button
                aria-current={view === "favorites" ? "page" : undefined}
                onClick={() => {
                  setView("favorites");
                  setSelected(new Set());
                  resetCollectionFilters();
                }}
              >
                <Heart />
                我的收藏 · {favorites.length}
              </button>
              <button
                aria-current={view === "import" ? "page" : undefined}
                onClick={() => setView("import")}
              >
                <Plus />
                歌单导入
              </button>
            </nav>
          )}
          {(view === "search" || view === "favorites") && (
            <section className="view search-view">
              <div className="result-column single-deck">
                {view === "search" && (
                  <>
                    <form
                      className="searchbox"
                      onSubmit={(e) => {
                        e.preventDefault();
                        const keyword = query.trim();
                        if (keyword) {
                          const history = [
                            keyword,
                            ...recentSearches.filter((v) => v !== keyword),
                          ].slice(0, 8);
                          setRecentSearches(history);
                          try {
                            localStorage.setItem(
                              "melokeep-searches",
                              JSON.stringify(history),
                            );
                          } catch {
                            /* Storage is optional. */
                          }
                        }
                        void search();
                      }}
                    >
                      <Search />
                      <input
                        ref={searchInput}
                        aria-label="搜索音乐"
                        value={query}
                        onChange={(e) => setQuery(e.target.value)}
                        placeholder="搜索歌曲、歌手或专辑"
                        maxLength={200}
                      />
                      {searching && (
                        <button
                          type="button"
                          className="scope"
                          onClick={() => {
                            searchGeneration.current++;
                            eventSource.current?.close();
                            if (searchJob.current)
                              void api(
                                `/search/jobs/${searchJob.current}`,
                                "DELETE",
                              ).catch(fail);
                            searchJob.current = null;
                            eventSource.current = null;
                            setSearching(false);
                          }}
                        >
                          停止搜索
                        </button>
                      )}
                      {hasSearchStateToReset && (
                        <button
                          type="button"
                          className="scope search-reset-btn"
                          title="清空当前搜索与筛选"
                          onClick={resetSearchView}
                        >
                          <RotateCcw aria-hidden="true" />
                          <span>重置</span>
                        </button>
                      )}
                      <button
                        type="button"
                        className="scope"
                        title="快速按分类切换搜索音源"
                        onClick={() => setShowQuickSources(true)}
                      >
                        音源设置
                      </button>
                      <button
                        className="primary"
                        type="submit"
                        disabled={!query.trim() || !config}
                      >
                        搜索
                      </button>
                    </form>
                    {!tracks.length &&
                      !searching &&
                      !!recentSearches.length && (
                        <div className="recent-searches">
                          <History />
                          <span>最近搜索</span>
                          {recentSearches.map((keyword) => (
                            <button
                              key={keyword}
                              onClick={() => {
                                setQuery(keyword);
                                searchInput.current?.focus();
                              }}
                            >
                              {keyword}
                            </button>
                          ))}
                          <button
                            aria-label="清空搜索历史"
                            onClick={() => {
                              setRecentSearches([]);
                              try {
                                localStorage.removeItem("melokeep-searches");
                              } catch {
                                /* Storage is optional. */
                              }
                            }}
                          >
                            <X />
                          </button>
                        </div>
                      )}
                    {!tracks.length && !searching && !!favorites.length && (
                      <section
                        className="collection-shelf"
                        aria-label="收藏速览"
                      >
                        <div className="section-heading">
                          <h2>从收藏开始听</h2>
                          <button
                            className="text-button"
                            onClick={() => {
                              resetCollectionFilters();
                              setView("favorites");
                            }}
                          >
                            查看全部
                            <ArrowRight />
                          </button>
                        </div>
                        <div className="collection-covers">
                          {favorites.slice(0, 6).map((track) => (
                            <button
                              key={track.id}
                              onClick={() => void play(track, favorites)}
                            >
                              <Cover track={track} large />
                              <strong>{track.title}</strong>
                              <small>{track.artist}</small>
                            </button>
                          ))}
                        </div>
                      </section>
                    )}
                    {config && !hasPluginSource && !dismissedPluginHint && (
                      <div className="search-plugin-hint" role="note">
                        <span>
                          当前使用内置开放许可与官方试听音源；如需接入更多公开音频或自托管源，可前往「设置
                          → 音源与下载」安装自定义 JS 插件。
                        </span>
                        <div className="search-plugin-hint-actions">
                          <button
                            type="button"
                            className="text-button"
                            onClick={() => openSettings("engine")}
                          >
                            前往设置
                          </button>
                          <button
                            type="button"
                            className="icon-button"
                            aria-label="关闭音源提示"
                            onClick={() => {
                              setDismissedPluginHint(true);
                              try {
                                localStorage.setItem(
                                  "melokeep-dismissed-plugin-hint",
                                  "1",
                                );
                              } catch {
                                /* Storage is optional. */
                              }
                            }}
                          >
                            <X />
                          </button>
                        </div>
                      </div>
                    )}
                    {!episodeContext && searchCategoryBuckets.length > 1 && (
                      <div
                        className="search-source-categories"
                        role="group"
                        aria-label="按音源分类筛选结果"
                      >
                        <button
                          type="button"
                          className={
                            effectiveSearchCategory === SOURCE_FILTER_ALL
                              ? "plugin-archive-chip is-active"
                              : "plugin-archive-chip"
                          }
                          aria-pressed={
                            effectiveSearchCategory === SOURCE_FILTER_ALL
                          }
                          onClick={() =>
                            handleSelectSearchCategory(SOURCE_FILTER_ALL)
                          }
                        >
                          全部分类
                        </button>
                        {searchCategoryBuckets.map((bucket) => {
                          const ids = searchCategorySourceIds.get(
                            bucket.category,
                          );
                          const count = ids
                            ? tracks.filter((t) => ids.has(t.source)).length
                            : 0;
                          const active =
                            effectiveSearchCategory === bucket.category;
                          return (
                            <button
                              type="button"
                              key={bucket.category}
                              className={
                                active
                                  ? "plugin-archive-chip is-active"
                                  : "plugin-archive-chip"
                              }
                              aria-pressed={active}
                              onClick={() =>
                                handleSelectSearchCategory(bucket.category)
                              }
                            >
                              {bucket.category} ({count})
                            </button>
                          );
                        })}
                      </div>
                    )}
                    <div className="sources">
                      <button
                        className={`source ${sourceFilter === "all" ? "active" : ""}`}
                        aria-pressed={sourceFilter === "all"}
                        onClick={() => setSourceFilter("all")}
                      >
                        全部音源<span>{categoryFilteredTracks.length}</span>
                      </button>
                      {visibleSearchSources.map((s) => {
                        const st = statuses[s.id]?.state;
                        return (
                          <button
                            key={s.id}
                            className={`source ${sourceFilter === s.id ? "active" : ""} ${st === "failed" ? "failed" : ""}`}
                            aria-pressed={sourceFilter === s.id}
                            onClick={() => setSourceFilter(s.id)}
                          >
                            {(st === "searching" || st === "failed") && (
                              <i aria-hidden="true" />
                            )}
                            {s.label}
                            <span>
                              {st === "searching"
                                ? "搜索中"
                                : tracks.filter((t) => t.source === s.id)
                                    .length}
                            </span>
                          </button>
                        );
                      })}
                    </div>
                  </>
                )}
                {trackTable}
              </div>
            </section>
          )}
          {view === "player" && (
            <NowPlayingStage
              current={current}
              playing={playing}
              loadingPlay={loadingPlay}
              duration={duration}
              shuffle={shuffle}
              repeat={repeat}
              isFavorite={Boolean(current && favIds.has(current.id))}
              inQueue={Boolean(
                current && playlist.some((item) => item.id === current.id),
              )}
              playbackLabel={playbackLabel}
              sourceName={current ? sourceLabel(current.source) : ""}
              returnLabel={
                returnView === "search"
                  ? "返回搜索结果"
                  : `返回${["playlists", "favorites", "import"].includes(returnView) ? views.playlists : views[returnView]}`
              }
              lines={lines}
              lyricText={lyricText}
              follow={follow}
              largeLyrics={largeLyrics}
              lyricsFontSize={lyricsFontSize}
              lyricsActiveColor={lyricsActiveColor}
              lyricsInactiveOpacity={lyricsInactiveOpacity}
              lyricsAlign={lyricsAlign}
              lyricsOffsetMs={lyricsOffsetMs}
              sleepTimer={sleepTimer}
              playlist={playlist}
              queueManaging={queueManaging}
              queueSaving={queueSaving}
              volumeControl={volumeControl}
              playbackRate={playbackRate}
              queueListContent={renderQueueList(false)}
              continueListening={activeContinueListeningProps}
              onBack={() => setView(returnView)}
              onTogglePlay={() => void toggle()}
              onSeek={seek}
              onStep={step}
              onToggleShuffle={() => updatePlayerPrefs({ shuffle: !shuffle })}
              onToggleRepeat={() => updatePlayerPrefs({ repeat: !repeat })}
              onChangePlaybackRate={(next) =>
                updatePlayerPrefs({ playbackRate: next })
              }
              onFavorite={() => current && void favorite(current)}
              onDownload={() => current && void chooseDownload([current])}
              onAddToQueue={() => current && void addToPlaylist([current])}
              onAddToPlaylist={() =>
                current && openAddToPlaylistModal([current])
              }
              onToggleFollow={() => updatePlayerPrefs({ follow: !follow })}
              onToggleLargeLyrics={() =>
                updatePlayerPrefs({ largeLyrics: !largeLyrics })
              }
              onChangeLyricsFontSize={(nextSize) =>
                updatePlayerPrefs({ lyricsFontSize: nextSize })
              }
              onChangeLyricsActiveColor={(nextColor) =>
                updatePlayerPrefs({ lyricsActiveColor: nextColor })
              }
              onChangeLyricsInactiveOpacity={(nextOpacity) =>
                updatePlayerPrefs({ lyricsInactiveOpacity: nextOpacity })
              }
              onChangeLyricsAlign={(nextAlign) =>
                updatePlayerPrefs({ lyricsAlign: nextAlign })
              }
              onResetLyricsStyle={() =>
                updatePlayerPrefs(
                  {
                    largeLyrics: DEFAULT_PLAYER_PREFS.largeLyrics,
                    lyricsFontSize: DEFAULT_PLAYER_PREFS.lyricsFontSize,
                    lyricsActiveColor: DEFAULT_PLAYER_PREFS.lyricsActiveColor,
                    lyricsInactiveOpacity:
                      DEFAULT_PLAYER_PREFS.lyricsInactiveOpacity,
                    lyricsAlign: DEFAULT_PLAYER_PREFS.lyricsAlign,
                  },
                  { debounceMs: 0 },
                )
              }
              onChangeLyricsOffsetMs={handleChangeLyricsOffsetMs}
              onSetSleepTimer={handleSetSleepTimer}
              onToggleQueueManaging={toggleQueueManaging}
              onPlayQueueTrack={(track) => void play(track, playlist, true)}
              onPlayNextQueueTrack={(track) => void playNextInQueue(track)}
              onRemoveQueueTrack={(id) => void removeFromPlaylist([id])}
              onQuickSearch={(kw) => void search(kw)}
            />
          )}
          {view === "queue" && (
            <section className="view queue-view">
              <div className="queue-toolbar">
                <div className="queue-toolbar-left">
                  <label className="queue-status-filter">
                    <span className="sr-only">状态</span>
                    <select
                      aria-label="筛选下载状态"
                      value={queueStatus}
                      onChange={(e) => {
                        setQueueStatus(e.target.value);
                        setSelectedJobs([]);
                      }}
                    >
                      <option value="all">全部状态（{jobs.length}）</option>
                      {Object.entries(statusLabels).map(([status, label]) => (
                        <option key={status} value={status}>
                          {label}（
                          {jobs.filter((job) => job.status === status).length}）
                        </option>
                      ))}
                    </select>
                  </label>
                  <span className="queue-count muted" aria-live="polite">
                    {visibleJobs.length} / {jobs.length} 首
                  </span>
                </div>
                <div className="queue-toolbar-actions">
                  {visibleJobs.some((job) =>
                    ["complete", "cancelled"].includes(job.status),
                  ) && (
                    <button
                      type="button"
                      className="text-button queue-clear-btn"
                      disabled={managing}
                      onClick={() =>
                        confirmRemoval(
                          visibleJobs.filter((job) =>
                            ["complete", "cancelled"].includes(job.status),
                          ),
                        )
                      }
                    >
                      清理已结束记录
                    </button>
                  )}
                  <button
                    type="button"
                    className="secondary"
                    onClick={() =>
                      void api<DownloadJob[]>("/downloads?limit=500")
                        .then(setJobs)
                        .catch(fail)
                    }
                  >
                    刷新进度
                  </button>
                </div>
              </div>
              {chosenJobs.length > 0 && (
                <div
                  className="management-toolbar queue-batch-bar"
                  role="region"
                  aria-label="已选下载任务操作"
                >
                  <label className="check-label">
                    <input
                      type="checkbox"
                      aria-label="全选下载任务"
                      checked={
                        visibleJobs.length > 0 &&
                        chosenJobs.length === visibleJobs.length
                      }
                      disabled={managing}
                      onChange={(e) =>
                        setSelectedJobs(
                          e.target.checked
                            ? visibleJobs.map((job) => job.id)
                            : [],
                        )
                      }
                    />
                    全选
                  </label>
                  <span className="muted">已选 {chosenJobs.length} 项</span>
                  <button
                    type="button"
                    className="secondary"
                    disabled={
                      managing || !chosenJobs.some((job) => !stopped(job))
                    }
                    onClick={() =>
                      void manageJobs(
                        "pause",
                        chosenJobs.filter((job) => !stopped(job)),
                      )
                    }
                  >
                    暂停选中
                  </button>
                  <button
                    type="button"
                    className="secondary"
                    disabled={
                      managing ||
                      !chosenJobs.some((job) =>
                        ["paused", "failed", "cancelled"].includes(job.status),
                      )
                    }
                    onClick={() =>
                      void manageJobs(
                        "resume",
                        chosenJobs.filter((job) =>
                          ["paused", "failed", "cancelled"].includes(
                            job.status,
                          ),
                        ),
                      )
                    }
                  >
                    继续选中
                  </button>
                  <button
                    type="button"
                    className="secondary"
                    disabled={
                      managing ||
                      !chosenJobs.some(
                        (job) =>
                          !["complete", "cancelled"].includes(job.status),
                      )
                    }
                    onClick={() =>
                      void manageJobs(
                        "cancel",
                        chosenJobs.filter(
                          (job) =>
                            !["complete", "cancelled"].includes(job.status),
                        ),
                      )
                    }
                  >
                    取消选中
                  </button>
                  <button
                    type="button"
                    className="secondary"
                    disabled={
                      managing ||
                      !chosenJobs.length ||
                      !chosenJobs.every(stopped)
                    }
                    onClick={() => confirmRemoval(chosenJobs)}
                  >
                    移除选中记录
                  </button>
                  <button
                    type="button"
                    className="text-button"
                    disabled={managing}
                    onClick={() => setSelectedJobs([])}
                  >
                    取消选择
                  </button>
                </div>
              )}
              {managementError && <p role="alert">{managementError}</p>}
              {visibleJobs.length > 0 && (
                <div className="download-list">
                  {visibleJobs.map((job) => {
                    const processingAction = getDownloadProcessingAction(
                      job.processing,
                    );
                    return (
                      <div className="download-row" key={job.id}>
                        <div className="job-selection">
                          <input
                            type="checkbox"
                            aria-label={`选择下载任务 ${job.track.title}`}
                            checked={selectedJobs.includes(job.id)}
                            disabled={managing}
                            onChange={(e) =>
                              setSelectedJobs(
                                e.target.checked
                                  ? [...selectedJobs, job.id]
                                  : selectedJobs.filter((id) => id !== job.id),
                              )
                            }
                          />
                          <Cover
                            track={job.track}
                            onPlay={() => void play(job.track)}
                          />
                        </div>
                        <div className="download-row-main">
                          <strong>
                            <SongTitle
                              track={job.track}
                              onPlay={() => void play(job.track)}
                            />
                          </strong>
                          <small>
                            {job.track.artist} · {job.quality_label}
                            {job.download_source &&
                              ` · ${sources.find((source) => source.id === job.download_source)?.label || job.download_source}`}
                            {job.total_bytes || job.bytes
                              ? ` · ${formatFileSizeBytes(job.bytes)}${job.total_bytes ? ` / ${formatFileSizeBytes(job.total_bytes)}` : ""}`
                              : ""}
                            {job.detail && ` · ${job.detail}`}
                          </small>
                          {job.status !== "complete" && (
                            <div className="progress">
                              <span
                                style={{
                                  width: job.total_bytes
                                    ? `${Math.min(100, (job.bytes / job.total_bytes) * 100)}%`
                                    : "0%",
                                }}
                              />
                            </div>
                          )}
                          {job.processing && (
                            <small
                              className={`processing-inline is-${job.processing.status}`}
                              role="status"
                            >
                              {processingLabels[job.processing.status] ||
                                job.processing.status}{" "}
                              · {job.processing.detail}
                            </small>
                          )}
                          {job.file && (
                            <a
                              href={`/api/files/content?path=${encodeURIComponent(job.file)}`}
                              download
                            >
                              下载到本机
                            </a>
                          )}
                        </div>
                        <span
                          className={`state status-dot-label is-${job.status} ${job.status === "complete" ? "done" : ""}`}
                        >
                          <i className="status-dot" aria-hidden="true" />
                          {statusLabels[job.status]}
                        </span>
                        <div className="job-actions">
                          {["failed", "paused", "cancelled"].includes(
                            job.status,
                          ) ? (
                            <button
                              className="secondary"
                              disabled={managing}
                              onClick={() =>
                                void api<DownloadJob>(
                                  `/downloads/${job.id}/${job.status === "cancelled" ? "retry" : "resume"}`,
                                  "POST",
                                )
                                  .then((updated) =>
                                    setJobs((old) =>
                                      old.map((j) =>
                                        j.id === updated.id ? updated : j,
                                      ),
                                    ),
                                  )
                                  .catch(fail)
                              }
                            >
                              {job.status === "cancelled"
                                ? "重新下载"
                                : "继续下载"}
                            </button>
                          ) : (
                            job.status !== "complete" && (
                              <>
                                <Button
                                  label="暂停下载"
                                  disabled={managing}
                                  onClick={() =>
                                    void api(
                                      `/downloads/${job.id}/pause`,
                                      "POST",
                                    )
                                      .then(() =>
                                        api<DownloadJob[]>(
                                          "/downloads?limit=500",
                                        ),
                                      )
                                      .then(setJobs)
                                      .catch(fail)
                                  }
                                >
                                  <Pause />
                                </Button>
                                <Button
                                  label="取消下载"
                                  disabled={managing}
                                  onClick={() =>
                                    void api(
                                      `/downloads/${job.id}/cancel`,
                                      "POST",
                                    )
                                      .then(() =>
                                        api<DownloadJob[]>(
                                          "/downloads?limit=500",
                                        ),
                                      )
                                      .then(setJobs)
                                      .catch(fail)
                                  }
                                >
                                  <X />
                                </Button>
                              </>
                            )
                          )}
                          {processingAction && (
                            <button
                              type="button"
                              className={`secondary processing-jump-btn is-${processingAction.emphasis}`}
                              aria-label={`${processingAction.label} ${job.track.title}`}
                              title={`${processingAction.label}（前往音乐库 → 整理与审核）`}
                              onClick={() =>
                                openLibraryJob(processingAction.jobId)
                              }
                            >
                              {processingAction.label}
                              <ArrowRight aria-hidden="true" />
                            </button>
                          )}
                          {stopped(job) && (
                            <Button
                              label={`移除下载记录 ${job.track.title}`}
                              disabled={managing}
                              onClick={() => confirmRemoval([job])}
                            >
                              <Trash2 />
                            </Button>
                          )}
                        </div>
                      </div>
                    );
                  })}
                </div>
              )}
              {!jobs.length && (
                <div className="empty">
                  选择曲目和音质后，下载任务将在这里显示。
                </div>
              )}
              {!!jobs.length && !visibleJobs.length && (
                <div className="empty" role="status">
                  当前没有“{statusLabels[queueStatus]}
                  ”的任务，可切换状态查看其他下载。
                </div>
              )}
            </section>
          )}
          {view === "playlists" && (
            <PlaylistLibrary
              lists={allPlaylists}
              syncError={remotePlaylistError}
              sync={() => {
                setPlaylistRefresh((value) => value + 1);
                void refreshPlaylists().catch(fail);
              }}
              current={activePlaylist}
              sourceName={(id) => sourceLabel(id, true)}
              open={(id) => void openPlaylist(id)}
              back={() => {
                setActivePlaylist(null);
                setSelected(new Set());
                void refreshPlaylists().catch(fail);
              }}
              onImport={() => setView("import")}
              onCreate={() => openAddToPlaylistModal([])}
              changed={(list) => {
                setActivePlaylist(list);
                void refreshPlaylists().catch(fail);
                if (list.source === "navidrome")
                  setPlaylistRefresh((value) => value + 1);
              }}
              deleted={(id) => {
                setActivePlaylist(null);
                setSavedPlaylists((previous) =>
                  previous.filter((l) => l.id !== id),
                );
                setRemotePlaylists((previous) =>
                  previous.filter((list) => list.id !== id),
                );
                setSelected(new Set());
              }}
              playAll={(items) => void playCollection(items)}
              queueAll={(items) => void addToPlaylist(items)}
              downloadAll={(items) => void chooseDownload(items)}
              search={(keyword) => {
                resetCollectionFilters();
                setQuery(keyword);
                void search(keyword);
              }}
              logs={() => setView("logs")}
            >
              {trackTable}
            </PlaylistLibrary>
          )}
          {view === "import" && (
            <section className="view">
              <form
                className="form-panel"
                onSubmit={(e) => {
                  e.preventDefault();
                  void importList();
                }}
              >
                <h2>导入平台歌单</h2>
                {!playlistSources.length ? (
                  <div className="import-empty-guide">
                    <p className="setting-help">
                      当前可用音源未声明歌单导入能力。请前往「设置 →
                      音源与下载」启用支持歌单的内置音源（如
                      Jamendo），或按插件规范安装支持歌单导入的自定义 JS 插件。
                    </p>
                    <button
                      type="button"
                      className="secondary"
                      onClick={() => openSettings("engine")}
                    >
                      前往音源与插件设置
                    </button>
                  </div>
                ) : (
                  <>
                    <div className="field-row">
                      <label className="field-md">
                        歌单名称（可选）
                        <input
                          value={importName}
                          onChange={(e) => setImportName(e.target.value)}
                          maxLength={100}
                          placeholder="例如：通勤时光"
                        />
                      </label>
                      <label className="field-sm">
                        歌单音源
                        <select
                          value={importSource}
                          onChange={(e) => setImportSource(e.target.value)}
                        >
                          {playlistSources.map((s) => (
                            <option value={s.id} key={s.id}>
                              {s.label}
                            </option>
                          ))}
                        </select>
                      </label>
                    </div>
                    <label>
                      歌单链接 / ID
                      <input
                        value={importId}
                        onChange={(e) => setImportId(e.target.value)}
                        placeholder="输入公开歌单链接或 ID"
                        required
                      />
                    </label>
                    <p className="setting-help">
                      私有歌单或受限访问需先在音源设置中配置对应账号或插件参数。
                    </p>
                    <button
                      className="primary"
                      disabled={busy || !importSource || !importId.trim()}
                    >
                      {busy ? "正在解析并保存…" : "导入并保存歌单"}
                    </button>
                  </>
                )}
              </form>
            </section>
          )}
          {view === "files" && (
            <LibraryWorkspace
              tab={libraryTab}
              setTab={setLibraryTab}
              initialJobFocus={libraryJobFocus}
              onClearJobFocus={() => setLibraryJobFocus(null)}
              continueListening={activeContinueListeningProps}
              openSettings={openSettings}
              files={files}
              selected={selectedFiles}
              setSelected={setSelectedFiles}
              current={current}
              busy={managing}
              error={managementError}
              hasMore={filesCursor !== null}
              loadingMore={filesLoadingMore}
              indexing={filesIndexing}
              serverFolders={libraryFolders}
              serverTreeWidth={serverTreeWidth}
              serverNavidromeView={serverNavidromeView}
              loadMore={() => {
                if (filesCursor && !filesLoadingMore) {
                  void loadLibraryFiles({ cursor: filesCursor });
                }
              }}
              onServerFilterChange={(filters) => {
                const queryChanged =
                  filters.query !== libraryFiltersRef.current.query;
                libraryFiltersRef.current = filters;
                if (libraryFilterTimerRef.current) {
                  clearTimeout(libraryFilterTimerRef.current);
                  libraryFilterTimerRef.current = null;
                }
                if (queryChanged) {
                  libraryFilterTimerRef.current = setTimeout(() => {
                    void loadLibraryFiles({ cursor: null, filters });
                  }, 250);
                } else {
                  void loadLibraryFiles({ cursor: null, filters });
                }
              }}
              onNotice={setNotice}
              refresh={async () => {
                await loadLibraryFiles({ cursor: null });
              }}
              rescan={() => refreshLibraryFiles()}
              rescanning={filesRefreshing}
              play={(track, context) => void play(track, context)}
              playAll={(items) => void playCollection(items)}
              queue={(items) => void addToPlaylist(items)}
              savePlaylist={openAddToPlaylistModal}
              remove={confirmFileDeletion}
              remoteDeleted={(ids) => {
                removeDeletedTracks(new Set(ids));
                setPlaylistRefresh((value) => value + 1);
                void loadLibraryFiles({ cursor: null });
              }}
              changed={(file) => {
                setFiles((previous) =>
                  previous.map((item) =>
                    item.path === file.path ? file : item,
                  ),
                );
                if (file.track) {
                  const updated = file.track;
                  setPlaylist((previous) =>
                    previous.map((track) =>
                      track.id === updated.id ? updated : track,
                    ),
                  );
                  setFavorites((previous) =>
                    previous.map((track) =>
                      track.id === updated.id ? updated : track,
                    ),
                  );
                  setCurrent((previous) =>
                    previous?.id === updated.id ? updated : previous,
                  );
                }
              }}
            />
          )}
          {view === "settings" && config && (
            <SettingsWorkspace
              sources={sources}
              saved={load}
              tab={settingsTab}
              setTab={setSettingsTab}
              updateInfo={updateInfo}
              checkingUpdate={checkingUpdate}
              updateError={updateError}
              onCheckUpdate={checkSystemUpdate}
              appearance={appearanceCtrl}
              hasUpdate={hasActiveUpdate}
              preloadMode={preloadMode}
              preloadSizeMb={preloadSizeMb}
              preloadPercent={preloadPercent}
              onChangePreloadPrefs={updatePlayerPrefs}
              continueListeningPrefs={continueListeningPrefs}
              continueListeningCount={continueListening.length}
              onChangeContinueListeningPrefs={updatePlayerPrefs}
              onClearAllContinueListening={confirmClearAllContinueListening}
            />
          )}
          {view === "logs" && <RuntimeLogs active={!loginRequired} />}
          {view === "daily" && !loginRequired && (
            <DailyRecommend
              authenticated={!loginRequired}
              current={current}
              playing={playing}
              favIds={favIds}
              favorites={favorites}
              jobs={jobs}
              sourceName={(id) => sourceLabel(id)}
              onPlay={(track, context) => void play(track, context)}
              onPlayAll={(items) => void playCollection(items)}
              onQueueAll={(items) => void addToPlaylist(items)}
              onPlayNext={(track) => void playNextInQueue(track)}
              onFavorite={(track) => void favorite(track)}
              onAddToPlaylist={(items) => openAddToPlaylistModal(items)}
              onDownload={(items) => void chooseDownload(items)}
              onOpenSettings={(tab) => openSettings(tab)}
              onNotice={setNotice}
            />
          )}
          {view === "assistant" && !loginRequired && (
            <AIAssistant
              openSettings={() => openSettings("ai")}
              changed={load}
              navigate={(target) => {
                if (target === "organize" || target === "library-jobs") {
                  setLibraryTab("jobs");
                  setView("files");
                } else {
                  setView(target);
                }
              }}
              play={(track) => void play(track)}
              download={(track) => void chooseDownload([track])}
              contextTracks={assistantTracks}
              clearContext={() => setAssistantTracks([])}
              jobs={jobs}
              playlists={savedPlaylists}
            />
          )}
          <PlayerDock
            view={view}
            current={current}
            firstQueuedTrack={playlist[0] ?? null}
            playing={playing}
            loadingPlay={loadingPlay}
            duration={duration}
            shuffle={shuffle}
            repeat={repeat}
            isFavorite={Boolean(current && favIds.has(current.id))}
            ambientGlow={appearanceCtrl.appearance.ambientGlow}
            volume={volume}
            volumeControl={volumeControl}
            playbackRate={playbackRate}
            onChangePlaybackRate={(next) =>
              updatePlayerPrefs({ playbackRate: next })
            }
            lines={lines}
            lyricText={lyricText}
            follow={follow}
            largeLyrics={largeLyrics}
            lyricsFontSize={lyricsFontSize}
            lyricsActiveColor={lyricsActiveColor}
            lyricsInactiveOpacity={lyricsInactiveOpacity}
            lyricsAlign={lyricsAlign}
            lyricsOffsetMs={lyricsOffsetMs}
            playbackLabel={playbackLabel}
            drawerOpen={drawerOpen}
            drawerTab={drawerTab}
            playlistCount={playlist.length}
            queueManaging={queueManaging}
            queueSaving={queueSaving}
            queueListContent={renderQueueList(false)}
            onSetViewPlayer={() => setView("player")}
            onPlayFirstQueued={() =>
              playlist[0] && void play(playlist[0], playlist, true)
            }
            onTogglePlay={() => void toggle()}
            onSeek={seek}
            onStep={step}
            onToggleShuffle={() => updatePlayerPrefs({ shuffle: !shuffle })}
            onToggleRepeat={() => updatePlayerPrefs({ repeat: !repeat })}
            onFavorite={() => current && void favorite(current)}
            onDownload={() => current && void chooseDownload([current])}
            onAddToPlaylist={() => current && openAddToPlaylistModal([current])}
            onToggleFollow={() => updatePlayerPrefs({ follow: !follow })}
            onToggleLargeLyrics={() =>
              updatePlayerPrefs({ largeLyrics: !largeLyrics })
            }
            onToggleDrawer={(open) =>
              setDrawerOpen((prev) =>
                typeof open === "boolean" ? open : !prev,
              )
            }
            onSelectDrawerTab={setDrawerTab}
            onToggleQueueManaging={toggleQueueManaging}
            onOpenQueueModal={() => setShowPlaylist(true)}
          />
        </main>
      </div>
      {notice &&
        (() => {
          const toastTone = inferToastTone(notice);
          const ToastIcon =
            toastTone === "success"
              ? CheckCircle2
              : toastTone === "warning"
                ? AlertTriangle
                : toastTone === "error"
                  ? CircleAlert
                  : Info;
          return (
            <div
              id="toast"
              className={`app-toast is-${toastTone}`}
              role={toastTone === "error" ? "alert" : "status"}
              onMouseEnter={() => setToastPaused(true)}
              onMouseLeave={() => setToastPaused(false)}
              onFocus={() => setToastPaused(true)}
              onBlur={(event) => {
                if (!event.currentTarget.contains(event.relatedTarget)) {
                  setToastPaused(false);
                }
              }}
            >
              <span className="app-toast-icon" aria-hidden="true">
                <ToastIcon />
              </span>
              <span className="app-toast-text">{notice}</span>
              <button
                type="button"
                className="app-toast-close"
                aria-label="关闭提示"
                onClick={() => setNotice("")}
              >
                <X />
              </button>
            </div>
          );
        })()}
      {confirmation && (
        <ConfirmDialog
          title={confirmation.title}
          description={
            confirmation.downloadDeleteFileCount &&
            confirmation.downloadDeleteFileCount > 0 &&
            deleteDownloadFiles
              ? confirmation.deleteFilesDescription || confirmation.description
              : confirmation.description
          }
          detail={
            confirmation.downloadDeleteFileCount &&
            confirmation.downloadDeleteFileCount > 0 ? (
              <div
                className={`confirm-dialog-option${deleteDownloadFiles ? " is-danger" : ""}`}
              >
                <label className="confirm-dialog-check">
                  <input
                    type="checkbox"
                    checked={deleteDownloadFiles}
                    disabled={managing}
                    onChange={(event) =>
                      setDeleteDownloadFilesSynced(event.target.checked)
                    }
                  />
                  <span>
                    {`同时删除已下载的本地音频文件（共 ${confirmation.downloadDeleteFileCount} 个，删除后无法恢复）`}
                  </span>
                </label>
                {deleteDownloadFiles && (
                  <p className="confirm-dialog-option-warn" role="status">
                    已勾选：确认后将从本地磁盘永久移除对应音频文件，且无法恢复。
                  </p>
                )}
              </div>
            ) : undefined
          }
          error={managementError}
          confirmLabel="确认操作"
          busy={managing}
          tone="danger"
          onCancel={() => {
            setDeleteDownloadFilesSynced(false);
            setConfirmation(null);
          }}
          onConfirm={() => void confirmation.run()}
        />
      )}
      {qualityTracks && (
        <Modal
          title={qualityTracks.length > 1 ? "批量选择下载音质" : "选择下载音质"}
          close={() => setQualityTracks(null)}
        >
          <div className="quality-list">
            {qualityTracks.map((track) => (
              <fieldset key={track.id}>
                <legend>
                  {track.title} · {track.artist}
                </legend>
                {track.qualities.length ? (
                  track.qualities.map((q) => {
                    const friendly = formatFriendlyQuality(q, track);
                    return (
                      <label className="version-option" key={q.id}>
                        <input
                          type="radio"
                          name={track.id}
                          value={q.id}
                          checked={qualities[track.id] === q.id}
                          onChange={() =>
                            setQualities((previous) => ({
                              ...previous,
                              [track.id]: q.id,
                            }))
                          }
                        />
                        <span className="version-option-main">
                          <span className="version-option-title">
                            {friendly.title}
                          </span>
                          {friendly.bitrateText && (
                            <span className="version-option-bitrate">
                              {friendly.bitrateText}
                            </span>
                          )}
                          {friendly.badges.map((badge) => (
                            <small
                              key={badge}
                              className={`version-option-badge ${
                                badge === "仅试听片段"
                                  ? "is-preview"
                                  : "is-login"
                              }`}
                            >
                              {badge}
                            </small>
                          ))}
                        </span>
                        <span
                          className={`version-option-size ${
                            friendly.sizeText ? "" : "is-unknown"
                          }`}
                        >
                          {friendly.sizeText || "—"}
                        </span>
                      </label>
                    );
                  })
                ) : (
                  <p>音源未提供音质信息，请选择其他曲目或音源。</p>
                )}
              </fieldset>
            ))}
          </div>
          <div className="dialog-actions">
            <button onClick={() => setQualityTracks(null)}>取消</button>
            <button
              className="primary"
              disabled={busy || qualityTracks.some((t) => !qualities[t.id])}
              onClick={() => void download()}
            >
              {busy ? "正在加入…" : "加入下载队列"}
            </button>
          </div>
        </Modal>
      )}
      {batchDownload && (
        <Modal
          title={batchDownload.title}
          close={batchDownload.submitting ? undefined : closeBatchDownload}
        >
          <div className="batch-download-modal">
            {batchDownload.loading ? (
              <>
                <div className="batch-download-progress" role="status">
                  <div className="batch-download-progress-head">
                    <strong>正在加载分集目录…</strong>
                    <span>
                      第 {batchDownload.loadedPages} 页 · 已获取{" "}
                      {batchDownload.loadedCount}
                      {batchDownload.totalEpisodes > 0
                        ? ` / ${batchDownload.totalEpisodes}`
                        : ""}{" "}
                      集
                    </span>
                  </div>
                  <div
                    className="batch-download-progress-bar"
                    aria-hidden="true"
                  >
                    <span
                      style={{
                        width:
                          batchDownload.totalEpisodes > 0
                            ? `${Math.min(100, Math.round((batchDownload.loadedCount / batchDownload.totalEpisodes) * 100))}%`
                            : "35%",
                      }}
                    />
                  </div>
                </div>
                <div className="dialog-actions">
                  <button
                    type="button"
                    className="secondary"
                    onClick={closeBatchDownload}
                  >
                    取消
                  </button>
                </div>
              </>
            ) : (
              <>
                <div className="batch-download-summary">
                  <span>
                    {batchDownload.isAudiobook
                      ? `书名：${batchDownload.bookTitle || batchDownload.parentTrack?.title || "有声书"}`
                      : `已选择 ${batchDownload.items.length} 首曲目`}
                  </span>
                  <small>
                    {batchDownload.isAudiobook
                      ? batchFreeStats && batchFreeStats.paidCount > 0
                        ? `共 ${batchDownload.items.length} 集（可免登录下载 ${batchFreeStats.freeCount} 集 · 付费 ${batchFreeStats.paidCount} 集）· 下载时自动按策略解析`
                        : `共 ${batchDownload.items.length} 集可用 · 下载时自动按策略解析`
                      : "跳过逐首预探测，直接按策略解析入队"}
                  </small>
                </div>
                <div className="batch-download-section">
                  <span className="batch-download-section-label">
                    下载音质策略
                  </span>
                  <div className="batch-policy-list">
                    <label
                      className={`version-option batch-policy-option ${batchDownload.preferredQuality === "highest" ? "is-active" : ""}`}
                    >
                      <input
                        type="radio"
                        name="batch-quality-policy"
                        value="highest"
                        checked={batchDownload.preferredQuality === "highest"}
                        disabled={batchDownload.submitting}
                        onChange={() =>
                          setBatchDownload((prev) =>
                            prev
                              ? { ...prev, preferredQuality: "highest" }
                              : null,
                          )
                        }
                      />
                      <span className="version-option-main">
                        <span className="version-option-title">
                          最高可用音质
                        </span>
                        <span className="batch-policy-desc">
                          优先选择无损或当前音源支持的最高码率流
                        </span>
                      </span>
                    </label>
                    <label
                      className={`version-option batch-policy-option ${batchDownload.preferredQuality === "standard" ? "is-active" : ""}`}
                    >
                      <input
                        type="radio"
                        name="batch-quality-policy"
                        value="standard"
                        checked={batchDownload.preferredQuality === "standard"}
                        disabled={batchDownload.submitting}
                        onChange={() =>
                          setBatchDownload((prev) =>
                            prev
                              ? { ...prev, preferredQuality: "standard" }
                              : null,
                          )
                        }
                      />
                      <span className="version-option-main">
                        <span className="version-option-title">
                          标准音质（节省空间）
                        </span>
                        <span className="batch-policy-desc">
                          优先选择 128–192 kbps 压缩音频，适合有声书长时离线收听
                        </span>
                      </span>
                    </label>
                  </div>
                </div>
                {batchDownload.isAudiobook &&
                  batchDownload.items.length > 0 && (
                    <div className="batch-range-row">
                      <span>下载集数范围：第</span>
                      <input
                        type="number"
                        min={1}
                        step={1}
                        inputMode="numeric"
                        aria-label="下载起始集数"
                        value={batchDownload.rangeStart}
                        disabled={batchDownload.submitting}
                        onChange={(e) =>
                          setBatchDownload((prev) =>
                            prev
                              ? { ...prev, rangeStart: e.target.value }
                              : null,
                          )
                        }
                      />
                      <span>至</span>
                      <input
                        type="number"
                        min={1}
                        step={1}
                        inputMode="numeric"
                        aria-label="下载结束集数"
                        value={batchDownload.rangeEnd}
                        disabled={batchDownload.submitting}
                        onChange={(e) =>
                          setBatchDownload((prev) =>
                            prev ? { ...prev, rangeEnd: e.target.value } : null,
                          )
                        }
                      />
                      <span>集</span>
                      <span className="batch-range-matched">
                        {paidSkippedInRange.length > 0
                          ? `可下载 ${freeMatchedItems.length} 集（已拦截 ${paidSkippedInRange.length} 集）`
                          : `已匹配 ${freeMatchedItems.length} 集`}
                      </span>
                    </div>
                  )}
                {batchDownload.isAudiobook &&
                  batchDownload.items.length > 0 &&
                  batchFreeStats &&
                  (batchFreeStats.freeCount === 0 ? (
                    <p className="batch-pay-notice is-blocked" role="status">
                      整部共 {batchDownload.items.length}{" "}
                      集均需对应音源的付费或登录权限，暂无可免登录下载的免费章节；请先在插件设置中配置有效凭证，或返回分集列表在线试听。
                    </p>
                  ) : paidSkippedInRange.length > 0 ? (
                    <p className="batch-pay-notice" role="status">
                      当前区间内可免登录下载 {freeMatchedItems.length}{" "}
                      集（已自动拦截 {paidSkippedInRange.length}{" "}
                      集付费/需登录章节，不会加入失败队列）
                    </p>
                  ) : batchFreeStats.paidCount > 0 ? (
                    <p className="batch-pay-notice" role="status">
                      全书共 {batchDownload.items.length} 集，其中{" "}
                      {batchFreeStats.freeCount} 集可免登录下载（已自动定位至第{" "}
                      {batchFreeStats.start}–{batchFreeStats.end} 集），另有{" "}
                      {batchFreeStats.paidCount}{" "}
                      集付费/需登录章节不会加入失败队列。
                    </p>
                  ) : null)}
                <div className="batch-toggles">
                  <label className="batch-toggle-item">
                    <input
                      type="checkbox"
                      checked={batchDownload.audiobookLayout}
                      disabled={batchDownload.submitting}
                      onChange={(e) =>
                        setBatchDownload((prev) =>
                          prev
                            ? { ...prev, audiobookLayout: e.target.checked }
                            : null,
                        )
                      }
                    />
                    <span>
                      按书名分目录并编号保存（书名/001 - 章节名）
                      <span className="batch-toggle-sub">
                        目录：{batchDownload.bookTitle || "未命名有声书"}
                      </span>
                    </span>
                  </label>
                  <label className="batch-toggle-item">
                    <input
                      type="checkbox"
                      checked={batchDownload.skipAutoOrganize}
                      disabled={batchDownload.submitting}
                      onChange={(e) =>
                        setBatchDownload((prev) =>
                          prev
                            ? { ...prev, skipAutoOrganize: e.target.checked }
                            : null,
                        )
                      }
                    />
                    <span>
                      跳过音乐自动刮削/整理
                      <span className="batch-toggle-sub">
                        避免有声书或大批量任务触发音乐库刮削流程
                      </span>
                    </span>
                  </label>
                </div>
                {batchDownload.error && (
                  <p className="batch-download-error" role="alert">
                    {batchDownload.error}
                  </p>
                )}
                <div className="dialog-actions">
                  <button
                    type="button"
                    className="secondary"
                    disabled={batchDownload.submitting}
                    onClick={closeBatchDownload}
                  >
                    取消
                  </button>
                  {batchDownload.items.length > 0 ? (
                    <button
                      type="button"
                      className="primary"
                      disabled={
                        batchDownload.submitting ||
                        (batchDownload.isAudiobook
                          ? !freeMatchedItems.length
                          : !freeBatchItems.length)
                      }
                      onClick={() => void submitBatchDownload()}
                    >
                      {batchDownload.submitting
                        ? `正在加入 (${batchDownload.submitDone}/${batchDownload.submitTotal})…`
                        : `加入下载队列（${batchDownload.isAudiobook ? freeMatchedItems.length : freeBatchItems.length}）`}
                    </button>
                  ) : (
                    batchDownload.parentTrack && (
                      <button
                        type="button"
                        className="primary"
                        onClick={() =>
                          void startWholeBookDownload(
                            batchDownload.parentTrack!,
                          )
                        }
                      >
                        重新加载分集
                      </button>
                    )
                  )}
                </div>
              </>
            )}
          </div>
        </Modal>
      )}
      {showPlaylist && (
        <Modal title="播放列表" close={() => setShowPlaylist(false)}>
          {renderQueueList(true)}
        </Modal>
      )}
      {playlistModalTracks && (
        <Modal
          title={playlistModalTracks.length ? "加入歌单" : "新建歌单"}
          close={busy ? undefined : () => setPlaylistModalTracks(null)}
        >
          {playlistModalTracks.length > 0 && (
            <p>已选 {playlistModalTracks.length} 首曲目。</p>
          )}
          <div className="playlist-picker-list">
            {!!playlistModalTracks.length &&
              savedPlaylists.map((list) => (
                <label className="version-option" key={list.id}>
                  <input
                    type="radio"
                    name="target-playlist"
                    value={list.id}
                    checked={targetPlaylistId === list.id}
                    onChange={() => setTargetPlaylistId(list.id)}
                  />
                  <span>
                    {list.name}
                    <small>{list.track_count} 首曲目</small>
                  </span>
                </label>
              ))}
            <label className="version-option">
              <input
                type="radio"
                name="target-playlist"
                value="new"
                checked={targetPlaylistId === "new"}
                onChange={() => setTargetPlaylistId("new")}
              />
              <span>新建歌单</span>
            </label>
            {playlistModalTracks.every(
              (track) => track.source === "navidrome",
            ) && (
              <>
                {!!playlistModalTracks.length &&
                  remotePlaylists
                    .filter((list) => !list.read_only)
                    .map((list) => (
                      <label className="version-option" key={list.id}>
                        <input
                          type="radio"
                          name="target-playlist"
                          value={list.id}
                          checked={targetPlaylistId === list.id}
                          onChange={() => setTargetPlaylistId(list.id)}
                        />
                        <span>
                          {list.name}
                          <small>Navidrome · {list.track_count} 首曲目</small>
                        </span>
                      </label>
                    ))}
                <label className="version-option">
                  <input
                    type="radio"
                    name="target-playlist"
                    value="new-navidrome"
                    checked={targetPlaylistId === "new-navidrome"}
                    onChange={() => setTargetPlaylistId("new-navidrome")}
                  />
                  <span>新建 Navidrome 歌单</span>
                </label>
              </>
            )}
          </div>
          {(targetPlaylistId === "new" ||
            targetPlaylistId === "new-navidrome") && (
            <label className="playlist-new-field">
              <span>新歌单名称</span>
              <input
                aria-label="新歌单名称"
                placeholder="例如：清晨纯音、通勤歌单"
                maxLength={100}
                value={newPlaylistName}
                onChange={(e) => setNewPlaylistName(e.target.value)}
                autoFocus
              />
            </label>
          )}
          <div className="dialog-actions">
            <button
              type="button"
              disabled={busy}
              onClick={() => setPlaylistModalTracks(null)}
            >
              取消
            </button>
            <button
              type="button"
              className="primary"
              disabled={
                busy ||
                ((targetPlaylistId === "new" ||
                  targetPlaylistId === "new-navidrome") &&
                  !newPlaylistName.trim())
              }
              onClick={() => void submitAddToSavedPlaylist()}
            >
              {busy
                ? "正在保存…"
                : playlistModalTracks.length
                  ? "确定加入"
                  : "创建歌单"}
            </button>
          </div>
        </Modal>
      )}
      {showQuickSources && (
        <QuickSourceModal
          sources={sources}
          fallbackSelectedKeys={enabledSearchSources.map((s) =>
            sourceEngineKey(s),
          )}
          onClose={() => setShowQuickSources(false)}
          onOpenFullSettings={() => {
            setShowQuickSources(false);
            openSettings("engine");
          }}
          onSaved={async (count) => {
            const cfg = await api<Config>("/config");
            setConfig(cfg);
            setShowQuickSources(false);
            setNotice(`已更新搜索音源（${count} 个）`);
          }}
        />
      )}
      {loginRequired && (
        <Modal
          title="登录音乐库"
          className="login-dialog"
          heading={
            <header className="login-header">
              <div className="login-brand">
                <AudioLines aria-hidden="true" />
                <span>MeloKeep</span>
              </div>
              <h2>登录音乐库</h2>
            </header>
          }
        >
          <form
            className="login-form"
            aria-busy={loginBusy}
            onSubmit={async (e) => {
              e.preventDefault();
              if (loginBusy) return;
              setLoginBusy(true);
              setLoginError("");
              try {
                await api("/auth/login", "POST", {
                  username: loginUser,
                  password: loginPass,
                });
                setAuthEnabled(true);
                loginRequiredRef.current = false;
                setLoginRequired(false);
                setLoginPass("");
                setShowLoginPassword(false);
                await load().catch(fail);
              } catch (error) {
                setLoginError(
                  error instanceof Error ? error.message : String(error),
                );
              } finally {
                setLoginBusy(false);
              }
            }}
          >
            <div className="login-field">
              <label htmlFor="login-username">用户名</label>
              <input
                id="login-username"
                className="login-input"
                autoFocus
                autoComplete="username"
                autoCapitalize="none"
                spellCheck={false}
                placeholder="输入用户名"
                value={loginUser}
                disabled={loginBusy}
                aria-invalid={!!loginError}
                aria-describedby={loginError ? "login-error" : undefined}
                onChange={(e) => {
                  setLoginUser(e.target.value);
                  setLoginError("");
                }}
                required
              />
            </div>
            <div className="login-field">
              <label htmlFor="login-password">密码</label>
              <div className="login-password">
                <input
                  id="login-password"
                  className="login-input"
                  autoComplete="current-password"
                  type={showLoginPassword ? "text" : "password"}
                  placeholder="输入密码"
                  value={loginPass}
                  disabled={loginBusy}
                  aria-invalid={!!loginError}
                  aria-describedby={loginError ? "login-error" : undefined}
                  onChange={(e) => {
                    setLoginPass(e.target.value);
                    setLoginError("");
                  }}
                  required
                />
                <button
                  type="button"
                  className="login-reveal"
                  aria-label={showLoginPassword ? "隐藏密码" : "显示密码"}
                  aria-pressed={showLoginPassword}
                  aria-controls="login-password"
                  disabled={loginBusy}
                  onClick={() => setShowLoginPassword(!showLoginPassword)}
                >
                  {showLoginPassword ? (
                    <EyeOff aria-hidden="true" />
                  ) : (
                    <Eye aria-hidden="true" />
                  )}
                </button>
              </div>
            </div>
            {loginError && (
              <p className="login-error" id="login-error" role="alert">
                <CircleAlert aria-hidden="true" />
                <span>{loginError}</span>
              </p>
            )}
            <button
              className="primary login-submit"
              type="submit"
              disabled={loginBusy}
            >
              {loginBusy ? "正在登录…" : "登录"}
            </button>
          </form>
        </Modal>
      )}
    </>
  );
}
