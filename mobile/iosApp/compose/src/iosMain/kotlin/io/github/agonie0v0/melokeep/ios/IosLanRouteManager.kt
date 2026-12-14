@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.agonie0v0.melokeep.ios

import io.github.agonie0v0.melokeep.shared.MeloServerConfig
import io.github.agonie0v0.melokeep.shared.MeloSettingsStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineCapability
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.URLBuilder
import io.ktor.http.content.OutgoingContent
import io.ktor.http.encodeURLParameter
import io.ktor.http.takeFrom
import io.ktor.utils.io.InternalAPI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin
import kotlin.random.Random
import kotlin.time.TimeMark
import kotlin.time.TimeSource

interface IosLanProbeCallback {
	fun onComplete(statusCode: Int, body: String, errorMessage: String?)
}

interface IosLanProbePlatformDelegate {
	fun probeGet(url: String, timeoutMs: Long, callback: IosLanProbeCallback)
}

data class IosLanNetworkSnapshot(
	val isLanNetwork: Boolean = false,
	val pathFingerprint: String = "",
	val initialized: Boolean = false,
)

object IosLanNetworkBridge {
	private val _networkState = MutableStateFlow(IosLanNetworkSnapshot())
	val networkState: StateFlow<IosLanNetworkSnapshot> = _networkState.asStateFlow()

	private val _foregroundTicks = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
	val foregroundTicks: SharedFlow<Unit> = _foregroundTicks.asSharedFlow()

	@kotlin.concurrent.Volatile
	private var probeDelegate: IosLanProbePlatformDelegate? = null

	fun registerProbeDelegate(delegate: IosLanProbePlatformDelegate) {
		probeDelegate = delegate
	}

	fun updateNetworkPath(isLanNetwork: Boolean, pathFingerprint: String) {
		_networkState.value = IosLanNetworkSnapshot(
			isLanNetwork = isLanNetwork,
			pathFingerprint = pathFingerprint,
			initialized = true,
		)
	}

	fun notifyForegroundRefresh() {
		_foregroundTicks.tryEmit(Unit)
	}

	internal fun currentProbeDelegate(): IosLanProbePlatformDelegate? = probeDelegate
}

data class IosLanRouteState(
	val meloActiveLanUrl: String? = null,
	val navidromeActiveLanUrl: String? = null,
	val isLanNetwork: Boolean = false,
)

data class IosLanProbeResult(
	val statusCode: Int,
	val body: String,
)

internal data class IosHttpOrigin(
	val scheme: String,
	val host: String,
	val port: Int,
	val basePath: String,
)

