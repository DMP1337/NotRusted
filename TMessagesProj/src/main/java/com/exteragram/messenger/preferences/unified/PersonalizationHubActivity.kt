package com.exteragram.messenger.preferences.unified

import android.view.View
import com.exteragram.messenger.preferences.BasePreferencesActivity
import com.exteragram.messenger.preferences.appearance.AppearancePreferencesActivity
import com.exteragram.messenger.preferences.chats.ChatsPreferencesActivity
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import org.telegram.ui.ThemeActivity
import java.util.ArrayList

class PersonalizationHubActivity : BasePreferencesActivity() {

    enum class Item {
        THEMES,
        STYLE,
        CHAT_LIST_AND_NAV,
        MESSAGES_AND_STICKERS,
        GESTURES_AND_MENU,
        MEDIA_AND_CAMERA;

        val id: Int = ordinal + 1
    }

    override fun getTitle(): String = getString(R.string.SettingsPersonalization)

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(uButton(Item.THEMES, getString(R.string.PersonalizationThemesTitle), R.drawable.msg_theme, subtext = getString(R.string.PersonalizationThemesSubtext), linkAlias = "personalizationThemes"))
        items.add(uButton(Item.STYLE, getString(R.string.PersonalizationStyleTitle), R.drawable.msg_palette, subtext = getString(R.string.PersonalizationStyleSubtext), linkAlias = "personalizationStyle"))
        items.add(uButton(Item.CHAT_LIST_AND_NAV, getString(R.string.PersonalizationChatListNavTitle), R.drawable.msg_list, subtext = getString(R.string.PersonalizationChatListNavSubtext), linkAlias = "personalizationChatListNav"))
        items.add(uButton(Item.MESSAGES_AND_STICKERS, getString(R.string.PersonalizationMessagesStickersTitle), R.drawable.msg_sticker, subtext = getString(R.string.PersonalizationMessagesStickersSubtext), linkAlias = "personalizationMessagesStickers"))
        items.add(uButton(Item.GESTURES_AND_MENU, getString(R.string.PersonalizationGesturesMenuTitle), R.drawable.menu_reply, subtext = getString(R.string.PersonalizationGesturesMenuSubtext), linkAlias = "personalizationGesturesMenu"))
        items.add(uButton(Item.MEDIA_AND_CAMERA, getString(R.string.PersonalizationMediaCameraTitle), R.drawable.msg_media, subtext = getString(R.string.PersonalizationMediaCameraSubtext), showDivider = false, linkAlias = "personalizationMediaCamera"))
        items.add(UItem.asShadow())
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id <= 0 || item.id > Item.entries.size) return
        when (Item.entries[item.id - 1]) {
            Item.THEMES -> presentFragment(ThemeActivity(ThemeActivity.THEME_TYPE_BASIC))
            Item.STYLE -> presentFragment(AppearancePreferencesActivity(AppearancePreferencesActivity.Section.STYLE))
            Item.CHAT_LIST_AND_NAV -> presentFragment(AppearancePreferencesActivity(AppearancePreferencesActivity.Section.CHAT_LIST_AND_NAV))
            Item.MESSAGES_AND_STICKERS -> presentFragment(ChatsPreferencesActivity(ChatsPreferencesActivity.Section.MESSAGES_AND_STICKERS))
            Item.GESTURES_AND_MENU -> presentFragment(ChatsPreferencesActivity(ChatsPreferencesActivity.Section.GESTURES_AND_MENU))
            Item.MEDIA_AND_CAMERA -> presentFragment(ChatsPreferencesActivity(ChatsPreferencesActivity.Section.MEDIA_AND_CAMERA))
        }
    }
}
