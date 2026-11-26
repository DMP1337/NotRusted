/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

*/

package com.exteragram.messenger.plugins.utils

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.core.content.edit
import com.exteragram.messenger.plugins.Plugin
import com.exteragram.messenger.plugins.PluginsConstants
import com.exteragram.messenger.plugins.PluginsController
import com.exteragram.messenger.plugins.pip.PipController
import com.exteragram.messenger.plugins.security.PluginRuntime
import com.exteragram.messenger.pluginsEngine
import com.exteragram.messenger.pluginsSafeMode
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.LocaleController
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.LaunchActivity
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.system.exitProcess

class PluginsWatchdog(private val controller: PluginsController) {

    class ExecutionInfo(
        val pluginId: String,
        val mainEnterNanos: Long,
        val startNanos: Long,
    ) {
        @Volatile
        var markerWritten: Boolean = false
    }

    private class Frame(
        val pluginId: String,
        val mainEnterNanos: Long,
        val previousRuntime: String?,
    )

    private val executingPlugins = ConcurrentHashMap<Thread, ExecutionInfo>()
    private val frozenExecutions = ConcurrentHashMap<Thread, ExecutionInfo>()
    private val frames = ThreadLocal.withInitial { ArrayDeque<Frame>() }

    private val mainThreadNanos = ConcurrentHashMap<String, AtomicLong>()
    private val overBudgetWindows = ConcurrentHashMap<String, AtomicInteger>()
    private val loggedSlow = ConcurrentHashMap.newKeySet<String>()
    private val alertedSlow = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var scheduler: ScheduledExecutorService? = null

    @Volatile
    private var budgetSweep: ScheduledFuture<*>? = null

    @Volatile
    private var executionSweep: ScheduledFuture<*>? = null

    @Volatile
    private var lastActivityNanos: Long = 0L

    private val mainThread: Thread = Looper.getMainLooper().thread

    @Volatile
    private var markerFile: RandomAccessFile? = null

    @Volatile
    private var persistedMarker: String? = null

    @Volatile
    private var pendingMarkerClear: ScheduledFuture<*>? = null

    @Volatile
    private var dying: Boolean = false

    private val markerLock = Any()

    @Synchronized
    fun start() {
        val existing = scheduler
        if (existing == null || existing.isShutdown) {
            scheduler = ScheduledThreadPoolExecutor(1) { r ->
                Thread(r, "plugins-watchdog").apply { isDaemon = true }
            }.apply {
                removeOnCancelPolicy = true
            }
        }
        lastActivityNanos = System.nanoTime()
        ensureSweeping()
    }

    @Synchronized
    private fun ensureSweeping() {
        val active = scheduler ?: return
        if (budgetSweep == null) {
            try {
                budgetSweep = active.scheduleWithFixedDelay(
                    ::sweepMainThreadBudget,
                    MAIN_BUDGET_WINDOW_MS,
                    MAIN_BUDGET_WINDOW_MS,
                    TimeUnit.MILLISECONDS,
                )
                executionSweep = active.scheduleWithFixedDelay(
                    ::sweepExecutions,
                    EXECUTION_SWEEP_MS,
                    EXECUTION_SWEEP_MS,
                    TimeUnit.MILLISECONDS,
                )
            } catch (_: RejectedExecutionException) {
            }
        }
    }

    @Synchronized
    private fun stopSweepingIfIdle(now: Long) {
        if (executingPlugins.isNotEmpty() || now - lastActivityNanos < IDLE_STOP_NANOS) {
            return
        }
        budgetSweep?.cancel(false)
        budgetSweep = null
        executionSweep?.cancel(false)
        executionSweep = null
    }

