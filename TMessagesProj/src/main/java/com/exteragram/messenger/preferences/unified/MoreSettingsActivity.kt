package com.exteragram.messenger.preferences.unified

import android.content.DialogInterface
import android.os.CountDownTimer
import android.view.View
import android.widget.TextView
import com.exteragram.messenger.backup.PreferencesUtils
import com.exteragram.messenger.debug.DebugActivity
import com.exteragram.messenger.export.ui.ExportActivity
import com.exteragram.messenger.preferences.BasePreferencesActivity
import com.exteragram.messenger.useGoogleAnalytics
import com.exteragram.messenger.useGoogleCrashlytics
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.BuildVars
import org.telegram.messenger.FileLog
import org.telegram.messenger.LocaleController
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.MessagesController
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.messenger.Utilities
import org.telegram.messenger.browser.Browser
import org.telegram.tgnet.TLRPC
import org.telegram.tgnet.tl.TL_account
import org.telegram.ui.AccountFrozenAlert
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.AudioRecorderSettingsActivity
import org.telegram.ui.Components.AlertsCreator
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import org.telegram.ui.HeaderSettingsActivity
import org.telegram.ui.ProfileActivity
import org.telegram.ui.RoundVideoSettingsActivity
import org.telegram.utils.settings.SharedSettings
import java.util.ArrayList
import java.util.Locale

class MoreSettingsActivity : BasePreferencesActivity() {

    enum class Item {
        EXPORT_SETTINGS,
        EXPORT_DATA,
        RESET_SETTINGS,
        ROUND_VIDEO,
        AUDIO_RECORDER,
        HEADER_SETTINGS,
        ASK_QUESTION,
        TELEGRAM_FAQ,
        TELEGRAM_FEATURES,
        PRIVACY_POLICY,
        CRASHLYTICS,
        ANALYTICS,
        DEBUG_SEND_LOGS,
        DEBUG_SEND_LAST_LOGS,
        DEBUG_CLEAR_LOGS,
        DEBUG_MENU,
        DELETE_ACCOUNT;

        val id: Int = ordinal + 1
    }

    private var deleteAccountTimer: CountDownTimer? = null

    override fun onFragmentDestroy() {
        deleteAccountTimer?.cancel()
        deleteAccountTimer = null
        super.onFragmentDestroy()
    }

    override fun getTitle(): String = getString(R.string.MoreSettingsTitle)

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(UItem.asHeader(getString(R.string.MoreBackupsAndResetHeader)))
        items.add(uButton(Item.EXPORT_SETTINGS, getString(R.string.ExportSettings), R.drawable.msg_settings, linkAlias = "exportSettings"))
        items.add(uButton(Item.EXPORT_DATA, getString(R.string.ExportData), R.drawable.msg_archive, linkAlias = "exportData"))
        items.add(uButton(Item.RESET_SETTINGS, getString(R.string.ResetSettings), R.drawable.msg_reset, showDivider = false, linkAlias = "resetSettings"))
        items.add(UItem.asShadow())

        if (SharedSettings.experimentalSettingsAllowed.get()) {
            items.add(UItem.asHeader(getString(R.string.SettingsExperimental)))
            items.add(uButton(Item.ROUND_VIDEO, getString(R.string.RoundVideoSettings), R.drawable.msg_bots, linkAlias = "roundVideoSettings"))
            items.add(uButton(Item.AUDIO_RECORDER, getString(R.string.AudioRecorderSettings), R.drawable.msg_bots, linkAlias = "audioRecorderSettings"))
            items.add(uButton(Item.HEADER_SETTINGS, getString(R.string.HeaderSettings), R.drawable.msg_bots, showDivider = false, linkAlias = "headerSettings"))
            items.add(UItem.asShadow())
        }

        items.add(UItem.asHeader(getString(R.string.SettingsHelp)))
        items.add(uButton(Item.ASK_QUESTION, getString(R.string.AskAQuestion), R.drawable.msg_help, linkAlias = "askQuestion"))
        items.add(uButton(Item.TELEGRAM_FAQ, getString(R.string.TelegramFAQ), R.drawable.msg_info, linkAlias = "telegramFaq"))
        items.add(uButton(Item.TELEGRAM_FEATURES, getString(R.string.TelegramFeatures), R.drawable.msg_fave, linkAlias = "telegramFeatures"))
        items.add(uButton(Item.PRIVACY_POLICY, getString(R.string.PrivacyPolicy), R.drawable.msg_policy, showDivider = false, linkAlias = "privacyPolicy"))
        items.add(UItem.asShadow())

