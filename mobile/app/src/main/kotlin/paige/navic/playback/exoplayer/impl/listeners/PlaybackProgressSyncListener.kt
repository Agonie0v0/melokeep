package paige.navic.playback.exoplayer.impl.listeners

import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import io.github.agonie0v0.melokeep.shared.MeloKeepApiClient
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressController
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressPolicy
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressUpsertRequest
import io.github.agonie0v0.melokeep.shared.MeloSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import paige.navic.domain.manager.ui.SnackBarManager
import kotlin.math.abs

class PlaybackProgressSyncListener(
	private val player: Player,
	private val apiClient: MeloKeepApiClient,
	private val settingsStore: MeloSettingsStore,
	private val progressController: MeloPlaybackProgressController,
	private val snackBarManager: SnackBarManager,
) : Player.Listener {

	private data class SyncTrackDescriptor(
		val mediaId: String,
		val trackId: String,
		val source: String,
		val sourceId: String?,
		val title: String,
		val artist: String,
		val album: String,
		val cover: String?,
		val metadataDurationMs: Long,
	)

	// 所有 player 访问均约束在主线程，网络 IO 通过 withContext(Dispatchers.IO) 执行
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

	private var activeDesc: SyncTrackDescriptor? = null
	private var activeGeneration: Long = 0L
	private var lastKnownPositionMs: Long = 0L
	private var lastKnownDurationMs: Long = 0L
	private var lastReportedMs: Long = -1L
	private var lastSyncedUpdatedAt: Long = 0L
	private var lastPausedElapsedMs: Long = 0L
	private var lastRemoteCheckElapsedMs: Long = 0L
	private var manualSeekInCurrent: Boolean = false
	private var isInternalAutoSeeking: Boolean = false
	private var pendingInternalSeekTargetMs: Long = -1L
	private var pendingInternalSeekUntilElapsedMs: Long = 0L
	private var completedCurrent: Boolean = false

	private var lookupJob: Job? = null
	private var resumeCheckJob: Job? = null
	private var throttleLoopJob: Job? = null
	private var positionSnapshotJob: Job? = null
	private var seekDebounceJob: Job? = null

	init {
		player.addListener(this)
		player.currentMediaItem?.let { initialItem ->
			activeDesc = extractDescriptor(initialItem)
			lastKnownPositionMs = player.currentPosition.coerceAtLeast(0L)
			lastKnownDurationMs = activeDesc?.let { resolveDurationMs(it) } ?: 0L
			if (player.isPlaying) {
				startActiveLoops()
			}
		}
	}

	override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
		val prevDesc = activeDesc
		val prevPos = lastKnownPositionMs
		val prevDur = lastKnownDurationMs
		val prevCompleted = completedCurrent

		cancelActiveJobs()

		if (prevDesc != null && !prevCompleted && isAuthenticated()) {
			val autoFinished = (
				reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
					reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
				) && prevDur > 0L && MeloPlaybackProgressPolicy.shouldMarkCompleted(prevPos, prevDur)

			if (autoFinished) {
				launchSave(
					desc = prevDesc,
					positionMs = 0L,
					durationMs = prevDur,
					completedOverride = true,
					refreshListAfter = true,
				)
			} else if (MeloPlaybackProgressPolicy.shouldReportProgress(prevPos, lastReportedMs, force = true)) {
				launchSave(
					desc = prevDesc,
					positionMs = prevPos,
					durationMs = prevDur,
					completedOverride = null,
					refreshListAfter = true,
				)
			}
		}

		activeGeneration += 1L
		val generation = activeGeneration
		val nextDesc = extractDescriptor(mediaItem)
		activeDesc = nextDesc
		lastKnownPositionMs = player.currentPosition.coerceAtLeast(0L)
		lastKnownDurationMs = nextDesc?.let { resolveDurationMs(it) } ?: 0L
		lastReportedMs = -1L
		lastSyncedUpdatedAt = 0L
		lastPausedElapsedMs = 0L
		lastRemoteCheckElapsedMs = 0L
		manualSeekInCurrent = false
		completedCurrent = false
		pendingInternalSeekTargetMs = -1L
		pendingInternalSeekUntilElapsedMs = 0L

		if (nextDesc == null || !isAuthenticated()) return

		if (player.isPlaying) {
			startActiveLoops()
		}

		if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
			startInitialLookup(nextDesc, generation)
		}
	}

	override fun onIsPlayingChanged(isPlaying: Boolean) {
		val desc = activeDesc ?: return
		if (!isAuthenticated()) return

		if (isPlaying) {
			lastKnownPositionMs = player.currentPosition.coerceAtLeast(0L)
			lastKnownDurationMs = resolveDurationMs(desc)
			startActiveLoops()

			val nowElapsed = SystemClock.elapsedRealtime()
			val resumedAfterPause = lastPausedElapsedMs > 0L &&
				nowElapsed - lastRemoteCheckElapsedMs >= RESUME_CHECK_COOLDOWN_MS
			if (resumedAfterPause && lookupJob?.isActive != true) {
				lastRemoteCheckElapsedMs = nowElapsed
				checkRemoteAdvanceOnResume(desc, activeGeneration)
			}
		} else {
			throttleLoopJob?.cancel()
			throttleLoopJob = null
			positionSnapshotJob?.cancel()
			positionSnapshotJob = null
			lastPausedElapsedMs = SystemClock.elapsedRealtime()

			val pos = player.currentPosition.coerceAtLeast(0L)
			val dur = resolveDurationMs(desc)
			lastKnownPositionMs = pos
			lastKnownDurationMs = dur

			if (player.playbackState != Player.STATE_ENDED &&
				!completedCurrent &&
				MeloPlaybackProgressPolicy.shouldReportProgress(pos, lastReportedMs, force = true)
			) {
				val isDone = MeloPlaybackProgressPolicy.shouldMarkCompleted(pos, dur)
				if (isDone) completedCurrent = true
				lastReportedMs = pos
				launchSave(
					desc = desc,
					positionMs = if (isDone) 0L else pos,
					durationMs = dur,
					completedOverride = if (isDone) true else null,
					refreshListAfter = true,
				)
			}
		}
	}

	override fun onPositionDiscontinuity(
		oldPosition: Player.PositionInfo,
		newPosition: Player.PositionInfo,
		reason: Int,
	) {
		val current = activeDesc
		if (current != null &&
			oldPosition.mediaItem?.mediaId == current.mediaId &&
			newPosition.mediaItem?.mediaId != current.mediaId &&
			oldPosition.positionMs > 0L &&
			!completedCurrent
		) {
			lastKnownPositionMs = oldPosition.positionMs.coerceAtLeast(0L)
		}

		if (reason != Player.DISCONTINUITY_REASON_SEEK) return

		if (isInternalAutoSeeking) {
			isInternalAutoSeeking = false
			pendingInternalSeekTargetMs = -1L
			pendingInternalSeekUntilElapsedMs = 0L
			lastKnownPositionMs = newPosition.positionMs.coerceAtLeast(0L)
			return
		}

		val nowElapsed = SystemClock.elapsedRealtime()
		if (pendingInternalSeekTargetMs >= 0L &&
			nowElapsed <= pendingInternalSeekUntilElapsedMs &&
			abs(newPosition.positionMs - pendingInternalSeekTargetMs) <= 1_500L
		) {
			pendingInternalSeekTargetMs = -1L
			pendingInternalSeekUntilElapsedMs = 0L
			lastKnownPositionMs = newPosition.positionMs.coerceAtLeast(0L)
			return
		}

		// 避免冷启动恢复播放列表在 prepare() 前从本地 DataStore seekTo 误判为手动拖动
		if (player.playbackState == Player.STATE_IDLE && !player.playWhenReady) {
			lastKnownPositionMs = newPosition.positionMs.coerceAtLeast(0L)
			return
		}

		if (current == null || newPosition.mediaItem?.mediaId != current.mediaId) return

		manualSeekInCurrent = true
		lookupJob?.cancel()
		lookupJob = null
		resumeCheckJob?.cancel()
		resumeCheckJob = null

		val targetPos = newPosition.positionMs.coerceAtLeast(0L)
		lastKnownPositionMs = targetPos
		val dur = resolveDurationMs(current)
		lastKnownDurationMs = dur
		if (!MeloPlaybackProgressPolicy.shouldMarkCompleted(targetPos, dur)) {
			completedCurrent = false
		}

		if (!isAuthenticated()) return

		val gen = activeGeneration
		seekDebounceJob?.cancel()
		seekDebounceJob = scope.launch {
			delay(MeloPlaybackProgressPolicy.SEEK_DEBOUNCE_MS)
			if (!isActive || activeGeneration != gen || activeDesc?.mediaId != current.mediaId) {
				return@launch
			}
			val latestPos = player.currentPosition.coerceAtLeast(0L)
			val latestDur = resolveDurationMs(current)
			lastKnownPositionMs = latestPos
			lastKnownDurationMs = latestDur
			if (latestPos < 1_000L && latestDur <= 0L) return@launch
			val isDone = MeloPlaybackProgressPolicy.shouldMarkCompleted(latestPos, latestDur)
			completedCurrent = isDone
			lastReportedMs = if (isDone) 0L else latestPos
			launchSave(
				desc = current,
				positionMs = if (isDone) 0L else latestPos,
				durationMs = latestDur,
				completedOverride = isDone,
				refreshListAfter = true,
			)
		}
	}

	override fun onPlaybackStateChanged(playbackState: Int) {
		if (playbackState != Player.STATE_ENDED) return
		val desc = activeDesc ?: return
		if (completedCurrent || !isAuthenticated()) return

		completedCurrent = true
		cancelActiveJobs()
		val dur = resolveDurationMs(desc).coerceAtLeast(lastKnownDurationMs)
		lastKnownPositionMs = dur
		lastKnownDurationMs = dur
		lastReportedMs = 0L

		launchSave(
			desc = desc,
			positionMs = 0L,
			durationMs = dur,
			completedOverride = true,
			refreshListAfter = true,
		)
	}

	fun release() {
		val desc = activeDesc
		val pos = player.currentPosition.coerceAtLeast(lastKnownPositionMs)
		val dur = desc?.let { resolveDurationMs(it).coerceAtLeast(lastKnownDurationMs) } ?: 0L
		val flushDesc = desc?.takeIf {
			!completedCurrent &&
				isAuthenticated() &&
				MeloPlaybackProgressPolicy.shouldReportProgress(pos, lastReportedMs, force = true)
		}

		player.removeListener(this)
		cancelActiveJobs()
		scope.cancel()

		if (flushDesc != null) {
			val isDone = MeloPlaybackProgressPolicy.shouldMarkCompleted(pos, dur)
			CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
				runCatching {
					apiClient.savePlaybackProgress(
						buildUpsertRequest(
							desc = flushDesc,
							positionMs = if (isDone) 0L else pos,
							durationMs = dur,
							completedOverride = if (isDone) true else null,
						)
					)
				}
			}
		}
	}

	private fun startInitialLookup(desc: SyncTrackDescriptor, generation: Long) {
		lookupJob?.cancel()
		lookupJob = scope.launch {
			val resp = try {
				withContext(Dispatchers.IO) {
					apiClient.lookupPlaybackProgress(
						trackId = desc.trackId,
						source = desc.source,
						sourceId = desc.sourceId,
					)
				}
			} catch (e: CancellationException) {
				throw e
			} catch (_: Throwable) {
				return@launch
			}

			if (!isActive ||
				activeGeneration != generation ||
				activeDesc?.mediaId != desc.mediaId ||
				manualSeekInCurrent ||
				completedCurrent
			) {
				return@launch
			}

			lastRemoteCheckElapsedMs = SystemClock.elapsedRealtime()
			val item = resp.item ?: return@launch
			lastSyncedUpdatedAt = item.updatedAt

			val currentDur = resolveDurationMs(desc).coerceAtLeast(item.durationMs)
			val thresholdSec = settingsStore.resumeMinDurationSec.value
			if (!MeloPlaybackProgressPolicy.shouldAutoResume(item, currentDur, thresholdSec)) {
				return@launch
			}

			val currentPos = player.currentPosition.coerceAtLeast(0L)
			val targetPosMs = if (currentDur > 0L) {
				item.positionMs.coerceIn(0L, (currentDur - 1_000L).coerceAtLeast(0L))
			} else {
				item.positionMs.coerceAtLeast(0L)
			}
			if (abs(targetPosMs - currentPos) < MeloPlaybackProgressPolicy.RESUME_STALE_DIFF_MS) {
				return@launch
			}

			performInternalSeek(targetPosMs)
			lastKnownPositionMs = targetPosMs
			lastReportedMs = targetPosMs
			snackBarManager.notifyPlaybackResumed(MeloPlaybackProgressPolicy.formatClock(targetPosMs))
		}
	}

	private fun checkRemoteAdvanceOnResume(desc: SyncTrackDescriptor, generation: Long) {
		resumeCheckJob?.cancel()
		resumeCheckJob = scope.launch {
			val resp = try {
				withContext(Dispatchers.IO) {
					apiClient.lookupPlaybackProgress(
						trackId = desc.trackId,
						source = desc.source,
						sourceId = desc.sourceId,
					)
				}
			} catch (e: CancellationException) {
				throw e
			} catch (_: Throwable) {
				return@launch
			}

			if (!isActive ||
				activeGeneration != generation ||
				activeDesc?.mediaId != desc.mediaId ||
				completedCurrent
			) {
				return@launch
			}

			val item = resp.item ?: return@launch
			if (item.completed || item.updatedAt <= lastSyncedUpdatedAt) return@launch

			val currentDur = resolveDurationMs(desc).coerceAtLeast(item.durationMs)
			val thresholdSec = settingsStore.resumeMinDurationSec.value
			if (!MeloPlaybackProgressPolicy.shouldAutoResume(item, currentDur, thresholdSec)) {
				lastSyncedUpdatedAt = item.updatedAt
				return@launch
			}

			val currentPos = player.currentPosition.coerceAtLeast(0L)
			val targetPosMs = item.positionMs
			if (abs(targetPosMs - currentPos) < MeloPlaybackProgressPolicy.RESUME_STALE_DIFF_MS) {
				lastSyncedUpdatedAt = item.updatedAt
				return@launch
			}

			lastSyncedUpdatedAt = item.updatedAt
			performInternalSeek(targetPosMs)
			lastKnownPositionMs = targetPosMs
			lastReportedMs = targetPosMs
			snackBarManager.notifyPlaybackResumed(MeloPlaybackProgressPolicy.formatClock(targetPosMs))
		}
	}

	private fun startActiveLoops() {
		val desc = activeDesc ?: return
		val gen = activeGeneration

		if (positionSnapshotJob?.isActive != true) {
			positionSnapshotJob = scope.launch {
				while (isActive && activeGeneration == gen) {
					lastKnownPositionMs = player.currentPosition.coerceAtLeast(0L)
					lastKnownDurationMs = resolveDurationMs(desc)
					delay(1_000L)
				}
			}
		}

		if (throttleLoopJob?.isActive != true) {
			throttleLoopJob = scope.launch {
				while (isActive && activeGeneration == gen) {
					delay(MeloPlaybackProgressPolicy.REPORT_INTERVAL_MS)
					if (!isActive || activeGeneration != gen || activeDesc?.mediaId != desc.mediaId) break
					if (!player.isPlaying || completedCurrent || !isAuthenticated() || lookupJob?.isActive == true) continue

					val pos = player.currentPosition.coerceAtLeast(0L)
					val dur = resolveDurationMs(desc)
					lastKnownPositionMs = pos
					lastKnownDurationMs = dur

					if (MeloPlaybackProgressPolicy.shouldReportProgress(pos, lastReportedMs, force = false)) {
						val isDone = MeloPlaybackProgressPolicy.shouldMarkCompleted(pos, dur)
						if (isDone) completedCurrent = true
						lastReportedMs = pos
						launchSave(
							desc = desc,
							positionMs = if (isDone) 0L else pos,
							durationMs = dur,
							completedOverride = if (isDone) true else null,
							refreshListAfter = isDone,
						)
					}
				}
			}
		}
	}

	private fun performInternalSeek(targetPosMs: Long) {
		val clamped = targetPosMs.coerceAtLeast(0L)
		isInternalAutoSeeking = true
		pendingInternalSeekTargetMs = clamped
		pendingInternalSeekUntilElapsedMs = SystemClock.elapsedRealtime() + 600L
		try {
			player.seekTo(clamped)
		} finally {
			isInternalAutoSeeking = false
		}
	}

	private fun launchSave(
		desc: SyncTrackDescriptor,
		positionMs: Long,
		durationMs: Long,
		completedOverride: Boolean?,
		refreshListAfter: Boolean,
	) {
		val request = buildUpsertRequest(desc, positionMs, durationMs, completedOverride)
		scope.launch {
			val result = try {
				withContext(Dispatchers.IO) {
					apiClient.savePlaybackProgress(request)
				}
			} catch (e: CancellationException) {
				throw e
			} catch (_: Throwable) {
				return@launch
			}

			val savedItem = result.item
			if (savedItem != null && activeDesc?.mediaId == desc.mediaId) {
				if (savedItem.updatedAt > lastSyncedUpdatedAt) {
					lastSyncedUpdatedAt = savedItem.updatedAt
				}
			}
			if (refreshListAfter) {
				progressController.refresh(silent = true)
			}
		}
	}

	private fun buildUpsertRequest(
		desc: SyncTrackDescriptor,
		positionMs: Long,
		durationMs: Long,
		completedOverride: Boolean?,
	): MeloPlaybackProgressUpsertRequest = MeloPlaybackProgressUpsertRequest(
		trackId = desc.trackId,
		source = desc.source,
		sourceId = desc.sourceId,
		title = desc.title.ifBlank { null },
		artist = desc.artist.ifBlank { null },
		album = desc.album.ifBlank { null },
		cover = desc.cover,
		positionMs = positionMs.coerceAtLeast(0L),
		durationMs = durationMs.coerceAtLeast(0L),
		completed = completedOverride,
		clientUpdatedAt = System.currentTimeMillis(),
	)

	private fun resolveDurationMs(desc: SyncTrackDescriptor): Long {
		val raw = player.duration
		return (if (raw > 0L) raw else desc.metadataDurationMs).coerceAtLeast(0L)
	}

	private fun isAuthenticated(): Boolean = settingsStore.currentConfig().isAuthenticated

	private fun cancelActiveJobs() {
		lookupJob?.cancel()
		lookupJob = null
		resumeCheckJob?.cancel()
		resumeCheckJob = null
		throttleLoopJob?.cancel()
		throttleLoopJob = null
		positionSnapshotJob?.cancel()
		positionSnapshotJob = null
		seekDebounceJob?.cancel()
		seekDebounceJob = null
	}

	private fun extractDescriptor(mediaItem: MediaItem?): SyncTrackDescriptor? {
		val item = mediaItem ?: return null
		val mediaId = item.mediaId.trim()
		if (!MeloPlaybackProgressPolicy.isSyncableTrackId(mediaId)) return null

		val trackId: String
		val source: String
		val sourceId: String?

		when {
			mediaId.startsWith("mk:asset:") -> {
				val assetId = mediaId.removePrefix("mk:asset:").trim()
				if (assetId.isEmpty()) return null
				trackId = "asset:$assetId"
				source = "local"
				sourceId = assetId
			}
			mediaId.startsWith("mk:") -> {
				val rawId = mediaId.removePrefix("mk:").trim()
				if (rawId.isEmpty()) return null
				if (rawId.startsWith("asset:") || rawId.startsWith("local-")) {
					val assetId = rawId.removePrefix("asset:").removePrefix("local-").trim()
					if (assetId.isEmpty()) return null
					trackId = "asset:$assetId"
					source = "local"
					sourceId = assetId
				} else {
					trackId = rawId
					source = "melokeep"
					sourceId = null
				}
			}
			else -> {
				trackId = mediaId
				source = "navidrome"
				sourceId = mediaId
			}
		}

		val metadata = item.mediaMetadata
		val title = metadata.title?.toString()?.trim().orEmpty()
		val artist = (metadata.artist ?: metadata.albumArtist ?: metadata.subtitle)
			?.toString()
			?.trim()
			.orEmpty()
		val album = metadata.albumTitle?.toString()?.trim().orEmpty()
		val artworkUri = metadata.artworkUri
		val cover = when {
			artworkUri == null -> null
			artworkUri.scheme.equals("http", ignoreCase = true) ||
				artworkUri.scheme.equals("https", ignoreCase = true) ->
				apiClient.sanitizeMediaUrlForStorage(artworkUri.toString())
			artworkUri.scheme.equals("content", ignoreCase = true) ||
				artworkUri.scheme.equals("file", ignoreCase = true) -> null
			else -> artworkUri.lastPathSegment?.trim()?.takeIf { it.isNotEmpty() }
		}
		val metaDurMs = (metadata.durationMs ?: 0L).coerceAtLeast(0L)

		return SyncTrackDescriptor(
			mediaId = mediaId,
			trackId = trackId,
			source = source,
			sourceId = sourceId,
			title = title,
			artist = artist,
			album = album,
			cover = cover,
			metadataDurationMs = metaDurMs,
		)
	}

	companion object {
		private const val RESUME_CHECK_COOLDOWN_MS = 5_000L
	}
}
