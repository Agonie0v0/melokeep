@file:OptIn(ExperimentalForeignApi::class)

package io.github.agonie0v0.melokeep.ios

import io.github.agonie0v0.melokeep.shared.MeloPipLyricLine
import io.github.agonie0v0.melokeep.shared.MeloPipLyricsResolver
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

data class IosPipLyricsSnapshot(
	val primaryText: String,
	val secondaryText: String,
	val isPlaying: Boolean,
	val enabled: Boolean,
	val autoStartOnBackground: Boolean,
	val doubleLine: Boolean,
	val fontSizePt: Float,       // 14f..26f
	val bold: Boolean,
	val textAlign: String,       // "start" | "center" | "end"
	val textColorHex: String,    // "#FFFFFF" 等 6 位十六进制
	val strokeEnabled: Boolean,
	val bgStyle: String,         // "dark" | "translucent" | "light"
	val bgAlpha: Float,          // 0.35f..1.0f
	val marqueeEnabled: Boolean,
	val marqueeSpeed: String,    // "slow" | "normal" | "fast"
)

interface IosPipLyricsPlatformDelegate {
	fun isPictureInPictureSupported(): Boolean
	fun startPictureInPicture()
	fun stopPictureInPicture()
	fun updateSnapshot(snapshot: IosPipLyricsSnapshot)
}

object IosPipLyricsBridge {
	private val _isPipActive = MutableStateFlow(false)
	val isPipActive: StateFlow<Boolean> = _isPipActive.asStateFlow()

	private val _isPipSupported = MutableStateFlow(false)
	val isPipSupported: StateFlow<Boolean> = _isPipSupported.asStateFlow()

	private val _lastError = MutableStateFlow<String?>(null)
	val lastError: StateFlow<String?> = _lastError.asStateFlow()

	private var delegate: IosPipLyricsPlatformDelegate? = null
	private var latestSnapshot: IosPipLyricsSnapshot? = null

	private var onResumeCommand: (() -> Unit)? = null
	private var onPauseCommand: (() -> Unit)? = null
	private var onNextCommand: (() -> Unit)? = null
	private var onPreviousCommand: (() -> Unit)? = null

	fun registerDelegate(delegate: IosPipLyricsPlatformDelegate) {
		this.delegate = delegate
		_isPipSupported.value = runCatching { delegate.isPictureInPictureSupported() }.getOrDefault(false)
		latestSnapshot?.let { snapshot ->
			runCatching { delegate.updateSnapshot(snapshot) }
		}
	}

	fun unregisterDelegate() {
		delegate = null
		_isPipActive.value = false
		_isPipSupported.value = false
	}

	fun notifyPipActiveChanged(active: Boolean) {
		_isPipActive.value = active
		if (active) {
			_lastError.value = null
		}
	}

	fun notifyError(message: String?) {
		_lastError.value = message?.takeIf { it.isNotBlank() }
	}

	fun dispatchSetPlaying(playing: Boolean) {
		dispatch_async(dispatch_get_main_queue()) {
			if (playing) {
				onResumeCommand?.invoke()
			} else {
				onPauseCommand?.invoke()
			}
		}
	}

	fun dispatchSkipNext() {
		dispatch_async(dispatch_get_main_queue()) {
			onNextCommand?.invoke()
		}
	}

	fun dispatchSkipPrevious() {
		dispatch_async(dispatch_get_main_queue()) {
			onPreviousCommand?.invoke()
		}
	}

	fun bindPlaybackCommands(
		onResume: () -> Unit,
		onPause: () -> Unit,
		onNext: () -> Unit,
		onPrevious: () -> Unit,
	) {
		onResumeCommand = onResume
		onPauseCommand = onPause
		onNextCommand = onNext
		onPreviousCommand = onPrevious
	}

