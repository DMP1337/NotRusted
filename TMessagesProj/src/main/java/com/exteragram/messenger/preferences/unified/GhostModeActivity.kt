package com.exteragram.messenger.preferences.unified

import android.view.View
import com.exteragram.messenger.preferences.BasePreferencesActivity
import com.radolyn.ayugram.AyuConfig
import com.radolyn.ayugram.utils.AyuGhostUtils
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import java.util.ArrayList

class GhostModeActivity : BasePreferencesActivity() {

    enum class Item {
        GHOST_MASTER,
        SEND_READ_PACKETS,
        SEND_STORIES_PACKETS,
        SEND_ONLINE_PACKETS,
        SEND_UPLOAD_PROGRESS,
        SEND_OFFLINE_AFTER_ONLINE,
        MARK_READ_AFTER_SEND,
        GHOST_SCHEDULED_SEND,
        ASK_BEFORE_OPENING_STORY,
        SILENT_MESSAGE_BY_DEFAULT,
        SHOW_GHOST_IN_DRAWER,
        SHOW_GHOST_STATUS;

        val id: Int = ordinal + 1
    }

    override fun getTitle(): String = getString(R.string.AyuSpecsGhostMode)

    private fun lockSubtext(locked: Boolean): String =
        if (locked) getString(R.string.GhostPacketLocked) else getString(R.string.GhostPacketHoldToLock)

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(UItem.asHeader(getString(R.string.GhostGeneralHeader)))
        items.add(
            uCheck(
                Item.GHOST_MASTER,
                getString(R.string.GhostModeToggle),
                AyuConfig.isGhostModeActive(),
                subtext = getString(R.string.GhostModeToggleInfo),
                linkAlias = "ghostMaster"
            )
        )
        items.add(UItem.asShadow())

        items.add(UItem.asHeader(getString(R.string.GhostPacketsHeader)))
        items.add(
            uCheck(
                Item.SEND_READ_PACKETS,
                getString(R.string.GhostDontReadMessages),
                !AyuConfig.sendReadMessagePackets,
                subtext = lockSubtext(AyuConfig.sendReadMessagePacketsLocked)
            )
        )
        items.add(
            uCheck(
                Item.SEND_STORIES_PACKETS,
                getString(R.string.GhostDontReadStories),
                !AyuConfig.sendReadStoriesPackets,
                subtext = lockSubtext(AyuConfig.sendReadStoriesPacketsLocked)
            )
        )
        items.add(
            uCheck(
                Item.SEND_ONLINE_PACKETS,
                getString(R.string.GhostDontSendOnline),
                !AyuConfig.sendOnlinePackets,
                subtext = lockSubtext(AyuConfig.sendOnlinePacketsLocked)
            )
        )
        items.add(
            uCheck(
                Item.SEND_UPLOAD_PROGRESS,
                getString(R.string.GhostDontSendTyping),
                !AyuConfig.sendUploadProgress,
                subtext = lockSubtext(AyuConfig.sendUploadProgressLocked)
            )
        )
        items.add(
            uCheck(
                Item.SEND_OFFLINE_AFTER_ONLINE,
                getString(R.string.GhostSendOfflineAfterOnline),
                AyuConfig.sendOfflinePacketAfterOnline,
                subtext = lockSubtext(AyuConfig.sendOfflinePacketAfterOnlineLocked)
            )
        )
        items.add(UItem.asShadow())

