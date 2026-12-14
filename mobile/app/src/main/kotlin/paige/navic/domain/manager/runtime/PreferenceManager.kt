/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.domain.manager.runtime

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamiccolor.ColorSpec
import io.github.agonie0v0.melokeep.shared.MeloPlaybackBufferMetrics
import io.github.agonie0v0.melokeep.shared.MeloPreloadMode
import paige.navic.playback.exoplayer.impl.listeners.ExoDiscordIntegration
import paige.navic.domain.manager.runtime.base.BasePreferenceManager
import paige.navic.domain.model.DomainAlbumListType
import paige.navic.domain.model.DomainArtistListType
import paige.navic.domain.model.DomainPlaylistListType
import paige.navic.domain.model.DomainSongListType
import paige.navic.domain.model.settings.AnimationStyle
import paige.navic.domain.model.settings.AppIconVariant
import paige.navic.domain.model.settings.ArtistAlbumViewMode
import paige.navic.domain.model.settings.BottomBarCollapseMode
import paige.navic.domain.model.settings.BottomBarVisibilityMode
import paige.navic.domain.model.settings.CoverArtProvidersConfig
import paige.navic.domain.model.settings.CoverArtQuality
import paige.navic.domain.model.settings.CoverArtShape
import paige.navic.domain.model.settings.CoverArtTapAction
import paige.navic.domain.model.settings.DiscordStatusType
import paige.navic.domain.model.settings.DownloadDeletionType
import paige.navic.domain.model.settings.DownloadStorage
import paige.navic.domain.model.settings.ExplicitContentPlayback
import paige.navic.domain.model.settings.FontOption
import paige.navic.domain.model.settings.GridSize
import paige.navic.domain.model.settings.ListViewMode
import paige.navic.domain.model.settings.MarqueeSpeed
import paige.navic.domain.model.settings.MiniPlayerProgressStyle
import paige.navic.domain.model.settings.MiniPlayerStyle
import paige.navic.domain.model.settings.NowPlayingBackgroundStyle
import paige.navic.domain.model.settings.NowPlayingSliderStyle
import paige.navic.domain.model.settings.OfflineMode
import paige.navic.domain.model.settings.QueueInfoType
import paige.navic.domain.model.settings.ReplayGainMode
import paige.navic.domain.model.settings.StatusBarLyricsAnchor
import paige.navic.domain.model.settings.StatusBarLyricsAnchorDefaults
import paige.navic.domain.model.settings.StatusBarLyricsMarqueeSpeed
import paige.navic.domain.model.settings.StatusBarLyricsMode
import paige.navic.domain.model.settings.StatusBarLyricsTextAlign
import paige.navic.domain.model.settings.StreamingQuality
import paige.navic.domain.model.settings.Theme
import paige.navic.domain.model.settings.ThemeMode
import paige.navic.domain.model.settings.ToolbarPosition
import paige.navic.domain.model.settings.UpdateCheckFrequency
import paige.navic.statusbar.HyperOsEnvironment
import com.russhwolf.settings.Settings as KmpSettings

