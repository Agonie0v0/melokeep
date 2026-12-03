package io.github.agonie0v0.melokeep.shared

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import com.russhwolf.settings.Settings
import com.russhwolf.settings.SharedPreferencesSettings
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Collections
import java.util.IdentityHashMap
import java.util.WeakHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

object MeloAndroidSecretStorage {
	@Volatile
	private var appContext: Context? = null

	fun init(context: Context) {
		appContext = context.applicationContext
	}

	internal fun appContextOrNull(): Context? = appContext
}

sealed interface AndroidKeystoreLookupResult {
	data class Existing(val key: SecretKey) : AndroidKeystoreLookupResult
	data class ExistingLookupFailed(val error: Throwable) : AndroidKeystoreLookupResult
	data object Missing : AndroidKeystoreLookupResult
	data class Unavailable(val error: Throwable) : AndroidKeystoreLookupResult
}

interface AndroidKeystoreKeyBackend {
	fun lookupKey(): AndroidKeystoreLookupResult
	fun createKey(): SecretKey
	fun recreateKey(): SecretKey
}

class SystemAndroidKeystoreBackend(
	private val keyAlias: String,
) : AndroidKeystoreKeyBackend {

	@Synchronized
	override fun lookupKey(): AndroidKeystoreLookupResult {
		val keyStore = try {
			KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
		} catch (t: Throwable) {
			return AndroidKeystoreLookupResult.Unavailable(t)
		}

		val containsAlias = try {
			keyStore.containsAlias(keyAlias)
		} catch (t: Throwable) {
			return AndroidKeystoreLookupResult.ExistingLookupFailed(t)
		}

		if (!containsAlias) {
			return AndroidKeystoreLookupResult.Missing
		}

		return try {
			val key = keyStore.getKey(keyAlias, null) as? SecretKey
			if (key != null) {
				AndroidKeystoreLookupResult.Existing(key)
			} else {
				AndroidKeystoreLookupResult.ExistingLookupFailed(
					IllegalStateException("Android Keystore alias '$keyAlias' exists but did not yield a SecretKey")
				)
			}
		} catch (t: Throwable) {
			AndroidKeystoreLookupResult.ExistingLookupFailed(t)
		}
	}

	@Synchronized
	override fun createKey(): SecretKey {
		val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
		if (keyStore.containsAlias(keyAlias)) {
			(keyStore.getKey(keyAlias, null) as? SecretKey)?.let { return it }
			throw IllegalStateException("Android Keystore alias '$keyAlias' already exists but did not yield a SecretKey")
		}
		return generateAes256GcmKey()
	}

	@Synchronized
	override fun recreateKey(): SecretKey {
		val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
		if (keyStore.containsAlias(keyAlias)) {
			keyStore.deleteEntry(keyAlias)
		}
		return generateAes256GcmKey()
	}

	private fun generateAes256GcmKey(): SecretKey {
		val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
		keyGenerator.init(
			KeyGenParameterSpec.Builder(
				keyAlias,
				KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
			)
				.setKeySize(256)
				.setBlockModes(KeyProperties.BLOCK_MODE_GCM)
				.setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
				.build()
		)
		return keyGenerator.generateKey()
	}

	companion object {
		private const val ANDROID_KEY_STORE = "AndroidKeyStore"
	}
}

object AndroidKeystoreProtection {
	private object Api33KeyStoreErrorCheck {
		fun isPermanentlyCorrupted(error: Throwable): Boolean {
			if (error !is android.security.KeyStoreException) return false
			return !error.isTransientFailure &&
				error.numericErrorCode == android.security.KeyStoreException.ERROR_KEY_CORRUPTED
		}
	}

