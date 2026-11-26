package com.radolyn.ayugram.filters

import android.text.TextUtils
import android.util.SparseBooleanArray
import androidx.core.util.Consumer
import com.radolyn.ayugram.AyuConfig
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ChatObject
import org.telegram.messenger.MessageObject
import org.telegram.messenger.MessagesController
import org.telegram.messenger.UserConfig
import org.telegram.tgnet.ConnectionsManager
import org.telegram.tgnet.TLRPC

object ReactionFilter {

    data class ReactionCountResult(
        @JvmField val counts: ArrayList<TLRPC.ReactionCount>,
        @JvmField val totalCount: Int,
        @JvmField val hasReactionsFromOtherUsers: Boolean
    )

    @JvmStatic
    fun shouldFilter(currentAccount: Int, message: TLRPC.Message?): Boolean {
        return message != null && shouldFilter(currentAccount, MessageObject.getDialogId(message))
    }

    @JvmStatic
    fun shouldFilter(currentAccount: Int, dialogId: Long): Boolean {
        if (dialogId >= 0L || !AyuFilter.shouldHideSenders()) {
            return false
        }
        val account = if (currentAccount >= 0) currentAccount else UserConfig.selectedAccount
        return ChatObject.isMegagroup(MessagesController.getInstance(account).getChat(-dialogId))
    }

    @JvmStatic
    fun isBlockedPeer(currentAccount: Int, dialogId: Long, peerId: Long): Boolean {
        if (!shouldFilter(currentAccount, dialogId) || peerId == 0L) {
            return false
        }
        val account = if (currentAccount >= 0) currentAccount else UserConfig.selectedAccount
        if (AyuConfig.hideFromBlocked && MessagesController.getInstance(account).blockePeers.indexOfKey(peerId) >= 0) {
            return true
        }
        return AyuFilter.isShadowBanned(peerId)
    }

    @JvmStatic
    fun hasUnreadReactions(currentAccount: Int, message: TLRPC.Message?): Boolean {
        return message != null && hasUnreadReactions(currentAccount, MessageObject.getDialogId(message), message.reactions)
    }

    @JvmStatic
    fun hasUnreadReactions(currentAccount: Int, dialogId: Long, reactions: TLRPC.TL_messageReactions?): Boolean {
        val recent = reactions?.recent_reactions ?: return false
        if (!shouldFilter(currentAccount, dialogId)) {
            for (i in 0 until recent.size) {
                val reaction = recent[i]
                if (reaction != null && reaction.unread) {
                    return true
                }
            }
            return false
        }
        for (i in 0 until recent.size) {
            val reaction = recent[i]
            if (reaction != null && reaction.unread && !isBlockedPeer(currentAccount, dialogId, MessageObject.getPeerId(reaction.peer_id))) {
                return true
            }
        }
        return false
    }

    @JvmStatic
    fun hasReactions(currentAccount: Int, message: TLRPC.Message?): Boolean {
        return message != null && hasReactions(currentAccount, MessageObject.getDialogId(message), message.reactions)
    }

    @JvmStatic
    fun hasReactions(currentAccount: Int, dialogId: Long, reactions: TLRPC.TL_messageReactions?): Boolean {
        val results = reactions?.results ?: return false
        if (!shouldFilter(currentAccount, dialogId)) {
            return results.isNotEmpty()
        }
        for (i in 0 until results.size) {
            if (getFilteredReactionCount(currentAccount, dialogId, reactions, results[i]) > 0) {
                return true
            }
        }
        return false
    }

    @JvmStatic
    fun getFirstReaction(currentAccount: Int, dialogId: Long, reactions: TLRPC.TL_messageReactions?): TLRPC.MessagePeerReaction? {
        val recent = reactions?.recent_reactions ?: return null
        if (!shouldFilter(currentAccount, dialogId)) {
            return if (recent.isEmpty()) null else recent[0]
        }
        for (i in 0 until recent.size) {
            val reaction = recent[i]
            if (reaction != null && !isBlockedPeer(currentAccount, dialogId, MessageObject.getPeerId(reaction.peer_id))) {
                return reaction
            }
        }
        return null
    }

