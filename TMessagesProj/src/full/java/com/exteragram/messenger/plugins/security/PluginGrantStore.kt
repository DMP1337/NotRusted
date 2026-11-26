package com.exteragram.messenger.plugins.security

import android.content.Context
import android.content.SharedPreferences
import com.exteragram.messenger.plugins.PluginsConstants
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import java.io.File

object PluginGrantStore {

    const val PREFS_NAME = "rustgram_plugin_grants"
    private const val LEGACY_PREFS_NAME = "plugin_settings"
    private const val KEY_MIGRATED = "migrated"

    @Volatile
    private var preferences: SharedPreferences? = null

    @JvmStatic
    fun get(): SharedPreferences? {
        preferences?.let { return it }
        synchronized(this) {
            preferences?.let { return it }
            val context = ApplicationLoader.applicationContext ?: return null
            var store = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (!store.getBoolean(KEY_MIGRATED, false)) {
                val legacy = context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
                if (!migrate(legacy, store)) {
                    return legacy
                }
            }
            store = SignedGrantPreferences.wrap(store, ::isGrantKey)
            preferences = store
            return store
        }
    }

    @JvmStatic
    fun isStore(target: Any?): Boolean {
        if (target is String) {
            return PREFS_NAME == target
        }
        return target is File && "$PREFS_NAME.xml" == target.name
    }

    @JvmStatic
    fun warmUp() {
        val store = get()
        if (store != null) {
            SignedGrantPreferences.warmUp(store)
        }
    }

    @JvmStatic
    fun isOwnCall(): Boolean {
        val ownName = PluginGrantStore::class.java.name
        for (element in Thread.currentThread().stackTrace) {
            if (ownName == element.className) {
                return true
            }
        }
        return false
    }

    @JvmStatic
    fun isGrantKey(key: String): Boolean {
        return key.startsWith(PluginsConstants.KEY_PLUGIN_PERMS_PREFIX) ||
            key.startsWith(PluginsConstants.KEY_PLUGIN_LEVEL_PREFIX) ||
            PluginsConstants.KEY_UNSAFE_MODE == key
    }

    private fun migrate(from: SharedPreferences, to: SharedPreferences): Boolean {
        val moved = to.edit()
        val cleared = from.edit()
        var count = 0
        for ((key, value) in from.all) {
            if (!isGrantKey(key)) {
                continue
            }
            when (value) {
                is String -> moved.putString(key, value)
                is Int -> moved.putInt(key, value)
                is Boolean -> moved.putBoolean(key, value)
                else -> continue
            }
            cleared.remove(key)
            count++
        }
        if (!moved.putBoolean(KEY_MIGRATED, true).commit()) {
            FileLog.e("PluginGrantStore: migration failed, keeping grants in place")
            return false
        }
        cleared.commit()
        FileLog.d("PluginGrantStore: moved $count grant records")
        return true
    }
}
