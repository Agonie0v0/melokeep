/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.statusbar

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.View
import paige.navic.domain.model.settings.StatusBarLyricsMarqueeSpeed
import paige.navic.domain.model.settings.StatusBarLyricsTextAlign
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Lightweight single-line custom View that draws status bar lyrics with optional dual-layer
 * outline, capsule pill background, horizontal alignment, and smooth choreographer marquee.
 */
class StatusBarLyricsTextView(context: Context) : View(context) {

	private companion object {
		const val START_PAUSE_MS = 450L
		const val END_PAUSE_MS = 650L
		const val MIN_SCROLL_DURATION_MS = 300L
		const val DEFAULT_STROKE_COLOR = 0xB3000000.toInt()
	}

	private var lyricText: String = ""
	private var ellipsizedText: String = ""
	private var measuredTextWidth: Float = 0f

	private var fontSizeSp: Float = 12.5f
	private var bold: Boolean = true
	private var textAlign: StatusBarLyricsTextAlign = StatusBarLyricsTextAlign.Start
	private var textColor: Int = Color.WHITE
	private var strokeEnabled: Boolean = true
	private var strokeColor: Int = DEFAULT_STROKE_COLOR
	private var bgAlpha: Float = 0f
	private var useLightBackground: Boolean = false
	private var marqueeEnabled: Boolean = true
	private var marqueeSpeed: StatusBarLyricsMarqueeSpeed = StatusBarLyricsMarqueeSpeed.Normal

