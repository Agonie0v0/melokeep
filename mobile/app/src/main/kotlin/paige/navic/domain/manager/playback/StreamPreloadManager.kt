/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.domain.manager.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import io.github.agonie0v0.melokeep.shared.MeloPlaybackBufferMetrics
import io.github.agonie0v0.melokeep.shared.MeloPreloadMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import paige.navic.domain.manager.runtime.PreferenceManager
import paige.navic.domain.manager.session.connectivity.ConnectivityManager
import paige.navic.playback.exoplayer.impl.cache.NavicDataSource
import paige.navic.playback.exoplayer.impl.cache.RangeAwareHttpDataSource
import paige.navic.util.Logger
import kotlin.math.roundToLong

private const val PRELOAD_LOOKBEHIND_CAP_BYTES = 2L * 1024L * 1024L
private const val CONTIGUOUS_SPAN_TOLERANCE_BYTES = 64L * 1024L
private const val TRUNCATED_EXO_LEN_RATIO = 0.95
private const val FULLY_CACHED_FRACTION_THRESHOLD = 0.995

data class BufferCacheSnapshot(
	val contiguousBufferedEndFraction: Float,
	val isFullyCached: Boolean
)

internal data class PreloadByteSegment(
	val position: Long,
	val length: Long
)

internal fun computeAnchorByte(
	anchorPositionMs: Long,
	durationMs: Long,
	totalBytes: Long?
): Long {
	val cleanTotal = totalBytes?.takeIf { it > 0L } ?: return 0L
	if (anchorPositionMs <= 0L || durationMs <= 0L) return 0L
	val fraction = (anchorPositionMs.toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.0)
	return (cleanTotal.toDouble() * fraction).roundToLong().coerceIn(0L, cleanTotal)
}

internal fun isTruncatedContentLength(
	cachedContentLength: Long?,
	totalBytes: Long?,
	qualityBitrateKbps: Int
): Boolean {
	val exoLen = cachedContentLength?.takeIf { it > 0L } ?: return false
	val knownTotal = totalBytes?.takeIf { it > 0L } ?: return false
	return qualityBitrateKbps <= 0 && exoLen.toDouble() < knownTotal.toDouble() * TRUNCATED_EXO_LEN_RATIO
}

internal fun hasReliableTotalBytes(
	cachedContentLength: Long?,
	totalBytes: Long?,
	qualityBitrateKbps: Int
): Boolean {
	val validCached = cachedContentLength?.takeIf {
		it > 0L && !isTruncatedContentLength(it, totalBytes, qualityBitrateKbps)
	}
	val knownTotal = totalBytes?.takeIf { it > 0L }
	return validCached != null || (qualityBitrateKbps <= 0 && knownTotal != null)
}

internal fun resolveEffectiveTotalBytes(
	cachedContentLength: Long?,
	totalBytes: Long?,
	durationMs: Long,
	bitrateKbps: Int?,
	qualityBitrateKbps: Int
): Long? {
	val knownTotal = totalBytes?.takeIf { it > 0L }
	val validCachedLength = cachedContentLength?.takeIf {
		it > 0L && !isTruncatedContentLength(it, knownTotal, qualityBitrateKbps)
	}
	return when {
		validCachedLength != null -> validCachedLength
		qualityBitrateKbps > 0 -> MeloPlaybackBufferMetrics.estimateTotalBytes(durationMs, qualityBitrateKbps)
		else -> knownTotal ?: MeloPlaybackBufferMetrics.estimateTotalBytes(durationMs, bitrateKbps)
	}
}

