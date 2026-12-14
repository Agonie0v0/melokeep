/*
 * Navic / MeloKeep, a Subsonic music streaming & studio app for iOS
 * Copyright (c) 2026 paige & MeloKeep Swarm
 * SPDX-License-Identifier: GPL-3.0-only
 */

@file:OptIn(
	ExperimentalMaterial3Api::class,
	ExperimentalLayoutApi::class,
	ExperimentalFoundationApi::class,
)

package io.github.agonie0v0.melokeep.ios

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import io.github.agonie0v0.melokeep.shared.MeloAiController
import io.github.agonie0v0.melokeep.shared.MeloDailyRecommendController
import io.github.agonie0v0.melokeep.shared.MeloKeepApiClient
import io.github.agonie0v0.melokeep.shared.MeloLocalLibraryController
import io.github.agonie0v0.melokeep.shared.MeloPlaybackBufferMetrics
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressController
import io.github.agonie0v0.melokeep.shared.MeloSearchController
import io.github.agonie0v0.melokeep.shared.MeloSettingsController
import io.github.agonie0v0.melokeep.shared.MeloSettingsStore
import io.github.agonie0v0.melokeep.shared.MeloStudioController
import io.github.agonie0v0.melokeep.shared.MeloTrack
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * 方案 B 四大主工作台 Tab：曲库 · 探索 · 工坊 · 我的。
 */
enum class IosRootTab(val label: String, val icon: ImageVector) {
	LIBRARY("曲库", Icons.Rounded.LibraryMusic),
	DISCOVER("探索", Icons.Rounded.TravelExplore),
	STUDIO("工坊", Icons.Rounded.Build),
	ME("我的", Icons.Rounded.Person),
}

@Composable
fun MeloKeepIosApp(
	subsonicManager: IosSubsonicManager,
	audioPlayer: IosAudioPlayer,
	searchController: MeloSearchController,
	studioController: MeloStudioController,
	aiController: MeloAiController,
	settingsController: MeloSettingsController,
	settingsStore: MeloSettingsStore,
	apiClient: MeloKeepApiClient,
	dailyRecommendController: MeloDailyRecommendController? = null,
	progressController: MeloPlaybackProgressController? = null,
	lanRouteManager: IosLanRouteManager? = null,
) {
	val scope = rememberCoroutineScope()
	val localLibraryController = remember(apiClient, scope) {
		MeloLocalLibraryController(apiClient, scope)
	}
	val activeProgressController = remember(progressController, apiClient, settingsStore, scope) {
		progressController ?: MeloPlaybackProgressController(apiClient, settingsStore, scope)
	}

	val prefs by subsonicManager.prefs.collectAsState()
	val libState by subsonicManager.state.collectAsState()
	val playerState by audioPlayer.state.collectAsState()
	val searchState by searchController.state.collectAsState()
	val studioState by studioController.state.collectAsState()
	val localLibraryState by localLibraryController.state.collectAsState()
	val progressState by activeProgressController.state.collectAsState()
	val aiState by aiController.state.collectAsState()
	val settingsState by settingsController.state.collectAsState()
	val meloConfig by settingsStore.config.collectAsState()
	val studioPreset by settingsStore.studioThemePreset.collectAsState()
	val onboardingDismissed by settingsStore.onboardingDismissed.collectAsState()

	var currentTab by remember { mutableStateOf(IosRootTab.LIBRARY) }
	var nowPlayingExpanded by remember { mutableStateOf(false) }
	var forceShowOnboarding by remember { mutableStateOf(false) }
	var showGlobalSleepSheet by remember { mutableStateOf(false) }
	var studioJumpRequest by remember { mutableStateOf<IosStudioWorkspaceTab?>(null) }

	// 4-Tab 懒加载零销毁保活槽位
	val mountedTabs = remember {
		mutableStateListOf<IosRootTab>().apply { add(IosRootTab.LIBRARY) }
	}
	LaunchedEffect(currentTab) {
		if (currentTab !in mountedTabs) {
			mountedTabs.add(currentTab)
		}
	}

	val stateHolder = rememberSaveableStateHolder()

	// 仅当双模服务均未绑定且尚未跳过引导时弹出引导页
	val needAutoOnboarding = !meloConfig.isAuthenticated &&
		libState.activeServer == null &&
		!onboardingDismissed
	val showOnboarding = forceShowOnboarding || needAutoOnboarding

	// 登录后静默预拉取工坊任务角标、本地库与 Navidrome 能力，并校验 MeloKeep 连接状态
	LaunchedEffect(meloConfig.isConfigured) {
		if (meloConfig.isConfigured) {
			settingsController.verifyConnection()
			studioController.refreshDownloads(silent = true)
			studioController.refreshLibraryJobs()
			studioController.checkNavidromeCapabilities()
			localLibraryController.refreshAll()
		}
	}

	LaunchedEffect(currentTab, meloConfig.isConfigured) {
		if (currentTab == IosRootTab.ME && meloConfig.isConfigured) {
			settingsController.verifyConnection()
		}
	}

	LaunchedEffect(meloConfig.isAuthenticated) {
		if (meloConfig.isAuthenticated) {
			activeProgressController.syncPreferencesFromServer()
			activeProgressController.refresh(silent = true)
		}
	}

	val currentTrack = playerState.currentTrack
	val showMiniPlayer = currentTrack != null &&
		(!prefs.hidePlayerIfIdle || playerState.isPlaying || playerState.isLoading)
	val activeCoverUrl = currentTrack?.coverUrl ?: subsonicManager.buildCoverUrl(currentTrack?.coverArtId, size = 256)
	val seedColor = rememberExtractedSeedColor(activeCoverUrl, subsonicManager)

	val snackbarHostState = remember { SnackbarHostState() }

	val latestBannerMessage = playerState.errorMessage
		?: playerState.noticeMessage
		?: libState.errorMessage
		?: libState.noticeMessage
		?: searchState.errorMessage
		?: searchState.noticeMessage
		?: studioState.errorMessage
		?: studioState.noticeMessage
		?: localLibraryState.errorMessage
		?: localLibraryState.noticeMessage
		?: progressState.errorMessage
		?: progressState.noticeMessage
		?: aiState.errorMessage
		?: aiState.noticeMessage
		?: settingsState.noticeMessage

	LaunchedEffect(latestBannerMessage) {
		val msg = latestBannerMessage ?: return@LaunchedEffect
		snackbarHostState.showSnackbar(msg)
		audioPlayer.clearMessages()
		subsonicManager.clearMessages()
		searchController.clearError()
		searchController.clearNotice()
		studioController.clearError()
		studioController.clearNotice()
		localLibraryController.clearError()
		localLibraryController.clearNotice()
		activeProgressController.clearError()
		activeProgressController.clearNotice()
		aiController.clearError()
		aiController.clearNotice()
		settingsController.clearNotice()
	}

	val activeDownloadIds = remember(studioState.downloads) {
		studioState.downloads
			.filter { it.status != "failed" && it.status != "cancelled" }
			.mapNotNull { it.track.id.takeIf(String::isNotBlank) }
			.toSet()
	}

	val enqueueOnlineTrack: (IosTrackItem) -> Unit = { track ->
		val rawId = track.rawId
		if (rawId.isNotBlank()) {
			scope.launch {
				val cachedTrack = searchState.tracks.firstOrNull { it.id == rawId }
					?: MeloTrack(
						id = rawId,
						title = track.title,
						artist = track.artist,
						album = track.album,
						duration = track.durationSec,
						cover = track.coverUrl,
					)
				val res = searchController.enqueueDownload(cachedTrack)
				if (res.isSuccess) {
					studioController.refreshDownloads(silent = true)
				}
			}
		}
	}

	MeloKeepIosTheme(
		studioPreset = studioPreset,
		themeMode = prefs.themeMode,
		amoledBlack = prefs.amoledBlack,
		seedColor = seedColor,
		settingsStore = settingsStore,
	) {
		CompositionLocalProvider(LocalIosMeloSettingsStore provides settingsStore) {
			val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
			val chromeBottomPadding = PaddingValues(
				bottom = navBottom + if (showMiniPlayer) MeloBottomChromeClearance else 88.dp,
			)
			val scrollThresholdPx = with(LocalDensity.current) { 52.dp.toPx() }
			val bottomBarScrollManager = remember(scrollThresholdPx) {
				IosBottomBarScrollManager(scrollThresholdPx)
			}
			val hideOnScroll = prefs.hideBottomBarOnScroll && !showOnboarding && !nowPlayingExpanded
			LaunchedEffect(currentTab, showOnboarding, nowPlayingExpanded, prefs.hideBottomBarOnScroll) {
				bottomBarScrollManager.reset()
			}
			val bottomChromeHiddenByScroll = hideOnScroll && bottomBarScrollManager.isTriggered
			val bgColor = MaterialTheme.colorScheme.background
			val isLiquidGlass = LocalIosLiquidGlass.current

			Box(
				modifier = Modifier
					.fillMaxSize()
					.background(bgColor),
			) {
				if (isLiquidGlass) {
					IosLiquidBackdrop(modifier = Modifier.fillMaxSize())
				}

				// 4-Tab 零销毁保活主工作台：首次访问挂载，切 Tab 仅 GPU alpha + zIndex 切换
				Box(
					modifier = Modifier
						.fillMaxSize()
						.statusBarsPadding()
						.then(
							if (hideOnScroll) Modifier.nestedScroll(bottomBarScrollManager.connection)
							else Modifier,
						),
				) {
				IosRootTab.entries.forEach { tab ->
					val isSelected = tab == currentTab
					val shouldMount = isSelected || tab in mountedTabs
					if (shouldMount) {
						key(tab) {
							val tabAlphaState = animateFloatAsState(
								targetValue = if (isSelected) 1f else 0f,
								animationSpec = tween(durationMillis = 140),
								label = "IosRootTabAlpha_${tab.name}",
							)

							Box(
								modifier = Modifier
									.fillMaxSize()
									.zIndex(if (isSelected) 1f else 0f)
									.graphicsLayer { alpha = tabAlphaState.value }
									.background(MaterialTheme.colorScheme.meloScreenCanvasColor)
									.then(
										if (isSelected) {
											Modifier
										} else {
											Modifier
												.clearAndSetSemantics { hideFromAccessibility() }
												.pointerInput(Unit) {
													awaitPointerEventScope {
														while (true) {
															awaitPointerEvent(PointerEventPass.Initial)
																.changes
																.forEach { it.consume() }
														}
													}
												}
										},
									),
							) {
								stateHolder.SaveableStateProvider(tab.name) {
									when (tab) {
										IosRootTab.LIBRARY -> IosLibraryRoute(
											subsonicManager = subsonicManager,
											audioPlayer = audioPlayer,
											studioController = studioController,
											settingsStore = settingsStore,
											apiClient = apiClient,
											onOpenSettings = { currentTab = IosRootTab.ME },
											bottomPadding = chromeBottomPadding,
											localLibraryController = localLibraryController,
											onNavigateToStudioScrape = {
												studioJumpRequest = IosStudioWorkspaceTab.SCRAPE_JOBS
												currentTab = IosRootTab.STUDIO
											},
											dailyRecommendController = dailyRecommendController,
											progressController = activeProgressController,
										)

										IosRootTab.DISCOVER -> IosDiscoverRoute(
											searchController = searchController,
											aiController = aiController,
											settingsController = settingsController,
											settingsStore = settingsStore,
											studioController = studioController,
											subsonicManager = subsonicManager,
											audioPlayer = audioPlayer,
											onGoToSettings = { currentTab = IosRootTab.ME },
											bottomPadding = chromeBottomPadding,
										)

										IosRootTab.STUDIO -> IosStudioRoute(
											studioController = studioController,
											settingsController = settingsController,
											settingsStore = settingsStore,
											onGoToSettings = { currentTab = IosRootTab.ME },
											bottomPadding = chromeBottomPadding,
											audioPlayer = audioPlayer,
											subsonicManager = subsonicManager,
											jumpRequest = studioJumpRequest,
											onConsumeJumpRequest = { studioJumpRequest = null },
										)

										IosRootTab.ME -> IosHubProfileRoute(
											settingsStore = settingsStore,
											settingsController = settingsController,
											studioController = studioController,
											subsonicManager = subsonicManager,
											audioPlayer = audioPlayer,
											onOpenOnboarding = { forceShowOnboarding = true },
											onOpenSleepTimer = { showGlobalSleepSheet = true },
											bottomPadding = chromeBottomPadding,
											onOpenPhoneDownloads = {
												studioJumpRequest = IosStudioWorkspaceTab.PHONE_OFFLINE
												currentTab = IosRootTab.STUDIO
											},
											progressController = activeProgressController,
											lanRouteManager = lanRouteManager,
										)
									}
								}
							}
						}
					}
				}
			}

			// 全局常驻悬浮底部叠加层：发丝质感灵动播放舱 + 4-Tab 导航坞
			AnimatedVisibility(
				visible = !showOnboarding,
				modifier = Modifier.align(Alignment.BottomCenter),
				enter = fadeIn(tween(180, delayMillis = 90)) + slideInVertically(tween(180, delayMillis = 90)) { it / 2 },
				exit = fadeOut(tween(90)),
			) {
				IosPersistentBottomOverlay(
					currentTrack = currentTrack,
					showMiniPlayer = showMiniPlayer,
					isPlaying = playerState.isPlaying,
					isLoading = playerState.isLoading,
					progressFlow = audioPlayer.progressFlow,
					offlineStateFlow = audioPlayer.offlineState,
					meloAuthenticated = meloConfig.isAuthenticated,
					enqueuedIds = searchState.enqueuedTrackIds,
					activeDownloadIds = activeDownloadIds,
					serverActiveTasks = studioState.activeTaskCount,
					currentTab = currentTab,
					scrollCollapsed = bottomChromeHiddenByScroll,
					onSelectTab = { currentTab = it },
					onOpenNowPlaying = { nowPlayingExpanded = true },
					onTogglePlayPause = { audioPlayer.togglePlayPause() },
					onNext = { audioPlayer.next() },
					onPrevious = { audioPlayer.previous() },
					onEnqueueIngest = enqueueOnlineTrack,
				)
			}

			// 统一双模连接引导全屏叠加层
			AnimatedVisibility(
				visible = showOnboarding,
				enter = fadeIn(tween(180)),
				exit = fadeOut(tween(120)),
			) {
				IosOnboardingOverlay(
					settingsStore = settingsStore,
					settingsController = settingsController,
					apiClient = apiClient,
					subsonicManager = subsonicManager,
					canNavigateBack = forceShowOnboarding && !needAutoOnboarding,
					onDismiss = { forceShowOnboarding = false },
				)
			}

			// 全屏沉浸播放舞台
			AnimatedVisibility(
				visible = nowPlayingExpanded && currentTrack != null,
				enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
				exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
			) {
				if (currentTrack != null) {
					val isLightPreset = MeloStudioPresets.isLightPreset(studioPreset)
					val forceDark = if (isLightPreset) false else (studioPreset != MeloStudioPresets.DYNAMIC)
					MeloKeepIosTheme(
						studioPreset = studioPreset,
						themeMode = if (isLightPreset) IosThemeMode.LIGHT else prefs.themeMode,
						amoledBlack = if (isLightPreset) false else prefs.amoledBlack,
						seedColor = seedColor,
						forceDark = forceDark,
						settingsStore = settingsStore,
					) {
						NowPlayingFullScreenSheet(
							track = currentTrack,
							playerState = playerState,
							isStarred = subsonicManager.isStarred(currentTrack),
							isOffline = audioPlayer.isTrackOffline(currentTrack.id),
							meloAuthenticated = meloConfig.isAuthenticated,
							enqueuedIds = searchState.enqueuedTrackIds,
							activeDownloadIds = activeDownloadIds,
							seedColor = seedColor,
							subsonicManager = subsonicManager,
							audioPlayer = audioPlayer,
							onEnqueueIngest = enqueueOnlineTrack,
							onShowNotice = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
							onDismiss = { nowPlayingExpanded = false },
						)
					}
				}
			}

			// 全局睡眠定时抽屉（供「我的」工作台触发）
			if (showGlobalSleepSheet) {
				IosSleepTimerModalSheet(
					sleepTimer = playerState.sleepTimer,
					hostNavBottom = navBottom,
					onSetSleepTimer = { min, stopAfter ->
						audioPlayer.setSleepTimer(minutes = min, stopAfterCurrent = stopAfter)
					},
					onDismiss = { showGlobalSleepSheet = false },
				)
			}

			// 底部智能避让 SnackbarHost
			val snackbarBottom = when {
				nowPlayingExpanded -> navBottom + 24.dp
				showOnboarding -> navBottom + 84.dp
				bottomChromeHiddenByScroll -> navBottom + 16.dp
				showMiniPlayer -> navBottom + MeloBottomChromeClearance + 4.dp
				else -> navBottom + 90.dp
			}
			SnackbarHost(
				hostState = snackbarHostState,
				modifier = Modifier
					.align(Alignment.BottomCenter)
					.padding(horizontal = 12.dp)
					.padding(bottom = snackbarBottom),
			)
		}
		}
	}
}

