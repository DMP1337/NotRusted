package com.exteragram.messenger.preferences.unified

import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.view.View
import com.exteragram.messenger.backup.BackupBottomSheet
import com.exteragram.messenger.backup.PreferencesUtils
import com.exteragram.messenger.preferences.BasePreferencesActivity
import com.radolyn.ayugram.AyuConfig
import com.radolyn.ayugram.database.AyuData
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.FileLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.messenger.Utilities
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import java.io.File
import java.io.FileOutputStream
import java.util.ArrayList

class AyuSpecsActivity : BasePreferencesActivity() {

    companion object {
        private const val REQ_IMPORT_EXTERA = 9101
        private const val REQ_IMPORT_AYU_SQLITE = 9102
        private const val MAX_BACKUP_FILE_SIZE = 4L * 1024L * 1024L
        private const val MAX_SQLITE_FILE_SIZE = 512L * 1024L * 1024L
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

    override fun onResume() {
        super.onResume()
        if (fragmentView != null) {
            listView.adapter?.update(true)
        }
    }

    override fun getTitle(): String = getString(R.string.AyuSpecsTitle)

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        val ghostState = if (AyuConfig.isGhostModeActive()) getString(R.string.AyuStateOn) else getString(R.string.AyuStateOff)
        val premiumState = if (AyuConfig.localPremium) getString(R.string.AyuStateOn) else getString(R.string.AyuStateOff)
        items.add(UItem.asHeader(getString(R.string.AyuSpecsGhostHeader)))
        items.add(uButton(Item.GHOST_MODE, getString(R.string.AyuSpecsGhostMode), R.drawable.ayu_ghost, value = ghostState, subtext = getString(R.string.AyuSpecsGhostModeSubtext), linkAlias = "ayuGhostMode"))
        items.add(uButton(Item.DELETED_AND_EDITED, getString(R.string.AyuSpecsHistory), R.drawable.msg_archive, subtext = getString(R.string.AyuSpecsHistorySubtext), linkAlias = "ayuDeletedHistory"))
        items.add(uButton(Item.LOCAL_PREMIUM, getString(R.string.AyuSpecsLocalPremium), R.drawable.msg_settings_premium, value = premiumState, subtext = getString(R.string.AyuSpecsLocalPremiumSubtext), linkAlias = "ayuLocalPremium"))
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
            Item.GHOST_MODE -> presentFragment(GhostModeActivity())
            Item.DELETED_AND_EDITED -> presentFragment(AyuHistoryPreferencesActivity())
            Item.LOCAL_PREMIUM -> presentFragment(AyuLocalPremiumActivity())
            Item.CONTENT_FILTERS -> presentFragment(AyuFiltersActivity())
            Item.EXPORT_EXTERA -> PreferencesUtils.getInstance().exportSettings(this)
            Item.IMPORT_EXTERA -> launchDocumentPicker(REQ_IMPORT_EXTERA)
            Item.IMPORT_AYU_SQLITE -> launchDocumentPicker(REQ_IMPORT_AYU_SQLITE)
        }
    }

    private fun launchDocumentPicker(requestCode: Int) {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            startActivityForResult(intent, requestCode)
        } catch (e: Exception) {
            FileLog.e(e)
        }
    }

    override fun onActivityResultFragment(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResultFragment(requestCode, resultCode, data)
        if ((requestCode != REQ_IMPORT_EXTERA && requestCode != REQ_IMPORT_AYU_SQLITE) || resultCode != Activity.RESULT_OK) return
        val uri = data?.data ?: return
        val ctx = context ?: return
        val isSqlite = requestCode == REQ_IMPORT_AYU_SQLITE
        val maxSize = if (isSqlite) MAX_SQLITE_FILE_SIZE else MAX_BACKUP_FILE_SIZE
        val ext = if (isSqlite) ".sqlite" else PreferencesUtils.EXTENSION
        Utilities.globalQueue.postRunnable {
            var tempFile: File? = null
            var valid = false
            try {
                val cacheDir = FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE)
                tempFile = File(cacheDir, "import_preview_${System.currentTimeMillis()}$ext")
                var tooLarge = false
                ctx.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(8192)
                        var totalBytes = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            totalBytes += read
                            if (totalBytes > maxSize) {
                                tooLarge = true
                                break
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                }
                if (tooLarge) {
                    tempFile.delete()
                } else if (isSqlite) {
                    valid = AyuHistoryPreferencesActivity.hasSqliteHeader(tempFile)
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
                    if (isSqlite) {
                        var startedImport = false
                        val dialog = AlertDialog.Builder(parentActivity, resourceProvider)
                            .setTitle(getString(R.string.AyuSpecsImportAyuDb))
                            .setMessage(getString(R.string.AyuDbImportConfirm))
                            .setPositiveButton(getString(R.string.Import)) { _, _ ->
                                startedImport = true
                                AyuData.importAyuDatabase(this, fileForSheet)
                            }
                            .setNegativeButton(getString(R.string.Cancel), null)
                            .create()
                        val shown = showDialog(dialog, DialogInterface.OnDismissListener {
                            if (!startedImport) {
                                fileForSheet.delete()
                            }
                        })
                        if (shown == null && !startedImport) {
                            fileForSheet.delete()
                        }
                    } else {
                        val sheet = BackupBottomSheet(this, fileForSheet)
                        sheet.setOnDismissListener(DialogInterface.OnDismissListener { fileForSheet.delete() })
                        sheet.showIfPossible()
                        if (!sheet.isShowing) {
                            fileForSheet.delete()
                        }
                    }
                } else {
                    fileForImportDelete(fileForSheet)
                    BulletinFactory.of(this).createErrorBulletin(
                        getString(if (isSqlite) R.string.AyuDbImportInvalid else R.string.AyuSpecsImportExteraInvalid)
                    ).show()
                }
            }
        }
    }

    private fun fileForImportDelete(file: File?) {
        file?.delete()
    }
}
