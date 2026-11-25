package com.exteragram.messenger.proxy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.exteragram.messenger.icons.IconManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.LocaleController
import org.telegram.messenger.MessagesController
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.messenger.SharedConfig
import org.telegram.tgnet.ConnectionsManager
import org.telegram.ui.LaunchActivity
import org.telegram.utils.proxy.ProxySettings
import java.util.Locale

/**
 * Foreground service keeping the built-in TG-WS Proxy alive with WakeLock
 * refresh and periodic live traffic notification updates.
 */
class TgWsProxyService : Service() {

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var wakeLock: PowerManager.WakeLock? = null
    private var statsJob: Job? = null
    private var wakeLockJob: Job? = null
    private var commandJob: Job? = null

    @Volatile
    private var stopInProgress = false
    private var notificationStartedAtMs: Long = 0L
    private var lastNotificationContent: String = ""
    private var lastNotificationAtMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> handleStopAction()
            ACTION_RESTART -> handleRestartAction()
            ACTION_START, null -> handleStartAction()
        }
        return START_REDELIVER_INTENT
    }

    private fun handleStartAction() {
        stopInProgress = false
        commandJob?.cancel()
        commandJob = null
        if (notificationStartedAtMs == 0L) {
            notificationStartedAtMs = System.currentTimeMillis()
        }

        val initialText = if (TgWsProxyBridge.getState() == TgWsProxyBridge.State.RUNNING) {
            formatRunningText(TgWsProxyBridge.getBoundPort())
        } else {
            "Starting built-in proxy..."
        }

        startForegroundCompat(buildNotification(initialText))
        lastNotificationContent = initialText
        lastNotificationAtMs = System.currentTimeMillis()

        acquireWakeLock()
        startLoops()

        if (TgWsProxyBridge.getState() == TgWsProxyBridge.State.STOPPED) {
            commandJob = serviceScope.launch {
                val config = TgWsProxyConfig.load(this@TgWsProxyService)
                val result = TgWsProxyBridge.ensureStarted(
                    this@TgWsProxyService,
                    config,
                    startService = false
                )
                ensureActive()
                if (stopInProgress) {
                    return@launch
                }
                if (result.ok) {
                    updateNotification(formatRunningText(result.boundPort), force = true)
                } else {
                    updateNotification("Error: ${result.error ?: "start failed"}", force = true)
                    delay(ERROR_STOP_DELAY_MS)
                    ensureActive()
                    if (!stopInProgress && TgWsProxyBridge.getState() == TgWsProxyBridge.State.STOPPED) {
                        releaseWakeLock()
                        stopForegroundAndSelf()
                    }
                }
            }
        }
    }

    private fun handleRestartAction() {
        if (stopInProgress) {
            return
        }
        startForegroundCompat(buildNotification("Restarting proxy..."))
        updateNotification("Restarting proxy...", force = true)

        commandJob?.cancel()
        commandJob = serviceScope.launch {
            val config = TgWsProxyConfig.load(this@TgWsProxyService)
            val result = if (TgWsProxyBridge.getState() == TgWsProxyBridge.State.STOPPED) {
                TgWsProxyBridge.ensureStarted(this@TgWsProxyService, config, startService = false)
            } else {
                TgWsProxyBridge.reconfigure(this@TgWsProxyService, config)
            }
            ensureActive()
            if (stopInProgress) {
                return@launch
            }
            if (result.ok) {
                syncActiveTgWsProxyIfSelected(result)
                updateNotification(formatRunningText(result.boundPort), force = true)
            } else {
                updateNotification("Error: ${result.error ?: "restart failed"}", force = true)
            }
        }
    }

    private fun handleStopAction() {
        if (stopInProgress) {
            return
        }
        stopInProgress = true
        commandJob?.cancel()
        statsJob?.cancel()
        wakeLockJob?.cancel()

        commandJob = serviceScope.launch {
            ensureActive()
            if (!stopInProgress) {
                return@launch
            }
            disableActiveTgWsProxyCleanly()
            ensureActive()
            if (!stopInProgress) {
                return@launch
            }
            TgWsProxyBridge.stop(this@TgWsProxyService)
            ensureActive()
            if (!stopInProgress) {
                return@launch
            }
            releaseWakeLock()
            stopForegroundAndSelf()
        }
    }

    private fun disableActiveTgWsProxyCleanly() {
        try {
            val prefs = MessagesController.getGlobalMainSettings()
            val wasEnabled = prefs.getBoolean("proxy_enabled", false)
            val activeSettings = ProxySettings.fromSharedPreferences(prefs)
            if (wasEnabled && activeSettings.type == ProxySettings.Type.TG_WS) {
                prefs.edit().putBoolean("proxy_enabled", false).apply()
                ConnectionsManager.setProxySettings(false, null)
                AndroidUtilities.runOnUIThread {
                    NotificationCenter.getGlobalInstance()
                        .postNotificationName(NotificationCenter.proxySettingsChanged)
                }
            }
        } catch (t: Throwable) {
            FileLog.e("TgWsProxyService: failed to disable active proxy cleanly", t)
        }
    }

    private fun syncActiveTgWsProxyIfSelected(result: TgWsProxyBridge.StartResult) {
        try {
            val prefs = MessagesController.getGlobalMainSettings()
            val enabled = prefs.getBoolean("proxy_enabled", false)
            val current = ProxySettings.fromSharedPreferences(prefs)
            if (enabled && current.type == ProxySettings.Type.TG_WS) {
                val info: SharedConfig.ProxyInfo = ProxyController.getInstance()
                    .updateBuiltInTgWsProxy(result.boundPort, result.secretWithPrefix)
                ConnectionsManager.setProxySettings(true, info.settings)
                AndroidUtilities.runOnUIThread {
                    NotificationCenter.getGlobalInstance()
                        .postNotificationName(NotificationCenter.proxySettingsChanged)
                }
            }
        } catch (t: Throwable) {
            FileLog.e("TgWsProxyService: failed to sync restarted proxy", t)
        }
    }

    private fun startLoops() {
        if (wakeLockJob?.isActive != true) {
            wakeLockJob = serviceScope.launch {
                while (isActive && !stopInProgress) {
                    delay(WAKELOCK_REFRESH_MS)
                    refreshWakeLock()
                }
            }
        }

        if (statsJob?.isActive != true) {
            statsJob = serviceScope.launch {
                while (isActive && !stopInProgress) {
                    delay(STATS_UPDATE_MS)
                    if (TgWsProxyBridge.getState() == TgWsProxyBridge.State.RUNNING && !stopInProgress) {
                        try {
                            val rawStats = TgWsProxyBridge.getStats()
                            if (rawStats.isNotEmpty()) {
                                val upRaw = extractStat(rawStats, "up=")
                                val downRaw = extractStat(rawStats, "down=")
                                val activeRaw = extractStat(rawStats, "active=")
                                val totalBytes = parseHumanBytes(upRaw) + parseHumanBytes(downRaw)
                                val active = activeRaw.toIntOrNull() ?: 0
                                val port = TgWsProxyBridge.getBoundPort()
                                val text = String.format(
                                    Locale.US,
                                    "127.0.0.1:%d • %s • %d active",
                                    port,
                                    formatBytes(totalBytes),
                                    active
                                )
                                updateNotification(text)
                            }
                        } catch (t: Throwable) {
                            FileLog.w("TgWsProxyService: stats update failed: ${t.message}")
                        }
                    }
                }
            }
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (t: Throwable) {
            FileLog.e("TgWsProxyService: startForeground failed", t)
        }
    }

    private fun stopForegroundAndSelf() {
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (t: Throwable) {
            FileLog.e(t)
        }
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Built-in TG-WS Proxy",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the built-in Telegram WebSocket proxy running"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(content: String): Notification {
        val openIntent = Intent(this, LaunchActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_PROXY, true)
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            REQ_OPEN,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val restartIntent = Intent(this, TgWsProxyService::class.java).apply {
            action = ACTION_RESTART
        }
        val restartPendingIntent = PendingIntent.getService(
            this,
            REQ_RESTART,
            restartIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, TgWsProxyService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            REQ_STOP,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val disconnectTitle = try {
            LocaleController.getString(R.string.Disable)
        } catch (_: Throwable) {
            "Disable"
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("TG-WS Proxy")
            .setContentText(content)
            .setContentIntent(openPendingIntent)
            .addAction(android.R.drawable.ic_popup_sync, "Restart", restartPendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, disconnectTitle, stopPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setWhen(notificationStartedAtMs.takeIf { it > 0L } ?: System.currentTimeMillis())
            .setShowWhen(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        try {
            builder.setSmallIcon(IconManager.getNotificationIcon())
        } catch (_: Throwable) {
            builder.setSmallIcon(R.drawable.notification)
        }

        return builder.build()
    }

    private fun updateNotification(content: String, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force) {
            if (content == lastNotificationContent) {
                return
            }
            if (lastNotificationAtMs != 0L && now - lastNotificationAtMs < STATS_UPDATE_MS) {
                return
            }
        }
        lastNotificationContent = content
        lastNotificationAtMs = now
        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.notify(NOTIFICATION_ID, buildNotification(content))
        } catch (t: Throwable) {
            FileLog.w("TgWsProxyService: notification update failed: ${t.message}")
        }
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                return
            }
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "TgWsProxy::ServiceWakeLock"
            ).apply {
                setReferenceCounted(false)
                acquire(WAKELOCK_TIMEOUT_MS)
            }
        } catch (t: Throwable) {
            FileLog.w("TgWsProxyService: failed to acquire WakeLock: ${t.message}")
        }
    }

    private fun refreshWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            wakeLock?.let {
                if (it.isHeld) {
                    it.release()
                }
            }
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "TgWsProxy::ServiceWakeLock"
            ).apply {
                setReferenceCounted(false)
                acquire(WAKELOCK_TIMEOUT_MS)
            }
        } catch (t: Throwable) {
            FileLog.w("TgWsProxyService: failed to refresh WakeLock: ${t.message}")
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let {
                if (it.isHeld) {
                    it.release()
                }
            }
        } catch (t: Throwable) {
            FileLog.w("TgWsProxyService: failed to release WakeLock: ${t.message}")
        }
        wakeLock = null
    }

    private fun formatRunningText(port: Int): String {
        return if (port > 0) "Running on 127.0.0.1:$port" else "Running"
    }

    private fun extractStat(stats: String, key: String): String {
        val idx = stats.indexOf(key)
        if (idx == -1) return "0B"
        val start = idx + key.length
        val end = stats.indexOf(' ', start)
        return if (end == -1) stats.substring(start) else stats.substring(start, end)
    }

    private fun parseHumanBytes(raw: String): Double {
        val num = raw.replace(Regex("[^0-9.]"), "").toDoubleOrNull() ?: 0.0
        val upper = raw.uppercase(Locale.US)
        return when {
            upper.endsWith("TB") || upper.endsWith("T") -> num * 1024.0 * 1024.0 * 1024.0 * 1024.0
            upper.endsWith("GB") || upper.endsWith("G") -> num * 1024.0 * 1024.0 * 1024.0
            upper.endsWith("MB") || upper.endsWith("M") -> num * 1024.0 * 1024.0
            upper.endsWith("KB") || upper.endsWith("K") -> num * 1024.0
            else -> num
        }
    }

    private fun formatBytes(bytes: Double): String {
        if (bytes < 1024.0) return String.format(Locale.US, "%.0fB", bytes)
        if (bytes < 1024.0 * 1024.0) return String.format(Locale.US, "%.1fKB", bytes / 1024.0)
        if (bytes < 1024.0 * 1024.0 * 1024.0) return String.format(Locale.US, "%.1fMB", bytes / (1024.0 * 1024.0))
        return String.format(Locale.US, "%.2fGB", bytes / (1024.0 * 1024.0 * 1024.0))
    }

    override fun onDestroy() {
        stopInProgress = true
        commandJob?.cancel()
        statsJob?.cancel()
        wakeLockJob?.cancel()
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.exteragram.messenger.proxy.tgws.START"
        const val ACTION_STOP = "com.exteragram.messenger.proxy.tgws.STOP"
        const val ACTION_RESTART = "com.exteragram.messenger.proxy.tgws.RESTART"
        const val EXTRA_OPEN_PROXY = "open_proxy"

        const val CHANNEL_ID = "tgwsproxy_channel"
        private const val NOTIFICATION_ID = 1443

        private const val REQ_STOP = 100
        private const val REQ_OPEN = 101
        private const val REQ_RESTART = 102

        private const val WAKELOCK_TIMEOUT_MS = 30L * 60 * 1000
        private const val WAKELOCK_REFRESH_MS = 25L * 60 * 1000
        private const val STATS_UPDATE_MS = 3_000L
        private const val ERROR_STOP_DELAY_MS = 3_000L
    }
}