private class IosBottomBarScrollManager(thresholdPx: Float) {
	var isTriggered by mutableStateOf(false)
	private var accumulator = 0f
	private var lastToggleTimeMs = 0L

	private val hideThresholdPx: Float = thresholdPx.coerceAtLeast(16f)
	private val showThresholdPx: Float = (thresholdPx * 0.35f).coerceAtLeast(12f)

	fun reset() {
		isTriggered = false
		accumulator = 0f
		lastToggleTimeMs = 0L
	}

	private fun nowMs(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()

	private fun isWithinCooldown(cooldownMs: Long): Boolean {
		val last = lastToggleTimeMs
		if (last == 0L) return false
		val elapsed = nowMs() - last
		return elapsed in 0L until cooldownMs
	}

	val connection = object : NestedScrollConnection {
		override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
			if (!isTriggered) return Offset.Zero
			val deltaY = available.y
			if (abs(deltaY) < 1f || abs(available.x) > abs(deltaY) * 1.15f) {
				return Offset.Zero
			}
			if (source == NestedScrollSource.SideEffect && isWithinCooldown(220L)) {
				return Offset.Zero
			}
			if (deltaY < 0f) {
				accumulator = 0f
				return Offset.Zero
			}
			accumulator += deltaY
			if (accumulator >= showThresholdPx) {
				isTriggered = false
				accumulator = 0f
				lastToggleTimeMs = nowMs()
			}
			return Offset.Zero
		}

		override fun onPostScroll(
			consumed: Offset,
			available: Offset,
			source: NestedScrollSource,
		): Offset {
			if (isTriggered) return Offset.Zero
			val deltaY = consumed.y
			if (abs(deltaY) < 1f || abs(consumed.x) > abs(deltaY) * 1.15f) {
				return Offset.Zero
			}
			if (source == NestedScrollSource.SideEffect && isWithinCooldown(220L)) {
				return Offset.Zero
			}
			if (deltaY > 0f) {
				accumulator = 0f
				return Offset.Zero
			}
			accumulator += deltaY
			if (accumulator <= -hideThresholdPx) {
				isTriggered = true
				accumulator = 0f
				lastToggleTimeMs = nowMs()
			}
			return Offset.Zero
		}
	}
}

@Composable
private fun IosPersistentBottomOverlay(
	currentTrack: IosTrackItem?,
	showMiniPlayer: Boolean,
	isPlaying: Boolean,
	isLoading: Boolean,
	progressFlow: StateFlow<IosPlaybackProgress>,
	offlineStateFlow: StateFlow<IosPhoneOfflineState>,
	meloAuthenticated: Boolean,
	enqueuedIds: Set<String>,
	activeDownloadIds: Set<String>,
	serverActiveTasks: Int,
	currentTab: IosRootTab,
	scrollCollapsed: Boolean = false,
	onSelectTab: (IosRootTab) -> Unit,
	onOpenNowPlaying: () -> Unit,
	onTogglePlayPause: () -> Unit,
	onNext: () -> Unit,
	onPrevious: () -> Unit,
	onEnqueueIngest: (IosTrackItem) -> Unit,
) {
	var overlayHeightPx by remember { mutableFloatStateOf(0f) }
	val collapseProgress by animateFloatAsState(
		targetValue = if (scrollCollapsed) 1f else 0f,
		animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
		label = "IosBottomOverlayScrollCollapse",
	)
	val isLiquid = LocalIosLiquidGlass.current
	val scrimBrush = if (isLiquid) {
		Brush.verticalGradient(
			0.0f to Color.Transparent,
			0.38f to MaterialTheme.colorScheme.background.copy(alpha = 0.42f),
			1.0f to MaterialTheme.colorScheme.background.copy(alpha = 0.72f),
		)
	} else {
		Brush.verticalGradient(
			0.0f to Color.Transparent,
			0.25f to MaterialTheme.colorScheme.background.copy(alpha = 0.96f),
			0.50f to MaterialTheme.colorScheme.background,
			1.0f to MaterialTheme.colorScheme.background,
		)
	}
	Box(
		modifier = Modifier
			.fillMaxWidth()
			.onSizeChanged { overlayHeightPx = it.height.toFloat() }
			.graphicsLayer {
				val travelY = if (overlayHeightPx > 0f) overlayHeightPx + 16f else 420f
				translationY = collapseProgress * travelY
				alpha = (1f - collapseProgress * 1.15f).coerceIn(0f, 1f)
			}
			.then(
				if (scrollCollapsed) {
					Modifier.clearAndSetSemantics { hideFromAccessibility() }
				} else {
					Modifier
				},
			)
			.background(scrimBrush)
			.navigationBarsPadding()
			.padding(horizontal = 12.dp)
			.padding(bottom = 10.dp),
		contentAlignment = Alignment.BottomCenter,
	) {
		Column(
			modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
			horizontalAlignment = Alignment.CenterHorizontally,
			verticalArrangement = Arrangement.spacedBy(8.dp),
		) {
			AnimatedVisibility(
				visible = showMiniPlayer,
				enter = fadeIn(tween(160)) + slideInVertically(tween(180)) { it / 2 },
				exit = fadeOut(tween(120)) + slideOutVertically(tween(140)) { it / 2 },
			) {
				if (currentTrack != null) {
					DetachedMiniPlayer(
						track = currentTrack,
						isPlaying = isPlaying,
						isLoading = isLoading,
						progressFlow = progressFlow,
						meloAuthenticated = meloAuthenticated,
						enqueuedIds = enqueuedIds,
						activeDownloadIds = activeDownloadIds,
						onClick = onOpenNowPlaying,
						onTogglePlayPause = onTogglePlayPause,
						onNext = onNext,
						onPrevious = onPrevious,
						onEnqueueIngest = { onEnqueueIngest(currentTrack) },
					)
				}
			}

			MeloIosNavDock(
				currentTab = currentTab,
				serverActiveTasks = serverActiveTasks,
				offlineStateFlow = offlineStateFlow,
				onSelectTab = onSelectTab,
			)
		}
	}
}

