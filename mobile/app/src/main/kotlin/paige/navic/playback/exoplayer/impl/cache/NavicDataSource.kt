/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.playback.exoplayer.impl.cache

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import dev.zt64.subsonic.api.model.MediaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import paige.navic.domain.manager.playback.StreamCacheManager
import paige.navic.domain.manager.runtime.PreferenceManager
import paige.navic.domain.manager.session.DownloadManager
import paige.navic.domain.manager.session.SessionManager
import paige.navic.domain.manager.session.connectivity.ConnectivityManager
import paige.navic.playback.PlaybackUtils
import paige.navic.util.Logger
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap

@OptIn(UnstableApi::class)
data class RemoteStreamTarget(
	val uri: Uri,
	val cacheKey: String,
	val urlCacheKey: String = "",
	val fromUrlCache: Boolean = false
)

@OptIn(UnstableApi::class)
class NavicDataSource(
	private val context: Context,
	private val downloadManager: DownloadManager,
	private val sessionManager: SessionManager,
	private val streamCacheManager: StreamCacheManager,
	private val preferenceManager: PreferenceManager,
	private val connectivityManager: ConnectivityManager,
	upstreamFactoryProvider: () -> DataSource.Factory
) : BaseDataSource(true) {
	private val upstreamFactory = DataSource.Factory { upstreamFactoryProvider().createDataSource() }
	private val rangeAwareUpstreamFactory = RangeAwareHttpDataSource.Factory(upstreamFactory)

	val ttlLruCache
		get() = sessionManager.ttlLruCache

	class NavicDataSourceFactory(
		private val context: Context,
		private val downloadManager: DownloadManager,
		private val sessionManager: SessionManager,
		private val streamCacheManager: StreamCacheManager,
		private val preferenceManager: PreferenceManager,
		private val connectivityManager: ConnectivityManager,
		private val upstreamFactoryProvider: () -> DataSource.Factory
	) : DataSource.Factory {
		override fun createDataSource(): DataSource {
			return NavicDataSource(
				context,
				downloadManager,
				sessionManager,
				streamCacheManager,
				preferenceManager,
				connectivityManager,
				upstreamFactoryProvider
			)
		}

		suspend fun resolveRemoteStreamTarget(
			songId: String,
			forceRefresh: Boolean = false
		): RemoteStreamTarget? {
			return NavicDataSource.resolveRemoteStreamTarget(
				songId = songId,
				downloadManager = downloadManager,
				sessionManager = sessionManager,
				streamCacheManager = streamCacheManager,
				preferenceManager = preferenceManager,
				connectivityManager = connectivityManager,
				forceRefresh = forceRefresh
			)
		}
	}

	companion object {
		const val NAVIC_SCHEME = "navic"
		const val NAVIC_SONG_HOST = "song"
		const val NAVIC_COVER_HOST = "cover"
		private const val TAG = "NavicDataSource"

		fun String.buildSongUri(): Uri {
			return "$NAVIC_SCHEME://$NAVIC_SONG_HOST/$this".toUri()
		}

		fun String.buildCoverUri(): Uri {
			return "$NAVIC_SCHEME://$NAVIC_COVER_HOST/$this".toUri()
		}

		fun getCurrentQuality(preferenceManager: PreferenceManager, connectivityManager: ConnectivityManager): Pair<Int, String?> {
			if (preferenceManager.isAdvancedTranscodingActive) {
				return preferenceManager.customMaxBitrate to
					preferenceManager.customFormat.trim().takeIf { it.isNotEmpty() }
			}

			val quality = if (connectivityManager.isMetered.value) {
				preferenceManager.streamingQualityCellular
			} else {
				preferenceManager.streamingQualityWifi
			}
			return quality.bitrate to quality.container
		}

		private fun String.toStreamUri(): Uri {
			return toUri().buildUpon()
				.appendQueryParameter("estimateContentLength", "true")
				.build()
		}

		private fun Uri.isRemoteHttpUri(): Boolean {
			return scheme.equals("http", ignoreCase = true) ||
				scheme.equals("https", ignoreCase = true)
		}

		internal fun buildUrlCacheKey(songId: String, bitrateKbps: Int, format: String?): String {
			return "$songId|$bitrateKbps|${format.orEmpty()}"
		}

		internal fun isRemoteStreamSongId(songId: String): Boolean {
			val cleanId = songId.trim()
			return cleanId.isNotEmpty() &&
				!cleanId.startsWith("device:") &&
				!cleanId.startsWith("radio_")
		}

		internal fun hasLocalStreamCache(
			cache: Cache,
			cacheKey: String,
			position: Long = 0L
		): Boolean {
			val safePosition = position.coerceAtLeast(0L)
			return runCatching {
				cache.getCachedBytes(cacheKey, safePosition, 1L) > 0L ||
					(safePosition == 0L && cache.getCachedSpans(cacheKey).isNotEmpty())
			}.getOrDefault(false)
		}

		internal fun shouldRetryRemoteStreamOpen(
			songId: String,
			fromUrlCache: Boolean
		): Boolean {
			return fromUrlCache || songId.trim().startsWith("mk:")
		}

		internal fun isCachedLengthCorrupt(
			cachedLength: Long,
			requestedPosition: Long
		): Boolean {
			return cachedLength > 0L && requestedPosition >= cachedLength
		}

		internal fun isPositionOutOfRangeError(t: Throwable): Boolean {
			val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
			val queue = ArrayDeque<Throwable>()
			queue.addLast(t)
			while (queue.isNotEmpty()) {
				val current = queue.removeFirst()
				if (!visited.add(current)) continue
				if (current is DataSourceException &&
					current.reason == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
				) {
					return true
				}
				if (current is PlaybackException &&
					current.errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
				) {
					return true
				}
				current.cause?.let(queue::addLast)
				current.suppressed.forEach(queue::addLast)
			}
			return false
		}

		internal inline fun openWithCorruptCacheRecovery(
			cacheKey: String,
			requestedPosition: Long,
			getCachedContentLength: (String) -> Long,
			removeCacheResource: (String) -> Unit,
			openSource: () -> Long,
			onCorruptMetadataDetected: (cachedLength: Long) -> Unit = {},
			onOutOfRangeRetry: (Throwable) -> Unit = {}
		): Long {
			val cachedLength = runCatching { getCachedContentLength(cacheKey) }
				.getOrDefault(C.LENGTH_UNSET.toLong())
			if (isCachedLengthCorrupt(cachedLength, requestedPosition)) {
				onCorruptMetadataDetected(cachedLength)
				runCatching { removeCacheResource(cacheKey) }
			}
			return try {
				openSource()
			} catch (e: Exception) {
				if (e is CancellationException || !isPositionOutOfRangeError(e)) {
					throw e
				}
				onOutOfRangeRetry(e)
				runCatching { removeCacheResource(cacheKey) }
				openSource()
			}
		}

		internal fun <Target : Any> openRemoteStreamWithFallback(
			songId: String,
			expectedCacheKey: String,
			resolveTarget: (forceRefresh: Boolean) -> Target?,
			hasLocalCache: (cacheKey: String) -> Boolean,
			openCacheOnly: (cacheKey: String) -> Long,
			openRemote: (Target) -> Long,
			openFallbackWhenTargetNull: () -> Long,
			evictUrlCache: (urlCacheKey: String) -> Unit,
			urlCacheKeyOf: (Target) -> String,
			fromUrlCacheOf: (Target) -> Boolean,
			onCacheFallback: (Throwable) -> Unit = {},
			onCacheFallbackFailed: (Throwable) -> Unit = {},
			onRetryOpen: (Target, Throwable) -> Unit = { _, _ -> }
		): Long {
			val initialTarget = try {
				resolveTarget(false)
			} catch (resolveError: Exception) {
				if (resolveError is CancellationException) throw resolveError
				if (hasLocalCache(expectedCacheKey)) {
					onCacheFallback(resolveError)
					return try {
						openCacheOnly(expectedCacheKey)
					} catch (cacheOpenError: Exception) {
						if (cacheOpenError is CancellationException) throw cacheOpenError
						onCacheFallbackFailed(cacheOpenError)
						resolveError.addSuppressed(cacheOpenError)
						throw resolveError
					}
				}
				throw resolveError
			}

			if (initialTarget == null) {
				return openFallbackWhenTargetNull()
			}

			return try {
				openRemote(initialTarget)
			} catch (openError: Exception) {
				if (openError is CancellationException) throw openError
				val initialUrlCacheKey = urlCacheKeyOf(initialTarget)
				if (initialUrlCacheKey.isNotEmpty()) {
					evictUrlCache(initialUrlCacheKey)
				}

				if (!shouldRetryRemoteStreamOpen(songId, fromUrlCacheOf(initialTarget))) {
					throw openError
				}

				onRetryOpen(initialTarget, openError)
				val refreshedTarget = try {
					resolveTarget(true)
				} catch (refreshError: Exception) {
					if (refreshError is CancellationException) throw refreshError
					refreshError.addSuppressed(openError)
					throw refreshError
				} ?: throw openError

				try {
					openRemote(refreshedTarget)
				} catch (retryOpenError: Exception) {
					if (retryOpenError is CancellationException) throw retryOpenError
					val refreshedUrlCacheKey = urlCacheKeyOf(refreshedTarget)
					if (refreshedUrlCacheKey.isNotEmpty()) {
						evictUrlCache(refreshedUrlCacheKey)
					}
					retryOpenError.addSuppressed(openError)
					throw retryOpenError
				}
			}
		}

		suspend fun resolveRemoteStreamTarget(
			songId: String,
			downloadManager: DownloadManager,
			sessionManager: SessionManager,
			streamCacheManager: StreamCacheManager,
			preferenceManager: PreferenceManager,
			connectivityManager: ConnectivityManager,
			forceRefresh: Boolean = false
		): RemoteStreamTarget? {
			val cleanId = songId.trim()
			if (!isRemoteStreamSongId(cleanId)) {
				return null
			}
			if (downloadManager.getDownloadedFilePath(cleanId) != null) {
				return null
			}

			val (bitrateKbps, format) = getCurrentQuality(preferenceManager, connectivityManager)
			val cacheKey = streamCacheManager.keyFor(cleanId, bitrateKbps, format)
			val urlCacheKey = buildUrlCacheKey(cleanId, bitrateKbps, format)
			val ttlLruCache = sessionManager.ttlLruCache

			if (forceRefresh) {
				ttlLruCache.remove(urlCacheKey)
			} else {
				val cachedStreamUrl = ttlLruCache.get(urlCacheKey)
				if (cachedStreamUrl != null) {
					val cachedUri = cachedStreamUrl.toUri()
					return if (cachedUri.isRemoteHttpUri()) {
						RemoteStreamTarget(
							uri = cachedUri,
							cacheKey = cacheKey,
							urlCacheKey = urlCacheKey,
							fromUrlCache = true
						)
					} else {
						null
					}
				}
			}

			if (cleanId.startsWith("mk:")) {
				val meloTrack = org.koin.core.context.GlobalContext.get()
					.get<io.github.agonie0v0.melokeep.shared.MeloKeepApiClient>()
					.resolveTrackPlayback(cleanId.removePrefix("mk:"))
				val resolvedUrl = meloTrack.playback.url.orEmpty().trim()
				if (resolvedUrl.isBlank()) {
					throw java.io.IOException("MeloKeep 曲目 $cleanId 缺少可播放地址")
				}
				val resolvedUri = resolvedUrl.toUri()
				if (!resolvedUri.isRemoteHttpUri()) {
					return null
				}
				ttlLruCache.put(urlCacheKey, resolvedUrl)
				return RemoteStreamTarget(
					uri = resolvedUri,
					cacheKey = cacheKey,
					urlCacheKey = urlCacheKey,
					fromUrlCache = false
				)
			}

			val defaultStreamUrl = sessionManager.api.getStreamUrl(cleanId, 0)

			if (!sessionManager.supportsTranscoding.value) {
				val streamUrl = defaultStreamUrl.toStreamUri().toString()
				ttlLruCache.put(urlCacheKey, streamUrl)
				return RemoteStreamTarget(
					uri = streamUrl.toUri(),
					cacheKey = cacheKey,
					urlCacheKey = urlCacheKey,
					fromUrlCache = false
				)
			}

			val resolvedUri = try {
				val transcodeDecision = withContext(Dispatchers.IO) {
					sessionManager.api.getTranscodeDecision(
						cleanId,
						MediaType.SONG,
						PlaybackUtils.buildClientInfo(bitrateKbps, format)
					)
				}
				val isTranscode = !transcodeDecision.canDirectPlay &&
					transcodeDecision.canTranscode &&
					transcodeDecision.transcodeParams != null
				val streamUrl = if (isTranscode) {
					sessionManager.api.getTranscodeStreamUrl(
						cleanId, MediaType.SONG, 0,
						transcodeDecision.transcodeParams!!
					).toStreamUri().toString()
				} else {
					defaultStreamUrl.toStreamUri().toString()
				}

				ttlLruCache.put(urlCacheKey, streamUrl)
				streamUrl.toUri()
			} catch (e: Exception) {
				if (e is CancellationException) throw e
				Logger.w(TAG, "transcode decision failed for $cleanId, using direct stream", e)
				val streamUrl = defaultStreamUrl.toStreamUri().toString()
				ttlLruCache.put(urlCacheKey, streamUrl)
				streamUrl.toUri()
			}

			return if (resolvedUri.isRemoteHttpUri()) {
				RemoteStreamTarget(
					uri = resolvedUri,
					cacheKey = cacheKey,
					urlCacheKey = urlCacheKey,
					fromUrlCache = false
				)
			} else {
				null
			}
		}
	}

	private val cacheDataSourceFactory by lazy {
		CacheDataSource.Factory()
			.setCache(streamCacheManager.cache)
			.setUpstreamDataSourceFactory(rangeAwareUpstreamFactory)
			.setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
	}

	private val cacheOnlyDataSourceFactory by lazy {
		CacheDataSource.Factory()
			.setCache(streamCacheManager.cache)
			.setUpstreamDataSourceFactory(null)
			.setCacheWriteDataSinkFactory(null)
			.setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE)
	}

	private var wrappedDataSource: DataSource? = null
	private var currentUri: Uri? = null
	private var songId: String? = null
	private var isTransferStarted = false

	override fun open(dataSpec: DataSpec): Long {
		transferInitializing(dataSpec)
		val uri = dataSpec.uri
		currentUri = uri

		songId = if (uri.scheme == NAVIC_SCHEME && uri.host == NAVIC_SONG_HOST) {
			uri.path?.removePrefix("/")?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment
		} else {
			null
		}

		val id = songId?.trim()
		val length = if (id == null) {
			openNonRemoteSource(dataSpec, uri)
		} else {
			val localPath = runBlocking {
				withContext(Dispatchers.IO) {
					downloadManager.getDownloadedFilePath(id)
				}
			}
			when {
				localPath != null -> {
					openNonRemoteSource(dataSpec, Uri.fromFile(File(localPath)))
				}
				id.startsWith("device:") -> {
					val deviceUri = runBlocking {
						withContext(Dispatchers.IO) {
							resolveDeviceUri(id)
						}
					}
					openNonRemoteSource(dataSpec, deviceUri)
				}
				!isRemoteStreamSongId(id) -> {
					openNonRemoteSource(dataSpec, uri)
				}
				else -> {
					openRemoteSongStream(dataSpec, uri, id)
				}
			}
		}

		transferStarted(dataSpec)
		isTransferStarted = true
		return length
	}

	private fun openRemoteSongStream(
		dataSpec: DataSpec,
		originalUri: Uri,
		cleanId: String
	): Long {
		val (bitrateKbps, format) = getCurrentQuality(preferenceManager, connectivityManager)
		val expectedCacheKey = streamCacheManager.keyFor(cleanId, bitrateKbps, format)

		return openRemoteStreamWithFallback(
			songId = cleanId,
			expectedCacheKey = expectedCacheKey,
			resolveTarget = { forceRefresh ->
				runBlocking {
					withContext(Dispatchers.IO) {
						resolveRemoteStreamTarget(
							songId = cleanId,
							downloadManager = downloadManager,
							sessionManager = sessionManager,
							streamCacheManager = streamCacheManager,
							preferenceManager = preferenceManager,
							connectivityManager = connectivityManager,
							forceRefresh = forceRefresh
						)
					}
				}
			},
			hasLocalCache = { cacheKey ->
				hasLocalStreamCache(streamCacheManager.cache, cacheKey, dataSpec.position)
			},
			openCacheOnly = { cacheKey ->
				openCacheOnlySource(dataSpec, originalUri, cacheKey)
			},
			openRemote = { target ->
				openRemoteTargetSource(dataSpec, target)
			},
			openFallbackWhenTargetNull = {
				val fallbackUri = runBlocking {
					withContext(Dispatchers.IO) {
						resolveLocalFallbackUri(cleanId)
					}
				} ?: originalUri
				openNonRemoteSource(dataSpec, fallbackUri)
			},
			evictUrlCache = { urlCacheKey ->
				ttlLruCache.remove(urlCacheKey)
			},
			urlCacheKeyOf = { it.urlCacheKey },
			fromUrlCacheOf = { it.fromUrlCache },
			onCacheFallback = { resolveError ->
				Logger.w(
					TAG,
					"resolveRemoteStreamTarget failed for $cleanId, falling back to local SimpleCache ($expectedCacheKey)",
					resolveError
				)
			},
			onCacheFallbackFailed = { cacheOpenError ->
				Logger.w(
					TAG,
					"local SimpleCache fallback failed for $cleanId ($expectedCacheKey)",
					cacheOpenError
				)
			},
			onRetryOpen = { target, openError ->
				Logger.w(
					TAG,
					"opening remote stream failed for $cleanId (fromUrlCache=${target.fromUrlCache}), refreshing URL and retrying once",
					openError
				)
			}
		)
	}

	private fun openRemoteTargetSource(dataSpec: DataSpec, target: RemoteStreamTarget): Long {
		val resolvedDataSpec = buildCacheDataSpec(dataSpec, target.uri, target.cacheKey)
		return when (target.uri.scheme) {
			"content" -> openWrappedDataSource(ContentDataSource(context), resolvedDataSpec)
			"file" -> openWrappedDataSource(FileDataSource(), resolvedDataSpec)
			else -> openWithCorruptCacheRecovery(
				cacheKey = target.cacheKey,
				requestedPosition = resolvedDataSpec.position,
				getCachedContentLength = { key ->
					ContentMetadata.getContentLength(streamCacheManager.cache.getContentMetadata(key))
				},
				removeCacheResource = { key ->
					streamCacheManager.cache.removeResource(key)
				},
				openSource = {
					openWrappedDataSource(cacheDataSourceFactory.createDataSource(), resolvedDataSpec)
				},
				onCorruptMetadataDetected = { cachedLength ->
					Logger.w(
						TAG,
						"evicting corrupt SimpleCache metadata for key=${target.cacheKey} " +
							"(cachedLength=$cachedLength, requestedPosition=${resolvedDataSpec.position})"
					)
				},
				onOutOfRangeRetry = { error ->
					Logger.w(
						TAG,
						"openRemoteTargetSource hit POSITION_OUT_OF_RANGE for key=${target.cacheKey} " +
							"at pos=${resolvedDataSpec.position}, evicting SimpleCache and retrying once",
						error
					)
				}
			)
		}
	}

	private fun openCacheOnlySource(dataSpec: DataSpec, originalUri: Uri, cacheKey: String): Long {
		val cacheOnlyDataSpec = buildCacheDataSpec(dataSpec, originalUri, cacheKey)
		val source = cacheOnlyDataSourceFactory.createDataSource()
		return openWrappedDataSource(source, cacheOnlyDataSpec)
	}

	private fun openNonRemoteSource(dataSpec: DataSpec, targetUri: Uri): Long {
		val resolvedDataSpec = dataSpec.buildUpon().setUri(targetUri).build()
		val source = when (targetUri.scheme) {
			"content" -> ContentDataSource(context)
			"file" -> FileDataSource()
			else -> rangeAwareUpstreamFactory.createDataSource()
		}
		return openWrappedDataSource(source, resolvedDataSpec)
	}

	private fun buildCacheDataSpec(dataSpec: DataSpec, targetUri: Uri, cacheKey: String): DataSpec {
		return dataSpec.buildUpon()
			.setUri(targetUri)
			.setKey(cacheKey)
			.setFlags(dataSpec.flags and DataSpec.FLAG_DONT_CACHE_IF_LENGTH_UNKNOWN.inv())
			.build()
	}

	private fun openWrappedDataSource(source: DataSource, resolvedDataSpec: DataSpec): Long {
		wrappedDataSource = source
		return try {
			source.open(resolvedDataSpec)
		} catch (e: Exception) {
			runCatching { source.close() }
			wrappedDataSource = null
			throw e
		}
	}

	override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
		val bytesRead = wrappedDataSource?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT
		if (bytesRead > 0) {
			bytesTransferred(bytesRead)
		}
		return bytesRead
	}

	override fun getUri(): Uri? {
		return wrappedDataSource?.uri ?: currentUri
	}

	override fun getResponseHeaders(): Map<String, List<String>> {
		return wrappedDataSource?.responseHeaders ?: emptyMap()
	}

	override fun close() {
		try {
			wrappedDataSource?.close()
		} finally {
			wrappedDataSource = null
			currentUri = null
			songId = null
			if (isTransferStarted) {
				isTransferStarted = false
				transferEnded()
			}
		}
	}



	private suspend fun resolveDeviceUri(id: String): Uri {
		val resolvedUri = runCatching {
			org.koin.core.context.GlobalContext.get()
				.get<paige.navic.domain.repository.DeviceLocalMusicRepository>()
				.getSongById(id)
				?.filePath
				?.takeIf { it.isNotBlank() }
				?.toUri()
		}.getOrNull()
		if (resolvedUri != null) {
			return resolvedUri
		}
		val mediaId = id.removePrefix("device:").toLongOrNull()
			?: throw java.io.IOException("无效的手机本地音频 ID: $id")
		return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mediaId)
	}

	private suspend fun resolveLocalFallbackUri(id: String): Uri? {
		if (!id.startsWith("mk:")) return null
		val meloTrack = org.koin.core.context.GlobalContext.get()
			.get<io.github.agonie0v0.melokeep.shared.MeloKeepApiClient>()
			.resolveTrackPlayback(id.removePrefix("mk:"))
		val resolvedUrl = meloTrack.playback.url.orEmpty().trim()
		if (resolvedUrl.isBlank()) {
			throw java.io.IOException("MeloKeep 曲目 $id 缺少可播放地址")
		}
		return resolvedUrl.toUri()
	}
}
