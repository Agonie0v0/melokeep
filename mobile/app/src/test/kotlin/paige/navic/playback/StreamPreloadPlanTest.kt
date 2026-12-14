/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import io.github.agonie0v0.melokeep.shared.MeloPreloadMode
import paige.navic.domain.manager.playback.BufferCacheSnapshot
import paige.navic.domain.manager.playback.PreloadByteSegment
import paige.navic.domain.manager.playback.computeAnchorByte
import paige.navic.domain.manager.playback.computeBufferCacheSnapshot
import paige.navic.domain.manager.playback.computePreloadSegments
import paige.navic.domain.manager.playback.hasReliableTotalBytes
import paige.navic.domain.manager.playback.isTruncatedContentLength
import paige.navic.domain.manager.playback.resolveEffectiveTotalBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(UnstableApi::class)
class StreamPreloadPlanTest {

	@Test
	fun computeAnchorByteMapsPositionFractionAndClampsBounds() {
		assertEquals(0L, computeAnchorByte(0L, 200_000L, 20_000_000L))
		assertEquals(0L, computeAnchorByte(50_000L, 0L, 20_000_000L))
		assertEquals(0L, computeAnchorByte(50_000L, 200_000L, null))
		assertEquals(0L, computeAnchorByte(-1_000L, 200_000L, 20_000_000L))
		assertEquals(5_000_000L, computeAnchorByte(50_000L, 200_000L, 20_000_000L))
		assertEquals(20_000_000L, computeAnchorByte(300_000L, 200_000L, 20_000_000L))
	}

	@Test
	fun computePreloadSegmentsHandlesAutoAndZeroAnchor() {
		assertTrue(
			computePreloadSegments(
				anchorByte = 5_000_000L,
				totalBytes = 20_000_000L,
				targetBytes = 10_000_000L,
				mode = MeloPreloadMode.AUTO,
				percent = 30
			).isEmpty()
		)

		assertEquals(
			listOf(PreloadByteSegment(position = 0L, length = 10_000_000L)),
			computePreloadSegments(
				anchorByte = 0L,
				totalBytes = 20_000_000L,
				targetBytes = 10_000_000L,
				mode = MeloPreloadMode.FIXED_MB,
				percent = 30
			)
		)

		assertEquals(
			listOf(PreloadByteSegment(position = 0L, length = 5_000_000L)),
			computePreloadSegments(
				anchorByte = 0L,
				totalBytes = 5_000_000L,
				targetBytes = 10_000_000L,
				mode = MeloPreloadMode.FIXED_MB,
				percent = 30
			)
		)
	}

	@Test
	fun computePreloadSegmentsSchedulesForwardThenLookbehindAroundPlayhead() {
		// target=5MB (< 10MB so lookbehind = 5MB/5 = 1MB), forward = 4MB
		assertEquals(
			listOf(
				PreloadByteSegment(position = 10_000_000L, length = 4_000_000L),
				PreloadByteSegment(position = 9_000_000L, length = 1_000_000L)
			),
			computePreloadSegments(
				anchorByte = 10_000_000L,
				totalBytes = 30_000_000L,
				targetBytes = 5_000_000L,
				mode = MeloPreloadMode.FIXED_MB,
				percent = 30
			)
		)

		// target=20MiB -> lookbehind capped at 2MiB, forward gets 18MiB
		val twoMiB = 2L * 1024L * 1024L
		val twentyMiB = 20L * 1024L * 1024L
		assertEquals(
			listOf(
				PreloadByteSegment(position = 10_000_000L, length = twentyMiB - twoMiB),
				PreloadByteSegment(position = 10_000_000L - twoMiB, length = twoMiB)
			),
			computePreloadSegments(
				anchorByte = 10_000_000L,
				totalBytes = 50_000_000L,
				targetBytes = twentyMiB,
				mode = MeloPreloadMode.FIXED_MB,
				percent = 30
			)
		)
	}

