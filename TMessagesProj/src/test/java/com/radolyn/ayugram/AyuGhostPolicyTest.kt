package com.radolyn.ayugram

import com.radolyn.ayugram.utils.AyuGhostPreferences
import com.radolyn.ayugram.utils.AyuGhostUtils
import com.radolyn.ayugram.utils.AyuGhostUtils.GhostPolicyAction
import com.radolyn.ayugram.utils.AyuGhostUtils.GhostRequestKind
import com.radolyn.ayugram.utils.AyuState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.telegram.tgnet.RequestDelegate
import org.telegram.tgnet.TLObject
import org.telegram.tgnet.TLRPC
import org.telegram.tgnet.tl.TL_account
import org.telegram.tgnet.tl.TL_stories

class AyuGhostPolicyTest {

    @Before
    fun setUp() {
        AyuConfig.resetForTests()
        AyuGhostPreferences.clearCache()
        AyuState.resetForTests()
        AyuGhostUtils.clearBypassedForTests()
        AyuGhostUtils.storyGhostSession = false
    }

    @After
    fun tearDown() {
        AyuGhostUtils.storyGhostSession = false
        AyuGhostUtils.clearBypassedForTests()
        AyuState.resetForTests()
        AyuGhostPreferences.clearCache()
        AyuConfig.resetForTests()
    }

    private fun userPeer(userId: Long): TLRPC.TL_inputPeerUser =
        TLRPC.TL_inputPeerUser().apply {
            user_id = userId
            access_hash = 123L
        }

    private fun channelPeer(channelId: Long): TLRPC.TL_inputPeerChannel =
        TLRPC.TL_inputPeerChannel().apply {
            channel_id = channelId
            access_hash = 456L
        }

    private fun inputChannel(channelId: Long): TLRPC.TL_inputChannel =
        TLRPC.TL_inputChannel().apply {
            channel_id = channelId
            access_hash = 789L
        }

    @Test
    fun requestClassification_mapsExpectedKinds() {
        assertEquals(
            GhostRequestKind.READ_MESSAGE,
            AyuGhostUtils.classifyRequest(TLRPC.TL_messages_readHistory())
        )
        assertEquals(
            GhostRequestKind.READ_MESSAGE,
            AyuGhostUtils.classifyRequest(TLRPC.TL_channels_readHistory())
        )
        assertEquals(
            GhostRequestKind.READ_MESSAGE,
            AyuGhostUtils.classifyRequest(TLRPC.TL_messages_readDiscussion())
        )
        assertEquals(
            GhostRequestKind.READ_MESSAGE,
            AyuGhostUtils.classifyRequest(TLRPC.TL_messages_readMessageContents())
        )
        assertEquals(
            GhostRequestKind.READ_MESSAGE,
            AyuGhostUtils.classifyRequest(TLRPC.TL_channels_readMessageContents())
        )
        assertEquals(
            GhostRequestKind.TYPING,
            AyuGhostUtils.classifyRequest(TLRPC.TL_messages_setTyping())
        )
        assertEquals(
            GhostRequestKind.READ_STORIES,
            AyuGhostUtils.classifyRequest(TL_stories.TL_stories_readStories())
        )
        assertEquals(
            GhostRequestKind.READ_STORIES,
            AyuGhostUtils.classifyRequest(TL_stories.TL_stories_incrementStoryViews())
        )
        assertEquals(
            GhostRequestKind.GET_MESSAGES_VIEWS,
            AyuGhostUtils.classifyRequest(TLRPC.TL_messages_getMessagesViews())
        )
        assertEquals(
            GhostRequestKind.UPDATE_STATUS,
            AyuGhostUtils.classifyRequest(TL_account.updateStatus())
        )
        assertEquals(
            GhostRequestKind.MESSAGE_SEND,
            AyuGhostUtils.classifyRequest(TLRPC.TL_messages_sendMessage())
        )
    }

