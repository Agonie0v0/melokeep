/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.statusbar

import paige.navic.domain.model.settings.StatusBarLyricsAnchor
import kotlin.math.roundToInt

data class StatusBarLyricsLayoutInput(
	val screenWidthPx: Int,
	val screenHeightPx: Int,
	val density: Float,
	val statusBarHeightPx: Int,
	val anchor: StatusBarLyricsAnchor,
	val offsetXDp: Int,
	val offsetYDp: Int,
	val widthFraction: Float,
	val contentHeightPx: Int
)

data class StatusBarLyricsLayoutRect(
	val x: Int,
	val y: Int,
	val width: Int,
	val height: Int
)

/**
 * Pure geometry calculator for positioning the floating status bar lyrics window across anchors
 * and screen densities without Android framework dependencies.
 */
object StatusBarLyricsLayoutCalculator {
	private const val MIN_WIDTH_FRACTION = 0.14f
	private const val MAX_WIDTH_FRACTION = 0.95f
	private const val LEFT_CLOCK_RESERVE_DP = 73f
	private const val RIGHT_ICON_RESERVE_DP = 66f

	fun calculate(input: StatusBarLyricsLayoutInput): StatusBarLyricsLayoutRect {
		val safeScreenWidth = input.screenWidthPx.coerceAtLeast(0)
		val safeScreenHeight = input.screenHeightPx.coerceAtLeast(0)
		val safeDensity = input.density.coerceAtLeast(0f)
		val safeStatusBarHeight = input.statusBarHeightPx.coerceAtLeast(0)
		val safeContentHeight = input.contentHeightPx.coerceAtLeast(0)

		val width = (safeScreenWidth * input.widthFraction.coerceIn(MIN_WIDTH_FRACTION, MAX_WIDTH_FRACTION))
			.roundToInt()
			.coerceAtMost(safeScreenWidth)
		val height = if (input.anchor == StatusBarLyricsAnchor.BelowStatusBar) {
			safeContentHeight
		} else {
			maxOf(safeContentHeight, safeStatusBarHeight)
		}

		val maxX = (safeScreenWidth - width).coerceAtLeast(0)
		val maxY = (safeScreenHeight - height).coerceAtLeast(0)
		val minStatusBarY = -safeStatusBarHeight / 2

		return when (input.anchor) {
			StatusBarLyricsAnchor.StatusBarLeft -> {
				val clockReservePx = (LEFT_CLOCK_RESERVE_DP * safeDensity).roundToInt()
				val x = (clockReservePx + input.offsetXDp * safeDensity)
					.roundToInt()
					.coerceIn(0, maxX)
				val y = (input.offsetYDp * safeDensity)
					.roundToInt()
					.coerceIn(minStatusBarY, maxY)
				StatusBarLyricsLayoutRect(x = x, y = y, width = width, height = height)
			}

			StatusBarLyricsAnchor.StatusBarRight -> {
				val rightReservePx = (RIGHT_ICON_RESERVE_DP * safeDensity).roundToInt()
				val baseX = (safeScreenWidth - rightReservePx - width).coerceAtLeast(0)
				val x = (baseX + input.offsetXDp * safeDensity)
					.roundToInt()
					.coerceIn(0, maxX)
				val y = (input.offsetYDp * safeDensity)
					.roundToInt()
					.coerceIn(minStatusBarY, maxY)
				StatusBarLyricsLayoutRect(x = x, y = y, width = width, height = height)
			}

			StatusBarLyricsAnchor.BelowStatusBar -> {
				val baseX = ((safeScreenWidth - width) / 2f).roundToInt()
				val x = (baseX + input.offsetXDp * safeDensity)
					.roundToInt()
					.coerceIn(0, maxX)
				val y = (safeStatusBarHeight + input.offsetYDp * safeDensity)
					.roundToInt()
					.coerceIn(0, maxY)
				StatusBarLyricsLayoutRect(x = x, y = y, width = width, height = height)
			}
		}
	}
}
