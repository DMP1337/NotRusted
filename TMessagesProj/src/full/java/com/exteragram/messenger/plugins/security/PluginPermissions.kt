package com.exteragram.messenger.plugins.security

import android.content.SharedPreferences
import com.exteragram.messenger.plugins.Plugin
import com.exteragram.messenger.plugins.PluginsConstants
import com.exteragram.messenger.plugins.PluginsController
import org.telegram.messenger.FileLog
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

object PluginPermissions {

    const val UI = "ui"
    const val MESSAGES_READ = "messages.read"
    const val MESSAGES_SEND = "messages.send"
    const val NETWORK = "network"
    const val FILES = "files"
    const val INTENTS = "intents"
    const val SETTINGS = "settings"
    const val HOOKS = "hooks"
    const val NATIVE = "native"

    @JvmField
    val ALL: List<String> = Collections.unmodifiableList(
        listOf(
            UI,
            MESSAGES_READ,
            MESSAGES_SEND,
            NETWORK,
            FILES,
            INTENTS,
            SETTINGS,
            HOOKS,
            NATIVE,
        ),
    )

    @JvmField
    val REQUESTABLE: List<String> = Collections.unmodifiableList(ALL.subList(1, ALL.size))

    private val KNOWN: Set<String> = Collections.unmodifiableSet(LinkedHashSet(ALL))

    private val LOGGED_DENIALS = ConcurrentHashMap.newKeySet<String>()
    private val LOGGED_LEGACY = ConcurrentHashMap.newKeySet<String>()

    private class CachedEffective(
        val perms: Set<String>,
        val plugin: Plugin?,
        val generation: Int,
    ) {
        private val declared: List<String>? = plugin?.getPermissions()
        private val declaredFlag: Boolean = plugin?.isPermissionsDeclared() == true

        fun valid(current: Plugin?, currentGeneration: Int): Boolean {
            return generation == currentGeneration &&
                plugin === current &&
                (current == null || (declared === current.getPermissions() && declaredFlag == current.isPermissionsDeclared()))
        }
    }

    private val EFFECTIVE = ConcurrentHashMap<String, CachedEffective>()

    @Volatile
    private var cacheGeneration = 0

    @JvmStatic
    fun isKnown(perm: String?): Boolean = perm != null && KNOWN.contains(perm)

    @JvmStatic
    fun isDangerous(perm: String?): Boolean = HOOKS == perm || NATIVE == perm

    @JvmStatic
    fun describe(perm: String?): String = when (perm) {
        null -> "unknown"
        UI -> "user interface"
        MESSAGES_READ -> "read messages and updates"
        MESSAGES_SEND -> "send, edit and delete messages"
        NETWORK -> "network access"
        FILES -> "files outside its own directory"
        INTENTS -> "intercept links and intents"
        SETTINGS -> "app settings"
        HOOKS -> "Java hooks (full control)"
        NATIVE -> "load native libraries (full control)"
        else -> perm
    }

    @JvmStatic
    fun sanitize(perms: Collection<String>?): MutableList<String> {
        val out = ArrayList<String>()
        if (perms == null) {
            return out
        }
        for (key in ALL) {
            if (perms.contains(key)) {
                out.add(key)
            }
        }
        return out
    }

    @JvmStatic
    fun prefsKey(pluginId: String): String = PluginsConstants.KEY_PLUGIN_PERMS_PREFIX + pluginId

    private fun prefs(): SharedPreferences? = PluginGrantStore.get()

    @JvmStatic
    fun hasRecord(pluginId: String?): Boolean {
        val p = prefs()
        return p != null && pluginId != null && p.contains(prefsKey(pluginId))
    }

    @JvmStatic
    fun getStored(pluginId: String?): MutableList<String>? {
        val p = prefs()
        if (p == null || pluginId == null) {
            return null
        }
        val raw = p.getString(prefsKey(pluginId), null) ?: return null
        val out = ArrayList<String>()
        for (part in raw.split(',')) {
            val key = part.trim()
            if (key.isNotEmpty() && isKnown(key) && !out.contains(key)) {
                out.add(key)
            }
        }
        return out
    }

    @JvmStatic
    fun setGranted(pluginId: String?, perms: Collection<String>?) {
        if (PluginSecurityGateHook.refuseFromPlugin("setGranted", false)) {
            return
        }
        val p = prefs()
        if (p == null || pluginId == null) {
            return
        }
        val clean = sanitize(perms)
        clean.remove(UI)
        p.edit().putString(prefsKey(pluginId), clean.joinToString(",")).apply()
        invalidateCache()
        LOGGED_DENIALS.removeIf { it.startsWith("$pluginId|") }
        LOGGED_LEGACY.remove(pluginId)
        PluginDenialNotice.reset(pluginId)
    }

