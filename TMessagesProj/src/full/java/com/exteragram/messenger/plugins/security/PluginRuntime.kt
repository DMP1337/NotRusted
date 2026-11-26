package com.exteragram.messenger.plugins.security

/**
 * Tracks which plugin is currently executing on the calling thread for Java-side
 * security checks, plus nested Python callback depth from dynamic proxies.
 */
object PluginRuntime {

    private val CURRENT = ThreadLocal<String?>()
    private val PYTHON_DEPTH = ThreadLocal<IntArray?>()

    /** Enter plugin execution context; returns the previous plugin id for [exit]. */
    @JvmStatic
    fun enter(pluginId: String?): String? {
        val previous = CURRENT.get()
        CURRENT.set(pluginId)
        return previous
    }

    /** Restore the previous plugin id returned by [enter]. Passing null clears it. */
    @JvmStatic
    fun exit(previous: String?) {
        if (previous == null) {
            CURRENT.remove()
        } else {
            CURRENT.set(previous)
        }
    }

    /** Currently executing plugin id on this thread, or null. */
    @JvmStatic
    fun current(): String? = CURRENT.get()

    /** Enter a Python callback invoked from Java (e.g. dynamic proxy). */
    @JvmStatic
    fun enterPython() {
        var depth = PYTHON_DEPTH.get()
        if (depth == null) {
            depth = IntArray(1)
            PYTHON_DEPTH.set(depth)
        }
        depth[0]++
    }

    @JvmStatic
    fun exitPython() {
        val depth = PYTHON_DEPTH.get() ?: return
        if (--depth[0] <= 0) {
            PYTHON_DEPTH.remove()
        }
    }

    /** Whether a Python callback is currently active on this thread. */
    @JvmStatic
    fun isPythonActive(): Boolean {
        val depth = PYTHON_DEPTH.get()
        return depth != null && depth[0] > 0
    }
}
