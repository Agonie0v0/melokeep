/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.StreamMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import paige.navic.domain.model.DomainReplayGain
import paige.navic.domain.model.settings.ReplayGainMode
import paige.navic.playback.exoplayer.ExoStateHolder
import paige.navic.playback.exoplayer.impl.playback.ExoAudioGainProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(UnstableApi::class)
class ExoAudioGainProcessorTest {

	private val pcm16Format = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT)

	private fun pcm16Buffer(vararg samples: Short): ByteBuffer {
		val buffer = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
		samples.forEach { buffer.putShort(it) }
		buffer.flip()
		return buffer
	}

	private fun readPcm16(buffer: ByteBuffer): ShortArray {
		val duplicate = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
		val out = ShortArray(duplicate.remaining() / 2)
		for (i in out.indices) {
			out[i] = duplicate.short
		}
		buffer.position(buffer.limit())
		return out
	}

	@Test
	fun inactiveByDefaultAndPassesThroughAtUnityGain() {
		val processor = ExoAudioGainProcessor()
		val configured = processor.configure(pcm16Format)

		assertEquals(AudioProcessor.AudioFormat.NOT_SET, configured)
		assertFalse(processor.isActive())

		processor.flush(StreamMetadata.DEFAULT)
		val input = pcm16Buffer(1_000, -2_000, 12_345, -12_345)
		processor.queueInput(input)

		val output = readPcm16(processor.output)
		assertEquals(listOf<Short>(1_000, -2_000, 12_345, -12_345), output.toList())
	}

	@Test
	fun appliesPcm16GainAndClampsOverflow() {
		val processor = ExoAudioGainProcessor()
		processor.ampValue = -6f

		val configured = processor.configure(pcm16Format)
		assertEquals(pcm16Format, configured)
		assertTrue(processor.isActive())

		processor.flush(StreamMetadata.DEFAULT)
		processor.queueInput(pcm16Buffer(10_000, -10_000))
		val attenuated = readPcm16(processor.output)
		// -6 dB ≈ 0.501187 linear -> ±5011
		assertTrue(abs(attenuated[0] - 5_011) <= 2, "expected ~5011, got ${attenuated[0]}")
		assertTrue(abs(attenuated[1] + 5_011) <= 2, "expected ~-5011, got ${attenuated[1]}")

		// +12 dB (~3.98x) must clamp cleanly to Short bounds
		processor.ampValue = 12f
		processor.queueInput(pcm16Buffer(20_000, -20_000))
		val boosted = readPcm16(processor.output)
		assertEquals(Short.MAX_VALUE, boosted[0])
		assertEquals(Short.MIN_VALUE, boosted[1])
	}

	@Test
	fun appliesReplayGainMetadataAndPreampRules() {
		val processor = ExoAudioGainProcessor()
		processor.rgAmpValue = 2f
		processor.ampValue = -3f
		processor.configure(pcm16Format)
		processor.flush(StreamMetadata.DEFAULT)

		// ReplayGain inactive -> uses ampValue (-3 dB ≈ 0.7079)
		processor.queueInput(pcm16Buffer(10_000))
		val noRg = readPcm16(processor.output)[0]
		assertTrue(abs(noRg - 7_079) <= 2, "expected ~7079, got $noRg")

		// ReplayGain active with Track gain (-8 dB) + rgAmpValue (+2 dB) = -6 dB (≈ 0.5012)
		val metadata = DomainReplayGain(
			albumGain = -2f,
			albumPeak = 1.0f,
			trackGain = -8f,
			trackPeak = 1.0f,
			baseGain = null,
			fallbackGain = null
		)
		processor.setReplayGainMetadata(metadata)
		processor.applyGainMode(ReplayGainMode.Track)
		processor.queueInput(pcm16Buffer(10_000))
		val trackRg = readPcm16(processor.output)[0]
		assertTrue(abs(trackRg - 5_011) <= 2, "expected ~5011, got $trackRg")

		// Switch to Album mode: -2 dB + 2 dB = 0 dB (unity passthrough, isActive == false)
		processor.applyGainMode(ReplayGainMode.Album)
		assertFalse(processor.isActive())
		processor.queueInput(pcm16Buffer(10_000))
		assertEquals(10_000.toShort(), readPcm16(processor.output)[0])

		// Turn ReplayGain Off -> reverts to ampValue (-3 dB)
		processor.applyGainMode(ReplayGainMode.Off)
		assertTrue(processor.isActive())
		processor.queueInput(pcm16Buffer(10_000))
		val offRg = readPcm16(processor.output)[0]
		assertTrue(abs(offRg - 7_079) <= 2, "expected ~7079, got $offRg")
	}

	@Test
	fun rejectsUnsupportedAudioFormat() {
		val processor = ExoAudioGainProcessor()
		val unsupported = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_8BIT)
		assertFailsWith<AudioProcessor.UnhandledAudioFormatException> {
			processor.configure(unsupported)
		}
	}

	@Test
	fun mutatingGainAfterQueueEndOfStreamNeverResetsIsEnded() {
		val processor = ExoAudioGainProcessor()
		processor.ampValue = -6f
		processor.configure(pcm16Format)
		processor.flush(StreamMetadata.DEFAULT)

		// Scenario A: pending output exists when queueEndOfStream() is called, then main thread updates gain
		processor.queueInput(pcm16Buffer(8_000, -8_000))
		processor.queueEndOfStream()

		val metadata = DomainReplayGain(
			albumGain = -4f,
			albumPeak = 1f,
			trackGain = -5.5f,
			trackPeak = 1f,
			baseGain = null,
			fallbackGain = null
		)
		processor.rgAmpValue = 1.5f
		processor.ampValue = -2.0f
		processor.setReplayGainMetadata(metadata)
		processor.applyGainMode(ReplayGainMode.Track)

		// Pending tail samples must NOT have been wiped by an illegal flush()
		val tail = readPcm16(processor.output)
		assertEquals(2, tail.size)
		assertTrue(abs(tail[0] - 4_009) <= 2, "expected preserved tail ~4009, got ${tail[0]}")
		assertTrue(processor.isEnded(), "processor must report isEnded() == true once tail is drained")

		// Scenario B: already drained & isEnded() == true, then every mutator is called again
		processor.rgAmpValue = 3.0f
		assertTrue(processor.isEnded(), "rgAmpValue setter must not reset isEnded()")

		processor.ampValue = 4.0f
		assertTrue(processor.isEnded(), "ampValue setter must not reset isEnded()")

		processor.applyGainMode(ReplayGainMode.Album)
		assertTrue(processor.isEnded(), "applyGainMode(Album) must not reset isEnded()")

		processor.setReplayGainMetadata(null)
		assertTrue(processor.isEnded(), "setReplayGainMetadata(null) must not reset isEnded()")

		processor.resetGain()
		assertTrue(processor.isEnded(), "resetGain() must not reset isEnded()")

		processor.applyGainMode(ReplayGainMode.Off)
		assertTrue(processor.isEnded(), "applyGainMode(Off) must not reset isEnded()")
	}

	@Test
	fun concurrentMainThreadGainUpdatesDoNotBreakEndOfStreamAcrossGaplessTransitions() {
		val processor = ExoAudioGainProcessor()
		processor.ampValue = -4f
		processor.configure(pcm16Format)
		processor.flush(StreamMetadata.DEFAULT)

		val metadataA = DomainReplayGain(-3f, 1f, -5f, 1f, null, null)
		val metadataB = DomainReplayGain(-7f, 1f, -1.5f, 1f, null, null)

		val stopWriter = AtomicBoolean(false)
		val failure = AtomicReference<Throwable?>(null)
		val started = CountDownLatch(1)
		val executor = Executors.newSingleThreadExecutor()

		try {
			val writerFuture = executor.submit {
				started.countDown()
				var step = 0
				try {
					while (!stopWriter.get()) {
						when (step % 5) {
							0 -> {
								processor.setReplayGainMetadata(metadataA)
								processor.applyGainMode(ReplayGainMode.Track)
							}
							1 -> processor.rgAmpValue = ((step % 7) - 3).toFloat()
							2 -> processor.ampValue = ((step % 9) - 4).toFloat()
							3 -> {
								processor.setReplayGainMetadata(metadataB)
								processor.applyGainMode(ReplayGainMode.Album)
							}
							else -> processor.resetGain()
						}
						step++
					}
				} catch (t: Throwable) {
					failure.compareAndSet(null, t)
				}
			}

			assertTrue(started.await(5, TimeUnit.SECONDS))

			// Simulate 200 gapless track transitions on the audio rendering thread
			repeat(200) {
				processor.queueInput(pcm16Buffer(4_000, -4_000, 12_000, -12_000))
				processor.queueEndOfStream()

				val out = readPcm16(processor.output)
				assertEquals(4, out.size, "output buffer must not be cleared before drain")
				assertTrue(processor.isEnded(), "isEnded() must stay true after drain during concurrent gain updates")

				// Only the audio thread calls flush() when starting the next track
				processor.flush(StreamMetadata.DEFAULT)
				assertFalse(processor.isEnded())
			}

			stopWriter.set(true)
			writerFuture.get(5, TimeUnit.SECONDS)
			failure.get()?.let { throw it }
		} finally {
			stopWriter.set(true)
			executor.shutdownNow()
		}
	}

	@Test
	fun buildPreloadConfigurationAlignsWithGaplessPlaybackSetting() {
		val enabledConfig = ExoStateHolder.buildPreloadConfiguration(gaplessPlayback = true)
		assertEquals(5_000_000L, enabledConfig.targetPreloadDurationUs)

		val disabledConfig = ExoStateHolder.buildPreloadConfiguration(gaplessPlayback = false)
		assertEquals(ExoPlayer.PreloadConfiguration.DEFAULT, disabledConfig)
		assertEquals(C.TIME_UNSET, disabledConfig.targetPreloadDurationUs)
	}
}