    @JvmStatic
    fun grant(pluginId: String?, perm: String?) {
        if (pluginId == null || !isKnown(perm)) {
            return
        }
        val current = LinkedHashSet(getEffective(pluginId))
        current.add(perm!!)
        setGranted(pluginId, current)
        PluginDenialNotice.reset(pluginId)
    }

    @JvmStatic
    fun revoke(pluginId: String?, perm: String?) {
        if (pluginId == null || UI == perm) {
            return
        }
        val current = LinkedHashSet(getEffective(pluginId))
        current.remove(perm)
        setGranted(pluginId, current)
        PluginDenialNotice.reset(pluginId)
    }

    @JvmStatic
    fun clear(pluginId: String?) {
        if (PluginSecurityGateHook.refuseFromPlugin("clearGrants", true)) {
            return
        }
        val p = prefs()
        if (p == null || pluginId == null) {
            return
        }
        p.edit().remove(prefsKey(pluginId)).apply()
        invalidateCache()
        LOGGED_DENIALS.removeIf { it.startsWith("$pluginId|") }
        LOGGED_LEGACY.remove(pluginId)
        PluginDenialNotice.reset(pluginId)
    }

    @JvmStatic
    fun getEffective(pluginId: String?): MutableList<String> {
        val raw = getEffectiveRaw(pluginId)
        val level = PluginTrustLevel.getLevel(pluginId)
        if (level == PluginTrustLevel.ISOLATED) {
            return ArrayList(listOf(UI))
        }
        if (level != PluginTrustLevel.TRUSTED) {
            raw.remove(HOOKS)
            raw.remove(NATIVE)
        }
        return raw
    }

    @JvmStatic
    fun getEffectiveRaw(pluginId: String?): MutableList<String> {
        val stored = getStored(pluginId)
        if (stored != null) {
            if (!stored.contains(UI)) {
                stored.add(0, UI)
            }
            return stored
        }
        if (pluginId != null && LOGGED_LEGACY.add(pluginId)) {
            FileLog.w("PluginPermissions: no consent record for $pluginId, granting nothing but ui")
        }
        return ArrayList(listOf(UI))
    }

    @JvmStatic
    fun getRequested(plugin: Plugin?): MutableList<String> {
        val out = if (plugin == null) ArrayList() else sanitize(plugin.getPermissions())
        out.remove(UI)
        return out
    }

    @JvmStatic
    fun has(pluginId: String?, perm: String?): Boolean {
        if (UI == perm) {
            return true
        }
        if (isUnsafeMode()) {
            return true
        }
        if (pluginId == null || !isKnown(perm)) {
            return false
        }
        return effectiveCached(pluginId).contains(perm)
    }

    @JvmStatic
    fun invalidateCache() {
        cacheGeneration++
        EFFECTIVE.clear()
    }

    private fun effectiveCached(pluginId: String): Set<String> {
        val generation = cacheGeneration
        val plugin = runCatching { PluginsController.getInstance().plugins[pluginId] }.getOrNull()
        val cached = EFFECTIVE[pluginId]
        if (cached != null && cached.valid(plugin, generation)) {
            return cached.perms
        }
        val perms = Collections.unmodifiableSet(HashSet(getEffective(pluginId)))
        EFFECTIVE[pluginId] = CachedEffective(perms, plugin, generation)
        return perms
    }

    @JvmStatic
    fun isUnsafeMode(): Boolean {
        return try {
            PluginGrantStore.get()?.getBoolean(PluginsConstants.KEY_UNSAFE_MODE, false) == true
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun setUnsafeMode(enabled: Boolean) {
        if (PluginSecurityGateHook.refuseFromPlugin("setUnsafeMode", false)) {
            return
        }
        val p = prefs() ?: return
        p.edit().putBoolean(PluginsConstants.KEY_UNSAFE_MODE, enabled).apply()
        invalidateCache()
    }

    @JvmStatic
    fun check(pluginId: String?, perm: String?): Boolean {
        if (has(pluginId, perm)) {
            return true
        }
        val mark = "$pluginId|$perm"
        if (LOGGED_DENIALS.add(mark)) {
            FileLog.w(
                "PluginPermissions: denied '$perm' (${describe(perm)}) to plugin $pluginId — not granted",
            )
        }
        PluginDenialNotice.note(pluginId, perm)
        return false
    }

    @JvmStatic
    fun check(pluginId: String?, perm: String?, what: String?): Boolean {
        if (has(pluginId, perm)) {
            return true
        }
        val mark = "$pluginId|$perm|$what"
        if (LOGGED_DENIALS.add(mark)) {
            FileLog.w(
                "PluginPermissions: denied $what to plugin $pluginId — missing '$perm' (${describe(perm)})",
            )
        }
        PluginDenialNotice.note(pluginId, perm)
        return false
    }
}
