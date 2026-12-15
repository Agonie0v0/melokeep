/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.playback

import androidx.media3.common.Player

data class PlaybackRecoveryState(
	val lastFailedMediaId: String? = null,
	val sameTrackRetryCount: Int = 0,
	val consecutiveAutoSkipCount: Int = 0
)

sealed interface PlaybackRecoveryAction {
	data object IdleNoAutoRecover : PlaybackRecoveryAction
	data class RetryCurrentTrack(val delayMs: Long) : PlaybackRecoveryAction
	data object SkipToNextTrack : PlaybackRecoveryAction
	data class StopWithError(val reachedSkipLimit: Boolean) : PlaybackRecoveryAction
}

data class PlaybackRecoveryDecision(
	val action: PlaybackRecoveryAction,
	val nextState: PlaybackRecoveryState
)

sealed interface NextTrackAction {
	data object SeekToNextMediaItem : NextTrackAction
	data class SeekToIndex(val normalIndex: Int) : NextTrackAction
	data object NoOp : NextTrackAction
}

sealed interface PreviousTrackAction {
	data object SeekToPreviousMediaItem : PreviousTrackAction
	data class SeekToIndex(val normalIndex: Int) : PreviousTrackAction
	data object RestartCurrentTrack : PreviousTrackAction
}

sealed interface UnexpectedEndedAction {
	data object NoOp : UnexpectedEndedAction
	data class AdvanceToIndex(
		val normalIndex: Int,
		val needsTimelineResync: Boolean
	) : UnexpectedEndedAction
}

object PlaybackRecoveryPolicy {
	const val MAX_RETRIES_PER_TRACK = 1
	const val MAX_CONSECUTIVE_AUTO_SKIPS = 3
	const val MAX_CONSECUTIVE_UNEXPECTED_ENDED = 2
	const val RETRY_DELAY_MS = 600L
	const val MAX_AUTO_RECONNECT_ATTEMPTS = 5
	private const val UNKNOWN_MEDIA_KEY = "__unknown__"

	fun isPlayerPaused(playWhenReady: Boolean, playbackState: Int): Boolean {
		return !playWhenReady ||
			playbackState == Player.STATE_ENDED ||
			playbackState == Player.STATE_IDLE
	}

	fun needsPrepare(playbackState: Int, hasPlayerError: Boolean): Boolean {
		return playbackState == Player.STATE_IDLE ||
			playbackState == Player.STATE_ENDED ||
			hasPlayerError
	}

	fun shouldAutoPlayAfterSkip(
		playWhenReady: Boolean,
		isPlaying: Boolean,
		playbackState: Int,
		hasPlayerError: Boolean
	): Boolean {
		return isPlaying ||
			playWhenReady ||
			hasPlayerError ||
			playbackState == Player.STATE_IDLE ||
			playbackState == Player.STATE_ENDED
	}

	fun resolveAutoSkipTarget(
		hasNextMediaItem: Boolean,
		mediaItemCount: Int,
		activeIndex: Int,
		activeQueueSize: Int,
		isShuffled: Boolean,
		shuffleOrder: List<Int>
	): NextTrackAction {
		if (mediaItemCount <= 0) return NextTrackAction.NoOp
		if (hasNextMediaItem) return NextTrackAction.SeekToNextMediaItem

		if (activeIndex in 0 until (activeQueueSize - 1)) {
			val nextActiveIndex = activeIndex + 1
			val nextNormalIndex = if (isShuffled) {
				shuffleOrder.getOrNull(nextActiveIndex)
			} else {
				nextActiveIndex
			}
			if (nextNormalIndex != null && nextNormalIndex in 0 until mediaItemCount) {
				return NextTrackAction.SeekToIndex(nextNormalIndex)
			}
		}

		return NextTrackAction.NoOp
	}

