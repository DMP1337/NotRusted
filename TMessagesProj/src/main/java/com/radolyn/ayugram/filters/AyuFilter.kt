package com.radolyn.ayugram.filters

import androidx.collection.LruCache
import com.exteragram.messenger.nativecore.NotRustedNative
import com.google.gson.Gson
import com.google.gson.annotations.Expose
import com.radolyn.ayugram.AyuConfig
import com.radolyn.ayugram.proprietary.AyuMessageUtils
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.Emoji
import org.telegram.messenger.FileLog
import org.telegram.messenger.MessageObject
import org.telegram.messenger.MessagesController
import org.telegram.messenger.MessagesStorage
import org.telegram.messenger.UserConfig
import org.telegram.messenger.UserObject
import org.telegram.tgnet.TLRPC
import org.telegram.tgnet.tl.TL_keyboard
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

object AyuFilter {
    private const val PER_DIALOG_CACHE_LIMIT = 1000
    private val cacheLock = Any()
    private val gson = Gson()
    private val filteredCache = ConcurrentHashMap<Long, LruCache<Int, Boolean>>()

    @Volatile
    private var filterModels: ArrayList<FilterModel>? = null

    @Volatile
    private var chatFilterEntries: ArrayList<ChatFilterEntry>? = null

    @Volatile
    private var excludedDialogs: HashSet<Long>? = null

    @Volatile
    private var customFilteredUsersData: HashMap<Long, CustomFilteredUser>? = null

    private fun logError(e: Throwable) {
        if (ApplicationLoader.applicationContext != null) {
            FileLog.e(e)
        }
    }

    @JvmStatic
    fun getRegexFilters(): ArrayList<FilterModel> {
        filterModels?.let { return it }
        synchronized(cacheLock) {
            filterModels?.let { return it }
            val str = AyuConfig.regexFilters
            val list = ArrayList<FilterModel>()
            try {
                val arr = gson.fromJson(str, Array<FilterModel>::class.java)
                if (arr != null) {
                    var migrated = false
                    for (filter in arr) {
                        if (filter != null) {
                            if (filter.migrateFromLegacy(0L)) {
                                migrated = true
                            }
                            filter.buildPattern()
                            list.add(filter)
                        }
                    }
                    if (migrated) {
                        AyuConfig.regexFilters = gson.toJson(list)
                    }
                }
            } catch (e: Exception) {
                logError(e)
            }
            filterModels = list
            return list
        }
    }

    @JvmStatic
    fun addFilter(text: String, caseInsensitive: Boolean, reversed: Boolean) {
        val list = ArrayList(getRegexFilters())
        val filterModel = FilterModel().apply {
            regex = text
            this.caseInsensitive = caseInsensitive
            this.reversed = reversed
            enabled = true
        }
        list.add(0, filterModel)
        saveFilter(list)
    }

    @Synchronized
    @JvmStatic
    fun editFilter(filterIdx: Int, text: String, caseInsensitive: Boolean, reversed: Boolean) {
        val list = ArrayList(getRegexFilters())
        if (filterIdx < 0 || filterIdx >= list.size) {
            return
        }
        val old = list[filterIdx]
        list[filterIdx] = FilterModel().apply {
            regex = text
            this.caseInsensitive = caseInsensitive
            this.reversed = reversed
            enabled = old.enabled
        }
        saveFilter(list)
    }

    @JvmStatic
    fun saveFilter(filterModels1: ArrayList<FilterModel>) {
        AyuConfig.regexFilters = gson.toJson(filterModels1)
        rebuildCache()
    }

    @JvmStatic
    fun removeFilter(filterIdx: Int) {
        val list = ArrayList(getRegexFilters())
        if (filterIdx < 0 || filterIdx >= list.size) {
            return
        }
        list.removeAt(filterIdx)
        saveFilter(list)
    }

