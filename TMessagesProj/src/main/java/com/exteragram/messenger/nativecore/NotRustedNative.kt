package com.exteragram.messenger.nativecore

import androidx.annotation.Keep
import org.telegram.messenger.FileLog

@Keep
object NotRustedNative {

    @Volatile
    @JvmStatic
    var nativeLoaded: Boolean = false
        private set

    init {
        try {
            System.loadLibrary("tgwsproxy")
            nativeLoaded = true
        } catch (t: Throwable) {
            nativeLoaded = false
            FileLog.e("NotRustedNative: failed to load libtgwsproxy.so", t)
        }
    }

    @JvmStatic
    external fun nativeAyuFilterSetRules(globalJson: String, chatEntriesJson: String): Int

    @JvmStatic
    external fun nativeAyuFilterMatch(
        text: String,
        dialogId: Long,
        filtersEnableInChats: Boolean
    ): Int

    @JvmStatic
    external fun nativeStripReasoning(text: String): String?

    @JvmStatic
    external fun nativeScanPluginFile(filePath: String): String?

    @JvmStatic
    external fun nativeParseLrcJson(lrcText: String): String?

    @JvmStatic
    external fun nativeSearchIndexReplace(account: Int, mediaType: Int, entriesTsv: String): Int

    @JvmStatic
    external fun nativeSearchIndexUpsert(account: Int, mediaType: Int, entriesTsv: String): Int

    @JvmStatic
    external fun nativeSearchIndexQuery(
        account: Int,
        mediaType: Int,
        dialogId: Long,
        query: String,
        limit: Int
    ): String?

    @JvmStatic
    external fun nativeSearchMatchText(
        query: String,
        title: String,
        author: String,
        filename: String
    ): Boolean

    @JvmStatic
    fun setAyuFilterRules(globalJson: String, chatEntriesJson: String): Boolean {
        if (!nativeLoaded) return false
        return try {
            nativeAyuFilterSetRules(globalJson, chatEntriesJson) == 1
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun matchAyuFilter(text: String, dialogId: Long, filtersEnableInChats: Boolean): Int {
        if (!nativeLoaded) return -1
        return try {
            nativeAyuFilterMatch(text, dialogId, filtersEnableInChats)
        } catch (_: Throwable) {
            -1
        }
    }

    @JvmStatic
    fun stripReasoning(text: String): String? {
        if (!nativeLoaded) return null
        return try {
            nativeStripReasoning(text)
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun scanPluginFile(filePath: String): String? {
        if (!nativeLoaded) return null
        return try {
            nativeScanPluginFile(filePath)
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun parseLrcJson(lrcText: String): String? {
        if (!nativeLoaded) return null
        return try {
            nativeParseLrcJson(lrcText)
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun searchIndexReplace(account: Int, mediaType: Int, entriesTsv: String): Int {
        if (!nativeLoaded) return 0
        return try {
            nativeSearchIndexReplace(account, mediaType, entriesTsv)
        } catch (_: Throwable) {
            0
        }
    }

    @JvmStatic
    fun searchIndexUpsert(account: Int, mediaType: Int, entriesTsv: String): Int {
        if (!nativeLoaded) return 0
        return try {
            nativeSearchIndexUpsert(account, mediaType, entriesTsv)
        } catch (_: Throwable) {
            0
        }
    }

    @JvmStatic
    fun searchIndexQuery(
        account: Int,
        mediaType: Int,
        dialogId: Long,
        query: String,
        limit: Int
    ): String? {
        if (!nativeLoaded) return null
        return try {
            nativeSearchIndexQuery(account, mediaType, dialogId, query, limit)
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun searchMatchText(
        query: String?,
        title: String?,
        author: String?,
        filename: String?
    ): Boolean {
        val q = query?.trim().orEmpty()
        if (q.isEmpty()) return true
        val t = title.orEmpty()
        val a = author.orEmpty()
        val f = filename.orEmpty()
        if (nativeLoaded) {
            return try {
                nativeSearchMatchText(q, t, a, f)
            } catch (_: Throwable) {
                fallbackMatchText(q, t, a, f)
            }
        }
        return fallbackMatchText(q, t, a, f)
    }

    private fun fallbackMatchText(q: String, title: String, author: String, filename: String): Boolean {
        val hay = "$title $author $filename".lowercase().replace('ё', 'е')
        val needle = q.lowercase().replace('ё', 'е')
        for (tok in needle.split(Regex("\\s+"))) {
            if (tok.isNotEmpty() && !hay.contains(tok)) {
                return false
            }
        }
        return true
    }
}
