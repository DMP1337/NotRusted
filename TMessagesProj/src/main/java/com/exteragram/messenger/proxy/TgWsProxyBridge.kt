package com.exteragram.messenger.proxy

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.Keep
import androidx.core.content.ContextCompat
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Serialized JNI bridge & lifecycle state machine for libtgwsproxy.so.
 */
@Keep
object TgWsProxyBridge {

    enum class State {
        STOPPED,
        STARTING,
        RUNNING,
        STOPPING
    }

    data class StartResult(
        val ok: Boolean,
        val boundPort: Int,
        val secretWithPrefix: String,
        val error: String? = null
    )

    fun interface StateListener {
        fun onStateChanged(state: State, boundPort: Int, secretWithPrefix: String)
    }

    @Volatile
    @JvmStatic
    var nativeLoaded: Boolean = false
        private set

    @Volatile
    @JvmStatic
    var loadError: String? = null
        private set

    @Volatile
    private var state: State = State.STOPPED

    @Volatile
    private var boundHost: String = TgWsProxyConfig.DEFAULT_BIND_IP

    @Volatile
    private var boundPort: Int = 0

    @Volatile
    private var secretWithPrefix: String = ""

    @Volatile
    private var runningConfig: TgWsProxyConfig? = null

    private val commandLock = Any()
    private val inCommandThread = ThreadLocal<Boolean>()
    private val commandExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread({
            inCommandThread.set(true)
            r.run()
        }, "TgWsProxyBridge-Cmd").apply {
            isDaemon = true
        }
    }

    private val listeners = CopyOnWriteArraySet<StateListener>()

    init {
        try {
            System.loadLibrary("tgwsproxy")
            nativeLoaded = true
            loadError = null
        } catch (t: Throwable) {
            nativeLoaded = false
            loadError = t.message ?: t.javaClass.simpleName
            FileLog.e("TgWsProxyBridge: failed to load libtgwsproxy.so", t)
        }
    }

    // --- 16 JNI exports matching native/tgwsproxy/src/jni_bridge.rs ---

    private external fun nativeStartProxy(
        host: String,
        port: Int,
        dcIps: String,
        secret: String,
        verbose: Int
    ): Int

    private external fun nativeStopProxy(): Int
    private external fun nativeSetPoolSize(size: Int)
    private external fun nativeSetBufferSizeKb(kb: Int)
    private external fun nativeSetCfProxyCacheDir(cacheDir: String)
    private external fun nativeSetCfProxyConfig(enabled: Int, priority: Int, userDomain: String)
    private external fun nativeSetCfWorkerDomains(domains: String)
    private external fun nativeSetFakeTlsDomain(domain: String)
    private external fun nativeSetDisableSecure(enabled: Int)
    private external fun nativeSetForceTestDc(enabled: Int)
    private external fun nativeSetProxyProtocol(enabled: Int)
    private external fun nativeSetSecret(secret: String)
    private external fun nativeGetSecretWithPrefix(): String
    private external fun nativeGetStats(): String
    private external fun nativeGetLogs(): String
    private external fun nativeClearLogs()

    // --- Public State & Query API ---

    @JvmStatic
    fun getState(): State = state

    @JvmStatic
    fun getBoundHost(): String = boundHost

    @JvmStatic
    fun getBoundPort(): Int = boundPort

    @JvmStatic
    fun getSecretWithPrefix(): String = secretWithPrefix

    @JvmStatic
    fun getStats(): String {
        if (!nativeLoaded) {
            return ""
        }
        return try {
            nativeGetStats()
        } catch (t: Throwable) {
            FileLog.e(t)
            ""
        }
    }

    @JvmStatic
    fun getLogs(): String {
        if (!nativeLoaded) {
            return ""
        }
        return try {
            nativeGetLogs()
        } catch (t: Throwable) {
            FileLog.e(t)
            ""
        }
    }

    @JvmStatic
    fun clearLogs() {
        if (!nativeLoaded) {
            return
        }
        try {
            nativeClearLogs()
        } catch (t: Throwable) {
            FileLog.e(t)
        }
    }

    @JvmStatic
    fun addListener(listener: StateListener) {
        listeners.add(listener)
    }

    @JvmStatic
    fun removeListener(listener: StateListener) {
        listeners.remove(listener)
    }

    // --- Serialized Lifecycle Commands ---

    @JvmStatic
    @JvmOverloads
    fun ensureStarted(
        context: Context,
        config: TgWsProxyConfig = TgWsProxyConfig.load(context),
        startService: Boolean = true
    ): StartResult {
        val appContext = context.applicationContext ?: context
        val result = runSerialized {
            startInternal(appContext, config, startService)
        }
        if (result.ok) {
            propagateBuiltInProxyInfo(result)
        }
        return result
    }

    @JvmStatic
    @JvmOverloads
    fun stop(context: Context? = ApplicationLoader.applicationContext): Int {
        val appContext = context?.applicationContext ?: ApplicationLoader.applicationContext
        return runSerialized {
            stopInternal(appContext, stopService = true)
        }
    }

    @JvmStatic
    @JvmOverloads
    fun stopAsync(context: Context? = ApplicationLoader.applicationContext) {
        val appContext = context?.applicationContext ?: ApplicationLoader.applicationContext
        if (inCommandThread.get() == true) {
            stopInternal(appContext, stopService = true)
            return
        }
        commandExecutor.execute {
            synchronized(commandLock) {
                stopInternal(appContext, stopService = true)
            }
        }
    }

    @JvmStatic
    fun reconfigure(context: Context, config: TgWsProxyConfig): StartResult {
        val appContext = context.applicationContext ?: context
        val result = runSerialized {
            if (config.port !in TgWsProxyConfig.MIN_PORT..TgWsProxyConfig.MAX_PORT) {
                return@runSerialized StartResult(false, 0, "", "Invalid port: ${config.port}")
            }
            val cleanConfig = config.sanitized()
            TgWsProxyConfig.save(appContext, cleanConfig)
            if (state == State.RUNNING || state == State.STARTING) {
                stopInternal(appContext, stopService = false)
                startInternal(appContext, cleanConfig, startService = true)
            } else {
                StartResult(
                    ok = true,
                    boundPort = cleanConfig.port,
                    secretWithPrefix = formatSecretWithPrefix(cleanConfig)
                )
            }
        }
        if (result.ok) {
            propagateBuiltInProxyInfo(result)
        }
        return result
    }

    private fun propagateBuiltInProxyInfo(result: StartResult) {
        if (ApplicationLoader.applicationContext == null || result.boundPort <= 0) {
            return
        }
        try {
            ProxyController.getInstance().updateBuiltInTgWsProxy(
                result.boundPort,
                result.secretWithPrefix
            )
        } catch (t: Throwable) {
            FileLog.e("TgWsProxyBridge: failed to propagate ProxyInfo", t)
        }
    }

    private fun <T> runSerialized(block: () -> T): T {
        if (inCommandThread.get() == true) {
            synchronized(commandLock) {
                return block()
            }
        }
        return commandExecutor.submit<T> {
            synchronized(commandLock) {
                block()
            }
        }.get()
    }

    private fun startInternal(
        context: Context,
        rawConfig: TgWsProxyConfig,
        startService: Boolean
    ): StartResult {
        if (!nativeLoaded) {
            val err = loadError ?: "libtgwsproxy.so is not loaded"
            return StartResult(false, 0, "", err)
        }

        if (rawConfig.port !in TgWsProxyConfig.MIN_PORT..TgWsProxyConfig.MAX_PORT) {
            return StartResult(false, 0, "", "Invalid port: ${rawConfig.port}")
        }
        val config = rawConfig.sanitized()

        if (state == State.RUNNING && runningConfig == config && boundPort > 0) {
            if (startService) {
                startForegroundServiceSafely(context)
            }
            return StartResult(true, boundPort, secretWithPrefix)
        }

        if (state != State.STOPPED) {
            stopInternal(context, stopService = false)
        }

        val bindIp = config.bindIp
        boundHost = bindIp
        updateState(State.STARTING, 0, "")
        var targetPort = config.port

        val bindAddress = try {
            InetAddress.getByName(bindIp)
        } catch (t: Throwable) {
            updateState(State.STOPPED, 0, "")
            return StartResult(false, 0, "", "Invalid bind IP '$bindIp': ${t.message}")
        }

        if (!isPortAvailable(bindAddress, targetPort)) {
            // Attempt to clean up any orphaned native session before falling back.
            try {
                nativeStopProxy()
            } catch (t: Throwable) {
                FileLog.e(t)
            }
            if (!isPortAvailable(bindAddress, targetPort)) {
                if (config.autoPortFallback) {
                    val fallbackPort = findEphemeralPort(bindAddress)
                    if (fallbackPort <= 0) {
                        updateState(State.STOPPED, 0, "")
                        return StartResult(false, 0, "", "Port $targetPort is busy and ephemeral fallback failed")
                    }
                    targetPort = fallbackPort
                } else {
                    updateState(State.STOPPED, 0, "")
                    return StartResult(false, 0, "", "Port $targetPort is already in use")
                }
            }
        }

        try {
            applyNativeConfig(context, config)
            var rc = nativeStartProxy(
                bindIp,
                targetPort,
                config.dcIps,
                config.secret,
                if (config.verbose) 1 else 0
            )
            if (rc == -1) {
                // Native state was still marked running; reset and retry once.
                nativeStopProxy()
                rc = nativeStartProxy(
                    bindIp,
                    targetPort,
                    config.dcIps,
                    config.secret,
                    if (config.verbose) 1 else 0
                )
            }
            if (rc == -3 && config.autoPortFallback) {
                val retryPort = findEphemeralPort(bindAddress)
                if (retryPort > 0) {
                    targetPort = retryPort
                    rc = nativeStartProxy(
                        bindIp,
                        targetPort,
                        config.dcIps,
                        config.secret,
                        if (config.verbose) 1 else 0
                    )
                }
            }

            if (rc != 0) {
                updateState(State.STOPPED, 0, "")
                return StartResult(false, 0, "", "nativeStartProxy failed with code $rc")
            }

            val fullSecret = nativeGetSecretWithPrefix().ifEmpty { formatSecretWithPrefix(config) }
            runningConfig = config
            updateState(State.RUNNING, targetPort, fullSecret)

            if (startService) {
                startForegroundServiceSafely(context)
            }

            return StartResult(true, targetPort, fullSecret)
        } catch (t: Throwable) {
            FileLog.e("TgWsProxyBridge: start failed", t)
            runningConfig = null
            updateState(State.STOPPED, 0, "")
            return StartResult(false, 0, "", t.message ?: t.javaClass.simpleName)
        }
    }

    private fun stopInternal(context: Context?, stopService: Boolean): Int {
        if (state == State.STOPPED) {
            if (stopService && context != null) {
                stopServiceSafely(context)
            }
            return 0
        }

        updateState(State.STOPPING, boundPort, secretWithPrefix)

        if (nativeLoaded) {
            try {
                val rc = nativeStopProxy()
                if (rc != 0 && rc != -1) {
                    FileLog.w("TgWsProxyBridge: nativeStopProxy returned $rc")
                }
            } catch (t: Throwable) {
                FileLog.e("TgWsProxyBridge: nativeStopProxy error", t)
            }
        }

        runningConfig = null
        updateState(State.STOPPED, 0, "")

        if (stopService && context != null) {
            stopServiceSafely(context)
        }
        return 0
    }

    private fun applyNativeConfig(context: Context, config: TgWsProxyConfig) {
        nativeSetPoolSize(config.poolSize)
        nativeSetBufferSizeKb(config.bufferSizeKb)
        nativeSetCfProxyCacheDir(context.cacheDir.absolutePath)
        nativeSetCfProxyConfig(
            if (config.cfProxyEnabled) 1 else 0,
            if (config.cfProxyPriority) 1 else 0,
            config.customCfDomains
        )
        nativeSetCfWorkerDomains(config.cfWorkerDomains)
        nativeSetFakeTlsDomain(config.fakeTlsDomain)
        nativeSetDisableSecure(if (config.disableSecure) 1 else 0)
        nativeSetForceTestDc(if (config.forceTestDc) 1 else 0)
        nativeSetProxyProtocol(if (config.proxyProtocol) 1 else 0)
        nativeSetSecret(config.secret)
    }

    private fun isPortAvailable(bindAddress: InetAddress, port: Int): Boolean {
        return try {
            ServerSocket().use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(bindAddress, port))
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun findEphemeralPort(bindAddress: InetAddress): Int {
        return try {
            ServerSocket(0, 1, bindAddress).use { socket ->
                socket.reuseAddress = true
                socket.localPort
            }
        } catch (t: Throwable) {
            FileLog.e("TgWsProxyBridge: ephemeral port probe failed", t)
            0
        }
    }

    private fun startForegroundServiceSafely(context: Context) {
        try {
            val intent = Intent(context, TgWsProxyService::class.java).apply {
                action = TgWsProxyService.ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        } catch (t: Throwable) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && t is ForegroundServiceStartNotAllowedException) {
                FileLog.w("TgWsProxyBridge: ForegroundServiceStartNotAllowedException starting TgWsProxyService")
            } else if (t is IllegalStateException) {
                FileLog.w("TgWsProxyBridge: IllegalStateException starting TgWsProxyService: ${t.message}")
            } else {
                FileLog.e("TgWsProxyBridge: failed to start TgWsProxyService", t)
            }
        }
    }

    private fun stopServiceSafely(context: Context) {
        try {
            context.stopService(Intent(context, TgWsProxyService::class.java))
        } catch (t: Throwable) {
            FileLog.e("TgWsProxyBridge: failed to stop TgWsProxyService", t)
        }
    }

    private fun updateState(newState: State, newPort: Int, newSecret: String) {
        state = newState
        boundPort = newPort
        secretWithPrefix = newSecret
        for (listener in listeners) {
            try {
                listener.onStateChanged(newState, newPort, newSecret)
            } catch (t: Throwable) {
                FileLog.e(t)
            }
        }
    }

    private fun formatSecretWithPrefix(config: TgWsProxyConfig): String {
        val domain = config.fakeTlsDomain.trim()
        if (domain.isEmpty()) {
            return "dd${config.secret}"
        }
        val bytes = domain.toByteArray(StandardCharsets.UTF_8)
        val sb = StringBuilder(2 + config.secret.length + bytes.size * 2)
        sb.append("ee").append(config.secret)
        for (b in bytes) {
            sb.append(String.format("%02x", b.toInt() and 0xFF))
        }
        return sb.toString()
    }
}
