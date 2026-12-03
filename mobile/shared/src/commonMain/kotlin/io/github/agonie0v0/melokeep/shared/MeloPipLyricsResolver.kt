package io.github.agonie0v0.melokeep.shared

data class MeloPipLyricLine(
	val timeMs: Long?,
	val text: String,
)

data class MeloPipResolvedLines(
	val primary: String,
	val secondary: String,
)

object MeloPipLyricsResolver {
	const val DEFAULT_FONT_SIZE_PT = 18f
	const val MIN_FONT_SIZE_PT = 14f
	const val MAX_FONT_SIZE_PT = 26f

	const val DEFAULT_BG_ALPHA = 0.88f
	const val MIN_BG_ALPHA = 0.35f
	const val MAX_BG_ALPHA = 1.0f

	const val DEFAULT_ALIGN = "center"
	const val DEFAULT_BG_STYLE = "dark"
	const val DEFAULT_MARQUEE_SPEED = "normal"
	const val DEFAULT_COLOR_HEX = "#FFFFFF"

	const val DEFAULT_EMPTY_LYRICS_TEXT = "♪ 暂无歌词"
	const val DEFAULT_INTRO_LYRICS_TEXT = "♪ …"
	const val DEFAULT_FALLBACK_TITLE = "MeloKeep"

	fun resolve(
		lines: List<MeloPipLyricLine>,
		synced: Boolean,
		positionMs: Long,
		offsetMs: Int = 0,
		trackTitle: String = "",
		trackArtist: String = "",
		doubleLine: Boolean = false,
		showTitleFallback: Boolean = true,
	): MeloPipResolvedLines {
		val safeTitle = trackTitle.trim().ifEmpty { DEFAULT_FALLBACK_TITLE }
		val safeArtist = trackArtist.trim()

		val timedLines = if (synced) {
			lines.mapNotNull { line ->
				val timeMs = line.timeMs ?: return@mapNotNull null
				val cleanText = line.text.trim()
				if (cleanText.isEmpty()) null else MeloPipLyricLine(timeMs = timeMs, text = cleanText)
			}.sortedBy { it.timeMs!! }
		} else {
			emptyList()
		}

		if (timedLines.isNotEmpty()) {
			val effectiveMs = (positionMs + offsetMs.toLong()).coerceAtLeast(0L)
			val activeIndex = timedLines.indexOfLast { it.timeMs!! <= effectiveMs }
			if (activeIndex >= 0) {
				val primary = timedLines[activeIndex].text
				val secondary = if (doubleLine) {
					timedLines.getOrNull(activeIndex + 1)?.text.orEmpty()
				} else {
					""
				}
				return MeloPipResolvedLines(primary = primary, secondary = secondary)
			}
			return if (showTitleFallback) {
				MeloPipResolvedLines(
					primary = safeTitle,
					secondary = if (doubleLine) safeArtist else "",
				)
			} else {
				MeloPipResolvedLines(primary = DEFAULT_INTRO_LYRICS_TEXT, secondary = "")
			}
		}

		val plainLines = lines.mapNotNull { it.text.trim().takeIf(String::isNotEmpty) }
		if (showTitleFallback) {
			return MeloPipResolvedLines(
				primary = safeTitle,
				secondary = if (doubleLine) safeArtist else "",
			)
		}
		if (plainLines.isNotEmpty()) {
			return MeloPipResolvedLines(
				primary = plainLines.first(),
				secondary = if (doubleLine) plainLines.getOrNull(1).orEmpty() else "",
			)
		}
		return MeloPipResolvedLines(primary = DEFAULT_EMPTY_LYRICS_TEXT, secondary = "")
	}

	fun sanitizeFontSizePt(value: Float): Float =
		if (!value.isFinite()) DEFAULT_FONT_SIZE_PT else value.coerceIn(MIN_FONT_SIZE_PT, MAX_FONT_SIZE_PT)

	fun sanitizeBgAlpha(value: Float): Float =
		if (!value.isFinite()) DEFAULT_BG_ALPHA else value.coerceIn(MIN_BG_ALPHA, MAX_BG_ALPHA)

	fun sanitizeAlign(value: String): String = when (value.trim().lowercase()) {
		"start" -> "start"
		"center" -> "center"
		"end" -> "end"
		else -> DEFAULT_ALIGN
	}

	fun sanitizeBgStyle(value: String): String = when (value.trim().lowercase()) {
		"dark" -> "dark"
		"translucent" -> "translucent"
		"light" -> "light"
		else -> DEFAULT_BG_STYLE
	}

	fun sanitizeMarqueeSpeed(value: String): String = when (value.trim().lowercase()) {
		"slow" -> "slow"
		"normal" -> "normal"
		"fast" -> "fast"
		else -> DEFAULT_MARQUEE_SPEED
	}

	fun sanitizeHexColor(value: String, fallback: String = DEFAULT_COLOR_HEX): String {
		val normalizedFallback = normalizeSixDigitHexOrNull(fallback) ?: DEFAULT_COLOR_HEX
		return normalizeSixDigitHexOrNull(value) ?: normalizedFallback
	}

	private fun normalizeSixDigitHexOrNull(raw: String): String? {
		val clean = raw.trim().removePrefix("#").uppercase()
		if (clean.length != 6) return null
		if (!clean.all { it in '0'..'9' || it in 'A'..'F' }) return null
		return "#$clean"
	}
}
