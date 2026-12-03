package io.github.agonie0v0.melokeep.shared

import com.russhwolf.settings.Settings
import java.io.IOException
import java.lang.reflect.Proxy
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class SimpleMapSettings : Settings {
	private val map = mutableMapOf<String, Any>()
	override val keys: Set<String> get() = map.keys.toSet()
	override val size: Int get() = map.size
	override fun clear() = map.clear()
	override fun remove(key: String) { map.remove(key) }
	override fun hasKey(key: String): Boolean = key in map
	override fun putInt(key: String, value: Int) { map[key] = value }
	override fun getInt(key: String, defaultValue: Int): Int = map[key] as? Int ?: defaultValue
	override fun getIntOrNull(key: String): Int? = map[key] as? Int
	override fun putLong(key: String, value: Long) { map[key] = value }
	override fun getLong(key: String, defaultValue: Long): Long = map[key] as? Long ?: defaultValue
	override fun getLongOrNull(key: String): Long? = map[key] as? Long
	override fun putString(key: String, value: String) { map[key] = value }
	override fun getString(key: String, defaultValue: String): String = map[key] as? String ?: defaultValue
	override fun getStringOrNull(key: String): String? = map[key] as? String
	override fun putFloat(key: String, value: Float) { map[key] = value }
	override fun getFloat(key: String, defaultValue: Float): Float = map[key] as? Float ?: defaultValue
	override fun getFloatOrNull(key: String): Float? = map[key] as? Float
	override fun putDouble(key: String, value: Double) { map[key] = value }
	override fun getDouble(key: String, defaultValue: Double): Double = map[key] as? Double ?: defaultValue
	override fun getDoubleOrNull(key: String): Double? = map[key] as? Double
	override fun putBoolean(key: String, value: Boolean) { map[key] = value }
	override fun getBoolean(key: String, defaultValue: Boolean): Boolean = map[key] as? Boolean ?: defaultValue
	override fun getBooleanOrNull(key: String): Boolean? = map[key] as? Boolean
}

class AndroidSecurityUnitTest {

	private fun generateTestAes256Key(): SecretKey =
		KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

	@Test
	fun aesGcmCipherEncryptsWithUniqueIvAndDetectsTampering() {
		val key = generateTestAes256Key()
		val plain = "90day-admin-bearer-token-secret-xyz"

		val c1 = AndroidAesGcmCipher.encrypt(plain, key, AndroidKeystoreMeloSecretStorage.PREFIX_V1, useCallerGeneratedIv = true)
		val c2 = AndroidAesGcmCipher.encrypt(plain, key, AndroidKeystoreMeloSecretStorage.PREFIX_V1, useCallerGeneratedIv = true)

		assertTrue(c1.startsWith(AndroidKeystoreMeloSecretStorage.PREFIX_V1))
		assertTrue(c2.startsWith(AndroidKeystoreMeloSecretStorage.PREFIX_V1))
		assertNotEquals(c1, c2, "Each AES-GCM encryption must use a fresh random IV")
		assertFalse(c1.contains(plain))

		assertEquals(
			plain,
			AndroidAesGcmCipher.decrypt(c1.removePrefix(AndroidKeystoreMeloSecretStorage.PREFIX_V1), key),
		)
		assertEquals(
			plain,
			AndroidAesGcmCipher.decrypt(c2.removePrefix(AndroidKeystoreMeloSecretStorage.PREFIX_V1), key),
		)

		// Flipping a byte in ciphertext/tag must fail GCM authentication
		val payload = c1.removePrefix(AndroidKeystoreMeloSecretStorage.PREFIX_V1)
		val tamperedChar = if (payload.last() == 'A') 'B' else 'A'
		val tampered = payload.dropLast(1) + tamperedChar
		assertFailsWith<Exception> {
			AndroidAesGcmCipher.decrypt(tampered, key)
		}
	}

