/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.playback

import android.app.Application
import android.content.Intent
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import com.google.common.util.concurrent.ListenableFuture
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import paige.navic.database.dao.AlbumDao
import paige.navic.database.mapper.toDomainModel
import paige.navic.domain.manager.playback.AudioGainManager
import paige.navic.domain.manager.playback.PlaybackNetworkMonitor
import paige.navic.domain.manager.playback.StreamCacheManager
import paige.navic.domain.manager.playback.StreamPreloadManager
import paige.navic.domain.manager.runtime.PreferenceManager
import paige.navic.domain.manager.session.DownloadManager
import paige.navic.domain.manager.session.SessionManager
import paige.navic.domain.manager.session.connectivity.ConnectivityManager
import paige.navic.domain.manager.ui.SnackBarManager
import paige.navic.domain.model.DomainAlbum
import paige.navic.domain.model.DomainExplicitStatus
import paige.navic.domain.model.DomainRadio
import paige.navic.domain.model.DomainSong
import paige.navic.domain.model.DomainSongCollection
import paige.navic.domain.model.settings.ExplicitContentPlayback
import paige.navic.domain.model.settings.ReplayGainMode
import paige.navic.domain.repository.PlayerStateRepository
import paige.navic.domain.repository.SongRepository
import paige.navic.playback.exoplayer.ExoStateHolder
import paige.navic.playback.exoplayer.impl.cache.NavicDataSource
import paige.navic.playback.exoplayer.impl.cache.NavicDataSource.Companion.buildCoverUri
import paige.navic.playback.exoplayer.impl.cache.NavicDataSource.Companion.buildSongUri
import paige.navic.ui.core.PlayerUiState
import paige.navic.util.Logger
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds


@androidx.annotation.OptIn(UnstableApi::class)
class MediaPlayer(
	private val stateRepository: PlayerStateRepository,
	private val songRepository: SongRepository,
	private val downloadManager: DownloadManager,
	private val preferenceManager: PreferenceManager,
	private val audioGainManager: AudioGainManager,
	private val application: Application,
	private val albumDao: AlbumDao,
	private val sessionManager: SessionManager,
	private val snackBarManager: SnackBarManager,
	private val streamCacheManager: StreamCacheManager,
	private val connectivityManager: ConnectivityManager,
	private val playbackNetworkMonitor: PlaybackNetworkMonitor,
	private val streamPreloadManager: StreamPreloadManager
) {
	private val _uiState = MutableStateFlow(PlayerUiState())
	val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()
	private val _progressFlow = MutableStateFlow(0f)
	val progressFlow: StateFlow<Float> = _progressFlow.asStateFlow()
	private val _bufferedProgressFlow = MutableStateFlow(0f)
	val bufferedProgressFlow: StateFlow<Float> = _bufferedProgressFlow.asStateFlow()
	private val _isCurrentSongFullyCachedFlow = MutableStateFlow(false)
	val isCurrentSongFullyCachedFlow: StateFlow<Boolean> = _isCurrentSongFullyCachedFlow.asStateFlow()
	private val _networkSpeedBytesPerSecFlow = MutableStateFlow(0L)
	val networkSpeedBytesPerSecFlow: StateFlow<Long> = _networkSpeedBytesPerSecFlow.asStateFlow()
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

	private var controller: MediaController? = null
	private val connectionGate = ControllerConnectionGate<ListenableFuture<MediaController>>()
	private var reconnectJob: Job? = null
	private var reconnectAttemptCount: Int = 0

	private var loadingCollectionId: String? = null

	private var pendingSyncState: PlayerUiState? = null
	private var pendingSyncForceReplace: Boolean = false
	private var progressLoopJob: Job? = null
	private var autoFillJob: Job? = null
	private var errorRecoveryJob: Job? = null
	private var recoveryState: PlaybackRecoveryState = PlaybackRecoveryState()
	private var consecutiveUnexpectedEndedCount: Int = 0
	private var pendingUnexpectedEndedRecoveryTransition: Boolean = false
	private var pendingSeekHoldUntilMs: Long = 0L
	private var lastPreloadedSongId: String? = null

	init {
		connectService()
		launch {
			restoreState()
		}
		observeAndSaveState()
	}

	fun playNow(song: DomainSong) {
		playNowInternal(listOf(song), 0)
	}

	fun playNowFromResume(
		song: DomainSong,
		startPositionMs: Long,
		fallbackDurationMs: Long = 0L
	) {
		val effectiveDurationMs = song.duration.inWholeMilliseconds
			.takeIf { it > 0L }
			?: fallbackDurationMs.coerceAtLeast(0L)
		val rawPosMs = startPositionMs.coerceAtLeast(0L)
		val clampedPosMs = if (effectiveDurationMs > 0L) {
			rawPosMs.coerceIn(0L, (effectiveDurationMs - 1_000L).coerceAtLeast(0L))
		} else {
			rawPosMs
		}
		playNowInternal(
			songs = listOf(song),
			startIndex = 0,
			startPositionMs = clampedPosMs,
			explicitContinueResume = true,
			fallbackDurationMs = effectiveDurationMs
		)
	}

	fun playNow(collection: DomainSongCollection, startIndex: Int = 0) {
		playNowInternal(collection.sortedSongs(), startIndex)
	}

	fun playNow(songs: List<DomainSong>, startIndex: Int = 0) {
		playNowInternal(songs, startIndex)
	}

	private fun DomainSongCollection.sortedSongs(): List<DomainSong> =
		if (this is DomainAlbum) songs.sortedWith(
			compareBy({ it.discNumber }, { it.trackNumber })
		) else songs

	private fun playNowInternal(
		songs: List<DomainSong>,
		startIndex: Int,
		startPositionMs: Long = 0L,
		explicitContinueResume: Boolean = false,
		fallbackDurationMs: Long = 0L
	) =
		this@MediaPlayer.launch {
			cancelPendingErrorRecovery(resetCounters = true)
			val shuffle = uiState.value.isShuffleEnabled
			val index = startIndex.coerceIn(0, (songs.size - 1).coerceAtLeast(0))
			val order =
				if (shuffle && songs.isNotEmpty()) shuffledOrder(songs.size, index) else emptyList()
			val safeStartPosMs = startPositionMs.coerceAtLeast(0L)
			val items = withContext(Dispatchers.Default) {
				songs.mapIndexed { idx, song ->
					if (explicitContinueResume && idx == index) {
						song.toMediaItem(
							explicitContinueResume = true,
							explicitResumePositionMs = safeStartPosMs
						)
					} else {
						song.toMediaItem()
					}
				}
			}

			val targetDurationMs = songs.getOrNull(index)?.duration?.inWholeMilliseconds
				?.takeIf { it > 0L }
				?: fallbackDurationMs.coerceAtLeast(0L)
			val initialProgress = if (safeStartPosMs > 0L && targetDurationMs > 0L) {
				(safeStartPosMs.toFloat() / targetDurationMs.toFloat()).coerceIn(0f, 1f)
			} else {
				0f
			}

			_progressFlow.value = initialProgress
			_bufferedProgressFlow.value = 0f
			_isCurrentSongFullyCachedFlow.value = false
			if (safeStartPosMs > 0L) {
				pendingSeekHoldUntilMs = System.nanoTime() / 1_000_000L + 600L
			}
			if (songs.isEmpty()) {
				lastPreloadedSongId = null
				streamPreloadManager.cancel()
				_networkSpeedBytesPerSecFlow.value = 0L
			}
			_uiState.update { state ->
				state.copy(
					queue = songs,
					shuffleOrder = order,
					currentIndex = if (songs.isEmpty()) -1 else index,
					currentSong = songs.getOrNull(index),
					isPaused = songs.isEmpty(),
					isActuallyPlaying = if (songs.isEmpty()) false else state.isActuallyPlaying,
					isLoading = if (songs.isEmpty()) false else state.isLoading,
					progress = initialProgress
				)
			}

			if (songs.isEmpty()) {
				clearShuffleOrder()
				controller?.takeIf { it.isConnected }?.clearMediaItems()
				pendingSyncState = null
				pendingSyncForceReplace = false
			} else {
				triggerPreloadForCurrentSong(forceRestart = true, anchorPositionMs = safeStartPosMs)
				val player = ensureControllerConnected(
					pendingState = _uiState.value.copy(progress = initialProgress),
					forceReplaceTimeline = true
				)
				if (player != null) {
					player.setMediaItems(items, index, safeStartPosMs)
					if (order.isNotEmpty()) {
						pushShuffleOrder(order, songs)
					} else {
						clearShuffleOrder()
					}
					player.shuffleModeEnabled = shuffle
					player.prepare()
					player.play()
					if (explicitContinueResume && safeStartPosMs > 0L) {
						snackBarManager.notifyPlaybackResumed(
							MeloPlaybackProgressPolicy.formatClock(safeStartPosMs)
						)
					}
				}
			}
			checkAndAutoFillQueue()
		}

	fun togglePlay() {
		if (!uiState.value.isPaused) {
			pause()
		} else {
			resume()
		}
	}

	private fun isExplicit(song: DomainSong): Boolean {
		return song.explicitStatus == DomainExplicitStatus.Explicit
			&& preferenceManager.explicitContentPlayback != ExplicitContentPlayback.Allowed
	}

	private fun isValidShuffleOrder(order: List<Int>, size: Int): Boolean {
		if (order.size != size) return false
		val seen = BooleanArray(size)
		for (index in order) {
			if (index !in 0 until size || seen[index]) return false
			seen[index] = true
		}
		return true
	}

	private fun shuffledOrder(size: Int, first: Int): List<Int> {
		if (size <= 0) return emptyList()
		val firstIndex = first.coerceIn(0, size - 1)
		return listOf(firstIndex) + (0 until size).filter { it != firstIndex }.shuffled()
	}

	private fun doesTimelineMatchQueue(player: Player, queue: List<DomainSong>): Boolean {
		return ShuffleOrderSync.doesTimelineMatchQueue(
			mediaItemCount = player.mediaItemCount,
			mediaIdAt = { player.getMediaItemAt(it).mediaId },
			queueIds = queue.map { it.id }
		)
	}

	private fun ensureShuffleOrder() {
		val state = _uiState.value
		if (!state.isShuffleEnabled || state.queue.isEmpty()) return

		val order = state.shuffleOrder.takeIf { isValidShuffleOrder(it, state.queue.size) }
			?: shuffledOrder(state.queue.size, state.currentIndex.coerceAtLeast(0))
		if (order != state.shuffleOrder) {
			_uiState.update { it.copy(shuffleOrder = order) }
		}
		pushShuffleOrder(order, state.queue)
	}

	private fun pushShuffleOrder(
		order: List<Int> = _uiState.value.shuffleOrder,
		queue: List<DomainSong> = _uiState.value.queue
	) {
		val activeController = controller?.takeIf { it.isConnected } ?: return
		if (order.isEmpty() || queue.isEmpty() || !isValidShuffleOrder(order, queue.size)) return

		val fingerprint = ShuffleOrderSync.computeQueueFingerprint(queue.size) { queue[it].id }
		activeController.sendCustomCommand(
			SessionCommand(ExoStateHolder.COMMAND_SET_SHUFFLE_ORDER, Bundle.EMPTY),
			Bundle().apply {
				putIntArray(ExoStateHolder.KEY_SHUFFLE_ORDER, order.toIntArray())
				putLong(ExoStateHolder.KEY_QUEUE_FINGERPRINT, fingerprint)
			}
		)
	}

	private fun clearShuffleOrder() {
		val activeController = controller?.takeIf { it.isConnected } ?: return
		activeController.sendCustomCommand(
			SessionCommand(ExoStateHolder.COMMAND_SET_SHUFFLE_ORDER, Bundle.EMPTY),
			Bundle().apply {
				putIntArray(ExoStateHolder.KEY_SHUFFLE_ORDER, IntArray(0))
			}
		)
	}

	private fun appendedShuffleOrder(
		state: PlayerUiState,
		songs: List<DomainSong>
	): List<Int> {
		if (!state.isShuffleEnabled || songs.isEmpty()) return emptyList()
		if (state.queue.isEmpty()) return shuffledOrder(songs.size, 0)

		val base = state.shuffleOrder.takeIf { isValidShuffleOrder(it, state.queue.size) }
			?: shuffledOrder(state.queue.size, state.currentIndex.coerceAtLeast(0))
		return base + songs.indices.map { state.queue.size + it }
	}

	private fun insertedShuffleOrder(
		state: PlayerUiState,
		insertAt: Int,
		songs: List<DomainSong>
	): List<Int> {
		if (!state.isShuffleEnabled || songs.isEmpty()) return emptyList()
		if (state.queue.isEmpty()) return shuffledOrder(songs.size, 0)

		val base = state.shuffleOrder.takeIf { isValidShuffleOrder(it, state.queue.size) }
			?: shuffledOrder(state.queue.size, state.currentIndex.coerceAtLeast(0))
		val shifted = base.map { if (it >= insertAt) it + songs.size else it }
		val currentDisplay = base.indexOf(state.currentIndex)
		val displayInsert = (if (currentDisplay >= 0) currentDisplay + 1 else shifted.size)
			.coerceIn(0, shifted.size)
		val newIndices = songs.indices.map { insertAt + it }

		return shifted.toMutableList().apply { addAll(displayInsert, newIndices) }
	}

	private fun checkAndAutoFillQueue() {
		if (!preferenceManager.autoFillQueue) return
		if (autoFillJob?.isActive == true) return

		val state = uiState.value
		if (state.activeQueue.isEmpty()) return

		val remainingCount = state.activeQueue.size - state.activeIndex

		if (remainingCount <= 1) {
			autoFillJob = scope.launch {
				val randomSongs = runCatching {
					songRepository.getRandomSongsList(1)
				}.onFailure { error ->
					Logger.w(TAG, "checkAndAutoFillQueue failed to fetch random songs", error)
				}.getOrNull().orEmpty()

				if (randomSongs.isEmpty()) return@launch

				val playerBeforeAppend = controller
				val wasEndedWithAutoPlay = playerBeforeAppend != null &&
					playerBeforeAppend.isConnected &&
					playerBeforeAppend.playbackState == Player.STATE_ENDED &&
					playerBeforeAppend.playWhenReady &&
					playerBeforeAppend.playerError == null

				val firstAddedNormalIndex = appendSongsToQueueInternal(randomSongs, notify = false)
				if (wasEndedWithAutoPlay && firstAddedNormalIndex != null) {
					val activePlayer = controller
					if (
						activePlayer != null &&
						activePlayer.isConnected &&
						activePlayer.playbackState == Player.STATE_ENDED &&
						activePlayer.playWhenReady &&
						firstAddedNormalIndex in 0 until activePlayer.mediaItemCount
					) {
						Logger.i(
							TAG,
							"checkAndAutoFillQueue: advancing from STATE_ENDED to auto-filled index=$firstAddedNormalIndex"
						)
						_progressFlow.value = 0f
						_uiState.update { it.copy(isPaused = false) }
						activePlayer.seekTo(firstAddedNormalIndex, 0L)
						activePlayer.prepare()
						activePlayer.play()
					}
				}
			}
		}
	}

	fun checkDuplicate(
		songId: String,
		preferenceManager: PreferenceManager
	): Boolean {
		return !preferenceManager.shushQueueDuplicateDialog && uiState.value.queue.any { it.id == songId }
	}

	private suspend fun restoreState() {
		val savedState = stateRepository.state.first()
			.copy(isPaused = true, isActuallyPlaying = false, isLoading = false)
			.withValidShuffleOrder()
		_progressFlow.value = savedState.progress.coerceIn(0f, 1f)
		_uiState.value = savedState
		syncPlayerWithState(savedState)
		checkAndAutoFillQueue()
	}

	private fun PlayerUiState.withValidShuffleOrder(): PlayerUiState {
		val order = if (isShuffleEnabled && queue.isNotEmpty()) {
			shuffleOrder.takeIf { isValidShuffleOrder(it, queue.size) }
				?: shuffledOrder(queue.size, currentIndex.coerceAtLeast(0))
		} else {
			emptyList()
		}
		return if (order == shuffleOrder) this else copy(shuffleOrder = order)
	}

	private fun observeAndSaveState() = scope.launch {
		uiState
			.distinctUntilChanged { old, new ->
				old.currentIndex == new.currentIndex &&
					old.queue == new.queue &&
					old.shuffleOrder == new.shuffleOrder &&
					old.isPaused == new.isPaused &&
					old.repeatMode == new.repeatMode &&
					old.isShuffleEnabled == new.isShuffleEnabled
			}
			.collect { state ->
				stateRepository.setState(state.copy(progress = _progressFlow.value))
			}

	}

	// just because I hate writing boilerplate every single line
	private fun launch(
		context: CoroutineContext = Dispatchers.Main,
		block: suspend CoroutineScope.() -> Unit
	) {
		scope.launch(
			context = context,
			block = block
		)
	}

	private fun cancelPendingErrorRecovery(resetCounters: Boolean) {
		errorRecoveryJob?.cancel()
		errorRecoveryJob = null
		pendingUnexpectedEndedRecoveryTransition = false
		if (resetCounters) {
			recoveryState = PlaybackRecoveryPolicy.onPlaybackSuccess()
			consecutiveUnexpectedEndedCount = 0
		}
	}

	private fun resetRecoveryState() {
		if (
			errorRecoveryJob != null ||
			recoveryState != PlaybackRecoveryState() ||
			consecutiveUnexpectedEndedCount != 0
		) {
			cancelPendingErrorRecovery(resetCounters = true)
		}
	}

	private fun evictCurrentSongUrlCache(songId: String?) {
		val cleanId = songId?.trim().orEmpty()
		if (cleanId.isEmpty() || cleanId.startsWith("device:") || cleanId.startsWith("radio_")) {
			return
		}
		val (bitrateKbps, format) = NavicDataSource.getCurrentQuality(
			preferenceManager,
			connectivityManager
		)
		val urlCacheKey = "$cleanId|$bitrateKbps|${format.orEmpty()}"
		val removed = sessionManager.ttlLruCache.remove(urlCacheKey)
		if (removed != null) {
			Logger.i(TAG, "evicted cached stream URL for key=$urlCacheKey")
		}
	}

	private suspend fun evictCurrentSongStreamCache(songId: String?) {
		val cleanId = songId?.trim().orEmpty()
		if (!NavicDataSource.isRemoteStreamSongId(cleanId)) {
			return
		}
		val (bitrateKbps, format) = NavicDataSource.getCurrentQuality(
			preferenceManager,
			connectivityManager
		)
		val cacheKey = streamCacheManager.keyFor(cleanId, bitrateKbps, format)
		withContext(Dispatchers.IO) {
			runCatching {
				streamCacheManager.cache.removeResource(cacheKey)
				Logger.w(
					TAG,
					"evicted SimpleCache resource for key=$cacheKey due to POSITION_OUT_OF_RANGE"
				)
			}.onFailure { error ->
				Logger.w(TAG, "failed to evict SimpleCache resource for key=$cacheKey", error)
			}
		}
	}

	private fun ensureControllerConnected(
		pendingState: PlayerUiState? = null,
		forceReplaceTimeline: Boolean = false
	): MediaController? {
		val current = controller
		if (current != null && current.isConnected) {
			return current
		}
		Logger.w(
			TAG,
			"MediaController not connected (null=${current == null}, connected=${current?.isConnected == true}), triggering reconnect"
		)
		if (current != null && !current.isConnected) {
			controller = null
			connectionGate.clearCurrent()
		}
		if (pendingState != null && pendingState.queue.isNotEmpty()) {
			pendingSyncState = pendingState
			pendingSyncForceReplace = pendingSyncForceReplace || forceReplaceTimeline
		} else if (pendingSyncState == null) {
			val state = _uiState.value
			if (state.queue.isNotEmpty()) {
				pendingSyncState = state.copy(progress = _progressFlow.value)
			}
		}
		reconnectAttemptCount = 0
		connectService()
		return null
	}

	private fun connectService(): Unit {
		scope.launch(Dispatchers.Main.immediate) {
			if (controller?.isConnected == true) return@launch
			if (connectionGate.hasInFlightConnect { it.isDone }) return@launch
			reconnectJob?.cancel()
			reconnectJob = null

			val sessionToken = ExoStateHolder.newSessionToken(application)
			val future = MediaController.Builder(application, sessionToken)
				.setListener(object : MediaController.Listener {
					override fun onDisconnected(controller: MediaController) {
						handleControllerDisconnected(controller)
					}
				})
				.buildAsync()
			connectionGate.beginConnect(future)

			future.addListener(
				{ onControllerFutureReady(future) },
				ContextCompat.getMainExecutor(application)
			)
		}
	}

	private fun onControllerFutureReady(future: ListenableFuture<MediaController>) {
		val isCurrentRequest = connectionGate.completeConnect(future)
		if (!isCurrentRequest) {
			runCatching { MediaController.releaseFuture(future) }
			return
		}
		val connectedController = runCatching { future.get() }
			.onFailure { error ->
				Logger.e(TAG, "Failed to connect MediaController", error)
				connectionGate.failConnect(future)
				scheduleReconnect()
			}
			.getOrNull()
			?: return

		if (!connectedController.isConnected) {
			Logger.w(TAG, "Connected MediaController reported isConnected=false, scheduling reconnect")
			connectionGate.failConnect(future)
			runCatching { MediaController.releaseFuture(future) }
			scheduleReconnect()
			return
		}

		reconnectAttemptCount = 0
		controller = connectedController
		Logger.i(
			TAG,
			"MediaController connected (mediaItemCount=${connectedController.mediaItemCount})"
		)
		setupController(connectedController)
	}

	private fun handleControllerDisconnected(disconnectedController: MediaController): Unit = launch {
		val matchesCurrent = controller === disconnectedController
		Logger.w(
			TAG,
			"MediaController disconnected (matchesCurrent=$matchesCurrent, queueSize=${_uiState.value.queue.size})"
		)
		if (!matchesCurrent && controller?.isConnected == true) {
			return@launch
		}
		if (matchesCurrent) {
			controller = null
			connectionGate.clearCurrent()
		}
		cancelPendingErrorRecovery(resetCounters = false)

		val currentState = _uiState.value
		if (currentState.queue.isNotEmpty() && pendingSyncState == null) {
			pendingSyncState = currentState.copy(progress = _progressFlow.value)
		}
		_uiState.update {
			it.copy(
				isPaused = true,
				isActuallyPlaying = false,
				isLoading = false
			)
		}
		scheduleReconnect()
	}

	private fun scheduleReconnect() {
		if (
			controller?.isConnected == true ||
			connectionGate.hasInFlightConnect { it.isDone } ||
			reconnectJob?.isActive == true
		) {
			return
		}
		if (reconnectAttemptCount >= PlaybackRecoveryPolicy.MAX_AUTO_RECONNECT_ATTEMPTS) {
			Logger.e(
				TAG,
				"Stopped auto-reconnecting MediaController after $reconnectAttemptCount failed attempts; manual action will retry"
			)
			return
		}
		reconnectAttemptCount += 1
		val delayMs = PlaybackRecoveryPolicy.reconnectDelayMs(reconnectAttemptCount)
		Logger.w(
			TAG,
			"Scheduling MediaController reconnect in ${delayMs}ms (attempt=$reconnectAttemptCount)"
		)
		reconnectJob = scope.launch {
			delay(delayMs)
			reconnectJob = null
			connectService()
		}
	}

	private fun setupController(targetController: MediaController): Unit = launch {
		if (controller !== targetController) return@launch
		targetController.apply {
			addListener(object : Player.Listener {
				override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
					if (controller !== targetController) return
					if (pendingUnexpectedEndedRecoveryTransition) {
						pendingUnexpectedEndedRecoveryTransition = false
					} else {
						consecutiveUnexpectedEndedCount = 0
					}
					pendingSeekHoldUntilMs = 0L
					updatePlaybackState()
					skipUnavailableSong()
					triggerPreloadForCurrentSong(
						forceRestart = true,
						anchorPositionMs = targetController.currentPosition.coerceAtLeast(0L)
					)
					ensureProgressAndBufferLoop(immediate = true)
					checkAndAutoFillQueue()
				}

				override fun onIsPlayingChanged(isPlaying: Boolean) {
					if (controller !== targetController) return
					if (isPlaying) {
						consecutiveUnexpectedEndedCount = 0
						pendingUnexpectedEndedRecoveryTransition = false
						resetRecoveryState()
					}
					_uiState.update { it.copy(isActuallyPlaying = targetController.isPlaying) }
					ensureProgressAndBufferLoop(immediate = isPlaying)

					val currentSong = _uiState.value.currentSong
					val displayArtist = currentSong?.artists?.joinToString { it.name }
						?.ifBlank { currentSong.artistName }

					val intent =
						Intent("${application.packageName}.NOW_PLAYING_UPDATED").apply {
							setPackage(application.packageName)
							putExtra("isPlaying", isPlaying)
							putExtra(
								"title",
								currentSong?.title ?: "Unknown song"
							)
							putExtra(
								"artist",
								displayArtist ?: "Unknown artist"
							)
							putExtra(
								"artUrl",
								currentSong?.coverArtId?.let { id ->
									downloadManager.getCoverArtFile(id)
										?.toUri()
										?.toString()
										?: sessionManager.getCoverArtUrl(id)
								})
						}

					application.sendBroadcast(intent)
					updatePlaybackState()
				}

				override fun onPlaybackStateChanged(playbackState: Int) {
					if (controller !== targetController) return
					if (playbackState == Player.STATE_READY && targetController.isPlaying) {
						consecutiveUnexpectedEndedCount = 0
						pendingUnexpectedEndedRecoveryTransition = false
						resetRecoveryState()
					}
					if (playbackState == Player.STATE_ENDED) {
						val state = _uiState.value
						val currentNormalIndex = targetController.currentMediaItemIndex
							.takeIf { it in state.queue.indices }
							?: state.currentIndex
						val timelineMatches = doesTimelineMatchQueue(targetController, state.queue)
						val unexpectedEndedAction = PlaybackRecoveryPolicy.resolveUnexpectedEndedAction(
							playWhenReady = targetController.playWhenReady,
							hasPlayerError = targetController.playerError != null,
							repeatMode = targetController.repeatMode,
							currentNormalIndex = currentNormalIndex,
							queueSize = state.queue.size,
							mediaItemCount = targetController.mediaItemCount,
							timelineMatchesQueue = timelineMatches,
							isShuffled = state.isShuffled,
							shuffleOrder = state.shuffleOrder,
							consecutiveRecoveryCount = consecutiveUnexpectedEndedCount
						)
						if (unexpectedEndedAction is UnexpectedEndedAction.AdvanceToIndex) {
							consecutiveUnexpectedEndedCount += 1
							val nextNormalIndex = unexpectedEndedAction.normalIndex
							val needsTimelineResync = unexpectedEndedAction.needsTimelineResync
							Logger.w(
								TAG,
								"Unexpected STATE_ENDED while queue still has next track, recovering: " +
									"songId=${state.currentSong?.id}, title=${state.currentSong?.title}, " +
									"uiCurrentIndex=${state.currentIndex}, currentNormalIndex=$currentNormalIndex, " +
									"activeIndex=${state.activeIndex}, activeQueueSize=${state.activeQueue.size}, " +
									"isShuffled=${state.isShuffled}, playerIndex=${targetController.currentMediaItemIndex}, " +
									"playerCount=${targetController.mediaItemCount}, timelineMatches=$timelineMatches, " +
									"hasNext=${targetController.hasNextMediaItem()}, repeatMode=${targetController.repeatMode}, " +
									"playWhenReady=${targetController.playWhenReady}, " +
									"nextNormalIndex=$nextNormalIndex, needsTimelineResync=$needsTimelineResync, " +
									"consecutiveUnexpectedEndedCount=$consecutiveUnexpectedEndedCount, " +
									"playerError=${targetController.playerError?.errorCodeName}"
							)
							_progressFlow.value = 0f
							pendingUnexpectedEndedRecoveryTransition = true
							if (needsTimelineResync) {
								syncPlayerWithState(
									state.copy(
										currentIndex = nextNormalIndex,
										currentSong = state.queue.getOrNull(nextNormalIndex),
										isPaused = false,
										progress = 0f
									),
									forceReplace = true
								)
							} else {
								if (state.isShuffled) {
									pushShuffleOrder(state.shuffleOrder, state.queue)
								}
								_uiState.update {
									it.copy(
										currentIndex = nextNormalIndex,
										currentSong = it.queue.getOrNull(nextNormalIndex),
										isPaused = false,
										progress = 0f
									)
								}
								targetController.seekTo(nextNormalIndex, 0L)
								targetController.prepare()
								targetController.play()
							}
							return
						}
						if (state.activeIndex in 0 until (state.activeQueue.size - 1)) {
							Logger.w(
								TAG,
								"Unexpected STATE_ENDED while queue still has next track (recovery skipped): " +
									"songId=${state.currentSong?.id}, title=${state.currentSong?.title}, " +
									"uiCurrentIndex=${state.currentIndex}, activeIndex=${state.activeIndex}, " +
									"activeQueueSize=${state.activeQueue.size}, isShuffled=${state.isShuffled}, " +
									"playerIndex=${targetController.currentMediaItemIndex}, " +
									"playerCount=${targetController.mediaItemCount}, " +
									"hasNext=${targetController.hasNextMediaItem()}, " +
									"repeatMode=${targetController.repeatMode}, " +
									"playWhenReady=${targetController.playWhenReady}, " +
									"consecutiveUnexpectedEndedCount=$consecutiveUnexpectedEndedCount, " +
									"playerError=${targetController.playerError?.errorCodeName}"
							)
						}
					}
					_uiState.update {
						it.copy(
							isLoading = playbackState == Player.STATE_BUFFERING,
							isActuallyPlaying = targetController.isPlaying,
							isPaused = PlaybackRecoveryPolicy.isPlayerPaused(
								playWhenReady = targetController.playWhenReady,
								playbackState = playbackState
							)
						)
					}
					updatePlaybackState()
					ensureProgressAndBufferLoop(immediate = false)
				}

				override fun onPlayerError(error: PlaybackException) {
					if (controller !== targetController) return
					handlePlayerError(targetController, error)
				}

				override fun onPositionDiscontinuity(
					oldPosition: Player.PositionInfo,
					newPosition: Player.PositionInfo,
					reason: Int
				) {
					if (controller !== targetController) return
					if (reason == Player.DISCONTINUITY_REASON_SEEK) {
						pendingSeekHoldUntilMs = 0L
						updateProgress()
						triggerPreloadForCurrentSong(
							forceRestart = true,
							anchorPositionMs = newPosition.positionMs.coerceAtLeast(0L)
						)
						ensureProgressAndBufferLoop(immediate = true)
					}
				}

				override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
					if (controller !== targetController) return
					updatePlaybackState()
				}

				override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
					if (controller !== targetController) return
					if (shuffleModeEnabled) {
						val state = _uiState.value
						val anchorIndex = targetController.currentMediaItemIndex
							.takeIf { it in state.queue.indices }
							?: state.currentIndex.coerceAtLeast(0)
						val order = if (!state.isShuffleEnabled || !isValidShuffleOrder(
								state.shuffleOrder,
								state.queue.size
							)
						) {
							if (state.queue.isEmpty()) emptyList()
							else shuffledOrder(
								state.queue.size,
								anchorIndex
							)
						} else {
							state.shuffleOrder
						}
						_uiState.update { it.copy(isShuffleEnabled = true, shuffleOrder = order) }
						pushShuffleOrder(order, state.queue)
					} else {
						_uiState.update {
							it.copy(
								isShuffleEnabled = false,
								shuffleOrder = emptyList()
							)
						}
						clearShuffleOrder()
					}
				}

				override fun onRepeatModeChanged(repeatMode: Int) {
					if (controller !== targetController) return
					_uiState.update { it.copy(repeatMode = repeatMode) }
				}

				override fun onTracksChanged(tracks: Tracks) {
					if (controller !== targetController) return
					updatePlaybackProperties(tracks)
				}

				override fun onTimelineChanged(timeline: Timeline, reason: Int) {
					if (controller !== targetController) return
					updatePlaybackState()
					val state = _uiState.value
					if (
						state.isShuffled &&
						timeline.windowCount == state.queue.size &&
						doesTimelineMatchQueue(targetController, state.queue)
					) {
						val currentTimelineOrder = ShuffleOrderSync.extractTimelineShuffleOrder(timeline)
						val expectedOrder = state.shuffleOrder.toIntArray()
						if (!currentTimelineOrder.contentEquals(expectedOrder)) {
							Logger.w(
								TAG,
								"onTimelineChanged(): timeline shuffle order diverged from UI state " +
									"(reason=$reason, size=${state.queue.size}), repushing desired shuffle order"
							)
							pushShuffleOrder(state.shuffleOrder, state.queue)
						}
					}
				}

				override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
					if (controller !== targetController) return
					val currentSong = _uiState.value.currentSong ?: return
					if (currentSong.id.startsWith("radio_")) {
						val rawTitle = mediaMetadata.title?.toString()?.takeIf { it.isNotBlank() }
						val rawArtist = mediaMetadata.artist?.toString()
							?.takeIf { it.isNotBlank() && it != "Live Radio" }
							?: mediaMetadata.subtitle?.toString()
								?.takeIf { it.isNotBlank() && it != "Live Radio" }

						val updatedSong = if (rawTitle != null) {
							val parts = rawTitle.split(" - ", limit = 2)
							if (parts.size == 2) {
								currentSong.copy(
									artistName = parts[0].trim(),
									title = parts[1].trim()
								)
							} else if (rawArtist != null) {
								currentSong.copy(
									title = rawTitle,
									artistName = rawArtist
								)
							} else {
								currentSong.copy(
									title = rawTitle,
									artistName = "Live Radio"
								)
							}
						} else {
							currentSong
						}

						if (updatedSong != currentSong) {
							_uiState.update { state ->
								val updatedQueue = state.queue.map { song ->
									if (song.id == currentSong.id) updatedSong else song
								}
								state.copy(
									currentSong = updatedSong,
									queue = updatedQueue
								)
							}
							updatePlaybackState()
						}
					}
				}
			})

			downloadManager.allDownloads.first()
			if (controller !== targetController) return@launch
			pendingSyncState?.let { state ->
				val forceReplace = pendingSyncForceReplace
				pendingSyncState = null
				pendingSyncForceReplace = false
				syncPlayerWithState(state, forceReplace = forceReplace)
			}
			checkAndAutoFillQueue()
		}
	}

	private fun handlePlayerError(player: MediaController, error: PlaybackException) {
		cancelPendingErrorRecovery(resetCounters = false)

		val state = _uiState.value
		val currentIndex = player.currentMediaItemIndex
		val currentSong = state.queue.getOrNull(currentIndex) ?: state.currentSong
		val currentMediaId = player.currentMediaItem?.mediaId ?: currentSong?.id
		val currentTitle = currentSong?.title?.takeIf { it.isNotBlank() }
			?: player.currentMediaItem?.mediaMetadata?.title?.toString()?.takeIf { it.isNotBlank() }
			?: "当前曲目"

		Logger.e(
			TAG,
			"onPlayerError: songId=$currentMediaId, title=$currentTitle, " +
				"index=$currentIndex/${player.mediaItemCount}, " +
				"playbackState=${PlaybackRecoveryPolicy.playbackStateName(player.playbackState)}, " +
				"playWhenReady=${player.playWhenReady}, " +
				"errorCode=${error.errorCodeName}(${error.errorCode}), " +
				"message=${error.message}",
			error
		)

		val isPositionOutOfRange =
			error.errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
				NavicDataSource.isPositionOutOfRangeError(error)

		evictCurrentSongUrlCache(currentMediaId)
		if (isPositionOutOfRange) {
			_bufferedProgressFlow.value = 0f
			_isCurrentSongFullyCachedFlow.value = false
			scope.launch {
				evictCurrentSongStreamCache(currentMediaId)
			}
		}
		_uiState.update {
			it.copy(
				isPaused = true,
				isActuallyPlaying = false,
				isLoading = false
			)
		}

		val skipTarget = PlaybackRecoveryPolicy.resolveAutoSkipTarget(
			hasNextMediaItem = player.hasNextMediaItem(),
			mediaItemCount = player.mediaItemCount,
			activeIndex = state.activeIndex,
			activeQueueSize = state.activeQueue.size,
			isShuffled = state.isShuffled,
			shuffleOrder = state.shuffleOrder
		)
		val trackKey = currentMediaId?.takeIf { it.isNotBlank() } ?: "index:$currentIndex"
		val decision = PlaybackRecoveryPolicy.onPlaybackError(
			state = recoveryState,
			mediaId = trackKey,
			hasNextTrack = skipTarget != NextTrackAction.NoOp,
			playWhenReady = player.playWhenReady
		)
		recoveryState = decision.nextState

		when (val action = decision.action) {
			PlaybackRecoveryAction.IdleNoAutoRecover -> {
				Logger.i(
					TAG,
					"onPlayerError: playWhenReady=false, skipping auto-recovery for songId=$currentMediaId"
				)
			}

			is PlaybackRecoveryAction.RetryCurrentTrack -> {
				Logger.w(
					TAG,
					"onPlayerError: scheduling retry #${recoveryState.sameTrackRetryCount} " +
						"for songId=$currentMediaId in ${action.delayMs}ms"
				)
				val expectedMediaId = currentMediaId
				val expectedIndex = currentIndex
				errorRecoveryJob = scope.launch {
					delay(action.delayMs)
					errorRecoveryJob = null
					val activePlayer = controller ?: return@launch
					if (activePlayer !== player || !activePlayer.isConnected) return@launch
					val activeMediaId = activePlayer.currentMediaItem?.mediaId ?: _uiState.value.currentSong?.id
					val isSameTrack = if (!expectedMediaId.isNullOrBlank()) {
						activeMediaId == expectedMediaId
					} else {
						activePlayer.currentMediaItemIndex == expectedIndex
					}
					if (!isSameTrack) return@launch
					if (activePlayer.playbackState == Player.STATE_IDLE || activePlayer.playerError != null) {
						Logger.i(
							TAG,
							"onPlayerError: executing automatic retry for songId=$activeMediaId"
						)
						evictCurrentSongUrlCache(activeMediaId)
						if (isPositionOutOfRange) {
							evictCurrentSongStreamCache(activeMediaId)
						}
						_uiState.update { it.copy(isPaused = false) }
						activePlayer.prepare()
						activePlayer.play()
					}
				}
			}

			PlaybackRecoveryAction.SkipToNextTrack -> {
				Logger.w(
					TAG,
					"onPlayerError: retry exhausted for songId=$currentMediaId, " +
						"auto-skipping to next track (consecutiveSkips=${recoveryState.consecutiveAutoSkipCount}, target=$skipTarget)"
				)
				snackBarManager.show("《${currentTitle}》播放异常，已自动切换下一首")
				when (skipTarget) {
					NextTrackAction.SeekToNextMediaItem -> {
						player.seekToNextMediaItem()
					}
					is NextTrackAction.SeekToIndex -> {
						_progressFlow.value = 0f
						player.seekTo(skipTarget.normalIndex, 0L)
					}
					NextTrackAction.NoOp -> return
				}
				_uiState.update { it.copy(isPaused = false) }
				player.prepare()
				player.play()
			}

			is PlaybackRecoveryAction.StopWithError -> {
				Logger.e(
					TAG,
					"onPlayerError: stopping auto-recovery for songId=$currentMediaId " +
						"(reachedSkipLimit=${action.reachedSkipLimit}, consecutiveSkips=${recoveryState.consecutiveAutoSkipCount})"
				)
				snackBarManager.show("播放出错（${error.errorCodeName}），请检查网络或手动切换")
			}
		}
	}

	/**
	 * strategically skip around in the queue until the
	 * current song is available while avoiding infinite
	 * loops
	 *
	 * this **INTENTIONALLY** does not check for if the song
	 * is not downloaded and if the device is offline
	 *
	 * this used to check for that but because there have
	 * been cases where the device is falsely identified
	 * as being offline that's no longer the case, so we
	 * just try to play the song anyway
	 */
	private fun skipUnavailableSong() {
		val state = _uiState.value
		val queue = state.activeQueue
		val currentIdx = state.activeIndex
		if (currentIdx !in queue.indices) return
		val currentSong = queue[currentIdx]
		if (!isExplicit(currentSong)) return
		Logger.i("MediaPlayer", "trying to skip unavailable song")

		// look for the next available song, wrapping around, but stop before
		// we loop back past our own starting point
		val nextAvailableIdx = (1..queue.size)
			.map { offset -> (currentIdx + offset) % queue.size }
			.firstOrNull { index -> !isExplicit(queue[index]) }

		if (nextAvailableIdx == null) {
			Logger.i(
				"MediaPlayer",
				"pausing because this song is unavailable and there isn't anything to skip to"
			)
			controller?.pause()
			return
		}

		val nextNormalIdx =
			if (state.isShuffled) state.shuffleOrder[nextAvailableIdx] else nextAvailableIdx

		if (nextAvailableIdx <= currentIdx) {
			Logger.i(
				"MediaPlayer",
				"skipping and pausing because the last song in the queue was unavailable"
			)
			controller?.seekTo(nextNormalIdx, 0L)
			controller?.pause()
		} else {
			// just skip to the next song
			controller?.seekTo(nextNormalIdx, 0L)
		}
	}

	private fun refreshCurrentCollection(albumId: String) {
		if (loadingCollectionId == albumId) return
		loadingCollectionId = albumId

		scope.launch {
			runCatching {
				val album = albumDao.getAlbumById(albumId)

				_uiState.update { it.copy(currentCollection = album?.toDomainModel()) }
			}.onFailure {
				loadingCollectionId = null
			}
		}
	}

	private fun updatePlaybackState() {
		val controller = controller ?: return
		val index = controller.currentMediaItemIndex
		if (index == C.INDEX_UNSET) return

		val currentSong = _uiState.value.queue.getOrNull(index)

		val derivedCollection = currentSong?.let { song ->
			val stateCollection = _uiState.value.currentCollection

			if (stateCollection?.id == song.albumId.toString()) {
				stateCollection
			} else {
				refreshCurrentCollection(song.albumId.toString())
				null
			}
		}

		_uiState.update { state ->
			state.copy(
				currentIndex = index,
				currentSong = currentSong,
				currentCollection = derivedCollection ?: state.currentCollection,
				isPaused = PlaybackRecoveryPolicy.isPlayerPaused(
					playWhenReady = controller.playWhenReady,
					playbackState = controller.playbackState
				),
				isActuallyPlaying = controller.isPlaying,
				isShuffleEnabled = controller.shuffleModeEnabled,
				repeatMode = controller.repeatMode
			)
		}
		applyAudioGain()
		updateProgress()
	}

	private fun applyAudioGain() = audioGainManager.apply {
		setAmplifierValues(preferenceManager.rgAmpGain, preferenceManager.ampGain)

		if (preferenceManager.replayGainMode != ReplayGainMode.Off) {
			val currentSong = _uiState.value.currentSong
			val replayGain = currentSong?.replayGain

			if (replayGain != null) {
				setReplayGainMetadata(replayGain)

				if (preferenceManager.replayGainMode != ReplayGainMode.Dynamic) {
					applyGainMode(preferenceManager.replayGainMode)
				} else {
					if (_uiState.value.queue.all { it.albumId == currentSong.albumId }) {
						applyGainMode(ReplayGainMode.Album)
					} else {
						applyGainMode(ReplayGainMode.Track)
					}
				}

				return@apply
			}

			setReplayGainMetadata(null)
			return@apply
		}
		resetGain()
	}

	fun syncPlayerWithState(state: PlayerUiState, forceReplace: Boolean = false): Unit = launch {
		val player = controller?.takeIf { it.isConnected }

		if (player == null) {
			pendingSyncState = state
			pendingSyncForceReplace = pendingSyncForceReplace || forceReplace
			connectService()
			return@launch
		}

		if (state.queue.isEmpty()) {
			if (forceReplace) {
				clearShuffleOrder()
				player.clearMediaItems()
			}
			updatePlaybackState()
			return@launch
		}

		if (!forceReplace && player.mediaItemCount > 0 && doesTimelineMatchQueue(player, state.queue)) {
			updatePlaybackState()
			if (state.isShuffleEnabled) {
				ensureShuffleOrder()
			} else {
				clearShuffleOrder()
			}
			if (!state.isPaused) {
				if (PlaybackRecoveryPolicy.needsPrepare(player.playbackState, player.playerError != null)) {
					player.prepare()
				}
				player.play()
			}
			triggerPreloadForCurrentSong(
				forceRestart = false,
				anchorPositionMs = player.currentPosition.coerceAtLeast(0L)
			)
			ensureProgressAndBufferLoop(immediate = true)
			return@launch
		}

		val mediaItems = withContext(Dispatchers.Default) {
			state.queue.map { it.toMediaItem() }
		}

		val index = if (state.currentIndex in mediaItems.indices) {
			state.currentIndex
		} else {
			0
		}
		val order = if (state.isShuffleEnabled && mediaItems.isNotEmpty()) {
			state.shuffleOrder.takeIf { isValidShuffleOrder(it, mediaItems.size) }
				?: shuffledOrder(mediaItems.size, index)
		} else {
			emptyList()
		}
		if (order != state.shuffleOrder) {
			_uiState.update { it.copy(shuffleOrder = order) }
		}

		val songDurationMs = state.queue.getOrNull(index)?.duration?.inWholeMilliseconds ?: 0L
		val savedProgress = state.progress.coerceIn(0f, 1f)
		val savedPosition = if (songDurationMs > 0) {
			(savedProgress * songDurationMs).toLong()
		} else {
			0L
		}
		val preservedPosition = if (
			!forceReplace &&
			player.currentMediaItem?.mediaId == state.queue.getOrNull(index)?.id &&
			player.currentPosition > 0L
		) {
			player.currentPosition.coerceAtLeast(0L)
		} else {
			null
		}
		val position = preservedPosition ?: savedPosition
		val progress = if (preservedPosition != null) {
			val effectiveDurationMs = songDurationMs.takeIf { it > 0L }
				?: player.effectiveDurationMs().takeIf { it > 0L }
				?: 0L
			if (effectiveDurationMs > 0L) {
				(preservedPosition.toFloat() / effectiveDurationMs.toFloat()).coerceIn(0f, 1f)
			} else {
				savedProgress
			}
		} else {
			savedProgress
		}
		_progressFlow.value = progress

		player.apply {
			setMediaItems(mediaItems, index, position)
			if (order.isNotEmpty()) {
				pushShuffleOrder(order, state.queue)
			} else {
				clearShuffleOrder()
			}

			shuffleModeEnabled = state.isShuffleEnabled
			repeatMode = state.repeatMode
			playbackParameters = PlaybackParameters(state.playbackSpeed)
			prepare()
			if (!state.isPaused) {
				play()
			}
		}
		triggerPreloadForCurrentSong(forceRestart = false, anchorPositionMs = position)
		ensureProgressAndBufferLoop(immediate = true)
	}

	fun refreshStreamPreload() {
		triggerPreloadForCurrentSong(
			forceRestart = true,
			anchorPositionMs = controller?.currentPosition?.coerceAtLeast(0L) ?: 0L
		)
		ensureProgressAndBufferLoop(immediate = true)
	}

	private fun triggerPreloadForCurrentSong(
		forceRestart: Boolean,
		anchorPositionMs: Long = 0L
	) {
		val state = _uiState.value
		val song = state.currentSong
		if (song == null || isExplicit(song)) {
			lastPreloadedSongId = null
			streamPreloadManager.cancel()
			return
		}
		if (!forceRestart && lastPreloadedSongId == song.id) {
			return
		}
		val isSameSongReanchor = forceRestart && lastPreloadedSongId == song.id
		lastPreloadedSongId = song.id
		val playbackBitrateKbps = state.playbackBitrate?.takeIf { it > 0 }?.div(1000)
		val totalBytes = song.fileSize.takeIf { it > 0L }
		val durationMs = song.duration.inWholeMilliseconds
			.takeIf { it > 0L }
			?: controller?.effectiveDurationMs()?.takeIf { it > 0L }
			?: 0L
		val bitrateKbps = song.bitRate?.takeIf { it > 0 } ?: playbackBitrateKbps
		val safeAnchorMs = anchorPositionMs.coerceAtLeast(0L)
		if (isSameSongReanchor) {
			streamPreloadManager.reanchor(
				songId = song.id,
				totalBytes = totalBytes,
				durationMs = durationMs,
				bitrateKbps = bitrateKbps,
				anchorPositionMs = safeAnchorMs
			)
		} else {
			streamPreloadManager.preload(
				songId = song.id,
				totalBytes = totalBytes,
				durationMs = durationMs,
				bitrateKbps = bitrateKbps,
				anchorPositionMs = safeAnchorMs
			)
		}
	}

	private fun Player.effectiveDurationMs(): Long {
		return duration.takeIf { it > 0 }
			?: currentMediaItem?.mediaMetadata?.durationMs
			?: 0L
	}

	private data class PlaybackPollSnapshot(
		val isPlaying: Boolean,
		val isBuffering: Boolean,
		val isTransferring: Boolean,
		val isPreloading: Boolean,
		val speedBytesPerSec: Long
	)

	private fun ensureProgressAndBufferLoop(immediate: Boolean = false) {
		if (!immediate && progressLoopJob?.isActive == true) return
		progressLoopJob?.cancel()
		progressLoopJob = scope.launch {
			while (true) {
				val snapshot = refreshProgressAndBufferSnapshot()
				val shouldContinue = snapshot.isPlaying ||
					snapshot.isBuffering ||
					snapshot.isTransferring ||
					snapshot.isPreloading ||
					snapshot.speedBytesPerSec > 0L
				if (!shouldContinue) break
				delay(250.milliseconds)
			}
		}
	}

	private suspend fun refreshProgressAndBufferSnapshot(): PlaybackPollSnapshot {
		val player = controller
		val state = _uiState.value
		val song = state.currentSong
		val isPlaying = player?.isPlaying == true
		val isBuffering = player?.playbackState == Player.STATE_BUFFERING
		val currentPos = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
		val durationMs = player?.effectiveDurationMs() ?: 0L
		val bufferedPos = player?.bufferedPosition?.coerceAtLeast(0L) ?: 0L

		val nowMs = System.nanoTime() / 1_000_000L
		if (durationMs > 0L && nowMs >= pendingSeekHoldUntilMs) {
			val progress = (currentPos.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
			_progressFlow.value = progress
		}

		val speedBytesPerSec = playbackNetworkMonitor.currentBytesPerSecond()
		val isTransferring = playbackNetworkMonitor.isTransferring()
		_networkSpeedBytesPerSecFlow.value = speedBytesPerSec

		val exoBuffered = if (durationMs > 0L) {
			(bufferedPos.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
		} else {
			0f
		}

		val (bufferedProgress, isFullyCached) = when {
			song == null -> 0f to false
			song.id.startsWith("radio_") -> 0f to false
			song.id.startsWith("device:") -> 1f to true
			song.id in downloadManager.downloadedSongs.value -> 1f to true
			else -> {
				val playbackBitrateKbps = state.playbackBitrate?.takeIf { it > 0 }?.div(1000)
				val songBitrateKbps = song.bitRate?.takeIf { it > 0 } ?: playbackBitrateKbps
				val songTotalBytes = song.fileSize.takeIf { it > 0L }
				val songDurationMs = durationMs.takeIf { it > 0L } ?: song.duration.inWholeMilliseconds
				withContext(Dispatchers.IO) {
					if (downloadManager.getDownloadedFilePath(song.id) != null) {
						1f to true
					} else {
						val snapshot = streamPreloadManager.getBufferCacheSnapshot(
							songId = song.id,
							currentPositionMs = currentPos,
							totalBytes = songTotalBytes,
							durationMs = songDurationMs,
							bitrateKbps = songBitrateKbps
						)
						maxOf(exoBuffered, snapshot.contiguousBufferedEndFraction).coerceIn(0f, 1f) to
							snapshot.isFullyCached
					}
				}
			}
		}

		if (_uiState.value.currentSong?.id == song?.id) {
			_bufferedProgressFlow.value = bufferedProgress
			_isCurrentSongFullyCachedFlow.value = isFullyCached
		}

		return PlaybackPollSnapshot(
			isPlaying = isPlaying,
			isBuffering = isBuffering,
			isTransferring = isTransferring,
			isPreloading = streamPreloadManager.isPreloading(song?.id),
			speedBytesPerSec = speedBytesPerSec
		)
	}

	private fun updateProgress() = controller?.also { player ->
		val nowMs = System.nanoTime() / 1_000_000L
		if (nowMs < pendingSeekHoldUntilMs) return@also
		val duration = player.effectiveDurationMs()
		if (duration > 0) {
			val pos = player.currentPosition
			val progress = (pos.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
			_progressFlow.value = progress
		}
	}

	private suspend fun getEstimateBitrate(): Int? {
		val controller = controller ?: return null
		val duration =
			(controller.currentMediaItem?.mediaMetadata?.durationMs?.div(1000)) ?: return null

		_uiState.value.currentSong?.let { song ->
			val fileSize = runCatching {
				downloadManager.getDownloadedFilePath(song.id)?.toFile()
					?.length()
					?.takeIf { it > 0L }
			}.getOrNull()
				?: streamCacheManager.getSongFileSize(song.id)
				?: return NavicDataSource.getCurrentQuality(
					preferenceManager,
					connectivityManager
				).first.takeIf { it > 0 }?.times(1000)

			if (duration <= 0 || fileSize <= 0) return null
			return ((fileSize * 8) / duration).toInt()
		}
		return null
	}

	private fun String.toFile() = File(this)

	private fun updatePlaybackProperties(tracks: Tracks) {
		val audioGroups =
			tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
		if (audioGroups != null) {
			for (i in 0 until audioGroups.length) {
				if (audioGroups.isTrackSelected(i)) {
					val format = audioGroups.getTrackFormat(i)
					Logger.i("MediaPlayer", "active track format: $format")

					scope.launch(Dispatchers.IO) {
						// i don't like this but oh well
						val currentSong = _uiState.value.currentSong ?: return@launch
						val songMimeType = currentSong.mimeType
						val isOriginalFile =
							format.sampleMimeType == songMimeType || format.containerMimeType == songMimeType
						val fallbackBitrate = if (isOriginalFile) {
							currentSong.bitRate?.times(1000)
						} else {
							withContext(Dispatchers.Main) {
								getEstimateBitrate()
							}
						}

						_uiState.update { state ->
							state.copy(
								playbackBitrate = format.bitrate.takeIf { it != Format.NO_VALUE }
									?: fallbackBitrate,
								playbackSampleRate = format.sampleRate.takeIf { it != Format.NO_VALUE },
								playbackMimeType = format.sampleMimeType,
								playbackBitDepth = when (format.pcmEncoding) {
									C.ENCODING_PCM_8BIT -> 8
									C.ENCODING_PCM_16BIT -> 16
									C.ENCODING_PCM_24BIT -> 24
									C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 32
									else -> -1
								}
							)
						}
					}
					break
				}
			}
		}
	}

	private fun applyQueueMutationToPlayer(
		callerName: String,
		stateBefore: PlayerUiState,
		updatedState: PlayerUiState,
		applyIncremental: (MediaController) -> Unit
	) {
		val player = controller?.takeIf { it.isConnected }
		if (player == null) {
			pendingSyncState = updatedState.copy(progress = _progressFlow.value)
			pendingSyncForceReplace = true
			connectService()
			return
		}
		if (!doesTimelineMatchQueue(player, stateBefore.queue)) {
			Logger.w(
				TAG,
				"$callerName(): player timeline desynced " +
					"(playerCount=${player.mediaItemCount}, queueSize=${stateBefore.queue.size}), resyncing"
			)
			if (updatedState.queue.isEmpty()) {
				clearShuffleOrder()
				player.clearMediaItems()
			} else {
				syncPlayerWithState(
					updatedState.copy(progress = _progressFlow.value),
					forceReplace = true
				)
			}
			return
		}
		applyIncremental(player)
		if (updatedState.isShuffled) {
			pushShuffleOrder(updatedState.shuffleOrder, updatedState.queue)
		} else if (!updatedState.isShuffleEnabled || updatedState.queue.isEmpty()) {
			clearShuffleOrder()
		}
	}

	fun addToQueueSingle(song: DomainSong, notify: Boolean = true) = this@MediaPlayer.launch {
		val mediaItem = withContext(Dispatchers.Default) { song.toMediaItem() }
		val stateBefore = _uiState.value
		val order = appendedShuffleOrder(stateBefore, listOf(song))
		_uiState.update {
			it.copy(
				queue = it.queue + song,
				shuffleOrder = order,
				currentIndex = if (it.currentIndex == -1) 0 else it.currentIndex,
				currentSong = if (it.currentIndex == -1) song else it.currentSong
			)
		}
		applyQueueMutationToPlayer(
			callerName = "addToQueueSingle",
			stateBefore = stateBefore,
			updatedState = _uiState.value
		) { player ->
			player.addMediaItem(mediaItem)
		}
		if (notify) snackBarManager.notifyAddedToQueue()
	}

	fun addToQueue(collection: DomainSongCollection, notify: Boolean = true) {
		addToQueue(collection.sortedSongs(), notify)
	}

	fun addToQueue(songs: List<DomainSong>, notify: Boolean = true) = this@MediaPlayer.launch {
		appendSongsToQueueInternal(songs, notify)
	}

	private suspend fun appendSongsToQueueInternal(
		songs: List<DomainSong>,
		notify: Boolean
	): Int? {
		if (songs.isEmpty()) return null
		val items = withContext(Dispatchers.Default) { songs.map { it.toMediaItem() } }
		val stateBefore = _uiState.value
		val order = appendedShuffleOrder(stateBefore, songs)
		_uiState.update {
			it.copy(
				queue = it.queue + songs,
				shuffleOrder = order,
				currentIndex = if (it.currentIndex == -1) 0 else it.currentIndex,
				currentSong = if (it.currentIndex == -1) songs.first() else it.currentSong
			)
		}
		val updatedState = _uiState.value
		val activePlayer = controller?.takeIf { it.isConnected }
		val insertedIndex = if (activePlayer != null && doesTimelineMatchQueue(activePlayer, stateBefore.queue)) {
			activePlayer.mediaItemCount
		} else {
			stateBefore.queue.size
		}
		applyQueueMutationToPlayer(
			callerName = "appendSongsToQueueInternal",
			stateBefore = stateBefore,
			updatedState = updatedState
		) { player ->
			player.addMediaItems(items)
		}
		if (notify) snackBarManager.notifyAddedToQueue()
		return insertedIndex
	}

	fun removeFromQueue(index: Int) = this@MediaPlayer.launch {
		val stateBefore = _uiState.value
		val normalIndex = if (stateBefore.isShuffled) {
			stateBefore.shuffleOrder.getOrNull(index) ?: return@launch
		} else {
			index
		}
		if (normalIndex !in stateBefore.queue.indices) return@launch

		val newQueue = stateBefore.queue.toMutableList().apply { removeAt(normalIndex) }
		val newIndex = when {
			stateBefore.currentIndex == -1 -> -1
			normalIndex < stateBefore.currentIndex -> stateBefore.currentIndex - 1
			normalIndex == stateBefore.currentIndex -> if (newQueue.isEmpty()) -1 else stateBefore.currentIndex.coerceAtMost(
				newQueue.size - 1
			)

			else -> stateBefore.currentIndex
		}
		val newOrder = if (stateBefore.isShuffleEnabled) {
			val filtered = stateBefore.shuffleOrder
				.filter { it != normalIndex }
				.map { if (it > normalIndex) it - 1 else it }
			filtered.takeIf { isValidShuffleOrder(it, newQueue.size) }
				?: if (newQueue.isEmpty()) emptyList()
				else shuffledOrder(newQueue.size, newIndex.coerceAtLeast(0))
		} else {
			emptyList()
		}

		_uiState.update {
			it.copy(
				queue = newQueue,
				shuffleOrder = newOrder,
				currentIndex = newIndex,
				currentSong = if (newIndex == -1) null else newQueue[newIndex],
				isPaused = if (newIndex == -1) true else it.isPaused,
				isLoading = if (newIndex == -1) false else it.isLoading
			)
		}
		applyQueueMutationToPlayer(
			callerName = "removeFromQueue",
			stateBefore = stateBefore,
			updatedState = _uiState.value
		) { player ->
			player.removeMediaItem(normalIndex)
		}
	}

	fun moveQueueItem(fromIndex: Int, toIndex: Int) = this@MediaPlayer.launch {
		val stateBefore = _uiState.value
		if (fromIndex !in stateBefore.activeQueue.indices || toIndex !in stateBefore.activeQueue.indices) {
			return@launch
		}
		if (fromIndex == toIndex) return@launch

		if (stateBefore.isShuffled) {
			val newOrder = stateBefore.shuffleOrder.toMutableList().apply {
				add(toIndex, removeAt(fromIndex))
			}
			_uiState.update { it.copy(shuffleOrder = newOrder) }
			applyQueueMutationToPlayer(
				callerName = "moveQueueItem",
				stateBefore = stateBefore,
				updatedState = _uiState.value
			) {
				// Shuffle reorder only updates the shuffle order; the underlying timeline order stays unchanged.
			}
			return@launch
		}

		val newQueue = stateBefore.queue.toMutableList().apply {
			val item = removeAt(fromIndex)
			add(toIndex, item)
		}
		val newIndex = when (stateBefore.currentIndex) {
			fromIndex -> toIndex
			in (fromIndex + 1)..toIndex -> stateBefore.currentIndex - 1
			in toIndex until fromIndex -> stateBefore.currentIndex + 1
			else -> stateBefore.currentIndex
		}
		val newOrder = if (stateBefore.isShuffleEnabled && newQueue.isNotEmpty()) {
			shuffledOrder(newQueue.size, newIndex.coerceAtLeast(0))
		} else {
			emptyList()
		}
		_uiState.update {
			it.copy(
				queue = newQueue,
				shuffleOrder = newOrder,
				currentIndex = newIndex,
				currentSong = if (newIndex == -1) null else newQueue[newIndex]
			)
		}
		applyQueueMutationToPlayer(
			callerName = "moveQueueItem",
			stateBefore = stateBefore,
			updatedState = _uiState.value
		) { player ->
			player.moveMediaItem(fromIndex, toIndex)
		}
	}

	fun clearQueue() = this@MediaPlayer.launch {
		cancelPendingErrorRecovery(resetCounters = true)
		pendingSyncState = null
		pendingSyncForceReplace = false
		lastPreloadedSongId = null
		streamPreloadManager.cancel()
		_progressFlow.value = 0f
		_bufferedProgressFlow.value = 0f
		_isCurrentSongFullyCachedFlow.value = false
		_networkSpeedBytesPerSecFlow.value = 0L
		_uiState.update {
			it.copy(
				queue = emptyList(),
				shuffleOrder = emptyList(),
				currentSong = null,
				currentIndex = -1,
				isPaused = true,
				isActuallyPlaying = false,
				isLoading = false,
				progress = 0f
			)
		}
		clearShuffleOrder()
		controller?.takeIf { it.isConnected }?.clearMediaItems()
	}

	fun playAt(index: Int) = this@MediaPlayer.launch {
		cancelPendingErrorRecovery(resetCounters = true)
		val state = _uiState.value
		val normalIndex = if (state.isShuffled) {
			state.shuffleOrder.getOrNull(index) ?: return@launch
		} else {
			index
		}
		if (normalIndex !in state.queue.indices) return@launch
		val targetState = state.copy(
			currentIndex = normalIndex,
			currentSong = state.queue.getOrNull(normalIndex),
			isPaused = false,
			progress = 0f
		)
		val player = ensureControllerConnected(
			pendingState = targetState,
			forceReplaceTimeline = true
		) ?: return@launch
		if (player.mediaItemCount <= 0 || !doesTimelineMatchQueue(player, state.queue)) {
			Logger.w(
				TAG,
				"playAt(): player timeline desynced " +
					"(playerCount=${player.mediaItemCount}, queueSize=${state.queue.size}), resyncing"
			)
			syncPlayerWithState(targetState, forceReplace = true)
			return@launch
		}
		if (normalIndex in 0 until player.mediaItemCount) {
			val hadError = player.playerError != null
			val neededPrepare = PlaybackRecoveryPolicy.needsPrepare(player.playbackState, hadError)
			if (hadError) {
				evictCurrentSongUrlCache(player.currentMediaItem?.mediaId ?: state.currentSong?.id)
			}
			_progressFlow.value = 0f
			_bufferedProgressFlow.value = 0f
			_isCurrentSongFullyCachedFlow.value = false
			_uiState.update {
				it.copy(
					currentIndex = normalIndex,
					currentSong = it.queue.getOrNull(normalIndex),
					isPaused = false,
					progress = 0f
				)
			}
			player.seekTo(normalIndex, 0L)
			if (neededPrepare || PlaybackRecoveryPolicy.needsPrepare(player.playbackState, player.playerError != null)) {
				player.prepare()
			}
			player.play()
		}
	}

	fun playNextSingle(song: DomainSong) = this@MediaPlayer.launch {
		val mediaItem = withContext(Dispatchers.Default) { song.toMediaItem() }
		val stateBefore = _uiState.value
		val insertAt = (stateBefore.currentIndex + 1).coerceIn(0, stateBefore.queue.size)
		val newQueue = stateBefore.queue.toMutableList().apply { add(insertAt, song) }
		val newOrder = insertedShuffleOrder(stateBefore, insertAt, listOf(song))

		_uiState.update {
			it.copy(
				queue = newQueue,
				shuffleOrder = newOrder,
				currentIndex = if (it.currentIndex == -1) 0 else it.currentIndex,
				currentSong = if (it.currentIndex == -1) song else it.currentSong
			)
		}
		applyQueueMutationToPlayer(
			callerName = "playNextSingle",
			stateBefore = stateBefore,
			updatedState = _uiState.value
		) { player ->
			player.addMediaItem(insertAt, mediaItem)
		}
		snackBarManager.notifyPlayNext()
	}

	fun playNext(collection: DomainSongCollection) = this@MediaPlayer.launch {
		val newCollection = collection.sortedSongs()
		if (newCollection.isEmpty()) return@launch
		val items = withContext(Dispatchers.Default) { newCollection.map { it.toMediaItem() } }
		val stateBefore = _uiState.value
		val insertAt = (stateBefore.currentIndex + 1).coerceIn(0, stateBefore.queue.size)
		val newQueue = stateBefore.queue.toMutableList().apply { addAll(insertAt, newCollection) }
		val newOrder = insertedShuffleOrder(stateBefore, insertAt, newCollection)

		_uiState.update {
			it.copy(
				queue = newQueue,
				shuffleOrder = newOrder,
				currentIndex = if (it.currentIndex == -1) 0 else it.currentIndex,
				currentSong = if (it.currentIndex == -1) newCollection.firstOrNull() else it.currentSong
			)
		}
		applyQueueMutationToPlayer(
			callerName = "playNext",
			stateBefore = stateBefore,
			updatedState = _uiState.value
		) { player ->
			player.addMediaItems(insertAt, items)
		}
		snackBarManager.notifyPlayNext()
	}

	fun playRadio(radio: DomainRadio) = this@MediaPlayer.launch {
		cancelPendingErrorRecovery(resetCounters = true)
		val radioId = "radio_${radio.name.hashCode()}"

		val dummyRadioSong = DomainSong(
			id = radioId,
			title = radio.name,
			artistName = "Live Radio",
			albumId = "radio_album",
			albumTitle = "Live Stream",
			duration = Duration.ZERO,
			trackNumber = 1,
			coverArtId = radio.coverArtId,
			artistId = "",
			parentId = "",
			comment = null,
			discNumber = null,
			isrc = emptyList(),
			year = null,
			genre = null,
			genres = emptyList(),
			moods = emptyList(),
			bpm = null,
			contributors = emptyList(),
			playCount = 0,
			userRating = 0,
			averageRating = null,
			bitRate = null,
			bitDepth = null,
			sampleRate = null,
			audioChannelCount = null,
			replayGain = null,
			fileSize = 0,
			fileExtension = "",
			mimeType = "",
			filePath = radio.streamUrl,
			starredAt = null,
			musicBrainzId = null,
			explicitStatus = DomainExplicitStatus.Unknown,
			artists = emptyList(),
			albumArtists = emptyList(),
			isExternal = false
		)

		val metadata = MediaMetadata.Builder()
			.setTitle(radio.name)
			.setArtist("Live Radio")
			.setIsPlayable(true)
			.build()

		val mediaItem = MediaItem.Builder()
			.setUri(radio.streamUrl)
			.setMediaId("radio_${radio.name.hashCode()}")
			.setMediaMetadata(metadata)
			.setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
			.build()

		controller?.let { player ->
			player.stop()
			player.clearMediaItems()
			player.setMediaItem(mediaItem)
			player.prepare()
			player.play()
		}

		lastPreloadedSongId = null
		streamPreloadManager.cancel()
		_progressFlow.value = 0f
		_bufferedProgressFlow.value = 0f
		_isCurrentSongFullyCachedFlow.value = false
		_networkSpeedBytesPerSecFlow.value = 0L
		_uiState.update { state ->
			state.copy(
				queue = listOf(dummyRadioSong),
				shuffleOrder = if (state.isShuffleEnabled) listOf(0) else emptyList(),
				currentIndex = 0,
				currentSong = dummyRadioSong,
				isPaused = false,
				isActuallyPlaying = false,
				progress = 0f,
				isLoading = true
			)
		}
		if (_uiState.value.isShuffleEnabled) {
			pushShuffleOrder(listOf(0), listOf(dummyRadioSong))
		} else {
			clearShuffleOrder()
		}
		ensureProgressAndBufferLoop(immediate = true)
	}

	fun shufflePlay(collection: DomainSongCollection) = this@MediaPlayer.launch {
		cancelPendingErrorRecovery(resetCounters = true)
		val songs = collection.sortedSongs()
		if (songs.isEmpty()) {
			clearQueue()
			return@launch
		}

		val items = withContext(Dispatchers.Default) { songs.map { it.toMediaItem() } }
		val order = songs.indices.shuffled()
		val startIndex = order.first()

		_progressFlow.value = 0f
		_bufferedProgressFlow.value = 0f
		_isCurrentSongFullyCachedFlow.value = false
		_uiState.update {
			it.copy(
				queue = songs,
				shuffleOrder = order,
				currentIndex = startIndex,
				currentSong = songs[startIndex],
				isPaused = false,
				isShuffleEnabled = true,
				progress = 0f
			)
		}

		val player = ensureControllerConnected(
			pendingState = _uiState.value.copy(progress = 0f),
			forceReplaceTimeline = true
		)
		if (player != null) {
			player.setMediaItems(items, startIndex, 0L)
			pushShuffleOrder(order, songs)
			player.shuffleModeEnabled = true
			player.prepare()
			player.play()
		}
	}

	fun pause() = launch(Dispatchers.Main.immediate) {
		cancelPendingErrorRecovery(resetCounters = true)
		_uiState.update { it.copy(isPaused = true, isActuallyPlaying = false, isLoading = false) }
		controller?.pause()
	}

	private fun buildAdjacentTrackPendingState(
		state: PlayerUiState,
		forward: Boolean
	): PlayerUiState? {
		if (state.queue.isEmpty()) return null
		val targetActiveIndex = when {
			forward && state.activeIndex in 0 until (state.activeQueue.size - 1) -> state.activeIndex + 1
			forward -> 0
			state.activeIndex > 0 -> state.activeIndex - 1
			else -> 0
		}
		val targetNormalIndex = (
			if (state.isShuffled) {
				state.shuffleOrder.getOrNull(targetActiveIndex)
			} else {
				targetActiveIndex
			} ?: state.currentIndex.takeIf { it in state.queue.indices } ?: 0
		).coerceIn(0, state.queue.lastIndex)
		return state.copy(
			currentIndex = targetNormalIndex,
			currentSong = state.queue.getOrNull(targetNormalIndex),
			isPaused = false,
			progress = 0f
		)
	}

	fun resume() = launch(Dispatchers.Main.immediate) {
		cancelPendingErrorRecovery(resetCounters = true)
		val state = _uiState.value
		val pendingResumeState = state
			.takeIf { it.queue.isNotEmpty() }
			?.copy(isPaused = false, progress = _progressFlow.value)
		val player = ensureControllerConnected(
			pendingState = pendingResumeState,
			forceReplaceTimeline = false
		) ?: return@launch
		if (player.mediaItemCount == 0) {
			if (state.queue.isNotEmpty()) {
				Logger.w(TAG, "resume(): player timeline empty while UI queue has ${state.queue.size} items, resyncing")
				syncPlayerWithState(state.copy(isPaused = false))
			}
			return@launch
		}

		val hadError = player.playerError != null
		val playbackState = player.playbackState
		if (playbackState == Player.STATE_IDLE || hadError) {
			val songId = player.currentMediaItem?.mediaId ?: state.currentSong?.id
			Logger.i(
				TAG,
				"resume(): recovering from ${PlaybackRecoveryPolicy.playbackStateName(playbackState)} " +
					"(hadError=$hadError, songId=$songId)"
			)
			evictCurrentSongUrlCache(songId)
			val lastError = player.playerError
			if (lastError != null && (
					lastError.errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
						NavicDataSource.isPositionOutOfRangeError(lastError)
					)
			) {
				evictCurrentSongStreamCache(songId)
			}
			player.prepare()
		} else if (playbackState == Player.STATE_ENDED) {
			val firstIndex = (if (state.isShuffled) state.shuffleOrder.firstOrNull() else 0)
				?.takeIf { it in 0 until player.mediaItemCount }
				?: 0
			Logger.i(TAG, "resume(): restarting from STATE_ENDED at index=$firstIndex")
			_progressFlow.value = 0f
			player.seekTo(firstIndex, 0L)
			if (PlaybackRecoveryPolicy.needsPrepare(player.playbackState, player.playerError != null)) {
				player.prepare()
			}
		}

		if (player.mediaItemCount > 0 && _uiState.value.currentSong != null) {
			_uiState.update { it.copy(isPaused = false) }
		}
		player.play()
	}

	fun next() = launch(Dispatchers.Main.immediate) {
		cancelPendingErrorRecovery(resetCounters = true)
		val state = _uiState.value
		val nextPendingState = buildAdjacentTrackPendingState(state, forward = true)
		val player = ensureControllerConnected(
			pendingState = nextPendingState,
			forceReplaceTimeline = true
		) ?: return@launch
		if (player.mediaItemCount <= 0 || !doesTimelineMatchQueue(player, state.queue)) {
			nextPendingState?.let { targetState ->
				Logger.w(
					TAG,
					"next(): player timeline desynced " +
						"(playerCount=${player.mediaItemCount}, queueSize=${state.queue.size}), " +
						"resyncing queue at index=${targetState.currentIndex}"
				)
				syncPlayerWithState(targetState, forceReplace = true)
			}
			return@launch
		}

		val hadError = player.playerError != null
		val prevPlaybackState = player.playbackState
		val shouldResume = PlaybackRecoveryPolicy.shouldAutoPlayAfterSkip(
			playWhenReady = player.playWhenReady,
			isPlaying = player.isPlaying,
			playbackState = prevPlaybackState,
			hasPlayerError = hadError
		)
		val neededPrepare = PlaybackRecoveryPolicy.needsPrepare(prevPlaybackState, hadError)

		if (hadError) {
			evictCurrentSongUrlCache(player.currentMediaItem?.mediaId ?: state.currentSong?.id)
		}

		val action = PlaybackRecoveryPolicy.resolveNextTrackAction(
			hasNextMediaItem = player.hasNextMediaItem(),
			mediaItemCount = player.mediaItemCount,
			playbackState = prevPlaybackState,
			hasPlayerError = hadError,
			activeIndex = state.activeIndex,
			activeQueueSize = state.activeQueue.size,
			isShuffled = state.isShuffled,
			shuffleOrder = state.shuffleOrder
		)

		when (action) {
			NextTrackAction.SeekToNextMediaItem -> {
				Logger.i(
					TAG,
					"next(): seekToNextMediaItem (state=${PlaybackRecoveryPolicy.playbackStateName(prevPlaybackState)}, " +
						"hadError=$hadError, shouldResume=$shouldResume)"
				)
				player.seekToNextMediaItem()
			}
			is NextTrackAction.SeekToIndex -> {
				Logger.i(
					TAG,
					"next(): seekTo(index=${action.normalIndex}) (state=${PlaybackRecoveryPolicy.playbackStateName(prevPlaybackState)}, " +
						"hadError=$hadError, shouldResume=$shouldResume)"
				)
				_progressFlow.value = 0f
				player.seekTo(action.normalIndex, 0L)
			}
			NextTrackAction.NoOp -> {
				Logger.i(
					TAG,
					"next(): no-op (count=${player.mediaItemCount}, state=${PlaybackRecoveryPolicy.playbackStateName(prevPlaybackState)})"
				)
				return@launch
			}
		}

		if (neededPrepare || PlaybackRecoveryPolicy.needsPrepare(player.playbackState, player.playerError != null)) {
			player.prepare()
		}
		if (shouldResume) {
			_uiState.update { it.copy(isPaused = false) }
			player.play()
		}
	}

	fun previous() = launch(Dispatchers.Main.immediate) {
		cancelPendingErrorRecovery(resetCounters = true)
		val state = _uiState.value
		val prevPendingState = buildAdjacentTrackPendingState(state, forward = false)
		val player = ensureControllerConnected(
			pendingState = prevPendingState,
			forceReplaceTimeline = true
		) ?: return@launch
		if (player.mediaItemCount <= 0 || !doesTimelineMatchQueue(player, state.queue)) {
			prevPendingState?.let { targetState ->
				Logger.w(
					TAG,
					"previous(): player timeline desynced " +
						"(playerCount=${player.mediaItemCount}, queueSize=${state.queue.size}), " +
						"resyncing queue at index=${targetState.currentIndex}"
				)
				syncPlayerWithState(targetState, forceReplace = true)
			}
			return@launch
		}
		val hadError = player.playerError != null
		val prevPlaybackState = player.playbackState
		val shouldResume = PlaybackRecoveryPolicy.shouldAutoPlayAfterSkip(
			playWhenReady = player.playWhenReady,
			isPlaying = player.isPlaying,
			playbackState = prevPlaybackState,
			hasPlayerError = hadError
		)
		val neededPrepare = PlaybackRecoveryPolicy.needsPrepare(prevPlaybackState, hadError)

		if (hadError) {
			evictCurrentSongUrlCache(player.currentMediaItem?.mediaId ?: state.currentSong?.id)
		}

		val action = PlaybackRecoveryPolicy.resolvePreviousTrackAction(
			hasPreviousMediaItem = player.hasPreviousMediaItem(),
			currentPositionMs = player.currentPosition,
			mediaItemCount = player.mediaItemCount,
			activeIndex = state.activeIndex,
			isShuffled = state.isShuffled,
			shuffleOrder = state.shuffleOrder
		)

		when (action) {
			PreviousTrackAction.SeekToPreviousMediaItem -> {
				Logger.i(
					TAG,
					"previous(): seekToPreviousMediaItem (state=${PlaybackRecoveryPolicy.playbackStateName(prevPlaybackState)}, " +
						"hadError=$hadError, shouldResume=$shouldResume)"
				)
				player.seekToPreviousMediaItem()
			}
			is PreviousTrackAction.SeekToIndex -> {
				Logger.i(
					TAG,
					"previous(): seekTo(index=${action.normalIndex}) (state=${PlaybackRecoveryPolicy.playbackStateName(prevPlaybackState)}, " +
						"hadError=$hadError, shouldResume=$shouldResume)"
				)
				_progressFlow.value = 0f
				player.seekTo(action.normalIndex, 0L)
			}
			PreviousTrackAction.RestartCurrentTrack -> {
				player.seekTo(0L)
				_progressFlow.value = 0f
			}
		}

		if (neededPrepare || PlaybackRecoveryPolicy.needsPrepare(player.playbackState, player.playerError != null)) {
			player.prepare()
		}
		if (shouldResume) {
			_uiState.update { it.copy(isPaused = false) }
			player.play()
		}
	}

	fun toggleShuffle() {
		scope.launch {
			controller?.let { player ->
				player.shuffleModeEnabled = !player.shuffleModeEnabled
			}
		}
	}

	fun toggleRepeat() = launch {
		controller?.let { player ->
			player.repeatMode = when (player.repeatMode) {
				Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
				Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
				else -> Player.REPEAT_MODE_OFF
			}
		}
	}

	fun seek(normalized: Float) = launch(Dispatchers.Main.immediate) {
		controller?.let {
			val clamped = normalized.coerceIn(0f, 1f)
			val target = (it.effectiveDurationMs() * clamped).toLong()
			pendingSeekHoldUntilMs = System.nanoTime() / 1_000_000L + 600L
			it.seekTo(target)
			_progressFlow.value = clamped
			triggerPreloadForCurrentSong(forceRestart = true, anchorPositionMs = target)
			ensureProgressAndBufferLoop(immediate = true)
		}
	}

	fun setPlaybackSpeed(value: Float) = this@MediaPlayer.launch {
		val clamped = value.coerceIn(0.5f, 3.0f)
		controller?.playbackParameters = PlaybackParameters(
			clamped,
			if (uiState.value.preservePitch) 1f else clamped
		)
		_uiState.update { it.copy(playbackSpeed = clamped) }
	}

	fun setPreservePitch(value: Boolean) = this@MediaPlayer.launch {
		controller?.playbackParameters = PlaybackParameters(
			uiState.value.playbackSpeed,
			if (value) 1f else uiState.value.playbackSpeed
		)
		_uiState.update { it.copy(preservePitch = value) }
	}

	private fun DomainSong.toMediaItem(
		explicitContinueResume: Boolean = false,
		explicitResumePositionMs: Long = 0L
	): MediaItem {
		val displayArtist = artists.joinToString { it.name }.ifBlank { artistName }
		val albumArtistName = albumArtists.joinToString { it.name }.ifBlank { artistName }

		val metadataBuilder = MediaMetadata.Builder()
			.apply {
				setTitle(title)
				setSubtitle(displayArtist)
				setArtist(displayArtist)
				setAlbumArtist(albumArtistName)
				setAlbumTitle(albumTitle)
				setDurationMs(duration.inWholeMilliseconds)
				setArtworkUri(
					coverArtId?.let {
						if (
							it.startsWith("http://", ignoreCase = true) ||
							it.startsWith("https://", ignoreCase = true) ||
							it.startsWith("content://", ignoreCase = true) ||
							it.startsWith("file://", ignoreCase = true)
						) {
							it.toUri()
						} else {
							it.buildCoverUri()
						}
					}
				)
				setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
				if (explicitContinueResume) {
					setExtras(
						Bundle().apply {
							putBoolean(EXTRA_EXPLICIT_CONTINUE_RESUME, true)
							putLong(
								EXTRA_EXPLICIT_RESUME_POSITION_MS,
								explicitResumePositionMs.coerceAtLeast(0L)
							)
						}
					)
				}
			}

		val metadata = metadataBuilder.build()

		val uri = when {
			(id.startsWith("radio_") || id.startsWith("device:")) && !filePath.isNullOrEmpty() -> filePath.toUri()
			else -> id.buildSongUri()
		}

		val builder = MediaItem.Builder()
			.setUri(uri)
			.setMediaId(id)
			.setMediaMetadata(metadata)

		if (id.startsWith("radio_")) {
			builder.setLiveConfiguration(MediaItem.LiveConfiguration.Builder().build())
		}

		return builder.build()
	}

	companion object {
		private const val TAG = "MediaPlayer"
		const val EXTRA_EXPLICIT_CONTINUE_RESUME = "melokeep.explicit_continue_resume"
		const val EXTRA_EXPLICIT_RESUME_POSITION_MS = "melokeep.explicit_resume_position_ms"
	}
}