	@Test
	fun computePreloadSegmentsBackfillsAfterEofOrIn100PercentMode() {
		// Near EOF in FIXED_MB: forward gets 2M to EOF, lookbehind 1M, leftover 2M backfills from 0
		assertEquals(
			listOf(
				PreloadByteSegment(position = 18_000_000L, length = 2_000_000L),
				PreloadByteSegment(position = 17_000_000L, length = 1_000_000L),
				PreloadByteSegment(position = 0L, length = 2_000_000L)
			),
			computePreloadSegments(
				anchorByte = 18_000_000L,
				totalBytes = 20_000_000L,
				targetBytes = 5_000_000L,
				mode = MeloPreloadMode.FIXED_MB,
				percent = 30
			)
		)

		// 100% PERCENT mode tiles [0, 20M) in priority order: forward -> lookbehind -> backfill
		val twoMiB = 2L * 1024L * 1024L
		assertEquals(
			listOf(
				PreloadByteSegment(position = 15_000_000L, length = 5_000_000L),
				PreloadByteSegment(position = 15_000_000L - twoMiB, length = twoMiB),
				PreloadByteSegment(position = 0L, length = 15_000_000L - twoMiB)
			),
			computePreloadSegments(
				anchorByte = 15_000_000L,
				totalBytes = 20_000_000L,
				targetBytes = 20_000_000L,
				mode = MeloPreloadMode.PERCENT,
				percent = 100
			)
		)

		// 100% PERCENT mode with unknown totalBytes uses LENGTH_UNSET forward + lookbehind + backfill
		assertEquals(
			listOf(
				PreloadByteSegment(position = 5_000_000L, length = C.LENGTH_UNSET.toLong()),
				PreloadByteSegment(position = 5_000_000L - twoMiB, length = twoMiB),
				PreloadByteSegment(position = 0L, length = 5_000_000L - twoMiB)
			),
			computePreloadSegments(
				anchorByte = 5_000_000L,
				totalBytes = null,
				targetBytes = 0L,
				mode = MeloPreloadMode.PERCENT,
				percent = 100
			)
		)
	}

	@Test
	fun resolveEffectiveTotalBytesRejectsTruncatedExoLenOnLosslessAndPreservesTranscodes() {
		// Original quality (qualityBitrateKbps <= 0): 1 MiB exo_len vs 30 MB totalBytes -> truncated!
		assertTrue(isTruncatedContentLength(1_048_576L, 30_000_000L, qualityBitrateKbps = 0))
		assertEquals(
			30_000_000L,
			resolveEffectiveTotalBytes(
				cachedContentLength = 1_048_576L,
				totalBytes = 30_000_000L,
				durationMs = 240_000L,
				bitrateKbps = 1000,
				qualityBitrateKbps = 0
			)
		)

		// Valid >= 95% exo_len is accepted
		assertFalse(isTruncatedContentLength(29_000_000L, 30_000_000L, qualityBitrateKbps = 0))
		assertEquals(
			29_000_000L,
			resolveEffectiveTotalBytes(
				cachedContentLength = 29_000_000L,
				totalBytes = 30_000_000L,
				durationMs = 240_000L,
				bitrateKbps = 1000,
				qualityBitrateKbps = 0
			)
		)

		// Transcoded stream (qualityBitrateKbps > 0): smaller exo_len than original fileSize is NOT truncated
		assertFalse(isTruncatedContentLength(4_800_000L, 30_000_000L, qualityBitrateKbps = 192))
		assertEquals(
			4_800_000L,
			resolveEffectiveTotalBytes(
				cachedContentLength = 4_800_000L,
				totalBytes = 30_000_000L,
				durationMs = 200_000L,
				bitrateKbps = 1000,
				qualityBitrateKbps = 192
			)
		)

		// Reliable total requires valid exo_len or original known fileSize
		assertTrue(hasReliableTotalBytes(null, 30_000_000L, qualityBitrateKbps = 0))
		assertTrue(hasReliableTotalBytes(4_800_000L, 30_000_000L, qualityBitrateKbps = 192))
		assertFalse(hasReliableTotalBytes(null, 30_000_000L, qualityBitrateKbps = 192))
		assertFalse(hasReliableTotalBytes(null, null, qualityBitrateKbps = 0))
		assertNull(resolveEffectiveTotalBytes(null, null, 0L, null, qualityBitrateKbps = 0))
	}

