use jni::objects::{JClass, JString};
use jni::JNIEnv;

#[cfg(unix)]
mod unix_impl {
    use std::ffi::CString;
    use std::sync::atomic::{AtomicBool, AtomicPtr, Ordering};

    const SIGNALS: [libc::c_int; 6] = [
        libc::SIGSEGV,
        libc::SIGABRT,
        libc::SIGFPE,
        libc::SIGILL,
        libc::SIGBUS,
        libc::SIGTRAP,
    ];

    static HANDLED: AtomicBool = AtomicBool::new(false);
    static INITIALIZED: AtomicBool = AtomicBool::new(false);
    static CRASH_FLAG_PATH: AtomicPtr<libc::c_char> = AtomicPtr::new(std::ptr::null_mut());
    static mut PREV_ACTIONS: [libc::sigaction; 6] = unsafe { std::mem::zeroed() };

    extern "C" fn signal_handler(
        sig: libc::c_int,
        info: *mut libc::siginfo_t,
        ucontext: *mut libc::c_void,
    ) {
        if !HANDLED.swap(true, Ordering::SeqCst) {
            let path_ptr = CRASH_FLAG_PATH.load(Ordering::Acquire);
            if !path_ptr.is_null() {
                unsafe {
                    let fd = libc::open(
                        path_ptr,
                        libc::O_WRONLY | libc::O_CREAT | libc::O_TRUNC,
                        0o644,
                    );
                    if fd >= 0 {
                        let _ = libc::write(fd, b"1".as_ptr() as *const libc::c_void, 1);
                        libc::close(fd);
                    }
                }
            }
        }

        if let Some(idx) = SIGNALS.iter().position(|&s| s == sig) {
            let prev = unsafe { PREV_ACTIONS[idx] };
            let sa_sigaction = prev.sa_sigaction;
            if (prev.sa_flags & libc::SA_SIGINFO) != 0
                && sa_sigaction != 0
                && sa_sigaction != libc::SIG_DFL
                && sa_sigaction != libc::SIG_IGN
            {
                let func: extern "C" fn(libc::c_int, *mut libc::siginfo_t, *mut libc::c_void) =
                    unsafe { std::mem::transmute(sa_sigaction) };
                func(sig, info, ucontext);
                return;
            } else if sa_sigaction != 0
                && sa_sigaction != libc::SIG_DFL
                && sa_sigaction != libc::SIG_IGN
            {
                let func: extern "C" fn(libc::c_int) = unsafe { std::mem::transmute(sa_sigaction) };
                func(sig);
                return;
            }
        }

        unsafe {
            let mut dfl: libc::sigaction = std::mem::zeroed();
            dfl.sa_sigaction = libc::SIG_DFL;
            libc::sigemptyset(&mut dfl.sa_mask);
            libc::sigaction(sig, &dfl, std::ptr::null_mut());

            #[cfg(any(target_os = "android", target_os = "linux"))]
            {
                if !info.is_null() {
                    let tid = libc::syscall(libc::SYS_gettid) as libc::pid_t;
                    libc::syscall(
                        libc::SYS_rt_tgsigqueueinfo,
                        libc::getpid(),
                        tid,
                        sig,
                        info,
                    );
                    return;
                }
            }
            libc::raise(sig);
        }
    }

    pub fn install(path: &str) {
        if let Ok(c_path) = CString::new(path) {
            let leaked = c_path.into_raw();
            let old = CRASH_FLAG_PATH.swap(leaked, Ordering::AcqRel);
            if !old.is_null() {
                unsafe {
                    drop(CString::from_raw(old));
                }
            }
        }

        if INITIALIZED.swap(true, Ordering::SeqCst) {
            return;
        }

        unsafe {
            let mut sa: libc::sigaction = std::mem::zeroed();
            sa.sa_sigaction = signal_handler as *const () as usize;
            libc::sigemptyset(&mut sa.sa_mask);
            sa.sa_flags = libc::SA_SIGINFO | libc::SA_ONSTACK;

            for (i, &sig) in SIGNALS.iter().enumerate() {
                libc::sigaction(sig, &sa, &mut PREV_ACTIONS[i]);
            }
        }
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_com_exteragram_messenger_plugins_utils_NativeCrashHandler_init<
    'local,
>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    crash_flag_path: JString<'local>,
) {
    if crash_flag_path.is_null() {
        return;
    }
    let path_str = match env.get_string(&crash_flag_path) {
        Ok(s) => s.to_string_lossy().into_owned(),
        Err(_) => return,
    };

    #[cfg(unix)]
    unix_impl::install(&path_str);

    #[cfg(not(unix))]
    let _ = path_str;
}
