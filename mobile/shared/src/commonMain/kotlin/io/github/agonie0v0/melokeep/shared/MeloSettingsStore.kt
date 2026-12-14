package io.github.agonie0v0.melokeep.shared

import com.russhwolf.settings.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.round
import kotlin.time.Clock

class MeloSecretStorageException(
	message: String,
	cause: Throwable? = null,
) : IllegalStateException(message, cause)

class MeloSettingsStore(
	private val settings: Settings = Settings(),
	private val secretStorage: MeloSecretStorage = createPlatformSecretStorage(settings),
) {
	@Serializable
	private data class PersistedServerConfig(
		@SerialName("base_url")
		val baseUrl: String = "",
		val username: String = "",
		@SerialName("token_id")
		val tokenId: String = "",
		@SerialName("media_token_expires_at")
		val mediaTokenExpiresAt: Long = 0L,
		val enabled: Boolean = false,
		@SerialName("auth_enabled")
		val authEnabled: Boolean = false,
		@SerialName("display_name")
		val displayName: String = "",
		@SerialName("lan_base_url")
		val lanBaseUrl: String = "",
		@SerialName("auto_switch_lan")
		val autoSwitchLan: Boolean = true,
	)

	@Serializable
	private data class PersistedServerProfile(
		val id: String,
		val config: PersistedServerConfig = PersistedServerConfig(),
	)
	private val json = Json {
		ignoreUnknownKeys = true
		encodeDefaults = true
	}

	private val _profiles = MutableStateFlow<List<MeloServerProfile>>(emptyList())
	val profiles: StateFlow<List<MeloServerProfile>> = _profiles.asStateFlow()

	private val _activeProfileId = MutableStateFlow<String?>(null)
	val activeProfileId: StateFlow<String?> = _activeProfileId.asStateFlow()

	private val _config = MutableStateFlow(MeloServerConfig())
	val config: StateFlow<MeloServerConfig> = _config.asStateFlow()

	init {
		loadAndMigrateProfiles()
	}

	private val _searchHistory = MutableStateFlow(readHistory(KEY_SEARCH_HISTORY))
	val searchHistory: StateFlow<List<String>> = _searchHistory.asStateFlow()

	private val _librarySearchHistory = MutableStateFlow(readHistory(KEY_LIBRARY_SEARCH_HISTORY))
	val librarySearchHistory: StateFlow<List<String>> = _librarySearchHistory.asStateFlow()

	private val _studioThemePreset = MutableStateFlow(readStudioThemePreset())
	val studioThemePreset: StateFlow<String> = _studioThemePreset.asStateFlow()

	private val _liquidGlassOpacity = MutableStateFlow(readLiquidGlassOpacity())
	val liquidGlassOpacity: StateFlow<Float> = _liquidGlassOpacity.asStateFlow()

	private val _onboardingDismissed = MutableStateFlow(readOnboardingDismissed())
	val onboardingDismissed: StateFlow<Boolean> = _onboardingDismissed.asStateFlow()

	private val _continueListeningPrefs = MutableStateFlow(readContinueListeningPrefs())
	val continueListeningPrefs: StateFlow<MeloContinueListeningPrefs> = _continueListeningPrefs.asStateFlow()

	private val _resumeMinDurationSec = MutableStateFlow(_continueListeningPrefs.value.effectiveResumeMinDurationSec)
	val resumeMinDurationSec: StateFlow<Int> = _resumeMinDurationSec.asStateFlow()

	fun currentConfig(): MeloServerConfig = _config.value

	fun saveConfig(newConfig: MeloServerConfig): MeloServerConfig {
		val normalized = normalizeServerConfig(newConfig)
		val currentProfiles = _profiles.value
		val activeId = _activeProfileId.value
		val activeProfile = activeId?.let { id -> currentProfiles.firstOrNull { it.id == id } }
		if (activeProfile != null) {
			if (normalized.baseUrl.isNotBlank()) {
				val updatedProfiles = currentProfiles.map { profile ->
					if (profile.id == activeProfile.id) profile.copy(config = normalized) else profile
				}
				saveProfileSecrets(activeProfile.id, normalized, activeProfile.config)
				removeActiveOrphanSecrets()
				_profiles.value = updatedProfiles
				persistProfiles(updatedProfiles)
			} else {
				val remaining = currentProfiles.filterNot { it.id == activeProfile.id }
				saveActiveOrphanSecrets(normalized, previousInMemoryConfig = null)
				removeProfileSecrets(activeProfile.id)
				_profiles.value = remaining
				persistProfiles(remaining)
				_activeProfileId.value = null
				settings.remove(KEY_ACTIVE_PROFILE_ID)
			}
		} else if (normalized.baseUrl.isNotBlank()) {
			val newId = if (currentProfiles.isEmpty()) {
				DEFAULT_PROFILE_ID
			} else {
				generateUniqueProfileId(currentProfiles)
			}
			val updatedProfiles = currentProfiles + MeloServerProfile(id = newId, config = normalized)
			saveProfileSecrets(newId, normalized, previousInMemoryConfig = null)
			removeActiveOrphanSecrets()
			_profiles.value = updatedProfiles
			_activeProfileId.value = newId
			persistProfiles(updatedProfiles)
			settings.putString(KEY_ACTIVE_PROFILE_ID, newId)
		} else {
			saveActiveOrphanSecrets(normalized, previousInMemoryConfig = _config.value)
		}
		persistFlatMetadata(normalized)
		_config.value = normalized
		return normalized
	}

	fun updateConfig(transform: (MeloServerConfig) -> MeloServerConfig): MeloServerConfig {
		val updated = transform(_config.value)
		return saveConfig(updated)
	}

	fun setDisplayName(name: String): MeloServerConfig = updateConfig {
		it.copy(displayName = name.trim())
	}

	fun updateLanConfig(lanBaseUrl: String, autoSwitchLan: Boolean): MeloServerConfig = updateConfig {
		it.copy(
			lanBaseUrl = normalizeBaseUrl(lanBaseUrl),
			autoSwitchLan = autoSwitchLan,
		)
	}

	fun saveSession(
		baseUrl: String,
		username: String,
		bearerToken: String,
		tokenId: String,
		mediaToken: String,
		mediaTokenExpiresAt: Long,
		authEnabled: Boolean,
		enabled: Boolean = true,
		displayName: String? = null,
		profileId: String? = null,
		createNew: Boolean = false,
		lanBaseUrl: String? = null,
		autoSwitchLan: Boolean? = null,
	): MeloServerConfig {
		val cleanProfileId = profileId?.trim()?.takeIf { it.isNotEmpty() }
		val currentProfiles = _profiles.value
		val activeId = _activeProfileId.value
		val normalizedInputBaseUrl = normalizeBaseUrl(baseUrl)
		val existingTargetForEdit: MeloServerConfig? = when {
			createNew -> null
			cleanProfileId != null -> currentProfiles.firstOrNull { it.id == cleanProfileId }?.config
			activeId != null && currentProfiles.any { it.id == activeId } ->
				currentProfiles.firstOrNull { it.id == activeId }?.config
			else -> currentProfiles.firstOrNull {
				normalizedInputBaseUrl.isNotEmpty() &&
					it.config.baseUrl.equals(normalizedInputBaseUrl, ignoreCase = true)
			}?.config ?: if (currentProfiles.isEmpty()) _config.value else null
		}
		val resolvedDisplayName = displayName?.trim() ?: when {
			createNew -> ""
			cleanProfileId != null -> currentProfiles.firstOrNull { it.id == cleanProfileId }?.config?.displayName.orEmpty()
			else -> _config.value.displayName
		}
		val resolvedLanBaseUrl = lanBaseUrl?.let(::normalizeBaseUrl)
			?: existingTargetForEdit?.lanBaseUrl.orEmpty()
		val resolvedAutoSwitchLan = autoSwitchLan
			?: existingTargetForEdit?.autoSwitchLan
			?: true
		val normalized = normalizeServerConfig(
			MeloServerConfig(
				baseUrl = baseUrl,
				username = username.trim(),
				bearerToken = bearerToken.trim(),
				tokenId = tokenId.trim(),
				mediaToken = mediaToken.trim(),
				mediaTokenExpiresAt = mediaTokenExpiresAt,
				enabled = enabled,
				authEnabled = authEnabled,
				displayName = resolvedDisplayName,
				lanBaseUrl = resolvedLanBaseUrl,
				autoSwitchLan = resolvedAutoSwitchLan,
			)
		)
		if (normalized.baseUrl.isBlank()) {
			return saveConfig(normalized)
		}

		val targetId: String
		val updatedProfiles: List<MeloServerProfile>
		when {
			createNew -> {
				targetId = generateUniqueProfileId(currentProfiles)
				updatedProfiles = currentProfiles + MeloServerProfile(id = targetId, config = normalized)
			}
			cleanProfileId != null -> {
				targetId = cleanProfileId
				updatedProfiles = if (currentProfiles.any { it.id == cleanProfileId }) {
					currentProfiles.map { if (it.id == cleanProfileId) it.copy(config = normalized) else it }
				} else {
					currentProfiles + MeloServerProfile(id = cleanProfileId, config = normalized)
				}
			}
			activeId != null && currentProfiles.any { it.id == activeId } -> {
				targetId = activeId
				updatedProfiles = currentProfiles.map {
					if (it.id == activeId) it.copy(config = normalized) else it
				}
			}
			else -> {
				val matched = currentProfiles.firstOrNull {
					it.config.baseUrl.equals(normalized.baseUrl, ignoreCase = true)
				}
				if (matched != null) {
					targetId = matched.id
					updatedProfiles = currentProfiles.map {
						if (it.id == matched.id) it.copy(config = normalized) else it
					}
				} else {
					targetId = if (currentProfiles.isEmpty()) {
						DEFAULT_PROFILE_ID
					} else {
						generateUniqueProfileId(currentProfiles)
					}
					updatedProfiles = currentProfiles + MeloServerProfile(id = targetId, config = normalized)
				}
			}
		}

		val existingTargetConfig = currentProfiles.firstOrNull { it.id == targetId }?.config
		saveProfileSecrets(targetId, normalized, existingTargetConfig)
		removeActiveOrphanSecrets()
		_profiles.value = updatedProfiles
		_activeProfileId.value = targetId
		persistProfiles(updatedProfiles)
		settings.putString(KEY_ACTIVE_PROFILE_ID, targetId)
		persistFlatMetadata(normalized)
		_config.value = normalized
		return normalized
	}

	fun switchProfile(profileId: String): MeloServerConfig? {
		val target = _profiles.value.firstOrNull { it.id == profileId } ?: return null
		_activeProfileId.value = target.id
		settings.putString(KEY_ACTIVE_PROFILE_ID, target.id)
		persistFlatMetadata(target.config)
		_config.value = target.config
		return target.config
	}

	fun deleteProfile(profileId: String): MeloServerConfig {
		val currentProfiles = _profiles.value
		val remaining = currentProfiles.filterNot { it.id == profileId }
		if (remaining.size == currentProfiles.size) {
			return _config.value
		}
		removeProfileSecrets(profileId)
		_profiles.value = remaining
		persistProfiles(remaining)

		val currentActiveId = _activeProfileId.value
		if (currentActiveId == profileId || (currentActiveId != null && remaining.none { it.id == currentActiveId })) {
			if (remaining.isNotEmpty()) {
				val nextActive = remaining.first()
				_activeProfileId.value = nextActive.id
				settings.putString(KEY_ACTIVE_PROFILE_ID, nextActive.id)
				persistFlatMetadata(nextActive.config)
				_config.value = nextActive.config
				return nextActive.config
			} else {
				_activeProfileId.value = null
				settings.remove(KEY_ACTIVE_PROFILE_ID)
				removeActiveOrphanSecrets()
				val empty = MeloServerConfig()
				persistFlatMetadata(empty)
				_config.value = empty
				return empty
			}
		}
		return _config.value
	}

	fun updateMediaToken(mediaToken: String, expiresAt: Long): MeloServerConfig = updateConfig { current ->
		current.copy(
			mediaToken = mediaToken.trim(),
			mediaTokenExpiresAt = expiresAt,
		)
	}

	fun clearSession(keepServerUrl: Boolean = true): MeloServerConfig = updateConfig { current ->
		if (keepServerUrl) {
			current.copy(
				bearerToken = "",
				tokenId = "",
				mediaToken = "",
				mediaTokenExpiresAt = 0L,
				enabled = false,
			)
		} else {
			MeloServerConfig()
		}
	}

	fun reset() {
		_profiles.value.forEach { removeProfileSecrets(it.id) }
		removeProfileSecrets(DEFAULT_PROFILE_ID)
		removeActiveOrphanSecrets()
		_profiles.value = emptyList()
		_activeProfileId.value = null
		settings.remove(KEY_SERVER_PROFILES)
		settings.remove(KEY_ACTIVE_PROFILE_ID)
		val empty = MeloServerConfig()
		persistFlatMetadata(empty)
		_config.value = empty
	}

	fun recordSearchHistory(keyword: String, maxEntries: Int = MAX_SEARCH_HISTORY): List<String> =
		recordHistory(
			key = KEY_SEARCH_HISTORY,
			flow = _searchHistory,
			query = keyword,
			maxEntries = maxEntries,
		)

	fun removeSearchHistory(query: String) {
		removeHistory(
			key = KEY_SEARCH_HISTORY,
			flow = _searchHistory,
			query = query,
		)
	}

	fun clearSearchHistory() {
		clearHistory(key = KEY_SEARCH_HISTORY, flow = _searchHistory)
	}

	fun recordLibrarySearchHistory(query: String) {
		recordHistory(
			key = KEY_LIBRARY_SEARCH_HISTORY,
			flow = _librarySearchHistory,
			query = query,
			maxEntries = MAX_SEARCH_HISTORY,
		)
	}

	fun removeLibrarySearchHistory(query: String) {
		removeHistory(
			key = KEY_LIBRARY_SEARCH_HISTORY,
			flow = _librarySearchHistory,
			query = query,
		)
	}

	fun clearLibrarySearchHistory() {
		clearHistory(key = KEY_LIBRARY_SEARCH_HISTORY, flow = _librarySearchHistory)
	}

	fun setStudioThemePreset(preset: String) {
		val normalized = preset.trim().takeIf { it in SUPPORTED_THEME_PRESETS } ?: DEFAULT_STUDIO_THEME_PRESET
		settings.putString(KEY_STUDIO_THEME_PRESET, normalized)
		_studioThemePreset.value = normalized
	}

	fun setLiquidGlassOpacity(value: Float) {
		val sanitized = sanitizeLiquidGlassOpacity(value)
		if (_liquidGlassOpacity.value == sanitized && settings.hasKey(KEY_LIQUID_GLASS_OPACITY)) {
			return
		}
		settings.putFloat(KEY_LIQUID_GLASS_OPACITY, sanitized)
		_liquidGlassOpacity.value = sanitized
	}

	fun setOnboardingDismissed(dismissed: Boolean) {
		settings.putBoolean(KEY_ONBOARDING_DISMISSED, dismissed)
		_onboardingDismissed.value = dismissed
	}

	fun updateContinueListeningPrefs(
		transform: (MeloContinueListeningPrefs) -> MeloContinueListeningPrefs,
	): MeloContinueListeningPrefs {
		val previous = _continueListeningPrefs.value
		val candidate = transform(previous)
		val normalized = normalizeContinueListeningPrefs(candidate = candidate, previous = previous)
		persistContinueListeningPrefs(normalized)
		_continueListeningPrefs.value = normalized
		_resumeMinDurationSec.value = normalized.effectiveResumeMinDurationSec
		return normalized
	}

	fun setContinueListeningPrefs(prefs: MeloContinueListeningPrefs): MeloContinueListeningPrefs =
		updateContinueListeningPrefs { prefs }

	fun applyServerContinueListeningPreferences(
		patch: MeloPlayerPreferencesPatch,
	): MeloContinueListeningPrefs {
		val previous = _continueListeningPrefs.value
		val merged = MeloPlaybackProgressPolicy.mergePreferencesPatch(previous, patch)
		persistContinueListeningPrefs(merged)
		_continueListeningPrefs.value = merged
		_resumeMinDurationSec.value = merged.effectiveResumeMinDurationSec
		return merged
	}

	fun setResumeMinDurationSec(seconds: Int) {
		val sanitized = MeloPlaybackProgressPolicy.sanitizeResumeMinDurationSec(seconds)
		updateContinueListeningPrefs { current ->
			if (sanitized < 0) {
				current.copy(enabled = false, resumeMinDurationSec = -1)
			} else {
				current.copy(enabled = true, resumeMinDurationSec = sanitized)
			}
		}
	}

	private fun loadAndMigrateProfiles() {
		val legacyFlatBearer = settings.getString(KEY_BEARER_TOKEN, "").trim()
		val legacyFlatMedia = settings.getString(KEY_MEDIA_TOKEN, "").trim()
		val hasLegacyFlatPlaintext = settings.hasKey(KEY_BEARER_TOKEN) || settings.hasKey(KEY_MEDIA_TOKEN)
		val storedActiveBearer = readSecretSafely(SECRET_KEY_ACTIVE_BEARER_TOKEN)
		val storedActiveMedia = readSecretSafely(SECRET_KEY_ACTIVE_MEDIA_TOKEN)

		val rawProfiles = settings.getString(KEY_SERVER_PROFILES, "")
		val parsedProfiles = if (rawProfiles.isNotBlank()) {
			runCatching { json.decodeFromString<List<MeloServerProfile>>(rawProfiles) }
				.getOrDefault(emptyList())
				.mapNotNull { profile ->
					val cleanId = profile.id.trim()
					val normalizedCfg = normalizeServerConfig(profile.config)
					if (cleanId.isEmpty() || normalizedCfg.baseUrl.isBlank()) {
						null
					} else {
						MeloServerProfile(id = cleanId, config = normalizedCfg)
					}
				}
				.distinctBy { it.id }
		} else {
			emptyList()
		}

		if (parsedProfiles.isNotEmpty()) {
			val savedActiveId = settings.getString(KEY_ACTIVE_PROFILE_ID, "").trim().takeIf { it.isNotEmpty() }
			val activeId = parsedProfiles.firstOrNull { it.id == savedActiveId }?.id ?: parsedProfiles.first().id

			var allSecretMigrationsSucceeded = true
			var hadLegacyInlineTokens = rawProfiles.contains("\"bearer_token\"") || rawProfiles.contains("\"media_token\"")

			val hydratedProfiles = parsedProfiles.map { profile ->
				val legacyInlineBearer = profile.config.bearerToken.trim()
				val legacyInlineMedia = profile.config.mediaToken.trim()
				if (legacyInlineBearer.isNotEmpty() || legacyInlineMedia.isNotEmpty()) {
					hadLegacyInlineTokens = true
				}

				val storedBearer = readSecretSafely(bearerSecretKey(profile.id))
				val storedMedia = readSecretSafely(mediaSecretKey(profile.id))

				val fallbackFlatBearer = if (profile.id == activeId) {
					legacyFlatBearer.ifEmpty { storedActiveBearer }
				} else {
					""
				}
				val fallbackFlatMedia = if (profile.id == activeId) {
					legacyFlatMedia.ifEmpty { storedActiveMedia }
				} else {
					""
				}

				val resolvedBearer = when {
					storedBearer.isNotEmpty() -> storedBearer
					legacyInlineBearer.isNotEmpty() -> {
						if (!saveSecretSafely(bearerSecretKey(profile.id), legacyInlineBearer)) {
							allSecretMigrationsSucceeded = false
						}
						legacyInlineBearer
					}
					fallbackFlatBearer.isNotEmpty() -> {
						if (!saveSecretSafely(bearerSecretKey(profile.id), fallbackFlatBearer)) {
							allSecretMigrationsSucceeded = false
						}
						fallbackFlatBearer
					}
					else -> ""
				}

				val resolvedMedia = when {
					storedMedia.isNotEmpty() -> storedMedia
					legacyInlineMedia.isNotEmpty() -> {
						if (!saveSecretSafely(mediaSecretKey(profile.id), legacyInlineMedia)) {
							allSecretMigrationsSucceeded = false
						}
						legacyInlineMedia
					}
					fallbackFlatMedia.isNotEmpty() -> {
						if (!saveSecretSafely(mediaSecretKey(profile.id), fallbackFlatMedia)) {
							allSecretMigrationsSucceeded = false
						}
						fallbackFlatMedia
					}
					else -> ""
				}

				profile.copy(
					config = profile.config.copy(
						bearerToken = resolvedBearer,
						mediaToken = resolvedMedia,
					)
				)
			}

			val activeProfile = hydratedProfiles.firstOrNull { it.id == activeId } ?: hydratedProfiles.first()
			_profiles.value = hydratedProfiles
			_activeProfileId.value = activeProfile.id
			_config.value = activeProfile.config
			if (savedActiveId != activeProfile.id) {
				settings.putString(KEY_ACTIVE_PROFILE_ID, activeProfile.id)
			}
			if (allSecretMigrationsSucceeded) {
				if (hadLegacyInlineTokens) {
					persistProfiles(hydratedProfiles)
				}
				if (hasLegacyFlatPlaintext) {
					scrubLegacyPlaintextFlatTokens()
				}
				if (storedActiveBearer.isNotEmpty() || storedActiveMedia.isNotEmpty()) {
					removeActiveOrphanSecrets()
				}
			}
			return
		}

		val effectiveFlatBearer = storedActiveBearer.ifEmpty { legacyFlatBearer }
		val effectiveFlatMedia = storedActiveMedia.ifEmpty { legacyFlatMedia }
		val legacyConfig = readPersistedFlatMetadata(
			bearerToken = effectiveFlatBearer,
			mediaToken = effectiveFlatMedia,
		)

		if (legacyConfig.baseUrl.isNotBlank()) {
			val migrated = MeloServerProfile(id = DEFAULT_PROFILE_ID, config = legacyConfig)
			val initialProfiles = listOf(migrated)
			val secretsSaved = runCatching {
				saveProfileSecrets(DEFAULT_PROFILE_ID, legacyConfig, previousInMemoryConfig = null)
			}.isSuccess
			_profiles.value = initialProfiles
			_activeProfileId.value = DEFAULT_PROFILE_ID
			_config.value = legacyConfig
			if (secretsSaved) {
				persistProfiles(initialProfiles)
				settings.putString(KEY_ACTIVE_PROFILE_ID, DEFAULT_PROFILE_ID)
				persistFlatMetadata(legacyConfig)
				removeActiveOrphanSecrets()
			}
		} else {
			var orphanMigrated = true
			if (storedActiveBearer.isEmpty() && legacyFlatBearer.isNotEmpty()) {
				orphanMigrated = saveSecretSafely(SECRET_KEY_ACTIVE_BEARER_TOKEN, legacyFlatBearer) && orphanMigrated
			}
			if (storedActiveMedia.isEmpty() && legacyFlatMedia.isNotEmpty()) {
				orphanMigrated = saveSecretSafely(SECRET_KEY_ACTIVE_MEDIA_TOKEN, legacyFlatMedia) && orphanMigrated
			}
			if (orphanMigrated && hasLegacyFlatPlaintext) {
				scrubLegacyPlaintextFlatTokens()
			}
			_profiles.value = emptyList()
			_activeProfileId.value = null
			_config.value = legacyConfig
		}
	}

	private fun normalizeServerConfig(cfg: MeloServerConfig): MeloServerConfig = cfg.copy(
		baseUrl = normalizeBaseUrl(cfg.baseUrl),
		bearerToken = cfg.bearerToken.trim(),
		mediaToken = cfg.mediaToken.trim(),
		displayName = cfg.displayName.trim(),
		lanBaseUrl = normalizeBaseUrl(cfg.lanBaseUrl),
	)

	private fun generateUniqueProfileId(existing: List<MeloServerProfile>): String {
		val existingIds = existing.mapTo(mutableSetOf()) { it.id }
		val ts = Clock.System.now().toEpochMilliseconds()
		var suffix = existing.size + 1
		var candidate = "srv-$ts-$suffix"
		while (candidate in existingIds) {
			suffix++
			candidate = "srv-$ts-$suffix"
		}
		return candidate
	}

	private fun readPersistedFlatMetadata(
		bearerToken: String,
		mediaToken: String,
	): MeloServerConfig {
		val baseUrl = normalizeBaseUrl(settings.getString(KEY_BASE_URL, ""))
		val username = settings.getString(KEY_USERNAME, "")
		val tokenId = settings.getString(KEY_TOKEN_ID, "")
		val mediaTokenExpiresAt = settings.getLong(KEY_MEDIA_TOKEN_EXPIRES_AT, 0L)
		val enabled = settings.getBoolean(KEY_ENABLED, false)
		val authEnabled = settings.getBoolean(KEY_AUTH_ENABLED, bearerToken.isNotBlank())
		val displayName = settings.getString(KEY_DISPLAY_NAME, "").trim()
		val lanBaseUrl = normalizeBaseUrl(settings.getString(KEY_LAN_BASE_URL, ""))
		val autoSwitchLan = settings.getBoolean(KEY_AUTO_SWITCH_LAN, true)
		return MeloServerConfig(
			baseUrl = baseUrl,
			username = username,
			bearerToken = bearerToken,
			tokenId = tokenId,
			mediaToken = mediaToken,
			mediaTokenExpiresAt = mediaTokenExpiresAt,
			enabled = enabled,
			authEnabled = authEnabled,
			displayName = displayName,
			lanBaseUrl = lanBaseUrl,
			autoSwitchLan = autoSwitchLan,
		)
	}

	private fun persistFlatMetadata(cfg: MeloServerConfig) {
		settings.putString(KEY_BASE_URL, cfg.baseUrl)
		settings.putString(KEY_USERNAME, cfg.username)
		settings.putString(KEY_TOKEN_ID, cfg.tokenId)
		settings.putLong(KEY_MEDIA_TOKEN_EXPIRES_AT, cfg.mediaTokenExpiresAt)
		settings.putBoolean(KEY_ENABLED, cfg.enabled)
		settings.putBoolean(KEY_AUTH_ENABLED, cfg.authEnabled)
		settings.putString(KEY_DISPLAY_NAME, cfg.displayName.trim())
		settings.putString(KEY_LAN_BASE_URL, normalizeBaseUrl(cfg.lanBaseUrl))
		settings.putBoolean(KEY_AUTO_SWITCH_LAN, cfg.autoSwitchLan)
		scrubLegacyPlaintextFlatTokens()
	}

	private fun scrubLegacyPlaintextFlatTokens() {
		settings.remove(KEY_BEARER_TOKEN)
		settings.remove(KEY_MEDIA_TOKEN)
	}

	private fun persistProfiles(profiles: List<MeloServerProfile>) {
		if (profiles.isEmpty()) {
			settings.remove(KEY_SERVER_PROFILES)
			return
		}
		val sanitized = profiles.map { profile ->
			PersistedServerProfile(
				id = profile.id,
				config = PersistedServerConfig(
					baseUrl = profile.config.baseUrl,
					username = profile.config.username,
					tokenId = profile.config.tokenId,
					mediaTokenExpiresAt = profile.config.mediaTokenExpiresAt,
					enabled = profile.config.enabled,
					authEnabled = profile.config.authEnabled,
					displayName = profile.config.displayName.trim(),
					lanBaseUrl = normalizeBaseUrl(profile.config.lanBaseUrl),
					autoSwitchLan = profile.config.autoSwitchLan,
				),
			)
		}
		runCatching {
			settings.putString(KEY_SERVER_PROFILES, json.encodeToString(sanitized))
		}
	}

	private fun readSecretSafely(key: String): String =
		runCatching { secretStorage.getSecret(key)?.trim().orEmpty() }.getOrDefault("")

	private fun snapshotStoredSecret(key: String, inMemoryFallback: String?): String? =
		runCatching {
			secretStorage.getSecret(key)?.trim()?.takeIf { it.isNotEmpty() }
		}.getOrNull() ?: inMemoryFallback?.trim()?.takeIf { it.isNotEmpty() }

	private fun restoreSecretBestEffort(key: String, previousValue: String?) {
		runCatching {
			if (previousValue.isNullOrEmpty()) {
				secretStorage.removeSecret(key)
			} else {
				secretStorage.putSecret(key, previousValue)
			}
		}
	}

	private fun saveSecretSafely(key: String, value: String): Boolean = runCatching {
		val clean = value.trim()
		if (clean.isEmpty()) {
			secretStorage.removeSecret(key)
		} else {
			secretStorage.putSecret(key, clean)
		}
	}.isSuccess

	private fun removeSecretSafely(key: String) {
		runCatching { secretStorage.removeSecret(key) }
	}

	private fun saveSecretPairOrThrow(
		bearerKey: String,
		mediaKey: String,
		cfg: MeloServerConfig,
		previousInMemoryConfig: MeloServerConfig?,
	) {
		val cleanBearer = cfg.bearerToken.trim()
		val cleanMedia = cfg.mediaToken.trim()

		when {
			cleanBearer.isNotEmpty() && cleanMedia.isNotEmpty() -> {
				val previousBearer = snapshotStoredSecret(bearerKey, previousInMemoryConfig?.bearerToken)
				try {
					secretStorage.putSecret(bearerKey, cleanBearer)
				} catch (e: Exception) {
					throw MeloSecretStorageException("Failed to save bearer token to secure storage", e)
				}
				try {
					secretStorage.putSecret(mediaKey, cleanMedia)
				} catch (e: Exception) {
					restoreSecretBestEffort(bearerKey, previousBearer)
					throw MeloSecretStorageException("Failed to save media token to secure storage", e)
				}
			}

			cleanBearer.isNotEmpty() -> {
				try {
					secretStorage.putSecret(bearerKey, cleanBearer)
				} catch (e: Exception) {
					throw MeloSecretStorageException("Failed to save bearer token to secure storage", e)
				}
				removeSecretSafely(mediaKey)
			}

			cleanMedia.isNotEmpty() -> {
				try {
					secretStorage.putSecret(mediaKey, cleanMedia)
				} catch (e: Exception) {
					throw MeloSecretStorageException("Failed to save media token to secure storage", e)
				}
				removeSecretSafely(bearerKey)
			}

			else -> {
				removeSecretSafely(bearerKey)
				removeSecretSafely(mediaKey)
			}
		}
	}

	private fun saveProfileSecrets(
		profileId: String,
		cfg: MeloServerConfig,
		previousInMemoryConfig: MeloServerConfig? = null,
	) {
		saveSecretPairOrThrow(
			bearerKey = bearerSecretKey(profileId),
			mediaKey = mediaSecretKey(profileId),
			cfg = cfg,
			previousInMemoryConfig = previousInMemoryConfig,
		)
	}

	private fun removeProfileSecrets(profileId: String) {
		removeSecretSafely(bearerSecretKey(profileId))
		removeSecretSafely(mediaSecretKey(profileId))
	}

	private fun saveActiveOrphanSecrets(
		cfg: MeloServerConfig,
		previousInMemoryConfig: MeloServerConfig? = null,
	) {
		saveSecretPairOrThrow(
			bearerKey = SECRET_KEY_ACTIVE_BEARER_TOKEN,
			mediaKey = SECRET_KEY_ACTIVE_MEDIA_TOKEN,
			cfg = cfg,
			previousInMemoryConfig = previousInMemoryConfig,
		)
	}

	private fun removeActiveOrphanSecrets() {
		removeSecretSafely(SECRET_KEY_ACTIVE_BEARER_TOKEN)
		removeSecretSafely(SECRET_KEY_ACTIVE_MEDIA_TOKEN)
	}

	private fun recordHistory(
		key: String,
		flow: MutableStateFlow<List<String>>,
		query: String,
		maxEntries: Int,
	): List<String> {
		val trimmed = query.trim()
		if (trimmed.isEmpty()) return flow.value
		val next = (listOf(trimmed) + flow.value.filterNot { it.trim().equals(trimmed, ignoreCase = true) })
			.take(maxEntries.coerceAtLeast(1))
		flow.value = next
		persistHistory(key, next)
		return next
	}

	private fun removeHistory(
		key: String,
		flow: MutableStateFlow<List<String>>,
		query: String,
	) {
		val trimmed = query.trim()
		if (trimmed.isEmpty()) return
		val current = flow.value
		val next = current.filterNot { it.trim().equals(trimmed, ignoreCase = true) }
		if (next == current) return
		flow.value = next
		persistHistory(key, next)
	}

	private fun clearHistory(
		key: String,
		flow: MutableStateFlow<List<String>>,
	) {
		flow.value = emptyList()
		settings.remove(key)
	}

	private fun readHistory(key: String): List<String> {
		val raw = settings.getString(key, "")
		if (raw.isBlank()) return emptyList()
		return runCatching { json.decodeFromString<List<String>>(raw) }
			.getOrDefault(emptyList())
			.map { it.trim() }
			.filter { it.isNotEmpty() }
	}

	private fun persistHistory(key: String, entries: List<String>) {
		if (entries.isEmpty()) {
			settings.remove(key)
			return
		}
		runCatching {
			settings.putString(key, json.encodeToString(entries))
		}
	}

	private fun readStudioThemePreset(): String {
		val raw = settings.getString(KEY_STUDIO_THEME_PRESET, DEFAULT_STUDIO_THEME_PRESET)
		return raw.trim().takeIf { it in SUPPORTED_THEME_PRESETS } ?: DEFAULT_STUDIO_THEME_PRESET
	}

	private fun readLiquidGlassOpacity(): Float {
		val raw = settings.getFloat(KEY_LIQUID_GLASS_OPACITY, DEFAULT_LIQUID_GLASS_OPACITY)
		return sanitizeLiquidGlassOpacity(raw)
	}

	private fun readOnboardingDismissed(): Boolean {
		return settings.getBoolean(KEY_ONBOARDING_DISMISSED, false)
	}

	private fun readContinueListeningPrefs(): MeloContinueListeningPrefs {
		val hasStoredResume = settings.hasKey(KEY_RESUME_MIN_DURATION_SEC)
		val storedResume = if (hasStoredResume) {
			MeloPlaybackProgressPolicy.sanitizeResumeMinDurationSec(
				settings.getInt(
					KEY_RESUME_MIN_DURATION_SEC,
					MeloPlaybackProgressPolicy.DEFAULT_RESUME_MIN_DURATION_SEC,
				)
			)
		} else {
			MeloPlaybackProgressPolicy.DEFAULT_RESUME_MIN_DURATION_SEC
		}
		val hasStoredEnabled = settings.hasKey(KEY_CONTINUE_LISTENING_ENABLED)
		val storedEnabled = if (hasStoredEnabled) {
			settings.getBoolean(KEY_CONTINUE_LISTENING_ENABLED, true)
		} else {
			storedResume >= 0
		}
		val hasStoredLastActive = settings.hasKey(KEY_LAST_ACTIVE_RESUME_MIN_DURATION_SEC)
		val storedLastActive = if (hasStoredLastActive) {
			settings.getInt(
				KEY_LAST_ACTIVE_RESUME_MIN_DURATION_SEC,
				MeloPlaybackProgressPolicy.DEFAULT_RESUME_MIN_DURATION_SEC,
			).takeIf { it >= 0 }?.let { MeloPlaybackProgressPolicy.sanitizeResumeMinDurationSec(it) }
		} else {
			null
		}
		val showLibraryEntry = settings.getBoolean(KEY_CONTINUE_LISTENING_SHOW_ENTRY, true)
		val autoResumeOnPlay = settings.getBoolean(KEY_CONTINUE_LISTENING_AUTO_RESUME, true)
		val recordOnManualSkip = settings.getBoolean(KEY_CONTINUE_LISTENING_RECORD_ON_SKIP, false)
		val minRecordPositionSec = MeloPlaybackProgressPolicy.sanitizeMinRecordPositionSec(
			if (settings.hasKey(KEY_CONTINUE_LISTENING_MIN_POSITION_SEC)) {
				settings.getInt(
					KEY_CONTINUE_LISTENING_MIN_POSITION_SEC,
					MeloPlaybackProgressPolicy.DEFAULT_MIN_RECORD_POSITION_SEC,
				)
			} else {
				null
			}
		)

		val isEnabled = storedEnabled && storedResume >= 0
		return if (isEnabled) {
			MeloContinueListeningPrefs(
				enabled = true,
				resumeMinDurationSec = storedResume,
				lastActiveResumeMinDurationSec = storedResume,
				showLibraryEntry = showLibraryEntry,
				autoResumeOnPlay = autoResumeOnPlay,
				recordOnManualSkip = recordOnManualSkip,
				minRecordPositionSec = minRecordPositionSec,
			)
		} else {
			val lastActive = storedLastActive
				?: storedResume.takeIf { it >= 0 }
				?: MeloPlaybackProgressPolicy.DEFAULT_RESUME_MIN_DURATION_SEC
			MeloContinueListeningPrefs(
				enabled = false,
				resumeMinDurationSec = -1,
				lastActiveResumeMinDurationSec = lastActive,
				showLibraryEntry = showLibraryEntry,
				autoResumeOnPlay = autoResumeOnPlay,
				recordOnManualSkip = recordOnManualSkip,
				minRecordPositionSec = minRecordPositionSec,
			)
		}
	}

	private fun normalizeContinueListeningPrefs(
		candidate: MeloContinueListeningPrefs,
		previous: MeloContinueListeningPrefs,
	): MeloContinueListeningPrefs {
		val sanitizedMinPos = MeloPlaybackProgressPolicy.sanitizeMinRecordPositionSec(candidate.minRecordPositionSec)
		val sanitizedResume = MeloPlaybackProgressPolicy.sanitizeResumeMinDurationSec(candidate.resumeMinDurationSec)
		val prevEnabled = previous.isFeatureEnabled
		val fallbackLastActiveOnDisable = when {
			previous.resumeMinDurationSec >= 0 ->
				MeloPlaybackProgressPolicy.sanitizeResumeMinDurationSec(previous.resumeMinDurationSec)
			candidate.lastActiveResumeMinDurationSec >= 0 ->
				MeloPlaybackProgressPolicy.sanitizeResumeMinDurationSec(candidate.lastActiveResumeMinDurationSec)
			previous.lastActiveResumeMinDurationSec >= 0 ->
				MeloPlaybackProgressPolicy.sanitizeResumeMinDurationSec(previous.lastActiveResumeMinDurationSec)
			else -> MeloPlaybackProgressPolicy.DEFAULT_RESUME_MIN_DURATION_SEC
		}
		val fallbackLastActiveWhenDisabled = when {
			candidate.lastActiveResumeMinDurationSec >= 0 ->
				MeloPlaybackProgressPolicy.sanitizeResumeMinDurationSec(candidate.lastActiveResumeMinDurationSec)
			previous.lastActiveResumeMinDurationSec >= 0 ->
				MeloPlaybackProgressPolicy.sanitizeResumeMinDurationSec(previous.lastActiveResumeMinDurationSec)
			else -> MeloPlaybackProgressPolicy.DEFAULT_RESUME_MIN_DURATION_SEC
		}

		return when {
			// Explicitly enabled with a valid non-negative threshold
			candidate.enabled && sanitizedResume >= 0 -> candidate.copy(
				enabled = true,
				resumeMinDurationSec = sanitizedResume,
				lastActiveResumeMinDurationSec = sanitizedResume,
				minRecordPositionSec = sanitizedMinPos,
			)
			// Previously enabled, user set resumeMinDurationSec < 0 ("关闭") -> disable & remember last active
			prevEnabled && candidate.enabled && sanitizedResume < 0 -> candidate.copy(
				enabled = false,
				resumeMinDurationSec = -1,
				lastActiveResumeMinDurationSec = fallbackLastActiveOnDisable,
				minRecordPositionSec = sanitizedMinPos,
			)
			// Previously enabled, user set enabled = false -> disable & remember last active
			prevEnabled && !candidate.enabled -> candidate.copy(
				enabled = false,
				resumeMinDurationSec = -1,
				lastActiveResumeMinDurationSec = fallbackLastActiveOnDisable,
				minRecordPositionSec = sanitizedMinPos,
			)
			// Previously disabled, user set enabled = true (with resumeMinDurationSec still < 0) -> restore last active
			!prevEnabled && candidate.enabled && sanitizedResume < 0 -> {
				val restored = fallbackLastActiveWhenDisabled
				candidate.copy(
					enabled = true,
					resumeMinDurationSec = restored,
					lastActiveResumeMinDurationSec = restored,
					minRecordPositionSec = sanitizedMinPos,
				)
			}
			// Previously disabled, user directly selected a non-negative duration threshold -> auto-enable & update last active
			!prevEnabled && !candidate.enabled && sanitizedResume >= 0 -> candidate.copy(
				enabled = true,
				resumeMinDurationSec = sanitizedResume,
				lastActiveResumeMinDurationSec = sanitizedResume,
				minRecordPositionSec = sanitizedMinPos,
			)
			// Previously disabled and remains disabled
			else -> candidate.copy(
				enabled = false,
				resumeMinDurationSec = -1,
				lastActiveResumeMinDurationSec = fallbackLastActiveWhenDisabled,
				minRecordPositionSec = sanitizedMinPos,
			)
		}
	}

	private fun persistContinueListeningPrefs(prefs: MeloContinueListeningPrefs) {
		val isEnabled = prefs.isFeatureEnabled
		val effectiveResume = prefs.effectiveResumeMinDurationSec
		val cleanLastActive = prefs.lastActiveResumeMinDurationSec.takeIf { it >= 0 }
			?.let { MeloPlaybackProgressPolicy.sanitizeResumeMinDurationSec(it) }
			?: MeloPlaybackProgressPolicy.DEFAULT_RESUME_MIN_DURATION_SEC
		val cleanMinPos = MeloPlaybackProgressPolicy.sanitizeMinRecordPositionSec(prefs.minRecordPositionSec)
		settings.putBoolean(KEY_CONTINUE_LISTENING_ENABLED, isEnabled)
		settings.putInt(KEY_RESUME_MIN_DURATION_SEC, effectiveResume)
		settings.putInt(KEY_LAST_ACTIVE_RESUME_MIN_DURATION_SEC, cleanLastActive)
		settings.putBoolean(KEY_CONTINUE_LISTENING_SHOW_ENTRY, prefs.showLibraryEntry)
		settings.putBoolean(KEY_CONTINUE_LISTENING_AUTO_RESUME, prefs.autoResumeOnPlay)
		settings.putBoolean(KEY_CONTINUE_LISTENING_RECORD_ON_SKIP, prefs.recordOnManualSkip)
		settings.putInt(KEY_CONTINUE_LISTENING_MIN_POSITION_SEC, cleanMinPos)
	}

	companion object {
		const val MAX_SEARCH_HISTORY = 20
		const val KEY_SERVER_PROFILES = "melokeep.server_profiles"
		const val KEY_ACTIVE_PROFILE_ID = "melokeep.active_profile_id"
		private const val DEFAULT_PROFILE_ID = "default"
		private const val KEY_BASE_URL = "melokeep.base_url"
		private const val KEY_USERNAME = "melokeep.username"
		internal const val KEY_BEARER_TOKEN = "melokeep.bearer_token"
		private const val KEY_TOKEN_ID = "melokeep.token_id"
		internal const val KEY_MEDIA_TOKEN = "melokeep.media_token"
		private const val KEY_MEDIA_TOKEN_EXPIRES_AT = "melokeep.media_token_expires_at"
		private const val KEY_ENABLED = "melokeep.enabled"
		private const val KEY_AUTH_ENABLED = "melokeep.auth_enabled"
		private const val KEY_DISPLAY_NAME = "melokeep.display_name"
		private const val KEY_LAN_BASE_URL = "melokeep.lan_base_url"
		private const val KEY_AUTO_SWITCH_LAN = "melokeep.auto_switch_lan"
		internal const val SECRET_KEY_ACTIVE_BEARER_TOKEN = "melokeep.secret.active.bearer_token"
		internal const val SECRET_KEY_ACTIVE_MEDIA_TOKEN = "melokeep.secret.active.media_token"

		internal fun bearerSecretKey(profileId: String): String =
			"melokeep.secret.profile.$profileId.bearer_token"

		internal fun mediaSecretKey(profileId: String): String =
			"melokeep.secret.profile.$profileId.media_token"
		private const val KEY_SEARCH_HISTORY = "melokeep.search_history"
		private const val KEY_LIBRARY_SEARCH_HISTORY = "melo_library_search_history"
		private const val KEY_STUDIO_THEME_PRESET = "melo_studio_theme_preset"
		const val DEFAULT_LIQUID_GLASS_OPACITY = 0.70f
		const val MIN_LIQUID_GLASS_OPACITY = 0.35f
		const val MAX_LIQUID_GLASS_OPACITY = 0.95f
		const val KEY_LIQUID_GLASS_OPACITY = "melo_liquid_glass_opacity"
		private const val KEY_ONBOARDING_DISMISSED = "melo_onboarding_dismissed"
		internal const val KEY_CONTINUE_LISTENING_ENABLED = "melo_continue_listening_enabled"
		internal const val KEY_RESUME_MIN_DURATION_SEC = "melo_resume_min_duration_sec"
		internal const val KEY_LAST_ACTIVE_RESUME_MIN_DURATION_SEC = "melo_last_active_resume_min_duration_sec"
		internal const val KEY_CONTINUE_LISTENING_SHOW_ENTRY = "melo_continue_listening_show_entry"
		internal const val KEY_CONTINUE_LISTENING_AUTO_RESUME = "melo_continue_listening_auto_resume"
		internal const val KEY_CONTINUE_LISTENING_RECORD_ON_SKIP = "melo_continue_listening_record_on_skip"
		internal const val KEY_CONTINUE_LISTENING_MIN_POSITION_SEC = "melo_continue_listening_min_position_sec"
		private const val DEFAULT_STUDIO_THEME_PRESET = "obsidian"
		private val SUPPORTED_THEME_PRESETS = setOf(
			"obsidian",
			"vinyl-gold",
			"midnight-aurora",
			"cyber-amethyst",
			"liquid-dark",
			"pure-light",
			"warm-vinyl",
			"nordic-frost",
			"rose-mist",
			"liquid-glass",
			"dynamic",
		)

		fun sanitizeLiquidGlassOpacity(value: Float): Float {
			if (!value.isFinite()) return DEFAULT_LIQUID_GLASS_OPACITY
			val clamped = value.coerceIn(MIN_LIQUID_GLASS_OPACITY, MAX_LIQUID_GLASS_OPACITY)
			return round(clamped * 100f) / 100f
		}

		fun normalizeBaseUrl(raw: String): String {
			var cleaned = buildString(raw.length) {
				for (ch in raw) {
					when {
						ch == '\uFF1A' -> append(':')
						ch == '\uFF0F' -> append('/')
						ch.isISOControl() -> {}
						ch == '\u200B' || ch == '\u200C' || ch == '\u200D' || ch == '\uFEFF' -> {}
						else -> append(ch)
					}
				}
			}.trim()
			if (cleaned.isEmpty()) return ""

			cleaned = cleaned.substringBefore('#').substringBefore('?').trim()
			if (cleaned.isEmpty()) return ""

			val schemeSepIdx = cleaned.indexOf("://")
			val explicitScheme: String?
			val remainder: String
			if (schemeSepIdx >= 0) {
				explicitScheme = cleaned.substring(0, schemeSepIdx).trim().lowercase()
				if (explicitScheme.isEmpty()) return ""
				remainder = cleaned.substring(schemeSepIdx + 3).trimStart('/')
			} else {
				explicitScheme = null
				remainder = cleaned
			}
			if (remainder.isEmpty()) return ""

			val slashIdx = remainder.indexOf('/')
			val rawHostPort = if (slashIdx >= 0) remainder.substring(0, slashIdx) else remainder
			val rawPath = if (slashIdx >= 0) remainder.substring(slashIdx) else ""
			val lowerHostPort = rawHostPort.trim().lowercase()
			if (lowerHostPort.isEmpty()) return ""
			val cleanHostPort = if (lowerHostPort.count { it == ':' } == 1 && lowerHostPort.endsWith(':')) {
				lowerHostPort.dropLast(1)
			} else {
				lowerHostPort
			}
			if (cleanHostPort.isEmpty()) return ""

			var path = rawPath.trimEnd('/')
			while (true) {
				val stripped = when {
					path.endsWith("/api/health", ignoreCase = true) -> path.dropLast("/api/health".length)
					path.endsWith("/index.html", ignoreCase = true) -> path.dropLast("/index.html".length)
					path.endsWith("/login", ignoreCase = true) -> path.dropLast("/login".length)
					else -> break
				}
				path = stripped.trimEnd('/')
			}

			val scheme = explicitScheme ?: if (isDirectOrLanHostPort(cleanHostPort)) "http" else "https"
			return "$scheme://$cleanHostPort$path"
		}

		private fun isDirectOrLanHostPort(hostPort: String): Boolean {
			val authority = hostPort.substringAfterLast('@')
			if (authority.startsWith("[")) return true
			if (authority.count { it == ':' } >= 2) return true

			val colonIdx = authority.lastIndexOf(':')
			val host: String
			val port: Int?
			if (colonIdx >= 0) {
				host = authority.substring(0, colonIdx)
				port = authority.substring(colonIdx + 1).toIntOrNull()
			} else {
				host = authority
				port = null
			}
			if (isIpv4Address(host)) return true
			if (host == "localhost" || host.endsWith(".localhost")) return true
			if (host.endsWith(".local") || host.endsWith(".lan")) return true
			if (port != null && port != 443) return true
			return false
		}

		private fun isIpv4Address(host: String): Boolean {
			val parts = host.split('.')
			if (parts.size != 4) return false
			return parts.all { part ->
				part.length in 1..3 &&
					part.all { it.isDigit() } &&
					(part.toIntOrNull() in 0..255)
			}
		}
	}
}
