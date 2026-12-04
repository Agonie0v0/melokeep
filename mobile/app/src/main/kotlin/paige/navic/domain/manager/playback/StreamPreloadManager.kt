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
import paige.navic.util.Logger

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
		bitrateKbps: Int?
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

					val cachedContentLength = ContentMetadata.getContentLength(
						streamCacheManager.cache.getContentMetadata(target.cacheKey)
					).takeIf { it > 0L }
					val (qualityBitrate, _) = NavicDataSource.getCurrentQuality(
						preferenceManager,
						connectivityManager
					)
					val effectiveTotalBytes = if (qualityBitrate > 0) {
						cachedContentLength
					} else {
						cachedContentLength ?: totalBytes?.takeIf { it > 0L }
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
					val desiredLength = when {
						targetBytes != null && targetBytes > 0L -> targetBytes
						mode == MeloPreloadMode.PERCENT &&
							MeloPlaybackBufferMetrics.sanitizePercent(percentSnapshot) >= MeloPlaybackBufferMetrics.MAX_PRELOAD_PERCENT ->
							C.LENGTH_UNSET.toLong()
						else -> return@launch
					}

					if (desiredLength > 0L && streamCacheManager.cache.isCached(target.cacheKey, 0L, desiredLength)) {
						return@launch
					}

					val dataSpec = DataSpec.Builder()
						.setUri(target.uri)
						.setKey(target.cacheKey)
						.setPosition(0L)
						.setLength(desiredLength)
						.setFlags(0)
						.build()

					val cacheDataSource = CacheDataSource.Factory()
						.setCache(streamCacheManager.cache)
						.setUpstreamDataSourceFactory(DataSource.Factory { upstreamFactoryProvider().createDataSource() })
						.setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
						.createDataSourceForDownloading()

					val writer = CacheWriter(cacheDataSource, dataSpec, null, null)
					val shouldRun = synchronized(lock) {
						if (generation == myGen && isActive) {
							activeWriter = writer
							true
						} else {
							false
						}
					}
					if (!shouldRun) {
						writer.cancel()
						return@launch
					}

					writer.cache()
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
		val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
			.takeIf { it > 0L }
		val resolvedTotal = when {
			contentLength != null -> contentLength
			qualityBitrate > 0 -> MeloPlaybackBufferMetrics.estimateTotalBytes(durationMs, qualityBitrate)
			else -> totalBytes?.takeIf { it > 0L }
				?: MeloPlaybackBufferMetrics.estimateTotalBytes(durationMs, bitrateKbps)
		} ?: return 0f

		if (resolvedTotal <= 0L) return 0f
		val cachedBytes = cache.getCachedBytes(cacheKey, 0L, resolvedTotal).coerceAtLeast(0L)
		return (cachedBytes.toDouble() / resolvedTotal.toDouble()).toFloat().coerceIn(0f, 1f)
	}

	private companion object {
		const val TAG = "StreamPreloadManager"
		const val PRELOAD_START_DELAY_MS = 500L
	}
}
