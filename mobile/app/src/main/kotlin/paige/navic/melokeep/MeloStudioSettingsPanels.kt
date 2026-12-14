/*
 * Navic / MeloKeep, a Subsonic music streaming & studio app for Android
 * Copyright (c) 2026 paige & MeloKeep Swarm
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.melokeep

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import io.github.agonie0v0.melokeep.shared.MeloKeepApiClient
import io.github.agonie0v0.melokeep.shared.MeloLocalLibraryController
import io.github.agonie0v0.melokeep.shared.MeloPlaybackBufferMetrics
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressController
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressPolicy
import io.github.agonie0v0.melokeep.shared.MeloPlaybackProgressUiState
import io.github.agonie0v0.melokeep.shared.MeloPreloadMode
import io.github.agonie0v0.melokeep.shared.MeloSearchController
import io.github.agonie0v0.melokeep.shared.MeloServerProfile
import io.github.agonie0v0.melokeep.shared.MeloSettingsController
import io.github.agonie0v0.melokeep.shared.MeloSettingsStore
import io.github.agonie0v0.melokeep.shared.MeloSettingsUiState
import io.github.agonie0v0.melokeep.shared.MeloStudioController
import io.github.agonie0v0.melokeep.shared.MeloSystemUpdateSettings
import io.github.agonie0v0.melokeep.shared.findAndroidApkAsset
import io.github.agonie0v0.melokeep.shared.hasAndroidUpdateFor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import paige.navic.di.LocalSnackBarState
import paige.navic.domain.manager.playback.AudioGainManager
import paige.navic.domain.manager.playback.EqualizerManager
import paige.navic.domain.manager.playback.StreamCacheManager
import paige.navic.domain.manager.runtime.PermissionManager
import paige.navic.domain.manager.runtime.PreferenceManager
import paige.navic.domain.manager.runtime.StorageManager
import paige.navic.domain.manager.session.DownloadManager
import paige.navic.domain.manager.session.LoginManager
import paige.navic.domain.manager.session.SessionManager
import paige.navic.domain.manager.session.SessionState
import paige.navic.domain.manager.session.SyncManager
import paige.navic.domain.manager.session.connectivity.LanRouteManager
import paige.navic.domain.model.settings.BottomBarCollapseMode
import paige.navic.domain.model.settings.BottomBarVisibilityMode
import paige.navic.domain.model.settings.CoverArtShape
import paige.navic.domain.model.settings.DownloadStorage
import paige.navic.domain.model.settings.EqualizerMode
import paige.navic.domain.model.settings.NowPlayingBackgroundStyle
import paige.navic.domain.model.settings.NowPlayingSliderStyle
import paige.navic.domain.model.settings.OfflineMode
import paige.navic.domain.model.settings.ReplayGainMode
import paige.navic.domain.model.settings.StatusBarLyricsAnchor
import paige.navic.domain.model.settings.StatusBarLyricsMarqueeSpeed
import paige.navic.domain.model.settings.StatusBarLyricsMode
import paige.navic.domain.model.settings.StatusBarLyricsTextAlign
import paige.navic.domain.model.settings.StreamingQuality
import paige.navic.domain.model.settings.ThemeMode
import paige.navic.domain.model.settings.UpdateCheckFrequency
import paige.navic.domain.sync.SyncCoordinator
import paige.navic.generated.BuildInfo
import paige.navic.playback.MediaPlayer
import paige.navic.playback.exoplayer.ExoStateHolder
import paige.navic.statusbar.HyperOsEnvironment
import paige.navic.ui.component.common.VerticalSlider
import paige.navic.ui.component.dialog.LinkConfirmationDialog
import paige.navic.ui.component.sheet.ApkUpdateInstallState
import paige.navic.ui.component.sheet.ChangelogViewModel
import paige.navic.ui.component.sheet.MeloApkUpdateActionSection
import paige.navic.ui.component.sheet.MeloReleaseNotesContent
import paige.navic.ui.component.sheet.UpdateCheckFeedback
import paige.navic.ui.component.sheet.formatReleaseTag
import paige.navic.ui.core.LoginUiState
import paige.navic.ui.icons.Icons
import paige.navic.ui.icons.outlined.Add
import paige.navic.ui.icons.outlined.Check
import paige.navic.ui.icons.outlined.ChevronForward
import paige.navic.ui.icons.outlined.Close
import paige.navic.ui.icons.outlined.Delete
import paige.navic.ui.icons.outlined.Logout
import paige.navic.ui.icons.outlined.Refresh
import paige.navic.ui.screen.lyrics.component.PlayerLyricsHighlightColorSection
import paige.navic.ui.screen.lyrics.component.parseLyricsHexColor
import paige.navic.ui.screen.lyrics.component.resetLyricsStylePreferences
import paige.navic.ui.theme.LocalMeloLiquidGlass
import paige.navic.ui.theme.MeloStudioPresets
import paige.navic.ui.theme.meloCardSurface
import paige.navic.ui.theme.meloLiquidBorderBrush
import paige.navic.ui.theme.meloLiquidCardBorder
import paige.navic.ui.theme.meloLiquidPress
import paige.navic.ui.theme.meloLiquidSheenBrush
import paige.navic.ui.theme.meloLiquidWithinSurface
import paige.navic.ui.theme.meloScreenCanvasColor
import paige.navic.ui.theme.meloSubtleBorder
import paige.navic.ui.theme.tabularNums
import paige.navic.util.network.PROXY_URL_REGEX
import paige.navic.util.toFileSize
import kotlin.math.roundToInt

internal const val SettingsLyricsOffsetMinMs = -5000
internal const val SettingsLyricsOffsetMaxMs = 5000
private const val SettingsLyricsOffsetStepMs = 100
private const val SettingsLyricsOffsetSliderSteps =
	(SettingsLyricsOffsetMaxMs - SettingsLyricsOffsetMinMs) / SettingsLyricsOffsetStepMs - 1

@Composable
internal fun rememberMeloVersionName(): String {
	val context = LocalContext.current
	return remember(context) {
		runCatching {
			context.packageManager
				.getPackageInfo(context.packageName, 0)
				.versionName
				?.trim()
				?.removePrefix("v")
				?.removePrefix("V")
				?.takeIf { it.isNotEmpty() }
		}.getOrNull() ?: "dev"
	}
}

@Composable
internal fun rememberThemePositiveColor(): Color {
	val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
	return if (isDark) Color(0xFF50C660) else Color(0xFF238636)
}

internal fun formatRelativeSyncTime(epochMs: Long): String {
	if (epochMs <= 0L) return "从未同步"
	val elapsedMs = (System.currentTimeMillis() - epochMs).coerceAtLeast(0L)
	val minutes = elapsedMs / 60_000L
	val hours = elapsedMs / 3_600_000L
	val days = elapsedMs / 86_400_000L
	return when {
		minutes < 1L -> "刚刚"
		hours < 1L -> "${minutes} 分钟前"
		days < 1L -> "${hours} 小时前"
		else -> "${days} 天前"
	}
}

private fun panelBottomPadding(nestedInSheet: Boolean) = if (nestedInSheet) 32.dp else 28.dp

// =============================================================================
// 1. 服务连接面板（MeloKeep / Navidrome）
// =============================================================================

internal class MeloServerConnectionFormState(
	private val controller: MeloSettingsController,
	private val lanRouteManager: LanRouteManager,
	private val focusManager: FocusManager,
	private val deviceName: String,
	private val refreshContext: () -> Unit,
	private val addingNewServerState: androidx.compose.runtime.MutableState<Boolean>,
	private val displayNameState: androidx.compose.runtime.MutableState<String>,
	private val baseUrlState: androidx.compose.runtime.MutableState<String>,
	private val lanBaseUrlState: androidx.compose.runtime.MutableState<String>,
	private val autoSwitchLanState: androidx.compose.runtime.MutableState<Boolean>,
	private val usernameState: androidx.compose.runtime.MutableState<String>,
	private val passwordState: androidx.compose.runtime.MutableState<String>,
	private val passwordVisibleState: androidx.compose.runtime.MutableState<Boolean>,
	internal val pendingNewProfileBaselineKeyState: androidx.compose.runtime.MutableState<String?>,
	internal val awaitingEditLoginRefreshState: androidx.compose.runtime.MutableState<Boolean>,
) {
	var addingNewServer: Boolean by addingNewServerState
	var displayNameInput: String by displayNameState
	var baseUrlInput: String by baseUrlState
	var lanBaseUrlInput: String by lanBaseUrlState
	var autoSwitchLanInput: Boolean by autoSwitchLanState
	var usernameInput: String by usernameState
	var passwordInput: String by passwordState
	var passwordVisible: Boolean by passwordVisibleState
	var pendingNewProfileBaselineKey: String? by pendingNewProfileBaselineKeyState
	var awaitingEditLoginRefresh: Boolean by awaitingEditLoginRefreshState
	internal var suppressNextDisplayNameBlur: Boolean = false

	fun startAddingNew() {
		addingNewServer = true
		pendingNewProfileBaselineKey = null
		awaitingEditLoginRefresh = false
		displayNameInput = ""
		baseUrlInput = ""
		lanBaseUrlInput = ""
		autoSwitchLanInput = true
		usernameInput = ""
		passwordInput = ""
		controller.clearError()
	}

	fun cancelAddingNew(currentState: MeloSettingsUiState) {
		val cfg = currentState.serverConfig
		addingNewServer = false
		pendingNewProfileBaselineKey = null
		awaitingEditLoginRefresh = false
		displayNameInput = cfg.displayName
		baseUrlInput = cfg.baseUrl
		lanBaseUrlInput = cfg.lanBaseUrl
		autoSwitchLanInput = cfg.autoSwitchLan
		usernameInput = cfg.username
		passwordInput = ""
		controller.clearError()
	}

	fun selectProfile(profile: MeloServerProfile, currentActiveProfileId: String?) {
		val isDifferentProfile = profile.id != currentActiveProfileId
		addingNewServer = false
		pendingNewProfileBaselineKey = null
		awaitingEditLoginRefresh = false
		passwordInput = ""
		displayNameInput = profile.config.displayName
		baseUrlInput = profile.config.baseUrl
		lanBaseUrlInput = profile.config.lanBaseUrl
		autoSwitchLanInput = profile.config.autoSwitchLan
		usernameInput = profile.config.username
		controller.clearError()
		if (isDifferentProfile) {
			controller.switchProfile(profile.id)
			refreshContext()
			lanRouteManager.refreshNow()
		}
	}

	fun deleteProfile(profile: MeloServerProfile, currentActiveProfileId: String?) {
		val deletingActive = profile.id == currentActiveProfileId
		controller.deleteProfile(profile.id)
		if (deletingActive) {
			passwordInput = ""
		}
		refreshContext()
		lanRouteManager.refreshNow()
	}

	fun commitDisplayNameIfNeeded(currentState: MeloSettingsUiState) {
		if (suppressNextDisplayNameBlur) {
			suppressNextDisplayNameBlur = false
			return
		}
		if (addingNewServer || currentState.activeProfileId == null || currentState.testingConnection) {
			return
		}
		val trimmed = displayNameInput.trim()
		if (trimmed != currentState.serverConfig.displayName) {
			controller.updateDisplayName(trimmed)
		}
	}

	fun commitLanConfig(currentState: MeloSettingsUiState) {
		if (addingNewServer || currentState.activeProfileId == null || currentState.testingConnection) {
			return
		}
		suppressNextDisplayNameBlur = true
		focusManager.clearFocus()
		controller.updateLanConfig(
			lanBaseUrl = lanBaseUrlInput,
			autoSwitchLan = autoSwitchLanInput,
		)
		lanRouteManager.refreshNow()
	}

	fun toggleAutoSwitchLan(currentState: MeloSettingsUiState, enabled: Boolean) {
		autoSwitchLanInput = enabled
		if (!addingNewServer && currentState.activeProfileId != null && !currentState.testingConnection) {
			controller.updateLanConfig(
				lanBaseUrl = lanBaseUrlInput,
				autoSwitchLan = enabled,
			)
			lanRouteManager.refreshNow()
		}
	}

	fun submit(currentState: MeloSettingsUiState) {
		if (baseUrlInput.isBlank() || currentState.testingConnection) return
		suppressNextDisplayNameBlur = true
		focusManager.clearFocus()
		if (addingNewServer) {
			pendingNewProfileBaselineKey = currentState.profiles.joinToString("\u0000") { it.id }
			awaitingEditLoginRefresh = false
		} else {
			pendingNewProfileBaselineKey = null
			awaitingEditLoginRefresh = true
		}
		controller.testAndLogin(
			baseUrl = baseUrlInput,
			username = usernameInput,
			password = passwordInput,
			deviceName = deviceName,
			displayName = displayNameInput.trim(),
			profileId = if (addingNewServer) null else currentState.activeProfileId,
			createNew = addingNewServer,
			lanBaseUrl = lanBaseUrlInput,
			autoSwitchLan = autoSwitchLanInput,
		)
	}
}

@Composable
internal fun rememberMeloServerContextRefresher(): () -> Unit {
	val localController = koinInject<MeloLocalLibraryController>()
	val studioController = koinInject<MeloStudioController>()
	val searchController = koinInject<MeloSearchController>()
	val sessionManager = koinInject<SessionManager>()
	return remember(localController, studioController, searchController, sessionManager) {
		{
			sessionManager.ttlLruCache.clear()
			localController.refreshAll()
			studioController.loadLibraryFiles(reset = true)
			searchController.loadSources()
		}
	}
}

@Composable
internal fun rememberMeloServerConnectionFormState(
	controller: MeloSettingsController,
	state: MeloSettingsUiState,
): MeloServerConnectionFormState {
	val focusManager = LocalFocusManager.current
	val refreshContext = rememberMeloServerContextRefresher()
	val lanRouteManager = koinInject<LanRouteManager>()
	val deviceName = remember {
		listOf(Build.MANUFACTURER, Build.MODEL)
			.map { it.trim() }
			.filter { it.isNotEmpty() }
			.distinct()
			.joinToString(" ")
			.ifBlank { "MeloKeep Android" }
	}
	val serverConfig = state.serverConfig

	val addingNewServerState = rememberSaveable { mutableStateOf(false) }
	val displayNameState = rememberSaveable { mutableStateOf(serverConfig.displayName) }
	val baseUrlState = rememberSaveable { mutableStateOf(serverConfig.baseUrl) }
	val lanBaseUrlState = rememberSaveable { mutableStateOf(serverConfig.lanBaseUrl) }
	val autoSwitchLanState = rememberSaveable { mutableStateOf(serverConfig.autoSwitchLan) }
	val usernameState = rememberSaveable { mutableStateOf(serverConfig.username) }
	val passwordState = rememberSaveable { mutableStateOf("") }
	val passwordVisibleState = rememberSaveable { mutableStateOf(false) }
	val pendingNewProfileBaselineKeyState = rememberSaveable { mutableStateOf<String?>(null) }
	val awaitingEditLoginRefreshState = rememberSaveable { mutableStateOf(false) }

	val formState = remember(
		controller,
		lanRouteManager,
		focusManager,
		deviceName,
		refreshContext,
		addingNewServerState,
		displayNameState,
		baseUrlState,
		lanBaseUrlState,
		autoSwitchLanState,
		usernameState,
		passwordState,
		passwordVisibleState,
		pendingNewProfileBaselineKeyState,
		awaitingEditLoginRefreshState
	) {
		MeloServerConnectionFormState(
			controller = controller,
			lanRouteManager = lanRouteManager,
			focusManager = focusManager,
			deviceName = deviceName,
			refreshContext = refreshContext,
			addingNewServerState = addingNewServerState,
			displayNameState = displayNameState,
			baseUrlState = baseUrlState,
			lanBaseUrlState = lanBaseUrlState,
			autoSwitchLanState = autoSwitchLanState,
			usernameState = usernameState,
			passwordState = passwordState,
			passwordVisibleState = passwordVisibleState,
			pendingNewProfileBaselineKeyState = pendingNewProfileBaselineKeyState,
			awaitingEditLoginRefreshState = awaitingEditLoginRefreshState
		)
	}

	LaunchedEffect(
		formState.addingNewServer,
		state.activeProfileId,
		serverConfig.baseUrl,
		serverConfig.displayName,
		serverConfig.username,
		serverConfig.lanBaseUrl,
		serverConfig.autoSwitchLan
	) {
		if (!formState.addingNewServer) {
			formState.displayNameInput = serverConfig.displayName
			formState.baseUrlInput = serverConfig.baseUrl
			formState.lanBaseUrlInput = serverConfig.lanBaseUrl
			formState.autoSwitchLanInput = serverConfig.autoSwitchLan
			formState.usernameInput = serverConfig.username
		}
	}

	LaunchedEffect(
		state.testingConnection,
		state.activeProfileId,
		state.connectionMessage,
		state.errorMessage
	) {
		if (state.testingConnection) return@LaunchedEffect

		val baselineKey = formState.pendingNewProfileBaselineKey
		if (baselineKey != null) {
			val baselineIds = if (baselineKey.isEmpty()) {
				emptySet()
			} else {
				baselineKey.split('\u0000').toSet()
			}
			val activeId = state.activeProfileId
			if (activeId != null && activeId !in baselineIds) {
				formState.pendingNewProfileBaselineKey = null
				formState.addingNewServer = false
				formState.passwordInput = ""
				refreshContext()
				lanRouteManager.refreshNow()
			} else if (!state.errorMessage.isNullOrBlank()) {
				formState.pendingNewProfileBaselineKey = null
			}
		}

		if (formState.awaitingEditLoginRefresh) {
			if (!state.connectionMessage.isNullOrBlank() && state.errorMessage.isNullOrBlank()) {
				formState.awaitingEditLoginRefresh = false
				formState.passwordInput = ""
				refreshContext()
				lanRouteManager.refreshNow()
			} else if (!state.errorMessage.isNullOrBlank()) {
				formState.awaitingEditLoginRefresh = false
			}
		}
	}

	return formState
}

@Composable
internal fun MeloSavedServersCard(
	profiles: List<MeloServerProfile>,
	activeProfileId: String?,
	addingNewServer: Boolean,
	testingConnection: Boolean,
	onToggleAddNew: () -> Unit,
	onSelectProfile: (MeloServerProfile) -> Unit,
	onDeleteProfile: (MeloServerProfile) -> Unit,
	modifier: Modifier = Modifier,
) {
	val positiveColor = rememberThemePositiveColor()
	var pendingDeleteProfile by remember { mutableStateOf<MeloServerProfile?>(null) }

	Column(
		modifier = modifier,
		verticalArrangement = Arrangement.spacedBy(8.dp)
	) {
		MeloSectionLabel(
			title = "已保存服务 (${profiles.size})",
			trailing = {
				Surface(
					onClick = onToggleAddNew,
					enabled = !testingConnection,
					shape = CircleShape,
					color = if (addingNewServer) {
						MaterialTheme.colorScheme.surfaceContainerHigh
					} else {
						MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
					},
					border = BorderStroke(
						MeloHairlineWidth,
						if (addingNewServer) {
							MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
						} else {
							MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
						}
					)
				) {
					Text(
						text = if (addingNewServer) "取消新增" else "+ 添加新服务",
						style = MaterialTheme.typography.labelMedium,
						fontWeight = FontWeight.Medium,
						color = if (addingNewServer) {
							MaterialTheme.colorScheme.onSurfaceVariant
						} else {
							MaterialTheme.colorScheme.primary
						},
						modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
					)
				}
			}
		)

		MeloGroupedCard {
			if (profiles.isEmpty()) {
				Row(
					modifier = Modifier
						.fillMaxWidth()
						.clickable(enabled = !testingConnection && !addingNewServer, onClick = onToggleAddNew)
						.padding(horizontal = 16.dp, vertical = 14.dp),
					verticalAlignment = Alignment.CenterVertically,
					horizontalArrangement = Arrangement.spacedBy(10.dp)
				) {
					Text(
						text = if (addingNewServer) {
							"正在新增服务，请在下方填写地址并测试添加"
						} else {
							"暂无已保存服务，连接后自动保存，也可点击右上角「+ 添加新服务」"
						},
						style = MaterialTheme.typography.bodySmall,
						color = MaterialTheme.colorScheme.onSurfaceVariant
					)
				}
			} else {
				profiles.forEachIndexed { idx, profile ->
					val isActive = profile.id == activeProfileId
					val cfg = profile.config
					val accountLabel = when {
						!cfg.isAuthenticated -> "未认证"
						cfg.authEnabled && cfg.username.isNotBlank() -> cfg.username
						else -> "免密"
					}
					val rowBg = if (isActive && !addingNewServer) {
						MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
					} else {
						Color.Transparent
					}

					Row(
						modifier = Modifier
							.fillMaxWidth()
							.background(rowBg)
							.clickable(enabled = !testingConnection) {
								onSelectProfile(profile)
							}
							.padding(start = 16.dp, end = 8.dp, top = 11.dp, bottom = 11.dp),
						verticalAlignment = Alignment.CenterVertically,
						horizontalArrangement = Arrangement.spacedBy(12.dp)
					) {
						Box(
							modifier = Modifier
								.size(8.dp)
								.clip(CircleShape)
								.background(
									when {
										isActive && cfg.isAuthenticated -> positiveColor
										isActive -> MaterialTheme.colorScheme.primary
										cfg.isAuthenticated -> positiveColor.copy(alpha = 0.45f)
										else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
									}
								)
						)
						Column(
							modifier = Modifier.weight(1f),
							verticalArrangement = Arrangement.spacedBy(2.dp)
						) {
							Row(
								verticalAlignment = Alignment.CenterVertically,
								horizontalArrangement = Arrangement.spacedBy(6.dp)
							) {
								Text(
									text = cfg.effectiveName,
									style = MaterialTheme.typography.bodyMedium,
									fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
									color = if (isActive) {
										MaterialTheme.colorScheme.primary
									} else {
										MaterialTheme.colorScheme.onSurface
									},
									maxLines = 1,
									overflow = TextOverflow.Ellipsis,
									modifier = Modifier.weight(1f, fill = false)
								)
								if (isActive) {
									Surface(
										shape = CircleShape,
										color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
									) {
										Text(
											text = "当前",
											style = MaterialTheme.typography.labelSmall,
											fontWeight = FontWeight.Medium,
											color = MaterialTheme.colorScheme.primary,
											modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.5.dp)
										)
									}
								}
							}
							Text(
								text = listOfNotNull(
									cfg.baseUrl.takeIf { it.isNotBlank() },
									accountLabel
								).joinToString(" · "),
								style = MaterialTheme.typography.bodySmall,
								color = MaterialTheme.colorScheme.onSurfaceVariant,
								maxLines = 1,
								overflow = TextOverflow.Ellipsis
							)
						}
						IconButton(
							onClick = { pendingDeleteProfile = profile },
							enabled = !testingConnection,
							modifier = Modifier.size(34.dp)
						) {
							Icon(
								imageVector = Icons.Outlined.Delete,
								contentDescription = "删除服务器配置",
								tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
								modifier = Modifier.size(18.dp)
							)
						}
					}

					if (idx < profiles.lastIndex) {
						MeloHairlineDivider(startIndent = 16.dp)
					}
				}
			}
		}
	}

	pendingDeleteProfile?.let { target ->
		AlertDialog(
			onDismissRequest = { pendingDeleteProfile = null },
			title = { Text("删除服务器配置") },
			text = {
				Text(
					"确定删除「${target.config.effectiveName}」（${target.config.baseUrl.ifBlank { "未填写地址" }}）？"
				)
			},
			confirmButton = {
				TextButton(
					onClick = {
						val toDelete = target
						pendingDeleteProfile = null
						onDeleteProfile(toDelete)
					}
				) {
					Text("删除", color = MaterialTheme.colorScheme.error)
				}
			},
			dismissButton = {
				TextButton(onClick = { pendingDeleteProfile = null }) {
					Text("取消")
				}
			}
		)
	}
}

@Composable
internal fun MeloServerCredentialsSection(
	state: MeloSettingsUiState,
	formState: MeloServerConnectionFormState,
	onRefreshConfig: () -> Unit,
	onLogout: () -> Unit,
	sectionTitle: String = "服务与凭据",
	newSectionTitle: String = "添加新服务",
	editSubmitLabel: String? = null,
	showConnectionSummaryBanner: Boolean = false,
	modifier: Modifier = Modifier,
) {
	val serverConfig = state.serverConfig
	val positiveColor = rememberThemePositiveColor()
	val lanRouteManager = koinInject<LanRouteManager>()
	val lanRouteState by lanRouteManager.state.collectAsStateWithLifecycle()
	val meloViaLan = lanRouteState.meloActiveLanUrl != null || LanRouteManager.isPrivateOrLocalHost(serverConfig.baseUrl)
	var displayNameHadFocus by remember { mutableStateOf(false) }

	Column(
		modifier = modifier,
		verticalArrangement = Arrangement.spacedBy(8.dp)
	) {
		MeloSectionLabel(
			title = if (formState.addingNewServer) newSectionTitle else sectionTitle,
			trailing = {
				if (formState.addingNewServer) {
					Text(
						text = "新增模式",
						style = MaterialTheme.typography.labelSmall,
						color = MaterialTheme.colorScheme.primary
					)
				} else {
					Text(
						text = when {
							!serverConfig.isAuthenticated -> "未连接"
							meloViaLan -> "已连接 · 局域网直连"
							else -> "已连接 · 域名连接"
						},
						style = MaterialTheme.typography.labelSmall,
						color = if (serverConfig.isAuthenticated) {
							positiveColor
						} else {
							MaterialTheme.colorScheme.onSurfaceVariant
						}
					)
				}
			}
		)

		MeloGroupedCard {
			if (showConnectionSummaryBanner && !formState.addingNewServer) {
				Row(
					modifier = Modifier
						.fillMaxWidth()
						.clickable(enabled = serverConfig.isAuthenticated, onClick = onRefreshConfig)
						.padding(horizontal = 16.dp, vertical = 13.dp),
					verticalAlignment = Alignment.CenterVertically,
					horizontalArrangement = Arrangement.spacedBy(10.dp)
				) {
					Box(
						modifier = Modifier
							.size(8.dp)
							.clip(CircleShape)
							.background(
								if (serverConfig.isAuthenticated) {
									positiveColor
								} else {
									MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
								}
							)
					)
					val effectiveSummaryUrl = lanRouteState.meloActiveLanUrl ?: serverConfig.baseUrl
					val channelTag = if (meloViaLan) "局域网直连" else "域名连接"
					val desc = when {
						!state.connectionMessage.isNullOrBlank() -> state.connectionMessage.orEmpty()
						serverConfig.isAuthenticated && serverConfig.authEnabled ->
							"$effectiveSummaryUrl · $channelTag · ${serverConfig.username}"
						serverConfig.isAuthenticated ->
							"$effectiveSummaryUrl · $channelTag · 免密"
						else -> "未配置服务器地址"
					}
					Text(
						text = desc,
						style = MaterialTheme.typography.bodySmall,
						color = MaterialTheme.colorScheme.onSurfaceVariant,
						maxLines = 1,
						overflow = TextOverflow.Ellipsis,
						modifier = Modifier.weight(1f)
					)
				}

				MeloHairlineDivider(startIndent = 16.dp)
			}

			Column(
				modifier = Modifier.padding(16.dp),
				verticalArrangement = Arrangement.spacedBy(10.dp)
			) {
				OutlinedTextField(
					value = formState.displayNameInput,
					onValueChange = { formState.displayNameInput = it },
					singleLine = true,
					modifier = Modifier
						.fillMaxWidth()
						.onFocusChanged { focusState ->
							if (focusState.isFocused) {
								displayNameHadFocus = true
								formState.suppressNextDisplayNameBlur = false
							} else if (displayNameHadFocus) {
								displayNameHadFocus = false
								formState.commitDisplayNameIfNeeded(state)
							}
						},
					label = { Text("服务名称（可选，如 家里 NAS）") },
					placeholder = { Text("默认显示 MeloKeep") },
					keyboardOptions = KeyboardOptions(
						autoCorrectEnabled = false,
						imeAction = ImeAction.Next
					),
					shape = RoundedCornerShape(12.dp)
				)

				OutlinedTextField(
					value = formState.baseUrlInput,
					onValueChange = { formState.baseUrlInput = it },
					singleLine = true,
					modifier = Modifier.fillMaxWidth(),
					label = { Text("服务器地址") },
					placeholder = { Text("https://music.example.com 或 http://192.168.1.10:8765") },
					keyboardOptions = KeyboardOptions(
						autoCorrectEnabled = false,
						keyboardType = KeyboardType.Uri,
						imeAction = ImeAction.Next
					),
					shape = RoundedCornerShape(12.dp)
				)

				val canQuickSaveLan = !formState.addingNewServer &&
					state.activeProfileId != null &&
					!state.testingConnection
				val normalizedLanInput = MeloSettingsStore.normalizeBaseUrl(formState.lanBaseUrlInput)
				val lanDirty = canQuickSaveLan && normalizedLanInput != serverConfig.lanBaseUrl

				OutlinedTextField(
					value = formState.lanBaseUrlInput,
					onValueChange = { formState.lanBaseUrlInput = it },
					singleLine = true,
					modifier = Modifier.fillMaxWidth(),
					label = { Text("局域网地址（可选）") },
					placeholder = { Text("http://192.168.1.10:8765") },
					trailingIcon = if (lanDirty) {
						{
							TextButton(
								onClick = { formState.commitLanConfig(state) },
								contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
								modifier = Modifier.padding(end = 4.dp)
							) {
								Text(
									text = "保存",
									style = MaterialTheme.typography.labelMedium,
									fontWeight = FontWeight.SemiBold
								)
							}
						}
					} else {
						null
					},
					keyboardOptions = KeyboardOptions(
						autoCorrectEnabled = false,
						keyboardType = KeyboardType.Uri,
						imeAction = if (canQuickSaveLan) ImeAction.Done else ImeAction.Next
					),
					keyboardActions = KeyboardActions(
						onDone = {
							if (canQuickSaveLan) {
								formState.commitLanConfig(state)
							}
						}
					),
					shape = RoundedCornerShape(12.dp)
				)

				Row(
					modifier = Modifier
						.fillMaxWidth()
						.clip(RoundedCornerShape(12.dp))
						.clickable(enabled = !state.testingConnection) {
							formState.toggleAutoSwitchLan(state, !formState.autoSwitchLanInput)
						}
						.padding(horizontal = 4.dp, vertical = 4.dp),
					verticalAlignment = Alignment.CenterVertically,
					horizontalArrangement = Arrangement.spacedBy(12.dp)
				) {
					Column(
						modifier = Modifier.weight(1f),
						verticalArrangement = Arrangement.spacedBy(2.dp)
					) {
						Text(
							text = "局域网自动切换",
							style = MaterialTheme.typography.bodyMedium,
							fontWeight = FontWeight.Medium,
							color = MaterialTheme.colorScheme.onSurface
						)
						Text(
							text = "仅在 Wi-Fi / 有线网络下探测局域网地址，移动网络自动切回域名",
							style = MaterialTheme.typography.bodySmall,
							color = MaterialTheme.colorScheme.onSurfaceVariant
						)
					}
					Switch(
						checked = formState.autoSwitchLanInput,
						enabled = !state.testingConnection,
						onCheckedChange = { enabled ->
							formState.toggleAutoSwitchLan(state, enabled)
						},
						colors = SwitchDefaults.colors(
							checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
							checkedTrackColor = MaterialTheme.colorScheme.primary
						)
					)
				}

				Row(
					modifier = Modifier.fillMaxWidth(),
					horizontalArrangement = Arrangement.spacedBy(10.dp)
				) {
					OutlinedTextField(
						value = formState.usernameInput,
						onValueChange = { formState.usernameInput = it },
						singleLine = true,
						modifier = Modifier.weight(1f),
						label = { Text("用户名（可选）") },
						keyboardOptions = KeyboardOptions(
							autoCorrectEnabled = false,
							imeAction = ImeAction.Next
						),
						shape = RoundedCornerShape(12.dp)
					)
					OutlinedTextField(
						value = formState.passwordInput,
						onValueChange = { formState.passwordInput = it },
						singleLine = true,
						modifier = Modifier.weight(1f),
						label = { Text("密码") },
						visualTransformation = if (formState.passwordVisible) {
							VisualTransformation.None
						} else {
							PasswordVisualTransformation()
						},
						trailingIcon = {
							IconButton(onClick = { formState.passwordVisible = !formState.passwordVisible }) {
								Icon(
									imageVector = if (formState.passwordVisible) MeloIcons.VisibilityOff else MeloIcons.Visibility,
									contentDescription = "切换密码可见性"
								)
							}
						},
						keyboardOptions = KeyboardOptions(
							autoCorrectEnabled = false,
							keyboardType = KeyboardType.Password,
							imeAction = ImeAction.Done
						),
						keyboardActions = KeyboardActions(
							onDone = {
								if (formState.baseUrlInput.isNotBlank()) {
									formState.submit(state)
								}
							}
						),
						shape = RoundedCornerShape(12.dp)
					)
				}

				if (!state.errorMessage.isNullOrBlank()) {
					Text(
						text = state.errorMessage.orEmpty(),
						style = MaterialTheme.typography.bodySmall,
						color = MaterialTheme.colorScheme.error
					)
				} else if (!state.noticeMessage.isNullOrBlank()) {
					Text(
						text = state.noticeMessage.orEmpty(),
						style = MaterialTheme.typography.bodySmall,
						color = positiveColor
					)
				}

				Row(
					modifier = Modifier
						.fillMaxWidth()
						.padding(top = 2.dp),
					horizontalArrangement = Arrangement.spacedBy(10.dp),
					verticalAlignment = Alignment.CenterVertically
				) {
					val idleSubmitText = when {
						formState.addingNewServer -> "测试并添加服务"
						!editSubmitLabel.isNullOrBlank() -> editSubmitLabel
						serverConfig.isAuthenticated -> "保存并重新认证"
						else -> "连接并登录"
					}
					Button(
						modifier = Modifier
							.weight(1f)
							.height(44.dp),
						shape = RoundedCornerShape(12.dp),
						enabled = !state.testingConnection && formState.baseUrlInput.isNotBlank(),
						onClick = { formState.submit(state) }
					) {
						if (state.testingConnection) {
							CircularProgressIndicator(
								modifier = Modifier.size(16.dp),
								strokeWidth = 2.dp,
								color = MaterialTheme.colorScheme.onPrimary
							)
							Spacer(Modifier.width(8.dp))
							Text("连接中…")
						} else {
							Text(idleSubmitText)
						}
					}

					if (formState.addingNewServer) {
						OutlinedButton(
							onClick = { formState.cancelAddingNew(state) },
							enabled = !state.testingConnection,
							modifier = Modifier.height(44.dp),
							shape = RoundedCornerShape(12.dp)
						) {
							Text("取消新增")
						}
					} else if (serverConfig.isAuthenticated) {
						OutlinedButton(
							onClick = {
								formState.passwordInput = ""
								onLogout()
							},
							modifier = Modifier.height(44.dp),
							shape = RoundedCornerShape(12.dp),
							border = BorderStroke(
								MeloHairlineWidth,
								MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
							),
							colors = ButtonDefaults.outlinedButtonColors(
								contentColor = MaterialTheme.colorScheme.error
							)
						) {
							Icon(Icons.Outlined.Logout, null, modifier = Modifier.size(16.dp))
							Spacer(Modifier.width(6.dp))
							Text("退出")
						}
					}
				}
			}
		}
	}
}

@Composable
internal fun MeloConnectionSecuritySection(
	modifier: Modifier = Modifier,
) {
	val preferenceManager = koinInject<PreferenceManager>()
	val meloApiClient = koinInject<MeloKeepApiClient>()
	val sessionManager = koinInject<SessionManager>()
	val exoStateHolder = koinInject<ExoStateHolder>()
	val snackBarState = LocalSnackBarState.current
	val scope = rememberCoroutineScope()

	Column(
		modifier = modifier,
		verticalArrangement = Arrangement.spacedBy(8.dp)
	) {
		MeloSectionLabel(title = "连接安全选项")
		MeloGroupedCard {
			SettingsToggleRow(
				title = "忽略自签名 SSL 证书",
				subtitle = "反代域名使用自签证书或证书域名不匹配时开启",
				checked = preferenceManager.dangerousSslNoopEnabled,
				onCheckedChange = { checked ->
					preferenceManager.dangerousSslNoopEnabled = checked
					meloApiClient.refreshHttpClient()
					sessionManager.refreshClient()
					exoStateHolder.reloadNetworkDataSource()
					scope.launch {
						snackBarState.currentSnackbarData?.dismiss()
						snackBarState.showSnackbar(
							if (checked) {
								"已开启忽略自签名 SSL 证书，网络客户端已刷新（若封面加载仍异常请重启应用）"
							} else {
								"已恢复系统 SSL 证书校验，网络客户端已刷新"
							}
						)
					}
				}
			)
		}
	}
}

@Composable
internal fun SettingsMeloKeepConnectionPanel(
	modifier: Modifier = Modifier,
	nestedInSheet: Boolean = false
) {
	val controller = koinInject<MeloSettingsController>()
	val state by controller.state.collectAsStateWithLifecycle()
	val serverConfig = state.serverConfig
	val formState = rememberMeloServerConnectionFormState(
		controller = controller,
		state = state
	)

	LaunchedEffect(serverConfig.isAuthenticated) {
		if (serverConfig.isAuthenticated) {
			controller.loadConfig()
		}
	}

	MeloFeedbackObserver(
		errorMessage = state.errorMessage,
		noticeMessage = state.noticeMessage,
		onClearError = controller::clearError,
		onClearNotice = controller::clearNotice
	)

	LazyColumn(
		modifier = modifier.background(MaterialTheme.colorScheme.meloScreenCanvasColor),
		contentPadding = PaddingValues(
			start = 16.dp,
			end = 16.dp,
			top = 8.dp,
			bottom = panelBottomPadding(nestedInSheet)
		),
		verticalArrangement = Arrangement.spacedBy(18.dp)
	) {
		item(key = "melokeep-saved-profiles") {
			MeloSavedServersCard(
				profiles = state.profiles,
				activeProfileId = state.activeProfileId,
				addingNewServer = formState.addingNewServer,
				testingConnection = state.testingConnection,
				onToggleAddNew = {
					if (formState.addingNewServer) {
						formState.cancelAddingNew(state)
					} else {
						formState.startAddingNew()
					}
				},
				onSelectProfile = { profile ->
					formState.selectProfile(profile, state.activeProfileId)
				},
				onDeleteProfile = { profile ->
					formState.deleteProfile(profile, state.activeProfileId)
				}
			)
		}

		item(key = "melokeep-connection") {
			MeloServerCredentialsSection(
				state = state,
				formState = formState,
				onRefreshConfig = controller::loadConfig,
				onLogout = controller::logout
			)
		}

		item(key = "melokeep-connection-security") {
			MeloConnectionSecuritySection()
		}

		if (serverConfig.isAuthenticated && state.devices.isNotEmpty()) {
			item(key = "melokeep-devices") {
				Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
					MeloSectionLabel(
						title = "已授权设备",
						trailing = {
							Text(
								text = "${state.devices.size} 台",
								style = MaterialTheme.typography.labelSmall.tabularNums(),
								color = MaterialTheme.colorScheme.onSurfaceVariant
							)
						}
					)
					MeloGroupedCard {
						state.devices.forEachIndexed { idx, device ->
							Row(
								modifier = Modifier
									.fillMaxWidth()
									.padding(horizontal = 16.dp, vertical = 12.dp),
								verticalAlignment = Alignment.CenterVertically,
								horizontalArrangement = Arrangement.spacedBy(12.dp)
							) {
								Column(
									modifier = Modifier.weight(1f),
									verticalArrangement = Arrangement.spacedBy(2.dp)
								) {
									Text(
										text = if (device.current) {
											"${device.deviceName.ifBlank { "未知设备" }} · 当前"
										} else {
											device.deviceName.ifBlank { "未知设备" }
										},
										style = MaterialTheme.typography.bodyMedium,
										fontWeight = FontWeight.Medium,
										maxLines = 1,
										overflow = TextOverflow.Ellipsis
									)
									val created = formatEpochTimestamp(device.createdAt)
									Text(
										text = listOfNotNull(
											"ID ${device.id}",
											created.takeIf { it.isNotBlank() }
										).joinToString(" · "),
										style = MaterialTheme.typography.bodySmall.tabularNums(),
										color = MaterialTheme.colorScheme.onSurfaceVariant,
										maxLines = 1,
										overflow = TextOverflow.Ellipsis
									)
								}
								if (!device.current) {
									FilledTonalButton(
										onClick = { controller.revokeDevice(device.id) },
										shape = CircleShape,
										contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
										modifier = Modifier.height(30.dp),
										colors = ButtonDefaults.filledTonalButtonColors(
											containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f),
											contentColor = MaterialTheme.colorScheme.onErrorContainer
										)
									) {
										Icon(
											imageVector = Icons.Outlined.Delete,
											contentDescription = null,
											modifier = Modifier.size(14.dp)
										)
										Spacer(Modifier.width(4.dp))
										Text("吊销", style = MaterialTheme.typography.labelSmall)
									}
								}
							}
							if (idx < state.devices.lastIndex) {
								MeloHairlineDivider(startIndent = 16.dp)
							}
						}
					}
				}
			}
		}
	}
}

@Composable
internal fun SettingsNavidromeConnectionPanel(
	modifier: Modifier = Modifier,
	nestedInSheet: Boolean = false
) {
	val sessionManager = koinInject<SessionManager>()
	val loginManager = koinInject<LoginManager>()
	val permissionManager = koinInject<PermissionManager>()
	val preferenceManager = koinInject<PreferenceManager>()
	val exoStateHolder = koinInject<ExoStateHolder>()
	val meloApiClient = koinInject<MeloKeepApiClient>()
	val lanRouteManager = koinInject<LanRouteManager>()
	val focusManager = LocalFocusManager.current
	val scope = rememberCoroutineScope()
	val positiveColor = rememberThemePositiveColor()

	val sessionState by sessionManager.sessionState.collectAsStateWithLifecycle()
	val loginState by loginManager.loginState.collectAsStateWithLifecycle()
	val lanRouteState by lanRouteManager.state.collectAsStateWithLifecycle()
	val isConnected = sessionState !is SessionState.Unauthenticated
	val isBusy = loginState is LoginUiState.Loading || loginState is LoginUiState.Syncing
	val navidromeViaLan = lanRouteState.navidromeActiveLanUrl != null ||
		LanRouteManager.isPrivateOrLocalHost(sessionManager.instanceUrl)

	var serverNameInput by rememberSaveable(preferenceManager.navidromeServerName) {
		mutableStateOf(preferenceManager.navidromeServerName)
	}
	var serverUrlInput by rememberSaveable(sessionManager.instanceUrl) {
		mutableStateOf(sessionManager.instanceUrl)
	}
	var usernameInput by rememberSaveable(sessionManager.username) {
		mutableStateOf(sessionManager.username)
	}
	var passwordInput by rememberSaveable { mutableStateOf("") }
	var passwordVisible by rememberSaveable { mutableStateOf(false) }
	var credentialsExpanded by rememberSaveable(isConnected) { mutableStateOf(!isConnected) }
	var localLoginError by remember { mutableStateOf<String?>(null) }

	var customHeadersInput by remember(preferenceManager.customHeaders) {
		mutableStateOf(preferenceManager.customHeaders)
	}
	var proxyUrlInput by remember(preferenceManager.proxyUrl) {
		mutableStateOf(preferenceManager.proxyUrl)
	}
	var showAddAltDialog by remember { mutableStateOf(false) }
	var showLogoutDialog by remember { mutableStateOf(false) }

	val proxyHasError = proxyUrlInput.isNotBlank() && !PROXY_URL_REGEX.matches(proxyUrlInput)

	LazyColumn(
		modifier = modifier.background(MaterialTheme.colorScheme.meloScreenCanvasColor),
		contentPadding = PaddingValues(
			start = 16.dp,
			end = 16.dp,
			top = 8.dp,
			bottom = panelBottomPadding(nestedInSheet)
		),
		verticalArrangement = Arrangement.spacedBy(18.dp)
	) {
		// 1. 账号状态与凭据
		item(key = "navidrome-account") {
			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				MeloSectionLabel(
					title = "账号",
					trailing = if (isConnected) {
						{
							Text(
								text = if (navidromeViaLan) "已连接 · 局域网直连" else "已连接 · 域名连接",
								style = MaterialTheme.typography.labelSmall,
								color = positiveColor
							)
						}
					} else {
						null
					}
				)
				MeloGroupedCard {
					Row(
						modifier = Modifier
							.fillMaxWidth()
							.padding(horizontal = 16.dp, vertical = 13.dp),
						verticalAlignment = Alignment.CenterVertically,
						horizontalArrangement = Arrangement.spacedBy(12.dp)
					) {
						Box(
							modifier = Modifier
								.size(8.dp)
								.clip(CircleShape)
								.background(
									if (isConnected) positiveColor
									else MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
								)
						)
						Column(
							modifier = Modifier.weight(1f),
							verticalArrangement = Arrangement.spacedBy(2.dp)
						) {
							Text(
								text = if (isConnected) sessionManager.username.ifBlank { "Navidrome" } else "未连接",
								style = MaterialTheme.typography.bodyMedium,
								fontWeight = FontWeight.Medium
							)
							Text(
								text = when {
									!isConnected -> "填写地址与账号登录"
									lanRouteState.navidromeActiveLanUrl != null ->
										"${lanRouteState.navidromeActiveLanUrl}（主地址 ${sessionManager.instanceUrl}）"
									else -> sessionManager.instanceUrl
								},
								style = MaterialTheme.typography.bodySmall,
								color = MaterialTheme.colorScheme.onSurfaceVariant,
								maxLines = 1,
								overflow = TextOverflow.Ellipsis
							)
						}
						if (isConnected) {
							Text(
								text = "退出",
								style = MaterialTheme.typography.labelMedium,
								color = MaterialTheme.colorScheme.error,
								modifier = Modifier
									.clip(RoundedCornerShape(8.dp))
									.clickable { showLogoutDialog = true }
									.padding(horizontal = 8.dp, vertical = 4.dp)
							)
						}
					}

					Column(
						modifier = Modifier
							.fillMaxWidth()
							.padding(horizontal = 16.dp)
							.padding(bottom = 12.dp)
					) {
						OutlinedTextField(
							value = serverNameInput,
							onValueChange = {
								serverNameInput = it
								preferenceManager.navidromeServerName = it.trim()
							},
							enabled = !isBusy,
							label = { Text("服务名称（可选）") },
							placeholder = { Text("默认显示 Navidrome") },
							singleLine = true,
							modifier = Modifier.fillMaxWidth(),
							keyboardOptions = KeyboardOptions(
								autoCorrectEnabled = false,
								imeAction = ImeAction.Next
							),
							shape = RoundedCornerShape(12.dp)
						)
					}

					if (isConnected) {
						MeloHairlineDivider(startIndent = 16.dp)
						Row(
							modifier = Modifier
								.fillMaxWidth()
								.clickable { credentialsExpanded = !credentialsExpanded }
								.padding(horizontal = 16.dp, vertical = 12.dp),
							horizontalArrangement = Arrangement.SpaceBetween,
							verticalAlignment = Alignment.CenterVertically
						) {
							Text(
								text = if (credentialsExpanded) "收起凭据表单" else "切换账号或修改密码",
								style = MaterialTheme.typography.bodySmall,
								color = MaterialTheme.colorScheme.primary
							)
							Icon(
								imageVector = if (credentialsExpanded) Icons.Outlined.Close else Icons.Outlined.ChevronForward,
								contentDescription = null,
								tint = MaterialTheme.colorScheme.primary,
								modifier = Modifier.size(16.dp)
							)
						}
					}

					AnimatedVisibility(
						visible = !isConnected || credentialsExpanded,
						enter = fadeIn(),
						exit = fadeOut()
					) {
						Column(
							modifier = Modifier
								.fillMaxWidth()
								.padding(horizontal = 16.dp, vertical = 14.dp),
							verticalArrangement = Arrangement.spacedBy(10.dp)
						) {
							OutlinedTextField(
								value = serverUrlInput,
								onValueChange = {
									serverUrlInput = it
									localLoginError = null
								},
								enabled = !isBusy,
								label = { Text("服务器地址") },
								placeholder = { Text("http://192.168.1.10:4533") },
								singleLine = true,
								modifier = Modifier.fillMaxWidth(),
								keyboardOptions = KeyboardOptions(
									keyboardType = KeyboardType.Uri,
									imeAction = ImeAction.Next
								),
								shape = RoundedCornerShape(12.dp)
							)

							OutlinedTextField(
								value = usernameInput,
								onValueChange = {
									usernameInput = it
									localLoginError = null
								},
								enabled = !isBusy,
								label = { Text("用户名") },
								singleLine = true,
								modifier = Modifier.fillMaxWidth(),
								keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
								shape = RoundedCornerShape(12.dp)
							)

							OutlinedTextField(
								value = passwordInput,
								onValueChange = {
									passwordInput = it
									localLoginError = null
								},
								enabled = !isBusy,
								label = { Text("密码") },
								singleLine = true,
								modifier = Modifier.fillMaxWidth(),
								visualTransformation = if (passwordVisible) {
									VisualTransformation.None
								} else {
									PasswordVisualTransformation()
								},
								trailingIcon = {
									IconButton(onClick = { passwordVisible = !passwordVisible }) {
										Icon(
											imageVector = if (passwordVisible) MeloIcons.VisibilityOff else MeloIcons.Visibility,
											contentDescription = "切换密码可见性"
										)
									}
								},
								keyboardOptions = KeyboardOptions(
									keyboardType = KeyboardType.Password,
									imeAction = ImeAction.Done
								),
								keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
								shape = RoundedCornerShape(12.dp)
							)

							val activeError = localLoginError ?: (loginState as? LoginUiState.Error)?.error?.localizedMessage
							if (!activeError.isNullOrBlank()) {
								Text(
									text = activeError,
									style = MaterialTheme.typography.bodySmall,
									color = MaterialTheme.colorScheme.error
								)
							}

							if (loginState is LoginUiState.Syncing) {
								val syncing = loginState as LoginUiState.Syncing
								Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
									LinearProgressIndicator(
										progress = { syncing.progress.coerceIn(0f, 1f) },
										modifier = Modifier
											.fillMaxWidth()
											.height(3.dp)
											.clip(CircleShape),
										color = MaterialTheme.colorScheme.primary,
										trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
									)
									Text(
										text = "同步中 ${(syncing.progress * 100).toInt()}%",
										style = MaterialTheme.typography.labelSmall.tabularNums(),
										color = MaterialTheme.colorScheme.onSurfaceVariant
									)
								}
							}

							val canSubmit = !isBusy &&
								serverUrlInput.isNotBlank() &&
								usernameInput.isNotBlank() &&
								passwordInput.isNotBlank()
							Surface(
								onClick = {
									val url = serverUrlInput.trim()
									val user = usernameInput.trim()
									val pass = passwordInput
									if (url.isBlank() || user.isBlank() || pass.isBlank()) {
										localLoginError = "请完整填写地址、用户名与密码"
										return@Surface
									}
									focusManager.clearFocus()
									localLoginError = null
									preferenceManager.navidromeServerName = serverNameInput.trim()
									scope.launch {
										val normalizedUrl = if (url.startsWith("http://") || url.startsWith("https://")) {
											url
										} else {
											"https://$url"
										}
										loginManager.instanceState.edit {
											replace(0, length, normalizedUrl)
										}
										loginManager.usernameState.edit {
											replace(0, length, user)
										}
										loginManager.passwordState.edit {
											replace(0, length, pass)
										}
										if (loginManager.isLocalNetworkInstance()) {
											if (!permissionManager.requestLocalNetworkPermission()) {
												localLoginError = "请授予局域网访问权限"
												return@launch
											}
										}
										permissionManager.requestNotificationsPermission()
										loginManager.login()
									}
								},
								enabled = canSubmit,
								shape = RoundedCornerShape(12.dp),
								color = if (canSubmit) {
									MaterialTheme.colorScheme.primary
								} else {
									MaterialTheme.colorScheme.surfaceContainerHigh
								},
								modifier = Modifier.fillMaxWidth()
							) {
								Box(
									modifier = Modifier.padding(vertical = 11.dp),
									contentAlignment = Alignment.Center
								) {
									Text(
										text = when {
											loginState is LoginUiState.Loading -> "验证中…"
											loginState is LoginUiState.Syncing -> "同步中…"
											isConnected -> "重新连接"
											else -> "连接并登录"
										},
										style = MaterialTheme.typography.labelLarge,
										fontWeight = FontWeight.SemiBold,
										color = if (canSubmit) {
											MaterialTheme.colorScheme.onPrimary
										} else {
											MaterialTheme.colorScheme.onSurfaceVariant
										}
									)
								}
							}
						}
					}
				}
			}
		}

		// 2. 自定义 Headers 与代理
		item(key = "navidrome-network") {
			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				MeloSectionLabel(title = "网络与请求头")
				MeloGroupedCard {
					Column(
						modifier = Modifier.padding(16.dp),
						verticalArrangement = Arrangement.spacedBy(10.dp)
					) {
						OutlinedTextField(
							value = customHeadersInput,
							onValueChange = {
								customHeadersInput = it
								preferenceManager.customHeaders = it
								meloApiClient.refreshHttpClient()
								sessionManager.refreshClient()
								exoStateHolder.reloadNetworkDataSource()
							},
							label = { Text("自定义 Headers") },
							placeholder = { Text("Header-Name: Value") },
							minLines = 2,
							maxLines = 4,
							modifier = Modifier.fillMaxWidth(),
							shape = RoundedCornerShape(12.dp)
						)

						OutlinedTextField(
							value = proxyUrlInput,
							onValueChange = {
								proxyUrlInput = it
								if (it.isBlank() || PROXY_URL_REGEX.matches(it)) {
									preferenceManager.proxyUrl = it
									meloApiClient.refreshHttpClient()
									sessionManager.refreshClient()
									exoStateHolder.reloadNetworkDataSource()
								}
							},
							label = { Text("HTTP / SOCKS5 代理") },
							placeholder = { Text("socks5://127.0.0.1:1080") },
							singleLine = true,
							isError = proxyHasError,
							supportingText = if (proxyHasError) {
								{ Text("格式无效，示例：http://127.0.0.1:7890", color = MaterialTheme.colorScheme.error) }
							} else {
								null
							},
							modifier = Modifier.fillMaxWidth(),
							shape = RoundedCornerShape(12.dp)
						)
					}

					MeloHairlineDivider(startIndent = 16.dp)

					SettingsToggleRow(
						title = "忽略自签名 SSL 证书",
						checked = preferenceManager.dangerousSslNoopEnabled,
						onCheckedChange = { checked ->
							preferenceManager.dangerousSslNoopEnabled = checked
							meloApiClient.refreshHttpClient()
							sessionManager.refreshClient()
							exoStateHolder.reloadNetworkDataSource()
						}
					)
				}
			}
		}

		// 3. 备用服务器地址
		item(key = "navidrome-alt-urls") {
			val altAddresses = preferenceManager.alternateServerAddresses
			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				MeloSectionLabel(
					title = "备用地址 (${altAddresses.size})",
					trailing = {
						Row(
							modifier = Modifier
								.clip(RoundedCornerShape(6.dp))
								.clickable { showAddAltDialog = true }
								.padding(horizontal = 4.dp, vertical = 2.dp),
							verticalAlignment = Alignment.CenterVertically,
							horizontalArrangement = Arrangement.spacedBy(2.dp)
						) {
							Icon(
								imageVector = Icons.Outlined.Add,
								contentDescription = null,
								tint = MaterialTheme.colorScheme.primary,
								modifier = Modifier.size(14.dp)
							)
							Text(
								text = "添加",
								style = MaterialTheme.typography.labelMedium,
								color = MaterialTheme.colorScheme.primary
							)
						}
					}
				)
				MeloGroupedCard {
					SettingsToggleRow(
						title = "局域网自动切换",
						subtitle = "Wi-Fi 下优先探测备用地址中的内网地址，移动网络自动回退主域名",
						checked = preferenceManager.navidromeAutoSwitchLan,
						onCheckedChange = { enabled ->
							preferenceManager.navidromeAutoSwitchLan = enabled
							lanRouteManager.refreshNow()
						}
					)
					MeloHairlineDivider(startIndent = 16.dp)
					if (altAddresses.isEmpty()) {
						Text(
							text = "暂无备用地址",
							style = MaterialTheme.typography.bodySmall,
							color = MaterialTheme.colorScheme.onSurfaceVariant,
							modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
						)
					} else {
						altAddresses.forEachIndexed { index, altUrl ->
							Row(
								modifier = Modifier
									.fillMaxWidth()
									.padding(horizontal = 16.dp, vertical = 10.dp),
								verticalAlignment = Alignment.CenterVertically,
								horizontalArrangement = Arrangement.spacedBy(8.dp)
							) {
								Text(
									text = altUrl,
									style = MaterialTheme.typography.bodySmall,
									modifier = Modifier.weight(1f),
									maxLines = 1,
									overflow = TextOverflow.Ellipsis
								)
								Text(
									text = "设为主地址",
									style = MaterialTheme.typography.labelSmall,
									color = MaterialTheme.colorScheme.primary,
									modifier = Modifier
										.clip(RoundedCornerShape(6.dp))
										.clickable {
											sessionManager.updateInstanceUrl(altUrl)
											serverUrlInput = altUrl
											lanRouteManager.refreshNow()
										}
										.padding(horizontal = 6.dp, vertical = 4.dp)
								)
								IconButton(
									onClick = {
										preferenceManager.alternateServerAddresses = altAddresses - altUrl
										lanRouteManager.refreshNow()
									},
									modifier = Modifier.size(28.dp)
								) {
									Icon(
										imageVector = Icons.Outlined.Close,
										contentDescription = "删除",
										tint = MaterialTheme.colorScheme.onSurfaceVariant,
										modifier = Modifier.size(15.dp)
									)
								}
							}
							if (index < altAddresses.lastIndex) {
								MeloHairlineDivider(startIndent = 16.dp)
							}
						}
					}
				}
			}
		}
	}

	if (showAddAltDialog) {
		var newUrl by remember { mutableStateOf("") }
		AlertDialog(
			onDismissRequest = { showAddAltDialog = false },
			title = { Text("添加备用地址") },
			text = {
				OutlinedTextField(
					value = newUrl,
					onValueChange = { newUrl = it },
					label = { Text("服务器 URL") },
					placeholder = { Text("http://192.168.1.100:4533") },
					singleLine = true,
					modifier = Modifier.fillMaxWidth()
				)
			},
			confirmButton = {
				TextButton(
					onClick = {
						val trimmed = newUrl.trim()
						if (trimmed.isNotBlank()) {
							preferenceManager.alternateServerAddresses =
								(preferenceManager.alternateServerAddresses + trimmed).distinct()
							lanRouteManager.refreshNow()
						}
						showAddAltDialog = false
					}
				) {
					Text("添加")
				}
			},
			dismissButton = {
				TextButton(onClick = { showAddAltDialog = false }) {
					Text("取消")
				}
			}
		)
	}

	if (showLogoutDialog) {
		AlertDialog(
			onDismissRequest = { showLogoutDialog = false },
			title = { Text("退出登录") },
			text = { Text("断开当前 Navidrome 连接并清理本地索引？") },
			confirmButton = {
				TextButton(
					onClick = {
						loginManager.logout()
						showLogoutDialog = false
					}
				) {
					Text("退出", color = MaterialTheme.colorScheme.error)
				}
			},
			dismissButton = {
				TextButton(onClick = { showLogoutDialog = false }) {
					Text("取消")
				}
			}
		)
	}
}

// =============================================================================
// 2. 曲库与同步面板（MeloLibrarySyncSheet 内容）
// =============================================================================

@Composable
internal fun SettingsLibrarySyncPanel(
	modifier: Modifier = Modifier,
	nestedInSheet: Boolean = false
) {
	val syncManager = koinInject<SyncManager>()
	val syncCoordinator = koinInject<SyncCoordinator>()
	val sessionManager = koinInject<SessionManager>()
	val preferenceManager = koinInject<PreferenceManager>()
	val scope = rememberCoroutineScope()
	val positiveColor = rememberThemePositiveColor()

	val syncState by syncManager.syncState.collectAsStateWithLifecycle()
	val sessionState by sessionManager.sessionState.collectAsStateWithLifecycle()
	val isNavidromeConnected = sessionState is SessionState.Authenticated

	var incrementalSyncing by remember { mutableStateOf(false) }
	var syncFeedback by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

	val animatedSyncProgress by animateFloatAsState(
		targetValue = if (syncState.isSyncing) syncState.progress.coerceIn(0f, 1f) else 0f,
		animationSpec = tween(durationMillis = 300, easing = EaseOut),
		label = "LibrarySyncProgress"
	)

	LazyColumn(
		modifier = modifier.background(MaterialTheme.colorScheme.meloScreenCanvasColor),
		contentPadding = PaddingValues(
			start = 16.dp,
			end = 16.dp,
			top = 8.dp,
			bottom = panelBottomPadding(nestedInSheet)
		),
		verticalArrangement = Arrangement.spacedBy(18.dp)
	) {
		item(key = "sync-offline-mode") {
			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				MeloSectionLabel(title = "网络与离线模式")
				MeloGroupedCard {
					Column(
						modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
						verticalArrangement = Arrangement.spacedBy(10.dp)
					) {
						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.spacedBy(6.dp)
						) {
							OfflineMode.entries.forEach { mode ->
								SettingsChoicePill(
									label = when (mode) {
										OfflineMode.Auto -> "自动"
										OfflineMode.Forced -> "离线"
										OfflineMode.NoWiFi -> "仅 Wi-Fi"
									},
									selected = preferenceManager.offlineMode == mode,
									onClick = { preferenceManager.offlineMode = mode },
									modifier = Modifier.weight(1f)
								)
							}
						}
						Text(
							text = when (preferenceManager.offlineMode) {
								OfflineMode.Auto -> "自动模式：有网时正常流媒体播放，无网时回退至本地已缓存歌曲。"
								OfflineMode.Forced -> "离线模式：仅访问与播放已下载至本机的曲库资源。"
								OfflineMode.NoWiFi -> "仅 Wi-Fi：在移动网络下自动禁用在线流媒体与索引同步。"
							},
							style = MaterialTheme.typography.bodySmall,
							color = MaterialTheme.colorScheme.onSurfaceVariant
						)
					}
				}
			}
		}

		item(key = "sync-index-control") {
			val lastSyncText = formatRelativeSyncTime(preferenceManager.lastFullSyncTime)
			val isBusy = syncState.isSyncing || incrementalSyncing

			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				MeloSectionLabel(
					title = "Navidrome 曲库索引",
					trailing = {
						Text(
							text = "上次同步：$lastSyncText",
							style = MaterialTheme.typography.labelSmall.tabularNums(),
							color = MaterialTheme.colorScheme.onSurfaceVariant
						)
					}
				)
				MeloGroupedCard {
					Column(
						modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
						verticalArrangement = Arrangement.spacedBy(12.dp)
					) {
						Row(
							modifier = Modifier.fillMaxWidth(),
							verticalAlignment = Alignment.CenterVertically,
							horizontalArrangement = Arrangement.spacedBy(10.dp)
						) {
							Box(
								modifier = Modifier
									.size(8.dp)
									.clip(CircleShape)
									.background(
										when {
											isBusy -> MaterialTheme.colorScheme.primary
											isNavidromeConnected -> positiveColor
											else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
										}
									)
							)
							Column(
								modifier = Modifier.weight(1f),
								verticalArrangement = Arrangement.spacedBy(2.dp)
							) {
								Text(
									text = when {
										syncState.isSyncing -> "正在同步元数据索引…"
										incrementalSyncing -> "正在执行增量同步…"
										!isNavidromeConnected -> "尚未连接 Navidrome"
										else -> "元数据索引已就绪"
									},
									style = MaterialTheme.typography.bodyMedium,
									fontWeight = FontWeight.Medium
								)
								Text(
									text = if (isNavidromeConnected) {
										"支持轻量增量同步变更记录或重新拉取全量曲库索引"
									} else {
										"请先在「服务器连接」中登录 Navidrome 服务"
									},
									style = MaterialTheme.typography.bodySmall,
									color = MaterialTheme.colorScheme.onSurfaceVariant
								)
							}
						}

						if (syncState.isSyncing) {
							LinearProgressIndicator(
								progress = { animatedSyncProgress },
								modifier = Modifier
									.fillMaxWidth()
									.height(4.dp)
									.clip(CircleShape),
								color = MaterialTheme.colorScheme.primary,
								trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
							)
						}

						syncFeedback?.let { (message, isError) ->
							Text(
								text = message,
								style = MaterialTheme.typography.bodySmall,
								color = if (isError) MaterialTheme.colorScheme.error else positiveColor
							)
						}

						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.spacedBy(10.dp)
						) {
							FilledTonalButton(
								onClick = {
									if (!isNavidromeConnected || isBusy) return@FilledTonalButton
									incrementalSyncing = true
									syncFeedback = null
									scope.launch {
										val result = withContext(Dispatchers.IO) {
											syncCoordinator.run(force = false)
										}
										incrementalSyncing = false
										syncFeedback = result.fold(
											onSuccess = { "增量同步已完成" to false },
											onFailure = { err ->
												(err.message?.takeIf { it.isNotBlank() } ?: "增量同步失败") to true
											}
										)
									}
								},
								enabled = isNavidromeConnected && !isBusy,
								shape = RoundedCornerShape(12.dp),
								modifier = Modifier.weight(1f)
							) {
								if (incrementalSyncing) {
									CircularProgressIndicator(
										modifier = Modifier.size(14.dp),
										strokeWidth = 2.dp
									)
									Spacer(Modifier.width(6.dp))
								}
								Text("增量同步")
							}

							Button(
								onClick = {
									if (!isNavidromeConnected || isBusy) return@Button
									syncFeedback = null
									syncManager.triggerManualSync()
									syncFeedback = "已触发全量索引重建" to false
								},
								enabled = isNavidromeConnected && !isBusy,
								shape = RoundedCornerShape(12.dp),
								modifier = Modifier.weight(1f)
							) {
								Text("强制全量同步")
							}
						}
					}
				}
			}
		}
	}
}

// =============================================================================
// 3. 音质与播放面板（MeloPlaybackAndQualitySheet 内容）
// =============================================================================

@Composable
internal fun SettingsPlaybackAndQualityPanel(
	modifier: Modifier = Modifier,
	nestedInSheet: Boolean = false
) {
	val preferenceManager = koinInject<PreferenceManager>()
	val player = koinInject<MediaPlayer>()
	val exoStateHolder = koinInject<ExoStateHolder>()
	val progressController = koinInject<MeloPlaybackProgressController>()
	val progressState by progressController.state.collectAsStateWithLifecycle()

	LaunchedEffect(Unit) {
		progressController.syncPreferencesFromServer()
		progressController.refresh(silent = true)
	}

	MeloFeedbackObserver(
		errorMessage = progressState.errorMessage,
		noticeMessage = progressState.noticeMessage,
		onClearError = progressController::clearError,
		onClearNotice = progressController::clearNotice
	)

	LazyColumn(
		modifier = modifier.background(MaterialTheme.colorScheme.meloScreenCanvasColor),
		contentPadding = PaddingValues(
			start = 16.dp,
			end = 16.dp,
			top = 8.dp,
			bottom = panelBottomPadding(nestedInSheet)
		),
		verticalArrangement = Arrangement.spacedBy(18.dp)
	) {
		item(key = "playback-quality") {
			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				MeloSectionLabel(title = "网络与离线音质")
				MeloGroupedCard {
					Column(
						modifier = Modifier.padding(16.dp),
						verticalArrangement = Arrangement.spacedBy(14.dp)
					) {
						SettingsQualitySelector(
							title = "Wi-Fi 流媒体",
							current = preferenceManager.streamingQualityWifi,
							onSelect = { preferenceManager.streamingQualityWifi = it }
						)
						SettingsQualitySelector(
							title = "移动网络",
							current = preferenceManager.streamingQualityCellular,
							onSelect = { preferenceManager.streamingQualityCellular = it }
						)
						SettingsQualitySelector(
							title = "离线下载",
							current = preferenceManager.downloadQuality,
							onSelect = { preferenceManager.downloadQuality = it }
						)
					}
				}
			}
		}

		item(key = "playback-preload") {
			AudioPreloadSettingsCard(
				preferenceManager = preferenceManager,
				player = player
			)
		}

		item(key = "playback-continue-listening") {
			ContinueListeningSettingsSection(
				progressState = progressState,
				onSetEnabled = progressController::setEnabled,
				onSetResumeMinDurationSec = progressController::setResumeMinDurationSec,
				onSetShowLibraryEntry = progressController::setShowLibraryEntry,
				onSetAutoResumeOnPlay = progressController::setAutoResumeOnPlay,
				onSetRecordOnManualSkip = progressController::setRecordOnManualSkip,
				onSetMinRecordPositionSec = progressController::setMinRecordPositionSec,
				onClearAll = progressController::clearAll
			)
		}

		item(key = "playback-behavior") {
			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				MeloSectionLabel(title = "播放与切歌交互")
				MeloGroupedCard {
					SettingsToggleRow(
						title = "无缝播放",
						subtitle = "曲目衔接零间隙过渡",
						checked = preferenceManager.gaplessPlayback,
						onCheckedChange = {
							preferenceManager.gaplessPlayback = it
							exoStateHolder.applyPlaybackEnginePreferences()
						}
					)
					MeloHairlineDivider(startIndent = 16.dp)
					SettingsToggleRow(
						title = "队列播完自动续播",
						subtitle = "播完当前列表后自动补充相似曲目",
						checked = preferenceManager.autoFillQueue,
						onCheckedChange = { preferenceManager.autoFillQueue = it }
					)
					MeloHairlineDivider(startIndent = 16.dp)
					SettingsToggleRow(
						title = "左右滑动切歌",
						subtitle = "在播放页封面左右滑动切换上一首 / 下一首",
						checked = preferenceManager.swipeToSkip,
						onCheckedChange = { preferenceManager.swipeToSkip = it }
					)
					MeloHairlineDivider(startIndent = 16.dp)
					SettingsToggleRow(
						title = "显示音频参数",
						subtitle = "在播放页展示编码格式、采样率与码率",
						checked = preferenceManager.nowPlayingSongInfo,
						onCheckedChange = { preferenceManager.nowPlayingSongInfo = it }
					)
				}
			}
		}

		item(key = "playback-decoder") {
			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				MeloSectionLabel(title = "解码与硬件输出")
				MeloGroupedCard {
					SettingsToggleRow(
						title = "32-bit 浮点输出",
						subtitle = "保留更高动态余量（部分外置 DAC 设备适用）",
						checked = preferenceManager.floatOutputEnabled,
						onCheckedChange = { preferenceManager.floatOutputEnabled = it }
					)
					MeloHairlineDivider(startIndent = 16.dp)
					SettingsToggleRow(
						title = "硬件直通 (Audio Offload)",
						subtitle = "交由系统 DSP 硬件解码以降低功耗",
						checked = preferenceManager.audioOffload,
						onCheckedChange = {
							preferenceManager.audioOffload = it
							exoStateHolder.applyPlaybackEnginePreferences()
						}
					)
				}
			}
		}
	}
}

@Composable
private fun ContinueListeningSettingsSection(
	progressState: MeloPlaybackProgressUiState,
	onSetEnabled: (Boolean) -> Unit,
	onSetResumeMinDurationSec: (Int) -> Unit,
	onSetShowLibraryEntry: (Boolean) -> Unit,
	onSetAutoResumeOnPlay: (Boolean) -> Unit,
	onSetRecordOnManualSkip: (Boolean) -> Unit,
	onSetMinRecordPositionSec: (Int) -> Unit,
	onClearAll: () -> Unit,
) {
	val prefs = progressState.prefs
	var clearConfirmOpen by rememberSaveable { mutableStateOf(false) }
	val presetRows = remember {
		MeloPlaybackProgressPolicy.RESUME_DURATION_PRESETS.chunked(3)
	}

	Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
		MeloSectionLabel(
			title = "继续收听与断点续播",
			trailing = {
				Text(
					text = MeloPlaybackProgressPolicy.shortPresetLabel(prefs.effectiveResumeMinDurationSec),
					style = MaterialTheme.typography.labelSmall.tabularNums(),
					fontWeight = FontWeight.Medium,
					color = if (prefs.isFeatureEnabled) {
						MaterialTheme.colorScheme.primary
					} else {
						MaterialTheme.colorScheme.onSurfaceVariant
					}
				)
			}
		)

		MeloGroupedCard {
			// 1. 总开关
			SettingsToggleRow(
				title = "启用继续收听与进度同步",
				subtitle = "关闭后停止记录、续播并隐藏入口",
				checked = prefs.isFeatureEnabled,
				onCheckedChange = onSetEnabled
			)

			MeloHairlineDivider(startIndent = 16.dp)

			// 2. 生效音频时长门槛（始终显示，关闭时高亮「关闭」，单一真相联动）
			Column(
				modifier = Modifier
					.fillMaxWidth()
					.padding(horizontal = 16.dp, vertical = 12.dp),
				verticalArrangement = Arrangement.spacedBy(8.dp)
			) {
				Row(
					modifier = Modifier.fillMaxWidth(),
					horizontalArrangement = Arrangement.SpaceBetween,
					verticalAlignment = Alignment.CenterVertically
				) {
					Text(
						text = "生效音频时长门槛",
						style = MaterialTheme.typography.bodyMedium,
						fontWeight = FontWeight.Medium,
						color = MaterialTheme.colorScheme.onSurface
					)
					Text(
						text = MeloPlaybackProgressPolicy.presetLabel(prefs.effectiveResumeMinDurationSec),
						style = MaterialTheme.typography.labelSmall.tabularNums(),
						color = if (prefs.isFeatureEnabled) {
							MaterialTheme.colorScheme.primary
						} else {
							MaterialTheme.colorScheme.onSurfaceVariant
						}
					)
				}
				Text(
					text = "仅对达到该总时长的音频记录和恢复断点；选择「关闭」将同步关闭总开关",
					style = MaterialTheme.typography.bodySmall,
					color = MaterialTheme.colorScheme.onSurfaceVariant
				)
				Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
					presetRows.forEach { rowPresets ->
						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.spacedBy(6.dp)
						) {
							rowPresets.forEach { preset ->
								SettingsChoicePill(
									label = MeloPlaybackProgressPolicy.shortPresetLabel(preset),
									selected = preset == prefs.effectiveResumeMinDurationSec,
									onClick = { onSetResumeMinDurationSec(preset) },
									modifier = Modifier.weight(1f)
								)
							}
							repeat((3 - rowPresets.size).coerceAtLeast(0)) {
								Spacer(modifier = Modifier.weight(1f))
							}
						}
					}
				}
			}

			// 3. 详细子项（仅总开关启用时显示，关闭时自动收起）
			AnimatedVisibility(
				visible = prefs.isFeatureEnabled,
				enter = expandVertically(tween(200, easing = EaseOut)) + fadeIn(tween(180)),
				exit = shrinkVertically(tween(180)) + fadeOut(tween(140))
			) {
				Column(modifier = Modifier.fillMaxWidth()) {
					MeloHairlineDivider(startIndent = 16.dp)
					SettingsToggleRow(
						title = "曲库页显示入口徽标",
						subtitle = "关闭仅隐藏顶栏按钮，仍按规则续播",
						checked = prefs.showLibraryEntry,
						onCheckedChange = onSetShowLibraryEntry
					)

					MeloHairlineDivider(startIndent = 16.dp)
					SettingsToggleRow(
						title = "普通点播自动跳转断点",
						subtitle = "关闭后仅从继续收听点入才续播",
						checked = prefs.autoResumeOnPlay,
						onCheckedChange = onSetAutoResumeOnPlay
					)

					MeloHairlineDivider(startIndent = 16.dp)
					SettingsToggleRow(
						title = "手动切歌时保存进度",
						subtitle = "关闭可防止不好听提前切歌污染列表",
						checked = prefs.recordOnManualSkip,
						onCheckedChange = onSetRecordOnManualSkip
					)

					MeloHairlineDivider(startIndent = 16.dp)
					Column(
						modifier = Modifier
							.fillMaxWidth()
							.padding(horizontal = 16.dp, vertical = 12.dp),
						verticalArrangement = Arrangement.spacedBy(8.dp)
					) {
						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.SpaceBetween,
							verticalAlignment = Alignment.CenterVertically
						) {
							Text(
								text = "最短有效收听时长",
								style = MaterialTheme.typography.bodyMedium,
								fontWeight = FontWeight.Medium,
								color = MaterialTheme.colorScheme.onSurface
							)
							Text(
								text = "${prefs.minRecordPositionSec} 秒",
								style = MaterialTheme.typography.labelSmall.tabularNums(),
								color = MaterialTheme.colorScheme.primary
							)
						}
						Text(
							text = "播放超过该时长后才写入未播完断点记录",
							style = MaterialTheme.typography.bodySmall,
							color = MaterialTheme.colorScheme.onSurfaceVariant
						)
						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.spacedBy(6.dp)
						) {
							MeloPlaybackProgressPolicy.MIN_RECORD_POSITION_PRESETS.forEach { sec ->
								SettingsChoicePill(
									label = "$sec 秒",
									selected = sec == prefs.minRecordPositionSec,
									onClick = { onSetMinRecordPositionSec(sec) },
									modifier = Modifier.weight(1f)
								)
							}
						}
					}
				}
			}

			// 4. 清空操作行（带二次确认弹窗）
			MeloHairlineDivider(startIndent = 16.dp)
			Row(
				modifier = Modifier
					.fillMaxWidth()
					.clickable { clearConfirmOpen = true }
					.padding(horizontal = 16.dp, vertical = 13.dp),
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.spacedBy(10.dp)
			) {
				Column(
					modifier = Modifier.weight(1f),
					verticalArrangement = Arrangement.spacedBy(2.dp)
				) {
					Text(
						text = "清空全部继续收听记录",
						style = MaterialTheme.typography.bodyMedium,
						fontWeight = FontWeight.Medium,
						color = MaterialTheme.colorScheme.error,
						maxLines = 1,
						overflow = TextOverflow.Ellipsis
					)
					Text(
						text = "删除服务端保存的所有未播完播放进度",
						style = MaterialTheme.typography.bodySmall,
						color = MaterialTheme.colorScheme.onSurfaceVariant,
						maxLines = 1,
						overflow = TextOverflow.Ellipsis
					)
				}
				Text(
					text = "${progressState.items.size} 条",
					style = MaterialTheme.typography.labelMedium.tabularNums(),
					color = MaterialTheme.colorScheme.onSurfaceVariant
				)
				Icon(
					imageVector = Icons.Outlined.Delete,
					contentDescription = "清空全部继续收听记录",
					tint = MaterialTheme.colorScheme.error.copy(alpha = 0.85f),
					modifier = Modifier.size(18.dp)
				)
			}
		}
	}

	if (clearConfirmOpen) {
		AlertDialog(
			onDismissRequest = { clearConfirmOpen = false },
			icon = {
				Icon(
					imageVector = Icons.Outlined.Delete,
					contentDescription = null,
					tint = MaterialTheme.colorScheme.error
				)
			},
			title = { Text("清空全部继续收听记录") },
			text = {
				Text("将清除所有设备共享的未播完播放进度记录，此操作不可恢复。确定继续吗？")
			},
			confirmButton = {
				Button(
					onClick = {
						clearConfirmOpen = false
						onClearAll()
					},
					colors = ButtonDefaults.buttonColors(
						containerColor = MaterialTheme.colorScheme.error,
						contentColor = MaterialTheme.colorScheme.onError
					)
				) {
					Text("清空")
				}
			},
			dismissButton = {
				TextButton(onClick = { clearConfirmOpen = false }) {
					Text("取消")
				}
			}
		)
	}
}

// =============================================================================
// 4. 音效与增益面板（ReplayGain + 均衡器合一，消除二级跳三级套娃）
// =============================================================================

@Composable
internal fun SettingsSoundAndGainPanel(
	modifier: Modifier = Modifier,
	nestedInSheet: Boolean = false
) {
	val preferenceManager = koinInject<PreferenceManager>()
	val audioGainManager = koinInject<AudioGainManager>()

	LazyColumn(
		modifier = modifier.background(MaterialTheme.colorScheme.meloScreenCanvasColor),
		contentPadding = PaddingValues(
			start = 16.dp,
			end = 16.dp,
			top = 8.dp,
			bottom = panelBottomPadding(nestedInSheet)
		),
		verticalArrangement = Arrangement.spacedBy(18.dp)
	) {
		item(key = "sound-replaygain") {
			val rgAmpGain = preferenceManager.rgAmpGain
			val ampGain = preferenceManager.ampGain
			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				MeloSectionLabel(title = "ReplayGain 音量平衡")
				MeloGroupedCard {
					Column(
						modifier = Modifier.padding(16.dp),
						verticalArrangement = Arrangement.spacedBy(12.dp)
					) {
						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.spacedBy(6.dp)
						) {
							ReplayGainMode.entries.forEach { mode ->
								SettingsChoicePill(
									label = when (mode) {
										ReplayGainMode.Off -> "关闭"
										ReplayGainMode.Track -> "单曲"
										ReplayGainMode.Album -> "专辑"
										ReplayGainMode.Dynamic -> "动态"
									},
									selected = preferenceManager.replayGainMode == mode,
									onClick = {
										preferenceManager.replayGainMode = mode
										audioGainManager.applyGainMode(mode)
									},
									modifier = Modifier.weight(1f)
								)
							}
						}

						Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
							Row(
								modifier = Modifier.fillMaxWidth(),
								horizontalArrangement = Arrangement.SpaceBetween
							) {
								Text(
									text = "有标签前级增益",
									style = MaterialTheme.typography.bodySmall,
									color = MaterialTheme.colorScheme.onSurfaceVariant
								)
								Text(
									text = SettingsFormatGain(rgAmpGain),
									style = MaterialTheme.typography.labelSmall.tabularNums(),
									fontWeight = FontWeight.SemiBold
								)
							}
							Slider(
								value = rgAmpGain,
								onValueChange = {
									val rounded = (it * 10f).roundToInt() / 10f
									preferenceManager.rgAmpGain = rounded
									audioGainManager.setAmplifierValues(rounded, ampGain)
								},
								valueRange = -12f..12f,
								colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.primary)
							)
						}

						Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
							Row(
								modifier = Modifier.fillMaxWidth(),
								horizontalArrangement = Arrangement.SpaceBetween
							) {
								Text(
									text = "无标签补偿增益",
									style = MaterialTheme.typography.bodySmall,
									color = MaterialTheme.colorScheme.onSurfaceVariant
								)
								Text(
									text = SettingsFormatGain(ampGain),
									style = MaterialTheme.typography.labelSmall.tabularNums(),
									fontWeight = FontWeight.SemiBold
								)
							}
							Slider(
								value = ampGain,
								onValueChange = {
									val rounded = (it * 10f).roundToInt() / 10f
									preferenceManager.ampGain = rounded
									audioGainManager.setAmplifierValues(rgAmpGain, rounded)
								},
								valueRange = -12f..12f,
								colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.primary)
							)
						}
					}
				}
			}
		}

		item(key = "sound-equalizer") {
			SettingsEqualizerContent()
		}
	}
}

// =============================================================================
// 5. 歌词与桌面歌词面板（播放页歌词置顶 → 状态栏歌词 → 桌面悬浮歌词）
// =============================================================================

private val DesktopLyricsColorPresets = listOf(
	"#FFFFFF" to Color(0xFFFFFFFF),
	"#FFE082" to Color(0xFFFFE082),
	"#80DEEA" to Color(0xFF80DEEA),
	"#F48FB1" to Color(0xFFF48FB1),
	"#A5D6A7" to Color(0xFFA5D6A7),
	"#CE93D8" to Color(0xFFCE93D8)
)

private val StatusBarLyricsColorPresets = listOf(
	"#FFFFFF" to Color(0xFFFFFFFF),
	"#18181B" to Color(0xFF18181B),
	"#FFE082" to Color(0xFFFFE082),
	"#80DEEA" to Color(0xFF80DEEA),
	"#F48FB1" to Color(0xFFF48FB1),
	"#A5D6A7" to Color(0xFFA5D6A7),
	"#CE93D8" to Color(0xFFCE93D8)
)

private fun statusBarAnchorLabel(anchor: StatusBarLyricsAnchor): String = when (anchor) {
	StatusBarLyricsAnchor.StatusBarLeft -> "状态栏左侧"
	StatusBarLyricsAnchor.StatusBarRight -> "状态栏右侧"
	StatusBarLyricsAnchor.BelowStatusBar -> "状态栏下方"
}

@Composable
internal fun SettingsLyricsSettingsPanel(
	modifier: Modifier = Modifier,
	nestedInSheet: Boolean = false
) {
	val preferenceManager = koinInject<PreferenceManager>()
	val context = LocalContext.current
	val lifecycleOwner = LocalLifecycleOwner.current

	var hasOverlayPermission by remember {
		mutableStateOf(Settings.canDrawOverlays(context))
	}
	var hasHyperOsConflict by remember {
		mutableStateOf(HyperOsEnvironment.hasSystemStatusBarLyricsConflict(context))
	}
	var pendingEnableDesktopLyrics by remember { mutableStateOf(false) }
	var pendingEnableStatusBarLyrics by remember { mutableStateOf(false) }

	DisposableEffect(lifecycleOwner) {
		val observer = LifecycleEventObserver { _, event ->
			if (event == Lifecycle.Event.ON_RESUME) {
				val granted = Settings.canDrawOverlays(context)
				hasOverlayPermission = granted
				hasHyperOsConflict = HyperOsEnvironment.hasSystemStatusBarLyricsConflict(context)
				if (granted) {
					if (pendingEnableDesktopLyrics) {
						pendingEnableDesktopLyrics = false
						preferenceManager.desktopLyricsEnabled = true
					}
					if (pendingEnableStatusBarLyrics) {
						pendingEnableStatusBarLyrics = false
						preferenceManager.statusBarLyricsEnabled = true
						preferenceManager.triggerStatusBarLyricsPreview()
					}
				} else {
					pendingEnableDesktopLyrics = false
					pendingEnableStatusBarLyrics = false
				}
			}
		}
		lifecycleOwner.lifecycle.addObserver(observer)
		onDispose {
			lifecycleOwner.lifecycle.removeObserver(observer)
		}
	}

	val openOverlayPermissionSettings = {
		val intent = Intent(
			Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
			Uri.parse("package:${context.packageName}")
		)
		runCatching { context.startActivity(intent) }
	}

	CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
		LazyColumn(
			modifier = modifier.background(MaterialTheme.colorScheme.meloScreenCanvasColor),
			contentPadding = PaddingValues(
				start = 16.dp,
				end = 16.dp,
				top = 8.dp,
				bottom = panelBottomPadding(nestedInSheet)
			),
			verticalArrangement = Arrangement.spacedBy(14.dp)
		) {
			// 1. 顶部置顶：播放页歌词（内置实时预览 + 排版 / 视觉 / 行为）
			item(key = "lyrics-player") {
				PlayerLyricsSettingsCard(preferenceManager = preferenceManager)
			}

			// 2. 状态栏歌词（折叠卡）
			item(key = "lyrics-statusbar") {
				StatusBarLyricsSettingsCard(
					preferenceManager = preferenceManager,
					hasOverlayPermission = hasOverlayPermission,
					hasHyperOsConflict = hasHyperOsConflict,
					onToggleEnabled = { enabled ->
						if (!enabled) {
							pendingEnableStatusBarLyrics = false
							preferenceManager.statusBarLyricsEnabled = false
						} else if (preferenceManager.statusBarLyricsMode == StatusBarLyricsMode.Overlay) {
							if (Settings.canDrawOverlays(context)) {
								hasOverlayPermission = true
								pendingEnableStatusBarLyrics = false
								preferenceManager.statusBarLyricsEnabled = true
								preferenceManager.triggerStatusBarLyricsPreview()
							} else {
								pendingEnableDesktopLyrics = false
								pendingEnableStatusBarLyrics = true
								openOverlayPermissionSettings()
							}
						} else {
							pendingEnableStatusBarLyrics = false
							preferenceManager.statusBarLyricsEnabled = true
						}
					},
					onSwitchToOverlay = {
						preferenceManager.statusBarLyricsMode = StatusBarLyricsMode.Overlay
						if (Settings.canDrawOverlays(context)) {
							hasOverlayPermission = true
							pendingEnableStatusBarLyrics = false
							preferenceManager.triggerStatusBarLyricsPreview()
						}
					},
					onSwitchToFlyme = {
						pendingEnableStatusBarLyrics = false
						preferenceManager.statusBarLyricsMode = StatusBarLyricsMode.Flyme
					},
					onRequestOverlayPermission = {
						pendingEnableDesktopLyrics = false
						pendingEnableStatusBarLyrics = true
						openOverlayPermissionSettings()
					}
				)
			}

			// 3. 桌面悬浮歌词（折叠卡）
			item(key = "lyrics-desktop") {
				DesktopLyricsSettingsCard(
					preferenceManager = preferenceManager,
					hasOverlayPermission = hasOverlayPermission,
					onToggleEnabled = { enabled ->
						if (!enabled) {
							pendingEnableDesktopLyrics = false
							preferenceManager.desktopLyricsEnabled = false
						} else if (Settings.canDrawOverlays(context)) {
							hasOverlayPermission = true
							pendingEnableDesktopLyrics = false
							preferenceManager.desktopLyricsEnabled = true
						} else {
							pendingEnableStatusBarLyrics = false
							pendingEnableDesktopLyrics = true
							openOverlayPermissionSettings()
						}
					}
				)
			}
		}
	}
}

@Composable
private fun PlayerLyricsSettingsCard(
	preferenceManager: PreferenceManager
) {
	var activeTab by rememberSaveable { mutableIntStateOf(0) }
	var resetVersion by remember { mutableIntStateOf(0) }

	val fontSizeSp = preferenceManager.lyricsFontSizeSp.coerceIn(18f, 40f)
	val lineSpacingDp = preferenceManager.lyricsLineSpacingDp.coerceIn(4f, 32f)
	val inactiveAlpha = preferenceManager.lyricsInactiveAlpha.coerceIn(0.2f, 0.85f)
	val textAlign = if (preferenceManager.lyricsTextAlign == "center") "center" else "start"
	val activeColorHex = preferenceManager.lyricsActiveColorHex
	val lyricsBlur = preferenceManager.lyricsBlur
	val lyricsBrightInactive = preferenceManager.lyricsBrightInactive

	Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
		MeloSectionLabel(
			title = "播放页歌词",
			trailing = if (lyricsBlur) {
				{
					Text(
						text = "柔焦已开",
						style = MaterialTheme.typography.labelSmall,
						color = MaterialTheme.colorScheme.primary
					)
				}
			} else {
				null
			}
		)
		MeloGroupedCard {
			Column(
				modifier = Modifier
					.fillMaxWidth()
					.padding(horizontal = 14.dp, vertical = 10.dp),
				verticalArrangement = Arrangement.spacedBy(10.dp)
			) {
				PlayerLyricsLivePreviewBox(
					fontSizeSp = fontSizeSp,
					lineSpacingDp = lineSpacingDp,
					activeColorHex = activeColorHex,
					inactiveAlpha = inactiveAlpha,
					textAlign = textAlign,
					lyricsBlur = lyricsBlur,
					lyricsBrightInactive = lyricsBrightInactive
				)

				StatusBarCompactSegmentTabs(
					selectedIndex = activeTab,
					labels = listOf("排版", "视觉", "行为"),
					onSelect = { activeTab = it }
				)

				when (activeTab) {
					0 -> {
						Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
							CompactInlineChoiceRow(
								label = "对齐方式",
								options = listOf(
									"start" to "左对齐",
									"center" to "居中"
								),
								selectedKey = textAlign,
								onSelect = { key -> preferenceManager.lyricsTextAlign = key }
							)

							CompactLabeledSliderRow(
								title = "歌词字号",
								valueText = "${fontSizeSp.roundToInt()} sp",
								value = fontSizeSp,
								valueRange = 18f..40f,
								onValueChange = { value ->
									preferenceManager.lyricsFontSizeSp = value.coerceIn(18f, 40f)
								}
							)

							CompactLabeledSliderRow(
								title = "歌词行间距",
								valueText = "${lineSpacingDp.roundToInt()} dp",
								value = lineSpacingDp,
								valueRange = 4f..32f,
								onValueChange = { value ->
									preferenceManager.lyricsLineSpacingDp = value.coerceIn(4f, 32f)
								}
							)
						}
					}

					1 -> {
						Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
							PlayerLyricsHighlightColorSection(
								preferenceManager = preferenceManager,
								resetVersion = resetVersion
							)

							CompactLabeledSliderRow(
								title = "非高亮透明度",
								valueText = "${(inactiveAlpha * 100f).roundToInt()}%",
								value = inactiveAlpha,
								valueRange = 0.2f..0.85f,
								onValueChange = { value ->
									preferenceManager.lyricsInactiveAlpha = value.coerceIn(0.2f, 0.85f)
								}
							)

							Row(
								modifier = Modifier.fillMaxWidth(),
								horizontalArrangement = Arrangement.spacedBy(6.dp)
							) {
								StatusBarToggleChip(
									label = "背景柔焦",
									checked = lyricsBlur,
									onClick = { preferenceManager.lyricsBlur = !preferenceManager.lyricsBlur },
									modifier = Modifier.weight(1f)
								)
								StatusBarToggleChip(
									label = "未激活行增亮",
									checked = lyricsBrightInactive,
									onClick = {
										preferenceManager.lyricsBrightInactive =
											!preferenceManager.lyricsBrightInactive
									},
									modifier = Modifier.weight(1f)
								)
							}
						}
					}

					else -> {
						Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
							Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
								Row(
									modifier = Modifier.fillMaxWidth(),
									horizontalArrangement = Arrangement.spacedBy(6.dp)
								) {
									StatusBarToggleChip(
										label = "歌词自动滚动",
										checked = preferenceManager.lyricsAutoscroll,
										onClick = {
											preferenceManager.lyricsAutoscroll =
												!preferenceManager.lyricsAutoscroll
										},
										modifier = Modifier.weight(1f)
									)
									StatusBarToggleChip(
										label = "逐字高亮",
										checked = preferenceManager.lyricsBeatByBeat,
										onClick = {
											preferenceManager.lyricsBeatByBeat =
												!preferenceManager.lyricsBeatByBeat
										},
										modifier = Modifier.weight(1f)
									)
								}
								Row(
									modifier = Modifier.fillMaxWidth(),
									horizontalArrangement = Arrangement.spacedBy(6.dp)
								) {
									StatusBarToggleChip(
										label = "模拟逐字节奏",
										checked = preferenceManager.lyricsFakeBeatByBeat,
										onClick = {
											preferenceManager.lyricsFakeBeatByBeat =
												!preferenceManager.lyricsFakeBeatByBeat
										},
										modifier = Modifier.weight(1f)
									)
									StatusBarToggleChip(
										label = "屏幕常亮",
										checked = preferenceManager.lyricsKeepAlive,
										onClick = {
											preferenceManager.lyricsKeepAlive =
												!preferenceManager.lyricsKeepAlive
										},
										modifier = Modifier.weight(1f)
									)
								}
							}

							MeloHairlineDivider()

							SettingsLyricsOffsetControl(
								title = "播放页时间偏移",
								offsetMs = preferenceManager.playerLyricsOffsetMs,
								onOffsetChange = { preferenceManager.playerLyricsOffsetMs = it },
								showSteppers = true
							)
						}
					}
				}

				OutlinedButton(
					onClick = {
						resetLyricsStylePreferences(preferenceManager)
						preferenceManager.playerLyricsOffsetMs = 0
						resetVersion++
					},
					shape = RoundedCornerShape(10.dp),
					contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
					modifier = Modifier
						.fillMaxWidth()
						.height(34.dp)
				) {
					Text(
						text = "恢复默认样式",
						maxLines = 1,
						softWrap = false,
						overflow = TextOverflow.Ellipsis
					)
				}
			}
		}
	}
}

@Composable
private fun PlayerLyricsLivePreviewBox(
	fontSizeSp: Float,
	lineSpacingDp: Float,
	activeColorHex: String,
	inactiveAlpha: Float,
	textAlign: String,
	lyricsBlur: Boolean,
	lyricsBrightInactive: Boolean,
	modifier: Modifier = Modifier
) {
	val targetActiveColor = remember(activeColorHex) {
		parseLyricsHexColor(activeColorHex) ?: Color.White
	}
	val animatedActiveColor by animateColorAsState(
		targetValue = targetActiveColor,
		animationSpec = tween(180),
		label = "PlayerLyricsPreviewActiveColor"
	)
	val clampedAlpha = inactiveAlpha.coerceIn(0.2f, 0.85f)
	val resolvedInactiveAlpha = if (lyricsBrightInactive) {
		maxOf(clampedAlpha, 0.85f)
	} else {
		clampedAlpha
	}
	val animatedInactiveAlpha by animateFloatAsState(
		targetValue = resolvedInactiveAlpha,
		animationSpec = tween(140),
		label = "PlayerLyricsPreviewInactiveAlpha"
	)
	val inactiveColor = if (lyricsBrightInactive) {
		animatedActiveColor.copy(alpha = animatedInactiveAlpha)
	} else {
		Color.White.copy(alpha = animatedInactiveAlpha)
	}

	val isCenter = textAlign == "center"
	val scaledActiveFontSize = (fontSizeSp.coerceIn(18f, 40f) * 0.55f).sp
	val scaledInactiveFontSize = (fontSizeSp.coerceIn(18f, 40f) * 0.44f).sp
	val scaledSpacing = (lineSpacingDp.coerceIn(4f, 32f) * 0.35f).dp
	val isDarkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
	val stageBaseColor = if (isDarkTheme) {
		MaterialTheme.colorScheme.surfaceContainerHigh
	} else {
		Color(0xFF171A23)
	}
	val blurBackdropAlpha by animateFloatAsState(
		targetValue = if (lyricsBlur) 0.14f else 0.04f,
		animationSpec = tween(220),
		label = "PlayerLyricsPreviewBlurTint"
	)

	Surface(
		shape = RoundedCornerShape(12.dp),
		color = stageBaseColor,
		border = BorderStroke(
			width = MeloHairlineWidth,
			color = if (lyricsBlur) {
				MaterialTheme.colorScheme.primary.copy(alpha = 0.32f)
			} else {
				MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
			}
		),
		modifier = modifier
			.fillMaxWidth()
			.heightIn(min = 82.dp)
	) {
		Box(
			modifier = Modifier
				.fillMaxWidth()
				.background(
					Brush.verticalGradient(
						colors = listOf(
							animatedActiveColor.copy(alpha = blurBackdropAlpha),
							Color.Transparent
						)
					)
				)
				.padding(horizontal = 14.dp, vertical = 10.dp),
			contentAlignment = Alignment.CenterStart
		) {
			Column(
				modifier = Modifier.fillMaxWidth(),
				horizontalAlignment = if (isCenter) Alignment.CenterHorizontally else Alignment.Start,
				verticalArrangement = Arrangement.spacedBy(scaledSpacing, Alignment.CenterVertically)
			) {
				Text(
					text = "正在高亮显示当前歌词",
					fontSize = scaledActiveFontSize,
					lineHeight = (scaledActiveFontSize.value * 1.2f).sp,
					fontWeight = FontWeight.Bold,
					color = animatedActiveColor,
					textAlign = if (isCenter) TextAlign.Center else TextAlign.Start,
					maxLines = 1,
					softWrap = false,
					overflow = TextOverflow.Ellipsis,
					modifier = Modifier.fillMaxWidth()
				)
				Text(
					text = "非高亮歌词预览效果",
					fontSize = scaledInactiveFontSize,
					lineHeight = (scaledInactiveFontSize.value * 1.2f).sp,
					fontWeight = FontWeight.SemiBold,
					color = inactiveColor,
					textAlign = if (isCenter) TextAlign.Center else TextAlign.Start,
					maxLines = 1,
					softWrap = false,
					overflow = TextOverflow.Ellipsis,
					modifier = Modifier
						.fillMaxWidth()
						.then(
							if (lyricsBlur) {
								Modifier.blur(1.2.dp)
							} else {
								Modifier
							}
						)
				)
			}
		}
	}
}

@Composable
private fun DesktopLyricsSettingsCard(
	preferenceManager: PreferenceManager,
	hasOverlayPermission: Boolean,
	onToggleEnabled: (Boolean) -> Unit
) {
	val desktopActive = preferenceManager.desktopLyricsEnabled && hasOverlayPermission
	val fontSizeSp = preferenceManager.desktopLyricsFontSizeSp.coerceIn(12f, 32f)
	val subtitle = when {
		!hasOverlayPermission -> "需先授权悬浮窗权限"
		desktopActive -> if (preferenceManager.desktopLyricsLocked) {
			"已开启 · ${fontSizeSp.roundToInt()} sp · 已锁定"
		} else {
			"已开启 · ${fontSizeSp.roundToInt()} sp"
		}
		else -> "悬浮窗独立显示，支持拖拽与锁定"
	}

	Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
		MeloSectionLabel(title = "桌面悬浮歌词")
		MeloGroupedCard {
			SettingsToggleRow(
				title = "开启桌面悬浮歌词",
				subtitle = subtitle,
				checked = desktopActive,
				onCheckedChange = onToggleEnabled
			)
			AnimatedVisibility(
				visible = desktopActive,
				enter = fadeIn(tween(180)) + expandVertically(tween(220)),
				exit = fadeOut(tween(150)) + shrinkVertically(tween(200))
			) {
				Column(modifier = Modifier.fillMaxWidth()) {
					MeloHairlineDivider(startIndent = 16.dp)
					Column(
						modifier = Modifier
							.fillMaxWidth()
							.padding(horizontal = 14.dp, vertical = 10.dp),
						verticalArrangement = Arrangement.spacedBy(8.dp)
					) {
						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.SpaceBetween,
							verticalAlignment = Alignment.CenterVertically
						) {
							Column(
								modifier = Modifier.weight(1f),
								verticalArrangement = Arrangement.spacedBy(1.dp)
							) {
								Text(
									text = "锁定悬浮窗",
									style = MaterialTheme.typography.bodyMedium,
									fontWeight = FontWeight.Medium,
									color = MaterialTheme.colorScheme.onSurface
								)
								Text(
									text = "开启后触摸穿透，避免误触拖动",
									style = MaterialTheme.typography.labelSmall,
									color = MaterialTheme.colorScheme.onSurfaceVariant
								)
							}
							Spacer(Modifier.width(8.dp))
							StatusBarToggleChip(
								label = "锁定穿透",
								checked = preferenceManager.desktopLyricsLocked,
								onClick = {
									preferenceManager.desktopLyricsLocked =
										!preferenceManager.desktopLyricsLocked
								}
							)
						}

						CompactLabeledSliderRow(
							title = "悬浮歌词字号",
							valueText = "${fontSizeSp.roundToInt()} sp",
							value = fontSizeSp,
							valueRange = 12f..32f,
							onValueChange = {
								preferenceManager.desktopLyricsFontSizeSp = it.coerceIn(12f, 32f)
							}
						)

						val bgAlpha = preferenceManager.desktopLyricsBgAlpha.coerceIn(0f, 0.9f)
						CompactLabeledSliderRow(
							title = "悬浮窗背景不透明度",
							valueText = "${(bgAlpha * 100f).roundToInt()}%",
							value = bgAlpha,
							valueRange = 0f..0.9f,
							onValueChange = {
								preferenceManager.desktopLyricsBgAlpha = it.coerceIn(0f, 0.9f)
							}
						)

						val currentColorHex = preferenceManager.desktopLyricsColorHex
							.trim()
							.uppercase()
							.ifBlank { "#FFFFFF" }
						Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
							Row(
								modifier = Modifier.fillMaxWidth(),
								horizontalArrangement = Arrangement.SpaceBetween,
								verticalAlignment = Alignment.CenterVertically
							) {
								Text(
									text = "悬浮歌词颜色",
									style = MaterialTheme.typography.bodyMedium,
									fontWeight = FontWeight.Medium,
									color = MaterialTheme.colorScheme.onSurface
								)
								Text(
									text = currentColorHex,
									style = MaterialTheme.typography.labelMedium.tabularNums(),
									fontWeight = FontWeight.SemiBold,
									color = MaterialTheme.colorScheme.primary
								)
							}
							LyricsColorSwatchRow(
								presets = DesktopLyricsColorPresets,
								selectedHex = currentColorHex,
								onSelect = { hex -> preferenceManager.desktopLyricsColorHex = hex }
							)
						}

						OutlinedButton(
							onClick = { preferenceManager.desktopLyricsYFraction = 0.15f },
							shape = RoundedCornerShape(10.dp),
							contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
							modifier = Modifier
								.fillMaxWidth()
								.height(34.dp)
						) {
							Text(
								text = "重置悬浮窗位置",
								maxLines = 1,
								softWrap = false,
								overflow = TextOverflow.Ellipsis
							)
						}
					}
				}
			}
		}
	}
}

@Composable
private fun StatusBarLyricsSettingsCard(
	preferenceManager: PreferenceManager,
	hasOverlayPermission: Boolean,
	hasHyperOsConflict: Boolean,
	onToggleEnabled: (Boolean) -> Unit,
	onSwitchToOverlay: () -> Unit,
	onSwitchToFlyme: () -> Unit,
	onRequestOverlayPermission: () -> Unit
) {
	val enabled = preferenceManager.statusBarLyricsEnabled
	val mode = preferenceManager.statusBarLyricsMode
	val anchor = preferenceManager.statusBarLyricsAnchor
	val subtitle = when {
		!enabled -> "通用悬浮显示，兼容澎湃OS 超级岛"
		mode == StatusBarLyricsMode.Flyme -> "魅族协议 · 系统状态栏接管"
		!hasOverlayPermission -> "需先授权悬浮窗权限"
		else -> "悬浮状态栏 · ${statusBarAnchorLabel(anchor)}"
	}

	Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
		MeloSectionLabel(title = "状态栏歌词")
		MeloGroupedCard {
			SettingsToggleRow(
				title = "开启状态栏歌词",
				subtitle = subtitle,
				checked = enabled,
				onCheckedChange = onToggleEnabled
			)

			AnimatedVisibility(
				visible = enabled,
				enter = fadeIn(tween(180)) + expandVertically(tween(220)),
				exit = fadeOut(tween(150)) + shrinkVertically(tween(200))
			) {
				Column(modifier = Modifier.fillMaxWidth()) {
					MeloHairlineDivider(startIndent = 16.dp)

					// 展开区：紧凑内边距 + 常驻实现方式 + 模式分区内容
					Column(
						modifier = Modifier
							.fillMaxWidth()
							.padding(horizontal = 14.dp, vertical = 10.dp),
						verticalArrangement = Arrangement.spacedBy(10.dp)
					) {
						CompactInlineChoiceRow(
							label = "实现方式",
							options = listOf(
								StatusBarLyricsMode.Overlay.name to "悬浮状态栏",
								StatusBarLyricsMode.Flyme.name to "魅族协议"
							),
							selectedKey = mode.name,
							onSelect = { selected ->
								if (selected == StatusBarLyricsMode.Overlay.name) {
									onSwitchToOverlay()
								} else {
									onSwitchToFlyme()
								}
							}
						)

						if (mode == StatusBarLyricsMode.Overlay && !hasOverlayPermission) {
							Surface(
								shape = RoundedCornerShape(12.dp),
								color = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
								border = BorderStroke(
									width = MeloHairlineWidth,
									color = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
								),
								modifier = Modifier.fillMaxWidth()
							) {
								Column(
									modifier = Modifier
										.fillMaxWidth()
										.padding(10.dp),
									verticalArrangement = Arrangement.spacedBy(6.dp)
								) {
									Text(
										text = "需先授权悬浮窗权限",
										style = MaterialTheme.typography.labelMedium,
										fontWeight = FontWeight.SemiBold,
										color = MaterialTheme.colorScheme.primary
									)
									Text(
										text = "悬浮状态栏需要「显示在其他应用上层」权限，授权后即可在状态栏空位或下方显示歌词。",
										style = MaterialTheme.typography.bodySmall,
										color = MaterialTheme.colorScheme.onSurfaceVariant
									)
									FilledTonalButton(
										onClick = onRequestOverlayPermission,
										shape = RoundedCornerShape(10.dp),
										contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
										modifier = Modifier.height(34.dp)
									) {
										Text("去授权悬浮窗")
									}
								}
							}
						}

						if (mode == StatusBarLyricsMode.Flyme && hasHyperOsConflict) {
							Surface(
								shape = RoundedCornerShape(12.dp),
								color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.42f),
								border = BorderStroke(
									width = MeloHairlineWidth,
									color = MaterialTheme.colorScheme.error.copy(alpha = 0.30f)
								),
								modifier = Modifier.fillMaxWidth()
							) {
								Column(
									modifier = Modifier
										.fillMaxWidth()
										.padding(10.dp),
									verticalArrangement = Arrangement.spacedBy(6.dp)
								) {
									Text(
										text = "澎湃OS 超级岛兼容性提示",
										style = MaterialTheme.typography.labelMedium,
										fontWeight = FontWeight.SemiBold,
										color = MaterialTheme.colorScheme.error
									)
									Text(
										text = "澎湃OS 超级岛设备上开启魅族协议可能被系统状态栏歌词关掉超级岛与通知栏播控卡片，建议改用悬浮状态栏。",
										style = MaterialTheme.typography.bodySmall,
										color = MaterialTheme.colorScheme.onSurface
									)
									FilledTonalButton(
										onClick = onSwitchToOverlay,
										shape = RoundedCornerShape(10.dp),
										contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
										modifier = Modifier.height(34.dp)
									) {
										Text("切换为悬浮状态栏")
									}
								}
							}
						}

						AnimatedVisibility(
							visible = mode == StatusBarLyricsMode.Overlay,
							enter = fadeIn(tween(180)) + expandVertically(tween(220)),
							exit = fadeOut(tween(150)) + shrinkVertically(tween(200))
						) {
							StatusBarLyricsOverlayCustomization(preferenceManager = preferenceManager)
						}

						AnimatedVisibility(
							visible = mode == StatusBarLyricsMode.Flyme,
							enter = fadeIn(tween(180)) + expandVertically(tween(220)),
							exit = fadeOut(tween(150)) + shrinkVertically(tween(200))
						) {
							Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
								MeloHairlineDivider()
								SettingsLyricsOffsetControl(
									title = "状态栏时间偏移",
									offsetMs = preferenceManager.statusBarLyricsOffsetMs,
									onOffsetChange = { preferenceManager.statusBarLyricsOffsetMs = it },
									showSteppers = true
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
private fun StatusBarLyricsOverlayCustomization(
	preferenceManager: PreferenceManager
) {
	val anchor = preferenceManager.statusBarLyricsAnchor
	val defaultOffsetYDp = 2
	var activeTab by rememberSaveable { mutableIntStateOf(0) }

	Column(
		modifier = Modifier.fillMaxWidth(),
		verticalArrangement = Arrangement.spacedBy(10.dp)
	) {
		StatusBarCompactSegmentTabs(
			selectedIndex = activeTab,
			labels = listOf("位置", "外观", "行为"),
			onSelect = { activeTab = it }
		)

		when (activeTab) {
			0 -> {
				Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
					CompactInlineChoiceRow(
						label = "位置预设",
						options = StatusBarLyricsAnchor.entries.map { entry ->
							entry.name to when (entry) {
								StatusBarLyricsAnchor.StatusBarLeft -> "左侧"
								StatusBarLyricsAnchor.StatusBarRight -> "右侧"
								StatusBarLyricsAnchor.BelowStatusBar -> "下方"
							}
						},
						selectedKey = anchor.name,
						onSelect = { key ->
							preferenceManager.applyStatusBarLyricsAnchorPreset(
								StatusBarLyricsAnchor.valueOf(key)
							)
						}
					)

					CompactSteppedSliderRow(
						title = "水平偏移",
						value = preferenceManager.statusBarLyricsOffsetXDp.coerceIn(-160, 160),
						valueRange = -160..160,
						stepSmall = 10,
						defaultValue = 0,
						onValueChange = { updated ->
							preferenceManager.statusBarLyricsOffsetXDp = updated
							preferenceManager.triggerStatusBarLyricsPreview()
						}
					)

					CompactSteppedSliderRow(
						title = "垂直偏移",
						value = preferenceManager.statusBarLyricsOffsetYDp.coerceIn(-24, 64),
						valueRange = -24..64,
						stepSmall = 2,
						defaultValue = defaultOffsetYDp,
						onValueChange = { updated ->
							preferenceManager.statusBarLyricsOffsetYDp = updated
							preferenceManager.triggerStatusBarLyricsPreview()
						}
					)

					val widthFraction = preferenceManager.statusBarLyricsWidthFraction.coerceIn(0.14f, 0.95f)
					CompactLabeledSliderRow(
						title = "显示宽度",
						valueText = "${(widthFraction * 100f).roundToInt()}%",
						value = widthFraction,
						valueRange = 0.14f..0.95f,
						onValueChange = { raw ->
							val stepped = ((raw * 100f).roundToInt() / 100f).coerceIn(0.14f, 0.95f)
							if (stepped != widthFraction) {
								preferenceManager.statusBarLyricsWidthFraction = stepped
								preferenceManager.triggerStatusBarLyricsPreview()
							}
						}
					)
				}
			}

			1 -> {
				Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
					val fontSizeSp = preferenceManager.statusBarLyricsFontSizeSp.coerceIn(9.0f, 20.0f)
					val fontSizeTenths = (fontSizeSp * 10f).roundToInt()
					CompactLabeledSliderRow(
						title = "歌词字号",
						valueText = "${fontSizeTenths / 10}.${fontSizeTenths % 10} sp",
						value = fontSizeSp,
						valueRange = 9.0f..20.0f,
						onValueChange = { raw ->
							val stepped = ((raw * 2f).roundToInt() / 2f).coerceIn(9.0f, 20.0f)
							if (stepped != fontSizeSp) {
								preferenceManager.statusBarLyricsFontSizeSp = stepped
								preferenceManager.triggerStatusBarLyricsPreview()
							}
						}
					)

					CompactInlineChoiceRow(
						label = "文字对齐",
						options = StatusBarLyricsTextAlign.entries.map { align ->
							align.name to when (align) {
								StatusBarLyricsTextAlign.Start -> "左对齐"
								StatusBarLyricsTextAlign.Center -> "居中"
								StatusBarLyricsTextAlign.End -> "右对齐"
							}
						},
						selectedKey = preferenceManager.statusBarLyricsAlign.name,
						onSelect = { key ->
							preferenceManager.statusBarLyricsAlign =
								StatusBarLyricsTextAlign.valueOf(key)
							preferenceManager.triggerStatusBarLyricsPreview()
						}
					)

					Row(
						modifier = Modifier.fillMaxWidth(),
						verticalAlignment = Alignment.CenterVertically,
						horizontalArrangement = Arrangement.spacedBy(10.dp)
					) {
						Text(
							text = "字体样式",
							style = MaterialTheme.typography.bodyMedium,
							fontWeight = FontWeight.Medium,
							color = MaterialTheme.colorScheme.onSurface,
							maxLines = 1,
							softWrap = false,
							overflow = TextOverflow.Ellipsis
						)
						Row(
							modifier = Modifier.weight(1f),
							horizontalArrangement = Arrangement.spacedBy(6.dp)
						) {
							StatusBarToggleChip(
								label = "加粗",
								checked = preferenceManager.statusBarLyricsBold,
								onClick = {
									preferenceManager.statusBarLyricsBold =
										!preferenceManager.statusBarLyricsBold
									preferenceManager.triggerStatusBarLyricsPreview()
								},
								modifier = Modifier.weight(1f)
							)
							StatusBarToggleChip(
								label = "描边阴影",
								checked = preferenceManager.statusBarLyricsStrokeEnabled,
								onClick = {
									preferenceManager.statusBarLyricsStrokeEnabled =
										!preferenceManager.statusBarLyricsStrokeEnabled
									preferenceManager.triggerStatusBarLyricsPreview()
								},
								modifier = Modifier.weight(1f)
							)
						}
					}

					val bgAlpha = preferenceManager.statusBarLyricsBgAlpha.coerceIn(0f, 0.85f)
					val bgPercent = (bgAlpha * 100f).roundToInt()
					CompactLabeledSliderRow(
						title = "胶囊背景",
						valueText = if (bgPercent == 0) "透明" else "$bgPercent%",
						value = bgAlpha,
						valueRange = 0f..0.85f,
						onValueChange = { raw ->
							val stepped = ((raw * 100f).roundToInt() / 100f).coerceIn(0f, 0.85f)
							if (stepped != bgAlpha) {
								preferenceManager.statusBarLyricsBgAlpha = stepped
								preferenceManager.triggerStatusBarLyricsPreview()
							}
						},
						highlightValue = bgPercent > 0
					)

					val currentColorHex = preferenceManager.statusBarLyricsColorHex
						.trim()
						.uppercase()
						.ifBlank { "#FFFFFF" }
					Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.SpaceBetween,
							verticalAlignment = Alignment.CenterVertically
						) {
							Row(
								horizontalArrangement = Arrangement.spacedBy(8.dp),
								verticalAlignment = Alignment.CenterVertically
							) {
								Text(
									text = "文字颜色",
									style = MaterialTheme.typography.bodyMedium,
									fontWeight = FontWeight.Medium,
									color = MaterialTheme.colorScheme.onSurface
								)
								Text(
									text = if (preferenceManager.statusBarLyricsAutoColor) {
										"自动适配"
									} else {
										currentColorHex
									},
									style = MaterialTheme.typography.labelMedium.tabularNums(),
									fontWeight = FontWeight.SemiBold,
									color = if (preferenceManager.statusBarLyricsAutoColor) {
										MaterialTheme.colorScheme.onSurfaceVariant
									} else {
										MaterialTheme.colorScheme.primary
									}
								)
							}
							StatusBarToggleChip(
								label = "自动深浅",
								checked = preferenceManager.statusBarLyricsAutoColor,
								onClick = {
									preferenceManager.statusBarLyricsAutoColor =
										!preferenceManager.statusBarLyricsAutoColor
									preferenceManager.triggerStatusBarLyricsPreview()
								}
							)
						}
						LyricsColorSwatchRow(
							presets = StatusBarLyricsColorPresets,
							selectedHex = if (preferenceManager.statusBarLyricsAutoColor) {
								null
							} else {
								currentColorHex
							},
							onSelect = { hex ->
								preferenceManager.statusBarLyricsAutoColor = false
								preferenceManager.statusBarLyricsColorHex = hex
								preferenceManager.triggerStatusBarLyricsPreview()
							}
						)
					}
				}
			}

			else -> {
				Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
					Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.spacedBy(6.dp)
						) {
							StatusBarToggleChip(
								label = "超长歌词滚动",
								checked = preferenceManager.statusBarLyricsMarqueeEnabled,
								onClick = {
									preferenceManager.statusBarLyricsMarqueeEnabled =
										!preferenceManager.statusBarLyricsMarqueeEnabled
									preferenceManager.triggerStatusBarLyricsPreview()
								},
								modifier = Modifier.weight(1f)
							)
							StatusBarToggleChip(
								label = "暂停自动隐藏",
								checked = preferenceManager.statusBarLyricsHideWhenPaused,
								onClick = {
									preferenceManager.statusBarLyricsHideWhenPaused =
										!preferenceManager.statusBarLyricsHideWhenPaused
									preferenceManager.triggerStatusBarLyricsPreview()
								},
								modifier = Modifier.weight(1f)
							)
						}
						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.spacedBy(6.dp)
						) {
							StatusBarToggleChip(
								label = "横屏自动隐藏",
								checked = preferenceManager.statusBarLyricsHideInLandscape,
								onClick = {
									preferenceManager.statusBarLyricsHideInLandscape =
										!preferenceManager.statusBarLyricsHideInLandscape
									preferenceManager.triggerStatusBarLyricsPreview()
								},
								modifier = Modifier.weight(1f)
							)
							StatusBarToggleChip(
								label = "无歌词显歌名",
								checked = preferenceManager.statusBarLyricsShowTitleFallback,
								onClick = {
									preferenceManager.statusBarLyricsShowTitleFallback =
										!preferenceManager.statusBarLyricsShowTitleFallback
									preferenceManager.triggerStatusBarLyricsPreview()
								},
								modifier = Modifier.weight(1f)
							)
						}
					}

					AnimatedVisibility(
						visible = preferenceManager.statusBarLyricsMarqueeEnabled,
						enter = fadeIn(tween(160)) + expandVertically(tween(180)),
						exit = fadeOut(tween(140)) + shrinkVertically(tween(160))
					) {
						CompactInlineChoiceRow(
							label = "滚动速度",
							options = StatusBarLyricsMarqueeSpeed.entries.map { speed ->
								speed.name to when (speed) {
									StatusBarLyricsMarqueeSpeed.Slow -> "慢"
									StatusBarLyricsMarqueeSpeed.Normal -> "中"
									StatusBarLyricsMarqueeSpeed.Fast -> "快"
								}
							},
							selectedKey = preferenceManager.statusBarLyricsMarqueeSpeed.name,
							onSelect = { key ->
								preferenceManager.statusBarLyricsMarqueeSpeed =
									StatusBarLyricsMarqueeSpeed.valueOf(key)
								preferenceManager.triggerStatusBarLyricsPreview()
							}
						)
					}

					MeloHairlineDivider()
					SettingsLyricsOffsetControl(
						title = "状态栏时间偏移",
						offsetMs = preferenceManager.statusBarLyricsOffsetMs,
						onOffsetChange = { preferenceManager.statusBarLyricsOffsetMs = it },
						showSteppers = true
					)
				}
			}
		}

		// 常驻底行
		Row(
			modifier = Modifier.fillMaxWidth(),
			horizontalArrangement = Arrangement.spacedBy(8.dp)
		) {
			FilledTonalButton(
				onClick = { preferenceManager.triggerStatusBarLyricsPreview() },
				shape = RoundedCornerShape(10.dp),
				contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
				modifier = Modifier
					.weight(1f)
					.height(34.dp)
			) {
				Text(
					text = "预览效果",
					maxLines = 1,
					softWrap = false,
					overflow = TextOverflow.Ellipsis
				)
			}
			OutlinedButton(
				onClick = { preferenceManager.resetStatusBarLyricsStyle() },
				shape = RoundedCornerShape(10.dp),
				contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
				modifier = Modifier
					.weight(1f)
					.height(34.dp)
			) {
				Text(
					text = "恢复默认样式",
					maxLines = 1,
					softWrap = false,
					overflow = TextOverflow.Ellipsis
				)
			}
		}
	}
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CompactSettingsSlider(
	value: Float,
	onValueChange: (Float) -> Unit,
	valueRange: ClosedFloatingPointRange<Float>,
	modifier: Modifier = Modifier,
	steps: Int = 0,
	enabled: Boolean = true
) {
	val state = remember(steps, valueRange) {
		SliderState(
			value = value,
			steps = steps,
			trackRange = valueRange
		)
	}
	state.value = value
	val fraction = ((value - valueRange.start) / (valueRange.endInclusive - valueRange.start).coerceAtLeast(1e-6f))
		.coerceIn(0f, 1f)
	val activeColor = if (enabled) {
		MaterialTheme.colorScheme.primary
	} else {
		MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
	}
	Slider(
		state = state,
		onValueChange = onValueChange,
		enabled = enabled,
		modifier = modifier
			.fillMaxWidth()
			.height(26.dp),
		thumb = {
			Box(
				modifier = Modifier
					.size(16.dp)
					.clip(CircleShape)
					.background(activeColor)
					.border(2.dp, MaterialTheme.colorScheme.surface, CircleShape)
			)
		},
		track = {
			Box(
				modifier = Modifier
					.fillMaxWidth()
					.height(4.dp)
					.clip(CircleShape)
					.background(MaterialTheme.colorScheme.surfaceContainerHighest)
			) {
				Box(
					modifier = Modifier
						.fillMaxWidth(fraction)
						.fillMaxHeight()
						.background(activeColor, CircleShape)
				)
			}
		}
	)
}

private val ThemeSwatchDefaultCardShape = RoundedCornerShape(14.dp)
private val ThemeSwatchLiquidCardShape = RoundedCornerShape(18.dp)

@Composable
private fun CompactSegmentedPillGroup(
	labels: List<String>,
	selectedIndex: Int,
	onSelect: (Int) -> Unit,
	modifier: Modifier = Modifier,
	textStyle: TextStyle = MaterialTheme.typography.labelSmall
) {
	val isLiquidGlass = LocalMeloLiquidGlass.current
	Surface(
		shape = RoundedCornerShape(10.dp),
		color = if (isLiquidGlass) {
			MaterialTheme.colorScheme.meloLiquidWithinSurface
		} else {
			MaterialTheme.colorScheme.surfaceContainerHigh
		},
		border = if (isLiquidGlass) {
			BorderStroke(0.6.dp, MaterialTheme.colorScheme.meloSubtleBorder)
		} else {
			null
		},
		modifier = modifier
	) {
		Row(
			modifier = Modifier
				.fillMaxWidth()
				.padding(2.dp),
			horizontalArrangement = Arrangement.spacedBy(2.dp)
		) {
			labels.forEachIndexed { index, itemLabel ->
				val selected = index == selectedIndex
				val segInteractionSource = remember(index) { MutableInteractionSource() }
				Box(
					modifier = Modifier
						.weight(1f)
						.meloLiquidPress(segInteractionSource, pressedScale = 1.03f)
						.height(30.dp)
						.clip(RoundedCornerShape(8.dp))
						.background(
							if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
						)
						.clickable(
							interactionSource = segInteractionSource,
							indication = null
						) { onSelect(index) }
						.padding(horizontal = 4.dp),
					contentAlignment = Alignment.Center
				) {
					Text(
						text = itemLabel,
						style = textStyle,
						fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
						color = if (selected) {
							MaterialTheme.colorScheme.onPrimary
						} else {
							MaterialTheme.colorScheme.onSurfaceVariant
						},
						maxLines = 1,
						softWrap = false,
						overflow = TextOverflow.Ellipsis
					)
				}
			}
		}
	}
}

@Composable
private fun StatusBarCompactSegmentTabs(
	selectedIndex: Int,
	labels: List<String>,
	onSelect: (Int) -> Unit,
	modifier: Modifier = Modifier
) {
	CompactSegmentedPillGroup(
		labels = labels,
		selectedIndex = selectedIndex,
		onSelect = onSelect,
		modifier = modifier.fillMaxWidth(),
		textStyle = MaterialTheme.typography.labelMedium
	)
}

@Composable
internal fun CompactInlineChoiceRow(
	label: String,
	options: List<Pair<String, String>>,
	selectedKey: String,
	onSelect: (String) -> Unit,
	modifier: Modifier = Modifier
) {
	val selectedIndex = options.indexOfFirst { it.first == selectedKey }
	Row(
		modifier = modifier.fillMaxWidth(),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(10.dp)
	) {
		Text(
			text = label,
			style = MaterialTheme.typography.bodyMedium,
			fontWeight = FontWeight.Medium,
			color = MaterialTheme.colorScheme.onSurface,
			maxLines = 1,
			softWrap = false,
			overflow = TextOverflow.Ellipsis
		)
		CompactSegmentedPillGroup(
			labels = options.map { it.second },
			selectedIndex = selectedIndex,
			onSelect = { index ->
				options.getOrNull(index)?.let { onSelect(it.first) }
			},
			modifier = Modifier.weight(1f)
		)
	}
}

@Composable
private fun CompactStepButton(
	label: String,
	onClick: () -> Unit,
	modifier: Modifier = Modifier,
	highlighted: Boolean = false,
	enabled: Boolean = true
) {
	val isLiquidGlass = LocalMeloLiquidGlass.current
	val shape = RoundedCornerShape(7.dp)
	Box(
		modifier = modifier
			.height(26.dp)
			.clip(shape)
			.background(
				when {
					highlighted -> MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
					isLiquidGlass -> MaterialTheme.colorScheme.meloLiquidWithinSurface
					else -> MaterialTheme.colorScheme.surfaceContainerHigh
				}
			)
			.border(
				width = MeloHairlineWidth,
				color = when {
					highlighted -> MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
					isLiquidGlass -> MaterialTheme.colorScheme.meloSubtleBorder
					else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.30f)
				},
				shape = shape
			)
			.clickable(enabled = enabled, onClick = onClick)
			.padding(horizontal = 4.dp),
		contentAlignment = Alignment.Center
	) {
		Text(
			text = label,
			style = MaterialTheme.typography.labelSmall.tabularNums(),
			fontWeight = FontWeight.Medium,
			color = when {
				!enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
				highlighted -> MaterialTheme.colorScheme.primary
				else -> MaterialTheme.colorScheme.onSurfaceVariant
			},
			maxLines = 1,
			softWrap = false,
			overflow = TextOverflow.Clip
		)
	}
}

@Composable
private fun CompactSteppedSliderRow(
	title: String,
	value: Int,
	valueRange: IntRange,
	stepSmall: Int,
	defaultValue: Int,
	onValueChange: (Int) -> Unit,
	modifier: Modifier = Modifier
) {
	val valueLabel = when {
		value > 0 -> "+$value dp"
		value < 0 -> "$value dp"
		else -> "0 dp"
	}
	val isModified = value != defaultValue
	Column(
		modifier = modifier.fillMaxWidth(),
		verticalArrangement = Arrangement.spacedBy(2.dp)
	) {
		Row(
			modifier = Modifier.fillMaxWidth(),
			horizontalArrangement = Arrangement.SpaceBetween,
			verticalAlignment = Alignment.CenterVertically
		) {
			Text(
				text = title,
				style = MaterialTheme.typography.bodyMedium,
				fontWeight = FontWeight.Medium,
				color = MaterialTheme.colorScheme.onSurface,
				maxLines = 1,
				overflow = TextOverflow.Ellipsis
			)
			Row(
				horizontalArrangement = Arrangement.spacedBy(4.dp),
				verticalAlignment = Alignment.CenterVertically
			) {
				CompactStepButton(
					label = "-$stepSmall",
					onClick = {
						onValueChange((value - stepSmall).coerceIn(valueRange.first, valueRange.last))
					},
					enabled = value > valueRange.first,
					modifier = Modifier.widthIn(min = 38.dp)
				)
				Box(
					modifier = Modifier
						.height(26.dp)
						.clip(RoundedCornerShape(7.dp))
						.background(
							if (isModified) {
								MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
							} else {
								Color.Transparent
							}
						)
						.clickable(enabled = isModified) { onValueChange(defaultValue) }
						.padding(horizontal = 6.dp),
					contentAlignment = Alignment.Center
				) {
					Text(
						text = valueLabel,
						style = MaterialTheme.typography.labelMedium.tabularNums(),
						fontWeight = FontWeight.SemiBold,
						color = if (isModified) {
							MaterialTheme.colorScheme.primary
						} else {
							MaterialTheme.colorScheme.onSurfaceVariant
						},
						maxLines = 1,
						softWrap = false
					)
				}
				CompactStepButton(
					label = "+$stepSmall",
					onClick = {
						onValueChange((value + stepSmall).coerceIn(valueRange.first, valueRange.last))
					},
					enabled = value < valueRange.last,
					modifier = Modifier.widthIn(min = 38.dp)
				)
			}
		}
		CompactSettingsSlider(
			value = value.toFloat(),
			onValueChange = { raw ->
				val rounded = raw.roundToInt().coerceIn(valueRange.first, valueRange.last)
				if (rounded != value) {
					onValueChange(rounded)
				}
			},
			valueRange = valueRange.first.toFloat()..valueRange.last.toFloat()
		)
	}
}

@Composable
internal fun CompactLabeledSliderRow(
	title: String,
	valueText: String,
	value: Float,
	valueRange: ClosedFloatingPointRange<Float>,
	onValueChange: (Float) -> Unit,
	highlightValue: Boolean = true,
	steps: Int = 0,
	modifier: Modifier = Modifier
) {
	Column(
		modifier = modifier.fillMaxWidth(),
		verticalArrangement = Arrangement.spacedBy(2.dp)
	) {
		SettingsSliderHeader(
			title = title,
			valueText = valueText,
			highlightValue = highlightValue
		)
		CompactSettingsSlider(
			value = value,
			onValueChange = onValueChange,
			valueRange = valueRange,
			steps = steps
		)
	}
}

@Composable
private fun SettingsSliderHeader(
	title: String,
	valueText: String,
	highlightValue: Boolean = true
) {
	Row(
		modifier = Modifier.fillMaxWidth(),
		horizontalArrangement = Arrangement.SpaceBetween,
		verticalAlignment = Alignment.CenterVertically
	) {
		Text(
			text = title,
			style = MaterialTheme.typography.bodyMedium,
			fontWeight = FontWeight.Medium,
			color = MaterialTheme.colorScheme.onSurface
		)
		Text(
			text = valueText,
			style = MaterialTheme.typography.labelMedium.tabularNums(),
			fontWeight = FontWeight.SemiBold,
			color = if (highlightValue) {
				MaterialTheme.colorScheme.primary
			} else {
				MaterialTheme.colorScheme.onSurfaceVariant
			}
		)
	}
}

@Composable
internal fun StatusBarToggleChip(
	label: String,
	checked: Boolean,
	onClick: () -> Unit,
	modifier: Modifier = Modifier
) {
	Surface(
		onClick = onClick,
		shape = RoundedCornerShape(10.dp),
		color = if (checked) {
			MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
		} else {
			MaterialTheme.colorScheme.surfaceContainerHigh
		},
		border = BorderStroke(
			width = MeloHairlineWidth,
			color = if (checked) {
				MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
			} else {
				MaterialTheme.colorScheme.outline.copy(alpha = 0.30f)
			}
		),
		modifier = modifier
	) {
		Row(
			modifier = Modifier
				.heightIn(min = 32.dp)
				.padding(horizontal = 8.dp, vertical = 7.dp),
			horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
			verticalAlignment = Alignment.CenterVertically
		) {
			if (checked) {
				Icon(
					imageVector = Icons.Outlined.Check,
					contentDescription = null,
					tint = MaterialTheme.colorScheme.primary,
					modifier = Modifier.size(14.dp)
				)
			}
			Text(
				text = label,
				style = MaterialTheme.typography.labelSmall,
				fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
				color = if (checked) {
					MaterialTheme.colorScheme.primary
				} else {
					MaterialTheme.colorScheme.onSurfaceVariant
				},
				maxLines = 1,
				softWrap = false,
				overflow = TextOverflow.Ellipsis
			)
		}
	}
}

@Composable
internal fun LyricsColorSwatchRow(
	presets: List<Pair<String, Color>>,
	selectedHex: String?,
	onSelect: (String) -> Unit,
	modifier: Modifier = Modifier
) {
	Row(
		modifier = modifier.fillMaxWidth(),
		horizontalArrangement = Arrangement.spacedBy(8.dp),
		verticalAlignment = Alignment.CenterVertically
	) {
		presets.forEach { (hex, swatchColor) ->
			val selected = selectedHex != null && selectedHex.equals(hex, ignoreCase = true)
			Surface(
				onClick = { onSelect(hex) },
				shape = CircleShape,
				color = swatchColor,
				border = BorderStroke(
					width = if (selected) 2.5.dp else 1.dp,
					color = if (selected) {
						MaterialTheme.colorScheme.primary
					} else {
						MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
					}
				),
				modifier = Modifier.size(26.dp)
			) {
				if (selected) {
					Box(contentAlignment = Alignment.Center) {
						Icon(
							imageVector = Icons.Outlined.Check,
							contentDescription = "已选中",
							tint = if (swatchColor.luminance() > 0.5f) {
								Color(0xFF18181B)
							} else {
								Color.White
							},
							modifier = Modifier.size(14.dp)
						)
					}
				}
			}
		}
	}
}

@Composable
internal fun SettingsLyricsOffsetControl(
	title: String,
	offsetMs: Int,
	onOffsetChange: (Int) -> Unit,
	modifier: Modifier = Modifier,
	showSteppers: Boolean = true
) {
	val clampedOffset = offsetMs.coerceIn(SettingsLyricsOffsetMinMs, SettingsLyricsOffsetMaxMs)

	Column(
		modifier = modifier.fillMaxWidth(),
		verticalArrangement = Arrangement.spacedBy(4.dp)
	) {
		SettingsSliderHeader(
			title = title,
			valueText = SettingsFormatOffsetLabel(offsetMs),
			highlightValue = offsetMs != 0
		)

		CompactSettingsSlider(
			value = clampedOffset.toFloat(),
			onValueChange = { raw ->
				val stepped = ((raw / SettingsLyricsOffsetStepMs.toFloat()).roundToInt() * SettingsLyricsOffsetStepMs)
					.coerceIn(SettingsLyricsOffsetMinMs, SettingsLyricsOffsetMaxMs)
				if (stepped != offsetMs) {
					onOffsetChange(stepped)
				}
			},
			valueRange = SettingsLyricsOffsetMinMs.toFloat()..SettingsLyricsOffsetMaxMs.toFloat(),
			steps = SettingsLyricsOffsetSliderSteps
		)

		if (showSteppers) {
			Row(
				modifier = Modifier.fillMaxWidth(),
				horizontalArrangement = Arrangement.spacedBy(4.dp)
			) {
				CompactStepButton(
					label = "-500",
					onClick = {
						onOffsetChange((offsetMs - 500).coerceIn(SettingsLyricsOffsetMinMs, SettingsLyricsOffsetMaxMs))
					},
					modifier = Modifier.weight(1f)
				)
				CompactStepButton(
					label = "-100",
					onClick = {
						onOffsetChange((offsetMs - 100).coerceIn(SettingsLyricsOffsetMinMs, SettingsLyricsOffsetMaxMs))
					},
					modifier = Modifier.weight(1f)
				)
				CompactStepButton(
					label = "重置",
					highlighted = offsetMs != 0,
					onClick = { onOffsetChange(0) },
					modifier = Modifier.weight(0.95f)
				)
				CompactStepButton(
					label = "+100",
					onClick = {
						onOffsetChange((offsetMs + 100).coerceIn(SettingsLyricsOffsetMinMs, SettingsLyricsOffsetMaxMs))
					},
					modifier = Modifier.weight(1f)
				)
				CompactStepButton(
					label = "+500",
					onClick = {
						onOffsetChange((offsetMs + 500).coerceIn(SettingsLyricsOffsetMinMs, SettingsLyricsOffsetMaxMs))
					},
					modifier = Modifier.weight(1f)
				)
			}
		}
	}
}

// =============================================================================
// 6. 主题与外观面板（MeloThemeAppearanceSheet 内容）
// =============================================================================

@Composable
internal fun SettingsThemeAppearancePanel(
	modifier: Modifier = Modifier,
	nestedInSheet: Boolean = false
) {
	val meloSettingsStore = koinInject<MeloSettingsStore>()
	val preferenceManager = koinInject<PreferenceManager>()
	val studioPreset by meloSettingsStore.studioThemePreset.collectAsStateWithLifecycle()
	val liquidOpacity by meloSettingsStore.liquidGlassOpacity.collectAsStateWithLifecycle()

	LazyColumn(
		modifier = modifier.background(MaterialTheme.colorScheme.meloScreenCanvasColor),
		contentPadding = PaddingValues(
			start = 16.dp,
			end = 16.dp,
			top = 8.dp,
			bottom = panelBottomPadding(nestedInSheet)
		),
		verticalArrangement = Arrangement.spacedBy(18.dp)
	) {
		item(key = "theme-presets-dark") {
			ThemePresetGridSection(
				title = "深色主题（${MeloStudioPresets.darkPresets.size}）",
				descriptors = MeloStudioPresets.darkPresets,
				selectedPreset = studioPreset,
				onSelect = meloSettingsStore::setStudioThemePreset
			)
		}

		item(key = "theme-presets-light") {
			ThemePresetGridSection(
				title = "浅色主题（${MeloStudioPresets.lightPresets.size}）",
				descriptors = MeloStudioPresets.lightPresets,
				selectedPreset = studioPreset,
				onSelect = meloSettingsStore::setStudioThemePreset
			)
		}

		item(key = "theme-presets-dynamic") {
			ThemePresetGridSection(
				title = "动态自适应（${MeloStudioPresets.dynamicPresets.size}）",
				descriptors = MeloStudioPresets.dynamicPresets,
				selectedPreset = studioPreset,
				onSelect = meloSettingsStore::setStudioThemePreset
			)
		}

		if (MeloStudioPresets.isLiquidGlassPreset(studioPreset)) {
			item(key = "theme-liquid-glass-opacity") {
				val percentText = "${(liquidOpacity * 100f).roundToInt()}%"
				Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
					MeloSectionLabel(
						title = "液态玻璃透明度",
						trailing = {
							Text(
								text = percentText,
								style = MaterialTheme.typography.labelMedium.tabularNums(),
								fontWeight = FontWeight.SemiBold,
								color = MaterialTheme.colorScheme.primary
							)
						}
					)
					MeloGroupedCard {
						Column(
							modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
							verticalArrangement = Arrangement.spacedBy(10.dp)
						) {
							Row(
								modifier = Modifier.fillMaxWidth(),
								horizontalArrangement = Arrangement.SpaceBetween,
								verticalAlignment = Alignment.CenterVertically
							) {
								Text(
									text = "玻璃透明度",
									style = MaterialTheme.typography.bodyMedium,
									fontWeight = FontWeight.Medium
								)
								Text(
									text = percentText,
									style = MaterialTheme.typography.labelLarge.tabularNums(),
									fontWeight = FontWeight.SemiBold,
									color = MaterialTheme.colorScheme.primary
								)
							}
							Slider(
								value = liquidOpacity,
								onValueChange = meloSettingsStore::setLiquidGlassOpacity,
								valueRange = MeloSettingsStore.MIN_LIQUID_GLASS_OPACITY..MeloSettingsStore.MAX_LIQUID_GLASS_OPACITY,
								colors = SliderDefaults.colors(
									thumbColor = MaterialTheme.colorScheme.primary,
									activeTrackColor = MaterialTheme.colorScheme.primary
								)
							)
							Row(
								modifier = Modifier.fillMaxWidth(),
								horizontalArrangement = Arrangement.SpaceBetween
							) {
								Text(
									text = "更通透",
									style = MaterialTheme.typography.labelSmall,
									color = MaterialTheme.colorScheme.onSurfaceVariant
								)
								Text(
									text = "更实体",
									style = MaterialTheme.typography.labelSmall,
									color = MaterialTheme.colorScheme.onSurfaceVariant
								)
							}
							Row(
								modifier = Modifier.fillMaxWidth(),
								horizontalArrangement = Arrangement.spacedBy(6.dp)
							) {
								listOf(
									0.50f to "轻透 50%",
									0.70f to "标准 70%",
									0.86f to "凝实 86%"
								).forEach { (presetValue, presetLabel) ->
									SettingsChoicePill(
										label = presetLabel,
										selected = kotlin.math.abs(liquidOpacity - presetValue) < 0.015f,
										onClick = { meloSettingsStore.setLiquidGlassOpacity(presetValue) },
										modifier = Modifier.weight(1f)
									)
								}
							}
						}
					}
				}
			}
		}

		item(key = "theme-mode-amoled") {
			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				MeloSectionLabel(title = "深浅色与纯黑")
				MeloGroupedCard {
					Column(
						modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
						verticalArrangement = Arrangement.spacedBy(10.dp)
					) {
						Text(
							text = "色彩极性",
							style = MaterialTheme.typography.bodyMedium,
							fontWeight = FontWeight.Medium
						)
						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.spacedBy(6.dp)
						) {
							listOf(
								ThemeMode.System to "跟随系统",
								ThemeMode.Dark to "深色",
								ThemeMode.Light to "浅色"
							).forEach { (mode, label) ->
								SettingsChoicePill(
									label = label,
									selected = preferenceManager.themeMode == mode,
									onClick = { preferenceManager.themeMode = mode },
									modifier = Modifier.weight(1f)
								)
							}
						}
						if (studioPreset != MeloStudioPresets.DYNAMIC) {
							Text(
								text = if (MeloStudioPresets.isLightPreset(studioPreset)) {
									"当前使用浅色预设；「色彩极性」与「AMOLED 纯黑背景」仅在深色预设或「动态壁纸色」下生效。"
								} else {
									"当前使用深色预设，可开启下方「AMOLED 纯黑背景」转为纯黑底色；「色彩极性」仅在「动态壁纸色」下生效。"
								},
								style = MaterialTheme.typography.bodySmall,
								color = MaterialTheme.colorScheme.onSurfaceVariant
							)
						}
					}

					MeloHairlineDivider(startIndent = 16.dp)

					SettingsToggleRow(
						title = "AMOLED 纯黑背景",
						subtitle = "深色模式下使用纯粹 #000000 底色以节省屏幕功耗",
						checked = preferenceManager.amoled,
						onCheckedChange = { preferenceManager.amoled = it }
					)
				}
			}
		}

		item(key = "theme-cover-shape") {
			val currentShape = preferenceManager.coverArtShape
			val previewShape = when (currentShape) {
				CoverArtShape.Square -> RoundedCornerShape(0.dp)
				CoverArtShape.Soft -> RoundedCornerShape(8.dp)
				CoverArtShape.Curved -> RoundedCornerShape(14.dp)
				CoverArtShape.Circle -> CircleShape
			}

			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				MeloSectionLabel(title = "封面圆角形状")
				MeloGroupedCard {
					Column(
						modifier = Modifier.padding(16.dp),
						verticalArrangement = Arrangement.spacedBy(12.dp)
					) {
						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.SpaceBetween,
							verticalAlignment = Alignment.CenterVertically
						) {
							Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
								Text(
									text = "专辑与歌单封面圆角",
									style = MaterialTheme.typography.bodyMedium,
									fontWeight = FontWeight.Medium
								)
								Text(
									text = "当前：${SettingsCoverShapeLabel(currentShape)}",
									style = MaterialTheme.typography.bodySmall,
									color = MaterialTheme.colorScheme.onSurfaceVariant
								)
							}
							Box(
								modifier = Modifier
									.size(36.dp)
									.clip(previewShape)
									.background(MaterialTheme.colorScheme.primaryContainer)
									.border(
										width = MeloHairlineWidth,
										color = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
										shape = previewShape
									),
								contentAlignment = Alignment.Center
							) {
								Box(
									modifier = Modifier
										.size(12.dp)
										.clip(CircleShape)
										.background(MaterialTheme.colorScheme.primary)
								)
							}
						}

						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.spacedBy(6.dp)
						) {
							CoverArtShape.entries.forEach { shape ->
								SettingsChoicePill(
									label = SettingsCoverShapeLabel(shape),
									selected = currentShape == shape,
									onClick = { preferenceManager.coverArtShape = shape },
									modifier = Modifier.weight(1f)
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
private fun ThemePresetGridSection(
	title: String,
	descriptors: List<MeloStudioPresets.Descriptor>,
	selectedPreset: String,
	onSelect: (String) -> Unit
) {
	Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
		MeloSectionLabel(title = title)
		Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
			descriptors.chunked(2).forEach { rowPresets ->
				Row(
					modifier = Modifier.fillMaxWidth(),
					horizontalArrangement = Arrangement.spacedBy(10.dp)
				) {
					rowPresets.forEach { descriptor ->
						ThemePresetSwatchCard(
							descriptor = descriptor,
							selected = selectedPreset == descriptor.id,
							onClick = { onSelect(descriptor.id) },
							modifier = Modifier.weight(1f)
						)
					}
					if (rowPresets.size == 1) {
						Spacer(modifier = Modifier.weight(1f))
					}
				}
			}
		}
	}
}

@Composable
private fun ThemePresetSwatchCard(
	descriptor: MeloStudioPresets.Descriptor,
	selected: Boolean,
	onClick: () -> Unit,
	modifier: Modifier = Modifier
) {
	val isLiquidGlassTheme = LocalMeloLiquidGlass.current
	val isThemeDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
	val isLiquidDescriptor = MeloStudioPresets.isLiquidGlassPreset(descriptor.id)
	val swatchShape = RoundedCornerShape(8.dp)
	val swatchBgBrush = remember(descriptor.id, isLiquidDescriptor) {
		if (isLiquidDescriptor) {
			Brush.linearGradient(
				colors = listOf(
					descriptor.previewBackground,
					descriptor.previewAccent.copy(alpha = if (descriptor.isDark) 0.28f else 0.20f),
					descriptor.previewBackground
				)
			)
		} else {
			null
		}
	}
	val swatchSheenBrush = remember(descriptor.id, isLiquidDescriptor) {
		if (isLiquidDescriptor) {
			Brush.linearGradient(
				0.0f to Color.White.copy(alpha = if (descriptor.isDark) 0.22f else 0.65f),
				0.52f to Color.Transparent,
				1.0f to descriptor.previewAccent.copy(alpha = 0.14f)
			)
		} else {
			null
		}
	}

	val cardInteractionSource = remember(descriptor.id) { MutableInteractionSource() }
	Surface(
		onClick = onClick,
		interactionSource = cardInteractionSource,
		shape = if (isLiquidGlassTheme) ThemeSwatchLiquidCardShape else ThemeSwatchDefaultCardShape,
		color = MaterialTheme.colorScheme.meloCardSurface,
		border = when {
			selected -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
			isLiquidGlassTheme -> meloLiquidCardBorder(isThemeDark)
			else -> BorderStroke(
				width = MeloHairlineWidth,
				color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
			)
		},
		modifier = modifier.meloLiquidPress(cardInteractionSource, pressedScale = 1.022f)
	) {
		Column(
			modifier = Modifier
				.fillMaxWidth()
				.then(
					if (isLiquidGlassTheme) {
						Modifier.background(meloLiquidSheenBrush(isThemeDark))
					} else {
						Modifier
					}
				)
				.padding(12.dp),
			verticalArrangement = Arrangement.spacedBy(10.dp)
		) {
			Row(
				modifier = Modifier.fillMaxWidth(),
				horizontalArrangement = Arrangement.SpaceBetween,
				verticalAlignment = Alignment.CenterVertically
			) {
				Row(
					horizontalArrangement = Arrangement.spacedBy(6.dp),
					verticalAlignment = Alignment.CenterVertically
				) {
					// 双层画布 + 强调色预览条（液态琉璃增加镜面高光与流光斜扫）
					Box(
						modifier = Modifier
							.clip(swatchShape)
							.then(
								if (swatchBgBrush != null) {
									Modifier.background(swatchBgBrush)
								} else {
									Modifier.background(descriptor.previewBackground)
								}
							)
							.then(
								if (swatchSheenBrush != null) {
									Modifier
										.background(swatchSheenBrush)
										.border(
											width = 0.85.dp,
											brush = meloLiquidBorderBrush(descriptor.isDark),
											shape = swatchShape
										)
								} else {
									Modifier.border(
										width = MeloHairlineWidth,
										color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
										shape = swatchShape
									)
								}
							)
					) {
						Row(
							modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
							horizontalArrangement = Arrangement.spacedBy(5.dp),
							verticalAlignment = Alignment.CenterVertically
						) {
							Box(
								modifier = Modifier
									.size(width = 16.dp, height = 10.dp)
									.clip(RoundedCornerShape(3.dp))
									.background(
										if (isLiquidDescriptor) {
											descriptor.previewContainer.copy(alpha = if (descriptor.isDark) 0.78f else 0.84f)
										} else {
											descriptor.previewContainer
										}
									)
									.border(
										width = if (isLiquidDescriptor) 0.7.dp else 0.5.dp,
										color = if (isLiquidDescriptor) {
											Color.White.copy(alpha = if (descriptor.isDark) 0.38f else 0.90f)
										} else {
											(if (descriptor.isDark) Color.White else Color.Black).copy(alpha = 0.14f)
										},
										shape = RoundedCornerShape(3.dp)
									)
							)
							Box(
								modifier = Modifier
									.size(10.dp)
									.clip(CircleShape)
									.background(descriptor.previewAccent)
							)
						}
					}

					if (isLiquidDescriptor) {
						Surface(
							shape = CircleShape,
							color = descriptor.previewAccent.copy(alpha = if (descriptor.isDark) 0.18f else 0.12f),
							border = BorderStroke(
								width = 0.6.dp,
								color = descriptor.previewAccent.copy(alpha = if (descriptor.isDark) 0.42f else 0.30f)
							)
						) {
							Text(
								text = "琉璃",
								style = MaterialTheme.typography.labelSmall.copy(
									fontSize = 9.sp,
									fontWeight = FontWeight.SemiBold
								),
								color = descriptor.previewAccent,
								modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
								maxLines = 1,
								softWrap = false
							)
						}
					}
				}

				if (selected) {
					Box(
						modifier = Modifier
							.size(20.dp)
							.clip(CircleShape)
							.background(MaterialTheme.colorScheme.primary),
						contentAlignment = Alignment.Center
					) {
						Icon(
							imageVector = Icons.Outlined.Check,
							contentDescription = "已选中",
							tint = MaterialTheme.colorScheme.onPrimary,
							modifier = Modifier.size(13.dp)
						)
					}
				}
			}

			Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
				Text(
					text = descriptor.title,
					style = MaterialTheme.typography.bodyMedium,
					fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
					color = MaterialTheme.colorScheme.onSurface,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis
				)
				Text(
					text = descriptor.subtitle,
					style = MaterialTheme.typography.labelSmall,
					color = MaterialTheme.colorScheme.onSurfaceVariant,
					maxLines = 1,
					overflow = TextOverflow.Ellipsis
				)
			}
		}
	}
}

// =============================================================================
// 7. 界面与播放页面板（MeloInterfaceGesturesSheet 内容）
// =============================================================================

@Composable
internal fun SettingsInterfaceGesturesPanel(
	modifier: Modifier = Modifier,
	nestedInSheet: Boolean = false
) {
	val preferenceManager = koinInject<PreferenceManager>()

	LazyColumn(
		modifier = modifier.background(MaterialTheme.colorScheme.meloScreenCanvasColor),
		contentPadding = PaddingValues(
			start = 16.dp,
			end = 16.dp,
			top = 8.dp,
			bottom = panelBottomPadding(nestedInSheet)
		),
		verticalArrangement = Arrangement.spacedBy(18.dp)
	) {
		item(key = "interface-bottom-bar") {
			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				MeloSectionLabel(title = "底部导航与悬浮播放舱")
				MeloGroupedCard {
					SettingsToggleRow(
						title = "下滑隐藏底栏",
						subtitle = "浏览列表向下滚动时自动收起底部导航坞",
						checked = preferenceManager.bottomBarCollapseMode == BottomBarCollapseMode.OnScroll,
						onCheckedChange = { enabled ->
							preferenceManager.bottomBarCollapseMode = if (enabled) {
								BottomBarCollapseMode.OnScroll
							} else {
								BottomBarCollapseMode.Never
							}
						}
					)
					MeloHairlineDivider(startIndent = 16.dp)
					SettingsToggleRow(
						title = "二级页显示播放栏",
						subtitle = "在专辑、歌手与搜索详情等子页面保留底部播放栏",
						checked = preferenceManager.bottomBarVisibilityMode == BottomBarVisibilityMode.AllScreens,
						onCheckedChange = { showAll ->
							preferenceManager.bottomBarVisibilityMode = if (showAll) {
								BottomBarVisibilityMode.AllScreens
							} else {
								BottomBarVisibilityMode.Default
							}
						}
					)
					MeloHairlineDivider(startIndent = 16.dp)
					SettingsToggleRow(
						title = "无播放时隐藏播放栏",
						subtitle = "未播放或暂停时自动隐藏底部播放栏",
						checked = preferenceManager.hideIfIdle,
						onCheckedChange = { preferenceManager.hideIfIdle = it }
					)
				}
			}
		}

		item(key = "interface-now-playing") {
			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				MeloSectionLabel(title = "播放页舞台样式")
				MeloGroupedCard {
					Column(
						modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
						verticalArrangement = Arrangement.spacedBy(8.dp)
					) {
						Text(
							text = "播放页背景样式",
							style = MaterialTheme.typography.bodyMedium,
							fontWeight = FontWeight.Medium
						)
						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.spacedBy(8.dp)
						) {
							NowPlayingBackgroundStyle.entries.forEach { style ->
								SettingsChoicePill(
									label = when (style) {
										NowPlayingBackgroundStyle.Dynamic -> "动态流光"
										NowPlayingBackgroundStyle.Static -> "静态极简"
									},
									selected = preferenceManager.nowPlayingBackgroundStyle == style,
									onClick = { preferenceManager.nowPlayingBackgroundStyle = style },
									modifier = Modifier.weight(1f)
								)
							}
						}
					}

					MeloHairlineDivider(startIndent = 16.dp)

					Column(
						modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
						verticalArrangement = Arrangement.spacedBy(8.dp)
					) {
						Text(
							text = "进度条样式",
							style = MaterialTheme.typography.bodyMedium,
							fontWeight = FontWeight.Medium
						)
						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.spacedBy(6.dp)
						) {
							NowPlayingSliderStyle.entries.forEach { style ->
								SettingsChoicePill(
									label = when (style) {
										NowPlayingSliderStyle.Flat -> "直线"
										NowPlayingSliderStyle.Squiggly -> "波浪"
										NowPlayingSliderStyle.Slim -> "细线"
										NowPlayingSliderStyle.Yoyo -> "跳动"
									},
									selected = preferenceManager.nowPlayingSliderStyle == style,
									onClick = { preferenceManager.nowPlayingSliderStyle = style },
									modifier = Modifier.weight(1f)
								)
							}
						}
					}

					MeloHairlineDivider(startIndent = 16.dp)

					SettingsToggleRow(
						title = "进度条波浪摆动",
						subtitle = "默认开启；缓冲或暂停时自动静止，关闭后进度条完全不摆动",
						checked = preferenceManager.nowPlayingSliderWaveEnabled,
						onCheckedChange = { preferenceManager.nowPlayingSliderWaveEnabled = it }
					)
				}
			}
		}
	}
}

// =============================================================================
// 8. 存储与缓存面板（MeloStorageCacheSheet 内容）
// =============================================================================

@Composable
internal fun SettingsStorageCachePanel(
	modifier: Modifier = Modifier,
	nestedInSheet: Boolean = false,
	onOpenPhoneDownloads: (() -> Unit)? = null,
	onCacheCleared: () -> Unit = {}
) {
	val streamCacheManager = koinInject<StreamCacheManager>()
	val storageManager = koinInject<StorageManager>()
	val downloadManager = koinInject<DownloadManager>()
	val preferenceManager = koinInject<PreferenceManager>()
	val player = koinInject<MediaPlayer>()
	val imageLoader = koinInject<ImageLoader>()
	val snackBarState = LocalSnackBarState.current
	val scope = rememberCoroutineScope()
	val positiveColor = rememberThemePositiveColor()

	val downloadCount by downloadManager.downloadCount.collectAsStateWithLifecycle(0)
	val downloadSize by downloadManager.downloadSize.collectAsStateWithLifecycle(0L)
	val hasExternalStorage = remember { storageManager.isExternalStorageAvailable() }

	var streamCacheBytes by remember { mutableLongStateOf(0L) }
	var imageCacheBytes by remember { mutableLongStateOf(0L) }
	var freeSpaceBytes by remember { mutableLongStateOf(0L) }
	var loaded by remember { mutableStateOf(false) }
	var clearingCache by remember { mutableStateOf(false) }
	var cacheClearMessage by remember { mutableStateOf<String?>(null) }
	var pendingDownloadStorage by remember { mutableStateOf<DownloadStorage?>(null) }

	LaunchedEffect(Unit) {
		val (stream, image, free) = withContext(Dispatchers.IO) {
			Triple(
				streamCacheManager.size,
				imageLoader.diskCache?.size ?: 0L,
				storageManager.getCurrentFreeSpace()
			)
		}
		streamCacheBytes = stream
		imageCacheBytes = image
		freeSpaceBytes = free
		loaded = true
	}

	val tempCacheBytes = streamCacheBytes + imageCacheBytes

	LazyColumn(
		modifier = modifier.background(MaterialTheme.colorScheme.meloScreenCanvasColor),
		contentPadding = PaddingValues(
			start = 16.dp,
			end = 16.dp,
			top = 8.dp,
			bottom = panelBottomPadding(nestedInSheet)
		),
		verticalArrangement = Arrangement.spacedBy(18.dp)
	) {
		// 1. 临时缓存清理
		item(key = "storage-temp-cache") {
			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				MeloSectionLabel(title = "临时缓存")
				MeloGroupedCard {
					Column(
						modifier = Modifier.padding(16.dp),
						verticalArrangement = Arrangement.spacedBy(12.dp)
					) {
						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.SpaceBetween,
							verticalAlignment = Alignment.CenterVertically
						) {
							Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
								Text(
									text = "可清理临时文件",
									style = MaterialTheme.typography.bodyMedium,
									fontWeight = FontWeight.Medium
								)
								Text(
									text = "含网络试听流缓存 (${if (loaded) streamCacheBytes.toFileSize() else "…"}) 与封面图缓存 (${if (loaded) imageCacheBytes.toFileSize() else "…"})",
									style = MaterialTheme.typography.bodySmall.tabularNums(),
									color = MaterialTheme.colorScheme.onSurfaceVariant
								)
							}
						}

						cacheClearMessage?.let { msg ->
							Text(
								text = msg,
								style = MaterialTheme.typography.bodySmall,
								color = positiveColor
							)
						}

						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.SpaceBetween,
							verticalAlignment = Alignment.CenterVertically
						) {
							Text(
								text = if (loaded) tempCacheBytes.toFileSize() else "计算中…",
								style = MaterialTheme.typography.titleMedium.tabularNums(),
								fontWeight = FontWeight.SemiBold,
								color = MaterialTheme.colorScheme.onSurface
							)
							Button(
								onClick = {
									clearingCache = true
									cacheClearMessage = null
									scope.launch {
										withContext(Dispatchers.IO) {
											streamCacheManager.clear()
											imageLoader.memoryCache?.clear()
											imageLoader.diskCache?.clear()
											storageManager.clearCoverArts()
										}
										streamCacheBytes = 0L
										imageCacheBytes = 0L
										clearingCache = false
										cacheClearMessage = "已清理临时缓存，已下载离线歌曲不受影响"
										onCacheCleared()
										snackBarState.currentSnackbarData?.dismiss()
										snackBarState.showSnackbar("已清理临时缓存")
									}
								},
								enabled = loaded && tempCacheBytes > 0L && !clearingCache,
								shape = RoundedCornerShape(10.dp),
								contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
							) {
								if (clearingCache) {
									CircularProgressIndicator(
										modifier = Modifier.size(14.dp),
										strokeWidth = 2.dp,
										color = MaterialTheme.colorScheme.onPrimary
									)
									Spacer(Modifier.width(6.dp))
									Text("清理中…")
								} else {
									Text("一键清理")
								}
							}
						}
					}
				}
			}
		}

		// 2. 音频预加载策略
		item(key = "storage-audio-preload") {
			AudioPreloadSettingsCard(
				preferenceManager = preferenceManager,
				player = player
			)
		}

		// 3. 下载存储位置
		item(key = "storage-download-location") {
			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				MeloSectionLabel(title = "下载存储位置")
				MeloGroupedCard {
					Column(
						modifier = Modifier.padding(16.dp),
						verticalArrangement = Arrangement.spacedBy(10.dp)
					) {
						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.spacedBy(8.dp)
						) {
							DownloadStorage.entries.forEach { storage ->
								val enabled = storage != DownloadStorage.External || hasExternalStorage
								val selected = preferenceManager.downloadStorage == storage
								val label = when (storage) {
									DownloadStorage.Internal -> "手机内部存储"
									DownloadStorage.External -> if (hasExternalStorage) "外置 SD 卡" else "SD 卡（未挂载）"
								}
								Surface(
									onClick = {
										if (enabled && storage != preferenceManager.downloadStorage) {
											if (downloadCount > 0) {
												pendingDownloadStorage = storage
											} else {
												preferenceManager.downloadStorage = storage
											}
										}
									},
									enabled = enabled,
									shape = RoundedCornerShape(10.dp),
									color = when {
										selected -> MaterialTheme.colorScheme.primary
										enabled -> MaterialTheme.colorScheme.surfaceContainerHigh
										else -> MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.45f)
									},
									modifier = Modifier.weight(1f)
								) {
									Box(
										modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
										contentAlignment = Alignment.Center
									) {
										Text(
											text = label,
											style = MaterialTheme.typography.labelMedium,
											fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
											color = when {
												selected -> MaterialTheme.colorScheme.onPrimary
												enabled -> MaterialTheme.colorScheme.onSurface
												else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
											},
											maxLines = 1,
											overflow = TextOverflow.Ellipsis
										)
									}
								}
							}
						}

						Text(
							text = "已离线下载 $downloadCount 首 (${downloadSize.toFileSize()}) · 当前存储可用 ${if (loaded) freeSpaceBytes.toFileSize() else "…"}",
							style = MaterialTheme.typography.bodySmall.tabularNums(),
							color = MaterialTheme.colorScheme.onSurfaceVariant
						)
					}

					if (onOpenPhoneDownloads != null) {
						MeloHairlineDivider(startIndent = 16.dp)
						Row(
							modifier = Modifier
								.fillMaxWidth()
								.clickable(onClick = onOpenPhoneDownloads)
								.padding(horizontal = 16.dp, vertical = 13.dp),
							verticalAlignment = Alignment.CenterVertically,
							horizontalArrangement = Arrangement.spacedBy(10.dp)
						) {
							Icon(
								imageVector = MeloIcons.PhoneAndroid,
								contentDescription = null,
								tint = MaterialTheme.colorScheme.primary,
								modifier = Modifier.size(18.dp)
							)
							Column(
								modifier = Modifier.weight(1f),
								verticalArrangement = Arrangement.spacedBy(1.dp)
							) {
								Text(
									text = "管理手机离线曲库",
									style = MaterialTheme.typography.bodyMedium,
									fontWeight = FontWeight.Medium
								)
								Text(
									text = "查看已下载歌曲、管理下载任务与本机音频",
									style = MaterialTheme.typography.bodySmall,
									color = MaterialTheme.colorScheme.onSurfaceVariant,
									maxLines = 1,
									overflow = TextOverflow.Ellipsis
								)
							}
							Icon(
								imageVector = Icons.Outlined.ChevronForward,
								contentDescription = null,
								tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
								modifier = Modifier.size(17.dp)
							)
						}
					}
				}
			}
		}
	}

	pendingDownloadStorage?.let { target ->
		AlertDialog(
			onDismissRequest = { pendingDownloadStorage = null },
			title = { Text("更改下载存储位置") },
			text = { Text("当前已有 $downloadCount 首已下载歌曲，是否将现有离线文件一并迁移到新存储位置？") },
			confirmButton = {
				TextButton(
					onClick = {
						preferenceManager.downloadStorage = target
						downloadManager.migrateDownloads(target)
						pendingDownloadStorage = null
					}
				) {
					Text("迁移并切换")
				}
			},
			dismissButton = {
				Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
					TextButton(onClick = { pendingDownloadStorage = null }) {
						Text("取消")
					}
					TextButton(
						onClick = {
							preferenceManager.downloadStorage = target
							pendingDownloadStorage = null
						}
					) {
						Text("仅切换")
					}
				}
			}
		)
	}
}

@Composable
private fun AudioPreloadSettingsCard(
	preferenceManager: PreferenceManager,
	player: MediaPlayer
) {
	val mode = preferenceManager.streamPreloadMode
	val sizeMb = MeloPlaybackBufferMetrics.sanitizeSizeMb(preferenceManager.streamPreloadSizeMb)
	val percent = MeloPlaybackBufferMetrics.sanitizePercent(preferenceManager.streamPreloadPercent)

	Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
		MeloSectionLabel(
			title = "音频预加载",
			trailing = {
				Text(
					text = when (mode) {
						MeloPreloadMode.AUTO -> "自动"
						MeloPreloadMode.FIXED_MB -> "${sizeMb} MB"
						MeloPreloadMode.PERCENT -> "${percent}%"
					},
					style = MaterialTheme.typography.labelSmall.tabularNums(),
					color = MaterialTheme.colorScheme.primary,
					fontWeight = FontWeight.SemiBold
				)
			}
		)
		MeloGroupedCard {
			Column(
				modifier = Modifier.padding(16.dp),
				verticalArrangement = Arrangement.spacedBy(12.dp)
			) {
				Row(
					modifier = Modifier.fillMaxWidth(),
					horizontalArrangement = Arrangement.spacedBy(6.dp)
				) {
					listOf(
						MeloPreloadMode.AUTO to "自动",
						MeloPreloadMode.FIXED_MB to "固定大小 (MB)",
						MeloPreloadMode.PERCENT to "按比例 (%)"
					).forEach { (itemMode, label) ->
						SettingsChoicePill(
							label = label,
							selected = mode == itemMode,
							onClick = {
								if (preferenceManager.streamPreloadMode != itemMode) {
									preferenceManager.streamPreloadMode = itemMode
									player.refreshStreamPreload()
								}
							},
							modifier = Modifier.weight(1f)
						)
					}
				}

				when (mode) {
					MeloPreloadMode.AUTO -> {
						Text(
							text = "自动模式：由系统播放器按当前网络与解码状态动态调节前向缓冲（最高约 120 秒），切歌或暂停时不额外后台整段预拉。",
							style = MaterialTheme.typography.bodySmall,
							color = MaterialTheme.colorScheme.onSurfaceVariant
						)
					}

					MeloPreloadMode.FIXED_MB -> {
						SettingsSliderHeader(
							title = "单曲预加载上限",
							valueText = "${sizeMb} MB",
							highlightValue = true
						)
						CompactSettingsSlider(
							value = sizeMb.toFloat(),
							valueRange = MeloPlaybackBufferMetrics.MIN_PRELOAD_SIZE_MB.toFloat()..MeloPlaybackBufferMetrics.MAX_PRELOAD_SIZE_MB.toFloat(),
							onValueChange = { raw ->
								val next = MeloPlaybackBufferMetrics.sanitizeSizeMb(raw.roundToInt())
								if (next != preferenceManager.streamPreloadSizeMb) {
									preferenceManager.streamPreloadSizeMb = next
									player.refreshStreamPreload()
								}
							}
						)
						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.spacedBy(6.dp)
						) {
							listOf(10, 20, 50, 100, 200).forEach { presetMb ->
								CompactStepButton(
									label = "${presetMb}M",
									highlighted = sizeMb == presetMb,
									onClick = {
										preferenceManager.streamPreloadSizeMb = presetMb
										player.refreshStreamPreload()
									},
									modifier = Modifier.weight(1f)
								)
							}
						}
						Text(
							text = "起播 0.5 秒后在后台按设定上限预拉远程曲目至流媒体缓存；切歌或切回自动时立即取消。",
							style = MaterialTheme.typography.bodySmall,
							color = MaterialTheme.colorScheme.onSurfaceVariant
						)
					}

					MeloPreloadMode.PERCENT -> {
						SettingsSliderHeader(
							title = "单曲预加载比例",
							valueText = "${percent}%",
							highlightValue = true
						)
						CompactSettingsSlider(
							value = percent.toFloat(),
							valueRange = MeloPlaybackBufferMetrics.MIN_PRELOAD_PERCENT.toFloat()..MeloPlaybackBufferMetrics.MAX_PRELOAD_PERCENT.toFloat(),
							onValueChange = { raw ->
								val next = MeloPlaybackBufferMetrics.sanitizePercent(raw.roundToInt())
								if (next != preferenceManager.streamPreloadPercent) {
									preferenceManager.streamPreloadPercent = next
									player.refreshStreamPreload()
								}
							}
						)
						Row(
							modifier = Modifier.fillMaxWidth(),
							horizontalArrangement = Arrangement.spacedBy(6.dp)
						) {
							listOf(10, 30, 50, 75, 100).forEach { presetPct ->
								CompactStepButton(
									label = "${presetPct}%",
									highlighted = percent == presetPct,
									onClick = {
										preferenceManager.streamPreloadPercent = presetPct
										player.refreshStreamPreload()
									},
									modifier = Modifier.weight(1f)
								)
							}
						}
						Text(
							text = "按曲目实际或估算总大小比例后台预拉至缓存（100% 即缓存整首），本地与已离线曲目自动跳过。",
							style = MaterialTheme.typography.bodySmall,
							color = MaterialTheme.colorScheme.onSurfaceVariant
						)
					}
				}
			}
		}
	}
}

// =============================================================================
// 9. 版本与更新面板（MeloVersionUpdateSheet 内容）
// =============================================================================

private fun formatServerGitHubTokenBadge(settings: MeloSystemUpdateSettings?): Pair<String, Boolean> {
	if (settings == null) return "未获取到状态" to false
	return when {
		settings.githubTokenSaved || settings.githubTokenSource == "settings" ->
			"已配置（已保存）" to true
		settings.githubTokenConfigured && settings.githubTokenSource == "env" ->
			"已配置（环境变量）" to true
		settings.githubTokenConfigured ->
			"已配置" to true
		else ->
			"未配置（60 次/小时）" to false
	}
}

@Composable
internal fun SettingsVersionUpdatePanel(
	changelogViewModel: ChangelogViewModel,
	appVersionName: String,
	modifier: Modifier = Modifier,
	nestedInSheet: Boolean = false
) {
	val preferenceManager = koinInject<PreferenceManager>()
	val settingsController = koinInject<MeloSettingsController>()
	val settingsState by settingsController.state.collectAsStateWithLifecycle()
	val serverConnected = settingsState.serverConfig.isAuthenticated
	val checkFeedback by changelogViewModel.checkFeedback.collectAsStateWithLifecycle()
	val latestRelease by changelogViewModel.latestRelease.collectAsStateWithLifecycle()
	val installState by changelogViewModel.installState.collectAsStateWithLifecycle()
	val serverTokenSettings by changelogViewModel.serverTokenSettings.collectAsStateWithLifecycle()
	val checkedViaServer by changelogViewModel.checkedViaServer.collectAsStateWithLifecycle()
	val positiveColor = rememberThemePositiveColor()
	val scope = rememberCoroutineScope()
	val focusManager = LocalFocusManager.current
	var linkToOpen by rememberSaveable { mutableStateOf<String?>(null) }
	var tokenInput by rememberSaveable { mutableStateOf("") }
	var tokenVisible by rememberSaveable { mutableStateOf(false) }
	var tokenSubmitting by remember { mutableStateOf(false) }
	var tokenStatusMessage by remember { mutableStateOf<String?>(null) }
	var tokenStatusIsError by remember { mutableStateOf(false) }

	val isChecking = checkFeedback is UpdateCheckFeedback.Checking
	val hasUpdate = remember(latestRelease, appVersionName) {
		latestRelease?.hasAndroidUpdateFor(appVersionName) == true
	}
	val apkAsset = remember(latestRelease) { latestRelease?.findAndroidApkAsset() }
	val updateTag = if (hasUpdate) {
		latestRelease?.tagName?.takeIf { it.isNotBlank() }
	} else {
		null
	}
	val normalizedNewTag = updateTag?.let(::formatReleaseTag)

	LaunchedEffect(Unit) {
		if (latestRelease == null && !isChecking) {
			changelogViewModel.checkForUpdates(
				currentVersion = appVersionName,
				manual = false,
				showSheet = false
			)
		}
	}

	LaunchedEffect(serverConnected) {
		tokenStatusMessage = null
		tokenStatusIsError = false
		changelogViewModel.refreshServerTokenSettings()
	}

	LazyColumn(
		modifier = modifier.background(MaterialTheme.colorScheme.meloScreenCanvasColor),
		contentPadding = PaddingValues(
			start = 16.dp,
			end = 16.dp,
			top = 8.dp,
			bottom = panelBottomPadding(nestedInSheet)
		),
		verticalArrangement = Arrangement.spacedBy(18.dp)
	) {
		item(key = "update-manual-check") {
			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				MeloSectionLabel(title = "应用更新")
				MeloGroupedCard {
					Row(
						modifier = Modifier
							.fillMaxWidth()
							.clickable(enabled = !isChecking) {
								changelogViewModel.checkForUpdates(
									currentVersion = appVersionName,
									manual = true,
									showSheet = false
								)
							}
							.padding(horizontal = 16.dp, vertical = 14.dp),
						verticalAlignment = Alignment.CenterVertically,
						horizontalArrangement = Arrangement.spacedBy(10.dp)
					) {
						Column(
							modifier = Modifier.weight(1f),
							verticalArrangement = Arrangement.spacedBy(2.dp)
						) {
							Text(
								text = "检查更新",
								style = MaterialTheme.typography.bodyMedium,
								fontWeight = FontWeight.Medium
							)
							val newVersionHint = if (BuildInfo.FDROID) {
								"可在下方查看更新说明"
							} else {
								"可在下方直接下载安装"
							}
							Text(
								text = when (val fb = checkFeedback) {
									is UpdateCheckFeedback.Checking -> "正在向 GitHub Releases 查询最新版本…"
									is UpdateCheckFeedback.UpToDate -> "当前已是最新版本 (v$appVersionName)"
									is UpdateCheckFeedback.Error -> fb.message
									is UpdateCheckFeedback.UpdateAvailable -> {
										if (normalizedNewTag != null) {
											"发现新版本 $normalizedNewTag，$newVersionHint"
										} else {
											"当前已是最新版本 (v$appVersionName)"
										}
									}
									UpdateCheckFeedback.Idle -> if (normalizedNewTag != null) {
										"发现新版本 $normalizedNewTag，$newVersionHint"
									} else {
										"点击手动检测是否有新版本发布"
									}
								},
								style = MaterialTheme.typography.bodySmall,
								color = when (checkFeedback) {
									is UpdateCheckFeedback.Error -> MaterialTheme.colorScheme.error
									is UpdateCheckFeedback.UpdateAvailable -> if (normalizedNewTag != null) {
										MaterialTheme.colorScheme.primary
									} else {
										positiveColor
									}
									is UpdateCheckFeedback.UpToDate -> positiveColor
									else -> if (normalizedNewTag != null) {
										MaterialTheme.colorScheme.primary
									} else {
										MaterialTheme.colorScheme.onSurfaceVariant
									}
								}
							)
						}

						when {
							isChecking -> CircularProgressIndicator(
								modifier = Modifier.size(16.dp),
								strokeWidth = 2.dp
							)
							normalizedNewTag != null -> {
								Box(
									modifier = Modifier
										.size(7.dp)
										.clip(CircleShape)
										.background(MaterialTheme.colorScheme.error)
								)
								Text(
									text = normalizedNewTag,
									style = MaterialTheme.typography.labelMedium.tabularNums(),
									fontWeight = FontWeight.SemiBold,
									color = MaterialTheme.colorScheme.primary
								)
							}
							else -> Icon(
								imageVector = Icons.Outlined.Refresh,
								contentDescription = null,
								tint = MaterialTheme.colorScheme.primary,
								modifier = Modifier.size(18.dp)
							)
						}
					}

					MeloHairlineDivider(startIndent = 16.dp)

					SettingsToggleRow(
						title = "自动检查更新",
						subtitle = "定期在后台静默检查新版本发布",
						checked = preferenceManager.checkForUpdates,
						onCheckedChange = { enabled ->
							preferenceManager.checkForUpdates = enabled
							if (enabled && preferenceManager.updateCheckFrequency == UpdateCheckFrequency.ManualOnly) {
								preferenceManager.updateCheckFrequency = UpdateCheckFrequency.Daily
							}
						}
					)

					AnimatedVisibility(visible = preferenceManager.checkForUpdates) {
						Column(
							modifier = Modifier
								.fillMaxWidth()
								.padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
							verticalArrangement = Arrangement.spacedBy(8.dp)
						) {
							Text(
								text = "检查频率",
								style = MaterialTheme.typography.bodySmall,
								color = MaterialTheme.colorScheme.onSurfaceVariant
							)
							Row(
								modifier = Modifier.fillMaxWidth(),
								horizontalArrangement = Arrangement.spacedBy(6.dp)
							) {
								listOf(
									UpdateCheckFrequency.OnEveryLaunch to "每次启动",
									UpdateCheckFrequency.Daily to "每天",
									UpdateCheckFrequency.Weekly to "每周"
								).forEach { (freq, label) ->
									SettingsChoicePill(
										label = label,
										selected = preferenceManager.updateCheckFrequency == freq,
										onClick = { preferenceManager.updateCheckFrequency = freq },
										modifier = Modifier.weight(1f)
									)
								}
							}
						}
					}
				}
			}
		}

		item(key = "update-github-token") {
			val (badgeText, badgeConfigured) = formatServerGitHubTokenBadge(serverTokenSettings)
			val submitSaveToken: () -> Unit = {
				if (!tokenSubmitting && tokenInput.isNotBlank()) {
					focusManager.clearFocus()
					tokenSubmitting = true
					tokenStatusMessage = null
					tokenStatusIsError = false
					scope.launch {
						try {
							val result = changelogViewModel.saveServerGitHubToken(tokenInput)
							result.onSuccess {
								tokenInput = ""
								tokenStatusIsError = false
								tokenStatusMessage = "已保存到服务端并立即检测更新"
							}.onFailure { err ->
								tokenStatusIsError = true
								tokenStatusMessage = err.message?.takeIf { it.isNotBlank() } ?: "保存 GitHub Token 失败"
							}
						} finally {
							tokenSubmitting = false
						}
					}
				}
			}

			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				MeloSectionLabel(
					title = "GitHub 访问令牌",
					trailing = if (serverConnected) {
						{
							Surface(
								shape = CircleShape,
								color = if (badgeConfigured) {
									positiveColor.copy(alpha = 0.13f)
								} else {
									MaterialTheme.colorScheme.surfaceContainerHigh
								},
								border = BorderStroke(
									width = MeloHairlineWidth,
									color = if (badgeConfigured) {
										positiveColor.copy(alpha = 0.34f)
									} else {
										MaterialTheme.colorScheme.outline.copy(alpha = 0.32f)
									}
								)
							) {
								Text(
									text = badgeText,
									style = MaterialTheme.typography.labelSmall,
									fontWeight = FontWeight.Medium,
									color = if (badgeConfigured) {
										positiveColor
									} else {
										MaterialTheme.colorScheme.onSurfaceVariant
									},
									modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
								)
							}
						}
					} else {
						null
					}
				)

				MeloGroupedCard {
					if (serverConnected) {
						Column(
							modifier = Modifier
								.fillMaxWidth()
								.padding(16.dp),
							verticalArrangement = Arrangement.spacedBy(10.dp)
						) {
							Text(
								text = "填写 GitHub Personal Access Token（公开仓库无需勾选私人权限）可将限额从 60 次/小时提升至 5,000 次/小时；配置保存在当前 MeloKeep 服务端，Web 端与已连接的手机端共用，不回传明文。",
								style = MaterialTheme.typography.bodySmall,
								color = MaterialTheme.colorScheme.onSurfaceVariant
							)

							if (checkedViaServer) {
								Text(
									text = "本次更新检测已复用当前 MeloKeep 服务端通道",
									style = MaterialTheme.typography.labelSmall,
									color = positiveColor
								)
							}

							OutlinedTextField(
								value = tokenInput,
								onValueChange = { tokenInput = it },
								singleLine = true,
								enabled = !tokenSubmitting,
								modifier = Modifier.fillMaxWidth(),
								label = { Text("GitHub Personal Access Token") },
								placeholder = {
									Text(
										if (serverTokenSettings?.githubTokenSaved == true) {
											"已保存（输入新令牌可覆盖）"
										} else {
											"ghp_... 或 github_pat_..."
										}
									)
								},
								visualTransformation = if (tokenVisible) {
									VisualTransformation.None
								} else {
									PasswordVisualTransformation()
								},
								trailingIcon = {
									IconButton(onClick = { tokenVisible = !tokenVisible }) {
										Icon(
											imageVector = if (tokenVisible) MeloIcons.VisibilityOff else MeloIcons.Visibility,
											contentDescription = "切换令牌可见性"
										)
									}
								},
								keyboardOptions = KeyboardOptions(
									autoCorrectEnabled = false,
									keyboardType = KeyboardType.Password,
									imeAction = ImeAction.Done
								),
								keyboardActions = KeyboardActions(
									onDone = { submitSaveToken() }
								),
								shape = RoundedCornerShape(12.dp)
							)

							tokenStatusMessage?.let { msg ->
								Text(
									text = msg,
									style = MaterialTheme.typography.bodySmall,
									color = if (tokenStatusIsError) {
										MaterialTheme.colorScheme.error
									} else {
										positiveColor
									}
								)
							}

							Row(
								modifier = Modifier.fillMaxWidth(),
								horizontalArrangement = Arrangement.spacedBy(10.dp),
								verticalAlignment = Alignment.CenterVertically
							) {
								Button(
									onClick = submitSaveToken,
									enabled = !tokenSubmitting && tokenInput.isNotBlank(),
									modifier = Modifier
										.weight(1f)
										.height(44.dp),
									shape = RoundedCornerShape(12.dp)
								) {
									if (tokenSubmitting) {
										CircularProgressIndicator(
											modifier = Modifier.size(16.dp),
											strokeWidth = 2.dp,
											color = MaterialTheme.colorScheme.onPrimary
										)
										Spacer(Modifier.width(8.dp))
										Text("保存中…")
									} else {
										Text("保存并立即检测")
									}
								}

								if (serverTokenSettings?.githubTokenSaved == true) {
									OutlinedButton(
										onClick = {
											focusManager.clearFocus()
											tokenSubmitting = true
											tokenStatusMessage = null
											tokenStatusIsError = false
											scope.launch {
												try {
													val result = changelogViewModel.clearServerGitHubToken()
													result.onSuccess {
														tokenStatusIsError = false
														tokenStatusMessage = "已清空服务端保存的令牌并重新检测"
													}.onFailure { err ->
														tokenStatusIsError = true
														tokenStatusMessage = err.message?.takeIf { it.isNotBlank() } ?: "清空失败"
													}
												} finally {
													tokenSubmitting = false
												}
											}
										},
										enabled = !tokenSubmitting,
										modifier = Modifier.height(44.dp),
										shape = RoundedCornerShape(12.dp),
										border = BorderStroke(
											MeloHairlineWidth,
											MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
										),
										colors = ButtonDefaults.outlinedButtonColors(
											contentColor = MaterialTheme.colorScheme.error
										)
									) {
										Text("清空")
									}
								}
							}
						}
					} else {
						Column(
							modifier = Modifier
								.fillMaxWidth()
								.padding(16.dp),
							verticalArrangement = Arrangement.spacedBy(4.dp)
						) {
							Text(
								text = "未连接 MeloKeep 服务端",
								style = MaterialTheme.typography.bodyMedium,
								fontWeight = FontWeight.Medium
							)
							Text(
								text = "连接并登录 MeloKeep 服务端后，可复用并在此配置服务端共用的 GitHub Token，避免匿名检查更新受 60 次/小时限流影响。",
								style = MaterialTheme.typography.bodySmall,
								color = MaterialTheme.colorScheme.onSurfaceVariant
							)
						}
					}
				}
			}
		}

		latestRelease?.let { activeRelease ->
			item(key = "update-release-card") {
				val displayTag = formatReleaseTag(activeRelease.tagName) ?: activeRelease.tagName
				val sizeText = apkAsset?.size?.takeIf { it > 0L }?.toFileSize()
				val accentColor = if (hasUpdate) MaterialTheme.colorScheme.primary else positiveColor

				Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
					MeloSectionLabel(
						title = if (hasUpdate) "可用更新" else "版本详情",
						trailing = if (sizeText != null) {
							{
								Text(
									text = "APK · $sizeText",
									style = MaterialTheme.typography.labelSmall.tabularNums(),
									color = MaterialTheme.colorScheme.onSurfaceVariant
								)
							}
						} else {
							null
						}
					)

					MeloGroupedCard {
						Column(
							modifier = Modifier
								.fillMaxWidth()
								.padding(16.dp),
							verticalArrangement = Arrangement.spacedBy(12.dp)
						) {
							Row(
								modifier = Modifier.fillMaxWidth(),
								horizontalArrangement = Arrangement.SpaceBetween,
								verticalAlignment = Alignment.CenterVertically
							) {
								Column(
									modifier = Modifier.weight(1f),
									verticalArrangement = Arrangement.spacedBy(2.dp)
								) {
									Text(
										text = if (hasUpdate) {
											"发现新版本 $displayTag"
										} else {
											"当前最新版本 $displayTag"
										},
										style = MaterialTheme.typography.titleSmall,
										fontWeight = FontWeight.SemiBold,
										color = MaterialTheme.colorScheme.onSurface
									)
									val releaseMeta = listOfNotNull(
										activeRelease.name.trim().takeIf {
											it.isNotEmpty() &&
												!it.equals(displayTag, ignoreCase = true) &&
												!it.equals(activeRelease.tagName.trim(), ignoreCase = true)
										},
										apkAsset?.name?.takeIf { it.isNotBlank() }
									).joinToString(" · ")
									if (releaseMeta.isNotEmpty()) {
										Text(
											text = releaseMeta,
											style = MaterialTheme.typography.bodySmall,
											color = MaterialTheme.colorScheme.onSurfaceVariant,
											maxLines = 1,
											overflow = TextOverflow.Ellipsis
										)
									}
								}

								Spacer(Modifier.width(8.dp))

								Surface(
									shape = CircleShape,
									color = accentColor.copy(alpha = 0.13f),
									border = BorderStroke(
										width = MeloHairlineWidth,
										color = accentColor.copy(alpha = 0.34f)
									)
								) {
									Text(
										text = if (hasUpdate) "新版本" else "已最新",
										style = MaterialTheme.typography.labelSmall,
										fontWeight = FontWeight.SemiBold,
										color = accentColor,
										modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
									)
								}
							}

							MeloReleaseNotesContent(
								body = activeRelease.body,
								maxHeight = 220.dp
							)

							MeloApkUpdateActionSection(
								release = activeRelease,
								apkAsset = apkAsset,
								installState = installState,
								isNewerVersion = hasUpdate,
								allowDirectInstall = !BuildInfo.FDROID,
								buttonShape = RoundedCornerShape(12.dp),
								primaryDownloadLabel = "下载并安装",
								onStartDownload = { changelogViewModel.startDownloadAndInstall(activeRelease) },
								onCancelDownload = { changelogViewModel.cancelDownload() },
								onProceedInstall = { file, tag -> changelogViewModel.proceedWithInstall(file, tag) },
								onOpenPermissionSettings = { changelogViewModel.openInstallPermissionSettings() },
								onOpenGitHubUrl = { url -> linkToOpen = url }
							)
						}
					}
				}
			}
		}

		item(key = "update-about-info") {
			Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
				MeloSectionLabel(title = "版本信息")
				MeloGroupedCard {
					VersionInfoRow(label = "应用版本", value = "MeloKeep v$appVersionName")
					MeloHairlineDivider(startIndent = 16.dp)
					VersionInfoRow(
						label = "系统环境",
						value = "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})"
					)
					BuildInfo.GIT_COMMIT_HASH?.takeIf { it.isNotBlank() }?.let { hash ->
						MeloHairlineDivider(startIndent = 16.dp)
						VersionInfoRow(label = "构建提交", value = hash.take(7))
					}
				}
			}
		}
	}

	LinkConfirmationDialog(
		linkToOpen = linkToOpen,
		onDismissRequest = { linkToOpen = null }
	)
}

@Composable
private fun VersionInfoRow(
	label: String,
	value: String
) {
	Row(
		modifier = Modifier
			.fillMaxWidth()
			.padding(horizontal = 16.dp, vertical = 13.dp),
		horizontalArrangement = Arrangement.SpaceBetween,
		verticalAlignment = Alignment.CenterVertically
	) {
		Text(
			text = label,
			style = MaterialTheme.typography.bodyMedium,
			color = MaterialTheme.colorScheme.onSurfaceVariant
		)
		Text(
			text = value,
			style = MaterialTheme.typography.bodyMedium.tabularNums(),
			fontWeight = FontWeight.Medium,
			color = MaterialTheme.colorScheme.onSurface
		)
	}
}

// =============================================================================
// 10. 向后兼容旧面板导出（供外部 legacy Screen/Sheet 调用）
// =============================================================================

@Composable
internal fun SettingsLyricsAndStagePanel(
	modifier: Modifier = Modifier,
	nestedInSheet: Boolean = false
) {
	SettingsLyricsSettingsPanel(
		modifier = modifier,
		nestedInSheet = nestedInSheet
	)
}

@Composable
internal fun SettingsAudioEnginePanel(
	modifier: Modifier = Modifier,
	nestedInSheet: Boolean = false
) {
	SettingsPlaybackAndQualityPanel(
		modifier = modifier,
		nestedInSheet = nestedInSheet
	)
}

@Composable
internal fun SettingsStorageAndAboutPanel(
	modifier: Modifier = Modifier,
	nestedInSheet: Boolean = false
) {
	SettingsLibrarySyncPanel(
		modifier = modifier,
		nestedInSheet = nestedInSheet
	)
}

// =============================================================================
// 11. 硬件均衡器面板（无嵌套滚动的共享内容）
// =============================================================================

@Composable
internal fun SettingsEqualizerPanel(
	modifier: Modifier = Modifier,
	nestedInSheet: Boolean = false
) {
	LazyColumn(
		modifier = modifier.background(MaterialTheme.colorScheme.meloScreenCanvasColor),
		contentPadding = PaddingValues(
			start = 16.dp,
			end = 16.dp,
			top = 8.dp,
			bottom = panelBottomPadding(nestedInSheet)
		),
		verticalArrangement = Arrangement.spacedBy(18.dp)
	) {
		item(key = "eq-content") {
			SettingsEqualizerContent()
		}
	}
}

@Composable
private fun SettingsEqualizerContent() {
	val equalizerManager = koinInject<EqualizerManager>()
	val config by equalizerManager.config.collectAsStateWithLifecycle()
	val scope = rememberCoroutineScope()

	Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
		Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
			MeloSectionLabel(
				title = "均衡器模式",
				trailing = if (config.mode == EqualizerMode.BuiltIn && config.bandLevels.isNotEmpty()) {
					{
						Row(
							modifier = Modifier
								.clip(RoundedCornerShape(6.dp))
								.clickable {
									scope.launch {
										equalizerManager.setConfig(config.copy(bandLevels = emptyMap()))
									}
								}
								.padding(horizontal = 4.dp, vertical = 2.dp),
							verticalAlignment = Alignment.CenterVertically,
							horizontalArrangement = Arrangement.spacedBy(4.dp)
						) {
							Icon(
								imageVector = Icons.Outlined.Refresh,
								contentDescription = null,
								tint = MaterialTheme.colorScheme.primary,
								modifier = Modifier.size(14.dp)
							)
							Text(
								text = "重置",
								style = MaterialTheme.typography.labelMedium,
								color = MaterialTheme.colorScheme.primary
							)
						}
					}
				} else {
					null
				}
			)

			MeloGroupedCard {
				Column(
					modifier = Modifier.padding(12.dp),
					verticalArrangement = Arrangement.spacedBy(8.dp)
				) {
					Row(
						modifier = Modifier.fillMaxWidth(),
						horizontalArrangement = Arrangement.spacedBy(6.dp)
					) {
						EqualizerMode.entries.forEach { mode ->
							SettingsChoicePill(
								label = when (mode) {
									EqualizerMode.BuiltIn -> "内置 EQ"
									EqualizerMode.External -> "系统音效"
									EqualizerMode.Disabled -> "关闭"
								},
								selected = config.mode == mode,
								onClick = {
									scope.launch {
										equalizerManager.setConfig(config.copy(mode = mode))
									}
								},
								modifier = Modifier.weight(1f)
							)
						}
					}
					Text(
						text = "「系统音效」会将音频会话接入手机系统声效（如杜比全景声/厂商外放增强），推荐默认开启；「内置 EQ」可在此微调频段；「关闭」则旁路直出。",
						style = MaterialTheme.typography.bodySmall,
						color = MaterialTheme.colorScheme.onSurfaceVariant
					)
				}
			}
		}

		if (config.mode == EqualizerMode.BuiltIn) {
			if (config.bandCount == 0) {
				MeloGroupedCard {
					MeloQuietEmptyState(
						message = "当前设备无可调频段，请在播放时重试"
					)
				}
			} else {
				Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
					MeloSectionLabel(title = "频段推子")
					MeloGroupedCard {
						Row(
							modifier = Modifier
								.fillMaxWidth()
								.padding(16.dp),
							horizontalArrangement = Arrangement.SpaceBetween
						) {
							repeat(config.bandCount) { band ->
								val level = config.bandLevels[band] ?: 0f
								val range = config.bandLowerRange..config.bandUpperRange
								Column(
									modifier = Modifier
										.height(260.dp)
										.weight(1f),
									horizontalAlignment = Alignment.CenterHorizontally,
									verticalArrangement = Arrangement.spacedBy(6.dp)
								) {
									Text(
										text = "${(range.endInclusive / 100).toInt()}dB",
										style = MaterialTheme.typography.labelSmall.tabularNums(),
										color = MaterialTheme.colorScheme.onSurfaceVariant
									)
									VerticalSlider(
										modifier = Modifier.weight(1f),
										value = level,
										onValueChange = { newLevel ->
											val newLevels = config.bandLevels.toMutableMap().apply {
												set(band, newLevel)
											}
											scope.launch {
												equalizerManager.setConfig(config.copy(bandLevels = newLevels))
											}
										},
										valueRange = range
									)
									Text(
										text = "${(range.start / 100).toInt()}dB",
										style = MaterialTheme.typography.labelSmall.tabularNums(),
										color = MaterialTheme.colorScheme.onSurfaceVariant
									)
									Text(
										text = "B${band + 1}",
										style = MaterialTheme.typography.labelSmall,
										fontWeight = FontWeight.SemiBold,
										color = MaterialTheme.colorScheme.primary
									)
								}
							}
						}
					}
				}
			}
		}
	}
}

@Composable
private fun SettingsQualitySelector(
	title: String,
	current: StreamingQuality,
	onSelect: (StreamingQuality) -> Unit
) {
	Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
		Text(
			text = title,
			style = MaterialTheme.typography.bodyMedium,
			fontWeight = FontWeight.Medium
		)
		Row(
			modifier = Modifier.fillMaxWidth(),
			horizontalArrangement = Arrangement.spacedBy(6.dp)
		) {
			StreamingQuality.entries.forEach { quality ->
				SettingsChoicePill(
					label = when (quality) {
						StreamingQuality.Low -> "80k"
						StreamingQuality.Medium -> "128k"
						StreamingQuality.High -> "192k"
						StreamingQuality.Lossless -> "无损"
					},
					selected = current == quality,
					onClick = { onSelect(quality) },
					modifier = Modifier.weight(1f)
				)
			}
		}
	}
}