internal fun computePreloadSegments(
	anchorByte: Long,
	totalBytes: Long?,
	targetBytes: Long,
	mode: MeloPreloadMode,
	percent: Int
): List<PreloadByteSegment> {
	if (mode == MeloPreloadMode.AUTO) return emptyList()
	val knownTotal = totalBytes?.takeIf { it > 0L }
	val isFullPercentMode = mode == MeloPreloadMode.PERCENT &&
		MeloPlaybackBufferMetrics.sanitizePercent(percent) >= MeloPlaybackBufferMetrics.MAX_PRELOAD_PERCENT
	val clampedAnchor = if (knownTotal != null) {
		anchorByte.coerceIn(0L, knownTotal)
	} else {
		anchorByte.coerceAtLeast(0L)
	}

	if (targetBytes <= 0L) {
		if (!isFullPercentMode || knownTotal != null) return emptyList()
		if (clampedAnchor == 0L) {
			return listOf(PreloadByteSegment(0L, C.LENGTH_UNSET.toLong()))
		}
		val lookbehindBytes = minOf(PRELOAD_LOOKBEHIND_CAP_BYTES, clampedAnchor)
		val backfillEnd = (clampedAnchor - lookbehindBytes).coerceAtLeast(0L)
		return buildList {
			add(PreloadByteSegment(clampedAnchor, C.LENGTH_UNSET.toLong()))
			if (lookbehindBytes > 0L) {
				add(PreloadByteSegment(backfillEnd, lookbehindBytes))
			}
			if (backfillEnd > 0L) {
				add(PreloadByteSegment(0L, backfillEnd))
			}
		}
	}

	if (clampedAnchor == 0L) {
		val forwardLength = if (knownTotal != null) {
			minOf(targetBytes, knownTotal)
		} else {
			targetBytes
		}
		return if (forwardLength > 0L) {
			listOf(PreloadByteSegment(0L, forwardLength))
		} else {
			emptyList()
		}
	}

	val lookbehindBytes = minOf(PRELOAD_LOOKBEHIND_CAP_BYTES, targetBytes / 5L, clampedAnchor)
	val forwardBudget = (targetBytes - lookbehindBytes).coerceAtLeast(0L)
	val actualForwardLength = if (knownTotal != null) {
		minOf(forwardBudget, (knownTotal - clampedAnchor).coerceAtLeast(0L))
	} else {
		forwardBudget
	}
	val backfillEnd = (clampedAnchor - lookbehindBytes).coerceAtLeast(0L)
	val hitEof = knownTotal != null && clampedAnchor + forwardBudget > knownTotal
	val leftoverBudget = (targetBytes - actualForwardLength - lookbehindBytes).coerceAtLeast(0L)
	val backfillLength = when {
		isFullPercentMode -> backfillEnd
		hitEof && leftoverBudget > 0L -> minOf(leftoverBudget, backfillEnd)
		else -> 0L
	}

	return buildList {
		if (actualForwardLength > 0L) {
			add(PreloadByteSegment(clampedAnchor, actualForwardLength))
		}
		if (lookbehindBytes > 0L) {
			add(PreloadByteSegment(backfillEnd, lookbehindBytes))
		}
		if (backfillLength > 0L) {
			add(PreloadByteSegment(0L, backfillLength))
		}
	}
}