    @JvmStatic
    fun getMessageText(
        selectedObject: MessageObject?,
        selectedObjectGroup: MessageObject.GroupedMessages?
    ): CharSequence? {
        if (selectedObject == null) {
            return null
        }
        var messageText: CharSequence? = null
        if (selectedObject.type != MessageObject.TYPE_EMOJIS
            && selectedObject.type != MessageObject.TYPE_ANIMATED_STICKER
            && selectedObject.type != MessageObject.TYPE_STICKER
        ) {
            messageText = AyuMessageUtils.getMessagePlainTextFull(selectedObject, selectedObjectGroup)
            if (messageText.isNullOrEmpty() || Emoji.fullyConsistsOfEmojis(messageText)) {
                messageText = null
            }
            if (selectedObject.translated || selectedObject.isRestrictedMessage) {
                messageText = null
            }
        }
        val buttonsText = getInlineKeyboardText(selectedObject.messageOwner)
        val linkUrls = getLinkUrls(selectedObject, selectedObjectGroup)
        val result = StringBuilder()
        appendPart(result, messageText)
        appendPart(result, buttonsText)
        appendPart(result, linkUrls)
        return if (result.isEmpty()) null else result
    }

    private fun appendPart(builder: StringBuilder, part: CharSequence?) {
        if (part.isNullOrEmpty()) {
            return
        }
        if (builder.isNotEmpty()) {
            builder.append('\n')
        }
        builder.append(part)
    }

    private fun getLinkUrls(
        selectedObject: MessageObject,
        selectedObjectGroup: MessageObject.GroupedMessages?
    ): CharSequence? {
        val urls = LinkedHashSet<String>()
        if (selectedObjectGroup?.messages != null) {
            for (grouped in selectedObjectGroup.messages) {
                collectLinkUrls(grouped, urls)
            }
        }
        collectLinkUrls(selectedObject, urls)
        return if (urls.isEmpty()) null else urls.joinToString("\n")
    }

    private fun collectLinkUrls(messageObject: MessageObject?, out: LinkedHashSet<String>) {
        val owner = messageObject?.messageOwner ?: return
        if (owner.entities != null) {
            for (entity in owner.entities) {
                if (entity is TLRPC.TL_messageEntityTextUrl) {
                    val url = entity.url
                    if (!url.isNullOrEmpty()) {
                        out.add(url)
                    }
                }
            }
        }
        val media = MessageObject.getMedia(owner)
        if (media is TLRPC.TL_messageMediaWebPage) {
            val webPage = media.webpage
            if (webPage != null && !webPage.url.isNullOrEmpty()) {
                out.add(webPage.url)
            }
        }
    }

    private fun getInlineKeyboardText(message: TLRPC.Message?): CharSequence? {
        val markup = message?.reply_markup ?: return null
        val buttons = ArrayList<TL_keyboard.KeyboardButtonProto>()
        if (markup is TLRPC.TL_replyInlineMarkup) {
            for (row in markup.rows) {
                buttons.addAll(row.buttons)
            }
        } else if (markup is TLRPC.TL_replyKeyboardMarkup) {
            for (row in markup.rows) {
                buttons.addAll(row.buttons)
            }
        }
        var builder: StringBuilder? = null
        for (button in buttons) {
            val text = button?.getText()
            if (text.isNullOrEmpty()) {
                continue
            }
            if (builder == null) {
                builder = StringBuilder()
            } else {
                builder.append('\n')
            }
            builder.append(text)
        }
        return builder
    }

    @Volatile
    private var nativeRulesSynced = false

    @JvmStatic
    fun rebuildCache() {
        synchronized(cacheLock) {
            filterModels = null
            chatFilterEntries = null
            excludedDialogs = null
            customFilteredUsersData = null
            nativeRulesSynced = false
            filteredCache.clear()
        }
    }

    private fun ensureNativeRulesSynced(): Boolean {
        if (nativeRulesSynced) {
            return true
        }
        if (!NotRustedNative.nativeLoaded) {
            return false
        }
        synchronized(cacheLock) {
            if (nativeRulesSynced) {
                return true
            }
            val globalJson = gson.toJson(getRegexFilters()) ?: "[]"
            val chatJson = gson.toJson(getChatFilterEntries()) ?: "[]"
            if (NotRustedNative.setAyuFilterRules(globalJson, chatJson)) {
                nativeRulesSynced = true
                return true
            }
            return false
        }
    }

