package io.github.agonie0v0.melokeep.shared

import java.io.IOException
import okhttp3.Interceptor
import okhttp3.OkHttpClient

/**
 * OkHttp request and redirect security guard for Android in-app APK update downloads.
 *
 * Enforces HTTPS-only downloads restricted to [MeloAppUpdateUrlValidator.ALLOWED_DOWNLOAD_HOSTS]
 * on both the initial request and every 3xx redirect hop (including blocking HTTPS->HTTP
 * protocol downgrades and non-whitelisted hosts before OkHttp opens a connection to the target).
 */
object MeloAppUpdateOkHttpGuard {
	val requestInterceptor: Interceptor = Interceptor { chain ->
		val request = chain.request()
		val urlError = MeloAppUpdateUrlValidator.validateDownloadUrl(request.url.toString())
		if (urlError != null) {
			throw IOException(urlError)
		}
		chain.proceed(request)
	}

	val redirectGuardNetworkInterceptor: Interceptor = Interceptor { chain ->
		val request = chain.request()
		val currentUrl = request.url.toString()
		val requestError = MeloAppUpdateUrlValidator.validateDownloadUrl(currentUrl)
		if (requestError != null) {
			throw IOException(requestError)
		}
		val response = chain.proceed(request)
		if (response.isRedirect) {
			val location = response.header("Location")?.trim()
			if (location.isNullOrEmpty()) {
				response.close()
				throw IOException("安全拦截：更新包重定向缺少目标地址")
			}
			val rawTargetError = MeloAppUpdateUrlValidator.validateRedirectTarget(currentUrl, location)
			if (rawTargetError != null) {
				response.close()
				throw IOException(rawTargetError)
			}
			val resolvedHttpUrl = request.url.resolve(location)
			val resolvedError = when {
				resolvedHttpUrl == null -> "安全拦截：更新包重定向目标地址无效"
				resolvedHttpUrl.username.isNotEmpty() || resolvedHttpUrl.password.isNotEmpty() ->
					"安全拦截：更新包下载地址禁止包含用户信息"
				else -> MeloAppUpdateUrlValidator.validateDownloadUrl(resolvedHttpUrl.toString())
			}
			if (resolvedError != null) {
				response.close()
				throw IOException(resolvedError)
			}
		}
		response
	}

	fun configureSecureApkDownloadClient(
		builder: OkHttpClient.Builder = OkHttpClient.Builder(),
	): OkHttpClient.Builder = builder
		.followRedirects(true)
		.followSslRedirects(false)
		.addInterceptor(requestInterceptor)
		.addNetworkInterceptor(redirectGuardNetworkInterceptor)
}