	/**
	 * Returns true ONLY when [error] or any exception in its cause/suppressed chain
	 * explicitly indicates permanent key invalidation (such as [KeyPermanentlyInvalidatedException]
	 * or API 33+ non-transient [android.security.KeyStoreException.ERROR_KEY_CORRUPTED]).
	 *
	 * Transient or unknown Keystore failures (lockscreen, TEE busy, ProviderException,
	 * IllegalStateException, UnrecoverableKeyException, etc.) return false so the shared
	 * Keystore alias is never deleted.
	 */
	fun isKeyPermanentlyInvalidated(error: Throwable): Boolean {
		val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
		val queue = ArrayDeque<Throwable>()
		queue.addLast(error)
		while (queue.isNotEmpty()) {
			val current = queue.removeFirst()
			if (!visited.add(current)) continue
			if (current is KeyPermanentlyInvalidatedException) {
				return true
			}
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
				Api33KeyStoreErrorCheck.isPermanentlyCorrupted(current)
			) {
				return true
			}
			current.cause?.let { queue.addLast(it) }
			current.suppressed.forEach { queue.addLast(it) }
		}
		return false
	}

	/**
	 * Encrypts [plainText] using [backend] while protecting any existing shared Keystore alias:
	 * - Existing alias + transient/unknown error: NEVER deletes alias, NEVER downgrades to software AES, rethrows.
	 * - Existing alias + explicit permanent invalidation: deletes & recreates alias once, then retries.
	 * - Missing alias (`!containsAlias`) + key creation failure, or unavailable AndroidKeyStore provider:
	 *   safely falls back to software AES-256-GCM without deleting any Keystore entry.
	 */
	fun encrypt(
		plainText: String,
		backend: AndroidKeystoreKeyBackend,
		encryptWithPrimaryKey: (plainText: String, key: SecretKey) -> String,
		encryptWithSoftwareFallback: (plainText: String) -> String,
		onLogError: (message: String, error: Throwable) -> Unit = { _, _ -> },
	): String {
		if (plainText.isEmpty()) return ""

		return synchronized(backend) {
			when (val lookup = backend.lookupKey()) {
				is AndroidKeystoreLookupResult.Existing -> {
					val firstAttempt = runCatching { encryptWithPrimaryKey(plainText, lookup.key) }
					if (firstAttempt.isSuccess) return@synchronized firstAttempt.getOrThrow()
					val firstError = firstAttempt.exceptionOrNull()!!
					if (isKeyPermanentlyInvalidated(firstError)) {
						onLogError(
							"Android Keystore key permanently invalidated during encrypt; recreating alias",
							firstError,
						)
						val recreatedKey = backend.recreateKey()
						encryptWithPrimaryKey(plainText, recreatedKey)
					} else {
						onLogError(
							"Transient Android Keystore encrypt failure; preserving existing key alias",
							firstError,
						)
						throw firstError
					}
				}

				is AndroidKeystoreLookupResult.ExistingLookupFailed -> {
					val err = lookup.error
					if (isKeyPermanentlyInvalidated(err)) {
						onLogError(
							"Android Keystore key permanently invalidated during lookup; recreating alias",
							err,
						)
						val recreatedKey = backend.recreateKey()
						encryptWithPrimaryKey(plainText, recreatedKey)
					} else {
						onLogError(
							"Transient Android Keystore lookup failure; preserving existing key alias",
							err,
						)
						throw err
					}
				}

				AndroidKeystoreLookupResult.Missing -> {
					val created = runCatching { backend.createKey() }
					if (created.isFailure) {
						val createErr = created.exceptionOrNull()!!
						onLogError(
							"Android Keystore key creation failed with no existing alias; falling back to software AES",
							createErr,
						)
						return@synchronized encryptWithSoftwareFallback(plainText)
					}
					val key = created.getOrThrow()
					val firstAttempt = runCatching { encryptWithPrimaryKey(plainText, key) }
					if (firstAttempt.isSuccess) return@synchronized firstAttempt.getOrThrow()
					val firstError = firstAttempt.exceptionOrNull()!!
					if (isKeyPermanentlyInvalidated(firstError)) {
						onLogError(
							"Newly created Android Keystore key permanently invalidated; recreating alias",
							firstError,
						)
						val recreatedKey = backend.recreateKey()
						encryptWithPrimaryKey(plainText, recreatedKey)
					} else {
						onLogError(
							"Android Keystore encrypt failed with newly created alias; preserving alias",
							firstError,
						)
						throw firstError
					}
				}

				is AndroidKeystoreLookupResult.Unavailable -> {
					onLogError(
						"Android Keystore unavailable; falling back to software AES",
						lookup.error,
					)
					encryptWithSoftwareFallback(plainText)
				}
			}
		}
	}

	fun lookupExistingKeyOrThrow(
		backend: AndroidKeystoreKeyBackend,
		keyAlias: String,
	): SecretKey = synchronized(backend) {
		when (val lookup = backend.lookupKey()) {
			is AndroidKeystoreLookupResult.Existing -> lookup.key
			is AndroidKeystoreLookupResult.ExistingLookupFailed -> throw lookup.error
			AndroidKeystoreLookupResult.Missing ->
				throw IllegalStateException("Android Keystore alias '$keyAlias' not found")
			is AndroidKeystoreLookupResult.Unavailable -> throw lookup.error
		}
	}
}

@OptIn(ExperimentalEncodingApi::class)
internal object AndroidAesGcmCipher {
	private const val TRANSFORMATION = "AES/GCM/NoPadding"
	private const val IV_LENGTH_BYTES = 12
	private const val GCM_TAG_BITS = 128
	private const val MIN_ENCRYPTED_BYTES = IV_LENGTH_BYTES + (GCM_TAG_BITS / 8)
	private val secureRandom = SecureRandom()