    @JvmStatic
    fun invalidateFilteredCache() {
        synchronized(cacheLock) {
            filteredCache.clear()
        }
    }

    private fun isFilteredInternal(text: CharSequence, dialogId: Long): Boolean {
        if (ensureNativeRulesSynced()) {
            val nativeVerdict = NotRustedNative.matchAyuFilter(
                text.toString(),
                dialogId,
                AyuConfig.filtersEnableInChats
            )
            if (nativeVerdict == 1) {
                return true
            }
            if (nativeVerdict == 0) {
                return false
            }
        }
        val chatEntries = getChatFilterEntries()
        for (entry in chatEntries) {
            if (entry.dialogId == dialogId) {
                val entryFilters = entry.filters
                if (entryFilters != null) {
                    for (pattern in entryFilters) {
                        if (!pattern.enabled) {
                            continue
                        }
                        if (pattern.matches(text)) {
                            return true
                        }
                    }
                }
                break
            }
        }

        val isPrivateDialog = dialogId > 0
        if (isPrivateDialog && !AyuConfig.filtersEnableInChats) {
            return false
        }

        val globalFilters = getRegexFilters()
        for (pattern in globalFilters) {
            if (!pattern.enabled) {
                continue
            }
            if (pattern.matches(text)) {
                return true
            }
        }

        return false
    }

    @JvmOverloads
    @JvmStatic
    fun isTextFiltered(text: CharSequence?, dialogId: Long, isOutOwner: Boolean = false): Boolean {
        if (!AyuConfig.filtersEnabled || isOutOwner || text.isNullOrEmpty()) {
            return false
        }
        if (isDialogExcluded(dialogId)) {
            return false
        }
        return isFilteredInternal(text, dialogId)
    }

    @JvmOverloads
    @JvmStatic
    fun isMessageFilteredCached(
        messageId: Int,
        dialogId: Long,
        text: CharSequence?,
        isOutOwner: Boolean = false
    ): Boolean {
        if (!AyuConfig.filtersEnabled || isOutOwner || text.isNullOrEmpty()) {
            return false
        }
        if (isDialogExcluded(dialogId)) {
            return false
        }
        val dialogCache = filteredCache.computeIfAbsent(dialogId) { LruCache(PER_DIALOG_CACHE_LIMIT) }
        synchronized(dialogCache) {
            dialogCache[messageId]?.let { return it }
        }
        val result = isFilteredInternal(text, dialogId)
        synchronized(dialogCache) {
            dialogCache.put(messageId, result)
        }
        return result
    }

    @JvmStatic
    fun isFiltered(msg: MessageObject?, group: MessageObject.GroupedMessages?): Boolean {
        if (!AyuConfig.filtersEnabled) {
            return false
        }
        if (msg == null || msg.isOutOwner) {
            return false
        }
        val text = getMessageText(msg, group)
        if (text.isNullOrEmpty()) {
            return false
        }
        val dialogId = msg.dialogId
        if (isDialogExcluded(dialogId)) {
            return false
        }
        val dialogCache = filteredCache.computeIfAbsent(dialogId) { LruCache(PER_DIALOG_CACHE_LIMIT) }
        var result: Boolean?
        synchronized(dialogCache) {
            result = dialogCache[msg.id]
        }
        if (result != null) {
            return result!!
        }

        val computed = isFilteredInternal(text, dialogId)
        synchronized(dialogCache) {
            dialogCache.put(msg.id, computed)
            if (group?.messages != null && group.messages.isNotEmpty()) {
                for (m in group.messages) {
                    dialogCache.put(m.id, computed)
                }
            }
        }
        return computed
    }

