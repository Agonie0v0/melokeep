/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.domain.manager.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

@OptIn(UnstableApi::class)
class PlaybackNetworkMonitor(
	private val windowMs: Long = DEFAULT_WINDOW_MS,
	nowMsProvider: (() -> Long)? = null
) : TransferListener {
	private data class TransferSample(
		val timestampMs: Long,
		var bytes: Long
	)

	private val startNano = System.nanoTime()
	private val nowMs: () -> Long = nowMsProvider ?: { (System.nanoTime() - startNano) / 1_000_000L }

	private val lock = Any()
	private val samples = ArrayDeque<TransferSample>()
	private var totalWindowBytes = 0L
	private var lastTransferAtMs: Long = NO_TRANSFER_MS

	override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

	override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

	override fun onBytesTransferred(
		source: DataSource,
		dataSpec: DataSpec,
		isNetwork: Boolean,
		bytesTransferred: Int
	) {
		recordTransfer(isNetwork = isNetwork, bytesTransferred = bytesTransferred)
	}

	/**
	 * 记录一次传输字节样本，供 TransferListener 回调与纯 JVM 单元测试共用。
	 */
	internal fun recordTransfer(isNetwork: Boolean, bytesTransferred: Int) {
		if (!isNetwork || bytesTransferred <= 0) return
		val now = nowMs()
		synchronized(lock) {
			pruneLocked(now)
			val amount = bytesTransferred.toLong()
			val last = samples.lastOrNull()
			if (last != null && last.timestampMs == now) {
				last.bytes += amount
			} else {
				samples.addLast(TransferSample(timestampMs = now, bytes = amount))
			}
			totalWindowBytes += amount
			lastTransferAtMs = now
		}
	}

	override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

	fun currentBytesPerSecond(): Long {
		val now = nowMs()
		synchronized(lock) {
			pruneLocked(now)
			val lastAt = lastTransferAtMs
			if (lastAt == NO_TRANSFER_MS || now - lastAt > windowMs || totalWindowBytes <= 0L) {
				return 0L
			}
			return ((totalWindowBytes * 1000L) / windowMs).coerceAtLeast(1L)
		}
	}

	fun isTransferring(): Boolean {
		val now = nowMs()
		synchronized(lock) {
			pruneLocked(now)
			val lastAt = lastTransferAtMs
			return lastAt != NO_TRANSFER_MS && now - lastAt <= windowMs
		}
	}

	private fun pruneLocked(now: Long) {
		val cutoff = now - windowMs
		while (samples.isNotEmpty() && samples.first().timestampMs < cutoff) {
			totalWindowBytes -= samples.removeFirst().bytes
		}
		if (totalWindowBytes < 0L) {
			totalWindowBytes = 0L
		}
		if (lastTransferAtMs != NO_TRANSFER_MS && now - lastTransferAtMs > windowMs) {
			samples.clear()
			totalWindowBytes = 0L
		}
	}

	companion object {
		const val DEFAULT_WINDOW_MS = 1500L
		private const val NO_TRANSFER_MS = Long.MIN_VALUE
	}
}
