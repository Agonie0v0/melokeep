/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.domain.manager.playback

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackNetworkMonitorTest {

	@Test
	fun initialMonitorReportsIdleAndZeroSpeed() {
		var nowMs = 1_000L
		val monitor = PlaybackNetworkMonitor(nowMsProvider = { nowMs })

		assertFalse(monitor.isTransferring())
		assertEquals(0L, monitor.currentBytesPerSecond())
	}

	@Test
	fun tracksNetworkBytesWithin1500msWindowAndExpiresAfterIdle() {
		var nowMs = 0L
		val monitor = PlaybackNetworkMonitor(nowMsProvider = { nowMs })

		// Non-network or non-positive transfers must be ignored
		monitor.recordTransfer(isNetwork = false, bytesTransferred = 65_536)
		monitor.recordTransfer(isNetwork = true, bytesTransferred = 0)
		monitor.recordTransfer(isNetwork = true, bytesTransferred = -128)
		assertFalse(monitor.isTransferring())
		assertEquals(0L, monitor.currentBytesPerSecond())

		// Transfer 1_500_000 bytes across the 1500ms window -> 1_000_000 B/s
		monitor.recordTransfer(isNetwork = true, bytesTransferred = 500_000)
		nowMs = 500L
		monitor.recordTransfer(isNetwork = true, bytesTransferred = 500_000)
		nowMs = 1_000L
		monitor.recordTransfer(isNetwork = true, bytesTransferred = 500_000)

		assertTrue(monitor.isTransferring())
		assertEquals(1_000_000L, monitor.currentBytesPerSecond())

		// At t=1500ms, sample at t=0 is still within 1500ms inclusive window
		nowMs = 1_500L
		assertTrue(monitor.isTransferring())
		assertEquals(1_000_000L, monitor.currentBytesPerSecond())

		// At t=1600ms, sample at t=0 is evicted (cutoff = 100), remaining 1_000_000 bytes -> 666_666 B/s
		nowMs = 1_600L
		assertTrue(monitor.isTransferring())
		assertEquals(666_666L, monitor.currentBytesPerSecond())

		// At t=2500ms, last transfer at t=1000ms is exactly 1500ms old -> still active
		nowMs = 2_500L
		assertTrue(monitor.isTransferring())
		assertEquals(333_333L, monitor.currentBytesPerSecond())

		// At t=2501ms (> 1500ms since last transfer at t=1000ms) -> speed returns 0 and isTransferring is false
		nowMs = 2_501L
		assertFalse(monitor.isTransferring())
		assertEquals(0L, monitor.currentBytesPerSecond())
	}

	@Test
	fun handlesTinyTransfersWithoutReturningZeroWhileActive() {
		var nowMs = 10_000L
		val monitor = PlaybackNetworkMonitor(nowMsProvider = { nowMs })

		monitor.recordTransfer(isNetwork = true, bytesTransferred = 1)
		assertTrue(monitor.isTransferring())
		assertEquals(1L, monitor.currentBytesPerSecond())

		nowMs += 1_501L
		assertFalse(monitor.isTransferring())
		assertEquals(0L, monitor.currentBytesPerSecond())
	}

	@Test
	fun concurrentWritesStayThreadSafeAndConsistent() {
		var nowMs = 5_000L
		val monitor = PlaybackNetworkMonitor(nowMsProvider = { nowMs })
		val threads = 4
		val iterations = 1_000
		val bytesPerWrite = 150
		val pool = Executors.newFixedThreadPool(threads)
		val startLatch = CountDownLatch(1)
		val doneLatch = CountDownLatch(threads)

		try {
			repeat(threads) {
				pool.execute {
					startLatch.await()
					repeat(iterations) {
						monitor.recordTransfer(isNetwork = true, bytesTransferred = bytesPerWrite)
					}
					doneLatch.countDown()
				}
			}
			startLatch.countDown()
			assertTrue(doneLatch.await(10, TimeUnit.SECONDS))

			val expectedTotal = threads.toLong() * iterations.toLong() * bytesPerWrite.toLong()
			val expectedPerSec = (expectedTotal * 1000L) / PlaybackNetworkMonitor.DEFAULT_WINDOW_MS
			assertTrue(monitor.isTransferring())
			assertEquals(expectedPerSec, monitor.currentBytesPerSecond())
		} finally {
			pool.shutdownNow()
		}
	}
}
