/*
 * This is the source code of AyuGram for Android.
 *
 * We do not and cannot prevent the use of our code,
 * but be respectful and credit the original author.
 *
 * Copyright @Radolyn, 2026
 *
 * Licensed under the GNU GPL v. 3 or later, with the additional terms
 * in ADDITIONAL_TERMS.md at the root of the repository.
 */

package com.radolyn.ayugram.database;

import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteDatabaseCorruptException;

import androidx.annotation.NonNull;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.sqlite.db.SimpleSQLiteQuery;
import androidx.sqlite.db.SupportSQLiteDatabase;

import com.exteragram.messenger.utils.chats.ChatUtils;
import com.radolyn.ayugram.AyuConfig;
import com.radolyn.ayugram.AyuConstants;
import com.radolyn.ayugram.controllers.AyuMessagesController;
import com.radolyn.ayugram.database.dao.DeletedDialogDao;
import com.radolyn.ayugram.database.dao.DeletedMessageDao;
import com.radolyn.ayugram.database.dao.EditedMessageDao;
import com.radolyn.ayugram.database.dao.RegexFilterDao;
import com.radolyn.ayugram.database.dao.SpyDao;
import com.radolyn.ayugram.database.dao.locked.LockedDeletedDialogDao;
import com.radolyn.ayugram.database.dao.locked.LockedDeletedMessageDao;
import com.radolyn.ayugram.database.dao.locked.LockedEditedMessageDao;
import com.radolyn.ayugram.database.dao.locked.LockedRegexFilterDao;
import com.radolyn.ayugram.database.dao.locked.LockedSpyDao;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import com.radolyn.ayugram.utils.AyuLog;
import org.telegram.ui.LaunchActivity;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.locks.Lock;
import java.util.function.Supplier;

public class AyuData {
    private static volatile AyuDatabase database;
    private static volatile SupportSQLiteDatabase openedDatabase;
    private static int generation;
    private static final EditedMessageDao editedMessageDao;
    private static final DeletedMessageDao deletedMessageDao;
    private static final DeletedDialogDao deletedDialogDao;
    private static final RegexFilterDao regexFilterDao;
    private static final SpyDao spyDao;

    static {
        editedMessageDao = new LockedEditedMessageDao(() -> getDatabase().editedMessageDao());
        deletedMessageDao = new LockedDeletedMessageDao(() -> getDatabase().deletedMessageDao());
        deletedDialogDao = new LockedDeletedDialogDao(() -> getDatabase().deletedDialogDao());
        regexFilterDao = new LockedRegexFilterDao(() -> getDatabase().regexFilterDao());
        spyDao = new LockedSpyDao(() -> getDatabase().spyDao());

        create();
        ChatUtils.utilsQueue.postRunnable(() -> {
            tidyUpDB();
            tidyUpAttachments();
        });
    }

    private static void create() {
        if (database != null) {
            return;
        }

        File legacyBackup = extractIncompatibleLegacyDatabaseIfNeeded();

        generation++;
        openedDatabase = null;
        database = Room.databaseBuilder(ApplicationLoader.applicationContext, AyuDatabase.class, AyuConstants.AYU_DATABASE)
                .addMigrations(AyuMigrations.ALL)
                .allowMainThreadQueries()
                .fallbackToDestructiveMigration()
                .addCallback(new RoomDatabase.Callback() {
                    @Override
                    public void onOpen(@NonNull SupportSQLiteDatabase db) {
                        openedDatabase = db;
                    }
                })
                .build();

        if (legacyBackup != null) {
            try {
                importLegacyNotRustedData(database.getOpenHelper().getWritableDatabase(), legacyBackup);
            } catch (Exception e) {
                AyuLog.e(e);
            } finally {
                legacyBackup.delete();
            }
        }
    }