    @Test
    fun defaults_ghostDisabled_allowsAllRequests() {
        val requests = listOf(
            TLRPC.TL_messages_readHistory().apply { peer = userPeer(42L); max_id = 10 },
            TLRPC.TL_channels_readHistory().apply { channel = inputChannel(100L); max_id = 20 },
            TLRPC.TL_messages_readDiscussion().apply { peer = channelPeer(100L); msg_id = 1; read_max_id = 2 },
            TLRPC.TL_messages_readMessageContents().apply { id.add(5) },
            TLRPC.TL_channels_readMessageContents().apply { channel = inputChannel(100L); id.add(6) },
            TLRPC.TL_messages_setTyping().apply { peer = userPeer(42L) },
            TL_stories.TL_stories_readStories().apply { peer = userPeer(42L); max_id = 3 },
            TL_stories.TL_stories_incrementStoryViews().apply { peer = userPeer(42L); id.add(4) },
            TLRPC.TL_messages_getMessagesViews().apply { peer = channelPeer(100L); increment = true },
            TL_account.updateStatus().apply { offline = false }
        )

        for (req in requests) {
            val decision = AyuGhostUtils.evaluateRequestPolicy(req)
            assertEquals("Expected ALLOW for ${req.javaClass.simpleName}", GhostPolicyAction.ALLOW, decision.action())
            assertFalse(decision.isBlocked)
        }
    }

    @Test
    fun ghostEnabled_blocksReadTypingStories_stripsViewsAndForcesOffline() {
        AyuConfig.setGhostMode(true, useLocks = false)

        val readHistory = TLRPC.TL_messages_readHistory().apply { peer = userPeer(42L); max_id = 10 }
        val readChannel = TLRPC.TL_channels_readHistory().apply { channel = inputChannel(100L); max_id = 20 }
        val readDiscussion = TLRPC.TL_messages_readDiscussion().apply { peer = channelPeer(100L) }
        val readContents = TLRPC.TL_messages_readMessageContents().apply { id.add(5) }
        val readChanContents = TLRPC.TL_channels_readMessageContents().apply { channel = inputChannel(100L); id.add(6) }

        for (req in listOf(readHistory, readChannel, readDiscussion, readContents, readChanContents)) {
            val d = AyuGhostUtils.evaluateRequestPolicy(req)
            assertEquals(GhostPolicyAction.BLOCK_WITH_FAKE_READ, d.action())
            assertTrue(d.isBlocked)
        }

        // Fake affectedMessages response delivered on blocked read intercept
        var fakeResponse: TLObject? = null
        val interceptRead = AyuGhostUtils.interceptRequest(readHistory, RequestDelegate { response, error ->
            assertNull(error)
            fakeResponse = response
        })
        assertTrue(interceptRead.blockRequest())
        assertTrue(fakeResponse is TLRPC.TL_messages_affectedMessages)
        assertEquals(-1, (fakeResponse as TLRPC.TL_messages_affectedMessages).pts)
        assertEquals(0, (fakeResponse as TLRPC.TL_messages_affectedMessages).pts_count)

        // Typing
        val typing = TLRPC.TL_messages_setTyping().apply { peer = userPeer(42L) }
        assertEquals(GhostPolicyAction.BLOCK, AyuGhostUtils.evaluateRequestPolicy(typing).action())
        assertTrue(AyuGhostUtils.interceptRequest(typing, null).blockRequest())

        // Stories
        val readStories = TL_stories.TL_stories_readStories().apply { peer = userPeer(42L); max_id = 1 }
        val incStories = TL_stories.TL_stories_incrementStoryViews().apply { peer = userPeer(42L); id.add(1) }
        assertEquals(GhostPolicyAction.BLOCK, AyuGhostUtils.evaluateRequestPolicy(readStories).action())
        assertEquals(GhostPolicyAction.BLOCK, AyuGhostUtils.evaluateRequestPolicy(incStories).action())

        // getMessagesViews with increment = true -> strip increment flag instead of blocking
        val viewsWithInc = TLRPC.TL_messages_getMessagesViews().apply {
            peer = channelPeer(100L)
            id.add(11)
            increment = true
        }
        assertEquals(
            GhostPolicyAction.STRIP_VIEWS_INCREMENT,
            AyuGhostUtils.evaluateRequestPolicy(viewsWithInc).action()
        )
        val viewsIntercept = AyuGhostUtils.interceptRequest(viewsWithInc, null)
        assertFalse(viewsIntercept.blockRequest())
        assertFalse(viewsWithInc.increment)

        // getMessagesViews with increment = false -> already safe, allowed cleanly
        val viewsNoInc = TLRPC.TL_messages_getMessagesViews().apply {
            peer = channelPeer(100L)
            id.add(11)
            increment = false
        }
        assertEquals(GhostPolicyAction.ALLOW, AyuGhostUtils.evaluateRequestPolicy(viewsNoInc).action())

        // updateStatus -> force offline = true
        val onlineStatus = TL_account.updateStatus().apply { offline = false }
        assertEquals(
            GhostPolicyAction.FORCE_OFFLINE_STATUS,
            AyuGhostUtils.evaluateRequestPolicy(onlineStatus).action()
        )
        val statusIntercept = AyuGhostUtils.interceptRequest(onlineStatus, null)
        assertFalse(statusIntercept.blockRequest())
        assertTrue(onlineStatus.offline)
    }

