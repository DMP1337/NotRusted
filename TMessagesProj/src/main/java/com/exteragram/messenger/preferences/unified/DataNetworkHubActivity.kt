package com.exteragram.messenger.preferences.unified

import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.widget.LinearLayout
import com.exteragram.messenger.customSavePath
import com.exteragram.messenger.downloadSpeedBoost
import com.exteragram.messenger.preferences.BasePreferencesActivity
import com.exteragram.messenger.proxy.TgWsProxyBridge
import com.exteragram.messenger.proxy.TgWsProxyConfig
import com.exteragram.messenger.proxy.TgWsProxySettingsActivity
import com.exteragram.messenger.uploadSpeedBoost
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.LocaleController
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.messenger.SharedConfig
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import org.telegram.ui.DataSettingsActivity
import org.telegram.ui.ProxyListActivity
import java.util.ArrayList
import java.util.regex.Pattern

class DataNetworkHubActivity : BasePreferencesActivity(), NotificationCenter.NotificationCenterDelegate, TgWsProxyBridge.StateListener {

    companion object {
        private val SAVE_PATH_PATTERN = Pattern.compile("^(?!\\.{1,2}$)[A-Za-z0-9._ -]{1,255}$")
    }

    enum class Item {
        PROXY_LIST,
        TG_WS_PROXY,
        DATA_SETTINGS,
        DOWNLOAD_SPEED_BOOST,
        UPLOAD_SPEED_BOOST,
        CUSTOM_SAVE_PATH;

        val id: Int = ordinal + 1
    }

    override fun onFragmentCreate(): Boolean {
        NotificationCenter.getGlobalInstance().addWeakObserver(this, NotificationCenter.proxySettingsChanged)
        NotificationCenter.getGlobalInstance().addWeakObserver(this, NotificationCenter.proxyChangedByRotation)
        TgWsProxyBridge.addListener(this)
        return super.onFragmentCreate()
    }