    @JvmStatic
    fun getReactionCounts(currentAccount: Int, dialogId: Long, reactions: TLRPC.TL_messageReactions?): ArrayList<TLRPC.ReactionCount> {
        val results = reactions?.results ?: return ArrayList()
        if (!shouldFilter(currentAccount, dialogId)) {
            return results
        }
        var changed = false
        val visible = ArrayList<TLRPC.ReactionCount>(results.size)
        for (i in 0 until results.size) {
            val reactionCount = results[i]
            val visibleCount = getFilteredReactionCount(currentAccount, dialogId, reactions, reactionCount)
            if (visibleCount <= 0 && (reactionCount == null || !reactionCount.chosen)) {
                changed = true
                continue
            }
            if (reactionCount != null && visibleCount == reactionCount.count) {
                visible.add(reactionCount)
            } else {
                changed = true
                visible.add(copyReactionCountWithCount(reactionCount, visibleCount))
            }
        }
        return if (changed) visible else results
    }

    @JvmStatic
    fun getReactionCountResult(currentAccount: Int, dialogId: Long, reactions: TLRPC.TL_messageReactions?): ReactionCountResult {
        val results = reactions?.results ?: return ReactionCountResult(ArrayList(), 0, false)
        if (!shouldFilter(currentAccount, dialogId)) {
            var hasReactionsFromOtherUsers = false
            var count = 0
            for (r in results) {
                if (r == null) continue
                count += r.count
                if (r.count > 1 || !r.chosen) {
                    hasReactionsFromOtherUsers = true
                }
            }
            return ReactionCountResult(results, count, hasReactionsFromOtherUsers)
        }
        var changed = false
        var totalCount = 0
        var hasReactionsFromOtherUsers = false
        val visible = ArrayList<TLRPC.ReactionCount>(results.size)
        for (i in 0 until results.size) {
            val reactionCount = results[i]
            val visibleCount = getFilteredReactionCount(currentAccount, dialogId, reactions, reactionCount)
            totalCount += visibleCount
            if (reactionCount != null && visibleCount > 0 && (visibleCount > 1 || !reactionCount.chosen)) {
                hasReactionsFromOtherUsers = true
            }
            if (visibleCount <= 0 && (reactionCount == null || !reactionCount.chosen)) {
                changed = true
                continue
            }
            if (reactionCount != null && visibleCount == reactionCount.count) {
                visible.add(reactionCount)
            } else {
                changed = true
                visible.add(copyReactionCountWithCount(reactionCount, visibleCount))
            }
        }
        return ReactionCountResult(if (changed) visible else results, totalCount, hasReactionsFromOtherUsers)
    }

    @JvmStatic
    fun getReactionCount(currentAccount: Int, dialogId: Long, reactions: TLRPC.TL_messageReactions?, reactionCount: TLRPC.ReactionCount?): Int {
        if (reactionCount == null) return 0
        val count = reactionCount.count
        if (!shouldFilter(currentAccount, dialogId)) {
            return count
        }
        return getFilteredReactionCount(currentAccount, dialogId, reactions, reactionCount)
    }

    private fun getFilteredReactionCount(
        currentAccount: Int,
        dialogId: Long,
        reactions: TLRPC.TL_messageReactions?,
        reactionCount: TLRPC.ReactionCount?
    ): Int {
        if (reactionCount == null) return 0
        var count = reactionCount.count
        val recent = reactions?.recent_reactions
        if (recent == null || recent.isEmpty()) {
            return count
        }
        for (i in 0 until recent.size) {
            val reaction = recent[i]
            if (reaction != null
                && isBlockedPeer(currentAccount, dialogId, MessageObject.getPeerId(reaction.peer_id))
                && reactionsEqual(reaction.reaction, reactionCount.reaction)
            ) {
                count--
            }
        }
        return maxOf(0, count)
    }

    @JvmStatic
    fun getPeerReactions(
        currentAccount: Int,
        dialogId: Long,
        reactions: ArrayList<TLRPC.MessagePeerReaction>?
    ): ArrayList<TLRPC.MessagePeerReaction> {
        val visibleReactions = ArrayList<TLRPC.MessagePeerReaction>()
        if (reactions == null) return visibleReactions
        if (!shouldFilter(currentAccount, dialogId)) return reactions
        for (i in 0 until reactions.size) {
            val reaction = reactions[i]
            if (!isBlockedPeer(currentAccount, dialogId, MessageObject.getPeerId(reaction.peer_id))) {
                visibleReactions.add(reaction)
            }
        }
        return visibleReactions
    }

