/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import paige.navic.playback.exoplayer.impl.cache.HttpContentRange
import paige.navic.playback.exoplayer.impl.cache.RangeAwareHttpDataSource
import paige.navic.playback.exoplayer.impl.cache.parseContentRange
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.lang.invoke.MethodHandles
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(UnstableApi::class)
class RangeAwareHttpDataSourceTest {

	private companion object {
		val testUri: Uri by lazy { createTestUri() }

		fun createTestUri(): Uri {
			val existing: Uri? = Uri.EMPTY
			if (existing != null) return existing
			val loaded = runCatching { Class.forName("android.net.NavicRangeTestUri") }.getOrNull()
			if (loaded != null) {
				return loaded.getDeclaredConstructor().newInstance() as Uri
			}
			val baos = ByteArrayOutputStream()
			DataOutputStream(baos).use { out ->
				out.writeInt(0xCAFEBABE.toInt())
				out.writeShort(0)
				out.writeShort(55)
				out.writeShort(10)
				out.writeByte(1); out.writeUTF("android/net/NavicRangeTestUri")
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
	}

	private data class OpenCall(
		val position: Long,
		val length: Long
	)

	private class FakeChunkedHttpDataSource(
		private val payload: ByteArray,
		private val maxChunkBytes: Int,
		private val use206WithContentRange: Boolean = true,
		private val overrideChunkHeaders: ((position: Long, chunkStart: Long, chunkEnd: Long, total: Long) -> Map<String, List<String>>)? = null,
		private val overrideResponseCode: ((callIndex: Int) -> Int)? = null,
		private val failOnCallIndex: Int? = null
	) : BaseDataSource(true), HttpDataSource {
		val openCalls = mutableListOf<OpenCall>()
		var openCount = 0
		var closeCount = 0
		var activeOpenCount = 0

		private var currentPos = 0
		private var currentEndExclusive = 0
		private var currentResponseCode = 200
		private var currentHeaders: Map<String, List<String>> = emptyMap()
		private var currentUri: Uri? = null

		override fun open(dataSpec: DataSpec): Long {
			val callIdx = openCount++
			failOnCallIndex?.let { target ->
				if (callIdx == target) {
					throw IOException("simulated open failure at call #$callIdx")
				}
			}
			openCalls += OpenCall(position = dataSpec.position, length = dataSpec.length)
			activeOpenCount += 1
			currentUri = dataSpec.uri

			val start = dataSpec.position.toInt().coerceIn(0, payload.size)
			val requestedEnd = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
				payload.size
			} else {
				minOf(payload.size.toLong(), dataSpec.position + dataSpec.length).toInt()
			}
			val cappedEnd = if (use206WithContentRange && maxChunkBytes > 0) {
				minOf(requestedEnd, start + maxChunkBytes)
			} else {
				requestedEnd
			}
			currentPos = start
			currentEndExclusive = cappedEnd

			val defaultCode = if (use206WithContentRange) 206 else 200
			currentResponseCode = overrideResponseCode?.invoke(callIdx) ?: defaultCode

			val chunkLen = (cappedEnd - start).coerceAtLeast(0)
			currentHeaders = if (use206WithContentRange && chunkLen > 0) {
				val chunkEndInclusive = (cappedEnd - 1).toLong()
				overrideChunkHeaders?.invoke(
					dataSpec.position,
					start.toLong(),
					chunkEndInclusive,
					payload.size.toLong()
				) ?: mapOf(
					"Content-Range" to listOf("bytes $start-$chunkEndInclusive/${payload.size}"),
					"Content-Length" to listOf(chunkLen.toString()),
					"X-Chunk-Index" to listOf(callIdx.toString())
				)
			} else {
				mapOf("Content-Length" to listOf(chunkLen.toString()))
			}
			return chunkLen.toLong()
		}

		override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
			if (length == 0) return 0
			if (currentPos >= currentEndExclusive) return C.RESULT_END_OF_INPUT
			val toCopy = minOf(length, currentEndExclusive - currentPos)
			payload.copyInto(buffer, destinationOffset = offset, startIndex = currentPos, endIndex = currentPos + toCopy)
			currentPos += toCopy
			return toCopy
		}

		override fun getUri(): Uri? = currentUri

		override fun getResponseCode(): Int = currentResponseCode

		override fun getResponseHeaders(): Map<String, List<String>> = currentHeaders

		override fun setRequestProperty(name: String, value: String) = Unit

		override fun clearRequestProperty(name: String) = Unit

		override fun clearAllRequestProperties() = Unit

		override fun close() {
			closeCount += 1
			if (activeOpenCount > 0) {
				activeOpenCount -= 1
			}
			currentHeaders = emptyMap()
			currentUri = null
		}
	}

