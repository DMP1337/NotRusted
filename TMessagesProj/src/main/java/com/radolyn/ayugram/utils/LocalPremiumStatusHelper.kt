package com.radolyn.ayugram.utils

import androidx.core.content.edit
import com.google.gson.Gson
import com.radolyn.ayugram.AyuConfig
import org.telegram.messenger.UserConfig
import org.telegram.tgnet.TLRPC

data class LocalEmojiStatusData(
    var documentId: Long?,
    var until: Int?
)

object LocalPremiumStatusHelper {
    const val KEY_PREFIX = "useLocalEmojiStatusData_"
    private const val LEGACY_KEY = "useLocalEmojiStatusData"

    private val gson = Gson()
    private val cacheLock = Any()
    private val dataMap = mutableMapOf<Long, LocalEmojiStatusData?>()
    private val loadedUsers = mutableSetOf<Long>()

    @JvmStatic
    fun clearCache() {
        synchronized(cacheLock) {
            dataMap.clear()
            loadedUsers.clear()
        }
    }

    @JvmStatic
    fun getDocumentId(user: TLRPC.User?): Long? {
        if (!AyuConfig.localPremium) return null
        if (user == null || !isLocalUser(user.id)) return null

        val data = getDataForUser(user.id) ?: return null
        val until = data.until ?: 0
        if (until != 0 && until <= (System.currentTimeMillis() / 1000).toInt()) {
            return null
        }
        return data.documentId
    }

    private fun getDataForUser(userId: Long): LocalEmojiStatusData? {
        if (userId == 0L) return null
        synchronized(cacheLock) {
            initForUser(userId)
            return dataMap[userId]
        }
    }

    private fun isLocalUser(userId: Long): Boolean {
        for (i in 0 until UserConfig.MAX_ACCOUNT_COUNT) {
            if (UserConfig.getInstance(i).isClientActivated &&
                UserConfig.getInstance(i).getClientUserId() == userId
            ) {
                return true
            }
        }
        return false
    }

    private fun getCurrentUserId(): Long {
        return UserConfig.getInstance(UserConfig.selectedAccount).getClientUserId()
    }

    @JvmOverloads
    @JvmStatic
    fun initForUser(userId: Long, force: Boolean = false) {
        synchronized(cacheLock) {
            if (!force && loadedUsers.contains(userId)) return
            loadedUsers.add(userId)

            try {
                val prefs = AyuConfig.getPreferences()
                val userKey = KEY_PREFIX + userId

                var jsonStr = prefs.getString(userKey, null)
                if (jsonStr.isNullOrEmpty()) {
                    val legacyJson = prefs.getString(LEGACY_KEY, null)
                    if (!legacyJson.isNullOrEmpty()) {
                        jsonStr = legacyJson
                        prefs.edit { putString(userKey, jsonStr) }
                    }
                }

                dataMap[userId] = if (!jsonStr.isNullOrEmpty()) {
                    gson.fromJson(jsonStr, LocalEmojiStatusData::class.java)
                } else {
                    null
                }
            } catch (_: Exception) {
                dataMap[userId] = null
            }
        }
    }

    @JvmStatic
    fun apply(status: TLRPC.EmojiStatus?) {
        if (!AyuConfig.localPremium) return

        val userId = getCurrentUserId()
        if (userId == 0L) return

        val prefs = AyuConfig.getPreferences()
        val userKey = KEY_PREFIX + userId

        if (status == null || status is TLRPC.TL_emojiStatusEmpty) {
            synchronized(cacheLock) {
                dataMap[userId] = null
                loadedUsers.add(userId)
            }
            prefs.edit { putString(userKey, "") }
            return
        }

        var documentId: Long? = null
        var until: Int? = null
        when (status) {
            is TLRPC.TL_emojiStatus -> {
                documentId = status.document_id
                until = if ((status.flags and 1) != 0) status.until else null
            }

            is TLRPC.TL_emojiStatusCollectible -> {
                documentId = status.document_id
                until = if ((status.flags and 1) != 0) status.until else null
            }
        }

        val localData = LocalEmojiStatusData(documentId, until)
        synchronized(cacheLock) {
            dataMap[userId] = localData
            loadedUsers.add(userId)
        }
        prefs.edit { putString(userKey, gson.toJson(localData)) }
    }
}