	fun resolveNextTrackAction(
		hasNextMediaItem: Boolean,
		mediaItemCount: Int,
		playbackState: Int,
		hasPlayerError: Boolean,
		activeIndex: Int,
		activeQueueSize: Int,
		isShuffled: Boolean,
		shuffleOrder: List<Int>
	): NextTrackAction {
		val directNext = resolveAutoSkipTarget(
			hasNextMediaItem = hasNextMediaItem,
			mediaItemCount = mediaItemCount,
			activeIndex = activeIndex,
			activeQueueSize = activeQueueSize,
			isShuffled = isShuffled,
			shuffleOrder = shuffleOrder
		)
		if (directNext != NextTrackAction.NoOp) {
			return directNext
		}
		if (mediaItemCount <= 0) return NextTrackAction.NoOp

		if (mediaItemCount > 1) {
			val firstNormalIndex = (if (isShuffled) shuffleOrder.firstOrNull() else 0)
				?.takeIf { it in 0 until mediaItemCount }
				?: 0
			return NextTrackAction.SeekToIndex(firstNormalIndex)
		}

		if (
			playbackState == Player.STATE_ENDED ||
			playbackState == Player.STATE_IDLE ||
			hasPlayerError
		) {
			return NextTrackAction.SeekToIndex(0)
		}

		return NextTrackAction.NoOp
	}

	fun resolvePreviousTrackAction(
		hasPreviousMediaItem: Boolean,
		currentPositionMs: Long,
		mediaItemCount: Int,
		activeIndex: Int,
		isShuffled: Boolean,
		shuffleOrder: List<Int>,
		restartThresholdMs: Long = 1_000L
	): PreviousTrackAction {
		if (mediaItemCount <= 0) return PreviousTrackAction.RestartCurrentTrack

		if (currentPositionMs <= restartThresholdMs) {
			if (hasPreviousMediaItem) {
				return PreviousTrackAction.SeekToPreviousMediaItem
			}
			if (activeIndex > 0) {
				val prevActiveIndex = activeIndex - 1
				val prevNormalIndex = if (isShuffled) {
					shuffleOrder.getOrNull(prevActiveIndex)
				} else {
					prevActiveIndex
				}
				if (prevNormalIndex != null && prevNormalIndex in 0 until mediaItemCount) {
					return PreviousTrackAction.SeekToIndex(prevNormalIndex)
				}
			}
		}

		return PreviousTrackAction.RestartCurrentTrack
	}

	fun resolveUnexpectedEndedAction(
		playWhenReady: Boolean,
		hasPlayerError: Boolean,
		repeatMode: Int,
		currentNormalIndex: Int,
		queueSize: Int,
		mediaItemCount: Int,
		timelineMatchesQueue: Boolean,
		isShuffled: Boolean,
		shuffleOrder: List<Int>,
		consecutiveRecoveryCount: Int
	): UnexpectedEndedAction {
		if (
			!playWhenReady ||
			hasPlayerError ||
			repeatMode == Player.REPEAT_MODE_ONE ||
			queueSize <= 1 ||
			consecutiveRecoveryCount >= MAX_CONSECUTIVE_UNEXPECTED_ENDED
		) {
			return UnexpectedEndedAction.NoOp
		}
		if (currentNormalIndex !in 0 until queueSize) {
			return UnexpectedEndedAction.NoOp
		}
		val effectiveActiveIndex = if (isShuffled) {
			if (shuffleOrder.size != queueSize) return UnexpectedEndedAction.NoOp
			shuffleOrder.indexOf(currentNormalIndex)
		} else {
			currentNormalIndex
		}
		if (effectiveActiveIndex !in 0 until (queueSize - 1)) {
			return UnexpectedEndedAction.NoOp
		}
		val nextNormalIndex = if (isShuffled) {
			shuffleOrder.getOrNull(effectiveActiveIndex + 1)
		} else {
			effectiveActiveIndex + 1
		}
		if (nextNormalIndex == null || nextNormalIndex !in 0 until queueSize) {
			return UnexpectedEndedAction.NoOp
		}
		return UnexpectedEndedAction.AdvanceToIndex(
			normalIndex = nextNormalIndex,
			needsTimelineResync = !timelineMatchesQueue || nextNormalIndex !in 0 until mediaItemCount
		)
	}