    @Synchronized
    fun stop() {
        budgetSweep?.cancel(false)
        budgetSweep = null
        executionSweep?.cancel(false)
        executionSweep = null
        mainThreadNanos.clear()
        overBudgetWindows.clear()
        loggedSlow.clear()
        alertedSlow.clear()
        scheduler?.shutdownNow()
        scheduler = null
        for (info in frozenExecutions.values) {
            controller.plugins[info.pluginId]?.setNotResponding(false)
        }
        frozenExecutions.clear()
        executingPlugins.clear()
        synchronized(markerLock) {
            pendingMarkerClear?.cancel(false)
            pendingMarkerClear = null
            if (persistedMarker != null && !dying) {
                try {
                    markerFile?.setLength(0)
                    persistedMarker = null
                } catch (t: Throwable) {
                    FileLog.e("PluginsWatchdog: cannot clear crash marker", t)
                }
            }
            try {
                markerFile?.close()
            } catch (_: Throwable) {
            }
            markerFile = null
        }
    }

    fun onPluginExecutionStarted(pluginId: String?) {
        notePluginEnter(pluginId, false)
    }

    fun onPluginExecutionFinished(pluginId: String?) {
        notePluginExit(pluginId)
    }

    @JvmOverloads
    fun notePluginEnter(pluginId: String?, risky: Boolean = false) {
        if (pluginId == null) {
            return
        }
        val previousRuntime = PluginRuntime.enter(pluginId)
        val thread = Thread.currentThread()
        val now = System.nanoTime()
        val mainEnter = if (thread === mainThread) now else 0L

        val stack = frames.get()!!
        stack.push(Frame(pluginId, mainEnter, previousRuntime))

        if (stack.size == 1) {
            val info = ExecutionInfo(pluginId, mainEnter, now)
            executingPlugins[thread] = info
            lastActivityNanos = now
            if (budgetSweep == null && scheduler != null) {
                ensureSweeping()
            }

            val wasFrozen = frozenExecutions.remove(thread)
            if (wasFrozen != null) {
                if (wasFrozen.pluginId == pluginId) {
                    frozenExecutions[thread] = info
                } else {
                    notifyRecoveredIfLastFrozen(wasFrozen.pluginId)
                }
            }
        }

        if (risky) {
            noteMarker(pluginId)
            executingPlugins[thread]?.let { it.markerWritten = true }
        }
    }

    fun notePluginExit(pluginId: String?) {
        if (pluginId == null) {
            return
        }
        val stack = frames.get()!!
        val frame = stack.peek()
        if (frame == null || frame.pluginId != pluginId) {
            return
        }
        stack.pop()
        PluginRuntime.exit(frame.previousRuntime)

        if (frame.mainEnterNanos != 0L) {
            mainThreadNanos.computeIfAbsent(pluginId) { AtomicLong() }
                .addAndGet(System.nanoTime() - frame.mainEnterNanos)
        }
        if (stack.isNotEmpty()) {
            return
        }

        val thread = Thread.currentThread()
        executingPlugins.remove(thread)
        lastActivityNanos = System.nanoTime()
        val wasFrozen = frozenExecutions.remove(thread)
        if (wasFrozen != null) {
            notifyRecoveredIfLastFrozen(wasFrozen.pluginId)
        }
        scheduleMarkerClear()
    }

    fun onAppBackgrounded() {
        clearMarkerNow()
    }

    fun noteHealthy(pluginId: String?) {
        if (pluginId.isNullOrEmpty()) {
            return
        }
        val key = PluginsConstants.KEY_WATCHDOG_STRIKES_PREFIX + pluginId
        val prefs = controller.preferences
        if (prefs.getInt(key, 0) != 0) {
            prefs.edit { remove(key) }
        }
    }

