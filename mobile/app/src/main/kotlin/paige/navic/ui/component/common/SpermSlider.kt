/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.ui.component.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection

object SpermSliderDefaults {
	@Composable
	fun Track(
		colors: SliderColors = SliderDefaults.colors(),
		enabled: Boolean = true,
		sliderState: SliderState,
		gapSize: Dp = WavyProgressIndicatorDefaults.LinearIndicatorTrackGapSize,
		stopSize: Dp = WavyProgressIndicatorDefaults.LinearTrackStopIndicatorSize,
		amplitude: (progress: Float) -> Float = WavyProgressIndicatorDefaults.indicatorAmplitude,
		wavelength: Dp = WavyProgressIndicatorDefaults.LinearDeterminateWavelength,
		waveSpeed: Dp = wavelength,
		bufferedProgress: Float = 0f
	) {
		val color = if (enabled) colors.activeTrackColor else colors.disabledActiveTrackColor
		val trackColor =
			if (enabled) colors.inactiveTrackColor else colors.disabledInactiveTrackColor
		val bufferedColor = color.copy(alpha = if (enabled) 0.30f else 0.14f)
		val trackStroke = WavyProgressIndicatorDefaults.linearTrackStroke
		val clampedProgress = sliderState.coercedValueAsFraction.coerceIn(0f, 1f)
		val clampedBuffered = bufferedProgress.coerceIn(0f, 1f)

		Box(
			modifier = Modifier.fillMaxWidth(),
			contentAlignment = Alignment.Center
		) {
			LinearWavyProgressIndicator(
				progress = { clampedProgress },
				modifier = Modifier.fillMaxWidth(),
				gapSize = gapSize,
				stopSize = stopSize,
				amplitude = amplitude,
				wavelength = wavelength,
				waveSpeed = waveSpeed,
				color = color,
				trackColor = trackColor
			)

			if (clampedBuffered > clampedProgress) {
				Canvas(modifier = Modifier.matchParentSize()) {
					val strokePx = trackStroke.width
					val halfStroke = strokePx / 2f
					val gapPx = gapSize.toPx()
					val centerY = size.height / 2f
					val isRtl = layoutDirection == LayoutDirection.Rtl
					val startOffset = if (clampedProgress > 0f) {
						(clampedProgress * size.width + gapPx + halfStroke)
							.coerceAtMost(size.width - halfStroke)
					} else {
						halfStroke
					}
					val endOffset = (clampedBuffered * size.width - halfStroke)
						.coerceIn(halfStroke, size.width - halfStroke)
					if (endOffset > startOffset) {
						val startX = if (isRtl) size.width - startOffset else startOffset
						val endX = if (isRtl) size.width - endOffset else endOffset
						drawLine(
							color = bufferedColor,
							start = Offset(startX, centerY),
							end = Offset(endX, centerY),
							strokeWidth = strokePx,
							cap = StrokeCap.Round
						)
					}
				}
			}
		}
	}

	@Composable
	fun Thumb(
		interactionSource: MutableInteractionSource,
		colors: SliderColors = SliderDefaults.colors(),
		enabled: Boolean = true
	) {
		SliderDefaults.Thumb(
			interactionSource = interactionSource,
			colors = colors,
			enabled = enabled
		)
	}
}

@Composable
fun SpermSlider(
	state: SliderState,
	onValueChange: (Float) -> Unit,
	modifier: Modifier = Modifier,
	enabled: Boolean = true,
	onValueChangeFinished: (() -> Unit)? = null,
	colors: SliderColors = SliderDefaults.colors(),
	interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
	thumb: @Composable (SliderState) -> Unit = {
		SpermSliderDefaults.Thumb(
			interactionSource = interactionSource,
			colors = colors,
			enabled = enabled
		)
	},
	track: @Composable (SliderState) -> Unit = { sliderState ->
		SpermSliderDefaults.Track(
			colors = colors,
			enabled = enabled,
			sliderState = sliderState
		)
	},
) {
	Slider(
		state = state,
		onValueChange = onValueChange,
		modifier = modifier,
		enabled = enabled,
		onValueChangeFinished = onValueChangeFinished,
		colors = colors,
		interactionSource = interactionSource,
		thumb = thumb,
		track = track
	)
}
