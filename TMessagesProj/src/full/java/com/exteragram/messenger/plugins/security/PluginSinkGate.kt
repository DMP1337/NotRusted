package com.exteragram.messenger.plugins.security

import com.exteragram.messenger.plugins.PluginsConstants
import com.exteragram.messenger.plugins.PluginsController
import com.exteragram.messenger.plugins.PythonPluginsEngine
import com.exteragram.messenger.plugins.utils.PluginsWatchdog
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import org.telegram.messenger.FileLog
import java.io.File
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.net.ConnectException
import java.net.Socket
import java.net.URL
import java.util.Locale

/**
 * Java-side sink gate for operations invisible to PEP 578 Python audit hooks
 * (e.g. Chaquopy Java proxies calling Runtime.exec, URL.openConnection,
 * SendMessagesHelper, ConnectionsManager, Class.forName, DexClassLoader, etc.).
 *
 * Checks only run when [PluginRuntime] marks the calling thread (or when a
 * Python callback proxy is active on the stack); normal app calls pay only a
 * ThreadLocal read.
 */
object PluginSinkGate {

    @Volatile
    private var installed = false

    private val INSIDE = ThreadLocal<Boolean?>()

    private val DENIED_CLASSES = arrayOf(
        "java.lang.ProcessBuilder",
        "java.lang.Process",
        "com.exteragram.messenger.plugins.security.",
        "com.exteragram.messenger.plugins.utils.PluginsWatchdog",
        "com.exteragram.hook.",
    )

    private val CODE_LOADING_CLASSES = arrayOf(
        "de.robv.android.xposed.",
        "dalvik.system.DexClassLoader",
        "dalvik.system.PathClassLoader",
        "dalvik.system.InMemoryDexClassLoader",
        "dalvik.system.BaseDexClassLoader",
        "java.security.KeyStore",
        "android.security.keystore.",
    )

    private val NETWORK_CLASSES = arrayOf(
        "java.net.URL",
        "java.net.Socket",
        "java.net.HttpURLConnection",
        "java.net.URLConnection",
        "java.net.DatagramSocket",
        "java.net.ServerSocket",
        "javax.net.ssl.",
        "okhttp3.",
        "org.apache.http.",
        "java.nio.channels.SocketChannel",
        "java.nio.channels.DatagramChannel",
    )

    private val SEND_SINKS = arrayOf(
        arrayOf("sendMessage", "send a message"),
        arrayOf("prepareSendingText", "send a message"),
        arrayOf("prepareSendingMedia", "send media"),
        arrayOf("prepareSendingPhoto", "send a photo"),
        arrayOf("prepareSendingVideo", "send a video"),
        arrayOf("prepareSendingDocument", "send a file"),
        arrayOf("prepareSendingDocuments", "send files"),
        arrayOf("prepareSendingAudioDocuments", "send audio"),
        arrayOf("prepareSendingLocation", "send a location"),
        arrayOf("sendCurrentLocation", "send a location"),
        arrayOf("prepareSendingPoll", "send a poll"),
        arrayOf("prepareSendingArticle", "send an article"),
        arrayOf("prepareSendingBotContextResult", "send an inline bot result"),
        arrayOf("sendSticker", "send a sticker"),
        arrayOf("sendGame", "send a game"),
        arrayOf("sendScreenshotMessage", "send a screenshot notice"),
        arrayOf("retrySendMessage", "resend a message"),
        arrayOf("editMessage", "edit a message"),
        arrayOf("editRichMessage", "edit a message"),
    )

    private val ACCOUNT_NAMESPACES = arrayOf("TL_auth_", "TL_account_")
    private val PAYMENT_NAMESPACES = arrayOf("TL_payments_", "TL_stars_")

    private val SENSITIVE_ACCOUNT_READS = hashSetOf(
        "getAuthorizations",
        "getPassword",
        "getTmpPassword",
        "getAuthorizationForm",
        "getWebAuthorizations",
        "getAllSecureValues",
        "getSecureValue",
        "getPasswordSettings",
    )

    private val ROUTINE_ACCOUNT_WRITES = hashSetOf(
        "updateStatus",
        "updateNotifySettings",
        "updateDeviceLocked",
    )

