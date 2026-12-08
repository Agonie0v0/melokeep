import { History, Play, Settings2, Trash2, X } from "lucide-react";
import { Cover } from "./components";
import {
  RESUME_MIN_DURATION_OPTIONS,
  formatProgressClock,
  formatRemainingClock,
  formatResumeMinDurationLabel,
  resolveProgressCoverUrl,
  sanitizeResumeMinDurationSec,
  type PlaybackProgressItem,
} from "./playback-progress";

export interface ContinueListeningBarProps {
  items: PlaybackProgressItem[];
  resumeMinDurationSec: number;
  onResume: (item: PlaybackProgressItem) => void;
  onDismiss: (item: PlaybackProgressItem) => void;
  onChangeResumeMinDurationSec: (seconds: number) => void;
  onClearAll?: () => void;
  onOpenSettings?: () => void;
  compact?: boolean;
}

export function ContinueListeningBar({
  items,
  resumeMinDurationSec,
  onResume,
  onDismiss,
  onChangeResumeMinDurationSec,
  onClearAll,
  onOpenSettings,
  compact = false,
}: ContinueListeningBarProps) {
  if (!items.length) return null;

  const cleanThreshold = sanitizeResumeMinDurationSec(resumeMinDurationSec);
  const thresholdOptions: number[] = RESUME_MIN_DURATION_OPTIONS.includes(
    cleanThreshold as (typeof RESUME_MIN_DURATION_OPTIONS)[number],
  )
    ? [...RESUME_MIN_DURATION_OPTIONS]
    : [...RESUME_MIN_DURATION_OPTIONS, cleanThreshold];

  return (
    <section
      className={`continue-listening-bar${compact ? " is-compact" : ""}`}
      aria-label="继续收听"
    >
      <div className="continue-listening-head">
        <div className="continue-listening-heading">
          <History className="continue-listening-icon" aria-hidden="true" />
          <h3 className="continue-listening-title">继续收听</h3>
          <span className="continue-listening-count">{items.length}</span>
        </div>
        <div className="continue-listening-actions">
          <label className="continue-listening-threshold">
            <span className="continue-listening-threshold-label">时长门槛</span>
            <select
              aria-label="继续收听时长门槛"
              value={cleanThreshold}
              onChange={(e) =>
                onChangeResumeMinDurationSec(Number(e.target.value))
              }
            >
              {thresholdOptions.map((sec) => (
                <option key={sec} value={sec}>
                  {formatResumeMinDurationLabel(sec)}
                </option>
              ))}
            </select>
          </label>
          {onClearAll && (
            <button
              type="button"
              className="continue-listening-action-btn is-danger"
              aria-label="清空全部继续收听记录"
              title="清空全部继续收听记录"
              onClick={onClearAll}
            >
              <Trash2 aria-hidden="true" />
              <span>清空</span>
            </button>
          )}
          {onOpenSettings && (
            <button
              type="button"
              className="continue-listening-action-btn"
              aria-label="打开继续收听设置"
              title="继续收听与断点续播设置"
              onClick={onOpenSettings}
            >
              <Settings2 aria-hidden="true" />
              <span>设置</span>
            </button>
          )}
        </div>
      </div>

      <div className="continue-listening-list" role="list">
        {items.map((item) => {
          const posClock = formatProgressClock(item.position_ms);
          const durClock =
            item.duration_ms > 0 ? formatProgressClock(item.duration_ms) : "";
          const remaining = formatRemainingClock(
            item.position_ms,
            item.duration_ms,
          );
          const pct =
            item.duration_ms > 0
              ? Math.min(
                  100,
                  Math.max(0, (item.position_ms / item.duration_ms) * 100),
                )
              : 0;
          const subtitle =
            [item.artist, item.album].filter(Boolean).join(" · ") || "未知歌手";

          return (
            <div
              key={item.track_key || item.track_id}
              className="continue-listening-card"
              role="listitem"
            >
              <button
                type="button"
                className="continue-listening-card-main"
                aria-label={`继续收听 ${item.title || "未知曲目"}`}
                title={`继续收听：${item.title || "未知曲目"}${item.artist ? ` - ${item.artist}` : ""}（${durClock ? `${posClock} / ${durClock}` : posClock}）`}
                onClick={() => onResume(item)}
              >
                <div className="continue-listening-card-top">
                  <div className="continue-listening-cover-wrap">
                    <Cover
                      track={{
                        cover: resolveProgressCoverUrl(item),
                        title: item.title,
                      }}
                    />
                    <span
                      className="continue-listening-cover-play"
                      aria-hidden="true"
                    >
                      <Play />
                    </span>
                  </div>
                  <div className="continue-listening-card-meta">
                    <strong className="continue-listening-card-title">
                      {item.title || "未知曲目"}
                    </strong>
                    <span className="continue-listening-card-sub">
                      {subtitle}
                    </span>
                  </div>
                </div>
                <div className="continue-listening-card-foot">
                  <div className="continue-listening-times">
                    <span className="continue-listening-clock">
                      {durClock ? `${posClock} / ${durClock}` : posClock}
                    </span>
                    {remaining && (
                      <span className="continue-listening-remaining">
                        剩 {remaining}
                      </span>
                    )}
                  </div>
                  <div
                    className="continue-listening-progress-track"
                    aria-hidden="true"
                  >
                    <div
                      className="continue-listening-progress-fill"
                      style={{ width: `${pct}%` }}
                    />
                  </div>
                </div>
              </button>
              <button
                type="button"
                className="continue-listening-dismiss"
                aria-label={`移除继续收听记录 ${item.title || "未知曲目"}`}
                title="移除记录"
                onClick={(e) => {
                  e.stopPropagation();
                  onDismiss(item);
                }}
              >
                <X aria-hidden="true" />
              </button>
            </div>
          );
        })}
      </div>
    </section>
  );
}
