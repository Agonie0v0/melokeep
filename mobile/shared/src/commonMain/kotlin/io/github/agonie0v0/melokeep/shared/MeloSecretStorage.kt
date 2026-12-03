package io.github.agonie0v0.melokeep.shared

import com.russhwolf.settings.Settings

/**
 * Platform-backed secure key-value storage for sensitive credentials such as
 * long-lived device bearer tokens and signed media tokens.
 */
interface MeloSecretStorage {
	fun getSecret(key: String): String?
	fun putSecret(key: String, value: String)
	fun removeSecret(key: String)
}

/**
 * In-memory [MeloSecretStorage] implementation for unit tests and ephemeral contexts.
 */
class InMemoryMeloSecretStorage : MeloSecretStorage {
	private val secrets = mutableMapOf<String, String>()

	override fun getSecret(key: String): String? {
		if (key.isBlank()) return null
		return secrets[key]
	}

	override fun putSecret(key: String, value: String) {
		if (key.isBlank()) return
		if (value.isEmpty()) {
			secrets.remove(key)
		} else {
			secrets[key] = value
		}
	}

	override fun removeSecret(key: String) {
		if (key.isBlank()) return
		secrets.remove(key)
	}

	fun keys(): Set<String> = secrets.keys.toSet()

	fun clear() {
		secrets.clear()
	}
}

/**
 * Creates the default platform [MeloSecretStorage] for the given [settings].
 *
 * Production platform settings (`SharedPreferencesSettings` on Android,
 * `NSUserDefaultsSettings` on iOS) use OS-backed encrypted storage (Android Keystore
 * AES-GCM / iOS Keychain). Non-platform test [Settings] implementations automatically
 * receive an isolated in-memory secret store so common unit tests run seamlessly.
 */
expect fun createPlatformSecretStorage(settings: Settings): MeloSecretStorage