	fun encrypt(
		plainText: String,
		key: SecretKey,
		prefix: String,
		useCallerGeneratedIv: Boolean = false,
	): String {
		if (plainText.isEmpty()) return ""
		val cipher = Cipher.getInstance(TRANSFORMATION)
		if (useCallerGeneratedIv) {
			val iv = ByteArray(IV_LENGTH_BYTES).also { secureRandom.nextBytes(it) }
			cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
			val encrypted = cipher.doFinal(plainText.encodeToByteArray())
			return prefix + Base64.encode(iv + encrypted)
		} else {
			cipher.init(Cipher.ENCRYPT_MODE, key)
			val iv = cipher.iv
			require(iv != null && iv.size == IV_LENGTH_BYTES) {
				"Unexpected AES-GCM IV length: ${iv?.size}"
			}
			val encrypted = cipher.doFinal(plainText.encodeToByteArray())
			return prefix + Base64.encode(iv + encrypted)
		}
	}

	fun decrypt(payloadBase64: String, key: SecretKey): String {
		val combined = Base64.decode(payloadBase64)
		if (combined.size < MIN_ENCRYPTED_BYTES) {
			throw IllegalArgumentException("Encrypted payload too short")
		}
		val iv = combined.copyOfRange(0, IV_LENGTH_BYTES)
		val cipherBytes = combined.copyOfRange(IV_LENGTH_BYTES, combined.size)
		val cipher = Cipher.getInstance(TRANSFORMATION)
		cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
		return cipher.doFinal(cipherBytes).decodeToString()
	}
}

/**
 * Android Keystore AES-256-GCM backed [MeloSecretStorage].
 *
 * Ciphertexts are stored in a dedicated private [SharedPreferences] file when an Android
 * [Context] has been registered via [MeloAndroidSecretStorage.init], or in an isolated
 * prefixed namespace in the backing [Settings] otherwise.
 */
