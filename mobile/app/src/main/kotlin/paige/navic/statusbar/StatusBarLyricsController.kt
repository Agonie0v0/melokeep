package paige.navic.statusbar

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import paige.navic.domain.manager.runtime.PreferenceManager
import paige.navic.domain.model.lyrics.LyricsLine
import paige.navic.domain.model.lyrics.LyricsResult
import paige.navic.domain.model.settings.StatusBarLyricsMode
import paige.navic.domain.repository.LyricsRepository

/**
 * Drives status-bar lyrics across universal floating overlay mode and legacy Meizu/Flyme
 * notification ticker mode from the active Media3 [Player].
 */
@OptIn(UnstableApi::class)
class StatusBarLyricsController(
	private val context: Context,
	private val scope: CoroutineScope,
	private val lyricsRepository: LyricsRepository,
	private val preferenceManager: PreferenceManager,
	private val notificationProvider: StatusBarLyricsNotificationProvider,
	private val overlayController: StatusBarLyricsOverlayController
) : Player.Listener {

	private companion object {
		const val SUPER_ISLAND_RECOVERY_DELAY_MS = 5500L
	}

	private data class ControllerPrefsSnapshot(
		val enabled: Boolean,
		val mode: StatusBarLyricsMode,
		val offsetMs: Int,
		val hideWhenPaused: Boolean,
		val showTitleFallback: Boolean
	)

	private var player: Player? = null
	private var lyricsJob: Job? = null
	private var tickerJob: Job? = null
	private var prefsJob: Job? = null
	private var reemitSuperIslandJob: Job? = null

	private var songId: String? = null
	private var lines: List<LyricsLine> = emptyList()
	private var wasFlymeActive: Boolean = false

	fun attach(player: Player) {
		this.player = player
		player.addListener(this)
		wasFlymeActive = isFlymeModeActive()
		overlayController.start()

		prefsJob = scope.launch {
			snapshotFlow {
				ControllerPrefsSnapshot(
					enabled = preferenceManager.statusBarLyricsEnabled,
					mode = preferenceManager.statusBarLyricsMode,
					offsetMs = preferenceManager.statusBarLyricsOffsetMs,
					hideWhenPaused = preferenceManager.statusBarLyricsHideWhenPaused,
					showTitleFallback = preferenceManager.statusBarLyricsShowTitleFallback
				)
			}
				.distinctUntilChanged()
				.collect {
					handleModeTransition()
					syncTicker()
				}
		}
		loadLyrics(player.currentMediaItem)
	}

	fun release() {
		player?.removeListener(this)
		lyricsJob?.cancel()
		tickerJob?.cancel()
		prefsJob?.cancel()
		reemitSuperIslandJob?.cancel()
		player = null
		songId = null
		lines = emptyList()
		wasFlymeActive = false
		notificationProvider.updateLyric(null, onlyUpdateTicker = false)
		overlayController.release()
	}

	override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
		loadLyrics(mediaItem)
	}

	override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
		syncTicker()
	}

	override fun onIsPlayingChanged(isPlaying: Boolean) {
		val currentPlayer = player ?: return
		if (!preferenceManager.statusBarLyricsEnabled) {
			tickerJob?.cancel()
			notificationProvider.updateLyric(null, onlyUpdateTicker = false)
			overlayController.hide()
			return
		}

		if (preferenceManager.statusBarLyricsMode == StatusBarLyricsMode.Flyme) {
			overlayController.hide()
			if (isPlaying) {
				syncTicker()
			} else if (!currentPlayer.playWhenReady || currentPlayer.playbackState == Player.STATE_ENDED) {
				tickerJob?.cancel()
				notificationProvider.updateLyric(null)
			} else {
				tickerJob?.cancel()
			}
		} else {
			syncTicker()
		}
	}

	override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
		syncTicker()
	}

	override fun onPositionDiscontinuity(
		oldPosition: Player.PositionInfo,
		newPosition: Player.PositionInfo,
		reason: Int
	) {
		syncTicker()
	}

	override fun onPlaybackStateChanged(playbackState: Int) {
		if (preferenceManager.statusBarLyricsMode == StatusBarLyricsMode.Flyme) {
			if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
				tickerJob?.cancel()
				notificationProvider.updateLyric(null)
			}
		} else {
			syncTicker()
		}
	}

	override fun onPlayerError(error: PlaybackException) {
		tickerJob?.cancel()
		notificationProvider.updateLyric(null)
		if (preferenceManager.statusBarLyricsMode == StatusBarLyricsMode.Overlay) {
			overlayController.updatePlaybackState(
				active = preferenceManager.statusBarLyricsEnabled,
				isPlaying = false,
				displayText = null,
				fallbackSample = currentTitleOrDefault()
			)
		}
	}

	private fun isFlymeModeActive(): Boolean {
		return preferenceManager.statusBarLyricsEnabled &&
			preferenceManager.statusBarLyricsMode == StatusBarLyricsMode.Flyme
	}

	private fun handleModeTransition() {
		val flymeNow = isFlymeModeActive()
		if (wasFlymeActive && !flymeNow) {
			notificationProvider.updateLyric(null, onlyUpdateTicker = false)
			reemitSuperIslandJob?.cancel()
			val currentPlayer = player
			if (currentPlayer?.isPlaying == true && HyperOsEnvironment.hasSuperIsland(context)) {
				reemitSuperIslandJob = scope.launch {
					delay(SUPER_ISLAND_RECOVERY_DELAY_MS)
					if (player?.isPlaying == true && !isFlymeModeActive()) {
						notificationProvider.reemitCleanNotification()
					}
				}
			}
		} else if (flymeNow) {
			reemitSuperIslandJob?.cancel()
		}
		wasFlymeActive = flymeNow
	}

	private fun loadLyrics(mediaItem: MediaItem?) {
		lyricsJob?.cancel()
		tickerJob?.cancel()
		lines = emptyList()
		notificationProvider.updateLyric(null, onlyUpdateTicker = false)

		val id = mediaItem?.mediaId?.takeIf { it.isNotBlank() } ?: run {
			songId = null
			syncTicker()
			return
		}

		songId = id
		syncTicker()
		lyricsJob = scope.launch {
			val result: LyricsResult? = runCatching {
				lyricsRepository.fetchLyrics(id)
			}.getOrNull()

			coroutineContext.ensureActive()
			if (songId != id) return@launch
			lines = result?.lines
				.orEmpty()
				.filter { it.time != null && it.text.isNotBlank() }
				.sortedBy { it.time }
			syncTicker()
		}
	}

	private fun syncTicker() {
		tickerJob?.cancel()
		if (!preferenceManager.statusBarLyricsEnabled) {
			notificationProvider.updateLyric(null, onlyUpdateTicker = false)
			overlayController.hide()
			return
		}

		when (preferenceManager.statusBarLyricsMode) {
			StatusBarLyricsMode.Flyme -> syncFlymeTicker()
			StatusBarLyricsMode.Overlay -> syncOverlayTicker()
		}
	}

	private fun syncFlymeTicker() {
		overlayController.hide()
		val currentPlayer = player ?: return
		if (!currentPlayer.isPlaying || lines.isEmpty()) return

		val position = (currentPlayer.currentPosition + preferenceManager.statusBarLyricsOffsetMs)
			.coerceAtLeast(0L)
		val activeIndex = lines.indexOfLast {
			it.time!!.inWholeMilliseconds <= position
		}
		notificationProvider.updateLyric(lines.getOrNull(activeIndex)?.text)

		scheduleNextLineTick(currentPlayer, position, activeIndex)
	}

	private fun syncOverlayTicker() {
		notificationProvider.updateLyric(null, onlyUpdateTicker = false)
		val currentPlayer = player
		if (currentPlayer == null ||
			currentPlayer.currentMediaItem == null ||
			currentPlayer.playbackState == Player.STATE_IDLE ||
			currentPlayer.playbackState == Player.STATE_ENDED
		) {
			overlayController.updatePlaybackState(
				active = true,
				isPlaying = false,
				displayText = null,
				fallbackSample = StatusBarLyricsOverlayController.DEFAULT_PREVIEW_SAMPLE
			)
			return
		}

		val isBufferingActive = currentPlayer.playWhenReady &&
			currentPlayer.playbackState == Player.STATE_BUFFERING
		val isActivelyPlaying = currentPlayer.isPlaying || isBufferingActive
		val title = currentPlayer.currentMediaItem?.mediaMetadata?.title?.toString()?.trim().orEmpty()
		val fallbackSample = title.ifBlank { StatusBarLyricsOverlayController.DEFAULT_PREVIEW_SAMPLE }

		val position = (currentPlayer.currentPosition + preferenceManager.statusBarLyricsOffsetMs)
			.coerceAtLeast(0L)
		val activeIndex = if (lines.isNotEmpty()) {
			lines.indexOfLast { it.time!!.inWholeMilliseconds <= position }
		} else {
			-1
		}
		val lyricText = lines.getOrNull(activeIndex)?.text?.trim()?.takeIf { it.isNotEmpty() }
		val displayText = lyricText ?: if (preferenceManager.statusBarLyricsShowTitleFallback) {
			title.takeIf { it.isNotEmpty() }
		} else {
			null
		}

		overlayController.updatePlaybackState(
			active = true,
			isPlaying = isActivelyPlaying,
			displayText = displayText,
			fallbackSample = fallbackSample
		)

		if (currentPlayer.isPlaying && lines.isNotEmpty()) {
			scheduleNextLineTick(currentPlayer, position, activeIndex)
		}
	}

	private fun scheduleNextLineTick(currentPlayer: Player, position: Long, activeIndex: Int) {
		val nextTime = lines.getOrNull(activeIndex + 1)?.time?.inWholeMilliseconds ?: return
		val speed = currentPlayer.playbackParameters.speed.coerceAtLeast(0.01f)
		val waitMs = ((nextTime - position).coerceAtLeast(1L) / speed)
		tickerJob = scope.launch {
			delay(waitMs.toLong().coerceAtLeast(1L))
			syncTicker()
		}
	}

	private fun currentTitleOrDefault(): String {
		val title = player?.currentMediaItem?.mediaMetadata?.title?.toString()?.trim().orEmpty()
		return title.ifBlank { StatusBarLyricsOverlayController.DEFAULT_PREVIEW_SAMPLE }
	}
}
