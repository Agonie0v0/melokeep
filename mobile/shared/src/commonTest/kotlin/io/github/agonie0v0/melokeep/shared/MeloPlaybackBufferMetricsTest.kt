package io.github.agonie0v0.melokeep.shared

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MeloPlaybackBufferMetricsTest {

	@Test
	fun sanitizersClampToValidBounds() {
		assertEquals(MeloPlaybackBufferMetrics.MIN_PRELOAD_SIZE_MB, MeloPlaybackBufferMetrics.sanitizeSizeMb(-10))
		assertEquals(MeloPlaybackBufferMetrics.MIN_PRELOAD_SIZE_MB, MeloPlaybackBufferMetrics.sanitizeSizeMb(0))
		assertEquals(42, MeloPlaybackBufferMetrics.sanitizeSizeMb(42))
		assertEquals(MeloPlaybackBufferMetrics.MAX_PRELOAD_SIZE_MB, MeloPlaybackBufferMetrics.sanitizeSizeMb(9999))

		assertEquals(MeloPlaybackBufferMetrics.MIN_PRELOAD_PERCENT, MeloPlaybackBufferMetrics.sanitizePercent(0))
		assertEquals(MeloPlaybackBufferMetrics.MIN_PRELOAD_PERCENT, MeloPlaybackBufferMetrics.sanitizePercent(4))
		assertEquals(65, MeloPlaybackBufferMetrics.sanitizePercent(65))
		assertEquals(MeloPlaybackBufferMetrics.MAX_PRELOAD_PERCENT, MeloPlaybackBufferMetrics.sanitizePercent(150))
	}

	@Test
	fun estimateTotalBytesHandlesValidAndInvalidInputs() {
		assertNull(MeloPlaybackBufferMetrics.estimateTotalBytes(0L, 320))
		assertNull(MeloPlaybackBufferMetrics.estimateTotalBytes(-5_000L, 320))
		assertNull(MeloPlaybackBufferMetrics.estimateTotalBytes(180_000L, null))
		assertNull(MeloPlaybackBufferMetrics.estimateTotalBytes(180_000L, 0))
		assertNull(MeloPlaybackBufferMetrics.estimateTotalBytes(180_000L, -128))

		// 200 seconds at 320 kbps = 200 * 320_000 / 8 = 8_000_000 bytes
		assertEquals(8_000_000L, MeloPlaybackBufferMetrics.estimateTotalBytes(200_000L, 320))
		// 240 seconds at 1000 kbps = 30_000_000 bytes
		assertEquals(30_000_000L, MeloPlaybackBufferMetrics.estimateTotalBytes(240_000L, 1000))
	}

	@Test
	fun computeTargetPreloadBytesRespectsModesAndFallbacks() {
		assertNull(
			MeloPlaybackBufferMetrics.computeTargetPreloadBytes(
				mode = MeloPreloadMode.AUTO,
				sizeMb = 20,
				percent = 30,
				totalBytes = 10_000_000L,
				durationMs = 200_000L,
				bitrateKbps = 320,
			)
		)

		// FIXED_MB without known totalBytes uses clamped MiB
		assertEquals(
			20L * 1024L * 1024L,
			MeloPlaybackBufferMetrics.computeTargetPreloadBytes(
				mode = MeloPreloadMode.FIXED_MB,
				sizeMb = 20,
				percent = 30,
				totalBytes = null,
				durationMs = 200_000L,
				bitrateKbps = 320,
			)
		)
		// FIXED_MB clamps out-of-range sizeMb and caps at known positive totalBytes
		assertEquals(
			1L * 1024L * 1024L,
			MeloPlaybackBufferMetrics.computeTargetPreloadBytes(
				mode = MeloPreloadMode.FIXED_MB,
				sizeMb = -5,
				percent = 30,
				totalBytes = null,
				durationMs = 0L,
				bitrateKbps = null,
			)
		)
		assertEquals(
			5_000_000L,
			MeloPlaybackBufferMetrics.computeTargetPreloadBytes(
				mode = MeloPreloadMode.FIXED_MB,
				sizeMb = 50,
				percent = 30,
				totalBytes = 5_000_000L,
				durationMs = 200_000L,
				bitrateKbps = 320,
			)
		)

		// PERCENT uses explicit totalBytes when available
		assertEquals(
			3_000_000L,
			MeloPlaybackBufferMetrics.computeTargetPreloadBytes(
				mode = MeloPreloadMode.PERCENT,
				sizeMb = 20,
				percent = 30,
				totalBytes = 10_000_000L,
				durationMs = 200_000L,
				bitrateKbps = 320,
			)
		)
		// PERCENT falls back to estimateTotalBytes when totalBytes is null or 0
		assertEquals(
			4_000_000L,
			MeloPlaybackBufferMetrics.computeTargetPreloadBytes(
				mode = MeloPreloadMode.PERCENT,
				sizeMb = 20,
				percent = 50,
				totalBytes = 0L,
				durationMs = 200_000L,
				bitrateKbps = 320,
			)
		)
		// PERCENT clamps 100% and 5%
		assertEquals(
			8_000_000L,
			MeloPlaybackBufferMetrics.computeTargetPreloadBytes(
				mode = MeloPreloadMode.PERCENT,
				sizeMb = 20,
				percent = 140,
				totalBytes = 8_000_000L,
				durationMs = 200_000L,
				bitrateKbps = 320,
			)
		)
		assertEquals(
			400_000L,
			MeloPlaybackBufferMetrics.computeTargetPreloadBytes(
				mode = MeloPreloadMode.PERCENT,
				sizeMb = 20,
				percent = 1,
				totalBytes = 8_000_000L,
				durationMs = 200_000L,
				bitrateKbps = 320,
			)
		)
		// PERCENT returns null when neither totalBytes nor duration+bitrate is known
		assertNull(
			MeloPlaybackBufferMetrics.computeTargetPreloadBytes(
				mode = MeloPreloadMode.PERCENT,
				sizeMb = 20,
				percent = 30,
				totalBytes = null,
				durationMs = 0L,
				bitrateKbps = null,
			)
		)
	}

	@Test
	fun computePreferredForwardBufferSecHandlesAllModes() {
		assertEquals(
			0.0,
			MeloPlaybackBufferMetrics.computePreferredForwardBufferSec(
				mode = MeloPreloadMode.AUTO,
				sizeMb = 20,
				percent = 30,
				durationSec = 240.0,
				bitrateKbps = 320,
				isLossless = false,
			)
		)

		// 5 MiB at 1000 kbps (125_000 B/s) = 5 * 1_048_576 / 125_000 = 41.94304 sec
		val fixedWithBitrate = MeloPlaybackBufferMetrics.computePreferredForwardBufferSec(
			mode = MeloPreloadMode.FIXED_MB,
			sizeMb = 5,
			percent = 30,
			durationSec = 300.0,
			bitrateKbps = 1000,
			isLossless = true,
		)
		assertTrue(fixedWithBitrate in 41.9..42.0, "Expected ~41.94s, got $fixedWithBitrate")

		// Capped at durationSec when buffer exceeds track length
		val cappedFixed = MeloPlaybackBufferMetrics.computePreferredForwardBufferSec(
			mode = MeloPreloadMode.FIXED_MB,
			sizeMb = 50,
			percent = 30,
			durationSec = 180.0,
			bitrateKbps = 320,
			isLossless = false,
		)
		assertEquals(180.0, cappedFixed)

		// Null bitrate differentiates lossless vs lossy defaults
		val fixedUnknownLossy = MeloPlaybackBufferMetrics.computePreferredForwardBufferSec(
			mode = MeloPreloadMode.FIXED_MB,
			sizeMb = 4,
			percent = 30,
			durationSec = 300.0,
			bitrateKbps = null,
			isLossless = false,
		)
		val fixedUnknownLossless = MeloPlaybackBufferMetrics.computePreferredForwardBufferSec(
			mode = MeloPreloadMode.FIXED_MB,
			sizeMb = 4,
			percent = 30,
			durationSec = 300.0,
			bitrateKbps = null,
			isLossless = true,
		)
		assertTrue(fixedUnknownLossy > fixedUnknownLossless)

		// PERCENT mode calculates fraction of durationSec
		assertEquals(
			60.0,
			MeloPlaybackBufferMetrics.computePreferredForwardBufferSec(
				mode = MeloPreloadMode.PERCENT,
				sizeMb = 20,
				percent = 30,
				durationSec = 200.0,
				bitrateKbps = 320,
			)
		)
		// PERCENT mode with unknown/NaN duration still yields a positive forward buffer
		val percentUnknownDur = MeloPlaybackBufferMetrics.computePreferredForwardBufferSec(
			mode = MeloPreloadMode.PERCENT,
			sizeMb = 20,
			percent = 25,
			durationSec = Double.NaN,
			bitrateKbps = null,
		)
		assertTrue(percentUnknownDur > 0.0)
	}

	@Test
	fun formatNetworkSpeedFormatsZeroKbAndMbCleanly() {
		assertEquals("0 KB/s", MeloPlaybackBufferMetrics.formatNetworkSpeed(-100L))
		assertEquals("0 KB/s", MeloPlaybackBufferMetrics.formatNetworkSpeed(0L))
		assertEquals("1 KB/s", MeloPlaybackBufferMetrics.formatNetworkSpeed(1L))
		assertEquals("1 KB/s", MeloPlaybackBufferMetrics.formatNetworkSpeed(512L))
		assertEquals("320 KB/s", MeloPlaybackBufferMetrics.formatNetworkSpeed(320L * 1024L))
		assertEquals("1.0 MB/s", MeloPlaybackBufferMetrics.formatNetworkSpeed(1024L * 1024L))
		assertEquals("1.0 MB/s", MeloPlaybackBufferMetrics.formatNetworkSpeed(1024L * 1024L - 10L))
		assertEquals("1.4 MB/s", MeloPlaybackBufferMetrics.formatNetworkSpeed(1_468_006L))
		assertEquals("2.0 MB/s", MeloPlaybackBufferMetrics.formatNetworkSpeed(2_097_000L))
	}

	@Test
	fun preloadModeSerializesAndDeserializesRoundTrip() {
		MeloPreloadMode.entries.forEach { mode ->
			val encoded = Json.encodeToString(mode)
			val decoded = Json.decodeFromString<MeloPreloadMode>(encoded)
			assertEquals(mode, decoded)
		}
	}
}
