/*
 * Navic / MeloKeep, a Subsonic music streaming & studio app for Android
 * Copyright (c) 2026 paige & MeloKeep Swarm
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.domain.manager.session.connectivity

import android.content.Context
import android.net.NetworkCapabilities
import androidx.compose.runtime.snapshotFlow
import com.russhwolf.settings.Settings
import io.github.agonie0v0.melokeep.shared.MeloServerConfig
import io.github.agonie0v0.melokeep.shared.MeloSettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import paige.navic.domain.manager.runtime.PreferenceManager
import paige.navic.domain.manager.session.SessionManager
import paige.navic.domain.manager.session.SessionState
import paige.navic.util.Logger
import paige.navic.util.network.NoopTrustManager
import paige.navic.util.network.createSSLSocketFactory
import paige.navic.util.network.extractProxyConfigFromUrl
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import android.net.ConnectivityManager as AndroidConnectivityManager

data class LanRouteState(
	val meloActiveLanUrl: String? = null,
	val navidromeActiveLanUrl: String? = null,
	val isLanNetwork: Boolean = false,
)

data class LanProbeResult(
	val statusCode: Int,
	val body: String,
)

fun interface LanProbeExecutor {
	suspend fun get(
		url: String,
		headers: Map<String, String>,
		trustAllCerts: Boolean,
		timeoutMs: Long,
	): LanProbeResult
}

internal data class ParsedHttpUrlOrigin(
	val scheme: String,
	val host: String,
	val port: Int,
	val basePath: String,
)

class LanRouteManager(
	private val meloSettingsStore: MeloSettingsStore,
	private val navidromeAutoSwitchProvider: () -> Boolean,
	private val navidromePrimaryUrlProvider: () -> String,
	private val navidromeAlternatesProvider: () -> List<String>,
	private val navidromeCredentialsProvider: () -> Pair<String, String>,
	private val trustAllCertsProvider: () -> Boolean,
	private val customHeadersProvider: () -> Map<String, String>,
	private val connectivityStatus: Flow<NetworkStatus> = emptyFlow(),
	private val sessionStateFlowProvider: () -> Flow<SessionState> = { emptyFlow() },
	private val navidromePreferenceChanges: Flow<Unit> = emptyFlow(),
	private val isLanNetworkProvider: () -> Boolean,
	private val clearStreamUrlCache: () -> Unit,
	private val probeExecutor: LanProbeExecutor = defaultLanProbeExecutor(),
	private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
	private val failureCooldownMs: Long = DEFAULT_FAILURE_COOLDOWN_MS,
	private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
	autoStart: Boolean = true,
) {
	constructor(
		context: Context,
		meloSettingsStore: MeloSettingsStore,
		preferenceManager: PreferenceManager,
		connectivityManager: ConnectivityManager,
		settings: Settings,
		sessionManagerProvider: () -> SessionManager,
	) : this(
		meloSettingsStore = meloSettingsStore,
		navidromeAutoSwitchProvider = { preferenceManager.navidromeAutoSwitchLan },
		navidromePrimaryUrlProvider = {
			runCatching { sessionManagerProvider().instanceUrl }
				.getOrElse { settings.getString("instanceUrl", "") }
		},
		navidromeAlternatesProvider = { preferenceManager.alternateServerAddresses },
		navidromeCredentialsProvider = {
			runCatching {
				val sm = sessionManagerProvider()
				sm.username to sm.password
			}.getOrDefault("" to "")
		},
		trustAllCertsProvider = { preferenceManager.dangerousSslNoopEnabled },
		customHeadersProvider = { preferenceManager.customHeadersMap() },
		connectivityStatus = connectivityManager.status,
		sessionStateFlowProvider = {
			flow {
				emitAll(sessionManagerProvider().sessionState)
			}
		},
		navidromePreferenceChanges = snapshotFlow {
			preferenceManager.navidromeAutoSwitchLan to preferenceManager.alternateServerAddresses
		}.distinctUntilChanged().drop(1).map { Unit },
		isLanNetworkProvider = {
			val androidCm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? AndroidConnectivityManager
			val activeCaps = androidCm?.activeNetwork?.let(androidCm::getNetworkCapabilities)
			isLanNetworkCapabilities(activeCaps)
		},
		clearStreamUrlCache = {
			runCatching { sessionManagerProvider().ttlLruCache.clear() }
		},
	)

	private sealed interface Trigger {
		data object Initial : Trigger
		data object NetworkChanged : Trigger
		data object MeloConfigChanged : Trigger
		data object SessionChanged : Trigger
		data object NavidromePrefChanged : Trigger
		data object ManualRefresh : Trigger
		data object CooldownExpired : Trigger
	}

	private val _state = MutableStateFlow(LanRouteState())
	val state: StateFlow<LanRouteState> = _state.asStateFlow()

	private val triggers = MutableSharedFlow<Trigger>(extraBufferCapacity = 32)
	private val reconcileMutex = Mutex()
	private val meloFailureEpoch = AtomicLong(0L)
	private val navidromeFailureEpoch = AtomicLong(0L)

	@Volatile
	private var meloCooldownUntilMs: Long = 0L

	@Volatile
	private var navidromeCooldownUntilMs: Long = 0L

	@Volatile
	private var lastObservedIsLan: Boolean? = null

	private var meloReprobeJob: Job? = null
	private var navidromeReprobeJob: Job? = null

	init {
		if (autoStart) {
			observeTriggers()
		}
	}

	private fun observeTriggers() {
		scope.launch {
			var activeJob: Job? = null
			merge(
				flow { emit(Trigger.Initial) },
				connectivityStatus.map { Trigger.NetworkChanged },
				meloSettingsStore.config
					.map { Triple(it.baseUrl, it.lanBaseUrl, it.autoSwitchLan) }
					.distinctUntilChanged()
					.drop(1)
					.map { Trigger.MeloConfigChanged },
				flow {
					emitAll(sessionStateFlowProvider())
				}
					.map { (it is SessionState.Authenticated) to navidromePrimaryUrlProvider() }
					.distinctUntilChanged()
					.drop(1)
					.map { Trigger.SessionChanged },
				navidromePreferenceChanges.map { Trigger.NavidromePrefChanged },
				triggers,
			).collect { trigger ->
				if (trigger is Trigger.ManualRefresh) {
					meloCooldownUntilMs = 0L
					navidromeCooldownUntilMs = 0L
					meloReprobeJob?.cancel()
					navidromeReprobeJob?.cancel()
				} else if (trigger is Trigger.MeloConfigChanged) {
					meloCooldownUntilMs = 0L
					meloReprobeJob?.cancel()
				} else if (trigger is Trigger.NavidromePrefChanged || trigger is Trigger.SessionChanged) {
					navidromeCooldownUntilMs = 0L
					navidromeReprobeJob?.cancel()
				}

				activeJob?.cancel()
				activeJob = launch {
					reconcileRoutes()
				}
			}
		}
	}

	fun effectiveMeloBaseUrl(): String {
		val cfg = meloSettingsStore.currentConfig()
		val activeLan = _state.value.meloActiveLanUrl
		return if (activeLan != null && isMeloLanEligible(cfg)) {
			activeLan
		} else {
			cfg.baseUrl
		}
	}

	fun effectiveNavidromeLanUrl(): String? {
		if (!navidromeAutoSwitchProvider()) return null
		val primary = navidromePrimaryUrlProvider().trim()
		if (primary.isBlank() || isPrivateOrLocalHost(primary)) return null
		return _state.value.navidromeActiveLanUrl
	}

	fun refreshNow() {
		meloCooldownUntilMs = 0L
		navidromeCooldownUntilMs = 0L
		meloReprobeJob?.cancel()
		navidromeReprobeJob?.cancel()
		triggers.tryEmit(Trigger.ManualRefresh)
	}

	fun reportLanFailure(forMelo: Boolean) {
		val now = nowMsProvider()
		val cooldownUntil = now + failureCooldownMs
		var clearedActiveRoute = false

		if (forMelo) {
			meloFailureEpoch.incrementAndGet()
			meloCooldownUntilMs = cooldownUntil
			_state.update { current ->
				if (current.meloActiveLanUrl != null) {
					clearedActiveRoute = true
					current.copy(meloActiveLanUrl = null)
				} else {
					current
				}
			}
			meloReprobeJob?.cancel()
			meloReprobeJob = scope.launch {
				delay(failureCooldownMs)
				triggers.tryEmit(Trigger.CooldownExpired)
			}
		} else {
			navidromeFailureEpoch.incrementAndGet()
			navidromeCooldownUntilMs = cooldownUntil
			_state.update { current ->
				if (current.navidromeActiveLanUrl != null) {
					clearedActiveRoute = true
					current.copy(navidromeActiveLanUrl = null)
				} else {
					current
				}
			}
			navidromeReprobeJob?.cancel()
			navidromeReprobeJob = scope.launch {
				delay(failureCooldownMs)
				triggers.tryEmit(Trigger.CooldownExpired)
			}
		}

		// Always clear stream URL cache on failure so cached LAN URLs don't linger.
		if (clearedActiveRoute || forMelo || !forMelo) {
			clearStreamUrlCache()
		}
		Logger.w(
			TAG,
			"Reported LAN failure (forMelo=$forMelo, clearedActive=$clearedActiveRoute, cooldownMs=$failureCooldownMs)"
		)
	}

	internal suspend fun reconcileNowForTest(clearCooldowns: Boolean = false) {
		if (clearCooldowns) {
			meloCooldownUntilMs = 0L
			navidromeCooldownUntilMs = 0L
		}
		reconcileRoutes()
	}

	private suspend fun reconcileRoutes() {
		reconcileMutex.withLock {
			val isLan = runCatching { isLanNetworkProvider() }.getOrDefault(false)
			val wasLan = lastObservedIsLan
			lastObservedIsLan = isLan

			if (!isLan) {
				meloCooldownUntilMs = 0L
				navidromeCooldownUntilMs = 0L
				meloReprobeJob?.cancel()
				navidromeReprobeJob?.cancel()
				applyResolvedState(
					meloLanUrl = null,
					navidromeLanUrl = null,
					isLanNetwork = false,
				)
				return
			}

			// Transitioning onto Wi-Fi/Ethernet clears stale cooldowns for immediate probing.
			if (wasLan == false) {
				meloCooldownUntilMs = 0L
				navidromeCooldownUntilMs = 0L
				meloReprobeJob?.cancel()
				navidromeReprobeJob?.cancel()
			}

			_state.update { it.copy(isLanNetwork = true) }

			val nextMeloLanUrl = resolveMeloLanUrl()
			val nextNavidromeLanUrl = resolveNavidromeLanUrl()

			val stillLan = runCatching { isLanNetworkProvider() }.getOrDefault(false)
			if (!stillLan) {
				applyResolvedState(
					meloLanUrl = null,
					navidromeLanUrl = null,
					isLanNetwork = false,
				)
				return
			}

			applyResolvedState(
				meloLanUrl = nextMeloLanUrl,
				navidromeLanUrl = nextNavidromeLanUrl,
				isLanNetwork = true,
			)
		}
	}

	private suspend fun resolveMeloLanUrl(): String? {
		val cfg = meloSettingsStore.currentConfig()
		if (!isMeloLanEligible(cfg)) return null

		val normalizedLan = MeloSettingsStore.normalizeBaseUrl(cfg.lanBaseUrl).trimEnd('/')
		if (normalizedLan.isBlank()) return null

		val now = nowMsProvider()
		if (now < meloCooldownUntilMs) {
			return null
		}

		val epochAtStart = meloFailureEpoch.get()
		val trustAll = trustAllCertsProvider()
		val headers = customHeadersProvider() + mapOf(
			"X-MeloKeep-Request" to "1",
			"User-Agent" to USER_AGENT,
		)
		val probeUrl = "$normalizedLan/api/health"
		val result = try {
			probeExecutor.get(
				url = probeUrl,
				headers = headers,
				trustAllCerts = trustAll,
				timeoutMs = PROBE_TIMEOUT_MS,
			)
		} catch (e: CancellationException) {
			throw e
		} catch (_: Throwable) {
			return null
		}

		if (epochAtStart != meloFailureEpoch.get() || nowMsProvider() < meloCooldownUntilMs) {
			return null
		}

		return if (isValidMeloHealthResponse(result.statusCode, result.body)) {
			normalizedLan
		} else {
			null
		}
	}

	private suspend fun resolveNavidromeLanUrl(): String? {
		if (!navidromeAutoSwitchProvider()) return null

		val primary = navidromePrimaryUrlProvider().trim()
		val alternates = navidromeAlternatesProvider()
		val candidates = selectNavidromeLanCandidates(primary, alternates)
		if (candidates.isEmpty()) return null

		val now = nowMsProvider()
		if (now < navidromeCooldownUntilMs) {
			return null
		}

		val epochAtStart = navidromeFailureEpoch.get()
		val (username, password) = navidromeCredentialsProvider()
		val authenticatedPing = username.isNotBlank() && password.isNotBlank()
		val trustAll = trustAllCertsProvider()
		val headers = customHeadersProvider() + mapOf("User-Agent" to USER_AGENT)

		for (candidate in candidates) {
			if (epochAtStart != navidromeFailureEpoch.get() || nowMsProvider() < navidromeCooldownUntilMs) {
				return null
			}
			val pingUrl = buildNavidromePingUrl(candidate, username, password)
			val result = try {
				probeExecutor.get(
					url = pingUrl,
					headers = headers,
					trustAllCerts = trustAll,
					timeoutMs = PROBE_TIMEOUT_MS,
				)
			} catch (e: CancellationException) {
				throw e
			} catch (_: Throwable) {
				continue
			}

			if (epochAtStart != navidromeFailureEpoch.get() || nowMsProvider() < navidromeCooldownUntilMs) {
				return null
			}

			if (isValidNavidromePingResponse(result.statusCode, result.body, authenticatedPing)) {
				return candidate
			}
		}

		return null
	}

	private fun applyResolvedState(
		meloLanUrl: String?,
		navidromeLanUrl: String?,
		isLanNetwork: Boolean,
	) {
		var routeChanged = false
		_state.update { prev ->
			if (prev.meloActiveLanUrl != meloLanUrl || prev.navidromeActiveLanUrl != navidromeLanUrl) {
				routeChanged = true
			}
			LanRouteState(
				meloActiveLanUrl = meloLanUrl,
				navidromeActiveLanUrl = navidromeLanUrl,
				isLanNetwork = isLanNetwork,
			)
		}
		if (routeChanged) {
			clearStreamUrlCache()
			Logger.i(
				TAG,
				"LAN route updated: isLan=$isLanNetwork, melo=$meloLanUrl, navidrome=$navidromeLanUrl"
			)
		}
	}

	companion object {
		private const val TAG = "LanRouteManager"
		private const val USER_AGENT = "MeloKeep"
		const val PROBE_TIMEOUT_MS = 1_200L
		const val DEFAULT_FAILURE_COOLDOWN_MS = 15_000L
		private const val FAILOVER_CONNECT_TIMEOUT_MS = 2_500

		private val probeJson = Json {
			ignoreUnknownKeys = true
			isLenient = true
		}

		private val baseProbeClient: OkHttpClient by lazy {
			OkHttpClient.Builder()
				.proxy(Proxy.NO_PROXY)
				.followRedirects(false)
				.followSslRedirects(false)
				.connectTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
				.readTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
				.writeTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
				.callTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
				.build()
		}

		fun defaultLanProbeExecutor(): LanProbeExecutor = LanProbeExecutor { url, headers, trustAllCerts, timeoutMs ->
			withContext(Dispatchers.IO) {
				val client = baseProbeClient.newBuilder()
					.connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
					.readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
					.writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
					.callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
					.apply {
						if (trustAllCerts) {
							val noopTrustManager = NoopTrustManager()
							createSSLSocketFactory(arrayOf(noopTrustManager))?.let {
								sslSocketFactory(it, noopTrustManager)
							}
							hostnameVerifier { _, _ -> true }
						}
					}
					.build()

				val reqBuilder = Request.Builder().url(url)
				headers.forEach { (key, value) ->
					reqBuilder.header(key, value)
				}
				client.newCall(reqBuilder.build()).execute().use { response ->
					LanProbeResult(
						statusCode = response.code,
						body = response.body.string(),
					)
				}
			}
		}

		fun isLanNetworkCapabilities(caps: NetworkCapabilities?): Boolean {
			if (caps == null) return false
			return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
				caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
		}

		internal fun isMeloLanEligible(cfg: MeloServerConfig): Boolean {
			if (!cfg.autoSwitchLan) return false
			if (cfg.lanBaseUrl.isBlank() || cfg.baseUrl.isBlank()) return false
			if (isPrivateOrLocalHost(cfg.baseUrl)) return false
			val normalizedBase = MeloSettingsStore.normalizeBaseUrl(cfg.baseUrl).trimEnd('/')
			val normalizedLan = MeloSettingsStore.normalizeBaseUrl(cfg.lanBaseUrl).trimEnd('/')
			if (normalizedLan.isBlank()) return false
			if (!normalizedLan.startsWith("http://", ignoreCase = true) &&
				!normalizedLan.startsWith("https://", ignoreCase = true)
			) {
				return false
			}
			return !normalizedLan.equals(normalizedBase, ignoreCase = true)
		}

		fun isPrivateOrLocalHost(url: String): Boolean {
			val host = extractNormalizedHost(url) ?: return false
			if (host == "localhost" ||
				host.endsWith(".localhost") ||
				host.endsWith(".local") ||
				host.endsWith(".lan") ||
				host.endsWith(".internal")
			) {
				return true
			}

			val ipv4 = parseIpv4Octets(host)
			if (ipv4 != null) {
				return isPrivateIpv4Octets(ipv4)
			}

			val zoneStripped = host.substringBefore('%')
			if (isNumericIpv6Literal(zoneStripped)) {
				val addr = runCatching { InetAddress.getByName(zoneStripped) }.getOrNull() ?: return false
				return when (addr) {
					is Inet4Address -> isPrivateIpv4Octets(addr.address.map { it.toInt() and 0xFF })
					is Inet6Address -> isPrivateOrLocalIpv6Bytes(addr.address)
					else -> false
				}
			}

			return false
		}

		fun selectNavidromeLanCandidates(primaryUrl: String, alternates: List<String>): List<String> {
			val normalizedPrimary = normalizeHttpBaseUrl(primaryUrl) ?: return emptyList()
			if (isPrivateOrLocalHost(normalizedPrimary)) return emptyList()
			val primaryOrigin = parseHttpOrigin(normalizedPrimary) ?: return emptyList()

			val result = ArrayList<String>(alternates.size)
			val seen = HashSet<String>()
			for (rawAlt in alternates) {
				val normalizedAlt = normalizeHttpBaseUrl(rawAlt) ?: continue
				if (!isPrivateOrLocalHost(normalizedAlt)) continue
				val altOrigin = parseHttpOrigin(normalizedAlt) ?: continue
				if (altOrigin.host.equals(primaryOrigin.host, ignoreCase = true) &&
					altOrigin.port == primaryOrigin.port
				) {
					continue
				}
				if (seen.add(normalizedAlt.lowercase())) {
					result.add(normalizedAlt)
				}
			}
			return result
		}

		fun normalizeHttpBaseUrl(raw: String): String? {
			val cleaned = raw.trim()
				.replace('\uFF1A', ':')
				.replace('\uFF0F', '/')
				.substringBefore('#')
				.substringBefore('?')
				.trim()
			if (cleaned.isEmpty() || cleaned.any { it.isWhitespace() || it.isISOControl() }) {
				return null
			}

			val schemeSep = cleaned.indexOf("://")
			val withScheme = if (schemeSep >= 0) {
				val scheme = cleaned.substring(0, schemeSep).lowercase()
				if (scheme != "http" && scheme != "https") return null
				val rest = cleaned.substring(schemeSep + 3).trimStart('/')
				if (rest.isEmpty()) return null
				"$scheme://$rest"
			} else {
				val defaultScheme = if (isPrivateOrLocalHost(cleaned)) "http" else "https"
				"$defaultScheme://$cleaned"
			}

			val parsed = withScheme.toHttpUrlOrNull() ?: return null
			if (parsed.scheme != "http" && parsed.scheme != "https") return null
			val path = parsed.encodedPath.trimEnd('/')
			val defaultPort = if (parsed.scheme == "https") 443 else 80
			val hostPart = if (parsed.host.contains(':')) "[${parsed.host}]" else parsed.host
			val portPart = if (parsed.port != defaultPort) ":${parsed.port}" else ""
			return "${parsed.scheme}://$hostPart$portPart$path"
		}

		fun isValidMeloHealthResponse(statusCode: Int, body: String): Boolean {
			if (statusCode !in 200..299) return false
			if (isHtmlBody(body)) return false
			val obj = runCatching { probeJson.parseToJsonElement(body) as? JsonObject }.getOrNull()
				?: return false
			val ok = (obj["ok"] as? JsonPrimitive)?.booleanOrNull == true
			val backend = (obj["backend"] as? JsonPrimitive)
				?.takeIf { it.isString }
				?.content
				?.trim()
			return ok && !backend.isNullOrEmpty()
		}

		fun isValidNavidromePingResponse(
			statusCode: Int,
			body: String,
			authenticatedPing: Boolean,
		): Boolean {
			if (statusCode != 200) return false
			if (isHtmlBody(body)) return false
			val trimmed = body.trim()

			if (trimmed.startsWith("{")) {
				val root = runCatching { probeJson.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
					?: return false
				val subResp = root["subsonic-response"] as? JsonObject ?: return false
				val status = (subResp["status"] as? JsonPrimitive)?.content?.trim()
				val hasError = subResp["error"] != null
				return status.equals("ok", ignoreCase = true) && !hasError
			}

			if (trimmed.startsWith("<")) {
				val lower = trimmed.lowercase()
				if (!lower.contains("subsonic-response")) return false
				if (lower.contains("<error") ||
					lower.contains("status=\"failed\"") ||
					lower.contains("status='failed'")
				) {
					return false
				}
				return lower.contains("status=\"ok\"") || lower.contains("status='ok'")
			}

			if (authenticatedPing) {
				return false
			}

			return trimmed.isEmpty() ||
				trimmed.equals("ok", ignoreCase = true) ||
				trimmed.equals("pong", ignoreCase = true)
		}

		fun buildNavidromePingUrl(
			baseUrl: String,
			username: String,
			password: String,
			salt: String = generateSalt(),
		): String {
			val base = baseUrl.trim().trimEnd('/')
			val user = username.trim()
			if (user.isEmpty() || password.isEmpty()) {
				return "$base/ping"
			}
			val tokenBytes = MessageDigest.getInstance("MD5")
				.digest((password + salt).toByteArray(Charsets.UTF_8))
			val token = tokenBytes.joinToString("") { "%02x".format(it) }
			val encodedUser = URLEncoder.encode(user, "UTF-8")
			val encodedClient = URLEncoder.encode(USER_AGENT, "UTF-8")
			return "$base/rest/ping.view?u=$encodedUser&t=$token&s=$salt&v=1.16.1&c=$encodedClient&f=json"
		}

		internal fun parseHttpOrigin(rawUrl: String): ParsedHttpUrlOrigin? {
			val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return null
			if (parsed.scheme != "http" && parsed.scheme != "https") return null
			return ParsedHttpUrlOrigin(
				scheme = parsed.scheme.lowercase(),
				host = parsed.host.lowercase(),
				port = parsed.port,
				basePath = parsed.encodedPath.trimEnd('/'),
			)
		}

		internal fun matchesBaseUrl(url: HttpUrl, baseUrl: String): Boolean {
			val origin = parseHttpOrigin(baseUrl) ?: return false
			if (!url.scheme.equals(origin.scheme, ignoreCase = true)) return false
			if (!url.host.equals(origin.host, ignoreCase = true)) return false
			if (url.port != origin.port) return false
			if (origin.basePath.isEmpty()) return true
			val path = url.encodedPath
			return path == origin.basePath || path.startsWith("${origin.basePath}/")
		}

		internal fun rewriteUrlOriginAndBasePath(
			url: HttpUrl,
			fromBaseUrl: String,
			toBaseUrl: String,
		): HttpUrl? {
			val fromOrigin = parseHttpOrigin(fromBaseUrl) ?: return null
			val toOrigin = parseHttpOrigin(toBaseUrl) ?: return null
			if (!url.scheme.equals(fromOrigin.scheme, ignoreCase = true)) return null
			if (!url.host.equals(fromOrigin.host, ignoreCase = true)) return null
			if (url.port != fromOrigin.port) return null

			val reqPath = url.encodedPath
			val relativePath = when {
				fromOrigin.basePath.isEmpty() -> reqPath
				reqPath == fromOrigin.basePath -> "/"
				reqPath.startsWith("${fromOrigin.basePath}/") -> reqPath.removePrefix(fromOrigin.basePath)
				else -> return null
			}
			val combinedPath = buildString {
				append(toOrigin.basePath)
				if (!relativePath.startsWith("/")) append('/')
				append(relativePath)
			}
			return url.newBuilder()
				.scheme(toOrigin.scheme)
				.host(toOrigin.host)
				.port(toOrigin.port)
				.encodedPath(combinedPath)
				.build()
		}

		internal fun OkHttpClient.Builder.applyLanBypassProxy(proxyUrl: String?): OkHttpClient.Builder {
			val configuredProxy = proxyUrl?.let(::extractProxyConfigFromUrl) ?: return this
			return proxySelector(
				object : ProxySelector() {
					override fun select(uri: URI?): List<Proxy> {
						val host = uri?.host
						return if (host != null && isPrivateOrLocalHost(host)) {
							listOf(Proxy.NO_PROXY)
						} else {
							listOf(configuredProxy)
						}
					}

					override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
				}
			)
		}

		internal fun createMeloLanFailoverInterceptor(
			activeLanUrlProvider: () -> String?,
			logicalBaseUrlProvider: () -> String,
			onLanFailure: () -> Unit,
			skipHealthEndpoint: Boolean = true,
			lanConnectTimeoutMs: Int = FAILOVER_CONNECT_TIMEOUT_MS,
		): Interceptor = Interceptor { chain ->
			val originalRequest = chain.request()
			val activeLan = activeLanUrlProvider()?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
				?: return@Interceptor chain.proceed(originalRequest)

			if (!matchesBaseUrl(originalRequest.url, activeLan)) {
				return@Interceptor chain.proceed(originalRequest)
			}

			if (skipHealthEndpoint && isMeloHealthPath(originalRequest.url, activeLan)) {
				return@Interceptor chain.proceed(originalRequest)
			}

			val attemptChain = if (lanConnectTimeoutMs in 1 until chain.connectTimeoutMillis()) {
				chain.withConnectTimeout(lanConnectTimeoutMs, TimeUnit.MILLISECONDS)
			} else {
				chain
			}

			try {
				attemptChain.proceed(originalRequest)
			} catch (e: IOException) {
				if (chain.call().isCanceled()) {
					throw e
				}
				onLanFailure()
				val logicalBase = logicalBaseUrlProvider().trim().trimEnd('/')
				if (logicalBase.isEmpty() || originalRequest.body?.isOneShot() == true) {
					throw e
				}
				val fallbackUrl = rewriteUrlOriginAndBasePath(
					url = originalRequest.url,
					fromBaseUrl = activeLan,
					toBaseUrl = logicalBase,
				) ?: throw e
				if (fallbackUrl == originalRequest.url) {
					throw e
				}
				val fallbackRequest = originalRequest.newBuilder()
					.url(fallbackUrl)
					.build()
				chain.proceed(fallbackRequest)
			}
		}

		private fun isMeloHealthPath(url: HttpUrl, activeBaseUrl: String): Boolean {
			val basePath = parseHttpOrigin(activeBaseUrl)?.basePath.orEmpty()
			val reqPath = url.encodedPath.trimEnd('/')
			val relative = when {
				basePath.isEmpty() -> reqPath
				reqPath == basePath -> ""
				reqPath.startsWith("$basePath/") -> reqPath.removePrefix(basePath)
				else -> reqPath
			}
			return relative.equals("/api/health", ignoreCase = true)
		}

		private fun generateSalt(): String = (1..12)
			.map { "0123456789abcdef".random() }
			.joinToString("")

		private fun isHtmlBody(rawBody: String): Boolean {
			val head = rawBody.trimStart().take(1024)
			if (head.isEmpty()) return false
			return head.contains("<!doctype", ignoreCase = true) ||
				head.contains("<html", ignoreCase = true)
		}

		private fun extractNormalizedHost(rawUrl: String): String? {
			val trimmed = rawUrl.trim()
			if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || it.isISOControl() }) {
				return null
			}
			val schemeSep = trimmed.indexOf("://")
			val afterScheme = if (schemeSep >= 0) {
				val scheme = trimmed.substring(0, schemeSep).lowercase()
				if (scheme.isEmpty() || (scheme != "http" && scheme != "https")) return null
				trimmed.substring(schemeSep + 3)
			} else {
				trimmed
			}
			val endIdx = afterScheme.indexOfAny(charArrayOf('/', '?', '#'))
			val authority = (if (endIdx >= 0) afterScheme.substring(0, endIdx) else afterScheme)
				.substringAfterLast('@')
				.trim()
			if (authority.isEmpty()) return null

			val host = when {
				authority.startsWith("[") -> {
					val closeIdx = authority.indexOf(']')
					if (closeIdx <= 1) return null
					authority.substring(1, closeIdx)
				}
				authority.count { it == ':' } >= 2 -> authority
				else -> authority.substringBefore(':')
			}
			return host.trim().trimEnd('.').lowercase().takeIf { it.isNotEmpty() }
		}

		private fun parseIpv4Octets(host: String): List<Int>? {
			val parts = host.split('.')
			if (parts.size != 4) return null
			val octets = ArrayList<Int>(4)
			for (part in parts) {
				if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return null
				val value = part.toIntOrNull() ?: return null
				if (value !in 0..255) return null
				octets.add(value)
			}
			return octets
		}

		private fun isPrivateIpv4Octets(octets: List<Int>): Boolean {
			if (octets.size != 4) return false
			val a = octets[0]
			val b = octets[1]
			return a == 127 ||
				a == 10 ||
				(a == 192 && b == 168) ||
				(a == 172 && b in 16..31)
		}

		private fun isNumericIpv6Literal(host: String): Boolean {
			if (':' !in host) return false
			return host.all { ch ->
				ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F' || ch == ':' || ch == '.'
			}
		}

		private fun isPrivateOrLocalIpv6Bytes(bytes: ByteArray): Boolean {
			if (bytes.size != 16) return false
			val isLoopback = (0 until 15).all { bytes[it] == 0.toByte() } && bytes[15] == 1.toByte()
			if (isLoopback) return true
			val b0 = bytes[0].toInt() and 0xFF
			val b1 = bytes[1].toInt() and 0xFF
			// fc00::/7 (Unique Local Addresses: fc00:: - fdff::)
			if ((b0 and 0xFE) == 0xFC) return true
			// fe80::/10 (Link-Local Addresses: fe80:: - febf::)
			if (b0 == 0xFE && (b1 and 0xC0) == 0x80) return true
			return false
		}
	}
}
