/*
 * Navic / MeloKeep, a Subsonic music streaming & studio app for iOS
 * Copyright (c) 2026 paige & MeloKeep Swarm
 * SPDX-License-Identifier: GPL-3.0-only
 */

@file:OptIn(ExperimentalMaterial3Api::class)

package io.github.agonie0v0.melokeep.ios

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val IosHairlineWidth: Dp = 0.5.dp
private val IosGroupedCardShape = RoundedCornerShape(14.dp)

@Composable
internal fun IosSectionLabel(
	title: String,
	modifier: Modifier = Modifier,
	trailing: (@Composable () -> Unit)? = null,
) {
	Row(
		modifier = modifier
			.fillMaxWidth()
			.padding(horizontal = 4.dp),
		horizontalArrangement = Arrangement.SpaceBetween,
		verticalAlignment = Alignment.CenterVertically,
	) {
		Text(
			text = title,
			style = MaterialTheme.typography.labelMedium.copy(
				fontSize = 12.sp,
				fontWeight = FontWeight.Medium,
			),
			color = MaterialTheme.colorScheme.onSurfaceVariant,
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
			modifier = Modifier.weight(1f, fill = false),
		)
		if (trailing != null) {
			Spacer(modifier = Modifier.width(8.dp))
			trailing()
		}
	}
}

@Composable
internal fun IosGroupedCard(
	modifier: Modifier = Modifier,
	content: @Composable ColumnScope.() -> Unit,
) {
	val cardShape = if (LocalIosLiquidGlass.current) IosLiquidCardShape else IosGroupedCardShape
	Surface(
		modifier = modifier.fillMaxWidth(),
		shape = cardShape,
		color = MaterialTheme.colorScheme.meloCardSurface,
		border = iosSurfaceBorder(),
	) {
		Column(
			modifier = Modifier
				.fillMaxWidth()
				.clip(cardShape)
				.iosLiquidSurfaceSheen(),
			content = content,
		)
	}
}

@Composable
internal fun IosHairlineDivider(
	modifier: Modifier = Modifier,
	startIndent: Dp = 0.dp,
) {
	val dividerColor = if (LocalIosLiquidGlass.current) {
		if (MaterialTheme.colorScheme.isMeloDark) {
			Color.White.copy(alpha = 0.14f)
		} else {
			Color(0xFF0B1628).copy(alpha = 0.10f)
		}
	} else {
		MaterialTheme.colorScheme.outline.copy(alpha = 0.30f)
	}
	HorizontalDivider(
		modifier = modifier.padding(start = startIndent),
		thickness = IosHairlineWidth,
		color = dividerColor,
	)
}

@Composable
internal fun IosQuietEmptyState(
	message: String,
	modifier: Modifier = Modifier,
	icon: ImageVector? = null,
	actionLabel: String? = null,
	onAction: (() -> Unit)? = null,
) {
	Column(
		modifier = modifier
			.fillMaxWidth()
			.padding(horizontal = 24.dp, vertical = 32.dp),
		horizontalAlignment = Alignment.CenterHorizontally,
		verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
	) {
		if (icon != null) {
			Icon(
				imageVector = icon,
				contentDescription = null,
				tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
				modifier = Modifier.size(28.dp),
			)
		}
		Text(
			text = message,
			style = MaterialTheme.typography.bodyMedium,
			color = MaterialTheme.colorScheme.onSurfaceVariant,
			textAlign = TextAlign.Center,
			modifier = Modifier.widthIn(max = 320.dp),
		)
		if (!actionLabel.isNullOrBlank() && onAction != null) {
			val isLiquid = LocalIosLiquidGlass.current
			val actionInteractionSource = remember { MutableInteractionSource() }
			Spacer(modifier = Modifier.height(2.dp))
			Surface(
				onClick = onAction,
				interactionSource = actionInteractionSource,
				shape = CircleShape,
				color = if (isLiquid) {
					MaterialTheme.colorScheme.iosLiquidWithinSurface
				} else {
					MaterialTheme.colorScheme.meloCardSurface
				},
				border = iosSurfaceBorder(
					fallbackColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
				),
				modifier = Modifier.iosLiquidPress(actionInteractionSource, pressedScale = 1.032f),
			) {
				Text(
					text = actionLabel,
					style = MaterialTheme.typography.labelMedium,
					fontWeight = FontWeight.Medium,
					color = MaterialTheme.colorScheme.primary,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
					modifier = Modifier
						.iosLiquidSurfaceSheen()
						.padding(horizontal = 16.dp, vertical = 8.dp),
				)
			}
		}
	}
}