    private fun sweepMainThreadBudget() {
        for ((pluginId, counter) in mainThreadNanos.entries) {
            val spent = counter.getAndSet(0L)
            val streak = overBudgetWindows.computeIfAbsent(pluginId) { AtomicInteger() }
            if (spent < MAIN_BUDGET_NANOS) {
                streak.set(0)
                continue
            }
            if (streak.incrementAndGet() < SLOW_WINDOWS_BEFORE_ALERT) {
                continue
            }
            streak.set(0)
            val millis = spent / 1_000_000L
            if (loggedSlow.add(pluginId)) {
                FileLog.e("PluginsWatchdog: plugin $pluginId is holding the main thread for ${millis}ms per second")
            }
            val activity = currentActivity()
            if (activity != null && alertedSlow.add(pluginId)) {
                showSlowingDownAlert(pluginId, activity, millis)
            }
        }
    }

    private fun sweepExecutions() {
        val now = System.nanoTime()
        for ((thread, info) in executingPlugins.entries) {
            if (!thread.isAlive) {
                executingPlugins.remove(thread, info)
                if (frozenExecutions.remove(thread) != null) {
                    notifyRecoveredIfLastFrozen(info.pluginId)
                }
                continue
            }
            val ageMs = (now - info.startNanos) / 1_000_000L
            if (!info.markerWritten && ageMs >= MARKER_AFTER_MS) {
                info.markerWritten = true
                noteMarker(info.pluginId)
            }
            if (ageMs < FREEZE_TIMEOUT_SECONDS * 1000L) {
                continue
            }
            if (frozenExecutions.putIfAbsent(thread, info) != null) {
                continue
            }
            controller.plugins[info.pluginId]?.setNotResponding(true)
            FileLog.e("PluginsWatchdog: plugin ${info.pluginId} is not responding on ${thread.name}")
            NotificationCenter.getGlobalInstance()
                .postNotificationNameOnUIThread(NotificationCenter.pluginIsNotResponding, info.pluginId)
            showNotRespondingAlert(info.pluginId, currentActivity())
        }
        stopSweepingIfIdle(now)
    }

    private fun notifyRecoveredIfLastFrozen(pluginId: String) {
        if (frozenExecutions.values.any { it.pluginId == pluginId }) {
            return
        }
        controller.plugins[pluginId]?.setNotResponding(false)
        NotificationCenter.getGlobalInstance()
            .postNotificationNameOnUIThread(NotificationCenter.pluginIsNotResponding, pluginId)
    }

    fun isNotResponding(pluginId: String?): Boolean {
        if (pluginId == null) {
            return false
        }
        return frozenExecutions.values.any { it.pluginId == pluginId }
    }

    // ---------- crash attribution marker ----------

    private fun markerPath(): File? {
        val dir = controller.pluginsDir
        return File(dir, MARKER_FILE)
    }

    private fun noteMarker(pluginId: String) {
        synchronized(markerLock) {
            pendingMarkerClear?.let {
                it.cancel(false)
                pendingMarkerClear = null
            }
            if (pluginId == persistedMarker) {
                return
            }
            try {
                var file = markerFile
                if (file == null) {
                    val path = markerPath() ?: return
                    path.parentFile?.let { if (!it.exists()) it.mkdirs() }
                    file = RandomAccessFile(path, "rw")
                    markerFile = file
                }
                val bytes = pluginId.toByteArray(StandardCharsets.UTF_8)
                file.seek(0)
                file.write(bytes)
                file.setLength(bytes.size.toLong())
                persistedMarker = pluginId
            } catch (t: Throwable) {
                FileLog.e("PluginsWatchdog: cannot write crash marker", t)
                try {
                    markerFile?.close()
                } catch (_: Throwable) {
                }
                markerFile = null
            }
        }
    }

    private fun scheduleMarkerClear() {
        synchronized(markerLock) {
            if (persistedMarker == null) {
                return
            }
            val executor = scheduler
            if (executor == null) {
                clearMarkerNow()
                return
            }
            val pending = pendingMarkerClear
            if (pending != null && !pending.isDone) {
                return
            }
            try {
                pendingMarkerClear = executor.schedule({
                    if (executingPlugins.isEmpty()) {
                        clearMarkerNow()
                    }
                }, IDLE_CLEAR_DELAY_MS, TimeUnit.MILLISECONDS)
            } catch (_: RejectedExecutionException) {
                clearMarkerNow()
            }
        }
    }

