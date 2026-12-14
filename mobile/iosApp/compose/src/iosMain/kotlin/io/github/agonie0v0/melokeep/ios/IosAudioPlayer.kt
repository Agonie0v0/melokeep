@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package io.github.agonie0v0.melokeep.ios

import com.russhwolf.settings.Settings
import io.github.agonie0v0.melokeep.shared.MeloContinueListeningPrefs
import io.github.agonie0v0.melokeep.shared.MeloPlaybackBufferMetrics
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgress
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressController
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressPolicy
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressUpsertRequest
import io.github.agonie0v0.melokeep.shared.MeloPreloadMode
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionInterruptionOptionKey
import platform.AVFAudio.AVAudioSessionInterruptionOptionShouldResume
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeEnded
import platform.AVFAudio.AVAudioSessionInterruptionTypeKey
import platform.AVFAudio.AVAudioSessionModeDefault
import platform.AVFAudio.AVAudioSessionRouteChangeNotification
import platform.AVFAudio.AVAudioSessionRouteChangeReasonKey
import platform.AVFAudio.AVAudioSessionRouteChangeReasonOldDeviceUnavailable
import platform.AVFAudio.setActive
import platform.AVFoundation.AVPlayerActionAtItemEndNone
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemAccessLogEvent
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemFailedToPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerTimeControlStatusPlaying
import platform.AVFoundation.AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate
import platform.AVFoundation.AVQueuePlayer
import platform.AVFoundation.CMTimeRangeValue
import platform.AVFoundation.accessLog
import platform.AVFoundation.actionAtItemEnd
import platform.AVFoundation.currentItem
import platform.AVFoundation.duration
import platform.AVFoundation.isPlaybackBufferFull
import platform.AVFoundation.loadedTimeRanges
import platform.AVFoundation.pause
import platform.AVFoundation.playImmediatelyAtRate
import platform.AVFoundation.preferredForwardBufferDuration
import platform.AVFoundation.seekToTime
import platform.AVFoundation.timeControlStatus
import platform.AVFoundation.volume
import platform.AVFoundation.addPeriodicTimeObserverForInterval
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.CoreMedia.CMTimeRangeGetEnd
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSize
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSFileType
import platform.Foundation.NSFileTypeRegular
import platform.Foundation.NSNumber
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLCache
import platform.Foundation.NSUserDomainMask
import platform.Foundation.NSValue
import platform.Foundation.closeFile
import platform.Foundation.dataWithBytes
import platform.Foundation.fileHandleForWritingAtPath
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.writeData
import platform.MediaPlayer.MPChangePlaybackPositionCommandEvent
import platform.MediaPlayer.MPMediaItemArtwork
import platform.MediaPlayer.MPMediaItemPropertyAlbumTitle
import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyArtwork
import platform.MediaPlayer.MPMediaItemPropertyPlaybackDuration
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoPropertyElapsedPlaybackTime
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackRate
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.MediaPlayer.MPRemoteCommandHandlerStatusCommandFailed
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIBackgroundTaskIdentifier
import platform.UIKit.UIBackgroundTaskInvalid
import platform.UIKit.UIImage
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.time.DurationUnit
import kotlin.time.TimeMark
import kotlin.time.TimeSource

enum class IosRepeatMode {
	OFF,
	ALL,
	ONE,
}

@Serializable
data class IosOfflineTrackRecord(
	val track: IosTrackItem,
	val fileName: String,
	val sizeBytes: Long,
	val savedAtEpochSec: Long = 0L,
)

data class IosDownloadTask(
	val track: IosTrackItem,
	val progress: Float = 0f,
	val status: String = "downloading", // "downloading" | "completed" | "failed" | "cancelled"
	val error: String? = null,
	val downloadedBytes: Long = 0L,
	val totalBytes: Long = 0L,
)

data class IosPhoneOfflineState(
	val offlineTracks: List<IosTrackItem> = emptyList(),
	val activeDownloads: List<IosDownloadTask> = emptyList(),
	val completedDownloads: List<IosDownloadTask> = emptyList(),
	val failedDownloads: List<IosDownloadTask> = emptyList(),
	val totalOfflineBytes: Long = 0L,
	val freeSpaceBytes: Long = 0L,
)

data class IosSleepTimerState(
	val active: Boolean = false,
	val remainingSeconds: Long = 0L,
	val stopAfterCurrent: Boolean = false,
)