    @Test
    fun perChatExclusions_overrideReadAndTypingBlocksForExcludedDialog() {
        AyuConfig.setGhostMode(true, useLocks = false)

        val excludedUserId = 777L
        val otherUserId = 888L
        val excludedChannelId = 555L

        AyuGhostPreferences.setGhostModeReadExclusion(excludedUserId, true)
        AyuGhostPreferences.setGhostModeReadExclusion(-excludedChannelId, true)
        AyuGhostPreferences.setGhostModeTypingExclusion(excludedUserId, true)

        // Excluded user read & typing & stories are allowed
        assertEquals(
            GhostPolicyAction.ALLOW,
            AyuGhostUtils.evaluateRequestPolicy(
                TLRPC.TL_messages_readHistory().apply { peer = userPeer(excludedUserId) }
            ).action()
        )
        assertEquals(
            GhostPolicyAction.ALLOW,
            AyuGhostUtils.evaluateRequestPolicy(
                TLRPC.TL_messages_setTyping().apply { peer = userPeer(excludedUserId) }
            ).action()
        )
        assertEquals(
            GhostPolicyAction.ALLOW,
            AyuGhostUtils.evaluateRequestPolicy(
                TL_stories.TL_stories_readStories().apply { peer = userPeer(excludedUserId) }
            ).action()
        )

        // Excluded channel read & views are allowed
        assertEquals(
            GhostPolicyAction.ALLOW,
            AyuGhostUtils.evaluateRequestPolicy(
                TLRPC.TL_channels_readHistory().apply { channel = inputChannel(excludedChannelId) }
            ).action()
        )
        assertEquals(
            GhostPolicyAction.ALLOW,
            AyuGhostUtils.evaluateRequestPolicy(
                TLRPC.TL_channels_readMessageContents().apply { channel = inputChannel(excludedChannelId) }
            ).action()
        )
        val excludedViews = TLRPC.TL_messages_getMessagesViews().apply {
            peer = channelPeer(excludedChannelId)
            increment = true
        }
        assertEquals(GhostPolicyAction.ALLOW, AyuGhostUtils.evaluateRequestPolicy(excludedViews).action())

        // Non-excluded user still blocked for both read and typing
        assertEquals(
            GhostPolicyAction.BLOCK_WITH_FAKE_READ,
            AyuGhostUtils.evaluateRequestPolicy(
                TLRPC.TL_messages_readHistory().apply { peer = userPeer(otherUserId) }
            ).action()
        )
        assertEquals(
            GhostPolicyAction.BLOCK,
            AyuGhostUtils.evaluateRequestPolicy(
                TLRPC.TL_messages_setTyping().apply { peer = userPeer(otherUserId) }
            ).action()
        )
    }

    @Test
    fun allowReadPacket_permitsConfiguredCountThenReblocks() {
        AyuConfig.sendReadMessagePackets = false
        AyuState.setAllowReadPacket(true, 1)

        val firstRead = TLRPC.TL_messages_readHistory().apply { peer = userPeer(10L); max_id = 1 }
        val secondRead = TLRPC.TL_messages_readHistory().apply { peer = userPeer(10L); max_id = 2 }

        assertFalse(AyuGhostUtils.interceptRequest(firstRead, null).blockRequest())
        assertFalse(AyuState.getAllowReadPacket())

        var fakeCalled = false
        val secondResult = AyuGhostUtils.interceptRequest(secondRead) { response, _ ->
            fakeCalled = response is TLRPC.TL_messages_affectedMessages
        }
        assertTrue(secondResult.blockRequest())
        assertTrue(fakeCalled)
    }

