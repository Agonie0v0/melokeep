/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.di

import org.koin.android.ext.koin.androidApplication
import org.koin.core.module.dsl.viewModel
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.module
import paige.navic.domain.manager.session.connectivity.LanRouteManager
import paige.navic.domain.model.DomainAlbumListType
import paige.navic.domain.model.DomainArtistListType
import paige.navic.domain.model.DomainFilter
import paige.navic.domain.model.DomainSongListType
import paige.navic.playback.MediaPlayer
import paige.navic.ui.component.dialog.DeletionViewModel
import paige.navic.ui.component.sheet.ChangelogViewModel
import paige.navic.ui.screen.album.viewmodel.AlbumListViewModel
import paige.navic.ui.screen.artist.viewmodel.ArtistDetailViewModel
import paige.navic.ui.screen.artist.viewmodel.ArtistListViewModel
import paige.navic.ui.screen.chat.viewmodel.ChatViewModel
import paige.navic.ui.screen.collection.viewmodel.CollectionDetailViewModel
import paige.navic.ui.screen.genre.viewmodel.GenreListViewModel
import paige.navic.ui.screen.lyrics.viewmodel.LyricsScreenViewModel
import paige.navic.ui.screen.nowPlaying.viewmodel.NowPlayingViewModel
import paige.navic.ui.screen.playlist.viewmodel.PlaylistCreateDialogViewModel
import paige.navic.ui.screen.playlist.viewmodel.PlaylistListViewModel
import paige.navic.ui.screen.playlist.viewmodel.PlaylistUpdateDialogViewModel
import paige.navic.ui.screen.queue.viewmodel.QueueViewModel
import paige.navic.ui.screen.radio.viewmodel.RadioCreateDialogViewModel
import paige.navic.ui.screen.radio.viewmodel.RadioListViewModel
import paige.navic.ui.screen.radio.viewmodel.RadioUpdateDialogViewModel
import paige.navic.ui.screen.search.viewmodel.SearchViewModel
import paige.navic.ui.screen.settings.viewmodel.CoverArtProvidersViewModel
import paige.navic.ui.screen.settings.viewmodel.LyricsPriorityViewModel
import paige.navic.ui.screen.settings.viewmodel.NavtabsViewModel
import paige.navic.ui.screen.settings.viewmodel.SettingsDataStorageViewModel
import paige.navic.ui.screen.share.viewmodel.ShareDialogViewModel
import paige.navic.ui.screen.share.viewmodel.ShareListViewModel
import paige.navic.ui.screen.song.viewmodel.SongDetailViewModel
import paige.navic.ui.screen.song.viewmodel.SongListViewModel
import paige.navic.ui.screen.stats.viewmodel.StatisticsViewModel
import paige.navic.ui.viewmodel.RootViewModel
import paige.navic.util.network.NavicDnsResolver

val viewModelModule = module {
	single<MediaPlayer> {
		MediaPlayer(
			application = androidApplication(),
			stateRepository = get(),
			songRepository = get(),
			albumDao = get(),
			downloadManager = get(),
			sessionManager = get(),
			preferenceManager = get(),
			snackBarManager = get(),
			audioGainManager = get(),
			streamCacheManager = get(),
			connectivityManager = get(),
			playbackNetworkMonitor = get(),
			streamPreloadManager = get()
		)
	}
	single<NavicDnsResolver> {
		NavicDnsResolver(
			preferenceManager = get(),
			settings = get(),
			connectivityManager = get(),
			lanRouteProvider = { get<LanRouteManager>().effectiveNavidromeLanUrl() },
			onLanRequestFailed = { get<LanRouteManager>().reportLanFailure(forMelo = false) },
		)
	}

	viewModel { (artistId: String) ->
		ArtistDetailViewModel(
			artistId = artistId,
			repository = get(),
			artistRepository = get(),
			songRepository = get(),
			albumRepository = get(),
			artistDao = get(),
			albumDao = get(),
			reachability = get()
		)
	}

	viewModel { (songId: String?) ->
		LyricsScreenViewModel(
			songId = songId,
			repository = get()
		)
	}

	viewModel { params ->
		PlaylistUpdateDialogViewModel(
			songIds = params.get(),
			playlistToExclude = params.getOrNull(),
			sessionManager = get(),
			snackBarManager = get(),
			meloApiClient = get(),
			meloSettingsStore = get(),
			meloLocalController = get(),
			playlistDao = get()
		)
	}

	viewModel { params ->
		AlbumListViewModel(
			initialListType = params.getOrNull<DomainAlbumListType>(),
			initialFilters = params.getOrNull<Set<DomainFilter>>(),
			repository = get(),
			sessionManager = get(),
			preferenceManager = get()
		)
	}
	viewModel { params ->
		SongListViewModel(
			initialListType = params.getOrNull<DomainSongListType>(),
			initialFilters = params.getOrNull<Set<DomainFilter>>(),
			repository = get(),
			sessionManager = get(),
			preferenceManager = get(),
			reachability = get()
		)
	}
	viewModel { params ->
		ArtistListViewModel(
			initialListType = params.getOrNull<DomainArtistListType>(),
			initialFilters = params.getOrNull<Set<DomainFilter>>(),
			repository = get(),
			albumDao = get(),
			sessionManager = get(),
			preferenceManager = get()
		)
	}
	viewModelOf(::SearchViewModel)
	viewModelOf(::GenreListViewModel)
	viewModelOf(::RadioListViewModel)
	viewModelOf(::RadioCreateDialogViewModel)
	viewModel { params ->
		RadioUpdateDialogViewModel(
			initialRadio = params.get(),
			sessionManager = get()
		)
	}
	viewModelOf(::PlaylistListViewModel)
	viewModelOf(::QueueViewModel)
	viewModelOf(::ShareListViewModel)
	viewModelOf(::DeletionViewModel)
	viewModelOf(::ShareDialogViewModel)
	viewModel { params ->
		PlaylistCreateDialogViewModel(
			songIds = params.get(),
			targetBackend = params.getOrNull(),
			playlistDao = get(),
			sessionManager = get(),
			snackBarManager = get(),
			meloApiClient = get(),
			meloSettingsStore = get(),
			meloLocalController = get()
		)
	}
	viewModel { params ->
		CollectionDetailViewModel(
			collectionId = params.get(),
			repository = get(),
			songRepository = get(),
			albumRepository = get(),
			sessionManager = get(),
			snackBarManager = get(),
			reachability = get()
		)
	}
	viewModelOf(::SongDetailViewModel)
	viewModelOf(::SettingsDataStorageViewModel)
	viewModelOf(::ChangelogViewModel)
	viewModel { params ->
		NowPlayingViewModel(
			player = params.get(),
			songRepository = get()
		)
	}
	viewModelOf(::NavtabsViewModel)
	viewModelOf(::CoverArtProvidersViewModel)
	viewModelOf(::LyricsPriorityViewModel)
	viewModelOf(::RootViewModel)
	viewModelOf(::StatisticsViewModel)
	viewModelOf(::ChatViewModel)
}
