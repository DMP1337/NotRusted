package com.radolyn.ayugram.utils

import androidx.core.content.edit
import com.google.gson.Gson
import com.radolyn.ayugram.AyuConfig
import org.telegram.messenger.UserConfig
import org.telegram.tgnet.TLRPC

data class LocalQuoteColorData(
    var colorId: Int?,
    var emojiId: Long?,
    var profileColorId: Int?,
    var profileEmojiId: Long?
)

object LocalPeerColorHelper {
    const val KEY_PREFIX = "useLocalQuoteColorData_"
    private const val LEGACY_KEY = "useLocalQuoteColorData"

    private val gson = Gson()
    private val cacheLock = Any()
    private val dataMap = mutableMapOf<Long, LocalQuoteColorData?>()
    private val loadedUsers = mutableSetOf<Long>()

    @JvmStatic
    fun clearCache() {
        synchronized(cacheLock) {
            dataMap.clear()
            loadedUsers.clear()
        }
    }

    @JvmStatic
    fun getColorId(user: TLRPC.User?): Int? {
        if (!AyuConfig.localPremium) return null
        if (user == null || !isLocalUser(user.id)) return null
        return getDataForUser(user.id)?.colorId
    }

    @JvmStatic
    fun getEmojiId(user: TLRPC.User?): Long? {
        if (!AyuConfig.localPremium) return null
        if (user == null || !isLocalUser(user.id)) return null
        return getDataForUser(user.id)?.emojiId
    }

    @JvmStatic
    fun getProfileColorId(user: TLRPC.User?): Int? {
        if (!AyuConfig.localPremium) return null
        if (user == null || !isLocalUser(user.id)) return null
        return getDataForUser(user.id)?.profileColorId
    }

    @JvmStatic
    fun getProfileEmojiId(user: TLRPC.User?): Long? {
        if (!AyuConfig.localPremium) return null
        if (user == null || !isLocalUser(user.id)) return null
        return getDataForUser(user.id)?.profileEmojiId
    }

    private fun getDataForUser(userId: Long): LocalQuoteColorData? {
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
                    gson.fromJson(jsonStr, LocalQuoteColorData::class.java)
                } else {
                    null
                }
            } catch (_: Exception) {
                dataMap[userId] = null
            }
        }
    }

    @JvmStatic
    fun apply(colorId: Int, emojiId: Long, profileColorId: Int, profileEmojiId: Long) {
        if (!AyuConfig.localPremium) return

        val userId = getCurrentUserId()
        if (userId == 0L) return

        val localData = LocalQuoteColorData(colorId, emojiId, profileColorId, profileEmojiId)
        synchronized(cacheLock) {
            dataMap[userId] = localData
            loadedUsers.add(userId)
        }

        val userKey = KEY_PREFIX + userId
        AyuConfig.getPreferences().edit { putString(userKey, gson.toJson(localData)) }
    }
}
