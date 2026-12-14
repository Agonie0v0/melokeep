/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import kotlinx.coroutines.CancellationException
import paige.navic.playback.exoplayer.impl.cache.NavicDataSource
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.lang.invoke.MethodHandles
import java.util.NavigableSet
import java.util.TreeSet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(UnstableApi::class)
class NavicDataSourceFallbackTest {

	private data class FakeTarget(
		val url: String,
		val cacheKey: String,
		val urlCacheKey: String,
		val fromUrlCache: Boolean
	)

	private class FakeCache(
		private val cachedBytesByKeyAndPos: Map<Pair<String, Long>, Long> = emptyMap(),
		private val spansByKey: Map<String, NavigableSet<CacheSpan>> = emptyMap(),
		private val throwOnQuery: Boolean = false
	) : Cache {
		override fun getUid(): Long = 1L
		override fun release() = Unit
		override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = TreeSet()
		override fun removeListener(key: String, listener: Cache.Listener) = Unit
		override fun getCachedSpans(key: String): NavigableSet<CacheSpan> {
			if (throwOnQuery) throw IllegalStateException("cache failure")
			return spansByKey[key] ?: TreeSet()
		}
		override fun getKeys(): MutableSet<String> = mutableSetOf()
		override fun getCacheSpace(): Long = 0L
		override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan = throw UnsupportedOperationException()
		override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan? = null
		override fun startFile(key: String, position: Long, length: Long): File = throw UnsupportedOperationException()
		override fun commitFile(file: File, length: Long) = Unit
		override fun releaseHoleSpan(holeSpan: CacheSpan) = Unit
		override fun removeResource(key: String) = Unit
		override fun removeSpan(span: CacheSpan) = Unit
		override fun isCached(key: String, position: Long, length: Long): Boolean = false
		override fun getCachedLength(key: String, position: Long, length: Long): Long = 0L
		override fun getCachedBytes(key: String, position: Long, length: Long): Long {
			if (throwOnQuery) throw IllegalStateException("cache failure")
			return cachedBytesByKeyAndPos[key to position] ?: 0L
		}
		override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) = Unit
		override fun getContentMetadata(key: String): ContentMetadata = throw UnsupportedOperationException()
	}

	@Test
	fun remoteStreamSongIdClassifierFiltersLocalAndRadioIds() {
		assertTrue(NavicDataSource.isRemoteStreamSongId("song-123"))
		assertTrue(NavicDataSource.isRemoteStreamSongId("mk:track-9"))
		assertFalse(NavicDataSource.isRemoteStreamSongId(""))
		assertFalse(NavicDataSource.isRemoteStreamSongId("   "))
		assertFalse(NavicDataSource.isRemoteStreamSongId("device:42"))
		assertFalse(NavicDataSource.isRemoteStreamSongId("radio_station_1"))
	}

	@Test
	fun retryPolicyTriggersForCachedUrlOrMeloKeepTrackOnly() {
		assertTrue(NavicDataSource.shouldRetryRemoteStreamOpen("song-1", fromUrlCache = true))
		assertTrue(NavicDataSource.shouldRetryRemoteStreamOpen("mk:abc", fromUrlCache = true))
		assertTrue(NavicDataSource.shouldRetryRemoteStreamOpen("mk:abc", fromUrlCache = false))
		assertFalse(NavicDataSource.shouldRetryRemoteStreamOpen("song-1", fromUrlCache = false))
	}

	@Test
	fun hasLocalStreamCacheInspectsRequestedPositionAndSpansSafely() {
		val key = "v2/hash/song-1|0|"
		val nonEmptySpans = TreeSet<CacheSpan>().apply {
			add(CacheSpan(key, 0L, 4096L, 1L, File("dummy")))
		}
		val cacheWithBytesAtZero = FakeCache(cachedBytesByKeyAndPos = mapOf((key to 0L) to 1L))
		val cacheWithBytesAtSeek = FakeCache(cachedBytesByKeyAndPos = mapOf((key to 512L) to 1L))
		val cacheWithSpansOnly = FakeCache(spansByKey = mapOf(key to nonEmptySpans))
		val emptyCache = FakeCache()
		val brokenCache = FakeCache(throwOnQuery = true)

		assertTrue(NavicDataSource.hasLocalStreamCache(cacheWithBytesAtZero, key, position = 0L))
		assertFalse(NavicDataSource.hasLocalStreamCache(cacheWithBytesAtZero, key, position = 512L))
		assertTrue(NavicDataSource.hasLocalStreamCache(cacheWithBytesAtSeek, key, position = 512L))
		assertTrue(NavicDataSource.hasLocalStreamCache(cacheWithSpansOnly, key, position = 0L))
		assertFalse(NavicDataSource.hasLocalStreamCache(cacheWithSpansOnly, key, position = 512L))
		assertFalse(NavicDataSource.hasLocalStreamCache(emptyCache, key, position = 0L))
		assertFalse(NavicDataSource.hasLocalStreamCache(brokenCache, key, position = 0L))
	}

	@Test
	fun fallsBackToLocalSimpleCacheWhenResolveThrowsAndCacheExists() {
		var fallbackOpenedKey: String? = null
		var warningCalled = false

		val length = NavicDataSource.openRemoteStreamWithFallback<FakeTarget>(
			songId = "song-1",
			expectedCacheKey = "v2/h/song-1|0|",
			resolveTarget = { throw IOException("network offline") },
			hasLocalCache = { it == "v2/h/song-1|0|" },
			openCacheOnly = { key ->
				fallbackOpenedKey = key
				123_456L
			},
			openRemote = { error("should not open remote") },
			openFallbackWhenTargetNull = { error("should not hit null fallback") },
			evictUrlCache = { error("should not evict url cache") },
			urlCacheKeyOf = { it.urlCacheKey },
			fromUrlCacheOf = { it.fromUrlCache },
			onCacheFallback = { warningCalled = true }
		)

		assertEquals(123_456L, length)
		assertEquals("v2/h/song-1|0|", fallbackOpenedKey)
		assertTrue(warningCalled)
	}

	@Test
	fun rethrowsResolveErrorWhenNoLocalCacheExists() {
		val resolveError = IOException("dns failure")
		var cacheOpenCalled = false

		val thrown = assertFailsWith<IOException> {
			NavicDataSource.openRemoteStreamWithFallback<FakeTarget>(
				songId = "song-1",
				expectedCacheKey = "v2/h/song-1|0|",
				resolveTarget = { throw resolveError },
				hasLocalCache = { false },
				openCacheOnly = {
					cacheOpenCalled = true
					0L
				},
				openRemote = { 0L },
				openFallbackWhenTargetNull = { 0L },
				evictUrlCache = {},
				urlCacheKeyOf = { it.urlCacheKey },
				fromUrlCacheOf = { it.fromUrlCache }
			)
		}

		assertSame(resolveError, thrown)
		assertFalse(cacheOpenCalled)
	}

	@Test
	fun rethrowsOriginalResolveErrorWithSuppressedWhenCacheFallbackFails() {
		val resolveError = IOException("network down")
		val cacheError = IOException("partial cache miss")
		var fallbackFailedLogged = false

		val thrown = assertFailsWith<IOException> {
			NavicDataSource.openRemoteStreamWithFallback<FakeTarget>(
				songId = "song-1",
				expectedCacheKey = "v2/h/song-1|0|",
				resolveTarget = { throw resolveError },
				hasLocalCache = { true },
				openCacheOnly = { throw cacheError },
				openRemote = { 0L },
				openFallbackWhenTargetNull = { 0L },
				evictUrlCache = {},
				urlCacheKeyOf = { it.urlCacheKey },
				fromUrlCacheOf = { it.fromUrlCache },
				onCacheFallbackFailed = { fallbackFailedLogged = true }
			)
		}

		assertSame(resolveError, thrown)
		assertTrue(fallbackFailedLogged)
		assertEquals(listOf(cacheError), thrown.suppressed.toList())
	}

	@Test
	fun propagatesCancellationExceptionWithoutCacheFallbackOrRetry() {
		var hasLocalCacheCalled = false
		assertFailsWith<CancellationException> {
			NavicDataSource.openRemoteStreamWithFallback<FakeTarget>(
				songId = "song-1",
				expectedCacheKey = "v2/h/song-1|0|",
				resolveTarget = { throw CancellationException("cancelled") },
				hasLocalCache = {
					hasLocalCacheCalled = true
					true
				},
				openCacheOnly = { 0L },
				openRemote = { 0L },
				openFallbackWhenTargetNull = { 0L },
				evictUrlCache = {},
				urlCacheKeyOf = { it.urlCacheKey },
				fromUrlCacheOf = { it.fromUrlCache }
			)
		}
		assertFalse(hasLocalCacheCalled)

		val evicted = mutableListOf<String>()
		val resolveCalls = mutableListOf<Boolean>()
		assertFailsWith<CancellationException> {
			NavicDataSource.openRemoteStreamWithFallback(
				songId = "song-1",
				expectedCacheKey = "v2/h/song-1|0|",
				resolveTarget = { forceRefresh ->
					resolveCalls += forceRefresh
					FakeTarget("https://stale", "v2/h/song-1|0|", "song-1|0|", fromUrlCache = true)
				},
				hasLocalCache = { false },
				openCacheOnly = { 0L },
				openRemote = { throw CancellationException("cancelled during open") },
				openFallbackWhenTargetNull = { 0L },
				evictUrlCache = { evicted += it },
				urlCacheKeyOf = { it.urlCacheKey },
				fromUrlCacheOf = { it.fromUrlCache }
			)
		}
		assertEquals(listOf(false), resolveCalls)
		assertTrue(evicted.isEmpty())
	}

	@Test
	fun evictsUrlCacheAndRetriesOnceWhenCachedUrlOpenFails() {
		val resolveFlags = mutableListOf<Boolean>()
		val evictedKeys = mutableListOf<String>()
		val openedUrls = mutableListOf<String>()
		var retryWarningCalled = false

		val length = NavicDataSource.openRemoteStreamWithFallback(
			songId = "song-1",
			expectedCacheKey = "v2/h/song-1|0|",
			resolveTarget = { forceRefresh ->
				resolveFlags += forceRefresh
				if (!forceRefresh) {
					FakeTarget("https://expired.example/1", "v2/h/song-1|0|", "song-1|0|", fromUrlCache = true)
				} else {
					FakeTarget("https://fresh.example/1", "v2/h/song-1|0|", "song-1|0|", fromUrlCache = false)
				}
			},
			hasLocalCache = { false },
			openCacheOnly = { error("should not open cache-only") },
			openRemote = { target ->
				openedUrls += target.url
				if (target.fromUrlCache) {
					throw IOException("HTTP 403 expired signature")
				}
				987_654L
			},
			openFallbackWhenTargetNull = { 0L },
			evictUrlCache = { evictedKeys += it },
			urlCacheKeyOf = { it.urlCacheKey },
			fromUrlCacheOf = { it.fromUrlCache },
			onRetryOpen = { _, _ -> retryWarningCalled = true }
		)

		assertEquals(987_654L, length)
		assertEquals(listOf(false, true), resolveFlags)
		assertEquals(listOf("song-1|0|"), evictedKeys)
		assertEquals(listOf("https://expired.example/1", "https://fresh.example/1"), openedUrls)
		assertTrue(retryWarningCalled)
	}

	@Test
	fun evictsUrlCacheAndRetriesOnceForMeloKeepFreshUrlFailure() {
		val resolveFlags = mutableListOf<Boolean>()
		val evictedKeys = mutableListOf<String>()
		var attempts = 0

		val length = NavicDataSource.openRemoteStreamWithFallback(
			songId = "mk:track-77",
			expectedCacheKey = "v2/h/mk:track-77|0|",
			resolveTarget = { forceRefresh ->
				resolveFlags += forceRefresh
				FakeTarget(
					url = if (forceRefresh) "https://mk.example/fresh" else "https://mk.example/first",
					cacheKey = "v2/h/mk:track-77|0|",
					urlCacheKey = "mk:track-77|0|",
					fromUrlCache = false
				)
			},
			hasLocalCache = { false },
			openCacheOnly = { 0L },
			openRemote = {
				attempts++
				if (attempts == 1) throw IOException("HTTP 410 gone")
				55_555L
			},
			openFallbackWhenTargetNull = { 0L },
			evictUrlCache = { evictedKeys += it },
			urlCacheKeyOf = { it.urlCacheKey },
			fromUrlCacheOf = { it.fromUrlCache }
		)

		assertEquals(55_555L, length)
		assertEquals(listOf(false, true), resolveFlags)
		assertEquals(listOf("mk:track-77|0|"), evictedKeys)
		assertEquals(2, attempts)
	}

	@Test
	fun evictsUrlCacheWithoutRetryForFreshNavidromeFailure() {
		val resolveFlags = mutableListOf<Boolean>()
		val evictedKeys = mutableListOf<String>()
		val openError = IOException("HTTP 500 server error")

		val thrown = assertFailsWith<IOException> {
			NavicDataSource.openRemoteStreamWithFallback(
				songId = "song-9",
				expectedCacheKey = "v2/h/song-9|0|",
				resolveTarget = { forceRefresh ->
					resolveFlags += forceRefresh
					FakeTarget("https://navidrome/stream?id=9", "v2/h/song-9|0|", "song-9|0|", fromUrlCache = false)
				},
				hasLocalCache = { false },
				openCacheOnly = { 0L },
				openRemote = { throw openError },
				openFallbackWhenTargetNull = { 0L },
				evictUrlCache = { evictedKeys += it },
				urlCacheKeyOf = { it.urlCacheKey },
				fromUrlCacheOf = { it.fromUrlCache }
			)
		}

		assertSame(openError, thrown)
		assertEquals(listOf(false), resolveFlags)
		assertEquals(listOf("song-9|0|"), evictedKeys)
	}

	@Test
	fun evictsRefreshedUrlCacheAndRethrowsWhenRetryAlsoFails() {
		val evictedKeys = mutableListOf<String>()
		val firstError = IOException("HTTP 401 stale")
		val secondError = IOException("HTTP 403 still failing")
		var attempts = 0

		val thrown = assertFailsWith<IOException> {
			NavicDataSource.openRemoteStreamWithFallback(
				songId = "song-1",
				expectedCacheKey = "v2/h/song-1|0|",
				resolveTarget = { forceRefresh ->
					FakeTarget(
						url = if (forceRefresh) "https://fresh" else "https://stale",
						cacheKey = "v2/h/song-1|0|",
						urlCacheKey = "song-1|0|",
						fromUrlCache = !forceRefresh
					)
				},
				hasLocalCache = { false },
				openCacheOnly = { 0L },
				openRemote = {
					attempts++
					if (attempts == 1) throw firstError else throw secondError
				},
				openFallbackWhenTargetNull = { 0L },
				evictUrlCache = { evictedKeys += it },
				urlCacheKeyOf = { it.urlCacheKey },
				fromUrlCacheOf = { it.fromUrlCache }
			)
		}

		assertSame(secondError, thrown)
		assertEquals(listOf(firstError), thrown.suppressed.toList())
		assertEquals(listOf("song-1|0|", "song-1|0|"), evictedKeys)
		assertEquals(2, attempts)
	}

	@Test
	fun isCachedLengthCorruptDetectsTruncatedLengthsAtOrBeforeRequestedPosition() {
		assertFalse(NavicDataSource.isCachedLengthCorrupt(-1L, 0L))
		assertFalse(NavicDataSource.isCachedLengthCorrupt(-1L, 5_000_000L))
		assertFalse(NavicDataSource.isCachedLengthCorrupt(0L, 0L))
		assertFalse(NavicDataSource.isCachedLengthCorrupt(0L, 1_000_000L))
		assertFalse(NavicDataSource.isCachedLengthCorrupt(4_000_000L, 3_999_999L))
		assertTrue(NavicDataSource.isCachedLengthCorrupt(1_048_576L, 1_048_576L))
		assertTrue(NavicDataSource.isCachedLengthCorrupt(1_048_576L, 5_000_000L))
	}

	private fun createTestUri(): Uri {
		val existing: Uri? = Uri.EMPTY
		if (existing != null) return existing
		val loaded = runCatching { Class.forName("android.net.NavicFallbackTestUri") }.getOrNull()
		if (loaded != null) {
			return loaded.getDeclaredConstructor().newInstance() as Uri
		}
		val baos = ByteArrayOutputStream()
		DataOutputStream(baos).use { out ->
			out.writeInt(0xCAFEBABE.toInt())
			out.writeShort(0)
			out.writeShort(55)
			out.writeShort(10)
			out.writeByte(1); out.writeUTF("android/net/NavicFallbackTestUri")
			out.writeByte(7); out.writeShort(1)
			out.writeByte(1); out.writeUTF("android/net/Uri")
			out.writeByte(7); out.writeShort(3)
			out.writeByte(1); out.writeUTF("<init>")
			out.writeByte(1); out.writeUTF("()V")
			out.writeByte(12); out.writeShort(5); out.writeShort(6)
			out.writeByte(10); out.writeShort(4); out.writeShort(7)
			out.writeByte(1); out.writeUTF("Code")
			out.writeShort(0x0031)
			out.writeShort(2)
			out.writeShort(4)
			out.writeShort(0)
			out.writeShort(0)
			out.writeShort(1)
			out.writeShort(0x0001)
			out.writeShort(5)
			out.writeShort(6)
			out.writeShort(1)
			out.writeShort(9)
			out.writeInt(17)
			out.writeShort(1)
			out.writeShort(1)
			out.writeInt(5)
			out.writeByte(0x2A)
			out.writeByte(0xB7)
			out.writeShort(8)
			out.writeByte(0xB1)
			out.writeShort(0)
			out.writeShort(0)
			out.writeShort(0)
		}
		val lookup = MethodHandles.privateLookupIn(Uri::class.java, MethodHandles.lookup())
		val defineClass = MethodHandles.Lookup::class.java.getMethod("defineClass", ByteArray::class.java)
		val clazz = defineClass.invoke(lookup, baos.toByteArray()) as Class<*>
		return clazz.getDeclaredConstructor().newInstance() as Uri
	}

	@Test
	fun isPositionOutOfRangeErrorInspectsCauseAndSuppressedChainsSafely() {
		val direct = DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
		val wrappedHttp = HttpDataSource.InvalidResponseCodeException(
			416,
			"Range Not Satisfiable",
			direct,
			emptyMap(),
			DataSpec(createTestUri(), 5_000_000L, -1L),
			ByteArray(0)
		)
		val nestedIo = IOException("cache open failed", wrappedHttp)
		val playbackEx = PlaybackException(
			"range error",
			null,
			PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
		)
		val suppressedHolder = IOException("outer").apply { addSuppressed(direct) }
		val cyclicError = IOException("cycle")
		cyclicError.initCause(IOException("inner", cyclicError))

		assertTrue(NavicDataSource.isPositionOutOfRangeError(direct))
		assertTrue(NavicDataSource.isPositionOutOfRangeError(wrappedHttp))
		assertTrue(NavicDataSource.isPositionOutOfRangeError(nestedIo))
		assertTrue(NavicDataSource.isPositionOutOfRangeError(playbackEx))
		assertTrue(NavicDataSource.isPositionOutOfRangeError(suppressedHolder))
		assertFalse(NavicDataSource.isPositionOutOfRangeError(cyclicError))
		assertFalse(NavicDataSource.isPositionOutOfRangeError(DataSourceException(PlaybackException.ERROR_CODE_IO_UNSPECIFIED)))
		assertFalse(NavicDataSource.isPositionOutOfRangeError(IOException("plain network error")))
	}

	@Test
	fun openWithCorruptCacheRecoveryEvictsTruncatedMetadataBeforeOpening() {
		val removedKeys = mutableListOf<String>()
		var corruptLogged = false
		var openCalls = 0

		val length = NavicDataSource.openWithCorruptCacheRecovery(
			cacheKey = "v2/h/song-1|0|",
			requestedPosition = 5_000_000L,
			getCachedContentLength = { 1_048_576L },
			removeCacheResource = { removedKeys += it },
			openSource = {
				openCalls += 1
				25_000_000L
			},
			onCorruptMetadataDetected = { corruptLogged = true }
		)

		assertEquals(25_000_000L, length)
		assertEquals(listOf("v2/h/song-1|0|"), removedKeys)
		assertTrue(corruptLogged)
		assertEquals(1, openCalls)
	}

	@Test
	fun openWithCorruptCacheRecoveryEvictsAndRetriesOnceOnPositionOutOfRange() {
		val removedKeys = mutableListOf<String>()
		var retryLogged = false
		var attempts = 0

		val length = NavicDataSource.openWithCorruptCacheRecovery(
			cacheKey = "v2/h/song-2|0|",
			requestedPosition = 500_000L,
			getCachedContentLength = { -1L },
			removeCacheResource = { removedKeys += it },
			openSource = {
				attempts += 1
				if (attempts == 1) {
					throw IOException(
						"wrapped",
						DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
					)
				}
				19_500_000L
			},
			onOutOfRangeRetry = { retryLogged = true }
		)

		assertEquals(19_500_000L, length)
		assertEquals(listOf("v2/h/song-2|0|"), removedKeys)
		assertTrue(retryLogged)
		assertEquals(2, attempts)

		// Non-2008 errors must not evict or retry
		val nonRangeRemoved = mutableListOf<String>()
		var nonRangeAttempts = 0
		assertFailsWith<IOException> {
			NavicDataSource.openWithCorruptCacheRecovery(
				cacheKey = "v2/h/song-3|0|",
				requestedPosition = 500_000L,
				getCachedContentLength = { 10_000_000L },
				removeCacheResource = { nonRangeRemoved += it },
				openSource = {
					nonRangeAttempts += 1
					throw IOException("timeout")
				}
			)
		}
		assertTrue(nonRangeRemoved.isEmpty())
		assertEquals(1, nonRangeAttempts)
	}
}
