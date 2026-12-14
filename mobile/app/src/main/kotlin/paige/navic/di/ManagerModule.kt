/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.di

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.extractor.metadata.icy.IcyHeaders
import io.github.agonie0v0.melokeep.shared.MeloSettingsStore
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module
import paige.navic.discord.CoverArtUploadManager
import paige.navic.domain.download.DownloadProcessor
import paige.navic.domain.manager.playback.AudioGainManager
import paige.navic.domain.manager.playback.EqualizerManager
import paige.navic.domain.manager.playback.PlaybackNetworkMonitor
import paige.navic.domain.manager.playback.SleepTimerManager
import paige.navic.domain.manager.playback.StreamCacheManager
import paige.navic.domain.manager.playback.StreamPreloadManager
import paige.navic.domain.manager.runtime.NotificationManager
import paige.navic.domain.manager.runtime.PermissionManager
import paige.navic.domain.manager.runtime.PreferenceManager
import paige.navic.domain.manager.runtime.StorageManager
import paige.navic.domain.manager.session.connectivity.ConnectivityManager
import paige.navic.domain.manager.session.connectivity.LanRouteManager
import paige.navic.domain.manager.session.connectivity.LanRouteManager.Companion.applyLanBypassProxy
import paige.navic.domain.manager.session.connectivity.ReachabilityFlow
import paige.navic.domain.manager.session.DownloadManager
import paige.navic.domain.manager.session.LoginManager
import paige.navic.domain.manager.session.SessionManager
import paige.navic.domain.manager.session.SyncManager
import paige.navic.domain.manager.ui.AppIconManager
import paige.navic.domain.manager.ui.LinkManager
import paige.navic.domain.manager.ui.LogManager
import paige.navic.domain.manager.ui.ShareManager
import paige.navic.domain.manager.ui.SnackBarManager
import paige.navic.domain.sync.SyncActionProcessor
import paige.navic.domain.sync.SyncCoordinator
import paige.navic.playback.exoplayer.ExoStateHolder
import paige.navic.playback.exoplayer.impl.cache.NavicDataSource.NavicDataSourceFactory
import paige.navic.util.network.NavicDnsResolver
import paige.navic.util.network.buildOkHttpConfig
import paige.navic.util.network.getProxyUrlOrNull

val managerModule = module {
	singleOf(::AppIconManager)
	singleOf(::AudioGainManager)
	singleOf(::ConnectivityManager)
	singleOf(::CoverArtUploadManager)
	singleOf(::DownloadManager)
	singleOf(::DownloadProcessor)
	singleOf(::EqualizerManager)
	singleOf(::LinkManager)
	singleOf(::LogManager)
	singleOf(::LoginManager)
	singleOf(::NotificationManager)
	singleOf(::PermissionManager)
	singleOf(::PreferenceManager)
	singleOf(::ReachabilityFlow)
	singleOf(::SessionManager)
	singleOf(::ShareManager)
	singleOf(::SleepTimerManager)
	singleOf(::SnackBarManager)
	singleOf(::StorageManager)
	singleOf(::StreamCacheManager)
	single { PlaybackNetworkMonitor() }
	singleOf(::SyncActionProcessor)
	singleOf(::SyncCoordinator)
	single(createdAtStart = true) {
		LanRouteManager(
			context = androidContext(),
			meloSettingsStore = get(),
			preferenceManager = get(),
			connectivityManager = get(),
			settings = get(),
			sessionManagerProvider = { get() },
		)
	}
	single(createdAtStart = true) {
		SyncManager(get(), get(), get(), get(), get())
	}
	single<() -> DataSource.Factory> {
		val preferenceManager: PreferenceManager = get()
		val dnsResolver = get<NavicDnsResolver>()
		val networkMonitor = get<PlaybackNetworkMonitor>()
		val settingsStore: MeloSettingsStore = get()
		val lanRouteProvider = { get<LanRouteManager>() }

		@OptIn(UnstableApi::class)
		val provider: () -> DataSource.Factory = {
			// TODO: figure out why KtorDataSource causes #650
			OkHttpDataSource.Factory(
				buildOkHttpConfig(
					proxyUrl = null,
					trustAllCerts = preferenceManager.dangerousSslNoopEnabled,
					dnsResolver = dnsResolver,
					customHeaders = preferenceManager.customHeadersMap(),
				)
					.applyLanBypassProxy(preferenceManager.proxyUrl.getProxyUrlOrNull())
					.addInterceptor(
						LanRouteManager.createMeloLanFailoverInterceptor(
							activeLanUrlProvider = { lanRouteProvider().state.value.meloActiveLanUrl },
							logicalBaseUrlProvider = { settingsStore.currentConfig().baseUrl },
							onLanFailure = { lanRouteProvider().reportLanFailure(forMelo = true) },
							skipHealthEndpoint = true,
						)
					)
					.build()
			).setDefaultRequestProperties(
				mapOf(
					IcyHeaders.REQUEST_HEADER_ENABLE_METADATA_NAME to
						IcyHeaders.REQUEST_HEADER_ENABLE_METADATA_VALUE
				)
			).setTransferListener(networkMonitor)
		}
		provider
	}
	single {
		NavicDataSourceFactory(
			context = get(),
			downloadManager = get(),
			sessionManager = get(),
			streamCacheManager = get(),
			preferenceManager = get(),
			connectivityManager = get(),
			upstreamFactoryProvider = get()
		)
	}
	single {
		StreamPreloadManager(
			navicDataSourceFactory = get(),
			streamCacheManager = get(),
			preferenceManager = get(),
			connectivityManager = get(),
			upstreamFactoryProvider = get()
		)
	}
	singleOf(::ExoStateHolder)
}
