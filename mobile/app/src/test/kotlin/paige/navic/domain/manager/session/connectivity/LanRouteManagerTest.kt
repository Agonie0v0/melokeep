/*
 * Navic / MeloKeep, a Subsonic music streaming & studio app for Android
 * Copyright (c) 2026 paige & MeloKeep Swarm
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.domain.manager.session.connectivity

import com.russhwolf.settings.Settings
import io.github.agonie0v0.melokeep.shared.InMemoryMeloSecretStorage
import io.github.agonie0v0.melokeep.shared.MeloKeepApiClient
import io.github.agonie0v0.melokeep.shared.MeloSettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import paige.navic.domain.manager.runtime.PreferenceManager
import paige.navic.domain.manager.session.connectivity.LanRouteManager.Companion.applyLanBypassProxy
import paige.navic.util.network.NavicDnsResolver
import paige.navic.util.network.buildKtorEngine
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class InMemorySettings : Settings {
	private val map = mutableMapOf<String, Any>()

	override val keys: Set<String> get() = map.keys.toSet()
	override val size: Int get() = map.size

	override fun clear() = map.clear()
	override fun remove(key: String) {
		map.remove(key)
	}

	override fun hasKey(key: String): Boolean = key in map
	override fun putInt(key: String, value: Int) {
		map[key] = value
	}

	override fun getInt(key: String, defaultValue: Int): Int = map[key] as? Int ?: defaultValue
	override fun getIntOrNull(key: String): Int? = map[key] as? Int
	override fun putLong(key: String, value: Long) {
		map[key] = value
	}

	override fun getLong(key: String, defaultValue: Long): Long = map[key] as? Long ?: defaultValue
	override fun getLongOrNull(key: String): Long? = map[key] as? Long
	override fun putString(key: String, value: String) {
		map[key] = value
	}

	override fun getString(key: String, defaultValue: String): String = map[key] as? String ?: defaultValue
	override fun getStringOrNull(key: String): String? = map[key] as? String
	override fun putFloat(key: String, value: Float) {
		map[key] = value
	}

	override fun getFloat(key: String, defaultValue: Float): Float = map[key] as? Float ?: defaultValue
	override fun getFloatOrNull(key: String): Float? = map[key] as? Float
	override fun putDouble(key: String, value: Double) {
		map[key] = value
	}

	override fun getDouble(key: String, defaultValue: Double): Double = map[key] as? Double ?: defaultValue
	override fun getDoubleOrNull(key: String): Double? = map[key] as? Double
	override fun putBoolean(key: String, value: Boolean) {
		map[key] = value
	}

	override fun getBoolean(key: String, defaultValue: Boolean): Boolean = map[key] as? Boolean ?: defaultValue
	override fun getBooleanOrNull(key: String): Boolean? = map[key] as? Boolean
}

private class RecordedChainCall(
	val seenRequests: MutableList<Request> = mutableListOf(),
	val seenConnectTimeoutsMs: MutableList<Int> = mutableListOf(),
)

private fun executeWithInterceptor(
	interceptor: Interceptor,
	request: Request,
	connectTimeoutMs: Int = 15_000,
	handler: (call: Call, request: Request) -> Response,
): Pair<Response, RecordedChainCall> {
	val recorded = RecordedChainCall()
	lateinit var callRef: Call
	val client = OkHttpClient.Builder()
		.connectTimeout(connectTimeoutMs.toLong(), java.util.concurrent.TimeUnit.MILLISECONDS)
		.addInterceptor(interceptor)
		.addInterceptor { chain ->
			recorded.seenRequests += chain.request()
			recorded.seenConnectTimeoutsMs += chain.connectTimeoutMillis()
			handler(callRef, chain.request())
		}
		.build()
	val call = client.newCall(request)
	callRef = call
	return call.execute() to recorded
}

private fun executeWithInterceptorExpectingError(
	interceptor: Interceptor,
	request: Request,
	connectTimeoutMs: Int = 15_000,
	handler: (call: Call, request: Request) -> Response,
): Pair<IOException, RecordedChainCall> {
	val recorded = RecordedChainCall()
	lateinit var callRef: Call
	val client = OkHttpClient.Builder()
		.connectTimeout(connectTimeoutMs.toLong(), java.util.concurrent.TimeUnit.MILLISECONDS)
		.addInterceptor(interceptor)
		.addInterceptor { chain ->
			recorded.seenRequests += chain.request()
			recorded.seenConnectTimeoutsMs += chain.connectTimeoutMillis()
			handler(callRef, chain.request())
		}
		.build()
	val call = client.newCall(request)
	callRef = call
	val error = assertFailsWith<IOException> {
		call.execute()
	}
	return error to recorded
}

private fun okResponse(request: Request, bodyText: String = "ok"): Response {
	return Response.Builder()
		.request(request)
		.protocol(Protocol.HTTP_1_1)
		.code(200)
		.message("OK")
		.body(bodyText.toResponseBody("application/json".toMediaType()))
		.build()
}

class LanRouteManagerTest {

	@Test
	fun isPrivateOrLocalHostMatchesAllExpectedLocalAndPrivateHosts() {
		assertTrue(LanRouteManager.isPrivateOrLocalHost("http://localhost:8765"))
		assertTrue(LanRouteManager.isPrivateOrLocalHost("https://api.localhost:4533"))
		assertTrue(LanRouteManager.isPrivateOrLocalHost("http://nas.local:4533"))
		assertTrue(LanRouteManager.isPrivateOrLocalHost("http://server.lan/sub"))
		assertTrue(LanRouteManager.isPrivateOrLocalHost("http://melokeep.internal:8765"))
		assertTrue(LanRouteManager.isPrivateOrLocalHost("http://127.0.0.1:8765"))
		assertTrue(LanRouteManager.isPrivateOrLocalHost("http://127.10.20.30"))
		assertTrue(LanRouteManager.isPrivateOrLocalHost("http://10.0.0.5:4533"))
		assertTrue(LanRouteManager.isPrivateOrLocalHost("http://192.168.1.10:8765"))
		assertTrue(LanRouteManager.isPrivateOrLocalHost("http://172.16.0.1:4533"))
		assertTrue(LanRouteManager.isPrivateOrLocalHost("http://172.31.255.254:4533"))
		assertTrue(LanRouteManager.isPrivateOrLocalHost("192.168.50.2:8765"))
		assertTrue(LanRouteManager.isPrivateOrLocalHost("http://[::1]:8765"))
		assertTrue(LanRouteManager.isPrivateOrLocalHost("http://[0:0:0:0:0:0:0:1]:8765"))
		assertTrue(LanRouteManager.isPrivateOrLocalHost("http://[fc00::1]:8765"))
		assertTrue(LanRouteManager.isPrivateOrLocalHost("http://[fd12:3456:789a::1]:4533"))
		assertTrue(LanRouteManager.isPrivateOrLocalHost("http://[fe80::1]:4533"))
		assertTrue(LanRouteManager.isPrivateOrLocalHost("http://[fe80::1%25wlan0]:4533"))
		assertTrue(LanRouteManager.isPrivateOrLocalHost("fe80::1%eth0"))

		assertFalse(LanRouteManager.isPrivateOrLocalHost(""))
		assertFalse(LanRouteManager.isPrivateOrLocalHost("   "))
		assertFalse(LanRouteManager.isPrivateOrLocalHost("https://music.example.com"))
		assertFalse(LanRouteManager.isPrivateOrLocalHost("https://localhost.example.com"))
		assertFalse(LanRouteManager.isPrivateOrLocalHost("https://192.168.1.1.example.com"))
		assertFalse(LanRouteManager.isPrivateOrLocalHost("http://172.15.255.255"))
		assertFalse(LanRouteManager.isPrivateOrLocalHost("http://172.32.0.1"))
		assertFalse(LanRouteManager.isPrivateOrLocalHost("https://8.8.8.8"))
		assertFalse(LanRouteManager.isPrivateOrLocalHost("https://[2001:4860:4860::8888]:443"))
		assertFalse(LanRouteManager.isPrivateOrLocalHost("ftp://192.168.1.10:21"))
	}

	@Test
	fun selectNavidromeLanCandidatesFiltersNormalizesAndDeduplicates() {
		assertEquals(
			emptyList(),
			LanRouteManager.selectNavidromeLanCandidates("", listOf("http://192.168.1.10:4533"))
		)
		assertEquals(
			emptyList(),
			LanRouteManager.selectNavidromeLanCandidates(
				"http://192.168.1.10:4533",
				listOf("http://192.168.1.11:4533")
			)
		)
		assertEquals(
			emptyList(),
			LanRouteManager.selectNavidromeLanCandidates(
				"http://nas.local:4533",
				listOf("http://10.0.0.5:4533")
			)
		)

		val candidates = LanRouteManager.selectNavidromeLanCandidates(
			primaryUrl = "https://music.example.com/navidrome",
			alternates = listOf(
				"",
				"  ",
				"https://backup.example.com:8443",
				"ftp://192.168.1.10:21",
				"192.168.1.10:4533/",
				"http://192.168.1.10:4533",
				"https://nas.local:4533/navidrome/",
				"http://[fd00::10]:4533",
				"https://music.example.com:443/other",
			)
		)

		assertEquals(
			listOf(
				"http://192.168.1.10:4533",
				"https://nas.local:4533/navidrome",
				"http://[fd00::10]:4533",
			),
			candidates
		)
	}

	@Test
	fun probeValidationHelpersVerifyMeloAndNavidromePayloads() {
		assertTrue(
			LanRouteManager.isValidMeloHealthResponse(
				200,
				"""{"ok":true,"backend":"melokeep","version":"1.2.2"}"""
			)
		)
		assertFalse(LanRouteManager.isValidMeloHealthResponse(500, """{"ok":true,"backend":"melokeep"}"""))
		assertFalse(LanRouteManager.isValidMeloHealthResponse(200, """{"ok":false,"backend":"melokeep"}"""))
		assertFalse(LanRouteManager.isValidMeloHealthResponse(200, """{"ok":true}"""))
		assertFalse(LanRouteManager.isValidMeloHealthResponse(200, """{"ok":true,"backend":"  "}"""))
		assertFalse(LanRouteManager.isValidMeloHealthResponse(200, """<!doctype html><html><body>login</body></html>"""))

		assertTrue(
			LanRouteManager.isValidNavidromePingResponse(
				200,
				"""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""",
				authenticatedPing = true
			)
		)
		assertTrue(
			LanRouteManager.isValidNavidromePingResponse(
				200,
				"""<?xml version="1.0" encoding="UTF-8"?><subsonic-response xmlns="http://subsonic.org/restapi" status="ok" version="1.16.1"/>""",
				authenticatedPing = true
			)
		)
		assertFalse(
			LanRouteManager.isValidNavidromePingResponse(
				200,
				"""{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Wrong username or password"}}}""",
				authenticatedPing = true
			)
		)
		assertFalse(
			LanRouteManager.isValidNavidromePingResponse(
				200,
				"""<subsonic-response status="failed"><error code="40" message="bad"/></subsonic-response>""",
				authenticatedPing = true
			)
		)
		assertFalse(
			LanRouteManager.isValidNavidromePingResponse(
				200,
				"""<html><body>Captive Portal</body></html>""",
				authenticatedPing = false
			)
		)
		assertFalse(
			LanRouteManager.isValidNavidromePingResponse(
				404,
				"""{"subsonic-response":{"status":"ok"}}""",
				authenticatedPing = true
			)
		)
		assertTrue(
			LanRouteManager.isValidNavidromePingResponse(
				200,
				"OK",
				authenticatedPing = false
			)
		)

		val authPingUrl = LanRouteManager.buildNavidromePingUrl(
			baseUrl = "http://192.168.1.20:4533/",
			username = "alice",
			password = "secret",
			salt = "abcdef123456"
		)
		val expectedMd5 = MessageDigest.getInstance("MD5")
			.digest(("secretabcdef123456").toByteArray(Charsets.UTF_8))
			.joinToString("") { "%02x".format(it) }
		assertEquals(
			"http://192.168.1.20:4533/rest/ping.view?u=alice&t=$expectedMd5&s=abcdef123456&v=1.16.1&c=MeloKeep&f=json",
			authPingUrl
		)
		assertEquals(
			"http://192.168.1.20:4533/ping",
			LanRouteManager.buildNavidromePingUrl("http://192.168.1.20:4533/", "", "")
		)
	}

	@Test
	fun lanRouteManagerSwitchesOnWifiAndFallsBackOnCellularAndClearsCache() = runBlocking {
		val store = MeloSettingsStore(InMemorySettings(), InMemoryMeloSecretStorage())
		store.saveSession(
			baseUrl = "https://melo.example.com",
			username = "admin",
			bearerToken = "tok-1",
			tokenId = "dev-1",
			mediaToken = "mt-1",
			mediaTokenExpiresAt = 9999999999L,
			authEnabled = true,
			enabled = true,
			lanBaseUrl = "http://192.168.1.10:8765",
			autoSwitchLan = true,
		)

		var isWifi = true
		var navidromeAutoSwitch = true
		var cacheClearCount = 0
		val probedUrls = mutableListOf<String>()

		val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
		try {
			val manager = LanRouteManager(
				meloSettingsStore = store,
				navidromeAutoSwitchProvider = { navidromeAutoSwitch },
				navidromePrimaryUrlProvider = { "https://navi.example.com" },
				navidromeAlternatesProvider = {
					listOf("http://192.168.1.99:4533", "http://192.168.1.20:4533")
				},
				navidromeCredentialsProvider = { "alice" to "secret" },
				trustAllCertsProvider = { false },
				customHeadersProvider = { mapOf("X-Custom" to "val") },
				isLanNetworkProvider = { isWifi },
				clearStreamUrlCache = { cacheClearCount += 1 },
				probeExecutor = { url, headers, _, timeoutMs ->
					probedUrls += url
					assertEquals(LanRouteManager.PROBE_TIMEOUT_MS, timeoutMs)
					assertEquals("val", headers["X-Custom"])
					when {
						url == "http://192.168.1.10:8765/api/health" ->
							LanProbeResult(200, """{"ok":true,"backend":"melokeep"}""")
						url.startsWith("http://192.168.1.99:4533/rest/ping.view") ->
							throw IOException("timeout")
						url.startsWith("http://192.168.1.20:4533/rest/ping.view") ->
							LanProbeResult(200, """{"subsonic-response":{"status":"ok"}}""")
						else -> LanProbeResult(404, "not found")
					}
				},
				scope = scope,
				autoStart = false,
			)

			manager.reconcileNowForTest()

			assertEquals(
				LanRouteState(
					meloActiveLanUrl = "http://192.168.1.10:8765",
					navidromeActiveLanUrl = "http://192.168.1.20:4533",
					isLanNetwork = true,
				),
				manager.state.value
			)
			assertEquals("http://192.168.1.10:8765", manager.effectiveMeloBaseUrl())
			assertEquals("http://192.168.1.20:4533", manager.effectiveNavidromeLanUrl())
			assertEquals(1, cacheClearCount)
			assertTrue(probedUrls.any { it.startsWith("http://192.168.1.99:4533/rest/ping.view") })

			// Switch to 5G cellular -> immediately drops both LAN routes and clears ttlLruCache
			isWifi = false
			manager.reconcileNowForTest()

			assertEquals(
				LanRouteState(
					meloActiveLanUrl = null,
					navidromeActiveLanUrl = null,
					isLanNetwork = false,
				),
				manager.state.value
			)
			assertEquals("https://melo.example.com", manager.effectiveMeloBaseUrl())
			assertNull(manager.effectiveNavidromeLanUrl())
			assertEquals(2, cacheClearCount)

			// Rejoin Wi-Fi, but disable auto-switch for both services -> stays on domain
			isWifi = true
			navidromeAutoSwitch = false
			store.updateLanConfig("http://192.168.1.10:8765", autoSwitchLan = false)
			manager.reconcileNowForTest()

			assertNull(manager.state.value.meloActiveLanUrl)
			assertNull(manager.state.value.navidromeActiveLanUrl)
			assertEquals("https://melo.example.com", manager.effectiveMeloBaseUrl())
			assertNull(manager.effectiveNavidromeLanUrl())
		} finally {
			scope.cancel()
		}
	}

	@Test
	fun reportLanFailureClearsRouteImmediatelyRespectsCooldownAndRecoversAfterCooldown() = runBlocking {
		val store = MeloSettingsStore(InMemorySettings(), InMemoryMeloSecretStorage())
		store.saveSession(
			baseUrl = "https://melo.example.com",
			username = "admin",
			bearerToken = "tok-1",
			tokenId = "dev-1",
			mediaToken = "mt-1",
			mediaTokenExpiresAt = 9999999999L,
			authEnabled = true,
			enabled = true,
			lanBaseUrl = "http://192.168.1.10:8765",
			autoSwitchLan = true,
		)

		var nowMs = 1_000L
		var cacheClearCount = 0
		val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
		try {
			val manager = LanRouteManager(
				meloSettingsStore = store,
				navidromeAutoSwitchProvider = { true },
				navidromePrimaryUrlProvider = { "https://navi.example.com" },
				navidromeAlternatesProvider = { listOf("http://192.168.1.20:4533") },
				navidromeCredentialsProvider = { "alice" to "secret" },
				trustAllCertsProvider = { false },
				customHeadersProvider = { emptyMap() },
				isLanNetworkProvider = { true },
				clearStreamUrlCache = { cacheClearCount += 1 },
				probeExecutor = { url, _, _, _ ->
					when {
						url == "http://192.168.1.10:8765/api/health" ->
							LanProbeResult(200, """{"ok":true,"backend":"melokeep"}""")
						url.startsWith("http://192.168.1.20:4533/rest/ping.view") ->
							LanProbeResult(200, """{"subsonic-response":{"status":"ok"}}""")
						else -> LanProbeResult(404, "")
					}
				},
				nowMsProvider = { nowMs },
				failureCooldownMs = 10_000L,
				scope = scope,
				autoStart = false,
			)

			manager.reconcileNowForTest()
			assertEquals("http://192.168.1.10:8765", manager.effectiveMeloBaseUrl())
			assertEquals("http://192.168.1.20:4533", manager.effectiveNavidromeLanUrl())
			val clearsBeforeFailure = cacheClearCount

			// Report MeloKeep LAN failure -> immediately cleared & cache cleared, Navidrome stays on LAN
			manager.reportLanFailure(forMelo = true)
			assertNull(manager.state.value.meloActiveLanUrl)
			assertEquals("https://melo.example.com", manager.effectiveMeloBaseUrl())
			assertEquals("http://192.168.1.20:4533", manager.effectiveNavidromeLanUrl())
			assertTrue(cacheClearCount > clearsBeforeFailure)

			// During cooldown (t = 5000 < 11000), network noise reconcile must NOT reactivate broken Melo LAN
			nowMs = 5_000L
			manager.reconcileNowForTest(clearCooldowns = false)
			assertNull(manager.state.value.meloActiveLanUrl)
			assertEquals("https://melo.example.com", manager.effectiveMeloBaseUrl())

			// After cooldown expires (t = 11000), reconcile reactivates Melo LAN
			nowMs = 11_000L
			manager.reconcileNowForTest(clearCooldowns = false)
			assertEquals("http://192.168.1.10:8765", manager.effectiveMeloBaseUrl())

			// Report Navidrome LAN failure -> clears Navidrome LAN route immediately
			manager.reportLanFailure(forMelo = false)
			assertNull(manager.effectiveNavidromeLanUrl())
			assertEquals("http://192.168.1.10:8765", manager.effectiveMeloBaseUrl())
		} finally {
			scope.cancel()
		}
	}

	@Test
	fun meloFailoverInterceptorRetriesNonHealthRequestsOnLogicalDomain() {
		var activeLan: String? = "http://192.168.1.10:8765"
		var failureReported = 0
		val interceptor = LanRouteManager.createMeloLanFailoverInterceptor(
			activeLanUrlProvider = { activeLan },
			logicalBaseUrlProvider = { "https://melo.example.com/app" },
			onLanFailure = {
				failureReported += 1
				activeLan = null
			},
			skipHealthEndpoint = true,
		)

		// 1. Non-health request hitting LAN that fails -> fails over to logical domain preserving path & query
		val apiReq = Request.Builder()
			.url("http://192.168.1.10:8765/api/tracks/123/playback?quality=lossless")
			.header("Authorization", "Bearer tok-1")
			.build()
		val (apiResp, apiTrace) = executeWithInterceptor(interceptor, apiReq) { _, req ->
			if (req.url.host == "192.168.1.10") {
				throw IOException("connect refused")
			}
			okResponse(req, """{"ok":true}""")
		}
		assertEquals(200, apiResp.code)
		assertEquals(1, failureReported)
		assertNull(activeLan)
		assertEquals(
			listOf(
				"http://192.168.1.10:8765/api/tracks/123/playback?quality=lossless",
				"https://melo.example.com/app/api/tracks/123/playback?quality=lossless",
			),
			apiTrace.seenRequests.map { it.url.toString() }
		)
		assertEquals(listOf(2_500, 15_000), apiTrace.seenConnectTimeoutsMs)
		assertEquals("Bearer tok-1", apiTrace.seenRequests[1].header("Authorization"))

		// 2. /api/health request must NOT failover to domain
		activeLan = "http://192.168.1.10:8765"
		failureReported = 0
		val healthReq = Request.Builder().url("http://192.168.1.10:8765/api/health").build()
		val (_, healthTrace) = executeWithInterceptorExpectingError(interceptor, healthReq) { _, _ ->
			throw IOException("lan down")
		}
		assertEquals(0, failureReported)
		assertEquals(1, healthTrace.seenRequests.size)

		// 3. Canceled call must NOT report LAN failure or retry
		val (_, canceledTrace) = executeWithInterceptorExpectingError(interceptor, apiReq) { call, _ ->
			call.cancel()
			throw IOException("Canceled")
		}
		assertEquals(0, failureReported)
		assertEquals(1, canceledTrace.seenRequests.size)
	}

	@Test
	fun preferenceManagerDefaultsNavidromeAutoSwitchLanToTrueAndPersists() {
		val settings = InMemorySettings()
		val prefs1 = PreferenceManager(settings)
		assertTrue(prefs1.navidromeAutoSwitchLan)

		prefs1.navidromeAutoSwitchLan = false
		val prefs2 = PreferenceManager(settings)
		assertFalse(prefs2.navidromeAutoSwitchLan)
	}

	@Test
	fun navicDnsResolverDoesNotHijackResolveAndFailsBackOriginMatchedRequests() {
		val settings = InMemorySettings().apply {
			putString("instanceUrl", "https://navi.example.com/navidrome")
		}
		val prefManager = PreferenceManager(settings).apply {
			alternateServerAddresses = listOf("http://192.168.1.20:4533", "http://10.0.0.5:4533")
		}
		val publicIp = InetAddress.getByAddress(
			"navi.example.com",
			byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34)
		)

		var activeLan: String? = null
		var lanFailedCount = 0

		val resolver = NavicDnsResolver(
			preferenceManager = prefManager,
			settings = settings,
			connectivityManager = null,
			lanRouteProvider = { activeLan },
			onLanRequestFailed = { lanFailedCount += 1 },
			systemDnsLookup = { listOf(publicIp) },
			autoObserveConnectivity = false,
		)

		// 1. resolve(hostname) MUST NOT inject private alternate IPs when LAN is inactive (nor ever hijack DNS)
		assertEquals(listOf(publicIp), resolver.resolve("navi.example.com"))
		assertEquals(listOf(publicIp), resolver.lookup("navi.example.com"))

		// 2. When LAN route is inactive, requestInterceptor leaves primary domain URL untouched
		val primaryReq = Request.Builder()
			.url("https://navi.example.com/navidrome/rest/stream.view?id=42")
			.build()
		val (_, inactiveTrace) = executeWithInterceptor(resolver.requestInterceptor, primaryReq) { _, req ->
			okResponse(req)
		}
		assertEquals(
			listOf("https://navi.example.com/navidrome/rest/stream.view?id=42"),
			inactiveTrace.seenRequests.map { it.url.toString() }
		)

		// 3. When LAN route is active, unrelated origins MUST NOT be rewritten
		activeLan = "http://192.168.1.20:4533"
		val unrelatedReq = Request.Builder()
			.url("https://api.github.com/repos/agonie0v0/melokeep/releases/latest")
			.build()
		val (_, unrelatedTrace) = executeWithInterceptor(resolver.requestInterceptor, unrelatedReq) { _, req ->
			okResponse(req)
		}
		assertEquals(
			listOf("https://api.github.com/repos/agonie0v0/melokeep/releases/latest"),
			unrelatedTrace.seenRequests.map { it.url.toString() }
		)

		// 4. When LAN route is active and origin matches instanceUrl, rewrite to LAN & keep path+query
		val (_, activeTrace) = executeWithInterceptor(resolver.requestInterceptor, primaryReq) { _, req ->
			okResponse(req)
		}
		assertEquals(
			listOf("http://192.168.1.20:4533/rest/stream.view?id=42"),
			activeTrace.seenRequests.map { it.url.toString() }
		)
		assertEquals(0, lanFailedCount)

		// 5. If LAN request throws IOException, report failure & retry original domain request once cleanly
		val (failoverResp, failoverTrace) = executeWithInterceptor(resolver.requestInterceptor, primaryReq) { _, req ->
			if (req.url.host == "192.168.1.20") {
				throw IOException("lan unreachable")
			}
			okResponse(req)
		}
		assertEquals(200, failoverResp.code)
		assertEquals(1, lanFailedCount)
		assertEquals(
			listOf(
				"http://192.168.1.20:4533/rest/stream.view?id=42",
				"https://navi.example.com/navidrome/rest/stream.view?id=42",
			),
			failoverTrace.seenRequests.map { it.url.toString() }
		)

		// 6. Canceled call MUST NOT invoke onLanRequestFailed or retry domain
		val (_, canceledTrace) = executeWithInterceptorExpectingError(resolver.requestInterceptor, primaryReq) { call, _ ->
			call.cancel()
			throw IOException("Canceled")
		}
		assertEquals(1, lanFailedCount)
		assertEquals(1, canceledTrace.seenRequests.size)

		// 7. IPv6 LAN candidate rewrite works cleanly
		activeLan = "http://[fd00::10]:4533"
		val (_, ipv6Trace) = executeWithInterceptor(resolver.requestInterceptor, primaryReq) { _, req ->
			okResponse(req)
		}
		assertEquals(
			listOf("http://[fd00::10]:4533/rest/stream.view?id=42"),
			ipv6Trace.seenRequests.map { it.url.toString() }
		)
	}

	@Test
	fun applyLanBypassProxyBypassesPrivateHostsAndKeepsProxyForPublicDomains() {
		val client = OkHttpClient.Builder()
			.applyLanBypassProxy("http://127.0.0.1:7890")
			.build()
		val selector = client.proxySelector

		assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://192.168.1.10:8765/api/health")))
		assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://localhost:4533/rest/ping.view")))
		assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://[fc00::1]:8765/api/health")))

		val publicProxies = selector.select(URI("https://music.example.com/api/health"))
		assertEquals(1, publicProxies.size)
		assertEquals(Proxy.Type.HTTP, publicProxies[0].type())
	}

	@Test
	fun refreshNowClearsCooldownAndReprobesViaTriggerFlowAndMeloApiClientPreservesTokens() = runBlocking {
		val store = MeloSettingsStore(InMemorySettings(), InMemoryMeloSecretStorage())
		store.saveSession(
			baseUrl = "https://melo.example.com",
			username = "admin",
			bearerToken = "bearer-keep",
			tokenId = "tok-keep",
			mediaToken = "media-keep",
			mediaTokenExpiresAt = 9999999999L,
			authEnabled = true,
			enabled = true,
			lanBaseUrl = "http://192.168.1.10:8765",
			autoSwitchLan = true,
		)

		val networkEvents = MutableSharedFlow<NetworkStatus>(extraBufferCapacity = 8)
		var isLan = true
		val nowMs = 1_000L
		val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
		try {
			val manager = LanRouteManager(
				meloSettingsStore = store,
				navidromeAutoSwitchProvider = { false },
				navidromePrimaryUrlProvider = { "" },
				navidromeAlternatesProvider = { emptyList() },
				navidromeCredentialsProvider = { "" to "" },
				trustAllCertsProvider = { false },
				customHeadersProvider = { emptyMap() },
				connectivityStatus = networkEvents,
				isLanNetworkProvider = { isLan },
				clearStreamUrlCache = {},
				probeExecutor = { url, _, _, _ ->
					if (url == "http://192.168.1.10:8765/api/health") {
						LanProbeResult(200, """{"ok":true,"backend":"melokeep"}""")
					} else {
						LanProbeResult(404, "")
					}
				},
				nowMsProvider = { nowMs },
				failureCooldownMs = 60_000L,
				scope = scope,
				autoStart = true,
			)

			val apiClient = MeloKeepApiClient(
				settingsStore = store,
				httpClientEngine = buildKtorEngine(OkHttpClient()),
				effectiveBaseUrlProvider = { manager.effectiveMeloBaseUrl() },
			)

			assertEquals("http://192.168.1.10:8765", apiClient.currentEffectiveBaseUrl())
			assertEquals("bearer-keep", store.currentConfig().bearerToken)
			assertEquals("media-keep", store.currentConfig().mediaToken)

			// Trigger failure -> falls back to domain, tokens remain intact
			manager.reportLanFailure(forMelo = true)
			assertEquals("https://melo.example.com", apiClient.currentEffectiveBaseUrl())
			assertEquals("bearer-keep", store.currentConfig().bearerToken)
			assertEquals("media-keep", store.currentConfig().mediaToken)

			// Explicit refreshNow() clears cooldown immediately even though nowMs hasn't advanced
			manager.refreshNow()
			assertEquals("http://192.168.1.10:8765", apiClient.currentEffectiveBaseUrl())

			// Leaving Wi-Fi via connectivity event drops LAN immediately
			isLan = false
			networkEvents.emit(object : NetworkStatus {})
			assertEquals("https://melo.example.com", apiClient.currentEffectiveBaseUrl())
			assertEquals("https://melo.example.com", store.currentConfig().baseUrl)
			assertEquals("bearer-keep", store.currentConfig().bearerToken)
		} finally {
			scope.cancel()
		}
	}
}
