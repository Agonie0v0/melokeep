package io.github.agonie0v0.melokeep.ios

import androidx.compose.ui.window.ComposeUIViewController
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.compose.setSingletonImageLoaderFactory
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.crossfade
import com.russhwolf.settings.Settings
import io.github.agonie0v0.melokeep.shared.MeloAiController
import io.github.agonie0v0.melokeep.shared.MeloDailyRecommendController
import io.github.agonie0v0.melokeep.shared.MeloKeepApiClient
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressController
import io.github.agonie0v0.melokeep.shared.MeloSearchController
import io.github.agonie0v0.melokeep.shared.MeloSettingsController
import io.github.agonie0v0.melokeep.shared.MeloSettingsStore
import io.github.agonie0v0.melokeep.shared.MeloStudioController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import platform.UIKit.UIViewController

private object IosAppContainer {
	private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
	private val settings = Settings()
	val meloSettingsStore = MeloSettingsStore(settings)
	val lanRouteManager = IosLanRouteManager(
		meloSettingsStore = meloSettingsStore,
		scope = appScope,
	)
	val meloApiClient = MeloKeepApiClient(
		settingsStore = meloSettingsStore,
		httpClientEngineFactory = { lanRouteManager.createMeloFailoverHttpEngine() },
		effectiveBaseUrlProvider = { lanRouteManager.effectiveMeloBaseUrl() },
	)
	val subsonicManager = IosSubsonicManager(
		settings = settings,
		meloApiClient = meloApiClient,
		lanRouteManager = lanRouteManager,
	)
	val progressController = MeloPlaybackProgressController(meloApiClient, meloSettingsStore, appScope)
	val audioPlayer = IosAudioPlayer(
		subsonicManager = subsonicManager,
		settings = settings,
		progressController = progressController,
		lanRouteManager = lanRouteManager,
	)
	val searchController = MeloSearchController(meloApiClient, appScope)
	val studioController = MeloStudioController(meloApiClient, appScope)
	val aiController = MeloAiController(meloApiClient, appScope)
	val settingsController = MeloSettingsController(meloApiClient, appScope)
	val dailyRecommendController = MeloDailyRecommendController(meloApiClient, appScope)
	val pipLyricsController = IosPipLyricsController(subsonicManager, audioPlayer, appScope)
}

@OptIn(ExperimentalCoilApi::class)
fun MainViewController(): UIViewController {
	IosAppContainer.pipLyricsController.let { /* ensure PiP lyrics controller stays active from launch */ }
	val vc = ComposeUIViewController {
		setSingletonImageLoaderFactory { context ->
			ImageLoader.Builder(context)
				.components {
					add(KtorNetworkFetcherFactory(IosAppContainer.subsonicManager.rawHttpClient))
				}
				.crossfade(true)
				.build()
		}

		MeloKeepIosApp(
			subsonicManager = IosAppContainer.subsonicManager,
			audioPlayer = IosAppContainer.audioPlayer,
			searchController = IosAppContainer.searchController,
			studioController = IosAppContainer.studioController,
			aiController = IosAppContainer.aiController,
			settingsController = IosAppContainer.settingsController,
			settingsStore = IosAppContainer.meloSettingsStore,
			apiClient = IosAppContainer.meloApiClient,
			dailyRecommendController = IosAppContainer.dailyRecommendController,
			progressController = IosAppContainer.progressController,
			lanRouteManager = IosAppContainer.lanRouteManager,
		)
	}
	IosImagePicker.rootHostViewController = vc
	return vc
}