class IosLanRouteManager(
	private val meloSettingsStore: MeloSettingsStore,
	private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
	private val failureCooldownMs: Long = DEFAULT_FAILURE_COOLDOWN_MS,
) {
	private sealed interface Trigger {
		data class NetworkChanged(val snapshot: IosLanNetworkSnapshot) : Trigger
		data object ForegroundRefresh : Trigger
		data object MeloConfigChanged : Trigger
		data object NavidromeServerChanged : Trigger
		data object ManualRefresh : Trigger
		data object CooldownExpired : Trigger
	}

	private val _state = MutableStateFlow(IosLanRouteState())
	val state: StateFlow<IosLanRouteState> = _state.asStateFlow()

	private val triggers = MutableSharedFlow<Trigger>(extraBufferCapacity = 32)
	private val reconcileMutex = Mutex()
	private val meloFailureEpoch = MutableStateFlow(0L)
	private val navidromeFailureEpoch = MutableStateFlow(0L)

	@kotlin.concurrent.Volatile
	private var activeNavidromeServer: NavidromeServerProfile? = null

	@kotlin.concurrent.Volatile
	private var navidromeServerBound = false

	@kotlin.concurrent.Volatile
	private var meloCooldownStart: TimeMark? = null

	@kotlin.concurrent.Volatile
	private var navidromeCooldownStart: TimeMark? = null

	@kotlin.concurrent.Volatile
	private var lastNetworkKey: Pair<Boolean, String>? = null

	private var meloReprobeJob: Job? = null
	private var navidromeReprobeJob: Job? = null

	init {
		observeTriggers()
	}

	fun bindNavidromeServerFlow(serverFlow: Flow<NavidromeServerProfile?>) {
		if (navidromeServerBound) return
		navidromeServerBound = true
		scope.launch {
			serverFlow
				.distinctUntilChanged()
				.collect { server ->
					activeNavidromeServer = server
					triggers.tryEmit(Trigger.NavidromeServerChanged)
				}
		}
	}

	private fun observeTriggers() {
		scope.launch {
			var activeJob: Job? = null
			merge(
				IosLanNetworkBridge.networkState
					.map { it.isLanNetwork to it.pathFingerprint }
					.distinctUntilChanged()
					.map { IosLanNetworkBridge.networkState.value }
					.map { Trigger.NetworkChanged(it) },
				IosLanNetworkBridge.foregroundTicks
					.map { Trigger.ForegroundRefresh },
				meloSettingsStore.config
					.map { Triple(it.baseUrl, it.lanBaseUrl, it.autoSwitchLan) }
					.distinctUntilChanged()
					.drop(1)
					.map { Trigger.MeloConfigChanged },
				triggers,
			).collect { trigger ->
				when (trigger) {
					is Trigger.ManualRefresh -> {
						meloCooldownStart = null
						navidromeCooldownStart = null
						meloReprobeJob?.cancel()
						navidromeReprobeJob?.cancel()
					}
					is Trigger.MeloConfigChanged -> {
						meloCooldownStart = null
						meloReprobeJob?.cancel()
					}
					is Trigger.NavidromeServerChanged -> {
						navidromeCooldownStart = null
						navidromeReprobeJob?.cancel()
					}
					is Trigger.NetworkChanged -> {
						val currentKey = trigger.snapshot.isLanNetwork to trigger.snapshot.pathFingerprint
						val prevKey = lastNetworkKey
						lastNetworkKey = currentKey
						if (!trigger.snapshot.isLanNetwork || prevKey != currentKey) {
							meloCooldownStart = null
							navidromeCooldownStart = null
							meloReprobeJob?.cancel()
							navidromeReprobeJob?.cancel()
						}
					}
					is Trigger.ForegroundRefresh -> {
						if (!IosLanNetworkBridge.networkState.value.isLanNetwork) {
							return@collect
						}
					}
					is Trigger.CooldownExpired -> Unit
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

	fun effectiveNavidromeBaseUrl(server: NavidromeServerProfile?): String {
		if (server == null) return ""
		val activeLan = _state.value.navidromeActiveLanUrl
		return if (activeLan != null && isNavidromeLanEligible(server)) {
			activeLan
		} else {
			server.url
		}
	}

	fun isUrlMatchingActiveLan(url: String, forMelo: Boolean): Boolean {
		val activeLan = if (forMelo) {
			_state.value.meloActiveLanUrl
		} else {
			_state.value.navidromeActiveLanUrl
		} ?: return false
		return matchesBaseUrl(url, activeLan)
	}

	fun refreshNow() {
		meloCooldownStart = null
		navidromeCooldownStart = null
		meloReprobeJob?.cancel()
		navidromeReprobeJob?.cancel()
		triggers.tryEmit(Trigger.ManualRefresh)
	}

	fun reportLanFailure(forMelo: Boolean) {
		val mark = TimeSource.Monotonic.markNow()
		if (forMelo) {
			meloFailureEpoch.update { it + 1L }
			meloCooldownStart = mark
			_state.update { current ->
				if (current.meloActiveLanUrl != null) {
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
			navidromeFailureEpoch.update { it + 1L }
			navidromeCooldownStart = mark
			_state.update { current ->
				if (current.navidromeActiveLanUrl != null) {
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
	}

	fun createMeloFailoverHttpEngine(): HttpClientEngine {
		return IosLanFailoverHttpEngine(
			targetsProvider = {
				listOf(
					IosLanFailoverTarget(
						activeLanUrlProvider = {
							val cfg = meloSettingsStore.currentConfig()
							val activeLan = _state.value.meloActiveLanUrl
							if (activeLan != null && isMeloLanEligible(cfg)) activeLan else null
						},
						logicalBaseUrlProvider = { meloSettingsStore.currentConfig().baseUrl },
						onLanFailure = { reportLanFailure(forMelo = true) },
						skipHealthEndpoint = true,
					)
				)
			},
		)
	}

	fun createNavidromeFailoverHttpEngine(server: NavidromeServerProfile): HttpClientEngine {
		return IosLanFailoverHttpEngine(
			targetsProvider = {
				listOf(
					IosLanFailoverTarget(
						activeLanUrlProvider = {
							val currentActive = activeNavidromeServer?.takeIf { it.id == server.id } ?: server
							val activeLan = _state.value.navidromeActiveLanUrl
							if (activeLan != null && isNavidromeLanEligible(currentActive)) activeLan else null
						},
						logicalBaseUrlProvider = {
							val currentActive = activeNavidromeServer?.takeIf { it.id == server.id } ?: server
							currentActive.url
						},
						onLanFailure = { reportLanFailure(forMelo = false) },
						skipHealthEndpoint = false,
					)
				)
			},
		)
	}

	fun createCombinedFailoverHttpEngine(activeServerProvider: () -> NavidromeServerProfile?): HttpClientEngine {
		return IosLanFailoverHttpEngine(
			targetsProvider = {
				buildList {
					add(
						IosLanFailoverTarget(
							activeLanUrlProvider = {
								val cfg = meloSettingsStore.currentConfig()
								val activeLan = _state.value.meloActiveLanUrl
								if (activeLan != null && isMeloLanEligible(cfg)) activeLan else null
							},
							logicalBaseUrlProvider = { meloSettingsStore.currentConfig().baseUrl },
							onLanFailure = { reportLanFailure(forMelo = true) },
							skipHealthEndpoint = true,
						)
					)
					val srv = activeServerProvider() ?: activeNavidromeServer
					if (srv != null) {
						add(
							IosLanFailoverTarget(
								activeLanUrlProvider = {
									val activeLan = _state.value.navidromeActiveLanUrl
									if (activeLan != null && isNavidromeLanEligible(srv)) activeLan else null
								},
								logicalBaseUrlProvider = { srv.url },
								onLanFailure = { reportLanFailure(forMelo = false) },
								skipHealthEndpoint = false,
							)
						)
					}
				}
			},
		)
	}

	private suspend fun reconcileRoutes() {
		reconcileMutex.withLock {
			val isLan = IosLanNetworkBridge.networkState.value.isLanNetwork
			if (!isLan) {
				meloCooldownStart = null
				navidromeCooldownStart = null
				meloReprobeJob?.cancel()
				navidromeReprobeJob?.cancel()
				_state.update {
					IosLanRouteState(
						meloActiveLanUrl = null,
						navidromeActiveLanUrl = null,
						isLanNetwork = false,
					)
				}
				return
			}

			_state.update { it.copy(isLanNetwork = true) }

			val meloEpochStart = meloFailureEpoch.value
			val navEpochStart = navidromeFailureEpoch.value

			val (nextMelo, nextNavidrome) = coroutineScope {
				val meloDeferred = async { resolveMeloLanUrl() }
				val navDeferred = async { resolveNavidromeLanUrl() }
				meloDeferred.await() to navDeferred.await()
			}

			if (!IosLanNetworkBridge.networkState.value.isLanNetwork) {
				_state.update {
					IosLanRouteState(
						meloActiveLanUrl = null,
						navidromeActiveLanUrl = null,
						isLanNetwork = false,
					)
				}
				return
			}

			_state.update { current ->
				val finalMelo = if (meloFailureEpoch.value == meloEpochStart) {
					nextMelo
				} else {
					current.meloActiveLanUrl?.takeIf { isMeloLanEligible(meloSettingsStore.currentConfig()) }
				}
				val navServer = activeNavidromeServer
				val finalNav = if (navidromeFailureEpoch.value == navEpochStart) {
					nextNavidrome
				} else {
					current.navidromeActiveLanUrl?.takeIf { navServer != null && isNavidromeLanEligible(navServer) }
				}
				IosLanRouteState(
					meloActiveLanUrl = finalMelo,
					navidromeActiveLanUrl = finalNav,
					isLanNetwork = true,
				)
			}
		}
	}

	private suspend fun resolveMeloLanUrl(): String? {
		val cfg = meloSettingsStore.currentConfig()
		if (!isMeloLanEligible(cfg)) return null

		val cooldownMark = meloCooldownStart
		if (cooldownMark != null && cooldownMark.elapsedNow().inWholeMilliseconds < failureCooldownMs) {
			return null
		}
		meloCooldownStart = null

		val lanBase = normalizeLanCandidateUrl(cfg.lanBaseUrl)
		if (lanBase.isEmpty()) return null
		val probeUrl = "$lanBase/api/health"
		val result = executeProbe(probeUrl, LAN_PROBE_TIMEOUT_MS) ?: return null
		return if (isValidMeloHealthResponse(result.statusCode, result.body)) {
			lanBase
		} else {
			null
		}
	}

	private suspend fun resolveNavidromeLanUrl(): String? {
		val server = activeNavidromeServer ?: return null
		if (!isNavidromeLanEligible(server)) return null

		val cooldownMark = navidromeCooldownStart
		if (cooldownMark != null && cooldownMark.elapsedNow().inWholeMilliseconds < failureCooldownMs) {
			return null
		}
		navidromeCooldownStart = null

		val lanBase = normalizeLanCandidateUrl(server.lanUrl)
		if (lanBase.isEmpty()) return null
		val user = server.username.trim()
		val pass = server.password
		val authenticated = user.isNotEmpty() && pass.isNotEmpty()
		val probeUrl = buildNavidromePingUrl(
			baseUrl = lanBase,
			username = user,
			password = pass,
		)
		val result = executeProbe(probeUrl, LAN_PROBE_TIMEOUT_MS) ?: return null
		return if (isValidNavidromePingResponse(result.statusCode, result.body, authenticated)) {
			lanBase
		} else {
			null
		}
	}

	private suspend fun executeProbe(url: String, timeoutMs: Long): IosLanProbeResult? {
		val delegate = IosLanNetworkBridge.currentProbeDelegate()
		if (delegate != null) {
			return withTimeoutOrNull(timeoutMs + 400L) {
				suspendCancellableCoroutine { cont ->
					delegate.probeGet(
						url = url,
						timeoutMs = timeoutMs,
						callback = object : IosLanProbeCallback {
							override fun onComplete(statusCode: Int, body: String, errorMessage: String?) {
								if (cont.isActive) {
									if (errorMessage != null) {
										cont.resume(null)
									} else {
										cont.resume(IosLanProbeResult(statusCode = statusCode, body = body))
									}
								}
							}
						},
					)
				}
			}
		}

		// Fallback to ephemeral Darwin client if Swift probe delegate is unavailable
		return withTimeoutOrNull(timeoutMs + 400L) {
			val client = HttpClient(Darwin) {
				expectSuccess = false
				followRedirects = false
				install(HttpTimeout) {
					connectTimeoutMillis = timeoutMs
					requestTimeoutMillis = timeoutMs
					socketTimeoutMillis = timeoutMs
				}
			}
			try {
				val response = client.get(url) {
					header("User-Agent", USER_AGENT)
				}
				val body = response.bodyAsText().take(65_536)
				IosLanProbeResult(
					statusCode = response.status.value,
					body = body,
				)
			} catch (e: CancellationException) {
				throw e
			} catch (_: Throwable) {
				null
			} finally {
				runCatching { client.close() }
			}
		}
	}

	companion object {
		const val LAN_PROBE_TIMEOUT_MS: Long = 1_200L
		const val DEFAULT_FAILURE_COOLDOWN_MS: Long = 30_000L
		private const val USER_AGENT = "MeloKeep-iOS"

		private val probeJson = Json {
			ignoreUnknownKeys = true
			isLenient = true
		}

		private val MD5_SHIFTS = intArrayOf(
			7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
			5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
			4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
			6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
		)

		private val MD5_K: UIntArray = UIntArray(64) { i ->
			floor(abs(sin((i + 1).toDouble())) * 4_294_967_296.0).toLong().toUInt()
		}

		fun normalizeLanCandidateUrl(raw: String): String {
			return MeloSettingsStore.normalizeBaseUrl(raw).trimEnd('/')
		}

		fun isMeloLanEligible(cfg: MeloServerConfig): Boolean {
			if (!cfg.isConfigured || !cfg.autoSwitchLan) return false
			val primary = cfg.baseUrl.trim().trimEnd('/')
			val lan = normalizeLanCandidateUrl(cfg.lanBaseUrl)
			if (primary.isEmpty() || lan.isEmpty()) return false
			if (isPrivateOrLocalHost(primary)) return false
			if (primary.equals(lan, ignoreCase = true)) return false
			return true
		}

		fun isNavidromeLanEligible(server: NavidromeServerProfile?): Boolean {
			if (server == null || !server.autoSwitchLan) return false
			val primary = server.url.trim().trimEnd('/')
			val lan = normalizeLanCandidateUrl(server.lanUrl)
			if (primary.isEmpty() || lan.isEmpty()) return false
			if (isPrivateOrLocalHost(primary)) return false
			if (primary.equals(lan, ignoreCase = true)) return false
			return true
		}

		fun isPrivateOrLocalHost(rawUrlOrHost: String): Boolean {
			val host = extractNormalizedHost(rawUrlOrHost) ?: return false
			if (host == "localhost" || host == "localhost.localdomain") return true
			if (host.endsWith(".local") ||
				host.endsWith(".localhost") ||
				host.endsWith(".lan") ||
				host.endsWith(".home") ||
				host.endsWith(".home.arpa")
			) {
				return true
			}
			val ipv4Octets = parseIpv4Octets(host)
			if (ipv4Octets != null) {
				return isPrivateIpv4Octets(ipv4Octets)
			}
			if (isPrivateOrLocalIpv6Host(host)) {
				return true
			}
			if ('.' !in host && ':' !in host) {
				return true
			}
			return false
		}

		fun isValidMeloHealthResponse(statusCode: Int, body: String): Boolean {
			if (statusCode != 200) return false
			if (isHtmlBody(body)) return false
			val trimmed = body.trim()
			if (!trimmed.startsWith("{")) return false
			val root = runCatching { probeJson.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
				?: return false
			val ok = (root["ok"] as? JsonPrimitive)?.booleanOrNull == true
			val backend = (root["backend"] as? JsonPrimitive)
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
			val token = md5Hex(password + salt)
			val encodedUser = user.encodeURLParameter()
			val encodedClient = USER_AGENT.encodeURLParameter()
			return "$base/rest/ping.view?u=$encodedUser&t=$token&s=$salt&v=1.16.1&c=$encodedClient&f=json"
		}

		internal fun parseHttpOrigin(rawUrl: String): IosHttpOrigin? {
			val withoutFrag = rawUrl.trim().substringBefore('#')
			val withoutQuery = withoutFrag.substringBefore('?')
			val schemeSep = withoutQuery.indexOf("://")
			if (schemeSep <= 0) return null
			val scheme = withoutQuery.substring(0, schemeSep).lowercase()
			if (scheme != "http" && scheme != "https") return null
			val afterScheme = withoutQuery.substring(schemeSep + 3)
			val pathIdx = afterScheme.indexOf('/')
			val rawAuthority = if (pathIdx >= 0) afterScheme.substring(0, pathIdx) else afterScheme
			val authority = rawAuthority.substringAfterLast('@').trim()
			if (authority.isEmpty()) return null

			val host: String
			val explicitPort: Int?
			if (authority.startsWith("[")) {
				val closeIdx = authority.indexOf(']')
				if (closeIdx <= 1) return null
				host = authority.substring(1, closeIdx).lowercase()
				val rest = authority.substring(closeIdx + 1)
				explicitPort = if (rest.startsWith(":")) {
					rest.substring(1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
				} else if (rest.isEmpty()) {
					null
				} else {
					return null
				}
			} else {
				val colonCount = authority.count { it == ':' }
				if (colonCount == 1) {
					val colonIdx = authority.indexOf(':')
					host = authority.substring(0, colonIdx).lowercase()
					val portPart = authority.substring(colonIdx + 1)
					explicitPort = if (portPart.isEmpty()) {
						null
					} else {
						portPart.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
					}
				} else if (colonCount == 0) {
					host = authority.lowercase()
					explicitPort = null
				} else {
					host = authority.lowercase()
					explicitPort = null
				}
			}

			if (host.isEmpty()) return null
			val defaultPort = if (scheme == "https") 443 else 80
			val port = explicitPort ?: defaultPort
			val rawPath = if (pathIdx >= 0) afterScheme.substring(pathIdx) else ""
			val basePath = rawPath.trimEnd('/')
			return IosHttpOrigin(
				scheme = scheme,
				host = host,
				port = port,
				basePath = basePath,
			)
		}

		fun matchesBaseUrl(rawUrl: String, baseUrl: String): Boolean {
			val urlOrigin = parseHttpOrigin(rawUrl) ?: return false
			val targetOrigin = parseHttpOrigin(baseUrl) ?: return false
			if (urlOrigin.scheme != targetOrigin.scheme) return false
			if (urlOrigin.host != targetOrigin.host) return false
			if (urlOrigin.port != targetOrigin.port) return false
			if (targetOrigin.basePath.isEmpty()) return true
			val reqPath = urlOrigin.basePath.ifEmpty { "/" }
			return reqPath == targetOrigin.basePath || reqPath.startsWith("${targetOrigin.basePath}/")
		}

		fun rewriteUrlOriginAndBasePath(
			rawUrl: String,
			fromBaseUrl: String,
			toBaseUrl: String,
		): String? {
			val trimmed = rawUrl.trim()
			val fragSplit = trimmed.indexOf('#')
			val fragmentSuffix = if (fragSplit >= 0) trimmed.substring(fragSplit) else ""
			val beforeFrag = if (fragSplit >= 0) trimmed.substring(0, fragSplit) else trimmed
			val querySplit = beforeFrag.indexOf('?')
			val querySuffix = if (querySplit >= 0) beforeFrag.substring(querySplit) else ""
			val urlNoQuery = if (querySplit >= 0) beforeFrag.substring(0, querySplit) else beforeFrag

			val reqOrigin = parseHttpOrigin(urlNoQuery) ?: return null
			val fromOrigin = parseHttpOrigin(fromBaseUrl) ?: return null
			val toOrigin = parseHttpOrigin(toBaseUrl) ?: return null

			if (reqOrigin.scheme != fromOrigin.scheme ||
				reqOrigin.host != fromOrigin.host ||
				reqOrigin.port != fromOrigin.port
			) {
				return null
			}

			val reqPath = reqOrigin.basePath.ifEmpty { "/" }
			val relativePath = when {
				fromOrigin.basePath.isEmpty() -> reqPath
				reqPath == fromOrigin.basePath -> "/"
				reqPath.startsWith("${fromOrigin.basePath}/") -> reqPath.removePrefix(fromOrigin.basePath)
				else -> return null
			}

			val formattedHost = if (':' in toOrigin.host && !toOrigin.host.startsWith("[")) {
				"[${toOrigin.host}]"
			} else {
				toOrigin.host
			}
			val isDefaultPort = (toOrigin.scheme == "http" && toOrigin.port == 80) ||
				(toOrigin.scheme == "https" && toOrigin.port == 443)
			val portPart = if (isDefaultPort) "" else ":${toOrigin.port}"
			val combinedPath = buildString {
				append(toOrigin.basePath)
				if (!relativePath.startsWith("/")) append('/')
				append(relativePath)
			}
			return "${toOrigin.scheme}://$formattedHost$portPart$combinedPath$querySuffix$fragmentSuffix"
		}

		fun isMeloHealthUrl(rawUrl: String, activeBaseUrl: String): Boolean {
			val reqOrigin = parseHttpOrigin(rawUrl) ?: return false
			val baseOrigin = parseHttpOrigin(activeBaseUrl) ?: return false
			val reqPath = reqOrigin.basePath
			val relative = when {
				baseOrigin.basePath.isEmpty() -> reqPath
				reqPath == baseOrigin.basePath -> ""
				reqPath.startsWith("${baseOrigin.basePath}/") -> reqPath.removePrefix(baseOrigin.basePath)
				else -> reqPath
			}
			return relative.equals("/api/health", ignoreCase = true)
		}

		private fun generateSalt(): String = buildString(12) {
			val hex = "0123456789abcdef"
			repeat(12) {
				append(hex[Random.nextInt(16)])
			}
		}

		private fun md5Hex(input: String): String {
			val bytes = input.encodeToByteArray()
			val origLen = bytes.size
			val padLen = ((56 - (origLen + 1) % 64) + 64) % 64
			val padded = ByteArray(origLen + 1 + padLen + 8)
			bytes.copyInto(padded)
			padded[origLen] = 0x80.toByte()
			val bitLen = origLen.toLong() * 8L
			for (i in 0 until 8) {
				padded[padded.size - 8 + i] = ((bitLen ushr (8 * i)) and 0xFFL).toByte()
			}

			var a0 = 0x67452301u
			var b0 = 0xefcdab89u
			var c0 = 0x98badcfeu
			var d0 = 0x10325476u

			val m = UIntArray(16)
			var offset = 0
			while (offset < padded.size) {
				for (j in 0 until 16) {
					val base = offset + j * 4
					m[j] = (padded[base].toUByte().toUInt()) or
						(padded[base + 1].toUByte().toUInt() shl 8) or
						(padded[base + 2].toUByte().toUInt() shl 16) or
						(padded[base + 3].toUByte().toUInt() shl 24)
				}
				var a = a0
				var b = b0
				var c = c0
				var d = d0
				for (i in 0 until 64) {
					val f: UInt
					val g: Int
					when {
						i < 16 -> {
							f = (b and c) or (b.inv() and d)
							g = i
						}
						i < 32 -> {
							f = (d and b) or (d.inv() and c)
							g = (5 * i + 1) % 16
						}
						i < 48 -> {
							f = b xor c xor d
							g = (3 * i + 5) % 16
						}
						else -> {
							f = c xor (b or d.inv())
							g = (7 * i) % 16
						}
					}
					val temp = d
					d = c
					c = b
					b += (a + f + MD5_K[i] + m[g]).rotateLeft(MD5_SHIFTS[i])
					a = temp
				}
				a0 += a
				b0 += b
				c0 += c
				d0 += d
				offset += 64
			}

			val hexChars = "0123456789abcdef"
			return buildString(32) {
				for (word in uintArrayOf(a0, b0, c0, d0)) {
					for (byteIdx in 0 until 4) {
						val b = ((word shr (byteIdx * 8)) and 0xFFu).toInt()
						append(hexChars[b ushr 4])
						append(hexChars[b and 0x0F])
					}
				}
			}
		}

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

		private fun isPrivateOrLocalIpv6Host(rawHost: String): Boolean {
			if (':' !in rawHost) return false
			val zoneStripped = rawHost.substringBefore('%').lowercase()
			if (zoneStripped == "::1" || zoneStripped == "0:0:0:0:0:0:0:1") return true
			val firstHextetStr = zoneStripped.substringBefore(':')
			if (firstHextetStr.isEmpty()) return false
			val firstHextet = firstHextetStr.toIntOrNull(16) ?: return false
			// fc00::/7 (Unique Local Addresses) & fe80::/10 (Link-Local Addresses)
			return (firstHextet and 0xFE00) == 0xFC00 || (firstHextet and 0xFFC0) == 0xFE80
		}
	}
}

internal data class IosLanFailoverTarget(
	val activeLanUrlProvider: () -> String?,
	val logicalBaseUrlProvider: () -> String,
	val onLanFailure: () -> Unit,
	val skipHealthEndpoint: Boolean,
)

internal class IosLanFailoverHttpEngine(
	private val targetsProvider: () -> List<IosLanFailoverTarget>,
	private val delegate: HttpClientEngine = Darwin.create(),
) : HttpClientEngineBase("MeloIosLanFailover") {

	override val config: HttpClientEngineConfig
		get() = delegate.config

	override val dispatcher: CoroutineDispatcher
		get() = delegate.dispatcher

	override val supportedCapabilities: Set<HttpClientEngineCapability<*>>
		get() = delegate.supportedCapabilities

	@OptIn(InternalAPI::class)
	override suspend fun execute(data: HttpRequestData): HttpResponseData {
		val originalUrlStr = data.url.toString()
		val matchedTarget = targetsProvider().firstOrNull { target ->
			val activeLan = target.activeLanUrlProvider()?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
				?: return@firstOrNull false
			if (!IosLanRouteManager.matchesBaseUrl(originalUrlStr, activeLan)) {
				return@firstOrNull false
			}
			if (target.skipHealthEndpoint && IosLanRouteManager.isMeloHealthUrl(originalUrlStr, activeLan)) {
				return@firstOrNull false
			}
			true
		} ?: return delegate.execute(data)

		val activeLan = matchedTarget.activeLanUrlProvider()?.trim()?.trimEnd('/')
			?: return delegate.execute(data)

		return try {
			delegate.execute(data)
		} catch (e: CancellationException) {
			throw e
		} catch (e: Throwable) {
			if (data.executionContext.isCancelled) {
				throw e
			}
			matchedTarget.onLanFailure()
			val logicalBase = matchedTarget.logicalBaseUrlProvider().trim().trimEnd('/')
			val bodyReplayable = data.body is OutgoingContent.NoContent || data.body is OutgoingContent.ByteArrayContent
			if (logicalBase.isEmpty() || !bodyReplayable) {
				throw e
			}
			val fallbackUrlStr = IosLanRouteManager.rewriteUrlOriginAndBasePath(
				rawUrl = originalUrlStr,
				fromBaseUrl = activeLan,
				toBaseUrl = logicalBase,
			) ?: throw e
			if (fallbackUrlStr == originalUrlStr) {
				throw e
			}
			val fallbackUrl = URLBuilder().apply { takeFrom(fallbackUrlStr) }.build()
			val fallbackRequest = HttpRequestData(
				url = fallbackUrl,
				method = data.method,
				headers = data.headers,
				body = data.body,
				executionContext = data.executionContext,
				attributes = data.attributes,
			)
			delegate.execute(fallbackRequest)
		}
	}

	override fun close() {
		super.close()
		delegate.close()
	}
}
