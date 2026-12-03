/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.statusbar

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import paige.navic.domain.manager.runtime.PreferenceManager
import paige.navic.domain.model.settings.StatusBarLyricsAnchor
import paige.navic.domain.model.settings.StatusBarLyricsMarqueeSpeed
import paige.navic.domain.model.settings.StatusBarLyricsMode
import paige.navic.domain.model.settings.StatusBarLyricsTextAlign

/**
 * Manages the universal system overlay window used to render single-line lyrics in the status bar
 * gap (or just beneath the status bar), staying decoupled from notifications and Super Island.
 */
class StatusBarLyricsOverlayController(
	private val context: Context,
	private val scope: CoroutineScope,
	private val preferenceManager: PreferenceManager
) {
	companion object {
		const val DEFAULT_PREVIEW_SAMPLE = "MeloKeep 状态栏歌词预览"
		private const val PREVIEW_DURATION_MS = 3500L
		private const val LIGHT_MODE_INK_COLOR = 0xFF18181B.toInt()
		private const val LIGHT_MODE_STROKE_COLOR = 0xCCFFFFFF.toInt()
		private const val DARK_MODE_STROKE_COLOR = 0xB3000000.toInt()
		private const val PILL_STROKE_COLOR = 0x99000000.toInt()
		private const val OVERLAY_ALPHA = 0.80f
		private const val OVERLAY_FLAGS =
			WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
				WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
				WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
				WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
	}

	private data class StylePrefsSnapshot(
		val enabled: Boolean,
		val mode: StatusBarLyricsMode,
		val anchor: StatusBarLyricsAnchor,
		val offsetXDp: Int,
		val offsetYDp: Int,
		val widthFraction: Float,
		val fontSizeSp: Float,
		val bold: Boolean,
		val align: StatusBarLyricsTextAlign,
		val autoColor: Boolean,
		val colorHex: String,
		val strokeEnabled: Boolean,
		val bgAlpha: Float,
		val marqueeEnabled: Boolean,
		val marqueeSpeed: StatusBarLyricsMarqueeSpeed,
		val hideWhenPaused: Boolean,
		val hideInLandscape: Boolean
	)

	private data class ResolvedColors(
		val textColor: Int,
		val strokeColor: Int,
		val useLightBackground: Boolean
	)

	private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

	private var started = false
	private var callbacksRegistered = false
	private var prefsJob: Job? = null
	private var previewFlowJob: Job? = null
	private var previewHideJob: Job? = null

	private var isLandscape = false
	private var isNightMode = false

	private var playbackActive = false
	private var playbackPlaying = false
	private var playbackDisplayText: String? = null
	private var currentFallbackSample: String = DEFAULT_PREVIEW_SAMPLE

	private var isPreviewActive = false
	private var previewSample: String = DEFAULT_PREVIEW_SAMPLE
	private var lastObservedPreviewTick: Long = 0L

	private var overlayView: StatusBarLyricsTextView? = null
	private var layoutParams: WindowManager.LayoutParams? = null

	private val componentCallbacks = object : ComponentCallbacks {
		override fun onConfigurationChanged(newConfig: Configuration) {
			updateConfigurationFlags(newConfig)
			renderOverlay()
		}

		override fun onLowMemory() = Unit
	}

	fun start() {
		if (started) return
		started = true
		updateConfigurationFlags(context.resources.configuration)
		if (!callbacksRegistered) {
			runCatching {
				context.registerComponentCallbacks(componentCallbacks)
				callbacksRegistered = true
			}
		}

		lastObservedPreviewTick = preferenceManager.statusBarLyricsPreviewTick

		prefsJob = scope.launch {
			snapshotFlow {
				StylePrefsSnapshot(
					enabled = preferenceManager.statusBarLyricsEnabled,
					mode = preferenceManager.statusBarLyricsMode,
					anchor = preferenceManager.statusBarLyricsAnchor,
					offsetXDp = preferenceManager.statusBarLyricsOffsetXDp,
					offsetYDp = preferenceManager.statusBarLyricsOffsetYDp,
					widthFraction = preferenceManager.statusBarLyricsWidthFraction,
					fontSizeSp = preferenceManager.statusBarLyricsFontSizeSp,
					bold = preferenceManager.statusBarLyricsBold,
					align = preferenceManager.statusBarLyricsAlign,
					autoColor = preferenceManager.statusBarLyricsAutoColor,
					colorHex = preferenceManager.statusBarLyricsColorHex,
					strokeEnabled = preferenceManager.statusBarLyricsStrokeEnabled,
					bgAlpha = preferenceManager.statusBarLyricsBgAlpha,
					marqueeEnabled = preferenceManager.statusBarLyricsMarqueeEnabled,
					marqueeSpeed = preferenceManager.statusBarLyricsMarqueeSpeed,
					hideWhenPaused = preferenceManager.statusBarLyricsHideWhenPaused,
					hideInLandscape = preferenceManager.statusBarLyricsHideInLandscape
				)
			}
				.distinctUntilChanged()
				.collect { renderOverlay() }
		}

		previewFlowJob = scope.launch {
			snapshotFlow { preferenceManager.statusBarLyricsPreviewTick }
				.distinctUntilChanged()
				.collect { tick ->
					if (tick > 0L && tick != lastObservedPreviewTick) {
						lastObservedPreviewTick = tick
						triggerPreview(currentFallbackSample)
					}
				}
		}

		renderOverlay()
	}

	fun updatePlaybackState(
		active: Boolean,
		isPlaying: Boolean,
		displayText: String?,
		fallbackSample: String = DEFAULT_PREVIEW_SAMPLE
	) {
		playbackActive = active
		playbackPlaying = isPlaying
		playbackDisplayText = displayText?.trim()?.takeIf { it.isNotEmpty() }
		currentFallbackSample = fallbackSample.trim().ifBlank { DEFAULT_PREVIEW_SAMPLE }
		if (!active) {
			cancelPreviewState()
		}
		renderOverlay()
	}

	fun triggerPreview(fallbackSample: String = DEFAULT_PREVIEW_SAMPLE) {
		if (!started) return
		previewSample = fallbackSample.trim().ifBlank { DEFAULT_PREVIEW_SAMPLE }
		isPreviewActive = true
		previewHideJob?.cancel()
		previewHideJob = scope.launch {
			delay(PREVIEW_DURATION_MS)
			isPreviewActive = false
			renderOverlay()
		}
		renderOverlay()
	}

	fun hide() {
		playbackActive = false
		playbackPlaying = false
		playbackDisplayText = null
		cancelPreviewState()
		removeOverlay()
	}

	fun release() {
		if (!started && overlayView == null && !callbacksRegistered) return
		started = false
		prefsJob?.cancel()
		prefsJob = null
		previewFlowJob?.cancel()
		previewFlowJob = null
		cancelPreviewState()
		if (callbacksRegistered) {
			runCatching { context.unregisterComponentCallbacks(componentCallbacks) }
			callbacksRegistered = false
		}
		removeOverlay()
	}

	private fun cancelPreviewState() {
		previewHideJob?.cancel()
		previewHideJob = null
		isPreviewActive = false
	}

	private fun updateConfigurationFlags(config: Configuration) {
		isLandscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
		isNightMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
	}

	private fun renderOverlay() {
		if (!started) {
			removeOverlay()
			return
		}
		if (!preferenceManager.statusBarLyricsEnabled ||
			preferenceManager.statusBarLyricsMode != StatusBarLyricsMode.Overlay
		) {
			cancelPreviewState()
			removeOverlay()
			return
		}
		if (!Settings.canDrawOverlays(context)) {
			removeOverlay()
			return
		}
		if (preferenceManager.statusBarLyricsHideInLandscape && isLandscape) {
			removeOverlay()
			return
		}

		val textToRender = resolveTextToDisplay()
		if (textToRender == null) {
			removeOverlay()
			return
		}

		val isNewView = overlayView == null
		val view = overlayView ?: StatusBarLyricsTextView(context).also { overlayView = it }

		val bgAlpha = preferenceManager.statusBarLyricsBgAlpha.coerceIn(0f, 0.85f)
		val colors = resolveColors(
			autoColor = preferenceManager.statusBarLyricsAutoColor,
			colorHex = preferenceManager.statusBarLyricsColorHex,
			bgAlpha = bgAlpha
		)

		view.applyStyle(
			fontSizeSp = preferenceManager.statusBarLyricsFontSizeSp,
			bold = preferenceManager.statusBarLyricsBold,
			textAlign = preferenceManager.statusBarLyricsAlign,
			textColor = colors.textColor,
			strokeEnabled = preferenceManager.statusBarLyricsStrokeEnabled,
			strokeColor = colors.strokeColor,
			bgAlpha = bgAlpha,
			useLightBackground = colors.useLightBackground,
			marqueeEnabled = preferenceManager.statusBarLyricsMarqueeEnabled,
			marqueeSpeed = preferenceManager.statusBarLyricsMarqueeSpeed
		)
		view.setLyricText(textToRender)

		val rect = computeLayoutRect(contentHeightPx = view.measureDesiredHeightPx())
		val existingParams = layoutParams
		if (isNewView || existingParams == null) {
			val params = createLayoutParams(rect)
			layoutParams = params
			runCatching {
				windowManager.addView(view, params)
			}.onFailure {
				removeOverlay()
			}
		} else {
			val needsLayoutUpdate = existingParams.x != rect.x ||
				existingParams.y != rect.y ||
				existingParams.width != rect.width ||
				existingParams.height != rect.height ||
				existingParams.flags != OVERLAY_FLAGS ||
				existingParams.alpha != OVERLAY_ALPHA
			if (needsLayoutUpdate) {
				existingParams.x = rect.x
				existingParams.y = rect.y
				existingParams.width = rect.width
				existingParams.height = rect.height
				existingParams.flags = OVERLAY_FLAGS
				existingParams.alpha = OVERLAY_ALPHA
				runCatching {
					windowManager.updateViewLayout(view, existingParams)
				}
			}
		}
	}

	private fun resolveTextToDisplay(): String? {
		if (isPreviewActive) {
			return playbackDisplayText
				?: currentFallbackSample.takeIf { it.isNotBlank() }
				?: previewSample
		}
		if (!playbackActive) return null
		if (preferenceManager.statusBarLyricsHideWhenPaused && !playbackPlaying) {
			return null
		}
		return playbackDisplayText
	}

	private fun resolveColors(
		autoColor: Boolean,
		colorHex: String,
		bgAlpha: Float
	): ResolvedColors {
		if (autoColor) {
			if (bgAlpha >= 0.35f || isNightMode) {
				return ResolvedColors(
					textColor = Color.WHITE,
					strokeColor = if (bgAlpha >= 0.35f) PILL_STROKE_COLOR else DARK_MODE_STROKE_COLOR,
					useLightBackground = false
				)
			}
			return ResolvedColors(
				textColor = LIGHT_MODE_INK_COLOR,
				strokeColor = LIGHT_MODE_STROKE_COLOR,
				useLightBackground = true
			)
		}

		val customColor = parseColorOrDefault(colorHex, Color.WHITE)
		val strokeColor = if (isDarkColor(customColor)) {
			LIGHT_MODE_STROKE_COLOR
		} else {
			DARK_MODE_STROKE_COLOR
		}
		return ResolvedColors(
			textColor = customColor,
			strokeColor = strokeColor,
			useLightBackground = false
		)
	}

	private fun computeLayoutRect(contentHeightPx: Int): StatusBarLyricsLayoutRect {
		val metrics = context.resources.displayMetrics
		val density = metrics.density.coerceAtLeast(1f)
		val (screenWidth, screenHeight, statusBarHeight) = readScreenMetrics(density)
		return StatusBarLyricsLayoutCalculator.calculate(
			StatusBarLyricsLayoutInput(
				screenWidthPx = screenWidth,
				screenHeightPx = screenHeight,
				density = density,
				statusBarHeightPx = statusBarHeight,
				anchor = preferenceManager.statusBarLyricsAnchor,
				offsetXDp = preferenceManager.statusBarLyricsOffsetXDp,
				offsetYDp = preferenceManager.statusBarLyricsOffsetYDp,
				widthFraction = preferenceManager.statusBarLyricsWidthFraction,
				contentHeightPx = contentHeightPx
			)
		)
	}

	private fun readScreenMetrics(density: Float): Triple<Int, Int, Int> {
		val resourceStatusBarHeight = readStatusBarHeightResourcePx()
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
			val windowMetrics = windowManager.currentWindowMetrics
			val bounds = windowMetrics.bounds
			val insetTop = windowMetrics.windowInsets
				.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())
				.top
			val statusBarHeight = insetTop.takeIf { it > 0 }
				?: resourceStatusBarHeight.takeIf { it > 0 }
				?: (24f * density).toInt()
			return Triple(
				bounds.width().coerceAtLeast(1),
				bounds.height().coerceAtLeast(1),
				statusBarHeight
			)
		}

		val size = Point()
		val hasRealSize = runCatching {
			@Suppress("DEPRECATION")
			windowManager.defaultDisplay?.getRealSize(size)
			size.x > 0 && size.y > 0
		}.getOrDefault(false)

		val displayMetrics = context.resources.displayMetrics
		val screenWidth = if (hasRealSize) size.x else displayMetrics.widthPixels.coerceAtLeast(1)
		val screenHeight = if (hasRealSize) size.y else displayMetrics.heightPixels.coerceAtLeast(1)
		val statusBarHeight = resourceStatusBarHeight.takeIf { it > 0 } ?: (24f * density).toInt()
		return Triple(screenWidth, screenHeight, statusBarHeight)
	}

	private fun readStatusBarHeightResourcePx(): Int {
		return runCatching {
			val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
			if (resId > 0) context.resources.getDimensionPixelSize(resId) else 0
		}.getOrDefault(0)
	}

	private fun createLayoutParams(rect: StatusBarLyricsLayoutRect): WindowManager.LayoutParams {
		val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
		} else {
			@Suppress("DEPRECATION")
			WindowManager.LayoutParams.TYPE_PHONE
		}
		return WindowManager.LayoutParams(
			rect.width,
			rect.height,
			windowType,
			OVERLAY_FLAGS,
			PixelFormat.TRANSLUCENT
		).apply {
			gravity = Gravity.TOP or Gravity.START
			x = rect.x
			y = rect.y
			alpha = OVERLAY_ALPHA
			title = "MeloKeepStatusBarLyrics"
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
				layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
					WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
				} else {
					WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
				}
			}
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
				fitInsetsTypes = 0
			}
		}
	}

	private fun removeOverlay() {
		val view = overlayView ?: return
		view.clearAndStop()
		runCatching {
			windowManager.removeViewImmediate(view)
		}
		overlayView = null
		layoutParams = null
	}

	private fun parseColorOrDefault(rawHex: String, fallback: Int): Int {
		val clean = rawHex.trim().removePrefix("#")
		if (clean.length != 6 && clean.length != 8) return fallback
		return runCatching {
			Color.parseColor("#$clean")
		}.getOrDefault(fallback)
	}

	private fun isDarkColor(color: Int): Boolean {
		val r = Color.red(color) / 255.0
		val g = Color.green(color) / 255.0
		val b = Color.blue(color) / 255.0
		val luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b
		return luminance < 0.35
	}
}
