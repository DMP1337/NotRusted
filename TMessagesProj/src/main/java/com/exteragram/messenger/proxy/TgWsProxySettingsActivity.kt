package com.exteragram.messenger.proxy

import android.content.Context
import android.content.DialogInterface
import android.graphics.Typeface
import android.net.InetAddresses
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.Nullable
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.LocaleController
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.MessagesController
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.messenger.Utilities
import org.telegram.tgnet.ConnectionsManager
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BackDrawable
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.ActionBar.ThemeBind
import org.telegram.ui.Cells.HeaderCell
import org.telegram.ui.Cells.ShadowSectionCell
import org.telegram.ui.Cells.TextCheckCell
import org.telegram.ui.Cells.TextInfoPrivacyCell
import org.telegram.ui.Cells.TextSettingsCell
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.CubicBezierInterpolator
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.RecyclerListView
import org.telegram.utils.proxy.ProxySettings
import java.util.regex.Pattern

class TgWsProxySettingsActivity :
    BaseFragment(),
    TgWsProxyBridge.StateListener,
    NotificationCenter.NotificationCenterDelegate {

    private lateinit var listView: RecyclerListView
    private lateinit var listAdapter: ListAdapter

    private var config: TgWsProxyConfig = TgWsProxyConfig()
    private var lastError: String? = null
    private var operationInProgress = false
    private var pendingOperation: (() -> Unit)? = null
    private var resumed = false
    private var fragmentDestroyed = false

    private var rowCount = 0
    private var statusHeaderRow = -1
    private var enableRow = -1
    private var statusRow = -1
    private var statsRow = -1
    private var restartRow = -1
    private var logsRow = -1
    private var statusInfoRow = -1

    private var connectionHeaderRow = -1
    private var bindIpRow = -1
    private var portRow = -1
    private var autoPortFallbackRow = -1
    private var poolSizeRow = -1
    private var bufferSizeKbRow = -1
    private var cfProxyEnabledRow = -1
    private var cfProxyPriorityRow = -1
    private var customCfDomainsRow = -1
    private var cfWorkerDomainsRow = -1
    private var fakeTlsDomainRow = -1
    private var secretRow = -1
    private var connectionShadowRow = -1

    private var advancedHeaderRow = -1
    private var disableSecureRow = -1
    private var forceTestDcRow = -1
    private var proxyProtocolRow = -1
    private var dcIpsRow = -1
    private var verboseRow = -1
    private var advancedShadowRow = -1

    private val statsRefreshRunnable = object : Runnable {
        override fun run() {
            if (!resumed || !::listAdapter.isInitialized) {
                return
            }
            refreshStatusRows()
            AndroidUtilities.runOnUIThread(this, STATS_REFRESH_INTERVAL_MS)
        }
    }

    override fun onFragmentCreate(): Boolean {
        super.onFragmentCreate()
        fragmentDestroyed = false
        config = TgWsProxyConfig.load(ApplicationLoader.applicationContext)
        TgWsProxyBridge.addListener(this)
        NotificationCenter.getGlobalInstance().addWeakObserver(this, NotificationCenter.proxySettingsChanged)
        NotificationCenter.getGlobalInstance().addWeakObserver(this, NotificationCenter.proxyChangedByRotation)
        updateRows()
        return true
    }

    override fun onFragmentDestroy() {
        fragmentDestroyed = true
        resumed = false
        pendingOperation = null
        AndroidUtilities.cancelRunOnUIThread(statsRefreshRunnable)
        TgWsProxyBridge.removeListener(this)
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.proxySettingsChanged)
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.proxyChangedByRotation)
        super.onFragmentDestroy()
    }

    override fun useSimpleActionBar(): Boolean = true

    override fun isSupportEdgeToEdge(): Boolean = true

    @Nullable
    override fun getListViewForSimpleGlass(): RecyclerListView? = if (::listView.isInitialized) listView else null

    override fun createView(context: Context): View {
        setHasOwnBackground(true)
        simpleActionBar.setBackButtonDrawable(BackDrawable(false))
        simpleActionBar.setTitle(getString(R.string.TgWsProxyTitle))
        if (parentLayout != null && parentLayout.isLayersLayout) {
            simpleActionBar.setOccupyStatusBar(false)
        }
        simpleActionBar.setActionBarMenuOnItemClick(object : ActionBar.ActionBarMenuOnItemClick() {
            override fun onItemClick(id: Int) {
                if (id == -1) {
                    finishFragment()
                }
            }
        })

        listAdapter = ListAdapter(context)

        val frameLayout = FrameLayout(context)
        fragmentView = frameLayout

        listView = RecyclerListView(context).apply {
            setSections()
            setSectionsDrawBackground(true)
            setVerticalScrollBarEnabled(false)
            (itemAnimator as? DefaultItemAnimator)?.apply {
                setDelayAnimations(false)
                setTranslationInterpolator(CubicBezierInterpolator.DEFAULT)
            }
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false)
            adapter = listAdapter
        }
        frameLayout.addView(listView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT.toFloat()))

        listView.setOnItemClickListener { view, position ->
            handleRowClick(view, position)
        }

        return frameLayout
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        config = TgWsProxyConfig.load(ApplicationLoader.applicationContext)
        if (::listAdapter.isInitialized) {
            listAdapter.notifyDataSetChanged()
        }
        AndroidUtilities.cancelRunOnUIThread(statsRefreshRunnable)
        AndroidUtilities.runOnUIThread(statsRefreshRunnable, STATS_REFRESH_INTERVAL_MS)
    }

    override fun onPause() {
        resumed = false
        AndroidUtilities.cancelRunOnUIThread(statsRefreshRunnable)
        super.onPause()
    }

    override fun onStateChanged(state: TgWsProxyBridge.State, boundPort: Int, secretWithPrefix: String) {
        AndroidUtilities.runOnUIThread {
            if (state == TgWsProxyBridge.State.RUNNING) {
                lastError = null
            }
            refreshStatusRows()
        }
    }

    override fun didReceivedNotification(id: Int, account: Int, vararg args: Any?) {
        if (id == NotificationCenter.proxySettingsChanged || id == NotificationCenter.proxyChangedByRotation) {
            if (::listAdapter.isInitialized) {
                listAdapter.notifyItemChanged(enableRow)
                refreshStatusRows()
            }
        }
    }

    private fun updateRows() {
        rowCount = 0
        statusHeaderRow = rowCount++
        enableRow = rowCount++
        statusRow = rowCount++
        statsRow = rowCount++
        restartRow = rowCount++
        logsRow = rowCount++
        statusInfoRow = rowCount++

        connectionHeaderRow = rowCount++
        bindIpRow = rowCount++
        portRow = rowCount++
        autoPortFallbackRow = rowCount++
        poolSizeRow = rowCount++
        bufferSizeKbRow = rowCount++
        cfProxyEnabledRow = rowCount++
        cfProxyPriorityRow = rowCount++
        customCfDomainsRow = rowCount++
        cfWorkerDomainsRow = rowCount++
        fakeTlsDomainRow = rowCount++
        secretRow = rowCount++
        connectionShadowRow = rowCount++

        advancedHeaderRow = rowCount++
        disableSecureRow = rowCount++
        forceTestDcRow = rowCount++
        proxyProtocolRow = rowCount++
        dcIpsRow = rowCount++
        verboseRow = rowCount++
        advancedShadowRow = rowCount++
    }

    private fun refreshStatusRows() {
        if (!::listAdapter.isInitialized) {
            return
        }
        if (enableRow >= 0) listAdapter.notifyItemChanged(enableRow)
        if (statusRow >= 0) listAdapter.notifyItemChanged(statusRow)
        if (statsRow >= 0) listAdapter.notifyItemChanged(statsRow)
        if (statusInfoRow >= 0) listAdapter.notifyItemChanged(statusInfoRow)
        if (portRow >= 0) listAdapter.notifyItemChanged(portRow)
    }

    private fun isTgWsEnabled(): Boolean {
        val prefs = MessagesController.getGlobalMainSettings()
        if (!prefs.getBoolean("proxy_enabled", false)) {
            return false
        }
        val current = ProxyController.getInstance().currentProxy
        if (current != null) {
            return current.settings.type == ProxySettings.Type.TG_WS
        }
        return ProxySettings.fromSharedPreferences(prefs).type == ProxySettings.Type.TG_WS
    }

    private fun handleRowClick(view: View, position: Int) {
        when (position) {
            enableRow -> toggleTgWsEnabled(view as? TextCheckCell)
            restartRow -> restartProxy()
            logsRow -> showLogsDialog()
            bindIpRow -> showTextInputDialog(
                title = getString(R.string.TgWsProxyBindIp),
                initialValue = config.bindIp,
                hint = TgWsProxyConfig.DEFAULT_BIND_IP,
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            ) { value ->
                val trimmed = value.trim()
                if (!isValidBindIp(trimmed)) {
                    BulletinFactory.of(this).createErrorBulletin(getString(R.string.TgWsProxyInvalidBindIp)).show()
                    false
                } else {
                    applyUpdatedConfig(config.copy(bindIp = trimmed))
                    true
                }
            }
            portRow -> showTextInputDialog(
                title = getString(R.string.TgWsProxyPort),
                initialValue = config.port.toString(),
                hint = TgWsProxyConfig.DEFAULT_PORT.toString(),
                inputType = InputType.TYPE_CLASS_NUMBER
            ) { value ->
                val parsed = value.trim().toIntOrNull()
                if (parsed == null || parsed !in TgWsProxyConfig.MIN_PORT..TgWsProxyConfig.MAX_PORT) {
                    BulletinFactory.of(this).createErrorBulletin(getString(R.string.TgWsProxyInvalidPort)).show()
                    false
                } else {
                    applyUpdatedConfig(config.copy(port = parsed))
                    true
                }
            }
            autoPortFallbackRow -> {
                val updated = config.copy(autoPortFallback = !config.autoPortFallback)
                (view as? TextCheckCell)?.isChecked = updated.autoPortFallback
                applyUpdatedConfig(updated)
            }
            poolSizeRow -> showTextInputDialog(
                title = getString(R.string.TgWsProxyPoolSize),
                initialValue = config.poolSize.toString(),
                hint = TgWsProxyConfig.DEFAULT_POOL_SIZE.toString(),
                inputType = InputType.TYPE_CLASS_NUMBER
            ) { value ->
                val parsed = value.trim().toIntOrNull()
                if (parsed == null || parsed !in TgWsProxyConfig.MIN_POOL_SIZE..TgWsProxyConfig.MAX_POOL_SIZE) {
                    BulletinFactory.of(this).createErrorBulletin(getString(R.string.TgWsProxyInvalidPoolSize)).show()
                    false
                } else {
                    applyUpdatedConfig(config.copy(poolSize = parsed))
                    true
                }
            }
            bufferSizeKbRow -> showTextInputDialog(
                title = getString(R.string.TgWsProxyBufferSizeKb),
                initialValue = config.bufferSizeKb.toString(),
                hint = TgWsProxyConfig.DEFAULT_BUFFER_SIZE_KB.toString(),
                inputType = InputType.TYPE_CLASS_NUMBER
            ) { value ->
                val parsed = value.trim().toIntOrNull()
                if (parsed == null || parsed !in TgWsProxyConfig.MIN_BUFFER_KB..TgWsProxyConfig.MAX_BUFFER_KB) {
                    BulletinFactory.of(this).createErrorBulletin(getString(R.string.TgWsProxyInvalidBufferSize)).show()
                    false
                } else {
                    applyUpdatedConfig(config.copy(bufferSizeKb = parsed))
                    true
                }
            }
            cfProxyEnabledRow -> {
                val updated = config.copy(cfProxyEnabled = !config.cfProxyEnabled)
                (view as? TextCheckCell)?.isChecked = updated.cfProxyEnabled
                applyUpdatedConfig(updated)
            }
            cfProxyPriorityRow -> {
                val updated = config.copy(cfProxyPriority = !config.cfProxyPriority)
                (view as? TextCheckCell)?.isChecked = updated.cfProxyPriority
                applyUpdatedConfig(updated)
            }
            customCfDomainsRow -> showTextInputDialog(
                title = getString(R.string.TgWsProxyCustomCfDomains),
                initialValue = config.customCfDomains,
                hint = "example.com, cdn.example.com",
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            ) { value ->
                applyUpdatedConfig(config.copy(customCfDomains = value.trim()))
                true
            }
            cfWorkerDomainsRow -> showTextInputDialog(
                title = getString(R.string.TgWsProxyCfWorkerDomains),
                initialValue = config.cfWorkerDomains,
                hint = "worker.example.workers.dev",
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            ) { value ->
                applyUpdatedConfig(config.copy(cfWorkerDomains = value.trim()))
                true
            }
            fakeTlsDomainRow -> showTextInputDialog(
                title = getString(R.string.TgWsProxyFakeTlsDomain),
                initialValue = config.fakeTlsDomain,
                hint = "cloudflare.com",
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            ) { value ->
                applyUpdatedConfig(config.copy(fakeTlsDomain = value.trim()))
                true
            }
            secretRow -> showSecretDialog()
            disableSecureRow -> {
                val updated = config.copy(disableSecure = !config.disableSecure)
                (view as? TextCheckCell)?.isChecked = updated.disableSecure
                applyUpdatedConfig(updated)
            }
            forceTestDcRow -> {
                val updated = config.copy(forceTestDc = !config.forceTestDc)
                (view as? TextCheckCell)?.isChecked = updated.forceTestDc
                applyUpdatedConfig(updated)
            }
            proxyProtocolRow -> {
                val updated = config.copy(proxyProtocol = !config.proxyProtocol)
                (view as? TextCheckCell)?.isChecked = updated.proxyProtocol
                applyUpdatedConfig(updated)
            }
            dcIpsRow -> showTextInputDialog(
                title = getString(R.string.TgWsProxyDcIps),
                initialValue = config.dcIps,
                hint = "2:149.154.167.220,4:149.154.167.220",
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            ) { value ->
                applyUpdatedConfig(config.copy(dcIps = value.trim()))
                true
            }
            verboseRow -> {
                val updated = config.copy(verbose = !config.verbose)
                (view as? TextCheckCell)?.isChecked = updated.verbose
                applyUpdatedConfig(updated)
            }
        }
    }

    private fun isValidBindIp(ip: String): Boolean {
        if (ip.isEmpty()) {
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return InetAddresses.isNumericAddress(ip)
        }
        if (IPV4_PATTERN.matcher(ip).matches()) {
            return true
        }
        val stripped = ip.substringBefore('%')
        return stripped.contains(':') && IPV6_CHARS_PATTERN.matcher(stripped).matches()
    }

    private fun finishOperationAndRunNext() {
        operationInProgress = false
        if (fragmentDestroyed) {
            pendingOperation = null
            return
        }
        val next = pendingOperation
        pendingOperation = null
        next?.invoke()
    }

    private fun toggleTgWsEnabled(cell: TextCheckCell?) {
        val targetEnable = !isTgWsEnabled()
        cell?.isChecked = targetEnable
        if (operationInProgress) {
            pendingOperation = { performToggleTgWs(targetEnable) }
            return
        }
        performToggleTgWs(targetEnable)
    }

    private fun performToggleTgWs(enable: Boolean) {
        if (operationInProgress) {
            pendingOperation = { performToggleTgWs(enable) }
            return
        }
        operationInProgress = true
        val appContext = ApplicationLoader.applicationContext
        val targetConfig = config

        if (enable) {
            val info = ProxyController.getInstance().getOrCreateBuiltInTgWsProxy()
            ProxyController.getInstance().setCurrentProxy(info)
            MessagesController.getGlobalMainSettings().edit().apply {
                info.settings.toSharedPreferences(this)
                putBoolean("proxy_enabled", true)
                apply()
            }
            Utilities.globalQueue.postRunnable {
                var result: TgWsProxyBridge.StartResult? = null
                var thrown: Throwable? = null
                try {
                    result = TgWsProxyBridge.ensureStarted(appContext, targetConfig, startService = true)
                } catch (t: Throwable) {
                    thrown = t
                }
                AndroidUtilities.runOnUIThread {
                    val okResult = result
                    if (okResult != null && okResult.ok) {
                        lastError = null
                        val updatedInfo = ProxyController.getInstance().currentProxy ?: info
                        MessagesController.getGlobalMainSettings().edit().apply {
                            updatedInfo.settings.toSharedPreferences(this)
                            putBoolean("proxy_enabled", true)
                            apply()
                        }
                        ConnectionsManager.setProxySettings(true, updatedInfo.settings)
                    } else {
                        val errMsg = okResult?.error ?: thrown?.message ?: "unknown error"
                        lastError = errMsg
                        MessagesController.getGlobalMainSettings().edit()
                            .putBoolean("proxy_enabled", false)
                            .apply()
                        ConnectionsManager.setProxySettings(false, null)
                        if (!fragmentDestroyed && !isFinishing && parentActivity != null) {
                            BulletinFactory.of(this).createErrorBulletin(
                                LocaleController.formatString(R.string.TgWsProxyStartFailed, errMsg)
                            ).show()
                        }
                    }
                    NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxySettingsChanged)
                    if (!fragmentDestroyed) {
                        refreshStatusRows()
                    }
                    finishOperationAndRunNext()
                }
            }
        } else {
            MessagesController.getGlobalMainSettings().edit()
                .putBoolean("proxy_enabled", false)
                .apply()
            ConnectionsManager.setProxySettings(false, null)
            NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxySettingsChanged)
            refreshStatusRows()
            finishOperationAndRunNext()
        }
    }

    private fun restartProxy() {
        if (operationInProgress) {
            pendingOperation = { performRestartProxy() }
            return
        }
        performRestartProxy()
    }

    private fun performRestartProxy() {
        if (operationInProgress) {
            pendingOperation = { performRestartProxy() }
            return
        }
        operationInProgress = true
        val appContext = ApplicationLoader.applicationContext
        val targetConfig = config
        val wasEnabled = isTgWsEnabled()
        val state = TgWsProxyBridge.getState()
        val isActive = state == TgWsProxyBridge.State.RUNNING || state == TgWsProxyBridge.State.STARTING

        Utilities.globalQueue.postRunnable {
            var result: TgWsProxyBridge.StartResult? = null
            var thrown: Throwable? = null
            try {
                result = if (isActive) {
                    TgWsProxyBridge.reconfigure(appContext, targetConfig)
                } else {
                    TgWsProxyBridge.ensureStarted(appContext, targetConfig, startService = true)
                }
            } catch (t: Throwable) {
                thrown = t
            }
            AndroidUtilities.runOnUIThread {
                val okResult = result
                if (okResult != null && okResult.ok) {
                    lastError = null
                    val updatedInfo = ProxyController.getInstance().updateBuiltInTgWsProxy(
                        okResult.boundPort,
                        okResult.secretWithPrefix
                    )
                    if (wasEnabled || !isActive) {
                        ProxyController.getInstance().setCurrentProxy(updatedInfo)
                        MessagesController.getGlobalMainSettings().edit().apply {
                            updatedInfo.settings.toSharedPreferences(this)
                            putBoolean("proxy_enabled", true)
                            apply()
                        }
                        ConnectionsManager.setProxySettings(true, updatedInfo.settings)
                    }
                    NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxySettingsChanged)
                    if (!fragmentDestroyed && !isFinishing && parentActivity != null) {
                        BulletinFactory.of(this)
                            .createSimpleBulletin(R.raw.contact_check, getString(R.string.TgWsProxyRestarted))
                            .show()
                    }
                } else {
                    val errMsg = okResult?.error ?: thrown?.message ?: "unknown error"
                    lastError = errMsg
                    if (!fragmentDestroyed && !isFinishing && parentActivity != null) {
                        BulletinFactory.of(this).createErrorBulletin(
                            LocaleController.formatString(R.string.TgWsProxyStartFailed, errMsg)
                        ).show()
                    }
                }
                if (!fragmentDestroyed) {
                    refreshStatusRows()
                }
                finishOperationAndRunNext()
            }
        }
    }

    private fun applyUpdatedConfig(newConfig: TgWsProxyConfig) {
        config = newConfig.sanitized()
        val appContext = ApplicationLoader.applicationContext
        TgWsProxyConfig.save(appContext, config)

        if (::listAdapter.isInitialized) {
            listAdapter.notifyDataSetChanged()
        }

        if (operationInProgress) {
            pendingOperation = { applyLatestConfigToBridge() }
            return
        }
        applyLatestConfigToBridge()
    }

    private fun applyLatestConfigToBridge() {
        val appContext = ApplicationLoader.applicationContext
        val targetConfig = config
        val tgWsEnabled = isTgWsEnabled()
        val state = TgWsProxyBridge.getState()
        val bridgeRunningOrStarting = state == TgWsProxyBridge.State.RUNNING || state == TgWsProxyBridge.State.STARTING

        if (!tgWsEnabled && !bridgeRunningOrStarting) {
            ProxyController.getInstance().updateBuiltInTgWsProxy(targetConfig.port, "")
            return
        }

        operationInProgress = true
        Utilities.globalQueue.postRunnable {
            var result: TgWsProxyBridge.StartResult? = null
            var thrown: Throwable? = null
            try {
                result = if (TgWsProxyBridge.getState() == TgWsProxyBridge.State.STOPPED) {
                    TgWsProxyBridge.ensureStarted(appContext, targetConfig, startService = true)
                } else {
                    TgWsProxyBridge.reconfigure(appContext, targetConfig)
                }
            } catch (t: Throwable) {
                thrown = t
            }
            AndroidUtilities.runOnUIThread {
                val okResult = result
                if (okResult != null && okResult.ok) {
                    lastError = null
                    val updatedInfo = ProxyController.getInstance().updateBuiltInTgWsProxy(
                        okResult.boundPort,
                        okResult.secretWithPrefix
                    )
                    if (isTgWsEnabled()) {
                        MessagesController.getGlobalMainSettings().edit().apply {
                            updatedInfo.settings.toSharedPreferences(this)
                            putBoolean("proxy_enabled", true)
                            apply()
                        }
                        ConnectionsManager.setProxySettings(true, updatedInfo.settings)
                    }
                    NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxySettingsChanged)
                } else {
                    val errMsg = okResult?.error ?: thrown?.message ?: "unknown error"
                    lastError = errMsg
                    if (isTgWsEnabled()) {
                        MessagesController.getGlobalMainSettings().edit()
                            .putBoolean("proxy_enabled", false)
                            .apply()
                        ConnectionsManager.setProxySettings(false, null)
                        NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxySettingsChanged)
                    }
                    if (!fragmentDestroyed && !isFinishing && parentActivity != null) {
                        BulletinFactory.of(this).createErrorBulletin(
                            LocaleController.formatString(R.string.TgWsProxyStartFailed, errMsg)
                        ).show()
                    }
                }
                if (!fragmentDestroyed) {
                    refreshStatusRows()
                }
                finishOperationAndRunNext()
            }
        }
    }

    private fun showTextInputDialog(
        title: String,
        initialValue: String,
        hint: String,
        inputType: Int,
        onSave: (String) -> Boolean
    ) {
        val activity = parentActivity ?: return
        val editText = createDialogEditText(activity, initialValue, hint, inputType)
        val container = FrameLayout(activity)
        container.addView(
            editText,
            LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT.toFloat(),
                Gravity.TOP or Gravity.START,
                24f,
                12f,
                24f,
                0f
            )
        )

        val dialog = AlertDialog.Builder(activity, resourceProvider)
            .setTitle(title)
            .setView(container)
            .setPositiveButton(getString(R.string.Save), null)
            .setNegativeButton(getString(R.string.Cancel), null)
            .create()
        showDialog(dialog)
        dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.setOnClickListener {
            if (onSave(editText.text?.toString().orEmpty())) {
                dialog.dismiss()
            }
        }
    }

    private fun showSecretDialog() {
        val activity = parentActivity ?: return
        val editText = createDialogEditText(
            activity,
            config.secret,
            "32 hex characters",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        ).apply {
            typeface = Typeface.MONOSPACE
        }
        val container = FrameLayout(activity)
        container.addView(
            editText,
            LayoutHelper.createFrame(
                LayoutHelper.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT.toFloat(),
                Gravity.TOP or Gravity.START,
                24f,
                12f,
                24f,
                0f
            )
        )

        val dialog = AlertDialog.Builder(activity, resourceProvider)
            .setTitle(getString(R.string.TgWsProxySecret))
            .setView(container)
            .setPositiveButton(getString(R.string.Save), null)
            .setNeutralButton(getString(R.string.TgWsProxyRegenerateSecret), null)
            .setNegativeButton(getString(R.string.Cancel), null)
            .create()
        showDialog(dialog)
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL)?.setOnClickListener {
            val generated = TgWsProxyConfig.generateRandomSecret()
            editText.setText(generated)
            editText.setSelection(generated.length)
        }
        dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.setOnClickListener {
            val candidate = editText.text?.toString()?.trim().orEmpty()
            if (!TgWsProxyConfig.isValidSecret(candidate)) {
                BulletinFactory.of(this).createErrorBulletin(getString(R.string.TgWsProxyInvalidSecret)).show()
                return@setOnClickListener
            }
            applyUpdatedConfig(config.copy(secret = candidate))
            dialog.dismiss()
        }
    }

    private fun showLogsDialog() {
        val activity = parentActivity ?: return
        val rawLogs = TgWsProxyBridge.getLogs().trim()
        val displayLogs = rawLogs.ifEmpty { getString(R.string.TgWsProxyLogsEmpty) }

        val textView = TextView(activity).apply {
            text = displayLogs
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack, resourceProvider))
            setTextIsSelectable(true)
            val padH = AndroidUtilities.dp(20f)
            val padV = AndroidUtilities.dp(12f)
            setPadding(padH, padV, padH, padV)
        }

        val scrollView = ScrollView(activity).apply {
            addView(
                textView,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            post { fullScroll(View.FOCUS_DOWN) }
        }

        val dialog = AlertDialog.Builder(activity, resourceProvider)
            .setTitle(getString(R.string.TgWsProxyLogsTitle))
            .setView(scrollView)
            .setPositiveButton(getString(R.string.OK), null)
            .setNeutralButton(getString(R.string.TgWsProxyCopyLogs), null)
            .setNegativeButton(getString(R.string.TgWsProxyClearLogs), null)
            .create()
        showDialog(dialog)

        dialog.getButton(DialogInterface.BUTTON_NEUTRAL)?.setOnClickListener {
            val currentLogs = TgWsProxyBridge.getLogs().trim()
            if (currentLogs.isNotEmpty() && AndroidUtilities.addToClipboard(currentLogs)) {
                BulletinFactory.of(this).createCopyBulletin(getString(R.string.TgWsProxyLogsCopied)).show()
            }
        }
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE)?.setOnClickListener {
            TgWsProxyBridge.clearLogs()
            textView.text = getString(R.string.TgWsProxyLogsEmpty)
            BulletinFactory.of(this)
                .createSimpleBulletin(R.raw.info, getString(R.string.TgWsProxyLogsCleared))
                .show()
        }
    }

    private fun createDialogEditText(
        context: Context,
        initialValue: String,
        hint: String,
        inputType: Int
    ): EditTextBoldCursor {
        return EditTextBoldCursor(context).apply {
            setText(initialValue)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16f)
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack, resourceProvider))
            setHintColor(Theme.getColor(Theme.key_dialogTextHint, resourceProvider))
            setHintText(hint)
            isSingleLine = true
            this.inputType = inputType
            setCursorColor(Theme.getColor(Theme.key_dialogInputFieldActivated, resourceProvider))
            setLineColors(
                Theme.getColor(Theme.key_dialogInputField, resourceProvider),
                Theme.getColor(Theme.key_dialogInputFieldActivated, resourceProvider),
                Theme.getColor(Theme.key_text_RedRegular, resourceProvider)
            )
            background = null
            setPadding(0, AndroidUtilities.dp(6f), 0, AndroidUtilities.dp(6f))
            setSelection(text?.length ?: 0)
        }
    }

    private fun formatStatusText(): String {
        if (!TgWsProxyBridge.nativeLoaded) {
            return getString(R.string.TgWsProxyStatusNotLoaded)
        }
        val state = TgWsProxyBridge.getState()
        val err = lastError
        if (state == TgWsProxyBridge.State.STOPPED && !err.isNullOrEmpty()) {
            return LocaleController.formatString(R.string.TgWsProxyStatusError, err)
        }
        return when (state) {
            TgWsProxyBridge.State.RUNNING -> {
                val host = TgWsProxyBridge.getBoundHost().ifEmpty { config.bindIp }
                val port = TgWsProxyBridge.getBoundPort().takeIf { it > 0 } ?: config.port
                LocaleController.formatString(R.string.TgWsProxyStatusRunningOn, host, port)
            }
            TgWsProxyBridge.State.STARTING -> getString(R.string.TgWsProxyStatusStarting)
            TgWsProxyBridge.State.STOPPING -> getString(R.string.TgWsProxyStatusStopping)
            TgWsProxyBridge.State.STOPPED -> getString(R.string.TgWsProxyStatusStopped)
        }
    }

    private fun formatCompactStats(): String {
        val raw = TgWsProxyBridge.getStats().trim()
        if (raw.isEmpty()) {
            return getString(R.string.TgWsProxyStatsEmpty)
        }
        val active = extractStatToken(raw, "active=")
        val up = extractStatToken(raw, "up=")
        val down = extractStatToken(raw, "down=")
        return if (active != null && up != null && down != null) {
            "active:$active ↑$up ↓$down"
        } else {
            raw
        }
    }

    private fun formatStatusInfoText(): String {
        val host = TgWsProxyBridge.getBoundHost().ifEmpty { config.bindIp }
        val port = if (TgWsProxyBridge.getState() == TgWsProxyBridge.State.RUNNING && TgWsProxyBridge.getBoundPort() > 0) {
            TgWsProxyBridge.getBoundPort()
        } else {
            config.port
        }
        val rawStats = TgWsProxyBridge.getStats().trim()
        val sb = StringBuilder()
        sb.append(host).append(':').append(port)
        if (rawStats.isNotEmpty()) {
            sb.append('\n').append(rawStats)
        }
        val err = lastError
        if (!err.isNullOrEmpty()) {
            sb.append('\n').append(LocaleController.formatString(R.string.TgWsProxyStatusError, err))
        }
        sb.append('\n').append(getString(R.string.TgWsProxyBuiltInFooter))
        return sb.toString()
    }

    private fun extractStatToken(stats: String, key: String): String? {
        val idx = stats.indexOf(key)
        if (idx < 0) return null
        val start = idx + key.length
        val end = stats.indexOf(' ', start)
        return if (end < 0) stats.substring(start) else stats.substring(start, end)
    }

    private fun formatPortValue(): String {
        val boundPort = TgWsProxyBridge.getBoundPort()
        return if (TgWsProxyBridge.getState() == TgWsProxyBridge.State.RUNNING &&
            boundPort > 0 &&
            boundPort != config.port
        ) {
            "${config.port} ($boundPort)"
        } else {
            config.port.toString()
        }
    }

    private fun formatSecretValue(): String {
        val s = config.secret
        return if (s.length >= 12) {
            "${s.substring(0, 6)}…${s.substring(s.length - 4)}"
        } else {
            s.ifEmpty { getString(R.string.TgWsProxyNotSet) }
        }
    }

    private inner class ListAdapter(private val mContext: Context) : RecyclerListView.SelectionAdapter() {

        override fun getItemCount(): Int = rowCount

        override fun isEnabled(holder: RecyclerView.ViewHolder): Boolean {
            val position = holder.adapterPosition
            return position != statusHeaderRow &&
                position != statusInfoRow &&
                position != connectionHeaderRow &&
                position != connectionShadowRow &&
                position != advancedHeaderRow &&
                position != advancedShadowRow &&
                position != statusRow &&
                position != statsRow
        }

        override fun getItemViewType(position: Int): Int {
            return when (position) {
                statusHeaderRow, connectionHeaderRow, advancedHeaderRow -> VIEW_TYPE_HEADER
                enableRow, autoPortFallbackRow, cfProxyEnabledRow, cfProxyPriorityRow,
                disableSecureRow, forceTestDcRow, proxyProtocolRow, verboseRow -> VIEW_TYPE_CHECK
                statusInfoRow -> VIEW_TYPE_INFO
                connectionShadowRow, advancedShadowRow -> VIEW_TYPE_SHADOW
                else -> VIEW_TYPE_SETTINGS
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val view: View = when (viewType) {
                VIEW_TYPE_HEADER -> HeaderCell(mContext).apply {
                    ThemeBind.backgroundColor(this, Theme.key_windowBackgroundWhite)
                }
                VIEW_TYPE_CHECK -> TextCheckCell(mContext).apply {
                    ThemeBind.backgroundColor(this, Theme.key_windowBackgroundWhite)
                }
                VIEW_TYPE_INFO -> TextInfoPrivacyCell(mContext)
                VIEW_TYPE_SHADOW -> ShadowSectionCell(mContext)
                else -> TextSettingsCell(mContext).apply {
                    ThemeBind.backgroundColor(this, Theme.key_windowBackgroundWhite)
                }
            }
            view.layoutParams = RecyclerView.LayoutParams(
                RecyclerView.LayoutParams.MATCH_PARENT,
                RecyclerView.LayoutParams.WRAP_CONTENT
            )
            return RecyclerListView.Holder(view)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (holder.itemViewType) {
                VIEW_TYPE_HEADER -> {
                    val cell = holder.itemView as HeaderCell
                    when (position) {
                        statusHeaderRow -> cell.setText(getString(R.string.TgWsProxySectionStatus))
                        connectionHeaderRow -> cell.setText(getString(R.string.TgWsProxySectionConnection))
                        advancedHeaderRow -> cell.setText(getString(R.string.TgWsProxySectionAdvanced))
                    }
                }
                VIEW_TYPE_CHECK -> {
                    val cell = holder.itemView as TextCheckCell
                    when (position) {
                        enableRow -> cell.setTextAndCheck(getString(R.string.TgWsProxyEnable), isTgWsEnabled(), true)
                        autoPortFallbackRow -> cell.setTextAndCheck(getString(R.string.TgWsProxyAutoPortFallback), config.autoPortFallback, true)
                        cfProxyEnabledRow -> cell.setTextAndCheck(getString(R.string.TgWsProxyCfEnabled), config.cfProxyEnabled, true)
                        cfProxyPriorityRow -> cell.setTextAndCheck(getString(R.string.TgWsProxyCfPriority), config.cfProxyPriority, true)
                        disableSecureRow -> cell.setTextAndCheck(getString(R.string.TgWsProxyDisableSecure), config.disableSecure, true)
                        forceTestDcRow -> cell.setTextAndCheck(getString(R.string.TgWsProxyForceTestDc), config.forceTestDc, true)
                        proxyProtocolRow -> cell.setTextAndCheck(getString(R.string.TgWsProxyProxyProtocol), config.proxyProtocol, true)
                        verboseRow -> cell.setTextAndCheck(getString(R.string.TgWsProxyVerbose), config.verbose, false)
                    }
                }
                VIEW_TYPE_SETTINGS -> {
                    val cell = holder.itemView as TextSettingsCell
                    cell.setBetterLayout(true)
                    ThemeBind.textColor(cell.textView, Theme.key_windowBackgroundWhiteBlackText)
                    when (position) {
                        statusRow -> cell.setTextAndValue(getString(R.string.TgWsProxyStatusLabel), formatStatusText(), true)
                        statsRow -> cell.setTextAndValue(getString(R.string.TgWsProxyStatsLabel), formatCompactStats(), true)
                        restartRow -> {
                            ThemeBind.textColor(cell.textView, Theme.key_windowBackgroundWhiteBlueText4)
                            cell.setText(getString(R.string.TgWsProxyRestart), true)
                        }
                        logsRow -> cell.setText(getString(R.string.TgWsProxyViewLogs), false)
                        bindIpRow -> cell.setTextAndValue(getString(R.string.TgWsProxyBindIp), config.bindIp, true)
                        portRow -> cell.setTextAndValue(getString(R.string.TgWsProxyPort), formatPortValue(), true)
                        poolSizeRow -> cell.setTextAndValue(getString(R.string.TgWsProxyPoolSize), config.poolSize.toString(), true)
                        bufferSizeKbRow -> cell.setTextAndValue(getString(R.string.TgWsProxyBufferSizeKb), "${config.bufferSizeKb} KB", true)
                        customCfDomainsRow -> cell.setTextAndValue(
                            getString(R.string.TgWsProxyCustomCfDomains),
                            config.customCfDomains.ifEmpty { getString(R.string.TgWsProxyNotSet) },
                            true
                        )
                        cfWorkerDomainsRow -> cell.setTextAndValue(
                            getString(R.string.TgWsProxyCfWorkerDomains),
                            config.cfWorkerDomains.ifEmpty { getString(R.string.TgWsProxyNotSet) },
                            true
                        )
                        fakeTlsDomainRow -> cell.setTextAndValue(
                            getString(R.string.TgWsProxyFakeTlsDomain),
                            config.fakeTlsDomain.ifEmpty { getString(R.string.TgWsProxyNotSet) },
                            true
                        )
                        secretRow -> cell.setTextAndValue(getString(R.string.TgWsProxySecret), formatSecretValue(), false)
                        dcIpsRow -> cell.setTextAndValue(
                            getString(R.string.TgWsProxyDcIps),
                            config.dcIps.ifEmpty { getString(R.string.TgWsProxyAuto) },
                            true
                        )
                    }
                }
                VIEW_TYPE_INFO -> {
                    val cell = holder.itemView as TextInfoPrivacyCell
                    if (position == statusInfoRow) {
                        cell.setText(formatStatusInfoText())
                    }
                }
            }
        }
    }

    companion object {
        private const val STATS_REFRESH_INTERVAL_MS = 2500L

        private val IPV4_PATTERN: Pattern = Pattern.compile(
            "^((25[0-5]|2[0-4]\\d|[01]?\\d\\d?)\\.){3}(25[0-5]|2[0-4]\\d|[01]?\\d\\d?)$"
        )
        private val IPV6_CHARS_PATTERN: Pattern = Pattern.compile("^[0-9a-fA-F:]+$")

        private const val VIEW_TYPE_SHADOW = 0
        private const val VIEW_TYPE_SETTINGS = 1
        private const val VIEW_TYPE_HEADER = 2
        private const val VIEW_TYPE_CHECK = 3
        private const val VIEW_TYPE_INFO = 4
    }
}
