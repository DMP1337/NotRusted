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
}