	@Test
	fun androidKeystoreSecretStorageEncryptsAndMigratesSettingsStoreEndToEnd() {
		val testKey = generateTestAes256Key()
		val plainSettings = SimpleMapSettings()
		val encryptedBacking = SimpleMapSettings()

		// Seed legacy plaintext credentials
		plainSettings.putString("melokeep.base_url", "https://music.example.com")
		plainSettings.putString("melokeep.username", "admin")
		plainSettings.putString(MeloSettingsStore.KEY_BEARER_TOKEN, "tok-90d-super-secret")
		plainSettings.putString(MeloSettingsStore.KEY_MEDIA_TOKEN, "1900000000.signed-media")
		plainSettings.putLong("melokeep.media_token_expires_at", 1900000000L)
		plainSettings.putBoolean("melokeep.enabled", true)
		plainSettings.putBoolean("melokeep.auth_enabled", true)

		val secretStorage = AndroidKeystoreMeloSecretStorage(
			backingSettings = encryptedBacking,
			context = null,
			primaryKeyProvider = { testKey },
			useCallerIvForPrimaryKey = true,
		)

		val store = MeloSettingsStore(plainSettings, secretStorage)
		assertEquals("tok-90d-super-secret", store.currentConfig().bearerToken)
		assertEquals("1900000000.signed-media", store.currentConfig().mediaToken)

		// Plain settings must have no plaintext tokens left
		assertFalse(plainSettings.hasKey(MeloSettingsStore.KEY_BEARER_TOKEN))
		assertFalse(plainSettings.hasKey(MeloSettingsStore.KEY_MEDIA_TOKEN))
		for (k in plainSettings.keys) {
			val v = plainSettings.getStringOrNull(k).orEmpty()
			assertFalse(v.contains("tok-90d-super-secret"), "Plaintext bearer leaked under key $k")
			assertFalse(v.contains("1900000000.signed-media"), "Plaintext media token leaked under key $k")
		}

		// Encrypted backing must store enc:v1: ciphertext and never plaintext
		val encBearerKey = AndroidKeystoreMeloSecretStorage.STORAGE_KEY_PREFIX + MeloSettingsStore.bearerSecretKey("default")
		val encMediaKey = AndroidKeystoreMeloSecretStorage.STORAGE_KEY_PREFIX + MeloSettingsStore.mediaSecretKey("default")
		val rawEncBearer = encryptedBacking.getString(encBearerKey, "")
		val rawEncMedia = encryptedBacking.getString(encMediaKey, "")
		assertTrue(rawEncBearer.startsWith(AndroidKeystoreMeloSecretStorage.PREFIX_V1))
		assertTrue(rawEncMedia.startsWith(AndroidKeystoreMeloSecretStorage.PREFIX_V1))
		assertFalse(rawEncBearer.contains("tok-90d-super-secret"))
		assertFalse(rawEncMedia.contains("1900000000.signed-media"))

		// Reloading store decrypts secrets seamlessly
		val reloaded = MeloSettingsStore(plainSettings, secretStorage)
		assertEquals("tok-90d-super-secret", reloaded.currentConfig().bearerToken)
		assertEquals("1900000000.signed-media", reloaded.currentConfig().mediaToken)

		// Corrupted ciphertext returns null safely instead of crashing or leaking raw text
		encryptedBacking.putString(encBearerKey, "enc:v1:corrupted-not-valid-gcm")
		assertNull(secretStorage.getSecret(MeloSettingsStore.bearerSecretKey("default")))

		// Plain unencrypted value in secret storage is never blindly trusted
		encryptedBacking.putString(encMediaKey, "raw-unencrypted-injection")
		assertNull(secretStorage.getSecret(MeloSettingsStore.mediaSecretKey("default")))
	}

	private fun fakeChain(
		request: Request,
		responder: (Request) -> Response,
	): Interceptor.Chain = Proxy.newProxyInstance(
		Interceptor.Chain::class.java.classLoader,
		arrayOf(Interceptor.Chain::class.java),
	) { _, method, args ->
		when (method.name) {
			"request" -> request
			"proceed" -> responder(args!![0] as Request)
			else -> throw UnsupportedOperationException("Unexpected Chain.${method.name}")
		}
	} as Interceptor.Chain