    @JvmStatic
    fun getChatFilterEntries(): ArrayList<ChatFilterEntry> {
        chatFilterEntries?.let { return it }
        synchronized(cacheLock) {
            chatFilterEntries?.let { return it }
            val str = AyuConfig.regexChatFilters
            val list = ArrayList<ChatFilterEntry>()
            try {
                val arr = gson.fromJson(str, Array<ChatFilterEntry>::class.java)
                if (arr != null) {
                    var migrated = false
                    for (entry in arr) {
                        if (entry != null) {
                            val filters = entry.filters
                            if (filters != null) {
                                for (f in filters) {
                                    if (f.migrateFromLegacy(entry.dialogId)) {
                                        migrated = true
                                    }
                                    f.buildPattern()
                                }
                            }
                            list.add(entry)
                        }
                    }
                    if (migrated) {
                        AyuConfig.regexChatFilters = gson.toJson(list)
                    }
                }
            } catch (e: Exception) {
                logError(e)
            }
            chatFilterEntries = list
            return list
        }
    }

    @JvmStatic
    fun saveChatFilterEntries(entries: ArrayList<ChatFilterEntry>) {
        AyuConfig.regexChatFilters = gson.toJson(entries)
        rebuildCache()
    }

    @JvmStatic
    fun getChatFiltersForDialog(dialogId: Long): ArrayList<FilterModel> {
        for (e in getChatFilterEntries()) {
            if (e.dialogId == dialogId) {
                return e.filters ?: ArrayList()
            }
        }
        return ArrayList()
    }

    @JvmStatic
    fun addChatFilter(dialogId: Long, text: String, caseInsensitive: Boolean, reversed: Boolean) {
        val entries = ArrayList(getChatFilterEntries())
        var target = entries.firstOrNull { it.dialogId == dialogId }
        if (target == null) {
            target = ChatFilterEntry().apply { this.dialogId = dialogId }
            entries.add(target)
        }
        val filterModel = FilterModel().apply {
            regex = text
            this.caseInsensitive = caseInsensitive
            this.reversed = reversed
            enabled = true
        }
        if (target.filters == null) {
            target.filters = ArrayList()
        }
        target.filters!!.add(0, filterModel)
        saveChatFilterEntries(entries)
    }

    @Synchronized
    @JvmStatic
    fun editChatFilter(
        dialogId: Long,
        filterIdx: Int,
        text: String,
        caseInsensitive: Boolean,
        reversed: Boolean
    ) {
        val entries = ArrayList(getChatFilterEntries())
        for (e in entries) {
            if (e.dialogId == dialogId) {
                val filters = e.filters
                if (filters != null && filterIdx >= 0 && filterIdx < filters.size) {
                    val old = filters[filterIdx]
                    val updated = ArrayList(filters)
                    updated[filterIdx] = FilterModel().apply {
                        regex = text
                        this.caseInsensitive = caseInsensitive
                        this.reversed = reversed
                        enabled = old.enabled
                    }
                    e.filters = updated
                    saveChatFilterEntries(entries)
                }
                return
            }
        }
    }

    @JvmStatic
    fun removeChatFilter(dialogId: Long, filterIdx: Int) {
        val entries = ArrayList(getChatFilterEntries())
        for (i in entries.indices) {
            val e = entries[i]
            if (e.dialogId == dialogId) {
                val filters = e.filters
                if (filters != null && filterIdx >= 0 && filterIdx < filters.size) {
                    filters.removeAt(filterIdx)
                    if (filters.isEmpty()) {
                        entries.removeAt(i)
                    }
                    saveChatFilterEntries(entries)
                }
                return
            }
        }
    }

    private fun getExcludedDialogs(): HashSet<Long> {
        excludedDialogs?.let { return it }
        synchronized(cacheLock) {
            excludedDialogs?.let { return it }
            val set = HashSet<Long>()
            try {
                val arr = gson.fromJson(AyuConfig.regexFiltersExcludedDialogs, Array<Long>::class.java)
                if (arr != null) {
                    for (id in arr) {
                        if (id != null) {
                            set.add(id)
                        }
                    }
                }
            } catch (_: Exception) {
            }
            excludedDialogs = set
            return set
        }
    }