class PreferenceManager(
	settings: KmpSettings
) : BasePreferenceManager(settings) {
	var queueInfoType by (preference(QueueInfoType.Full))
	var appIconVariant by preference(AppIconVariant.Default)
	var font by preference(FontOption.GoogleSans)
	var fontPath by preference("")
	var animationStyle by preference(AnimationStyle.Expressive)
	var nowPlayingBackgroundStyle by preference(NowPlayingBackgroundStyle.Dynamic)
	var swipeToSkip by preference(true)
	var hideIfIdle by preference(true)
	var hideIfIdleDefaultMigrated by preference(false)

	init {
		if (!hideIfIdleDefaultMigrated) {
			hideIfIdle = true
			hideIfIdleDefaultMigrated = true
		}
	}

	var enablePredictiveBackAnimations by preference(true)
	var gridSize by preference(GridSize.TwoByTwo)
	var coverArtShape by preference(CoverArtShape.Soft)
	var artistImageShape by preference(CoverArtShape.Soft)
	var coverArtQuality by preference(CoverArtQuality.High)
	var artGridItemSize by preference(150f)
	var marqueeSpeed by preference(MarqueeSpeed.Slow)
	var alphabeticalScroll by preference(false)
	var enableRatings by preference(true)
	var lyricsAutoscroll by preference(true)
	var lyricsBeatByBeat by preference(true)
	var lyricsFakeBeatByBeat by preference(false)
	var lyricsKeepAlive by preference(true)
	var lyricsBlur by preference(false)
	var lyricsBrightInactive by preference(false)
	var statusBarLyricsEnabled by preference(true)
	var statusBarLyricsOffsetMs by preference(0)
	var statusBarLyricsMode by preference(StatusBarLyricsMode.Overlay)
	var statusBarLyricsModeMigrated by preference(false)
	var statusBarLyricsAnchor by preference(StatusBarLyricsAnchor.StatusBarLeft)
	var statusBarLyricsOffsetXDp by preference(0)
	var statusBarLyricsOffsetYDp by preference(2)
	var statusBarLyricsWidthFraction by preference(0.17f)
	var statusBarLyricsFontSizeSp by preference(12.5f)
	var statusBarLyricsBold by preference(true)
	var statusBarLyricsAlign by preference(StatusBarLyricsTextAlign.Start)
	var statusBarLyricsAutoColor by preference(false)
	var statusBarLyricsColorHex by preference("#FFFFFF")
	var statusBarLyricsStrokeEnabled by preference(true)
	var statusBarLyricsBgAlpha by preference(0f)
	var statusBarLyricsMarqueeEnabled by preference(true)
	var statusBarLyricsMarqueeSpeed by preference(StatusBarLyricsMarqueeSpeed.Normal)
	var statusBarLyricsHideWhenPaused by preference(true)
	var statusBarLyricsHideInLandscape by preference(true)
	var statusBarLyricsShowTitleFallback by preference(true)
	var statusBarLyricsPreviewTick by mutableLongStateOf(0L)

	init {
		if (!statusBarLyricsModeMigrated) {
			statusBarLyricsMode = if (HyperOsEnvironment.isMeizuFlyme()) {
				StatusBarLyricsMode.Flyme
			} else {
				StatusBarLyricsMode.Overlay
			}
			statusBarLyricsModeMigrated = true
		}
	}

	fun triggerStatusBarLyricsPreview() {
		val now = System.currentTimeMillis()
		statusBarLyricsPreviewTick = if (now > statusBarLyricsPreviewTick) {
			now
		} else {
			statusBarLyricsPreviewTick + 1L
		}
	}

	fun applyStatusBarLyricsAnchorPreset(anchor: StatusBarLyricsAnchor) {
		val defaults = StatusBarLyricsAnchorDefaults.forAnchor(anchor)
		statusBarLyricsAnchor = anchor
		statusBarLyricsOffsetXDp = defaults.offsetXDp
		statusBarLyricsOffsetYDp = defaults.offsetYDp
		statusBarLyricsWidthFraction = defaults.widthFraction
		statusBarLyricsAlign = defaults.align
		triggerStatusBarLyricsPreview()
	}

	fun resetStatusBarLyricsStyle() {
		val defaults = StatusBarLyricsAnchorDefaults.forAnchor(StatusBarLyricsAnchor.StatusBarLeft)
		statusBarLyricsAnchor = StatusBarLyricsAnchor.StatusBarLeft
		statusBarLyricsOffsetXDp = defaults.offsetXDp
		statusBarLyricsOffsetYDp = defaults.offsetYDp
		statusBarLyricsWidthFraction = defaults.widthFraction
		statusBarLyricsFontSizeSp = 12.5f
		statusBarLyricsBold = true
		statusBarLyricsAlign = defaults.align
		statusBarLyricsAutoColor = false
		statusBarLyricsColorHex = "#FFFFFF"
		statusBarLyricsStrokeEnabled = true
		statusBarLyricsBgAlpha = 0f
		statusBarLyricsMarqueeEnabled = true
		statusBarLyricsMarqueeSpeed = StatusBarLyricsMarqueeSpeed.Normal
		statusBarLyricsHideWhenPaused = true
		statusBarLyricsHideInLandscape = true
		statusBarLyricsShowTitleFallback = true
		triggerStatusBarLyricsPreview()
	}
	var playerLyricsOffsetMs by preference(0)
	var lyricsFontSizeSp by preference(28f)
	var lyricsActiveColorHex by preference("")
	var lyricsInactiveAlpha by preference(0.45f)
	var lyricsTextAlign by preference("start")
	var lyricsLineSpacingDp by preference(12f)
	var desktopLyricsEnabled by preference(false)
	var desktopLyricsLocked by preference(false)
	var desktopLyricsFontSizeSp by preference(18f)
	var desktopLyricsColorHex by preference("#FFFFFF")
	var desktopLyricsBgAlpha by preference(0.45f)
	var desktopLyricsYFraction by preference(0.15f)
	var dailyMixDateKey by preference("")
	var dailyMixSongIds by jsonPreference<List<String>>(emptyList())
	var dailyMixCuratorNote by preference("")
	var enableScrobbling by preference(true)
	var scrobblePercentage by preference(.5f)
	var minDurationToScrobble by preference(30f)
	var replayGainMode by preference(ReplayGainMode.Off)
	var rgAmpGain by preference(0f)
	var ampGain by preference(0f)
	var gaplessPlayback by preference(true)
	var audioOffload by preference(false)
	var floatOutputEnabled by preference(false)
	var streamPreloadMode by preference(MeloPreloadMode.AUTO)
	var streamPreloadSizeMb by preference(MeloPlaybackBufferMetrics.DEFAULT_PRELOAD_SIZE_MB)
	var streamPreloadPercent by preference(MeloPlaybackBufferMetrics.DEFAULT_PRELOAD_PERCENT)

	// TODO: better names and strings for these transcoding settings
	var streamingQualityWifi by preference(StreamingQuality.Lossless)
	var streamingQualityCellular by preference(StreamingQuality.Lossless)
	var isAdvancedTranscodingActive by preference(false)
	var customMaxBitrate by preference(0)
	var customMaxBitrateCellular by preference(0)
	var customFormatWifi by preference("")
	var customFormat by preference("")

	var downloadStorage by preference(DownloadStorage.Internal)
	var downloadQuality by preference(StreamingQuality.Lossless)
	var isAdvancedDownloadTranscodingActive by preference(false)
	var customDownloadMaxBitrate by preference(0)
	var customDownloadFormat by preference("")
	var confirmDeleteTypes by jsonPreference(
		null,
		DownloadDeletionType.entries.toSet()
	)

	fun isConfirmDeleteEnabled(type: DownloadDeletionType): Boolean {
		return confirmDeleteTypes.contains(type)
	}

	fun toggleConfirmDelete(type: DownloadDeletionType) {
		val current = confirmDeleteTypes
		confirmDeleteTypes = if (current.contains(type)) {
			current - type
		} else {
			current + type
		}
	}

	var nowPlayingToolbarPosition by preference(ToolbarPosition.Bottom)
	var nowPlayingSongInfo by preference(true)
	var nowPlayingSliderStyle by preference(NowPlayingSliderStyle.Squiggly)
	var nowPlayingSliderWaveEnabled by preference(true)
	var nowPlayingCoverArtAction by preference(CoverArtTapAction.ShowLyrics)
	var nowPlayingShowTimeRemaining by preference(false)
	var customHeaders by preference("")
	var checkForUpdates by preference(true)
	var updateCheckFrequency by preference(UpdateCheckFrequency.Daily)
	var lastUpdateCheckTimeMs by preference(0L)
	var ignoredUpdateTag by preference("")
	var explicitContentPlayback by preference(ExplicitContentPlayback.Allowed)
	var autoFillQueue by preference(false)
	var shushQueueDuplicateDialog by preference(false)

	// navigation bar settings
	var bottomBarCollapseMode by preference(BottomBarCollapseMode.OnScroll)
	var bottomBarVisibilityMode by preference(BottomBarVisibilityMode.AllScreens)
	var miniPlayerStyle by preference(MiniPlayerStyle.Detached)
	var miniPlayerProgressStyle by preference(MiniPlayerProgressStyle.Seekable)

	// theme related settings
	var theme by preference(Theme.getDefaultTheme())
	var themeMode by preference(ThemeMode.getDefaultMode())
	var amoled by preference(false)
	var dynamicTheming by preference(false)
	var paletteStyle by preference(PaletteStyle.TonalSpot)
	var paletteSpec by preference(ColorSpec.SpecVersion.SPEC_2025)
	var paletteAccentH by preference(0f)
	var paletteAccentS by preference(1f)
	var paletteAccentV by preference(1f)

	// sync related settings
	var lastFullSyncTime by preference(0L)

	// sorting/view mode preferences
	var albumListViewMode by preference(ListViewMode.Grid)
	var playlistListViewMode by preference(ListViewMode.List)
	var artistListViewMode by preference(ListViewMode.List)
	var artistAlbumViewMode by preference(ArtistAlbumViewMode.Grid)

	var albumSortType by jsonPreference<DomainAlbumListType>(DomainAlbumListType.AlphabeticalByArtist)
	var albumSortReversed by preference(false)

	var songSortType by jsonPreference<DomainSongListType>(DomainSongListType.FrequentlyPlayed)
	var songSortReversed by preference(false)

	var artistSortType by preference(DomainArtistListType.AlphabeticalByName)

	var playlistSortType by preference(DomainPlaylistListType.Name)
	var playlistSortReversed by preference(false)

	// these values are bitmasks of `DomainFilter`
	var albumFilters by preference(0)
	var songFilters by preference(0)
	var artistFilters by preference(0)
	var playlistFilters by preference(0)

	fun customHeadersMap(): Map<String, String> = buildMap {
		for (line in customHeaders.lines()) {
			val parts = line.split(":", limit = 2)
			if (parts.size < 2) continue

			val rawKey = parts[0]
			val rawValue = parts[1]

			val key = rawKey.trim()
			val value = rawValue.trim()
			if (key.isNotEmpty() && value.isNotEmpty()) put(key, value)
		}
	}

	var offlineMode by preference(OfflineMode.Auto)

	var enableDiscordIntegration by preference(false)
	var disableRpcWhenPowerSaving by preference(true)
	var discordAppId by preference(ExoDiscordIntegration.DISCORD_APPLICATION_ID)
	var discordStatusType by preference(DiscordStatusType.AppName)
	var discordCoverArtProviders by jsonPreference(CoverArtProvidersConfig.Default)
	var discordCoverArtApiKeyProviders by encryptedJsonPreference<Map<String, String>>(emptyMap())

	var proxyUrl by preference("")
	var dangerousSslNoopEnabled by preference(false)
	var alternateServerAddresses by jsonPreference<List<String>>(emptyList())
	var navidromeAutoSwitchLan by preference(true)
	var navidromeServerName by preference("")

	// device local music scan & sort settings
	var deviceMusicExcludedFolders by jsonPreference<Set<String>>(emptySet())
	var deviceMusicSafTreeUris by jsonPreference<Set<String>>(emptySet())
	var deviceMusicMinDurationSec by preference(60)
	var deviceMusicMinSizeKb by preference(0)
	var deviceMusicHiddenIds by jsonPreference<Set<String>>(emptySet())
	var deviceMusicSortOrder by preference("title")
}
