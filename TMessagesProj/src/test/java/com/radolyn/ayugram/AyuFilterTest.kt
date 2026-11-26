package com.radolyn.ayugram

import com.radolyn.ayugram.filters.AyuFilter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AyuFilterTest {

    @Before
    fun setUp() {
        AyuConfig.resetForTests()
        AyuFilter.clearAllFilters()
        AyuFilter.rebuildCache()
    }

    @After
    fun tearDown() {
        AyuFilter.clearAllFilters()
        AyuFilter.rebuildCache()
        AyuConfig.resetForTests()
    }

    @Test
    fun regexFilters_normalCaseSensitiveCaseInsensitiveAndReversed() {
        AyuConfig.filtersEnabled = true
        AyuConfig.filtersEnableInChats = true

        // Global case-sensitive filter
        AyuFilter.addFilter("SecretWord", caseInsensitive = false, reversed = false)
        assertTrue(AyuFilter.isTextFiltered("Contains SecretWord here", dialogId = -1001L))
        assertFalse(AyuFilter.isTextFiltered("Contains secretword here", dialogId = -1001L))

        // Outgoing owner messages are never filtered
        assertFalse(AyuFilter.isTextFiltered("Contains SecretWord here", dialogId = -1001L, isOutOwner = true))

        // Replace with case-insensitive filter
        AyuFilter.clearAllFilters()
        AyuFilter.addFilter("crypto\\s+giveaway", caseInsensitive = true, reversed = false)
        assertTrue(AyuFilter.isTextFiltered("Join CRYPTO   GIVEAWAY now!", dialogId = -2002L))
        assertFalse(AyuFilter.isTextFiltered("Normal discussion", dialogId = -2002L))

        // Reversed filter (blocks anything NOT matching the allowed pattern)
        AyuFilter.clearAllFilters()
        AyuFilter.addFilter("^\\[NEWS\\]", caseInsensitive = false, reversed = true)
        assertFalse(AyuFilter.isTextFiltered("[NEWS] Release notes", dialogId = -3003L))
        assertTrue(AyuFilter.isTextFiltered("Random off-topic chat", dialogId = -3003L))
    }

    @Test
    fun invalidRegex_doesNotThrowAndDoesNotBreakValidFilters() {
        AyuConfig.filtersEnabled = true
        AyuFilter.addFilter("[unclosed((", caseInsensitive = true, reversed = false)
        AyuFilter.addFilter("blocked_phrase", caseInsensitive = true, reversed = false)

        val filters = AyuFilter.getRegexFilters()
        assertEquals(2, filters.size)

        assertTrue(AyuFilter.isTextFiltered("Contains BLOCKED_PHRASE", dialogId = -500L))
        assertFalse(AyuFilter.isTextFiltered("Clean message", dialogId = -500L))
    }

    @Test
    fun privateChatToggleAndDialogExclusionsAndChatSpecificFilters() {
        AyuConfig.filtersEnabled = true
        AyuConfig.filtersEnableInChats = false
        AyuFilter.addFilter("spam", caseInsensitive = true, reversed = false)

        // Private chat (>0) ignores global filters when filtersEnableInChats = false
        assertFalse(AyuFilter.isTextFiltered("spam link", dialogId = 42L))
        // Channel/group (<0) still uses global filters
        assertTrue(AyuFilter.isTextFiltered("spam link", dialogId = -42L))

        // Chat-specific filter applies to that private dialog even when filtersEnableInChats = false
        AyuFilter.addChatFilter(dialogId = 42L, text = "vip_offer", caseInsensitive = true, reversed = false)
        assertTrue(AyuFilter.isTextFiltered("VIP_OFFER inside", dialogId = 42L))

        // Excluded dialog bypasses both global and per-chat filters
        AyuFilter.setDialogExcluded(42L, true)
        AyuFilter.setDialogExcluded(-42L, true)
        assertFalse(AyuFilter.isTextFiltered("VIP_OFFER inside", dialogId = 42L))
        assertFalse(AyuFilter.isTextFiltered("spam link", dialogId = -42L))
    }

    @Test
    fun messageFilterCache_invalidatedByOnMessageEdited() {
        AyuConfig.filtersEnabled = true
        val dialogId = -999L
        val msgId = 101
        AyuFilter.addFilter("forbidden", caseInsensitive = true, reversed = false)

        assertTrue(AyuFilter.isMessageFilteredCached(msgId, dialogId, "this is forbidden"))

        // Cached result remains true until onMessageEdited invalidates this messageId
        assertTrue(AyuFilter.isMessageFilteredCached(msgId, dialogId, "edited clean text"))

        AyuFilter.onMessageEdited(msgId, dialogId)
        assertFalse(AyuFilter.isMessageFilteredCached(msgId, dialogId, "edited clean text"))
    }

    @Test
    fun shadowBan_peerBlockingAndChecking() {
        assertFalse(AyuFilter.hasShadowBans())
        assertFalse(AyuFilter.shouldHideSenders())

        val userId = 123456L
        val channelId = -100987654L

        AyuFilter.blockPeer(userId)
        AyuFilter.blockPeer(channelId)

        assertTrue(AyuFilter.hasShadowBans())
        assertTrue(AyuFilter.shouldHideSenders())
        assertTrue(AyuFilter.isShadowBanned(userId))
        assertTrue(AyuFilter.isShadowBanned(channelId))
        assertTrue(AyuFilter.isCustomFilteredPeer(userId))
        assertFalse(AyuFilter.isCustomFilteredPeer(channelId))
        assertTrue(AyuFilter.isBlockedChannel(channelId))
        assertFalse(AyuFilter.isBlockedChannel(userId))

        AyuFilter.unblockPeer(userId)
        assertFalse(AyuFilter.isShadowBanned(userId))
        assertTrue(AyuFilter.isShadowBanned(channelId))

        AyuFilter.clearBlockedChannels()
        assertFalse(AyuFilter.hasShadowBans())

        AyuConfig.hideFromBlocked = true
        assertTrue(AyuFilter.shouldHideSenders())
    }
}