    @JvmStatic
    fun isDialogExcluded(dialogId: Long): Boolean = getExcludedDialogs().contains(dialogId)

    @JvmStatic
    fun setDialogExcluded(dialogId: Long, excluded: Boolean) {
        val set = HashSet(getExcludedDialogs())
        val changed = if (excluded) set.add(dialogId) else set.remove(dialogId)
        if (changed) {
            AyuConfig.regexFiltersExcludedDialogs = gson.toJson(set.toTypedArray())
            synchronized(cacheLock) {
                excludedDialogs = set
            }
            filteredCache.remove(dialogId)
        }
    }

    @JvmStatic
    fun clearAllFilters() {
        AyuConfig.regexFilters = "[]"
        AyuConfig.regexChatFilters = "[]"
        AyuConfig.regexFiltersExcludedDialogs = "[]"
        AyuConfig.shadowBanUsersData = "[]"
        AyuConfig.shadowBanIds = emptySet()
        rebuildCache()
    }

    // ==================== Shadow Ban ====================

    @JvmStatic
    fun isShadowBanned(peerId: Long): Boolean = AyuConfig.isShadowBanned(peerId)

    @JvmStatic
    fun isBlockedChannel(dialogId: Long): Boolean = dialogId < 0L && AyuConfig.isShadowBanned(dialogId)

    @JvmStatic
    fun isCustomFilteredPeer(peerId: Long): Boolean = peerId > 0L && AyuConfig.isShadowBanned(peerId)

    @JvmStatic
    fun hasShadowBans(): Boolean = AyuConfig.shadowBanIds.isNotEmpty()

    @JvmStatic
    fun shouldHideSenders(): Boolean = AyuConfig.hideFromBlocked || hasShadowBans()

    @JvmStatic
    fun getShadowBanIds(): Set<Long> = AyuConfig.shadowBanIds

    @JvmStatic
    fun setShadowBanIds(ids: Collection<Long>) {
        val updated = LinkedHashSet<Long>()
        for (id in ids) {
            if (id != 0L) {
                updated.add(id)
            }
        }
        AyuConfig.shadowBanIds = Collections.unmodifiableSet(updated)
    }

    @JvmStatic
    fun blockPeer(dialogId: Long) {
        AyuConfig.addShadowBanId(dialogId)
    }

    @JvmStatic
    fun unblockPeer(dialogId: Long) {
        AyuConfig.removeShadowBanId(dialogId)
    }

    @JvmStatic
    fun getBlockedChannelsList(): ArrayList<Long> {
        val set = HashSet<Long>()
        for (id in AyuConfig.shadowBanIds) {
            if (id < 0L) {
                set.add(id)
            }
        }
        return checkBlockedChannels(set)
    }

    @JvmStatic
    fun getAllBlockedChannelsList(): ArrayList<Long> {
        val list = ArrayList<Long>()
        for (id in AyuConfig.shadowBanIds) {
            if (id < 0L) {
                list.add(id)
            }
        }
        list.sort()
        return list
    }

    @JvmStatic
    fun getBlockedChannelsCount(): Int {
        var count = 0
        for (id in AyuConfig.shadowBanIds) {
            if (id < 0L) count++
        }
        return count
    }

    @JvmStatic
    fun clearBlockedChannels() {
        val remaining = LinkedHashSet<Long>()
        for (id in AyuConfig.shadowBanIds) {
            if (id > 0L) {
                remaining.add(id)
            }
        }
        AyuConfig.shadowBanIds = Collections.unmodifiableSet(remaining)
    }

    @JvmStatic
    fun setBlockedChannels(dialogIds: ArrayList<Long>?) {
        val next = LinkedHashSet<Long>()
        for (id in AyuConfig.shadowBanIds) {
            if (id > 0L) {
                next.add(id)
            }
        }
        if (dialogIds != null) {
            for (dialogId in dialogIds) {
                if (dialogId != null && dialogId < 0L) {
                    next.add(dialogId)
                }
            }
        }
        AyuConfig.shadowBanIds = Collections.unmodifiableSet(next)
    }

