package paige.navic.playback.exoplayer.impl.listeners

import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import io.github.agonie0v0.melokeep.shared.MeloContinueListeningPrefs
import io.github.agonie0v0.melokeep.shared.MeloKeepApiClient
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressController
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressDeleteResponse
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressLookupResponse
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressPolicy
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressUpsertRequest
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressWriteResponse
import io.github.agonie0v0.melokeep.shared.MeloSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import paige.navic.domain.manager.ui.SnackBarManager
import paige.navic.playback.MediaPlayer
import kotlin.math.abs

internal interface PlaybackProgressSyncBackend {
	val continueListeningPrefs: StateFlow<MeloContinueListeningPrefs>
	fun isAuthenticated(): Boolean
	fun sanitizeCoverUrl(url: String): String?
	suspend fun lookupPlaybackProgress(
		trackId: String,
		source: String?,
		sourceId: String?,
	): MeloPlaybackProgressLookupResponse

	suspend fun savePlaybackProgress(
		request: MeloPlaybackProgressUpsertRequest,
	): MeloPlaybackProgressWriteResponse

	suspend fun deletePlaybackProgress(
		trackId: String,
		source: String?,
		sourceId: String?,
	): MeloPlaybackProgressDeleteResponse

	fun refreshProgressList()
	fun notifyPlaybackResumed(clock: String)
}

private class DefaultPlaybackProgressSyncBackend(
	private val apiClient: MeloKeepApiClient,
	private val settingsStore: MeloSettingsStore,
	private val progressController: MeloPlaybackProgressController,
	private val snackBarManager: SnackBarManager,
) : PlaybackProgressSyncBackend {
	override val continueListeningPrefs: StateFlow<MeloContinueListeningPrefs>
		get() = settingsStore.continueListeningPrefs

	override fun isAuthenticated(): Boolean = settingsStore.currentConfig().isAuthenticated

	override fun sanitizeCoverUrl(url: String): String? = apiClient.sanitizeMediaUrlForStorage(url)

	override suspend fun lookupPlaybackProgress(
		trackId: String,
		source: String?,
		sourceId: String?,
	): MeloPlaybackProgressLookupResponse = apiClient.lookupPlaybackProgress(
		trackId = trackId,
		source = source,
		sourceId = sourceId,
	)

	override suspend fun savePlaybackProgress(
		request: MeloPlaybackProgressUpsertRequest,
	): MeloPlaybackProgressWriteResponse = apiClient.savePlaybackProgress(request)

	override suspend fun deletePlaybackProgress(
		trackId: String,
		source: String?,
		sourceId: String?,
	): MeloPlaybackProgressDeleteResponse = apiClient.deletePlaybackProgress(
		trackId = trackId,
		source = source,
		sourceId = sourceId,
	)

	override fun refreshProgressList() {
		progressController.refresh(silent = true)
	}

	override fun notifyPlaybackResumed(clock: String) {
		snackBarManager.notifyPlaybackResumed(clock)
	}
}

private fun readExplicitContinueResume(mediaItem: MediaItem): Pair<Boolean, Long> {
	val extras = mediaItem.mediaMetadata.extras ?: return false to 0L
	val explicit = extras.getBoolean(MediaPlayer.EXTRA_EXPLICIT_CONTINUE_RESUME, false)
	val posMs = extras.getLong(MediaPlayer.EXTRA_EXPLICIT_RESUME_POSITION_MS, 0L).coerceAtLeast(0L)
	return explicit to posMs
}

