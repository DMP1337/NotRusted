package com.exteragram.messenger.plugins.security

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.telegram.messenger.FileLog
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

internal class SignedGrantPreferences private constructor(
    private val delegate: SharedPreferences,
    private val grantKeyFilter: (String) -> Boolean,
) : SharedPreferences {

    private val verified = ConcurrentHashMap<String, Boolean>()
    private val reported = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var key: SecretKey? = null

    @Volatile
    private var unavailable = false

    private fun key(): SecretKey? {
        val current = key
        if (current != null || unavailable) {
            return current
        }
        synchronized(this) {
            if (key != null || unavailable) {
                return key
            }
            try {
                val keyStore = KeyStore.getInstance("AndroidKeyStore")
                keyStore.load(null)
                val existed = keyStore.containsAlias(KEY_ALIAS)
                key = if (existed) {
                    keyStore.getKey(KEY_ALIAS, null) as? SecretKey
                } else {
                    createKey()
                }
                if (!existed && key != null) {
                    seal(delegate.getBoolean(KEY_SEALED, false))
                }
            } catch (t: Throwable) {
                unavailable = true
                FileLog.e("SignedGrantPreferences: keystore unavailable, grants stay unsigned", t)
            }
            return key
        }
    }

    private fun seal(wasSealed: Boolean) {
        val editor = delegate.edit()
        var count = 0
        for ((name, value) in delegate.all) {
            if (name.startsWith(SIG_PREFIX) || !isGrant(name)) {
                continue
            }
            if (wasSealed) {
                editor.remove(name).remove(SIG_PREFIX + name)
            } else {
                val signature = sign(name, value)
                if (signature != null) {
                    editor.putString(SIG_PREFIX + name, signature)
                }
            }
            count++
        }
        editor.putBoolean(KEY_SEALED, true).commit()
        if (wasSealed) {
            FileLog.e("SignedGrantPreferences: signing key is gone, dropped $count plugin grant records")
        } else {
            FileLog.d("SignedGrantPreferences: signed $count plugin grant records")
        }
    }

    private fun isGrant(name: String): Boolean = grantKeyFilter(name)

    private fun sign(name: String, value: Any?): String? {
        return try {
            val secret = key() ?: return null
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(secret)
            val digest = mac.doFinal(payload(name, value).toByteArray(StandardCharsets.UTF_8))
            Base64.encodeToString(digest, Base64.NO_WRAP)
        } catch (t: Throwable) {
            FileLog.e("SignedGrantPreferences: cannot sign $name", t)
            null
        }
    }

    private fun valid(name: String, value: Any?): Boolean {
        if (value == null || !isGrant(name) || key() == null) {
            return true
        }
        val signature = delegate.getString(SIG_PREFIX + name, null)
        if (signature == null) {
            report(name)
            return false
        }
        val cacheKey = payload(name, value) + '\u0000' + signature
        verified[cacheKey]?.let { return it }
        val expected = sign(name, value)
        val ok = expected != null && MessageDigest.isEqual(
            expected.toByteArray(StandardCharsets.UTF_8),
            signature.toByteArray(StandardCharsets.UTF_8),
        )
        verified[cacheKey] = ok
        if (!ok) {
            report(name)
        }
        return ok
    }

    private fun report(name: String) {
        if (reported.add(name)) {
            FileLog.e("SignedGrantPreferences: ignoring unsigned or tampered record $name")
        }
    }

    override fun getAll(): MutableMap<String, *> {
        val out = HashMap<String, Any?>()
        for ((name, value) in delegate.all) {
            if (name.startsWith(SIG_PREFIX)) {
                continue
            }
            if (valid(name, value)) {
                out[name] = value
            }
        }
        return out
    }

    override fun getString(name: String, defValue: String?): String? {
        val value = delegate.getString(name, null)
        return if (value != null && valid(name, value)) value else defValue
    }

    override fun getStringSet(name: String, defValues: MutableSet<String>?): MutableSet<String>? {
        return if (isGrant(name)) defValues else delegate.getStringSet(name, defValues)
    }

    override fun getInt(name: String, defValue: Int): Int {
        if (!delegate.contains(name)) {
            return defValue
        }
        val value = delegate.getInt(name, defValue)
        return if (valid(name, value)) value else defValue
    }

    override fun getLong(name: String, defValue: Long): Long {
        if (!delegate.contains(name)) {
            return defValue
        }
        val value = delegate.getLong(name, defValue)
        return if (valid(name, value)) value else defValue
    }

    override fun getFloat(name: String, defValue: Float): Float {
        if (!delegate.contains(name)) {
            return defValue
        }
        val value = delegate.getFloat(name, defValue)
        return if (valid(name, value)) value else defValue
    }

    override fun getBoolean(name: String, defValue: Boolean): Boolean {
        if (!delegate.contains(name)) {
            return defValue
        }
        val value = delegate.getBoolean(name, defValue)
        return if (valid(name, value)) value else defValue
    }

    override fun contains(name: String): Boolean {
        if (!delegate.contains(name)) {
            return false
        }
        if (!isGrant(name)) {
            return true
        }
        val value = delegate.all[name]
        return valid(name, value)
    }

    override fun edit(): SharedPreferences.Editor = SignedEditor(delegate.edit())

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
        delegate.registerOnSharedPreferenceChangeListener(listener)
    }

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
        delegate.unregisterOnSharedPreferenceChangeListener(listener)
    }

    private inner class SignedEditor(
        private val editor: SharedPreferences.Editor,
    ) : SharedPreferences.Editor {

        private fun signed(name: String, value: Any): SharedPreferences.Editor {
            if (isGrant(name)) {
                val signature = sign(name, value)
                if (signature != null) {
                    editor.putString(SIG_PREFIX + name, signature)
                    verified[payload(name, value) + '\u0000' + signature] = true
                } else {
                    editor.remove(SIG_PREFIX + name)
                }
            }
            return this
        }

        override fun putString(name: String, value: String?): SharedPreferences.Editor {
            editor.putString(name, value)
            return if (value == null) remove(name) else signed(name, value)
        }

        override fun putStringSet(
            name: String,
            values: MutableSet<String>?,
        ): SharedPreferences.Editor {
            if (!isGrant(name)) {
                editor.putStringSet(name, values)
            }
            return this
        }

        override fun putInt(name: String, value: Int): SharedPreferences.Editor {
            editor.putInt(name, value)
            return signed(name, value)
        }

        override fun putLong(name: String, value: Long): SharedPreferences.Editor {
            editor.putLong(name, value)
            return signed(name, value)
        }

        override fun putFloat(name: String, value: Float): SharedPreferences.Editor {
            editor.putFloat(name, value)
            return signed(name, value)
        }

        override fun putBoolean(name: String, value: Boolean): SharedPreferences.Editor {
            editor.putBoolean(name, value)
            return signed(name, value)
        }

        override fun remove(name: String): SharedPreferences.Editor {
            editor.remove(name)
            if (isGrant(name)) {
                editor.remove(SIG_PREFIX + name)
            }
            return this
        }

        override fun clear(): SharedPreferences.Editor {
            editor.clear()
            editor.putBoolean(KEY_SEALED, true)
            return this
        }

        override fun commit(): Boolean = editor.commit()

        override fun apply() {
            editor.apply()
        }
    }

    companion object {
        private const val KEY_ALIAS = "rustgram_plugin_grants_v1"
        private const val SIG_PREFIX = "sig:"
        private const val KEY_SEALED = "sealed_v1"

        @JvmStatic
        fun wrap(store: SharedPreferences, isGrantKey: (String) -> Boolean): SharedPreferences {
            return SignedGrantPreferences(store, isGrantKey)
        }

        @JvmStatic
        fun warmUp(store: SharedPreferences?) {
            if (store is SignedGrantPreferences) {
                store.all
            }
        }

        @Throws(Exception::class)
        private fun createKey(): SecretKey {
            val generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_HMAC_SHA256,
                "AndroidKeyStore",
            )
            generator.init(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN).build(),
            )
            return generator.generateKey()
        }

        private fun payload(name: String, value: Any?): String {
            val type = when (value) {
                is Boolean -> "b"
                is Int -> "i"
                is Long -> "l"
                is Float -> "f"
                else -> "s"
            }
            return "$name\u0000$type\u0000$value"
        }
    }
}