	@Test
	fun computeBufferCacheSnapshotWalksContiguousSpansAndGuardsIsFullyCached() {
		// 1. Old bug scenario: 1 MiB cached out of 30 MB -> ~3.5%, NOT fully cached
		val truncatedSnapshot = computeBufferCacheSnapshot(
			anchorByte = 0L,
			resolvedTotalBytes = 30_000_000L,
			cachedTotalBytes = 1_048_576L,
			sortedSpans = listOf(PreloadByteSegment(0L, 1_048_576L)),
			isReliableTotal = true
		)
		assertFalse(truncatedSnapshot.isFullyCached)
		assertTrue(truncatedSnapshot.contiguousBufferedEndFraction in 0.03f..0.04f)

		// 2. Contiguous walk from anchorByte merges <= 64 KiB gaps and stops at > 64 KiB gaps
		val contiguousSnapshot = computeBufferCacheSnapshot(
			anchorByte = 5_000_000L,
			resolvedTotalBytes = 20_000_000L,
			cachedTotalBytes = 12_000_000L,
			sortedSpans = listOf(
				PreloadByteSegment(0L, 1_000_000L),
				PreloadByteSegment(4_000_000L, 3_000_000L), // [4M, 7M)
				PreloadByteSegment(7_032_768L, 1_967_232L), // 32 KiB gap <= 64 KiB -> [7.03M, 9M)
				PreloadByteSegment(9_100_000L, 5_000_000L) // 100 KiB gap > 64 KiB -> stops at 9M
			),
			isReliableTotal = true
		)
		assertEquals(0.45f, contiguousSnapshot.contiguousBufferedEndFraction, 0.001f)
		assertFalse(contiguousSnapshot.isFullyCached)

		// 3. Uncached playhead returns 0 even if earlier bytes are cached
		assertEquals(
			BufferCacheSnapshot(contiguousBufferedEndFraction = 0f, isFullyCached = false),
			computeBufferCacheSnapshot(
				anchorByte = 15_000_000L,
				resolvedTotalBytes = 20_000_000L,
				cachedTotalBytes = 2_000_000L,
				sortedSpans = listOf(PreloadByteSegment(0L, 2_000_000L)),
				isReliableTotal = true
			)
		)

		// 4. Buffered from playhead to EOF [18M, 20M) has contiguousBufferedEndFraction=1f but isFullyCached=false!
		val endOnlySnapshot = computeBufferCacheSnapshot(
			anchorByte = 18_000_000L,
			resolvedTotalBytes = 20_000_000L,
			cachedTotalBytes = 2_000_000L,
			sortedSpans = listOf(PreloadByteSegment(18_000_000L, 2_000_000L)),
			isReliableTotal = true
		)
		assertEquals(1f, endOnlySnapshot.contiguousBufferedEndFraction, 0.001f)
		assertFalse(endOnlySnapshot.isFullyCached)

		// 5. Truly fully cached (>= 99.5% and reliable total)
		assertEquals(
			BufferCacheSnapshot(contiguousBufferedEndFraction = 0.996f, isFullyCached = true),
			computeBufferCacheSnapshot(
				anchorByte = 4_000_000L,
				resolvedTotalBytes = 20_000_000L,
				cachedTotalBytes = 19_920_000L,
				sortedSpans = listOf(PreloadByteSegment(0L, 19_920_000L)),
				isReliableTotal = true
			)
		)
		assertEquals(
			BufferCacheSnapshot(contiguousBufferedEndFraction = 1f, isFullyCached = true),
			computeBufferCacheSnapshot(
				anchorByte = 4_000_000L,
				resolvedTotalBytes = 20_000_000L,
				cachedTotalBytes = 20_000_000L,
				sortedSpans = listOf(PreloadByteSegment(0L, 20_000_000L)),
				isReliableTotal = true
			)
		)

		// 6. Unreliable total estimate must never report isFullyCached=true
		assertFalse(
			computeBufferCacheSnapshot(
				anchorByte = 0L,
				resolvedTotalBytes = 20_000_000L,
				cachedTotalBytes = 20_000_000L,
				sortedSpans = listOf(PreloadByteSegment(0L, 20_000_000L)),
				isReliableTotal = false
			).isFullyCached
		)
	}
}
