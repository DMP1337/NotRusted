#[cfg(not(test))]
mod jni_impl {
    use core::ffi::{c_char, c_int, c_void};
    use jni::objects::{JByteArray, JObject, JString};
    use jni::sys::{jdouble, jint, jlong, jstring};
    use jni::JNIEnv;
    use std::ffi::{CStr, CString};
    use std::sync::Mutex;

    const SQLITE_OK: c_int = 0;
    const SQLITE_BUSY: c_int = 5;
    const SQLITE_ROW: c_int = 100;
    const SQLITE_DONE: c_int = 101;
    const SQLITE_NULL: c_int = 5;
    const SQLITE_DBCONFIG_FP_DIGITS: c_int = 1023;
    const SQLITE_STATIC: isize = 0;
    const SQLITE_TRANSIENT: isize = -1;

    static BUILD_PAIR: Mutex<(usize, usize)> = Mutex::new((0, 0));

    #[repr(C)]
    struct Sqlite3 {
        _private: [u8; 0],
    }

    #[repr(C)]
    struct Sqlite3Stmt {
        _private: [u8; 0],
    }

    #[repr(C)]
    struct Sqlite3Mutex {
        _private: [u8; 0],
    }

    extern "C" {
        static mut sqlite3_temp_directory: *mut c_char;
        fn sqlite3_free(ptr: *mut c_void);
        fn sqlite3_mprintf(fmt: *const c_char, ...) -> *mut c_char;
        fn sqlite3_errmsg(db: *mut Sqlite3) -> *const c_char;
        fn sqlite3_db_handle(stmt: *mut Sqlite3Stmt) -> *mut Sqlite3;
        fn sqlite3_extended_errcode(db: *mut Sqlite3) -> c_int;
        fn sqlite3_interrupt(db: *mut Sqlite3);
        fn sqlite3_sleep(ms: c_int) -> c_int;
        fn sqlite3_db_mutex(db: *mut Sqlite3) -> *mut Sqlite3Mutex;
        fn sqlite3_mutex_try(mutex: *mut Sqlite3Mutex) -> c_int;
        fn sqlite3_mutex_leave(mutex: *mut Sqlite3Mutex);
        fn sqlite3_txn_state(db: *mut Sqlite3, z_schema: *const c_char) -> c_int;
        fn sqlite3_busy_handler(
            db: *mut Sqlite3,
            cb: Option<unsafe extern "C" fn(*mut c_void, c_int) -> c_int>,
            arg: *mut c_void,
        ) -> c_int;
        fn sqlite3_db_config(db: *mut Sqlite3, op: c_int, ...) -> c_int;

        fn sqlite3_step(stmt: *mut Sqlite3Stmt) -> c_int;
        fn sqlite3_prepare_v2(
            db: *mut Sqlite3,
            z_sql: *const c_char,
            n_byte: c_int,
            pp_stmt: *mut *mut Sqlite3Stmt,
            pz_tail: *mut *const c_char,
        ) -> c_int;
        fn sqlite3_reset(stmt: *mut Sqlite3Stmt) -> c_int;
        fn sqlite3_finalize(stmt: *mut Sqlite3Stmt) -> c_int;
        fn sqlite3_bind_blob(
            stmt: *mut Sqlite3Stmt,
            idx: c_int,
            val: *const c_void,
            n: c_int,
            dtor: isize,
        ) -> c_int;
        fn sqlite3_bind_text(
            stmt: *mut Sqlite3Stmt,
            idx: c_int,
            val: *const c_char,
            n: c_int,
            dtor: isize,
        ) -> c_int;
        fn sqlite3_bind_int(stmt: *mut Sqlite3Stmt, idx: c_int, val: c_int) -> c_int;
        fn sqlite3_bind_int64(stmt: *mut Sqlite3Stmt, idx: c_int, val: i64) -> c_int;
        fn sqlite3_bind_double(stmt: *mut Sqlite3Stmt, idx: c_int, val: f64) -> c_int;
        fn sqlite3_bind_null(stmt: *mut Sqlite3Stmt, idx: c_int) -> c_int;

        fn sqlite3_close(db: *mut Sqlite3) -> c_int;
        fn sqlite3_exec(
            db: *mut Sqlite3,
            sql: *const c_char,
            cb: *const c_void,
            arg: *mut c_void,
            errmsg: *mut *mut c_char,
        ) -> c_int;
        fn sqlite3_open(filename: *const c_char, pp_db: *mut *mut Sqlite3) -> c_int;

        fn sqlite3_column_count(stmt: *mut Sqlite3Stmt) -> c_int;
        fn sqlite3_column_type(stmt: *mut Sqlite3Stmt, col: c_int) -> c_int;
        fn sqlite3_column_int(stmt: *mut Sqlite3Stmt, col: c_int) -> c_int;
        fn sqlite3_column_int64(stmt: *mut Sqlite3Stmt, col: c_int) -> i64;
        fn sqlite3_column_double(stmt: *mut Sqlite3Stmt, col: c_int) -> f64;
        fn sqlite3_column_text(stmt: *mut Sqlite3Stmt, col: c_int) -> *const u8;
        fn sqlite3_column_blob(stmt: *mut Sqlite3Stmt, col: c_int) -> *const c_void;
        fn sqlite3_column_bytes(stmt: *mut Sqlite3Stmt, col: c_int) -> c_int;

        fn notrusted_get_free_native_buffer(length: u32, out_bytes: *mut *mut u8) -> *mut c_void;
    }

