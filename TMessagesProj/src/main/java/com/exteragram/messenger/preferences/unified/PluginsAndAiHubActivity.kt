package com.exteragram.messenger.preferences.unified

import android.view.View
import com.exteragram.messenger.ai.ui.activities.AiPreferencesActivity
import com.exteragram.messenger.plugins.PluginsController
import com.exteragram.messenger.plugins.ui.PluginsActivity
import com.exteragram.messenger.preferences.BasePreferencesActivity
import com.exteragram.messenger.telegramAiEditor
import com.exteragram.messenger.telegramAiInstantViewSummaries
import com.exteragram.messenger.telegramAiSummaries
import com.exteragram.messenger.utils.addIf
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import java.util.ArrayList

class PluginsAndAiHubActivity : BasePreferencesActivity() {

    enum class Item {
        PLUGINS,
        AI_ASSISTANT,
        TELEGRAM_AI_EDITOR,
        TELEGRAM_AI_SUMMARIES,
        TELEGRAM_AI_INSTANT_VIEW_SUMMARIES;

        val id: Int = ordinal + 1
    }

    override fun getTitle(): String = getString(R.string.PluginsAndAiTitle)

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.addIf(
            PluginsController.isPluginEngineSupported(),
            uButton(Item.PLUGINS, getString(R.string.Plugins), R.drawable.msg_plugins, subtext = getString(R.string.PluginsAndAiPluginsSubtext), linkAlias = "pluginsHub")
        )
        items.add(uButton(Item.AI_ASSISTANT, getString(R.string.AIChat), R.drawable.msg_bot, subtext = getString(R.string.PluginsAndAiAssistantSubtext), showDivider = false, linkAlias = "aiAssistantHub"))
        items.add(UItem.asShadow())

        items.add(UItem.asHeader(getString(R.string.AIFeatures)))
        items.add(uCheck(Item.TELEGRAM_AI_EDITOR, getString(R.string.AIFeaturesEditor), telegramAiEditor, linkAlias = "telegramAiEditor"))
        items.add(uCheck(Item.TELEGRAM_AI_SUMMARIES, getString(R.string.AIFeaturesSummaries), telegramAiSummaries, linkAlias = "telegramAiSummaries"))
        items.add(uCheck(Item.TELEGRAM_AI_INSTANT_VIEW_SUMMARIES, getString(R.string.AIFeaturesInstantViewSummaries), telegramAiInstantViewSummaries, linkAlias = "telegramAiInstantViewSummaries"))
        items.add(UItem.asShadow(getString(R.string.AIReplaceTelegramInfo)))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id <= 0 || item.id > Item.entries.size) return
        when (Item.entries[item.id - 1]) {
            Item.PLUGINS -> presentFragment(PluginsActivity())
            Item.AI_ASSISTANT -> presentFragment(AiPreferencesActivity())
            Item.TELEGRAM_AI_EDITOR -> {
                toggleBooleanSettingAndRefresh(item) { telegramAiEditor = it }
                parentLayout.rebuildFragments(0)
            }
            Item.TELEGRAM_AI_SUMMARIES -> {
                toggleBooleanSettingAndRefresh(item) { telegramAiSummaries = it }
                parentLayout.rebuildFragments(0)
            }
            Item.TELEGRAM_AI_INSTANT_VIEW_SUMMARIES -> {
                toggleBooleanSettingAndRefresh(item) { telegramAiInstantViewSummaries = it }
                parentLayout.rebuildFragments(0)
            }
        }
    }
}
