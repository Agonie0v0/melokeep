/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.ui.component.common

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp

@Composable
fun SlimSlider(
	state: SliderState,
	onValueChange: (Float) -> Unit,
	modifier: Modifier = Modifier,
	enabled: Boolean = true,
	bufferedProgress: Float = 0f,
	onValueChangeFinished: (() -> Unit)? = null,
	onDraggingChange: ((Boolean) -> Unit)? = null
) {
	var sliderWidth by remember { mutableFloatStateOf(0f) }
	val clampedBuffered = bufferedProgress.coerceIn(0f, 1f)
	val clampedProgress = state.coercedValueAsFraction.coerceIn(0f, 1f)
	val primaryColor = MaterialTheme.colorScheme.primary
	val bufferedColor = primaryColor.copy(alpha = if (enabled) 0.30f else 0.14f)
	val activeColor = if (enabled) primaryColor else primaryColor.copy(alpha = 0.38f)

	Box(
		modifier = modifier
			.height(44.dp)
			.fillMaxWidth()
			.onGloballyPositioned { coordinates ->
				sliderWidth = coordinates.size.width.toFloat()
			}
			.pointerInput(sliderWidth, enabled) {
				detectTapGestures { offset ->
					if (sliderWidth > 0 && enabled) {
						val newValue = (offset.x / sliderWidth).coerceIn(0f, 1f)
						onValueChange(newValue)
						onValueChangeFinished?.invoke()
					}
				}
			}
			.pointerInput(sliderWidth, enabled) {
				detectDragGestures(
					onDragStart = { offset ->
						if (sliderWidth > 0 && enabled) {
							onDraggingChange?.invoke(true)
							val newValue = (offset.x / sliderWidth).coerceIn(0f, 1f)
							onValueChange(newValue)
						}
					},
					onDragEnd = {
						onDraggingChange?.invoke(false)
						if (enabled) {
							onValueChangeFinished?.invoke()
						}
					},
					onDragCancel = {
						onDraggingChange?.invoke(false)
						if (enabled) {
							onValueChangeFinished?.invoke()
						}
					}
				) { change, _ ->
					if (sliderWidth > 0 && enabled) {
						change.consume()
						val newValue = (change.position.x / sliderWidth).coerceIn(0f, 1f)
						onValueChange(newValue)
					}
				}
			},
		contentAlignment = Alignment.Center
	) {
		Box(
			modifier = Modifier
				.height(16.dp)
				.fillMaxWidth()
				.clip(CircleShape)
				.background(MaterialTheme.colorScheme.secondaryContainer)
		) {
			if (clampedBuffered > 0f) {
				Box(
					modifier = Modifier
						.clip(CircleShape)
						.fillMaxWidth(clampedBuffered)
						.fillMaxHeight()
						.background(bufferedColor)
				)
			}
			Box(
				modifier = Modifier
					.offset(x = (-6).dp)
					.size(4.dp)
					.clip(CircleShape)
					.background(activeColor)
					.align(Alignment.CenterEnd)
			)
			Box(
				modifier = Modifier
					.clip(CircleShape)
					.fillMaxWidth(clampedProgress)
					.fillMaxHeight()
					.background(activeColor)
			)
		}
	}
}
