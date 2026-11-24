//! Android logcat 输出：自检结果同时写日志，方便 `adb logcat` 核对。

#[cfg(target_os = "android")]
pub fn info(tag: &str, message: &str) {
    use std::ffi::{c_char, CString};

    #[link(name = "log")]
    unsafe extern "C" {
        fn __android_log_print(prio: i32, tag: *const c_char, fmt: *const c_char, ...)
            -> i32;
    }

    let Ok(tag) = CString::new(tag) else { return };
    let Ok(message) = CString::new(message) else { return };
    const ANDROID_LOG_INFO: i32 = 4;
    unsafe {
        __android_log_print(
            ANDROID_LOG_INFO,
            tag.as_ptr(),
            c"%s".as_ptr(),
            message.as_ptr(),
        );
    }
}

#[cfg(not(target_os = "android"))]
pub fn info(_tag: &str, _message: &str) {}
