package io.github.agonie0v0.melokeep.shared

import android.security.keystore.KeyPermanentlyInvalidatedException
import com.russhwolf.settings.Settings
import java.io.IOException
import java.lang.reflect.Proxy
import java.security.InvalidKeyException
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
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

	@Test
	fun transientEncryptionFailurePreservesExistingKeystoreAliasAndExistingSecrets() {
		val key1 = generateTestAes256Key()
		val encryptedBacking = SimpleMapSettings()
		var lookupError: Throwable? = null
		var encryptError: Throwable? = null
		var recreateCalls = 0
		var createCalls = 0

		val backend = object : AndroidKeystoreKeyBackend {
			var currentKey: SecretKey = key1

			override fun lookupKey(): AndroidKeystoreLookupResult {
				lookupError?.let { return AndroidKeystoreLookupResult.ExistingLookupFailed(it) }
				return AndroidKeystoreLookupResult.Existing(currentKey)
			}

			override fun createKey(): SecretKey {
				createCalls++
				return currentKey
			}

			override fun recreateKey(): SecretKey {
				recreateCalls++
				currentKey = generateTestAes256Key()
				return currentKey
			}
		}

		val storage = AndroidKeystoreMeloSecretStorage(
			backingSettings = encryptedBacking,
			context = null,
			keyBackend = backend,
			primaryEncryptor = { plainText, key ->
				encryptError?.let { throw it }
				AndroidAesGcmCipher.encrypt(
					plainText = plainText,
					key = key,
					prefix = AndroidKeystoreMeloSecretStorage.PREFIX_V1,
					useCallerGeneratedIv = true,
				)
			},
		)

		// Account A stores its secret encrypted with existing Keystore alias (key1)
		storage.putSecret("account-a.bearer", "account-a-90d-token")
		val rawAccountA = encryptedBacking.getString(
			AndroidKeystoreMeloSecretStorage.STORAGE_KEY_PREFIX + "account-a.bearer",
			"",
		)
		assertTrue(rawAccountA.startsWith(AndroidKeystoreMeloSecretStorage.PREFIX_V1))
		assertEquals("account-a-90d-token", storage.getSecret("account-a.bearer"))

		// Inject various transient / unknown failures while KEY_ALIAS exists
		val transientEncryptErrors = listOf(
			ProviderException("Keystore TEE busy"),
			IllegalStateException("Device locked during background operation"),
			InvalidKeyException("Transient key error (not permanently invalidated)"),
		)
		for (err in transientEncryptErrors) {
			encryptError = err
			val thrown = assertFailsWith<Throwable> {
				storage.putSecret("account-b.bearer", "account-b-90d-token")
			}
			assertEquals(err, thrown)
			assertEquals(0, recreateCalls, "Transient error ${err::class.simpleName} must NEVER recreate/delete alias")
			assertEquals(0, createCalls)
			assertEquals(key1, backend.currentKey)
			assertNull(
				encryptedBacking.getStringOrNull(
					AndroidKeystoreMeloSecretStorage.STORAGE_KEY_PREFIX + "account-b.bearer"
				),
				"Transient error with existing alias must NOT silently downgrade to PREFIX_V2",
			)
		}

		// Inject transient lookup error while KEY_ALIAS exists (e.g. keystore2 daemon restart / lockscreen)
		encryptError = null
		lookupError = UnrecoverableKeyException("Keystore transiently unavailable")
		assertFailsWith<UnrecoverableKeyException> {
			storage.putSecret("account-b.bearer", "account-b-90d-token")
		}
		assertEquals(0, recreateCalls, "Transient lookup error must NEVER recreate/delete alias")
		assertEquals(key1, backend.currentKey)
		assertNull(
			encryptedBacking.getStringOrNull(
				AndroidKeystoreMeloSecretStorage.STORAGE_KEY_PREFIX + "account-b.bearer"
			)
		)

		// Once transient fault clears, Account A's original ciphertext still decrypts cleanly with key1
		lookupError = null
		assertEquals("account-a-90d-token", storage.getSecret("account-a.bearer"))

		// Also verify legacy primaryKeyProvider hook never receives forceRecreate = true on transient error
		var providerForceRecreateCalls = 0
		val providerStorage = AndroidKeystoreMeloSecretStorage(
			backingSettings = SimpleMapSettings(),
			context = null,
			primaryKeyProvider = { forceRecreate ->
				if (forceRecreate) providerForceRecreateCalls++
				throw ProviderException("Transient provider failure")
			},
			useCallerIvForPrimaryKey = true,
		)
		assertFailsWith<ProviderException> {
			providerStorage.putSecret("k", "v")
		}
		assertEquals(0, providerForceRecreateCalls)
	}

	@Test
	fun permanentKeyInvalidationTriggersRecreateOnceAndRecovers() {
		// 1. Verify permanent invalidation predicate (direct, nested cause, suppressed, and non-permanent/cyclic)
		val directInvalidated = KeyPermanentlyInvalidatedException("Biometric changed")
		assertTrue(AndroidKeystoreProtection.isKeyPermanentlyInvalidated(directInvalidated))

		val nestedInvalidated = IllegalStateException(
			"Encrypt failed",
			ProviderException("Keymaster error", KeyPermanentlyInvalidatedException("Key invalidated")),
		)
		assertTrue(AndroidKeystoreProtection.isKeyPermanentlyInvalidated(nestedInvalidated))

		val suppressedInvalidated = ProviderException("Wrapper").apply {
			addSuppressed(KeyPermanentlyInvalidatedException("Suppressed invalidation"))
		}
		assertTrue(AndroidKeystoreProtection.isKeyPermanentlyInvalidated(suppressedInvalidated))

		assertFalse(AndroidKeystoreProtection.isKeyPermanentlyInvalidated(ProviderException("TEE busy")))
		assertFalse(AndroidKeystoreProtection.isKeyPermanentlyInvalidated(IllegalStateException("Locked")))
		assertFalse(AndroidKeystoreProtection.isKeyPermanentlyInvalidated(InvalidKeyException("Plain invalid key")))
		assertFalse(AndroidKeystoreProtection.isKeyPermanentlyInvalidated(UnrecoverableKeyException("Transient")))

		// Cyclic cause/suppressed graph must terminate cleanly with false
		val cycleA = RuntimeException("A")
		val cycleB = RuntimeException("B", cycleA)
		cycleA.addSuppressed(cycleB)
		assertFalse(AndroidKeystoreProtection.isKeyPermanentlyInvalidated(cycleB))

		// 2. Direct KeyPermanentlyInvalidatedException during encrypt triggers recreateKey() once and recovers
		val key1 = generateTestAes256Key()
		val key2 = generateTestAes256Key()
		val backing = SimpleMapSettings()
		var currentKey = key1
		var recreateCalls = 0
		var encryptCalls = 0

		val backend = object : AndroidKeystoreKeyBackend {
			override fun lookupKey(): AndroidKeystoreLookupResult = AndroidKeystoreLookupResult.Existing(currentKey)
			override fun createKey(): SecretKey = currentKey
			override fun recreateKey(): SecretKey {
				recreateCalls++
				currentKey = key2
				return currentKey
			}
		}

		val storage = AndroidKeystoreMeloSecretStorage(
			backingSettings = backing,
			context = null,
			keyBackend = backend,
			primaryEncryptor = { plainText, key ->
				encryptCalls++
				if (key === key1) {
					throw ProviderException("Wrapped permanent invalidation", KeyPermanentlyInvalidatedException("Invalidated"))
				}
				AndroidAesGcmCipher.encrypt(
					plainText = plainText,
					key = key,
					prefix = AndroidKeystoreMeloSecretStorage.PREFIX_V1,
					useCallerGeneratedIv = true,
				)
			},
		)

		storage.putSecret("recovered.bearer", "new-90d-bearer")
		assertEquals(1, recreateCalls, "Permanent invalidation must recreate alias exactly once")
		assertEquals(2, encryptCalls, "Must retry once after recreating alias")
		assertEquals(key2, currentKey)
		val rawCipher = backing.getString(AndroidKeystoreMeloSecretStorage.STORAGE_KEY_PREFIX + "recovered.bearer", "")
		assertTrue(rawCipher.startsWith(AndroidKeystoreMeloSecretStorage.PREFIX_V1))
		assertEquals("new-90d-bearer", storage.getSecret("recovered.bearer"))

		// 3. KeyPermanentlyInvalidatedException during lookupKey() also triggers recreateKey() once and recovers
		val key3 = generateTestAes256Key()
		var lookupRecreateCalls = 0
		var lookupFailedOnce = false
		var lookupCurrentKey: SecretKey? = null
		val lookupBackend = object : AndroidKeystoreKeyBackend {
			override fun lookupKey(): AndroidKeystoreLookupResult {
				val existing = lookupCurrentKey
				if (existing != null) return AndroidKeystoreLookupResult.Existing(existing)
				lookupFailedOnce = true
				return AndroidKeystoreLookupResult.ExistingLookupFailed(
					RuntimeException("lookup wrapped", KeyPermanentlyInvalidatedException("Invalidated on lookup"))
				)
			}

			override fun createKey(): SecretKey = error("Should not call createKey for ExistingLookupFailed")

			override fun recreateKey(): SecretKey {
				lookupRecreateCalls++
				lookupCurrentKey = key3
				return key3
			}
		}
		val lookupStorage = AndroidKeystoreMeloSecretStorage(
			backingSettings = SimpleMapSettings(),
			context = null,
			keyBackend = lookupBackend,
			useCallerIvForPrimaryKey = true,
		)
		lookupStorage.putSecret("lookup.bearer", "recovered-after-lookup")
		assertTrue(lookupFailedOnce)
		assertEquals(1, lookupRecreateCalls)
		assertEquals("recovered-after-lookup", lookupStorage.getSecret("lookup.bearer"))
	}

	@Test
	fun missingAliasWithUnavailableKeystoreFallsBackToSoftwareV2WithoutDeletingAlias() {
		// 1. Missing alias (!containsAlias) and createKey() fails on broken OEM ROM -> PREFIX_V2 fallback, 0 deletes
		var missingRecreateCalls = 0
		var missingCreateCalls = 0
		val missingBackend = object : AndroidKeystoreKeyBackend {
			override fun lookupKey(): AndroidKeystoreLookupResult = AndroidKeystoreLookupResult.Missing
			override fun createKey(): SecretKey {
				missingCreateCalls++
				throw ProviderException("OEM ROM does not support AES-GCM Keystore generation")
			}

			override fun recreateKey(): SecretKey {
				missingRecreateCalls++
				error("recreateKey must NEVER be called when no alias exists")
			}
		}

		val missingBacking = SimpleMapSettings()
		val missingStorage = AndroidKeystoreMeloSecretStorage(
			backingSettings = missingBacking,
			context = null,
			keyBackend = missingBackend,
			useCallerIvForPrimaryKey = true,
		)
		missingStorage.putSecret("rom.bearer", "fallback-token-1")
		assertEquals(1, missingCreateCalls)
		assertEquals(0, missingRecreateCalls)
		val rawV2 = missingBacking.getString(AndroidKeystoreMeloSecretStorage.STORAGE_KEY_PREFIX + "rom.bearer", "")
		assertTrue(rawV2.startsWith(AndroidKeystoreMeloSecretStorage.PREFIX_V2))
		assertFalse(rawV2.contains("fallback-token-1"))
		assertEquals("fallback-token-1", missingStorage.getSecret("rom.bearer"))

		// 2. AndroidKeyStore provider completely unavailable -> PREFIX_V2 fallback, 0 creates, 0 deletes
		var unavailableRecreateCalls = 0
		var unavailableCreateCalls = 0
		val unavailableBackend = object : AndroidKeystoreKeyBackend {
			override fun lookupKey(): AndroidKeystoreLookupResult =
				AndroidKeystoreLookupResult.Unavailable(KeyStoreException("AndroidKeyStore not found"))

			override fun createKey(): SecretKey {
				unavailableCreateCalls++
				error("createKey must not be called when Keystore is unavailable")
			}

			override fun recreateKey(): SecretKey {
				unavailableRecreateCalls++
				error("recreateKey must not be called when Keystore is unavailable")
			}
		}

		val unavailableBacking = SimpleMapSettings()
		val unavailableStorage = AndroidKeystoreMeloSecretStorage(
			backingSettings = unavailableBacking,
			context = null,
			keyBackend = unavailableBackend,
			useCallerIvForPrimaryKey = true,
		)
		unavailableStorage.putSecret("rom.media", "fallback-media-2")
		assertEquals(0, unavailableCreateCalls)
		assertEquals(0, unavailableRecreateCalls)
		val rawUnavailableV2 = unavailableBacking.getString(
			AndroidKeystoreMeloSecretStorage.STORAGE_KEY_PREFIX + "rom.media",
			"",
		)
		assertTrue(rawUnavailableV2.startsWith(AndroidKeystoreMeloSecretStorage.PREFIX_V2))
		assertFalse(rawUnavailableV2.contains("fallback-media-2"))
		assertEquals("fallback-media-2", unavailableStorage.getSecret("rom.media"))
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