@Composable
private fun DetachedMiniPlayer(
	track: IosTrackItem,
	isPlaying: Boolean,
	isLoading: Boolean,
	progressFlow: StateFlow<IosPlaybackProgress>,
	meloAuthenticated: Boolean,
	enqueuedIds: Set<String>,
	activeDownloadIds: Set<String>,
	onClick: () -> Unit,
	onTogglePlayPause: () -> Unit,
	onNext: () -> Unit,
	onPrevious: () -> Unit,
	onEnqueueIngest: () -> Unit,
) {
	var totalDragX by remember { mutableFloatStateOf(0f) }

	val rawId = track.rawId
	val showIngest = track.sourceType == IosTrackSource.MELOKEEP &&
		rawId.isNotBlank() &&
		!rawId.startsWith("file:") &&
		!rawId.startsWith("asset:") &&
		meloAuthenticated
	val isEnqueued = rawId in enqueuedIds || rawId in activeDownloadIds

	val miniQualityLabel = remember(track.id, track.bitDepth, track.sampleRate, track.fileExtension, track.bitRate, track.lossless) {
		val extLower = track.fileExtension?.lowercase()
		when {
			(track.bitDepth ?: 0) >= 24 || (track.sampleRate ?: 0) >= 88200 -> "HI-RES"
			extLower in setOf("flac", "wav", "alac", "ape", "dsf") -> extLower?.uppercase() ?: "FLAC"
			track.lossless || (track.bitRate ?: 0) >= 700 -> "FLAC"
			else -> null
		}
	}
	val subtitleDisplay = remember(track.artist, track.album, miniQualityLabel) {
		listOfNotNull(
			track.artist.takeIf { it.isNotBlank() },
			miniQualityLabel,
		).joinToString(" · ").ifBlank { track.album }
	}

	val isLiquid = LocalIosLiquidGlass.current
	val isDark = MaterialTheme.colorScheme.isMeloDark
	val miniInteractionSource = remember { MutableInteractionSource() }
	Surface(
		modifier = Modifier
			.fillMaxWidth()
			.iosLiquidPress(miniInteractionSource, pressedScale = 1.018f)
			.clip(IosMiniPlayerShape)
			.clickable(
				interactionSource = miniInteractionSource,
				indication = LocalIndication.current,
				onClick = onClick,
			)
			.pointerInput(track.id) {
				detectHorizontalDragGestures(
					onDragEnd = {
						if (totalDragX < -70f) onNext()
						else if (totalDragX > 70f) onPrevious()
						totalDragX = 0f
					},
					onDragCancel = { totalDragX = 0f },
					onHorizontalDrag = { _, dragAmount -> totalDragX += dragAmount },
				)
			},
		shape = IosMiniPlayerShape,
		color = MaterialTheme.colorScheme.meloGlassSurface,
		border = if (isLiquid) {
			iosLiquidChromeBorder(isDark)
		} else {
			BorderStroke(IosHairlineWidth, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
		},
		shadowElevation = if (isLiquid) 0.dp else 4.dp,
	) {
		Column(modifier = Modifier.fillMaxWidth().iosLiquidSurfaceSheen()) {
			Row(
				modifier = Modifier
					.fillMaxWidth()
					.padding(horizontal = 10.dp, vertical = 8.dp),
				verticalAlignment = Alignment.CenterVertically,
			) {
				CoverArtBox(
					coverUrl = track.coverUrl,
					size = 44.dp,
					cornerRadius = 11.dp,
				)
				Spacer(Modifier.width(10.dp))
				Column(
					modifier = Modifier.weight(1f),
					verticalArrangement = Arrangement.spacedBy(2.dp),
				) {
					Text(
						text = track.title,
						style = MaterialTheme.typography.bodyMedium,
						fontWeight = FontWeight.SemiBold,
						maxLines = 1,
						overflow = TextOverflow.Ellipsis,
					)
					Text(
						text = subtitleDisplay,
						style = MaterialTheme.typography.bodySmall,
						color = MaterialTheme.colorScheme.onSurfaceVariant,
						maxLines = 1,
						overflow = TextOverflow.Ellipsis,
					)
				}

				if (showIngest) {
					Spacer(Modifier.width(6.dp))
					val bg = if (isEnqueued) {
						MaterialTheme.colorScheme.meloPositive.copy(alpha = 0.12f)
					} else {
						MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
					}
					val fg = if (isEnqueued) {
						MaterialTheme.colorScheme.meloPositive
					} else {
						MaterialTheme.colorScheme.primary
					}
					Surface(
						modifier = Modifier
							.height(26.dp)
							.clip(CircleShape)
							.clickable(enabled = !isEnqueued) { onEnqueueIngest() },
						shape = CircleShape,
						color = bg,
						border = BorderStroke(IosHairlineWidth, fg.copy(alpha = 0.28f)),
					) {
						Row(
							modifier = Modifier.fillMaxHeight().padding(horizontal = 9.dp),
							verticalAlignment = Alignment.CenterVertically,
							horizontalArrangement = Arrangement.spacedBy(3.dp),
						) {
							Icon(
								imageVector = if (isEnqueued) Icons.Rounded.Check else Icons.Rounded.CloudDownload,
								contentDescription = null,
								tint = fg,
								modifier = Modifier.size(12.dp),
							)
							Text(
								text = if (isEnqueued) "已入库" else "入库",
								style = MaterialTheme.typography.labelSmall,
								fontWeight = FontWeight.SemiBold,
								color = fg,
								maxLines = 1,
							)
						}
					}
				}

				val miniPlayInteraction = remember { MutableInteractionSource() }
				IconButton(
					onClick = onTogglePlayPause,
					interactionSource = miniPlayInteraction,
					modifier = Modifier.iosLiquidPress(miniPlayInteraction, pressedScale = 1.06f),
				) {
					if (isLoading) {
						CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
					} else {
						Icon(
							imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
							contentDescription = if (isPlaying) "暂停" else "播放",
						)
					}
				}
				val miniNextInteraction = remember { MutableInteractionSource() }
				IconButton(
					onClick = onNext,
					interactionSource = miniNextInteraction,
					modifier = Modifier.iosLiquidPress(miniNextInteraction, pressedScale = 1.06f),
				) {
					Icon(Icons.Rounded.SkipNext, contentDescription = "下一首")
				}
			}

			// 独立隔离于父重组之外的底部 2.dp 进度条
			IosMiniPlayerProgressBar(progressFlow = progressFlow)
		}
	}
}

@Composable
private fun IosMiniPlayerProgressBar(
	progressFlow: StateFlow<IosPlaybackProgress>,
	modifier: Modifier = Modifier,
) {
	val progress by progressFlow.collectAsState()
	val animatedFractionState = animateFloatAsState(
		targetValue = progress.fraction,
		animationSpec = tween(durationMillis = 180),
		label = "IosMiniPlayerProgress",
	)
	val bufferedFractionState = rememberUpdatedState(progress.bufferedFraction)
	val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)
	val bufferedColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
	val startColor = MaterialTheme.colorScheme.primary
	val endColor = MaterialTheme.colorScheme.meloGoldText

	Spacer(
		modifier = modifier
			.fillMaxWidth()
			.height(2.dp)
			.drawWithCache {
				val progressBrush = Brush.horizontalGradient(listOf(startColor, endColor))
				onDrawBehind {
					drawRect(color = trackColor)
					val bufferedFraction = bufferedFractionState.value
					if (bufferedFraction > 0f) {
						drawRect(
							color = bufferedColor,
							size = Size(width = size.width * bufferedFraction, height = size.height),
						)
					}
					val fraction = animatedFractionState.value
					if (fraction > 0f) {
						drawRect(
							brush = progressBrush,
							size = Size(width = size.width * fraction, height = size.height),
						)
					}
				}
			},
	)
}

private val IosMiniPlayerShape = RoundedCornerShape(20.dp)
private val IosNavDockShape = RoundedCornerShape(24.dp)
private val IosNavDockTabShape = RoundedCornerShape(18.dp)

private val IosNavPillDarkBase = Color(0xFF38BDF8).copy(alpha = 0.20f)
private val IosNavPillLightBase = Color.White.copy(alpha = 0.80f)

private val IosNavPillDarkGloss: Brush = Brush.verticalGradient(
	0.0f to Color.White.copy(alpha = 0.20f),
	0.38f to Color(0xFF7DD3FC).copy(alpha = 0.06f),
	0.72f to Color.Transparent,
	1.0f to Color(0xFF7DD3FC).copy(alpha = 0.08f),
)

private val IosNavPillLightGloss: Brush = Brush.verticalGradient(
	0.0f to Color.White.copy(alpha = 0.94f),
	0.42f to Color.White.copy(alpha = 0.22f),
	0.78f to Color.Transparent,
	1.0f to Color.White.copy(alpha = 0.42f),
)

private val IosNavPillDarkStroke: Brush = Brush.verticalGradient(
	0.0f to Color.White.copy(alpha = 0.34f),
	0.50f to Color(0xFF7DD3FC).copy(alpha = 0.16f),
	1.0f to Color.White.copy(alpha = 0.18f),
)

private val IosNavPillLightStroke: Brush = Brush.verticalGradient(
	0.0f to Color.White.copy(alpha = 0.98f),
	0.50f to Color(0xFF0071E3).copy(alpha = 0.10f),
	1.0f to Color.White.copy(alpha = 0.86f),
)

