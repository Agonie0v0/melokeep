/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.playback.exoplayer

import android.content.Intent
import androidx.annotation.OptIn
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import io.github.agonie0v0.melokeep.shared.MeloDailyRecommendController
import io.github.agonie0v0.melokeep.shared.MeloKeepApiClient
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressController
import io.github.agonie0v0.melokeep.shared.MeloSettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import paige.navic.R
import paige.navic.domain.manager.playback.EqualizerManager
import paige.navic.playback.exoplayer.impl.listeners.PlaybackProgressSyncListener
import paige.navic.playback.exoplayer.impl.listeners.ScrobbleExoListener
import paige.navic.domain.manager.runtime.NotificationIds
import paige.navic.domain.manager.runtime.NotificationStringIds
import paige.navic.domain.manager.runtime.PreferenceManager
import paige.navic.domain.manager.session.connectivity.ReachabilityFlow
import paige.navic.domain.manager.session.SessionManager
import paige.navic.domain.manager.session.SyncManager
import paige.navic.domain.manager.ui.SnackBarManager
import paige.navic.playback.exoplayer.impl.playback.ExoEqualizerManager
import paige.navic.domain.repository.LyricsRepository
import paige.navic.statusbar.DesktopLyricsController
import paige.navic.statusbar.StatusBarLyricsController
import paige.navic.statusbar.StatusBarLyricsNotificationProvider
import paige.navic.statusbar.StatusBarLyricsOverlayController

@OptIn(UnstableApi::class)
class ExoPlaybackService : MediaSessionService(), KoinComponent {
	private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

	private val serviceScope = MainScope()

	private val stateHolder: ExoStateHolder by inject()

	private val reachability: ReachabilityFlow by inject()

	private val syncManager: SyncManager by inject()
	private val sessionManager: SessionManager by inject()
	private val preferenceManager: PreferenceManager by inject()
	private val equalizerManager: EqualizerManager by inject()
	private val lyricsRepository: LyricsRepository by inject()
	private val dailyRecommendController: MeloDailyRecommendController by inject()
	private val meloApiClient: MeloKeepApiClient by inject()
	private val meloSettingsStore: MeloSettingsStore by inject()
	private val progressController: MeloPlaybackProgressController by inject()
	private val snackBarManager: SnackBarManager by inject()
	private var statusBarLyricsController: StatusBarLyricsController? = null
	private var statusBarLyricsOverlayController: StatusBarLyricsOverlayController? = null
	private var desktopLyricsController: DesktopLyricsController? = null
	private var statusBarLyricsProvider: StatusBarLyricsNotificationProvider? = null

	private lateinit var exoEqualizerManager: ExoEqualizerManager

	private lateinit var scrobbleListener: ScrobbleExoListener
	private var playbackProgressListener: PlaybackProgressSyncListener? = null

	override fun onCreate() {
		super.onCreate()
		exoEqualizerManager = ExoEqualizerManager(
			equalizerManager,
			this
		)
		stateHolder.initState()

		val notificationProvider = StatusBarLyricsNotificationProvider(DefaultMediaNotificationProvider.Builder(this)
			.apply {
				setChannelId(NotificationStringIds.CHANNEL_MEDIA_SESSION_ID)
				setNotificationId(NotificationIds.MEDIA_SESSION)
				setChannelName(R.string.media_session_channel_name)
			}.build()
			.apply {
				setSmallIcon(R.drawable.ic_navic)
			})
		statusBarLyricsProvider = notificationProvider

		setMediaNotificationProvider(notificationProvider)

		stateHolder.playerInstance.let { exoPlayer ->
			val player: Player = exoPlayer
			val overlayController = StatusBarLyricsOverlayController(
				context = this,
				scope = serviceScope,
				preferenceManager = preferenceManager
			)
			statusBarLyricsOverlayController = overlayController

			statusBarLyricsController = StatusBarLyricsController(
				context = this,
				scope = serviceScope,
				lyricsRepository = lyricsRepository,
				preferenceManager = preferenceManager,
				notificationProvider = notificationProvider,
				overlayController = overlayController
			).also { it.attach(player) }

			desktopLyricsController = DesktopLyricsController(
				this, serviceScope, lyricsRepository, preferenceManager
			).also { it.attach(player) }

			serviceScope.launch {
				snapshotFlow { preferenceManager.desktopLyricsEnabled }
					.distinctUntilChanged()
					.collect { stateHolder.refreshCustomLayout() }
			}

			scrobbleListener = ScrobbleExoListener(
				player,
				reachability,
				syncManager,
				sessionManager,
				preferenceManager,
				dailyRecommendController
			)

			playbackProgressListener = PlaybackProgressSyncListener(
				player = player,
				apiClient = meloApiClient,
				settingsStore = meloSettingsStore,
				progressController = progressController,
				snackBarManager = snackBarManager
			)

			player.addListener(exoEqualizerManager)

			exoEqualizerManager.apply {
				applyEqualizerMode(equalizerManager.config.value.mode)
				attachSession(exoPlayer.audioSessionId)
				scope.launch(Dispatchers.Main) {
					equalizerManager.config.collect { updateConfig() }
				}
			}
		}
	}

	override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession {
		return stateHolder.mediaSession
	}

	override fun onTaskRemoved(rootIntent: Intent?) {
		pauseAllPlayersAndStopSelf()
	}

	override fun onDestroy() {
		exoEqualizerManager.releaseEqualizer()
		scrobbleListener.release()
		playbackProgressListener?.release()
		playbackProgressListener = null
		desktopLyricsController?.release()
		desktopLyricsController = null
		statusBarLyricsController?.release()
		statusBarLyricsController = null
		statusBarLyricsOverlayController?.release()
		statusBarLyricsOverlayController = null
		statusBarLyricsProvider?.release()
		statusBarLyricsProvider = null
		serviceScope.cancel()
		scope.cancel()
		stopForeground(STOP_FOREGROUND_REMOVE)
		stateHolder.destroySession()
		super.onDestroy()
		stopSelf()
	}
}