    private fun clearMarkerNow() {
        synchronized(markerLock) {
            if (persistedMarker == null || dying) {
                return
            }
            try {
                markerFile?.setLength(0)
                persistedMarker = null
            } catch (t: Throwable) {
                FileLog.e("PluginsWatchdog: cannot clear crash marker", t)
            }
        }
    }

    fun recoverAfterCrash(): String? {
        val prefs = controller.preferences
        val path = markerPath()
        if (path == null || !path.isFile || path.length() == 0L) {
            return null
        }
        var crashed: String? = null
        try {
            RandomAccessFile(path, "r").use { file ->
                val len = minOf(file.length(), 256L).toInt()
                val bytes = ByteArray(len)
                file.readFully(bytes)
                crashed = String(bytes, StandardCharsets.UTF_8).trim()
            }
        } catch (t: Throwable) {
            FileLog.e("PluginsWatchdog: cannot read crash marker", t)
        }
        path.delete()
        val culprit = crashed
        if (culprit.isNullOrEmpty()) {
            return null
        }
        val strikeKey = PluginsConstants.KEY_WATCHDOG_STRIKES_PREFIX + culprit
        val strikes = prefs.getInt(strikeKey, 0) + 1
        if (strikes < CRASH_STRIKES_BEFORE_DISABLE) {
            prefs.edit { putInt(strikeKey, strikes) }
            FileLog.e(
                "PluginsWatchdog: plugin $culprit was active when the process died ($strikes/$CRASH_STRIKES_BEFORE_DISABLE), keeping it enabled",
            )
            return null
        }
        prefs.edit {
            remove(strikeKey)
            putBoolean(PluginsController.PREF_PLUGIN_ENABLED_KEY_PREFIX + culprit, false)
            putString(PluginsConstants.KEY_WATCHDOG_CRASHED, culprit)
        }
        FileLog.e(
            "PluginsWatchdog: plugin $culprit active during $CRASH_STRIKES_BEFORE_DISABLE process deaths, disabled",
        )
        return culprit
    }

    fun handlePluginError(pluginId: String?, t: Throwable) {
        FileLog.e("PluginsWatchdog: plugin $pluginId threw", t)
    }

    fun forceDisablePlugin(pluginId: String, activity: Activity?) {
        disablePluginPref(pluginId)
        clearMarkerNow()
        restartApp(activity)
    }

    fun forceDeletePlugin(pluginId: String, activity: Activity?) {
        disablePluginPref(pluginId)
        clearMarkerNow()
        PluginsController.setPluginPinned(pluginId, false)
        controller.cleanupPlugin(pluginId)
        controller.clearSecurityState(pluginId)
        try {
            PipController.uninstallDependencies(pluginId)
        } catch (e: Exception) {
            FileLog.e("Failed to uninstall dependencies for frozen plugin $pluginId", e)
        }
        controller.clearPluginSettingsPreferences(pluginId, true)
        File(controller.pluginsDir, "$pluginId.py").delete()
        controller.plugins.remove(pluginId)
        controller.notifyPluginsChanged()
        restartApp(activity)
    }

    private fun disablePluginPref(pluginId: String) {
        controller.preferences.edit {
            putBoolean(PluginsController.PREF_PLUGIN_ENABLED_KEY_PREFIX + pluginId, false)
        }
    }

    private fun restartApp(activity: Activity?) {
        AndroidUtilities.runOnUIThread({
            if (activity != null) {
                val pm: PackageManager = activity.packageManager
                val intent: Intent? = pm.getLaunchIntentForPackage(activity.packageName)
                activity.finishAffinity()
                if (intent != null) {
                    activity.startActivity(intent)
                }
            }
            exitProcess(0)
        }, 200)
    }

