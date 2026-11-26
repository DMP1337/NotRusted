package com.radolyn.ayugram

import android.content.SharedPreferences
import com.exteragram.messenger.backup.PreferencesUtils.BackupItem
import com.exteragram.messenger.config.registeredKeys
import com.exteragram.messenger.preferences as exteraPreferences
import com.radolyn.ayugram.utils.AyuGhostUtils
import org.telegram.messenger.ApplicationLoader
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.reflect.KProperty

object AyuConfig {

    private val lock = Any()
    private val inMemoryPrefs = InMemorySharedPreferences()

    @Volatile
    private var testPreferencesOverride: SharedPreferences? = null

    @Volatile
    private var backupKeysRegistered = false

    private val delegates = ArrayList<PrefDelegate<*>>()
    private val registeredBackupItems = ArrayList<BackupItem>()

    private fun resolvePreferences(): SharedPreferences {
        testPreferencesOverride?.let { return it }
        if (ApplicationLoader.applicationContext != null) {
            return exteraPreferences
        }
        return inMemoryPrefs
    }

    @JvmStatic
    fun getPreferences(): SharedPreferences = resolvePreferences()

    @JvmStatic
    fun setPreferencesForTests(prefs: SharedPreferences?) {
        synchronized(lock) {
            testPreferencesOverride = prefs
            invalidateAll()
        }
    }

    @JvmStatic
    fun resetForTests() {
        synchronized(lock) {
            testPreferencesOverride = null
            inMemoryPrefs.edit().clear().commit()
            invalidateAll()
        }
    }

    @JvmStatic
    fun init() {
        if (ApplicationLoader.applicationContext != null) {
            ensureBackupKeysRegistered()
        }
    }

    @JvmStatic
    fun ensureBackupKeysRegistered() {
        if (backupKeysRegistered) return
        synchronized(lock) {
            if (backupKeysRegistered) return
            val existing = HashSet(registeredKeys)
            for (item in registeredBackupItems) {
                if (existing.add(item)) {
                    registeredKeys.add(item)
                }
            }
            backupKeysRegistered = true
        }
    }

    @JvmStatic
    fun reload() {
        synchronized(lock) {
            invalidateAll()
        }
    }

    private fun invalidateAll() {
        for (delegate in delegates) {
            delegate.invalidate()
        }
    }

    private abstract class PrefDelegate<T>(
        protected val defaultValue: T,
        protected val backupKey: String? = null
    ) {
        @Volatile
        private var cached: T? = null

        @Volatile
        private var loaded = false

        protected lateinit var key: String
        protected abstract val backupClass: Class<*>

        operator fun provideDelegate(thisRef: Any?, property: KProperty<*>): PrefDelegate<T> {
            key = backupKey ?: property.name
            registeredBackupItems.add(BackupItem(key, backupClass))
            delegates.add(this)
            return this
        }

        @Suppress("UNCHECKED_CAST")
        operator fun getValue(thisRef: Any?, property: KProperty<*>): T {
            if (!loaded) {
                synchronized(lock) {
                    if (!loaded) {
                        cached = read(resolvePreferences(), key, defaultValue)
                        loaded = true
                    }
                }
            }
            return cached as T
        }

        operator fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
            synchronized(lock) {
                if (loaded && cached == value) return
                cached = value
                loaded = true
                write(resolvePreferences(), key, value)
            }
        }

        fun invalidate() {
            loaded = false
            cached = null
        }

