/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline

object ShuffleOrderSync {
	private const val FNV_OFFSET_BASIS = -3750763034362895579L
	private const val FNV_PRIME = 1099511628211L
	private const val ITEM_SEPARATOR = 0x1FL

	fun computeQueueFingerprint(count: Int, mediaIdAt: (Int) -> String): Long {
		var hash = FNV_OFFSET_BASIS
		hash = (hash xor count.toLong()) * FNV_PRIME
		for (index in 0 until count) {
			val mediaId = mediaIdAt(index)
			for (charIndex in mediaId.indices) {
				hash = (hash xor mediaId[charIndex].code.toLong()) * FNV_PRIME
			}
			hash = (hash xor ITEM_SEPARATOR) * FNV_PRIME
		}
		return hash
	}

	fun computeQueueFingerprint(mediaIds: List<String>): Long {
		return computeQueueFingerprint(mediaIds.size) { mediaIds[it] }
	}

	fun isValidShuffleOrder(order: IntArray, size: Int): Boolean {
		if (size <= 0 || order.size != size) return false
		val seen = BooleanArray(size)
		for (index in order) {
			if (index !in 0 until size || seen[index]) return false
			seen[index] = true
		}
		return true
	}

	fun extractTimelineShuffleOrder(timeline: Timeline): IntArray {
		if (timeline.isEmpty) return IntArray(0)
		val windowCount = timeline.windowCount
		if (windowCount <= 0) return IntArray(0)
		val collected = IntArray(windowCount)
		var count = 0
		var idx = timeline.getFirstWindowIndex(true)
		while (idx != C.INDEX_UNSET && count < windowCount) {
			collected[count++] = idx
			idx = timeline.getNextWindowIndex(idx, Player.REPEAT_MODE_OFF, true)
		}
		return if (count == collected.size) collected else collected.copyOf(count)
	}

	fun doesTimelineMatchQueue(
		mediaItemCount: Int,
		mediaIdAt: (Int) -> String,
		queueIds: List<String>
	): Boolean {
		if (mediaItemCount != queueIds.size) return false
		for (index in queueIds.indices) {
			if (mediaIdAt(index) != queueIds[index]) return false
		}
		return true
	}
}

class ShuffleOrderSyncCoordinator {
	private var desiredOrder: IntArray? = null
	private var desiredFingerprint: Long? = null

	fun updateDesiredOrder(order: IntArray?, queueFingerprint: Long?) {
		if (order == null || order.isEmpty() || !ShuffleOrderSync.isValidShuffleOrder(order, order.size)) {
			clear()
			return
		}
		desiredOrder = order.copyOf()
		desiredFingerprint = queueFingerprint
	}

	fun clear() {
		desiredOrder = null
		desiredFingerprint = null
	}

	fun hasDesiredOrder(): Boolean = desiredOrder != null

	fun resolveOrderToApply(
		mediaItemCount: Int,
		timelineFingerprint: Long,
		currentTimelineOrder: IntArray
	): IntArray? {
		val target = desiredOrder ?: return null
		if (mediaItemCount <= 0 || target.size != mediaItemCount) return null
		val expectedFingerprint = desiredFingerprint
		if (expectedFingerprint != null && expectedFingerprint != timelineFingerprint) {
			return null
		}
		if (!ShuffleOrderSync.isValidShuffleOrder(target, mediaItemCount)) return null
		if (currentTimelineOrder.contentEquals(target)) return null
		return target.copyOf()
	}
}