    @JvmStatic
    fun shouldShowReactionMention(currentAccount: Int, reactionMentionCount: Int, messageObject: MessageObject?): Boolean {
        if (reactionMentionCount <= 0) return false
        val owner = messageObject?.messageOwner ?: return true
        val dialogId = MessageObject.getDialogId(owner)
        if (!shouldFilter(currentAccount, dialogId)) return true
        val recent = owner.reactions?.recent_reactions
        if (recent == null || recent.isEmpty()) return true
        var hasUnreadReaction = false
        for (i in 0 until recent.size) {
            val reaction = recent[i]
            if (reaction != null && reaction.unread) {
                hasUnreadReaction = true
                if (!isBlockedPeer(currentAccount, dialogId, MessageObject.getPeerId(reaction.peer_id))) {
                    return true
                }
            }
        }
        return !hasUnreadReaction || reactionMentionCount > 1
    }

    @JvmStatic
    fun requestNextReactionMention(
        messagesController: MessagesController,
        currentAccount: Int,
        dialogId: Long,
        topicId: Long,
        addOffset: Int,
        callback: Consumer<Int>
    ) {
        requestNextReactionMention(messagesController, currentAccount, dialogId, topicId, addOffset, 0, callback)
    }

    private fun requestNextReactionMention(
        messagesController: MessagesController,
        currentAccount: Int,
        dialogId: Long,
        topicId: Long,
        addOffset: Int,
        lastVisibleMessageId: Int,
        callback: Consumer<Int>
    ) {
        val req = TLRPC.TL_messages_getUnreadReactions().apply {
            peer = messagesController.getInputPeer(dialogId)
            limit = 10
            add_offset = addOffset
            if (messagesController.isMonoForum(dialogId) && topicId != 0L) {
                saved_peer_id = messagesController.getInputPeer(topicId)
                flags = flags or 2
            }
        }
        ConnectionsManager.getInstance(currentAccount).sendRequestTyped(req, AndroidUtilities::runOnUIThread) { res, error ->
            var messageId = lastVisibleMessageId
            if (error == null && res != null && res.messages != null && res.messages.isNotEmpty()) {
                for (i in 0 until res.messages.size) {
                    val message = res.messages[i]
                    if (hasUnreadReactions(currentAccount, message)) {
                        messageId = message.id
                    }
                }
                val nextAddOffset = addOffset + res.messages.size
                val canLoadMore = if (res.count > 0) nextAddOffset < res.count else res.messages.size == 10
                if (canLoadMore) {
                    requestNextReactionMention(messagesController, currentAccount, dialogId, topicId, nextAddOffset, messageId, callback)
                    return@sendRequestTyped
                }
            }
            val finalMessageId = messageId
            AndroidUtilities.runOnUIThread { callback.accept(finalMessageId) }
        }
    }

    @JvmStatic
    fun markHiddenUnreadReactionsAsRead(
        messagesController: MessagesController,
        currentAccount: Int,
        dialogId: Long,
        topicId: Long,
        messages: ArrayList<MessageObject>,
        reactionsMentionCount: Int
    ): Int {
        if (reactionsMentionCount <= 0 || !shouldFilter(currentAccount, dialogId)) {
            return reactionsMentionCount
        }
        var hiddenMessages: ArrayList<MessageObject>? = null
        for (i in 0 until messages.size) {
            val messageObject = messages[i]
            if (canMarkUnreadReactionsAsHiddenRead(currentAccount, messageObject)) {
                if (hiddenMessages == null) hiddenMessages = ArrayList()
                hiddenMessages.add(messageObject)
            }
        }
        return markHiddenUnreadReactionMessagesAsRead(messagesController, dialogId, topicId, hiddenMessages, reactionsMentionCount)
    }