    @Test
    fun bypass_permitsTaggedRequestOnceThenStopsBypassing() {
        AyuConfig.setGhostMode(true, useLocks = false)

        val req = AyuGhostUtils.bypass(
            TLRPC.TL_messages_readHistory().apply { peer = userPeer(99L); max_id = 5 }
        )

        val peekDecision = AyuGhostUtils.evaluateRequestPolicy(req)
        assertTrue(peekDecision.bypassed())
        assertEquals(GhostPolicyAction.ALLOW, peekDecision.action())

        val delegate = RequestDelegate { _, _ -> }
        val firstIntercept = AyuGhostUtils.interceptRequest(req, delegate)
        assertFalse(firstIntercept.blockRequest())
        assertSame(delegate, firstIntercept.effectiveOnComplete())

        // Once consumed by interceptRequest, same object is governed by normal Ghost Mode policy again
        val secondDecision = AyuGhostUtils.evaluateRequestPolicy(req)
        assertFalse(secondDecision.bypassed())
        assertEquals(GhostPolicyAction.BLOCK_WITH_FAKE_READ, secondDecision.action())
    }

    @Test
    fun storyGhostSession_blocksEvenWhenStoriesPacketsEnabledOrReadExcluded() {
        AyuConfig.sendReadStoriesPackets = true
        AyuGhostPreferences.setGhostModeReadExclusion(42L, true)
        AyuGhostUtils.storyGhostSession = true

        val readStories = TL_stories.TL_stories_readStories().apply { peer = userPeer(42L); max_id = 9 }
        val incStories = TL_stories.TL_stories_incrementStoryViews().apply { peer = userPeer(42L); id.add(9) }

        assertEquals(GhostPolicyAction.BLOCK, AyuGhostUtils.evaluateRequestPolicy(readStories).action())
        assertEquals(GhostPolicyAction.BLOCK, AyuGhostUtils.evaluateRequestPolicy(incStories).action())

        AyuGhostUtils.storyGhostSession = false
        assertEquals(GhostPolicyAction.ALLOW, AyuGhostUtils.evaluateRequestPolicy(readStories).action())
    }

    @Test
    fun sendSchedulingDecisions_respectExclusionsAndSettings() {
        AyuConfig.setGhostMode(true, useLocks = false)
        AyuConfig.markReadAfterSend = true
        AyuConfig.sendOfflinePacketAfterOnline = true

        val sendNormal = TLRPC.TL_messages_sendMessage().apply { peer = userPeer(11L); message = "hi" }
        val normalDecision = AyuGhostUtils.evaluateRequestPolicy(sendNormal)
        assertFalse(normalDecision.isBlocked)
        assertTrue(normalDecision.scheduleReadAfterSend())
        assertTrue(normalDecision.scheduleOfflineAfterSend())

        AyuGhostPreferences.setGhostModeReadExclusion(11L, true)
        AyuGhostPreferences.setGhostModeTypingExclusion(11L, true)
        val excludedDecision = AyuGhostUtils.evaluateRequestPolicy(sendNormal)
        assertFalse(excludedDecision.scheduleReadAfterSend())
        assertFalse(excludedDecision.scheduleOfflineAfterSend())
    }