    fun isWarningMuted(pluginId: String?): Boolean {
        return pluginId != null &&
            controller.preferences.getBoolean(PluginsConstants.KEY_WATCHDOG_MUTED_PREFIX + pluginId, false)
    }

    fun setWarningMuted(pluginId: String?, muted: Boolean) {
        if (pluginId == null) {
            return
        }
        val key = PluginsConstants.KEY_WATCHDOG_MUTED_PREFIX + pluginId
        if (muted) {
            controller.preferences.edit { putBoolean(key, true) }
        } else {
            controller.preferences.edit { remove(key) }
            alertedSlow.remove(pluginId)
        }
    }

    private fun displayNameOf(pluginId: String): String {
        return controller.plugins[pluginId]?.getDisplayName() ?: pluginId
    }

    fun showNotRespondingAlert(pluginId: String?, activity: Activity?) {
        if (activity == null || pluginId == null || isWarningMuted(pluginId)) {
            return
        }
        val displayName = displayNameOf(pluginId)
        AndroidUtilities.runOnUIThread {
            try {
                AlertDialog.Builder(activity)
                    .setTitle(resolveString("PluginNotRespondingTitle", "Plugin is not responding"))
                    .setMessage(
                        resolveString(
                            "PluginNotRespondingMessage",
                            "Plugin \"%1\$s\" is not responding. Disable it?",
                            displayName,
                        ),
                    )
                    .setPositiveButton(
                        resolveString("PluginDisable", LocaleController.getString(R.string.Disable)),
                    ) { _, _ -> forceDisablePlugin(pluginId, activity) }
                    .setNeutralButton(
                        resolveString("PluginWatchdogMute", "Mute"),
                    ) { _, _ -> muteFromDialog(pluginId, displayName) }
                    .setNegativeButton(LocaleController.getString(R.string.Cancel), null)
                    .show()
            } catch (t: Throwable) {
                FileLog.e("PluginsWatchdog: cannot show not-responding alert", t)
            }
        }
    }

    fun showSlowingDownAlert(pluginId: String?, activity: Activity?, millisPerSecond: Long) {
        if (activity == null || pluginId == null || isWarningMuted(pluginId)) {
            return
        }
        val displayName = displayNameOf(pluginId)
        AndroidUtilities.runOnUIThread {
            try {
                AlertDialog.Builder(activity)
                    .setTitle(resolveString("PluginSlowingDownTitle", "Plugin is slowing down the app"))
                    .setMessage(
                        resolveString(
                            "PluginSlowingDownMessage",
                            "Plugin \"%1\$s\" is holding the main thread (%2\$d ms/s).",
                            displayName,
                            millisPerSecond,
                        ),
                    )
                    .setPositiveButton(
                        resolveString("PluginDisable", LocaleController.getString(R.string.Disable)),
                    ) { _, _ -> controller.setPluginEnabled(pluginId, false, null) }
                    .setNeutralButton(
                        resolveString("PluginWatchdogMute", "Mute"),
                    ) { _, _ -> muteFromDialog(pluginId, displayName) }
                    .setNegativeButton(LocaleController.getString(R.string.Cancel), null)
                    .show()
            } catch (t: Throwable) {
                FileLog.e("PluginsWatchdog: cannot show slowing-down alert", t)
            }
        }
    }

    private fun muteFromDialog(pluginId: String, displayName: String) {
        setWarningMuted(pluginId, true)
        val fragment = LaunchActivity.getLastFragment() ?: return
        BulletinFactory.of(fragment)
            .createSimpleBulletin(
                R.raw.chats_infotip,
                resolveString("PluginWatchdogMuted", "Watchdog alerts muted for \"%1\$s\"", displayName),
            )
            .show()
    }

    fun getMainThreadMillis(pluginId: String?): Long {
        val counter = if (pluginId == null) null else mainThreadNanos[pluginId]
        return if (counter == null) 0L else counter.get() / 1_000_000L
    }

