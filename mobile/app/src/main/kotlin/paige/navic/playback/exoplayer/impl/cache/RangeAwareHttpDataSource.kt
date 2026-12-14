/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.playback.exoplayer.impl.cache

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import java.io.EOFException
import java.io.IOException

internal data class HttpContentRange(
	val start: Long,
	val end: Long,
	val total: Long
)

private val CONTENT_RANGE_REGEX =
	Regex("^\\s*bytes\\s+(\\d+)\\s*-\\s*(\\d+)\\s*/\\s*(\\d+)\\s*$", RegexOption.IGNORE_CASE)

internal fun parseContentRange(header: String?): HttpContentRange? {
	if (header.isNullOrBlank()) return null
	val match = CONTENT_RANGE_REGEX.matchEntire(header) ?: return null
	val start = match.groupValues[1].toLongOrNull() ?: return null
	val end = match.groupValues[2].toLongOrNull() ?: return null
	val total = match.groupValues[3].toLongOrNull() ?: return null
	if (start < 0L || end < start || total <= end) return null
	return HttpContentRange(start = start, end = end, total = total)
}

/**
 * Wraps an HTTP [DataSource] so servers that cap HTTP 206 responses to fixed-size chunks
 * (e.g., 1 MiB or 4 MiB) expose the true remaining document length on [open] and seamlessly
 * chain subsequent Range requests during [read] until the requested length or EOF is reached.
 */
