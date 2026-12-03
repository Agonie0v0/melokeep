package paige.navic.statusbar

import android.content.Context
import android.os.Build
import android.provider.Settings

/**
 * Safely probes ROM and Super Island capabilities without throwing on JVM unit tests or restricted devices.
 */
object HyperOsEnvironment {
	fun isMeizuFlyme(): Boolean {
		return runCatching {
			"meizu".equals(Build.MANUFACTURER, ignoreCase = true)
		}.getOrDefault(false)
	}

	fun isXiaomiHyperOs(): Boolean {
		return runCatching {
			if (readSystemProperty("ro.mi.os.version.name").isNotBlank()) {
				return@runCatching true
			}
			val manufacturer = runCatching { Build.MANUFACTURER }.getOrNull()
			val isXiaomiBrand = "xiaomi".equals(manufacturer, ignoreCase = true) ||
				"redmi".equals(manufacturer, ignoreCase = true) ||
				"poco".equals(manufacturer, ignoreCase = true)
			isXiaomiBrand && readSystemProperty("ro.miui.ui.version.name").isNotBlank()
		}.getOrDefault(false)
	}

	fun hasSuperIsland(context: Context): Boolean {
		val cr = runCatching { context.contentResolver }.getOrNull() ?: return false
		val supportDynamicIsland = runCatching {
			Settings.Global.getInt(cr, "support_dynamic_island", 0)
		}.getOrDefault(0) == 1
		if (supportDynamicIsland) return true

		val focusProtocol = runCatching {
			Settings.System.getInt(cr, "notification_focus_protocol", 0)
		}.getOrDefault(0)
		return focusProtocol >= 3
	}

	fun hasSystemStatusBarLyricsConflict(context: Context): Boolean {
		if (!hasSuperIsland(context)) return false
		val cr = runCatching { context.contentResolver }.getOrNull()
		val systemLyricEnabled = if (cr != null) {
			runCatching {
				Settings.System.getInt(cr, "system_statusbar_lyric_enable", 0)
			}.getOrDefault(0) == 1
		} else {
			false
		}
		return systemLyricEnabled || isXiaomiHyperOs()
	}

	private fun readSystemProperty(key: String): String {
		return runCatching {
			val systemProperties = Class.forName("android.os.SystemProperties")
			val getMethod = systemProperties.getMethod("get", String::class.java, String::class.java)
			(getMethod.invoke(null, key, "") as? String)?.trim().orEmpty()
		}.getOrDefault("")
	}
}