	private fun readAllBytes(source: DataSource, spec: DataSpec, readStep: Int = 256): ByteArray {
		val openedLength = source.open(spec)
		val out = mutableListOf<Byte>()
		val buffer = ByteArray(readStep)
		try {
			while (true) {
				val read = source.read(buffer, 0, buffer.size)
				if (read == C.RESULT_END_OF_INPUT) break
				for (i in 0 until read) {
					out.add(buffer[i])
				}
			}
		} finally {
			source.close()
		}
		if (openedLength != C.LENGTH_UNSET.toLong()) {
			assertEquals(openedLength, out.size.toLong())
		}
		return out.toByteArray()
	}

	@Test
	fun parseContentRangeParsesValidHeadersAndRejectsMalformedOnes() {
		assertEquals(
			HttpContentRange(start = 0L, end = 1_048_575L, total = 10_485_760L),
			parseContentRange("bytes 0-1048575/10485760")
		)
		assertEquals(
			HttpContentRange(start = 0L, end = 0L, total = 1L),
			parseContentRange("bytes 0-0/1")
		)
		assertEquals(
			HttpContentRange(start = 100L, end = 199L, total = 500L),
			parseContentRange("  BYTES  100 - 199 / 500 ")
		)

		assertNull(parseContentRange(null))
		assertNull(parseContentRange(""))
		assertNull(parseContentRange("   "))
		assertNull(parseContentRange("bytes */500"))
		assertNull(parseContentRange("bytes 0-100/*"))
		assertNull(parseContentRange("bytes 200-100/500"))
		assertNull(parseContentRange("bytes 0-500/500"))
		assertNull(parseContentRange("items 0-10/100"))
	}

	@Test
	fun streamsUnboundedRequestAcrossMultipleChunked206ResponsesAndReturnsTrueTotalLength() {
		val payload = ByteArray(2_500) { idx -> (idx % 251).toByte() }
		val upstream = FakeChunkedHttpDataSource(payload = payload, maxChunkBytes = 1_000)
		val dataSource = RangeAwareHttpDataSource.Factory { upstream }.createDataSource()

		var initializingCount = 0
		var startedCount = 0
		var transferredTotal = 0L
		var endedCount = 0
		dataSource.addTransferListener(object : TransferListener {
			override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
				initializingCount += 1
			}

			override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
				startedCount += 1
			}

			override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
				transferredTotal += bytesTransferred
			}