    fun recordUncaught(error: Throwable) {
        val culprit = findPluginInTrace(error, controller.plugins.keys)
        if (culprit != null) {
            dying = true
            synchronized(markerLock) {
                persistedMarker = null
            }
            noteMarker(culprit)
            FileLog.e("PluginsWatchdog: uncaught exception thrown through plugin $culprit")
            return
        }
        if (!pluginsEngine || pluginsSafeMode) {
            return
        }
        if (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime() < EARLY_CRASH_WINDOW_MS) {
            val prefs = controller.preferences
            val crashes = prefs.getInt(PluginsConstants.KEY_WATCHDOG_EARLY_CRASHES, 0) + 1
            prefs.edit(commit = true) {
                putInt(PluginsConstants.KEY_WATCHDOG_EARLY_CRASHES, crashes)
            }
        }
    }

    fun consumeEarlyCrashLoop(): Boolean {
        val prefs = controller.preferences
        val crashes = prefs.getInt(PluginsConstants.KEY_WATCHDOG_EARLY_CRASHES, 0)
        if (crashes < EARLY_CRASHES_BEFORE_SAFE_MODE) {
            return false
        }
        prefs.edit { remove(PluginsConstants.KEY_WATCHDOG_EARLY_CRASHES) }
        return true
    }

    fun scheduleEarlyCrashReset() {
        val alive = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()
        AndroidUtilities.runOnUIThread({
            val prefs = controller.preferences
            if (prefs.contains(PluginsConstants.KEY_WATCHDOG_EARLY_CRASHES)) {
                prefs.edit { remove(PluginsConstants.KEY_WATCHDOG_EARLY_CRASHES) }
            }
        }, maxOf(0L, EARLY_CRASH_WINDOW_MS - alive))
    }

    fun consumeAutoSafeMode(): Boolean {
        val prefs = controller.preferences
        if (!prefs.getBoolean(PluginsConstants.KEY_SAFE_MODE_AUTO, false)) {
            return false
        }
        prefs.edit { remove(PluginsConstants.KEY_SAFE_MODE_AUTO) }
        return true
    }

    fun consumeCrashedPlugin(): String? {
        val prefs = controller.preferences
        val id = prefs.getString(PluginsConstants.KEY_WATCHDOG_CRASHED, null)
        if (id != null) {
            prefs.edit { remove(PluginsConstants.KEY_WATCHDOG_CRASHED) }
        }
        return id
    }

    fun getExecutingPlugins(): Map<Thread, ExecutionInfo> = executingPlugins

