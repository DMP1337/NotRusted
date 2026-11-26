/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

*/

package com.exteragram.messenger.preferences

import android.content.DialogInterface
import android.os.CountDownTimer
import android.view.View
import android.widget.TextView
import com.exteragram.messenger.*
import com.exteragram.messenger.backup.PreferencesUtils
import com.exteragram.messenger.export.ui.ExportActivity
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.LocaleController
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.messenger.Utilities
import org.telegram.tgnet.TLRPC
import org.telegram.tgnet.tl.TL_account
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import java.util.ArrayList
import java.util.Locale

class OtherPreferencesActivity : BasePreferencesActivity() {

    companion object {
        fun getDonates(): List<Donate> = emptyList()
    }

    enum class OtherItem {
        CRASHLYTICS,
        ANALYTICS,
        EXPORT_SETTINGS,
        EXPORT_DATA,
        RESET_SETTINGS,
        DELETE_ACCOUNT;

        val id: Int = ordinal + 1
    }

    data class Donate(val name: String, val details: String)

    override fun getTitle(): String = getString(R.string.LocalOther)

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(UItem.asHeader("Google"))
        items.add(uCheck(OtherItem.CRASHLYTICS, "Crashlytics", useGoogleCrashlytics, icon = R.drawable.msg_report, linkAlias = "crashlytics"))
        items.add(uCheck(OtherItem.ANALYTICS, "Analytics", useGoogleAnalytics, icon = R.drawable.msg_data, linkAlias = "analytics"))
        items.add(UItem.asShadow(getString(R.string.AnalyticsInfo)))

        items.add(uButton(OtherItem.EXPORT_DATA, getString(R.string.ExportData), R.drawable.msg_archive, linkAlias = "exportData"))
        items.add(uButton(OtherItem.EXPORT_SETTINGS, getString(R.string.ExportSettings), R.drawable.msg_settings, linkAlias = "exportSettings"))
        items.add(uButton(OtherItem.RESET_SETTINGS, getString(R.string.ResetSettings), R.drawable.msg_reset, linkAlias = "resetSettings"))
        items.add(uButton(OtherItem.DELETE_ACCOUNT, getString(R.string.DeleteAccount), R.drawable.msg_clearcache, red = true, linkAlias = "deleteAccount"))
        items.add(UItem.asShadow())
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        val id = item.id
        if (id <= 0 || id > OtherItem.entries.size) return
        val clickedItem = OtherItem.entries[id - 1]
        when (clickedItem) {
            OtherItem.CRASHLYTICS -> {
                toggleBooleanSettingAndRefresh(item) { useGoogleCrashlytics = it }
                handleCrashlyticsClick()
            }
            OtherItem.ANALYTICS -> {
                toggleBooleanSettingAndRefresh(item) { useGoogleAnalytics = it }
                handleAnalyticsClick()
            }
            OtherItem.RESET_SETTINGS -> handleResetSettingsClick()
            OtherItem.DELETE_ACCOUNT -> handleDeleteAccountClick()
            OtherItem.EXPORT_SETTINGS -> PreferencesUtils.getInstance().exportSettings(this)
            OtherItem.EXPORT_DATA -> ExportActivity.open(this)
        }
    }

    private fun handleCrashlyticsClick() =
        ApplicationLoader.getFirebaseCrashlytics()?.isCrashlyticsCollectionEnabled = useGoogleCrashlytics

    private fun handleAnalyticsClick() = ApplicationLoader.getFirebaseAnalytics()?.let {
        it.setAnalyticsCollectionEnabled(useGoogleAnalytics)
        if (!useGoogleAnalytics) it.resetAnalyticsData()
    }

    private fun handleResetSettingsClick() {
        val dialog = AlertDialog.Builder(parentActivity).apply {
            setMessage(AndroidUtilities.replaceTags(getString(R.string.ResetPreferencesInfo)))
            setTitle(getString(R.string.ResetSettings))
            setNegativeButton(getString(R.string.Cancel), null)
            setPositiveButton(getString(R.string.Reset)) { _, _ ->
                PreferencesUtils.clearPreferences()
                parentLayout.rebuildFragments(0)
                notificationCenter.postNotificationName(NotificationCenter.mainUserInfoChanged)
                notificationCenter.postNotificationName(NotificationCenter.dialogFiltersUpdated)
                LocaleController.getInstance().recreateFormatters()
                Theme.reloadAllResources(parentActivity)
                BulletinFactory.of(this@OtherPreferencesActivity)
                    .createErrorBulletin(getString(R.string.ResetPreferences), resourceProvider).show()
            }
        }.create()
        showDialog(dialog)
        (dialog.getButton(DialogInterface.BUTTON_POSITIVE) as? TextView)
            ?.setTextColor(Theme.getColor(Theme.key_text_RedBold))
    }

    private fun handleDeleteAccountClick() {
        val builder = AlertDialog.Builder(parentActivity).apply {
            setMessage(getString(R.string.TosDeclineDeleteAccount))
            setTitle(getString(R.string.DeleteAccount))
            setPositiveButton(getString(R.string.Deactivate)) { _, _ ->
                val progressDialog = AlertDialog(parentActivity, AlertDialog.ALERT_TYPE_SPINNER).apply {
                    setCanCancel(false)
                    show()
                }

                Utilities.globalQueue.postRunnable({
                    connectionsManager.sendRequest(TL_account.deleteAccount().apply {
                        reason = "ЭКСТЕРАГРАМ"
                    }) { response, error -> AndroidUtilities.runOnUIThread {
                        try {
                            progressDialog.dismiss()
                        } catch (e: Exception) {
                            FileLog.e(e)
                        }

                        if (response is TLRPC.TL_boolTrue) {
                            messagesController.performLogout(0)
                            return@runOnUIThread
                        }

                        if (error == null || error.code != -1000) {
                            val errorText = getString(R.string.ErrorOccurred) + error?.text?.let { "\n$it" }.orEmpty()
                            AlertDialog.Builder(parentActivity).apply {
                                setTitle(getString(R.string.AppName))
                                setMessage(errorText)
                                setPositiveButton(getString(R.string.OK), null)
                                show()
                            }
                        }
                    }}
                }, 500)
            }
            setNegativeButton(getString(R.string.Cancel), null)
        }

        builder.create().apply {
            setOnShowListener {
                val button = this.getButton(AlertDialog.BUTTON_POSITIVE) as? TextView ?: return@setOnShowListener
                button.setTextColor(Theme.getColor(Theme.key_text_RedBold))
                button.isEnabled = false
                val buttonText = button.text

                object : CountDownTimer(30000, 100) {
                    override fun onTick(millisUntilFinished: Long) {
                        button.text = String.format(Locale.getDefault(), "%s • %d", buttonText, millisUntilFinished / 1000 + 1)
                    }

                    override fun onFinish() {
                        button.text = buttonText
                        button.isEnabled = true
                    }
                }.start()
            }
        }.also { showDialog(it) }
    }
}