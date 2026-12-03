package io.github.agonie0v0.melokeep.shared

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.russhwolf.settings.Settings
import com.russhwolf.settings.SharedPreferencesSettings
import java.security.KeyStore
import java.security.SecureRandom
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
) : MeloSecretStorage {

	constructor(
		backingSettings: Settings,
		context: Context? = MeloAndroidSecretStorage.appContextOrNull(),
	) : this(
		backingSettings = backingSettings,
		context = context,
		primaryKeyProvider = null,
		useCallerIvForPrimaryKey = false,
	)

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
				val secretKey = resolvePrimaryKey(forceRecreate = false)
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

	private fun encryptValue(plainText: String): String {
		val firstAttempt = runCatching {
			AndroidAesGcmCipher.encrypt(
				plainText = plainText,
				key = resolvePrimaryKey(forceRecreate = false),
				prefix = PREFIX_V1,
				useCallerGeneratedIv = useCallerIvForPrimaryKey,
			)
		}
		if (firstAttempt.isSuccess) {
			return firstAttempt.getOrThrow()
		}

		val retryAttempt = runCatching {
			AndroidAesGcmCipher.encrypt(
				plainText = plainText,
				key = resolvePrimaryKey(forceRecreate = true),
				prefix = PREFIX_V1,
				useCallerGeneratedIv = useCallerIvForPrimaryKey,
			)
		}
		if (retryAttempt.isSuccess) {
			return retryAttempt.getOrThrow()
		}

		// Only fall back to software AES-256-GCM if Android KeyStore is unavailable on a broken OEM ROM.
		val fallbackKey = getOrCreateSoftwareFallbackKey()
		return AndroidAesGcmCipher.encrypt(
			plainText = plainText,
			key = fallbackKey,
			prefix = PREFIX_V2,
			useCallerGeneratedIv = true,
		)
	}

	@Synchronized
	private fun resolvePrimaryKey(forceRecreate: Boolean): SecretKey {
		primaryKeyProvider?.let { return it(forceRecreate) }
		val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
		if (forceRecreate) {
			runCatching {
				if (keyStore.containsAlias(KEY_ALIAS)) {
					keyStore.deleteEntry(KEY_ALIAS)
				}
			}
		} else {
			(keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
		}

		val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
		keyGenerator.init(
			KeyGenParameterSpec.Builder(
				KEY_ALIAS,
				KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
			)
				.setKeySize(256)
				.setBlockModes(KeyProperties.BLOCK_MODE_GCM)
				.setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
				.build()
		)
		return keyGenerator.generateKey()
	}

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

	companion object {
		private const val ANDROID_KEY_STORE = "AndroidKeyStore"
		private const val KEY_ALIAS = "melokeep_shared_secret_key_v1"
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