@Composable
internal fun IosCleanTopBar(
	title: String,
	modifier: Modifier = Modifier,
	onBack: (() -> Unit)? = null,
	trailing: (@Composable RowScope.() -> Unit)? = null,
) {
	val isLiquid = LocalIosLiquidGlass.current
	val isDark = MaterialTheme.colorScheme.isMeloDark
	val topGlassSurface = MaterialTheme.colorScheme.meloGlassSurface
	val baseAlpha = topGlassSurface.alpha
	val topGlassBrush = remember(isDark, topGlassSurface) {
		Brush.verticalGradient(
			colors = listOf(
				topGlassSurface.copy(alpha = (baseAlpha * (if (isDark) 0.84f else 0.92f)).coerceIn(0.32f, 0.96f)),
				topGlassSurface.copy(alpha = (baseAlpha * (if (isDark) 0.68f else 0.76f)).coerceIn(0.24f, 0.90f)),
			),
		)
	}
	Surface(
		modifier = modifier.fillMaxWidth(),
		color = if (isLiquid) Color.Transparent else MaterialTheme.colorScheme.background,
		tonalElevation = 0.dp,
	) {
		Column(
			modifier = Modifier
				.fillMaxWidth()
				.then(
					if (isLiquid) {
						Modifier
							.background(topGlassBrush)
							.iosLiquidSurfaceSheen()
					} else {
						Modifier
					},
				),
		) {
			Row(
				modifier = Modifier
					.fillMaxWidth()
					.padding(horizontal = 16.dp, vertical = 10.dp),
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.spacedBy(12.dp),
			) {
				if (onBack != null) {
					val backInteractionSource = remember { MutableInteractionSource() }
					Surface(
						onClick = onBack,
						interactionSource = backInteractionSource,
						shape = CircleShape,
						color = MaterialTheme.colorScheme.meloCardSurface,
						border = iosSurfaceBorder(),
						modifier = Modifier
							.size(36.dp)
							.iosLiquidPress(backInteractionSource, pressedScale = 1.06f),
					) {
						Box(
							modifier = Modifier
								.fillMaxSize()
								.iosLiquidSurfaceSheen(),
							contentAlignment = Alignment.Center,
						) {
							Icon(
								imageVector = Icons.Rounded.ArrowBack,
								contentDescription = "返回",
								modifier = Modifier.size(18.dp),
								tint = MaterialTheme.colorScheme.onSurface,
							)
						}
					}
				}

				Text(
					text = title,
					style = if (onBack == null) {
						MaterialTheme.typography.headlineSmall
					} else {
						MaterialTheme.typography.titleLarge
					},
					fontWeight = FontWeight.Bold,
					color = MaterialTheme.colorScheme.onSurface,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
					modifier = Modifier.weight(1f),
				)

				if (trailing != null) {
					Row(
						verticalAlignment = Alignment.CenterVertically,
						horizontalArrangement = Arrangement.spacedBy(8.dp),
						content = trailing,
					)
				}
			}
			if (isLiquid) {
				HorizontalDivider(
					thickness = IosHairlineWidth,
					color = if (isDark) {
						Color.White.copy(alpha = 0.14f)
					} else {
						Color.White.copy(alpha = 0.65f)
					},
				)
			}
		}
	}
}