    @JvmStatic
    fun checkBlockedChannels(blockedChannels: HashSet<Long>?): ArrayList<Long> {
        if (blockedChannels == null || blockedChannels.isEmpty()) return ArrayList()
        val filtered = ArrayList<Long>()
        try {
            val mc = MessagesController.getInstance(UserConfig.selectedAccount)
            val ms = MessagesStorage.getInstance(UserConfig.selectedAccount)
            for (did in blockedChannels) {
                if (did < 0) {
                    var chat = mc.getChat(-did)
                    if (chat == null) {
                        chat = ms.getChatSync(-did)
                    }
                    if (chat != null) {
                        filtered.add(did)
                        mc.putChat(chat, true)
                    }
                }
            }
        } catch (e: Exception) {
            logError(e)
        }
        return filtered
    }

    @JvmStatic
    fun onMessageEdited(msgId: Int, dialogId: Long) {
        val dialogCache = filteredCache[dialogId] ?: return
        synchronized(dialogCache) {
            dialogCache.remove(msgId)
        }
    }

    private fun getCustomFilteredUsersDataMap(): HashMap<Long, CustomFilteredUser> {
        customFilteredUsersData?.let { return it }
        synchronized(cacheLock) {
            customFilteredUsersData?.let { return it }
            val data = HashMap<Long, CustomFilteredUser>()
            try {
                val arr = gson.fromJson(AyuConfig.shadowBanUsersData, Array<CustomFilteredUser>::class.java)
                if (arr != null) {
                    for (item in arr) {
                        if (item != null && item.id > 0L) {
                            data[item.id] = item
                        }
                    }
                }
            } catch (_: Exception) {
            }
            customFilteredUsersData = data
            return data
        }
    }

    private fun saveCustomFilteredUsers(ids: Set<Long>, dataMap: Map<Long, CustomFilteredUser>) {
        val sortedUsers = ids.filter { it > 0L }.sorted()
        val out = ArrayList<CustomFilteredUser>(sortedUsers.size)
        val resultMap = HashMap<Long, CustomFilteredUser>(sortedUsers.size)
        for (id in sortedUsers) {
            val user = dataMap[id] ?: CustomFilteredUser().apply { this.id = id }
            out.add(user)
            resultMap[id] = user
        }
        val combined = LinkedHashSet<Long>()
        for (existing in AyuConfig.shadowBanIds) {
            if (existing < 0L) combined.add(existing)
        }
        combined.addAll(sortedUsers)
        AyuConfig.shadowBanIds = Collections.unmodifiableSet(combined)
        AyuConfig.shadowBanUsersData = gson.toJson(out.toTypedArray())
        synchronized(cacheLock) {
            customFilteredUsersData = resultMap
        }
    }

    @JvmStatic
    fun getCustomFilteredUsersList(): ArrayList<Long> {
        val list = ArrayList<Long>()
        for (id in AyuConfig.shadowBanIds) {
            if (id > 0L) list.add(id)
        }
        list.sort()
        return list
    }

    @JvmStatic
    fun getCustomFilteredUsersDataList(): ArrayList<CustomFilteredUser> {
        val map = getCustomFilteredUsersDataMap()
        val sortedIds = getCustomFilteredUsersList()
        val list = ArrayList<CustomFilteredUser>(sortedIds.size)
        for (id in sortedIds) {
            list.add(map[id] ?: CustomFilteredUser().apply { this.id = id })
        }
        return list
    }

    @JvmStatic
    fun getCustomFilteredUser(userId: Long): CustomFilteredUser? {
        if (userId <= 0L) return null
        return getCustomFilteredUsersDataMap()[userId]
    }

