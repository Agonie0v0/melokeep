/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.ui.component.toolbar

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import paige.navic.di.LocalSizeClass
import paige.navic.ui.theme.LocalMeloLiquidGlass
import paige.navic.ui.theme.defaultFont
import paige.navic.ui.theme.meloGlassSurface
import paige.navic.ui.theme.meloLiquidChromeBorder
import paige.navic.ui.theme.meloLiquidPress
import paige.navic.ui.theme.meloLiquidSheenBrush

@Composable
fun SheetToolbar(
	modifier: Modifier = Modifier,
	windowInsets: WindowInsets,
	title: @Composable () -> Unit = {},
	navigationIcon: @Composable () -> Unit,
	actions: @Composable () -> Unit = {}
) {
	val sizeClass = LocalSizeClass.current
	val isLandscape = sizeClass.widthSizeClass >= WindowWidthSizeClass.Medium
	Row(
		modifier = modifier
			.fillMaxWidth()
			.padding(
				horizontal = 16.dp,
				vertical = if (isLandscape) 0.dp else 24.dp
			)
			.windowInsetsPadding(windowInsets),
		horizontalArrangement = Arrangement.SpaceBetween,
		verticalAlignment = Alignment.CenterVertically
	) {
		Row(
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(12.dp)
		) {
			navigationIcon()
			CompositionLocalProvider(
				LocalTextStyle provides MaterialTheme.typography.bodyMedium
					.copy(
						fontFamily = defaultFont(round = 100f),
						shadow = Shadow(
							color = MaterialTheme.colorScheme.inverseOnSurface,
							offset = Offset(0f, 4f),
							blurRadius = 10f
						)
					)
			) {
				title()
			}
		}
		Row(
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(4.dp)
		) {
			actions()
		}
	}
}

@Composable
fun SheetActionButton(
	icon: ImageVector,
	contentDescription: String,
	isStartRounded: Boolean = false,
	isEndRounded: Boolean = false,
	onClick: () -> Unit,
) {
	val isLiquidGlass = LocalMeloLiquidGlass.current
	val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
	val interactionSource = remember { MutableInteractionSource() }
	val isPressed by interactionSource.collectIsPressedAsState()
	val startRadius by animateDpAsState(if (isStartRounded || isPressed) 12.dp else 4.dp)
	val endRadius by animateDpAsState(if (isEndRounded || isPressed) 12.dp else 4.dp)
	val buttonShape = RoundedCornerShape(
		topStart = startRadius,
		bottomStart = startRadius,
		topEnd = endRadius,
		bottomEnd = endRadius
	)
	Surface(
		onClick = onClick,
		shape = buttonShape,
		color = if (isLiquidGlass) {
			MaterialTheme.colorScheme.meloGlassSurface
		} else {
			MaterialTheme.colorScheme.surfaceContainer
		},
		contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
		border = if (isLiquidGlass) meloLiquidChromeBorder(isDark) else null,
		modifier = Modifier
			.size(45.dp, 40.dp)
			.meloLiquidPress(interactionSource, pressedScale = 1.05f),
		interactionSource = interactionSource,
		shadowElevation = if (isLiquidGlass) 0.dp else 4.dp
	) {
		Box(
			modifier = Modifier
				.fillMaxSize()
				.clip(buttonShape)
				.then(
					if (isLiquidGlass) {
						Modifier.background(meloLiquidSheenBrush(isDark))
					} else {
						Modifier
					}
				),
			contentAlignment = Alignment.Center
		) {
			Icon(
				imageVector = icon,
				contentDescription = contentDescription,
				modifier = Modifier.size(20.dp)
			)
		}
	}
}
