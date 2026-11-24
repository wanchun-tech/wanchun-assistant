//! BLE 自检：用 blec 的 Android 后端（内嵌 Kotlin dex）跑一次扫描。
//!
//! 模拟器没有蓝牙硬件，这里只验证「能加载后端、能申请权限、扫描能返回（空列表）、不崩」。

use std::time::Duration;

pub fn run() -> String {
    #[cfg(target_os = "android")]
    {
        android_run()
    }
    #[cfg(not(target_os = "android"))]
    {
        "非 Android 环境，BLE 自检不可用".to_owned()
    }
}

#[cfg(target_os = "android")]
fn android_run() -> String {
    use crate::jni_bridge;

    let Some(vm) = jni_bridge::created_vms() else {
        return "拿不到 JavaVM".to_owned();
    };
    let Ok(mut env) = vm.attach_current_thread() else {
        return "attach_current_thread 失败".to_owned();
    };
    let Some(activity) = jni_bridge::current_activity(&mut env) else {
        return "拿不到 Activity".to_owned();
    };

    // blec 需要 JavaVM + Context（这里直接用 Activity）；embedded-dex 负责加载它的 Kotlin。
    if let Err(error) = unsafe { blec::android::init_with(env.get_raw().cast(), activity.as_raw().cast()) } {
        return format!("blec::android::init_with 失败：{error}");
    }

    let runtime = match tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
    {
        Ok(runtime) => runtime,
        Err(error) => return format!("创建 tokio runtime 失败：{error}"),
    };

    runtime.block_on(async {
        let handler = match blec::init().await {
            Ok(handler) => handler,
            Err(error) => return format!("blec::init 失败：{error}"),
        };

        let (tx, mut rx) = tokio::sync::mpsc::channel(8);
        if let Err(error) = handler
            .discover(Some(tx), 3, blec::models::ScanFilter::None, false)
            .await
        {
            return format!("discover 失败：{error}");
        }

        let mut total = 0usize;
        let mut names: Vec<String> = Vec::new();
        while let Ok(Some(devices)) = tokio::time::timeout(
            Duration::from_secs(5),
            rx.recv(),
        )
        .await
        {
            total += devices.len();
            for device in devices {
                let name = if device.name.is_empty() {
                    device.address
                } else {
                    device.name
                };
                if !names.contains(&name) {
                    names.push(name);
                }
            }
        }

        let sample = names.iter().take(3).cloned().collect::<Vec<_>>().join("、");
        format!(
            "blec ok：扫描 3 秒，回调 {} 条，去重 {} 台{}",
            total,
            names.len(),
            if sample.is_empty() {
                String::new()
            } else {
                format!("（{sample}）")
            }
        )
    })
}
