//! Android JNI 通道：Rust 侧自己拿到 JavaVM，用来申请运行时权限、调 BLE/WiFi。
//!
//! NSH 的 Rust 应用不暴露 JVM 句柄，这里用 `JNI_GetCreatedJavaVMs`（libart 导出）
//! 自己取；只在 Android 上编译，桌面/测试环境返回说明文字。

/// JNI 探测结果：给 UI 显示，也用来判断后续 BLE 路径是否可行。
pub struct Probe {
    pub vm: bool,
    pub package: String,
    pub activity: bool,
    pub bluetooth_scan_granted: Option<bool>,
    pub message: String,
}

#[cfg(target_os = "android")]
pub fn probe() -> Probe {
    use jni::objects::{JObject, JValue};

    let mut out = Probe {
        vm: false,
        package: String::new(),
        activity: false,
        bluetooth_scan_granted: None,
        message: String::new(),
    };

    let Some(vm) = created_vms() else {
        out.message = "JNI_GetCreatedJavaVMs 拿不到 VM".to_owned();
        return out;
    };
    out.vm = true;

    let Ok(mut env) = vm.attach_current_thread() else {
        out.message = "attach_current_thread 失败".to_owned();
        return out;
    };

    let Some(application) = current_application(&mut env) else {
        out.message = "ActivityThread.currentApplication() 取不到 Application".to_owned();
        return out;
    };

    if let Ok(package) = call_string(&mut env, &application, "getPackageName") {
        out.package = package;
    }

    if let Ok(permission) = env.new_string("android.permission.BLUETOOTH_SCAN") {
        if let Ok(value) = env.call_method(
            &application,
            "checkSelfPermission",
            "(Ljava/lang/String;)I",
            &[JValue::Object(&permission)],
        ) {
            if let Ok(code) = value.i() {
                out.bluetooth_scan_granted = Some(code == 0);
            }
        }
    }

    match current_activity(&mut env) {
        Some(_) => out.activity = true,
        None => out.activity = false,
    }

    out.message = format!(
        "VM={} package={} activity={} BLUETOOTH_SCAN={:?}",
        out.vm, out.package, out.activity, out.bluetooth_scan_granted
    );
    out
}

#[cfg(not(target_os = "android"))]
pub fn probe() -> Probe {
    Probe {
        vm: false,
        package: String::new(),
        activity: false,
        bluetooth_scan_granted: None,
        message: "非 Android 环境，JNI 不可用".to_owned(),
    }
}

/// 申请运行时权限（需要 Activity；拿不到就返回 false）。
#[cfg(target_os = "android")]
pub fn request_permissions(permissions: &[&str]) -> bool {
    let Some(vm) = created_vms() else { return false };
    let Ok(mut env) = vm.attach_current_thread() else {
        return false;
    };
    let Some(activity) = current_activity(&mut env) else {
        return false;
    };

    let string_class = env.find_class("java/lang/String").expect("String");
    let null = jni::objects::JObject::null();
    let Ok(array) = env.new_object_array(
        permissions.len() as i32,
        &string_class,
        &null,
    ) else {
        return false;
    };
    for (index, permission) in permissions.iter().enumerate() {
        let Ok(text) = env.new_string(permission) else { return false };
        if env.set_object_array_element(&array, index as i32, &text).is_err() {
            return false;
        }
    }
    env.call_method(
        &activity,
        "requestPermissions",
        "([Ljava/lang/String;I)V",
        &[(&array).into(), 4096i32.into()],
    )
    .is_ok()
}

#[cfg(not(target_os = "android"))]
pub fn request_permissions(_permissions: &[&str]) -> bool {
    false
}

