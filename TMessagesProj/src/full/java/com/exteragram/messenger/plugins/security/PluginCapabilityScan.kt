package com.exteragram.messenger.plugins.security

import android.text.TextUtils
import com.exteragram.messenger.nativecore.NotRustedNative
import com.exteragram.messenger.plugins.Plugin
import com.exteragram.messenger.plugins.PluginsController
import org.json.JSONArray
import org.json.JSONObject
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.FileLog
import org.telegram.messenger.Utilities
import java.io.File

object PluginCapabilityScan {

    private const val PREFIX = "plugin_scan_"
    const val KEY_OBFUSCATION = "obfuscation"
    const val KEY_DEX = "dex"

    /** Hook registered by PythonPluginsEngine to run static capability_scan.scan_json. */
    @JvmField
    @Volatile
    var capabilityScanner: ((String) -> String?)? = null

    class DexInfo {
        @JvmField
        var size: Long = 0

        @JvmField
        var loaded: Boolean = false

        @JvmField
        val classes: MutableList<String> = ArrayList()

        @JvmField
        var moreClasses: Int = 0
    }

    @JvmStatic
    fun scan(file: File?): Map<String, List<String>> {
        val result = LinkedHashMap<String, List<String>>()
        if (file == null) {
            return result
        }
        return try {
            val pyJson = capabilityScanner?.invoke(file.absolutePath)
            val json = if (!TextUtils.isEmpty(pyJson)) pyJson else NotRustedNative.scanPluginFile(file.absolutePath)
            parse(json)
        } catch (t: Throwable) {
            FileLog.e("PluginCapabilityScan: scan failed", t)
            result
        }
    }

    private fun parse(json: String?): Map<String, List<String>> {
        val result = LinkedHashMap<String, List<String>>()
        if (TextUtils.isEmpty(json)) {
            return result
        }
        try {
            val parsed = JSONObject(json!!)
            val keys = parsed.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (!PluginPermissions.isKnown(key) && KEY_OBFUSCATION != key && KEY_DEX != key) {
                    continue
                }
                val array = parsed.optJSONArray(key)
                val evidence = ArrayList<String>()
                if (array != null) {
                    for (i in 0 until array.length()) {
                        if (array.isNull(i)) {
                            continue
                        }
                        val item = array.optString(i, "")
                        if (item.isNotEmpty() && !evidence.contains(item)) {
                            evidence.add(item)
                        }
                    }
                }
                result[key] = evidence
            }
        } catch (t: Throwable) {
            FileLog.e("PluginCapabilityScan: bad json", t)
        }
        return result
    }

    @JvmStatic
    fun store(pluginId: String?, capabilities: Map<String, List<String>>?) {
        if (pluginId.isNullOrEmpty() || capabilities == null) {
            return
        }
        val prefs = PluginsController.getInstance().preferences ?: return
        try {
            val obj = JSONObject()
            for ((key, value) in capabilities) {
                obj.put(key, JSONArray(value))
            }
            prefs.edit().putString(PREFIX + pluginId, obj.toString()).apply()
        } catch (t: Throwable) {
            FileLog.e("PluginCapabilityScan: store failed", t)
        }
    }

    @JvmStatic
    fun load(pluginId: String?): Map<String, List<String>> {
        if (pluginId.isNullOrEmpty()) {
            return LinkedHashMap()
        }
        val prefs = PluginsController.getInstance().preferences ?: return LinkedHashMap()
        return parse(prefs.getString(PREFIX + pluginId, null))
    }

    @JvmStatic
    fun ensureScanned(plugin: Plugin?, onReady: Runnable?) {
        if (plugin == null) {
            return
        }
        val id = plugin.getId()
        if (id.isEmpty()) {
            return
        }
        val prefs = PluginsController.getInstance().preferences
        if (prefs != null && prefs.contains(PREFIX + id)) {
            return
        }
        Utilities.globalQueue.postRunnable {
            val path = PluginsController.getInstance().getPluginPath(id)
            if (path.isNullOrEmpty()) {
                return@postRunnable
            }
            val file = File(path)
            val capabilities = scan(file)
            store(id, capabilities)
            if (capabilities.isNotEmpty() && onReady != null) {
                AndroidUtilities.runOnUIThread(onReady)
            }
        }
    }

    @JvmStatic
    fun obfuscationEvidence(capabilities: Map<String, List<String>>?): List<String> =
        evidenceOf(capabilities, KEY_OBFUSCATION)

    @JvmStatic
    fun isObfuscated(capabilities: Map<String, List<String>>?): Boolean =
        obfuscationEvidence(capabilities).isNotEmpty()

    @JvmStatic
    fun dexInfo(capabilities: Map<String, List<String>>?): DexInfo? {
        val items = evidenceOf(capabilities, KEY_DEX)
        if (items.isEmpty()) {
            return null
        }
        val info = DexInfo()
        for (item in items) {
            val colon = item.indexOf(':')
            if (colon <= 0) {
                continue
            }
            val key = item.substring(0, colon)
            val value = item.substring(colon + 1)
            try {
                when (key) {
                    "size" -> info.size = value.toLong()
                    "loaded" -> info.loaded = "yes" == value
                    "class" -> info.classes.add(value)
                    "more" -> info.moreClasses = value.toInt()
                }
            } catch (_: NumberFormatException) {
            }
        }
        return info
    }

    @JvmStatic
    fun evidenceOf(capabilities: Map<String, List<String>>?, permission: String?): List<String> {
        if (capabilities == null || permission == null) {
            return ArrayList()
        }
        return capabilities[permission] ?: ArrayList()
    }

    @JvmStatic
    fun clear(pluginId: String?) {
        if (pluginId.isNullOrEmpty()) {
            return
        }
        val prefs = PluginsController.getInstance().preferences
        prefs?.edit()?.remove(PREFIX + pluginId)?.apply()
    }

    @JvmStatic
    fun ordered(capabilities: Map<String, List<String>>?): List<String> {
        val out = ArrayList<String>()
        if (capabilities == null) {
            return out
        }
        for (permission in PluginPermissions.REQUESTABLE) {
            if (capabilities.containsKey(permission)) {
                out.add(permission)
            }
        }
        return out
    }
}