        items.add(UItem.asHeader(getString(R.string.MoreDebugAndTelemetryHeader)))
        items.add(uCheck(Item.CRASHLYTICS, "Crashlytics", useGoogleCrashlytics, icon = R.drawable.msg_report, linkAlias = "crashlytics"))
        items.add(uCheck(Item.ANALYTICS, "Analytics", useGoogleAnalytics, icon = R.drawable.msg_data, linkAlias = "analytics"))
        if (BuildVars.LOGS_ENABLED || BuildVars.DEBUG_PRIVATE_VERSION) {
            items.add(uButton(Item.DEBUG_SEND_LOGS, getString(R.string.DebugSendLogs), R.drawable.msg_report, linkAlias = "debugSendLogs"))
            items.add(uButton(Item.DEBUG_SEND_LAST_LOGS, getString(R.string.DebugSendLastLogs), R.drawable.msg_report, linkAlias = "debugSendLastLogs"))
            items.add(uButton(Item.DEBUG_CLEAR_LOGS, getString(R.string.DebugClearLogs), R.drawable.msg_delete, value = FileLog.getLogDirSize(), linkAlias = "debugClearLogs"))
        }
        items.add(uButton(Item.DEBUG_MENU, getString(R.string.MoreDebugMenu), R.drawable.msg_settings, showDivider = false, linkAlias = "debugMenu"))
        items.add(UItem.asShadow(getString(R.string.AnalyticsInfo)))

        items.add(UItem.asHeader(getString(R.string.MoreDangerZoneHeader)))
        items.add(uButton(Item.DELETE_ACCOUNT, getString(R.string.DeleteAccount), R.drawable.msg_clearcache, red = true, showDivider = false, linkAlias = "deleteAccount"))
        items.add(UItem.asShadow())
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id <= 0 || item.id > Item.entries.size) return
        when (Item.entries[item.id - 1]) {
            Item.EXPORT_SETTINGS -> PreferencesUtils.getInstance().exportSettings(this)
            Item.EXPORT_DATA -> ExportActivity.open(this)
            Item.RESET_SETTINGS -> handleResetSettingsClick()
            Item.ROUND_VIDEO -> presentFragment(RoundVideoSettingsActivity())
            Item.AUDIO_RECORDER -> presentFragment(AudioRecorderSettingsActivity())
            Item.HEADER_SETTINGS -> presentFragment(HeaderSettingsActivity())
            Item.ASK_QUESTION -> showDialog(AlertsCreator.createSupportAlert(this, resourceProvider))
            Item.TELEGRAM_FAQ -> Browser.openUrl(parentActivity, getString(R.string.TelegramFaqUrl))
            Item.TELEGRAM_FEATURES -> {
                if (MessagesController.getInstance(currentAccount).isFrozen) {
                    AccountFrozenAlert.show(currentAccount)
                } else {
                    Browser.openUrl(context, getString(R.string.TelegramFeaturesUrl))
                }
            }
            Item.PRIVACY_POLICY -> Browser.openUrl(parentActivity, getString(R.string.PrivacyPolicyUrl))
            Item.CRASHLYTICS -> {
                toggleBooleanSettingAndRefresh(item) { useGoogleCrashlytics = it }
                ApplicationLoader.getFirebaseCrashlytics()?.isCrashlyticsCollectionEnabled = useGoogleCrashlytics
            }
            Item.ANALYTICS -> {
                toggleBooleanSettingAndRefresh(item) { useGoogleAnalytics = it }
                ApplicationLoader.getFirebaseAnalytics()?.let {
                    it.setAnalyticsCollectionEnabled(useGoogleAnalytics)
                    if (!useGoogleAnalytics) it.resetAnalyticsData()
                }
            }
            Item.DEBUG_SEND_LOGS -> ProfileActivity.sendLogs(parentActivity, false)
            Item.DEBUG_SEND_LAST_LOGS -> ProfileActivity.sendLogs(parentActivity, true)
            Item.DEBUG_CLEAR_LOGS -> {
                FileLog.cleanupLogs()
                listView.adapter?.update(true)
            }
            Item.DEBUG_MENU -> presentFragment(DebugActivity())
            Item.DELETE_ACCOUNT -> handleDeleteAccountClick()
        }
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
                BulletinFactory.of(this@MoreSettingsActivity)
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
                    }) { response, error ->
                        AndroidUtilities.runOnUIThread {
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
                        }
                    }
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

                deleteAccountTimer?.cancel()
                deleteAccountTimer = object : CountDownTimer(30000, 100) {
                    override fun onTick(millisUntilFinished: Long) {
                        button.text = String.format(Locale.getDefault(), "%s • %d", buttonText, millisUntilFinished / 1000 + 1)
                    }

                    override fun onFinish() {
                        button.text = buttonText
                        button.isEnabled = true
                        deleteAccountTimer = null
                    }
                }.start()
            }
        }.also { dialog ->
            showDialog(dialog) {
                deleteAccountTimer?.cancel()
                deleteAccountTimer = null
            }
        }
    }
}