    companion object {
        private const val FREEZE_TIMEOUT_SECONDS = 5
        private const val IDLE_CLEAR_DELAY_MS = 2000L
        private const val MARKER_AFTER_MS = 1000L
        private const val MARKER_FILE = ".watchdog"
        private const val CRASH_STRIKES_BEFORE_DISABLE = 2

        private const val MAIN_BUDGET_WINDOW_MS = 1000L
        private const val EXECUTION_SWEEP_MS = 500L
        private const val MAIN_BUDGET_NANOS = 250L * 1_000_000L
        private const val SLOW_WINDOWS_BEFORE_ALERT = 3
        private const val EARLY_CRASH_WINDOW_MS = 15000L
        private const val EARLY_CRASHES_BEFORE_SAFE_MODE = 3
        private const val IDLE_STOP_NANOS = 5_000_000_000L
        private const val ELYX_NAMESPACE = "ElyxPlugins."
        private const val FALLBACK_MODULE_PREFIX = "extera_plugin_"

        private fun currentActivity(): Activity? {
            return try {
                LaunchActivity.getLastFragment()?.parentActivity
            } catch (_: Throwable) {
                null
            }
        }

        private fun resolveString(resName: String, fallback: String, vararg args: Any?): String {
            val ctx = ApplicationLoader.applicationContext
            val id = ctx?.resources?.getIdentifier(resName, "string", ctx.packageName) ?: 0
            val template = if (id != 0) LocaleController.getString(id) else fallback
            return if (args.isEmpty()) template else String.format(Locale.US, template, *args)
        }

        @JvmStatic
        fun findPluginInTrace(error: Throwable?, pluginIds: Collection<String>): String? {
            var depth = 0
            var t = error
            while (t != null && depth < 10) {
                var outermost: String? = null
                for (element in t.stackTrace) {
                    val className = element.className ?: continue
                    if (!className.startsWith("<python>.")) {
                        continue
                    }
                    val id = pluginIdForModule(className.substring("<python>.".length), pluginIds)
                    if (id != null) {
                        outermost = id
                    }
                }
                if (outermost != null) {
                    return outermost
                }
                t = t.cause
                depth++
            }
            return null
        }

        @JvmStatic
        fun pluginIdForModule(module: String, pluginIds: Collection<String>): String? {
            if (module.startsWith(ELYX_NAMESPACE)) {
                val rest = module.substring(ELYX_NAMESPACE.length)
                val dot = rest.indexOf('.')
                val id = if (dot >= 0) rest.substring(0, dot) else rest
                return if (pluginIds.contains(id)) id else null
            }
            val dot = module.indexOf('.')
            val top = if (dot >= 0) module.substring(0, dot) else module
            if (pluginIds.contains(top)) {
                return top
            }
            if (top.startsWith(FALLBACK_MODULE_PREFIX)) {
                val sanitized = top.substring(FALLBACK_MODULE_PREFIX.length)
                for (id in pluginIds) {
                    if (id == sanitized || id.replace(Regex("[^0-9A-Za-z_]"), "_") == sanitized) {
                        return id
                    }
                }
            }
            return null
        }

        @JvmStatic
        fun onUncaughtException(error: Throwable) {
            PluginsController.onUncaughtException(error)
        }

        @JvmStatic
        fun consumeStartupNotice(): String? {
            val controller = PluginsController.peekInstance() ?: return null
            val watchdog = controller.watchdog
            if (watchdog.consumeAutoSafeMode()) {
                return resolveString(
                    "PluginsAutoSafeMode",
                    "Plugins Safe Mode enabled after repeated crashes",
                )
            }
            val crashed = watchdog.consumeCrashedPlugin()
            if (crashed != null) {
                return resolveString(
                    "PluginsCrashedMessage",
                    "Plugin \"%1\$s\" was disabled after crashing",
                    watchdog.displayNameOf(crashed),
                )
            }
            return null
        }

        @JvmStatic
        fun showNotRespondingAlert(plugin: Plugin) {
            val fragment = LaunchActivity.getSafeLastFragment() ?: return
            val activity = fragment.parentActivity
            val builder = AlertDialog.Builder(activity, fragment.resourceProvider)
                .setTitle(
                    LocaleController.formatString(
                        R.string.PluginIsNotRespondingAlert,
                        plugin.getName(),
                    ),
                )
                .setItems(
                    arrayOf(
                        LocaleController.getString(R.string.WaitMore),
                        LocaleController.getString(R.string.Disable),
                        LocaleController.getString(R.string.Delete),
                    ),
                    intArrayOf(
                        R.drawable.msg_recent,
                        R.drawable.msg_block,
                        R.drawable.msg_delete,
                    ),
                ) { _, which ->
                    if (which == 1) {
                        PluginsController.getInstance().watchdog.forceDisablePlugin(
                            plugin.getId(),
                            activity,
                        )
                    } else if (which == 2) {
                        PluginsController.getInstance().watchdog.forceDeletePlugin(
                            plugin.getId(),
                            activity,
                        )
                    }
                }

            val dialog = builder.create()
            dialog.show()
            dialog.setItemColor(
                dialog.itemsCount - 1,
                Theme.getColor(Theme.key_text_RedBold),
                Theme.getColor(Theme.key_text_RedRegular),
            )
        }
    }
}