data class IosPlaybackProgress(
	val positionMs: Long = 0L,
	val durationMs: Long = 0L,
	val bufferedMs: Long = 0L,
	val networkBytesPerSec: Long = 0L,
	val isLocalCached: Boolean = false,
) {
	val fraction: Float
		get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

	val bufferedFraction: Float
		get() = when {
			isLocalCached -> 1f
			durationMs > 0L -> (bufferedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
			else -> 0f
		}
}

data class IosPlayerUiState(
	val queue: List<IosTrackItem> = emptyList(),
	val currentIndex: Int = -1,
	val isPlaying: Boolean = false,
	val isLoading: Boolean = false,
	val positionMs: Long = 0L,
	val durationMs: Long = 0L,
	val repeatMode: IosRepeatMode = IosRepeatMode.OFF,
	val shuffleEnabled: Boolean = false,
	val playbackSpeed: Float = 1.0f,
	val volume: Float = 1.0f,
	val lyrics: IosLyricsResult = IosLyricsResult(emptyList(), false),
	val lyricsLoading: Boolean = false,
	val lyricsOffsetMs: Int = 0,
	val sleepTimer: IosSleepTimerState = IosSleepTimerState(),
	val offlineTracks: Map<String, IosOfflineTrackRecord> = emptyMap(),
	val downloadingProgress: Map<String, Float> = emptyMap(),
	val errorMessage: String? = null,
	val noticeMessage: String? = null,
) {
	val currentTrack: IosTrackItem?
		get() = queue.getOrNull(currentIndex)
}

class IosAudioPlayer(
	private val subsonicManager: IosSubsonicManager,
	private val settings: Settings,
	private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
	private val progressController: MeloPlaybackProgressController? = null,
	private val lanRouteManager: IosLanRouteManager? = null,
) {
	private data class IosTrackProgressDescriptor(
		val itemId: String,
		val trackId: String,
		val source: String,
		val sourceId: String?,
		val title: String,
		val artist: String,
		val album: String,
		val cover: String?,
		val durationMs: Long,
	)
	private val json = Json {
		ignoreUnknownKeys = true
		encodeDefaults = true
		coerceInputValues = true
	}

	private val queuePlayer = AVQueuePlayer().apply {
		actionAtItemEnd = AVPlayerActionAtItemEndNone
	}

	private val _state = MutableStateFlow(
		IosPlayerUiState(
			lyricsOffsetMs = subsonicManager.prefs.value.lyricsOffsetMs,
			offlineTracks = loadOfflineRecords(),
		)
	)
	val state: StateFlow<IosPlayerUiState> = _state.asStateFlow()

	private val _progressFlow = MutableStateFlow(IosPlaybackProgress())
	val progressFlow: StateFlow<IosPlaybackProgress> = _progressFlow.asStateFlow()

	private val _offlineState = MutableStateFlow(IosPhoneOfflineState())
	val offlineState: StateFlow<IosPhoneOfflineState> = _offlineState.asStateFlow()

	private val activeDownloadJobs = mutableMapOf<String, Job>()
	private val downloadTasks = mutableMapOf<String, IosDownloadTask>()
	private val offlineDownloadSemaphore = Semaphore(4)

	private var unshuffledQueue: List<IosTrackItem> = emptyList()
	private var pausedByInterruption = false
	private var loadJob: Job? = null
	private var lyricsJob: Job? = null
	private var sleepTimerJob: Job? = null
	private var progressObserverToken: Any? = null
	private val notificationObservers = mutableListOf<Any>()

	private var activeScrobbleTrackId: String? = null
	private var activeScrobbleReported = false
	private var accumulatedPlayedMs = 0L
	private var lastObservedPositionMs = 0L
	private var lastNowPlayingSyncMs = 0L
	private var currentArtworkUrl: String? = null
	private var currentArtworkImage: UIImage? = null
	private val artworkCache = mutableMapOf<String, UIImage>()

	@kotlin.concurrent.Volatile
	private var progressGeneration = 0L
	@kotlin.concurrent.Volatile
	private var avItemReadyGeneration = -1L
	@kotlin.concurrent.Volatile
	private var autoResumeInFlightGeneration = -1L
	@kotlin.concurrent.Volatile
	private var autoResumeAttempts = 0
	@kotlin.concurrent.Volatile
	private var lastAutoResumeAttemptMs = 0L
	@kotlin.concurrent.Volatile
	private var activeProgressDescriptor: IosTrackProgressDescriptor? = null
	@kotlin.concurrent.Volatile
	private var pendingExplicitResumePositionMs: Long? = null
	@kotlin.concurrent.Volatile
	private var pendingAutoResumeItem: MeloPlaybackProgress? = null
	@kotlin.concurrent.Volatile
	private var hadPriorUnfinishedRemoteProgress = false
	@kotlin.concurrent.Volatile
	private var reportedUnfinishedThisSession = false
	@kotlin.concurrent.Volatile
	private var manualSeekInCurrent = false
	@kotlin.concurrent.Volatile
	private var completedCurrent = false
	@kotlin.concurrent.Volatile
	private var lastReportedProgressMs = -1L
	@kotlin.concurrent.Volatile
	private var lastSyncedUpdatedAt = 0L
	@kotlin.concurrent.Volatile
	private var lastPeriodicUploadMs = 0L

	private var progressLookupJob: Job? = null
	private var resumeCheckJob: Job? = null
	private var seekDebounceJob: Job? = null
	@kotlin.concurrent.Volatile
	private var activeTrackProgressJob: Job? = null
	@kotlin.concurrent.Volatile
	private var activeTrackProgressItemId: String? = null

	// 以下缓冲与网速采样字段仅在主队列 (main queue) 读写
	private var activePlayerItem: AVPlayerItem? = null
	private var activePlayerItemGen: Long = -1L
	private var isCurrentItemLocalFile: Boolean = false
	private var activeItemUsedLan: Boolean = false
	private var lanFallbackRetriedTrackId: String? = null
	private var appliedPreloadItem: AVPlayerItem? = null
	private var lastAppliedPreloadDurationSec: Double = -1.0
	private var lastAppliedDurationHintSec: Double = 0.0
	private var itemCreatedMark: TimeMark? = null
	private var speedSampleMark: TimeMark? = null
	private var lastTransferIncrementMark: TimeMark? = null
	private var lastTransferredBytes: Long = 0L
	private var lastAccessEventCount: Int = 0
	private var lastMeasuredBytesPerSec: Long = 0L
	private var hasSeenByteTransfer: Boolean = false

	private val offlineDirPath: String by lazy {
		val docs = NSSearchPathForDirectoriesInDomains(
			NSDocumentDirectory,
			NSUserDomainMask,
			true,
		).firstOrNull() as? String ?: ""
		val dir = "$docs/offline_tracks"
		NSFileManager.defaultManager.createDirectoryAtPath(
			path = dir,
			withIntermediateDirectories = true,
			attributes = null,
			error = null,
		)
		dir
	}

	init {
		configureAudioSession()
		registerNotificationObservers()
		registerRemoteCommands()
		registerPeriodicTimeObserver()
		observePreloadPrefs()
		refreshOfflineState()
	}

	private fun observePreloadPrefs() {
		scope.launch {
			var initialized = false
			var lastMode = subsonicManager.prefs.value.preloadMode
			var lastSizeMb = subsonicManager.prefs.value.preloadSizeMb
			var lastPercent = subsonicManager.prefs.value.preloadPercent
			var lastBitRate = subsonicManager.prefs.value.maxBitRate
			subsonicManager.prefs.collect { prefs ->
				if (!initialized) {
					initialized = true
					lastMode = prefs.preloadMode
					lastSizeMb = prefs.preloadSizeMb
					lastPercent = prefs.preloadPercent
					lastBitRate = prefs.maxBitRate
					return@collect
				}
				if (prefs.preloadMode != lastMode ||
					prefs.preloadSizeMb != lastSizeMb ||
					prefs.preloadPercent != lastPercent ||
					prefs.maxBitRate != lastBitRate
				) {
					lastMode = prefs.preloadMode
					lastSizeMb = prefs.preloadSizeMb
					lastPercent = prefs.preloadPercent
					lastBitRate = prefs.maxBitRate
					refreshPreloadSettings()
				}
			}
		}
	}

	private fun configureAudioSession() {
		runOnMain { configureAudioSessionOnMain() }
	}

	private fun configureAudioSessionOnMain() {
		val session = AVAudioSession.sharedInstance()
		session.setCategory(
			AVAudioSessionCategoryPlayback,
			mode = AVAudioSessionModeDefault,
			options = 0uL,
			error = null,
		)
		session.setActive(true, error = null)
	}

	private fun registerNotificationObservers() {
		val center = NSNotificationCenter.defaultCenter
		notificationObservers += center.addObserverForName(
			name = AVAudioSessionInterruptionNotification,
			`object` = null,
			queue = NSOperationQueue.mainQueue,
		) { note ->
			val info = note?.userInfo ?: return@addObserverForName
			val type = (info[AVAudioSessionInterruptionTypeKey] as? NSNumber)?.longValue
			when (type) {
				AVAudioSessionInterruptionTypeBegan.toLong() -> {
					if (_state.value.isPlaying) {
						pausedByInterruption = true
						pauseOnMain()
					}
				}
				AVAudioSessionInterruptionTypeEnded.toLong() -> {
					val options = (info[AVAudioSessionInterruptionOptionKey] as? NSNumber)?.longValue ?: 0L
					val shouldResume = (options and AVAudioSessionInterruptionOptionShouldResume.toLong()) != 0L
					if (pausedByInterruption && shouldResume) {
						pausedByInterruption = false
						resumeOnMain()
					} else {
						pausedByInterruption = false
					}
				}
			}
		}

		notificationObservers += center.addObserverForName(
			name = AVAudioSessionRouteChangeNotification,
			`object` = null,
			queue = NSOperationQueue.mainQueue,
		) { note ->
			val info = note?.userInfo ?: return@addObserverForName
			val reason = (info[AVAudioSessionRouteChangeReasonKey] as? NSNumber)?.longValue
			if (reason == AVAudioSessionRouteChangeReasonOldDeviceUnavailable.toLong()) {
				pauseOnMain()
			}
		}

		notificationObservers += center.addObserverForName(
			name = AVPlayerItemDidPlayToEndTimeNotification,
			`object` = null,
			queue = NSOperationQueue.mainQueue,
		) { note ->
			val endedItem = note?.`object` as? AVPlayerItem ?: return@addObserverForName
			if (endedItem === queuePlayer.currentItem) {
				handleItemDidPlayToEnd()
			}
		}

		notificationObservers += center.addObserverForName(
			name = AVPlayerItemFailedToPlayToEndTimeNotification,
			`object` = null,
			queue = NSOperationQueue.mainQueue,
		) { note ->
			val failedItem = note?.`object` as? AVPlayerItem ?: return@addObserverForName
			if (failedItem === queuePlayer.currentItem) {
				maybeFallbackFromLanOnMain(failedItem)
			}
		}

		notificationObservers += center.addObserverForName(
			name = UIApplicationDidEnterBackgroundNotification,
			`object` = null,
			queue = NSOperationQueue.mainQueue,
		) { _ ->
			if (_state.value.currentTrack != null) {
				flushCurrentProgress(force = true, refreshListAfter = true, manualSkip = false)
			}
		}
	}

	private fun registerRemoteCommands() {
		val commandCenter = MPRemoteCommandCenter.sharedCommandCenter()

		commandCenter.playCommand.enabled = true
		commandCenter.playCommand.addTargetWithHandler { _ ->
			runOnMain { resumeOnMain() }
			MPRemoteCommandHandlerStatusSuccess.toLong()
		}

		commandCenter.pauseCommand.enabled = true
		commandCenter.pauseCommand.addTargetWithHandler { _ ->
			runOnMain { pauseOnMain() }
			MPRemoteCommandHandlerStatusSuccess.toLong()
		}

		commandCenter.togglePlayPauseCommand.enabled = true
		commandCenter.togglePlayPauseCommand.addTargetWithHandler { _ ->
			runOnMain { togglePlayPauseOnMain() }
			MPRemoteCommandHandlerStatusSuccess.toLong()
		}

		commandCenter.nextTrackCommand.enabled = true
		commandCenter.nextTrackCommand.addTargetWithHandler { _ ->
			next()
			MPRemoteCommandHandlerStatusSuccess.toLong()
		}

		commandCenter.previousTrackCommand.enabled = true
		commandCenter.previousTrackCommand.addTargetWithHandler { _ ->
			previous()
			MPRemoteCommandHandlerStatusSuccess.toLong()
		}

		commandCenter.changePlaybackPositionCommand.enabled = true
		commandCenter.changePlaybackPositionCommand.addTargetWithHandler { event ->
			val posEvent = event as? MPChangePlaybackPositionCommandEvent
			if (posEvent != null) {
				seekTo((posEvent.positionTime * 1000.0).roundToLong())
				MPRemoteCommandHandlerStatusSuccess.toLong()
			} else {
				MPRemoteCommandHandlerStatusCommandFailed.toLong()
			}
		}
	}

	private fun registerPeriodicTimeObserver() {
		progressObserverToken = queuePlayer.addPeriodicTimeObserverForInterval(
			interval = CMTimeMakeWithSeconds(0.2, 600),
			queue = dispatch_get_main_queue(),
		) { time ->
			val rawSec = CMTimeGetSeconds(time)
			val posMs = if (!rawSec.isNaN() && !rawSec.isInfinite() && rawSec >= 0.0) {
				(rawSec * 1000.0).roundToLong()
			} else {
				_progressFlow.value.positionMs
			}
			val currentTrack = _state.value.currentTrack
			if (currentTrack == null) return@addPeriodicTimeObserverForInterval

			val itemDurSec = queuePlayer.currentItem?.duration?.let { CMTimeGetSeconds(it) } ?: Double.NaN
			val durMs = if (!itemDurSec.isNaN() && !itemDurSec.isInfinite() && itemDurSec > 0.0) {
				(itemDurSec * 1000.0).roundToLong()
			} else {
				currentTrack.durationMs.takeIf { it > 0L } ?: _progressFlow.value.durationMs
			}
			val resolvedDurMs = durMs.coerceAtLeast(currentTrack.durationMs)
			val status = queuePlayer.timeControlStatus
			val isPlaying = status == AVPlayerTimeControlStatusPlaying
			val isBuffering = status == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate
			val nextLoading = isBuffering && !isPlaying

			if (isPlaying && posMs > lastObservedPositionMs) {
				val delta = posMs - lastObservedPositionMs
				if (delta in 1L..2500L) {
					accumulatedPlayedMs += delta
				}
			}
			lastObservedPositionMs = posMs

			val currentItem = queuePlayer.currentItem
			val itemMatchesCurrentTrack = currentItem != null &&
				currentItem === activePlayerItem &&
				activePlayerItemGen == progressGeneration

			val bufferedMs: Long
			val networkBytesPerSec: Long
			val isLocalCached: Boolean

			if (!itemMatchesCurrentTrack) {
				val isProbablyLocal = currentTrack.sourceType == IosTrackSource.DEVICE ||
					_state.value.offlineTracks.containsKey(currentTrack.id)
				bufferedMs = if (isProbablyLocal) resolvedDurMs else 0L
				networkBytesPerSec = 0L
				isLocalCached = isProbablyLocal
			} else if (isCurrentItemLocalFile) {
				bufferedMs = resolvedDurMs
				networkBytesPerSec = 0L
				isLocalCached = true
			} else {
				if (currentItem.status == AVPlayerItemStatusFailed &&
					maybeFallbackFromLanOnMain(currentItem)
				) {
					return@addPeriodicTimeObserverForInterval
				}
				isLocalCached = false
				bufferedMs = computeBufferedMsOnMain(
					item = currentItem,
					posMs = posMs,
					resolvedDurMs = resolvedDurMs,
				)
				networkBytesPerSec = sampleNetworkSpeedOnMain(
					item = currentItem,
					isBuffering = isBuffering,
					bufferedMs = bufferedMs,
					resolvedDurMs = resolvedDurMs,
				)
				if (resolvedDurMs > 0L && abs(resolvedDurMs / 1000.0 - lastAppliedDurationHintSec) > 1.0) {
					applyPreferredForwardBufferOnMain(
						track = currentTrack,
						item = currentItem,
						durationHintSec = resolvedDurMs / 1000.0,
					)
				}
			}

			// 高频进度只推送至独立 progressFlow，严禁每帧污染主 state 引发根壳层和曲库重组
			val prevProgress = _progressFlow.value
			if (prevProgress.positionMs != posMs ||
				prevProgress.durationMs != resolvedDurMs ||
				prevProgress.bufferedMs != bufferedMs ||
				prevProgress.networkBytesPerSec != networkBytesPerSec ||
				prevProgress.isLocalCached != isLocalCached
			) {
				_progressFlow.value = IosPlaybackProgress(
					positionMs = posMs,
					durationMs = resolvedDurMs,
					bufferedMs = bufferedMs,
					networkBytesPerSec = networkBytesPerSec,
					isLocalCached = isLocalCached,
				)
			}

			val prevState = _state.value
			val stateChanged = prevState.isPlaying != isPlaying ||
				prevState.isLoading != nextLoading ||
				prevState.durationMs != resolvedDurMs
			if (stateChanged) {
				_state.update { current ->
					if (current.currentTrack == null) return@update current
					current.copy(
						isPlaying = isPlaying,
						isLoading = nextLoading,
						durationMs = resolvedDurMs,
					)
				}
			}

			checkAndSubmitScrobble(resolvedDurMs)
			if ((pendingExplicitResumePositionMs != null || pendingAutoResumeItem != null) &&
				avItemReadyGeneration == progressGeneration &&
				!manualSeekInCurrent &&
				(isPlaying || (!itemDurSec.isNaN() && !itemDurSec.isInfinite() && itemDurSec > 0.0))
			) {
				maybeApplyAutoResumeOnMain(progressGeneration)
			}
			maybeReportPeriodicProgress(isPlaying = isPlaying, posMs = posMs, durMs = resolvedDurMs)
			if (stateChanged || kotlin.math.abs(posMs - lastNowPlayingSyncMs) >= 1_000L) {
				lastNowPlayingSyncMs = posMs
				updateNowPlayingMetadata()
			}
		}
	}

	fun playQueue(
		tracks: List<IosTrackItem>,
		startIndex: Int = 0,
		initialPositionMs: Long? = null,
	) {
		if (tracks.isEmpty()) return
		val clampedIndex = startIndex.coerceIn(0, tracks.lastIndex)
		val pickedTrack = tracks[clampedIndex]
		val activeDesc = activeProgressDescriptor
		val isSameTrackExplicitResume = initialPositionMs != null &&
			initialPositionMs > 0L &&
			activeDesc != null &&
			(
				activeDesc.itemId == pickedTrack.id ||
					extractSyncDescriptor(pickedTrack)?.let { incoming ->
						incoming.trackId == activeDesc.trackId && incoming.source == activeDesc.source
					} == true
				)
		if (!isSameTrackExplicitResume) {
			flushCurrentProgress(force = true, refreshListAfter = true, manualSkip = true)
		}
		unshuffledQueue = tracks

		val activeQueue = if (_state.value.shuffleEnabled && tracks.size > 1) {
			val others = tracks.filterIndexed { idx, _ -> idx != clampedIndex }.shuffled()
			listOf(pickedTrack) + others
		} else {
			tracks
		}
		val activeIndex = if (_state.value.shuffleEnabled) 0 else clampedIndex

		_state.update {
			it.copy(
				queue = activeQueue,
				currentIndex = activeIndex,
				errorMessage = null,
			)
		}
		loadAndPlayTrackAt(activeIndex, initialPositionMs = initialPositionMs)
	}

	fun playSingle(
		track: IosTrackItem,
		initialPositionMs: Long? = null,
	) {
		playQueue(listOf(track), 0, initialPositionMs = initialPositionMs)
	}

	fun playNext(track: IosTrackItem) {
		val current = _state.value
		if (current.queue.isEmpty() || current.currentIndex < 0) {
			playSingle(track)
			return
		}
		unshuffledQueue = unshuffledQueue.toMutableList().apply {
			val anchor = current.currentTrack
			val anchorIdx = if (anchor != null) indexOfFirst { it.id == anchor.id } else -1
			add(if (anchorIdx >= 0) anchorIdx + 1 else size, track)
		}
		val updated = current.queue.toMutableList()
		val insertAt = (current.currentIndex + 1).coerceAtMost(updated.size)
		updated.add(insertAt, track)
		_state.update {
			it.copy(
				queue = updated,
				noticeMessage = "将在下一首播放：${track.title}",
			)
		}
	}

	fun appendToQueue(tracks: List<IosTrackItem>) {
		if (tracks.isEmpty()) return
		val current = _state.value
		if (current.queue.isEmpty()) {
			playQueue(tracks, 0)
			return
		}
		unshuffledQueue = unshuffledQueue + tracks
		_state.update {
			it.copy(
				queue = it.queue + tracks,
				noticeMessage = "已追加 ${tracks.size} 首歌曲到队列",
			)
		}
	}

	fun skipToQueueIndex(index: Int) {
		val queue = _state.value.queue
		if (index !in queue.indices) return
		flushCurrentProgress(force = true, refreshListAfter = true, manualSkip = true)
		_state.update { it.copy(currentIndex = index) }
		loadAndPlayTrackAt(index)
	}

	fun removeQueueItem(index: Int) {
		val current = _state.value
		if (index !in current.queue.indices) return
		val removed = current.queue[index]
		val updated = current.queue.toMutableList().apply { removeAt(index) }
		unshuffledQueue = unshuffledQueue.filterNot { it.id == removed.id }

		if (updated.isEmpty()) {
			clearQueue()
			return
		}
		if (index == current.currentIndex) {
			flushCurrentProgress(force = true, refreshListAfter = true, manualSkip = true)
		}
		val newIndex = when {
			index < current.currentIndex -> current.currentIndex - 1
			index == current.currentIndex -> current.currentIndex.coerceAtMost(updated.lastIndex)
			else -> current.currentIndex
		}
		_state.update { it.copy(queue = updated, currentIndex = newIndex) }
		if (index == current.currentIndex) {
			loadAndPlayTrackAt(newIndex)
		}
	}

	fun moveQueueItem(fromIndex: Int, toIndex: Int) {
		val current = _state.value
		if (fromIndex !in current.queue.indices || toIndex !in current.queue.indices || fromIndex == toIndex) {
			return
		}
		val activeTrack = current.currentTrack
		val mutable = current.queue.toMutableList()
		val moved = mutable.removeAt(fromIndex)
		mutable.add(toIndex, moved)
		val nextIndex = activeTrack?.let { t -> mutable.indexOfFirst { it.id == t.id } } ?: current.currentIndex
		if (!current.shuffleEnabled) {
			unshuffledQueue = mutable
		}
		_state.update { it.copy(queue = mutable, currentIndex = nextIndex) }
	}

	fun clearQueue() {
		flushCurrentProgress(force = true, refreshListAfter = true, manualSkip = true)
		progressGeneration++
		avItemReadyGeneration = -1L
		autoResumeInFlightGeneration = -1L
		autoResumeAttempts = 0
		lastAutoResumeAttemptMs = 0L
		activeProgressDescriptor = null
		pendingExplicitResumePositionMs = null
		pendingAutoResumeItem = null
		hadPriorUnfinishedRemoteProgress = false
		reportedUnfinishedThisSession = false
		manualSeekInCurrent = false
		completedCurrent = false
		lastReportedProgressMs = -1L
		lastSyncedUpdatedAt = 0L
		lastPeriodicUploadMs = 0L
		progressLookupJob?.cancel()
		progressLookupJob = null
		resumeCheckJob?.cancel()
		resumeCheckJob = null
		seekDebounceJob?.cancel()
		seekDebounceJob = null
		loadJob?.cancel()
		loadJob = null
		lyricsJob?.cancel()
		lyricsJob = null
		runOnMain {
			queuePlayer.pause()
			queuePlayer.removeAllItems()
			resetActiveItemTrackingOnMain()
			MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = null
		}
		lastObservedPositionMs = 0L
		lastNowPlayingSyncMs = 0L
		_progressFlow.value = IosPlaybackProgress()
		_state.update {
			it.copy(
				queue = emptyList(),
				currentIndex = -1,
				isPlaying = false,
				isLoading = false,
				positionMs = 0L,
				durationMs = 0L,
				lyrics = IosLyricsResult(emptyList(), false),
			)
		}
	}

	fun togglePlayPause() {
		runOnMain { togglePlayPauseOnMain() }
	}

	fun pause() {
		runOnMain { pauseOnMain() }
	}

	fun resume() {
		runOnMain { resumeOnMain() }
	}

	fun next() {
		val current = _state.value
		if (current.queue.isEmpty()) return
		val nextIndex = when {
			current.currentIndex + 1 < current.queue.size -> current.currentIndex + 1
			current.repeatMode == IosRepeatMode.ALL -> 0
			else -> return
		}
		flushScrobbleOnTrackChange()
		flushCurrentProgress(force = true, refreshListAfter = true, manualSkip = true)
		_state.update { it.copy(currentIndex = nextIndex) }
		loadAndPlayTrackAt(nextIndex)
	}

	fun previous() {
		val current = _state.value
		if (current.queue.isEmpty()) return
		if (_progressFlow.value.positionMs > 4_000L) {
			seekTo(0L)
			return
		}
		val prevIndex = when {
			current.currentIndex - 1 >= 0 -> current.currentIndex - 1
			current.repeatMode == IosRepeatMode.ALL -> current.queue.lastIndex
			else -> 0
		}
		flushScrobbleOnTrackChange()
		flushCurrentProgress(force = true, refreshListAfter = true, manualSkip = true)
		_state.update { it.copy(currentIndex = prevIndex) }
		loadAndPlayTrackAt(prevIndex)
	}

	fun seekTo(positionMs: Long) {
		manualSeekInCurrent = true
		autoResumeInFlightGeneration = -1L
		pendingExplicitResumePositionMs = null
		pendingAutoResumeItem = null
		progressLookupJob?.cancel()
		progressLookupJob = null
		resumeCheckJob?.cancel()
		resumeCheckJob = null

		val clamped = positionMs.coerceAtLeast(0L)
		val currentDur = currentSyncedDurationMs(activeProgressDescriptor)
		if (!MeloPlaybackProgressPolicy.shouldMarkCompleted(clamped, currentDur)) {
			completedCurrent = false
		}
		applySeekStateLocally(clamped)
		runOnMain {
			performSeekOnMain(clamped)
		}

		val desc = activeProgressDescriptor ?: return
		if (!isMeloAuthenticated()) return
		if (!currentContinueListeningPrefs().isFeatureEnabled) return
		val gen = progressGeneration
		seekDebounceJob?.cancel()
		seekDebounceJob = scope.launch {
			delay(MeloPlaybackProgressPolicy.SEEK_DEBOUNCE_MS)
			if (!isActive || progressGeneration != gen || activeProgressDescriptor?.itemId != desc.itemId) {
				return@launch
			}
			val latestPrefs = currentContinueListeningPrefs()
			if (!latestPrefs.isFeatureEnabled) return@launch
			val latestDur = currentSyncedDurationMs(desc)
			val isDone = MeloPlaybackProgressPolicy.shouldMarkCompleted(clamped, latestDur)
			if (isDone) {
				completedCurrent = true
				flushCurrentProgress(
					force = true,
					completedOverride = true,
					positionOverrideMs = 0L,
					durationOverrideMs = latestDur,
					refreshListAfter = true,
					manualSkip = false,
				)
			} else {
				completedCurrent = false
				flushCurrentProgress(
					force = true,
					completedOverride = false,
					positionOverrideMs = clamped,
					durationOverrideMs = latestDur,
					refreshListAfter = true,
					manualSkip = false,
				)
			}
		}
	}

	fun cycleRepeatMode() {
		_state.update { current ->
			val next = when (current.repeatMode) {
				IosRepeatMode.OFF -> IosRepeatMode.ALL
				IosRepeatMode.ALL -> IosRepeatMode.ONE
				IosRepeatMode.ONE -> IosRepeatMode.OFF
			}
			current.copy(repeatMode = next)
		}
	}

	fun toggleShuffle() {
		val current = _state.value
		val nextShuffle = !current.shuffleEnabled
		val activeTrack = current.currentTrack
		if (current.queue.isEmpty()) {
			_state.update { it.copy(shuffleEnabled = nextShuffle) }
			return
		}
		if (nextShuffle) {
			if (unshuffledQueue.isEmpty()) unshuffledQueue = current.queue
			val rest = if (activeTrack != null) {
				current.queue.filter { it.id != activeTrack.id }.shuffled()
			} else {
				current.queue.shuffled()
			}
			val shuffled = if (activeTrack != null) listOf(activeTrack) + rest else rest
			_state.update {
				it.copy(
					shuffleEnabled = true,
					queue = shuffled,
					currentIndex = if (activeTrack != null) 0 else 0,
				)
			}
		} else {
			val base = unshuffledQueue.ifEmpty { current.queue }
			val idx = activeTrack?.let { t -> base.indexOfFirst { it.id == t.id } }?.takeIf { it >= 0 } ?: 0
			_state.update {
				it.copy(
					shuffleEnabled = false,
					queue = base,
					currentIndex = idx,
				)
			}
		}
	}

	fun setPlaybackSpeed(speed: Float) {
		val clamped = speed.coerceIn(0.5f, 3.0f)
		_state.update { it.copy(playbackSpeed = clamped) }
		runOnMain {
			if (queuePlayer.timeControlStatus == AVPlayerTimeControlStatusPlaying) {
				queuePlayer.playImmediatelyAtRate(clamped)
			}
			updateNowPlayingMetadata()
		}
	}

	fun setVolume(volume: Float) {
		val clamped = volume.coerceIn(0f, 1f)
		_state.update { it.copy(volume = clamped) }
		applyReplayGainAndVolume()
	}

	fun refreshReplayGain() {
		applyReplayGainAndVolume()
	}

	fun refreshPreloadSettings() {
		runOnMain {
			val track = _state.value.currentTrack ?: return@runOnMain
			val item = queuePlayer.currentItem ?: return@runOnMain
			if (item !== activePlayerItem || activePlayerItemGen != progressGeneration) return@runOnMain
			if (isCurrentItemLocalFile) return@runOnMain
			applyPreferredForwardBufferOnMain(track = track, item = item)
		}
	}

	fun adjustLyricsOffset(deltaMs: Int) {
		val next = (_state.value.lyricsOffsetMs + deltaMs).coerceIn(-5000, 5000)
		setLyricsOffset(next)
	}

	fun resetLyricsOffset() {
		setLyricsOffset(0)
	}

	fun setLyricsOffset(offsetMs: Int) {
		val clamped = offsetMs.coerceIn(-5000, 5000)
		_state.update { it.copy(lyricsOffsetMs = clamped) }
		subsonicManager.updatePrefs { it.copy(lyricsOffsetMs = clamped) }
	}

	fun setSleepTimer(minutes: Int, stopAfterCurrent: Boolean = false) {
		sleepTimerJob?.cancel()
		if (minutes <= 0 && !stopAfterCurrent) {
			_state.update { it.copy(sleepTimer = IosSleepTimerState()) }
			return
		}
		if (stopAfterCurrent) {
			_state.update {
				it.copy(
					sleepTimer = IosSleepTimerState(
						active = true,
						remainingSeconds = 0L,
						stopAfterCurrent = true,
					),
					noticeMessage = "已设置：播完本首后停止播放",
				)
			}
			return
		}
		val totalSeconds = minutes * 60L
		_state.update {
			it.copy(
				sleepTimer = IosSleepTimerState(
					active = true,
					remainingSeconds = totalSeconds,
					stopAfterCurrent = false,
				),
				noticeMessage = "睡眠定时已开启：${minutes} 分钟后暂停",
			)
		}
		sleepTimerJob = scope.launch {
			var remaining = totalSeconds
			while (isActive && remaining > 0L) {
				delay(1000L)
				remaining -= 1L
				_state.update { current ->
					if (!current.sleepTimer.active || current.sleepTimer.stopAfterCurrent) return@update current
					current.copy(sleepTimer = current.sleepTimer.copy(remainingSeconds = remaining))
				}
			}
			if (isActive) {
				runOnMain { pauseOnMain() }
				_state.update {
					it.copy(
						sleepTimer = IosSleepTimerState(),
						noticeMessage = "睡眠定时器已到达，已暂停播放",
					)
				}
			}
		}
	}

	private fun refreshOfflineState() {
		val records = _state.value.offlineTracks.values.toList()
		val offlineTracks = records.map { it.track }
		val totalBytes = records.sumOf { it.sizeBytes }
		val freeBytes = queryFreeSpaceBytes()

		val activeList = downloadTasks.values.filter { it.status == "downloading" }
		val completedList = downloadTasks.values.filter { it.status == "completed" }
		val failedList = downloadTasks.values.filter { it.status == "failed" }

		_offlineState.update {
			it.copy(
				offlineTracks = offlineTracks,
				activeDownloads = activeList,
				completedDownloads = completedList,
				failedDownloads = failedList,
				totalOfflineBytes = totalBytes,
				freeSpaceBytes = freeBytes,
			)
		}
	}

	private fun queryFreeSpaceBytes(): Long {
		return runCatching {
			val attrs = NSFileManager.defaultManager.attributesOfFileSystemForPath(offlineDirPath, error = null)
			(attrs?.get(NSFileSystemFreeSize) as? NSNumber)?.longValue ?: 0L
		}.getOrDefault(0L)
	}

	/**
	 * 估算本机可安全清理的临时缓存大小（不含已离线曲目）：
	 * 包括 NSURLCache 磁盘响应缓存、系统 NSTemporaryDirectory 临时文件以及未在下载的残留 .part 文件。
	 */
	fun estimateTempCacheBytes(): Long {
		val urlCacheBytes = runCatching {
			NSURLCache.sharedURLCache.currentDiskUsage.toLong().coerceAtLeast(0L)
		}.getOrDefault(0L)
		val fm = NSFileManager.defaultManager
		val tmpDir = NSTemporaryDirectory()
		val tmpBytes = runCatching {
			val subpaths = fm.subpathsOfDirectoryAtPath(tmpDir, error = null) ?: return@runCatching 0L
			var sum = 0L
			subpaths.forEach { relAny ->
				val rel = relAny as? String ?: return@forEach
				val full = if (tmpDir.endsWith("/")) "$tmpDir$rel" else "$tmpDir/$rel"
				val attrs = fm.attributesOfItemAtPath(full, error = null) ?: return@forEach
				val fileType = attrs[NSFileType] as? String
				if (fileType == NSFileTypeRegular) {
					sum += (attrs[NSFileSize] as? NSNumber)?.longValue ?: 0L
				}
			}
			sum
		}.getOrDefault(0L)
		val activePartNames = activeDownloadJobs
			.filterValues { it.isActive }
			.keys
			.map { trackId -> "${trackId.replace(Regex("[^a-zA-Z0-9._-]"), "_")}." }
		val stalePartBytes = runCatching {
			val entries = fm.contentsOfDirectoryAtPath(offlineDirPath, error = null) ?: return@runCatching 0L
			var sum = 0L
			entries.forEach { nameAny ->
				val name = nameAny as? String ?: return@forEach
				if (!name.endsWith(".part")) return@forEach
				if (activePartNames.any { prefix -> name.startsWith(prefix) }) return@forEach
				val full = "$offlineDirPath/$name"
				val attrs = fm.attributesOfItemAtPath(full, error = null) ?: return@forEach
				sum += (attrs[NSFileSize] as? NSNumber)?.longValue ?: 0L
			}
			sum
		}.getOrDefault(0L)
		return max(0L, urlCacheBytes + tmpBytes + stalePartBytes)
	}

	/**
	 * 清理临时缓存（保留离线歌曲目录中的已下载音频文件）。
	 */
	fun clearTempCache(): Long {
		val before = estimateTempCacheBytes()
		artworkCache.clear()
		runCatching {
			NSURLCache.sharedURLCache.removeAllCachedResponses()
		}
		val fm = NSFileManager.defaultManager
		val tmpDir = NSTemporaryDirectory()
		runCatching {
			val entries = fm.contentsOfDirectoryAtPath(tmpDir, error = null)
			entries?.forEach { nameAny ->
				val name = nameAny as? String ?: return@forEach
				val full = if (tmpDir.endsWith("/")) "$tmpDir$name" else "$tmpDir/$name"
				fm.removeItemAtPath(full, error = null)
			}
		}
		val activePartNames = activeDownloadJobs
			.filterValues { it.isActive }
			.keys
			.map { trackId -> "${trackId.replace(Regex("[^a-zA-Z0-9._-]"), "_")}." }
		runCatching {
			val entries = fm.contentsOfDirectoryAtPath(offlineDirPath, error = null)
			entries?.forEach { nameAny ->
				val name = nameAny as? String ?: return@forEach
				if (!name.endsWith(".part")) return@forEach
				if (activePartNames.any { prefix -> name.startsWith(prefix) }) return@forEach
				fm.removeItemAtPath("$offlineDirPath/$name", error = null)
			}
		}
		refreshOfflineState()
		return before
	}

	fun isTrackOffline(trackId: String): Boolean {
		val rec = _state.value.offlineTracks[trackId] ?: return false
		return NSFileManager.defaultManager.fileExistsAtPath("$offlineDirPath/${rec.fileName}")
	}

	fun getOfflineProgress(trackId: String): Float? {
		val task = downloadTasks[trackId]
		if (task != null && task.status == "downloading") return task.progress
		if (_state.value.downloadingProgress.containsKey(trackId)) return _state.value.downloadingProgress[trackId]
		if (isTrackOffline(trackId)) return 1.0f
		return null
	}

	fun downloadTrackOffline(track: IosTrackItem) {
		if (track.sourceType == IosTrackSource.DEVICE) {
			return
		}
		if (isTrackOffline(track.id)) {
			return
		}
		if (activeDownloadJobs[track.id]?.isActive == true) {
			return
		}
		val task = IosDownloadTask(
			track = track,
			progress = 0.01f,
			status = "downloading",
		)
		downloadTasks[track.id] = task
		_state.update { it.copy(downloadingProgress = it.downloadingProgress + (track.id to 0.01f)) }
		refreshOfflineState()

		val job = scope.launch {
			try {
				offlineDownloadSemaphore.withPermit {
					if (!isActive || downloadTasks[track.id]?.status != "downloading") {
						return@withPermit
					}
					val url = subsonicManager.resolveStreamUrl(track)
						?: throw IllegalStateException("无法解析音频下载地址")
					val ext = track.fileExtension?.lowercase()?.takeIf { it.isNotBlank() } ?: "mp3"
					val safeName = "${track.id.replace(Regex("[^a-zA-Z0-9._-]"), "_")}.$ext"
					val finalPath = "$offlineDirPath/$safeName"
					val tmpPath = "$finalPath.part"

					val fm = NSFileManager.defaultManager
					if (fm.fileExistsAtPath(tmpPath)) {
						fm.removeItemAtPath(tmpPath, error = null)
					}
					fm.createFileAtPath(tmpPath, contents = null, attributes = null)
					val handle = NSFileHandle.fileHandleForWritingAtPath(tmpPath)
						?: throw IllegalStateException("无法创建本地缓存文件")

					var totalWritten = 0L
					try {
						subsonicManager.rawHttpClient.prepareGet(url).execute { response ->
							if (!response.status.isSuccess()) {
								throw IllegalStateException("下载失败 (HTTP ${response.status.value})")
							}
							val totalLen = response.contentLength() ?: 0L
							val channel = response.bodyAsChannel()
							val buffer = ByteArray(64 * 1024)
							var lastReportedProgress = 0f
							var lastReportedBytes = 0L
							while (!channel.isClosedForRead && isActive) {
								val read = channel.readAvailable(buffer, 0, buffer.size)
								if (read <= 0) break
								val slice = if (read == buffer.size) buffer else buffer.copyOf(read)
								handle.writeData(slice.toNSData())
								totalWritten += read
								val progress = if (totalLen > 0L) {
									(totalWritten.toFloat() / totalLen.toFloat()).coerceIn(0.02f, 0.99f)
								} else {
									0.5f
								}
								val shouldEmit = lastReportedBytes == 0L ||
									(progress - lastReportedProgress) >= 0.02f ||
									(totalWritten - lastReportedBytes) >= 256L * 1024L
								if (shouldEmit) {
									lastReportedProgress = progress
									lastReportedBytes = totalWritten
									downloadTasks[track.id] = IosDownloadTask(
										track = track,
										progress = progress,
										status = "downloading",
										downloadedBytes = totalWritten,
										totalBytes = totalLen,
									)
									_state.update { cur ->
										cur.copy(downloadingProgress = cur.downloadingProgress + (track.id to progress))
									}
									refreshOfflineState()
								}
							}
						}
					} finally {
						handle.closeFile()
					}

					if (!isActive || downloadTasks[track.id]?.status != "downloading") {
						if (fm.fileExistsAtPath(tmpPath)) {
							fm.removeItemAtPath(tmpPath, error = null)
						}
						downloadTasks[track.id] = IosDownloadTask(track = track, status = "cancelled")
						_state.update { it.copy(downloadingProgress = it.downloadingProgress - track.id) }
						refreshOfflineState()
						return@withPermit
					}

					if (fm.fileExistsAtPath(finalPath)) {
						fm.removeItemAtPath(finalPath, error = null)
					}
					fm.moveItemAtPath(tmpPath, toPath = finalPath, error = null)

					val record = IosOfflineTrackRecord(
						track = track,
						fileName = safeName,
						sizeBytes = totalWritten,
						savedAtEpochSec = NSDate().timeIntervalSince1970.roundToLong(),
					)
					val nextMap = _state.value.offlineTracks + (track.id to record)
					persistOfflineRecords(nextMap)
					downloadTasks[track.id] = IosDownloadTask(
						track = track,
						progress = 1.0f,
						status = "completed",
						downloadedBytes = totalWritten,
						totalBytes = totalWritten,
					)
					_state.update {
						it.copy(
							offlineTracks = nextMap,
							downloadingProgress = it.downloadingProgress - track.id,
							noticeMessage = "已离线缓存：${track.title}",
						)
					}
					refreshOfflineState()
				}
			} catch (e: CancellationException) {
				val fm = NSFileManager.defaultManager
				val ext = track.fileExtension?.lowercase()?.takeIf { it.isNotBlank() } ?: "mp3"
				val safeName = "${track.id.replace(Regex("[^a-zA-Z0-9._-]"), "_")}.$ext"
				val tmpPath = "$offlineDirPath/$safeName.part"
				if (fm.fileExistsAtPath(tmpPath)) {
					fm.removeItemAtPath(tmpPath, error = null)
				}
				downloadTasks[track.id] = IosDownloadTask(track = track, status = "cancelled")
				_state.update { it.copy(downloadingProgress = it.downloadingProgress - track.id) }
				refreshOfflineState()
				throw e
			} catch (e: Throwable) {
				downloadTasks[track.id] = IosDownloadTask(
					track = track,
					status = "failed",
					error = e.message ?: "下载异常",
				)
				_state.update {
					it.copy(
						downloadingProgress = it.downloadingProgress - track.id,
						errorMessage = "离线下载失败：${e.message ?: "网络异常"}",
					)
				}
				refreshOfflineState()
			} finally {
				activeDownloadJobs.remove(track.id)
			}
		}
		activeDownloadJobs[track.id] = job
	}

	fun downloadTracksOffline(tracks: List<IosTrackItem>) {
		tracks.forEach { downloadTrackOffline(it) }
	}

	fun cancelDownload(trackId: String) {
		activeDownloadJobs[trackId]?.cancel()
		activeDownloadJobs.remove(trackId)
		val task = downloadTasks[trackId]
		if (task != null) {
			if (task.status == "downloading") {
				downloadTasks[trackId] = task.copy(status = "cancelled")
			} else if (task.status == "failed") {
				downloadTasks.remove(trackId)
			}
		}
		_state.update { it.copy(downloadingProgress = it.downloadingProgress - trackId) }
		refreshOfflineState()
	}

	fun cancelDownloads(trackIds: Collection<String>) {
		if (trackIds.isEmpty()) return
		trackIds.forEach { trackId ->
			activeDownloadJobs[trackId]?.cancel()
			activeDownloadJobs.remove(trackId)
			val task = downloadTasks[trackId]
			if (task != null) {
				if (task.status == "downloading") {
					downloadTasks[trackId] = task.copy(status = "cancelled")
				} else if (task.status == "failed") {
					downloadTasks.remove(trackId)
				}
			}
		}
		_state.update { it.copy(downloadingProgress = it.downloadingProgress - trackIds.toSet()) }
		refreshOfflineState()
	}

	fun cancelAllDownloads() {
		activeDownloadJobs.values.forEach { it.cancel() }
		activeDownloadJobs.clear()
		downloadTasks.values.filter { it.status == "downloading" }.forEach {
			downloadTasks[it.track.id] = it.copy(status = "cancelled")
		}
		_state.update { it.copy(downloadingProgress = emptyMap()) }
		refreshOfflineState()
	}

	fun retryFailedDownload(trackId: String) {
		val task = downloadTasks[trackId] ?: return
		downloadTrackOffline(task.track)
	}

	fun retryFailedDownloads(trackIds: Collection<String>) {
		val targets = trackIds.mapNotNull { id -> downloadTasks[id]?.takeIf { it.status == "failed" }?.track }
		targets.forEach { downloadTrackOffline(it) }
	}

	fun retryAllFailedDownloads() {
		val failed = downloadTasks.values.filter { it.status == "failed" }.map { it.track }
		failed.forEach { downloadTrackOffline(it) }
	}

	fun deleteOfflineTrack(trackId: String) {
		val existing = _state.value.offlineTracks[trackId] ?: return
		val fullPath = "$offlineDirPath/${existing.fileName}"
		if (NSFileManager.defaultManager.fileExistsAtPath(fullPath)) {
			NSFileManager.defaultManager.removeItemAtPath(fullPath, error = null)
		}
		val nextMap = _state.value.offlineTracks - trackId
		persistOfflineRecords(nextMap)
		downloadTasks.remove(trackId)
		_state.update {
			it.copy(
				offlineTracks = nextMap,
				noticeMessage = "已删除离线文件：${existing.track.title}",
			)
		}
		refreshOfflineState()
	}

	fun deleteOfflineTracks(trackIds: Collection<String>) {
		if (trackIds.isEmpty()) return
		val fm = NSFileManager.defaultManager
		var removedCount = 0
		val currentMap = _state.value.offlineTracks
		val idSet = trackIds.toSet()
		idSet.forEach { trackId ->
			val existing = currentMap[trackId] ?: return@forEach
			val fullPath = "$offlineDirPath/${existing.fileName}"
			if (fm.fileExistsAtPath(fullPath)) {
				fm.removeItemAtPath(fullPath, error = null)
			}
			downloadTasks.remove(trackId)
			removedCount++
		}
		if (removedCount == 0) return
		val nextMap = currentMap - idSet
		persistOfflineRecords(nextMap)
		_state.update {
			it.copy(
				offlineTracks = nextMap,
				noticeMessage = "已删除 $removedCount 首离线缓存",
			)
		}
		refreshOfflineState()
	}

	fun clearAllOfflineTracks() {
		val records = _state.value.offlineTracks.values
		val fm = NSFileManager.defaultManager
		records.forEach { rec ->
			val fullPath = "$offlineDirPath/${rec.fileName}"
			if (fm.fileExistsAtPath(fullPath)) {
				fm.removeItemAtPath(fullPath, error = null)
			}
		}
		persistOfflineRecords(emptyMap())
		downloadTasks.clear()
		_state.update {
			it.copy(
				offlineTracks = emptyMap(),
				noticeMessage = "已清空全部离线缓存",
			)
		}
		refreshOfflineState()
	}

	fun startFullLibraryOfflineDownload(tracksProvider: suspend () -> List<IosTrackItem>) {
		scope.launch {
			try {
				val tracks = tracksProvider()
				val unOffline = tracks.filter { !isTrackOffline(it.id) }
				downloadTracksOffline(unOffline)
			} catch (e: Throwable) {
				_state.update { it.copy(errorMessage = "获取全库曲目失败：${e.message}") }
			}
		}
	}

	fun totalOfflineBytes(): Long = _state.value.offlineTracks.values.sumOf { it.sizeBytes }

	fun clearMessages() {
		_state.update { it.copy(errorMessage = null, noticeMessage = null) }
	}

	private fun loadAndPlayTrackAt(
		index: Int,
		initialPositionMs: Long? = null,
		isLanFallbackRetry: Boolean = false,
	) {
		val track = _state.value.queue.getOrNull(index) ?: return
		if (!isLanFallbackRetry) {
			lanFallbackRetriedTrackId = null
		}
		loadJob?.cancel()
		lyricsJob?.cancel()
		progressLookupJob?.cancel()
		progressLookupJob = null
		resumeCheckJob?.cancel()
		resumeCheckJob = null
		seekDebounceJob?.cancel()
		seekDebounceJob = null

		val normalizedInitialPosMs = initialPositionMs?.takeIf { it > 0L }
		val trackProgressGen = ++progressGeneration
		avItemReadyGeneration = -1L
		autoResumeInFlightGeneration = -1L
		autoResumeAttempts = 0
		lastAutoResumeAttemptMs = 0L
		pendingExplicitResumePositionMs = normalizedInitialPosMs
		pendingAutoResumeItem = null
		hadPriorUnfinishedRemoteProgress = normalizedInitialPosMs != null
		reportedUnfinishedThisSession = false
		manualSeekInCurrent = false
		completedCurrent = false
		lastReportedProgressMs = -1L
		lastSyncedUpdatedAt = 0L
		lastPeriodicUploadMs = currentEpochMs()
		val syncDesc = extractSyncDescriptor(track)
		activeProgressDescriptor = syncDesc

		activeScrobbleTrackId = track.id
		activeScrobbleReported = false
		accumulatedPlayedMs = 0L
		lastObservedPositionMs = 0L
		lastNowPlayingSyncMs = 0L

		val initialLocalHint = track.sourceType == IosTrackSource.DEVICE ||
			_state.value.offlineTracks.containsKey(track.id)
		_progressFlow.value = IosPlaybackProgress(
			positionMs = 0L,
			durationMs = track.durationMs,
			bufferedMs = if (initialLocalHint) track.durationMs else 0L,
			networkBytesPerSec = 0L,
			isLocalCached = initialLocalHint,
		)
		_state.update {
			it.copy(
				isLoading = true,
				positionMs = 0L,
				durationMs = track.durationMs,
				lyrics = IosLyricsResult(emptyList(), false),
				lyricsLoading = true,
				errorMessage = null,
			)
		}

		// Load lyrics in parallel
		lyricsJob = scope.launch {
			val fetched = subsonicManager.fetchLyrics(track)
			if (_state.value.currentTrack?.id == track.id) {
				_state.update { it.copy(lyrics = fetched, lyricsLoading = false) }
			}
		}

		val continuePrefs = currentContinueListeningPrefs()
		if (normalizedInitialPosMs == null &&
			syncDesc != null &&
			isMeloAuthenticated() &&
			continuePrefs.isFeatureEnabled
		) {
			progressLookupJob = scope.launch {
				val resp = try {
					subsonicManager.meloApiClient.lookupPlaybackProgress(
						trackId = syncDesc.trackId,
						source = syncDesc.source,
						sourceId = syncDesc.sourceId,
					)
				} catch (e: CancellationException) {
					throw e
				} catch (_: Throwable) {
					null
				}
				val item = resp?.item ?: return@launch
				if (!isActive || progressGeneration != trackProgressGen) {
					return@launch
				}
				if (!item.completed && item.positionMs > 0L) {
					hadPriorUnfinishedRemoteProgress = true
				}
				if (item.updatedAt > lastSyncedUpdatedAt) {
					lastSyncedUpdatedAt = item.updatedAt
				}
				if (manualSeekInCurrent) {
					return@launch
				}
				val latestPrefs = currentContinueListeningPrefs()
				val resolvedDur = item.durationMs.coerceAtLeast(currentSyncedDurationMs(syncDesc))
				if (latestPrefs.isFeatureEnabled &&
					latestPrefs.autoResumeOnPlay &&
					(resolvedDur <= 0L || MeloPlaybackProgressPolicy.shouldAutoResume(item, resolvedDur, latestPrefs))
				) {
					pendingAutoResumeItem = item
					runOnMain {
						maybeApplyAutoResumeOnMain(trackProgressGen)
					}
				}
			}
		}

		// Fetch artwork for lock screen
		val coverUrl = track.coverUrl ?: subsonicManager.buildCoverUrl(track.coverArtId, size = 512)
		fetchArtworkForNowPlaying(coverUrl)

		loadJob = scope.launch {
			var bgTaskId: UIBackgroundTaskIdentifier = UIBackgroundTaskInvalid
			runOnMain {
				bgTaskId = UIApplication.sharedApplication.beginBackgroundTaskWithExpirationHandler {
					if (bgTaskId != UIBackgroundTaskInvalid) {
						UIApplication.sharedApplication.endBackgroundTask(bgTaskId)
						bgTaskId = UIBackgroundTaskInvalid
					}
				}
			}
			try {
				val nsUrl = resolvePlayableNsUrl(track)
					?: throw IllegalStateException("无法获取该曲目的播放地址")
				val launchedJob = this@launch.coroutineContext[Job]
				if (!isActive) return@launch
				runOnMain {
					if (launchedJob?.isCancelled == true || loadJob !== launchedJob || _state.value.currentTrack?.id != track.id) {
						return@runOnMain
					}
					configureAudioSessionOnMain()
					val isLocalFile = nsUrl.isFileURL()
					val resolvedUrlStr = nsUrl.absoluteString.orEmpty()
					val usedLan = !isLocalFile && (
						lanRouteManager?.isUrlMatchingActiveLan(
							url = resolvedUrlStr,
							forMelo = track.sourceType == IosTrackSource.MELOKEEP,
						) == true
					)
					val item = AVPlayerItem(uRL = nsUrl)
					activePlayerItem = item
					activePlayerItemGen = trackProgressGen
					isCurrentItemLocalFile = isLocalFile
					activeItemUsedLan = usedLan
					appliedPreloadItem = null
					lastAppliedPreloadDurationSec = -1.0
					lastAppliedDurationHintSec = 0.0
					resetSpeedSamplingOnMain(isLocalFile = isLocalFile)
					if (!isLocalFile) {
						applyPreferredForwardBufferOnMain(
							track = track,
							item = item,
							durationHintSec = track.durationSec,
						)
					} else {
						val initialDur = _progressFlow.value.durationMs.coerceAtLeast(track.durationMs)
						_progressFlow.update { current ->
							current.copy(
								bufferedMs = initialDur,
								networkBytesPerSec = 0L,
								isLocalCached = true,
							)
						}
					}
					queuePlayer.removeAllItems()
					queuePlayer.insertItem(item, afterItem = null)
					applyReplayGainAndVolumeOnMain(track)
					queuePlayer.playImmediatelyAtRate(_state.value.playbackSpeed)
					avItemReadyGeneration = trackProgressGen
					maybeApplyAutoResumeOnMain(trackProgressGen)
					_state.update { current ->
						if (current.currentTrack?.id == track.id) {
							current.copy(isPlaying = true, isLoading = false)
						} else {
							current
						}
					}
					updateNowPlayingMetadata()
				}
				// Report now-playing to Navidrome
				subsonicManager.scrobble(track, submission = false)
			} catch (e: CancellationException) {
				throw e
			} catch (e: Throwable) {
				progressLookupJob?.cancel()
				progressLookupJob = null
				_state.update {
					it.copy(
						isLoading = false,
						isPlaying = false,
						errorMessage = "播放失败：${e.message ?: "请检查网络或服务器"}",
					)
				}
			} finally {
				if (bgTaskId != UIBackgroundTaskInvalid) {
					val idToEnd = bgTaskId
					runOnMain { UIApplication.sharedApplication.endBackgroundTask(idToEnd) }
				}
			}
		}
	}

	private fun maybeFallbackFromLanOnMain(failedItem: AVPlayerItem): Boolean {
		if (!activeItemUsedLan || failedItem !== activePlayerItem) {
			return false
		}
		val currentState = _state.value
		val track = currentState.currentTrack ?: return false
		val idx = currentState.currentIndex
		if (idx !in currentState.queue.indices) {
			return false
		}
		if (lanFallbackRetriedTrackId == track.id) {
			return false
		}
		lanFallbackRetriedTrackId = track.id
		activeItemUsedLan = false
		lanRouteManager?.reportLanFailure(forMelo = track.sourceType == IosTrackSource.MELOKEEP)
		val resumePosMs = _progressFlow.value.positionMs.takeIf { it > 1_000L }
		loadAndPlayTrackAt(
			index = idx,
			initialPositionMs = resumePosMs,
			isLanFallbackRetry = true,
		)
		return true
	}

	private suspend fun resolvePlayableNsUrl(track: IosTrackItem): NSURL? {
		if (track.sourceType == IosTrackSource.DEVICE) {
			val localPath = track.rawId
			if (localPath.isNotBlank() && NSFileManager.defaultManager.fileExistsAtPath(localPath)) {
				return NSURL.fileURLWithPath(localPath)
			}
			return null
		}
		val offlineRec = _state.value.offlineTracks[track.id]
		if (offlineRec != null) {
			val path = "$offlineDirPath/${offlineRec.fileName}"
			if (NSFileManager.defaultManager.fileExistsAtPath(path)) {
				return NSURL.fileURLWithPath(path)
			}
		}
		val remoteUrl = subsonicManager.resolveStreamUrl(track) ?: return null
		return NSURL.URLWithString(remoteUrl)
	}

	private fun handleItemDidPlayToEnd() {
		val current = _state.value
		val track = current.currentTrack ?: return
		val finalDur = _progressFlow.value.durationMs
			.coerceAtLeast(current.durationMs)
			.coerceAtLeast(track.durationMs)
		flushCurrentProgress(
			force = true,
			completedOverride = true,
			positionOverrideMs = 0L,
			durationOverrideMs = finalDur,
			refreshListAfter = true,
			manualSkip = false,
		)
		if (!activeScrobbleReported && activeScrobbleTrackId == track.id) {
			activeScrobbleReported = true
			val playedMs = accumulatedPlayedMs
			scope.launch { subsonicManager.scrobble(track, submission = true, playedMs = playedMs) }
		}

		if (current.sleepTimer.active && current.sleepTimer.stopAfterCurrent) {
			sleepTimerJob?.cancel()
			_state.update {
				it.copy(
					isPlaying = false,
					isLoading = false,
					sleepTimer = IosSleepTimerState(),
					noticeMessage = "本首播放完毕，已停止",
				)
			}
			pauseOnMain()
			return
		}

		if (current.repeatMode == IosRepeatMode.ONE) {
			activeScrobbleReported = false
			accumulatedPlayedMs = 0L
			completedCurrent = false
			manualSeekInCurrent = false
			pendingExplicitResumePositionMs = null
			pendingAutoResumeItem = null
			hadPriorUnfinishedRemoteProgress = false
			reportedUnfinishedThisSession = false
			lastReportedProgressMs = -1L
			lastPeriodicUploadMs = currentEpochMs()
			performSeekOnMain(0L)
			resumeOnMain(checkRemoteAdvance = false)
			return
		}

		val nextIndex = when {
			current.currentIndex + 1 < current.queue.size -> current.currentIndex + 1
			current.repeatMode == IosRepeatMode.ALL && current.queue.isNotEmpty() -> 0
			else -> -1
		}
		if (nextIndex >= 0) {
			_state.update { it.copy(currentIndex = nextIndex) }
			loadAndPlayTrackAt(nextIndex)
		} else {
			activeProgressDescriptor = null
			loadJob?.cancel()
			loadJob = null
			queuePlayer.pause()
			_progressFlow.value = IosPlaybackProgress(
				positionMs = finalDur,
				durationMs = finalDur,
				bufferedMs = finalDur,
				networkBytesPerSec = 0L,
				isLocalCached = isCurrentItemLocalFile,
			)
			_state.update { it.copy(isPlaying = false, isLoading = false, positionMs = finalDur) }
			updateNowPlayingMetadata()
		}
	}

	private fun checkAndSubmitScrobble(durationMs: Long) {
		val track = _state.value.currentTrack ?: return
		if (activeScrobbleReported || activeScrobbleTrackId != track.id) return
		val thresholdMs = if (durationMs > 10_000L) {
			min(durationMs / 2L, 240_000L)
		} else {
			5_000L
		}
		if (accumulatedPlayedMs >= thresholdMs) {
			activeScrobbleReported = true
			val playedMs = accumulatedPlayedMs
			scope.launch {
				subsonicManager.scrobble(
					track = track,
					submission = true,
					playedMs = playedMs,
					durationMsOverride = durationMs,
				)
			}
		}
	}

	private fun flushScrobbleOnTrackChange() {
		val track = _state.value.currentTrack ?: return
		if (!activeScrobbleReported && activeScrobbleTrackId == track.id && accumulatedPlayedMs >= 30_000L) {
			activeScrobbleReported = true
			val playedMs = accumulatedPlayedMs
			scope.launch { subsonicManager.scrobble(track, submission = true, playedMs = playedMs) }
		}
	}

	private fun togglePlayPauseOnMain() {
		if (_state.value.isPlaying || _state.value.isLoading) {
			pauseOnMain()
		} else {
			resumeOnMain()
		}
	}

	private fun pauseOnMain() {
		loadJob?.cancel()
		loadJob = null
		progressLookupJob?.cancel()
		progressLookupJob = null
		resumeCheckJob?.cancel()
		resumeCheckJob = null
		queuePlayer.pause()
		_state.update { it.copy(isPlaying = false, isLoading = false) }
		updateNowPlayingMetadata()
		flushCurrentProgress(force = true, refreshListAfter = true)
	}

	private fun resumeOnMain(checkRemoteAdvance: Boolean = true) {
		if (queuePlayer.currentItem == null && _state.value.currentTrack != null) {
			loadAndPlayTrackAt(_state.value.currentIndex)
			return
		}
		configureAudioSessionOnMain()
		queuePlayer.playImmediatelyAtRate(_state.value.playbackSpeed)
		_state.update { it.copy(isPlaying = true) }
		updateNowPlayingMetadata()
		if (checkRemoteAdvance) {
			scheduleRemoteAdvanceCheckOnResume()
		}
	}

	private fun currentEpochMs(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()

	private fun isMeloAuthenticated(): Boolean =
		subsonicManager.meloApiClient.settingsStore.currentConfig().isAuthenticated

	private fun currentContinueListeningPrefs(): MeloContinueListeningPrefs =
		subsonicManager.meloApiClient.settingsStore.continueListeningPrefs.value

	private fun currentSyncedPositionMs(): Long =
		_progressFlow.value.positionMs.coerceAtLeast(lastObservedPositionMs).coerceAtLeast(0L)

	private fun currentSyncedDurationMs(desc: IosTrackProgressDescriptor?): Long =
		_progressFlow.value.durationMs
			.coerceAtLeast(_state.value.durationMs)
			.coerceAtLeast(desc?.durationMs ?: 0L)
			.coerceAtLeast(0L)

	private fun applySeekStateLocally(clamped: Long) {
		lastObservedPositionMs = clamped
		lastNowPlayingSyncMs = clamped
		_progressFlow.update { current ->
			val dur = current.durationMs.coerceAtLeast(_state.value.durationMs)
			current.copy(positionMs = clamped, durationMs = dur)
		}
	}

	private fun performSeekOnMain(positionMs: Long) {
		val clamped = positionMs.coerceAtLeast(0L)
		applySeekStateLocally(clamped)
		queuePlayer.seekToTime(
			time = CMTimeMakeWithSeconds(clamped / 1000.0, 600),
			toleranceBefore = CMTimeMakeWithSeconds(0.05, 600),
			toleranceAfter = CMTimeMakeWithSeconds(0.05, 600),
		) { _ ->
			updateNowPlayingMetadata()
		}
	}

	private fun extractSyncDescriptor(track: IosTrackItem?): IosTrackProgressDescriptor? {
		val currentTrack = track ?: return null
		if (currentTrack.sourceType == IosTrackSource.DEVICE) return null
		val rawId = currentTrack.rawId.trim()
		if (rawId.isBlank()) return null
		if (!MeloPlaybackProgressPolicy.isSyncableTrackId(currentTrack.id) ||
			!MeloPlaybackProgressPolicy.isSyncableTrackId(rawId)
		) {
			return null
		}

		val mappedTrackId: String
		val source: String
		val sourceId: String?
		when (currentTrack.sourceType) {
			IosTrackSource.NAVIDROME -> {
				val normalized = rawId.removePrefix("navidrome-")
				if (normalized.isBlank()) return null
				mappedTrackId = normalized
				source = "navidrome"
				sourceId = normalized
			}
			IosTrackSource.MELOKEEP -> {
				when {
					rawId.startsWith("asset:") -> {
						val sid = rawId.removePrefix("asset:")
						if (sid.isBlank()) return null
						mappedTrackId = rawId
						source = "local"
						sourceId = sid
					}
					rawId.startsWith("local-") -> {
						val sid = rawId.removePrefix("local-")
						if (sid.isBlank()) return null
						mappedTrackId = "asset:$sid"
						source = "local"
						sourceId = sid
					}
					rawId.startsWith("navidrome-") -> {
						val sid = rawId.removePrefix("navidrome-")
						if (sid.isBlank()) return null
						mappedTrackId = sid
						source = "navidrome"
						sourceId = sid
					}
					else -> {
						mappedTrackId = rawId
						source = "melokeep"
						sourceId = null
					}
				}
			}
			IosTrackSource.DEVICE -> return null
		}

		val sanitizedCover = when (currentTrack.sourceType) {
			IosTrackSource.NAVIDROME ->
				currentTrack.coverArtId?.trim()?.takeIf { it.isNotEmpty() }
			IosTrackSource.MELOKEEP ->
				subsonicManager.meloApiClient.sanitizeMediaUrlForStorage(
					currentTrack.coverUrl ?: currentTrack.coverArtId
				)
			IosTrackSource.DEVICE -> null
		}

		return IosTrackProgressDescriptor(
			itemId = currentTrack.id,
			trackId = mappedTrackId,
			source = source,
			sourceId = sourceId,
			title = currentTrack.title,
			artist = currentTrack.artist,
			album = currentTrack.album,
			cover = sanitizedCover,
			durationMs = currentTrack.durationMs,
		)
	}

	private fun maybeApplyAutoResumeOnMain(expectedGen: Long) {
		if (progressGeneration != expectedGen ||
			avItemReadyGeneration != expectedGen ||
			manualSeekInCurrent ||
			autoResumeInFlightGeneration == expectedGen
		) {
			return
		}
		val track = _state.value.currentTrack ?: return
		val explicitTargetMs = pendingExplicitResumePositionMs?.takeIf { it > 0L }
		val targetMs: Long
		val isExplicitResume: Boolean
		if (explicitTargetMs != null) {
			val dur = currentSyncedDurationMs(activeProgressDescriptor).coerceAtLeast(track.durationMs)
			targetMs = if (dur > 0L) {
				explicitTargetMs.coerceAtMost((dur - 1_000L).coerceAtLeast(0L))
			} else {
				explicitTargetMs
			}
			isExplicitResume = true
		} else {
			val item = pendingAutoResumeItem ?: return
			val desc = activeProgressDescriptor ?: return
			if (desc.itemId != track.id) return

			val prefs = currentContinueListeningPrefs()
			val dur = item.durationMs.coerceAtLeast(track.durationMs).coerceAtLeast(_state.value.durationMs)
			if (!MeloPlaybackProgressPolicy.shouldAutoResume(item, dur, prefs)) {
				pendingAutoResumeItem = null
				return
			}
			targetMs = item.positionMs
			isExplicitResume = false
		}
		val now = currentEpochMs()
		if (autoResumeAttempts >= 10) {
			pendingExplicitResumePositionMs = null
			pendingAutoResumeItem = null
			return
		}
		if (autoResumeAttempts > 0 && now - lastAutoResumeAttemptMs < 350L) {
			return
		}
		autoResumeAttempts++
		lastAutoResumeAttemptMs = now
		autoResumeInFlightGeneration = expectedGen

		applySeekStateLocally(targetMs)
		queuePlayer.seekToTime(
			time = CMTimeMakeWithSeconds(targetMs / 1000.0, 600),
			toleranceBefore = CMTimeMakeWithSeconds(0.05, 600),
			toleranceAfter = CMTimeMakeWithSeconds(0.05, 600),
		) { finished ->
			runOnMain {
				if (autoResumeInFlightGeneration == expectedGen) {
					autoResumeInFlightGeneration = -1L
				}
				if (progressGeneration != expectedGen ||
					manualSeekInCurrent ||
					_state.value.currentTrack?.id != track.id
				) {
					return@runOnMain
				}
				if (finished) {
					pendingExplicitResumePositionMs = null
					pendingAutoResumeItem = null
					lastReportedProgressMs = targetMs
					applySeekStateLocally(targetMs)
					val clock = MeloPlaybackProgressPolicy.formatClock(targetMs)
					val notice = if (isExplicitResume) "已继续收听：$clock" else "已同步续播至 $clock"
					_state.update { current ->
						if (current.currentTrack?.id == track.id) {
							current.copy(noticeMessage = notice)
						} else {
							current
						}
					}
					updateNowPlayingMetadata()
				} else {
					updateNowPlayingMetadata()
				}
			}
		}
	}

	private fun scheduleRemoteAdvanceCheckOnResume() {
		val desc = activeProgressDescriptor ?: return
		if (!isMeloAuthenticated()) return
		val initialPrefs = currentContinueListeningPrefs()
		if (!initialPrefs.isFeatureEnabled || !initialPrefs.autoResumeOnPlay) return
		val gen = progressGeneration
		val localPosSnapshot = currentSyncedPositionMs()
		resumeCheckJob?.cancel()
		resumeCheckJob = scope.launch {
			val resp = try {
				subsonicManager.meloApiClient.lookupPlaybackProgress(
					trackId = desc.trackId,
					source = desc.source,
					sourceId = desc.sourceId,
				)
			} catch (e: CancellationException) {
				throw e
			} catch (_: Throwable) {
				return@launch
			}
			val item = resp.item ?: return@launch
			if (!isActive || progressGeneration != gen || activeProgressDescriptor?.itemId != desc.itemId) {
				return@launch
			}
			if (!item.completed && item.positionMs > 0L) {
				hadPriorUnfinishedRemoteProgress = true
			}
			if (item.updatedAt <= lastSyncedUpdatedAt) return@launch
			lastSyncedUpdatedAt = item.updatedAt

			val prefs = currentContinueListeningPrefs()
			val dur = item.durationMs.coerceAtLeast(currentSyncedDurationMs(desc))
			if (!MeloPlaybackProgressPolicy.shouldAutoResume(item, dur, prefs)) {
				return@launch
			}
			if (abs(item.positionMs - localPosSnapshot) < MeloPlaybackProgressPolicy.RESUME_STALE_DIFF_MS) {
				return@launch
			}
			runOnMain {
				if (progressGeneration != gen || activeProgressDescriptor?.itemId != desc.itemId) {
					return@runOnMain
				}
				val currentPos = currentSyncedPositionMs()
				if (abs(item.positionMs - currentPos) >= MeloPlaybackProgressPolicy.RESUME_STALE_DIFF_MS) {
					lastReportedProgressMs = item.positionMs
					performSeekOnMain(item.positionMs)
					val clock = MeloPlaybackProgressPolicy.formatClock(item.positionMs)
					_state.update { current ->
						if (current.currentTrack?.id == desc.itemId) {
							current.copy(noticeMessage = "已同步续播至 $clock")
						} else {
							current
						}
					}
				}
			}
		}
	}

	private fun maybeReportPeriodicProgress(isPlaying: Boolean, posMs: Long, durMs: Long) {
		if (!isPlaying || completedCurrent) return
		if (activeProgressDescriptor == null || !isMeloAuthenticated()) return
		if (progressLookupJob?.isActive == true ||
			pendingAutoResumeItem != null ||
			pendingExplicitResumePositionMs != null
		) {
			return
		}
		val prefs = currentContinueListeningPrefs()
		if (!prefs.isFeatureEnabled) return

		val now = currentEpochMs()
		if (now - lastPeriodicUploadMs < MeloPlaybackProgressPolicy.REPORT_INTERVAL_MS) {
			return
		}
		if (MeloPlaybackProgressPolicy.shouldMarkCompleted(posMs, durMs)) {
			val shouldMark = hadPriorUnfinishedRemoteProgress ||
				reportedUnfinishedThisSession ||
				MeloPlaybackProgressPolicy.isTrackEligibleForProgress(durMs, prefs)
			if (!shouldMark) {
				completedCurrent = true
				return
			}
			flushCurrentProgress(
				force = true,
				completedOverride = true,
				positionOverrideMs = 0L,
				durationOverrideMs = durMs,
				refreshListAfter = true,
				manualSkip = false,
			)
			return
		}
		if (!MeloPlaybackProgressPolicy.shouldRecordProgress(
				positionMs = posMs,
				durationMs = durMs,
				lastReportedMs = lastReportedProgressMs,
				prefs = prefs,
				force = false,
			)
		) {
			return
		}
		flushCurrentProgress(
			force = false,
			positionOverrideMs = posMs,
			durationOverrideMs = durMs,
			refreshListAfter = false,
			manualSkip = false,
		)
	}

	private fun flushCurrentProgress(
		force: Boolean,
		completedOverride: Boolean? = null,
		positionOverrideMs: Long? = null,
		durationOverrideMs: Long? = null,
		refreshListAfter: Boolean = false,
		manualSkip: Boolean = false,
	) {
		val desc = activeProgressDescriptor ?: return
		if (!isMeloAuthenticated()) return
		val prefs = currentContinueListeningPrefs()
		if (!prefs.isFeatureEnabled) return
		if (completedCurrent && completedOverride != true) return

		val pos = (positionOverrideMs ?: currentSyncedPositionMs()).coerceAtLeast(0L)
		val dur = (durationOverrideMs ?: currentSyncedDurationMs(desc)).coerceAtLeast(0L)

		val effectiveCompleted = completedOverride
			?: if (MeloPlaybackProgressPolicy.shouldMarkCompleted(pos, dur)) true else null

		if (effectiveCompleted == true) {
			val shouldMark = hadPriorUnfinishedRemoteProgress ||
				reportedUnfinishedThisSession ||
				MeloPlaybackProgressPolicy.isTrackEligibleForProgress(dur, prefs)
			if (!shouldMark) {
				completedCurrent = true
				return
			}
			completedCurrent = true
			reportedUnfinishedThisSession = false
			lastReportedProgressMs = 0L
			val now = currentEpochMs()
			lastPeriodicUploadMs = now
			sendProgressUpsert(
				desc = desc,
				positionMs = 0L,
				durationMs = dur,
				completed = true,
				clientUpdatedAt = now,
				refreshListAfter = refreshListAfter,
			)
			return
		}

		if (manualSkip) {
			if (!prefs.recordOnManualSkip) {
				val shouldRevokeTemp = reportedUnfinishedThisSession && !hadPriorUnfinishedRemoteProgress
				reportedUnfinishedThisSession = false
				if (shouldRevokeTemp) {
					revokeTemporaryProgress(desc = desc, refreshListAfter = true)
				}
				return
			}
			if (!MeloPlaybackProgressPolicy.shouldRecordProgress(
					positionMs = pos,
					durationMs = dur,
					lastReportedMs = lastReportedProgressMs,
					prefs = prefs,
					force = true,
				)
			) {
				return
			}
		} else {
			if (!MeloPlaybackProgressPolicy.shouldRecordProgress(
					positionMs = pos,
					durationMs = dur,
					lastReportedMs = lastReportedProgressMs,
					prefs = prefs,
					force = force,
				)
			) {
				return
			}
		}

		if (effectiveCompleted == false) {
			completedCurrent = false
		}
		lastReportedProgressMs = pos
		reportedUnfinishedThisSession = true
		val now = currentEpochMs()
		lastPeriodicUploadMs = now
		sendProgressUpsert(
			desc = desc,
			positionMs = pos,
			durationMs = dur,
			completed = effectiveCompleted,
			clientUpdatedAt = now,
			refreshListAfter = refreshListAfter,
		)
	}

	private fun sendProgressUpsert(
		desc: IosTrackProgressDescriptor,
		positionMs: Long,
		durationMs: Long,
		completed: Boolean?,
		clientUpdatedAt: Long,
		refreshListAfter: Boolean,
	) {
		val request = MeloPlaybackProgressUpsertRequest(
			trackId = desc.trackId,
			source = desc.source,
			sourceId = desc.sourceId,
			title = desc.title.ifBlank { null },
			artist = desc.artist.ifBlank { null },
			album = desc.album.ifBlank { null },
			cover = desc.cover,
			positionMs = positionMs,
			durationMs = durationMs,
			completed = completed,
			clientUpdatedAt = clientUpdatedAt,
		)
		val itemId = desc.itemId
		val previousJob = if (activeTrackProgressItemId == itemId) activeTrackProgressJob else null
		val job = scope.launch {
			if (previousJob != null) {
				withTimeoutOrNull(5_000L) {
					runCatching { previousJob.join() }
				}
			}
			val saved = try {
				subsonicManager.meloApiClient.savePlaybackProgress(request)
			} catch (e: CancellationException) {
				throw e
			} catch (_: Throwable) {
				null
			}
			val item = saved?.item
			if (item != null && activeProgressDescriptor?.itemId == itemId) {
				if (item.updatedAt > lastSyncedUpdatedAt) {
					lastSyncedUpdatedAt = item.updatedAt
				}
			}
			if (refreshListAfter) {
				progressController?.refresh(silent = true)
			}
		}
		activeTrackProgressItemId = itemId
		activeTrackProgressJob = job
	}

	private fun revokeTemporaryProgress(
		desc: IosTrackProgressDescriptor,
		refreshListAfter: Boolean,
	) {
		val itemId = desc.itemId
		val previousJob = if (activeTrackProgressItemId == itemId) activeTrackProgressJob else null
		val job = scope.launch {
			if (previousJob != null) {
				withTimeoutOrNull(5_000L) {
					runCatching { previousJob.join() }
				}
			}
			try {
				subsonicManager.meloApiClient.deletePlaybackProgress(
					trackId = desc.trackId,
					source = desc.source,
					sourceId = desc.sourceId,
				)
			} catch (e: CancellationException) {
				throw e
			} catch (_: Throwable) {
				// Ignore silent rollback failures.
			}
			if (refreshListAfter) {
				progressController?.refresh(silent = true)
			}
		}
		activeTrackProgressItemId = itemId
		activeTrackProgressJob = job
	}

	private fun resetActiveItemTrackingOnMain() {
		activePlayerItem = null
		activePlayerItemGen = -1L
		isCurrentItemLocalFile = false
		appliedPreloadItem = null
		lastAppliedPreloadDurationSec = -1.0
		lastAppliedDurationHintSec = 0.0
		resetSpeedSamplingOnMain(isLocalFile = true)
	}

	private fun resetSpeedSamplingOnMain(isLocalFile: Boolean) {
		val mark = if (isLocalFile) null else TimeSource.Monotonic.markNow()
		itemCreatedMark = mark
		speedSampleMark = mark
		lastTransferIncrementMark = null
		lastTransferredBytes = 0L
		lastAccessEventCount = 0
		lastMeasuredBytesPerSec = 0L
		hasSeenByteTransfer = false
	}

	private fun resolveEffectiveBitrateKbps(track: IosTrackItem, prefs: IosPlaybackPrefs): Int? {
		val trackBitrate = track.bitRate?.takeIf { it > 0 }
		if (track.sourceType == IosTrackSource.NAVIDROME && prefs.maxBitRate > 0) {
			return if (trackBitrate != null) min(trackBitrate, prefs.maxBitRate) else prefs.maxBitRate
		}
		return trackBitrate
	}

	private fun resolveEffectiveIsLossless(track: IosTrackItem, prefs: IosPlaybackPrefs): Boolean {
		if (track.sourceType == IosTrackSource.NAVIDROME && prefs.maxBitRate > 0) {
			return false
		}
		val ext = track.fileExtension?.trim()?.lowercase()
		return track.lossless || ext in LOSSLESS_EXTENSIONS
	}

	private fun applyPreferredForwardBufferOnMain(
		track: IosTrackItem,
		item: AVPlayerItem,
		durationHintSec: Double = 0.0,
	) {
		if (isCurrentItemLocalFile) return
		val prefs = subsonicManager.prefs.value
		val itemDurSec = CMTimeGetSeconds(item.duration).takeIf {
			!it.isNaN() && !it.isInfinite() && it > 0.0
		}
		val resolvedDurSec = listOfNotNull(
			itemDurSec,
			durationHintSec.takeIf { it.isFinite() && it > 0.0 },
			track.durationSec.takeIf { it.isFinite() && it > 0.0 },
			(_progressFlow.value.durationMs / 1000.0).takeIf { it.isFinite() && it > 0.0 },
		).firstOrNull() ?: 0.0
		val preferredSec = MeloPlaybackBufferMetrics.computePreferredForwardBufferSec(
			mode = prefs.preloadMode,
			sizeMb = prefs.preloadSizeMb,
			percent = prefs.preloadPercent,
			durationSec = resolvedDurSec,
			bitrateKbps = resolveEffectiveBitrateKbps(track, prefs),
			isLossless = resolveEffectiveIsLossless(track, prefs),
		).let { if (it.isFinite() && it >= 0.0) it else 0.0 }
		lastAppliedDurationHintSec = resolvedDurSec
		if (appliedPreloadItem !== item || abs(lastAppliedPreloadDurationSec - preferredSec) > 0.01) {
			item.preferredForwardBufferDuration = preferredSec
			appliedPreloadItem = item
			lastAppliedPreloadDurationSec = preferredSec
		}
	}

	private fun computeBufferedMsOnMain(
		item: AVPlayerItem,
		posMs: Long,
		resolvedDurMs: Long,
	): Long {
		val ranges = item.loadedTimeRanges
		if (ranges.isEmpty()) return 0L
		val posSec = posMs / 1000.0
		var coveringEndSec = -1.0
		var maxEndSec = 0.0
		for (rangeObj in ranges) {
			val nsValue = rangeObj as? NSValue ?: continue
			val rangeVal = nsValue.CMTimeRangeValue
			var startSec = Double.NaN
			var durSec = Double.NaN
			rangeVal.useContents {
				if (start.timescale != 0) {
					startSec = CMTimeGetSeconds(start.readValue())
				}
				if (duration.timescale != 0) {
					durSec = CMTimeGetSeconds(duration.readValue())
				}
			}
			val endFromRange = CMTimeGetSeconds(CMTimeRangeGetEnd(rangeVal))
			val endSec = when {
				!endFromRange.isNaN() && !endFromRange.isInfinite() && endFromRange >= 0.0 -> endFromRange
				!startSec.isNaN() && !startSec.isInfinite() && startSec >= 0.0 &&
					!durSec.isNaN() && !durSec.isInfinite() && durSec >= 0.0 -> startSec + durSec
				else -> continue
			}
			if (endSec > maxEndSec) {
				maxEndSec = endSec
			}
			val validStart = !startSec.isNaN() && !startSec.isInfinite() && startSec >= 0.0
			if (validStart && posSec >= startSec - 0.5 && posSec <= endSec + 0.25 && endSec > coveringEndSec) {
				coveringEndSec = endSec
			}
		}
		val chosenSec = if (coveringEndSec >= 0.0) coveringEndSec else maxEndSec
		if (chosenSec.isNaN() || chosenSec.isInfinite() || chosenSec <= 0.0) return 0L
		val rawMs = (chosenSec * 1000.0).roundToLong().coerceAtLeast(0L)
		return if (resolvedDurMs > 0L) rawMs.coerceAtMost(resolvedDurMs) else rawMs
	}

	private fun sampleNetworkSpeedOnMain(
		item: AVPlayerItem,
		isBuffering: Boolean,
		bufferedMs: Long,
		resolvedDurMs: Long,
	): Long {
		val now = TimeSource.Monotonic.markNow()
		val events = item.accessLog()?.events
		val eventCount = events?.size ?: 0
		val lastEvent = events?.lastOrNull() as? AVPlayerItemAccessLogEvent
		val currentBytes = lastEvent?.numberOfBytesTransferred?.coerceAtLeast(0L) ?: 0L

		val deltaBytes = when {
			lastEvent == null -> 0L
			eventCount != lastAccessEventCount || currentBytes < lastTransferredBytes -> currentBytes
			else -> currentBytes - lastTransferredBytes
		}

		if (deltaBytes > 0L) {
			val anchor = speedSampleMark ?: itemCreatedMark ?: now
			val elapsedSec = anchor.elapsedNow().toDouble(DurationUnit.SECONDS).coerceAtLeast(0.05)
			val measured = (deltaBytes.toDouble() / elapsedSec).roundToLong().coerceAtLeast(0L)
			lastMeasuredBytesPerSec = measured
			speedSampleMark = now
			lastTransferIncrementMark = now
			lastTransferredBytes = currentBytes
			lastAccessEventCount = eventCount
			hasSeenByteTransfer = true
			if (resolvedDurMs > 0L && bufferedMs >= resolvedDurMs) {
				return 0L
			}
			return measured
		}

		if (lastEvent == null) {
			lastAccessEventCount = 0
			lastTransferredBytes = 0L
		} else {
			lastAccessEventCount = eventCount
			lastTransferredBytes = currentBytes
		}

		if (resolvedDurMs > 0L && bufferedMs >= resolvedDurMs) {
			lastMeasuredBytesPerSec = 0L
			lastTransferIncrementMark = null
			speedSampleMark = now
			return 0L
		}

		val lastInc = lastTransferIncrementMark
		if (lastInc != null) {
			val idleMs = lastInc.elapsedNow().inWholeMilliseconds
			if (idleMs <= 1_500L) {
				return lastMeasuredBytesPerSec
			}
			lastMeasuredBytesPerSec = 0L
			lastTransferIncrementMark = null
			speedSampleMark = now
			return 0L
		}

		val sampleAnchor = speedSampleMark
		if (sampleAnchor == null || sampleAnchor.elapsedNow().inWholeMilliseconds > 1_500L) {
			speedSampleMark = now
		}

		val startMark = itemCreatedMark
		if (!hasSeenByteTransfer &&
			startMark != null &&
			startMark.elapsedNow().inWholeMilliseconds <= 1_500L &&
			lastEvent != null &&
			!item.isPlaybackBufferFull() &&
			(isBuffering || bufferedMs < resolvedDurMs || resolvedDurMs <= 0L)
		) {
			val obsBps = lastEvent.observedBitrate
			if (obsBps.isFinite() && obsBps > 0.0) {
				return (obsBps / 8.0).roundToLong().coerceAtLeast(0L)
			}
		}
		return 0L
	}

	private fun applyReplayGainAndVolume() {
		val track = _state.value.currentTrack
		runOnMain { applyReplayGainAndVolumeOnMain(track) }
	}

	private fun applyReplayGainAndVolumeOnMain(track: IosTrackItem?) {
		val userVolume = _state.value.volume
		val prefs = subsonicManager.prefs.value
		val gainDb = when (prefs.replayGainMode) {
			ReplayGainMode.OFF -> null
			ReplayGainMode.ALBUM -> track?.albumGainDb ?: track?.trackGainDb ?: track?.fallbackGainDb
			ReplayGainMode.TRACK -> track?.trackGainDb ?: track?.albumGainDb ?: track?.fallbackGainDb
		}
		val linear = if (prefs.replayGainMode != ReplayGainMode.OFF && gainDb != null) {
			val effectiveDb = gainDb + prefs.replayGainPreampDb.coerceIn(-6f, 12f)
			10.0f.pow(effectiveDb / 20.0f)
		} else {
			1.0f
		}
		queuePlayer.volume = (userVolume * linear).coerceIn(0f, 1f)
	}

	private fun fetchArtworkForNowPlaying(coverUrl: String?) {
		if (coverUrl.isNullOrBlank()) {
			currentArtworkUrl = null
			currentArtworkImage = null
			runOnMain { updateNowPlayingMetadata() }
			return
		}
		currentArtworkUrl = coverUrl
		artworkCache[coverUrl]?.let { cached ->
			currentArtworkImage = cached
			runOnMain { updateNowPlayingMetadata() }
			return
		}
		scope.launch {
			val bytes = runCatching {
				subsonicManager.rawHttpClient.prepareGet(coverUrl).execute { resp ->
					if (!resp.status.isSuccess()) return@execute null
					val channel = resp.bodyAsChannel()
					val chunks = mutableListOf<ByteArray>()
					val buf = ByteArray(16 * 1024)
					var total = 0
					while (!channel.isClosedForRead && total < 4 * 1024 * 1024) {
						val read = channel.readAvailable(buf, 0, buf.size)
						if (read <= 0) break
						chunks.add(buf.copyOf(read))
						total += read
					}
					val merged = ByteArray(total)
					var offset = 0
					chunks.forEach { chunk ->
						chunk.copyInto(merged, offset)
						offset += chunk.size
					}
					merged
				}
			}.getOrNull() ?: return@launch

			val uiImage = UIImage.imageWithData(bytes.toNSData()) ?: return@launch
			if (artworkCache.size >= 32) {
				artworkCache.clear()
			}
			artworkCache[coverUrl] = uiImage
			if (currentArtworkUrl == coverUrl) {
				currentArtworkImage = uiImage
				runOnMain { updateNowPlayingMetadata() }
			}
		}
	}

	private fun updateNowPlayingMetadata() {
		val current = _state.value
		val track = current.currentTrack ?: return
		val progress = _progressFlow.value
		val resolvedDurationMs = progress.durationMs.coerceAtLeast(current.durationMs)
		val info = mutableMapOf<Any?, Any?>()
		info[MPMediaItemPropertyTitle] = track.title
		info[MPMediaItemPropertyArtist] = track.artist
		info[MPMediaItemPropertyAlbumTitle] = track.album
		info[MPMediaItemPropertyPlaybackDuration] = (resolvedDurationMs / 1000.0).coerceAtLeast(0.0)
		info[MPNowPlayingInfoPropertyElapsedPlaybackTime] = (progress.positionMs / 1000.0).coerceAtLeast(0.0)
		info[MPNowPlayingInfoPropertyPlaybackRate] = if (current.isPlaying) current.playbackSpeed.toDouble() else 0.0
		currentArtworkImage?.let { img ->
			info[MPMediaItemPropertyArtwork] = MPMediaItemArtwork(boundsSize = img.size) { _ -> img }
		}
		MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = info
	}

	private fun loadOfflineRecords(): Map<String, IosOfflineTrackRecord> {
		val raw = settings.getString(KEY_OFFLINE_RECORDS, "")
		if (raw.isBlank()) return emptyMap()
		return runCatching {
			json.decodeFromString<List<IosOfflineTrackRecord>>(raw).associateBy { it.track.id }
		}.getOrDefault(emptyMap())
	}

	private fun persistOfflineRecords(map: Map<String, IosOfflineTrackRecord>) {
		runCatching {
			settings.putString(KEY_OFFLINE_RECORDS, json.encodeToString(map.values.toList()))
		}
	}

	private fun runOnMain(block: () -> Unit) {
		dispatch_async(dispatch_get_main_queue(), block)
	}

	private fun ByteArray.toNSData(): NSData {
		if (isEmpty()) return NSData()
		return usePinned { pinned ->
			NSData.dataWithBytes(pinned.addressOf(0), size.toULong())
		}
	}

	companion object {
		private const val KEY_OFFLINE_RECORDS = "ios.offline_tracks_manifest_v1"
		private val LOSSLESS_EXTENSIONS = setOf("flac", "wav", "alac", "ape", "dsf", "dff")
	}
}
