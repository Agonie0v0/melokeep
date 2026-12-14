/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.ui.screen.nowPlaying.component.rows

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.agonie0v0.melokeep.shared.MeloPlaybackBufferMetrics
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.koin.compose.koinInject
import paige.navic.domain.manager.runtime.PreferenceManager
import paige.navic.playback.MediaPlayer
import paige.navic.ui.theme.tabularNums
import paige.navic.util.toHoursMinutesSeconds
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private data class DurationsUiSlice(
	val songId: String? = null,
	val duration: Duration? = null,
	val isLoading: Boolean = false
)

@Composable
fun NowPlayingDurationsRow() {
	val preferenceManager = koinInject<PreferenceManager>()
	val player = koinInject<MediaPlayer>()
	val slice by remember(player) {
		player.uiState
			.map { DurationsUiSlice(it.currentSong?.id, it.currentSong?.duration, it.isLoading) }
			.distinctUntilChanged()
	}.collectAsStateWithLifecycle(
		initialValue = player.uiState.value.let {
			DurationsUiSlice(it.currentSong?.id, it.currentSong?.duration, it.isLoading)
		}
	)
	val duration = slice.duration
	val progress by player.progressFlow.collectAsStateWithLifecycle()
	val bufferedProgress by player.bufferedProgressFlow.collectAsStateWithLifecycle()
	val isFullyCached by player.isCurrentSongFullyCachedFlow.collectAsStateWithLifecycle()
	val networkSpeedBytesPerSec by player.networkSpeedBytesPerSecFlow.collectAsStateWithLifecycle()

	val style = MaterialTheme.typography.bodyMedium
		.tabularNums()
		.copy(
			shadow = Shadow(
				color = MaterialTheme.colorScheme.inverseOnSurface,
				offset = Offset(0f, 4f),
				blurRadius = 10f
			)
		)
	val color = MaterialTheme.colorScheme.onSurfaceVariant
	val badgeInfo = remember(
		slice.songId,
		duration,
		slice.isLoading,
		bufferedProgress,
		isFullyCached,
		networkSpeedBytesPerSec
	) {
		formatBufferStatusBadge(
			songId = slice.songId,
			duration = duration,
			isLoading = slice.isLoading,
			bufferedProgress = bufferedProgress,
			isFullyCached = isFullyCached,
			networkSpeedBytesPerSec = networkSpeedBytesPerSec
		)
	}

	Row(
		modifier = Modifier
			.fillMaxWidth()
			.padding(horizontal = 16.dp),
		verticalAlignment = Alignment.CenterVertically
	) {
		when {
			duration == Duration.ZERO -> {
				Text(text = "LIVE", color = color, style = style)
				BufferStatusBadgeSlot(
					badge = badgeInfo,
					modifier = Modifier.weight(1f)
				)
				Text(text = "∞", color = color, style = style)
			}

			duration != null -> {
				val currentSeconds = (duration.inWholeSeconds * progress).toLong()
				val remainingSeconds = (duration.inWholeSeconds - currentSeconds).coerceAtLeast(0)
				val elapsedText = if (preferenceManager.nowPlayingShowTimeRemaining) {
					"-${remainingSeconds.seconds.toHoursMinutesSeconds()}"
				} else {
					currentSeconds.seconds.toHoursMinutesSeconds()
				}

				Text(
					text = elapsedText,
					color = color,
					style = style,
					modifier = Modifier.clickable(
						interactionSource = remember { MutableInteractionSource() }
					) {
						preferenceManager.nowPlayingShowTimeRemaining =
							!preferenceManager.nowPlayingShowTimeRemaining
					}
				)
				BufferStatusBadgeSlot(
					badge = badgeInfo,
					modifier = Modifier.weight(1f)
				)
				Text(
					text = duration.toHoursMinutesSeconds(),
					color = color,
					style = style,
					modifier = Modifier.clickable(
						interactionSource = remember { MutableInteractionSource() }
					) {
						preferenceManager.nowPlayingShowTimeRemaining =
							!preferenceManager.nowPlayingShowTimeRemaining
					}
				)
			}

			else -> {
				Text("--:--", color = color, style = style)
				BufferStatusBadgeSlot(
					badge = null,
					modifier = Modifier.weight(1f)
				)
				Text("--:--", color = color, style = style)
			}
		}
	}
}

@Composable
private fun BufferStatusBadgeSlot(
	badge: Pair<String, Boolean>?,
	modifier: Modifier = Modifier
) {
	Box(
		modifier = modifier.padding(horizontal = 8.dp),
		contentAlignment = Alignment.Center
	) {
		if (badge != null) {
			val (text, isHighlighted) = badge
			Surface(
				shape = CircleShape,
				color = if (isHighlighted) {
					MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
				} else {
					MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
				}
			) {
				Text(
					text = text,
					style = MaterialTheme.typography.labelSmall.tabularNums().copy(
						fontWeight = if (isHighlighted) FontWeight.SemiBold else FontWeight.Medium
					),
					color = if (isHighlighted) {
						MaterialTheme.colorScheme.primary
					} else {
						MaterialTheme.colorScheme.onSurfaceVariant
					},
					maxLines = 1,
					softWrap = false,
					overflow = TextOverflow.Ellipsis,
					modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
				)
			}
		}
	}
}

private fun formatBufferStatusBadge(
	songId: String?,
	duration: Duration?,
	isLoading: Boolean,
	bufferedProgress: Float,
	isFullyCached: Boolean,
	networkSpeedBytesPerSec: Long
): Pair<String, Boolean>? {
	if (songId == null || duration == null) return null
	val speedText = MeloPlaybackBufferMetrics.formatNetworkSpeed(networkSpeedBytesPerSec)
	if (duration == Duration.ZERO) {
		return when {
			isLoading -> "缓冲中 · $speedText" to true
			networkSpeedBytesPerSec > 0L -> "↓ $speedText" to true
			else -> null
		}
	}
	val clampedBuffered = bufferedProgress.coerceIn(0f, 1f)
	val bufferedPct = (clampedBuffered * 100f).roundToInt().coerceIn(0, 100)
	return when {
		isLoading -> "缓冲中 · $speedText" to true
		networkSpeedBytesPerSec > 0L -> "↓ $speedText" to true
		isFullyCached -> "已缓存" to false
		bufferedPct > 0 -> "已缓冲 $bufferedPct%" to false
		else -> null
	}
}
