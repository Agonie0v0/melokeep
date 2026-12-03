/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.domain.model.settings

enum class StatusBarLyricsMode {
	Overlay,
	Flyme
}

enum class StatusBarLyricsAnchor {
	StatusBarLeft,
	StatusBarRight,
	BelowStatusBar
}

enum class StatusBarLyricsTextAlign {
	Start,
	Center,
	End
}

enum class StatusBarLyricsMarqueeSpeed(val dpPerSecond: Float) {
	Slow(28f),
	Normal(46f),
	Fast(68f)
}

data class StatusBarLyricsAnchorDefaults(
	val offsetXDp: Int,
	val offsetYDp: Int,
	val widthFraction: Float,
	val align: StatusBarLyricsTextAlign
) {
	companion object {
		fun forAnchor(anchor: StatusBarLyricsAnchor): StatusBarLyricsAnchorDefaults {
			return when (anchor) {
				StatusBarLyricsAnchor.StatusBarLeft -> StatusBarLyricsAnchorDefaults(
					offsetXDp = 0,
					offsetYDp = 2,
					widthFraction = 0.17f,
					align = StatusBarLyricsTextAlign.Start
				)
				StatusBarLyricsAnchor.StatusBarRight -> StatusBarLyricsAnchorDefaults(
					offsetXDp = 0,
					offsetYDp = 2,
					widthFraction = 0.17f,
					align = StatusBarLyricsTextAlign.End
				)
				StatusBarLyricsAnchor.BelowStatusBar -> StatusBarLyricsAnchorDefaults(
					offsetXDp = 0,
					offsetYDp = 2,
					widthFraction = 0.78f,
					align = StatusBarLyricsTextAlign.Center
				)
			}
		}
	}
}