#[cfg(target_os = "android")]
pub(crate) fn created_vms() -> Option<jni::JavaVM> {
    use std::ffi::{c_char, c_int, c_void};

    unsafe extern "C" {
        fn dlopen(filename: *const c_char, flag: c_int) -> *mut c_void;
        fn dlsym(handle: *mut c_void, symbol: *const c_char) -> *mut c_void;
    }
    const RTLD_NOW: c_int = 2;

    unsafe {
        let mut handle = dlopen(c"libart.so".as_ptr(), RTLD_NOW);
        if handle.is_null() {
            handle = dlopen(c"libnativehelper.so".as_ptr(), RTLD_NOW);
        }
        if handle.is_null() {
            return None;
        }
        let symbol = dlsym(handle, c"JNI_GetCreatedJavaVMs".as_ptr());
        if symbol.is_null() {
            return None;
        }
        type GetVms = unsafe extern "system" fn(*mut *mut jni::sys::JavaVM, i32, *mut i32) -> i32;
        let get: GetVms = std::mem::transmute(symbol);
        let mut vms = [std::ptr::null_mut(); 1];
        let mut count = 0i32;
        if get(vms.as_mut_ptr(), 1, &mut count) != 0 || count < 1 {
            return None;
        }
        jni::JavaVM::from_raw(vms[0]).ok()
    }
}

/// App 私有目录 `files/`，表格数据放在它下面的 offline_tables。
#[cfg(target_os = "android")]
pub fn files_dir() -> Option<String> {
    private_dir("getFilesDir")
}

#[cfg(target_os = "android")]
fn private_dir(method: &str) -> Option<String> {
    let vm = created_vms()?;
    let mut env = vm.attach_current_thread().ok()?;
    let activity = current_activity(&mut env)?;
    let file = env
        .call_method(&activity, method, "()Ljava/io/File;", &[])
        .ok()?
        .l()
        .ok()?;
    if file.is_null() {
        return None;
    }
    let path = env
        .call_method(&file, "getAbsolutePath", "()Ljava/lang/String;", &[])
        .ok()?
        .l()
        .ok()?;
    let text: jni::objects::JString = path.into();
    env.get_string(&text)
        .ok()
        .map(|value| value.to_string_lossy().into_owned())
}

#[cfg(not(target_os = "android"))]
pub fn files_dir() -> Option<String> {
    None
}

#[cfg(target_os = "android")]
pub fn cache_dir() -> Option<String> {
    private_dir("getCacheDir")
}

#[cfg(not(target_os = "android"))]
pub fn cache_dir() -> Option<String> {
    None
}

pub async fn share_xlsx(path: std::path::PathBuf) -> Result<(), nsh_core::share::ShareError> {
    nsh_core::element::share(nsh_core::share::ShareRequest::new().file(path)).await?;
    Ok(())
}

#[cfg(target_os = "android")]
fn host_class<'local>(
    env: &mut jni::JNIEnv<'local>,
    context: &jni::objects::JObject<'_>,
    class_name: &str,
) -> jni::errors::Result<jni::objects::JClass<'local>> {
    let loader = env
        .call_method(context, "getClassLoader", "()Ljava/lang/ClassLoader;", &[])?
        .l()?;
    let name = env.new_string(class_name)?;
    Ok(env
        .call_method(
            loader,
            "loadClass",
            "(Ljava/lang/String;)Ljava/lang/Class;",
            &[(&name).into()],
        )?
        .l()?
        .into())
}

#[cfg(target_os = "android")]
pub async fn app_update(open: bool) -> Result<String, String> {
    let (send, receive) = tokio::sync::oneshot::channel();
    std::thread::spawn(move || {
        let result = (|| -> Result<String, String> {
            let vm = created_vms().ok_or("无法连接安卓宿主")?;
            let mut env = vm
                .attach_current_thread()
                .map_err(|error| error.to_string())?;
            let result = env.with_local_frame(16, |env| {
                use jni::errors::Error;

                let context = current_application(env).ok_or(Error::NullPtr("Application"))?;
                let class = host_class(env, &context, "com.piliang.batch.rusthost.AndroidUpdate")?;
                let value = env.call_static_method(
                    class,
                    "update",
                    "(Landroid/content/Context;Z)Ljava/lang/String;",
                    &[
                        (&context).into(),
                        jni::objects::JValue::Bool(u8::from(open)),
                    ],
                )?;
                let value = jni::objects::JString::from(value.l()?);
                Ok::<String, Error>(env.get_string(&value)?.into())
            });
            result.map_err(|error| {
                if matches!(error, jni::errors::Error::JavaException) {
                    let cause = env.exception_occurred();
                    let _ = env.exception_clear();
                    if let Ok(cause) = cause {
                        if let Ok(message) = call_string(&mut env, cause.as_ref(), "getMessage") {
                            return message;
                        }
                    }
                }
                error.to_string()
            })
        })();
        let _ = send.send(result);
    });
    receive.await.map_err(|_| "安卓更新任务已结束".to_owned())?
}

