package com.exteragram.messenger.plugins.security

import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.Collections

object PluginAuditJournal {

    private const val LIMIT = 200

    private val ENTRIES = ArrayDeque<Entry>(LIMIT)
    private val PROFILE = HashMap<String, HashMap<String, IntArray>>()

    /** Hook registered by PythonPluginsEngine to fetch the Python audit journal JSON. */
    @JvmField
    @Volatile
    var auditJournalFetcher: ((String?) -> String?)? = null

    class Entry @JvmOverloads constructor(
        @JvmField val ts: Long,
        @JvmField val pluginId: String,
        @JvmField val event: String,
        @JvmField val category: String,
        @JvmField val detail: String,
        @JvmField val allowed: Boolean,
        @JvmField val stack: String? = null,
    ) {
        @Volatile
        @JvmField
        var count: Int = 1

        constructor(
            pluginId: String,
            event: String,
            category: String,
            detail: String,
            allowed: Boolean,
        ) : this(System.currentTimeMillis(), pluginId, event, category, detail, allowed, null)
    }

    @JvmStatic
    @JvmOverloads
    fun record(
        pluginId: String?,
        event: String,
        category: String,
        detail: String?,
        allowed: Boolean,
        stack: String? = null,
    ) {
        if (pluginId == null) {
            return
        }
        val trimmed = when {
            detail == null -> ""
            detail.length > 200 -> detail.substring(0, 200)
            else -> detail
        }
        val entry = Entry(
            System.currentTimeMillis(),
            pluginId,
            event,
            category,
            trimmed,
            allowed,
            stack,
        )
        synchronized(ENTRIES) {
            val last = ENTRIES.peekLast()
            if (last != null &&
                last.pluginId == pluginId &&
                last.event == event &&
                last.detail == trimmed &&
                last.allowed == allowed
            ) {
                last.count++
            } else {
                if (ENTRIES.size >= LIMIT) {
                    ENTRIES.pollFirst()
                }
                ENTRIES.addLast(entry)
            }
            val perPlugin = PROFILE.getOrPut(pluginId) { HashMap() }
            val counters = perPlugin.getOrPut(category) { IntArray(2) }
            counters[if (allowed) 0 else 1]++
        }
    }

    @JvmStatic
    fun entries(pluginId: String?): List<Entry> {
        val out = ArrayList<Entry>()
        synchronized(ENTRIES) {
            for (entry in ENTRIES) {
                if (pluginId == null || pluginId == entry.pluginId) {
                    out.add(entry)
                }
            }
        }
        return out
    }

    @JvmStatic
    fun profile(pluginId: String?): Map<String, IntArray> {
        if (pluginId == null) {
            return Collections.emptyMap()
        }
        synchronized(ENTRIES) {
            val perPlugin = PROFILE[pluginId] ?: return Collections.emptyMap()
            val copy = HashMap<String, IntArray>()
            for ((k, v) in perPlugin) {
                copy[k] = intArrayOf(v[0], v[1])
            }
            return copy
        }
    }

    @JvmStatic
    fun forget(pluginId: String?) {
        synchronized(ENTRIES) {
            if (pluginId == null) {
                PROFILE.clear()
                ENTRIES.clear()
            } else {
                PROFILE.remove(pluginId)
                ENTRIES.removeIf { it.pluginId == pluginId }
            }
        }
    }

    @JvmStatic
    fun merged(pluginId: String?): List<Entry> {
        val out = ArrayList(entries(pluginId))
        try {
            val json = auditJournalFetcher?.invoke(pluginId)
            if (!json.isNullOrEmpty()) {
                val array = JSONArray(json)
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val pid = optStringOrNull(item, "plugin") ?: continue
                    val entry = Entry(
                        item.optLong("ts", System.currentTimeMillis()),
                        pid,
                        optStringOrNull(item, "event") ?: "",
                        optStringOrNull(item, "category") ?: "misc",
                        optStringOrNull(item, "detail") ?: "",
                        item.optBoolean("allowed", true),
                    )
                    entry.count = maxOf(1, item.optInt("count", 1))
                    out.add(entry)
                }
            }
        } catch (_: Throwable) {
            // Never crash the activity log screen if Python bridge is unavailable.
        }
        out.sortWith { a, b -> a.ts.compareTo(b.ts) }
        return out
    }

    private fun optStringOrNull(json: JSONObject, key: String): String? {
        if (json.isNull(key)) {
            return null
        }
        val value = json.optString(key, "")
        return if (value.isEmpty()) null else value
    }
}
