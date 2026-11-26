/*
 * This is the source code of AyuGram for Android.
 *
 * We do not and cannot prevent the use of our code,
 * but be respectful and credit the original author.
 *
 * Copyright @Radolyn, 2023
 */

package com.radolyn.ayugram.database;

import static org.telegram.messenger.LocaleController.getString;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.system.Os;

import androidx.annotation.NonNull;
import androidx.core.content.FileProvider;
import androidx.room.Room;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

import com.radolyn.ayugram.AyuConstants;
import com.radolyn.ayugram.AyuUtils;
import com.radolyn.ayugram.database.dao.DeletedDialogDao;
import com.radolyn.ayugram.database.dao.DeletedMessageDao;
import com.radolyn.ayugram.database.dao.EditedMessageDao;
import com.radolyn.ayugram.database.dao.LastSeenDao;
import com.radolyn.ayugram.database.dao.SpyDao;
import com.radolyn.ayugram.messages.AyuMessagesController;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.LaunchActivity;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;

public class AyuData {
    private static final String IMPORT_DATABASE = AyuConstants.AYU_DATABASE + "-import";
    private static final byte[] SQLITE_HEADER = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);

    public static long dbSize, attachmentsSize, totalSize;
    private static AyuDatabase database;
    private static EditedMessageDao editedMessageDao;
    private static DeletedMessageDao deletedMessageDao;
    private static LastSeenDao lastSeenDao;
    private static SpyDao spyDao;
    private static DeletedDialogDao deletedDialogDao;

    private static final Migration MIGRATION_21_22 = new Migration(21, 22) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("CREATE INDEX IF NOT EXISTS index_DeletedMessage_userId_dialogId_messageId ON DeletedMessage(userId, dialogId, messageId)");
            database.execSQL("CREATE INDEX IF NOT EXISTS index_DeletedMessage_userId_dialogId_topicId_messageId ON DeletedMessage(userId, dialogId, topicId, messageId)");
            database.execSQL("CREATE INDEX IF NOT EXISTS index_DeletedMessage_userId_dialogId_replyMessageId_messageId ON DeletedMessage(userId, dialogId, replyMessageId, messageId)");
            database.execSQL("CREATE INDEX IF NOT EXISTS index_DeletedMessage_userId_dialogId_groupedId_messageId ON DeletedMessage(userId, dialogId, groupedId, messageId)");
            database.execSQL("CREATE INDEX IF NOT EXISTS index_DeletedMessage_dialogId ON DeletedMessage(dialogId)");

            database.execSQL("CREATE INDEX IF NOT EXISTS index_EditedMessage_userId_dialogId_messageId_entityCreateDate ON EditedMessage(userId, dialogId, messageId, entityCreateDate)");
            database.execSQL("CREATE INDEX IF NOT EXISTS index_EditedMessage_userId_entityCreateDate ON EditedMessage(userId, entityCreateDate)");
            database.execSQL("CREATE INDEX IF NOT EXISTS index_EditedMessage_dialogId_messageId ON EditedMessage(dialogId, messageId)");

            database.execSQL("CREATE INDEX IF NOT EXISTS index_DeletedMessageReaction_deletedMessageId ON DeletedMessageReaction(deletedMessageId)");
        }
    };

    private static final Migration MIGRATION_22_23 = new Migration(22, 23) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE DeletedMessage ADD COLUMN replyQuote INTEGER NOT NULL DEFAULT 0");
            database.execSQL("ALTER TABLE DeletedMessage ADD COLUMN replyQuoteText TEXT");
            database.execSQL("ALTER TABLE DeletedMessage ADD COLUMN replyQuoteEntities BLOB");
            database.execSQL("ALTER TABLE DeletedMessage ADD COLUMN replyFromSerialized BLOB");

            database.execSQL("ALTER TABLE EditedMessage ADD COLUMN replyQuote INTEGER NOT NULL DEFAULT 0");
            database.execSQL("ALTER TABLE EditedMessage ADD COLUMN replyQuoteText TEXT");
            database.execSQL("ALTER TABLE EditedMessage ADD COLUMN replyQuoteEntities BLOB");
            database.execSQL("ALTER TABLE EditedMessage ADD COLUMN replyFromSerialized BLOB");
        }
    };

    private static final Migration MIGRATION_23_24 = new Migration(23, 24) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE DeletedMessage ADD COLUMN replyMarkupSerialized BLOB");
            database.execSQL("ALTER TABLE EditedMessage ADD COLUMN replyMarkupSerialized BLOB");
        }
    };

    private static final Migration MIGRATION_24_25 = new Migration(24, 25) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE DeletedMessage ADD COLUMN forwards INTEGER NOT NULL DEFAULT 0");
            database.execSQL("ALTER TABLE EditedMessage ADD COLUMN forwards INTEGER NOT NULL DEFAULT 0");
        }
    };

    private static final Migration MIGRATION_25_26 = new Migration(25, 26) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("CREATE TABLE IF NOT EXISTS LastSeenEntity (userId INTEGER NOT NULL, lastSeen INTEGER NOT NULL, PRIMARY KEY(userId))");
        }
    };

    private static final Migration MIGRATION_26_27 = new Migration(26, 27) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("CREATE TABLE IF NOT EXISTS `SpyMessageRead` (`userId` INTEGER NOT NULL, `dialogId` INTEGER NOT NULL, `messageId` INTEGER NOT NULL, `date` INTEGER NOT NULL, PRIMARY KEY(`userId`, `dialogId`, `messageId`))");
            database.execSQL("CREATE TABLE IF NOT EXISTS `SpyMessageContentsRead` (`userId` INTEGER NOT NULL, `dialogId` INTEGER NOT NULL, `messageId` INTEGER NOT NULL, `date` INTEGER NOT NULL, PRIMARY KEY(`userId`, `dialogId`, `messageId`))");
            database.execSQL("CREATE TABLE IF NOT EXISTS `DeletedDialog` (`userId` INTEGER NOT NULL, `dialogId` INTEGER NOT NULL, `folderId` INTEGER NOT NULL, `topMessage` INTEGER NOT NULL, `lastMessageDate` INTEGER NOT NULL, `entityCreateDate` INTEGER NOT NULL, PRIMARY KEY(`userId`, `dialogId`))");
        }
    };

    static {
        if (ApplicationLoader.applicationContext != null) {
            create();
        }
    }

    public static synchronized void create() {
        if (ApplicationLoader.applicationContext == null) {
            return;
        }
        database = createDatabase(AyuConstants.AYU_DATABASE);

        editedMessageDao = database.editedMessageDao();
        deletedMessageDao = database.deletedMessageDao();
        lastSeenDao = database.lastSeenDao();
        spyDao = database.spyDao();
        deletedDialogDao = database.deletedDialogDao();
    }

    private static synchronized void ensureCreated() {
        if (database == null && ApplicationLoader.applicationContext != null) {
            create();
        }
    }

    private static AyuDatabase createDatabase(String name) {
        return Room.databaseBuilder(ApplicationLoader.applicationContext, AyuDatabase.class, name)
                .allowMainThreadQueries()
                .fallbackToDestructiveMigrationOnDowngrade(true)
                .addMigrations(MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26, MIGRATION_26_27)
                .build();
    }

    public static AyuDatabase getDatabase() {
        ensureCreated();
        return database;
    }

    public static EditedMessageDao getEditedMessageDao() {
        ensureCreated();
        return editedMessageDao;
    }

    public static DeletedMessageDao getDeletedMessageDao() {
        ensureCreated();
        return deletedMessageDao;
    }

    public static LastSeenDao getLastSeenDao() {
        ensureCreated();
        return lastSeenDao;
    }

    public static SpyDao getSpyDao() {
        ensureCreated();
        return spyDao;
    }

    public static DeletedDialogDao getDeletedDialogDao() {
        ensureCreated();
        return deletedDialogDao;
    }

    public static synchronized void clean() {
        if (database != null) {
            try {
                database.close();
            } catch (Exception e) {
                FileLog.e(e);
            }
        }
        clearReferences();
        if (ApplicationLoader.applicationContext != null) {
            ApplicationLoader.applicationContext.deleteDatabase(AyuConstants.AYU_DATABASE);
        }
    }

    private static void clearReferences() {
        database = null;
        editedMessageDao = null;
        deletedMessageDao = null;
        lastSeenDao = null;
        spyDao = null;
        deletedDialogDao = null;
    }

    public static void exportAyuDatabase(BaseFragment fragment) {
        if (fragment == null || fragment.getParentActivity() == null) {
            return;
        }
        ensureCreated();
        AlertDialog progressDialog = new AlertDialog(fragment.getParentActivity(), AlertDialog.ALERT_TYPE_SPINNER, fragment.getResourceProvider());
        progressDialog.setCanCancel(false);
        progressDialog.show();
        Utilities.globalQueue.postRunnable(() -> {
            try {
                Context appContext = ApplicationLoader.applicationContext;
                File dbFile = appContext.getDatabasePath(AyuConstants.AYU_DATABASE);
                File exportDir = appContext.getCacheDir();
                if (exportDir != null && !exportDir.exists()) {
                    exportDir.mkdirs();
                }
                File exportFile = new File(exportDir != null ? exportDir : AndroidUtilities.getCacheDir(), AyuConstants.AYU_DATABASE_EXPORT);
                if (exportFile.exists() && !exportFile.delete()) {
                    throw new IOException("Failed to clear previous exported database");
                }
                synchronized (AyuData.class) {
                    checkpointDatabase();
                    if (!dbFile.exists() || !AndroidUtilities.copyFile(dbFile, exportFile)) {
                        if (exportFile.exists() && !exportFile.delete()) {
                            exportFile.deleteOnExit();
                        }
                        throw new IOException("Failed to copy Ayu database");
                    }
                }
                AndroidUtilities.runOnUIThread(() -> {
                    try {
                        progressDialog.dismiss();
                    } catch (Exception ignored) {
                    }
                    Context activity = fragment.getParentActivity();
                    if (activity != null) {
                        shareDatabaseFile(activity, exportFile);
                    }
                });
            } catch (Exception e) {
                FileLog.e(e);
                AndroidUtilities.runOnUIThread(() -> {
                    try {
                        progressDialog.dismiss();
                    } catch (Exception ignored) {
                    }
                    if (fragment.getParentActivity() != null) {
                        BulletinFactory.of(fragment).createSimpleBulletin(R.raw.error, getString(R.string.ErrorOccurred)).show();
                    }
                });
            }
        });
    }

    private static void shareDatabaseFile(Context activity, File file) {
        try {
            Uri uri = FileProvider.getUriForFile(activity, ApplicationLoader.getApplicationId() + ".provider", file);
            Intent intent = new Intent(Intent.ACTION_SEND)
                    .setType("application/octet-stream")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(Intent.createChooser(intent, null));
        } catch (Exception e) {
            FileLog.e(e);
        }
    }

    public static void importAyuDatabase(BaseFragment fragment, File importFile) {
        if (fragment == null || fragment.getParentActivity() == null) {
            return;
        }
        ensureCreated();
        AlertDialog progressDialog = new AlertDialog(fragment.getParentActivity(), AlertDialog.ALERT_TYPE_SPINNER, fragment.getResourceProvider());
        progressDialog.setCanCancel(false);
        progressDialog.show();
        Utilities.globalQueue.postRunnable(() -> {
            try {
                importDatabase(importFile);
                AndroidUtilities.runOnUIThread(() -> {
                    try {
                        progressDialog.dismiss();
                    } catch (Exception ignored) {
                    }
                    restartApplication(ApplicationLoader.applicationContext);
                });
            } catch (Exception e) {
                FileLog.e(e);
                if (importFile != null && (importFile.getName().startsWith("import_preview_") || importFile.getName().startsWith("ayu_import_"))) {
                    importFile.delete();
                }
                AndroidUtilities.runOnUIThread(() -> {
                    try {
                        progressDialog.dismiss();
                    } catch (Exception ignored) {
                    }
                    if (fragment.getParentActivity() != null) {
                        BulletinFactory.of(fragment).createSimpleBulletin(R.raw.error, getString(R.string.ErrorOccurred)).show();
                    }
                });
            }
        });
    }

    private static void restartApplication(Context context) {
        if (context == null) {
            return;
        }
        Intent launchIntent = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        Intent restartIntent;
        if (launchIntent != null && launchIntent.getComponent() != null) {
            restartIntent = Intent.makeRestartActivityTask(launchIntent.getComponent());
            restartIntent.setPackage(context.getPackageName());
        } else {
            restartIntent = new Intent(context, LaunchActivity.class);
            restartIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        }
        context.startActivity(restartIntent);
        Runtime.getRuntime().exit(0);
    }

    private static synchronized void importDatabase(File sourceFile) throws Exception {
        if (sourceFile == null || !sourceFile.isFile()) {
            throw new IOException("Ayu database import file does not exist");
        }
        validateSqliteHeader(sourceFile);

        Context context = ApplicationLoader.applicationContext;
        File importFile = context.getDatabasePath(IMPORT_DATABASE);
        File databaseFile = context.getDatabasePath(AyuConstants.AYU_DATABASE);

        context.deleteDatabase(IMPORT_DATABASE);

        try {
            if (!AndroidUtilities.copyFile(sourceFile, importFile)) {
                throw new IOException("Failed to stage Ayu database");
            }
            validateImportDatabase(importFile);

            AyuDatabase importDatabase = createDatabase(IMPORT_DATABASE);
            try {
                SupportSQLiteDatabase imported = importDatabase.getOpenHelper().getWritableDatabase();
                try (Cursor cursor = imported.query("PRAGMA wal_checkpoint(FULL)")) {
                    if (!cursor.moveToFirst() || cursor.getInt(0) != 0) {
                        throw new IOException("Ayu database checkpoint is busy");
                    }
                }
            } finally {
                importDatabase.close();
            }

            checkpointDatabase();
            if (database != null) {
                try {
                    database.close();
                } finally {
                    clearReferences();
                }
            }
            deleteSidecars(databaseFile);
            File parentDir = databaseFile.getParentFile();
            if (parentDir != null && !parentDir.exists()) {
                parentDir.mkdirs();
            }
            Os.rename(importFile.getAbsolutePath(), databaseFile.getAbsolutePath());
        } catch (Exception e) {
            if (database == null) {
                try {
                    create();
                    if (database != null) {
                        database.getOpenHelper().getWritableDatabase();
                    }
                    AyuMessagesController.getInstance().refreshDaos();
                } catch (Exception restoreError) {
                    e.addSuppressed(restoreError);
                }
            }
            throw e;
        } finally {
            context.deleteDatabase(IMPORT_DATABASE);
        }
    }

    private static void validateSqliteHeader(File sourceFile) throws IOException {
        if (sourceFile.length() < 100) {
            throw new IOException("Ayu database import file is too small");
        }
        byte[] header = new byte[SQLITE_HEADER.length];
        try (FileInputStream fis = new FileInputStream(sourceFile)) {
            int offset = 0;
            while (offset < header.length) {
                int read = fis.read(header, offset, header.length - offset);
                if (read < 0) {
                    break;
                }
                offset += read;
            }
            if (offset != header.length || !Arrays.equals(header, SQLITE_HEADER)) {
                throw new IOException("Invalid SQLite database header");
            }
        }
    }

    private static void validateImportDatabase(File importFile) throws IOException {
        try (SQLiteDatabase imported = SQLiteDatabase.openDatabase(importFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY)) {
            if (!imported.isDatabaseIntegrityOk()) {
                throw new IOException("Ayu database integrity check failed");
            }
            int version = imported.getVersion();
            if (version < AyuDatabase.MIN_SUPPORTED_VERSION || version > AyuDatabase.VERSION) {
                throw new IOException("Unsupported Ayu database version: " + version);
            }
            HashSet<String> tables = new HashSet<>();
            try (Cursor cursor = imported.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null)) {
                while (cursor.moveToNext()) {
                    String name = cursor.getString(0);
                    if (name != null) {
                        tables.add(name.toLowerCase(Locale.ROOT));
                    }
                }
            }
            if (!tables.contains("deletedmessage")
                    || !tables.contains("editedmessage")
                    || !tables.contains("deletedmessagereaction")) {
                throw new IOException("Ayu database missing required tables");
            }
            if (version >= 26 && !tables.contains("lastseenentity")) {
                throw new IOException("Ayu database v26+ missing LastSeenEntity table");
            }
            if (version >= 27 && (!tables.contains("spymessageread")
                    || !tables.contains("spymessagecontentsread")
                    || !tables.contains("deleteddialog"))) {
                throw new IOException("Ayu database v27 missing spy/dialog tables");
            }
        }
    }

    private static void deleteSidecars(File databaseFile) throws IOException {
        String[] suffixes = {"-journal", "-shm", "-wal"};
        for (String suffix : suffixes) {
            File sidecar = new File(databaseFile.getAbsolutePath() + suffix);
            if (sidecar.exists() && !sidecar.delete()) {
                throw new IOException("Failed to delete Ayu database sidecar");
            }
        }
    }

    public static synchronized void checkpointDatabase() throws IOException {
        if (database == null) {
            return;
        }
        try (Cursor cursor = database.getOpenHelper().getWritableDatabase().query("PRAGMA wal_checkpoint(FULL)")) {
            if (!cursor.moveToFirst() || cursor.getInt(0) != 0) {
                throw new IOException("Ayu database checkpoint is busy");
            }
        }
    }

    public static long getDatabaseSize() {
        long size = 0;
        try {
            File dbFile = ApplicationLoader.applicationContext.getDatabasePath(AyuConstants.AYU_DATABASE);
            File shmCacheFile = new File(dbFile.getAbsolutePath() + "-shm");
            File walCacheFile = new File(dbFile.getAbsolutePath() + "-wal");
            if (dbFile.exists()) {
                size = dbFile.length();
            }
            if (shmCacheFile.exists()) {
                size += shmCacheFile.length();
            }
            if (walCacheFile.exists()) {
                size += walCacheFile.length();
            }
        } catch (Exception e) {
            FileLog.e(e);
        }
        return size;
    }

    public static long getAttachmentsDirSize() {
        long size = 0;
        try {
            if (AyuMessagesController.attachmentsPath.exists()) {
                size = AyuUtils.getDirectorySize(AyuMessagesController.attachmentsPath);
            }
        } catch (Exception e) {
            FileLog.e(e);
        }
        return size;
    }

    public static void loadSizes(Runnable onLoaded) {
        Utilities.globalQueue.postRunnable(() -> {
            dbSize = getDatabaseSize();
            attachmentsSize = getAttachmentsDirSize();
            totalSize = dbSize + attachmentsSize;
            if (onLoaded != null) {
                AndroidUtilities.runOnUIThread(onLoaded, 500);
            }
        });
    }
}