#[cfg(target_os = "android")]
pub fn update_download_progress(cancel: bool) -> Option<i32> {
    let vm = created_vms()?;
    let mut env = vm.attach_current_thread().ok()?;
    let result = env.with_local_frame(16, |env| {
        let context = current_application(env).ok_or(jni::errors::Error::NullPtr("Application"))?;
        let class = host_class(env, &context, "com.piliang.batch.rusthost.AndroidUpdate")?;
        env.call_static_method(
            class,
            "downloadProgress",
            "(Z)I",
            &[jni::objects::JValue::Bool(u8::from(cancel))],
        )?
        .i()
    });
    if matches!(result, Err(jni::errors::Error::JavaException)) {
        let _ = env.exception_clear();
    }
    result.ok()
}

#[cfg(target_os = "android")]
static EXPORT_RESULT: std::sync::Mutex<Option<tokio::sync::oneshot::Sender<Result<bool, String>>>> =
    std::sync::Mutex::new(None);

#[cfg(target_os = "android")]
pub async fn save_xlsx(path: std::path::PathBuf) -> Result<bool, String> {
    use jni::{NativeMethod, errors::Error};

    let (send, receive) = tokio::sync::oneshot::channel();
    {
        let mut pending = EXPORT_RESULT.lock().unwrap();
        if pending.is_some() {
            let _ = std::fs::remove_file(path);
            return Err("已有文件正在导出".to_owned());
        }
        *pending = Some(send);
    }

    let start = || -> Result<(), Error> {
        let vm = created_vms().ok_or(Error::NullPtr("JavaVM"))?;
        let mut env = vm.attach_current_thread()?;
        let result = env.with_local_frame(16, |env| {
            let activity = current_activity(env).ok_or(Error::NullPtr("Activity"))?;
            let class = host_class(env, &activity, "com.piliang.batch.rusthost.ExportDocument")?;
            env.register_native_methods(
                &class,
                &[NativeMethod {
                    name: "nativeResult".into(),
                    sig: "(ZLjava/lang/String;)V".into(),
                    fn_ptr: export_result as *mut std::ffi::c_void,
                }],
            )?;
            let source = env.new_string(path.to_string_lossy())?;
            env.call_static_method(
                class,
                "start",
                "(Landroid/app/Activity;Ljava/lang/String;)V",
                &[(&activity).into(), (&source).into()],
            )?;
            Ok(())
        });
        if result.is_err() {
            let _ = env.exception_clear();
        }
        result
    };
    if let Err(error) = start() {
        EXPORT_RESULT.lock().unwrap().take();
        let _ = std::fs::remove_file(path);
        return Err(format!("无法启动安卓文件导出：{error}"));
    }
    receive.await.map_err(|_| "未收到文件导出结果".to_owned())?
}

#[cfg(target_os = "android")]
extern "system" fn export_result(
    mut env: jni::JNIEnv<'_>,
    _class: jni::objects::JClass<'_>,
    saved: jni::sys::jboolean,
    error: jni::objects::JString<'_>,
) {
    let result = if error.is_null() {
        Ok(saved != 0)
    } else {
        Err(match env.get_string(&error) {
            Ok(text) => text.into(),
            Err(error) => error.to_string(),
        })
    };
    if let Some(send) = EXPORT_RESULT.lock().unwrap().take() {
        let _ = send.send(result);
    }
}

#[cfg(not(target_os = "android"))]
pub async fn save_xlsx(_path: std::path::PathBuf) -> Result<bool, String> {
    Err("系统文件导出仅支持安卓".to_owned())
}

#[cfg(target_os = "android")]
pub fn camera_permission_granted() -> Option<bool> {
    permission_granted("android.permission.CAMERA")
}

#[cfg(target_os = "android")]
pub fn permission_granted(permission: &str) -> Option<bool> {
    let vm = created_vms()?;
    let mut env = vm.attach_current_thread().ok()?;
    let application = current_application(&mut env)?;
    let permission = env.new_string(permission).ok()?;
    let result = env
        .call_method(
            application,
            "checkSelfPermission",
            "(Ljava/lang/String;)I",
            &[(&permission).into()],
        )
        .ok()?
        .i()
        .ok()?;
    Some(result == 0)
}