    @Test
    fun toggleGhostMode_preservesLockedFlags() {
        // Initially inactive (all send* = true, offlineAfterOnline = false)
        assertFalse(AyuConfig.isGhostModeActive())

        // Lock upload progress to true (allow typing even in ghost mode) and offline-after-online to false
        AyuConfig.sendUploadProgressLocked = true
        AyuConfig.sendUploadProgress = true
        AyuConfig.sendOfflinePacketAfterOnlineLocked = true
        AyuConfig.sendOfflinePacketAfterOnline = false

        AyuConfig.toggleGhostMode()

        // Unlocked ghost flags turned on (send* = false)
        assertFalse(AyuConfig.sendReadMessagePackets)
        assertFalse(AyuConfig.sendReadStoriesPackets)
        assertFalse(AyuConfig.sendOnlinePackets)
        // Locked flags kept their original values
        assertTrue(AyuConfig.sendUploadProgress)
        assertFalse(AyuConfig.sendOfflinePacketAfterOnline)
        // Ghost mode is considered active because all unlocked flags are in ghost state
        assertTrue(AyuConfig.isGhostModeActive())

        // Toggle back off -> unlocked flags revert, locked flags still untouched
        AyuConfig.sendReadStoriesPacketsLocked = true
        AyuConfig.toggleGhostMode()
        assertTrue(AyuConfig.sendReadMessagePackets)
        assertTrue(AyuConfig.sendOnlinePackets)
        assertFalse(AyuConfig.sendReadStoriesPackets)
        assertTrue(AyuConfig.sendUploadProgress)
        assertFalse(AyuConfig.sendOfflinePacketAfterOnline)

        // useLocks = false overrides locked flags too
        AyuConfig.setGhostMode(true, useLocks = false)
        assertFalse(AyuConfig.sendUploadProgress)
        assertTrue(AyuConfig.sendOfflinePacketAfterOnline)
    }

    @Test
    fun encryptedChatExclusions_useEncryptedDialogIdBitmask() {
        AyuConfig.setGhostMode(true, useLocks = false)

        val chatId = 12345
        val encryptedDialogId = org.telegram.messenger.DialogObject.makeEncryptedDialogId(chatId.toLong())
        assertEquals(encryptedDialogId, AyuGhostUtils.getDialogId(TLRPC.TL_inputEncryptedChat().apply { chat_id = chatId }))

        // Excluding regular user 12345 must NOT unblock encrypted chat 12345
        AyuGhostPreferences.setGhostModeReadExclusion(chatId.toLong(), true)
        AyuGhostPreferences.setGhostModeTypingExclusion(chatId.toLong(), true)
        val encRead = TLRPC.TL_messages_readEncryptedHistory().apply {
            peer = TLRPC.TL_inputEncryptedChat().apply { chat_id = chatId }
        }
        val encTyping = TLRPC.TL_messages_setEncryptedTyping().apply {
            peer = TLRPC.TL_inputEncryptedChat().apply { chat_id = chatId }
        }
        assertEquals(GhostPolicyAction.BLOCK_WITH_FAKE_READ, AyuGhostUtils.evaluateRequestPolicy(encRead).action())
        assertEquals(GhostPolicyAction.BLOCK, AyuGhostUtils.evaluateRequestPolicy(encTyping).action())

        // Excluding the encrypted dialog ID DOES unblock both
        AyuGhostPreferences.setGhostModeReadExclusion(encryptedDialogId, true)
        AyuGhostPreferences.setGhostModeTypingExclusion(encryptedDialogId, true)
        assertEquals(GhostPolicyAction.ALLOW, AyuGhostUtils.evaluateRequestPolicy(encRead).action())
        assertEquals(GhostPolicyAction.ALLOW, AyuGhostUtils.evaluateRequestPolicy(encTyping).action())
    }

    @Test
    fun evaluateRequestPolicy_peekDoesNotConsumeAllowReadPacket() {
        AyuConfig.setGhostMode(true, useLocks = false)
        AyuState.setAllowReadPacket(true, 1)

        val req = TLRPC.TL_messages_readHistory().apply { peer = userPeer(42L) }
        // Peek twice -> still ALLOW
        assertEquals(GhostPolicyAction.ALLOW, AyuGhostUtils.evaluateRequestPolicy(req).action())
        assertEquals(GhostPolicyAction.ALLOW, AyuGhostUtils.evaluateRequestPolicy(req).action())

        // First intercept consumes the one-shot token
        assertFalse(AyuGhostUtils.interceptRequest(req, null).blockRequest())
        // Next intercept is blocked
        assertTrue(AyuGhostUtils.interceptRequest(req, null).blockRequest())
    }
}