    override fun onFragmentDestroy() {
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.proxySettingsChanged)
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.proxyChangedByRotation)
        TgWsProxyBridge.removeListener(this)
        super.onFragmentDestroy()
    }

    override fun onStateChanged(state: TgWsProxyBridge.State, boundPort: Int, secretWithPrefix: String) {
        AndroidUtilities.runOnUIThread {
            if (fragmentView != null) {
                listView.adapter?.update(true)
            }
        }
    }

    override fun didReceivedNotification(id: Int, account: Int, vararg args: Any?) {
        if (id == NotificationCenter.proxySettingsChanged || id == NotificationCenter.proxyChangedByRotation) {
            if (fragmentView != null) {
                listView.adapter?.update(true)
            }
        }
    }

    override fun getTitle(): String = getString(R.string.DataAndNetworkTitle)

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(uButton(Item.PROXY_LIST, getString(R.string.DataNetworkProxyTitle), R.drawable.msg_data, subtext = getLiveProxySubtitle(), linkAlias = "proxySettingsHub"))
        items.add(uButton(Item.TG_WS_PROXY, getString(R.string.TgWsProxySettings), R.drawable.msg_settings, subtext = getTgWsStatusSubtitle(), linkAlias = "tgWsProxySettingsHub"))
        items.add(uButton(Item.DATA_SETTINGS, getString(R.string.DataSettings), R.drawable.msg_archive, subtext = getString(R.string.SettingsDataInfo), showDivider = false, linkAlias = "dataSettingsHub"))
        items.add(UItem.asShadow())

        items.add(UItem.asHeader(getString(R.string.DownloadSpeedBoost)))
        items.add(
            UItem.asSlideView(
                Item.DOWNLOAD_SPEED_BOOST.id,
                arrayOf(
                    getString(R.string.BlurOff),
                    getString(R.string.SpeedFast),
                    getString(R.string.Ultra)
                ),
                downloadSpeedBoost
            ) { downloadSpeedBoost = it }.apply {
                text = getString(R.string.DownloadSpeedBoost)
                setSearchable(this@DataNetworkHubActivity)
                setLinkAlias("downloadSpeedBoost", this@DataNetworkHubActivity)
            }
        )
        items.add(uCheck(Item.UPLOAD_SPEED_BOOST, getString(R.string.UploadSpeedBoost), uploadSpeedBoost, linkAlias = "uploadSpeedBoost"))
        items.add(UItem.asShadow(getString(R.string.SpeedBoostInfo)))

        items.add(UItem.asHeader(getString(R.string.StorageSettings)))
        items.add(uButton(Item.CUSTOM_SAVE_PATH, getString(R.string.CustomSavePath), value = customSavePathDisplayValue, showDivider = false, linkAlias = "customSavePath"))
        items.add(UItem.asShadow(customSavePathInfo))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id <= 0 || item.id > Item.entries.size) return
        when (Item.entries[item.id - 1]) {
            Item.PROXY_LIST -> presentFragment(ProxyListActivity())
            Item.TG_WS_PROXY -> presentFragment(TgWsProxySettingsActivity())
            Item.DATA_SETTINGS -> presentFragment(DataSettingsActivity())
            Item.UPLOAD_SPEED_BOOST -> toggleBooleanSettingAndRefresh(item) { uploadSpeedBoost = it }
            Item.CUSTOM_SAVE_PATH -> showCustomSavePathDialog()
            Item.DOWNLOAD_SPEED_BOOST -> Unit
        }
    }

    private fun getLiveProxySubtitle(): String {
        if (TgWsProxyBridge.getState() == TgWsProxyBridge.State.RUNNING) {
            return getTgWsStatusSubtitle()
        }
        val currentProxy = SharedConfig.currentProxy
        if (SharedConfig.isProxyEnabled() && currentProxy != null) {
            return LocaleController.formatString(R.string.DataNetworkProxyActive, "${currentProxy.settings.address}:${currentProxy.settings.port}")
        }
        return getString(R.string.DataNetworkProxyOff)
    }

    private fun getTgWsStatusSubtitle(): String {
        val ctx = ApplicationLoader.applicationContext
        val cfg = TgWsProxyConfig.load(ctx)
        if (!TgWsProxyBridge.nativeLoaded) {
            return getString(R.string.TgWsProxyStatusNotLoaded)
        }
        return when (TgWsProxyBridge.getState()) {
            TgWsProxyBridge.State.RUNNING -> {
                val host = TgWsProxyBridge.getBoundHost().ifEmpty { cfg.bindIp }
                val port = TgWsProxyBridge.getBoundPort().takeIf { it > 0 } ?: cfg.port
                LocaleController.formatString(R.string.TgWsProxyStatusRunningOn, host, port)
            }
            TgWsProxyBridge.State.STARTING -> getString(R.string.TgWsProxyStatusStarting)
            TgWsProxyBridge.State.STOPPING -> getString(R.string.TgWsProxyStatusStopping)
            TgWsProxyBridge.State.STOPPED -> getString(R.string.TgWsProxyStatusStopped)
        }
    }

    private val customSavePathDisplayValue: String
        get() = if (TextUtils.isEmpty(customSavePath)) getString(R.string.CustomSavePathDefault) else customSavePath

    private val customSavePathInfo: String
        get() = if (TextUtils.isEmpty(customSavePath)) getString(R.string.CustomSavePathInfo)
        else LocaleController.formatString(R.string.CustomSavePathInfoFolder, customSavePath)

    private fun showCustomSavePathDialog() {
        context ?: return
        val editText = EditTextBoldCursor(context).apply {
            lineYFix = true
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18f)
            setText(customSavePath)
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack, resourceProvider))
            setHintColor(Theme.getColor(Theme.key_groupcreate_hintText, resourceProvider))
            setHintText(getString(R.string.CustomSavePathHint))
            isFocusable = true
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT
            background = null
            setLineColors(
                Theme.getColor(Theme.key_windowBackgroundWhiteInputField, resourceProvider),
                Theme.getColor(Theme.key_windowBackgroundWhiteInputFieldActivated, resourceProvider),
                Theme.getColor(Theme.key_text_RedRegular, resourceProvider)
            )
            setCursorColor(Theme.getColor(Theme.key_windowBackgroundWhiteInputFieldActivated, resourceProvider))
            setPadding(0, AndroidUtilities.dp(6f), 0, AndroidUtilities.dp(6f))
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(editText, LayoutHelper.createLinear(
                LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT,
                24f, 0f, 24f, 10f
            ))
        }

        val builder = AlertDialog.Builder(context, resourceProvider).apply {
            setTitle(getString(R.string.CustomSavePath))
            makeCustomMaxHeight()
            setView(container)
            setWidth(AndroidUtilities.dp(292f))
            setPositiveButton(getString(R.string.Done)) { dialogInterface, _ ->
                val value = editText.text?.toString()?.trim() ?: ""
                if (value.isNotEmpty() && !SAVE_PATH_PATTERN.matcher(value).matches()) {
                    AndroidUtilities.shakeView(editText)
                    return@setPositiveButton
                }
                customSavePath = value
                listView.adapter.update(true)
                dialogInterface.dismiss()
            }
            setNegativeButton(getString(R.string.Cancel)) { dialogInterface, _ -> dialogInterface.dismiss() }
        }

        val dialog = builder.create().apply {
            setOnDismissListener { AndroidUtilities.hideKeyboard(editText) }
            setOnShowListener {
                editText.requestFocus()
                editText.setSelection(editText.length())
                AndroidUtilities.showKeyboard(editText)
            }
            setDismissDialogByButtons(false)
        }
        showDialog(dialog)
    }
}
