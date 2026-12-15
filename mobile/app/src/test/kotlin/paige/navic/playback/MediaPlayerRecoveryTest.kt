/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.playback

import androidx.media3.common.Player
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaPlayerRecoveryTest {

	@Test
	fun isPlayerPausedTreatsStateIdleAndStateEndedAsPaused() {
		assertTrue(PlaybackRecoveryPolicy.isPlayerPaused(playWhenReady = true, playbackState = Player.STATE_IDLE))
		assertTrue(PlaybackRecoveryPolicy.isPlayerPaused(playWhenReady = true, playbackState = Player.STATE_ENDED))
		assertTrue(PlaybackRecoveryPolicy.isPlayerPaused(playWhenReady = false, playbackState = Player.STATE_READY))
		assertTrue(PlaybackRecoveryPolicy.isPlayerPaused(playWhenReady = false, playbackState = Player.STATE_BUFFERING))

		assertFalse(PlaybackRecoveryPolicy.isPlayerPaused(playWhenReady = true, playbackState = Player.STATE_READY))
		assertFalse(PlaybackRecoveryPolicy.isPlayerPaused(playWhenReady = true, playbackState = Player.STATE_BUFFERING))
	}

	@Test
	fun playbackErrorRetriesOnceThenSkipsUpToLimitAndResetsOnSuccess() {
		var state = PlaybackRecoveryState()

		// Track 1: first error -> retry once
		val track1First = PlaybackRecoveryPolicy.onPlaybackError(
			state = state,
			mediaId = "song-1",
			hasNextTrack = true
		)
		assertEquals(
			PlaybackRecoveryAction.RetryCurrentTrack(PlaybackRecoveryPolicy.RETRY_DELAY_MS),
			track1First.action
		)
		assertEquals("song-1", track1First.nextState.lastFailedMediaId)
		assertEquals(1, track1First.nextState.sameTrackRetryCount)
		assertEquals(0, track1First.nextState.consecutiveAutoSkipCount)
		state = track1First.nextState

		// Track 1: second error -> auto skip #1
		val track1Second = PlaybackRecoveryPolicy.onPlaybackError(
			state = state,
			mediaId = "song-1",
			hasNextTrack = true
		)
		assertEquals(PlaybackRecoveryAction.SkipToNextTrack, track1Second.action)
		assertNull(track1Second.nextState.lastFailedMediaId)
		assertEquals(0, track1Second.nextState.sameTrackRetryCount)
		assertEquals(1, track1Second.nextState.consecutiveAutoSkipCount)
		state = track1Second.nextState

		// Track 2: first error retries, second error -> auto skip #2
		state = PlaybackRecoveryPolicy.onPlaybackError(state, "song-2", hasNextTrack = true).let {
			assertEquals(
				PlaybackRecoveryAction.RetryCurrentTrack(PlaybackRecoveryPolicy.RETRY_DELAY_MS),
				it.action
			)
			it.nextState
		}
		state = PlaybackRecoveryPolicy.onPlaybackError(state, "song-2", hasNextTrack = true).let {
			assertEquals(PlaybackRecoveryAction.SkipToNextTrack, it.action)
			assertEquals(2, it.nextState.consecutiveAutoSkipCount)
			it.nextState
		}

		// Track 3: first error retries, second error -> auto skip #3 (reaches cap)
		state = PlaybackRecoveryPolicy.onPlaybackError(state, "song-3", hasNextTrack = true).let {
			assertEquals(
				PlaybackRecoveryAction.RetryCurrentTrack(PlaybackRecoveryPolicy.RETRY_DELAY_MS),
				it.action
			)
			it.nextState
		}
		state = PlaybackRecoveryPolicy.onPlaybackError(state, "song-3", hasNextTrack = true).let {
			assertEquals(PlaybackRecoveryAction.SkipToNextTrack, it.action)
			assertEquals(3, it.nextState.consecutiveAutoSkipCount)
			it.nextState
		}

		// Track 4: first error still gets 1 retry, second error hits skip limit -> stop
		state = PlaybackRecoveryPolicy.onPlaybackError(state, "song-4", hasNextTrack = true).let {
			assertEquals(
				PlaybackRecoveryAction.RetryCurrentTrack(PlaybackRecoveryPolicy.RETRY_DELAY_MS),
				it.action
			)
			it.nextState
		}
		val track4Second = PlaybackRecoveryPolicy.onPlaybackError(state, "song-4", hasNextTrack = true)
		assertEquals(PlaybackRecoveryAction.StopWithError(reachedSkipLimit = true), track4Second.action)

		// Recovery success resets all counters
		val resetState = PlaybackRecoveryPolicy.onPlaybackSuccess()
		assertEquals(PlaybackRecoveryState(), resetState)

		val afterResetFirst = PlaybackRecoveryPolicy.onPlaybackError(resetState, "song-5", hasNextTrack = true)
		assertEquals(
			PlaybackRecoveryAction.RetryCurrentTrack(PlaybackRecoveryPolicy.RETRY_DELAY_MS),
			afterResetFirst.action
		)
		val afterResetSecond = PlaybackRecoveryPolicy.onPlaybackError(
			afterResetFirst.nextState,
			"song-5",
			hasNextTrack = true
		)
		assertEquals(PlaybackRecoveryAction.SkipToNextTrack, afterResetSecond.action)
		assertEquals(1, afterResetSecond.nextState.consecutiveAutoSkipCount)
	}

	@Test
	fun playbackErrorAtQueueEndRetriesOnceThenStopsWithoutSkipLimitFlag() {
		val first = PlaybackRecoveryPolicy.onPlaybackError(
			state = PlaybackRecoveryState(),
			mediaId = "last-song",
			hasNextTrack = false
		)
		assertEquals(
			PlaybackRecoveryAction.RetryCurrentTrack(PlaybackRecoveryPolicy.RETRY_DELAY_MS),
			first.action
		)

		val second = PlaybackRecoveryPolicy.onPlaybackError(
			state = first.nextState,
			mediaId = "last-song",
			hasNextTrack = false
		)
		assertEquals(PlaybackRecoveryAction.StopWithError(reachedSkipLimit = false), second.action)
	}

	@Test
	fun playbackErrorWhilePausedDoesNotAutoRecoverOrMutateCounters() {
		val initial = PlaybackRecoveryState(
			lastFailedMediaId = "song-prev",
			sameTrackRetryCount = 1,
			consecutiveAutoSkipCount = 2
		)
		val decision = PlaybackRecoveryPolicy.onPlaybackError(
			state = initial,
			mediaId = "song-paused",
			hasNextTrack = true,
			playWhenReady = false
		)
		assertEquals(PlaybackRecoveryAction.IdleNoAutoRecover, decision.action)
		assertEquals(initial, decision.nextState)
	}

	@Test
	fun playbackErrorWithNullMediaIdStillCapsSameTrackRetries() {
		val first = PlaybackRecoveryPolicy.onPlaybackError(
			state = PlaybackRecoveryState(),
			mediaId = null,
			hasNextTrack = false
		)
		assertTrue(first.action is PlaybackRecoveryAction.RetryCurrentTrack)

		val second = PlaybackRecoveryPolicy.onPlaybackError(
			state = first.nextState,
			mediaId = null,
			hasNextTrack = false
		)
		assertEquals(PlaybackRecoveryAction.StopWithError(reachedSkipLimit = false), second.action)
	}

	@Test
	fun needsPrepareAndAutoPlayAfterSkipCoverIdleEndedAndErrorRecovery() {
		assertTrue(PlaybackRecoveryPolicy.needsPrepare(Player.STATE_IDLE, hasPlayerError = false))
		assertTrue(PlaybackRecoveryPolicy.needsPrepare(Player.STATE_ENDED, hasPlayerError = false))
		assertTrue(PlaybackRecoveryPolicy.needsPrepare(Player.STATE_READY, hasPlayerError = true))
		assertFalse(PlaybackRecoveryPolicy.needsPrepare(Player.STATE_READY, hasPlayerError = false))
		assertFalse(PlaybackRecoveryPolicy.needsPrepare(Player.STATE_BUFFERING, hasPlayerError = false))

		// Stopped on error / IDLE / ENDED should auto-play after skipping
		assertTrue(
			PlaybackRecoveryPolicy.shouldAutoPlayAfterSkip(
				playWhenReady = false,
				isPlaying = false,
				playbackState = Player.STATE_IDLE,
				hasPlayerError = true
			)
		)
		assertTrue(
			PlaybackRecoveryPolicy.shouldAutoPlayAfterSkip(
				playWhenReady = false,
				isPlaying = false,
				playbackState = Player.STATE_ENDED,
				hasPlayerError = false
			)
		)
		assertTrue(
			PlaybackRecoveryPolicy.shouldAutoPlayAfterSkip(
				playWhenReady = true,
				isPlaying = true,
				playbackState = Player.STATE_READY,
				hasPlayerError = false
			)
		)
		// Deliberate pause in READY state stays paused when skipping
		assertFalse(
			PlaybackRecoveryPolicy.shouldAutoPlayAfterSkip(
				playWhenReady = false,
				isPlaying = false,
				playbackState = Player.STATE_READY,
				hasPlayerError = false
			)
		)
	}

	@Test
	fun resolveNextTrackActionHandlesDirectNextFallbackShuffleAndWrapAround() {
		// 1. Player reports next media item directly
		assertEquals(
			NextTrackAction.SeekToNextMediaItem,
			PlaybackRecoveryPolicy.resolveNextTrackAction(
				hasNextMediaItem = true,
				mediaItemCount = 3,
				playbackState = Player.STATE_READY,
				hasPlayerError = false,
				activeIndex = 0,
				activeQueueSize = 3,
				isShuffled = false,
				shuffleOrder = emptyList()
			)
		)

		// 2. Player desynced (hasNextMediaItem == false) in normal order, UI queue still has next
		assertEquals(
			NextTrackAction.SeekToIndex(2),
			PlaybackRecoveryPolicy.resolveNextTrackAction(
				hasNextMediaItem = false,
				mediaItemCount = 4,
				playbackState = Player.STATE_ENDED,
				hasPlayerError = false,
				activeIndex = 1,
				activeQueueSize = 4,
				isShuffled = false,
				shuffleOrder = emptyList()
			)
		)

		// 3. Player desynced in shuffle mode: shuffleOrder=[2, 0, 3, 1], currently at activeIndex=0 (normal 2) -> next is normal 0
		assertEquals(
			NextTrackAction.SeekToIndex(0),
			PlaybackRecoveryPolicy.resolveNextTrackAction(
				hasNextMediaItem = false,
				mediaItemCount = 4,
				playbackState = Player.STATE_IDLE,
				hasPlayerError = true,
				activeIndex = 0,
				activeQueueSize = 4,
				isShuffled = true,
				shuffleOrder = listOf(2, 0, 3, 1)
			)
		)

		// 4. At queue end in shuffle mode -> wrap around to shuffleOrder.first()
		assertEquals(
			NextTrackAction.SeekToIndex(2),
			PlaybackRecoveryPolicy.resolveNextTrackAction(
				hasNextMediaItem = false,
				mediaItemCount = 4,
				playbackState = Player.STATE_ENDED,
				hasPlayerError = false,
				activeIndex = 3,
				activeQueueSize = 4,
				isShuffled = true,
				shuffleOrder = listOf(2, 0, 3, 1)
			)
		)

		// 5. At queue end in normal order -> wrap around to 0
		assertEquals(
			NextTrackAction.SeekToIndex(0),
			PlaybackRecoveryPolicy.resolveNextTrackAction(
				hasNextMediaItem = false,
				mediaItemCount = 3,
				playbackState = Player.STATE_ENDED,
				hasPlayerError = false,
				activeIndex = 2,
				activeQueueSize = 3,
				isShuffled = false,
				shuffleOrder = emptyList()
			)
		)

		// 6. Single-track queue in STATE_ENDED or STATE_IDLE restarts at index 0
		assertEquals(
			NextTrackAction.SeekToIndex(0),
			PlaybackRecoveryPolicy.resolveNextTrackAction(
				hasNextMediaItem = false,
				mediaItemCount = 1,
				playbackState = Player.STATE_ENDED,
				hasPlayerError = false,
				activeIndex = 0,
				activeQueueSize = 1,
				isShuffled = false,
				shuffleOrder = emptyList()
			)
		)
		assertEquals(
			NextTrackAction.SeekToIndex(0),
			PlaybackRecoveryPolicy.resolveNextTrackAction(
				hasNextMediaItem = false,
				mediaItemCount = 1,
				playbackState = Player.STATE_IDLE,
				hasPlayerError = true,
				activeIndex = 0,
				activeQueueSize = 1,
				isShuffled = false,
				shuffleOrder = emptyList()
			)
		)

		// 7. Single-track queue healthy in STATE_READY -> NoOp
		assertEquals(
			NextTrackAction.NoOp,
			PlaybackRecoveryPolicy.resolveNextTrackAction(
				hasNextMediaItem = false,
				mediaItemCount = 1,
				playbackState = Player.STATE_READY,
				hasPlayerError = false,
				activeIndex = 0,
				activeQueueSize = 1,
				isShuffled = false,
				shuffleOrder = emptyList()
			)
		)
	}

	@Test
	fun resolveAutoSkipTargetNeverWrapsAroundAtEndOfQueue() {
		assertEquals(
			NextTrackAction.NoOp,
			PlaybackRecoveryPolicy.resolveAutoSkipTarget(
				hasNextMediaItem = false,
				mediaItemCount = 3,
				activeIndex = 2,
				activeQueueSize = 3,
				isShuffled = false,
				shuffleOrder = emptyList()
			)
		)
		assertEquals(
			NextTrackAction.SeekToIndex(3),
			PlaybackRecoveryPolicy.resolveAutoSkipTarget(
				hasNextMediaItem = false,
				mediaItemCount = 4,
				activeIndex = 1,
				activeQueueSize = 4,
				isShuffled = true,
				shuffleOrder = listOf(2, 0, 3, 1)
			)
		)
	}

	@Test
	fun resolvePreviousTrackActionSupportsDesyncFallbackAndRestartThreshold() {
		assertEquals(
			PreviousTrackAction.SeekToPreviousMediaItem,
			PlaybackRecoveryPolicy.resolvePreviousTrackAction(
				hasPreviousMediaItem = true,
				currentPositionMs = 500L,
				mediaItemCount = 3,
				activeIndex = 1,
				isShuffled = false,
				shuffleOrder = emptyList()
			)
		)
		assertEquals(
			PreviousTrackAction.SeekToIndex(2),
			PlaybackRecoveryPolicy.resolvePreviousTrackAction(
				hasPreviousMediaItem = false,
				currentPositionMs = 0L,
				mediaItemCount = 3,
				activeIndex = 1,
				isShuffled = true,
				shuffleOrder = listOf(2, 0, 1)
			)
		)
		assertEquals(
			PreviousTrackAction.RestartCurrentTrack,
			PlaybackRecoveryPolicy.resolvePreviousTrackAction(
				hasPreviousMediaItem = true,
				currentPositionMs = 5_000L,
				mediaItemCount = 3,
				activeIndex = 1,
				isShuffled = false,
				shuffleOrder = emptyList()
			)
		)
	}

	@Test
	fun reconnectDelayUsesBoundedBackoff() {
		assertEquals(500L, PlaybackRecoveryPolicy.reconnectDelayMs(1))
		assertEquals(1_000L, PlaybackRecoveryPolicy.reconnectDelayMs(2))
		assertEquals(2_000L, PlaybackRecoveryPolicy.reconnectDelayMs(3))
		assertEquals(5_000L, PlaybackRecoveryPolicy.reconnectDelayMs(4))
		assertEquals(5_000L, PlaybackRecoveryPolicy.reconnectDelayMs(10))
	}

	private class FakeConnectFuture(var done: Boolean = false)

	@Test
	fun connectionGateAsyncCompletionSucceedsAndClearsInFlightState() {
		val gate = ControllerConnectionGate<FakeConnectFuture>()
		val future = FakeConnectFuture(done = false)

		assertFalse(gate.hasInFlightConnect { it.done })
		gate.beginConnect(future)
		assertTrue(gate.hasInFlightConnect { it.done })
		assertEquals(future, gate.activeFuture)
		assertEquals(future, gate.connectingFuture)

		future.done = true
		assertTrue(gate.completeConnect(future))
		assertNull(gate.connectingFuture)
		assertEquals(future, gate.activeFuture)
		assertFalse(gate.hasInFlightConnect { it.done })
	}

	@Test
	fun connectionGateStaleFutureAfterClearAndReconnectDoesNotClobberNewConnection() {
		val gate = ControllerConnectionGate<FakeConnectFuture>()
		val staleFuture = FakeConnectFuture(done = false)
		val freshFuture = FakeConnectFuture(done = false)

		gate.beginConnect(staleFuture)
		gate.clearCurrent()
		assertNull(gate.activeFuture)
		assertNull(gate.connectingFuture)
		assertFalse(gate.hasInFlightConnect { it.done })

		gate.beginConnect(freshFuture)
		assertTrue(gate.hasInFlightConnect { it.done })

		staleFuture.done = true
		assertFalse(gate.completeConnect(staleFuture))
		assertEquals(freshFuture, gate.connectingFuture)
		assertEquals(freshFuture, gate.activeFuture)
		assertTrue(gate.hasInFlightConnect { it.done })

		freshFuture.done = true
		assertTrue(gate.completeConnect(freshFuture))
		assertNull(gate.connectingFuture)
		assertEquals(freshFuture, gate.activeFuture)
	}

	@Test
	fun connectionGateFailedConnectClearsInFlightAndAllowsImmediateRetry() {
		val gate = ControllerConnectionGate<FakeConnectFuture>()
		val failedFuture = FakeConnectFuture(done = true)

		gate.beginConnect(failedFuture)
		assertTrue(gate.completeConnect(failedFuture))
		gate.failConnect(failedFuture)

		assertNull(gate.connectingFuture)
		assertNull(gate.activeFuture)
		assertFalse(gate.hasInFlightConnect { it.done })

		val retryFuture = FakeConnectFuture(done = false)
		gate.beginConnect(retryFuture)
		assertTrue(gate.hasInFlightConnect { it.done })
		assertEquals(retryFuture, gate.activeFuture)
	}

	@Test
	fun connectionGateDoneUnnotifiedFutureDoesNotBlockNewConnectAttempt() {
		val gate = ControllerConnectionGate<FakeConnectFuture>()
		val abandonedFuture = FakeConnectFuture(done = false)

		gate.beginConnect(abandonedFuture)
		assertTrue(gate.hasInFlightConnect { it.done })

		abandonedFuture.done = true
		assertFalse(gate.hasInFlightConnect { it.done })
		assertNull(gate.connectingFuture)

		val newFuture = FakeConnectFuture(done = false)
		gate.beginConnect(newFuture)
		assertFalse(gate.completeConnect(abandonedFuture))
		assertEquals(newFuture, gate.connectingFuture)
		assertEquals(newFuture, gate.activeFuture)
	}

	@Test
	fun resolveUnexpectedEndedActionRecoversSequentialAndShuffledQueuesBeforeLastTrack() {
		// Sequential queue with matching timeline advances directly without resync
		assertEquals(
			UnexpectedEndedAction.AdvanceToIndex(
				normalIndex = 2,
				needsTimelineResync = false
			),
			PlaybackRecoveryPolicy.resolveUnexpectedEndedAction(
				playWhenReady = true,
				hasPlayerError = false,
				repeatMode = Player.REPEAT_MODE_OFF,
				currentNormalIndex = 1,
				queueSize = 4,
				mediaItemCount = 4,
				timelineMatchesQueue = true,
				isShuffled = false,
				shuffleOrder = emptyList(),
				consecutiveRecoveryCount = 0
			)
		)

		// Shuffled queue [2, 0, 3, 1] at normalIndex=0 (activeIndex=1) -> advances to normalIndex=3
		assertEquals(
			UnexpectedEndedAction.AdvanceToIndex(
				normalIndex = 3,
				needsTimelineResync = false
			),
			PlaybackRecoveryPolicy.resolveUnexpectedEndedAction(
				playWhenReady = true,
				hasPlayerError = false,
				repeatMode = Player.REPEAT_MODE_ALL,
				currentNormalIndex = 0,
				queueSize = 4,
				mediaItemCount = 4,
				timelineMatchesQueue = true,
				isShuffled = true,
				shuffleOrder = listOf(2, 0, 3, 1),
				consecutiveRecoveryCount = 1
			)
		)

		// Truncated or desynced timeline flags needsTimelineResync = true
		assertEquals(
			UnexpectedEndedAction.AdvanceToIndex(
				normalIndex = 3,
				needsTimelineResync = true
			),
			PlaybackRecoveryPolicy.resolveUnexpectedEndedAction(
				playWhenReady = true,
				hasPlayerError = false,
				repeatMode = Player.REPEAT_MODE_OFF,
				currentNormalIndex = 0,
				queueSize = 4,
				mediaItemCount = 2,
				timelineMatchesQueue = false,
				isShuffled = true,
				shuffleOrder = listOf(2, 0, 3, 1),
				consecutiveRecoveryCount = 0
			)
		)
		assertEquals(
			UnexpectedEndedAction.AdvanceToIndex(
				normalIndex = 3,
				needsTimelineResync = true
			),
			PlaybackRecoveryPolicy.resolveUnexpectedEndedAction(
				playWhenReady = true,
				hasPlayerError = false,
				repeatMode = Player.REPEAT_MODE_OFF,
				currentNormalIndex = 0,
				queueSize = 4,
				mediaItemCount = 3,
				timelineMatchesQueue = true,
				isShuffled = true,
				shuffleOrder = listOf(2, 0, 3, 1),
				consecutiveRecoveryCount = 0
			)
		)
	}

	@Test
	fun resolveUnexpectedEndedActionReturnsNoOpAtTrueEndAndGuardedStates() {
		// Truly at last track (sequential)
		assertEquals(
			UnexpectedEndedAction.NoOp,
			PlaybackRecoveryPolicy.resolveUnexpectedEndedAction(
				playWhenReady = true,
				hasPlayerError = false,
				repeatMode = Player.REPEAT_MODE_OFF,
				currentNormalIndex = 3,
				queueSize = 4,
				mediaItemCount = 4,
				timelineMatchesQueue = true,
				isShuffled = false,
				shuffleOrder = emptyList(),
				consecutiveRecoveryCount = 0
			)
		)

		// Truly at last track (shuffled: [2, 0, 3, 1], normalIndex=1 is activeIndex=3)
		assertEquals(
			UnexpectedEndedAction.NoOp,
			PlaybackRecoveryPolicy.resolveUnexpectedEndedAction(
				playWhenReady = true,
				hasPlayerError = false,
				repeatMode = Player.REPEAT_MODE_OFF,
				currentNormalIndex = 1,
				queueSize = 4,
				mediaItemCount = 4,
				timelineMatchesQueue = true,
				isShuffled = true,
				shuffleOrder = listOf(2, 0, 3, 1),
				consecutiveRecoveryCount = 0
			)
		)

		// Paused (playWhenReady = false)
		assertEquals(
			UnexpectedEndedAction.NoOp,
			PlaybackRecoveryPolicy.resolveUnexpectedEndedAction(
				playWhenReady = false,
				hasPlayerError = false,
				repeatMode = Player.REPEAT_MODE_OFF,
				currentNormalIndex = 0,
				queueSize = 4,
				mediaItemCount = 4,
				timelineMatchesQueue = true,
				isShuffled = false,
				shuffleOrder = emptyList(),
				consecutiveRecoveryCount = 0
			)
		)

		// Player error present
		assertEquals(
			UnexpectedEndedAction.NoOp,
			PlaybackRecoveryPolicy.resolveUnexpectedEndedAction(
				playWhenReady = true,
				hasPlayerError = true,
				repeatMode = Player.REPEAT_MODE_OFF,
				currentNormalIndex = 0,
				queueSize = 4,
				mediaItemCount = 4,
				timelineMatchesQueue = true,
				isShuffled = false,
				shuffleOrder = emptyList(),
				consecutiveRecoveryCount = 0
			)
		)

		// Single track repeat mode
		assertEquals(
			UnexpectedEndedAction.NoOp,
			PlaybackRecoveryPolicy.resolveUnexpectedEndedAction(
				playWhenReady = true,
				hasPlayerError = false,
				repeatMode = Player.REPEAT_MODE_ONE,
				currentNormalIndex = 0,
				queueSize = 4,
				mediaItemCount = 4,
				timelineMatchesQueue = true,
				isShuffled = false,
				shuffleOrder = emptyList(),
				consecutiveRecoveryCount = 0
			)
		)

		// Queue size <= 1
		assertEquals(
			UnexpectedEndedAction.NoOp,
			PlaybackRecoveryPolicy.resolveUnexpectedEndedAction(
				playWhenReady = true,
				hasPlayerError = false,
				repeatMode = Player.REPEAT_MODE_OFF,
				currentNormalIndex = 0,
				queueSize = 1,
				mediaItemCount = 1,
				timelineMatchesQueue = true,
				isShuffled = false,
				shuffleOrder = emptyList(),
				consecutiveRecoveryCount = 0
			)
		)
		assertEquals(
			UnexpectedEndedAction.NoOp,
			PlaybackRecoveryPolicy.resolveUnexpectedEndedAction(
				playWhenReady = true,
				hasPlayerError = false,
				repeatMode = Player.REPEAT_MODE_OFF,
				currentNormalIndex = 0,
				queueSize = 0,
				mediaItemCount = 0,
				timelineMatchesQueue = true,
				isShuffled = false,
				shuffleOrder = emptyList(),
				consecutiveRecoveryCount = 0
			)
		)

		// Exceeds MAX_CONSECUTIVE_UNEXPECTED_ENDED
		assertEquals(
			UnexpectedEndedAction.NoOp,
			PlaybackRecoveryPolicy.resolveUnexpectedEndedAction(
				playWhenReady = true,
				hasPlayerError = false,
				repeatMode = Player.REPEAT_MODE_OFF,
				currentNormalIndex = 0,
				queueSize = 4,
				mediaItemCount = 4,
				timelineMatchesQueue = true,
				isShuffled = false,
				shuffleOrder = emptyList(),
				consecutiveRecoveryCount = PlaybackRecoveryPolicy.MAX_CONSECUTIVE_UNEXPECTED_ENDED
			)
		)

		// Invalid index or invalid shuffleOrder
		assertEquals(
			UnexpectedEndedAction.NoOp,
			PlaybackRecoveryPolicy.resolveUnexpectedEndedAction(
				playWhenReady = true,
				hasPlayerError = false,
				repeatMode = Player.REPEAT_MODE_OFF,
				currentNormalIndex = -1,
				queueSize = 4,
				mediaItemCount = 4,
				timelineMatchesQueue = true,
				isShuffled = false,
				shuffleOrder = emptyList(),
				consecutiveRecoveryCount = 0
			)
		)
		assertEquals(
			UnexpectedEndedAction.NoOp,
			PlaybackRecoveryPolicy.resolveUnexpectedEndedAction(
				playWhenReady = true,
				hasPlayerError = false,
				repeatMode = Player.REPEAT_MODE_OFF,
				currentNormalIndex = 0,
				queueSize = 4,
				mediaItemCount = 4,
				timelineMatchesQueue = true,
				isShuffled = true,
				shuffleOrder = listOf(0, 1),
				consecutiveRecoveryCount = 0
			)
		)
	}
}