internal fun computeBufferCacheSnapshot(
	anchorByte: Long,
	resolvedTotalBytes: Long,
	cachedTotalBytes: Long,
	sortedSpans: List<PreloadByteSegment>,
	isReliableTotal: Boolean
): BufferCacheSnapshot {
	if (resolvedTotalBytes <= 0L) return BufferCacheSnapshot(0f, false)
	val clampedAnchor = anchorByte.coerceIn(0L, resolvedTotalBytes)
	val normalizedSpans = sortedSpans
		.asSequence()
		.filter { it.length > 0L && it.position < resolvedTotalBytes }
		.map { span ->
			val start = span.position.coerceAtLeast(0L)
			val end = (span.position + span.length).coerceAtMost(resolvedTotalBytes)
			start to end
		}
		.filter { (start, end) -> end > start }
		.sortedWith(compareBy<Pair<Long, Long>>({ it.first }, { it.second }))
		.toList()

	var cursor = clampedAnchor
	var matchedAnchor = false
	for ((start, end) in normalizedSpans) {
		if (!matchedAnchor) {
			if (start > clampedAnchor + CONTIGUOUS_SPAN_TOLERANCE_BYTES) {
				break
			}
			if (end > clampedAnchor || (clampedAnchor == resolvedTotalBytes && end == resolvedTotalBytes)) {
				matchedAnchor = true
				cursor = maxOf(cursor, end)
			}
		} else {
			if (start <= cursor + CONTIGUOUS_SPAN_TOLERANCE_BYTES) {
				cursor = maxOf(cursor, end)
			} else {
				break
			}
		}
	}

	val contiguousFraction = if (matchedAnchor) {
		(cursor.toDouble() / resolvedTotalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
	} else {
		0f
	}
	val cachedFraction = (cachedTotalBytes.toDouble() / resolvedTotalBytes.toDouble()).coerceIn(0.0, 1.0)
	val isFullyCached = isReliableTotal && cachedFraction >= FULLY_CACHED_FRACTION_THRESHOLD

	return BufferCacheSnapshot(
		contiguousBufferedEndFraction = contiguousFraction,
		isFullyCached = isFullyCached
	)
}

@OptIn(UnstableApi::class)
class StreamPreloadManager(
	private val navicDataSourceFactory: NavicDataSource.NavicDataSourceFactory,
	private val streamCacheManager: StreamCacheManager,
	private val preferenceManager: PreferenceManager,
	private val connectivityManager: ConnectivityManager,
	private val upstreamFactoryProvider: () -> DataSource.Factory
) {
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
	private val lock = Any()
	private var activeJob: Job? = null
	private var activeWriter: CacheWriter? = null
	private var activeSongId: String? = null
	private var generation: Long = 0L

	fun preload(
		songId: String,
		totalBytes: Long?,
		durationMs: Long,
		bitrateKbps: Int?,
		anchorPositionMs: Long = 0L
	) {
		val cleanId = songId.trim()
		val mode = preferenceManager.streamPreloadMode
		if (cleanId.isEmpty() ||
			cleanId.startsWith("device:") ||
			cleanId.startsWith("radio_") ||
			mode == MeloPreloadMode.AUTO
		) {
			cancel()
			return
		}

		val sizeMbSnapshot = preferenceManager.streamPreloadSizeMb
		val percentSnapshot = preferenceManager.streamPreloadPercent

		synchronized(lock) {
			activeWriter?.cancel()
			activeWriter = null
			activeJob?.cancel()
			activeJob = null
			generation += 1L
			val myGen = generation
			activeSongId = cleanId
			activeJob = scope.launch {
				try {
					delay(PRELOAD_START_DELAY_MS)
					if (!isActive || preferenceManager.streamPreloadMode == MeloPreloadMode.AUTO) {
						return@launch
					}

					val target = navicDataSourceFactory.resolveRemoteStreamTarget(cleanId) ?: return@launch
					if (!isActive) return@launch

					val (qualityBitrate, _) = NavicDataSource.getCurrentQuality(
						preferenceManager,
						connectivityManager
					)
					val knownSongTotal = totalBytes?.takeIf { it > 0L }
					val rawCachedContentLength = ContentMetadata.getContentLength(
						streamCacheManager.cache.getContentMetadata(target.cacheKey)
					).takeIf { it > 0L }
					if (isTruncatedContentLength(rawCachedContentLength, knownSongTotal, qualityBitrate)) {
						Logger.w(
							TAG,
							"evicting truncated SimpleCache before preload for key=${target.cacheKey} " +
								"(exoLen=$rawCachedContentLength, totalBytes=$knownSongTotal)"
						)
						runCatching { streamCacheManager.cache.removeResource(target.cacheKey) }
					}

					val validCachedLength = rawCachedContentLength?.takeIf {
						!isTruncatedContentLength(it, knownSongTotal, qualityBitrate)
					}
					val effectiveTotalBytes = if (qualityBitrate > 0) {
						validCachedLength
					} else {
						validCachedLength ?: knownSongTotal
					}
					val effectiveBitrate = if (qualityBitrate > 0) {
						qualityBitrate
					} else {
						bitrateKbps?.takeIf { it > 0 }
					}

					val targetBytes = MeloPlaybackBufferMetrics.computeTargetPreloadBytes(
						mode = mode,
						sizeMb = sizeMbSnapshot,
						percent = percentSnapshot,
						totalBytes = effectiveTotalBytes,
						durationMs = durationMs,
						bitrateKbps = effectiveBitrate
					)
					val isFullPercentMode = mode == MeloPreloadMode.PERCENT &&
						MeloPlaybackBufferMetrics.sanitizePercent(percentSnapshot) >= MeloPlaybackBufferMetrics.MAX_PRELOAD_PERCENT
					val resolvedTargetBytes = when {
						targetBytes != null && targetBytes > 0L && !(isFullPercentMode && effectiveTotalBytes == null) -> targetBytes
						isFullPercentMode && effectiveTotalBytes == null -> 0L
						else -> return@launch
					}

					val anchorTotalBytes = effectiveTotalBytes
						?: MeloPlaybackBufferMetrics.estimateTotalBytes(durationMs, effectiveBitrate)
					val anchorByte = computeAnchorByte(
						anchorPositionMs = anchorPositionMs,
						durationMs = durationMs,
						totalBytes = anchorTotalBytes
					)

					val segments = computePreloadSegments(
						anchorByte = anchorByte,
						totalBytes = effectiveTotalBytes,
						targetBytes = resolvedTargetBytes,
						mode = mode,
						percent = percentSnapshot
					)
					if (segments.isEmpty()) return@launch

					val rangeAwareUpstreamFactory = RangeAwareHttpDataSource.Factory(
						DataSource.Factory { upstreamFactoryProvider().createDataSource() }
					)
					val cacheDataSourceFactory = CacheDataSource.Factory()
						.setCache(streamCacheManager.cache)
						.setUpstreamDataSourceFactory(rangeAwareUpstreamFactory)
						.setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

					for (segment in segments) {
						if (!isActive || synchronized(lock) { generation != myGen }) {
							return@launch
						}

						val currentExoLen = ContentMetadata.getContentLength(
							streamCacheManager.cache.getContentMetadata(target.cacheKey)
						).takeIf { it > 0L && !isTruncatedContentLength(it, knownSongTotal, qualityBitrate) }

						val segPos = segment.position
						val segLen = if (currentExoLen != null) {
							if (segPos >= currentExoLen) continue
							if (segment.length == C.LENGTH_UNSET.toLong()) {
								currentExoLen - segPos
							} else {
								minOf(segment.length, currentExoLen - segPos)
							}
						} else {
							segment.length
						}
						if (segLen == 0L) continue
						if (segLen > 0L && streamCacheManager.cache.isCached(target.cacheKey, segPos, segLen)) {
							continue
						}

						val dataSpec = DataSpec.Builder()
							.setUri(target.uri)
							.setKey(target.cacheKey)
							.setPosition(segPos)
							.setLength(segLen)
							.setFlags(0)
							.build()

						cacheSegmentWithRecovery(
							cacheKey = target.cacheKey,
							dataSpec = dataSpec,
							cacheDataSourceFactory = cacheDataSourceFactory,
							myGen = myGen
						)
					}
				} catch (e: CancellationException) {
					throw e
				} catch (e: Exception) {
					if (isActive && synchronized(lock) { generation == myGen }) {
						Logger.w(TAG, "stream preload interrupted for $cleanId", e)
					}
				} finally {
					synchronized(lock) {
						if (generation == myGen) {
							activeWriter = null
							activeJob = null
							activeSongId = null
						}
					}
				}
			}
		}
	}

	fun reanchor(
		songId: String,
		totalBytes: Long?,
		durationMs: Long,
		bitrateKbps: Int?,
		anchorPositionMs: Long
	) {
		preload(
			songId = songId,
			totalBytes = totalBytes,
			durationMs = durationMs,
			bitrateKbps = bitrateKbps,
			anchorPositionMs = anchorPositionMs
		)
	}

	private fun cacheSegmentWithRecovery(
		cacheKey: String,
		dataSpec: DataSpec,
		cacheDataSourceFactory: CacheDataSource.Factory,
		myGen: Long
	) {
		var attempt = 0
		while (true) {
			val writer = CacheWriter(
				cacheDataSourceFactory.createDataSourceForDownloading(),
				dataSpec,
				null,
				null
			)
			val shouldRun = synchronized(lock) {
				if (generation == myGen) {
					activeWriter = writer
					true
				} else {
					false
				}
			}
			if (!shouldRun) {
				writer.cancel()
				return
			}
			try {
				writer.cache()
				return
			} catch (e: Exception) {
				if (e is CancellationException) throw e
				if (attempt == 0 &&
					synchronized(lock) { generation == myGen } &&
					NavicDataSource.isPositionOutOfRangeError(e)
				) {
					attempt += 1
					Logger.w(
						TAG,
						"preload hit POSITION_OUT_OF_RANGE for key=$cacheKey at pos=${dataSpec.position}, evicting cache and retrying segment",
						e
					)
					runCatching { streamCacheManager.cache.removeResource(cacheKey) }
					continue
				}
				throw e
			} finally {
				synchronized(lock) {
					if (activeWriter === writer) {
						activeWriter = null
					}
				}
			}
		}
	}

	fun cancel() {
		synchronized(lock) {
			generation += 1L
			activeWriter?.cancel()
			activeWriter = null
			activeJob?.cancel()
			activeJob = null
			activeSongId = null
		}
	}

	fun isPreloading(songId: String? = null): Boolean {
		synchronized(lock) {
			val jobActive = activeJob?.isActive == true
			if (!jobActive) return false
			return songId == null || activeSongId == songId
		}
	}

	fun getBufferCacheSnapshot(
		songId: String,
		currentPositionMs: Long,
		totalBytes: Long?,
		durationMs: Long,
		bitrateKbps: Int?
	): BufferCacheSnapshot {
		val cleanId = songId.trim()
		if (cleanId.isEmpty() || cleanId.startsWith("device:") || cleanId.startsWith("radio_")) {
			return BufferCacheSnapshot(0f, false)
		}
		val (qualityBitrate, qualityFormat) = NavicDataSource.getCurrentQuality(
			preferenceManager,
			connectivityManager
		)
		val cacheKey = streamCacheManager.keyFor(cleanId, qualityBitrate, qualityFormat)
		val cache = streamCacheManager.cache
		val rawContentLength = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
			.takeIf { it > 0L }
		val knownTotal = totalBytes?.takeIf { it > 0L }
		val resolvedTotal = resolveEffectiveTotalBytes(
			cachedContentLength = rawContentLength,
			totalBytes = knownTotal,
			durationMs = durationMs,
			bitrateKbps = bitrateKbps,
			qualityBitrateKbps = qualityBitrate
		) ?: return BufferCacheSnapshot(0f, false)

		if (resolvedTotal <= 0L) return BufferCacheSnapshot(0f, false)
		val isReliableTotal = hasReliableTotalBytes(
			cachedContentLength = rawContentLength,
			totalBytes = knownTotal,
			qualityBitrateKbps = qualityBitrate
		)
		val anchorByte = computeAnchorByte(currentPositionMs, durationMs, resolvedTotal)
		val sortedSpans = runCatching {
			cache.getCachedSpans(cacheKey)
				.asSequence()
				.filter { it.isCached && it.length > 0L }
				.map { PreloadByteSegment(it.position, it.length) }
				.sortedWith(compareBy<PreloadByteSegment>({ it.position }, { it.length }))
				.toList()
		}.getOrDefault(emptyList())
		val cachedTotalBytes = runCatching {
			cache.getCachedBytes(cacheKey, 0L, resolvedTotal).coerceAtLeast(0L)
		}.getOrDefault(0L)

		return computeBufferCacheSnapshot(
			anchorByte = anchorByte,
			resolvedTotalBytes = resolvedTotal,
			cachedTotalBytes = cachedTotalBytes,
			sortedSpans = sortedSpans,
			isReliableTotal = isReliableTotal
		)
	}

	fun getCachedFraction(
		songId: String,
		totalBytes: Long?,
		durationMs: Long,
		bitrateKbps: Int?
	): Float {
		val cleanId = songId.trim()
		if (cleanId.isEmpty() || cleanId.startsWith("device:") || cleanId.startsWith("radio_")) {
			return 0f
		}
		val (qualityBitrate, qualityFormat) = NavicDataSource.getCurrentQuality(
			preferenceManager,
			connectivityManager
		)
		val cacheKey = streamCacheManager.keyFor(cleanId, qualityBitrate, qualityFormat)
		val cache = streamCacheManager.cache
		val rawContentLength = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
			.takeIf { it > 0L }
		val resolvedTotal = resolveEffectiveTotalBytes(
			cachedContentLength = rawContentLength,
			totalBytes = totalBytes,
			durationMs = durationMs,
			bitrateKbps = bitrateKbps,
			qualityBitrateKbps = qualityBitrate
		) ?: return 0f

		if (resolvedTotal <= 0L) return 0f
		val cachedBytes = runCatching {
			cache.getCachedBytes(cacheKey, 0L, resolvedTotal).coerceAtLeast(0L)
		}.getOrDefault(0L)
		return (cachedBytes.toDouble() / resolvedTotal.toDouble()).toFloat().coerceIn(0f, 1f)
	}

	private companion object {
		const val TAG = "StreamPreloadManager"
		const val PRELOAD_START_DELAY_MS = 500L
	}
}
