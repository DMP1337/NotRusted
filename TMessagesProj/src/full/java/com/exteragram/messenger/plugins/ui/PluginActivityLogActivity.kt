package com.exteragram.messenger.plugins.ui

import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.EditText
import androidx.core.content.FileProvider
import com.exteragram.messenger.plugins.PluginsConstants
import com.exteragram.messenger.plugins.PluginsController
import com.exteragram.messenger.plugins.PythonPluginsEngine
import com.exteragram.messenger.plugins.security.PluginAuditJournal
import com.exteragram.messenger.plugins.security.PluginPermissions
import com.exteragram.messenger.preferences.BasePreferencesActivity
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.LocaleController
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.messenger.Utilities
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.ActionBar.ActionBarMenuItem
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TreeMap

class PluginActivityLogActivity @JvmOverloads constructor(
    private val pluginId: String? = null,
) : BasePreferencesActivity() {

    private var searchQuery: String? = null
    private var searchItem: ActionBarMenuItem? = null
    private val expanded = HashSet<String>()

    private fun entryKey(entry: PluginAuditJournal.Entry): String =
        "${entry.ts}|${entry.pluginId}|${entry.event}|${entry.category}|${entry.detail}|${entry.allowed}"

    override fun getTitle(): String = getString(R.string.PluginActivityLog)

    override fun createView(context: Context): View {
        val contentView = super.createView(context)
        if (!pluginId.isNullOrEmpty()) {
            PluginsController.getInstance().getPlugin(pluginId)?.let {
                actionBar.setSubtitle(it.getDisplayName())
            }
        }
        actionBar.setActionBarMenuOnItemClick(object : ActionBar.ActionBarMenuOnItemClick() {
            override fun onItemClick(id: Int) {
                when (id) {
                    -1 -> finishFragment()
                    MENU_EXPORT -> exportJournal()
                }
            }
        })

        val menu = actionBar.menu ?: actionBar.createMenu()
        searchItem = menu.addItem(MENU_SEARCH, R.drawable.outline_header_search)
            .setIsSearchField(true)
            .setActionBarMenuItemSearchListener(object : ActionBarMenuItem.ActionBarMenuItemSearchListener() {
                override fun onSearchCollapse() {
                    searchQuery = null
                    update()
                }

                override fun onTextChanged(editText: EditText) {
                    val text = editText.text.toString().trim()
                    searchQuery = if (text.isEmpty()) null else text.lowercase(Locale.ROOT)
                    update()
                }
            }).apply {
                setSearchFieldHint(getString(R.string.Search))
            }

        val other = menu.addItem(0, R.drawable.ic_ab_other)
        other.addSubItem(MENU_EXPORT, R.drawable.msg_shareout, getString(R.string.PluginActivityExport))

        return contentView
    }

    private fun update() {
        if (fragmentView != null) {
            listView.adapter?.update(true)
        }
    }

    private fun matches(entry: PluginAuditJournal.Entry): Boolean {
        val q = searchQuery ?: return true
        return contains(describe(entry), q) ||
            contains(entry.pluginId, q) ||
            contains(entry.event, q) ||
            contains(entry.detail, q) ||
            contains(entry.category, q)
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        val entries = PluginAuditJournal.merged(pluginId)
        if (searchQuery != null) {
            fillSearch(items, entries)
            return
        }

        items.add(UItem.asHeader(getString(R.string.PluginActivityProfile)))
        val profile = collectProfile(entries)
        if (profile.isEmpty()) {
            items.add(UItem.asShadow(getString(R.string.PluginActivityNothing)))
        } else {
            for ((category, counts) in profile) {
                val allowed = counts[0]
                val denied = counts[1]
                val value: CharSequence = if (denied == 0) {
                    allowed.toString()
                } else {
                    LocaleController.formatString(R.string.PluginActivityCounts, allowed, denied)
                }
                items.add(UItem.asButton(0, categoryTitle(category), value))
            }
            items.add(UItem.asShadow(getString(R.string.PluginActivityProfileInfo)))
        }

        items.add(UItem.asHeader(getString(R.string.PluginActivityRecent)))
        if (entries.isEmpty()) {
            items.add(UItem.asShadow(getString(R.string.PluginActivityNothing)))
        } else {
            val from = maxOf(0, entries.size - MAX_ROWS)
            var previousTitle: CharSequence? = null
            var repeats = 0
            var previousExpanded = false
            for (i in entries.size - 1 downTo from) {
                val entry = entries[i]
                val key = entryKey(entry)
                val isExpanded = expanded.contains(key)
                val title = describe(entry)
                if (previousTitle != null && previousTitle.toString() == title.toString() && !previousExpanded && !isExpanded) {
                    repeats += maxOf(1, entry.count)
                    val last = items[items.size - 1]
                    last.textValue = countAndTime(repeats, entry.ts)
                    continue
                }
                previousTitle = title
                previousExpanded = isExpanded
                repeats = maxOf(1, entry.count)
                val row = UItem.asButton(ID_ENTRY_BASE + i, title, countAndTime(repeats, entry.ts)).also {
                    it.object2 = entry
                }
                if (!entry.allowed) {
                    row.red()
                }
                items.add(row)
                if (isExpanded) {
                    items.add(UItem.asShadow(fullDetail(entry)))
                    previousTitle = null
                }
            }
        }

        items.add(UItem.asButton(ID_CLEAR, getString(R.string.PluginActivityClear)).red())
        items.add(UItem.asShadow(getString(R.string.PluginActivityInfo)))
    }

    private fun fillSearch(items: ArrayList<UItem>, entries: List<PluginAuditJournal.Entry>) {
        items.add(UItem.asHeader(getString(R.string.PluginActivityRecent)))
        var shown = 0
        for (i in entries.size - 1 downTo 0) {
            if (shown >= MAX_SEARCH_ROWS) {
                break
            }
            val entry = entries[i]
            if (!matches(entry)) {
                continue
            }
            val key = entryKey(entry)
            val row = UItem.asButton(
                ID_ENTRY_BASE + i,
                describe(entry),
                countAndTime(maxOf(1, entry.count), entry.ts),
            ).also {
                it.object2 = entry
            }
            if (!entry.allowed) {
                row.red()
            }
            items.add(row)
            if (expanded.contains(key)) {
                items.add(UItem.asShadow(fullDetail(entry)))
            }
            shown++
        }
        if (shown == 0) {
            items.add(UItem.asShadow(getString(R.string.NoResult)))
        } else {
            items.add(UItem.asShadow(null))
        }
    }

    private fun exportJournal() {
        val activity = parentActivity ?: return
        val entries = PluginAuditJournal.merged(pluginId)
        val lines = ArrayList<CharSequence>(entries.size)
        for (entry in entries) {
            lines.add(fullDetail(entry))
        }
        val plugin = if (pluginId.isNullOrEmpty()) null else PluginsController.getInstance().getPlugin(pluginId)
        val title = when {
            plugin != null -> "${plugin.getDisplayName()} ($pluginId)"
            !pluginId.isNullOrEmpty() -> pluginId
            else -> getString(R.string.PluginActivityLog)
        }
        Utilities.globalQueue.postRunnable {
            val dir = AndroidUtilities.getCacheDir()
            var out: File? = null
            if (dir != null) {
                val safeId = (pluginId ?: "all").replace(Regex("[^A-Za-z0-9._-]"), "_")
                val stamp = SimpleDateFormat("yyyy_MM_dd-HH_mm_ss", Locale.US).format(Date())
                out = File(dir, "audit-$safeId-$stamp.log")
                try {
                    FileOutputStream(out).use { stream ->
                        val sb = StringBuilder()
                        sb.append(title).append('\n').append('\n')
                        for (line in lines) {
                            sb.append(line).append('\n').append('\n')
                        }
                        stream.write(sb.toString().toByteArray(StandardCharsets.UTF_8))
                    }
                } catch (e: Exception) {
                    FileLog.e(e)
                    out.delete()
                    out = null
                }
            }
            val file = out
            AndroidUtilities.runOnUIThread {
                if (fragmentView == null || parentActivity == null) {
                    file?.delete()
                    return@runOnUIThread
                }
                if (file == null) {
                    BulletinFactory.of(this).createErrorBulletin(getString(R.string.ErrorOccurred)).show()
                    return@runOnUIThread
                }
                try {
                    val uri = FileProvider.getUriForFile(
                        activity,
                        ApplicationLoader.getApplicationId() + ".provider",
                        file,
                    )
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
                        putExtra(Intent.EXTRA_STREAM, uri)
                        type = "text/plain"
                    }
                    startActivityForResult(
                        Intent.createChooser(intent, getString(R.string.PluginActivityExport)),
                        501,
                    )
                    file.deleteOnExit()
                } catch (e: Exception) {
                    file.delete()
                    FileLog.e(e)
                    BulletinFactory.of(this).createErrorBulletin(getString(R.string.ErrorOccurred)).show()
                }
            }
        }
    }

    private fun describe(entry: PluginAuditJournal.Entry): CharSequence {
        val detail = entry.detail
        val base = when (entry.category) {
            "imports" -> LocaleController.formatString(R.string.PluginActivityDidImport, detail)
            "network" -> LocaleController.formatString(
                R.string.PluginActivityDidNetwork,
                detail.ifEmpty { entry.event },
            )
            "files" -> LocaleController.formatString(
                R.string.PluginActivityDidFile,
                if (detail.isEmpty()) entry.event else shortPath(detail),
            )
            "reflection" -> LocaleController.formatString(R.string.PluginActivityDidReach, detail)
            "process" -> getString(R.string.PluginActivityDidProcess)
            "native" -> LocaleController.formatString(
                R.string.PluginActivityDidNative,
                if (detail.isEmpty()) entry.event else shortPath(detail),
            )
            "introspection" -> getString(R.string.PluginActivityDidIntrospect)
            "code" -> getString(R.string.PluginActivityDidCode)
            else -> if (detail.isEmpty()) entry.event else "${entry.event} · $detail"
        }
        if (pluginId == null) {
            val pluginName = PluginsController.getInstance().getPlugin(entry.pluginId)?.getDisplayName()
                ?: entry.pluginId
            return "$pluginName · $base"
        }
        return base
    }

    private fun fullDetail(entry: PluginAuditJournal.Entry): CharSequence {
        val sb = StringBuilder()
        if (pluginId == null) {
            sb.append('[').append(entry.pluginId).append("] ")
        }
        sb.append(entry.event)
        if (!entry.allowed) {
            sb.append(" — ").append(getString(R.string.PluginActivityDenied))
        }
        if (entry.detail.isNotEmpty()) {
            sb.append('\n').append(entry.detail)
        }
        sb.append('\n').append(LocaleController.getInstance().getFormatterDayWithSeconds().format(Date(entry.ts)))
        if (!entry.stack.isNullOrEmpty()) {
            sb.append('\n').append('\n').append(entry.stack)
        }
        return sb.toString()
    }

    private fun countAndTime(count: Int, ts: Long): CharSequence {
        val time = LocaleController.getInstance().getFormatterDay().format(Date(ts))
        return if (count > 1) {
            LocaleController.formatString(R.string.PluginActivityRepeat, count) + "  " + time
        } else {
            time
        }
    }

    private fun collectProfile(entries: List<PluginAuditJournal.Entry>): Map<String, IntArray> {
        val profile = TreeMap<String, IntArray>()
        for (entry in entries) {
            val category = entry.category
            val counters = profile.getOrPut(category) { IntArray(2) }
            counters[if (entry.allowed) 0 else 1] += maxOf(1, entry.count)
        }
        return profile
    }

    private fun categoryTitle(category: String): CharSequence = when (category) {
        "network" -> PluginPermissionsActivity.titleOf(PluginPermissions.NETWORK)
        "files" -> PluginPermissionsActivity.titleOf(PluginPermissions.FILES)
        "imports" -> getString(R.string.PluginActivityImports)
        "process" -> getString(R.string.PluginActivityProcess)
        "native" -> getString(R.string.PluginActivityNative)
        "reflection" -> getString(R.string.PluginActivityReflection)
        "introspection" -> getString(R.string.PluginActivityIntrospection)
        "code" -> getString(R.string.PluginActivityCode)
        else -> getString(R.string.PluginActivityOther)
    }

    override fun onLongClick(item: UItem, view: View, position: Int, x: Float, y: Float): Boolean {
        if (item.id < ID_ENTRY_BASE) {
            return super.onLongClick(item, view, position, x, y)
        }
        val entry = item.object2 as? PluginAuditJournal.Entry ?: return false
        if (AndroidUtilities.addToClipboard(fullDetail(entry).toString())) {
            BulletinFactory.of(this)
                .createCopyBulletin(getString(R.string.TextCopied))
                .show()
        }
        return true
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id >= ID_ENTRY_BASE) {
            val entry = item.object2 as? PluginAuditJournal.Entry ?: return
            val key = entryKey(entry)
            if (!expanded.remove(key)) {
                expanded.add(key)
            }
            listView.adapter?.update(true)
            return
        }
        if (item.id != ID_CLEAR) {
            return
        }
        PluginAuditJournal.forget(pluginId)
        (PluginsController.getEngines()[PluginsConstants.PYTHON] as? PythonPluginsEngine)
            ?.clearAuditJournal(pluginId)
        expanded.clear()
        listView.adapter?.update(true)
        BulletinFactory.of(this)
            .createSimpleBulletin(R.raw.done, getString(R.string.PluginActivityCleared))
            .show()
    }

    override fun onBackPressed(invoked: Boolean): Boolean {
        if (searchQuery != null) {
            if (invoked) {
                actionBar.closeSearchField()
            }
            return false
        }
        return super.onBackPressed(invoked)
    }

    companion object {
        private const val ID_CLEAR = 1
        private const val MENU_SEARCH = 2
        private const val MENU_EXPORT = 3
        private const val MAX_SEARCH_ROWS = 500
        private const val ID_ENTRY_BASE = 100
        private const val MAX_ROWS = 120

        private fun contains(text: CharSequence?, query: String): Boolean =
            text != null && text.toString().lowercase(Locale.ROOT).contains(query)

        private fun shortPath(path: String): String {
            var cleaned = path
            val space = cleaned.indexOf(' ')
            var suffix = ""
            if (space > 0) {
                suffix = cleaned.substring(space)
                cleaned = cleaned.substring(0, space)
            }
            val last = cleaned.lastIndexOf('/')
            if (last <= 0) {
                return path
            }
            val previous = cleaned.lastIndexOf('/', last - 1)
            val tail = if (previous < 0) cleaned.substring(last) else cleaned.substring(previous)
            return "…$tail$suffix"
        }
    }
}
