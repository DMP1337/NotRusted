package com.exteragram.messenger.preferences.unified

import android.view.View
import com.exteragram.messenger.getCurrentLangName
import com.exteragram.messenger.preferences.BasePreferencesActivity
import com.exteragram.messenger.translationProvider
import com.exteragram.messenger.translator.TranslationProviders
import com.exteragram.messenger.translator.TranslatorUtils
import org.telegram.messenger.LocaleController
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.Premium.PremiumFeatureBottomSheet
import org.telegram.ui.Components.TranslateAlert2
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import org.telegram.ui.LanguageSelectActivity
import org.telegram.ui.PremiumPreviewFragment
import org.telegram.ui.RestrictedLanguagesSelectActivity
import java.util.ArrayList

class LanguageAndTranslateActivity : BasePreferencesActivity() {

    enum class Item {
        APP_LANGUAGE,
        SHOW_TRANSLATE_BUTTON,
        SHOW_TRANSLATE_CHAT_BUTTON,
        TRANSLATION_PROVIDERS,
        TRANSLATION_TARGET_LANGUAGE,
        DO_NOT_TRANSLATE_LANGUAGES;

        val id: Int = ordinal + 1
    }

    private lateinit var translationProviders: Array<CharSequence>

    override fun initializeOptionStrings() {
        translationProviders = TranslationProviders.names()
    }

    override fun getTitle(): String = getString(R.string.LanguageAndTranslateTitle)

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(uButton(Item.APP_LANGUAGE, getString(R.string.Language), R.drawable.msg_language, value = LocaleController.getCurrentLanguageName(), showDivider = false, linkAlias = "appLanguageHub"))
        items.add(UItem.asShadow())

        items.add(UItem.asHeader(getString(R.string.TranslateMessages)))
        items.add(uCheck(Item.SHOW_TRANSLATE_BUTTON, getString(R.string.ShowTranslateButton), contextTranslateValue, linkAlias = "showTranslateButton"))
        items.add(uCheck(Item.SHOW_TRANSLATE_CHAT_BUTTON, getString(R.string.ShowTranslateChatButton), chatTranslateValue, checkBoxIcon = if (isChatTranslateLocked) R.drawable.permission_locked else 0, linkAlias = "showTranslateChatButton"))
        items.add(uButton(Item.TRANSLATION_PROVIDERS, getString(R.string.TranslationProvider), value = translationProviders[translationProvider], linkAlias = "translationProvider"))
        items.add(uButton(Item.TRANSLATION_TARGET_LANGUAGE, getString(R.string.TranslationTarget), value = getCurrentLangName(), linkAlias = "translationTargetLanguage"))
        items.add(uButton(Item.DO_NOT_TRANSLATE_LANGUAGES, getString(R.string.DoNotTranslate), value = doNotTranslateValue, showDivider = false, linkAlias = "doNotTranslateLanguages"))
        items.add(UItem.asShadow(getString(R.string.TranslateMessagesInfo1)))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id <= 0 || item.id > Item.entries.size) return
        when (Item.entries[item.id - 1]) {
            Item.APP_LANGUAGE -> presentFragment(LanguageSelectActivity())
            Item.SHOW_TRANSLATE_BUTTON -> {
                toggleBooleanSettingAndRefresh(item) { enabled -> messagesController.translateController.isContextTranslateEnabled = enabled }
                NotificationCenter.getInstance(currentAccount).postNotificationName(NotificationCenter.updateSearchSettings)
                parentLayout.rebuildFragments(0)
            }
            Item.SHOW_TRANSLATE_CHAT_BUTTON -> handleChatTranslateClick(item)
            Item.TRANSLATION_PROVIDERS ->
                showListDialog(item, translationProviders, getString(R.string.TranslationProvider), translationProvider) { i ->
                    translationProvider = i
                    TranslatorUtils.ensureTargetLanguageCompatibleWithProvider()
                    parentLayout.rebuildFragments(0)
                }
            Item.TRANSLATION_TARGET_LANGUAGE ->
                presentFragment(RestrictedLanguagesSelectActivity(RestrictedLanguagesSelectActivity.TYPE_TARGET_LANGUAGE))
            Item.DO_NOT_TRANSLATE_LANGUAGES ->
                presentFragment(RestrictedLanguagesSelectActivity())
        }
    }

    private val doNotTranslateValue: CharSequence
        get() {
            val langCodes = RestrictedLanguagesSelectActivity.getRestrictedLanguages()
            val accusative = BooleanArray(1)
            return langCodes.mapNotNull { lang ->
                TranslateAlert2.capitalFirst(TranslateAlert2.languageName(lang, accusative))
            }.joinToString(", ")
        }

    private val contextTranslateValue: Boolean
        get() = messagesController.translateController.isContextTranslateEnabled

    private val chatTranslateValue: Boolean
        get() = messagesController.translateController.isChatTranslateEnabled

    private val isChatTranslateLocked: Boolean
        get() = !userConfig.isPremium && !TranslatorUtils.isAlternativeProvider()

    private fun handleChatTranslateClick(item: UItem) {
        if (!item.checked && isChatTranslateLocked) {
            BulletinFactory.of(this).createSimpleBulletin(
                R.raw.msg_translate,
                getString(R.string.ShowTranslateChatButtonLocked),
                getString(R.string.MoreInfo)
            ) { showDialog(PremiumFeatureBottomSheet(this, PremiumPreviewFragment.PREMIUM_FEATURE_TRANSLATIONS, false)) }.show()
            return
        }
        toggleBooleanSettingAndRefresh(item) { enabled -> messagesController.translateController.isChatTranslateEnabled = enabled }
        NotificationCenter.getInstance(currentAccount).postNotificationName(NotificationCenter.updateSearchSettings)
        parentLayout.rebuildFragments(0)
    }
}
