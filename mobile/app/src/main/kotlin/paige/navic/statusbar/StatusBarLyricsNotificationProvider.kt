package paige.navic.statusbar

import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList

/**
 * Adds the Meizu/Flyme status-bar lyric markers to Navic's normal media notification.
 *
 * The notification remains owned by Media3. When no Flyme lyric is active, notifications are
 * passed through untouched without cloning so artwork, actions, foreground-service behaviour and
 * system features such as HyperOS Super Island keep using the upstream notification.
 */
@UnstableApi
class StatusBarLyricsNotificationProvider(
	private val delegate: MediaNotification.Provider
) : MediaNotification.Provider {
	private companion object {
		const val FLAG_ALWAYS_SHOW_TICKER = 0x01000000
		const val FLAG_ONLY_UPDATE_TICKER = 0x02000000
		const val FLYME_TICKER_MASK = FLAG_ALWAYS_SHOW_TICKER or FLAG_ONLY_UPDATE_TICKER
	}

	private var baseNotification: MediaNotification? = null
	private var callback: MediaNotification.Provider.Callback? = null
	private var lyric: String? = null
	private var hasInjectedFlags = false

	fun updateLyric(text: String?, onlyUpdateTicker: Boolean = true) {
		val normalized = text?.trim()?.takeIf { it.isNotEmpty() }
		if (normalized == lyric) return

		lyric = normalized
		val base = baseNotification ?: return
		callback?.onNotificationChanged(decorate(base, onlyUpdateTicker))
	}

	fun reemitCleanNotification() {
		if (lyric != null) return
		val base = baseNotification ?: return
		callback?.onNotificationChanged(decorate(base, onlyUpdateTicker = false))
	}

	fun release() {
		baseNotification = null
		callback = null
		lyric = null
		hasInjectedFlags = false
	}

	override fun createNotification(
		mediaSession: MediaSession,
		mediaButtonPreferences: ImmutableList<CommandButton>,
		actionFactory: MediaNotification.ActionFactory,
		onNotificationChangedCallback: MediaNotification.Provider.Callback
	): MediaNotification {
		callback = onNotificationChangedCallback

		val notification = delegate.createNotification(
			mediaSession,
			mediaButtonPreferences,
			actionFactory,
			object : MediaNotification.Provider.Callback {
				override fun onNotificationChanged(notification: MediaNotification) {
					baseNotification = notification
					onNotificationChangedCallback.onNotificationChanged(
						decorate(notification, onlyUpdateTicker = false)
					)
				}
			}
		)

		baseNotification = notification
		return decorate(notification, onlyUpdateTicker = false)
	}

	override fun handleCustomCommand(
		session: MediaSession,
		action: String,
		extras: android.os.Bundle
	): Boolean = delegate.handleCustomCommand(session, action, extras)

	private fun decorate(
		source: MediaNotification,
		onlyUpdateTicker: Boolean
	): MediaNotification {
		val activeLyric = lyric
		if (activeLyric == null) {
			hasInjectedFlags = false
			if ((source.notification.flags and FLYME_TICKER_MASK) == 0 &&
				source.notification.tickerText == null
			) {
				return source
			}
			val notification = source.notification.clone()
			notification.tickerText = null
			notification.flags = notification.flags and FLYME_TICKER_MASK.inv()
			return MediaNotification(source.notificationId, notification)
		}

		val notification = source.notification.clone()
		val baseFlags = notification.flags and FLYME_TICKER_MASK.inv()
		notification.tickerText = activeLyric
		notification.flags = baseFlags or FLAG_ALWAYS_SHOW_TICKER or
			if (onlyUpdateTicker) FLAG_ONLY_UPDATE_TICKER else 0
		hasInjectedFlags = true

		return MediaNotification(source.notificationId, notification)
	}
}
