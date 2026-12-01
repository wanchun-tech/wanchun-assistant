//! BLE 自检：用 blec 的 Android 后端（内嵌 Kotlin dex）跑一次扫描。
//!
//! 模拟器没有蓝牙硬件，这里只验证「能加载后端、能申请权限、扫描能返回（空列表）、不崩」。

use std::time::Duration;

/// 启动时自动跑一次（不占 UI）：init → 权限 → discover 2 秒，结果进 logcat。
pub fn startup_probe() {
    crate::alog::info("wanchun-ble", "启动自检开始");
    let summary = run_with_seconds(2);
    crate::alog::info("wanchun-ble", &format!("启动自检结束：{summary}"));
}

pub fn run() -> String {
    run_with_seconds(3)
}

fn run_with_seconds(seconds: u64) -> String {
    #[cfg(target_os = "android")]
    {
        android_run(seconds)
    }
    #[cfg(not(target_os = "android"))]
    {
        "非 Android 环境，BLE 自检不可用".to_owned()
    }
}

/// 让 blec 的后端就位（embedded-dex → Kotlin）。幂等：后台线程首次调用即可。
#[cfg(target_os = "android")]
pub fn init_backend() -> Result<(), String> {
    use crate::jni_bridge;

    let Some(vm) = jni_bridge::created_vms() else {
        return Err("拿不到 JavaVM".to_owned());
    };
    let Ok(mut env) = vm.attach_current_thread() else {
        return Err("attach_current_thread 失败".to_owned());
    };
    let Some(activity) = jni_bridge::current_activity(&mut env) else {
        return Err("拿不到 Activity".to_owned());
    };
    crate::alog::info("wanchun-ble", "init_with: 开始加载 blec 的 Kotlin 后端（embedded-dex）");
    unsafe { blec::android::init_with(env.get_raw().cast(), activity.as_raw().cast()) }
        .map_err(|error| {
            crate::alog::info("wanchun-ble", &format!("init_with 失败：{error}"));
            format!("blec::android::init_with 失败：{error}")
        })
}

#[cfg(not(target_os = "android"))]
pub fn init_backend() -> Result<(), String> {
    Err("非 Android 环境，BLE 不可用".to_owned())
}

#[cfg(target_os = "android")]
fn android_run(seconds: u64) -> String {
    if let Err(error) = init_backend() {
        return error;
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

        crate::alog::info("wanchun-ble", &format!("blec::init 成功，开始 discover {seconds} 秒"));
        let (tx, mut rx) = tokio::sync::mpsc::channel(8);
        if let Err(error) = handler
            .discover(Some(tx), seconds, blec::models::ScanFilter::None, false)
            .await
        {
            return format!("discover 失败：{error}");
        }

        let mut total = 0usize;
        let mut names: Vec<String> = Vec::new();
        let mut first_address: Option<String> = None;
        while let Ok(Some(devices)) = tokio::time::timeout(
            Duration::from_secs(5),
            rx.recv(),
        )
        .await
        {
            total += devices.len();
            for device in devices {
                if first_address.is_none() {
                    first_address = Some(device.address.clone());
                }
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

        crate::alog::info(
            "wanchun-ble",
            &format!("discover 结束：{} 台（去重 {}）", total, names.len()),
        );
        let sample = names.iter().take(3).cloned().collect::<Vec<_>>().join("、");
        let mut summary = format!(
            "blec ok：扫描 {seconds} 秒，回调 {} 条，去重 {} 台{}",
            total,
            names.len(),
            if sample.is_empty() {
                String::new()
            } else {
                format!("（{sample}）")
            }
        );

        // 有设备就连一台、尝试订阅第一个特征，验证 GATT 链路（真机才能走到这里）。
        if let Some(address) = first_address {
            match handler
                .connect(&address, blec::OnDisconnectHandler::None, false)
                .await
            {
                Ok(connection) => {
                    let mut picked = None;
                    if let Ok(services) = connection.services().await {
                        if let Some(service) = services.first() {
                            if let Some(characteristic) = service.characteristics.first() {
                                picked = Some((characteristic.uuid, service.uuid));
                            }
                        }
                    }
                    if let Some((characteristic, service)) = picked {
                        let received = std::sync::Arc::new(std::sync::atomic::AtomicUsize::new(0));
                        let counter = received.clone();
                        let handler = blec::SubscriptionHandler::Sync(Box::new(move |_data| {
                            counter.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                        }));
                        match connection
                            .subscribe(characteristic, Some(service), handler)
                            .await
                        {
                            Ok(()) => summary.push_str(&format!(
                                "；已连接并订阅（收到 {} 条）",
                                received.load(std::sync::atomic::Ordering::Relaxed)
                            )),
                            Err(error) => summary.push_str(&format!("；订阅失败：{error}")),
                        }
                    } else {
                        summary.push_str("；已连接，但没有可订阅的特征");
                    }
                    let _ = connection.disconnect().await;
                }
                Err(error) => summary.push_str(&format!("；连接失败：{error}")),
            }
        } else {
            summary.push_str("；没有设备可连接（模拟器无 BLE 硬件）");
        }

        // 扫描结束后释放 radio
        let _ = handler.stop_scan().await;
        summary
    })
}