        protected abstract fun read(prefs: SharedPreferences, key: String, default: T): T
        protected abstract fun write(prefs: SharedPreferences, key: String, value: T)
    }

    private class BoolPref(def: Boolean, key: String? = null) : PrefDelegate<Boolean>(def, key) {
        override val backupClass: Class<*> = Boolean::class.javaObjectType
        override fun read(prefs: SharedPreferences, key: String, default: Boolean): Boolean =
            try {
                prefs.getBoolean(key, default)
            } catch (_: ClassCastException) {
                default
            }

        override fun write(prefs: SharedPreferences, key: String, value: Boolean) {
            prefs.edit().putBoolean(key, value).apply()
        }
    }

    private class IntPref(def: Int, key: String? = null) : PrefDelegate<Int>(def, key) {
        override val backupClass: Class<*> = Int::class.javaObjectType
        override fun read(prefs: SharedPreferences, key: String, default: Int): Int =
            try {
                prefs.getInt(key, default)
            } catch (_: ClassCastException) {
                default
            }

        override fun write(prefs: SharedPreferences, key: String, value: Int) {
            prefs.edit().putInt(key, value).apply()
        }
    }

    private class StrPref(def: String, key: String? = null) : PrefDelegate<String>(def, key) {
        override val backupClass: Class<*> = String::class.java
        override fun read(prefs: SharedPreferences, key: String, default: String): String =
            try {
                prefs.getString(key, default) ?: default
            } catch (_: ClassCastException) {
                default
            }

        override fun write(prefs: SharedPreferences, key: String, value: String) {
            prefs.edit().putString(key, value).apply()
        }
    }

    private class LongSetPref(
        def: Set<Long> = emptySet(),
        key: String? = null
    ) : PrefDelegate<Set<Long>>(def, key) {
        override val backupClass: Class<*> = Set::class.java
        override fun read(prefs: SharedPreferences, key: String, default: Set<Long>): Set<Long> {
            val raw = try {
                prefs.getStringSet(key, null)
            } catch (_: ClassCastException) {
                null
            } ?: return default
            val result = LinkedHashSet<Long>(raw.size)
            for (item in raw) {
                item?.toLongOrNull()?.let { result.add(it) }
            }
            return Collections.unmodifiableSet(result)
        }

        override fun write(prefs: SharedPreferences, key: String, value: Set<Long>) {
            val encoded = LinkedHashSet<String>(value.size)
            for (id in value) {
                encoded.add(id.toString())
            }
            prefs.edit().putStringSet(key, encoded).apply()
        }
    }

    // ==================== Ghost Mode ====================

    @JvmStatic
    var sendReadMessagePackets by BoolPref(true)

    @JvmStatic
    var sendReadStoriesPackets by BoolPref(true)

    @JvmStatic
    var sendOnlinePackets by BoolPref(true)

    @JvmStatic
    var sendUploadProgress by BoolPref(true)

    @JvmStatic
    var sendOfflinePacketAfterOnline by BoolPref(false)

    @JvmStatic
    var sendReadMessagePacketsLocked by BoolPref(false)

    @JvmStatic
    var sendReadStoriesPacketsLocked by BoolPref(false)

    @JvmStatic
    var sendOnlinePacketsLocked by BoolPref(false)

    @JvmStatic
    var sendUploadProgressLocked by BoolPref(false)

    @JvmStatic
    var sendOfflinePacketAfterOnlineLocked by BoolPref(false)

    @JvmStatic
    var markReadAfterSend by BoolPref(true)

    @JvmStatic
    var showGhostInDrawer by BoolPref(true)

    @JvmStatic
    var showGhostModeStatus by BoolPref(true)

    @JvmStatic
    var silentMessageByDefault by BoolPref(false)

    @JvmStatic
    var ghostScheduledSend by BoolPref(false)

    @JvmStatic
    var askBeforeOpeningStory by BoolPref(false)

    @JvmStatic
    fun isGhostModeActive(): Boolean {
        if (!sendReadMessagePacketsLocked && sendReadMessagePackets) return false
        if (!sendReadStoriesPacketsLocked && sendReadStoriesPackets) return false
        if (!sendOnlinePacketsLocked && sendOnlinePackets) return false
        if (!sendUploadProgressLocked && sendUploadProgress) return false
        if (!sendOfflinePacketAfterOnlineLocked && !sendOfflinePacketAfterOnline) return false
        return true
    }

    @JvmOverloads
    @JvmStatic
    fun setGhostMode(enabled: Boolean, useLocks: Boolean = true) {
        if (!useLocks || !sendReadMessagePacketsLocked) {
            sendReadMessagePackets = !enabled
        }
        if (!useLocks || !sendReadStoriesPacketsLocked) {
            sendReadStoriesPackets = !enabled
        }
        if (!useLocks || !sendOnlinePacketsLocked) {
            sendOnlinePackets = !enabled
        }
        if (!useLocks || !sendUploadProgressLocked) {
            sendUploadProgress = !enabled
        }
        if (!useLocks || !sendOfflinePacketAfterOnlineLocked) {
            sendOfflinePacketAfterOnline = enabled
        }
    }

    private val setMutationLock = Any()

    @JvmStatic
    fun toggleGhostMode() {
        val newState = !isGhostModeActive()
        setGhostMode(newState, useLocks = true)
        val sendOfflineNow = !sendOnlinePackets
        if (ApplicationLoader.applicationContext != null) {
            AyuGhostUtils.performStatusRequest(sendOfflineNow)
        }
    }

    @JvmStatic
    var ghostReadExclusions by LongSetPref(emptySet())

    @JvmStatic
    var ghostTypingExclusions by LongSetPref(emptySet())

    @JvmStatic
    fun isGhostReadExcluded(chatId: Long): Boolean = ghostReadExclusions.contains(kotlin.math.abs(chatId))

    @JvmStatic
    fun setGhostReadExcluded(chatId: Long, excluded: Boolean) {
        synchronized(setMutationLock) {
            val key = kotlin.math.abs(chatId)
            val updated = LinkedHashSet(ghostReadExclusions)
            val changed = if (excluded) updated.add(key) else updated.remove(key)
            if (changed) {
                ghostReadExclusions = Collections.unmodifiableSet(updated)
            }
        }
    }

    @JvmStatic
    fun isGhostTypingExcluded(chatId: Long): Boolean = ghostTypingExclusions.contains(kotlin.math.abs(chatId))

    @JvmStatic
    fun setGhostTypingExcluded(chatId: Long, excluded: Boolean) {
        synchronized(setMutationLock) {
            val key = kotlin.math.abs(chatId)
            val updated = LinkedHashSet(ghostTypingExclusions)
            val changed = if (excluded) updated.add(key) else updated.remove(key)
            if (changed) {
                ghostTypingExclusions = Collections.unmodifiableSet(updated)
            }
        }
    }

    // ==================== History & Spy ====================

    @JvmStatic
    var saveDeletedMessages by BoolPref(true)

    @JvmStatic
    var saveMessagesHistory by BoolPref(true)

    @JvmStatic
    var saveForBots by BoolPref(false)

    @JvmStatic
    var saveDeletedInPrivateChats by BoolPref(true)

    @JvmStatic
    var saveDeletedInGroups by BoolPref(true)

    @JvmStatic
    var saveDeletedInChannels by BoolPref(true)

    @JvmStatic
    var saveInArchivedChats by BoolPref(true)

    @JvmStatic
    var saveDeletedExceptionsMode by IntPref(0)

    @JvmStatic
    var saveEditedExceptionsMode by IntPref(0)

    @JvmStatic
    var saveMedia by BoolPref(true)

    @JvmStatic
    var saveMediaInPrivateChats by BoolPref(true)

    @JvmStatic
    var saveMediaInPublicChannels by BoolPref(false)

    @JvmStatic
    var saveMediaInPrivateChannels by BoolPref(true)

    @JvmStatic
    var saveMediaInPublicGroups by BoolPref(false)

    @JvmStatic
    var saveMediaInPrivateGroups by BoolPref(true)

    @JvmStatic
    var saveFormatting by BoolPref(true)

    @JvmStatic
    var saveReactions by BoolPref(true)

    @JvmStatic
    var saveReadDate by BoolPref(true)

    @JvmStatic
    var saveLocalLastSeen by BoolPref(true)

    @JvmStatic
    var translucentDeletedMessages by BoolPref(true)

    @JvmStatic
    var useDeletedMarkIcon by BoolPref(true)

    @JvmStatic
    var deletedMarkText by StrPref("")

    @JvmStatic
    var useEditedIcon by BoolPref(true)

    @JvmStatic
    var customEditedMark by StrPref("")

    @JvmStatic
    var deletedMarkColor by IntPref(0)

    @JvmStatic
    var replyToDeletedAsQuote by BoolPref(true)

    @JvmStatic
    var forwardProtectedAsCopy by BoolPref(true)

    @JvmStatic
    var saveDeletedExclusions by LongSetPref(emptySet())

    @JvmStatic
    var saveEditedExclusions by LongSetPref(emptySet())

    @JvmStatic
    fun isDeletedExcluded(chatId: Long): Boolean = saveDeletedExclusions.contains(kotlin.math.abs(chatId))

    @JvmStatic
    fun setDeletedExcluded(chatId: Long, excluded: Boolean) {
        synchronized(setMutationLock) {
            val key = kotlin.math.abs(chatId)
            val updated = LinkedHashSet(saveDeletedExclusions)
            val changed = if (excluded) updated.add(key) else updated.remove(key)
            if (changed) {
                saveDeletedExclusions = Collections.unmodifiableSet(updated)
            }
        }
    }

    @JvmStatic
    fun isEditedExcluded(chatId: Long): Boolean = saveEditedExclusions.contains(kotlin.math.abs(chatId))

    @JvmStatic
    fun setEditedExcluded(chatId: Long, excluded: Boolean) {
        synchronized(setMutationLock) {
            val key = kotlin.math.abs(chatId)
            val updated = LinkedHashSet(saveEditedExclusions)
            val changed = if (excluded) updated.add(key) else updated.remove(key)
            if (changed) {
                saveEditedExclusions = Collections.unmodifiableSet(updated)
            }
        }
    }

    // ==================== Local Premium ====================

    @JvmStatic
    var localPremium by BoolPref(false)

    // ==================== Filters / Shadow Ban ====================

    @JvmStatic
    var filtersEnabled by BoolPref(false)

    @JvmStatic
    var filtersEnableInChats by BoolPref(false)

    @JvmStatic
    var hideFromBlocked by BoolPref(false)

    @JvmStatic
    var regexFilters by StrPref("[]")

    @JvmStatic
    var regexChatFilters by StrPref("[]")

    @JvmStatic
    var regexFiltersExcludedDialogs by StrPref("[]")

    @JvmStatic
    var shadowBanIds by LongSetPref(emptySet())

    @JvmStatic
    var shadowBanUsersData by StrPref("[]")

    @JvmStatic
    fun isShadowBanned(peerId: Long): Boolean = peerId != 0L && shadowBanIds.contains(peerId)

    @JvmStatic
    fun addShadowBanId(peerId: Long): Boolean {
        if (peerId == 0L) return false
        synchronized(setMutationLock) {
            if (shadowBanIds.contains(peerId)) return false
            val updated = LinkedHashSet(shadowBanIds)
            updated.add(peerId)
            shadowBanIds = Collections.unmodifiableSet(updated)
            return true
        }
    }

    @JvmStatic
    fun removeShadowBanId(peerId: Long): Boolean {
        if (peerId == 0L) return false
        synchronized(setMutationLock) {
            if (!shadowBanIds.contains(peerId)) return false
            val updated = LinkedHashSet(shadowBanIds)
            updated.remove(peerId)
            shadowBanIds = Collections.unmodifiableSet(updated)
            return true
        }
    }

    /**
     * Thread-safe in-memory SharedPreferences fallback used in pure JVM unit tests
     * when Android's ApplicationLoader.applicationContext is null.
     */
    private class InMemorySharedPreferences : SharedPreferences {
        private val data = ConcurrentHashMap<String, Any>()
        private val listeners = CopyOnWriteArraySet<SharedPreferences.OnSharedPreferenceChangeListener>()

        override fun getAll(): MutableMap<String, *> = HashMap(data)

        override fun getString(key: String?, defValue: String?): String? {
            val v = key?.let { data[it] } ?: return defValue
            return v as? String ?: throw ClassCastException()
        }

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            val v = key?.let { data[it] } ?: return defValues
            val set = v as? Set<String> ?: throw ClassCastException()
            return HashSet(set)
        }

        override fun getInt(key: String?, defValue: Int): Int {
            val v = key?.let { data[it] } ?: return defValue
            return v as? Int ?: throw ClassCastException()
        }

        override fun getLong(key: String?, defValue: Long): Long {
            val v = key?.let { data[it] } ?: return defValue
            return v as? Long ?: throw ClassCastException()
        }

        override fun getFloat(key: String?, defValue: Float): Float {
            val v = key?.let { data[it] } ?: return defValue
            return v as? Float ?: throw ClassCastException()
        }

        override fun getBoolean(key: String?, defValue: Boolean): Boolean {
            val v = key?.let { data[it] } ?: return defValue
            return v as? Boolean ?: throw ClassCastException()
        }

        override fun contains(key: String?): Boolean = key != null && data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = EditorImpl()

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
            if (listener != null) listeners.add(listener)
        }

        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
            if (listener != null) listeners.remove(listener)
        }

        private inner class EditorImpl : SharedPreferences.Editor {
            private val lock = Any()
            private val modified = HashMap<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) synchronized(lock) { modified[key] = value }
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) synchronized(lock) { modified[key] = values?.let { HashSet(it) } }
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) synchronized(lock) { modified[key] = value }
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) synchronized(lock) { modified[key] = value }
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) synchronized(lock) { modified[key] = value }
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) synchronized(lock) { modified[key] = value }
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) synchronized(lock) { modified[key] = null }
            }

            override fun clear(): SharedPreferences.Editor = apply {
                synchronized(lock) { clearAll = true }
            }

            override fun commit(): Boolean {
                val changedKeys = ArrayList<String>()
                synchronized(this@InMemorySharedPreferences) {
                    synchronized(lock) {
                        if (clearAll) {
                            changedKeys.addAll(data.keys)
                            data.clear()
                            clearAll = false
                        }
                        for ((k, v) in modified) {
                            if (v == null) {
                                if (data.remove(k) != null) changedKeys.add(k)
                            } else {
                                data[k] = v
                                changedKeys.add(k)
                            }
                        }
                        modified.clear()
                    }
                }
                for (k in changedKeys) {
                    for (listener in listeners) {
                        listener.onSharedPreferenceChanged(this@InMemorySharedPreferences, k)
                    }
                }
                return true
            }

            override fun apply() {
                commit()
            }
        }
    }
}
