package com.exteragram.messenger.preferences.unified

import android.view.View
import com.exteragram.messenger.preferences.BasePreferencesActivity
import org.telegram.messenger.BirthdayController
import org.telegram.messenger.BuildVars
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.messenger.UserConfig
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.IconBackgroundColors
import org.telegram.ui.Components.Premium.boosts.UserSelectorBottomSheet
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import org.telegram.ui.PremiumPreviewFragment
import org.telegram.ui.Stars.StarsController
import org.telegram.ui.Stars.StarsIntroActivity
import org.telegram.ui.TON.TONIntroActivity
import org.telegram.ui.Wallet.GramWallet
import org.telegram.ui.Wallet.WalletActivity
import java.util.ArrayList

class PremiumServicesActivity : BasePreferencesActivity() {

    enum class Item {
        TELEGRAM_PREMIUM,
        TELEGRAM_STARS,
        TON_EARNINGS,
        WALLET,
        TELEGRAM_BUSINESS,
        SEND_A_GIFT;

        val id: Int = ordinal + 1
    }

    override fun getTitle(): String = getString(R.string.PremiumAndServicesTitle)

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        if (!messagesController.premiumFeaturesBlocked()) {
            items.add(
                uButton(Item.TELEGRAM_PREMIUM, getString(R.string.TelegramPremium), R.drawable.settings_premium, linkAlias = "premiumService")
                    .setColorfulIcon(R.drawable.settings_premium, 0xFF8B6BFF.toInt())
            )
        }
        if (messagesController.starsPurchaseAvailable()) {
            val stars = StarsController.getInstance(currentAccount)
            val balance = stars.balance.amount
            val value = if (stars.balanceAvailable() && balance > 0) {
                StarsIntroActivity.formatStarsAmount(stars.balance, 0.85f, ' ')
            } else null
            items.add(
                uButton(Item.TELEGRAM_STARS, getString(R.string.TelegramStars), R.drawable.settings_stars, value = value, linkAlias = "starsService")
                    .setColorfulIcon(R.drawable.settings_stars, 0xFFEFA612.toInt())
            )
        }
        val tonController = StarsController.getInstance(currentAccount, true)
        tonController.balance
        if (BuildVars.isBetaApp() || (tonController.balanceAvailable() && (tonController.hasTransactions() || tonController.balance.positive()))) {
            val ton = StarsController.getTonInstance(currentAccount)
            val balance = ton.balance.amount
            val value = if (ton.balanceAvailable() && balance > 0) {
                StarsIntroActivity.formatStarsAmount(ton.balance, 0.85f, ' ')
            } else null
            items.add(
                uButton(Item.TON_EARNINGS, getString(R.string.GramEarnings), R.drawable.filled_gram_earnings, value = value, linkAlias = "tonService")
                    .setColorfulIcon(R.drawable.filled_gram_earnings, 0xFF1BA4ED.toInt())
            )
        }
        if (messagesController.config.walletAvailable.get()) {
            val wallet = GramWallet.getInstance(currentAccount)
            val value = if (wallet.balance > 0) GramWallet.formatGrams(wallet.balance) else null
            val iconRes = when {
                Theme.isCurrentThemeMonet() -> R.drawable.settings_gram_24
                Theme.isCurrentThemeDark() -> R.drawable.settings_wallet_dark
                else -> R.drawable.settings_wallet
            }
            val item = uButton(Item.WALLET, getString(R.string.WalletAttachMoney), iconRes, value = value, linkAlias = "walletService")
            if (Theme.isCurrentThemeMonet()) {
                item.setColorfulIcon(iconRes, IconBackgroundColors.BLUE.top)
            }
            items.add(item)
        }
        if (!messagesController.premiumFeaturesBlocked()) {
            items.add(
                uButton(Item.TELEGRAM_BUSINESS, getString(R.string.TelegramBusiness), R.drawable.settings_business, linkAlias = "businessService")
                    .setColorfulIcon(R.drawable.settings_business, 0xFFF45255.toInt())
            )
        }
        if (!messagesController.premiumPurchaseBlocked()) {
            items.add(
                uButton(Item.SEND_A_GIFT, getString(R.string.SendAGift), R.drawable.settings_gift, showDivider = false, linkAlias = "giftService")
                    .setColorfulIcon(R.drawable.settings_gift, 0xFFF38B31.toInt())
            )
        }
        items.add(UItem.asShadow())
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id <= 0 || item.id > Item.entries.size) return
        when (Item.entries[item.id - 1]) {
            Item.TELEGRAM_PREMIUM -> presentFragment(PremiumPreviewFragment("settings"))
            Item.TELEGRAM_STARS -> presentFragment(StarsIntroActivity())
            Item.TON_EARNINGS -> presentFragment(TONIntroActivity())
            Item.WALLET -> presentFragment(WalletActivity())
            Item.TELEGRAM_BUSINESS -> presentFragment(PremiumPreviewFragment(PremiumPreviewFragment.FEATURES_BUSINESS, "settings"))
            Item.SEND_A_GIFT -> UserSelectorBottomSheet.open(0, BirthdayController.getInstance(UserConfig.selectedAccount).state)
        }
    }
}
