package com.exteragram.messenger.proxy

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom
import java.util.Locale

/**
 * Immutable configuration for the built-in Rust tg-ws-proxy engine,
 * persisted in SharedPreferences ("tgwsproxy_prefs").
 */
data class TgWsProxyConfig(
    val bindIp: String = DEFAULT_BIND_IP,
    val port: Int = DEFAULT_PORT,
    val autoPortFallback: Boolean = true,
    val secret: String = "",
    val poolSize: Int = DEFAULT_POOL_SIZE,
    val bufferSizeKb: Int = DEFAULT_BUFFER_SIZE_KB,
    val cfProxyEnabled: Boolean = true,
    val cfProxyPriority: Boolean = false,
    val customCfDomains: String = "",
    val cfWorkerDomains: String = "",
    val fakeTlsDomain: String = "",
    val disableSecure: Boolean = true,
    val forceTestDc: Boolean = false,
    val proxyProtocol: Boolean = false,
    val dcIps: String = "",
    val verbose: Boolean = false
) {

    fun sanitized(): TgWsProxyConfig {
        val cleanIp = bindIp.trim().ifEmpty { DEFAULT_BIND_IP }
        val cleanPort = port.coerceIn(MIN_PORT, MAX_PORT)
        val cleanPool = poolSize.coerceIn(MIN_POOL_SIZE, MAX_POOL_SIZE)
        val cleanBuf = bufferSizeKb.coerceIn(MIN_BUFFER_KB, MAX_BUFFER_KB)
        val cleanSecret = if (isValidSecret(secret)) {
            secret.lowercase(Locale.US)
        } else {
            generateRandomSecret()
        }
        return copy(
            bindIp = cleanIp,
            port = cleanPort,
            secret = cleanSecret,
            poolSize = cleanPool,
            bufferSizeKb = cleanBuf,
            customCfDomains = customCfDomains.trim(),
            cfWorkerDomains = cfWorkerDomains.trim(),
            fakeTlsDomain = fakeTlsDomain.trim(),
            dcIps = dcIps.trim()
        )
    }

    fun save(context: Context) {
        save(context, this)
    }

    companion object {
        const val PREFS_NAME = "tgwsproxy_prefs"
        const val DEFAULT_BIND_IP = "127.0.0.1"
        const val DEFAULT_PORT = 1443
        const val MIN_PORT = 1
        const val MAX_PORT = 65535
        const val DEFAULT_POOL_SIZE = 4
        const val MIN_POOL_SIZE = 0
        const val MAX_POOL_SIZE = 16
        const val DEFAULT_BUFFER_SIZE_KB = 256
        const val MIN_BUFFER_KB = 4
        const val MAX_BUFFER_KB = 4096

        private const val KEY_BIND_IP = "bind_ip"
        private const val KEY_PORT = "port"
        private const val KEY_AUTO_PORT_FALLBACK = "auto_port_fallback"
        private const val KEY_SECRET = "secret"
        private const val KEY_POOL_SIZE = "pool_size"
        private const val KEY_BUFFER_SIZE_KB = "buffer_size_kb"
        private const val KEY_CF_PROXY_ENABLED = "cf_proxy_enabled"
        private const val KEY_CF_PROXY_PRIORITY = "cf_proxy_priority"
        private const val KEY_CUSTOM_CF_DOMAINS = "custom_cf_domains"
        private const val KEY_CF_WORKER_DOMAINS = "cf_worker_domains"
        private const val KEY_FAKE_TLS_DOMAIN = "fake_tls_domain"
        private const val KEY_DISABLE_SECURE = "disable_secure"
        private const val KEY_FORCE_TEST_DC = "force_test_dc"
        private const val KEY_PROXY_PROTOCOL = "proxy_protocol"
        private const val KEY_DC_IPS = "dc_ips"
        private const val KEY_VERBOSE = "verbose"

        private val HEX_CHARS = "0123456789abcdef".toCharArray()
        private val secureRandom = SecureRandom()

        @JvmStatic
        fun isValidSecret(secret: String?): Boolean {
            if (secret == null || secret.length != 32) {
                return false
            }
            for (ch in secret) {
                val valid = (ch in '0'..'9') || (ch in 'a'..'f') || (ch in 'A'..'F')
                if (!valid) {
                    return false
                }
            }
            return true
        }

        @JvmStatic
        fun generateRandomSecret(): String {
            val bytes = ByteArray(16)
            secureRandom.nextBytes(bytes)
            val chars = CharArray(32)
            for (i in bytes.indices) {
                val b = bytes[i].toInt() and 0xFF
                chars[i * 2] = HEX_CHARS[b ushr 4]
                chars[i * 2 + 1] = HEX_CHARS[b and 0x0F]
            }
            return String(chars)
        }

        @JvmStatic
        fun load(context: Context): TgWsProxyConfig {
            val prefs: SharedPreferences = context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

            val rawBindIp = prefs.getString(KEY_BIND_IP, DEFAULT_BIND_IP)?.trim().orEmpty()
                .ifEmpty { DEFAULT_BIND_IP }
            val rawPort = prefs.getInt(KEY_PORT, DEFAULT_PORT)
            val clampedPort = rawPort.coerceIn(MIN_PORT, MAX_PORT)
            val autoPortFallback = prefs.getBoolean(KEY_AUTO_PORT_FALLBACK, true)

            val rawSecret = prefs.getString(KEY_SECRET, "")?.trim().orEmpty()
            val secretNeedsPersist = !isValidSecret(rawSecret)
            val validSecret = if (secretNeedsPersist) {
                generateRandomSecret()
            } else {
                rawSecret.lowercase(Locale.US)
            }

            if (secretNeedsPersist) {
                prefs.edit().putString(KEY_SECRET, validSecret).apply()
            }

            val poolSize = prefs.getInt(KEY_POOL_SIZE, DEFAULT_POOL_SIZE)
                .coerceIn(MIN_POOL_SIZE, MAX_POOL_SIZE)
            val bufferSizeKb = prefs.getInt(KEY_BUFFER_SIZE_KB, DEFAULT_BUFFER_SIZE_KB)
                .coerceIn(MIN_BUFFER_KB, MAX_BUFFER_KB)

            return TgWsProxyConfig(
                bindIp = rawBindIp,
                port = clampedPort,
                autoPortFallback = autoPortFallback,
                secret = validSecret,
                poolSize = poolSize,
                bufferSizeKb = bufferSizeKb,
                cfProxyEnabled = prefs.getBoolean(KEY_CF_PROXY_ENABLED, true),
                cfProxyPriority = prefs.getBoolean(KEY_CF_PROXY_PRIORITY, false),
                customCfDomains = prefs.getString(KEY_CUSTOM_CF_DOMAINS, "") ?: "",
                cfWorkerDomains = prefs.getString(KEY_CF_WORKER_DOMAINS, "") ?: "",
                fakeTlsDomain = prefs.getString(KEY_FAKE_TLS_DOMAIN, "") ?: "",
                disableSecure = prefs.getBoolean(KEY_DISABLE_SECURE, true),
                forceTestDc = prefs.getBoolean(KEY_FORCE_TEST_DC, false),
                proxyProtocol = prefs.getBoolean(KEY_PROXY_PROTOCOL, false),
                dcIps = prefs.getString(KEY_DC_IPS, "") ?: "",
                verbose = prefs.getBoolean(KEY_VERBOSE, false)
            )
        }

        @JvmStatic
        fun save(context: Context, config: TgWsProxyConfig) {
            val clean = config.sanitized()
            val prefs: SharedPreferences = context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putString(KEY_BIND_IP, clean.bindIp)
                .putInt(KEY_PORT, clean.port)
                .putBoolean(KEY_AUTO_PORT_FALLBACK, clean.autoPortFallback)
                .putString(KEY_SECRET, clean.secret)
                .putInt(KEY_POOL_SIZE, clean.poolSize)
                .putInt(KEY_BUFFER_SIZE_KB, clean.bufferSizeKb)
                .putBoolean(KEY_CF_PROXY_ENABLED, clean.cfProxyEnabled)
                .putBoolean(KEY_CF_PROXY_PRIORITY, clean.cfProxyPriority)
                .putString(KEY_CUSTOM_CF_DOMAINS, clean.customCfDomains)
                .putString(KEY_CF_WORKER_DOMAINS, clean.cfWorkerDomains)
                .putString(KEY_FAKE_TLS_DOMAIN, clean.fakeTlsDomain)
                .putBoolean(KEY_DISABLE_SECURE, clean.disableSecure)
                .putBoolean(KEY_FORCE_TEST_DC, clean.forceTestDc)
                .putBoolean(KEY_PROXY_PROTOCOL, clean.proxyProtocol)
                .putString(KEY_DC_IPS, clean.dcIps)
                .putBoolean(KEY_VERBOSE, clean.verbose)
                .apply()
        }
    }
}