    @JvmStatic
    fun setCustomFilteredUsersData(users: ArrayList<CustomFilteredUser>?) {
        val ids = LinkedHashSet<Long>()
        val map = HashMap<Long, CustomFilteredUser>()
        if (users != null) {
            for (item in users) {
                if (item != null && item.id > 0L) {
                    ids.add(item.id)
                    map[item.id] = item
                }
            }
        }
        saveCustomFilteredUsers(ids, map)
    }

    @JvmStatic
    fun setCustomFilteredUsers(ids: ArrayList<Long>?) {
        val set = LinkedHashSet<Long>()
        val current = HashMap(getCustomFilteredUsersDataMap())
        val data = HashMap<Long, CustomFilteredUser>()
        if (ids != null) {
            for (id in ids) {
                if (id != null && id > 0L) {
                    set.add(id)
                    data[id] = current[id] ?: CustomFilteredUser().apply { this.id = id }
                }
            }
        }
        saveCustomFilteredUsers(set, data)
    }

    @JvmStatic
    fun updateCustomFilteredUserFromLocalUser(user: TLRPC.User?) {
        if (user == null || user.id <= 0L || !isCustomFilteredPeer(user.id)) {
            return
        }
        val ids = getCustomFilteredUsersList().toHashSet()
        val map = HashMap(getCustomFilteredUsersDataMap())
        val current = map[user.id] ?: CustomFilteredUser().apply { id = user.id }
        var changed = false
        val username = UserObject.getPublicUsername(user)
        val displayName = UserObject.getUserName(user)
        if (user.access_hash != 0L && current.accessHash != user.access_hash) {
            current.accessHash = user.access_hash
            changed = true
        }
        if (current.username != username) {
            current.username = username
            changed = true
        }
        if (current.displayName != displayName) {
            current.displayName = displayName
            changed = true
        }
        if (changed) {
            map[user.id] = current
            saveCustomFilteredUsers(ids, map)
        }
    }

    class FilterModel {
        @Expose
        @JvmField
        var regex: String? = null

        @Expose
        @JvmField
        var caseInsensitive: Boolean = false

        @Expose
        @JvmField
        var enabled: Boolean = true

        @Expose
        @JvmField
        var reversed: Boolean = false

        @JvmField
        @Transient
        var pattern: Pattern? = null

        // Legacy fields for deserialization migration only
        @JvmField
        var enabledGroups: ArrayList<Long>? = null

        @JvmField
        var disabledGroups: ArrayList<Long>? = null

        fun buildPattern() {
            val raw = regex
            if (raw.isNullOrEmpty()) {
                pattern = null
                return
            }
            var flags = Pattern.MULTILINE
            if (caseInsensitive) {
                flags = flags or Pattern.CASE_INSENSITIVE
            }
            pattern = try {
                Pattern.compile(raw, flags)
            } catch (e: Exception) {
                logError(e)
                null
            }
        }

        fun matches(text: CharSequence): Boolean {
            val compiled = pattern ?: return false
            return compiled.matcher(text).find() != reversed
        }

        fun sameAs(other: FilterModel?): Boolean {
            return other != null
                && regex != null
                && regex == other.regex
                && caseInsensitive == other.caseInsensitive
                && reversed == other.reversed
        }

        fun migrateFromLegacy(dialogId: Long): Boolean {
            if (enabledGroups == null && disabledGroups == null) {
                return false
            }
            val defaultEnabled = enabledGroups?.contains(0L) == true
            enabled = if (defaultEnabled) {
                disabledGroups?.contains(dialogId) != true
            } else {
                enabledGroups?.contains(dialogId) == true
            }
            enabledGroups = null
            disabledGroups = null
            return true
        }
    }

    class ChatFilterEntry {
        @Expose
        @JvmField
        var dialogId: Long = 0

        @Expose
        @JvmField
        var filters: ArrayList<FilterModel>? = null
    }

    class CustomFilteredUser {
        @Expose
        @JvmField
        var id: Long = 0

        @Expose
        @JvmField
        var accessHash: Long = 0

        @Expose
        @JvmField
        var username: String? = null

        @Expose
        @JvmField
        var displayName: String? = null
    }
}
