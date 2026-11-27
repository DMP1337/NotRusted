package com.exteragram.messenger.preferences.unified

import android.view.View
import com.exteragram.messenger.preferences.BasePreferencesActivity
import com.radolyn.ayugram.AyuConfig
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.MessagesController
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.messenger.UserConfig
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import org.telegram.ui.PeerColorActivity
import java.util.ArrayList

class AyuLocalPremiumActivity : BasePreferencesActivity() {

    enum class Item {
        LOCAL_PREMIUM,
        OPEN_PEER_COLORS;

        val id: Int = ordinal + 1
    }

    override fun getTitle(): String = getString(R.string.AyuSpecsLocalPremium)

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(UItem.asHeader(getString(R.string.AyuSpecsLocalPremium)))
        items.add(
            uCheck(
                Item.LOCAL_PREMIUM,
                getString(R.string.LocalPremiumEnable),
                AyuConfig.localPremium,
                subtext = getString(R.string.LocalPremiumEnableInfo),
                linkAlias = "localPremium"
            )
        )
        items.add(UItem.asShadow(getString(R.string.LocalPremiumFeaturesInfo)))

        if (AyuConfig.localPremium) {
            items.add(
                uButton(
                    Item.OPEN_PEER_COLORS,
                    getString(R.string.LocalPremiumPeerColors),
                    R.drawable.msg_colors,
                    subtext = getString(R.string.LocalPremiumPeerColorsInfo)
                )
            )
            items.add(UItem.asShadow())
        }
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id <= 0 || item.id > Item.entries.size) return
        when (Item.entries[item.id - 1]) {
            Item.LOCAL_PREMIUM -> {
                toggleBooleanSettingAndRefresh(item) { enabled ->
                    AyuConfig.localPremium = enabled
                    for (a in 0 until UserConfig.MAX_ACCOUNT_COUNT) {
                        val userConfig = UserConfig.getInstance(a)
                        if (!userConfig.isClientActivated) continue
                        MessagesController.getInstance(a).updatePremium(userConfig.isPremium)
                        NotificationCenter.getInstance(a).postNotificationName(NotificationCenter.currentUserPremiumStatusChanged)
                        NotificationCenter.getInstance(a).postNotificationName(NotificationCenter.mainUserInfoChanged)
                        NotificationCenter.getInstance(a).postNotificationName(NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_ALL)
                    }
                    NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.premiumStatusChangedGlobal)
                    NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.reloadInterface)
                }
            }
            Item.OPEN_PEER_COLORS -> presentFragment(PeerColorActivity(0L))
        }
    }
}
