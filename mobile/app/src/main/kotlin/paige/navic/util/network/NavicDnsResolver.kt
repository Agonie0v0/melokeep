/*
 * Navic, a Subsonic music streaming app for Android
 * Copyright (c) 2026 paige
 * SPDX-License-Identifier: GPL-3.0-only
 */

package paige.navic.util.network

import com.russhwolf.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import okhttp3.Dns
import okhttp3.Interceptor
import paige.navic.domain.manager.runtime.PreferenceManager
import paige.navic.domain.manager.session.connectivity.ConnectivityManager
import paige.navic.domain.manager.session.connectivity.LanRouteManager
import paige.navic.domain.manager.session.connectivity.NetworkStatus
import paige.navic.util.TTLLruCache
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit

class NavicDnsResolver(
	val preferenceManager: PreferenceManager,
	val settings: Settings,
	val connectivityManager: ConnectivityManager? = null,
	private val lanRouteProvider: () -> String? = { null },
	private val onLanRequestFailed: (() -> Unit)? = null,
	private val systemDnsLookup: (String) -> List<InetAddress> = { Dns.SYSTEM.lookup(it) },
	autoObserveConnectivity: Boolean = true,
) : Dns {
	private val lookupCache = TTLLruCache<String, List<InetAddress>>(
		maxSize = 50,
		defaultTtlMillis = TimeUnit.MINUTES.toMillis(5)
	)
	private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

	init {
		if (autoObserveConnectivity && connectivityManager != null) {
			scope.launch {
				connectivityManager.status
					.filter { it is NetworkStatus.NetworkAvailable || it is NetworkStatus.NetworkLost }
					.collect {
						invalidate()
					}
			}
		}
	}

	/* shorthand for invalidating the lookup cache */
	fun invalidate() = lookupCache.clear()

	override fun lookup(hostname: String): List<InetAddress> {
		val fromCache = lookupCache.get(hostname)
		if (fromCache == null) {
			val toCache = resolve(hostname)
			runCatching { lookupCache.put(hostname, toCache) }
			return toCache
		}
		return fromCache
	}

	fun resolve(hostname: String): List<InetAddress> {
		return systemDnsLookup(hostname)
	}

	val requestInterceptor: Interceptor
		get() = Interceptor { chain ->
			val originalRequest = chain.request()
			val lanBaseUrl = lanRouteProvider()?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
				?: return@Interceptor chain.proceed(originalRequest)
			val rawPrimaryUrl = settings.getStringOrNull("instanceUrl")?.trim()?.takeIf { it.isNotEmpty() }
				?: return@Interceptor chain.proceed(originalRequest)
			val primaryBaseUrl = LanRouteManager.normalizeHttpBaseUrl(rawPrimaryUrl)
				?: return@Interceptor chain.proceed(originalRequest)

			val lanUrl = LanRouteManager.rewriteUrlOriginAndBasePath(
				url = originalRequest.url,
				fromBaseUrl = primaryBaseUrl,
				toBaseUrl = lanBaseUrl,
			) ?: return@Interceptor chain.proceed(originalRequest)

			if (lanUrl == originalRequest.url) {
				return@Interceptor chain.proceed(originalRequest)
			}

			val lanRequest = originalRequest.newBuilder()
				.url(lanUrl)
				.build()
			val attemptChain = if (LAN_CONNECT_TIMEOUT_MS in 1 until chain.connectTimeoutMillis()) {
				chain.withConnectTimeout(LAN_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
			} else {
				chain
			}

			try {
				attemptChain.proceed(lanRequest)
			} catch (e: IOException) {
				if (chain.call().isCanceled()) {
					throw e
				}
				onLanRequestFailed?.invoke()
				if (originalRequest.body?.isOneShot() == true) {
					throw e
				}
				chain.proceed(originalRequest)
			}
		}

	private companion object {
		const val LAN_CONNECT_TIMEOUT_MS = 2_500
	}
}

fun InetAddress.isLocalOrPrivate(): Boolean {
	return this.isLoopbackAddress || this.isSiteLocalAddress || this.isLinkLocalAddress
}
