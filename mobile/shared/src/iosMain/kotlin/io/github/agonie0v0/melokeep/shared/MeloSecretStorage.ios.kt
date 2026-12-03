@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package io.github.agonie0v0.melokeep.shared

import com.russhwolf.settings.NSUserDefaultsSettings
import com.russhwolf.settings.Settings
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSLock
import platform.Foundation.dataWithBytes
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
import platform.Security.errSecDuplicateItem
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import platform.posix.memcpy

/**
 * iOS Keychain backed [MeloSecretStorage] using Apple Security framework generic passwords
 * with [kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly].
 */
class IosKeychainMeloSecretStorage(
	private val serviceName: String = DEFAULT_SERVICE_NAME,
) : MeloSecretStorage {

	override fun getSecret(key: String): String? {
		if (key.isBlank()) return null
		return withRetainedCfRef(serviceName) { serviceRef ->
			withRetainedCfRef(key) { accountRef ->
				withCfDictionary(
					listOf(
						kSecClass to kSecClassGenericPassword,
						kSecAttrService to serviceRef,
						kSecAttrAccount to accountRef,
						kSecReturnData to kCFBooleanTrue,
						kSecMatchLimit to kSecMatchLimitOne,
					)
				) { query ->
					memScoped {
						val result = alloc<CFTypeRefVar>()
						val status = SecItemCopyMatching(query, result.ptr)
						if (status != errSecSuccess) {
							null
						} else {
							val cfValue = result.value
							val data = if (cfValue != null) {
								CFBridgingRelease(cfValue) as? NSData
							} else {
								null
							}
							val bytes = data?.toByteArray()
							if (bytes == null || bytes.isEmpty()) null else bytes.decodeToString()
						}
					}
				}
			}
		}
	}

	override fun putSecret(key: String, value: String) {
		if (key.isBlank()) return
		if (value.isEmpty()) {
			removeSecret(key)
			return
		}
		val valueData = value.encodeToByteArray().toNSData()
		withRetainedCfRef(serviceName) { serviceRef ->
			withRetainedCfRef(key) { accountRef ->
				withRetainedCfRef(valueData) { dataRef ->
					val addStatus = withCfDictionary(
						listOf(
							kSecClass to kSecClassGenericPassword,
							kSecAttrService to serviceRef,
							kSecAttrAccount to accountRef,
							kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
							kSecValueData to dataRef,
						)
					) { addAttributes ->
						SecItemAdd(addAttributes, null)
					}

					if (addStatus == errSecSuccess) {
						return@withRetainedCfRef
					}

					if (addStatus == errSecDuplicateItem) {
						val updateStatus = withCfDictionary(
							listOf(
								kSecClass to kSecClassGenericPassword,
								kSecAttrService to serviceRef,
								kSecAttrAccount to accountRef,
							)
						) { baseQuery ->
							withCfDictionary(
								listOf(
									kSecValueData to dataRef,
									kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
								)
							) { updateAttributes ->
								val updated = SecItemUpdate(baseQuery, updateAttributes)
								if (updated == errSecSuccess) {
									updated
								} else {
									// Recover cleanly if existing item's accessibility class conflicts.
									SecItemDelete(baseQuery)
									withCfDictionary(
										listOf(
											kSecClass to kSecClassGenericPassword,
											kSecAttrService to serviceRef,
											kSecAttrAccount to accountRef,
											kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
											kSecValueData to dataRef,
										)
									) { reAddAttributes ->
										SecItemAdd(reAddAttributes, null)
									}
								}
							}
						}
						check(updateStatus == errSecSuccess) {
							"Keychain update failed for key '$key' (OSStatus=$updateStatus)"
						}
					} else {
						error("Keychain add failed for key '$key' (OSStatus=$addStatus)")
					}
				}
			}
		}
	}

	override fun removeSecret(key: String) {
		if (key.isBlank()) return
		withRetainedCfRef(serviceName) { serviceRef ->
			withRetainedCfRef(key) { accountRef ->
				withCfDictionary(
					listOf(
						kSecClass to kSecClassGenericPassword,
						kSecAttrService to serviceRef,
						kSecAttrAccount to accountRef,
					)
				) { query ->
					val status = SecItemDelete(query)
					check(status == errSecSuccess || status == errSecItemNotFound) {
						"Keychain delete failed for key '$key' (OSStatus=$status)"
					}
				}
			}
		}
	}

	private inline fun <T> withRetainedCfRef(obj: Any, block: (CFTypeRef?) -> T): T {
		val ref = CFBridgingRetain(obj)
		return try {
			block(ref)
		} finally {
			if (ref != null) {
				CFRelease(ref)
			}
		}
	}

	private inline fun <T> withCfDictionary(
		entries: List<Pair<CFTypeRef?, CFTypeRef?>>,
		block: (CFMutableDictionaryRef) -> T,
	): T {
		val dict = CFDictionaryCreateMutable(
			kCFAllocatorDefault,
			entries.size.convert(),
			kCFTypeDictionaryKeyCallBacks.ptr,
			kCFTypeDictionaryValueCallBacks.ptr,
		) ?: error("Unable to allocate CFDictionary for Keychain operation")
		return try {
			for ((entryKey, entryValue) in entries) {
				if (entryKey != null && entryValue != null) {
					CFDictionaryAddValue(dict, entryKey, entryValue)
				}
			}
			block(dict)
		} finally {
			CFRelease(dict)
		}
	}

	private fun ByteArray.toNSData(): NSData {
		if (isEmpty()) return NSData()
		return usePinned { pinned ->
			NSData.dataWithBytes(pinned.addressOf(0), size.convert())
		}
	}

	private fun NSData.toByteArray(): ByteArray {
		val size = length.toInt()
		if (size <= 0) return ByteArray(0)
		val out = ByteArray(size)
		val ptr = bytes ?: return ByteArray(0)
		out.usePinned { pinned ->
			memcpy(pinned.addressOf(0), ptr, length)
		}
		return out
	}

	companion object {
		const val DEFAULT_SERVICE_NAME = "io.github.agonie0v0.melokeep.secrets"
	}
}

private val iosTestStorageLock = NSLock()
private val iosTestSecretStorages = mutableMapOf<Settings, InMemoryMeloSecretStorage>()

actual fun createPlatformSecretStorage(settings: Settings): MeloSecretStorage {
	if (settings is NSUserDefaultsSettings) {
		return IosKeychainMeloSecretStorage()
	}
	iosTestStorageLock.lock()
	return try {
		iosTestSecretStorages.getOrPut(settings) { InMemoryMeloSecretStorage() }
	} finally {
		iosTestStorageLock.unlock()
	}
}