#[cfg(not(target_os = "android"))]
pub fn camera_permission_granted() -> Option<bool> {
    None
}

#[cfg(not(target_os = "android"))]
pub fn permission_granted(_permission: &str) -> Option<bool> {
    None
}

/// 屏幕当前的旋转角度（0/90/180/270）：相机预览要按它和传感器方向算正向旋转。
/// 拿不到（JNI 异常、没有 Activity）时返回 `None`，调用方按 0 处理。
///
/// 版本分支（`Build.VERSION.SDK_INT`）：
/// * API 30+ 走 `Activity#getDisplay()`；它从 API 30 才开始有（多屏/折叠机上给的是
///   「Activity 所在的那块屏」），所以 30+ 上仍用它；
/// * API 26–29 走 `WindowManager#getDefaultDisplay()`（`Activity.getSystemService("window")`）：
///   这个方法从 API 1 就有、不需要任何权限，返回的也是默认屏；它从 API 30 起才被标 deprecated，
///   所以只在旧版本用，不靠它接新版本。
/// * `SDK_INT` 读不到时按旧版本走：`getDefaultDisplay()` 在所有版本都能用，
///   比反过来拿一个 API 30 才有的方法安全（现在就是这样静默失败的）。
#[cfg(target_os = "android")]
pub fn display_rotation_degrees() -> Option<u32> {
    let vm = created_vms()?;
    let mut env = vm.attach_current_thread().ok()?;
    let activity = current_activity(&mut env)?;
    let rotation = match display_rotation(&mut env, &activity) {
        Ok(rotation) => rotation,
        Err(_) => {
            // 调失败会在这条已 attach 的线程上留下 pending exception，
            // 不清掉的话后面每 15 帧一次的 JNI 调用都会跟着失败。
            clear_pending_exception(&env);
            return None;
        }
    };
    Some(rotation.rem_euclid(4) as u32 * 90)
}

/// `Display.getRotation()` 的原始值 0..3（顺时针），按 Android 版本选不同的取 Display 方式。
#[cfg(target_os = "android")]
fn display_rotation(
    env: &mut jni::JNIEnv<'_>,
    activity: &jni::objects::JObject<'_>,
) -> jni::errors::Result<i32> {
    let display = if android_api_level(env).is_some_and(|level| level >= 30) {
        env.call_method(activity, "getDisplay", "()Landroid/view/Display;", &[])?
            .l()?
    } else {
        let service = env.new_string("window")?;
        let manager = env
            .call_method(
                activity,
                "getSystemService",
                "(Ljava/lang/String;)Ljava/lang/Object;",
                &[(&service).into()],
            )?
            .l()?;
        if manager.is_null() {
            return Err(jni::errors::Error::NullPtr("WindowManager"));
        }
        env.call_method(&manager, "getDefaultDisplay", "()Landroid/view/Display;", &[])?
            .l()?
    };
    if display.is_null() {
        return Err(jni::errors::Error::NullPtr("Display"));
    }
    env.call_method(&display, "getRotation", "()I", &[])?
        .i()
}

/// `android.os.Build.VERSION.SDK_INT`（JNI 里没有编译期常量），读不到返回 `None`。
#[cfg(target_os = "android")]
fn android_api_level(env: &mut jni::JNIEnv<'_>) -> Option<i32> {
    match env.get_static_field("android/os/Build$VERSION", "SDK_INT", "I") {
        Ok(value) => value.i().ok(),
        Err(_) => {
            // 类/字段找不到会留下 pending exception，先清掉再用旧版本路径。
            clear_pending_exception(env);
            None
        }
    }
}

/// 清掉 pending exception：JNI 调用失败后不清，同一线程后续调用会继续报异常。
#[cfg(target_os = "android")]
fn clear_pending_exception(env: &jni::JNIEnv<'_>) {
    if env.exception_check().unwrap_or(false) {
        let _ = env.exception_clear();
    }
}

#[cfg(not(target_os = "android"))]
pub fn display_rotation_degrees() -> Option<u32> {
    None
}

