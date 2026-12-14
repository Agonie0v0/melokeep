package io.github.agonie0v0.melokeep.shared

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.encodeURLParameter
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.LineEnding
import io.ktor.utils.io.readLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Clock

internal val meloJson = Json {
	ignoreUnknownKeys = true
	isLenient = true
	coerceInputValues = true
	encodeDefaults = true
	explicitNulls = false
}

class MeloKeepApiClient(
	val settingsStore: MeloSettingsStore,
	httpClientEngine: HttpClientEngine? = null,
	private val nowEpochSeconds: () -> Long = { Clock.System.now().epochSeconds },
	private val httpClientEngineFactory: (() -> HttpClientEngine)? = null,
	private val effectiveBaseUrlProvider: (() -> String)? = null,
) {
	private val fixedEngine: HttpClientEngine? = httpClientEngine

	private val _connectionHealth = MutableStateFlow(
		initialHealthForConfig(settingsStore.currentConfig())
	)
	val connectionHealth: StateFlow<MeloConnectionHealth> = _connectionHealth.asStateFlow()

	@kotlin.concurrent.Volatile
	private var httpClient: HttpClient = buildHttpClient()

	private fun buildHttpClient(): HttpClient {
		val engine = httpClientEngineFactory?.invoke() ?: fixedEngine ?: createPlatformHttpClientEngine()
		return HttpClient(engine) {
			expectSuccess = false
			followRedirects = false
			install(ContentNegotiation) {
				json(meloJson)
			}
			install(HttpTimeout) {
				connectTimeoutMillis = 15_000L
				socketTimeoutMillis = 120_000L
				requestTimeoutMillis = 120_000L
			}
		}
	}

	fun refreshHttpClient() {
		val previous = httpClient
		httpClient = buildHttpClient()
		if (fixedEngine == null || httpClientEngineFactory != null) {
			runCatching { previous.close() }
		}
	}

	fun close() {
		httpClient.close()
	}

	fun currentEffectiveBaseUrl(): String {
		val provided = effectiveBaseUrlProvider?.invoke()
			?.let { MeloSettingsStore.normalizeBaseUrl(it) }
			?.trimEnd('/')
			.orEmpty()
		if (provided.isNotEmpty()) {
			return provided
		}
		return settingsStore.currentConfig().baseUrl.trimEnd('/')
	}

	suspend fun probeServer(baseUrl: String? = null): MeloProbeResult {
		val rawInput = (baseUrl ?: currentEffectiveBaseUrl())
			.replace('\uFF1A', ':')
			.replace('\uFF0F', '/')
			.trim()
		val normalized = MeloSettingsStore.normalizeBaseUrl(rawInput)
		if (normalized.isEmpty()) {
			throw MeloApiException(
				0,
				if (baseUrl != null) "请输入 MeloKeep 服务器地址" else "尚未配置 MeloKeep 服务器地址",
			)
		}
		val hasExplicitScheme = rawInput.contains("://")
		val candidates = if (!hasExplicitScheme && normalized.startsWith("https://")) {
			listOf(normalized, "http://" + normalized.removePrefix("https://"))
		} else {
			listOf(normalized)
		}

		var primaryFailure: MeloApiException? = null
		for ((index, candidateBase) in candidates.withIndex()) {
			try {
				return probeSingleCandidate(candidateBase)
			} catch (e: CancellationException) {
				throw e
			} catch (e: MeloApiException) {
				// Non-zero HTTP status indicates an HTTP server responded; do not downgrade HTTPS to HTTP.
				if (e.statusCode > 0) {
					throw e
				}
				if (primaryFailure == null) {
					primaryFailure = e
				}
				if (index == candidates.lastIndex) {
					throw primaryFailure
				}
			} catch (e: Throwable) {
				val url = "$candidateBase/api/health"
				val wrapped = MeloApiException(
					statusCode = 0,
					message = buildNetworkErrorMessage(url, e),
					detail = buildTechnicalNetworkDetail(url, e),
				)
				if (primaryFailure == null) {
					primaryFailure = wrapped
				}
				if (index == candidates.lastIndex) {
					throw primaryFailure
				}
			}
		}
		throw primaryFailure ?: MeloApiException(0, "无法连接服务器 ($normalized/api/health)")
	}

	private suspend fun probeSingleCandidate(candidateBase: String): MeloProbeResult {
		val initialUrl = "$candidateBase/api/health"
		val storedBaseUrl = settingsStore.currentConfig().baseUrl
		var currentUrl = initialUrl
		var response: HttpResponse? = null
		for (hop in 0..MAX_REDIRECT_HOPS) {
			val tokenForHop = if (shouldForwardBearerToken(currentUrl, storedBaseUrl)) null else ""
			val res = try {
				httpClient.get(currentUrl) {
					applyMeloHeaders(tokenOverride = tokenForHop)
				}
			} catch (e: CancellationException) {
				throw e
			} catch (e: Throwable) {
				throw MeloApiException(
					statusCode = 0,
					message = buildNetworkErrorMessage(currentUrl, e),
					detail = buildTechnicalNetworkDetail(currentUrl, e),
				)
			}
			val statusCode = res.status.value
			if (statusCode in REDIRECT_STATUS_CODES) {
				val location = res.headers[HttpHeaders.Location]?.trim()
				if (!location.isNullOrBlank() && hop < MAX_REDIRECT_HOPS) {
					currentUrl = validateManualRedirectTarget(
						currentUrl = currentUrl,
						location = location,
						statusCode = statusCode,
						contextLabel = "服务器探测",
					)
					continue
				}
			}
			response = res
			break
		}

		val finalResponse = response ?: throw MeloApiException(0, "重定向次数过多 ($currentUrl)")
		val finalUrl = finalResponse.call.request.url.toString().ifBlank { currentUrl }
		validateRedirectOriginConsistency(
			initialUrl = initialUrl,
			targetUrl = finalUrl,
			statusCode = finalResponse.status.value.takeIf { it > 0 } ?: 302,
			contextLabel = "服务器探测",
		)
		val statusCode = finalResponse.status.value
		val bodyText = try {
			finalResponse.bodyAsText()
		} catch (e: CancellationException) {
			throw e
		} catch (e: Throwable) {
			throw MeloApiException(
				statusCode = 0,
				message = buildNetworkErrorMessage(finalUrl, e),
				detail = buildTechnicalNetworkDetail(finalUrl, e),
			)
		}

		if (statusCode in REDIRECT_STATUS_CODES) {
			throw MeloApiException(
				statusCode = statusCode,
				message = parseApiErrorMessage(bodyText, statusCode, finalResponse.headers[HttpHeaders.Location]),
			)
		}

		if (isHtmlBody(bodyText)) {
			if (statusCode in 500..599) {
				throw MeloApiException(
					statusCode = statusCode,
					message = "反代或网关返回错误页面 (HTTP $statusCode)，请检查反代配置或后端运行状态",
				)
			}
			throw MeloApiException(
				statusCode = statusCode,
				message = "地址 ($finalUrl) 返回的是网页而非 MeloKeep API，请检查反代路径是否正确映射",
			)
		}

		if (!finalResponse.status.isSuccess()) {
			throw MeloApiException(
				statusCode = statusCode,
				message = parseApiErrorMessage(bodyText, statusCode, finalResponse.headers[HttpHeaders.Location]),
			)
		}

		val info = try {
			if (bodyText.isBlank()) {
				MeloHealthInfo()
			} else {
				meloJson.decodeFromString<MeloHealthInfo>(bodyText)
			}
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			throw MeloApiException(
				statusCode = statusCode,
				message = "地址 ($finalUrl) 返回数据格式无效，请确认是否为 MeloKeep 服务",
				detail = e.message ?: "JSON decode error",
			)
		}

		if (!info.ok) {
			throw MeloApiException(
				statusCode = statusCode,
				message = "服务器返回异常健康状态 ($finalUrl)",
			)
		}

		val resolvedBaseUrl = MeloSettingsStore.normalizeBaseUrl(finalUrl).ifBlank { candidateBase }
		return MeloProbeResult(
			health = info,
			resolvedBaseUrl = resolvedBaseUrl,
		)
	}

	suspend fun health(baseUrl: String? = null): MeloHealthInfo = probeServer(baseUrl).health

	suspend fun fetchLatestGitHubRelease(
		repo: String = MeloAppUpdateChecker.DEFAULT_REPO,
	): MeloGitHubRelease = MeloAppUpdateChecker.fetchLatestRelease(httpClient, repo)

	suspend fun fetchLatestAndroidGitHubRelease(
		repo: String = MeloAppUpdateChecker.DEFAULT_REPO,
	): MeloGitHubRelease = MeloAppUpdateChecker.fetchLatestAndroidRelease(httpClient, repo)

	suspend fun fetchLatestIosGitHubRelease(
		repo: String = MeloAppUpdateChecker.DEFAULT_REPO,
	): MeloGitHubRelease = MeloAppUpdateChecker.fetchLatestIosRelease(httpClient, repo)

	suspend fun fetchLatestAndroidGitHubReleaseOrNull(
		repo: String = MeloAppUpdateChecker.DEFAULT_REPO,
	): MeloGitHubRelease? = MeloAppUpdateChecker.fetchLatestAndroidReleaseOrNull(httpClient, repo)

	suspend fun fetchLatestIosGitHubReleaseOrNull(
		repo: String = MeloAppUpdateChecker.DEFAULT_REPO,
	): MeloGitHubRelease? = MeloAppUpdateChecker.fetchLatestIosReleaseOrNull(httpClient, repo)

	suspend fun fetchSystemUpdateSettings(): MeloSystemUpdateSettings {
		val response = httpClient.get(buildUrl("/api/system/update/settings")) {
			applyMeloHeaders()
		}
		return decodeResponse(response)
	}

	suspend fun saveSystemUpdateSettings(
		githubToken: String? = null,
		clearGitHubToken: Boolean = false,
	): MeloSystemUpdateSettings {
		val normalizedToken = githubToken?.trim()
		if (!clearGitHubToken && normalizedToken.isNullOrEmpty()) {
			throw MeloApiException(400, "请输入有效的 GitHub Token")
		}
		val response = httpClient.put(buildUrl("/api/system/update/settings")) {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(
				MeloSystemUpdateSettingsRequest(
					githubToken = if (clearGitHubToken) null else normalizedToken,
					clearGitHubToken = clearGitHubToken,
				)
			)
		}
		return decodeResponse(response)
	}

	suspend fun fetchServerAppUpdate(
		platform: String,
		force: Boolean = false,
	): MeloAppUpdateResponse {
		val normalizedPlatform = platform.trim().lowercase()
		val response = httpClient.get(buildUrl("/api/system/update/app")) {
			applyMeloHeaders()
			parameter("platform", normalizedPlatform)
			if (force) {
				parameter("force", "1")
			}
		}
		return decodeResponse(response)
	}

	suspend fun resolveLatestAppRelease(
		platform: String,
		force: Boolean = false,
		fallbackHttpClient: HttpClient? = null,
		repo: String = MeloAppUpdateChecker.DEFAULT_REPO,
	): MeloResolvedAppUpdate {
		val normalizedPlatform = platform.trim().lowercase()
		if (settingsStore.currentConfig().isAuthenticated) {
			try {
				val resp = fetchServerAppUpdate(platform = normalizedPlatform, force = force)
				if (resp.error.isNotBlank()) {
					throw MeloApiException(502, resp.error)
				}
				return MeloResolvedAppUpdate(
					release = resp.release,
					viaServer = true,
					tokenSettings = resp.toSettings(),
				)
			} catch (e: CancellationException) {
				throw e
			} catch (e: MeloApiException) {
				if (e.statusCode !in SERVER_APP_UPDATE_FALLBACK_STATUS_CODES) {
					throw e
				}
			} catch (_: Throwable) {
				// Fall back to direct GitHub Releases lookup when the server is unreachable or unsupported.
			}
		}

		val directClient = fallbackHttpClient ?: httpClient
		val directRelease = when (normalizedPlatform) {
			"ios" -> MeloAppUpdateChecker.fetchLatestIosReleaseOrNull(directClient, repo)
			"android" -> MeloAppUpdateChecker.fetchLatestAndroidReleaseOrNull(directClient, repo)
			else -> throw MeloApiException(400, "不支持的更新平台: $platform")
		}
		return MeloResolvedAppUpdate(
			release = directRelease,
			viaServer = false,
			tokenSettings = null,
		)
	}

	suspend fun authStatus(baseUrl: String? = null, bearerToken: String? = null): MeloAuthStatus {
		val currentToken = settingsStore.currentConfig().bearerToken
		val shouldRecord = bearerToken == null || bearerToken == currentToken
		return fetchAuthStatus(
			baseUrl = baseUrl,
			bearerToken = bearerToken,
			recordHealth = shouldRecord,
		)
	}

	private suspend fun fetchAuthStatus(
		baseUrl: String? = null,
		bearerToken: String? = null,
		recordHealth: Boolean = true,
	): MeloAuthStatus {
		val url = buildUrl("/api/auth/status", baseUrl)
		val response = httpClient.get(url) {
			applyMeloHeaders(tokenOverride = bearerToken)
		}
		return decodeResponse(response, recordHealth = recordHealth)
	}

	fun syncConnectionHealthForConfigChange() {
		_connectionHealth.value = initialHealthForConfig(settingsStore.currentConfig())
	}

	suspend fun verifyConnection(): MeloConnectionHealth {
		val cfg = settingsStore.currentConfig()
		if (!cfg.isConfigured) {
			_connectionHealth.value = MeloConnectionHealth.UNCONFIGURED
			return MeloConnectionHealth.UNCONFIGURED
		}
		val snapshotProfileId = settingsStore.activeProfileId.value
		val snapshotBaseUrl = cfg.baseUrl
		val snapshotBearerToken = cfg.bearerToken
		if (_connectionHealth.value != MeloConnectionHealth.CONNECTED) {
			_connectionHealth.value = MeloConnectionHealth.CHECKING
		}
		val nextHealth = try {
			val status = fetchAuthStatus(
				baseUrl = currentEffectiveBaseUrl().ifBlank { cfg.baseUrl },
				bearerToken = cfg.bearerToken,
				recordHealth = false,
			)
			if (status.required && !status.authenticated) {
				MeloConnectionHealth.AUTH_EXPIRED
			} else {
				MeloConnectionHealth.CONNECTED
			}
		} catch (e: CancellationException) {
			throw e
		} catch (e: MeloApiException) {
			if (e.isUnauthorized) {
				MeloConnectionHealth.AUTH_EXPIRED
			} else {
				MeloConnectionHealth.UNREACHABLE
			}
		} catch (_: Throwable) {
			MeloConnectionHealth.UNREACHABLE
		}

		if (!isSameActiveTarget(snapshotProfileId, snapshotBaseUrl, snapshotBearerToken)) {
			return _connectionHealth.value
		}
		_connectionHealth.value = nextHealth
		return nextHealth
	}

	suspend fun login(
		baseUrl: String,
		username: String = "",
		password: String = "",
		deviceName: String = "MeloKeep Mobile",
		displayName: String? = null,
		profileId: String? = null,
		createNew: Boolean = false,
		lanBaseUrl: String? = null,
		autoSwitchLan: Boolean? = null,
	): MeloLoginResponse {
		val normalizedBase = MeloSettingsStore.normalizeBaseUrl(baseUrl)
		if (normalizedBase.isEmpty()) {
			throw MeloApiException(0, "请输入 MeloKeep 服务器地址")
		}
		val initialUrl = "$normalizedBase/api/auth/login"
		var currentBase = normalizedBase
		var currentUrl = initialUrl
		var finalResponse: HttpResponse? = null

		for (hop in 0..MAX_REDIRECT_HOPS) {
			val res = try {
				httpClient.post(currentUrl) {
					applyMeloHeaders(tokenOverride = "")
					contentType(ContentType.Application.Json)
					setBody(
						MeloLoginRequest(
							username = username,
							password = password,
							clientType = "app",
							deviceName = deviceName.ifBlank { "MeloKeep Mobile" },
						)
					)
				}
			} catch (e: CancellationException) {
				throw e
			} catch (e: Throwable) {
				throw MeloApiException(
					statusCode = 0,
					message = buildNetworkErrorMessage(currentUrl, e),
					detail = buildTechnicalNetworkDetail(currentUrl, e),
				)
			}

			val statusCode = res.status.value
			if (statusCode in LOGIN_REDIRECT_STATUS_CODES) {
				val location = res.headers[HttpHeaders.Location]?.trim()
				if (!location.isNullOrBlank() && hop < MAX_REDIRECT_HOPS) {
					val resolvedUrl = validateManualRedirectTarget(
						currentUrl = currentUrl,
						location = location,
						statusCode = statusCode,
						contextLabel = "登录",
					)
					val (nextBase, nextPostUrl) = resolveLoginRedirectTarget(resolvedUrl, currentBase)
					validateRedirectOriginConsistency(
						initialUrl = currentUrl,
						targetUrl = nextPostUrl,
						statusCode = statusCode,
						contextLabel = "登录",
					)
					validateRedirectOriginConsistency(
						initialUrl = currentBase,
						targetUrl = nextBase,
						statusCode = statusCode,
						contextLabel = "登录",
					)
					currentBase = nextBase
					currentUrl = nextPostUrl
					continue
				}
			}
			finalResponse = res
			break
		}

		val response = finalResponse ?: throw MeloApiException(0, "登录重定向次数过多 ($currentUrl)")
		val actualUrl = response.call.request.url.toString().ifBlank { currentUrl }
		validateRedirectOriginConsistency(
			initialUrl = initialUrl,
			targetUrl = actualUrl,
			statusCode = response.status.value.takeIf { it > 0 } ?: 302,
			contextLabel = "登录",
		)
		val effectiveBaseUrl = extractBaseUrlFromLoginUrl(actualUrl) ?: currentBase
		validateRedirectOriginConsistency(
			initialUrl = normalizedBase,
			targetUrl = effectiveBaseUrl,
			statusCode = response.status.value.takeIf { it > 0 } ?: 302,
			contextLabel = "登录",
		)

		val loginResp: MeloLoginResponse = decodeResponse(response, isLoginAttempt = true)
		if (!loginResp.success) {
			throw MeloApiException(response.status.value, "登录失败，请检查账号或密码")
		}
		try {
			settingsStore.saveSession(
				baseUrl = effectiveBaseUrl,
				username = if (loginResp.authEnabled) username else "",
				bearerToken = loginResp.token,
				tokenId = loginResp.tokenId,
				mediaToken = loginResp.mediaToken,
				mediaTokenExpiresAt = loginResp.mediaTokenExpiresAt,
				authEnabled = loginResp.authEnabled,
				enabled = true,
				displayName = displayName,
				profileId = profileId,
				createNew = createNew,
				lanBaseUrl = lanBaseUrl,
				autoSwitchLan = autoSwitchLan,
			)
		} catch (e: MeloSecretStorageException) {
			throw MeloApiException(
				statusCode = 0,
				message = "登录凭据安全保存失败，请检查设备安全存储状态后重试",
				detail = buildSecretStorageErrorDetail(e),
			)
		}
		_connectionHealth.value = MeloConnectionHealth.CONNECTED
		return loginResp
	}

	private fun buildSecretStorageErrorDetail(error: MeloSecretStorageException): String {
		val parts = buildList {
			error.message?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
			error.cause?.let { cause ->
				val name = cause::class.simpleName ?: "Exception"
				val msg = cause.message?.trim().orEmpty()
				add(if (msg.isNotEmpty()) "$name: $msg" else name)
			}
		}
		return parts.joinToString(" | ").ifEmpty { "MeloSecretStorageException" }
	}

	suspend fun logout() {
		val cfg = settingsStore.currentConfig()
		val base = currentEffectiveBaseUrl().ifBlank { cfg.baseUrl.trimEnd('/') }
		if (base.isNotBlank()) {
			runCatching {
				val response = httpClient.post("$base/api/auth/logout") {
					applyMeloHeaders(tokenOverride = cfg.bearerToken)
				}
				if (response.status.isSuccess()) {
					response.bodyAsText()
				}
			}
		}
		settingsStore.clearSession(keepServerUrl = true)
		_connectionHealth.value = MeloConnectionHealth.UNCONFIGURED
	}

	suspend fun refreshMediaTokenIfNeeded(force: Boolean = false): String {
		val cfg = settingsStore.currentConfig()
		if (!cfg.enabled || cfg.baseUrl.isBlank()) {
			return ""
		}
		val now = nowEpochSeconds()
		if (!force && cfg.mediaToken.isNotBlank() && cfg.mediaTokenExpiresAt - now > MEDIA_TOKEN_REFRESH_BUFFER_SECONDS) {
			return cfg.mediaToken
		}
		val base = currentEffectiveBaseUrl().ifBlank { cfg.baseUrl.trimEnd('/') }
		if (cfg.bearerToken.isNotBlank()) {
			val response = httpClient.post("$base/api/auth/media-token") {
				applyMeloHeaders(tokenOverride = cfg.bearerToken)
			}
			val refreshed: MeloMediaTokenResponse = decodeResponse(response)
			try {
				settingsStore.updateMediaToken(refreshed.mediaToken, refreshed.expiresAt)
			} catch (_: MeloSecretStorageException) {
				// Preserve previously persisted credentials if secure storage is transiently unavailable
				// (e.g. background playback while screen is locked), while still returning the fresh token.
			}
			return refreshed.mediaToken
		}
		val status = authStatus(base, cfg.bearerToken)
		if (status.mediaToken.isNotBlank()) {
			try {
				settingsStore.updateMediaToken(status.mediaToken, status.mediaTokenExpiresAt)
			} catch (_: MeloSecretStorageException) {
				// Same: keep store consistent without crashing background refresh.
			}
			return status.mediaToken
		}
		return ""
	}

	suspend fun listDevices(): List<MeloDeviceToken> {
		val response = httpClient.get(buildUrl("/api/auth/devices")) {
			applyMeloHeaders()
		}
		return decodeResponse<MeloDevicesResponse>(response).devices
	}

	suspend fun revokeDevice(deviceId: String): Boolean {
		val response = httpClient.delete(buildUrl("/api/auth/devices/${deviceId.encodeURLPathPart()}")) {
			applyMeloHeaders()
		}
		ensureSuccess(response)
		return true
	}

	fun resolveMediaUrl(rawPathOrUrl: String?): String? =
		resolveMediaUrl(rawPathOrUrl, forceRefreshMediaToken = false)

	fun resolveMediaUrl(rawPathOrUrl: String?, forceRefreshMediaToken: Boolean): String? {
		val trimmed = rawPathOrUrl?.trim() ?: return null
		if (trimmed.isEmpty()) return null
		val cfg = settingsStore.currentConfig()
		val base = currentEffectiveBaseUrl()

		val hasKnownScheme = trimmed.startsWith("http://", ignoreCase = true) ||
			trimmed.startsWith("https://", ignoreCase = true)
		val hasNonHttpScheme = trimmed.startsWith("data:", ignoreCase = true) ||
			trimmed.startsWith("blob:", ignoreCase = true) ||
			trimmed.startsWith("file:", ignoreCase = true) ||
			trimmed.startsWith("content:", ignoreCase = true) ||
			trimmed.startsWith("asset:", ignoreCase = true) ||
			trimmed.startsWith("capacitor:", ignoreCase = true)

		if (hasNonHttpScheme) {
			return trimmed
		}

		val isRelativeApiOrDownload = trimmed.startsWith("/api/") ||
			trimmed.startsWith("/downloads/") ||
			trimmed.startsWith("api/") ||
			trimmed.startsWith("downloads/")

		if (!hasKnownScheme && !isRelativeApiOrDownload) {
			// Preserve bare IDs (e.g. Subsonic coverArtId) untouched.
			return trimmed
		}

		val ownMatch = if (hasKnownScheme) {
			matchOwnServerBase(trimmed, base, cfg)
		} else {
			null
		}
		val relativePathPart = when {
			!hasKnownScheme -> if (trimmed.startsWith("/")) trimmed else "/$trimmed"
			ownMatch != null -> trimmed.substring(ownMatch.first.length)
			else -> ""
		}
		val fullUrl = when {
			hasKnownScheme && ownMatch != null && !ownMatch.second && base.isNotEmpty() -> {
				"$base$relativePathPart"
			}
			hasKnownScheme -> trimmed
			base.isNotEmpty() -> "$base$relativePathPart"
			else -> relativePathPart
		}

		val isOwnServerUrl = if (hasKnownScheme) ownMatch != null else true
		if (!isOwnServerUrl || cfg.mediaToken.isBlank()) {
			return fullUrl
		}

		val pathOnly = relativePathPart.ifEmpty { "/" }.substringBefore('?').substringBefore('#')
		if (!isProtectedMediaPath(pathOnly)) {
			return fullUrl
		}
		val existingToken = extractQueryParamValue(fullUrl, "media_token")
		if (existingToken != null) {
			val shouldReplace = forceRefreshMediaToken ||
				isExpiredTimestampedMediaToken(existingToken, nowEpochSeconds())
			if (!shouldReplace) {
				return fullUrl
			}
			val stripped = stripQueryParam(fullUrl, "media_token")
			return appendQueryParam(stripped, "media_token", cfg.mediaToken)
		}
		return appendQueryParam(fullUrl, "media_token", cfg.mediaToken)
	}

	fun sanitizeMediaUrlForStorage(rawPathOrUrl: String?): String? {
		val trimmed = rawPathOrUrl?.trim() ?: return null
		if (trimmed.isEmpty()) return null
		if (trimmed.startsWith("file:", ignoreCase = true) ||
			trimmed.startsWith("content:", ignoreCase = true)
		) {
			return null
		}
		val hasKnownScheme = trimmed.startsWith("http://", ignoreCase = true) ||
			trimmed.startsWith("https://", ignoreCase = true)
		if (hasKnownScheme &&
			hasQueryParam(trimmed, "u") &&
			(hasQueryParam(trimmed, "t") || hasQueryParam(trimmed, "s") || hasQueryParam(trimmed, "p"))
		) {
			// Never persist direct Subsonic URLs carrying user/salt/token credentials.
			return null
		}
		val cfg = settingsStore.currentConfig()
		val matchedBase = if (hasKnownScheme) {
			matchOwnServerBase(trimmed, currentEffectiveBaseUrl(), cfg)?.first
		} else {
			null
		}
		val strippedBase = if (hasKnownScheme && matchedBase != null) {
			trimmed.substring(matchedBase.length).ifEmpty { "/" }
		} else if (trimmed.startsWith("api/") || trimmed.startsWith("downloads/")) {
			"/$trimmed"
		} else {
			trimmed
		}
		val pathOnly = strippedBase.substringBefore('?').substringBefore('#')
		return if (hasQueryParam(strippedBase, "media_token") &&
			(strippedBase.startsWith("/") || isProtectedMediaPath(extractUrlPathOnly(strippedBase)))
		) {
			stripQueryParam(strippedBase, "media_token")
		} else if (pathOnly.startsWith("/api/") || pathOnly.startsWith("/downloads/")) {
			stripQueryParam(strippedBase, "media_token")
		} else {
			strippedBase
		}
	}

	fun searchStream(
		keyword: String,
		sources: List<String> = emptyList(),
		refresh: Boolean = false,
		limit: Int? = null,
	): Flow<MeloSearchEvent> = channelFlow {
		val trimmedKeyword = keyword.trim()
		if (trimmedKeyword.isEmpty()) {
			return@channelFlow
		}
		val base = requireBaseUrl()
		val createResp = httpClient.post("$base/api/search/jobs") {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(
				MeloSearchCreateRequest(
					keyword = trimmedKeyword,
					sources = sources,
					refresh = refresh,
					limit = limit,
				)
			)
		}
		val jobId = decodeResponse<MeloSearchCreateResponse>(createResp).id
		if (jobId.isBlank()) {
			throw MeloApiException(createResp.status.value, "创建搜索任务失败：未返回任务 ID")
		}

		try {
			httpClient.prepareGet("$base/api/search/jobs/${jobId.encodeURLPathPart()}/events") {
				applyMeloHeaders()
				header(HttpHeaders.Accept, "text/event-stream")
				timeout {
					requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
					socketTimeoutMillis = 120_000L
				}
			}.execute { response ->
				val responseUrl = response.call.request.url.toString()
					.ifBlank { "$base/api/search/jobs/${jobId.encodeURLPathPart()}/events" }
				recordResponseHealth(responseUrl, response.status.value)
				if (!response.status.isSuccess()) {
					val errBody = runCatching { response.bodyAsText() }.getOrDefault("")
					throw MeloApiException(
						response.status.value,
						parseApiErrorMessage(errBody, response.status.value, response.headers[HttpHeaders.Location]),
					)
				}
				val channel = response.bodyAsChannel()
				var shouldStop = false
				parseSseChannel(channel) { rawEvent ->
					if (shouldStop) return@parseSseChannel
					val resolvedEvent = when (rawEvent) {
						is MeloSearchEvent.Candidate -> rawEvent.copy(track = rawEvent.track.withResolvedUrls())
						is MeloSearchEvent.Track -> rawEvent.copy(track = rawEvent.track.withResolvedUrls())
						else -> rawEvent
					}
					send(resolvedEvent)
					if (resolvedEvent is MeloSearchEvent.Done) {
						shouldStop = true
					}
				}
			}
		} finally {
			withContext(NonCancellable) {
				runCatching { deleteSearchJob(jobId) }
			}
		}
	}.flowOn(Dispatchers.IO)

	suspend fun cancelSearchJob(jobId: String) {
		deleteSearchJob(jobId)
	}

	private suspend fun deleteSearchJob(jobId: String) {
		if (jobId.isBlank()) return
		val base = currentEffectiveBaseUrl()
		if (base.isBlank()) return
		val url = "$base/api/search/jobs/${jobId.encodeURLPathPart()}"
		val response = httpClient.delete(url) {
			applyMeloHeaders()
		}
		if (response.status.value == 401) {
			recordResponseHealth(response.call.request.url.toString().ifBlank { url }, response.status.value)
		}
		if (response.status.isSuccess()) {
			response.bodyAsText()
		}
	}

	suspend fun reportListeningHistory(request: MeloListeningHistoryRequest) {
		val response = httpClient.post(buildUrl("/api/recommendations/history")) {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(request)
		}
		ensureSuccess(response)
	}

	suspend fun getDailyRecommendation(): MeloDailyRecommendation {
		val response = httpClient.get(buildUrl("/api/recommendations/daily")) {
			applyMeloHeaders()
		}
		return decodeResponse<MeloDailyRecommendation>(response).withResolvedUrls()
	}

	suspend fun startDailyRecommendation(
		force: Boolean = false,
		seeds: List<MeloRecommendSeed> = emptyList(),
	): MeloDailyRecommendation {
		val response = httpClient.post(buildUrl("/api/recommendations/daily/start")) {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(MeloDailyRecommendStartRequest(force = force, seeds = seeds))
		}
		return decodeResponse<MeloDailyRecommendation>(response).withResolvedUrls()
	}

	fun streamDailyRecommendationEvents(jobId: String): Flow<MeloDailyRecommendEvent> = channelFlow {
		val trimmedJobId = jobId.trim()
		if (trimmedJobId.isEmpty()) {
			return@channelFlow
		}
		val url = buildUrl("/api/recommendations/daily/jobs/${trimmedJobId.encodeURLPathPart()}/events")
		httpClient.prepareGet(url) {
			applyMeloHeaders()
			header(HttpHeaders.Accept, "text/event-stream")
			timeout {
				requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
				socketTimeoutMillis = 120_000L
			}
		}.execute { response ->
			val responseUrl = response.call.request.url.toString().ifBlank { url }
			recordResponseHealth(responseUrl, response.status.value)
			if (!response.status.isSuccess()) {
				val errBody = runCatching { response.bodyAsText() }.getOrDefault("")
				throw MeloApiException(
					response.status.value,
					parseApiErrorMessage(errBody, response.status.value, response.headers[HttpHeaders.Location]),
				)
			}
			val channel = response.bodyAsChannel()
			var shouldStop = false
			parseDailyRecommendSseChannel(channel) { rawEvent ->
				if (shouldStop) return@parseDailyRecommendSseChannel
				val resolvedEvent = when (rawEvent) {
					is MeloDailyRecommendEvent.Item -> rawEvent.copy(
						payload = rawEvent.payload.copy(
							item = rawEvent.payload.item.withResolvedUrls(),
						)
					)
					is MeloDailyRecommendEvent.Done -> rawEvent.copy(
						payload = rawEvent.payload.copy(
							daily = rawEvent.payload.daily.withResolvedUrls(),
						)
					)
					else -> rawEvent
				}
				send(resolvedEvent)
				if (resolvedEvent is MeloDailyRecommendEvent.Done) {
					shouldStop = true
				}
			}
		}
	}.flowOn(Dispatchers.IO)

	suspend fun cancelDailyRecommendationJob(jobId: String) {
		val trimmedJobId = jobId.trim()
		if (trimmedJobId.isEmpty()) return
		val base = currentEffectiveBaseUrl()
		if (base.isBlank()) return
		val url = "$base/api/recommendations/daily/jobs/${trimmedJobId.encodeURLPathPart()}"
		val response = httpClient.delete(url) {
			applyMeloHeaders()
		}
		if (response.status.value == 401) {
			recordResponseHealth(response.call.request.url.toString().ifBlank { url }, response.status.value)
		}
		if (response.status.isSuccess()) {
			response.bodyAsText()
		}
	}

	suspend fun resolveTrackPlayback(sid: String): MeloTrack {
		runCatching { refreshMediaTokenIfNeeded() }
		val response = httpClient.post(buildUrl("/api/tracks/${sid.encodeURLPathPart()}/playback")) {
			applyMeloHeaders()
		}
		return decodeResponse<MeloTrack>(response).withResolvedUrls()
	}

	suspend fun getTrackVersions(sid: String): MeloTrack {
		runCatching { refreshMediaTokenIfNeeded() }
		val response = httpClient.post(buildUrl("/api/tracks/${sid.encodeURLPathPart()}/versions")) {
			applyMeloHeaders()
		}
		return decodeResponse<MeloTrack>(response).withResolvedUrls()
	}

	suspend fun getTrackLyrics(sid: String): String {
		val response = httpClient.get(buildUrl("/api/tracks/${sid.encodeURLPathPart()}/lyrics")) {
			applyMeloHeaders()
		}
		return decodeResponse<MeloLyricsResponse>(response).text
	}

	suspend fun getTrackEpisodes(sid: String): List<MeloTrack> {
		val response = httpClient.get(buildUrl("/api/tracks/${sid.encodeURLPathPart()}/episodes")) {
			applyMeloHeaders()
		}
		return decodeResponse<List<MeloTrack>>(response).map { it.withResolvedUrls() }
	}

	suspend fun getDownloads(): List<MeloDownloadJob> {
		val response = httpClient.get(buildUrl("/api/downloads")) {
			applyMeloHeaders()
		}
		return decodeResponse<List<MeloDownloadJob>>(response).map { job ->
			job.copy(track = job.track.withResolvedUrls())
		}
	}

	suspend fun enqueueDownloads(
		tracks: List<MeloTrack>,
		qualityMap: Map<String, String> = emptyMap(),
	): List<MeloDownloadJob> {
		if (tracks.isEmpty()) return emptyList()
		val items = tracks.map { track ->
			val qualityId = qualityMap[track.id]
				?: track.qualities.firstOrNull()?.id
				?: ""
			MeloDownloadEnqueueItem(
				trackId = track.id,
				qualityId = qualityId,
			)
		}
		val response = httpClient.post(buildUrl("/api/downloads")) {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(items)
		}
		return decodeResponse<List<MeloDownloadJob>>(response).map { job ->
			job.copy(track = job.track.withResolvedUrls())
		}
	}

	suspend fun controlDownload(id: String, action: String): MeloDownloadJob {
		val response = httpClient.post(
			buildUrl("/api/downloads/${id.encodeURLPathPart()}/${action.encodeURLPathPart()}")
		) {
			applyMeloHeaders()
		}
		val job: MeloDownloadJob = decodeResponse(response)
		return job.copy(track = job.track.withResolvedUrls())
	}

	suspend fun deleteDownload(
		id: String,
		deleteFile: Boolean = false,
	): MeloDeleteDownloadResponse {
		val response = httpClient.delete(buildUrl("/api/downloads/${id.encodeURLPathPart()}")) {
			applyMeloHeaders()
			if (deleteFile) {
				parameter("delete_file", "1")
			}
		}
		return decodeResponse(response)
	}

	suspend fun getLibraryFiles(
		cursor: String? = null,
		limit: Int = 100,
		query: String? = null,
		root: String? = null,
		folder: String? = null,
		sort: String? = null,
	): MeloLibraryFilesPage {
		val response = httpClient.get(buildUrl("/api/library/files")) {
			applyMeloHeaders()
			parameter("limit", limit.coerceIn(1, 500))
			if (!cursor.isNullOrBlank()) parameter("cursor", cursor)
			if (!query.isNullOrBlank()) parameter("query", query)
			if (!root.isNullOrBlank()) parameter("root", root)
			if (!folder.isNullOrBlank()) parameter("folder", folder)
			if (!sort.isNullOrBlank()) parameter("sort", sort)
		}
		val page: MeloLibraryFilesPage = decodeResponse(response)
		return page.copy(
			items = page.items.map { item ->
				item.copy(track = item.track?.withResolvedUrls())
			}
		)
	}

	suspend fun refreshLibrary(): MeloLibraryRefreshResult {
		val response = httpClient.post(buildUrl("/api/library/refresh")) {
			applyMeloHeaders()
		}
		return decodeResponse(response)
	}

	suspend fun getLibraryJobs(
		offset: Int = 0,
		size: Int = 30,
		status: String = "all",
	): MeloLibraryJobsPage {
		val response = httpClient.get(buildUrl("/api/library/jobs")) {
			applyMeloHeaders()
			parameter("offset", offset.coerceAtLeast(0))
			parameter("size", size.coerceIn(1, 100))
			parameter("status", status.ifBlank { "all" })
		}
		return decodeResponse(response)
	}

	suspend fun getLibraryJobDetail(id: String): MeloLibraryJob {
		val response = httpClient.get(buildUrl("/api/library/jobs/${id.encodeURLPathPart()}")) {
			applyMeloHeaders()
		}
		return decodeResponse(response)
	}

	suspend fun createScrapeJob(
		paths: List<String>,
		action: String = "both",
		scopeDir: String? = null,
		sources: List<String>? = null,
		overwrite: Boolean? = null,
		autoApply: Boolean = false,
		sourceDownloadId: String? = null,
	): MeloLibraryJob {
		val response = httpClient.post(buildUrl("/api/library/jobs")) {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(
				MeloScrapeJobRequest(
					paths = paths,
					action = action,
					scopeDir = scopeDir,
					sources = sources,
					overwrite = overwrite,
					autoApply = autoApply,
					sourceDownloadId = sourceDownloadId?.trim()?.takeIf { it.isNotEmpty() },
				)
			)
		}
		return decodeResponse(response)
	}

	suspend fun applyScrapeJob(
		id: String,
		choices: Map<String, String> = emptyMap(),
	): MeloLibraryJob {
		val response = httpClient.post(buildUrl("/api/library/jobs/${id.encodeURLPathPart()}/apply")) {
			applyMeloHeaders()
			if (choices.isNotEmpty()) {
				contentType(ContentType.Application.Json)
				setBody(MeloLibraryApplyRequest(choices = choices))
			}
		}
		return decodeResponse(response)
	}

	suspend fun cancelLibraryJob(id: String): MeloLibraryJob {
		val response = httpClient.post(buildUrl("/api/library/jobs/${id.encodeURLPathPart()}/cancel")) {
			applyMeloHeaders()
		}
		return decodeResponse(response)
	}

	suspend fun retryLibraryJob(id: String): MeloLibraryJob {
		val response = httpClient.post(buildUrl("/api/library/jobs/${id.encodeURLPathPart()}/retry")) {
			applyMeloHeaders()
		}
		return decodeResponse(response)
	}

	suspend fun deleteLibraryJob(id: String): Boolean {
		val response = httpClient.delete(buildUrl("/api/library/jobs/${id.encodeURLPathPart()}")) {
			applyMeloHeaders()
		}
		ensureSuccess(response)
		return true
	}

	suspend fun batchDeleteLibraryJobs(
		ids: List<String> = emptyList(),
		mode: String? = null,
	): MeloDeleteLibraryJobsResult {
		val response = httpClient.post(buildUrl("/api/library/jobs/batch-delete")) {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(
				MeloBatchDeleteLibraryJobsRequest(
					ids = ids,
					mode = mode?.trim()?.takeIf { it.isNotEmpty() },
				)
			)
		}
		return decodeResponse(response)
	}

	suspend fun createFolder(root: String, parent: String, name: String): MeloFolderMutationResult {
		val response = httpClient.post(buildUrl("/api/files/mkdir")) {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(
				MeloFolderMkdirRequest(
					root = root,
					parent = parent,
					name = name,
				)
			)
		}
		return decodeResponse(response)
	}

	suspend fun renameFolder(root: String, folder: String, newName: String): MeloFolderMutationResult {
		val response = httpClient.post(buildUrl("/api/files/rename")) {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(
				MeloFolderRenameRequest(
					root = root,
					folder = folder,
					newName = newName,
				)
			)
		}
		return decodeResponse(response)
	}

	suspend fun moveEntries(
		files: List<String> = emptyList(),
		folders: List<MeloLibraryFolder> = emptyList(),
		targetRoot: String,
		targetFolder: String,
	): MeloMoveResult {
		val response = httpClient.post(buildUrl("/api/files/move")) {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(
				MeloMoveEntriesRequest(
					files = files,
					folders = folders,
					targetRoot = targetRoot,
					targetFolder = targetFolder,
				)
			)
		}
		return decodeResponse(response)
	}

	suspend fun batchDeleteEntries(
		files: List<String> = emptyList(),
		folders: List<MeloLibraryFolder> = emptyList(),
	): MeloBatchDeleteResult {
		val response = httpClient.post(buildUrl("/api/files/batch-delete")) {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(
				MeloBatchDeleteRequest(
					files = files,
					folders = folders,
				)
			)
		}
		return decodeResponse(response)
	}

	suspend fun updateFileTags(path: String, tags: Map<String, String>): MeloLibraryFile {
		val response = httpClient.patch(buildUrl("/api/files/tags")) {
			applyMeloHeaders()
			parameter("path", path)
			contentType(ContentType.Application.Json)
			setBody(tags)
		}
		val updated: MeloLibraryFile = decodeResponse(response)
		return updated.copy(track = updated.track?.withResolvedUrls())
	}

	suspend fun unlockFileTags(path: String): Boolean {
		val response = httpClient.delete(buildUrl("/api/library/files/locks")) {
			applyMeloHeaders()
			parameter("path", path)
		}
		ensureSuccess(response)
		return true
	}

	suspend fun previewScrapeJob(id: String, choices: Map<String, String>): MeloLibraryJob {
		val response = httpClient.post(buildUrl("/api/library/jobs/${id.encodeURLPathPart()}/preview")) {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(MeloLibraryApplyRequest(choices = choices))
		}
		return decodeResponse(response)
	}

	suspend fun searchScrapeJobCandidates(
		jobId: String,
		itemId: String,
		query: String,
		sources: List<String>? = null,
	): MeloLibraryJob {
		val response = httpClient.post(buildUrl("/api/library/jobs/${jobId.encodeURLPathPart()}/search")) {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(
				MeloLibraryCandidateSearchRequest(
					item = itemId,
					query = query.trim(),
					sources = sources?.takeIf { it.isNotEmpty() },
				)
			)
		}
		return decodeResponse(response)
	}

	suspend fun getFileTagVersions(path: String): List<MeloTagVersion> {
		val response = httpClient.get(buildUrl("/api/library/versions")) {
			applyMeloHeaders()
			parameter("path", path)
		}
		return decodeResponse<MeloTagVersionsResponse>(response).versions
	}

	suspend fun restoreJobItems(jobId: String, itemIds: List<String>): Boolean {
		val response = httpClient.post(buildUrl("/api/library/jobs/${jobId.encodeURLPathPart()}/restore")) {
			applyMeloHeaders()
			if (itemIds.isNotEmpty()) {
				contentType(ContentType.Application.Json)
				setBody(MeloLibraryRestoreRequest(items = itemIds))
			}
		}
		ensureSuccess(response)
		return true
	}

	suspend fun getFavorites(): List<MeloTrack> {
		val response = httpClient.get(buildUrl("/api/favorites")) {
			applyMeloHeaders()
		}
		return decodeResponse<List<MeloTrack>>(response).map { it.withResolvedUrls() }
	}

	suspend fun addFavorite(trackId: String): Boolean {
		val response = httpClient.put(buildUrl("/api/favorites/${trackId.encodeURLPathPart()}")) {
			applyMeloHeaders()
		}
		ensureSuccess(response)
		return true
	}

	suspend fun removeFavorite(trackId: String): Boolean {
		val response = httpClient.delete(buildUrl("/api/favorites/${trackId.encodeURLPathPart()}")) {
			applyMeloHeaders()
		}
		ensureSuccess(response)
		return true
	}

	suspend fun getLocalPlaylists(): List<MeloLocalPlaylistSummary> {
		val response = httpClient.get(buildUrl("/api/playlists")) {
			applyMeloHeaders()
		}
		return decodeResponse<List<MeloLocalPlaylistSummary>>(response).map { it.withResolvedUrls() }
	}

	suspend fun createLocalPlaylist(
		name: String,
		trackIds: List<String> = emptyList(),
	): MeloLocalPlaylistDetail {
		val response = httpClient.post(buildUrl("/api/playlists")) {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(
				MeloLocalPlaylistCreateRequest(
					name = name.trim(),
					trackIds = trackIds,
				)
			)
		}
		return decodeResponse<MeloLocalPlaylistDetail>(response).withResolvedUrls()
	}

	suspend fun getLocalPlaylistDetail(id: String): MeloLocalPlaylistDetail {
		val response = httpClient.get(buildUrl("/api/playlists/${id.encodeURLPathPart()}")) {
			applyMeloHeaders()
		}
		return decodeResponse<MeloLocalPlaylistDetail>(response).withResolvedUrls()
	}

	suspend fun addTracksToLocalPlaylist(
		playlistId: String,
		trackIds: List<String>,
	): MeloLocalPlaylistDetail {
		val response = httpClient.post(buildUrl("/api/playlists/${playlistId.encodeURLPathPart()}/tracks")) {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(MeloLocalPlaylistTracksRequest(trackIds = trackIds))
		}
		return decodeResponse<MeloLocalPlaylistDetail>(response).withResolvedUrls()
	}

	suspend fun renameLocalPlaylist(
		playlistId: String,
		name: String,
	): MeloLocalPlaylistDetail {
		val response = httpClient.patch(buildUrl("/api/playlists/${playlistId.encodeURLPathPart()}")) {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(MeloLocalPlaylistRenameRequest(name = name.trim()))
		}
		return decodeResponse<MeloLocalPlaylistDetail>(response).withResolvedUrls()
	}

	suspend fun deleteLocalPlaylist(playlistId: String): Boolean {
		val response = httpClient.delete(buildUrl("/api/playlists/${playlistId.encodeURLPathPart()}")) {
			applyMeloHeaders()
		}
		ensureSuccess(response)
		return true
	}

	suspend fun removeTrackFromLocalPlaylist(
		playlistId: String,
		trackId: String,
	): MeloLocalPlaylistDetail {
		val response = httpClient.delete(
			buildUrl("/api/playlists/${playlistId.encodeURLPathPart()}/tracks/${trackId.encodeURLPathPart()}")
		) {
			applyMeloHeaders()
		}
		return decodeResponse<MeloLocalPlaylistDetail>(response).withResolvedUrls()
	}

	suspend fun removeTracksFromLocalPlaylist(
		playlistId: String,
		trackIds: List<String>,
	): MeloLocalPlaylistDetail {
		val cleanIds = trackIds.filter { it.isNotBlank() }.distinct()
		if (cleanIds.isEmpty()) {
			throw MeloApiException(400, "请选择要移出的曲目")
		}
		return try {
			val response = httpClient.post(
				buildUrl("/api/playlists/${playlistId.encodeURLPathPart()}/tracks/remove")
			) {
				applyMeloHeaders()
				contentType(ContentType.Application.Json)
				setBody(MeloLocalPlaylistTracksRequest(trackIds = cleanIds))
			}
			decodeResponse<MeloLocalPlaylistDetail>(response).withResolvedUrls()
		} catch (e: MeloApiException) {
			if (!e.isMissingBatchRemoveEndpoint()) {
				throw e
			}
			var latest: MeloLocalPlaylistDetail? = null
			for (tid in cleanIds) {
				latest = removeTrackFromLocalPlaylist(playlistId, tid)
			}
			latest ?: getLocalPlaylistDetail(playlistId)
		}
	}

	private fun MeloApiException.isMissingBatchRemoveEndpoint(): Boolean {
		if (statusCode == 404 || statusCode == 405) return true
		val text = "$message $detail".lowercase()
		return "404" in text ||
			"405" in text ||
			"not found" in text ||
			"method not allowed" in text
	}

	suspend fun getNavidromeCapabilities(): MeloNavidromeCapabilities {
		val response = httpClient.get(buildUrl("/api/navidrome/capabilities")) {
			applyMeloHeaders()
		}
		return decodeResponse(response)
	}

	suspend fun previewNavidromeSongDeletion(sourceSongId: String): MeloNavidromeDeletionPreview {
		val response = httpClient.get(
			buildUrl("/api/navidrome/songs/${sourceSongId.encodeURLPathPart()}/deletion")
		) {
			applyMeloHeaders()
		}
		return decodeResponse(response)
	}

	suspend fun deleteNavidromeSong(sourceSongId: String, revision: String): MeloNavidromeDeleteResult {
		val response = httpClient.delete(
			buildUrl("/api/navidrome/songs/${sourceSongId.encodeURLPathPart()}")
		) {
			applyMeloHeaders()
			parameter("revision", revision)
		}
		return decodeResponse(response)
	}

	suspend fun triggerNavidromeScan(): MeloNavidromeScanStatus {
		val response = httpClient.post(buildUrl("/api/navidrome/scan")) {
			applyMeloHeaders()
		}
		return decodeResponse(response)
	}

	suspend fun getNavidromeScanStatus(): MeloNavidromeScanStatus {
		val response = httpClient.get(buildUrl("/api/navidrome/scan")) {
			applyMeloHeaders()
		}
		return decodeResponse(response)
	}

	suspend fun getAgentSessions(): List<MeloAgentSessionSummary> {
		val response = httpClient.get(buildUrl("/api/agent/sessions")) {
			applyMeloHeaders()
		}
		return decodeResponse(response)
	}

	suspend fun createAgentSession(): MeloAgentSession {
		val response = httpClient.post(buildUrl("/api/agent/sessions")) {
			applyMeloHeaders()
		}
		return decodeResponse(response)
	}

	suspend fun getAgentSession(id: String): MeloAgentSession {
		val response = httpClient.get(buildUrl("/api/agent/sessions/${id.encodeURLPathPart()}")) {
			applyMeloHeaders()
		}
		return decodeResponse(response)
	}

	suspend fun deleteAgentSession(id: String): Boolean {
		val response = httpClient.delete(buildUrl("/api/agent/sessions/${id.encodeURLPathPart()}")) {
			applyMeloHeaders()
		}
		ensureSuccess(response)
		return true
	}

	suspend fun sendAgentMessage(
		sessionId: String,
		message: String,
		imageDataUrl: String? = null,
		allowActions: Boolean? = null,
		trackIds: List<String>? = null,
	): MeloAgentSession {
		val response = httpClient.post(
			buildUrl("/api/agent/sessions/${sessionId.encodeURLPathPart()}/messages")
		) {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(
				MeloAgentTurnRequest(
					message = message,
					image = imageDataUrl?.takeIf { it.isNotBlank() },
					allowActions = allowActions,
					trackIds = trackIds?.takeIf { it.isNotEmpty() },
				)
			)
		}
		return decodeResponse(response)
	}

	suspend fun stopAgentSession(sessionId: String): MeloAgentSession {
		val response = httpClient.post(buildUrl("/api/agent/sessions/${sessionId.encodeURLPathPart()}/stop")) {
			applyMeloHeaders()
		}
		return decodeResponse(response)
	}

	suspend fun resumeAgentSession(sessionId: String): MeloAgentSession {
		val response = httpClient.post(buildUrl("/api/agent/sessions/${sessionId.encodeURLPathPart()}/resume")) {
			applyMeloHeaders()
		}
		return decodeResponse(response)
	}

	suspend fun getConfig(): MeloEngineConfig {
		val configResp = httpClient.get(buildUrl("/api/config")) {
			applyMeloHeaders()
		}
		val baseCfg: MeloEngineConfig = decodeResponse(configResp)
		val engineCfg = runCatching {
			val r = httpClient.get(buildUrl("/api/engine/config")) {
				applyMeloHeaders()
			}
			if (r.status.isSuccess()) {
				decodeResponse<MeloEngineConfig>(r)
			} else {
				recordResponseHealth(r.call.request.url.toString(), r.status.value)
				null
			}
		}.getOrNull()

		val merged = if (engineCfg != null) {
			baseCfg.copy(
				proxyUrl = engineCfg.proxyUrl,
				proxyScope = engineCfg.proxyScope,
				proxySources = engineCfg.proxySources,
			)
		} else {
			baseCfg
		}
		MeloSourceLabelRegistry.register(merged.availableSources)
		return merged
	}

	suspend fun updateConfig(request: MeloConfigUpdateRequest): MeloConfigSaveResponse {
		val hasEngineSpecificFields = request.proxyUrl != null ||
			request.proxyScope != null ||
			request.proxySources != null

		val hasCoreFields = request.sources != null ||
			request.resultsPerSource != null ||
			request.searchTimeoutSeconds != null ||
			request.playbackTimeoutSeconds != null ||
			request.downloadConcurrency != null ||
			request.downloadLayout != null ||
			request.lyricsMode != null ||
			request.embedMetadata != null ||
			request.sourceSettings != null

		var saveResp = MeloConfigSaveResponse(saved = true)

		if (hasCoreFields) {
			val resolvedSources = if (!request.sources.isNullOrEmpty()) {
				request.sources
			} else {
				getConfig().sources
			}
			val coreReq = request.copy(
				sources = resolvedSources,
				proxyUrl = null,
				proxyScope = null,
				proxySources = null,
			)
			val resp = httpClient.put(buildUrl("/api/config")) {
				applyMeloHeaders()
				contentType(ContentType.Application.Json)
				setBody(coreReq)
			}
			saveResp = decodeResponse(resp)
		}

		if (hasEngineSpecificFields) {
			val engineReq = MeloConfigUpdateRequest(
				sources = request.sources?.takeIf { it.isNotEmpty() },
				resultsPerSource = request.resultsPerSource,
				searchTimeoutSeconds = request.searchTimeoutSeconds,
				downloadLayout = request.downloadLayout,
				lyricsMode = request.lyricsMode,
				embedMetadata = request.embedMetadata,
				sourceSettings = request.sourceSettings,
				proxyUrl = request.proxyUrl,
				proxyScope = request.proxyScope,
				proxySources = request.proxySources,
			)
			val resp = httpClient.put(buildUrl("/api/engine/config")) {
				applyMeloHeaders()
				contentType(ContentType.Application.Json)
				setBody(engineReq)
			}
			saveResp = decodeResponse(resp)
		}

		return saveResp
	}

	suspend fun updateConfig(config: MeloEngineConfig): MeloConfigSaveResponse = updateConfig(
		MeloConfigUpdateRequest(
			sources = config.sources,
			resultsPerSource = config.resultsPerSource,
			searchTimeoutSeconds = config.searchTimeoutSeconds,
			playbackTimeoutSeconds = config.playbackTimeoutSeconds,
			downloadConcurrency = config.downloadConcurrency,
			downloadLayout = config.downloadLayout,
			lyricsMode = config.lyricsMode,
			embedMetadata = config.embedMetadata,
			sourceSettings = config.sourceSettings,
			proxyUrl = config.proxyUrl,
			proxyScope = config.proxyScope,
			proxySources = config.proxySources,
		)
	)

	suspend fun fetchContinueListeningPreferences(): MeloPlayerPreferencesPatch? {
		val response = httpClient.get(buildUrl("/api/preferences")) {
			applyMeloHeaders()
		}
		val prefs: MeloPreferencesDocument = decodeResponse(response)
		return prefs.player?.sanitized()
	}

	suspend fun updateContinueListeningPreferences(
		prefs: MeloContinueListeningPrefs,
	): MeloPlayerPreferencesPatch? {
		val isEnabled = prefs.isFeatureEnabled
		val effectiveResumeSec = if (isEnabled) {
			MeloPlaybackProgressPolicy.sanitizeResumeMinDurationSec(prefs.resumeMinDurationSec)
		} else {
			-1
		}
		val sanitizedMinPos = MeloPlaybackProgressPolicy.sanitizeMinRecordPositionSec(prefs.minRecordPositionSec)
		val patch = MeloPlayerPreferencesPatch(
			resumeMinDurationSec = effectiveResumeSec,
			continueListeningEnabled = isEnabled,
			continueListeningShowEntry = prefs.showLibraryEntry,
			continueListeningAutoResume = prefs.autoResumeOnPlay,
			continueListeningRecordOnSkip = prefs.recordOnManualSkip,
			continueListeningMinPositionSec = sanitizedMinPos,
		)
		val response = httpClient.put(buildUrl("/api/preferences")) {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(MeloPreferencesDocument(player = patch))
		}
		val updated: MeloPreferencesDocument = decodeResponse(response)
		return updated.player?.sanitized() ?: patch
	}

	suspend fun fetchResumeMinDurationPreference(): Int? {
		val response = httpClient.get(buildUrl("/api/preferences")) {
			applyMeloHeaders()
		}
		val prefs: MeloPreferencesDocument = decodeResponse(response)
		return prefs.player?.resumeMinDurationSec?.let {
			MeloPlaybackProgressPolicy.sanitizeResumeMinDurationSec(it)
		}
	}

	suspend fun updateResumeMinDurationPreference(seconds: Int): Int {
		val sanitized = MeloPlaybackProgressPolicy.sanitizeResumeMinDurationSec(seconds)
		val response = httpClient.put(buildUrl("/api/preferences")) {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(
				MeloPreferencesDocument(
					player = MeloPlayerPreferencesPatch(
						resumeMinDurationSec = sanitized,
					)
				)
			)
		}
		val updated: MeloPreferencesDocument = decodeResponse(response)
		return updated.player?.resumeMinDurationSec?.let {
			MeloPlaybackProgressPolicy.sanitizeResumeMinDurationSec(it)
		} ?: sanitized
	}

	private fun MeloPlayerPreferencesPatch.sanitized(): MeloPlayerPreferencesPatch = copy(
		resumeMinDurationSec = resumeMinDurationSec?.let {
			MeloPlaybackProgressPolicy.sanitizeResumeMinDurationSec(it)
		},
		continueListeningMinPositionSec = continueListeningMinPositionSec?.let {
			MeloPlaybackProgressPolicy.sanitizeMinRecordPositionSec(it)
		},
	)

	suspend fun lookupPlaybackProgress(
		trackId: String,
		source: String? = null,
		sourceId: String? = null,
	): MeloPlaybackProgressLookupResponse {
		val cleanTrackId = trackId.trim()
		if (cleanTrackId.isEmpty()) {
			return MeloPlaybackProgressLookupResponse(found = false, trackKey = "", item = null)
		}
		runCatching { refreshMediaTokenIfNeeded() }
		val response = httpClient.get(buildUrl("/api/playback/progress/lookup")) {
			applyMeloHeaders()
			parameter("track_id", cleanTrackId)
			source?.trim()?.takeIf { it.isNotEmpty() }?.let { parameter("source", it) }
			sourceId?.trim()?.takeIf { it.isNotEmpty() }?.let { parameter("source_id", it) }
		}
		val parsed: MeloPlaybackProgressLookupResponse = decodeResponse(response)
		return parsed.copy(item = parsed.item?.withResolvedUrls())
	}

	suspend fun listPlaybackProgress(
		limit: Int = 20,
		unfinishedOnly: Boolean = true,
		trackIds: List<String> = emptyList(),
		source: String? = null,
	): List<MeloPlaybackProgress> {
		val cleanTrackIds = trackIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(100)
		runCatching { refreshMediaTokenIfNeeded() }
		val response = httpClient.get(buildUrl("/api/playback/progress")) {
			applyMeloHeaders()
			parameter("limit", limit.coerceIn(1, 200))
			if (unfinishedOnly) {
				parameter("unfinished_only", "1")
			}
			if (cleanTrackIds.isNotEmpty()) {
				parameter("track_ids", cleanTrackIds.joinToString(","))
			}
			source?.trim()?.takeIf { it.isNotEmpty() }?.let { parameter("source", it) }
		}
		return decodeResponse<MeloPlaybackProgressListResponse>(response).items.map { it.withResolvedUrls() }
	}

	suspend fun savePlaybackProgress(
		request: MeloPlaybackProgressUpsertRequest,
	): MeloPlaybackProgressWriteResponse {
		val cleanTrackId = request.trackId.trim()
		if (cleanTrackId.isEmpty()) {
			return MeloPlaybackProgressWriteResponse(ok = true, ignored = true, item = null)
		}
		val normalized = request.copy(
			trackId = cleanTrackId,
			source = request.source?.trim()?.takeIf { it.isNotEmpty() },
			sourceId = request.sourceId?.trim()?.takeIf { it.isNotEmpty() },
			title = request.title?.trim()?.takeIf { it.isNotEmpty() },
			artist = request.artist?.trim()?.takeIf { it.isNotEmpty() },
			album = request.album?.trim()?.takeIf { it.isNotEmpty() },
			cover = sanitizeMediaUrlForStorage(request.cover),
			positionMs = request.positionMs.coerceAtLeast(0L),
			durationMs = request.durationMs.coerceAtLeast(0L),
		)
		val response = httpClient.put(buildUrl("/api/playback/progress")) {
			applyMeloHeaders()
			contentType(ContentType.Application.Json)
			setBody(normalized)
		}
		val parsed: MeloPlaybackProgressWriteResponse = decodeResponse(response)
		return parsed.copy(item = parsed.item?.withResolvedUrls())
	}

	suspend fun deletePlaybackProgress(
		trackId: String,
		source: String? = null,
		sourceId: String? = null,
	): MeloPlaybackProgressDeleteResponse {
		val cleanTrackId = trackId.trim()
		if (cleanTrackId.isEmpty()) {
			return MeloPlaybackProgressDeleteResponse(ok = true, deleted = false, trackKey = "")
		}
		val response = httpClient.delete(buildUrl("/api/playback/progress")) {
			applyMeloHeaders()
			parameter("track_id", cleanTrackId)
			source?.trim()?.takeIf { it.isNotEmpty() }?.let { parameter("source", it) }
			sourceId?.trim()?.takeIf { it.isNotEmpty() }?.let { parameter("source_id", it) }
		}
		return decodeResponse(response)
	}

	suspend fun clearAllPlaybackProgress(): MeloPlaybackProgressDeleteResponse {
		val response = httpClient.delete(buildUrl("/api/playback/progress")) {
			applyMeloHeaders()
			parameter("all", "true")
		}
		return decodeResponse(response)
	}

	private fun MeloPlaybackProgress.withResolvedUrls(): MeloPlaybackProgress =
		copy(cover = resolveMediaUrl(cover, forceRefreshMediaToken = true) ?: "")

	private fun MeloTrack.withResolvedUrls(): MeloTrack {
		val resolvedCover = resolveMediaUrl(cover)
		val resolvedPlaybackUrl = resolveMediaUrl(playback.url)
		return copy(
			cover = resolvedCover,
			playback = playback.copy(url = resolvedPlaybackUrl),
		)
	}

	private fun MeloLocalPlaylistSummary.withResolvedUrls(): MeloLocalPlaylistSummary =
		copy(cover = resolveMediaUrl(cover))

	private fun MeloLocalPlaylistDetail.withResolvedUrls(): MeloLocalPlaylistDetail =
		copy(tracks = tracks.map { it.withResolvedUrls() })

	private fun MeloDailyRecommendItem.withResolvedUrls(): MeloDailyRecommendItem =
		copy(track = track.withResolvedUrls())

	private fun MeloDailyRecommendation.withResolvedUrls(): MeloDailyRecommendation =
		copy(items = items.map { it.withResolvedUrls() })

	private fun matchBasePrefix(url: String, base: String): String? {
		val cleanBase = base.trimEnd('/')
		if (cleanBase.isEmpty()) return null
		if (!url.startsWith(cleanBase, ignoreCase = true)) return null
		return if (url.length == cleanBase.length || url[cleanBase.length] in charArrayOf('/', '?', '#')) {
			cleanBase
		} else {
			null
		}
	}

	private fun matchOwnServerBase(
		url: String,
		effectiveBase: String,
		cfg: MeloServerConfig,
	): Pair<String, Boolean>? {
		val normalizedEffective = effectiveBase.trimEnd('/')
		val effectiveMatch = matchBasePrefix(url, normalizedEffective)
		val otherMatches = listOf(cfg.baseUrl, cfg.lanBaseUrl)
			.mapNotNull { candidate -> matchBasePrefix(url, candidate) }
			.filterNot { it.equals(normalizedEffective, ignoreCase = true) }
		val longestOther = otherMatches.maxByOrNull { it.length }
		return when {
			effectiveMatch != null && (longestOther == null || effectiveMatch.length >= longestOther.length) ->
				effectiveMatch to true
			longestOther != null ->
				longestOther to false
			else -> null
		}
	}

	private fun requireBaseUrl(overrideBaseUrl: String? = null): String {
		val candidate = if (overrideBaseUrl != null) {
			MeloSettingsStore.normalizeBaseUrl(overrideBaseUrl)
		} else {
			currentEffectiveBaseUrl()
		}
		if (candidate.isEmpty()) {
			throw MeloApiException(0, "尚未配置 MeloKeep 服务器地址")
		}
		return candidate
	}

	private fun buildUrl(path: String, overrideBaseUrl: String? = null): String {
		val base = requireBaseUrl(overrideBaseUrl)
		val cleanPath = if (path.startsWith("/")) path else "/$path"
		return "$base$cleanPath"
	}

	private fun HttpRequestBuilder.applyMeloHeaders(tokenOverride: String? = null) {
		header("X-MeloKeep-Request", "1")
		val token = tokenOverride ?: settingsStore.currentConfig().bearerToken
		if (token.isNotBlank()) {
			header(HttpHeaders.Authorization, "Bearer $token")
		}
	}

	private fun initialHealthForConfig(config: MeloServerConfig): MeloConnectionHealth =
		if (config.isConfigured) MeloConnectionHealth.CHECKING else MeloConnectionHealth.UNCONFIGURED

	private fun isSameActiveTarget(
		snapshotProfileId: String?,
		snapshotBaseUrl: String,
		snapshotBearerToken: String,
	): Boolean {
		val current = settingsStore.currentConfig()
		return current.isConfigured &&
			settingsStore.activeProfileId.value == snapshotProfileId &&
			current.baseUrl == snapshotBaseUrl &&
			current.bearerToken == snapshotBearerToken
	}

	internal fun recordResponseHealth(
		requestUrl: String,
		statusCode: Int,
		isLoginAttempt: Boolean = false,
	) {
		updateHealthFromResponse(
			requestUrl = requestUrl,
			statusCode = statusCode,
			isLoginAttempt = isLoginAttempt,
			authStatusAuthenticated = null,
		)
	}

	private fun updateHealthFromResponse(
		requestUrl: String,
		statusCode: Int,
		isLoginAttempt: Boolean,
		authStatusAuthenticated: Boolean?,
	) {
		if (isLoginAttempt) return
		val cfg = settingsStore.currentConfig()
		if (!cfg.isConfigured) return
		val requestOrigin = parseHttpOrigin(requestUrl) ?: return
		val candidateBases = buildList {
			add(cfg.baseUrl)
			val effective = currentEffectiveBaseUrl()
			if (effective.isNotBlank()) add(effective)
			if (cfg.lanBaseUrl.isNotBlank()) add(cfg.lanBaseUrl)
		}.map { it.trimEnd('/') }
			.filter { it.isNotEmpty() }
			.distinct()
			.sortedByDescending { it.length }
		val relativePath = candidateBases.firstNotNullOfOrNull { candidateBase ->
			val candidateOrigin = parseHttpOrigin(candidateBase) ?: return@firstNotNullOfOrNull null
			if (!isSameOrigin(candidateOrigin, requestOrigin)) {
				return@firstNotNullOfOrNull null
			}
			extractRelativeApiPath(candidateBase, requestUrl)
		} ?: return
		val normalizedPath = relativePath.trimEnd('/').lowercase()

		when {
			statusCode == 401 -> {
				_connectionHealth.value = MeloConnectionHealth.AUTH_EXPIRED
			}
			statusCode in 200..299 -> {
				if (normalizedPath == "/api/health") return
				if (normalizedPath == "/api/auth/status") {
					when (authStatusAuthenticated) {
						true -> _connectionHealth.value = MeloConnectionHealth.CONNECTED
						false -> _connectionHealth.value = MeloConnectionHealth.AUTH_EXPIRED
						null -> return
					}
					return
				}
				_connectionHealth.value = MeloConnectionHealth.CONNECTED
			}
		}
	}

	private suspend inline fun <reified T> decodeResponse(
		response: HttpResponse,
		isLoginAttempt: Boolean = false,
		recordHealth: Boolean = true,
	): T {
		val text = response.bodyAsText()
		val statusCode = response.status.value
		val requestUrl = response.call.request.url.toString()
		if (!response.status.isSuccess()) {
			if (recordHealth) {
				recordResponseHealth(requestUrl, statusCode, isLoginAttempt = isLoginAttempt)
			}
			throw MeloApiException(
				statusCode = statusCode,
				message = parseApiErrorMessage(text, statusCode, response.headers[HttpHeaders.Location]),
			)
		}
		if (isHtmlBody(text)) {
			throw MeloApiException(
				statusCode = statusCode,
				message = "反代或网关返回错误页面 (HTTP $statusCode)，请检查反代配置或后端运行状态",
			)
		}
		val decoded: T = if (text.isBlank()) {
			meloJson.decodeFromString("{}")
		} else {
			try {
				meloJson.decodeFromString<T>(text)
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				throw MeloApiException(
					statusCode = statusCode,
					message = "服务返回数据解析失败: ${e.message ?: "格式错误"}",
				)
			}
		}
		if (recordHealth) {
			val authStatusAuthenticated = (decoded as? MeloAuthStatus)?.let { !it.required || it.authenticated }
			updateHealthFromResponse(
				requestUrl = requestUrl,
				statusCode = statusCode,
				isLoginAttempt = isLoginAttempt,
				authStatusAuthenticated = authStatusAuthenticated,
			)
		}
		return decoded
	}

	private suspend fun ensureSuccess(response: HttpResponse) {
		val text = response.bodyAsText()
		val statusCode = response.status.value
		val requestUrl = response.call.request.url.toString()
		if (!response.status.isSuccess()) {
			recordResponseHealth(requestUrl, statusCode)
			throw MeloApiException(
				statusCode = statusCode,
				message = parseApiErrorMessage(text, statusCode, response.headers[HttpHeaders.Location]),
			)
		}
		if (!isHtmlBody(text)) {
			recordResponseHealth(requestUrl, statusCode)
		}
	}

	companion object {
		private const val MEDIA_TOKEN_REFRESH_BUFFER_SECONDS = 300L
		private const val MAX_REDIRECT_HOPS = 3
		private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)
		private val LOGIN_REDIRECT_STATUS_CODES = setOf(301, 302, 307, 308)
		private val SERVER_APP_UPDATE_FALLBACK_STATUS_CODES = setOf(0, 401, 404, 405)

		internal fun isHtmlBody(rawBody: String): Boolean {
			val head = rawBody.trimStart().take(1024)
			if (head.isEmpty()) return false
			return head.contains("<!doctype", ignoreCase = true) || head.contains("<html", ignoreCase = true)
		}

		internal data class ParsedHttpOrigin(
			val scheme: String,
			val host: String,
			val port: Int,
		)

		internal fun parseHttpOrigin(rawUrl: String): ParsedHttpOrigin? {
			if (rawUrl.isEmpty() || rawUrl.any { it.isWhitespace() || it.isISOControl() }) {
				return null
			}
			val schemeSep = rawUrl.indexOf("://")
			if (schemeSep <= 0) return null
			val scheme = rawUrl.substring(0, schemeSep).lowercase()
			if (scheme != "http" && scheme != "https") return null

			val afterScheme = rawUrl.substring(schemeSep + 3)
			val endIdx = afterScheme.indexOfAny(charArrayOf('/', '?', '#'))
			val authority = if (endIdx >= 0) afterScheme.substring(0, endIdx) else afterScheme
			if (authority.isEmpty() || '@' in authority || '\\' in authority) {
				return null
			}

			val defaultPort = if (scheme == "https") 443 else 80
			val host: String
			val port: Int
			if (authority.startsWith("[")) {
				val closeBracket = authority.indexOf(']')
				if (closeBracket <= 1) return null
				host = authority.substring(0, closeBracket + 1).lowercase()
				val remainder = authority.substring(closeBracket + 1)
				port = when {
					remainder.isEmpty() -> defaultPort
					remainder.startsWith(":") -> {
						val portStr = remainder.substring(1)
						if (portStr.isEmpty() || !portStr.all { it.isDigit() }) return null
						portStr.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
					}
					else -> return null
				}
			} else {
				if ('[' in authority || ']' in authority) return null
				val firstColon = authority.indexOf(':')
				if (firstColon >= 0) {
					if (authority.indexOf(':', firstColon + 1) >= 0) return null
					host = authority.substring(0, firstColon).lowercase()
					val portStr = authority.substring(firstColon + 1)
					if (portStr.isEmpty() || !portStr.all { it.isDigit() }) return null
					port = portStr.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
				} else {
					host = authority.lowercase()
					port = defaultPort
				}
			}
			if (host.isEmpty()) return null
			return ParsedHttpOrigin(scheme = scheme, host = host, port = port)
		}

		internal fun isSameOrigin(source: ParsedHttpOrigin, target: ParsedHttpOrigin): Boolean =
			source.scheme == target.scheme && source.host == target.host && source.port == target.port

		internal fun isSameHostHttpsUpgrade(source: ParsedHttpOrigin, target: ParsedHttpOrigin): Boolean =
			source.scheme == "http" &&
				target.scheme == "https" &&
				source.host == target.host &&
				((source.port == 80 && target.port == 443) || source.port == target.port)

		internal fun isSafeSameHostRedirect(source: ParsedHttpOrigin, target: ParsedHttpOrigin): Boolean =
			isSameOrigin(source, target) || isSameHostHttpsUpgrade(source, target)

		internal fun shouldForwardBearerToken(targetUrl: String, storedBaseUrl: String): Boolean {
			if (storedBaseUrl.isBlank()) return false
			val storedOrigin = parseHttpOrigin(storedBaseUrl) ?: return false
			val targetOrigin = parseHttpOrigin(targetUrl) ?: return false
			return isSafeSameHostRedirect(storedOrigin, targetOrigin)
		}

		internal fun validateManualRedirectTarget(
			currentUrl: String,
			location: String,
			statusCode: Int,
			contextLabel: String,
		): String {
			val trimmedLocation = location.trim()
			if (trimmedLocation.isEmpty() || trimmedLocation.any { it.isISOControl() }) {
				throw MeloApiException(
					statusCode = statusCode,
					message = "安全拦截：${contextLabel}重定向目标地址无效，请检查反代配置或服务器地址",
				)
			}
			val resolvedUrl = resolveRedirectUrl(currentUrl, trimmedLocation)
			validateRedirectOriginConsistency(
				initialUrl = currentUrl,
				targetUrl = resolvedUrl,
				statusCode = statusCode,
				contextLabel = contextLabel,
			)
			return resolvedUrl
		}

		internal fun validateRedirectOriginConsistency(
			initialUrl: String,
			targetUrl: String,
			statusCode: Int,
			contextLabel: String,
		) {
			val sourceOrigin = parseHttpOrigin(initialUrl)
			val targetOrigin = parseHttpOrigin(targetUrl)
			if (sourceOrigin == null || targetOrigin == null) {
				throw MeloApiException(
					statusCode = statusCode,
					message = "安全拦截：${contextLabel}重定向目标地址无效 ($targetUrl)，请检查反代配置或服务器地址",
				)
			}
			if (sourceOrigin.scheme == "https" && targetOrigin.scheme != "https") {
				throw MeloApiException(
					statusCode = statusCode,
					message = "安全拦截：禁止${contextLabel}从 HTTPS 降级重定向到 HTTP ($targetUrl)，请检查反代配置或服务器地址",
				)
			}
			if (!isSafeSameHostRedirect(sourceOrigin, targetOrigin)) {
				throw MeloApiException(
					statusCode = statusCode,
					message = "安全拦截：禁止${contextLabel}跨主机或跨端口重定向 ($targetUrl)，请检查服务器地址或反代配置",
				)
			}
		}

		private fun resolveRedirectUrl(currentUrl: String, location: String): String {
			val loc = location.trim()
			if (loc.isEmpty()) return ""
			if (loc.startsWith("http://", ignoreCase = true) || loc.startsWith("https://", ignoreCase = true)) {
				return loc
			}
			val schemeSep = currentUrl.indexOf("://")
			if (schemeSep < 0) return loc
			val scheme = currentUrl.substring(0, schemeSep).lowercase()
			if (loc.startsWith("//")) {
				return "$scheme:$loc"
			}
			val locColonIdx = loc.indexOf(':')
			val locSlashIdx = loc.indexOf('/')
			if (locColonIdx > 0 && (locSlashIdx < 0 || locColonIdx < locSlashIdx)) {
				return loc
			}
			val origin = extractOrigin(currentUrl) ?: return loc
			return if (loc.startsWith("/")) {
				"$origin$loc"
			} else {
				val pathPart = currentUrl.substringBefore('#').substringBefore('?')
				val lastSlash = pathPart.lastIndexOf('/')
				val parentDir = if (lastSlash > schemeSep + 2) pathPart.substring(0, lastSlash) else origin
				"$parentDir/$loc"
			}
		}

		private fun extractOrigin(url: String): String? {
			if (parseHttpOrigin(url) == null) return null
			val schemeSep = url.indexOf("://")
			if (schemeSep < 0) return null
			val scheme = url.substring(0, schemeSep).lowercase()
			val afterScheme = url.substring(schemeSep + 3)
			val endIdx = afterScheme.indexOfAny(charArrayOf('/', '?', '#'))
			val authority = if (endIdx >= 0) afterScheme.substring(0, endIdx) else afterScheme
			if (authority.isEmpty()) return null
			return "$scheme://$authority"
		}

		private fun resolveLoginRedirectTarget(resolvedUrl: String, fallbackBase: String): Pair<String, String> {
			val clean = resolvedUrl.substringBefore('#').substringBefore('?')
			if (clean.endsWith("/api/auth/login", ignoreCase = true)) {
				val nextBase = MeloSettingsStore.normalizeBaseUrl(clean.dropLast("/api/auth/login".length))
					.ifBlank { fallbackBase }
				return nextBase to resolvedUrl
			}
			val origin = extractOrigin(clean)
			if (origin != null && clean.trimEnd('/') == origin) {
				val nextBase = MeloSettingsStore.normalizeBaseUrl(clean).ifBlank { fallbackBase }
				return nextBase to "$nextBase/api/auth/login"
			}
			val nextBase = MeloSettingsStore.normalizeBaseUrl(clean).ifBlank { fallbackBase }
			return nextBase to resolvedUrl
		}

		private fun extractBaseUrlFromLoginUrl(url: String): String? {
			val clean = url.substringBefore('#').substringBefore('?')
			if (clean.endsWith("/api/auth/login", ignoreCase = true)) {
				return MeloSettingsStore.normalizeBaseUrl(clean.dropLast("/api/auth/login".length))
					.takeIf { it.isNotBlank() }
			}
			return null
		}

		private fun collectErrorDiagnosticText(throwable: Throwable): String {
			val parts = mutableListOf<String>()
			var current: Throwable? = throwable
			var depth = 0
			while (current != null && depth < 6) {
				current::class.simpleName?.let { parts += it }
				current.message?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
				current = current.cause
				depth++
			}
			return parts.joinToString(" | ")
		}

		private fun buildTechnicalNetworkDetail(url: String, throwable: Throwable): String {
			val typeName = throwable::class.simpleName ?: "Exception"
			val msg = throwable.message?.trim().orEmpty()
			return if (msg.isNotEmpty()) "$typeName: $msg ($url)" else "$typeName ($url)"
		}

		internal fun buildNetworkErrorMessage(url: String, throwable: Throwable): String {
			val combined = collectErrorDiagnosticText(throwable).lowercase()
			return when {
				combined.contains("ssl") ||
					combined.contains("tls") ||
					combined.contains("certificate") ||
					combined.contains("certpath") ||
					combined.contains("trust anchor") ||
					combined.contains("handshake") ||
					combined.contains("pkix") ||
					combined.contains("x509") ->
					"HTTPS 证书校验失败，若使用自签名证书请开启“忽略自签名 SSL 证书” ($url)"
				combined.contains("unknownhost") ||
					combined.contains("unknown host") ||
					combined.contains("dns") ||
					combined.contains("resolve") ||
					combined.contains("nodename") ||
					combined.contains("name or service not known") ||
					combined.contains("eai_") ->
					"域名解析失败 ($url)"
				combined.contains("timeout") ||
					combined.contains("timed out") ||
					combined.contains("connect") ||
					combined.contains("refused") ||
					combined.contains("unreachable") ||
					combined.contains("reset") ||
					combined.contains("eof") ||
					combined.contains("broken pipe") ||
					combined.contains("socket") ->
					"连接超时或端口未开放 ($url)"
				else -> {
					val rawMsg = throwable.message?.trim().takeIf { !it.isNullOrBlank() }
						?: throwable::class.simpleName
						?: "网络异常"
					"无法连接服务器：$rawMsg ($url)"
				}
			}
		}

		private fun isProtectedMediaPath(pathOnly: String): Boolean {
			// Download endpoints require Session/Bearer auth; exclude before the /api/ fallback.
			if (pathOnly == "/api/files/content" || pathOnly.startsWith("/api/navidrome/download/")) {
				return false
			}
			return pathOnly.startsWith("/api/stream/") ||
				pathOnly.startsWith("/api/navidrome/stream/") ||
				pathOnly.startsWith("/api/navidrome/cover/") ||
				pathOnly == "/api/files/audio" ||
				pathOnly == "/api/files/cover" ||
				pathOnly.startsWith("/downloads/") ||
				pathOnly.startsWith("/api/")
		}

		private fun hasQueryParam(url: String, key: String): Boolean {
			return extractQueryParamValue(url, key) != null
		}

		private fun extractQueryParamValue(url: String, key: String): String? {
			val qIndex = url.indexOf('?')
			if (qIndex < 0) return null
			val afterQ = url.substring(qIndex + 1).substringBefore('#')
			for (param in afterQ.split('&')) {
				val name = param.substringBefore('=')
				if (name == key) {
					return if ('=' in param) param.substringAfter('=') else ""
				}
			}
			return null
		}

		private fun stripQueryParam(url: String, key: String): String {
			val qIndex = url.indexOf('?')
			if (qIndex < 0) return url
			val hashIndex = url.indexOf('#')
			val beforeQ = url.substring(0, qIndex)
			val queryEnd = if (hashIndex > qIndex) hashIndex else url.length
			val afterQ = url.substring(qIndex + 1, queryEnd)
			val fragmentPart = if (hashIndex > qIndex) url.substring(hashIndex) else ""
			val kept = afterQ.split('&')
				.filter { it.isNotEmpty() && it.substringBefore('=') != key }
			return if (kept.isEmpty()) {
				"$beforeQ$fragmentPart"
			} else {
				"$beforeQ?${kept.joinToString("&")}$fragmentPart"
			}
		}

		private fun extractNormalizedHttpPath(url: String): String {
			val schemeSep = url.indexOf("://")
			if (schemeSep < 0) return ""
			val afterScheme = url.substring(schemeSep + 3)
			val endOfAuthority = afterScheme.indexOfAny(charArrayOf('/', '?', '#'))
			if (endOfAuthority < 0 || afterScheme[endOfAuthority] != '/') return "/"
			return afterScheme.substring(endOfAuthority).substringBefore('?').substringBefore('#')
		}

		private fun extractRelativeApiPath(baseUrl: String, requestUrl: String): String? {
			val basePath = extractNormalizedHttpPath(baseUrl).trimEnd('/')
			val requestPath = extractNormalizedHttpPath(requestUrl)
			if (requestPath.isEmpty()) return null
			return when {
				basePath.isEmpty() -> requestPath
				requestPath == basePath -> "/"
				requestPath.startsWith("$basePath/") -> requestPath.removePrefix(basePath)
				else -> null
			}
		}

		private fun extractUrlPathOnly(url: String): String {
			val schemeSep = url.indexOf("://")
			val afterAuthority = if (schemeSep >= 0) {
				val afterScheme = url.substring(schemeSep + 3)
				val slashIdx = afterScheme.indexOf('/')
				if (slashIdx >= 0) afterScheme.substring(slashIdx) else "/"
			} else {
				url
			}
			return afterAuthority.substringBefore('?').substringBefore('#')
		}

		private fun isExpiredTimestampedMediaToken(token: String, nowEpochSec: Long): Boolean {
			val clean = token.trim()
			val dotIdx = clean.indexOf('.')
			if (dotIdx <= 0) return false
			val expiresAt = clean.substring(0, dotIdx).toLongOrNull() ?: return false
			return expiresAt <= nowEpochSec + MEDIA_TOKEN_REFRESH_BUFFER_SECONDS
		}

		private fun appendQueryParam(url: String, key: String, value: String): String {
			val hashIndex = url.indexOf('#')
			val mainPart = if (hashIndex >= 0) url.substring(0, hashIndex) else url
			val fragmentPart = if (hashIndex >= 0) url.substring(hashIndex) else ""
			val separator = if ('?' in mainPart) "&" else "?"
			return "$mainPart$separator$key=${value.encodeURLParameter()}$fragmentPart"
		}

		internal fun parseApiErrorMessage(
			rawBody: String,
			statusCode: Int,
			location: String? = null,
		): String {
			if (statusCode in REDIRECT_STATUS_CODES) {
				val loc = location?.trim()?.takeIf { it.isNotEmpty() }
				return if (loc != null) {
					"请求被重定向 ($statusCode -> $loc)，请检查反代配置或服务器地址"
				} else {
					"请求被重定向 ($statusCode)，请检查反代配置或服务器地址"
				}
			}
			val trimmed = rawBody.trim()
			if (isHtmlBody(trimmed)) {
				return "反代或网关返回错误页面 (HTTP $statusCode)，请检查反代配置或后端运行状态"
			}
			if (trimmed.isEmpty()) {
				return "请求失败 ($statusCode)"
			}
			val parsed = runCatching { meloJson.parseToJsonElement(trimmed) }.getOrNull()
			if (parsed is JsonObject) {
				val detailEl = parsed["detail"]
				val extracted = extractDetailText(detailEl)
				if (extracted.isNotBlank()) return extracted
				val msgEl = parsed["message"]
				if (msgEl is JsonPrimitive) {
					msgEl.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
				}
			}
			return trimmed.take(300)
		}

		private fun extractDetailText(el: JsonElement?): String = when (el) {
			null -> ""
			is JsonPrimitive -> el.contentOrNull.orEmpty()
			is JsonArray -> el.mapNotNull { item ->
				when (item) {
					is JsonPrimitive -> item.contentOrNull
					is JsonObject -> item["msg"]?.jsonPrimitive?.contentOrNull
						?: item["message"]?.jsonPrimitive?.contentOrNull
						?: item["detail"]?.jsonPrimitive?.contentOrNull
					else -> null
				}?.takeIf { it.isNotBlank() }
			}.joinToString("；")
			is JsonObject -> el["detail"]?.let { extractDetailText(it) }
				?.takeIf { it.isNotBlank() }
				?: el["message"]?.let { extractDetailText(it) }.orEmpty()
		}

		internal suspend fun readSseFrames(
			channel: ByteReadChannel,
			onFrame: suspend (eventName: String, data: String, eventId: String?) -> Unit,
		) {
			var eventType = ""
			var eventId: String? = null
			val dataLines = mutableListOf<String>()

			suspend fun flushFrame() {
				if (dataLines.isEmpty() && eventType.isEmpty()) {
					eventId = null
					return
				}
				val type = eventType
				val id = eventId
				val data = dataLines.joinToString("\n")
				eventType = ""
				eventId = null
				dataLines.clear()
				onFrame(type, data, id)
			}

			while (true) {
				val line = channel.readLine(LineEnding.Lenient) ?: break
				if (line.isEmpty()) {
					flushFrame()
					continue
				}
				if (line.startsWith(":")) {
					continue
				}
				val colonIdx = line.indexOf(':')
				val field = if (colonIdx >= 0) line.substring(0, colonIdx) else line
				val rawValue = if (colonIdx >= 0) line.substring(colonIdx + 1) else ""
				val value = if (rawValue.startsWith(" ")) rawValue.substring(1) else rawValue
				when (field) {
					"event" -> eventType = value.trim()
					"data" -> dataLines.add(value)
					"id" -> eventId = value.trim()
				}
			}
			flushFrame()
		}

		internal suspend fun parseSseChannel(
			channel: ByteReadChannel,
			emitEvent: suspend (MeloSearchEvent) -> Unit,
		) {
			readSseFrames(channel) { eventType, data, eventId ->
				val parsed = parseSseEvent(eventType, data, eventId)
				if (parsed != null) {
					emitEvent(parsed)
				}
			}
		}

		internal suspend fun parseDailyRecommendSseChannel(
			channel: ByteReadChannel,
			emitEvent: suspend (MeloDailyRecommendEvent) -> Unit,
		) {
			readSseFrames(channel) { eventType, data, _ ->
				val parsed = parseDailyRecommendSseEvent(eventType, data)
				if (parsed != null) {
					emitEvent(parsed)
				}
			}
		}

		internal fun parseDailyRecommendSseEvent(
			eventName: String,
			data: String,
		): MeloDailyRecommendEvent? {
			val normalizedName = eventName.trim().lowercase()
			if (normalizedName == "keepalive") return null
			return when (normalizedName) {
				"status" -> {
					if (data.isBlank()) return null
					runCatching {
						MeloDailyRecommendEvent.Status(
							meloJson.decodeFromString<MeloDailyRecommendStatusPayload>(data)
						)
					}.getOrNull()
				}
				"meta" -> {
					if (data.isBlank()) return null
					runCatching {
						MeloDailyRecommendEvent.Meta(
							meloJson.decodeFromString<MeloDailyRecommendMetaPayload>(data)
						)
					}.getOrNull()
				}
				"item" -> {
					if (data.isBlank()) return null
					runCatching {
						MeloDailyRecommendEvent.Item(
							meloJson.decodeFromString<MeloDailyRecommendItemPayload>(data)
						)
					}.getOrNull()
				}
				"done" -> {
					val payload = if (data.isBlank()) {
						MeloDailyRecommendDonePayload()
					} else {
						runCatching { meloJson.decodeFromString<MeloDailyRecommendDonePayload>(data) }
							.getOrDefault(MeloDailyRecommendDonePayload())
					}
					MeloDailyRecommendEvent.Done(payload)
				}
				"error" -> {
					val detail = parseApiErrorMessage(data, 500)
					MeloDailyRecommendEvent.Error(
						detail = detail.ifBlank { "每日推荐生成失败" },
					)
				}
				else -> null
			}
		}

		internal fun parseSseEvent(
			eventName: String,
			data: String,
			eventId: String? = null,
		): MeloSearchEvent? {
			val normalizedName = eventName.trim().lowercase()
			if (normalizedName == "keepalive") return null
			return when (normalizedName) {
				"candidate" -> {
					if (data.isBlank()) return null
					runCatching {
						MeloSearchEvent.Candidate(
							track = meloJson.decodeFromString<MeloTrack>(data),
							eventId = eventId,
						)
					}.getOrNull()
				}
				"track", "" -> {
					if (data.isBlank()) return null
					runCatching {
						MeloSearchEvent.Track(
							track = meloJson.decodeFromString<MeloTrack>(data),
							eventId = eventId,
						)
					}.getOrNull()
				}
				"source" -> {
					if (data.isBlank()) return null
					runCatching {
						val payload = meloJson.decodeFromString<MeloSourceEventPayload>(data)
						MeloSearchEvent.Source(
							sourceId = payload.id,
							status = payload.status,
							eventId = eventId,
						)
					}.getOrNull()
				}
				"done" -> {
					val payload = if (data.isBlank()) {
						MeloDoneEventPayload()
					} else {
						runCatching { meloJson.decodeFromString<MeloDoneEventPayload>(data) }
							.getOrDefault(MeloDoneEventPayload())
					}
					MeloSearchEvent.Done(
						cancelled = payload.cancelled,
						eventId = eventId,
					)
				}
				"error" -> {
					val detail = parseApiErrorMessage(data, 500)
					MeloSearchEvent.Error(
						detail = detail.ifBlank { "搜索服务出现异常" },
						eventId = eventId,
					)
				}
				else -> null
			}
		}
	}
}