        items.add(UItem.asHeader(getString(R.string.GhostBehaviorHeader)))
        items.add(uCheck(Item.MARK_READ_AFTER_SEND, getString(R.string.GhostMarkReadAfterSend), AyuConfig.markReadAfterSend))
        items.add(uCheck(Item.GHOST_SCHEDULED_SEND, getString(R.string.GhostScheduledSend), AyuConfig.ghostScheduledSend))
        items.add(uCheck(Item.ASK_BEFORE_OPENING_STORY, getString(R.string.GhostAskBeforeStory), AyuConfig.askBeforeOpeningStory))
        items.add(uCheck(Item.SILENT_MESSAGE_BY_DEFAULT, getString(R.string.GhostSilentByDefault), AyuConfig.silentMessageByDefault))
        items.add(uCheck(Item.SHOW_GHOST_IN_DRAWER, getString(R.string.GhostShowInDrawer), AyuConfig.showGhostInDrawer))
        items.add(uCheck(Item.SHOW_GHOST_STATUS, getString(R.string.GhostShowStatusIcon), AyuConfig.showGhostModeStatus))
        items.add(UItem.asShadow())
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id <= 0 || item.id > Item.entries.size) return
        when (Item.entries[item.id - 1]) {
            Item.GHOST_MASTER -> {
                val enable = !AyuConfig.isGhostModeActive()
                AyuConfig.setGhostMode(enable, useLocks = true)
                AyuGhostUtils.performStatusRequest(!AyuConfig.sendOnlinePackets)
                listView.adapter?.update(true)
            }
            Item.SEND_READ_PACKETS -> {
                AyuConfig.sendReadMessagePackets = !AyuConfig.sendReadMessagePackets
                listView.adapter?.update(true)
            }
            Item.SEND_STORIES_PACKETS -> {
                AyuConfig.sendReadStoriesPackets = !AyuConfig.sendReadStoriesPackets
                listView.adapter?.update(true)
            }
            Item.SEND_ONLINE_PACKETS -> {
                AyuConfig.sendOnlinePackets = !AyuConfig.sendOnlinePackets
                AyuGhostUtils.performStatusRequest(!AyuConfig.sendOnlinePackets)
                listView.adapter?.update(true)
            }
            Item.SEND_UPLOAD_PROGRESS -> {
                AyuConfig.sendUploadProgress = !AyuConfig.sendUploadProgress
                listView.adapter?.update(true)
            }
            Item.SEND_OFFLINE_AFTER_ONLINE -> {
                AyuConfig.sendOfflinePacketAfterOnline = !AyuConfig.sendOfflinePacketAfterOnline
                listView.adapter?.update(true)
            }
            Item.MARK_READ_AFTER_SEND -> toggleBooleanSettingAndRefresh(item) { AyuConfig.markReadAfterSend = it }
            Item.GHOST_SCHEDULED_SEND -> toggleBooleanSettingAndRefresh(item) { AyuConfig.ghostScheduledSend = it }
            Item.ASK_BEFORE_OPENING_STORY -> toggleBooleanSettingAndRefresh(item) { AyuConfig.askBeforeOpeningStory = it }
            Item.SILENT_MESSAGE_BY_DEFAULT -> toggleBooleanSettingAndRefresh(item) { AyuConfig.silentMessageByDefault = it }
            Item.SHOW_GHOST_IN_DRAWER -> toggleBooleanSettingAndRefresh(item) { AyuConfig.showGhostInDrawer = it }
            Item.SHOW_GHOST_STATUS -> toggleBooleanSettingAndRefresh(item) { AyuConfig.showGhostModeStatus = it }
        }
    }

    override fun onLongClick(item: UItem, view: View, position: Int, x: Float, y: Float): Boolean {
        if (item.id <= 0 || item.id > Item.entries.size) return super.onLongClick(item, view, position, x, y)
        val handled = when (Item.entries[item.id - 1]) {
            Item.SEND_READ_PACKETS -> {
                AyuConfig.sendReadMessagePacketsLocked = !AyuConfig.sendReadMessagePacketsLocked
                true
            }
            Item.SEND_STORIES_PACKETS -> {
                AyuConfig.sendReadStoriesPacketsLocked = !AyuConfig.sendReadStoriesPacketsLocked
                true
            }
            Item.SEND_ONLINE_PACKETS -> {
                AyuConfig.sendOnlinePacketsLocked = !AyuConfig.sendOnlinePacketsLocked
                true
            }
            Item.SEND_UPLOAD_PROGRESS -> {
                AyuConfig.sendUploadProgressLocked = !AyuConfig.sendUploadProgressLocked
                true
            }
            Item.SEND_OFFLINE_AFTER_ONLINE -> {
                AyuConfig.sendOfflinePacketAfterOnlineLocked = !AyuConfig.sendOfflinePacketAfterOnlineLocked
                true
            }
            else -> false
        }
        if (handled) {
            AndroidUtilities.vibrateCursor(view)
            listView.adapter?.update(true)
            BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(R.string.GhostPacketLockToggled)).show()
            return true
        }
        return super.onLongClick(item, view, position, x, y)
    }
}
