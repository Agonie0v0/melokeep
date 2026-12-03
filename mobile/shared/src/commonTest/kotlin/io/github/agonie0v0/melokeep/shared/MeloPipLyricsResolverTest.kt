package io.github.agonie0v0.melokeep.shared

import kotlin.test.Test
import kotlin.test.assertEquals

class MeloPipLyricsResolverTest {

	private val sampleSyncedLines = listOf(
		MeloPipLyricLine(timeMs = 10_000L, text = "第一句歌词"),
		MeloPipLyricLine(timeMs = 15_000L, text = "   "),
		MeloPipLyricLine(timeMs = 20_000L, text = "第二句歌词"),
		MeloPipLyricLine(timeMs = 30_000L, text = "第三句歌词"),
	)

	@Test
	fun resolveSyncedLyricsMatchesTimestampsAndPositiveNegativeOffsets() {
		// 精确命中时间戳并跳过空白歌词行
		val exact = MeloPipLyricsResolver.resolve(
			lines = sampleSyncedLines,
			synced = true,
			positionMs = 10_000L,
			offsetMs = 0,
			trackTitle = "夜曲",
			trackArtist = "周杰伦",
			doubleLine = false,
			showTitleFallback = true,
		)
		assertEquals(MeloPipResolvedLines(primary = "第一句歌词", secondary = ""), exact)

		// 处于第一句与第二句之间时仍命中第一句（跳过中间的空白行）
		val between = MeloPipLyricsResolver.resolve(
			lines = sampleSyncedLines,
			synced = true,
			positionMs = 18_500L,
			offsetMs = 0,
			trackTitle = "夜曲",
			trackArtist = "周杰伦",
			doubleLine = false,
			showTitleFallback = true,
		)
		assertEquals(MeloPipResolvedLines(primary = "第一句歌词", secondary = ""), between)

		// 正偏移使 effectiveMs 提前跨过 20_000L，命中第二句
		val positiveOffset = MeloPipLyricsResolver.resolve(
			lines = sampleSyncedLines,
			synced = true,
			positionMs = 18_500L,
			offsetMs = 1_500,
			trackTitle = "夜曲",
			trackArtist = "周杰伦",
			doubleLine = false,
			showTitleFallback = true,
		)
		assertEquals(MeloPipResolvedLines(primary = "第二句歌词", secondary = ""), positiveOffset)

		// 负偏移将 effectiveMs 拉回 19_500L，回退到第一句；超大负偏移钳制至 0L 不越界
		val negativeOffset = MeloPipLyricsResolver.resolve(
			lines = sampleSyncedLines,
			synced = true,
			positionMs = 21_000L,
			offsetMs = -1_500,
			trackTitle = "夜曲",
			trackArtist = "周杰伦",
			doubleLine = false,
			showTitleFallback = true,
		)
		assertEquals(MeloPipResolvedLines(primary = "第一句歌词", secondary = ""), negativeOffset)

		val clampedToZero = MeloPipLyricsResolver.resolve(
			lines = sampleSyncedLines,
			synced = true,
			positionMs = 1_000L,
			offsetMs = -5_000,
			trackTitle = "夜曲",
			trackArtist = "周杰伦",
			doubleLine = false,
			showTitleFallback = true,
		)
		assertEquals(MeloPipResolvedLines(primary = "夜曲", secondary = ""), clampedToZero)
	}

	@Test
	fun resolveDoubleLinePreviewShowsNextNonEmptyLineAndEmptyAtEnd() {
		// 无序输入也应按时间戳排序后取下一条非空行
		val unsorted = listOf(
			MeloPipLyricLine(timeMs = 30_000L, text = "终句"),
			MeloPipLyricLine(timeMs = 5_000L, text = "首句"),
			MeloPipLyricLine(timeMs = 12_000L, text = ""),
			MeloPipLyricLine(timeMs = 15_000L, text = "次句"),
		)

		val mid = MeloPipLyricsResolver.resolve(
			lines = unsorted,
			synced = true,
			positionMs = 6_000L,
			offsetMs = 0,
			trackTitle = "Test",
			trackArtist = "Artist",
			doubleLine = true,
			showTitleFallback = true,
		)
		assertEquals(MeloPipResolvedLines(primary = "首句", secondary = "次句"), mid)

		val last = MeloPipLyricsResolver.resolve(
			lines = unsorted,
			synced = true,
			positionMs = 35_000L,
			offsetMs = 0,
			trackTitle = "Test",
			trackArtist = "Artist",
			doubleLine = true,
			showTitleFallback = true,
		)
		assertEquals(MeloPipResolvedLines(primary = "终句", secondary = ""), last)
	}