class PlaybackProgressSyncListener internal constructor(
	private val player: Player,
	private val backend: PlaybackProgressSyncBackend,
	private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
	private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
	private val elapsedRealtimeProvider: () -> Long = SystemClock::elapsedRealtime,
	private val explicitResumeReader: (MediaItem) -> Pair<Boolean, Long> = ::readExplicitContinueResume,
) : Player.Listener {

	constructor(
		player: Player,
		apiClient: MeloKeepApiClient,
		settingsStore: MeloSettingsStore,
		progressController: MeloPlaybackProgressController,
		snackBarManager: SnackBarManager,
	) : this(
		player = player,
		backend = DefaultPlaybackProgressSyncBackend(
			apiClient = apiClient,
			settingsStore = settingsStore,
			progressController = progressController,
			snackBarManager = snackBarManager,
		),
	)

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
		val explicitContinueResume: Boolean,
		val explicitResumePositionMs: Long,
	)

	// 所有 player 访问均约束在主线程，网络 IO 通过 withContext(ioDispatcher) 执行
	private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)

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
	private var hadPriorUnfinishedRemote: Boolean = false
	private var reportedUnfinishedThisSession: Boolean = false

	private var lookupJob: Job? = null
	private var resumeCheckJob: Job? = null
	private var throttleLoopJob: Job? = null
	private var positionSnapshotJob: Job? = null
	private var seekDebounceJob: Job? = null
	private var lastSaveJobForActiveTrack: Job? = null

	init {
		player.addListener(this)
		scope.launch {
			backend.continueListeningPrefs
				.map { it.isFeatureEnabled }
				.distinctUntilChanged()
				.drop(1)
				.collect { enabled ->
					if (!enabled) {
						cancelActiveJobs()
					} else if (activeDesc != null && player.isPlaying && isAuthenticated()) {
						startActiveLoops()
					}
				}
		}

		player.currentMediaItem?.let { initialItem ->
			activeDesc = extractDescriptor(initialItem)
			lastKnownPositionMs = player.currentPosition.coerceAtLeast(0L)
			lastKnownDurationMs = activeDesc?.let { resolveDurationMs(it) } ?: 0L
			hadPriorUnfinishedRemote = activeDesc?.explicitContinueResume == true
			reportedUnfinishedThisSession = false
			if (player.isPlaying && isAuthenticated() && currentPrefs().isFeatureEnabled) {
				startActiveLoops()
			}
		}
	}

	override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
		val prevDesc = activeDesc
		val prevPos = lastKnownPositionMs
		val prevDur = lastKnownDurationMs
		val prevLastReportedMs = lastReportedMs
		val prevCompleted = completedCurrent
		val prevHadPriorUnfinished = hadPriorUnfinishedRemote
		val prevReportedUnfinished = reportedUnfinishedThisSession
		val prevSaveJob = lastSaveJobForActiveTrack

		cancelActiveJobs()

		val nextDesc = extractDescriptor(mediaItem)
		val prefs = currentPrefs()

		if (prevDesc != null && !prevCompleted && isAuthenticated() && prefs.isFeatureEnabled) {
			val isNaturalEnd = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
				reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
			val reachedCompletion = prevDur > 0L &&
				MeloPlaybackProgressPolicy.shouldMarkCompleted(prevPos, prevDur)
			val shouldWriteCompletion = prevHadPriorUnfinished ||
				prevReportedUnfinished ||
				MeloPlaybackProgressPolicy.isTrackEligibleForProgress(prevDur, prefs)
			val sameTrackExplicitResume = nextDesc != null &&
				nextDesc.mediaId == prevDesc.mediaId &&
				nextDesc.explicitContinueResume

			if (isNaturalEnd) {
				if (reachedCompletion && shouldWriteCompletion) {
					launchSave(
						desc = prevDesc,
						positionMs = 0L,
						durationMs = prevDur,
						completedOverride = true,
						refreshListAfter = true,
						trackGeneration = null,
					)
				}
			} else {
				when {
					reachedCompletion -> {
						if (shouldWriteCompletion) {
							launchSave(
								desc = prevDesc,
								positionMs = 0L,
								durationMs = prevDur,
								completedOverride = true,
								refreshListAfter = true,
								trackGeneration = null,
							)
						}
					}

					!prefs.recordOnManualSkip -> {
						// 默认主动切歌绝不上报当前进度；若本次产生过临时记录且播放前无远程未播完记录，则主动撤销
						if (prevReportedUnfinished && !prevHadPriorUnfinished && !sameTrackExplicitResume) {
							launchDelete(
								desc = prevDesc,
								waitForJob = prevSaveJob,
								refreshListAfter = true,
							)
						}
					}

					else -> {
						if (MeloPlaybackProgressPolicy.shouldRecordProgress(
								positionMs = prevPos,
								durationMs = prevDur,
								lastReportedMs = prevLastReportedMs,
								prefs = prefs,
								force = true,
							)
						) {
							launchSave(
								desc = prevDesc,
								positionMs = prevPos,
								durationMs = prevDur,
								completedOverride = null,
								refreshListAfter = true,
								trackGeneration = null,
							)
						}
					}
				}
			}
		}

		activeGeneration += 1L
		val generation = activeGeneration
		activeDesc = nextDesc
		lastKnownPositionMs = player.currentPosition.coerceAtLeast(0L)
		lastKnownDurationMs = nextDesc?.let { resolveDurationMs(it) } ?: 0L
		lastReportedMs = -1L
		lastSyncedUpdatedAt = 0L
		lastPausedElapsedMs = 0L
		lastRemoteCheckElapsedMs = 0L
		manualSeekInCurrent = false
		completedCurrent = false
		hadPriorUnfinishedRemote = nextDesc?.explicitContinueResume == true
		reportedUnfinishedThisSession = false
		lastSaveJobForActiveTrack = null
		pendingInternalSeekTargetMs = -1L
		pendingInternalSeekUntilElapsedMs = 0L

		if (nextDesc == null) return

		// 显式从「继续收听」抽屉点入起播时，即使 autoResumeOnPlay == false 也确保定位到目标断点且不被阻挡
		if (nextDesc.explicitContinueResume && nextDesc.explicitResumePositionMs > 0L) {
			val currentDur = resolveDurationMs(nextDesc)
			val targetPosMs = if (currentDur > 0L) {
				nextDesc.explicitResumePositionMs.coerceIn(0L, (currentDur - 1_000L).coerceAtLeast(0L))
			} else {
				nextDesc.explicitResumePositionMs
			}
			val currentPos = player.currentPosition.coerceAtLeast(0L)
			if (abs(currentPos - targetPosMs) >= EXPLICIT_RESUME_SEEK_TOLERANCE_MS) {
				performInternalSeek(targetPosMs)
			}
			lastKnownPositionMs = targetPosMs
			lastReportedMs = targetPosMs
		}

		val nextPrefs = currentPrefs()
		if (!isAuthenticated() || !nextPrefs.isFeatureEnabled) return

		if (player.isPlaying) {
			startActiveLoops()
		}

		if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
			startInitialLookup(nextDesc, generation)
		}
	}

	override fun onIsPlayingChanged(isPlaying: Boolean) {
		val desc = activeDesc ?: return
		val prefs = currentPrefs()

		if (!isPlaying) {
			throttleLoopJob?.cancel()
			throttleLoopJob = null
			positionSnapshotJob?.cancel()
			positionSnapshotJob = null
			lastPausedElapsedMs = elapsedRealtimeProvider()
		}

		if (!isAuthenticated() || !prefs.isFeatureEnabled) return

		if (isPlaying) {
			lastKnownPositionMs = player.currentPosition.coerceAtLeast(0L)
			lastKnownDurationMs = resolveDurationMs(desc)
			startActiveLoops()

			val nowElapsed = elapsedRealtimeProvider()
			val resumedAfterPause = lastPausedElapsedMs > 0L &&
				nowElapsed - lastRemoteCheckElapsedMs >= RESUME_CHECK_COOLDOWN_MS
			if (resumedAfterPause && lookupJob?.isActive != true) {
				lastRemoteCheckElapsedMs = nowElapsed
				checkRemoteAdvanceOnResume(desc, activeGeneration)
			}
		} else {
			val pos = player.currentPosition.coerceAtLeast(0L)
			val dur = resolveDurationMs(desc)
			lastKnownPositionMs = pos
			lastKnownDurationMs = dur

			if (player.playbackState == Player.STATE_ENDED || completedCurrent) return

			val isDone = MeloPlaybackProgressPolicy.shouldMarkCompleted(pos, dur)
			if (isDone) {
				if (hadPriorUnfinishedRemote ||
					reportedUnfinishedThisSession ||
					MeloPlaybackProgressPolicy.isTrackEligibleForProgress(dur, prefs)
				) {
					completedCurrent = true
					lastReportedMs = 0L
					launchSave(
						desc = desc,
						positionMs = 0L,
						durationMs = dur,
						completedOverride = true,
						refreshListAfter = true,
						trackGeneration = activeGeneration,
					)
				}
			} else if (MeloPlaybackProgressPolicy.shouldRecordProgress(
					positionMs = pos,
					durationMs = dur,
					lastReportedMs = lastReportedMs,
					prefs = prefs,
					force = true,
				)
			) {
				lastReportedMs = pos
				launchSave(
					desc = desc,
					positionMs = pos,
					durationMs = dur,
					completedOverride = null,
					refreshListAfter = true,
					trackGeneration = activeGeneration,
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

		val nowElapsed = elapsedRealtimeProvider()
		if (pendingInternalSeekTargetMs >= 0L &&
			nowElapsed <= pendingInternalSeekUntilElapsedMs &&
			abs(newPosition.positionMs - pendingInternalSeekTargetMs) <= EXPLICIT_RESUME_SEEK_TOLERANCE_MS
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

		if (!isAuthenticated() || !currentPrefs().isFeatureEnabled) return

		val gen = activeGeneration
		seekDebounceJob?.cancel()
		seekDebounceJob = scope.launch {
			delay(MeloPlaybackProgressPolicy.SEEK_DEBOUNCE_MS)
			if (!isActive || activeGeneration != gen || activeDesc?.mediaId != current.mediaId) {
				return@launch
			}
			val latestPrefs = currentPrefs()
			if (!isAuthenticated() || !latestPrefs.isFeatureEnabled) {
				return@launch
			}
			val latestPos = player.currentPosition.coerceAtLeast(0L)
			val latestDur = resolveDurationMs(current)
			lastKnownPositionMs = latestPos
			lastKnownDurationMs = latestDur

			val isDone = MeloPlaybackProgressPolicy.shouldMarkCompleted(latestPos, latestDur)
			if (isDone) {
				if (hadPriorUnfinishedRemote ||
					reportedUnfinishedThisSession ||
					MeloPlaybackProgressPolicy.isTrackEligibleForProgress(latestDur, latestPrefs)
				) {
					completedCurrent = true
					lastReportedMs = 0L
					launchSave(
						desc = current,
						positionMs = 0L,
						durationMs = latestDur,
						completedOverride = true,
						refreshListAfter = true,
						trackGeneration = gen,
					)
				}
			} else if (MeloPlaybackProgressPolicy.shouldRecordProgress(
					positionMs = latestPos,
					durationMs = latestDur,
					lastReportedMs = lastReportedMs,
					prefs = latestPrefs,
					force = true,
				)
			) {
				completedCurrent = false
				lastReportedMs = latestPos
				launchSave(
					desc = current,
					positionMs = latestPos,
					durationMs = latestDur,
					completedOverride = false,
					refreshListAfter = true,
					trackGeneration = gen,
				)
			}
		}
	}

	override fun onPlaybackStateChanged(playbackState: Int) {
		val desc = activeDesc ?: return
		if (playbackState == Player.STATE_READY) {
			val resolvedDur = resolveDurationMs(desc)
			if (resolvedDur > 0L) {
				lastKnownDurationMs = resolvedDur
			}
			return
		}
		if (playbackState != Player.STATE_ENDED) return
		val prefs = currentPrefs()
		if (completedCurrent || !isAuthenticated() || !prefs.isFeatureEnabled) return

		completedCurrent = true
		cancelActiveJobs()
		val dur = resolveDurationMs(desc).coerceAtLeast(lastKnownDurationMs)
		lastKnownPositionMs = dur
		lastKnownDurationMs = dur

		if (hadPriorUnfinishedRemote ||
			reportedUnfinishedThisSession ||
			MeloPlaybackProgressPolicy.isTrackEligibleForProgress(dur, prefs)
		) {
			lastReportedMs = 0L
			launchSave(
				desc = desc,
				positionMs = 0L,
				durationMs = dur,
				completedOverride = true,
				refreshListAfter = true,
				trackGeneration = activeGeneration,
			)
		}
	}

	fun release() {
		val desc = activeDesc
		val pos = player.currentPosition.coerceAtLeast(lastKnownPositionMs)
		val dur = desc?.let { resolveDurationMs(it).coerceAtLeast(lastKnownDurationMs) } ?: 0L
		val prefs = currentPrefs()
		val canFlush = desc != null &&
			!completedCurrent &&
			isAuthenticated() &&
			prefs.isFeatureEnabled
		val isDone = canFlush && MeloPlaybackProgressPolicy.shouldMarkCompleted(pos, dur)
		val shouldFlushCompleted = isDone && (
			hadPriorUnfinishedRemote ||
				reportedUnfinishedThisSession ||
				MeloPlaybackProgressPolicy.isTrackEligibleForProgress(dur, prefs)
			)
		val shouldFlushProgress = canFlush && !isDone && MeloPlaybackProgressPolicy.shouldRecordProgress(
			positionMs = pos,
			durationMs = dur,
			lastReportedMs = lastReportedMs,
			prefs = prefs,
			force = true,
		)
		val flushDesc = desc?.takeIf { shouldFlushCompleted || shouldFlushProgress }

		player.removeListener(this)
		cancelActiveJobs()
		scope.cancel()

		if (flushDesc != null) {
			CoroutineScope(SupervisorJob() + ioDispatcher).launch {
				runCatching {
					backend.savePlaybackProgress(
						buildUpsertRequest(
							desc = flushDesc,
							positionMs = if (shouldFlushCompleted) 0L else pos,
							durationMs = dur,
							completedOverride = if (shouldFlushCompleted) true else null,
						)
					)
				}
			}
		}
	}

	private fun startInitialLookup(desc: SyncTrackDescriptor, generation: Long) {
		lookupJob?.cancel()
		if (!isAuthenticated() || !currentPrefs().isFeatureEnabled) return
		lookupJob = scope.launch {
			val resp = try {
				withContext(ioDispatcher) {
					backend.lookupPlaybackProgress(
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

			lastRemoteCheckElapsedMs = elapsedRealtimeProvider()
			val item = resp.item ?: return@launch
			lastSyncedUpdatedAt = item.updatedAt
			if (!item.completed && item.positionMs > 0L) {
				hadPriorUnfinishedRemote = true
			}

			// 显式从继续收听起播已完成精准定位，无需二次自动跳转或重复提示
			if (desc.explicitContinueResume && desc.explicitResumePositionMs > 0L) {
				return@launch
			}

			val latestPrefs = currentPrefs()
			val currentDur = resolveDurationMs(desc).coerceAtLeast(item.durationMs)
			if (!MeloPlaybackProgressPolicy.shouldAutoResume(item, currentDur, latestPrefs)) {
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
			backend.notifyPlaybackResumed(MeloPlaybackProgressPolicy.formatClock(targetPosMs))
		}
	}

	private fun checkRemoteAdvanceOnResume(desc: SyncTrackDescriptor, generation: Long) {
		resumeCheckJob?.cancel()
		if (!isAuthenticated() || !currentPrefs().isFeatureEnabled) return
		resumeCheckJob = scope.launch {
			val resp = try {
				withContext(ioDispatcher) {
					backend.lookupPlaybackProgress(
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
			if (!item.completed && item.positionMs > 0L) {
				hadPriorUnfinishedRemote = true
			}
			if (item.completed || item.updatedAt <= lastSyncedUpdatedAt) return@launch

			val latestPrefs = currentPrefs()
			val currentDur = resolveDurationMs(desc).coerceAtLeast(item.durationMs)
			if (!MeloPlaybackProgressPolicy.shouldAutoResume(item, currentDur, latestPrefs)) {
				lastSyncedUpdatedAt = item.updatedAt
				return@launch
			}

			val currentPos = player.currentPosition.coerceAtLeast(0L)
			val targetPosMs = if (currentDur > 0L) {
				item.positionMs.coerceIn(0L, (currentDur - 1_000L).coerceAtLeast(0L))
			} else {
				item.positionMs.coerceAtLeast(0L)
			}
			if (abs(targetPosMs - currentPos) < MeloPlaybackProgressPolicy.RESUME_STALE_DIFF_MS) {
				lastSyncedUpdatedAt = item.updatedAt
				return@launch
			}

			lastSyncedUpdatedAt = item.updatedAt
			performInternalSeek(targetPosMs)
			lastKnownPositionMs = targetPosMs
			lastReportedMs = targetPosMs
			backend.notifyPlaybackResumed(MeloPlaybackProgressPolicy.formatClock(targetPosMs))
		}
	}

	private fun startActiveLoops() {
		val desc = activeDesc ?: return
		if (!isAuthenticated() || !currentPrefs().isFeatureEnabled) return
		val gen = activeGeneration

		if (positionSnapshotJob?.isActive != true) {
			positionSnapshotJob = scope.launch {
				while (isActive && activeGeneration == gen) {
					if (!currentPrefs().isFeatureEnabled) break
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
					val prefs = currentPrefs()
					if (!prefs.isFeatureEnabled) break
					if (!player.isPlaying || completedCurrent || !isAuthenticated() || lookupJob?.isActive == true) continue

					val pos = player.currentPosition.coerceAtLeast(0L)
					val dur = resolveDurationMs(desc)
					lastKnownPositionMs = pos
					lastKnownDurationMs = dur

					val isDone = MeloPlaybackProgressPolicy.shouldMarkCompleted(pos, dur)
					if (isDone) {
						if (hadPriorUnfinishedRemote ||
							reportedUnfinishedThisSession ||
							MeloPlaybackProgressPolicy.isTrackEligibleForProgress(dur, prefs)
						) {
							completedCurrent = true
							lastReportedMs = 0L
							launchSave(
								desc = desc,
								positionMs = 0L,
								durationMs = dur,
								completedOverride = true,
								refreshListAfter = true,
								trackGeneration = gen,
							)
						}
					} else if (MeloPlaybackProgressPolicy.shouldRecordProgress(
							positionMs = pos,
							durationMs = dur,
							lastReportedMs = lastReportedMs,
							prefs = prefs,
							force = false,
						)
					) {
						val isFirstReport = !reportedUnfinishedThisSession
						lastReportedMs = pos
						launchSave(
							desc = desc,
							positionMs = pos,
							durationMs = dur,
							completedOverride = null,
							refreshListAfter = isFirstReport,
							trackGeneration = gen,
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
		pendingInternalSeekUntilElapsedMs = elapsedRealtimeProvider() + 600L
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
		trackGeneration: Long?,
	) {
		val isUnfinishedSave = completedOverride != true
		if (isUnfinishedSave && trackGeneration != null && activeGeneration == trackGeneration) {
			reportedUnfinishedThisSession = true
		}

		val request = buildUpsertRequest(desc, positionMs, durationMs, completedOverride)
		val job = scope.launch {
			val result = try {
				withContext(ioDispatcher) {
					backend.savePlaybackProgress(request)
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
				backend.refreshProgressList()
			}
		}
		if (trackGeneration != null && activeGeneration == trackGeneration) {
			lastSaveJobForActiveTrack = job
		}
	}

	private fun launchDelete(
		desc: SyncTrackDescriptor,
		waitForJob: Job?,
		refreshListAfter: Boolean,
	) {
		scope.launch {
			try {
				waitForJob?.join()
				withContext(ioDispatcher) {
					backend.deletePlaybackProgress(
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
			if (refreshListAfter) {
				backend.refreshProgressList()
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

	private fun currentPrefs(): MeloContinueListeningPrefs = backend.continueListeningPrefs.value

	private fun isAuthenticated(): Boolean = backend.isAuthenticated()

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
				backend.sanitizeCoverUrl(artworkUri.toString())
			artworkUri.scheme.equals("content", ignoreCase = true) ||
				artworkUri.scheme.equals("file", ignoreCase = true) -> null
			else -> artworkUri.lastPathSegment?.trim()?.takeIf { it.isNotEmpty() }
		}
		val metaDurMs = (metadata.durationMs ?: 0L).coerceAtLeast(0L)
		val (explicitContinueResume, explicitResumePositionMs) = explicitResumeReader(item)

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
			explicitContinueResume = explicitContinueResume,
			explicitResumePositionMs = explicitResumePositionMs,
		)
	}

	companion object {
		private const val RESUME_CHECK_COOLDOWN_MS = 5_000L
		private const val EXPLICIT_RESUME_SEEK_TOLERANCE_MS = 1_500L
	}
}