@Composable
private fun MeloIosNavDock(
	currentTab: IosRootTab,
	serverActiveTasks: Int,
	offlineStateFlow: StateFlow<IosPhoneOfflineState>,
	onSelectTab: (IosRootTab) -> Unit,
	modifier: Modifier = Modifier,
) {
	val isLiquid = LocalIosLiquidGlass.current
	val isDark = MaterialTheme.colorScheme.isMeloDark
	val offlineState by offlineStateFlow.collectAsState()
	val totalStudioBadge = serverActiveTasks + offlineState.activeDownloads.size
	val tabs = IosRootTab.entries
	val selectedIndex = tabs.indexOf(currentTab).coerceAtLeast(0)
	val animatedIndex = if (isLiquid) {
		animateFloatAsState(
			targetValue = selectedIndex.toFloat(),
			animationSpec = IosLiquidTabSpring,
			label = "IosLiquidNavPillIndex",
		).value
	} else {
		selectedIndex.toFloat()
	}

	Surface(
		modifier = modifier
			.fillMaxWidth()
			.height(62.dp),
		shape = IosNavDockShape,
		color = MaterialTheme.colorScheme.meloGlassSurface,
		border = if (isLiquid) {
			iosLiquidChromeBorder(isDark)
		} else {
			BorderStroke(IosHairlineWidth, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
		},
		shadowElevation = if (isLiquid) 0.dp else 4.dp,
	) {
		Row(
			modifier = Modifier
				.fillMaxSize()
				.iosLiquidSurfaceSheen()
				.padding(horizontal = 6.dp, vertical = 5.dp)
				.drawBehind {
					if (!isLiquid || tabs.isEmpty()) return@drawBehind
					val tabCount = tabs.size.toFloat()
					val slotWidth = size.width / tabCount
					val delta = abs(animatedIndex - selectedIndex.toFloat()).coerceAtMost(1f)
					val stretch = 1f + delta * 0.14f
					val pillWidth = (slotWidth * stretch).coerceAtMost(size.width)
					val centerX = (animatedIndex + 0.5f) * slotWidth
					val pillLeft = (centerX - pillWidth * 0.5f)
						.coerceIn(0f, (size.width - pillWidth).coerceAtLeast(0f))
					val radiusPx = 18.dp.toPx().coerceAtMost(size.height * 0.5f)
					val cornerRadius = CornerRadius(radiusPx, radiusPx)
					val pillTopLeft = Offset(pillLeft, 0f)
					val pillSize = Size(pillWidth, size.height)

					drawRoundRect(
						color = if (isDark) IosNavPillDarkBase else IosNavPillLightBase,
						topLeft = pillTopLeft,
						size = pillSize,
						cornerRadius = cornerRadius,
					)
					drawRoundRect(
						brush = if (isDark) IosNavPillDarkGloss else IosNavPillLightGloss,
						topLeft = pillTopLeft,
						size = pillSize,
						cornerRadius = cornerRadius,
					)
					val strokePx = 0.8.dp.toPx()
					val halfStroke = strokePx * 0.5f
					val innerRadiusPx = (radiusPx - halfStroke).coerceAtLeast(0f)
					drawRoundRect(
						brush = if (isDark) IosNavPillDarkStroke else IosNavPillLightStroke,
						topLeft = Offset(pillLeft + halfStroke, halfStroke),
						size = Size(
							width = (pillWidth - strokePx).coerceAtLeast(0f),
							height = (size.height - strokePx).coerceAtLeast(0f),
						),
						cornerRadius = CornerRadius(innerRadiusPx, innerRadiusPx),
						style = Stroke(width = strokePx),
					)
				},
			horizontalArrangement = Arrangement.SpaceEvenly,
			verticalAlignment = Alignment.CenterVertically,
		) {
			tabs.forEach { tab ->
				val selected = tab == currentTab
				val interactionSource = remember { MutableInteractionSource() }
				val tabBg = if (isLiquid) {
					Color.Transparent
				} else {
					animateColorAsState(
						targetValue = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent,
						animationSpec = tween(150),
						label = "IosDockTabBg_${tab.name}",
					).value
				}
				val fg by animateColorAsState(
					targetValue = if (selected) {
						MaterialTheme.colorScheme.primary
					} else {
						MaterialTheme.colorScheme.onSurfaceVariant
					},
					animationSpec = tween(150),
					label = "IosDockTabFg_${tab.name}",
				)

				Box(
					modifier = Modifier
						.weight(1f)
						.fillMaxHeight()
						.iosLiquidPress(interactionSource, pressedScale = 1.035f)
						.clip(IosNavDockTabShape)
						.then(if (!isLiquid) Modifier.background(tabBg) else Modifier)
						.clickable(
							interactionSource = interactionSource,
							indication = null,
							onClick = { onSelectTab(tab) },
						),
					contentAlignment = Alignment.Center,
				) {
					Column(
						horizontalAlignment = Alignment.CenterHorizontally,
						verticalArrangement = Arrangement.spacedBy(2.dp),
					) {
						Box(contentAlignment = Alignment.TopEnd) {
							Icon(
								imageVector = tab.icon,
								contentDescription = tab.label,
								tint = fg,
								modifier = Modifier.size(22.dp),
							)
							if (tab == IosRootTab.STUDIO && totalStudioBadge > 0) {
								Box(
									modifier = Modifier
										.offset(x = 10.dp, y = (-3).dp)
										.clip(CircleShape)
										.background(MaterialTheme.colorScheme.primary)
										.padding(horizontal = 4.dp, vertical = 1.dp),
								) {
									Text(
										text = if (totalStudioBadge > 99) "99+" else "$totalStudioBadge",
										style = MaterialTheme.typography.labelSmall.copy(
											fontSize = 9.sp,
											fontWeight = FontWeight.Bold,
										).tabularNums(),
										color = MaterialTheme.colorScheme.onPrimary,
										maxLines = 1,
									)
								}
							}
						}
						Text(
							text = tab.label,
							style = MaterialTheme.typography.labelSmall.copy(
								fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
							),
							color = fg,
							maxLines = 1,
							overflow = TextOverflow.Ellipsis,
						)
					}
				}
			}
		}
	}
}

@Composable
private fun NowPlayingFullScreenSheet(
	track: IosTrackItem,
	playerState: IosPlayerUiState,
	isStarred: Boolean,
	isOffline: Boolean,
	meloAuthenticated: Boolean,
	enqueuedIds: Set<String>,
	activeDownloadIds: Set<String>,
	seedColor: Color,
	subsonicManager: IosSubsonicManager,
	audioPlayer: IosAudioPlayer,
	onEnqueueIngest: (IosTrackItem) -> Unit,
	onShowNotice: (String) -> Unit,
	onDismiss: () -> Unit,
) {
	val scope = rememberCoroutineScope()
	val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
	val prefs by subsonicManager.prefs.collectAsState()
	val pipActive by IosPipLyricsBridge.isPipActive.collectAsState()
	val pipSupported by IosPipLyricsBridge.isPipSupported.collectAsState()
	var showLyricsMode by remember { mutableStateOf(false) }
	var showQueueSheet by remember { mutableStateOf(false) }
	var showSleepSheet by remember { mutableStateOf(false) }
	var showSpeedSheet by remember { mutableStateOf(false) }
	var showLyricsSettingsSheet by remember { mutableStateOf(false) }
	var confirmDeleteOfflineTrack by remember { mutableStateOf<IosTrackItem?>(null) }
	var moreMenuOpen by remember { mutableStateOf(false) }
	var verticalSwipeOffset by remember { mutableFloatStateOf(0f) }

	val coverUrl = track.coverUrl ?: subsonicManager.buildCoverUrl(track.coverArtId, size = 1024)
	val artworkScale by animateFloatAsState(
		targetValue = if (playerState.isPlaying) 1.0f else 0.90f,
		animationSpec = spring(
			dampingRatio = Spring.DampingRatioMediumBouncy,
			stiffness = Spring.StiffnessLow,
		),
		label = "IosArtworkBreathScale",
	)

	val isLiquid = LocalIosLiquidGlass.current
	val isDark = MaterialTheme.colorScheme.isMeloDark

	Surface(
		modifier = Modifier
			.fillMaxSize()
			.pointerInput(Unit) {
				detectVerticalDragGestures(
					onDragEnd = {
						if (verticalSwipeOffset > 150f) onDismiss()
						verticalSwipeOffset = 0f
					},
					onDragCancel = { verticalSwipeOffset = 0f },
					onVerticalDrag = { _, dragAmount ->
						if (dragAmount > 0f) verticalSwipeOffset += dragAmount
					},
				)
			},
		color = MaterialTheme.colorScheme.background,
	) {
		Box(modifier = Modifier.fillMaxSize()) {
			BlendBackground(
				coverUrl = coverUrl,
				seedColor = seedColor,
				isPaused = !playerState.isPlaying,
			)

			Column(
				modifier = Modifier
					.fillMaxSize()
					.statusBarsPadding()
					.navigationBarsPadding()
					.padding(horizontal = 20.dp, vertical = 10.dp),
			) {
				// 顶栏：收起 + 绝对居中的 [封面 | 歌词] 滑翔胶囊 + 右侧动效工具按钮与队列
				Box(
					modifier = Modifier.fillMaxWidth(),
				) {
					IosNowPlayingCircleButton(
						onClick = onDismiss,
						isLiquid = isLiquid,
						isDark = isDark,
						modifier = Modifier.align(Alignment.CenterStart),
					) {
						Icon(
							Icons.Rounded.KeyboardArrowDown,
							contentDescription = "收起播放页",
							tint = MaterialTheme.colorScheme.onSurface,
						)
					}

					val selectedStageIndex = if (showLyricsMode) 1 else 0
					val animatedStageIndex = if (isLiquid) {
						animateFloatAsState(
							targetValue = selectedStageIndex.toFloat(),
							animationSpec = IosLiquidTabSpring,
							label = "IosNowPlayingToggleIndex",
						).value
					} else {
						selectedStageIndex.toFloat()
					}
					Surface(
						modifier = Modifier.align(Alignment.Center),
						shape = CircleShape,
						color = MaterialTheme.colorScheme.meloGlassSurface,
						border = iosSurfaceBorder(),
					) {
						Row(
							modifier = Modifier
								.width(IntrinsicSize.Max)
								.iosLiquidSurfaceSheen()
								.padding(3.dp)
								.drawBehind {
									if (!isLiquid) return@drawBehind
									val slotWidth = size.width / 2f
									val delta = abs(animatedStageIndex - selectedStageIndex.toFloat()).coerceAtMost(1f)
									val stretch = 1f + delta * 0.14f
									val pillWidth = (slotWidth * stretch).coerceAtMost(size.width)
									val centerX = (animatedStageIndex + 0.5f) * slotWidth
									val pillLeft = (centerX - pillWidth * 0.5f)
										.coerceIn(0f, (size.width - pillWidth).coerceAtLeast(0f))
									val radiusPx = size.height * 0.5f
									val cornerRadius = CornerRadius(radiusPx, radiusPx)
									val pillTopLeft = Offset(pillLeft, 0f)
									val pillSize = Size(pillWidth, size.height)

									drawRoundRect(
										color = if (isDark) IosNavPillDarkBase else IosNavPillLightBase,
										topLeft = pillTopLeft,
										size = pillSize,
										cornerRadius = cornerRadius,
									)
									drawRoundRect(
										brush = if (isDark) IosNavPillDarkGloss else IosNavPillLightGloss,
										topLeft = pillTopLeft,
										size = pillSize,
										cornerRadius = cornerRadius,
									)
									val strokePx = 0.75.dp.toPx()
									val halfStroke = strokePx * 0.5f
									val innerRadius = (radiusPx - halfStroke).coerceAtLeast(0f)
									drawRoundRect(
										brush = if (isDark) IosNavPillDarkStroke else IosNavPillLightStroke,
										topLeft = Offset(pillLeft + halfStroke, halfStroke),
										size = Size(
											width = (pillWidth - strokePx).coerceAtLeast(0f),
											height = (size.height - strokePx).coerceAtLeast(0f),
										),
										cornerRadius = CornerRadius(innerRadius, innerRadius),
										style = Stroke(width = strokePx),
									)
								},
							verticalAlignment = Alignment.CenterVertically,
						) {
							listOf(false to "封面", true to "歌词").forEach { (isLyrics, label) ->
								val selected = showLyricsMode == isLyrics
								val modeInteraction = remember { MutableInteractionSource() }
								val labelColor by animateColorAsState(
									targetValue = when {
										selected && isLiquid -> MaterialTheme.colorScheme.primary
										selected -> MaterialTheme.colorScheme.onPrimary
										else -> MaterialTheme.colorScheme.onSurfaceVariant
									},
									animationSpec = tween(150),
									label = "IosNpToggleFg_$isLyrics",
								)
								Box(
									modifier = Modifier
										.weight(1f)
										.iosLiquidPress(modeInteraction, pressedScale = 1.04f)
										.clip(CircleShape)
										.background(if (!isLiquid && selected) MaterialTheme.colorScheme.primary else Color.Transparent)
										.clickable(
											interactionSource = modeInteraction,
											indication = if (isLiquid) null else LocalIndication.current,
											onClick = { showLyricsMode = isLyrics },
										)
										.padding(horizontal = 14.dp, vertical = 5.dp),
									contentAlignment = Alignment.Center,
								) {
									Text(
										text = label,
										style = MaterialTheme.typography.labelMedium,
										fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
										color = labelColor,
										maxLines = 1,
										softWrap = false,
									)
								}
							}
						}
					}

					Row(
						modifier = Modifier.align(Alignment.CenterEnd),
						horizontalArrangement = Arrangement.spacedBy(4.dp),
						verticalAlignment = Alignment.CenterVertically,
					) {
						AnimatedVisibility(
							visible = showLyricsMode,
							enter = fadeIn(tween(180)) + expandHorizontally(expandFrom = Alignment.End),
							exit = fadeOut(tween(140)) + shrinkHorizontally(shrinkTowards = Alignment.End),
						) {
							Row(
								horizontalArrangement = Arrangement.spacedBy(4.dp),
								verticalAlignment = Alignment.CenterVertically,
							) {
								IconButton(
									onClick = {
										when {
											pipActive -> IosPipLyricsBridge.stopPictureInPicture()
											!pipSupported -> onShowNotice("当前设备不支持画中画")
											else -> {
												subsonicManager.updatePrefs { it.copy(pipLyricsEnabled = true) }
												IosPipLyricsBridge.startPictureInPicture()
											}
										}
									},
									modifier = Modifier.size(36.dp),
								) {
									Icon(
										imageVector = Icons.Rounded.PictureInPictureAlt,
										contentDescription = if (pipActive) "关闭画中画歌词" else "开启画中画歌词",
										tint = when {
											pipActive -> MaterialTheme.colorScheme.primary
											!pipSupported -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
											else -> MaterialTheme.colorScheme.onSurface
										},
									)
								}
								IconButton(
									onClick = { showLyricsSettingsSheet = true },
									modifier = Modifier.size(36.dp),
								) {
									Icon(
										imageVector = Icons.Rounded.Tune,
										contentDescription = "歌词样式与设置",
										tint = MaterialTheme.colorScheme.onSurface,
									)
								}
								Box {
									IconButton(onClick = { moreMenuOpen = true }, modifier = Modifier.size(36.dp)) {
										Icon(
											imageVector = Icons.Rounded.MoreHoriz,
											contentDescription = "歌词设置",
											tint = MaterialTheme.colorScheme.onSurface,
										)
									}
									DropdownMenu(
										expanded = moreMenuOpen,
										onDismissRequest = { moreMenuOpen = false },
									) {
										Column(
											modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
											verticalArrangement = Arrangement.spacedBy(8.dp),
										) {
											Text(
												text = "歌词偏移",
												style = MaterialTheme.typography.labelMedium,
												color = MaterialTheme.colorScheme.onSurfaceVariant,
											)
											Row(
												horizontalArrangement = Arrangement.spacedBy(6.dp),
												verticalAlignment = Alignment.CenterVertically,
											) {
												IosSettingsStepPill(
													label = "-100",
													onClick = { audioPlayer.adjustLyricsOffset(-100) },
													modifier = Modifier.widthIn(min = 54.dp),
												)
												IosSettingsStepPill(
													label = if (playerState.lyricsOffsetMs == 0) {
														"0ms"
													} else {
														IosSettingsFormatOffsetLabel(playerState.lyricsOffsetMs)
													},
													highlighted = playerState.lyricsOffsetMs != 0,
													onClick = { audioPlayer.resetLyricsOffset() },
													modifier = Modifier.widthIn(min = 64.dp),
												)
												IosSettingsStepPill(
													label = "+100",
													onClick = { audioPlayer.adjustLyricsOffset(100) },
													modifier = Modifier.widthIn(min = 54.dp),
												)
											}
										}
									}
								}
							}
						}

						IosNowPlayingCircleButton(
							onClick = { showQueueSheet = true },
							isLiquid = isLiquid,
							isDark = isDark,
						) {
							Icon(
								Icons.Rounded.QueueMusic,
								contentDescription = "播放队列",
								tint = MaterialTheme.colorScheme.onSurface,
							)
						}
					}
				}

				// 主舞台：Layer 0（封面 + 下部控制区）↔ Layer 1（全高沉浸歌词），预挂载双层 + GPU graphicsLayer 交叠过渡，零重排闪烁
				val stageProgressState = animateFloatAsState(
					targetValue = if (showLyricsMode) 1f else 0f,
					animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing),
					label = "IosNowPlayingStageProgress",
				)
				val stageShiftPx = with(LocalDensity.current) { 18.dp.toPx() }
				val artworkScaleState = rememberUpdatedState(artworkScale)
				val rawId = track.rawId
				val showIngest = track.sourceType == IosTrackSource.MELOKEEP &&
					rawId.isNotBlank() &&
					!rawId.startsWith("file:") &&
					!rawId.startsWith("asset:") &&
					meloAuthenticated
				val isEnqueued = rawId in enqueuedIds || rawId in activeDownloadIds

				Box(
					modifier = Modifier
						.weight(1f)
						.fillMaxWidth(),
				) {
					// Layer 0：封面与下部完整控播层（歌词态整体淡出并屏蔽语义与触控，释放全高歌词视野）
					Box(
						modifier = Modifier
							.fillMaxSize()
							.zIndex(if (showLyricsMode) 0f else 1f)
							.then(
								if (showLyricsMode) {
									Modifier
										.clearAndSetSemantics { hideFromAccessibility() }
										.pointerInput(Unit) {
											awaitPointerEventScope {
												while (true) {
													val event = awaitPointerEvent(PointerEventPass.Initial)
													event.changes.forEach { it.consume() }
												}
											}
										}
								} else {
									Modifier
								},
							)
							.graphicsLayer {
								val p = stageProgressState.value
								val scale = 1f - 0.045f * p
								scaleX = scale
								scaleY = scale
								translationY = -stageShiftPx * p
								alpha = (1f - p * 1.18f).coerceIn(0f, 1f)
							},
					) {
						Column(modifier = Modifier.fillMaxSize()) {
							Box(
								modifier = Modifier
									.weight(1f)
									.fillMaxWidth()
									.padding(vertical = 8.dp),
								contentAlignment = Alignment.Center,
							) {
								Box(
									modifier = Modifier
										.fillMaxWidth()
										.aspectRatio(1f)
										.padding(12.dp)
										.graphicsLayer {
											val scale = artworkScaleState.value
											scaleX = scale
											scaleY = scale
										}
										.shadow(16.dp, RoundedCornerShape(22.dp))
										.clip(RoundedCornerShape(22.dp))
										.clickable(enabled = !showLyricsMode) { showLyricsMode = true },
								) {
									CoverArtBox(
										coverUrl = coverUrl,
										modifier = Modifier.fillMaxSize(),
										cornerRadius = 22.dp,
									)
								}
							}

							// 下部控制区
							Column(
								modifier = Modifier.fillMaxWidth(),
								verticalArrangement = Arrangement.spacedBy(8.dp),
							) {
								// 曲名 + 歌手专辑 + 收藏/离线/入库操作
								Row(
									modifier = Modifier.fillMaxWidth(),
									verticalAlignment = Alignment.CenterVertically,
									horizontalArrangement = Arrangement.spacedBy(8.dp),
								) {
									Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
										Text(
											text = track.title,
											style = MaterialTheme.typography.titleLarge,
											fontWeight = FontWeight.Bold,
											color = MaterialTheme.colorScheme.onBackground,
											maxLines = 1,
											overflow = TextOverflow.Ellipsis,
										)
										Text(
											text = listOfNotNull(
												track.artist.takeIf { it.isNotBlank() },
												track.album.takeIf { it.isNotBlank() },
											).joinToString(" · "),
											style = MaterialTheme.typography.bodyMedium,
											color = MaterialTheme.colorScheme.onSurfaceVariant,
											maxLines = 1,
											overflow = TextOverflow.Ellipsis,
										)
									}
									Row(
										verticalAlignment = Alignment.CenterVertically,
										horizontalArrangement = Arrangement.spacedBy(4.dp),
									) {
										if (showIngest) {
											val bg = if (isEnqueued) {
												MaterialTheme.colorScheme.meloPositive.copy(alpha = 0.14f)
											} else {
												MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
											}
											val fg = if (isEnqueued) {
												MaterialTheme.colorScheme.meloPositive
											} else {
												MaterialTheme.colorScheme.primary
											}
											Surface(
												modifier = Modifier
													.height(28.dp)
													.clip(CircleShape)
													.clickable(enabled = !isEnqueued) { onEnqueueIngest(track) },
												shape = CircleShape,
												color = bg,
												border = BorderStroke(IosHairlineWidth, fg.copy(alpha = 0.30f)),
											) {
												Row(
													modifier = Modifier.fillMaxHeight().padding(horizontal = 10.dp),
													verticalAlignment = Alignment.CenterVertically,
													horizontalArrangement = Arrangement.spacedBy(4.dp),
												) {
													Icon(
														imageVector = if (isEnqueued) Icons.Rounded.Check else Icons.Rounded.CloudDownload,
														contentDescription = null,
														tint = fg,
														modifier = Modifier.size(13.dp),
													)
													Text(
														text = if (isEnqueued) "已入库" else "入库",
														style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
														color = fg,
														maxLines = 1,
													)
												}
											}
										}
										val downloadProgress = playerState.downloadingProgress[track.id]
										when {
											downloadProgress != null -> {
												IconButton(
													onClick = {
														audioPlayer.cancelDownload(track.id)
														onShowNotice("已取消离线缓存：${track.title}")
													},
												) {
													CircularProgressIndicator(
														progress = { downloadProgress.coerceIn(0.05f, 1f) },
														modifier = Modifier.size(18.dp),
														strokeWidth = 2.dp,
													)
												}
											}

											isOffline -> {
												IconButton(onClick = { confirmDeleteOfflineTrack = track }) {
													Icon(
														imageVector = Icons.Rounded.OfflinePin,
														contentDescription = "已离线，点击删除缓存",
														tint = MaterialTheme.colorScheme.primary,
													)
												}
											}

											track.sourceType == IosTrackSource.DEVICE -> Unit

											else -> {
												IconButton(
													onClick = {
														audioPlayer.downloadTrackOffline(track)
														onShowNotice(iosLibOfflineQueueNotice(1))
													},
												) {
													Icon(
														imageVector = Icons.Rounded.CloudDownload,
														contentDescription = "离线到手机",
														tint = MaterialTheme.colorScheme.onSurfaceVariant,
													)
												}
											}
										}
										if (track.sourceType == IosTrackSource.NAVIDROME) {
											IconButton(onClick = { scope.launch { subsonicManager.toggleStar(track) } }) {
												Icon(
													imageVector = if (isStarred) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
													contentDescription = "收藏",
													tint = if (isStarred) Color(0xFFFF5C75) else MaterialTheme.colorScheme.onSurfaceVariant,
												)
											}
										}
									}
								}

								// 高频进度滑块隔离块（独立订阅 progressFlow，非激活层停止订阅）
								NowPlayingProgressControls(
									progressFlow = audioPlayer.progressFlow,
									formatBadge = track.displayFormatBadge,
									isBuffering = playerState.isLoading,
									active = !showLyricsMode,
									onSeekTo = { audioPlayer.seekTo(it) },
								)

								// 主控播按键区
								Row(
									modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
									horizontalArrangement = Arrangement.SpaceEvenly,
									verticalAlignment = Alignment.CenterVertically,
								) {
									val shuffleInteraction = remember { MutableInteractionSource() }
									IconButton(
										onClick = { audioPlayer.toggleShuffle() },
										interactionSource = shuffleInteraction,
										modifier = Modifier.iosLiquidPress(shuffleInteraction, pressedScale = 1.06f),
									) {
										Icon(
											Icons.Rounded.Shuffle,
											contentDescription = "随机播放",
											tint = if (playerState.shuffleEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
										)
									}
									val prevInteraction = remember { MutableInteractionSource() }
									IconButton(
										onClick = { audioPlayer.previous() },
										interactionSource = prevInteraction,
										modifier = Modifier.size(48.dp).iosLiquidPress(prevInteraction, pressedScale = 1.06f),
									) {
										Icon(Icons.Rounded.SkipPrevious, contentDescription = "上一首", tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(34.dp))
									}
									val playInteraction = remember { MutableInteractionSource() }
									FilledIconButton(
										onClick = { audioPlayer.togglePlayPause() },
										interactionSource = playInteraction,
										modifier = Modifier
											.size(66.dp)
											.iosLiquidPress(playInteraction, pressedScale = 1.055f)
											.then(
												if (isLiquid) {
													Modifier.border(0.9.dp, iosLiquidBorderBrush(isDark), CircleShape)
												} else {
													Modifier
												},
											),
										shape = CircleShape,
										colors = IconButtonDefaults.filledIconButtonColors(
											containerColor = MaterialTheme.colorScheme.primary,
											contentColor = MaterialTheme.colorScheme.onPrimary,
										),
									) {
										if (playerState.isLoading) {
											CircularProgressIndicator(modifier = Modifier.size(26.dp), strokeWidth = 3.dp, color = MaterialTheme.colorScheme.onPrimary)
										} else {
											Icon(
												imageVector = if (playerState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
												contentDescription = if (playerState.isPlaying) "暂停" else "播放",
												modifier = Modifier.size(34.dp),
											)
										}
									}
									val nextInteraction = remember { MutableInteractionSource() }
									IconButton(
										onClick = { audioPlayer.next() },
										interactionSource = nextInteraction,
										modifier = Modifier.size(48.dp).iosLiquidPress(nextInteraction, pressedScale = 1.06f),
									) {
										Icon(Icons.Rounded.SkipNext, contentDescription = "下一首", tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(34.dp))
									}
									val repeatInteraction = remember { MutableInteractionSource() }
									IconButton(
										onClick = { audioPlayer.cycleRepeatMode() },
										interactionSource = repeatInteraction,
										modifier = Modifier.iosLiquidPress(repeatInteraction, pressedScale = 1.06f),
									) {
										val repeatIcon = if (playerState.repeatMode == IosRepeatMode.ONE) {
											Icons.Rounded.RepeatOne
										} else {
											Icons.Rounded.Repeat
										}
										val repeatTint = if (playerState.repeatMode != IosRepeatMode.OFF) {
											MaterialTheme.colorScheme.primary
										} else {
											MaterialTheme.colorScheme.onSurfaceVariant
										}
										Icon(repeatIcon, contentDescription = "循环模式", tint = repeatTint)
									}
								}

								// 底部辅助按钮行（固定 38.dp 胶囊，内部绘制 sheen，零外部 48dp 光环）
								Row(
									modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
									horizontalArrangement = Arrangement.SpaceEvenly,
									verticalAlignment = Alignment.CenterVertically,
								) {
									IosNowPlayingAuxPill(
										onClick = { showSpeedSheet = true },
										isLiquid = isLiquid,
										isDark = isDark,
									) {
										val speedActive = abs(playerState.playbackSpeed - 1.0f) > 0.005f
										val speedTint = if (speedActive) {
											MaterialTheme.colorScheme.primary
										} else {
											MaterialTheme.colorScheme.onSurfaceVariant
										}
										Icon(Icons.Rounded.Speed, contentDescription = null, tint = speedTint, modifier = Modifier.size(18.dp))
										Spacer(Modifier.width(4.dp))
										Text("${playerState.playbackSpeed}x", color = speedTint, style = MaterialTheme.typography.labelLarge.tabularNums())
									}
									IosNowPlayingAuxPill(
										onClick = { showSleepSheet = true },
										isLiquid = isLiquid,
										isDark = isDark,
									) {
										val timerActive = playerState.sleepTimer.active
										val timerLabel = when {
											!timerActive -> "定时"
											playerState.sleepTimer.stopAfterCurrent -> "播完本首"
											else -> "${(playerState.sleepTimer.remainingSeconds / 60L).coerceAtLeast(1L)}m"
										}
										Icon(
											Icons.Rounded.Bedtime,
											contentDescription = null,
											tint = if (timerActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
											modifier = Modifier.size(18.dp),
										)
										Spacer(Modifier.width(4.dp))
										Text(
											text = timerLabel,
											color = if (timerActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
											style = MaterialTheme.typography.labelLarge.tabularNums(),
										)
									}
									IosNowPlayingAuxPill(
										onClick = { showQueueSheet = true },
										isLiquid = isLiquid,
										isDark = isDark,
									) {
										Icon(Icons.Rounded.QueueMusic, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
										Spacer(Modifier.width(4.dp))
										Text("队列 (${playerState.queue.size})", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge.tabularNums())
									}
								}
							}
						}
					}

					// Layer 1：全高沉浸歌词层（占满顶栏到底部安全区全部可视高度）
					Box(
						modifier = Modifier
							.fillMaxSize()
							.zIndex(if (showLyricsMode) 1f else 0f)
							.then(
								if (!showLyricsMode) {
									Modifier
										.clearAndSetSemantics { hideFromAccessibility() }
										.pointerInput(Unit) {
											awaitPointerEventScope {
												while (true) {
													val event = awaitPointerEvent(PointerEventPass.Initial)
													event.changes.forEach { it.consume() }
												}
											}
										}
								} else {
									Modifier
								},
							)
							.graphicsLayer {
								val p = stageProgressState.value
								val scale = 0.96f + 0.04f * p
								scaleX = scale
								scaleY = scale
								translationY = stageShiftPx * (1f - p)
								alpha = ((p - 0.08f) / 0.92f).coerceIn(0f, 1f)
							},
						contentAlignment = Alignment.Center,
					) {
						NowPlayingLyricsPanel(
							lyrics = playerState.lyrics,
							loading = playerState.lyricsLoading,
							progressFlow = audioPlayer.progressFlow,
							offsetMs = playerState.lyricsOffsetMs,
							prefs = prefs,
							interactive = showLyricsMode,
							onSeekTo = { audioPlayer.seekTo(it) },
						)
					}
				}
			}
		}
	}

	if (showQueueSheet) {
		QueueManagerSheet(
			queue = playerState.queue,
			currentIndex = playerState.currentIndex,
			hostNavBottom = navBottom,
			onPlayAtIndex = { idx -> audioPlayer.skipToQueueIndex(idx) },
			onPlayNextMove = { idx ->
				val target = (playerState.currentIndex + 1).coerceAtMost(playerState.queue.lastIndex)
				val adjustedTarget = if (idx < target) target - 1 else target
				audioPlayer.moveQueueItem(idx, adjustedTarget)
			},
			onMoveUp = { idx -> if (idx > 0) audioPlayer.moveQueueItem(idx, idx - 1) },
			onMoveDown = { idx -> if (idx < playerState.queue.lastIndex) audioPlayer.moveQueueItem(idx, idx + 1) },
			onRemove = { idx -> audioPlayer.removeQueueItem(idx) },
			onClear = {
				audioPlayer.clearQueue()
				showQueueSheet = false
				onDismiss()
			},
			onDismiss = { showQueueSheet = false },
		)
	}

	if (showSleepSheet) {
		IosSleepTimerModalSheet(
			sleepTimer = playerState.sleepTimer,
			hostNavBottom = navBottom,
			onSetSleepTimer = { min, stopAfter ->
				audioPlayer.setSleepTimer(minutes = min, stopAfterCurrent = stopAfter)
			},
			onDismiss = { showSleepSheet = false },
		)
	}

	if (showSpeedSheet) {
		IosSpeedModalSheet(
			playbackSpeed = playerState.playbackSpeed,
			hostNavBottom = navBottom,
			onSetSpeed = { audioPlayer.setPlaybackSpeed(it) },
			onDismiss = { showSpeedSheet = false },
		)
	}

	IosLyricsAndStageSheet(
		audioPlayer = audioPlayer,
		subsonicManager = subsonicManager,
		presented = showLyricsSettingsSheet,
		onDismissRequest = { showLyricsSettingsSheet = false },
	)

	confirmDeleteOfflineTrack?.let { target ->
		AlertDialog(
			onDismissRequest = { confirmDeleteOfflineTrack = null },
			containerColor = meloModalSheetColor(fallback = MaterialTheme.colorScheme.surfaceContainerHigh),
			title = { Text("移除离线缓存") },
			text = { Text("确定删除「${target.title}」的手机离线缓存文件吗？") },
			confirmButton = {
				TextButton(
					onClick = {
						audioPlayer.deleteOfflineTrack(target.id)
						confirmDeleteOfflineTrack = null
					},
					colors = ButtonDefaults.textButtonColors(
						contentColor = MaterialTheme.colorScheme.error,
					),
				) {
					Text("移除")
				}
			},
			dismissButton = {
				TextButton(onClick = { confirmDeleteOfflineTrack = null }) {
					Text("取消")
				}
			},
		)
	}
}

@Composable
private fun IosNowPlayingCircleButton(
	onClick: () -> Unit,
	isLiquid: Boolean,
	isDark: Boolean,
	modifier: Modifier = Modifier,
	content: @Composable () -> Unit,
) {
	val interactionSource = remember { MutableInteractionSource() }
	CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 36.dp) {
		Surface(
			onClick = onClick,
			interactionSource = interactionSource,
			shape = CircleShape,
			color = if (isLiquid) MaterialTheme.colorScheme.meloCardSurface else Color.Transparent,
			border = if (isLiquid) iosLiquidCardBorder(isDark) else null,
			modifier = modifier
				.size(36.dp)
				.iosLiquidPress(interactionSource, pressedScale = 1.06f),
		) {
			Box(
				modifier = Modifier
					.fillMaxSize()
					.clip(CircleShape)
					.iosLiquidSurfaceSheen(),
				contentAlignment = Alignment.Center,
			) {
				content()
			}
		}
	}
}

@Composable
private fun IosNowPlayingAuxPill(
	onClick: () -> Unit,
	isLiquid: Boolean,
	isDark: Boolean,
	modifier: Modifier = Modifier,
	content: @Composable RowScope.() -> Unit,
) {
	val interactionSource = remember { MutableInteractionSource() }
	CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 38.dp) {
		Surface(
			onClick = onClick,
			interactionSource = interactionSource,
			shape = CircleShape,
			color = if (isLiquid) MaterialTheme.colorScheme.meloCardSurface else Color.Transparent,
			border = if (isLiquid) iosLiquidCardBorder(isDark) else null,
			modifier = modifier
				.height(38.dp)
				.iosLiquidPress(interactionSource, pressedScale = 1.04f),
		) {
			Row(
				modifier = Modifier
					.fillMaxHeight()
					.clip(CircleShape)
					.iosLiquidSurfaceSheen()
					.padding(horizontal = 14.dp),
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.Center,
				content = content,
			)
		}
	}
}

@Composable
private fun NowPlayingProgressControls(
	progressFlow: StateFlow<IosPlaybackProgress>,
	formatBadge: String,
	isBuffering: Boolean = false,
	active: Boolean = true,
	onSeekTo: (Long) -> Unit,
) {
	val progress = if (active) progressFlow.collectAsState().value else progressFlow.value
	var isDraggingSlider by remember { mutableStateOf(false) }
	var dragFraction by remember { mutableFloatStateOf(0f) }

	val durationMs = progress.durationMs.coerceAtLeast(0L)
	val displayFraction = if (isDraggingSlider) {
		dragFraction.coerceIn(0f, 1f)
	} else {
		progress.fraction
	}
	val displayPosMs = if (isDraggingSlider) {
		(displayFraction * durationMs).roundToLong()
	} else {
		progress.positionMs.coerceIn(0L, durationMs.coerceAtLeast(progress.positionMs))
	}
	val bufferedFraction = progress.bufferedFraction

	val sliderState = remember {
		SliderState(
			value = displayFraction,
			trackRange = 0f..1f,
		)
	}
	sliderState.value = displayFraction

	val primaryColor = MaterialTheme.colorScheme.primary
	val bufferedColor = primaryColor.copy(alpha = 0.32f)
	val sliderColors = SliderDefaults.colors(
		thumbColor = primaryColor,
		activeTrackColor = primaryColor,
		inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
	)
	val bufferedPath = remember { Path() }

	val shortCodec = remember(formatBadge) {
		formatBadge.substringBefore(" • ").trim().ifBlank { formatBadge.trim() }
	}
	val bufferedPct = (bufferedFraction * 100f).roundToInt().coerceIn(0, 100)
	val statusText = when {
		isBuffering -> "缓冲中 · ${MeloPlaybackBufferMetrics.formatNetworkSpeed(progress.networkBytesPerSec)}"
		progress.isLocalCached -> if (shortCodec.isNotBlank()) "$shortCodec · 已缓存" else "已缓存"
		progress.networkBytesPerSec > 0L -> {
			val speedText = MeloPlaybackBufferMetrics.formatNetworkSpeed(progress.networkBytesPerSec)
			if (shortCodec.isNotBlank()) "$shortCodec · ↓ $speedText" else "↓ $speedText"
		}
		durationMs > 0L && bufferedPct > 0 -> {
			if (shortCodec.isNotBlank()) "$shortCodec · 已缓冲 $bufferedPct%" else "已缓冲 $bufferedPct%"
		}
		else -> formatBadge
	}
	val statusColor = when {
		isBuffering || progress.networkBytesPerSec > 0L -> primaryColor
		else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
	}

	Column(modifier = Modifier.fillMaxWidth()) {
		Slider(
			state = sliderState,
			onValueChange = { raw ->
				val clamped = raw.coerceIn(0f, 1f)
				isDraggingSlider = true
				dragFraction = clamped
				sliderState.value = clamped
			},
			onValueChangeFinished = {
				isDraggingSlider = false
				if (durationMs > 0L) {
					onSeekTo((dragFraction.coerceIn(0f, 1f) * durationMs).roundToLong())
				}
			},
			modifier = Modifier.fillMaxWidth(),
			enabled = durationMs > 0L,
			colors = sliderColors,
			track = { state ->
				Box(
					modifier = Modifier.fillMaxWidth(),
					contentAlignment = Alignment.CenterStart,
				) {
					SliderDefaults.Track(
						sliderState = state,
						enabled = durationMs > 0L,
						colors = sliderColors,
					)
					if (durationMs > 0L && bufferedFraction > displayFraction) {
						Canvas(
							modifier = Modifier
								.matchParentSize()
								.clip(CircleShape),
						) {
							val trackWidth = size.width
							val trackHeight = size.height
							if (trackWidth <= 0f || trackHeight <= 0f) return@Canvas
							val thumbGapPx = if (isDraggingSlider) 7.dp.toPx() else 8.dp.toPx()
							val startOffset = (displayFraction * trackWidth + thumbGapPx).coerceAtLeast(0f)
							val endOffset = (bufferedFraction * trackWidth).coerceIn(0f, trackWidth)
							if (endOffset <= startOffset) return@Canvas

							val isRtl = layoutDirection == LayoutDirection.Rtl
							val segLeft = if (isRtl) trackWidth - endOffset else startOffset
							val segRight = if (isRtl) trackWidth - startOffset else endOffset
							val segWidth = (segRight - segLeft).coerceAtLeast(0f)
							if (segWidth <= 0f) return@Canvas

							val outerRadius = trackHeight / 2f
							val maxSegRadius = if (segWidth < trackHeight) segWidth / 2f else outerRadius
							val innerRadius = 2.dp.toPx().coerceAtMost(maxSegRadius)
							val endRadius = if (bufferedFraction >= 0.99f) maxSegRadius else innerRadius
							val thumbCorner = CornerRadius(innerRadius, innerRadius)
							val endCorner = CornerRadius(endRadius, endRadius)
							val roundRect = if (isRtl) {
								RoundRect(
									left = segLeft,
									top = 0f,
									right = segRight,
									bottom = trackHeight,
									topLeftCornerRadius = endCorner,
									topRightCornerRadius = thumbCorner,
									bottomRightCornerRadius = thumbCorner,
									bottomLeftCornerRadius = endCorner,
								)
							} else {
								RoundRect(
									left = segLeft,
									top = 0f,
									right = segRight,
									bottom = trackHeight,
									topLeftCornerRadius = thumbCorner,
									topRightCornerRadius = endCorner,
									bottomRightCornerRadius = endCorner,
									bottomLeftCornerRadius = thumbCorner,
								)
							}
							bufferedPath.reset()
							bufferedPath.addRoundRect(roundRect)
							drawPath(path = bufferedPath, color = bufferedColor)
						}
					}
				}
			},
		)
		Row(
			modifier = Modifier.fillMaxWidth(),
			horizontalArrangement = Arrangement.SpaceBetween,
			verticalAlignment = Alignment.CenterVertically,
		) {
			Text(
				text = formatDurationMs(displayPosMs),
				style = MaterialTheme.typography.labelSmall.tabularNums(),
				color = MaterialTheme.colorScheme.onSurfaceVariant,
			)
			Text(
				text = statusText,
				style = MaterialTheme.typography.labelSmall.tabularNums(),
				color = statusColor,
				textAlign = TextAlign.Center,
				maxLines = 1,
				overflow = TextOverflow.Ellipsis,
				modifier = Modifier
					.weight(1f)
					.padding(horizontal = 8.dp),
			)
			Text(
				text = formatDurationMs(progress.durationMs),
				style = MaterialTheme.typography.labelSmall.tabularNums(),
				color = MaterialTheme.colorScheme.onSurfaceVariant,
			)
		}
	}
}

/**
 * 纯净同步歌词面板（独立订阅 progressFlow 隔离重组）。
 */
@Composable
private fun NowPlayingLyricsPanel(
	lyrics: IosLyricsResult,
	loading: Boolean,
	progressFlow: StateFlow<IosPlaybackProgress>,
	offsetMs: Int,
	prefs: IosPlaybackPrefs,
	interactive: Boolean = true,
	onSeekTo: (Long) -> Unit,
) {
	val progress = if (interactive) progressFlow.collectAsState().value else progressFlow.value
	val listState = rememberLazyListState()
	val density = LocalDensity.current
	var isScrollCooldown by remember { mutableStateOf(false) }
	LaunchedEffect(listState.isScrollInProgress) {
		if (listState.isScrollInProgress) {
			isScrollCooldown = true
		} else if (isScrollCooldown) {
			delay(350)
			isScrollCooldown = false
		}
	}

	val clampedFontSp = prefs.lyricsFontSizeSp.coerceIn(16f, 34f)
	val clampedLineSpacingDp = prefs.lyricsLineSpacingDp.coerceIn(4f, 36f)
	val inactiveFontSp = (clampedFontSp - 4f).coerceAtLeast(13f)
	val clampedInactiveAlpha = prefs.lyricsInactiveAlpha.coerceIn(0.2f, 0.85f)
	val resolvedAlign = if (prefs.lyricsAlign == "start") TextAlign.Start else TextAlign.Center
	val customActiveColor = remember(prefs.lyricsActiveColorHex) {
		parseIosLyricsHexColorOrNull(prefs.lyricsActiveColorHex)
	}
	val activeColor = customActiveColor ?: MaterialTheme.colorScheme.onBackground
	val inactiveColor = MaterialTheme.colorScheme.onBackground.copy(alpha = clampedInactiveAlpha)

	val activeIndex = if (lyrics.synced) {
		val effectivePosMs = progress.positionMs - offsetMs
		lyrics.lines.indexOfLast { line ->
			line.timeMs != null && effectivePosMs + 200L >= line.timeMs
		}
	} else {
		-1
	}

	LaunchedEffect(activeIndex) {
		if (!lyrics.synced || activeIndex < 0) return@LaunchedEffect
		val layoutInfo = listState.layoutInfo
		val itemInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.index == activeIndex }
		if (itemInfo != null) {
			val itemCenter = itemInfo.offset + itemInfo.size / 2
			val viewportCenter = (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) / 2
			val distance = itemCenter - viewportCenter
			val threshold = with(density) { 20.dp.toPx() }
			if (abs(distance) > threshold) {
				listState.animateScrollBy(distance.toFloat())
			}
		} else {
			listState.animateScrollToItem(activeIndex, scrollOffset = -200)
		}
	}

	when {
		loading -> {
			Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
				CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
			}
		}

		lyrics.lines.isEmpty() -> {
			Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
				IosQuietEmptyState(
					message = "暂无歌词",
					icon = Icons.Rounded.MusicNote,
				)
			}
		}

		else -> {
			LazyColumn(
				state = listState,
				userScrollEnabled = interactive,
				modifier = Modifier.fillMaxSize(),
				contentPadding = PaddingValues(top = 24.dp, bottom = 48.dp, start = 8.dp, end = 8.dp),
				verticalArrangement = Arrangement.spacedBy(clampedLineSpacingDp.dp),
			) {
				itemsIndexed(lyrics.lines, key = { idx, line -> "${idx}_${line.timeMs ?: -1L}" }) { idx, line ->
					val isActive = !lyrics.synced || idx == activeIndex
					val targetTimeMs = line.timeMs
					val latestOnSeekTo by rememberUpdatedState(onSeekTo)
					var textLayoutResult by remember(line.text, clampedFontSp, resolvedAlign) {
						mutableStateOf<TextLayoutResult?>(null)
					}
					Text(
						text = line.text,
						fontSize = if (isActive) clampedFontSp.sp else inactiveFontSp.sp,
						lineHeight = if (isActive) (clampedFontSp * 1.36f).sp else (inactiveFontSp * 1.36f).sp,
						fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
						color = if (isActive) activeColor else inactiveColor,
						textAlign = resolvedAlign,
						onTextLayout = { textLayoutResult = it },
						modifier = Modifier
							.fillMaxWidth()
							.padding(vertical = 4.dp, horizontal = 8.dp)
							.pointerInput(targetTimeMs, offsetMs, interactive) {
								if (targetTimeMs == null || !interactive) return@pointerInput
								val slopPx = 8.dp.toPx()
								detectTapGestures { offset ->
									if (listState.isScrollInProgress || isScrollCooldown) {
										return@detectTapGestures
									}
									val layout = textLayoutResult ?: return@detectTapGestures
									for (lineIndex in 0 until layout.lineCount) {
										val left = layout.getLineLeft(lineIndex) - slopPx
										val right = layout.getLineRight(lineIndex) + slopPx
										val top = layout.getLineTop(lineIndex) - slopPx
										val bottom = layout.getLineBottom(lineIndex) + slopPx
										if (offset.x in left..right && offset.y in top..bottom) {
											latestOnSeekTo((targetTimeMs + offsetMs).coerceAtLeast(0L))
											break
										}
									}
								}
							},
					)
				}
			}
		}
	}
}

