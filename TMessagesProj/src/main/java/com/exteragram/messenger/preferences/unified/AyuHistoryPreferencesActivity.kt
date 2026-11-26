package com.exteragram.messenger.preferences.unified

import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.exteragram.messenger.preferences.BasePreferencesActivity
import com.radolyn.ayugram.AyuConfig
import com.radolyn.ayugram.database.AyuData
import com.radolyn.ayugram.messages.AyuMessagesController
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.FileLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.LocaleController.formatString
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.messenger.Utilities
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.ArrayList

class AyuHistoryPreferencesActivity : BasePreferencesActivity() {

    companion object {
        private const val REQ_IMPORT_SQLITE = 9102
        private const val MAX_SQLITE_IMPORT_BYTES = 512L * 1024L * 1024L
        private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(StandardCharsets.US_ASCII)

        @JvmStatic
        fun hasSqliteHeader(file: File): Boolean {
            if (!file.exists() || file.length() < SQLITE_HEADER.size) return false
            return try {
                val buf = ByteArray(SQLITE_HEADER.size)
                FileInputStream(file).use { input ->
                    val read = input.read(buf)
                    read == SQLITE_HEADER.size && buf.contentEquals(SQLITE_HEADER)
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    enum class Item {
        SAVE_DELETED,
        SAVE_EDITED,
        SAVE_FOR_BOTS,
        SAVE_MEDIA,
        SAVE_MEDIA_PRIVATE,
        SAVE_MEDIA_PUBLIC_CH,
        SAVE_MEDIA_PRIVATE_CH,
        SAVE_MEDIA_PUBLIC_GRP,
        SAVE_MEDIA_PRIVATE_GRP,
        SAVE_FORMATTING,
        SAVE_REACTIONS,
        SAVE_READ_DATE,
        SAVE_LOCAL_LAST_SEEN,
        TRANSLUCENT_DELETED,
        USE_DELETED_ICON,
        DELETED_MARK_TEXT,
        REPLY_TO_DELETED_QUOTE,
        FORWARD_PROTECTED_COPY,
        DB_SIZE_INFO,
        EXPORT_DB,
        IMPORT_DB,
        CLEAR_DB;

        val id: Int = ordinal + 1
    }

    override fun onFragmentCreate(): Boolean {
        AyuData.loadSizes {
            if (!isFinished && fragmentView != null) {
                listView.adapter?.update(true)
            }
        }
        return super.onFragmentCreate()
    }

    override fun getTitle(): String = getString(R.string.AyuSpecsHistory)

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(UItem.asHeader(getString(R.string.AyuHistoryGeneralHeader)))
        items.add(uCheck(Item.SAVE_DELETED, getString(R.string.AyuSaveDeletedMessages), AyuConfig.saveDeletedMessages))
        items.add(uCheck(Item.SAVE_EDITED, getString(R.string.AyuSaveMessagesHistory), AyuConfig.saveMessagesHistory))
        items.add(uCheck(Item.SAVE_FOR_BOTS, getString(R.string.AyuSaveForBots), AyuConfig.saveForBots))
        items.add(uCheck(Item.SAVE_FORMATTING, getString(R.string.AyuSaveFormatting), AyuConfig.saveFormatting))
        items.add(uCheck(Item.SAVE_REACTIONS, getString(R.string.AyuSaveReactions), AyuConfig.saveReactions))
        items.add(uCheck(Item.SAVE_READ_DATE, getString(R.string.AyuSaveReadDate), AyuConfig.saveReadDate))
        items.add(uCheck(Item.SAVE_LOCAL_LAST_SEEN, getString(R.string.AyuSaveLocalLastSeen), AyuConfig.saveLocalLastSeen))
        items.add(UItem.asShadow())

        items.add(UItem.asHeader(getString(R.string.AyuHistoryMediaHeader)))
        items.add(uCheck(Item.SAVE_MEDIA, getString(R.string.AyuSaveMedia), AyuConfig.saveMedia))
        if (AyuConfig.saveMedia) {
            items.add(uCheck(Item.SAVE_MEDIA_PRIVATE, getString(R.string.AyuSaveMediaPrivate), AyuConfig.saveMediaInPrivateChats))
            items.add(uCheck(Item.SAVE_MEDIA_PUBLIC_CH, getString(R.string.AyuSaveMediaPublicChannels), AyuConfig.saveMediaInPublicChannels))
            items.add(uCheck(Item.SAVE_MEDIA_PRIVATE_CH, getString(R.string.AyuSaveMediaPrivateChannels), AyuConfig.saveMediaInPrivateChannels))
            items.add(uCheck(Item.SAVE_MEDIA_PUBLIC_GRP, getString(R.string.AyuSaveMediaPublicGroups), AyuConfig.saveMediaInPublicGroups))
            items.add(uCheck(Item.SAVE_MEDIA_PRIVATE_GRP, getString(R.string.AyuSaveMediaPrivateGroups), AyuConfig.saveMediaInPrivateGroups))
        }
        items.add(UItem.asShadow())

        items.add(UItem.asHeader(getString(R.string.AyuHistoryAppearanceHeader)))
        items.add(uCheck(Item.TRANSLUCENT_DELETED, getString(R.string.AyuTranslucentDeleted), AyuConfig.translucentDeletedMessages))
        items.add(uCheck(Item.USE_DELETED_ICON, getString(R.string.AyuUseDeletedIcon), AyuConfig.useDeletedMarkIcon))
        if (!AyuConfig.useDeletedMarkIcon) {
            val customMark = AyuConfig.deletedMarkText.ifEmpty { getString(R.string.DeletedMessage) }
            items.add(uButton(Item.DELETED_MARK_TEXT, getString(R.string.AyuDeletedMarkText), R.drawable.msg_edit, value = customMark))
        }
        items.add(uCheck(Item.REPLY_TO_DELETED_QUOTE, getString(R.string.AyuReplyDeletedQuote), AyuConfig.replyToDeletedAsQuote))
        items.add(uCheck(Item.FORWARD_PROTECTED_COPY, getString(R.string.AyuForwardProtectedCopy), AyuConfig.forwardProtectedAsCopy))
        items.add(UItem.asShadow())

        items.add(UItem.asHeader(getString(R.string.AyuHistoryDbHeader)))
        val sizeSummary = formatString(
            R.string.AyuDbSizeSummary,
            AndroidUtilities.formatFileSize(AyuData.dbSize),
            AndroidUtilities.formatFileSize(AyuData.attachmentsSize)
        )
        items.add(
            uButton(
                Item.DB_SIZE_INFO,
                getString(R.string.AyuDbTotalSize),
                R.drawable.msg_data,
                value = AndroidUtilities.formatFileSize(AyuData.totalSize),
                subtext = sizeSummary
            )
        )
        items.add(uButton(Item.EXPORT_DB, getString(R.string.OEAyuDatabaseExport), R.drawable.msg_share))
        items.add(uButton(Item.IMPORT_DB, getString(R.string.AyuSpecsImportAyuDb), R.drawable.msg_archive))
        items.add(uButton(Item.CLEAR_DB, getString(R.string.AyuDbClear), R.drawable.msg_delete, red = true))
        items.add(UItem.asShadow())
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id <= 0 || item.id > Item.entries.size) return
        when (Item.entries[item.id - 1]) {
            Item.SAVE_DELETED -> toggleBooleanSettingAndRefresh(item) { AyuConfig.saveDeletedMessages = it }
            Item.SAVE_EDITED -> toggleBooleanSettingAndRefresh(item) { AyuConfig.saveMessagesHistory = it }
            Item.SAVE_FOR_BOTS -> toggleBooleanSettingAndRefresh(item) { AyuConfig.saveForBots = it }
            Item.SAVE_MEDIA -> toggleBooleanSettingAndRefresh(item) { AyuConfig.saveMedia = it }
            Item.SAVE_MEDIA_PRIVATE -> toggleBooleanSettingAndRefresh(item) { AyuConfig.saveMediaInPrivateChats = it }
            Item.SAVE_MEDIA_PUBLIC_CH -> toggleBooleanSettingAndRefresh(item) { AyuConfig.saveMediaInPublicChannels = it }
            Item.SAVE_MEDIA_PRIVATE_CH -> toggleBooleanSettingAndRefresh(item) { AyuConfig.saveMediaInPrivateChannels = it }
            Item.SAVE_MEDIA_PUBLIC_GRP -> toggleBooleanSettingAndRefresh(item) { AyuConfig.saveMediaInPublicGroups = it }
            Item.SAVE_MEDIA_PRIVATE_GRP -> toggleBooleanSettingAndRefresh(item) { AyuConfig.saveMediaInPrivateGroups = it }
            Item.SAVE_FORMATTING -> toggleBooleanSettingAndRefresh(item) { AyuConfig.saveFormatting = it }
            Item.SAVE_REACTIONS -> toggleBooleanSettingAndRefresh(item) { AyuConfig.saveReactions = it }
            Item.SAVE_READ_DATE -> toggleBooleanSettingAndRefresh(item) { AyuConfig.saveReadDate = it }
            Item.SAVE_LOCAL_LAST_SEEN -> toggleBooleanSettingAndRefresh(item) { AyuConfig.saveLocalLastSeen = it }
            Item.TRANSLUCENT_DELETED -> toggleBooleanSettingAndRefresh(item) { AyuConfig.translucentDeletedMessages = it }
            Item.USE_DELETED_ICON -> toggleBooleanSettingAndRefresh(item) { AyuConfig.useDeletedMarkIcon = it }
            Item.DELETED_MARK_TEXT -> showDeletedMarkDialog()
            Item.REPLY_TO_DELETED_QUOTE -> toggleBooleanSettingAndRefresh(item) { AyuConfig.replyToDeletedAsQuote = it }
            Item.FORWARD_PROTECTED_COPY -> toggleBooleanSettingAndRefresh(item) { AyuConfig.forwardProtectedAsCopy = it }
            Item.DB_SIZE_INFO -> AyuData.loadSizes { if (!isFinished && fragmentView != null) listView.adapter?.update(true) }
            Item.EXPORT_DB -> AyuData.exportAyuDatabase(this)
            Item.IMPORT_DB -> launchSqliteImportPicker()
            Item.CLEAR_DB -> confirmClearDatabase()
        }
    }

    private fun showDeletedMarkDialog() {
        val activity = parentActivity ?: return
        val container = FrameLayout(activity)
        val editText = EditTextBoldCursor(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16f)
            setTextColor(getThemedColor(Theme.key_dialogTextBlack))
            setHintTextColor(getThemedColor(Theme.key_windowBackgroundWhiteHintText))
            hint = getString(R.string.DeletedMessage)
            setText(AyuConfig.deletedMarkText)
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
        }
        container.addView(
            editText,
            LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat(), 0, 24f, 8f, 24f, 4f)
        )
        val dialog = AlertDialog.Builder(activity, resourceProvider)
            .setTitle(getString(R.string.AyuDeletedMarkText))
            .setView(container)
            .setPositiveButton(getString(R.string.Save)) { _, _ ->
                AyuConfig.deletedMarkText = editText.text?.toString()?.trim().orEmpty()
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

    private fun confirmClearDatabase() {
        val activity = parentActivity ?: return
        val dialog = AlertDialog.Builder(activity, resourceProvider)
            .setTitle(getString(R.string.AyuDbClear))
            .setMessage(getString(R.string.AyuDbClearConfirm))
            .setPositiveButton(getString(R.string.Delete)) { _, _ ->
                Utilities.globalQueue.postRunnable {
                    AyuMessagesController.getInstance().clean()
                    AyuData.loadSizes {
                        if (!isFinished && fragmentView != null) {
                            listView.adapter?.update(true)
                        }
                    }
                    AndroidUtilities.runOnUIThread {
                        if (parentActivity != null && !isFinished) {
                            BulletinFactory.of(this).createSimpleBulletin(R.raw.contact_check, getString(R.string.AyuDbCleared)).show()
                        }
                    }
                }
            }
            .setNegativeButton(getString(R.string.Cancel), null)
            .create()
        showDialog(dialog)
    }

    private fun launchSqliteImportPicker() {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            startActivityForResult(intent, REQ_IMPORT_SQLITE)
        } catch (e: Exception) {
            FileLog.e(e)
        }
    }

    override fun onActivityResultFragment(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResultFragment(requestCode, resultCode, data)
        if (requestCode != REQ_IMPORT_SQLITE || resultCode != Activity.RESULT_OK) return
        val uri = data?.data ?: return
        val ctx = context ?: return
        Utilities.globalQueue.postRunnable {
            var tempFile: File? = null
            var valid = false
            try {
                val cacheDir = FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE)
                tempFile = File(cacheDir, "ayu_import_${System.currentTimeMillis()}.sqlite")
                var tooLarge = false
                ctx.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(8192)
                        var total = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > MAX_SQLITE_IMPORT_BYTES) {
                                tooLarge = true
                                break
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                }
                valid = !tooLarge && hasSqliteHeader(tempFile)
            } catch (e: Exception) {
                FileLog.e(e)
            }
            val fileForImport = tempFile
            AndroidUtilities.runOnUIThread {
                if (parentActivity == null || isFinished || isFinishing()) {
                    fileForImport?.delete()
                    return@runOnUIThread
                }
                if (!valid || fileForImport == null) {
                    fileForImport?.delete()
                    BulletinFactory.of(this).createErrorBulletin(getString(R.string.AyuDbImportInvalid)).show()
                    return@runOnUIThread
                }
                var startedImport = false
                val dialog = AlertDialog.Builder(parentActivity, resourceProvider)
                    .setTitle(getString(R.string.AyuSpecsImportAyuDb))
                    .setMessage(getString(R.string.AyuDbImportConfirm))
                    .setPositiveButton(getString(R.string.Import)) { _, _ ->
                        startedImport = true
                        AyuData.importAyuDatabase(this, fileForImport)
                    }
                    .setNegativeButton(getString(R.string.Cancel), null)
                    .create()
                val shown = showDialog(dialog, DialogInterface.OnDismissListener {
                    if (!startedImport) {
                        fileForImport.delete()
                    }
                })
                if (shown == null && !startedImport) {
                    fileForImport.delete()
                }
            }
        }
    }
}
