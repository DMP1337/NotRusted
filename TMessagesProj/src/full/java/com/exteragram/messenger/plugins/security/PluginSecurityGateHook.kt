package com.exteragram.messenger.plugins.security

/**
 * Decouples permission/trust store mutations from runtime sink-gate enforcement
 * (wired by PluginSinkGate in Sub-Task 3B).
 */
object PluginSecurityGateHook {
    @JvmField
    @Volatile
    var refuseFromPluginHook: ((String, Boolean) -> Boolean)? = null

    @JvmStatic
    fun refuseFromPlugin(what: String, allowTrusted: Boolean): Boolean {
        return refuseFromPluginHook?.invoke(what, allowTrusted) ?: false
    }
}