@Composable
private fun IosSleepTimerModalSheet(
	sleepTimer: IosSleepTimerState,
	hostNavBottom: Dp,
	onSetSleepTimer: (minutes: Int, stopAfterCurrent: Boolean) -> Unit,
	onDismiss: () -> Unit,
) {
	ModalBottomSheet(
		onDismissRequest = onDismiss,
		containerColor = meloModalSheetColor(),
		contentColor = MaterialTheme.colorScheme.onSurface,
		dragHandle = null,
	) {
		Column(
			modifier = Modifier
				.fillMaxWidth()
				.padding(bottom = maxOf(hostNavBottom, 16.dp) + 16.dp),
		) {
			IosCleanTopBar(title = "睡眠定时", onBack = onDismiss)
			Column(
				modifier = Modifier
					.fillMaxWidth()
					.padding(horizontal = 16.dp, vertical = 8.dp),
				verticalArrangement = Arrangement.spacedBy(12.dp),
			) {
				IosGroupedCard {
					Row(
						modifier = Modifier
							.fillMaxWidth()
							.padding(12.dp),
						horizontalArrangement = Arrangement.spacedBy(6.dp),
					) {
						listOf(15, 30, 45, 60).forEach { min ->
							IosSettingsChoicePill(
								label = "${min} 分钟",
								selected = false,
								onClick = {
									onSetSleepTimer(min, false)
									onDismiss()
								},
								modifier = Modifier.weight(1f),
							)
						}
					}
				}
				Button(
					onClick = {
						onSetSleepTimer(0, true)
						onDismiss()
					},
					shape = RoundedCornerShape(12.dp),
					modifier = Modifier.fillMaxWidth(),
				) {
					Text("播完当前歌曲后停止")
				}
				if (sleepTimer.active) {
					OutlinedButton(
						onClick = {
							onSetSleepTimer(0, false)
							onDismiss()
						},
						shape = RoundedCornerShape(12.dp),
						border = BorderStroke(IosHairlineWidth, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
						modifier = Modifier.fillMaxWidth(),
					) {
						Text("关闭睡眠定时")
					}
				}
			}
		}
	}
}

@Composable
private fun IosSpeedModalSheet(
	playbackSpeed: Float,
	hostNavBottom: Dp,
	onSetSpeed: (Float) -> Unit,
	onDismiss: () -> Unit,
) {
	ModalBottomSheet(
		onDismissRequest = onDismiss,
		containerColor = meloModalSheetColor(),
		contentColor = MaterialTheme.colorScheme.onSurface,
		dragHandle = null,
	) {
		Column(
			modifier = Modifier
				.fillMaxWidth()
				.padding(bottom = maxOf(hostNavBottom, 16.dp) + 16.dp),
		) {
			IosCleanTopBar(title = "播放倍速", onBack = onDismiss)
			Column(
				modifier = Modifier
					.fillMaxWidth()
					.padding(horizontal = 16.dp, vertical = 8.dp),
				verticalArrangement = Arrangement.spacedBy(12.dp),
			) {
				IosGroupedCard {
					Column(
						modifier = Modifier.padding(16.dp),
						verticalArrangement = Arrangement.spacedBy(10.dp),
					) {
						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.SpaceBetween,
							verticalAlignment = Alignment.CenterVertically,
						) {
							Text("当前倍速", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
							Row(
								verticalAlignment = Alignment.CenterVertically,
								horizontalArrangement = Arrangement.spacedBy(8.dp),
							) {
								Text(
									text = "${playbackSpeed}x",
									style = MaterialTheme.typography.labelLarge.tabularNums(),
									fontWeight = FontWeight.SemiBold,
									color = MaterialTheme.colorScheme.primary,
								)
								if (abs(playbackSpeed - 1.0f) > 0.005f) {
									Surface(
										modifier = Modifier
											.clip(CircleShape)
											.clickable { onSetSpeed(1.0f) },
										shape = CircleShape,
										color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
										border = BorderStroke(IosHairlineWidth, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f)),
									) {
										Text(
											text = "恢复 1.0x",
											style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold).tabularNums(),
											color = MaterialTheme.colorScheme.primary,
											maxLines = 1,
											modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
										)
									}
								}
							}
						}
						Slider(
							value = playbackSpeed,
							onValueChange = { raw ->
								val snapped = (raw * 20f).roundToInt() / 20f
								onSetSpeed(snapped)
							},
							valueRange = 0.5f..3.0f,
						)
						Row(
							modifier = Modifier
								.fillMaxWidth()
								.padding(horizontal = 4.dp),
							horizontalArrangement = Arrangement.SpaceBetween,
						) {
							listOf("0.5x", "1.0x", "2.0x", "3.0x").forEach { label ->
								Text(
									text = label,
									style = MaterialTheme.typography.labelSmall.tabularNums(),
									color = MaterialTheme.colorScheme.onSurfaceVariant,
								)
							}
						}
					}
				}
			}
		}
	}
}

