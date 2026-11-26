package com.exteragram.messenger.plugins.security

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import com.exteragram.messenger.plugins.PluginsController
import com.exteragram.messenger.plugins.ui.PluginsActivity
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.LocaleController
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.messenger.SharedConfig
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.Components.Bulletin
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.LaunchActivity
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

object PluginDenialNotice {

    /** UI hooks wired in Sub-Task 3C when PluginPermissionsActivity & string resources are added. */
    @JvmField
    @Volatile
    var openPermissionsScreen: ((BaseFragment, String) -> Unit)? = null

    @JvmField
    @Volatile
    var permissionTitleResolver: ((String) -> CharSequence)? = null

    @JvmField
    @Volatile
    var reloadPluginAction: ((String) -> Unit)? = null

    private val SHOWN = ConcurrentHashMap.newKeySet<String>()
    private val OVERLAY_SHOWN = ConcurrentHashMap.newKeySet<String>()
    private val PENDING = ConcurrentLinkedQueue<String>()
    private val UNCONSENTED = ConcurrentHashMap.newKeySet<String>()

    private val SHOW_UNCONSENTED = Runnable { showUnconsented() }

    private val AFTER_PASSCODE = object : NotificationCenter.NotificationCenterDelegate {
        override fun didReceivedNotification(id: Int, account: Int, vararg args: Any?) {
            NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.passcodeDismissed)
            scheduleUnconsented()
        }
    }

    private const val FLUSH_DELAY = 700L
    private const val UNCONSENTED_DELAY = 3000L
    private const val UNCONSENTED_NAMES = 3

    @JvmStatic
    fun note(pluginId: String?, permission: String?) {
        if (pluginId.isNullOrEmpty() || permission.isNullOrEmpty()) {
            return
        }
        if (PluginPermissions.UI == permission) {
            return
        }
        val mark = "$pluginId|$permission"
        if (!SHOWN.add(mark)) {
            return
        }
        AndroidUtilities.runOnUIThread {
            if (!show(pluginId, permission)) {
                PENDING.add(mark)
            }
        }
    }

    @JvmStatic
    fun noteOverlay(pluginId: String?) {
        if (pluginId.isNullOrEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return
        }
        AndroidUtilities.runOnUIThread { showOverlay(pluginId) }
    }

    private fun showOverlay(pluginId: String) {
        val fragment = LaunchActivity.getSafeLastFragment()
        val activity = fragment?.parentActivity ?: return
        if (Settings.canDrawOverlays(activity) || !OVERLAY_SHOWN.add(pluginId)) {
            return
        }
        val plugin = PluginsController.getInstance().plugins[pluginId]
        val name = plugin?.getDisplayName() ?: pluginId
        fragment.showDialog(
            AlertDialog.Builder(activity, fragment.resourceProvider)
                .setTitle(getStr("PluginOverlayTitle", "Overlay permission required"))
                .setMessage(
                    getStr(
                        "PluginOverlayText",
                        "Plugin \"%1\$s\" wants to display windows over other apps.",
                        name,
                    ),
                )
                .setPositiveButton(getStr("PluginOverlayOpen", "Open Settings")) { _, _ ->
                    try {
                        activity.startActivity(
                            Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + activity.packageName),
                            ),
                        )
                    } catch (e: Exception) {
                        FileLog.e(e)
                    }
                }
                .setNegativeButton(LocaleController.getString(R.string.Cancel), null)
                .create(),
        )
    }

    @JvmStatic
    fun noteUnconsented(pluginId: String?) {
        if (pluginId.isNullOrEmpty() || !UNCONSENTED.add(pluginId)) {
            return
        }
        scheduleUnconsented()
    }

    private fun scheduleUnconsented() {
        AndroidUtilities.cancelRunOnUIThread(SHOW_UNCONSENTED)
        AndroidUtilities.runOnUIThread(SHOW_UNCONSENTED, UNCONSENTED_DELAY)
    }

    private fun showUnconsented() {
        if (UNCONSENTED.isEmpty()) {
            return
        }
        val fragment = LaunchActivity.getSafeLastFragment()
        if (fragment == null || fragment.parentActivity == null) {
            return
        }
        if (SharedConfig.isWaitingForPasscodeEnter) {
            NotificationCenter.getGlobalInstance().addObserver(AFTER_PASSCODE, NotificationCenter.passcodeDismissed)
            return
        }
        val ids = ArrayList(UNCONSENTED)
        UNCONSENTED.removeAll(ids.toSet())
        val controller = PluginsController.getInstance()
        val present = ArrayList<String>()
        val names = ArrayList<String>()
        for (id in ids) {
            val plugin = controller.plugins[id] ?: continue
            present.add(id)
            if (names.size < UNCONSENTED_NAMES) {
                names.add(plugin.getDisplayName())
            }
        }
        if (present.isEmpty()) {
            return
        }
        var list: CharSequence = TextUtils.join(", ", names)
        if (present.size > names.size) {
            list = getStr(
                "PluginsUnconsentedMore",
                "%1\$s and %2\$d more",
                list,
                present.size - names.size,
            )
        }
        val single = if (present.size == 1) present[0] else null
        val title = if (single != null) {
            getStr("PluginUnconsentedTitle", "Plugin permissions not configured")
        } else {
            getStr("PluginsUnconsentedTitle", "Plugin permissions not configured")
        }
        BulletinFactory.of(fragment)
            .createSimpleBulletin(
                R.raw.info,
                title,
                list,
                getStr("PluginsUnconsentedAction", "Configure"),
            ) {
                if (single != null) {
                    presentPermissionsOrPlugins(fragment, single)
                } else {
                    fragment.presentFragment(PluginsActivity())
                }
            }
            .setDuration(Bulletin.DURATION_PROLONG)
            .show()
    }

    @JvmStatic
    fun flush() {
        if (UNCONSENTED.isNotEmpty()) {
            scheduleUnconsented()
        }
        if (PENDING.isEmpty()) {
            return
        }
        AndroidUtilities.runOnUIThread({
            val mark = PENDING.peek() ?: return@runOnUIThread
            val sep = mark.indexOf('|')
            if (sep <= 0 || sep == mark.length - 1) {
                PENDING.poll()
                return@runOnUIThread
            }
            if (show(mark.substring(0, sep), mark.substring(sep + 1))) {
                PENDING.poll()
            }
        }, FLUSH_DELAY)
    }

    private fun show(pluginId: String, permission: String): Boolean {
        val fragment = LaunchActivity.getSafeLastFragment()
        if (fragment == null || fragment.parentActivity == null) {
            return false
        }
        val plugin = PluginsController.getInstance().plugins[pluginId]
        val name = plugin?.getDisplayName() ?: pluginId
        val permTitle = permissionTitleResolver?.invoke(permission) ?: PluginPermissions.describe(permission)
        val text = getStr(
            "PluginDeniedNotice",
            "Plugin \"%1\$s\" was denied access to: %2\$s",
            name,
            permTitle,
        )
        val grantable = PluginPermissions.isKnown(permission)
        val actionLabel = if (grantable) {
            getStr("PluginDeniedGrant", "Grant")
        } else {
            getStr("PluginDeniedOpen", "Permissions")
        }
        BulletinFactory.of(fragment)
            .createSimpleBulletin(R.raw.error, text, actionLabel) {
                if (grantable) {
                    grant(fragment, pluginId, name, permission)
                } else {
                    presentPermissionsOrPlugins(fragment, pluginId)
                }
            }
            .show()
        return true
    }

    private fun grant(fragment: BaseFragment, pluginId: String, name: String, permission: String) {
        if (PluginTrustLevel.allows(pluginId, permission)) {
            applyGrant(fragment, pluginId, name, permission, PluginTrustLevel.getLevel(pluginId))
            return
        }
        val level = if (PluginPermissions.isDangerous(permission)) {
            PluginTrustLevel.TRUSTED
        } else {
            PluginTrustLevel.GATED
        }
        val activity = fragment.parentActivity
        if (level != PluginTrustLevel.TRUSTED || activity == null) {
            applyGrant(fragment, pluginId, name, permission, level)
            return
        }
        val permTitle = permissionTitleResolver?.invoke(permission) ?: PluginPermissions.describe(permission)
        AlertDialog.Builder(activity, fragment.resourceProvider)
            .setTitle(permTitle)
            .setMessage(
                getStr(
                    "PluginGrantTrustedConfirm",
                    "Granting this permission gives \"%1\$s\" Trusted access level (full control).",
                    name,
                ),
            )
            .setPositiveButton(getStr("PluginDeniedGrant", "Grant")) { _, _ ->
                applyGrant(fragment, pluginId, name, permission, level)
            }
            .setNegativeButton(LocaleController.getString(R.string.Cancel), null)
            .show()
    }

    private fun applyGrant(
        fragment: BaseFragment,
        pluginId: String,
        name: String,
        permission: String,
        level: Int,
    ) {
        if (PluginTrustLevel.getLevel(pluginId) < level) {
            PluginTrustLevel.setLevel(pluginId, level)
        }
        PluginPermissions.grant(pluginId, permission)
        BulletinFactory.of(fragment)
            .createSimpleBulletin(
                R.raw.contact_check,
                getStr("PluginGrantedRestart", "Granted to \"%1\$s\". Restart plugin to apply.", name),
                getStr("PluginGrantedRestartAction", "Restart"),
            ) {
                val reload = reloadPluginAction
                if (reload != null) {
                    reload.invoke(pluginId)
                } else {
                    val controller = PluginsController.getInstance()
                    controller.setPluginEnabled(pluginId, false) {
                        controller.setPluginEnabled(pluginId, true, null)
                    }
                }
            }
            .show()
    }

    private fun presentPermissionsOrPlugins(fragment: BaseFragment, pluginId: String) {
        val opener = openPermissionsScreen
        if (opener != null) {
            opener.invoke(fragment, pluginId)
        } else {
            fragment.presentFragment(PluginsActivity())
        }
    }

    private fun getStr(resName: String, fallback: String, vararg args: Any?): String {
        val ctx = ApplicationLoader.applicationContext
        val id = ctx?.resources?.getIdentifier(resName, "string", ctx.packageName) ?: 0
        val template = if (id != 0) LocaleController.getString(id) else fallback
        return if (args.isEmpty()) template else String.format(Locale.US, template, *args)
    }

    @JvmStatic
    fun reset(pluginId: String?) {
        if (pluginId.isNullOrEmpty()) {
            return
        }
        SHOWN.removeIf { it.startsWith("$pluginId|") }
        OVERLAY_SHOWN.remove(pluginId)
        PENDING.removeIf { it.startsWith("$pluginId|") }
    }
}