	private fun redirectResponse(request: Request, code: Int, location: String?): Response =
		Response.Builder()
			.request(request)
			.protocol(Protocol.HTTP_2)
			.code(code)
			.message("Redirect")
			.body(ByteArray(0).toResponseBody(null))
			.apply {
				if (location != null) {
					header("Location", location)
				}
			}
			.build()

	@Test
	fun apkOkHttpGuardDisablesSslRedirectsAllowsOfficialGitHubRedirectsAndBlocksHostileTargets() {
		val client = MeloAppUpdateOkHttpGuard.configureSecureApkDownloadClient().build()
		assertTrue(client.followRedirects)
		assertFalse(client.followSslRedirects, "APK download client must disable followSslRedirects to prevent HTTPS->HTTP downgrade")

		val validGithubReq = Request.Builder()
			.url("https://github.com/Agonie0v0/melokeep/releases/download/v1.5.0/MeloKeep.apk")
			.build()
		val httpReq = Request.Builder()
			.url("http://github.com/Agonie0v0/melokeep/releases/download/v1.5.0/MeloKeep.apk")
			.build()
		val evilReq = Request.Builder()
			.url("https://evil.example.com/MeloKeep.apk")
			.build()

		// Application interceptor rejects http:// and non-GitHub hosts before touching network
		var proceeded = false
		assertFailsWith<IOException> {
			MeloAppUpdateOkHttpGuard.requestInterceptor.intercept(
				fakeChain(httpReq) { proceeded = true; redirectResponse(it, 200, null) }
			)
		}
		assertFalse(proceeded)

		assertFailsWith<IOException> {
			MeloAppUpdateOkHttpGuard.requestInterceptor.intercept(
				fakeChain(evilReq) { proceeded = true; redirectResponse(it, 200, null) }
			)
		}
		assertFalse(proceeded)

		// Application interceptor permits legitimate GitHub Release HTTPS URL
		val okAppResp = MeloAppUpdateOkHttpGuard.requestInterceptor.intercept(
			fakeChain(validGithubReq) {
				proceeded = true
				Response.Builder()
					.request(it)
					.protocol(Protocol.HTTP_2)
					.code(200)
					.message("OK")
					.body("apk".toResponseBody(null))
					.build()
			}
		)
		assertTrue(proceeded)
		assertEquals(200, okAppResp.code)
		okAppResp.close()

		// Network interceptor allows GitHub -> objects.githubusercontent.com & release-assets.githubusercontent.com redirects
		val allowedRedirects = listOf(
			"https://objects.githubusercontent.com/github-production-release-asset-2e65be/12345/MeloKeep.apk?X-Amz-Signature=deadbeef",
			"https://release-assets.githubusercontent.com/github-production-release-asset-2e65be/12345/MeloKeep.apk?sp=r",
			"https://github-releases.githubusercontent.com/12345/MeloKeep.apk",
		)
		for (loc in allowedRedirects) {
			val resp = MeloAppUpdateOkHttpGuard.redirectGuardNetworkInterceptor.intercept(
				fakeChain(validGithubReq) { redirectResponse(it, 302, loc) }
			)
			assertEquals(302, resp.code)
			resp.close()
		}

		// Network interceptor blocks HTTPS->HTTP downgrade, off-whitelist hosts, userinfo, and missing Location
		val blockedRedirects = listOf(
			"http://objects.githubusercontent.com/github-production-release-asset-2e65be/12345/MeloKeep.apk",
			"https://evil.example.com/trojan.apk",
			"https://github.com@evil.example.com/trojan.apk",
			"//evil.example.com/trojan.apk",
			"https://objects.githubusercontent.com:8443/MeloKeep.apk",
			null,
		)
		for (loc in blockedRedirects) {
			assertFailsWith<IOException>("Expected redirect interception to block Location=$loc") {
				MeloAppUpdateOkHttpGuard.redirectGuardNetworkInterceptor.intercept(
					fakeChain(validGithubReq) { redirectResponse(it, 302, loc) }
				)
			}
		}
	}
}