@Composable
private fun QueueManagerSheet(
	queue: List<IosTrackItem>,
	currentIndex: Int,
	hostNavBottom: Dp,
	onPlayAtIndex: (Int) -> Unit,
	onPlayNextMove: (Int) -> Unit,
	onMoveUp: (Int) -> Unit,
	onMoveDown: (Int) -> Unit,
	onRemove: (Int) -> Unit,
	onClear: () -> Unit,
	onDismiss: () -> Unit,
) {
	var query by remember { mutableStateOf("") }
	val indexedMatches = remember(queue, query) {
		val q = query.trim().lowercase()
		queue.mapIndexed { idx, track -> idx to track }.filter { (_, t) ->
			q.isEmpty() ||
				t.title.lowercase().contains(q) ||
				t.artist.lowercase().contains(q) ||
				t.album.lowercase().contains(q)
		}
	}

	ModalBottomSheet(
		onDismissRequest = onDismiss,
		containerColor = meloModalSheetColor(),
		contentColor = MaterialTheme.colorScheme.onSurface,
		dragHandle = null,
	) {
		Column(
			modifier = Modifier
				.fillMaxWidth()
				.padding(bottom = maxOf(hostNavBottom, 16.dp) + 16.dp),
		) {
			IosCleanTopBar(
				title = "播放队列 (${queue.size})",
				onBack = onDismiss,
				trailing = {
					if (queue.isNotEmpty()) {
						Text(
							text = "清空",
							style = MaterialTheme.typography.labelLarge,
							color = MaterialTheme.colorScheme.error,
							modifier = Modifier
								.clip(RoundedCornerShape(6.dp))
								.clickable(onClick = onClear)
								.padding(horizontal = 8.dp, vertical = 4.dp),
						)
					}
				},
			)

			Column(
				modifier = Modifier
					.fillMaxWidth()
					.padding(horizontal = 16.dp),
				verticalArrangement = Arrangement.spacedBy(10.dp),
			) {
				OutlinedTextField(
					value = query,
					onValueChange = { query = it },
					modifier = Modifier.fillMaxWidth(),
					placeholder = { Text("检索队列中的歌名 / 歌手 / 专辑") },
					leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
					trailingIcon = {
						if (query.isNotEmpty()) {
							IconButton(onClick = { query = "" }) {
								Icon(Icons.Rounded.Close, contentDescription = "清除", modifier = Modifier.size(18.dp))
							}
						}
					},
					singleLine = true,
					shape = RoundedCornerShape(12.dp),
				)

				if (indexedMatches.isEmpty()) {
					IosQuietEmptyState(
						message = if (queue.isEmpty()) "队列为空" else "无匹配曲目",
						icon = Icons.Rounded.QueueMusic,
					)
				} else {
					LazyColumn(
						modifier = Modifier.fillMaxWidth().height(360.dp),
						verticalArrangement = Arrangement.spacedBy(4.dp),
					) {
						itemsIndexed(
							indexedMatches,
							key = { _, pair -> "${pair.first}_${pair.second.id}" },
							contentType = { _, _ -> "queue-item" },
						) { rowPos, (origIdx, item) ->
							val isCurrent = origIdx == currentIndex
							MeloSegmentedRow(
								title = item.title,
								subtitle = "${item.artist} · ${item.album}",
								shape = segmentedShapeFor(rowPos, indexedMatches.size),
								selected = isCurrent,
								leading = { CoverArtBox(coverUrl = item.coverUrl, size = 40.dp, cornerRadius = 8.dp) },
								trailing = {
									Row(verticalAlignment = Alignment.CenterVertically) {
										if (!isCurrent && origIdx != currentIndex + 1) {
											IconButton(onClick = { onPlayNextMove(origIdx) }) {
												Icon(Icons.Rounded.PlaylistPlay, contentDescription = "下一首播放")
											}
										}
										if (query.isBlank()) {
											IconButton(onClick = { onMoveUp(origIdx) }, enabled = origIdx > 0) {
												Icon(Icons.Rounded.ArrowUpward, contentDescription = "上移", modifier = Modifier.size(18.dp))
											}
											IconButton(onClick = { onMoveDown(origIdx) }, enabled = origIdx < queue.lastIndex) {
												Icon(Icons.Rounded.ArrowDownward, contentDescription = "下移", modifier = Modifier.size(18.dp))
											}
										}
										IconButton(onClick = { onRemove(origIdx) }) {
											Icon(Icons.Rounded.Close, contentDescription = "移除", modifier = Modifier.size(18.dp))
										}
									}
								},
								onClick = { onPlayAtIndex(origIdx) },
							)
						}
					}
				}
			}
		}
	}
}
