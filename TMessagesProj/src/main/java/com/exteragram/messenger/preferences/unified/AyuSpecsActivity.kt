package com.exteragram.messenger.preferences.unified

import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.view.View
import com.exteragram.messenger.backup.BackupBottomSheet
import com.exteragram.messenger.backup.PreferencesUtils
import com.exteragram.messenger.preferences.BasePreferencesActivity
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.FileLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.messenger.Utilities
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import java.io.File
import java.io.FileOutputStream
import java.util.ArrayList

class AyuSpecsActivity : BasePreferencesActivity() {

    companion object {
        private const val REQ_IMPORT_EXTERA = 9101
        private const val MAX_BACKUP_FILE_SIZE = 4L * 1024L * 1024L
    }

    enum class Item {
        GHOST_MODE,
        DELETED_AND_EDITED,
        LOCAL_PREMIUM,
        CONTENT_FILTERS,
        EXPORT_EXTERA,
        IMPORT_EXTERA,
        IMPORT_AYU_SQLITE;

        val id: Int = ordinal + 1
    }

    override fun getTitle(): String = getString(R.string.AyuSpecsTitle)

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(UItem.asHeader(getString(R.string.AyuSpecsGhostHeader)))
        items.add(uButton(Item.GHOST_MODE, getString(R.string.AyuSpecsGhostMode), R.drawable.msg_secret, subtext = getString(R.string.AyuSpecsGhostModeSubtext), linkAlias = "ayuGhostMode"))
        items.add(uButton(Item.DELETED_AND_EDITED, getString(R.string.AyuSpecsHistory), R.drawable.msg_archive, subtext = getString(R.string.AyuSpecsHistorySubtext), linkAlias = "ayuDeletedHistory"))
        items.add(uButton(Item.LOCAL_PREMIUM, getString(R.string.AyuSpecsLocalPremium), R.drawable.msg_settings_premium, subtext = getString(R.string.AyuSpecsLocalPremiumSubtext), linkAlias = "ayuLocalPremium"))
        items.add(uButton(Item.CONTENT_FILTERS, getString(R.string.AyuSpecsFilters), R.drawable.msg_report, subtext = getString(R.string.AyuSpecsFiltersSubtext), showDivider = false, linkAlias = "ayuContentFilters"))
        items.add(UItem.asShadow())

        items.add(UItem.asHeader(getString(R.string.AyuSpecsTransferHeader)))
        items.add(uButton(Item.EXPORT_EXTERA, getString(R.string.AyuSpecsExportExtera), R.drawable.msg_settings, subtext = getString(R.string.AyuSpecsExportExteraSubtext), linkAlias = "ayuExportExtera"))
        items.add(uButton(Item.IMPORT_EXTERA, getString(R.string.AyuSpecsImportExtera), R.drawable.msg_archive, subtext = getString(R.string.AyuSpecsImportExteraSubtext), linkAlias = "ayuImportExtera"))
        items.add(uButton(Item.IMPORT_AYU_SQLITE, getString(R.string.AyuSpecsImportAyuDb), R.drawable.msg_data, subtext = getString(R.string.AyuSpecsImportAyuDbSubtext), showDivider = false, linkAlias = "ayuImportSqlite"))
        items.add(UItem.asShadow())
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id <= 0 || item.id > Item.entries.size) return
        when (Item.entries[item.id - 1]) {
            Item.GHOST_MODE,
            Item.DELETED_AND_EDITED,
            Item.LOCAL_PREMIUM,
            Item.CONTENT_FILTERS -> {
                BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(R.string.AyuSpecsTask4Notice)).show()
            }
            Item.EXPORT_EXTERA -> PreferencesUtils.getInstance().exportSettings(this)
            Item.IMPORT_EXTERA -> launchExteraImportPicker()
            Item.IMPORT_AYU_SQLITE -> {
                BulletinFactory.of(this).createSimpleBulletin(R.raw.info, getString(R.string.AyuSpecsAyuDbTask4Notice)).show()
            }
        }
    }

    private fun launchExteraImportPicker() {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            startActivityForResult(intent, REQ_IMPORT_EXTERA)
        } catch (e: Exception) {
            FileLog.e(e)
        }
    }

    override fun onActivityResultFragment(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResultFragment(requestCode, resultCode, data)
        if (requestCode != REQ_IMPORT_EXTERA || resultCode != Activity.RESULT_OK) return
        val uri = data?.data ?: return
        val ctx = context ?: return
        Utilities.globalQueue.postRunnable {
            var tempFile: File? = null
            var valid = false
            try {
                val cacheDir = FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE)
                tempFile = File(cacheDir, "import_preview_${System.currentTimeMillis()}${PreferencesUtils.EXTENSION}")
                var tooLarge = false
                ctx.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(8192)
                        var totalBytes = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            totalBytes += read
                            if (totalBytes > MAX_BACKUP_FILE_SIZE) {
                                tooLarge = true
                                break
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                }
                if (tooLarge) {
                    tempFile.delete()
                } else {
                    valid = tempFile.exists() && PreferencesUtils.getInstance().isBackup(tempFile)
                }
            } catch (e: Exception) {
                FileLog.e(e)
            }
            val fileForSheet = tempFile
            AndroidUtilities.runOnUIThread {
                if (parentActivity == null || isFinished || isFinishing()) {
                    fileForSheet?.delete()
                    return@runOnUIThread
                }
                if (valid && fileForSheet != null) {
                    val sheet = BackupBottomSheet(this, fileForSheet)
                    sheet.setOnDismissListener(DialogInterface.OnDismissListener { fileForSheet.delete() })
                    sheet.showIfPossible()
                    if (!sheet.isShowing) {
                        fileForSheet.delete()
                    }
                } else {
                    fileForSheet?.delete()
                    BulletinFactory.of(this).createErrorBulletin(getString(R.string.AyuSpecsImportExteraInvalid)).show()
                }
            }
        }
    }
}