@OptIn(UnstableApi::class)
class RangeAwareHttpDataSource(
	private val upstream: DataSource
) : BaseDataSource(true) {

	class Factory(
		private val upstreamFactory: DataSource.Factory
	) : DataSource.Factory {
		override fun createDataSource(): DataSource {
			return RangeAwareHttpDataSource(upstreamFactory.createDataSource())
		}
	}

	private var initialDataSpec: DataSpec? = null
	private var upstreamOpened = false
	private var isTransferStarted = false
	private var chunkedContinuation = false
	private var currentPosition = 0L
	private var bytesRemaining = C.LENGTH_UNSET.toLong()
	private var currentChunkBytesRead = 0L
	private var lastResponseHeaders: Map<String, List<String>> = emptyMap()

	override fun open(dataSpec: DataSpec): Long {
		if (upstreamOpened) {
			closeUpstreamQuietly()
		}
		transferInitializing(dataSpec)
		initialDataSpec = dataSpec
		currentPosition = dataSpec.position.coerceAtLeast(0L)
		bytesRemaining = C.LENGTH_UNSET.toLong()
		currentChunkBytesRead = 0L
		chunkedContinuation = false
		lastResponseHeaders = emptyMap()

		val upstreamLength = try {
			upstream.open(dataSpec)
		} catch (t: Throwable) {
			closeUpstreamQuietly()
			resetOpenState()
			throw t
		}
		upstreamOpened = true
		lastResponseHeaders = upstream.responseHeaders

		val isPartialResponse = if (upstream is HttpDataSource) {
			upstream.responseCode == 206
		} else {
			true
		}
		val contentRange = if (isPartialResponse) {
			parseContentRange(findHeaderValue(lastResponseHeaders, "Content-Range"))
		} else {
			null
		}

		val resolvedLength = if (
			contentRange != null &&
			contentRange.start == dataSpec.position &&
			contentRange.end + 1L < contentRange.total &&
			callerWantsBeyondChunk(dataSpec, contentRange.end)
		) {
			val remainingTotal = (contentRange.total - dataSpec.position).coerceAtLeast(0L)
			val targetLength = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
				remainingTotal
			} else {
				minOf(dataSpec.length, remainingTotal)
			}
			val currentChunkBytes = contentRange.end - dataSpec.position + 1L
			chunkedContinuation = targetLength > currentChunkBytes
			bytesRemaining = targetLength
			targetLength
		} else {
			val boundedLength = when {
				dataSpec.length == C.LENGTH_UNSET.toLong() -> upstreamLength
				upstreamLength == C.LENGTH_UNSET.toLong() -> dataSpec.length
				else -> minOf(dataSpec.length, upstreamLength)
			}
			bytesRemaining = boundedLength
			boundedLength
		}

		transferStarted(dataSpec)
		isTransferStarted = true
		return resolvedLength
	}

	override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
		if (length == 0) return 0
		if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

		while (true) {
			val maxRead = if (bytesRemaining > 0L) {
				minOf(length.toLong(), bytesRemaining).toInt()
			} else {
				length
			}
			val bytesRead = upstream.read(buffer, offset, maxRead)
			if (bytesRead != C.RESULT_END_OF_INPUT) {
				if (bytesRead > 0) {
					currentPosition += bytesRead
					currentChunkBytesRead += bytesRead
					if (bytesRemaining > 0L) {
						bytesRemaining -= bytesRead
					}
					bytesTransferred(bytesRead)
				}
				return bytesRead
			}

			if (!chunkedContinuation || bytesRemaining == 0L) {
				return C.RESULT_END_OF_INPUT
			}
			if (currentChunkBytesRead == 0L) {
				throw EOFException(
					"Unexpected EOF at position $currentPosition with $bytesRemaining bytes remaining"
				)
			}
			openNextChunk()
		}
	}

	override fun getUri(): Uri? {
		return upstream.uri ?: initialDataSpec?.uri
	}

	override fun getResponseHeaders(): Map<String, List<String>> {
		if (!upstreamOpened) return emptyMap()
		val liveHeaders = upstream.responseHeaders
		return liveHeaders.takeIf { it.isNotEmpty() } ?: lastResponseHeaders
	}

	override fun close() {
		try {
			if (upstreamOpened) {
				upstreamOpened = false
				upstream.close()
			}
		} finally {
			resetOpenState()
			if (isTransferStarted) {
				isTransferStarted = false
				transferEnded()
			}
		}
	}

	private fun openNextChunk() {
		val baseSpec = initialDataSpec ?: throw IOException("DataSource is not open")
		try {
			if (upstreamOpened) {
				upstream.close()
			}
		} finally {
			upstreamOpened = false
		}
		currentChunkBytesRead = 0L

		val nextLength = if (bytesRemaining > 0L) {
			bytesRemaining
		} else {
			C.LENGTH_UNSET.toLong()
		}
		val nextSpec = baseSpec.buildUpon()
			.setPosition(currentPosition)
			.setLength(nextLength)
			.build()

		val chunkLength = try {
			upstream.open(nextSpec)
		} catch (t: Throwable) {
			closeUpstreamQuietly()
			throw t
		}
		upstreamOpened = true

		val headers = upstream.responseHeaders
		if (headers.isNotEmpty()) {
			lastResponseHeaders = headers
		}

		if (upstream is HttpDataSource && upstream.responseCode != 206 && currentPosition > 0L) {
			closeUpstreamQuietly()
			throw IOException(
				"Expected HTTP 206 for range continuation at position $currentPosition, got ${upstream.responseCode}"
			)
		}
		val nextRange = parseContentRange(findHeaderValue(headers, "Content-Range"))
		if (nextRange != null && nextRange.start != currentPosition) {
			closeUpstreamQuietly()
			throw IOException(
				"Unexpected Content-Range start ${nextRange.start} for requested position $currentPosition"
			)
		}
		if (chunkLength == 0L && bytesRemaining > 0L) {
			closeUpstreamQuietly()
			throw EOFException(
				"Empty range chunk returned at position $currentPosition with $bytesRemaining bytes remaining"
			)
		}
	}

	private fun callerWantsBeyondChunk(dataSpec: DataSpec, chunkEnd: Long): Boolean {
		if (dataSpec.length == C.LENGTH_UNSET.toLong()) return true
		val chunkBytesAvailable = chunkEnd - dataSpec.position + 1L
		return dataSpec.length > chunkBytesAvailable
	}

	private fun findHeaderValue(headers: Map<String, List<String>>, headerName: String): String? {
		for ((key, values) in headers) {
			if (key.equals(headerName, ignoreCase = true)) {
				val value = values.lastOrNull { it.isNotBlank() }
				if (value != null) return value
			}
		}
		return null
	}

	private fun closeUpstreamQuietly() {
		if (!upstreamOpened) return
		upstreamOpened = false
		runCatching { upstream.close() }
	}

	private fun resetOpenState() {
		initialDataSpec = null
		lastResponseHeaders = emptyMap()
		chunkedContinuation = false
		currentPosition = 0L
		bytesRemaining = C.LENGTH_UNSET.toLong()
		currentChunkBytesRead = 0L
	}
}