    @JvmStatic
    fun markHiddenUnreadReactionAsRead(
        messagesController: MessagesController,
        currentAccount: Int,
        dialogId: Long,
        topicId: Long,
        messageObject: MessageObject,
        reactionsMentionCount: Int
    ): Int {
        if (reactionsMentionCount <= 0 || !shouldFilter(currentAccount, dialogId)) {
            return reactionsMentionCount
        }
        if (canMarkUnreadReactionsAsHiddenRead(currentAccount, messageObject)) {
            val hiddenMessages = ArrayList<MessageObject>(1).apply { add(messageObject) }
            return markHiddenUnreadReactionMessagesAsRead(messagesController, dialogId, topicId, hiddenMessages, reactionsMentionCount)
        }
        return reactionsMentionCount
    }

    @JvmStatic
    fun markHiddenUnreadReactionsAsRead(
        messagesController: MessagesController,
        currentAccount: Int,
        dialogId: Long,
        topicId: Long,
        messageObject: MessageObject,
        reactionsMentionCount: Int,
        countConsumer: Consumer<Int>
    ): Boolean {
        val newCount = markHiddenUnreadReactionAsRead(messagesController, currentAccount, dialogId, topicId, messageObject, reactionsMentionCount)
        countConsumer.accept(newCount)
        return reactionsMentionCount != newCount
    }

    private fun markHiddenUnreadReactionMessagesAsRead(
        messagesController: MessagesController,
        dialogId: Long,
        topicId: Long,
        hiddenMessages: ArrayList<MessageObject>?,
        reactionsMentionCount: Int
    ): Int {
        if (hiddenMessages == null || hiddenMessages.isEmpty()) {
            return reactionsMentionCount
        }
        val unreadReactions = SparseBooleanArray()
        for (i in 0 until hiddenMessages.size) {
            unreadReactions.put(hiddenMessages[i].id, false)
        }
        messagesController.checkUnreadReactions(dialogId, topicId, unreadReactions)
        for (i in 0 until hiddenMessages.size) {
            hiddenMessages[i].markReactionsAsRead()
        }
        val newCount = maxOf(0, reactionsMentionCount - hiddenMessages.size)
        if (newCount == 0) {
            messagesController.markReactionsAsRead(dialogId, topicId)
        }
        return newCount
    }

    private fun canMarkUnreadReactionsAsHiddenRead(currentAccount: Int, messageObject: MessageObject?): Boolean {
        val recent = messageObject?.messageOwner?.reactions?.recent_reactions
        if (recent == null || recent.isEmpty()) {
            return false
        }
        val dialogId = messageObject.dialogId
        var hasUnreadReaction = false
        for (i in 0 until recent.size) {
            val reaction = recent[i]
            if (reaction == null || !reaction.unread) continue
            hasUnreadReaction = true
            if (!isBlockedPeer(currentAccount, dialogId, MessageObject.getPeerId(reaction.peer_id))) {
                return false
            }
        }
        return hasUnreadReaction
    }

    private fun copyReactionCountWithCount(reactionCount: TLRPC.ReactionCount?, count: Int): TLRPC.ReactionCount {
        val copy = TLRPC.TL_reactionCount()
        if (reactionCount == null) {
            copy.count = maxOf(0, count)
            return copy
        }
        copy.flags = reactionCount.flags
        copy.chosen_order = reactionCount.chosen_order
        copy.chosen = reactionCount.chosen
        copy.lastDrawnPosition = reactionCount.lastDrawnPosition
        copy.reaction = reactionCount.reaction
        copy.count = maxOf(0, count)
        return copy
    }

    private fun reactionsEqual(reaction: TLRPC.Reaction?, reaction1: TLRPC.Reaction?): Boolean {
        if (reaction is TLRPC.TL_reactionEmoji && reaction1 is TLRPC.TL_reactionEmoji) {
            return TextUtils.equals(reaction.emoticon, reaction1.emoticon)
        }
        if (reaction is TLRPC.TL_reactionCustomEmoji && reaction1 is TLRPC.TL_reactionCustomEmoji) {
            return reaction.document_id == reaction1.document_id
        }
        return reaction is TLRPC.TL_reactionPaid && reaction1 is TLRPC.TL_reactionPaid
    }
}
