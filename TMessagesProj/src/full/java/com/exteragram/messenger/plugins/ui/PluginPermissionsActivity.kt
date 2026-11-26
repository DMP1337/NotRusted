package com.exteragram.messenger.plugins.ui

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.exteragram.messenger.getSectionRadiusDp
import com.exteragram.messenger.plugins.Plugin
import com.exteragram.messenger.plugins.PluginsController
import com.exteragram.messenger.plugins.security.PluginCapabilityScan
import com.exteragram.messenger.plugins.security.PluginPermissions
import com.exteragram.messenger.plugins.security.PluginTrustLevel
import com.exteragram.messenger.preferences.BasePreferencesActivity
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.LocaleController
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.TextCheckCell
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.ItemOptions
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.SlideChooseView
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class PluginPermissionsActivity(private val pluginId: String = "") : BasePreferencesActivity() {

    private var obfuscationView: View? = null
    private var unsafeView: View? = null
    private val expanded = HashSet<String>()
    private val cells = HashMap<String, PluginPermissionCell>()
    private var slider: SlideChooseView? = null
    private val switchable = ArrayList<String>()

    override fun getTitle(): String = getString(R.string.PluginPermissions)

    override fun createView(context: Context): View {
        cells.clear()
        val contentView = super.createView(context)
        val plugin = PluginsController.getInstance().getPlugin(pluginId)
        if (plugin != null) {
            actionBar.setSubtitle(plugin.getDisplayName())
        }
        return contentView
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        switchable.clear()
        val plugin = PluginsController.getInstance().getPlugin(pluginId)
        if (plugin == null) {
            items.add(UItem.asShadow(getString(R.string.PluginPermissionsGone)))
            return
        }

        PluginCapabilityScan.ensureScanned(plugin) {
            if (fragmentView != null) {
                listView.adapter?.update(true)
            }
        }

        val legacy = !plugin.isPermissionsDeclared()
        val requested = requestedFor(plugin)
        val level = PluginTrustLevel.getLevel(pluginId)

        items.add(UItem.asHeader(getString(R.string.PluginLevelHeader)))
        items.add(UItem.asCustom(ID_LEVEL_SLIDER, levelSlider(level)))
        items.add(UItem.asShadow(getString(levelFooter(level))))

        items.add(UItem.asHeader(getString(R.string.PluginPermissionsHeader)))
        if (requested.isEmpty()) {
            items.add(UItem.asShadow(getString(R.string.PluginPermissionsNothing)))
        }

        val capabilities = PluginCapabilityScan.load(pluginId)
        if (PluginCapabilityScan.isObfuscated(capabilities)) {
            if (obfuscationView == null) {
                val frame = FrameLayout(context)
                frame.addView(
                    createObfuscationWarning(
                        context,
                        PluginCapabilityScan.obfuscationEvidence(capabilities),
                        resourceProvider,
                    ),
                    LayoutHelper.createFrame(
                        LayoutHelper.MATCH_PARENT,
                        LayoutHelper.WRAP_CONTENT.toFloat(),
                        Gravity.TOP,
                        16f,
                        4f,
                        16f,
                        12f,
                    ),
                )
                obfuscationView = frame
            }
            items.add(UItem.asCustomShadow(ID_OBFUSCATION, obfuscationView).apply { transparent = true })
        }

        if (PluginPermissions.isUnsafeMode()) {
            if (unsafeView == null) {
                val frame = FrameLayout(context)
                frame.addView(
                    createWarningBox(
                        context,
                        getString(R.string.PluginsUnsafeMode),
                        getString(R.string.PluginsUnsafeModeActive),
                        null,
                        resourceProvider,
                    ),
                    LayoutHelper.createFrame(
                        LayoutHelper.MATCH_PARENT,
                        LayoutHelper.WRAP_CONTENT.toFloat(),
                        Gravity.TOP,
                        16f,
                        4f,
                        16f,
                        12f,
                    ),
                )
                unsafeView = frame
            }
            items.add(UItem.asCustomShadow(ID_UNSAFE, unsafeView).apply { transparent = true })
        }

        val unenforced = ArrayList<String>()
        val enforced = ArrayList<String>()
        var hooks = false
        for (perm in requested) {
            if (!isEnforced(perm)) {
                unenforced.add(perm)
            } else {
                enforced.add(perm)
            }
        }

        val unsafeMode = PluginPermissions.isUnsafeMode()
        val effectiveStored = PluginPermissions.getEffective(pluginId)
        for (i in enforced.indices) {
            val perm = enforced[i]
            hooks = hooks || PluginPermissions.isDangerous(perm)
            val allowed = PluginTrustLevel.allows(level, perm)
            val interactive = !unsafeMode && allowed
            val row = cells.getOrPut(perm) {
                PluginPermissionCell(context, PluginPermissionCell.TYPE_SWITCH, resourceProvider)
            }
            row.set(
                perm,
                titleOf(perm),
                infoOf(perm),
                PluginCapabilityScan.evidenceOf(capabilities, perm),
                i < enforced.size - 1,
            )
            row.setChecked(unsafeMode || (allowed && effectiveStored.contains(perm)), false)
            row.setEnabledState(interactive)
            row.setExpanded(perm in expanded, false)
            row.setOnExpandChanged {
                if (row.isExpanded()) {
                    expanded.add(perm)
                } else {
                    expanded.remove(perm)
                }
            }
            row.setOnToggle(
                if (!interactive) {
                    null
                } else {
                    Runnable {
                        togglePermission(perm)
                        row.setChecked(PluginPermissions.getEffective(pluginId).contains(perm), true)
                    }
                },
            )
            items.add(UItem.asCustom(ID_PERM_BASE + switchable.size, row))
            switchable.add(perm)
        }

        val note: CharSequence? = when {
            hooks -> getString(R.string.PluginPermissionsHooksWarning)
            legacy -> getString(R.string.PluginPermissionsLegacyInfo)
            unenforced.isNotEmpty() -> {
                val titles = unenforced.map { titleOf(it) }
                LocaleController.formatString(
                    R.string.PluginPermissionsUnenforcedInfo,
                    TextUtils.join(", ", titles),
                )
            }
            else -> null
        }
        items.add(UItem.asShadow(note))

        items.add(UItem.asHeader(getString(R.string.PluginActivityHeader)))
        items.add(
            uCheck(
                ID_WATCHDOG_WARNINGS,
                getString(R.string.PluginWatchdogWarnings),
                !PluginsController.getInstance().watchdog.isWarningMuted(pluginId),
                subtext = getString(R.string.PluginWatchdogWarningsInfo),
                searchable = false,
            ),
        )
        items.add(UItem.asButton(ID_ACTIVITY_LOG, R.drawable.msg_log, getString(R.string.PluginActivityLog)))
        items.add(UItem.asShadow(getString(R.string.PluginActivityLogInfo)))
    }

    private fun levelSlider(level: Int): View {
        val currentSlider = slider ?: object : SlideChooseView(context, resourceProvider) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.action == MotionEvent.ACTION_UP && event.y < AndroidUtilities.dp(34f)) {
                    showLevelInfo(labelIndexAt(this, event.x), this)
                    return true
                }
                return super.onTouchEvent(event)
            }
        }.apply {
            setBackgroundColor(getThemedColor(Theme.key_windowBackgroundWhite))
            setCallback { index ->
                if (index == PluginTrustLevel.getLevel(pluginId)) {
                    return@setCallback
                }
                PluginTrustLevel.setLevel(pluginId, index)
                applyNow()
                listView.adapter?.update(true)
            }
            slider = this
        }
        currentSlider.setOptions(
            level,
            getString(R.string.PluginLevelIsolated),
            getString(R.string.PluginLevelGated),
            getString(R.string.PluginLevelTrusted),
        )
        return currentSlider
    }

    private fun showLevelInfo(level: Int, anchor: View) {
        val text = SpannableStringBuilder()
        val start = text.length
        text.append(getString(levelTitle(level)))
        text.setSpan(StyleSpan(Typeface.BOLD), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        text.append("\n").append(getString(levelInfo(level)))

        val options = ItemOptions.makeOptions(this, anchor).addText(text, 13)
        if (level != PluginTrustLevel.getLevel(pluginId)) {
            options.add(R.drawable.msg_select, getString(R.string.PluginLevelApply)) {
                PluginTrustLevel.setLevel(pluginId, level)
                applyNow()
                listView.adapter?.update(true)
            }
        }
        options.setGravity(Gravity.LEFT).show()
    }

    private fun levelFooter(level: Int): Int {
        return when (level) {
            PluginTrustLevel.ISOLATED -> R.string.PluginLevelIsolatedFooter
            PluginTrustLevel.TRUSTED -> {
                if (PluginPermissions.has(pluginId, PluginPermissions.HOOKS) ||
                    PluginPermissions.has(pluginId, PluginPermissions.NATIVE)
                ) {
                    R.string.PluginLevelTrustedFooter
                } else {
                    R.string.PluginLevelTrustedFooterIdle
                }
            }
            else -> R.string.PluginLevelGatedFooter
        }
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id == ID_ACTIVITY_LOG) {
            presentFragment(PluginActivityLogActivity(pluginId))
            return
        }
        if (item.id == ID_WATCHDOG_WARNINGS) {
            val watchdog = PluginsController.getInstance().watchdog
            val nextMuted = !watchdog.isWarningMuted(pluginId)
            watchdog.setWarningMuted(pluginId, nextMuted)
            val enabled = !watchdog.isWarningMuted(pluginId)
            item.setChecked(enabled)
            (view as? TextCheckCell)?.isChecked = enabled
            listView.adapter?.update(true)
            return
        }
        val index = item.id - ID_PERM_BASE
        if (index < 0 || index >= switchable.size) {
            return
        }
        togglePermission(switchable[index])
    }

    private fun togglePermission(perm: String) {
        if (PluginPermissions.isUnsafeMode() || !PluginTrustLevel.allows(pluginId, perm)) {
            return
        }
        if (PluginPermissions.getEffective(pluginId).contains(perm)) {
            PluginPermissions.revoke(pluginId, perm)
        } else {
            PluginPermissions.grant(pluginId, perm)
        }
        if (PluginPermissions.isDangerous(perm)) {
            AndroidUtilities.runOnUIThread({
                if (fragmentView != null) {
                    listView.adapter?.update(true)
                }
            }, 180)
        }
        applyNow()
    }

    private fun applyNow() {
        val controller = PluginsController.getInstance()
        val plugin = controller.getPlugin(pluginId) ?: return
        if (!plugin.isEnabled()) {
            if (context != null) {
                BulletinFactory.of(this)
                    .createSimpleBulletin(R.raw.info, getString(R.string.PluginPermissionsEnableFirst))
                    .show()
            }
            return
        }
        controller.reloadPlugin(pluginId) {
            if (fragmentView != null && context != null) {
                BulletinFactory.of(this)
                    .createSimpleBulletin(R.raw.info, getString(R.string.PluginPermissionsApplied))
                    .show()
            }
        }
    }

    companion object {
        private const val ID_LEVEL_SLIDER = 0
        private const val ID_ACTIVITY_LOG = 1
        private const val ID_OBFUSCATION = 2
        private const val ID_UNSAFE = 3
        private const val ID_WATCHDOG_WARNINGS = 4
        private const val ID_PERM_BASE = 100

        @JvmStatic
        fun titleOf(perm: String?): CharSequence = when (perm) {
            null -> ""
            PluginPermissions.UI -> getString(R.string.PluginPermUi)
            PluginPermissions.MESSAGES_READ -> getString(R.string.PluginPermMessagesRead)
            PluginPermissions.MESSAGES_SEND -> getString(R.string.PluginPermMessagesSend)
            PluginPermissions.NETWORK -> getString(R.string.PluginPermNetwork)
            PluginPermissions.FILES -> getString(R.string.PluginPermFiles)
            PluginPermissions.INTENTS -> getString(R.string.PluginPermIntents)
            PluginPermissions.SETTINGS -> getString(R.string.PluginPermSettings)
            PluginPermissions.HOOKS -> getString(R.string.PluginPermHooks)
            PluginPermissions.NATIVE -> getString(R.string.PluginPermNative)
            else -> PluginPermissions.describe(perm)
        }

        @JvmStatic
        fun shortTitleOf(perm: String?): CharSequence = when (perm) {
            null -> ""
            PluginPermissions.MESSAGES_READ -> getString(R.string.PluginPermShortMessagesRead)
            PluginPermissions.MESSAGES_SEND -> getString(R.string.PluginPermShortMessagesSend)
            PluginPermissions.NETWORK -> getString(R.string.PluginPermShortNetwork)
            PluginPermissions.FILES -> getString(R.string.PluginPermShortFiles)
            PluginPermissions.INTENTS -> getString(R.string.PluginPermShortIntents)
            PluginPermissions.SETTINGS -> getString(R.string.PluginPermShortSettings)
            PluginPermissions.HOOKS -> getString(R.string.PluginPermShortHooks)
            PluginPermissions.NATIVE -> getString(R.string.PluginPermShortNative)
            else -> titleOf(perm)
        }

        @JvmStatic
        fun infoOf(perm: String?): CharSequence = when (perm) {
            null -> ""
            PluginPermissions.UI -> getString(R.string.PluginPermUiInfo)
            PluginPermissions.MESSAGES_READ -> getString(R.string.PluginPermMessagesReadInfo)
            PluginPermissions.MESSAGES_SEND -> getString(R.string.PluginPermMessagesSendInfo)
            PluginPermissions.NETWORK -> getString(R.string.PluginPermNetworkInfo)
            PluginPermissions.FILES -> getString(R.string.PluginPermFilesInfo)
            PluginPermissions.INTENTS -> getString(R.string.PluginPermIntentsInfo)
            PluginPermissions.SETTINGS -> getString(R.string.PluginPermSettingsInfo)
            PluginPermissions.HOOKS -> getString(R.string.PluginPermHooksInfo)
            PluginPermissions.NATIVE -> getString(R.string.PluginPermNativeInfo)
            else -> ""
        }

        @JvmStatic
        fun isEnforced(perm: String?): Boolean = PluginPermissions.SETTINGS != perm

        @JvmStatic
        fun requestedFor(plugin: Plugin?): List<String> {
            if (plugin == null) {
                return ArrayList()
            }
            val scan = PluginCapabilityScan.load(plugin.getId())
            val requested = if (plugin.isPermissionsDeclared() && !PluginCapabilityScan.isObfuscated(scan)) {
                ArrayList(PluginPermissions.getRequested(plugin))
            } else {
                ArrayList(PluginPermissions.REQUESTABLE)
            }
            for (perm in PluginCapabilityScan.ordered(scan)) {
                if (!requested.contains(perm)) {
                    requested.add(perm)
                }
            }
            return PluginPermissions.sanitize(requested)
        }

        private fun labelIndexAt(view: View, x: Float): Int {
            val side = AndroidUtilities.dp(22f)
            val span = max(1, view.measuredWidth - side * 2)
            val index = ((x - side) / (span / 2f)).roundToInt()
            return max(PluginTrustLevel.ISOLATED, min(PluginTrustLevel.TRUSTED, index))
        }

        private fun levelTitle(level: Int): Int = when (level) {
            PluginTrustLevel.ISOLATED -> R.string.PluginLevelIsolated
            PluginTrustLevel.TRUSTED -> R.string.PluginLevelTrusted
            else -> R.string.PluginLevelGated
        }

        private fun levelInfo(level: Int): Int = when (level) {
            PluginTrustLevel.ISOLATED -> R.string.PluginLevelIsolatedInfo
            PluginTrustLevel.TRUSTED -> R.string.PluginLevelTrustedInfo
            else -> R.string.PluginLevelGatedInfo
        }

        @JvmStatic
        @JvmOverloads
        fun createObfuscationWarning(
            context: Context,
            evidence: List<String>?,
            resourcesProvider: Theme.ResourcesProvider? = null,
        ): View = createWarningBox(
            context,
            getString(R.string.PluginsObfuscated),
            getString(R.string.PluginsObfuscatedInfo),
            if (evidence.isNullOrEmpty()) {
                null
            } else {
                LocaleController.formatString(R.string.PluginsObfuscatedEvidence, TextUtils.join(", ", evidence))
            },
            resourcesProvider,
        )

        @JvmStatic
        @JvmOverloads
        fun createWarningBox(
            context: Context,
            titleText: CharSequence,
            infoText: CharSequence,
            footText: CharSequence?,
            resourcesProvider: Theme.ResourcesProvider? = null,
        ): View {
            val red = Theme.getColor(Theme.key_text_RedBold, resourcesProvider)
            val surface = Theme.getColor(Theme.key_windowBackgroundWhite, resourcesProvider)
            val radius = AndroidUtilities.dp(max(getSectionRadiusDp() - 6, 10).toFloat())
            return LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(
                    AndroidUtilities.dp(14f),
                    AndroidUtilities.dp(12f),
                    AndroidUtilities.dp(14f),
                    AndroidUtilities.dp(12f),
                )
                background = Theme.createRoundRectDrawable(
                    radius,
                    ColorUtils.compositeColors(ColorUtils.setAlphaComponent(red, 28), surface),
                )

                val title = TextView(context).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
                    typeface = AndroidUtilities.bold()
                    setTextColor(red)
                    text = titleText
                }
                addView(title, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

                val info = TextView(context).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
                    setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourcesProvider))
                    text = infoText
                }
                addView(info, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 4f, 0f, 0f))

                if (!TextUtils.isEmpty(footText)) {
                    val signs = TextView(context).apply {
                        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
                        setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2, resourcesProvider))
                        text = footText
                    }
                    addView(signs, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 4f, 0f, 0f))
                }
            }
        }

        @JvmStatic
        @JvmOverloads
        fun createDexCard(
            context: Context,
            dex: PluginCapabilityScan.DexInfo,
            resourcesProvider: Theme.ResourcesProvider? = null,
        ): View {
            val red = Theme.getColor(Theme.key_text_RedBold, resourcesProvider)
            val normal = Theme.getColor(Theme.key_windowBackgroundWhiteBlackText, resourcesProvider)
            val secondary = Theme.getColor(Theme.key_windowBackgroundWhiteGrayText2, resourcesProvider)
            val surface = Theme.getColor(Theme.key_windowBackgroundWhite, resourcesProvider)
            val radius = AndroidUtilities.dp(max(getSectionRadiusDp() - 6, 10).toFloat())
            return LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(
                    AndroidUtilities.dp(14f),
                    AndroidUtilities.dp(12f),
                    AndroidUtilities.dp(14f),
                    AndroidUtilities.dp(12f),
                )
                background = Theme.createRoundRectDrawable(
                    radius,
                    if (dex.loaded) {
                        ColorUtils.compositeColors(ColorUtils.setAlphaComponent(red, 26), surface)
                    } else {
                        surface
                    },
                )

                val title = TextView(context).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
                    typeface = AndroidUtilities.bold()
                    setTextColor(if (dex.loaded) red else normal)
                    text = getString(R.string.PluginsDexTitle)
                }
                addView(title, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))

                val info = TextView(context).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
                    setTextColor(normal)
                    text = LocaleController.formatString(
                        if (dex.loaded) R.string.PluginsDexLoaded else R.string.PluginsDexUnused,
                        AndroidUtilities.formatFileSize(dex.size),
                    )
                }
                addView(info, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 4f, 0f, 0f))

                if (dex.classes.isNotEmpty()) {
                    var names = TextUtils.join(", ", dex.classes)
                    if (dex.moreClasses > 0) {
                        names += " +${dex.moreClasses}"
                    }
                    val classes = TextView(context).apply {
                        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f)
                        setTextColor(secondary)
                        text = LocaleController.formatString(R.string.PluginsDexClasses, names)
                    }
                    addView(classes, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 4f, 0f, 0f))
                }
            }
        }
    }
}
