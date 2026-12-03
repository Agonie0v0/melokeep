/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.statusbar

import android.app.Notification
import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(UnstableApi::class)
class StatusBarLyricsNotificationProviderTest {

	private companion object {
		const val FLAG_ALWAYS_SHOW_TICKER = 0x01000000
		const val FLAG_ONLY_UPDATE_TICKER = 0x02000000
		const val FLYME_MASK = FLAG_ALWAYS_SHOW_TICKER or FLAG_ONLY_UPDATE_TICKER
	}

	private class TestNotification(
		initialFlags: Int = 0,
		initialTicker: CharSequence? = null
	) : Notification() {
		var cloneCount: Int = 0
			private set

		init {
			flags = initialFlags
			tickerText = initialTicker
		}

		override fun clone(): Notification {
			cloneCount++
			return TestNotification(flags, tickerText)
		}
	}

	private class FakeDelegateProvider(
		private val initialNotification: MediaNotification
	) : MediaNotification.Provider {
		var delegateCallback: MediaNotification.Provider.Callback? = null

		override fun createNotification(
			mediaSession: MediaSession,
			mediaButtonPreferences: ImmutableList<CommandButton>,
			actionFactory: MediaNotification.ActionFactory,
			onNotificationChangedCallback: MediaNotification.Provider.Callback
		): MediaNotification {
			delegateCallback = onNotificationChangedCallback
			return initialNotification
		}

		override fun handleCustomCommand(
			session: MediaSession,
			action: String,
			extras: Bundle
		): Boolean = false
	}

	private fun allocateDummyMediaSession(): MediaSession {
		val unsafeClass = Class.forName("sun.misc.Unsafe")
		val theUnsafeField = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
		val unsafe = theUnsafeField.get(null)
		val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
		return allocateMethod.invoke(unsafe, MediaSession::class.java) as MediaSession
	}

	private fun dummyActionFactory(): MediaNotification.ActionFactory {
		return Proxy.newProxyInstance(
			MediaNotification.ActionFactory::class.java.classLoader,
			arrayOf(MediaNotification.ActionFactory::class.java)
		) { _, _, _ -> null } as MediaNotification.ActionFactory
	}

	@Test
	fun overlayOrDisabledPassesCleanNotificationThroughWithoutCloning() {
		val baseNotificationImpl = TestNotification(initialFlags = Notification.FLAG_ONGOING_EVENT)
		val baseMediaNotification = MediaNotification(42, baseNotificationImpl)
		val delegate = FakeDelegateProvider(baseMediaNotification)
		val provider = StatusBarLyricsNotificationProvider(delegate)

		val emitted = mutableListOf<MediaNotification>()
		val created = provider.createNotification(
			allocateDummyMediaSession(),
			ImmutableList.of(),
			dummyActionFactory(),
			MediaNotification.Provider.Callback { emitted.add(it) }
		)

		assertSame(baseMediaNotification, created)
		assertEquals(0, baseNotificationImpl.cloneCount)

		// Calling updateLyric(null) or blank in Overlay/disabled mode produces zero callbacks
		provider.updateLyric(null, onlyUpdateTicker = false)
		provider.updateLyric("   ", onlyUpdateTicker = true)
		assertTrue(emitted.isEmpty())

		// Upstream notification updates also pass through untouched without cloning
		val nextNotifImpl = TestNotification(initialFlags = Notification.FLAG_ONGOING_EVENT)
		val nextMediaNotification = MediaNotification(42, nextNotifImpl)
		delegate.delegateCallback?.onNotificationChanged(nextMediaNotification)

		assertEquals(1, emitted.size)
		assertSame(nextMediaNotification, emitted.single())
		assertEquals(0, nextNotifImpl.cloneCount)
	}

	@Test
	fun flymeInjectionClonesAndExitsCleanlyWithReemitCleanNotification() {
		val baseNotificationImpl = TestNotification(initialFlags = Notification.FLAG_ONGOING_EVENT)
		val baseMediaNotification = MediaNotification(7, baseNotificationImpl)
		val delegate = FakeDelegateProvider(baseMediaNotification)
		val provider = StatusBarLyricsNotificationProvider(delegate)

		val emitted = mutableListOf<MediaNotification>()
		provider.createNotification(
			allocateDummyMediaSession(),
			ImmutableList.of(),
			dummyActionFactory(),
			MediaNotification.Provider.Callback { emitted.add(it) }
		)

		// Enter Flyme mode: clones base notification and injects Flyme ticker/flags
		provider.updateLyric("夜空中最亮的星", onlyUpdateTicker = true)
		assertEquals(1, emitted.size)
		val flymeNotification = emitted.last()
		assertNotSame(baseMediaNotification, flymeNotification)
		assertEquals("夜空中最亮的星", flymeNotification.notification.tickerText)
		assertEquals(FLYME_MASK, flymeNotification.notification.flags and FLYME_MASK)
		assertEquals(Notification.FLAG_ONGOING_EVENT, baseNotificationImpl.flags)
		assertNull(baseNotificationImpl.tickerText)

		// reemitCleanNotification is a no-op while an active Flyme lyric is still set
		provider.reemitCleanNotification()
		assertEquals(1, emitted.size)

		// Exit Flyme mode: emits clean base notification
		provider.updateLyric(null, onlyUpdateTicker = false)
		assertEquals(2, emitted.size)
		assertSame(baseMediaNotification, emitted.last())

		// Re-emitting clean notification (for Super Island recovery) pushes clean notification again
		provider.reemitCleanNotification()
		assertEquals(3, emitted.size)
		assertSame(baseMediaNotification, emitted.last())
		assertEquals(0, emitted.last().notification.flags and FLYME_MASK)
		assertNull(emitted.last().notification.tickerText)
	}

	@Test
	fun dirtyUpstreamFlagsAreStrippedWhenNoLyricIsActive() {
		val dirtyNotifImpl = TestNotification(
			initialFlags = Notification.FLAG_ONGOING_EVENT or FLYME_MASK,
			initialTicker = "stale"
		)
		val dirtyMediaNotification = MediaNotification(9, dirtyNotifImpl)
		val delegate = FakeDelegateProvider(dirtyMediaNotification)
		val provider = StatusBarLyricsNotificationProvider(delegate)

		val created = provider.createNotification(
			allocateDummyMediaSession(),
			ImmutableList.of(),
			dummyActionFactory(),
			MediaNotification.Provider.Callback { }
		)

		assertNotSame(dirtyMediaNotification, created)
		assertEquals(1, dirtyNotifImpl.cloneCount)
		assertNull(created.notification.tickerText)
		assertEquals(0, created.notification.flags and FLYME_MASK)
		assertEquals(Notification.FLAG_ONGOING_EVENT, created.notification.flags)
	}
}