	private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
		style = Paint.Style.FILL
		isSubpixelText = true
	}
	private val strokePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
		style = Paint.Style.STROKE
		strokeJoin = Paint.Join.ROUND
		strokeCap = Paint.Cap.ROUND
		isSubpixelText = true
	}
	private val haloPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
		style = Paint.Style.STROKE
		strokeJoin = Paint.Join.ROUND
		strokeCap = Paint.Cap.ROUND
		isSubpixelText = true
	}
	private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		style = Paint.Style.FILL
	}
	private val bgBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		style = Paint.Style.STROKE
	}
	private val leftFadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
	}
	private val rightFadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
	}
	private val pillRect = RectF()

	private var horizontalPadPx: Float = 0f
	private var availableWidthPx: Float = 0f
	private var overflowPx: Float = 0f
	private var needsMarquee: Boolean = false
	private var fadeWidthPx: Float = 0f

	private var scrollOffsetPx: Float = 0f
	private var scrollDurationMs: Long = MIN_SCROLL_DURATION_MS
	private var scrollStartNanos: Long = 0L
	private var isFrameCallbackPosted: Boolean = false
	private var isPauseCallbackPosted: Boolean = false

	private val choreographer: Choreographer by lazy(LazyThreadSafetyMode.NONE) {
		Choreographer.getInstance()
	}

	private val startScrollRunnable = Runnable {
		isPauseCallbackPosted = false
		if (!canAnimateMarquee()) return@Runnable
		scrollStartNanos = 0L
		postMarqueeFrameCallback()
	}

	private val restartMarqueeRunnable = Runnable {
		isPauseCallbackPosted = false
		if (!canAnimateMarquee()) return@Runnable
		scrollOffsetPx = 0f
		invalidate()
		isPauseCallbackPosted = true
		postDelayed(startScrollRunnable, START_PAUSE_MS)
	}

	private val frameCallback = object : Choreographer.FrameCallback {
		override fun doFrame(frameTimeNanos: Long) {
			isFrameCallbackPosted = false
			if (!canAnimateMarquee()) {
				stopMarquee()
				return
			}
			if (scrollStartNanos == 0L) {
				scrollStartNanos = frameTimeNanos
			}
			val elapsedMs = ((frameTimeNanos - scrollStartNanos) / 1_000_000L).coerceAtLeast(0L)
			val duration = scrollDurationMs.coerceAtLeast(MIN_SCROLL_DURATION_MS)
			val progress = (elapsedMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
			scrollOffsetPx = overflowPx * progress
			invalidate()

			if (progress < 1f) {
				postMarqueeFrameCallback()
			} else {
				isPauseCallbackPosted = true
				postDelayed(restartMarqueeRunnable, END_PAUSE_MS)
			}
		}
	}

	init {
		isFocusable = false
		isFocusableInTouchMode = false
		isClickable = false
		importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
		syncPaints()
	}

	fun setLyricText(rawText: String) {
		val normalized = rawText
			.replace('\r', ' ')
			.replace('\n', ' ')
			.trim()
		if (normalized == lyricText) return

		lyricText = normalized
		stopMarquee()
		recomputeTextMetrics()
		startMarqueeIfNeeded()
		invalidate()
	}

	fun applyStyle(
		fontSizeSp: Float,
		bold: Boolean,
		textAlign: StatusBarLyricsTextAlign,
		textColor: Int,
		strokeEnabled: Boolean,
		strokeColor: Int,
		bgAlpha: Float,
		useLightBackground: Boolean,
		marqueeEnabled: Boolean,
		marqueeSpeed: StatusBarLyricsMarqueeSpeed
	) {
		val clampedSize = fontSizeSp.coerceIn(8f, 28f)
		val clampedBgAlpha = bgAlpha.coerceIn(0f, 0.85f)
		val geometryChanged = this.fontSizeSp != clampedSize ||
			this.bold != bold ||
			(this.bgAlpha > 0f) != (clampedBgAlpha > 0f) ||
			this.marqueeEnabled != marqueeEnabled ||
			this.marqueeSpeed != marqueeSpeed

		val changed = geometryChanged ||
			this.textAlign != textAlign ||
			this.textColor != textColor ||
			this.strokeEnabled != strokeEnabled ||
			this.strokeColor != strokeColor ||
			this.bgAlpha != clampedBgAlpha ||
			this.useLightBackground != useLightBackground

		if (!changed) return

		this.fontSizeSp = clampedSize
		this.bold = bold
		this.textAlign = textAlign
		this.textColor = textColor
		this.strokeEnabled = strokeEnabled
		this.strokeColor = strokeColor
		this.bgAlpha = clampedBgAlpha
		this.useLightBackground = useLightBackground
		this.marqueeEnabled = marqueeEnabled
		this.marqueeSpeed = marqueeSpeed

		syncPaints()
		if (geometryChanged) {
			stopMarquee()
			recomputeTextMetrics()
			updateFadeShaders()
			startMarqueeIfNeeded()
		}
		invalidate()
	}

	fun measureDesiredHeightPx(): Int {
		val fm = textPaint.fontMetrics
		val textHeight = (fm.descent - fm.ascent).coerceAtLeast(1f)
		val verticalPadding = dpToPx(if (bgAlpha > 0f) 4.5f else 3f) * 2f
		return ceil(textHeight + verticalPadding).toInt().coerceAtLeast(ceil(dpToPx(20f)).toInt())
	}

	fun clearAndStop() {
		lyricText = ""
		ellipsizedText = ""
		measuredTextWidth = 0f
		stopMarquee()
		invalidate()
	}

	override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
		val desiredWidth = ceil(measuredTextWidth + dpToPx(16f)).toInt().coerceAtLeast(suggestedMinimumWidth)
		val desiredHeight = measureDesiredHeightPx().coerceAtLeast(suggestedMinimumHeight)
		setMeasuredDimension(
			resolveSize(desiredWidth, widthMeasureSpec),
			resolveSize(desiredHeight, heightMeasureSpec)
		)
	}

	override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
		super.onSizeChanged(w, h, oldw, oldh)
		if (w != oldw || h != oldh) {
			stopMarquee()
			recomputeTextMetrics()
			updateFadeShaders()
			startMarqueeIfNeeded()
		}
	}

	override fun onAttachedToWindow() {
		super.onAttachedToWindow()
		startMarqueeIfNeeded()
	}

	override fun onDetachedFromWindow() {
		stopMarquee()
		super.onDetachedFromWindow()
	}

	override fun onVisibilityChanged(changedView: View, visibility: Int) {
		super.onVisibilityChanged(changedView, visibility)
		if (visibility == VISIBLE) {
			startMarqueeIfNeeded()
		} else {
			stopMarquee()
		}
	}

	override fun onDraw(canvas: Canvas) {
		super.onDraw(canvas)
		if (lyricText.isEmpty() || width <= 0 || height <= 0) return

		val fm = textPaint.fontMetrics
		val centerY = height / 2f
		val baselineY = centerY - (fm.ascent + fm.descent) / 2f
		val contentLeft = horizontalPadPx
		val contentRight = (width - horizontalPadPx).coerceAtLeast(contentLeft)

		if (bgAlpha > 0f) {
			drawCapsuleBackground(canvas, fm, contentLeft, contentRight)
		}

		if (!needsMarquee) {
			val textToDraw = ellipsizedText
			if (textToDraw.isEmpty()) return
			val drawWidth = textPaint.measureText(textToDraw)
			val drawX = computeAlignedStartX(contentLeft, contentRight, drawWidth)
			canvas.save()
			canvas.clipRect(contentLeft, 0f, contentRight, height.toFloat())
			drawStyledText(canvas, textToDraw, drawX, baselineY)
			canvas.restore()
			return
		}

		val drawX = contentLeft - scrollOffsetPx
		val fadeLeft = fadeWidthPx > 1f && scrollOffsetPx > 0.5f
		val fadeRight = fadeWidthPx > 1f && scrollOffsetPx < overflowPx - 0.5f

		if (fadeLeft || fadeRight) {
			val layerId = canvas.saveLayer(contentLeft, 0f, contentRight, height.toFloat(), null)
			drawStyledText(canvas, lyricText, drawX, baselineY)
			if (fadeLeft) {
				canvas.drawRect(contentLeft, 0f, contentLeft + fadeWidthPx, height.toFloat(), leftFadePaint)
			}
			if (fadeRight) {
				canvas.drawRect(contentRight - fadeWidthPx, 0f, contentRight, height.toFloat(), rightFadePaint)
			}
			canvas.restoreToCount(layerId)
		} else {
			canvas.save()
			canvas.clipRect(contentLeft, 0f, contentRight, height.toFloat())
			drawStyledText(canvas, lyricText, drawX, baselineY)
			canvas.restore()
		}
	}

	private fun drawCapsuleBackground(
		canvas: Canvas,
		fm: Paint.FontMetrics,
		contentLeft: Float,
		contentRight: Float
	) {
		val textHeight = (fm.descent - fm.ascent).coerceAtLeast(1f)
		val pillPadV = dpToPx(3.5f)
		val pillHeight = minOf(height.toFloat(), textHeight + pillPadV * 2f)
		val pillTop = (height - pillHeight) / 2f
		val pillBottom = pillTop + pillHeight
		val pillPadH = dpToPx(8f)

		if (needsMarquee) {
			pillRect.set(0f, pillTop, width.toFloat(), pillBottom)
		} else {
			val drawnWidth = textPaint.measureText(ellipsizedText).coerceAtMost(availableWidthPx)
			val textX = computeAlignedStartX(contentLeft, contentRight, drawnWidth)
			pillRect.set(
				(textX - pillPadH).coerceAtLeast(0f),
				pillTop,
				(textX + drawnWidth + pillPadH).coerceAtMost(width.toFloat()),
				pillBottom
			)
		}

		val cornerRadius = pillHeight / 2f
		canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, bgPaint)
		if (bgBorderPaint.alpha > 0) {
			val inset = bgBorderPaint.strokeWidth / 2f
			pillRect.inset(inset, inset)
			canvas.drawRoundRect(pillRect, cornerRadius, cornerRadius, bgBorderPaint)
		}
	}

	private fun computeAlignedStartX(
		contentLeft: Float,
		contentRight: Float,
		drawnWidth: Float
	): Float {
		return when (textAlign) {
			StatusBarLyricsTextAlign.Start -> contentLeft
			StatusBarLyricsTextAlign.Center ->
				contentLeft + ((availableWidthPx - drawnWidth).coerceAtLeast(0f) / 2f)
			StatusBarLyricsTextAlign.End ->
				(contentRight - drawnWidth).coerceAtLeast(contentLeft)
		}
	}

	private fun drawStyledText(canvas: Canvas, text: String, x: Float, baselineY: Float) {
		if (strokeEnabled) {
			canvas.drawText(text, x, baselineY, haloPaint)
			canvas.drawText(text, x, baselineY, strokePaint)
		}
		canvas.drawText(text, x, baselineY, textPaint)
	}

	private fun syncPaints() {
		val density = resources.displayMetrics.density.coerceAtLeast(1f)
		val textSizePx = TypedValue.applyDimension(
			TypedValue.COMPLEX_UNIT_SP,
			fontSizeSp,
			resources.displayMetrics
		)
		val tf = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)

		textPaint.textSize = textSizePx
		textPaint.typeface = tf
		textPaint.color = textColor

		strokePaint.textSize = textSizePx
		strokePaint.typeface = tf
		strokePaint.color = strokeColor
		strokePaint.strokeWidth = (textSizePx * 0.085f).coerceIn(1.2f, 2.2f * density)

		val strokeAlpha = Color.alpha(strokeColor)
		val haloAlpha = (strokeAlpha * 0.34f).roundToInt().coerceIn(0, 255)
		haloPaint.textSize = textSizePx
		haloPaint.typeface = tf
		haloPaint.color = Color.argb(
			haloAlpha,
			Color.red(strokeColor),
			Color.green(strokeColor),
			Color.blue(strokeColor)
		)
		haloPaint.strokeWidth = (textSizePx * 0.16f).coerceIn(2.2f, 3.8f * density)

		val bgAlphaInt = (bgAlpha * 255f).roundToInt().coerceIn(0, 220)
		if (useLightBackground) {
			bgPaint.color = Color.argb(bgAlphaInt, 255, 255, 255)
			bgBorderPaint.color = Color.argb((bgAlphaInt * 0.22f).roundToInt(), 0, 0, 0)
		} else {
			bgPaint.color = Color.argb(bgAlphaInt, 18, 20, 26)
			bgBorderPaint.color = Color.argb((bgAlphaInt * 0.28f).roundToInt(), 255, 255, 255)
		}
		bgBorderPaint.strokeWidth = dpToPx(0.75f).coerceAtLeast(1f)
	}

	private fun recomputeTextMetrics() {
		val minPad = if (bgAlpha > 0f) dpToPx(8f) else maxOf(dpToPx(2f), haloPaint.strokeWidth * 0.6f)
		horizontalPadPx = if (width > 0) minPad.coerceAtMost(width / 3f) else minPad
		availableWidthPx = (width - horizontalPadPx * 2f).coerceAtLeast(0f)
		measuredTextWidth = if (lyricText.isEmpty()) 0f else textPaint.measureText(lyricText)
		overflowPx = (measuredTextWidth - availableWidthPx).coerceAtLeast(0f)
		needsMarquee = marqueeEnabled && lyricText.isNotEmpty() && availableWidthPx > 0f && overflowPx > 1f

		if (needsMarquee) {
			ellipsizedText = lyricText
			val density = resources.displayMetrics.density.coerceAtLeast(1f)
			val speedPxPerSec = (marqueeSpeed.dpPerSecond * density).coerceAtLeast(1f)
			scrollDurationMs = ((overflowPx / speedPxPerSec) * 1000f)
				.roundToLong()
				.coerceAtLeast(MIN_SCROLL_DURATION_MS)
		} else {
			scrollDurationMs = MIN_SCROLL_DURATION_MS
			ellipsizedText = if (lyricText.isEmpty() || availableWidthPx <= 0f) {
				""
			} else if (measuredTextWidth > availableWidthPx) {
				TextUtils.ellipsize(lyricText, textPaint, availableWidthPx, TextUtils.TruncateAt.END).toString()
			} else {
				lyricText
			}
		}
	}

	private fun updateFadeShaders() {
		if (width <= 0 || availableWidthPx <= 0f) {
			fadeWidthPx = 0f
			leftFadePaint.shader = null
			rightFadePaint.shader = null
			return
		}
		val contentLeft = horizontalPadPx
		val contentRight = (width - horizontalPadPx).coerceAtLeast(contentLeft)
		fadeWidthPx = minOf(dpToPx(10f), availableWidthPx * 0.14f)
		if (fadeWidthPx <= 1f) {
			fadeWidthPx = 0f
			leftFadePaint.shader = null
			rightFadePaint.shader = null
			return
		}
		leftFadePaint.shader = LinearGradient(
			contentLeft,
			0f,
			contentLeft + fadeWidthPx,
			0f,
			0x00000000,
			0xFF000000.toInt(),
			Shader.TileMode.CLAMP
		)
		rightFadePaint.shader = LinearGradient(
			contentRight - fadeWidthPx,
			0f,
			contentRight,
			0f,
			0xFF000000.toInt(),
			0x00000000,
			Shader.TileMode.CLAMP
		)
	}

	private fun canAnimateMarquee(): Boolean {
		return isAttachedToWindow && visibility == VISIBLE && needsMarquee
	}

	private fun startMarqueeIfNeeded() {
		if (!canAnimateMarquee()) return
		if (isFrameCallbackPosted || isPauseCallbackPosted) return
		scrollOffsetPx = 0f
		scrollStartNanos = 0L
		isPauseCallbackPosted = true
		postDelayed(startScrollRunnable, START_PAUSE_MS)
	}

	private fun postMarqueeFrameCallback() {
		if (isFrameCallbackPosted) return
		isFrameCallbackPosted = true
		choreographer.postFrameCallback(frameCallback)
	}

	private fun stopMarquee() {
		if (isPauseCallbackPosted) {
			removeCallbacks(startScrollRunnable)
			removeCallbacks(restartMarqueeRunnable)
			isPauseCallbackPosted = false
		}
		if (isFrameCallbackPosted) {
			choreographer.removeFrameCallback(frameCallback)
			isFrameCallbackPosted = false
		}
		scrollOffsetPx = 0f
		scrollStartNanos = 0L
	}

	private fun dpToPx(dp: Float): Float {
		return TypedValue.applyDimension(
			TypedValue.COMPLEX_UNIT_DIP,
			dp,
			resources.displayMetrics
		)
	}
}