    private val READ_VERBS = arrayOf("get", "search", "check", "resolve", "read", "fetch")

    @JvmStatic
    @Synchronized
    fun install() {
        PluginSecurityGateHook.refuseFromPluginHook = ::refuseFromPlugin
        if (installed) {
            return
        }
        installed = true
        var ok = 0
        ok += hookDeny(Runtime::class.java, "exec", "run a shell command", "process")
        ok += hookDeny(ProcessBuilder::class.java, "start", "start a process", "process")
        ok += hookDeny(ProcessBuilder::class.java, "startPipeline", "start a process", "process")
        ok += hookNativeLoad()
        ok += hookNetwork(URL::class.java, "openConnection", "open a network connection")
        ok += hookNetwork(Socket::class.java, "connect", "connect to the network")
        ok += hookOverlayWindows()
        ok += hookClassResolution()
        ok += hookMessengerSinks()
        ok += hookGrantStore()
        ok += hookPythonCallbacks()
        FileLog.d("PluginSinkGate: $ok hooks installed")
    }

    // ---------- sinks ----------

    private fun hookDeny(owner: Class<*>, methodName: String, what: String, category: String): Int {
        return hookAll(owner, methodName, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val pluginId = enterCheck() ?: return
                try {
                    deny(
                        pluginId,
                        "${owner.name}.$methodName",
                        category,
                        describe(param),
                        "$what is never available to plugins",
                        param,
                    )
                } finally {
                    leaveCheck()
                }
            }
        })
    }

    private fun hookNetwork(owner: Class<*>, methodName: String, what: String): Int {
        return hookAll(owner, methodName, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val pluginId = enterCheck() ?: return
                try {
                    val detail = if (param.thisObject is URL) {
                        param.thisObject.toString()
                    } else {
                        describe(param)
                    }
                    if (PluginPermissions.check(pluginId, PluginPermissions.NETWORK)) {
                        PluginAuditJournal.record(pluginId, "${owner.name}.$methodName", "network", detail, true)
                        return
                    }
                    deny(
                        pluginId,
                        "${owner.name}.$methodName",
                        "network",
                        detail,
                        "missing the 'network' permission ($what)",
                        param,
                    )
                } finally {
                    leaveCheck()
                }
            }
        })
    }

    /**
     * Class resolution gate.
     * Only hooks Class.forName(String, boolean, ClassLoader) — NEVER hook
     * ClassLoader.loadClass (causes ART DefineClass recursion -> SIGSEGV).
     */
    private fun hookClassResolution(): Int {
        val hook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val args = param.args
                if (args == null || args.isEmpty() || args[0] !is String) {
                    return
                }
                val pluginId = enterCheck() ?: return
                try {
                    checkClass(pluginId, args[0] as String, param)
                } finally {
                    leaveCheck()
                }
            }

            private fun checkClass(pluginId: String, name: String, param: MethodHookParam) {
                val event = param.method?.name ?: "forName"
                for (denied in DENIED_CLASSES) {
                    if (matchesClassName(name, denied)) {
                        val trace = StringBuilder().apply {
                            append("DENY ").append(pluginId).append(' ').append(name).append('\n')
                            for (element in Thread.currentThread().stackTrace) {
                                append("    ").append(element).append('\n')
                            }
                        }
                        android.util.Log.w("megafork-gate", trace.toString())
                        deny(
                            pluginId,
                            event,
                            "reflection",
                            name,
                            "class $name is never available to plugins",
                            param,
                        )
                        return
                    }
                }
                for (loader in CODE_LOADING_CLASSES) {
                    if (matchesClassName(name, loader)) {
                        if (!PluginPermissions.check(pluginId, PluginPermissions.HOOKS)) {
                            deny(pluginId, event, "native", name, "missing the 'hooks' permission", param)
                        } else {
                            PluginAuditJournal.record(pluginId, event, "native", name, true)
                        }
                        return
                    }
                }
                for (prefix in NETWORK_CLASSES) {
                    if (!matchesClassName(name, prefix)) {
                        continue
                    }
                    if (!PluginPermissions.check(pluginId, PluginPermissions.NETWORK)) {
                        deny(pluginId, event, "network", name, "missing the 'network' permission", param)
                    } else {
                        PluginAuditJournal.record(pluginId, event, "network", name, true)
                    }
                    return
                }
            }
        }
        return hookExact(
            Class::class.java,
            "forName",
            hook,
            String::class.java,
            Boolean::class.javaPrimitiveType!!,
            ClassLoader::class.java,
        )
    }

    private fun hookNativeLoad(): Int {
        val hook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val pluginId = enterCheck() ?: return
                try {
                    val event = "Runtime.${param.method.name}"
                    val reason = allowNativeLoadReason(param)
                    if (reason != null) {
                        PluginAuditJournal.record(pluginId, event, "native", "${describe(param)} ($reason)", true)
                        return
                    }
                    if (PluginPermissions.has(pluginId, PluginPermissions.NATIVE)) {
                        PluginAuditJournal.record(pluginId, event, "native", "${describe(param)} (granted)", true)
                        return
                    }
                    deny(
                        pluginId,
                        event,
                        "native",
                        describe(param),
                        "loading a native library needs the 'native' permission, available only on the trusted level",
                        param,
                    )
                } finally {
                    leaveCheck()
                }
            }
        }
        var count = hookAll(Runtime::class.java, "load0", hook)
        count += hookAll(Runtime::class.java, "loadLibrary0", hook)
        return count
    }

    private fun allowNativeLoadReason(param: XC_MethodHook.MethodHookParam): String? {
        val args = param.args
        val types = (param.method as? Method)?.parameterTypes
        if (args != null) {
            for (i in args.indices) {
                val arg = args[i]
                if (arg is Class<*>) {
                    if (arg.classLoader == null) {
                        return "platform class ${arg.name}"
                    }
                    break
                }
                if (arg is ClassLoader) {
                    break
                }
                if (arg == null && types != null && i < types.size && ClassLoader::class.java.isAssignableFrom(types[i])) {
                    return "boot class loader"
                }
            }
        }
        for (element in Thread.currentThread().stackTrace) {
            if ("<clinit>" == element.methodName) {
                return "static initializer of ${element.className}"
            }
        }
        return null
    }

    private fun hookMessengerSinks(): Int {
        var count = 0
        for (sink in SEND_SINKS) {
            count += hookByName("org.telegram.messenger.SendMessagesHelper", sink[0], PluginPermissions.MESSAGES_SEND)
        }
        count += hookConnectionsManager()
        count += hookCodeLoaders()
        count += hookWebView()
        count += hookIndirectDownloads()
        return count
    }

    private fun hookGrantStore(): Int {
        val owner = classForName("android.app.ContextImpl") ?: return 0
        val hook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val args = param.args
                if (args == null || args.isEmpty()) {
                    return
                }
                val target = args[0]
                val settingsOwner = foreignSettingsOwner(target)
                if (!PluginGrantStore.isStore(target) && settingsOwner == null) {
                    return
                }
                val pluginId = enterCheck() ?: return
                try {
                    if (settingsOwner != null) {
                        if (settingsOwner != pluginId && !PluginPermissions.has(pluginId, PluginPermissions.HOOKS)) {
                            deny(
                                pluginId,
                                "${owner.name}.${param.method.name}",
                                "settings",
                                settingsOwner,
                                "settings of other plugins are not available",
                                param,
                            )
                        }
                    } else if (!PluginGrantStore.isOwnCall()) {
                        deny(
                            pluginId,
                            "${owner.name}.${param.method.name}",
                            "settings",
                            target.toString(),
                            "plugin permissions are not available to plugins",
                            param,
                        )
                    }
                } finally {
                    leaveCheck()
                }
            }
        }
        return hookAll(owner, "getSharedPreferences", hook) +
            hookAll(owner, "deleteSharedPreferences", hook)
    }

    private fun foreignSettingsOwner(target: Any?): String? {
        var name = when (target) {
            is String -> target
            is File -> target.name
            else -> return null
        }
        if (!name.startsWith(PluginsConstants.SETTINGS_PREFS_PREFIX)) {
            return null
        }
        if (name.endsWith(".xml")) {
            name = name.substring(0, name.length - 4)
        }
        return name.substring(PluginsConstants.SETTINGS_PREFS_PREFIX.length)
    }

    private fun hookCodeLoaders(): Int {
        var count = 0
        for (className in CODE_LOADING_CLASSES) {
            val owner = classForName(className) ?: continue
            try {
                for (constructor in owner.declaredConstructors) {
                    try {
                        XposedBridge.hookMethod(
                            constructor,
                            object : XC_MethodHook() {
                                override fun beforeHookedMethod(param: MethodHookParam) {
                                    val pluginId = enterCheck() ?: return
                                    try {
                                        if (PluginPermissions.check(pluginId, PluginPermissions.HOOKS)) {
                                            PluginAuditJournal.record(
                                                pluginId,
                                                "loadDex",
                                                "native",
                                                className,
                                                true,
                                                if (className == "dalvik.system.PathClassLoader") callerStack() else null,
                                            )
                                            return
                                        }
                                        deny(
                                            pluginId,
                                            "loadDex",
                                            "native",
                                            className,
                                            "missing the 'hooks' permission",
                                            param,
                                        )
                                    } finally {
                                        leaveCheck()
                                    }
                                }
                            },
                        )
                        count++
                    } catch (t: Throwable) {
                        FileLog.e("PluginSinkGate: hook failed for $constructor", t)
                    }
                }
            } catch (t: Throwable) {
                FileLog.e("PluginSinkGate: cannot hook constructors of $className", t)
            }
        }
        return count
    }

    private fun hookConnectionsManager(): Int {
        val owner = classForName("org.telegram.tgnet.ConnectionsManager") ?: return 0
        val targets = ArrayList<Member>()
        var widest: Method? = null
        try {
            for (method in owner.declaredMethods) {
                val name = method.name
                if ("sendRequestSync" == name) {
                    targets.add(method)
                } else if ("sendRequest" == name &&
                    (widest == null || method.parameterTypes.size > widest.parameterTypes.size)
                ) {
                    widest = method
                }
            }
        } catch (t: Throwable) {
            FileLog.e("PluginSinkGate: cannot enumerate ConnectionsManager.sendRequest", t)
            return 0
        }
        if (widest != null) {
            targets.add(widest)
        }
        return hookMembers(
            targets,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val pluginId = enterCheck() ?: return
                    try {
                        val request = if (param.args == null || param.args.isEmpty()) null else param.args[0]
                        val name = requestName(request)
                        val permission = requestPermission(name)
                        if (PluginPermissions.check(pluginId, permission)) {
                            PluginAuditJournal.record(pluginId, "sendRequest", "messages", name, true)
                            return
                        }
                        denySilently(
                            pluginId,
                            "sendRequest",
                            "messages",
                            name,
                            "missing the '$permission' permission",
                            param,
                        )
                    } finally {
                        leaveCheck()
                    }
                }
            },
        )
    }

    private fun hookWebView(): Int {
        val owner = classForName("android.webkit.WebView") ?: return 0
        val hook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val pluginId = enterCheck() ?: return
                try {
                    val url = if (param.args == null || param.args.isEmpty()) "" else param.args[0].toString()
                    if (!isRemoteUrl(url)) {
                        return
                    }
                    if (PluginPermissions.check(pluginId, PluginPermissions.NETWORK)) {
                        PluginAuditJournal.record(pluginId, "WebView.load", "network", url, true)
                        return
                    }
                    denySilently(pluginId, "WebView.load", "network", url, "missing the 'network' permission", param)
                } finally {
                    leaveCheck()
                }
            }
        }
        var count = hookAll(owner, "loadUrl", hook)
        count += hookAll(owner, "postUrl", hook)
        count += hookAll(owner, "loadDataWithBaseURL", hook)
        return count
    }

    private fun hookOverlayWindows(): Int {
        val owner = classForName("android.view.WindowManagerImpl") ?: return 0
        return hookAll(
            owner,
            "addView",
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!isSystemWindow(param)) {
                        return
                    }
                    val pluginId = enterCheck() ?: return
                    try {
                        if (PluginPermissions.check(pluginId, PluginPermissions.HOOKS)) {
                            PluginAuditJournal.record(pluginId, "WindowManager.addView", "overlay", describe(param), true)
                            return
                        }
                        deny(
                            pluginId,
                            "WindowManager.addView",
                            "overlay",
                            describe(param),
                            "missing the 'hooks' permission",
                            param,
                        )
                    } finally {
                        leaveCheck()
                    }
                }
            },
        )
    }

    private fun isSystemWindow(param: XC_MethodHook.MethodHookParam): Boolean {
        val args = param.args ?: return false
        if (args.size < 2 || args[1] !is android.view.WindowManager.LayoutParams) {
            return false
        }
        val type = (args[1] as android.view.WindowManager.LayoutParams).type
        return type >= android.view.WindowManager.LayoutParams.FIRST_SYSTEM_WINDOW &&
            type <= android.view.WindowManager.LayoutParams.LAST_SYSTEM_WINDOW
    }

    private fun hookIndirectDownloads(): Int {
        var count = 0
        count += hookRemoteUrlArgument("org.telegram.messenger.ImageLoader", "loadHttpFile", "download a file")
        count += hookRemoteUrlArgument("android.media.MediaPlayer", "setDataSource", "stream from the network")
        val downloads = classForName("android.app.DownloadManager")
        if (downloads != null) {
            count += hookAll(
                downloads,
                "enqueue",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val pluginId = enterCheck() ?: return
                        try {
                            if (PluginPermissions.check(pluginId, PluginPermissions.NETWORK)) {
                                PluginAuditJournal.record(pluginId, "DownloadManager.enqueue", "network", "", true)
                                return
                            }
                            denySilently(
                                pluginId,
                                "DownloadManager.enqueue",
                                "network",
                                "",
                                "missing the 'network' permission",
                                param,
                            )
                        } finally {
                            leaveCheck()
                        }
                    }
                },
            )
        }
        return count
    }

    private fun hookRemoteUrlArgument(className: String, methodName: String, what: String): Int {
        val owner = classForName(className) ?: return 0
        return hookAll(
            owner,
            methodName,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val pluginId = enterCheck() ?: return
                    try {
                        var url: String? = null
                        val args = param.args
                        if (args != null) {
                            for (arg in args) {
                                if (arg is String) {
                                    url = arg
                                    break
                                }
                            }
                        }
                        if (!isRemoteUrl(url)) {
                            return
                        }
                        if (PluginPermissions.check(pluginId, PluginPermissions.NETWORK)) {
                            PluginAuditJournal.record(pluginId, methodName, "network", url, true)
                            return
                        }
                        denySilently(
                            pluginId,
                            methodName,
                            "network",
                            url ?: "",
                            "missing the 'network' permission ($what)",
                            param,
                        )
                    } finally {
                        leaveCheck()
                    }
                }
            },
        )
    }

    private fun isRemoteUrl(url: String?): Boolean {
        if (url == null) {
            return false
        }
        val lower = url.trim().lowercase(Locale.ROOT)
        return lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("ws://") ||
            lower.startsWith("wss://") ||
            lower.startsWith("ftp://")
    }

    @JvmStatic
    fun requestName(request: Any?): String {
        if (request == null) {
            return ""
        }
        var name = request.javaClass.name
        name = name.substring(name.lastIndexOf('.') + 1).replace('$', '_')
        return if (name.startsWith("TLRPC_")) name.substring("TLRPC_".length) else name
    }

    @JvmStatic
    fun requestPermission(name: String): String {
        var namespace: String? = null
        for (prefix in ACCOUNT_NAMESPACES) {
            if (name.startsWith(prefix)) {
                namespace = prefix
            }
        }
        if (namespace != null) {
            val method = name.substring(namespace.length)
            if ("TL_auth_" == namespace) {
                return PluginPermissions.HOOKS
            }
            if (ROUTINE_ACCOUNT_WRITES.contains(method)) {
                return PluginPermissions.MESSAGES_SEND
            }
            if (method.startsWith("get") && !SENSITIVE_ACCOUNT_READS.contains(method)) {
                return PluginPermissions.MESSAGES_READ
            }
            return PluginPermissions.HOOKS
        }
        for (prefix in PAYMENT_NAMESPACES) {
            if (name.startsWith(prefix)) {
                return if (isReadVerb(name.substring(prefix.length))) {
                    PluginPermissions.MESSAGES_READ
                } else {
                    PluginPermissions.HOOKS
                }
            }
        }
        if (name.endsWith("_acceptUrlAuth") || name.endsWith("_requestUrlAuth") || name.endsWith("_editCreator")) {
            return PluginPermissions.HOOKS
        }
        val separator = name.indexOf('_', if (name.startsWith("TL_")) 3 else 0)
        val verb = if (separator < 0) name else name.substring(separator + 1)
        return if (isReadVerb(verb)) PluginPermissions.MESSAGES_READ else PluginPermissions.MESSAGES_SEND
    }

    private fun isReadVerb(method: String): Boolean {
        for (verb in READ_VERBS) {
            if (method.startsWith(verb)) {
                return true
            }
        }
        return false
    }

    private fun classForName(name: String): Class<*>? {
        return try {
            Class.forName(name, false, PluginSinkGate::class.java.classLoader)
        } catch (_: Throwable) {
            null
        }
    }

    private fun hookByName(className: String, methodName: String, permission: String): Int {
        val owner = classForName(className) ?: return 0
        return hookAll(
            owner,
            methodName,
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val pluginId = enterCheck() ?: return
                    try {
                        if (PluginPermissions.check(pluginId, permission)) {
                            PluginAuditJournal.record(
                                pluginId,
                                methodName,
                                categoryFor(permission),
                                describe(param),
                                true,
                            )
                            return
                        }
                        denySilently(
                            pluginId,
                            methodName,
                            categoryFor(permission),
                            describe(param),
                            "missing the '$permission' permission",
                            param,
                        )
                    } finally {
                        leaveCheck()
                    }
                }
            },
        )
    }

    private fun categoryFor(permission: String): String {
        return when (permission) {
            PluginPermissions.FILES -> "files"
            PluginPermissions.INTENTS -> "intents"
            else -> "messages"
        }
    }

    // ---------- Python proxy callbacks & infrastructure ----------

    private fun hookPythonCallbacks(): Int {
        val owner = classForName("com.chaquo.python.PyInvocationHandler") ?: return 0
        return hookAll(
            owner,
            "invoke",
            object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    PluginRuntime.enterPython()
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    PluginRuntime.exitPython()
                    val error = param.throwable ?: return
                    if (isStalePythonProxy(error)) {
                        FileLog.w(
                            "PluginSinkGate: dropped a callback into an unloaded plugin (${describeProxiedMethod(param)})",
                        )
                    } else {
                        reportCallbackError(param, error)
                    }
                    param.result = zeroValueFor(proxiedMethod(param))
                }
            },
        )
    }

    private fun reportCallbackError(param: XC_MethodHook.MethodHookParam, error: Throwable) {
        val where = describeProxiedMethod(param)
        if (isPermissionDenial(error)) {
            FileLog.w("PluginSinkGate: permission denied in $where: ${error.message}")
            return
        }
        val pluginId = PluginRuntime.current()
        if (pluginId != null) {
            val watchdog: PluginsWatchdog? = try {
                PluginsController.peekInstance()?.watchdog
            } catch (_: Throwable) {
                null
            }
            if (watchdog != null) {
                try {
                    watchdog.handlePluginError(pluginId, error)
                    return
                } catch (t: Throwable) {
                    FileLog.e("PluginSinkGate: watchdog.handlePluginError failed", t)
                }
            }
        }
        FileLog.e("PluginSinkGate: callback $where failed", error)
    }

    private fun isPermissionDenial(error: Throwable): Boolean {
        var current: Throwable? = error
        for (depth in 0 until 8) {
            if (current == null) {
                break
            }
            if (current is SecurityException) {
                return true
            }
            val message = current.message
            if (message != null && message.startsWith("PermissionError:")) {
                return true
            }
            val cause = current.cause
            current = if (cause === current) null else cause
        }
        return false
    }

    private fun isStalePythonProxy(error: Throwable): Boolean {
        var current: Throwable? = error
        for (depth in 0 until 8) {
            if (current == null) {
                break
            }
            val message = current.message
            if (message != null && (message.contains("_chaquopyGetDict") || message.contains("_chaquopySetDict"))) {
                return true
            }
            val cause = current.cause
            current = if (cause === current) null else cause
        }
        return false
    }

    private fun proxiedMethod(param: XC_MethodHook.MethodHookParam): Method? {
        val args = param.args
        return if (args != null && args.size > 1 && args[1] is Method) args[1] as Method else null
    }

    private fun describeProxiedMethod(param: XC_MethodHook.MethodHookParam): String {
        val method = proxiedMethod(param)
        return if (method == null) "unknown method" else "${method.declaringClass.name}.${method.name}"
    }

    private fun zeroValueFor(method: Method?): Any? {
        val type = method?.returnType
        if (type == null || !type.isPrimitive || type == Void.TYPE) {
            return null
        }
        return when (type) {
            Boolean::class.javaPrimitiveType -> false
            Char::class.javaPrimitiveType -> '\u0000'
            Byte::class.javaPrimitiveType -> 0.toByte()
            Short::class.javaPrimitiveType -> 0.toShort()
            Int::class.javaPrimitiveType -> 0
            Long::class.javaPrimitiveType -> 0L
            Float::class.javaPrimitiveType -> 0f
            else -> 0.0
        }
    }

    @JvmStatic
    fun allowDatabaseAccess(): Boolean {
        if (!installed || (PluginRuntime.current() == null && !PluginRuntime.isPythonActive())) {
            return true
        }
        val pluginId = enterCheck() ?: return true
        return try {
            if (PluginPermissions.check(pluginId, PluginPermissions.MESSAGES_READ)) {
                PluginAuditJournal.record(pluginId, "getDatabase", "messages", "", true)
                true
            } else if (PluginPermissions.isUnsafeMode()) {
                PluginAuditJournal.record(pluginId, "getDatabase", "messages", "", true)
                true
            } else {
                PluginAuditJournal.record(pluginId, "getDatabase", "messages", "", false)
                FileLog.w(
                    "PluginSinkGate: skipped getDatabase for plugin $pluginId — missing the '${PluginPermissions.MESSAGES_READ}' permission",
                )
                false
            }
        } finally {
            leaveCheck()
        }
    }

    @JvmStatic
    fun callingPlugin(): String? {
        if (PluginRuntime.current() == null && !PluginRuntime.isPythonActive()) {
            return null
        }
        val pluginId = enterCheck()
        if (pluginId != null) {
            leaveCheck()
        }
        return pluginId
    }

    @JvmStatic
    fun refuseForeign(targetPluginId: String?, what: String): Boolean {
        val pluginId = callingPlugin()
        if (pluginId == null || pluginId == targetPluginId) {
            return false
        }
        if (PluginPermissions.has(pluginId, PluginPermissions.HOOKS)) {
            return false
        }
        PluginAuditJournal.record(pluginId, what, "engine", targetPluginId.toString(), false)
        FileLog.w("PluginSinkGate: refused $what on $targetPluginId from plugin $pluginId")
        return true
    }

    @JvmStatic
    fun refuseFromPlugin(what: String, allowTrusted: Boolean): Boolean {
        val pluginId = callingPlugin() ?: return false
        if (allowTrusted && PluginPermissions.has(pluginId, PluginPermissions.HOOKS)) {
            return false
        }
        PluginAuditJournal.record(pluginId, what, "engine", "", false)
        FileLog.w("PluginSinkGate: refused $what from plugin $pluginId")
        return true
    }

    private fun enterCheck(): String? {
        if (INSIDE.get() == true) {
            return null
        }
        var pluginId = PluginRuntime.current()
        if (pluginId == null) {
            if (!PluginRuntime.isPythonActive()) {
                return null
            }
            INSIDE.set(true)
            pluginId = try {
                val pyEngine = PluginsController.getEngines()[PluginsConstants.PYTHON] as? PythonPluginsEngine
                pyEngine?.pluginFromPythonStack()
            } catch (_: Throwable) {
                null
            }
            if (pluginId == null) {
                INSIDE.remove()
                return null
            }
            return pluginId
        }
        INSIDE.set(true)
        return pluginId
    }

    private fun leaveCheck() {
        INSIDE.remove()
    }

    private fun hookExact(
        owner: Class<*>,
        methodName: String,
        hook: XC_MethodHook,
        vararg parameterTypes: Class<*>,
    ): Int {
        return try {
            val target: Member = owner.getDeclaredMethod(methodName, *parameterTypes)
            XposedBridge.hookMethod(target, hook)
            1
        } catch (t: Throwable) {
            FileLog.e("PluginSinkGate: hook failed for ${owner.name}.$methodName", t)
            0
        }
    }

    private fun hookAll(owner: Class<*>, methodName: String, hook: XC_MethodHook): Int {
        val targets = ArrayList<Member>()
        try {
            for (method in owner.declaredMethods) {
                if (method.name == methodName) {
                    targets.add(method)
                }
            }
        } catch (t: Throwable) {
            FileLog.e("PluginSinkGate: cannot enumerate ${owner.name}.$methodName", t)
            return 0
        }
        return hookMembers(targets, hook)
    }

    private fun hookMembers(targets: List<Member>, hook: XC_MethodHook): Int {
        var count = 0
        for (target in targets) {
            try {
                XposedBridge.hookMethod(target, hook)
                count++
            } catch (t: Throwable) {
                FileLog.e("PluginSinkGate: hook failed for $target", t)
            }
        }
        return count
    }

    private fun denySilently(
        pluginId: String,
        event: String,
        category: String,
        detail: String,
        reason: String,
        param: XC_MethodHook.MethodHookParam,
    ) {
        if (PluginPermissions.isUnsafeMode()) {
            PluginAuditJournal.record(pluginId, event, category, detail, true)
            return
        }
        PluginAuditJournal.record(pluginId, event, category, detail, false)
        FileLog.w("PluginSinkGate: skipped $event for plugin $pluginId — $reason")
        param.result = emptyResultFor(param)
    }

    private fun emptyResultFor(param: XC_MethodHook.MethodHookParam): Any? {
        return zeroValueFor(param.method as? Method)
    }

    private fun deny(
        pluginId: String,
        event: String,
        category: String,
        detail: String,
        reason: String,
        param: XC_MethodHook.MethodHookParam,
    ) {
        if (PluginPermissions.isUnsafeMode()) {
            PluginAuditJournal.record(pluginId, event, category, detail, true)
            return
        }
        PluginAuditJournal.record(pluginId, event, category, detail, false, callerStack())
        FileLog.w("PluginSinkGate: denied $event to plugin $pluginId — $reason")
        param.throwable = denialFor(event, category, pluginId, reason)
    }

    private fun callerStack(): String {
        val sb = StringBuilder()
        val stack = Thread.currentThread().stackTrace
        var printed = 0
        val selfPrefix = PluginSinkGate::class.java.name
        val journalPrefix = PluginAuditJournal::class.java.name
        for (element in stack) {
            val cls = element.className
            if (cls.startsWith("java.lang.Thread") || cls.startsWith(selfPrefix) || cls.startsWith(journalPrefix)) {
                continue
            }
            sb.append(element).append('\n')
            if (++printed >= 24) {
                break
            }
        }
        return sb.toString()
    }

    private fun denialFor(event: String, category: String, pluginId: String, reason: String): Throwable {
        val message = "plugin '$pluginId' cannot $event: $reason"
        if (category == "reflection" || event == "loadClass" || event == "forName") {
            return ClassNotFoundException(message)
        }
        if (category == "network") {
            return ConnectException(message)
        }
        return SecurityException(message)
    }

    @JvmStatic
    fun isCodeLoader(className: String?): Boolean {
        for (loader in CODE_LOADING_CLASSES) {
            if (matchesClassName(className, loader)) {
                return true
            }
        }
        return false
    }

    @JvmStatic
    fun matchesClassName(name: String?, pattern: String?): Boolean {
        if (name == null || pattern == null) {
            return false
        }
        return if (pattern.endsWith(".")) name.startsWith(pattern) else name == pattern
    }

    private fun describe(param: XC_MethodHook.MethodHookParam): String {
        val args = param.args
        if (args == null || args.isEmpty() || args[0] == null) {
            return ""
        }
        val first = args[0]
        if (first is Array<*>) {
            return if (first.isEmpty()) "" else first[0].toString()
        }
        return first.toString()
    }
}
