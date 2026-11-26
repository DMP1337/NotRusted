package com.exteragram.messenger.plugins.security

import android.content.SharedPreferences
import com.exteragram.messenger.plugins.PluginsConstants
import org.telegram.messenger.FileLog

object PluginTrustLevel {

    const val ISOLATED = 0
    const val GATED = 1
    const val TRUSTED = 2
    const val DEFAULT = ISOLATED

    @JvmStatic
    fun prefsKey(pluginId: String): String = PluginsConstants.KEY_PLUGIN_LEVEL_PREFIX + pluginId

    private fun prefs(): SharedPreferences? = PluginGrantStore.get()

    /**
     * Returns the trust level for [pluginId]. If no record exists yet (e.g. plugin
     * installed before trust levels existed), infers it from raw effective grants
     * and persists it.
     */
    @JvmStatic
    fun getLevel(pluginId: String?): Int {
        val p = prefs()
        if (p == null || pluginId == null) {
            return DEFAULT
        }
        val key = prefsKey(pluginId)
        if (p.contains(key)) {
            return clamp(p.getInt(key, DEFAULT))
        }
        val migrated = migrate(pluginId)
        p.edit().putInt(key, migrated).apply()
        return migrated
    }

    private fun migrate(pluginId: String): Int {
        val effective = PluginPermissions.getEffectiveRaw(pluginId)
        if (effective.contains(PluginPermissions.HOOKS) || effective.contains(PluginPermissions.NATIVE)) {
            return TRUSTED
        }
        for (perm in effective) {
            if (PluginPermissions.UI != perm) {
                return GATED
            }
        }
        return ISOLATED
    }

    /**
     * Updates the trust level and immediately strips any incompatible grants so
     * the stored state matches what the user sees and what the plugin gets.
     */
    @JvmStatic
    fun setLevel(pluginId: String?, level: Int) {
        if (PluginSecurityGateHook.refuseFromPlugin("setLevel", false)) {
            return
        }
        val p = prefs()
        if (p == null || pluginId == null) {
            return
        }
        val value = clamp(level)
        p.edit().putInt(prefsKey(pluginId), value).apply()
        PluginPermissions.invalidateCache()
        if (value == ISOLATED) {
            PluginPermissions.setGranted(pluginId, emptyList())
        } else if (value == GATED) {
            PluginPermissions.revoke(pluginId, PluginPermissions.HOOKS)
            PluginPermissions.revoke(pluginId, PluginPermissions.NATIVE)
        }
        FileLog.d("PluginTrustLevel: $pluginId -> ${name(value)}")
    }

    @JvmStatic
    fun allows(level: Int, perm: String?): Boolean {
        if (PluginPermissions.UI == perm) {
            return true
        }
        if (PluginPermissions.isUnsafeMode()) {
            return true
        }
        if (level == ISOLATED) {
            return false
        }
        return level == TRUSTED || !PluginPermissions.isDangerous(perm)
    }

    @JvmStatic
    fun allows(pluginId: String?, perm: String?): Boolean = allows(getLevel(pluginId), perm)

    @JvmStatic
    fun clear(pluginId: String?) {
        if (PluginSecurityGateHook.refuseFromPlugin("clearLevel", true)) {
            return
        }
        val p = prefs()
        if (p != null && pluginId != null) {
            p.edit().remove(prefsKey(pluginId)).apply()
            PluginPermissions.invalidateCache()
        }
    }

    private fun clamp(level: Int): Int = when {
        level < ISOLATED -> ISOLATED
        level > TRUSTED -> TRUSTED
        else -> level
    }

    private fun name(level: Int): String = when (level) {
        ISOLATED -> "isolated"
        GATED -> "gated"
        TRUSTED -> "trusted"
        else -> level.toString()
    }
}
