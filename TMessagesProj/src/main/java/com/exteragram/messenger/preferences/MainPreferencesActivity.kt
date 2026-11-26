/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

*/

package com.exteragram.messenger.preferences

import android.content.Context
import android.view.HapticFeedbackConstants
import android.view.View
import com.exteragram.messenger.preferences.components.HeaderSettingsCell
import com.exteragram.messenger.preferences.unified.AyuSpecsActivity
import com.exteragram.messenger.preferences.unified.DataNetworkHubActivity
import com.exteragram.messenger.preferences.unified.LanguageAndTranslateActivity
import com.exteragram.messenger.preferences.unified.MoreSettingsActivity
import com.exteragram.messenger.preferences.unified.PersonalizationHubActivity
import com.exteragram.messenger.preferences.unified.PluginsAndAiHubActivity
import com.exteragram.messenger.useSystemIconShape
import com.exteragram.messenger.utils.system.VibratorUtils
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.BuildVars
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import org.telegram.ui.LaunchActivity
import java.util.ArrayList

class MainPreferencesActivity : BasePreferencesActivity() {

    enum class PreferenceItem {
        HEADER_CELL,
        PERSONALIZATION,
        AYU_SPECS,
        PLUGINS_AND_AI,
        DATA_AND_NETWORK,
        LANGUAGE_AND_TRANSLATE,
        MORE;

        val id: Int = ordinal + 1
    }

    private lateinit var headerSettingsCell: HeaderSettingsCell

    override fun getTitle(): String = getString(R.string.Preferences)
    override fun needHideTitle(): Boolean = true

    override fun createView(context: Context): View {
        headerSettingsCell = HeaderSettingsCell(context)
        fragmentView = super.createView(context)
        if (parentLayout?.isRightLayout == true) actionBar.setBackButtonImage(R.drawable.ic_ab_close)
        return fragmentView
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(UItem.asCustomShadow(headerSettingsCell, 198).setId(PreferenceItem.HEADER_CELL.id))

        items.add(UItem.asHeader(getString(R.string.Categories)))
        items.add(uButton(PreferenceItem.PERSONALIZATION, getString(R.string.SettingsPersonalization), R.drawable.msg_theme, subtext = getString(R.string.SettingsPersonalizationInfo), searchable = false))
        items.add(uButton(PreferenceItem.AYU_SPECS, getString(R.string.AyuSpecsTitle), R.drawable.msg_secret, subtext = getString(R.string.AyuSpecsInfo), searchable = false))
        items.add(uButton(PreferenceItem.PLUGINS_AND_AI, getString(R.string.PluginsAndAiTitle), R.drawable.msg_plugins, subtext = getString(R.string.PluginsAndAiInfo), searchable = false))
        items.add(uButton(PreferenceItem.DATA_AND_NETWORK, getString(R.string.DataAndNetworkTitle), R.drawable.msg_data, subtext = getString(R.string.DataAndNetworkInfo), searchable = false))
        items.add(uButton(PreferenceItem.LANGUAGE_AND_TRANSLATE, getString(R.string.LanguageAndTranslateTitle), R.drawable.msg_language, subtext = getString(R.string.LanguageAndTranslateInfo), searchable = false))
        items.add(uButton(PreferenceItem.MORE, getString(R.string.MoreSettingsTitle), R.drawable.msg_settings, subtext = getString(R.string.MoreSettingsInfo), showDivider = false, searchable = false))
        items.add(UItem.asShadow())
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id <= 0 || item.id > PreferenceItem.entries.size) return
        when (PreferenceItem.entries[item.id - 1]) {
            PreferenceItem.HEADER_CELL -> if (!BuildVars.PM_BUILD) (parentActivity as? LaunchActivity)?.checkAppUpdate(true)
            PreferenceItem.PERSONALIZATION -> presentFragment(PersonalizationHubActivity())
            PreferenceItem.AYU_SPECS -> presentFragment(AyuSpecsActivity())
            PreferenceItem.PLUGINS_AND_AI -> presentFragment(PluginsAndAiHubActivity())
            PreferenceItem.DATA_AND_NETWORK -> presentFragment(DataNetworkHubActivity())
            PreferenceItem.LANGUAGE_AND_TRANSLATE -> presentFragment(LanguageAndTranslateActivity())
            PreferenceItem.MORE -> presentFragment(MoreSettingsActivity())
        }
    }

    override fun onLongClick(item: UItem, view: View, position: Int, x: Float, y: Float): Boolean {
        if (item.id <= 0 || item.id > PreferenceItem.entries.size) return false
        val clickedItem = PreferenceItem.entries[item.id - 1]
        if (clickedItem == PreferenceItem.HEADER_CELL) {
            useSystemIconShape = !useSystemIconShape
            view.performHapticFeedback(VibratorUtils.getType(HapticFeedbackConstants.KEYBOARD_TAP), HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING)
            view.invalidate()
            return true
        }
        return super.onLongClick(item, view, position, x, y)
    }

    override fun getListTopPadding(topInset: Int): Int =
        topInset + ActionBar.getCurrentActionBarHeight() - AndroidUtilities.dp(20f)
}