			override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
				endedCount += 1
			}
		})

		val spec = DataSpec(testUri, 0L, C.LENGTH_UNSET.toLong())
		val openedLength = dataSource.open(spec)
		assertEquals(2_500L, openedLength)
		assertEquals(listOf("0"), dataSource.responseHeaders["X-Chunk-Index"])

		val collected = ByteArray(2_500)
		var offset = 0
		while (true) {
			val n = dataSource.read(collected, offset, 333)
			if (n == C.RESULT_END_OF_INPUT) break
			offset += n
		}
		assertEquals(2_500, offset)
		assertContentEquals(payload, collected)
		// Latest chunk headers remain accessible until close()
		assertEquals(listOf("2"), dataSource.responseHeaders["X-Chunk-Index"])

		dataSource.close()

		assertTrue(dataSource.responseHeaders.isEmpty())
		assertEquals(
			listOf(
				OpenCall(position = 0L, length = C.LENGTH_UNSET.toLong()),
				OpenCall(position = 1_000L, length = 1_500L),
				OpenCall(position = 2_000L, length = 500L)
			),
			upstream.openCalls
		)
		assertEquals(0, upstream.activeOpenCount)
		assertEquals(3, upstream.closeCount)
		assertEquals(1, initializingCount)
		assertEquals(1, startedCount)
		assertEquals(2_500L, transferredTotal)
		assertEquals(1, endedCount)
	}

	@Test
	fun streamsSeekAndBoundedRangesCorrectlyAcrossChunkBoundaries() {
		val payload = ByteArray(2_500) { idx -> ((idx * 7) % 256).toByte() }

		// 1. Bounded range spanning 2 chunks: [500, 1700)
		val upstream1 = FakeChunkedHttpDataSource(payload = payload, maxChunkBytes = 500)
		val source1 = RangeAwareHttpDataSource(upstream1)
		val actual1 = readAllBytes(source1, DataSpec(testUri, 500L, 1_200L), readStep = 400)
		assertContentEquals(payload.copyOfRange(500, 1_700), actual1)
		assertEquals(
			listOf(
				OpenCall(500L, 1_200L),
				OpenCall(1_000L, 700L),
				OpenCall(1_500L, 200L)
			),
			upstream1.openCalls
		)

		// 2. Bounded range exceeding document EOF: [1800, +5000) -> caps at remaining 700 bytes
		val upstream2 = FakeChunkedHttpDataSource(payload = payload, maxChunkBytes = 400)
		val source2 = RangeAwareHttpDataSource(upstream2)
		val actual2 = readAllBytes(source2, DataSpec(testUri, 1_800L, 5_000L), readStep = 512)
		assertContentEquals(payload.copyOfRange(1_800, 2_500), actual2)
		assertEquals(
			listOf(
				OpenCall(1_800L, 5_000L),
				OpenCall(2_200L, 300L)
			),
			upstream2.openCalls
		)

		// 3. Single-chunk bounded request fitting inside first chunk: [100, 350)
		val upstream3 = FakeChunkedHttpDataSource(payload = payload, maxChunkBytes = 1_000)
		val source3 = RangeAwareHttpDataSource(upstream3)
		val actual3 = readAllBytes(source3, DataSpec(testUri, 100L, 250L), readStep = 500)
		assertContentEquals(payload.copyOfRange(100, 350), actual3)
		assertEquals(1, upstream3.openCalls.size)
	}

	@Test
	fun passesThroughFull200AndFinal206ResponsesWithoutExtraRequests() {
		val payload = ByteArray(1_000) { idx -> (idx and 0xFF).toByte() }

		// Full 200 OK without Content-Range
		val upstream200 = FakeChunkedHttpDataSource(
			payload = payload,
			maxChunkBytes = 1_000,
			use206WithContentRange = false
		)
		val actual200 = readAllBytes(RangeAwareHttpDataSource(upstream200), DataSpec(testUri, 0L, C.LENGTH_UNSET.toLong()))
		assertContentEquals(payload, actual200)
		assertEquals(1, upstream200.openCalls.size)

		// Single 206 reaching document EOF (chunkEnd + 1 == total)
		val upstreamFull206 = FakeChunkedHttpDataSource(payload = payload, maxChunkBytes = 1_000)
		val actual206 = readAllBytes(RangeAwareHttpDataSource(upstreamFull206), DataSpec(testUri, 0L, C.LENGTH_UNSET.toLong()))
		assertContentEquals(payload, actual206)
		assertEquals(1, upstreamFull206.openCalls.size)
	}

	@Test
	fun handlesOpenAndContinuationErrorsAndCleansUpInClose() {
		val payload = ByteArray(2_000) { 42 }

		// 1. Initial open failure closes upstream cleanly and never triggers transferEnded
		val failFirstUpstream = FakeChunkedHttpDataSource(payload = payload, maxChunkBytes = 500, failOnCallIndex = 0)
		val failFirstSource = RangeAwareHttpDataSource(failFirstUpstream)
		var endedCount = 0
		failFirstSource.addTransferListener(object : TransferListener {
			override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
			override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
			override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) = Unit
			override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
				endedCount += 1
			}
		})
		assertFailsWith<IOException> {
			failFirstSource.open(DataSpec(testUri, 0L, C.LENGTH_UNSET.toLong()))
		}
		failFirstSource.close()
		assertEquals(0, failFirstUpstream.activeOpenCount)
		assertEquals(0, endedCount)

		// 2. Mismatched Content-Range start on chunk 2 throws IOException and close() cleans up
		val badChunk2Upstream = FakeChunkedHttpDataSource(
			payload = payload,
			maxChunkBytes = 500,
			overrideChunkHeaders = { pos, _, chunkEnd, total ->
				val reportedStart = if (pos == 0L) 0L else 0L
				mapOf("Content-Range" to listOf("bytes $reportedStart-$chunkEnd/$total"))
			}
		)
		val badChunk2Source = RangeAwareHttpDataSource(badChunk2Upstream)
		assertEquals(2_000L, badChunk2Source.open(DataSpec(testUri, 0L, C.LENGTH_UNSET.toLong())))
		val buf = ByteArray(500)
		assertEquals(500, badChunk2Source.read(buf, 0, 500))
		assertFailsWith<IOException> {
			badChunk2Source.read(buf, 0, 500)
		}
		badChunk2Source.close()
		assertEquals(0, badChunk2Upstream.activeOpenCount)
		assertTrue(badChunk2Source.responseHeaders.isEmpty())

		// 3. Unexpected 200 OK on continuation chunk throws IOException
		val status200Chunk2Upstream = FakeChunkedHttpDataSource(
			payload = payload,
			maxChunkBytes = 500,
			overrideResponseCode = { callIdx -> if (callIdx == 0) 206 else 200 }
		)
		val status200Chunk2Source = RangeAwareHttpDataSource(status200Chunk2Upstream)
		assertEquals(2_000L, status200Chunk2Source.open(DataSpec(testUri, 0L, C.LENGTH_UNSET.toLong())))
		assertEquals(500, status200Chunk2Source.read(buf, 0, 500))
		assertFailsWith<IOException> {
			status200Chunk2Source.read(buf, 0, 500)
		}
		status200Chunk2Source.close()
		assertEquals(0, status200Chunk2Upstream.activeOpenCount)

		// 4. Empty continuation chunk throws EOFException instead of returning premature -1
		val emptyChunk2Upstream = FakeChunkedHttpDataSource(
			payload = ByteArray(1_000) { 1 },
			maxChunkBytes = 500,
			overrideChunkHeaders = { pos, _, _, _ ->
				if (pos == 0L) {
					mapOf("Content-Range" to listOf("bytes 0-499/2000"))
				} else {
					mapOf("Content-Range" to listOf("bytes 500-999/2000"))
				}
			}
		)
		val emptyChunk2Source = RangeAwareHttpDataSource(emptyChunk2Upstream)
		assertEquals(2_000L, emptyChunk2Source.open(DataSpec(testUri, 0L, C.LENGTH_UNSET.toLong())))
		assertEquals(500, emptyChunk2Source.read(buf, 0, 500))
		assertEquals(500, emptyChunk2Source.read(buf, 0, 500))
		assertFailsWith<EOFException> {
			emptyChunk2Source.read(buf, 0, 500)
		}
		emptyChunk2Source.close()
		assertEquals(0, emptyChunk2Upstream.activeOpenCount)
	}
}