	fun startPictureInPicture() {
		val currentDelegate = delegate
		if (currentDelegate == null) {
			_lastError.value = "画中画控制器尚未就绪，请稍后重试"
			return
		}
		_lastError.value = null
		latestSnapshot?.let { snapshot ->
			runCatching { currentDelegate.updateSnapshot(snapshot) }
		}
		runCatching { currentDelegate.startPictureInPicture() }
			.onFailure { err ->
				_lastError.value = err.message?.takeIf { it.isNotBlank() } ?: "启动画中画失败"
			}
	}

	fun stopPictureInPicture() {
		val currentDelegate = delegate ?: return
		runCatching { currentDelegate.stopPictureInPicture() }
	}

	fun pushSnapshot(snapshot: IosPipLyricsSnapshot) {
		latestSnapshot = snapshot
		val currentDelegate = delegate ?: return
		runCatching { currentDelegate.updateSnapshot(snapshot) }
	}

	fun clearError() {
		_lastError.value = null
	}
}

class IosPipLyricsController(
	private val subsonicManager: IosSubsonicManager,
	private val audioPlayer: IosAudioPlayer,
	private val scope: CoroutineScope,
) {
	init {
		IosPipLyricsBridge.bindPlaybackCommands(
			onResume = { audioPlayer.resume() },
			onPause = { audioPlayer.pause() },
			onNext = { audioPlayer.next() },
			onPrevious = { audioPlayer.previous() },
		)

		var wasEnabled = subsonicManager.prefs.value.pipLyricsEnabled
		scope.launch {
			combine(
				subsonicManager.prefs,
				audioPlayer.state,
				audioPlayer.progressFlow,
			) { prefs, playerState, progress ->
				val currentTrack = playerState.currentTrack
				val pipLines = playerState.lyrics.lines.map { line ->
					MeloPipLyricLine(timeMs = line.timeMs, text = line.text)
				}
				val resolved = MeloPipLyricsResolver.resolve(
					lines = pipLines,
					synced = playerState.lyrics.synced,
					positionMs = progress.positionMs,
					offsetMs = prefs.lyricsOffsetMs,
					trackTitle = currentTrack?.title.orEmpty(),
					trackArtist = currentTrack?.artist.orEmpty(),
					doubleLine = prefs.pipLyricsDoubleLine,
					showTitleFallback = prefs.pipLyricsShowTitleFallback,
				)
				IosPipLyricsSnapshot(
					primaryText = resolved.primary,
					secondaryText = resolved.secondary,
					isPlaying = playerState.isPlaying,
					enabled = prefs.pipLyricsEnabled,
					autoStartOnBackground = prefs.pipLyricsAutoStartOnBackground,
					doubleLine = prefs.pipLyricsDoubleLine,
					fontSizePt = MeloPipLyricsResolver.sanitizeFontSizePt(prefs.pipLyricsFontSizePt),
					bold = prefs.pipLyricsBold,
					textAlign = MeloPipLyricsResolver.sanitizeAlign(prefs.pipLyricsAlign),
					textColorHex = MeloPipLyricsResolver.sanitizeHexColor(prefs.pipLyricsColorHex),
					strokeEnabled = prefs.pipLyricsStrokeEnabled,
					bgStyle = MeloPipLyricsResolver.sanitizeBgStyle(prefs.pipLyricsBgStyle),
					bgAlpha = MeloPipLyricsResolver.sanitizeBgAlpha(prefs.pipLyricsBgAlpha),
					marqueeEnabled = prefs.pipLyricsMarqueeEnabled,
					marqueeSpeed = MeloPipLyricsResolver.sanitizeMarqueeSpeed(prefs.pipLyricsMarqueeSpeed),
				)
			}
				.distinctUntilChanged()
				.collect { snapshot ->
					if (wasEnabled && !snapshot.enabled) {
						IosPipLyricsBridge.stopPictureInPicture()
					}
					wasEnabled = snapshot.enabled
					IosPipLyricsBridge.pushSnapshot(snapshot)
				}
		}
	}
}
