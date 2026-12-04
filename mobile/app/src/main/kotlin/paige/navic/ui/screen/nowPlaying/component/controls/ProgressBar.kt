/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.ui.screen.nowPlaying.component.controls

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.koin.compose.koinInject
import paige.navic.domain.manager.runtime.PreferenceManager
import paige.navic.domain.model.settings.NowPlayingSliderStyle
import paige.navic.playback.MediaPlayer
import paige.navic.ui.component.common.SlimSlider
import paige.navic.ui.component.common.SpermSlider
import paige.navic.ui.component.common.SpermSliderDefaults

private data class ProgressBarPlaybackSlice(
	val enabled: Boolean = false,
	val isActuallyPlaying: Boolean = false
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingProgressBar() {
	val preferenceManager = koinInject<PreferenceManager>()
	val player = koinInject<MediaPlayer>()
	val playbackSlice by remember(player) {
		player.uiState
			.map {
				ProgressBarPlaybackSlice(
					enabled = it.currentSong != null,
					isActuallyPlaying = it.isActuallyPlaying
				)
			}
			.distinctUntilChanged()
	}.collectAsStateWithLifecycle(
		initialValue = player.uiState.value.let {
			ProgressBarPlaybackSlice(
				enabled = it.currentSong != null,
				isActuallyPlaying = it.isActuallyPlaying
			)
		}
	)
	val enabled = playbackSlice.enabled
	val isActuallyPlaying = playbackSlice.isActuallyPlaying
	val progress by player.progressFlow.collectAsStateWithLifecycle()
	val bufferedProgress by player.bufferedProgressFlow.collectAsStateWithLifecycle()

	val sliderState = rememberSliderState(value = progress)
	val interactionSource = remember { MutableInteractionSource() }
	val isPressed by interactionSource.collectIsPressedAsState()
	var isSlimDragging by remember { mutableStateOf(false) }
	val isDragging = sliderState.isDragging || isPressed || isSlimDragging

	LaunchedEffect(preferenceManager.nowPlayingSliderStyle) {
		isSlimDragging = false
	}

	val onValueChange: (Float) -> Unit = remember(sliderState) {
		{ value ->
			sliderState.value = value
		}
	}
	val onValueChangeFinished: () -> Unit = remember(player, sliderState) {
		{
			player.seek(sliderState.value)
		}
	}

	LaunchedEffect(progress, isActuallyPlaying, isDragging) {
		if (!isDragging) {
			sliderState.value = progress
		}
	}

	val shouldWave = preferenceManager.nowPlayingSliderWaveEnabled && isActuallyPlaying && !isDragging

	when (preferenceManager.nowPlayingSliderStyle) {
		NowPlayingSliderStyle.Flat -> {
			val colors = SliderDefaults.colors()
			Slider(
				state = sliderState,
				onValueChange = onValueChange,
				onValueChangeFinished = onValueChangeFinished,
				modifier = Modifier.padding(horizontal = 16.dp),
				enabled = enabled,
				colors = colors,
				interactionSource = interactionSource,
				track = { state ->
					Box(
						modifier = Modifier.fillMaxWidth(),
						contentAlignment = Alignment.CenterStart
					) {
						val clampedProgress = state.coercedValueAsFraction.coerceIn(0f, 1f)
						val clampedBuffered = bufferedProgress.coerceIn(0f, 1f)
						val bufferedColor = (if (enabled) colors.activeTrackColor else colors.disabledActiveTrackColor)
							.copy(alpha = if (enabled) 0.30f else 0.14f)

						SliderDefaults.Track(
							sliderState = state,
							enabled = enabled,
							colors = colors
						)

						if (clampedBuffered > clampedProgress) {
							Canvas(modifier = Modifier.matchParentSize()) {
								val gapStart = (clampedProgress * size.width + 8.dp.toPx()).coerceIn(0f, size.width)
								val bufferedEnd = (clampedBuffered * size.width).coerceIn(0f, size.width)
								if (bufferedEnd - gapStart > 2.dp.toPx()) {
									val isRtl = layoutDirection == LayoutDirection.Rtl
									val left = if (isRtl) size.width - bufferedEnd else gapStart
									val right = if (isRtl) size.width - gapStart else bufferedEnd
									val insideRadius = 2.dp.toPx()
									val outerRadius = if (clampedBuffered >= 0.995f) size.height / 2f else insideRadius
									val leftRadius = if (isRtl) outerRadius else insideRadius
									val rightRadius = if (isRtl) insideRadius else outerRadius
									val path = Path().apply {
										addRoundRect(
											RoundRect(
												left = left,
												top = 0f,
												right = right,
												bottom = size.height,
												topLeftCornerRadius = CornerRadius(leftRadius, leftRadius),
												bottomLeftCornerRadius = CornerRadius(leftRadius, leftRadius),
												topRightCornerRadius = CornerRadius(rightRadius, rightRadius),
												bottomRightCornerRadius = CornerRadius(rightRadius, rightRadius)
											)
										)
									}
									drawPath(path = path, color = bufferedColor)
								}
							}
						}
					}
				}
			)
		}

		NowPlayingSliderStyle.Squiggly, NowPlayingSliderStyle.Yoyo -> {
			val isYoyo = preferenceManager.nowPlayingSliderStyle == NowPlayingSliderStyle.Yoyo
			val wavelength = if (isYoyo) 32.dp else 26.dp
			SpermSlider(
				state = sliderState,
				onValueChange = onValueChange,
				onValueChangeFinished = onValueChangeFinished,
				modifier = Modifier.padding(horizontal = if (isYoyo) 7.dp else 14.dp),
				interactionSource = interactionSource,
				thumb = {
					SliderDefaults.Thumb(
						enabled = enabled,
						thumbSize = if (isYoyo) DpSize(20.dp, 20.dp) else DpSize(4.dp, 32.dp),
						interactionSource = interactionSource
					)
				},
				track = { state ->
					SpermSliderDefaults.Track(
						sliderState = state,
						enabled = enabled,
						gapSize = if (isYoyo) 0.dp else 6.dp,
						wavelength = wavelength,
						waveSpeed = if (shouldWave) wavelength else 0.dp,
						amplitude = { if (shouldWave) 1f else 0f },
						bufferedProgress = bufferedProgress
					)
				},
				enabled = enabled
			)
		}

		NowPlayingSliderStyle.Slim -> {
			SlimSlider(
				state = sliderState,
				onValueChange = onValueChange,
				onValueChangeFinished = onValueChangeFinished,
				onDraggingChange = { dragging -> isSlimDragging = dragging },
				modifier = Modifier.padding(horizontal = 16.dp),
				enabled = enabled,
				bufferedProgress = bufferedProgress
			)
		}
	}
}
