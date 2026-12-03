/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.statusbar

import paige.navic.domain.model.settings.StatusBarLyricsAnchor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StatusBarLyricsLayoutCalculatorTest {

	@Test
	fun xiaomi14DefaultStatusBarLeftAvoidsClockAndSuperIsland() {
		val rect = StatusBarLyricsLayoutCalculator.calculate(
			StatusBarLyricsLayoutInput(
				screenWidthPx = 1200,
				screenHeightPx = 2670,
				density = 3.0f,
				statusBarHeightPx = 134,
				anchor = StatusBarLyricsAnchor.StatusBarLeft,
				offsetXDp = 0,
				offsetYDp = 2,
				widthFraction = 0.17f,
				contentHeightPx = 78
			)
		)

		assertEquals(219, rect.x)
		assertEquals(6, rect.y)
		assertEquals(204, rect.width)
		assertEquals(134, rect.height)
		val right = rect.x + rect.width
		assertEquals(423, right)
		assertTrue(rect.x > 218, "Left edge should clear 218px status bar clock")
		assertTrue(right <= 423, "Right edge should leave >= 12px gap before 435px Super Island")
	}

	@Test
	fun statusBarRightAlignsBetweenSuperIslandAndRightIcons() {
		val rect = StatusBarLyricsLayoutCalculator.calculate(
			StatusBarLyricsLayoutInput(
				screenWidthPx = 1200,
				screenHeightPx = 2670,
				density = 3.0f,
				statusBarHeightPx = 134,
				anchor = StatusBarLyricsAnchor.StatusBarRight,
				offsetXDp = 0,
				offsetYDp = 2,
				widthFraction = 0.17f,
				contentHeightPx = 78
			)
		)

		// 1200 - round(66 * 3.0) - 204 = 1200 - 198 - 204 = 798
		assertEquals(798, rect.x)
		assertEquals(6, rect.y)
		assertEquals(204, rect.width)
		assertEquals(134, rect.height)
		assertTrue(rect.x > 765, "Right slot should clear centered 435..765 Super Island")
	}

	@Test
	fun belowStatusBarCentersHorizontallyAndUsesContentHeight() {
		val rect = StatusBarLyricsLayoutCalculator.calculate(
			StatusBarLyricsLayoutInput(
				screenWidthPx = 1200,
				screenHeightPx = 2670,
				density = 3.0f,
				statusBarHeightPx = 134,
				anchor = StatusBarLyricsAnchor.BelowStatusBar,
				offsetXDp = 0,
				offsetYDp = 2,
				widthFraction = 0.78f,
				contentHeightPx = 78
			)
		)

		assertEquals(936, rect.width)
		assertEquals(132, rect.x)
		assertEquals(140, rect.y)
		assertEquals(78, rect.height)
	}

	@Test
	fun widthFractionAndExtremeOffsetsClampWithinBounds() {
		val minWidthClamp = StatusBarLyricsLayoutCalculator.calculate(
			StatusBarLyricsLayoutInput(
				screenWidthPx = 1000,
				screenHeightPx = 2000,
				density = 2.0f,
				statusBarHeightPx = 80,
				anchor = StatusBarLyricsAnchor.StatusBarLeft,
				offsetXDp = -500,
				offsetYDp = -100,
				widthFraction = 0.05f,
				contentHeightPx = 50
			)
		)
		assertEquals(140, minWidthClamp.width)
		assertEquals(0, minWidthClamp.x)
		assertEquals(-40, minWidthClamp.y)
		assertEquals(80, minWidthClamp.height)

		val maxClamp = StatusBarLyricsLayoutCalculator.calculate(
			StatusBarLyricsLayoutInput(
				screenWidthPx = 1000,
				screenHeightPx = 2000,
				density = 2.0f,
				statusBarHeightPx = 80,
				anchor = StatusBarLyricsAnchor.BelowStatusBar,
				offsetXDp = 500,
				offsetYDp = 2000,
				widthFraction = 1.5f,
				contentHeightPx = 100
			)
		)
		assertEquals(950, maxClamp.width)
		assertEquals(50, maxClamp.x)
		assertEquals(1900, maxClamp.y)
		assertEquals(100, maxClamp.height)
	}
}