	@Test
	fun resolveIntroAndEmptyLyricsRespectsShowTitleFallback() {
		// 前奏阶段启用歌名兜底 + 双行歌手名
		val introWithFallback = MeloPipLyricsResolver.resolve(
			lines = sampleSyncedLines,
			synced = true,
			positionMs = 3_000L,
			offsetMs = 0,
			trackTitle = "  晴天  ",
			trackArtist = "  周杰伦  ",
			doubleLine = true,
			showTitleFallback = true,
		)
		assertEquals(MeloPipResolvedLines(primary = "晴天", secondary = "周杰伦"), introWithFallback)

		// 歌名为空时回退为 "MeloKeep"
		val blankTitleFallback = MeloPipLyricsResolver.resolve(
			lines = emptyList(),
			synced = false,
			positionMs = 0L,
			offsetMs = 0,
			trackTitle = "   ",
			trackArtist = "未知歌手",
			doubleLine = false,
			showTitleFallback = true,
		)
		assertEquals(MeloPipResolvedLines(primary = "MeloKeep", secondary = ""), blankTitleFallback)

		// 关闭兜底且无歌词时返回 "♪ 暂无歌词"
		val noLyricsNoFallback = MeloPipLyricsResolver.resolve(
			lines = listOf(MeloPipLyricLine(timeMs = null, text = "   ")),
			synced = false,
			positionMs = 0L,
			offsetMs = 0,
			trackTitle = "晴天",
			trackArtist = "周杰伦",
			doubleLine = true,
			showTitleFallback = false,
		)
		assertEquals(MeloPipResolvedLines(primary = "♪ 暂无歌词", secondary = ""), noLyricsNoFallback)

		// 前奏阶段关闭兜底时不显示歌名
		val introNoFallback = MeloPipLyricsResolver.resolve(
			lines = sampleSyncedLines,
			synced = true,
			positionMs = 3_000L,
			offsetMs = 0,
			trackTitle = "晴天",
			trackArtist = "周杰伦",
			doubleLine = true,
			showTitleFallback = false,
		)
		assertEquals(MeloPipResolvedLines(primary = "♪ …", secondary = ""), introNoFallback)
	}

	@Test
	fun resolveUnsyncedLyricsHandlesFallbackAndPlainLines() {
		val unsyncedLines = listOf(
			MeloPipLyricLine(timeMs = 1_000L, text = "纯文本第一行"),
			MeloPipLyricLine(timeMs = null, text = "纯文本第二行"),
		)

		// synced = false 时不匹配时间戳；开启歌名兜底时回退为歌名/歌手
		val withFallback = MeloPipLyricsResolver.resolve(
			lines = unsyncedLines,
			synced = false,
			positionMs = 5_000L,
			offsetMs = 0,
			trackTitle = "稻香",
			trackArtist = "周杰伦",
			doubleLine = true,
			showTitleFallback = true,
		)
		assertEquals(MeloPipResolvedLines(primary = "稻香", secondary = "周杰伦"), withFallback)

		// 关闭歌名兜底时展示纯文本前两行
		val withoutFallback = MeloPipLyricsResolver.resolve(
			lines = unsyncedLines,
			synced = false,
			positionMs = 5_000L,
			offsetMs = 0,
			trackTitle = "稻香",
			trackArtist = "周杰伦",
			doubleLine = true,
			showTitleFallback = false,
		)
		assertEquals(MeloPipResolvedLines(primary = "纯文本第一行", secondary = "纯文本第二行"), withoutFallback)
	}

	@Test
	fun sanitizersClampFloatRangesAndHandleNanAndInfinity() {
		assertEquals(14f, MeloPipLyricsResolver.sanitizeFontSizePt(8f))
		assertEquals(26f, MeloPipLyricsResolver.sanitizeFontSizePt(40f))
		assertEquals(20.5f, MeloPipLyricsResolver.sanitizeFontSizePt(20.5f))
		assertEquals(18f, MeloPipLyricsResolver.sanitizeFontSizePt(Float.NaN))
		assertEquals(18f, MeloPipLyricsResolver.sanitizeFontSizePt(Float.POSITIVE_INFINITY))

		assertEquals(0.35f, MeloPipLyricsResolver.sanitizeBgAlpha(0.1f))
		assertEquals(1.0f, MeloPipLyricsResolver.sanitizeBgAlpha(1.5f))
		assertEquals(0.72f, MeloPipLyricsResolver.sanitizeBgAlpha(0.72f))
		assertEquals(0.88f, MeloPipLyricsResolver.sanitizeBgAlpha(Float.NaN))
		assertEquals(0.88f, MeloPipLyricsResolver.sanitizeBgAlpha(Float.NEGATIVE_INFINITY))
	}

	@Test
	fun sanitizersNormalizeEnumsAndHexColors() {
		assertEquals("start", MeloPipLyricsResolver.sanitizeAlign(" START "))
		assertEquals("end", MeloPipLyricsResolver.sanitizeAlign("End"))
		assertEquals("center", MeloPipLyricsResolver.sanitizeAlign("invalid"))

		assertEquals("dark", MeloPipLyricsResolver.sanitizeBgStyle("DARK"))
		assertEquals("translucent", MeloPipLyricsResolver.sanitizeBgStyle(" Translucent "))
		assertEquals("light", MeloPipLyricsResolver.sanitizeBgStyle("light"))
		assertEquals("dark", MeloPipLyricsResolver.sanitizeBgStyle("glass"))

		assertEquals("slow", MeloPipLyricsResolver.sanitizeMarqueeSpeed(" SLOW "))
		assertEquals("fast", MeloPipLyricsResolver.sanitizeMarqueeSpeed("FaSt"))
		assertEquals("normal", MeloPipLyricsResolver.sanitizeMarqueeSpeed("turbo"))

		assertEquals("#60A5FA", MeloPipLyricsResolver.sanitizeHexColor(" 60a5fa "))
		assertEquals("#FACC15", MeloPipLyricsResolver.sanitizeHexColor("#facc15"))
		assertEquals("#FFFFFF", MeloPipLyricsResolver.sanitizeHexColor("#GGGGGG"))
		assertEquals("#FFFFFF", MeloPipLyricsResolver.sanitizeHexColor("#123"))
		assertEquals("#FFFFFF", MeloPipLyricsResolver.sanitizeHexColor(""))
		assertEquals("#18181B", MeloPipLyricsResolver.sanitizeHexColor("#12345678", fallback = "18181b"))
	}
}
