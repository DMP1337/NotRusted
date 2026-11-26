package com.exteragram.messenger.shortcuts

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.edit
import com.exteragram.messenger.editor
import com.exteragram.messenger.plugins.PluginsController
import com.exteragram.messenger.pluginsSafeMode
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.LocaleController
import org.telegram.messenger.R

class QuickToggleActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val action = intent?.action
        var message: CharSequence? = null
        try {
            ApplicationLoader.postInitApplication()
            if (ACTION_SAFE_MODE == action) {
                message = toggleSafeMode()
            }
        } catch (e: Throwable) {
            FileLog.e(e)
        }
        if (message != null) {
            Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    private fun toggleSafeMode(): CharSequence {
        if (!PluginsController.isPluginEngineSupported()) {
            return LocaleController.getString(R.string.PluginsNotSupported).replace("**", "")
        }
        val enabled = !pluginsSafeMode
        pluginsSafeMode = enabled
        editor.putBoolean("pluginsSafeMode", enabled).apply()
        val controller = PluginsController.getInstance()
        controller.preferences.edit {
            if (enabled) {
                putString("crashed_plugin_id", "manual!")
            } else {
                remove("crashed_plugin_id")
            }
        }
        controller.restart(enabled)
        return LocaleController.getString(
            if (enabled) R.string.PluginsSafeModeEnabledNow else R.string.PluginsSafeModeDisabledNow,
        )
    }

    companion object {
        const val ACTION_SAFE_MODE = "com.rustgram.app.action.TOGGLE_SAFE_MODE"
    }
}