#[cfg(target_os = "android")]
pub fn current_wifi_ssid() -> Option<String> {
    let vm = created_vms()?;
    let mut env = vm.attach_current_thread().ok()?;
    let result = env.with_local_frame(16, |env| {
        let Some(application) = current_application(env) else {
            return Ok(None);
        };
        let service = env.new_string("wifi")?;
        let manager = env
            .call_method(
                application,
                "getSystemService",
                "(Ljava/lang/String;)Ljava/lang/Object;",
                &[(&service).into()],
            )?
            .l()?;
        let info = env
            .call_method(manager, "getConnectionInfo", "()Landroid/net/wifi/WifiInfo;", &[])?
            .l()?;
        call_string(env, &info, "getSSID").map(Some)
    });
    let raw = match result {
        Ok(ssid) => ssid?,
        Err(error) => {
            if matches!(error, jni::errors::Error::JavaException) {
                let _ = env.exception_clear();
            }
            return None;
        }
    };
    if raw == "<unknown ssid>" {
        return None;
    }
    let ssid = raw
        .strip_prefix('"')
        .and_then(|inner| inner.strip_suffix('"'))
        .unwrap_or(&raw);
    (!ssid.is_empty()).then(|| ssid.to_owned())
}

#[cfg(not(target_os = "android"))]
pub fn current_wifi_ssid() -> Option<String> {
    None
}

#[cfg(target_os = "android")]
fn current_application(env: &mut jni::JNIEnv<'_>) -> Option<jni::objects::JObject<'static>> {
    use jni::objects::JValue;
    let thread = env.find_class("android/app/ActivityThread").ok()?;
    let application = env
        .call_static_method(
            thread,
            "currentApplication",
            "()Landroid/app/Application;",
            &[],
        )
        .ok()?
        .l()
        .ok()?;
    if application.is_null() {
        return None;
    }
    let _ = JValue::Void;
    // 直接用局部引用：同一线程、同一 JNI 帧内使用，不额外建全局引用（否则 drop 时会删掉）
    Some(unsafe { jni::objects::JObject::from_raw(application.as_raw()) })
}

#[cfg(target_os = "android")]
pub(crate) fn current_activity(env: &mut jni::JNIEnv<'_>) -> Option<jni::objects::JObject<'static>> {
    use jni::objects::JValue;

    // ActivityThread.currentActivityThread().mActivities (ArrayMap) -> values() -> iterator
    let thread_class = env.find_class("android/app/ActivityThread").ok()?;
    let thread = env
        .call_static_method(
            thread_class,
            "currentActivityThread",
            "()Landroid/app/ActivityThread;",
            &[],
        )
        .ok()?
        .l()
        .ok()?;
    let map = env
        .get_field(&thread, "mActivities", "Landroid/util/ArrayMap;")
        .ok()?
        .l()
        .ok()?;
    if map.is_null() {
        return None;
    }
    let values = env
        .call_method(&map, "values", "()Ljava/util/Collection;", &[])
        .ok()?
        .l()
        .ok()?;
    let iterator = env
        .call_method(&values, "iterator", "()Ljava/util/Iterator;", &[])
        .ok()?
        .l()
        .ok()?;

    loop {
        let has_next = env
            .call_method(&iterator, "hasNext", "()Z", &[])
            .ok()?
            .z()
            .ok()?;
        if !has_next {
            break;
        }
        let record = env
            .call_method(&iterator, "next", "()Ljava/lang/Object;", &[])
            .ok()?
            .l()
            .ok()?;
        // ActivityClientRecord.activity（隐藏 API，可能被限制）
        let Ok(field) = env.get_field(&record, "activity", "Landroid/app/Activity;") else {
            continue;
        };
        let Ok(activity) = field.l() else { continue };
        if activity.is_null() {
            continue;
        }
        return Some(unsafe { jni::objects::JObject::from_raw(activity.as_raw()) });
    }
    None
}

#[cfg(target_os = "android")]
fn call_string(
    env: &mut jni::JNIEnv<'_>,
    target: &jni::objects::JObject<'_>,
    method: &str,
) -> Result<String, jni::errors::Error> {
    let value = env.call_method(target, method, "()Ljava/lang/String;", &[])?;
    let object = value.l()?;
    let text: jni::objects::JString = object.into();
    let text = env.get_string(&text)?;
    Ok(text.to_string_lossy().into_owned())
}