    unsafe fn throw_sqlite3_exception(env: &mut JNIEnv, handle: *mut Sqlite3) {
        let msg_ptr = if handle.is_null() {
            core::ptr::null()
        } else {
            sqlite3_errmsg(handle)
        };
        let msg = if msg_ptr.is_null() {
            "SQLite error".to_string()
        } else {
            CStr::from_ptr(msg_ptr).to_string_lossy().into_owned()
        };
        let _ = env.throw_new("org/telegram/SQLite/SQLiteException", msg);
    }

    unsafe fn interrupt_build_for(db: *mut Sqlite3) -> bool {
        let Ok(pair) = BUILD_PAIR.lock() else {
            return false;
        };
        if pair.1 != 0 && pair.0 == db as usize {
            sqlite3_interrupt(pair.1 as *mut Sqlite3);
            return true;
        }
        false
    }

    unsafe extern "C" fn interrupt_other_on_busy(other: *mut c_void, count: c_int) -> c_int {
        if !other.is_null() {
            sqlite3_interrupt(other as *mut Sqlite3);
        }
        if count >= 4000 {
            return 0;
        }
        sqlite3_sleep(5);
        1
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_step(
        mut env: JNIEnv,
        _obj: JObject,
        statement_handle: jlong,
    ) -> jint {
        let handle = statement_handle as usize as *mut Sqlite3Stmt;
        let mut errcode = sqlite3_step(handle);
        if errcode == SQLITE_BUSY {
            let db = sqlite3_db_handle(handle);
            let mut i = 0;
            while i < 2000
                && errcode == SQLITE_BUSY
                && sqlite3_extended_errcode(db) == SQLITE_BUSY
                && interrupt_build_for(db)
            {
                sqlite3_sleep(5);
                errcode = sqlite3_step(handle);
                i += 1;
            }
        }
        if errcode == SQLITE_ROW {
            return 0;
        } else if errcode == SQLITE_DONE {
            return 1;
        } else if errcode == SQLITE_BUSY {
            return -1;
        }
        throw_sqlite3_exception(&mut env, sqlite3_db_handle(handle));
        0
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_prepare(
        mut env: JNIEnv,
        _obj: JObject,
        sqlite_handle: jlong,
        sql: JString,
    ) -> jlong {
        let handle = sqlite_handle as usize as *mut Sqlite3;
        let Ok(sql_j) = env.get_string(&sql) else {
            return 0;
        };
        let sql_str: String = sql_j.into();
        let Ok(c_sql) = CString::new(sql_str) else {
            return 0;
        };
        let mut stmt_handle: *mut Sqlite3Stmt = core::ptr::null_mut();
        let errcode = sqlite3_prepare_v2(handle, c_sql.as_ptr(), -1, &mut stmt_handle, core::ptr::null_mut());
        if errcode != SQLITE_OK {
            throw_sqlite3_exception(&mut env, handle);
        }
        stmt_handle as usize as jlong
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_reset(
        mut env: JNIEnv,
        _obj: JObject,
        statement_handle: jlong,
    ) {
        let handle = statement_handle as usize as *mut Sqlite3Stmt;
        let errcode = sqlite3_reset(handle);
        if errcode != SQLITE_OK {
            throw_sqlite3_exception(&mut env, sqlite3_db_handle(handle));
        }
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_finalize(
        _env: JNIEnv,
        _obj: JObject,
        statement_handle: jlong,
    ) {
        sqlite3_finalize(statement_handle as usize as *mut Sqlite3Stmt);
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_bindByteBuffer(
        mut env: JNIEnv,
        _obj: JObject,
        statement_handle: jlong,
        index: jint,
        value: JObject,
        length: jint,
    ) {
        let handle = statement_handle as usize as *mut Sqlite3Stmt;
        let buf = env
            .get_direct_buffer_address((&value).into())
            .unwrap_or(core::ptr::null_mut());
        let errcode = sqlite3_bind_blob(handle, index, buf as *const c_void, length, SQLITE_STATIC);
        if errcode != SQLITE_OK {
            throw_sqlite3_exception(&mut env, sqlite3_db_handle(handle));
        }
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_bindString(
        mut env: JNIEnv,
        _obj: JObject,
        statement_handle: jlong,
        index: jint,
        value: JString,
    ) {
        let handle = statement_handle as usize as *mut Sqlite3Stmt;
        let Ok(val_j) = env.get_string(&value) else {
            return;
        };
        let val_str: String = val_j.into();
        let Ok(c_val) = CString::new(val_str) else {
            return;
        };
        let errcode = sqlite3_bind_text(handle, index, c_val.as_ptr(), -1, SQLITE_TRANSIENT);
        if errcode != SQLITE_OK {
            throw_sqlite3_exception(&mut env, sqlite3_db_handle(handle));
        }
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_bindInt(
        mut env: JNIEnv,
        _obj: JObject,
        statement_handle: jlong,
        index: jint,
        value: jint,
    ) {
        let handle = statement_handle as usize as *mut Sqlite3Stmt;
        let errcode = sqlite3_bind_int(handle, index, value);
        if errcode != SQLITE_OK {
            throw_sqlite3_exception(&mut env, sqlite3_db_handle(handle));
        }
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_bindLong(
        mut env: JNIEnv,
        _obj: JObject,
        statement_handle: jlong,
        index: jint,
        value: jlong,
    ) {
        let handle = statement_handle as usize as *mut Sqlite3Stmt;
        let errcode = sqlite3_bind_int64(handle, index, value);
        if errcode != SQLITE_OK {
            throw_sqlite3_exception(&mut env, sqlite3_db_handle(handle));
        }
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_bindDouble(
        mut env: JNIEnv,
        _obj: JObject,
        statement_handle: jlong,
        index: jint,
        value: jdouble,
    ) {
        let handle = statement_handle as usize as *mut Sqlite3Stmt;
        let errcode = sqlite3_bind_double(handle, index, value);
        if errcode != SQLITE_OK {
            throw_sqlite3_exception(&mut env, sqlite3_db_handle(handle));
        }
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLitePreparedStatement_bindNull(
        mut env: JNIEnv,
        _obj: JObject,
        statement_handle: jlong,
        index: jint,
    ) {
        let handle = statement_handle as usize as *mut Sqlite3Stmt;
        let errcode = sqlite3_bind_null(handle, index);
        if errcode != SQLITE_OK {
            throw_sqlite3_exception(&mut env, sqlite3_db_handle(handle));
        }
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLiteDatabase_closedb(
        mut env: JNIEnv,
        _obj: JObject,
        sqlite_handle: jlong,
    ) {
        let handle = sqlite_handle as usize as *mut Sqlite3;
        let err = sqlite3_close(handle);
        if err != SQLITE_OK {
            throw_sqlite3_exception(&mut env, handle);
        }
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLiteDatabase_beginTransaction(
        _env: JNIEnv,
        _obj: JObject,
        sqlite_handle: jlong,
    ) {
        let handle = sqlite_handle as usize as *mut Sqlite3;
        sqlite3_exec(
            handle,
            b"BEGIN\0".as_ptr() as *const c_char,
            core::ptr::null(),
            core::ptr::null_mut(),
            core::ptr::null_mut(),
        );
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLiteDatabase_commitTransaction(
        _env: JNIEnv,
        _obj: JObject,
        sqlite_handle: jlong,
    ) {
        let handle = sqlite_handle as usize as *mut Sqlite3;
        sqlite3_exec(
            handle,
            b"COMMIT\0".as_ptr() as *const c_char,
            core::ptr::null(),
            core::ptr::null_mut(),
            core::ptr::null_mut(),
        );
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLiteDatabase_interrupt(
        _env: JNIEnv,
        _obj: JObject,
        sqlite_handle: jlong,
    ) {
        let handle = sqlite_handle as usize as *mut Sqlite3;
        if !handle.is_null() {
            sqlite3_interrupt(handle);
        }
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLiteDatabase_tryTransactionState(
        _env: JNIEnv,
        _obj: JObject,
        sqlite_handle: jlong,
    ) -> jint {
        let handle = sqlite_handle as usize as *mut Sqlite3;
        if handle.is_null() {
            return -1;
        }
        let mutex = sqlite3_db_mutex(handle);
        if sqlite3_mutex_try(mutex) != SQLITE_OK {
            return -1;
        }
        let state = sqlite3_txn_state(handle, core::ptr::null());
        sqlite3_mutex_leave(mutex);
        state
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLiteDatabase_setInterruptOnBusy(
        _env: JNIEnv,
        _obj: JObject,
        sqlite_handle: jlong,
        other_handle: jlong,
    ) {
        let handle = sqlite_handle as usize as *mut Sqlite3;
        if let Ok(mut pair) = BUILD_PAIR.lock() {
            *pair = if other_handle != 0 {
                (handle as usize, other_handle as usize)
            } else {
                (0, 0)
            };
        }
        if other_handle != 0 {
            sqlite3_busy_handler(
                handle,
                Some(interrupt_other_on_busy),
                other_handle as usize as *mut c_void,
            );
        } else {
            sqlite3_busy_handler(handle, None, core::ptr::null_mut());
        }
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLiteDatabase_opendb(
        mut env: JNIEnv,
        _obj: JObject,
        file_name: JString,
        temp_dir: JString,
    ) -> jlong {
        let Ok(fn_j) = env.get_string(&file_name) else {
            return 0;
        };
        let Ok(td_j) = env.get_string(&temp_dir) else {
            return 0;
        };
        let Ok(c_fn) = CString::new(String::from(fn_j)) else {
            return 0;
        };
        let Ok(c_td) = CString::new(String::from(td_j)) else {
            return 0;
        };

        if !sqlite3_temp_directory.is_null() {
            let existing = CStr::from_ptr(sqlite3_temp_directory);
            if existing.to_bytes() != c_td.as_bytes() {
                sqlite3_free(sqlite3_temp_directory as *mut c_void);
                sqlite3_temp_directory = core::ptr::null_mut();
            }
        }
        if sqlite3_temp_directory.is_null() {
            sqlite3_temp_directory = sqlite3_mprintf(b"%s\0".as_ptr() as *const c_char, c_td.as_ptr());
        }

        let mut handle: *mut Sqlite3 = core::ptr::null_mut();
        let err = sqlite3_open(c_fn.as_ptr(), &mut handle);
        if err != SQLITE_OK {
            throw_sqlite3_exception(&mut env, handle);
        } else {
            sqlite3_db_config(
                handle,
                SQLITE_DBCONFIG_FP_DIGITS,
                15 as c_int,
                core::ptr::null_mut::<c_int>(),
            );
        }
        handle as usize as jlong
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLiteCursor_columnCount(
        _env: JNIEnv,
        _obj: JObject,
        statement_handle: jlong,
    ) -> jint {
        sqlite3_column_count(statement_handle as usize as *mut Sqlite3Stmt)
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLiteCursor_columnType(
        _env: JNIEnv,
        _obj: JObject,
        statement_handle: jlong,
        column_index: jint,
    ) -> jint {
        sqlite3_column_type(statement_handle as usize as *mut Sqlite3Stmt, column_index)
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLiteCursor_columnIsNull(
        _env: JNIEnv,
        _obj: JObject,
        statement_handle: jlong,
        column_index: jint,
    ) -> jint {
        let val_type = sqlite3_column_type(statement_handle as usize as *mut Sqlite3Stmt, column_index);
        if val_type == SQLITE_NULL { 1 } else { 0 }
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLiteCursor_columnIntValue(
        _env: JNIEnv,
        _obj: JObject,
        statement_handle: jlong,
        column_index: jint,
    ) -> jint {
        let handle = statement_handle as usize as *mut Sqlite3Stmt;
        if sqlite3_column_type(handle, column_index) == SQLITE_NULL {
            return 0;
        }
        sqlite3_column_int(handle, column_index)
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLiteCursor_columnLongValue(
        _env: JNIEnv,
        _obj: JObject,
        statement_handle: jlong,
        column_index: jint,
    ) -> jlong {
        let handle = statement_handle as usize as *mut Sqlite3Stmt;
        if sqlite3_column_type(handle, column_index) == SQLITE_NULL {
            return 0;
        }
        sqlite3_column_int64(handle, column_index)
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLiteCursor_columnDoubleValue(
        _env: JNIEnv,
        _obj: JObject,
        statement_handle: jlong,
        column_index: jint,
    ) -> jdouble {
        let handle = statement_handle as usize as *mut Sqlite3Stmt;
        if sqlite3_column_type(handle, column_index) == SQLITE_NULL {
            return 0.0;
        }
        sqlite3_column_double(handle, column_index)
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLiteCursor_columnStringValue(
        env: JNIEnv,
        _obj: JObject,
        statement_handle: jlong,
        column_index: jint,
    ) -> jstring {
        let handle = statement_handle as usize as *mut Sqlite3Stmt;
        let ptr = sqlite3_column_text(handle, column_index);
        if ptr.is_null() {
            return core::ptr::null_mut();
        }
        let cstr = CStr::from_ptr(ptr as *const c_char);
        let s = cstr.to_string_lossy();
        env.new_string(s.as_ref())
            .map(|js| js.into_raw())
            .unwrap_or(core::ptr::null_mut())
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLiteCursor_columnByteArrayValue(
        env: JNIEnv,
        _obj: JObject,
        statement_handle: jlong,
        column_index: jint,
    ) -> jni::sys::jbyteArray {
        let handle = statement_handle as usize as *mut Sqlite3Stmt;
        let buf = sqlite3_column_blob(handle, column_index) as *const u8;
        let len = sqlite3_column_bytes(handle, column_index);
        if buf.is_null() || len <= 0 {
            return core::ptr::null_mut();
        }
        let slice = core::slice::from_raw_parts(buf, len as usize);
        env.byte_array_from_slice(slice)
            .map(JByteArray::into_raw)
            .unwrap_or(core::ptr::null_mut())
    }

    #[unsafe(no_mangle)]
    pub unsafe extern "system" fn Java_org_telegram_SQLite_SQLiteCursor_columnByteBufferValue(
        _env: JNIEnv,
        _obj: JObject,
        statement_handle: jlong,
        column_index: jint,
    ) -> jlong {
        let handle = statement_handle as usize as *mut Sqlite3Stmt;
        let length = sqlite3_column_bytes(handle, column_index);
        if length <= 0 {
            return 0;
        }
        let mut out_bytes: *mut u8 = core::ptr::null_mut();
        let buffer = notrusted_get_free_native_buffer(length as u32, &mut out_bytes);
        if buffer.is_null() || out_bytes.is_null() {
            return 0;
        }
        let blob = sqlite3_column_blob(handle, column_index) as *const u8;
        if blob.is_null() {
            return 0;
        }
        core::ptr::copy_nonoverlapping(blob, out_bytes, length as usize);
        buffer as usize as jlong
    }
}