	fun onPlaybackError(
		state: PlaybackRecoveryState,
		mediaId: String?,
		hasNextTrack: Boolean,
		playWhenReady: Boolean = true
	): PlaybackRecoveryDecision {
		if (!playWhenReady) {
			return PlaybackRecoveryDecision(
				action = PlaybackRecoveryAction.IdleNoAutoRecover,
				nextState = state
			)
		}

		val trackKey = mediaId?.trim()?.takeIf { it.isNotEmpty() } ?: UNKNOWN_MEDIA_KEY
		val currentTrackRetries = if (trackKey == state.lastFailedMediaId) {
			state.sameTrackRetryCount
		} else {
			0
		}

		if (currentTrackRetries < MAX_RETRIES_PER_TRACK) {
			return PlaybackRecoveryDecision(
				action = PlaybackRecoveryAction.RetryCurrentTrack(delayMs = RETRY_DELAY_MS),
				nextState = state.copy(
					lastFailedMediaId = trackKey,
					sameTrackRetryCount = currentTrackRetries + 1
				)
			)
		}

		if (hasNextTrack && state.consecutiveAutoSkipCount < MAX_CONSECUTIVE_AUTO_SKIPS) {
			return PlaybackRecoveryDecision(
				action = PlaybackRecoveryAction.SkipToNextTrack,
				nextState = PlaybackRecoveryState(
					lastFailedMediaId = null,
					sameTrackRetryCount = 0,
					consecutiveAutoSkipCount = state.consecutiveAutoSkipCount + 1
				)
			)
		}

		return PlaybackRecoveryDecision(
			action = PlaybackRecoveryAction.StopWithError(
				reachedSkipLimit = hasNextTrack && state.consecutiveAutoSkipCount >= MAX_CONSECUTIVE_AUTO_SKIPS
			),
			nextState = state.copy(
				lastFailedMediaId = trackKey,
				sameTrackRetryCount = currentTrackRetries
			)
		)
	}

	fun onPlaybackSuccess(): PlaybackRecoveryState = PlaybackRecoveryState()

	fun reconnectDelayMs(attempt: Int): Long {
		return when (attempt.coerceAtLeast(1)) {
			1 -> 500L
			2 -> 1_000L
			3 -> 2_000L
			else -> 5_000L
		}
	}

	fun playbackStateName(playbackState: Int): String {
		return when (playbackState) {
			Player.STATE_IDLE -> "STATE_IDLE"
			Player.STATE_BUFFERING -> "STATE_BUFFERING"
			Player.STATE_READY -> "STATE_READY"
			Player.STATE_ENDED -> "STATE_ENDED"
			else -> "STATE_UNKNOWN($playbackState)"
		}
	}
}

/**
 * Tracks the single active and in-flight MediaController connection future without a loose boolean flag.
 */
internal class ControllerConnectionGate<F : Any> {
	var activeFuture: F? = null
		private set
	var connectingFuture: F? = null
		private set

	fun hasInFlightConnect(isDone: (F) -> Boolean): Boolean {
		val current = connectingFuture ?: return false
		if (isDone(current)) {
			connectingFuture = null
			return false
		}
		return true
	}

	fun beginConnect(future: F) {
		activeFuture = future
		connectingFuture = future
	}

	fun completeConnect(future: F): Boolean {
		if (connectingFuture === future) {
			connectingFuture = null
		}
		return activeFuture === future
	}

	fun failConnect(future: F) {
		if (connectingFuture === future) {
			connectingFuture = null
		}
		if (activeFuture === future) {
			activeFuture = null
		}
	}

	fun clearCurrent() {
		val previous = activeFuture
		activeFuture = null
		if (connectingFuture === previous) {
			connectingFuture = null
		}
	}
}