@OptIn(ExperimentalEncodingApi::class)
class AndroidKeystoreMeloSecretStorage internal constructor(
	private val backingSettings: Settings? = null,
	private val context: Context? = MeloAndroidSecretStorage.appContextOrNull(),
	private val primaryKeyProvider: ((forceRecreate: Boolean) -> SecretKey)? = null,
	private val useCallerIvForPrimaryKey: Boolean = false,
	private val keyBackend: AndroidKeystoreKeyBackend? = null,
	private val primaryEncryptor: ((plainText: String, key: SecretKey) -> String)? = null,
) : MeloSecretStorage {

	constructor(
		backingSettings: Settings,
		context: Context? = MeloAndroidSecretStorage.appContextOrNull(),
	) : this(
		backingSettings = backingSettings,
		context = context,
		primaryKeyProvider = null,
		useCallerIvForPrimaryKey = false,
		keyBackend = null,
		primaryEncryptor = null,
	)

	private val effectiveKeyBackend: AndroidKeystoreKeyBackend = when {
		keyBackend != null -> keyBackend
		primaryKeyProvider != null -> PrimaryKeyProviderAdapter(primaryKeyProvider)
		else -> defaultKeyBackend
	}

	private val secretPrefs: SharedPreferences?
		get() = context?.getSharedPreferences(SECRETS_PREFS_NAME, Context.MODE_PRIVATE)

	private val fallbackKeyPrefs: SharedPreferences?
		get() = context?.getSharedPreferences(FALLBACK_KEY_PREFS_NAME, Context.MODE_PRIVATE)

	override fun getSecret(key: String): String? {
		if (key.isBlank()) return null
		val raw = readRawCiphertext(key) ?: return null
		if (raw.isEmpty()) return null
		return when {
			raw.startsWith(PREFIX_V1) -> runCatching {
				val secretKey = AndroidKeystoreProtection.lookupExistingKeyOrThrow(
					backend = effectiveKeyBackend,
					keyAlias = KEY_ALIAS,
				)
				AndroidAesGcmCipher.decrypt(raw.removePrefix(PREFIX_V1), secretKey)
			}.getOrNull()?.takeIf { it.isNotEmpty() }

			raw.startsWith(PREFIX_V2) -> runCatching {
				val fallbackKey = getOrCreateSoftwareFallbackKey()
				AndroidAesGcmCipher.decrypt(raw.removePrefix(PREFIX_V2), fallbackKey)
			}.getOrNull()?.takeIf { it.isNotEmpty() }

			else -> null
		}
	}

	override fun putSecret(key: String, value: String) {
		if (key.isBlank()) return
		if (value.isEmpty()) {
			removeSecret(key)
			return
		}
		val encrypted = encryptValue(value)
		writeRawCiphertext(key, encrypted)
	}

	override fun removeSecret(key: String) {
		if (key.isBlank()) return
		val prefs = secretPrefs
		if (prefs != null) {
			prefs.edit().remove(key).commit()
		} else {
			backingSettings?.remove(STORAGE_KEY_PREFIX + key)
		}
	}

	private fun readRawCiphertext(key: String): String? {
		val prefs = secretPrefs
		if (prefs != null) {
			return prefs.getString(key, null)
		}
		return backingSettings?.getStringOrNull(STORAGE_KEY_PREFIX + key)
	}

	private fun writeRawCiphertext(key: String, cipherText: String) {
		val prefs = secretPrefs
		if (prefs != null) {
			check(prefs.edit().putString(key, cipherText).commit()) {
				"Failed to persist encrypted secret in SharedPreferences"
			}
			return
		}
		val settings = backingSettings
			?: throw IllegalStateException("No backing storage available for AndroidKeystoreMeloSecretStorage")
		settings.putString(STORAGE_KEY_PREFIX + key, cipherText)
	}

	private fun encryptValue(plainText: String): String = AndroidKeystoreProtection.encrypt(
		plainText = plainText,
		backend = effectiveKeyBackend,
		encryptWithPrimaryKey = { text, key ->
			primaryEncryptor?.invoke(text, key) ?: AndroidAesGcmCipher.encrypt(
				plainText = text,
				key = key,
				prefix = PREFIX_V1,
				useCallerGeneratedIv = useCallerIvForPrimaryKey,
			)
		},
		encryptWithSoftwareFallback = { text ->
			val fallbackKey = getOrCreateSoftwareFallbackKey()
			AndroidAesGcmCipher.encrypt(
				plainText = text,
				key = fallbackKey,
				prefix = PREFIX_V2,
				useCallerGeneratedIv = true,
			)
		},
	)

	@Synchronized
	private fun getOrCreateSoftwareFallbackKey(): SecretKey {
		val prefs = fallbackKeyPrefs
		val storedEncoded = prefs?.getString(FALLBACK_KEY_PREF, null)
			?: backingSettings?.getStringOrNull(FALLBACK_KEY_SETTINGS_KEY)
		if (!storedEncoded.isNullOrBlank()) {
			val decoded = runCatching { Base64.decode(storedEncoded) }.getOrNull()
			if (decoded != null && decoded.size == 32) {
				return SecretKeySpec(decoded, "AES")
			}
		}

		val keyBytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
		val encoded = Base64.encode(keyBytes)
		if (prefs != null) {
			check(prefs.edit().putString(FALLBACK_KEY_PREF, encoded).commit()) {
				"Failed to persist software fallback AES key"
			}
		} else {
			backingSettings?.putString(FALLBACK_KEY_SETTINGS_KEY, encoded)
				?: throw IllegalStateException("No storage available for fallback AES key")
		}
		return SecretKeySpec(keyBytes, "AES")
	}

	private class PrimaryKeyProviderAdapter(
		private val provider: (forceRecreate: Boolean) -> SecretKey,
	) : AndroidKeystoreKeyBackend {
		override fun lookupKey(): AndroidKeystoreLookupResult = try {
			AndroidKeystoreLookupResult.Existing(provider(false))
		} catch (t: Throwable) {
			AndroidKeystoreLookupResult.ExistingLookupFailed(t)
		}

		override fun createKey(): SecretKey = provider(false)

		override fun recreateKey(): SecretKey = provider(true)
	}

	companion object {
		private const val KEY_ALIAS = "melokeep_shared_secret_key_v1"
		private val defaultKeyBackend: AndroidKeystoreKeyBackend = SystemAndroidKeystoreBackend(KEY_ALIAS)
		internal const val PREFIX_V1 = "enc:v1:"
		internal const val PREFIX_V2 = "enc:v2:"
		private const val SECRETS_PREFS_NAME = "melokeep_shared_secrets_v1"
		private const val FALLBACK_KEY_PREFS_NAME = "melokeep_shared_secret_fallback_v1"
		private const val FALLBACK_KEY_PREF = "shared_aes256_key_v1"
		internal const val STORAGE_KEY_PREFIX = "melokeep.sec."
		private const val FALLBACK_KEY_SETTINGS_KEY = "melokeep.sec_meta.fallback_key_v1"
	}
}

private val hostTestSecretStorages = WeakHashMap<Settings, InMemoryMeloSecretStorage>()

actual fun createPlatformSecretStorage(settings: Settings): MeloSecretStorage {
	if (settings is SharedPreferencesSettings) {
		return AndroidKeystoreMeloSecretStorage(
			backingSettings = settings,
			context = MeloAndroidSecretStorage.appContextOrNull(),
		)
	}
	return synchronized(hostTestSecretStorages) {
		hostTestSecretStorages.getOrPut(settings) { InMemoryMeloSecretStorage() }
	}
}
