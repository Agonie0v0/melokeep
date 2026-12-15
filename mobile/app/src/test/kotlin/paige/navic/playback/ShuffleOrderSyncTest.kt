/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShuffleOrderSyncTest {

	private class FakeShuffledTimeline(
		private val windowCountValue: Int,
		private val nextByWindow: Map<Int, Int>,
		private val firstWindow: Int
	) : Timeline() {
		constructor(shuffleOrder: IntArray, windowCountValue: Int = shuffleOrder.size) : this(
			windowCountValue = windowCountValue,
			nextByWindow = buildMap {
				for (i in 0 until shuffleOrder.size - 1) {
					put(shuffleOrder[i], shuffleOrder[i + 1])
				}
			},
			firstWindow = shuffleOrder.firstOrNull() ?: C.INDEX_UNSET
		)

		override fun getWindowCount(): Int = windowCountValue

		override fun getPeriodCount(): Int = windowCountValue

		override fun getWindow(
			windowIndex: Int,
			window: Window,
			defaultPositionProjectionUs: Long
		): Window = window

		override fun getPeriod(
			periodIndex: Int,
			period: Period,
			setIds: Boolean
		): Period = period

		override fun getIndexOfPeriod(uid: Any): Int = (uid as? Int) ?: C.INDEX_UNSET

		override fun getUidOfPeriod(periodIndex: Int): Any = periodIndex

		override fun getFirstWindowIndex(shuffleModeEnabled: Boolean): Int {
			if (windowCountValue <= 0) return C.INDEX_UNSET
			return if (shuffleModeEnabled) firstWindow else 0
		}

		override fun getNextWindowIndex(
			windowIndex: Int,
			repeatMode: Int,
			shuffleModeEnabled: Boolean
		): Int {
			if (!shuffleModeEnabled) {
				return super.getNextWindowIndex(windowIndex, repeatMode, false)
			}
			return nextByWindow[windowIndex] ?: C.INDEX_UNSET
		}
	}

	@Test
	fun computeQueueFingerprintIsOrderLengthAndBoundarySensitive() {
		val base = ShuffleOrderSync.computeQueueFingerprint(listOf("a", "b", "c"))
		assertEquals(
			base,
			ShuffleOrderSync.computeQueueFingerprint(3) { listOf("a", "b", "c")[it] }
		)

		// Order sensitive
		assertNotEquals(
			ShuffleOrderSync.computeQueueFingerprint(listOf("a", "b")),
			ShuffleOrderSync.computeQueueFingerprint(listOf("b", "a"))
		)

		// Length sensitive
		assertNotEquals(
			ShuffleOrderSync.computeQueueFingerprint(listOf("a")),
			ShuffleOrderSync.computeQueueFingerprint(listOf("a", ""))
		)
		assertNotEquals(
			ShuffleOrderSync.computeQueueFingerprint(emptyList()),
			ShuffleOrderSync.computeQueueFingerprint(listOf(""))
		)

		// Separator prevents concatenation collisions
		assertNotEquals(
			ShuffleOrderSync.computeQueueFingerprint(listOf("ab", "c")),
			ShuffleOrderSync.computeQueueFingerprint(listOf("a", "bc"))
		)
		assertNotEquals(
			ShuffleOrderSync.computeQueueFingerprint(listOf("12", "34")),
			ShuffleOrderSync.computeQueueFingerprint(listOf("123", "4"))
		)
	}

	@Test
	fun isValidShuffleOrderValidatesSizeRangeAndUniqueness() {
		assertFalse(ShuffleOrderSync.isValidShuffleOrder(IntArray(0), 0))
		assertFalse(ShuffleOrderSync.isValidShuffleOrder(IntArray(0), -1))
		assertFalse(ShuffleOrderSync.isValidShuffleOrder(intArrayOf(0), 2))
		assertFalse(ShuffleOrderSync.isValidShuffleOrder(intArrayOf(0, 1), 1))
		assertFalse(ShuffleOrderSync.isValidShuffleOrder(intArrayOf(0, 2), 2))
		assertFalse(ShuffleOrderSync.isValidShuffleOrder(intArrayOf(-1, 0), 2))
		assertFalse(ShuffleOrderSync.isValidShuffleOrder(intArrayOf(0, 1, 1), 3))

		assertTrue(ShuffleOrderSync.isValidShuffleOrder(intArrayOf(0), 1))
		assertTrue(ShuffleOrderSync.isValidShuffleOrder(intArrayOf(2, 0, 3, 1), 4))
	}

	@Test
	fun doesTimelineMatchQueueChecksCountOrderAndIds() {
		val queue = listOf("s1", "s2", "s3")
		assertTrue(ShuffleOrderSync.doesTimelineMatchQueue(0, { "" }, emptyList()))
		assertTrue(ShuffleOrderSync.doesTimelineMatchQueue(3, { queue[it] }, queue))
		assertFalse(ShuffleOrderSync.doesTimelineMatchQueue(2, { queue[it] }, queue))
		assertFalse(ShuffleOrderSync.doesTimelineMatchQueue(4, { if (it < 3) queue[it] else "s4" }, queue))
		assertFalse(ShuffleOrderSync.doesTimelineMatchQueue(3, { listOf("s1", "s3", "s2")[it] }, queue))
		assertFalse(ShuffleOrderSync.doesTimelineMatchQueue(3, { listOf("s1", "s2", "sX")[it] }, queue))
	}

	@Test
	fun extractTimelineShuffleOrderHandlesEmptyValidPartialAndCyclicTimelines() {
		assertContentEquals(IntArray(0), ShuffleOrderSync.extractTimelineShuffleOrder(Timeline.EMPTY))

		val fullTimeline = FakeShuffledTimeline(intArrayOf(2, 0, 3, 1))
		assertContentEquals(
			intArrayOf(2, 0, 3, 1),
			ShuffleOrderSync.extractTimelineShuffleOrder(fullTimeline)
		)

		val partialTimeline = FakeShuffledTimeline(
			windowCountValue = 4,
			nextByWindow = mapOf(2 to 0),
			firstWindow = 2
		)
		assertContentEquals(
			intArrayOf(2, 0),
			ShuffleOrderSync.extractTimelineShuffleOrder(partialTimeline)
		)

		val cyclicTimeline = FakeShuffledTimeline(
			windowCountValue = 3,
			nextByWindow = mapOf(0 to 1, 1 to 0),
			firstWindow = 0
		)
		assertContentEquals(
			intArrayOf(0, 1, 0),
			ShuffleOrderSync.extractTimelineShuffleOrder(cyclicTimeline)
		)
	}

	@Test
	fun coordinatorHandlesRaceWhereDesiredOrderArrivesBeforeTimelineUpdate() {
		val coordinator = ShuffleOrderSyncCoordinator()
		val newQueue = listOf("a", "b", "c", "d")
		val newFingerprint = ShuffleOrderSync.computeQueueFingerprint(newQueue)
		val desired = intArrayOf(3, 1, 0, 2)

		assertFalse(coordinator.hasDesiredOrder())
		assertNull(coordinator.resolveOrderToApply(4, newFingerprint, intArrayOf(0, 1, 2, 3)))

		// Simulate COMMAND_SET_SHUFFLE_ORDER arriving before setMediaItems flushes
		coordinator.updateDesiredOrder(desired, newFingerprint)
		assertTrue(coordinator.hasDesiredOrder())

		// Old timeline (empty or previous 2-item playlist) does not clear or apply
		val oldFingerprint = ShuffleOrderSync.computeQueueFingerprint(listOf("old1", "old2"))
		assertNull(coordinator.resolveOrderToApply(0, 0L, IntArray(0)))
		assertNull(coordinator.resolveOrderToApply(2, oldFingerprint, intArrayOf(0, 1)))
		assertTrue(coordinator.hasDesiredOrder())

		// Next frame: setMediaItems flushes with ExoPlayer's default random shuffle order
		val applied = coordinator.resolveOrderToApply(
			mediaItemCount = 4,
			timelineFingerprint = newFingerprint,
			currentTimelineOrder = intArrayOf(1, 0, 2, 3)
		)
		assertContentEquals(desired, applied)

		// Defensive copy: mutating original/returned array does not mutate coordinator state
		desired[0] = 0
		applied!![0] = 0
		val reApplied = coordinator.resolveOrderToApply(
			mediaItemCount = 4,
			timelineFingerprint = newFingerprint,
			currentTimelineOrder = intArrayOf(1, 0, 2, 3)
		)
		assertContentEquals(intArrayOf(3, 1, 0, 2), reApplied)
	}

	@Test
	fun coordinatorHandlesAddAndRemoveMediaItemsRaces() {
		val coordinator = ShuffleOrderSyncCoordinator()

		// addMediaItems: UI has 4 items, player still has 3 until next frame
		val queueAfterAdd = listOf("s1", "s2", "s3", "s4")
		val fpAdd = ShuffleOrderSync.computeQueueFingerprint(queueAfterAdd)
		val orderAdd = intArrayOf(2, 0, 1, 3)
		coordinator.updateDesiredOrder(orderAdd, fpAdd)

		val fpBeforeAdd = ShuffleOrderSync.computeQueueFingerprint(listOf("s1", "s2", "s3"))
		assertNull(coordinator.resolveOrderToApply(3, fpBeforeAdd, intArrayOf(2, 0, 1)))
		assertContentEquals(
			orderAdd,
			coordinator.resolveOrderToApply(4, fpAdd, intArrayOf(0, 1, 2, 3))
		)

		// removeMediaItem: UI has 3 items, player still has 4 until next frame
		val queueAfterRemove = listOf("s1", "s3", "s4")
		val fpRemove = ShuffleOrderSync.computeQueueFingerprint(queueAfterRemove)
		val orderRemove = intArrayOf(1, 0, 2)
		coordinator.updateDesiredOrder(orderRemove, fpRemove)

		assertNull(coordinator.resolveOrderToApply(4, fpAdd, intArrayOf(2, 0, 1, 3)))
		assertContentEquals(
			orderRemove,
			coordinator.resolveOrderToApply(3, fpRemove, intArrayOf(0, 1, 2))
		)
	}

	@Test
	fun coordinatorIsolatesSameSizePlaylistByFingerprintAndAllowsNullFingerprint() {
		val coordinator = ShuffleOrderSyncCoordinator()
		val playlistA = listOf("a1", "a2", "a3")
		val playlistB = listOf("b1", "b2", "b3")
		val fpA = ShuffleOrderSync.computeQueueFingerprint(playlistA)
		val fpB = ShuffleOrderSync.computeQueueFingerprint(playlistB)
		val order = intArrayOf(2, 0, 1)

		coordinator.updateDesiredOrder(order, fpA)
		assertNull(coordinator.resolveOrderToApply(3, fpB, intArrayOf(0, 1, 2)))
		assertContentEquals(order, coordinator.resolveOrderToApply(3, fpA, intArrayOf(0, 1, 2)))

		// Null fingerprint acts as wildcard when size matches
		coordinator.updateDesiredOrder(order, null)
		assertContentEquals(order, coordinator.resolveOrderToApply(3, fpB, intArrayOf(0, 1, 2)))
	}

	@Test
	fun coordinatorReappliesAfterSamePlaylistReplayOrReplaceMediaItemAndAvoidsRecursion() {
		val coordinator = ShuffleOrderSyncCoordinator()
		val queue = listOf("s1", "s2", "s3")
		val fp = ShuffleOrderSync.computeQueueFingerprint(queue)
		val desired = intArrayOf(2, 1, 0)

		coordinator.updateDesiredOrder(desired, fp)

		// Initial apply
		assertContentEquals(desired, coordinator.resolveOrderToApply(3, fp, intArrayOf(0, 1, 2)))
		// Already matched -> returns null to avoid infinite onTimelineChanged recursion
		assertNull(coordinator.resolveOrderToApply(3, fp, intArrayOf(2, 1, 0)))
		// Desired order remains retained after same-playlist setMediaItems or reloadNetworkDataSource replaceMediaItem
		assertTrue(coordinator.hasDesiredOrder())
		assertContentEquals(desired, coordinator.resolveOrderToApply(3, fp, intArrayOf(1, 2, 0)))
	}

	@Test
	fun coordinatorClearAndInvalidUpdatesInvalidateStoredOrder() {
		val coordinator = ShuffleOrderSyncCoordinator()
		val fp = ShuffleOrderSync.computeQueueFingerprint(listOf("s1", "s2"))

		coordinator.updateDesiredOrder(intArrayOf(1, 0), fp)
		assertTrue(coordinator.hasDesiredOrder())

		coordinator.clear()
		assertFalse(coordinator.hasDesiredOrder())
		assertNull(coordinator.resolveOrderToApply(2, fp, intArrayOf(0, 1)))

		// Invalid update clears any previous desired order
		coordinator.updateDesiredOrder(intArrayOf(1, 0), fp)
		assertTrue(coordinator.hasDesiredOrder())
		coordinator.updateDesiredOrder(intArrayOf(0, 0), fp)
		assertFalse(coordinator.hasDesiredOrder())
		assertNull(coordinator.resolveOrderToApply(2, fp, intArrayOf(0, 1)))

		coordinator.updateDesiredOrder(intArrayOf(1, 0), fp)
		coordinator.updateDesiredOrder(null, fp)
		assertFalse(coordinator.hasDesiredOrder())

		coordinator.updateDesiredOrder(intArrayOf(1, 0), fp)
		coordinator.updateDesiredOrder(IntArray(0), fp)
		assertFalse(coordinator.hasDesiredOrder())
	}
}
