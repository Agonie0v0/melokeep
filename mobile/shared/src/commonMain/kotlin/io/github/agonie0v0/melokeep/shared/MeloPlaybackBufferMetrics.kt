package io.github.agonie0v0.melokeep.shared

import kotlinx.serialization.Serializable
import kotlin.math.roundToLong

@Serializable
enum class MeloPreloadMode {
	AUTO,
	FIXED_MB,
	PERCENT,
}

object MeloPlaybackBufferMetrics {
	const val DEFAULT_PRELOAD_SIZE_MB = 20
	const val MIN_PRELOAD_SIZE_MB = 1
	const val MAX_PRELOAD_SIZE_MB = 500
	const val DEFAULT_PRELOAD_PERCENT = 30
	const val MIN_PRELOAD_PERCENT = 5
	const val MAX_PRELOAD_PERCENT = 100

	private const val KIB = 1024L
	private const val MIB = 1024L * 1024L
	private const val DEFAULT_LOSSLESS_BITRATE_KBPS = 950.0
	private const val DEFAULT_LOSSY_BITRATE_KBPS = 320.0
	private const val FALLBACK_DURATION_SEC = 240.0
	private const val MIN_FORWARD_BUFFER_SEC = 5.0
	private const val MAX_UNKNOWN_DURATION_BUFFER_SEC = 3600.0

	fun sanitizeSizeMb(raw: Int): Int = raw.coerceIn(MIN_PRELOAD_SIZE_MB, MAX_PRELOAD_SIZE_MB)

	fun sanitizePercent(raw: Int): Int = raw.coerceIn(MIN_PRELOAD_PERCENT, MAX_PRELOAD_PERCENT)

	fun estimateTotalBytes(durationMs: Long, bitrateKbps: Int?): Long? {
		if (durationMs <= 0L || bitrateKbps == null || bitrateKbps <= 0) {
			return null
		}
		return (durationMs.toDouble() * bitrateKbps.toDouble() / 8.0)
			.roundToLong()
			.takeIf { it > 0L }
	}

	fun computeTargetPreloadBytes(
		mode: MeloPreloadMode,
		sizeMb: Int,
		percent: Int,
		totalBytes: Long?,
		durationMs: Long,
		bitrateKbps: Int?,
	): Long? {
		return when (mode) {
			MeloPreloadMode.AUTO -> null
			MeloPreloadMode.FIXED_MB -> {
				val cleanMb = sanitizeSizeMb(sizeMb)
				val requestedBytes = cleanMb.toLong() * MIB
				val knownTotal = totalBytes?.takeIf { it > 0L }
				if (knownTotal != null) minOf(requestedBytes, knownTotal) else requestedBytes
			}
			MeloPreloadMode.PERCENT -> {
				val cleanPercent = sanitizePercent(percent)
				val resolvedTotal = totalBytes?.takeIf { it > 0L }
					?: estimateTotalBytes(durationMs, bitrateKbps)
					?: return null
				if (cleanPercent >= MAX_PRELOAD_PERCENT) {
					resolvedTotal
				} else {
					((resolvedTotal.toDouble() * cleanPercent.toDouble()) / 100.0)
						.roundToLong()
						.coerceIn(1L, resolvedTotal)
				}
			}
		}
	}

	fun computePreferredForwardBufferSec(
		mode: MeloPreloadMode,
		sizeMb: Int,
		percent: Int,
		durationSec: Double,
		bitrateKbps: Int?,
		isLossless: Boolean = false,
	): Double {
		val hasDuration = durationSec.isFinite() && durationSec > 0.0
		val maxSec = if (hasDuration) durationSec else MAX_UNKNOWN_DURATION_BUFFER_SEC
		val minSec = minOf(MIN_FORWARD_BUFFER_SEC, maxSec)

		return when (mode) {
			MeloPreloadMode.AUTO -> 0.0
			MeloPreloadMode.FIXED_MB -> {
				val cleanMb = sanitizeSizeMb(sizeMb)
				val effectiveBitrateKbps = bitrateKbps?.takeIf { it > 0 }?.toDouble()
					?: if (isLossless) DEFAULT_LOSSLESS_BITRATE_KBPS else DEFAULT_LOSSY_BITRATE_KBPS
				val bytesPerSec = effectiveBitrateKbps * 1000.0 / 8.0
				val rawSec = (cleanMb.toDouble() * MIB.toDouble()) / bytesPerSec
				rawSec.coerceIn(minSec, maxSec)
			}
			MeloPreloadMode.PERCENT -> {
				val cleanPercent = sanitizePercent(percent)
				val baseDurationSec = if (hasDuration) durationSec else FALLBACK_DURATION_SEC
				val rawSec = baseDurationSec * (cleanPercent.toDouble() / 100.0)
				rawSec.coerceIn(minSec, maxSec)
			}
		}
	}

	fun formatNetworkSpeed(bytesPerSec: Long): String {
		if (bytesPerSec <= 0L) return "0 KB/s"
		if (bytesPerSec < MIB) {
			val kb = ((bytesPerSec + KIB / 2L) / KIB).coerceAtLeast(1L)
			return if (kb >= KIB) {
				"1.0 MB/s"
			} else {
				"$kb KB/s"
			}
		}
		var whole = bytesPerSec / MIB
		val rem = bytesPerSec % MIB
		var tenths = (rem * 10L + MIB / 2L) / MIB
		if (tenths >= 10L) {
			whole += 1L
			tenths -= 10L
		}
		return "$whole.$tenths MB/s"
	}
}