    private static File extractIncompatibleLegacyDatabaseIfNeeded() {
        File dbFile = getDatabaseFile();
        if (!dbFile.exists()) {
            return null;
        }

        boolean incompatible = false;
        SQLiteDatabase sqlite = null;
        try {
            sqlite = SQLiteDatabase.openDatabase(dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
            int version = sqlite.getVersion();
            incompatible = version > 0
                    && version < AyuMigrations.CURRENT_VERSION
                    && ((version >= 26 && !hasTable(sqlite, "RegexFilter"))
                    || (version == 27 && hasColumn(sqlite, "DeletedDialog", "folderId")));
        } catch (Exception e) {
            AyuLog.e(e);
            return null;
        } finally {
            if (sqlite != null) {
                sqlite.close();
            }
        }

        if (!incompatible) {
            return null;
        }

        AyuLog.w("AyuData: detected incompatible legacy ayu-data schema, migrating via clean v40 database");

        SQLiteDatabase rw = null;
        try {
            rw = SQLiteDatabase.openDatabase(dbFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE);
            try (var cursor = rw.rawQuery("PRAGMA wal_checkpoint(FULL)", null)) {
                cursor.moveToFirst();
            }
        } catch (Exception e) {
            AyuLog.e(e);
        } finally {
            if (rw != null) {
                rw.close();
            }
        }

        File backupFile = new File(ApplicationLoader.applicationContext.getCacheDir(), "ayu-legacy-backup-" + System.currentTimeMillis() + ".sqlite");
        boolean copied = false;
        try {
            copied = AndroidUtilities.copyFile(dbFile, backupFile);
        } catch (Exception e) {
            AyuLog.e(e);
        }

        deleteDatabaseFiles();

        if (!copied) {
            backupFile.delete();
            return null;
        }
        return backupFile;
    }

    private static boolean hasColumn(SQLiteDatabase sqlite, String table, String column) {
        try (var cursor = sqlite.rawQuery("PRAGMA table_info(`" + table + "`)", null)) {
            int nameIndex = cursor.getColumnIndex("name");
            while (cursor.moveToNext()) {
                if (column.equals(cursor.getString(nameIndex))) {
                    return true;
                }
            }
        } catch (Exception e) {
            AyuLog.e(e);
        }
        return false;
    }

    private static boolean hasTable(SupportSQLiteDatabase db, String schema, String table) {
        try (var cursor = db.query("SELECT 1 FROM " + schema + ".sqlite_master WHERE type = 'table' AND name = ?", new Object[]{table})) {
            return cursor.moveToFirst();
        }
    }

    private static List<String> getTableColumns(SupportSQLiteDatabase db, String schema, String table) {
        List<String> columns = new ArrayList<>();
        try (var cursor = db.query("PRAGMA " + schema + ".table_info(`" + table + "`)")) {
            int nameIndex = cursor.getColumnIndex("name");
            while (cursor.moveToNext()) {
                columns.add(cursor.getString(nameIndex));
            }
        }
        return columns;
    }

    private static String joinQuotedColumns(List<String> columns) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < columns.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append('`').append(columns.get(i)).append('`');
        }
        return sb.toString();
    }

    private static void copyIntersectingColumns(SupportSQLiteDatabase db, String table, String excludeColumn, String whereClause) {
        if (!hasTable(db, "legacy", table)) {
            return;
        }
        Set<String> legacyCols = new HashSet<>(getTableColumns(db, "legacy", table));
        List<String> common = new ArrayList<>();
        for (String col : getTableColumns(db, "main", table)) {
            if (col.equals(excludeColumn)) {
                continue;
            }
            if (legacyCols.contains(col)) {
                common.add(col);
            }
        }
        if (common.isEmpty()) {
            return;
        }
        String cols = joinQuotedColumns(common);
        String sql = "INSERT OR IGNORE INTO main.`" + table + "` (" + cols + ") SELECT " + cols + " FROM legacy.`" + table + "`";
        if (whereClause != null && !whereClause.isEmpty()) {
            sql += " " + whereClause;
        }
        db.execSQL(sql);
    }

    private static void importLegacyNotRustedData(SupportSQLiteDatabase db, File legacyBackup) {
        boolean attached = false;
        try {
            db.execSQL("ATTACH DATABASE " + DatabaseUtils.sqlEscapeString(legacyBackup.getAbsolutePath()) + " AS legacy");
            attached = true;

            db.beginTransaction();
            try {
                copyIntersectingColumns(db, "DeletedMessage", null, null);
                copyIntersectingColumns(db, "EditedMessage", null, null);
                copyIntersectingColumns(
                        db,
                        "DeletedMessageReaction",
                        "fakeReactionId",
                        "WHERE `deletedMessageId` IN (SELECT `fakeId` FROM main.`DeletedMessage`)"
                );

                if (hasTable(db, "legacy", "DeletedDialog")) {
                    Set<String> dialogCols = new HashSet<>(getTableColumns(db, "legacy", "DeletedDialog"));
                    if (dialogCols.contains("userId")
                            && dialogCols.contains("dialogId")
                            && dialogCols.contains("folderId")
                            && dialogCols.contains("topMessage")
                            && dialogCols.contains("lastMessageDate")
                            && dialogCols.contains("entityCreateDate")) {
                        db.execSQL("INSERT OR IGNORE INTO main.`DeletedDialog` (`userId`, `dialogId`, `peerId`, `folderId`, `topMessage`, `lastMessageDate`, `flags`, `entityCreateDate`) "
                                + "SELECT `userId`, `dialogId`, `dialogId`, `folderId`, `topMessage`, `lastMessageDate`, 0, `entityCreateDate` FROM legacy.`DeletedDialog`");
                    }
                }

                copyIntersectingColumns(db, "SpyMessageRead", "fakeId", null);
                copyIntersectingColumns(db, "SpyMessageContentsRead", "fakeId", null);

                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } catch (Exception e) {
            AyuLog.e(e);
        } finally {
            if (attached) {
                try {
                    db.execSQL("DETACH DATABASE legacy");
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static AyuDatabase getDatabase() {
        return database;
    }

    private static boolean isConnectionClosed() {
        var opened = openedDatabase;
        return opened != null && !opened.isOpen();
    }

    public static <T> T query(Supplier<T> call) {
        var lock = AyuDataLock.LOCK;
        boolean canRecover = lock.getReadHoldCount() == 0 && !lock.isWriteLockedByCurrentThread();
        Lock readLock = lock.readLock();
        int seenGeneration = 0;

        readLock.lock();
        try {
            seenGeneration = generation;
            if (!canRecover || !isConnectionClosed()) {
                return call.get();
            }
        } catch (RuntimeException e) {
            if (!canRecover || e instanceof SQLiteDatabaseCorruptException || !isConnectionClosed()) {
                throw e;
            }
        } finally {
            readLock.unlock();
        }

        recover(seenGeneration);

        readLock.lock();
        try {
            return call.get();
        } finally {
            readLock.unlock();
        }
    }

    private static void recover(int seenGeneration) {
        AyuDataLock.supplyWriteLocked(() -> {
            if (generation != seenGeneration) {
                return null;
            }
            AyuLog.w("AyuData: database connection was closed, recreating");
            closeDatabase();
            create();
            return null;
        });
    }

    private static void closeDatabase() {
        if (database == null) {
            return;
        }
        try {
            if (database.isOpen() && !isConnectionClosed()) {
                checkpointDatabase();
            }
            database.close();
        } catch (Exception e) {
            AyuLog.e(e);
        }
        database = null;
    }

    public static EditedMessageDao getEditedMessageDao() {
        return editedMessageDao;
    }

    public static DeletedMessageDao getDeletedMessageDao() {
        return deletedMessageDao;
    }

    public static DeletedDialogDao getDeletedDialogDao() {
        return deletedDialogDao;
    }

    public static RegexFilterDao getRegexFilterDao() {
        return regexFilterDao;
    }

    public static SpyDao getSpyDao() {
        return spyDao;
    }

    public static long getAyuDatabaseSize() {
        var file = ApplicationLoader.applicationContext.getDatabasePath(AyuConstants.AYU_DATABASE);
        var shm = new File(file.getAbsolutePath() + "-shm");
        var wal = new File(file.getAbsolutePath() + "-wal");

        long size = 0;

        if (file.exists()) {
            size += file.length();
        }
        if (shm.exists()) {
            size += shm.length();
        }
        if (wal.exists()) {
            size += wal.length();
        }

        return size;
    }

    public static void clearMessageDatabase() {
        deletedDialogDao.deleteAll();
        deletedMessageDao.deleteAll();
        editedMessageDao.deleteAll();
        tidyUpDB(true);
    }

    public static void clearRegexFilterDatabase() {
        regexFilterDao.deleteAllFilters();
        regexFilterDao.deleteAllExclusions();
    }

    public static File exportToTemp(AyuDatabaseCompat.Entry target) throws Exception {
        var exportTarget = target != null ? target : AyuDatabaseCompat.CURRENT;

        File tempFile = createRawExportCopy();

        if (!exportTarget.current) {
            var sqlite = SQLiteDatabase.openDatabase(tempFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE);
            try {
                applyLowMemoryPragmas(sqlite);
                AyuMigrations.downgradeExportCopy(sqlite, exportTarget.dbVersion);
                sqlite.execSQL("UPDATE room_master_table SET identity_hash = ? WHERE id = 42", new Object[]{exportTarget.identityHash});
                sqlite.execSQL("VACUUM");
            } finally {
                sqlite.close();
            }
        }

        return tempFile;
    }

    private static void applyLowMemoryPragmas(SQLiteDatabase db) {
        try {
            try (var cursor = db.rawQuery("PRAGMA mmap_size=0", null)) {
                cursor.moveToFirst();
            }
            db.execSQL("PRAGMA cache_size=-2000");
            db.execSQL("PRAGMA temp_store=FILE");
        } catch (Exception e) {
            AyuLog.e(e);
        }
    }

    private static File createRawExportCopy() throws Exception {
        return AyuDataLock.callWriteLocked(() -> {
            if (database == null || isConnectionClosed()) {
                closeDatabase();
                create();
            }

            var tempFile = new File(ApplicationLoader.applicationContext.getCacheDir(), "ayu-export-" + System.currentTimeMillis() + ".sqlite");
            if (tempFile.exists()) {
                tempFile.delete();
            }

            checkpointDatabase();

            SQLiteDatabase live = null;
            try {
                live = SQLiteDatabase.openDatabase(getDatabaseFile().getAbsolutePath(), null, SQLiteDatabase.OPEN_READWRITE);
                applyLowMemoryPragmas(live);
                live.execSQL("VACUUM INTO ?", new Object[]{tempFile.getAbsolutePath()});
                return tempFile;
            } catch (Exception e) {
                AyuLog.e(e);
                if (tempFile.exists()) {
                    tempFile.delete();
                }
            } finally {
                if (live != null) {
                    live.close();
                }
            }

            closeDatabase();

            boolean copied = false;
            try {
                var srcFile = getDatabaseFile();
                if (srcFile.exists()) {
                    copied = AndroidUtilities.copyFile(srcFile, tempFile);
                }
            } finally {
                create();
            }

            if (!copied) {
                tempFile.delete();
                throw new Exception("Failed to copy database for export");
            }
            return tempFile;
        });
    }

    public static boolean replaceFromFile(File src) {
        if (src == null || !src.exists() || !isImportable(src)) {
            return false;
        }

        return AyuDataLock.supplyWriteLocked(() -> {
            var outFile = ApplicationLoader.applicationContext.getDatabasePath(AyuConstants.AYU_DATABASE);
            var backupFile = new File(ApplicationLoader.applicationContext.getCacheDir(), "ayu-database-backup-" + System.currentTimeMillis() + ".sqlite");

            try {
                closeDatabase();

                if (outFile.exists() && !AndroidUtilities.copyFile(outFile, backupFile)) {
                    create();
                    return false;
                }

                deleteDatabaseFiles();

                if (requiresMergedReplace(src)) {
                    create();
                    database.getOpenHelper().getWritableDatabase();
                    AyuDatabaseMerger.mergeReplacing(src);
                } else {
                    if (!AndroidUtilities.copyFile(src, outFile)) {
                        restoreBackup(backupFile, outFile);
                        create();
                        return false;
                    }

                    create();
                }

                database.getOpenHelper().getWritableDatabase();
                return true;
            } catch (Exception ex) {
                AyuLog.e(ex);
                restoreBackup(backupFile, outFile);

                try {
                    create();
                } catch (Exception recreateEx) {
                    AyuLog.e(recreateEx);
                }

                return false;
            } finally {
                backupFile.delete();
            }
        });
    }

    private static boolean isImportable(File src) {
        SQLiteDatabase sqlite = null;
        try {
            sqlite = SQLiteDatabase.openDatabase(src.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY, dbObj -> {
            });
            try (var cursor = sqlite.rawQuery("PRAGMA quick_check", null)) {
                if (!cursor.moveToFirst() || !"ok".equalsIgnoreCase(cursor.getString(0))) {
                    return false;
                }
            }

            int version = sqlite.getVersion();
            if (version > AyuMigrations.CURRENT_VERSION) {
                return hasTable(sqlite, "DeletedMessage") || hasTable(sqlite, "EditedMessage");
            }
            if (version == AyuMigrations.CURRENT_VERSION) {
                try (var cursor = sqlite.rawQuery("SELECT identity_hash FROM room_master_table WHERE id = 42", null)) {
                    return cursor.moveToFirst() && AyuDatabaseCompat.CURRENT.identityHash.equals(cursor.getString(0));
                }
            }

            int reached = version;
            while (reached < AyuMigrations.CURRENT_VERSION) {
                int next = reached;
                for (var migration : AyuMigrations.ALL) {
                    if (migration.startVersion == reached && migration.endVersion <= AyuMigrations.CURRENT_VERSION) {
                        next = Math.max(next, migration.endVersion);
                    }
                }
                if (next == reached) {
                    return false;
                }
                reached = next;
            }
            return true;
        } catch (Exception e) {
            AyuLog.e(e);
            return false;
        } finally {
            if (sqlite != null) {
                sqlite.close();
            }
        }
    }

    private static boolean requiresMergedReplace(File src) {
        int version = getDatabaseVersion(src);
        return hasImportableMessageTables(src) && version > AyuMigrations.CURRENT_VERSION;
    }

    private static int getDatabaseVersion(File file) {
        SQLiteDatabase sqlite = null;
        try {
            sqlite = SQLiteDatabase.openDatabase(file.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
            return sqlite.getVersion();
        } catch (Exception e) {
            AyuLog.e(e);
            return 0;
        } finally {
            if (sqlite != null) {
                sqlite.close();
            }
        }
    }

    private static boolean hasImportableMessageTables(File file) {
        SQLiteDatabase sqlite = null;
        try {
            sqlite = SQLiteDatabase.openDatabase(file.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
            return hasTable(sqlite, "DeletedMessage") || hasTable(sqlite, "EditedMessage");
        } catch (Exception e) {
            AyuLog.e(e);
            return false;
        } finally {
            if (sqlite != null) {
                sqlite.close();
            }
        }
    }

    private static boolean hasTable(SQLiteDatabase sqlite, String table) {
        try (var cursor = sqlite.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", new String[]{table})) {
            return cursor.moveToFirst();
        }
    }

    private static void deleteDatabaseFiles() {
        var file = ApplicationLoader.applicationContext.getDatabasePath(AyuConstants.AYU_DATABASE);
        var shm = new File(file.getAbsolutePath() + "-shm");
        var wal = new File(file.getAbsolutePath() + "-wal");

        ApplicationLoader.applicationContext.deleteDatabase(AyuConstants.AYU_DATABASE);

        if (file.exists()) {
            file.delete();
        }
        if (shm.exists()) {
            shm.delete();
        }
        if (wal.exists()) {
            wal.delete();
        }
    }

    private static void restoreBackup(File backupFile, File outFile) {
        closeDatabase();

        deleteDatabaseFiles();

        if (backupFile.exists()) {
            try {
                AndroidUtilities.copyFile(backupFile, outFile);
            } catch (Exception ex) {
                AyuLog.e(ex);
            }
        }
    }

    private static void checkpointDatabase() {
        try (var cursor = database.query(new SimpleSQLiteQuery("PRAGMA wal_checkpoint(FULL)"))) {
            cursor.moveToFirst();
        } catch (Exception e) {
            AyuLog.e(e);
        }
    }

    static File getDatabaseFile() {
        return ApplicationLoader.applicationContext.getDatabasePath(AyuConstants.AYU_DATABASE);
    }

    static <T> T withClosedDatabase(Callable<T> callable) throws Exception {
        return AyuDataLock.callWriteLocked(() -> {
            closeDatabase();

            try {
                return callable.call();
            } finally {
                create();
            }
        });
    }

    public static void tidyUpDB() {
        tidyUpDB(false);
    }

    private static Runnable nextTidyUpDBRunnable;

    public static void tidyUpDB(boolean force) {
        if (nextTidyUpDBRunnable != null) {
            ChatUtils.utilsQueue.cancelRunnable(nextTidyUpDBRunnable);
        }
        nextTidyUpDBRunnable = () -> tidyUpDB(false);
        ChatUtils.utilsQueue.postRunnable(nextTidyUpDBRunnable, 60 * 60 * 1000);

        if (!LaunchActivity.isActive) {
            return;
        }

        long currentTimeSeconds = System.currentTimeMillis() / 1000;
        long lastTidyupTime = AyuConfig.getPreferences().getInt("last_db_tidyup", 0);
        long oneDayInSeconds = 24 * 60 * 60;

        if (!force && (currentTimeSeconds - lastTidyupTime) < oneDayInSeconds) {
            return;
        }

        AyuConfig.getPreferences().edit().putInt("last_db_tidyup", (int) (System.currentTimeMillis() / 1000)).apply();

        try {
            getSpyDao().deleteOldReads();
            getSpyDao().deleteOldContentsRead();
            getSpyDao().deleteOldLastSeen();
            getSpyDao().vacuum(new SimpleSQLiteQuery("VACUUM"));
        } catch (Exception e) {
            AyuLog.e(e);
        }
    }

    private static Runnable nextTidyUpAttachmentsRunnable;

    public static void tidyUpAttachments() {
        if (nextTidyUpAttachmentsRunnable != null) {
            ChatUtils.utilsQueue.cancelRunnable(nextTidyUpAttachmentsRunnable);
        }
        nextTidyUpAttachmentsRunnable = () -> tidyUpAttachments();
        ChatUtils.utilsQueue.postRunnable(nextTidyUpAttachmentsRunnable, 60 * 60 * 1000);

        if (!LaunchActivity.isActive) {
            return;
        }

        long currentTimeSeconds = System.currentTimeMillis() / 1000;
        long lastTidyupTime = AyuConfig.getPreferences().getInt("last_attachments_tidyup", 0);
        long oneDayInSeconds = 24 * 60 * 60;

        if ((currentTimeSeconds - lastTidyupTime) < oneDayInSeconds) {
            return;
        }

        AyuConfig.getPreferences().edit().putInt("last_attachments_tidyup", (int) (System.currentTimeMillis() / 1000)).apply();

        if (AyuConfig.getSaveMediaMaxCacheSize() == Integer.MAX_VALUE) {
            return;
        }

        AyuMessagesController.onAttachmentsCleanUp();
    }
}
