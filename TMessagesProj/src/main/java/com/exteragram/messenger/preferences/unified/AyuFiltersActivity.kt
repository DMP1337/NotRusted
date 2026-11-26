package com.exteragram.messenger.preferences.unified

import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.exteragram.messenger.preferences.BasePreferencesActivity
import com.radolyn.ayugram.AyuConfig
import com.radolyn.ayugram.filters.AyuFilter
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.LocaleController.formatString
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.MessagesController
import org.telegram.messenger.R
import org.telegram.messenger.UserObject
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import java.util.ArrayList
import java.util.regex.Pattern

class AyuFiltersActivity : BasePreferencesActivity() {

    companion object {
        private const val ID_FILTERS_ENABLED = 1
        private const val ID_FILTERS_CHATS = 2
        private const val ID_HIDE_BLOCKED = 3
        private const val ID_ADD_FILTER = 4
        private const val ID_REGEX_BASE = 1000
        private const val ID_SHADOW_BASE = 5000
    }

    override fun getTitle(): String = getString(R.string.AyuSpecsFilters)

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(UItem.asHeader(getString(R.string.AyuSpecsFilters)))
        items.add(uCheck(ID_FILTERS_ENABLED, getString(R.string.AyuFiltersEnable), AyuConfig.filtersEnabled))
        items.add(uCheck(ID_FILTERS_CHATS, getString(R.string.AyuFiltersEnableInChats), AyuConfig.filtersEnableInChats))
        items.add(uCheck(ID_HIDE_BLOCKED, getString(R.string.AyuFiltersHideBlocked), AyuConfig.hideFromBlocked))
        items.add(UItem.asShadow())

        items.add(UItem.asHeader(getString(R.string.AyuFiltersRegexHeader)))
        items.add(uButton(ID_ADD_FILTER, getString(R.string.AyuFiltersAddRegex), R.drawable.msg_add, accent = true))
        val filters = AyuFilter.getRegexFilters()
        filters.forEachIndexed { index, model ->
            val flagsText = buildString {
                append(if (model.enabled) getString(R.string.AyuFilterEnabled) else getString(R.string.AyuFilterDisabled))
                if (model.caseInsensitive) append(" · i")
                if (model.reversed) append(" · !")
            }
            items.add(
                uButton(
                    ID_REGEX_BASE + index,
                    model.regex ?: "",
                    R.drawable.msg_report,
                    subtext = flagsText
                )
            )
        }
        items.add(UItem.asShadow())

        val shadowIds = AyuConfig.shadowBanIds.toList()
        items.add(UItem.asHeader(getString(R.string.AyuFiltersShadowBanHeader)))
        if (shadowIds.isEmpty()) {
            items.add(UItem.asShadow(getString(R.string.AyuFiltersShadowBanEmpty)))
        } else {
            shadowIds.forEachIndexed { index, peerId ->
                val label = resolvePeerName(peerId)
                items.add(
                    uButton(
                        ID_SHADOW_BASE + index,
                        label,
                        R.drawable.msg_block,
                        subtext = getString(R.string.AyuFiltersShadowBanTapRemove)
                    ).apply { object2 = peerId }
                )
            }
            items.add(UItem.asShadow())
        }
    }

    private fun resolvePeerName(peerId: Long): String {
        val mc = MessagesController.getInstance(currentAccount)
        if (peerId > 0) {
            val user = mc.getUser(peerId)
            if (user != null) return "${UserObject.getUserName(user)} ($peerId)"
        } else {
            val chat = mc.getChat(-peerId)
            if (chat != null && !chat.title.isNullOrEmpty()) return "${chat.title} ($peerId)"
        }
        return formatString(R.string.AyuFiltersPeerId, peerId)
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        when {
            item.id == ID_FILTERS_ENABLED -> toggleBooleanSettingAndRefresh(item) {
                AyuConfig.filtersEnabled = it
                AyuFilter.rebuildCache()
            }
            item.id == ID_FILTERS_CHATS -> toggleBooleanSettingAndRefresh(item) {
                AyuConfig.filtersEnableInChats = it
                AyuFilter.rebuildCache()
            }
            item.id == ID_HIDE_BLOCKED -> toggleBooleanSettingAndRefresh(item) {
                AyuConfig.hideFromBlocked = it
                AyuFilter.rebuildCache()
            }
            item.id == ID_ADD_FILTER -> showAddRegexDialog()
            item.id >= ID_REGEX_BASE && item.id < ID_SHADOW_BASE -> {
                val index = item.id - ID_REGEX_BASE
                showRegexActionsDialog(index)
            }
            item.id >= ID_SHADOW_BASE -> {
                val peerId = (item.object2 as? Long) ?: return
                if (AyuConfig.removeShadowBanId(peerId)) {
                    AyuFilter.rebuildCache()
                    listView.adapter?.update(true)
                    BulletinFactory.of(this).createSimpleBulletin(R.raw.contact_check, getString(R.string.AyuFiltersShadowBanRemoved)).show()
                }
            }
        }
    }

    private fun showAddRegexDialog() {
        val activity = parentActivity ?: return
        val container = FrameLayout(activity)
        val editText = EditTextBoldCursor(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16f)
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
            setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText))
            hint = getString(R.string.AyuFiltersRegexHint)
            inputType = InputType.TYPE_CLASS_TEXT
            maxLines = 3
        }
        container.addView(
            editText,
            LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat(), 0, 24f, 8f, 24f, 4f)
        )
        val dialog = AlertDialog.Builder(activity, resourceProvider)
            .setTitle(getString(R.string.AyuFiltersAddRegex))
            .setView(container)
            .setPositiveButton(getString(R.string.Add)) { _, _ ->
                val patternText = editText.text?.toString()?.trim().orEmpty()
                if (patternText.isEmpty()) return@setPositiveButton
                try {
                    Pattern.compile(patternText)
                } catch (e: Exception) {
                    BulletinFactory.of(this).createErrorBulletin(getString(R.string.AyuFiltersRegexInvalid)).show()
                    return@setPositiveButton
                }
                AyuFilter.addFilter(patternText, true, false)
                listView.adapter?.update(true)
            }
            .setNegativeButton(getString(R.string.Cancel), null)
            .create()
        showDialog(dialog)
        AndroidUtilities.runOnUIThread({
            editText.requestFocus()
            AndroidUtilities.showKeyboard(editText)
        }, 120)
    }

    private fun showRegexActionsDialog(index: Int) {
        val activity = parentActivity ?: return
        val filters = AyuFilter.getRegexFilters()
        if (index < 0 || index >= filters.size) return
        val model = filters[index]
        val toggleLabel = if (model.enabled) getString(R.string.Disable) else getString(R.string.Enable)
        val items = arrayOf<CharSequence>(toggleLabel, getString(R.string.Delete))
        val dialog = AlertDialog.Builder(activity, resourceProvider)
            .setTitle(model.regex ?: "")
            .setItems(items) { _, which ->
                if (which == 0) {
                    val updated = ArrayList(AyuFilter.getRegexFilters())
                    if (index in updated.indices) {
                        val old = updated[index]
                        updated[index] = AyuFilter.FilterModel().apply {
                            regex = old.regex
                            caseInsensitive = old.caseInsensitive
                            reversed = old.reversed
                            enabled = !old.enabled
                        }
                        AyuFilter.saveFilter(updated)
                        listView.adapter?.update(true)
                    }
                } else if (which == 1) {
                    AyuFilter.removeFilter(index)
                    listView.adapter?.update(true)
                }
            }
            .create()
        showDialog(dialog)
    }
}
