//! 配网页的运行时：扫描、单台与批量配网都在后台线程跑，结果写进共享状态，
//! UI 每 300ms 拉一次快照（NSH 的信号只能主线程写，后台 set 不重绘）。

use crate::catalog;
use crate::provision::{self, Outcome, Record, Status, Task};
use crate::provision_store::{ProvStore, Settings};
use std::collections::HashMap;
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Duration;

#[derive(Clone, Debug, PartialEq)]
pub struct Device {
    pub name: String,
    pub address: String,
    pub rssi: Option<i16>,
}

impl Device {
    pub fn location(&self) -> Option<catalog::Location> {
        catalog::lookup(&self.name)
    }

    pub fn label(&self) -> String {
        self.location()
            .map(|location| location.full_label())
            .unwrap_or_else(|| self.name.clone())
    }
}

#[derive(Clone, Debug, Default)]
pub struct Runtime {
    pub log: String,
    pub scanning: bool,
    pub running: bool,
    pub scanned: Vec<Device>,
    pub tasks: Vec<Task>,
    pub summary: String,
    pub history: Vec<Record>,
    pub version: u64,
}

fn state() -> &'static Arc<Mutex<Runtime>> {
    static STATE: OnceLock<Arc<Mutex<Runtime>>> = OnceLock::new();
    STATE.get_or_init(|| Arc::new(Mutex::new(Runtime::default())))
}

/// 所有 BLE 操作共用同一个多线程 runtime，blec 的 Handler 只会绑定一次。
fn runtime() -> &'static tokio::runtime::Runtime {
    static RT: OnceLock<tokio::runtime::Runtime> = OnceLock::new();
    RT.get_or_init(|| {
        tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
            .expect("ble runtime")
    })
}

pub fn snapshot() -> Runtime {
    let mut current = state().lock().expect("runtime").clone();
    // UI 只展示最近几条， 1000 条全量拷贝每 300ms 太浪费。
    current.history.truncate(20);
    current
}

fn files() -> Option<&'static str> {
    static FILES: OnceLock<Option<String>> = OnceLock::new();
    FILES
        .get_or_init(crate::jni_bridge::files_dir)
        .as_deref()
}

pub fn store() -> Option<ProvStore> {
    files().map(|dir| ProvStore::new(format!("{dir}/provision")))
}

pub fn settings() -> Settings {
    store().map(|store| store.settings()).unwrap_or_default()
}

pub fn save_settings(settings: &Settings) -> Result<(), String> {
    match store() {
        Some(store) => store.save_settings(settings),
        None => Err("拿不到数据目录".to_owned()),
    }
}

pub fn history() -> Vec<Record> {
    store().map(|store| store.history()).unwrap_or_default()
}

pub fn clear_history() -> Result<(), String> {
    match store() {
        Some(store) => {
            store.clear_history()?;
            let mut state = state().lock().expect("runtime");
            state.history.clear();
            state.version += 1;
            Ok(())
        }
        None => Err("拿不到数据目录".to_owned()),
    }
}

fn log(text: impl Into<String>) {
    let mut state = state().lock().expect("runtime");
    state.log = text.into();
    state.version += 1;
    crate::alog::info("wanchun-prov", &state.log);
}

/// 扫描：后台线程跑，结果替换当前扫描列表（同一地址去重）。
pub fn start_scan(seconds: u64) {
    if state().lock().expect("runtime").scanning {
        return;
    }
    {
        let mut state = state().lock().expect("runtime");
        state.scanning = true;
        state.log = format!("扫描 {seconds} 秒…");
        state.version += 1;
    }
    std::thread::spawn(move || {
        let found = scan_blocking(seconds);
        let mut state = state().lock().expect("runtime");
        state.scanning = false;
        match found {
            Ok(devices) => {
                let count = devices.len();
                state.scanned = devices;
                state.log = if count == 0 {
                    format!("扫描 {seconds} 秒：没有发现设备（确认设备处于配网模式、蓝牙已开）")
                } else {
                    format!("扫描 {seconds} 秒：发现 {count} 台")
                };
            }
            Err(error) => state.log = error,
        }
        state.version += 1;
    });
}

fn scan_blocking(seconds: u64) -> Result<Vec<Device>, String> {
    if let Err(error) = crate::ble_selftest::init_backend() {
        return Err(error);
    }
    runtime().block_on(async move {
        let handler = blec::init().await.map_err(|error| format!("蓝牙初始化失败：{error}"))?;
        let (tx, mut rx) = tokio::sync::mpsc::channel(16);
        handler
            .discover(Some(tx), seconds, blec::models::ScanFilter::None, false)
            .await
            .map_err(|error| format!("扫描失败：{error}"))?;

        let mut devices: Vec<Device> = Vec::new();
        while let Ok(Some(batch)) = tokio::time::timeout(Duration::from_secs(3), rx.recv()).await {
            for device in batch {
                if !catalog::is_hicaray(&device.name) {
                    continue;
                }
                let name = if device.name.is_empty() {
                    device.address.clone()
                } else {
                    device.name.clone()
                };
                match devices.iter_mut().find(|item| item.address == device.address) {
                    Some(existing) => {
                        existing.name = name;
                        existing.rssi = device.rssi;
                    }
                    None => devices.push(Device {
                        name,
                        address: device.address,
                        rssi: device.rssi,
                    }),
                }
            }
        }
        let _ = handler.stop_scan().await;
        devices.sort_by_key(|device| device.location().map(|location| location.sort_key()));
        Ok(devices)
    })
}

/// 单台配网（按蓝牙地址）。
pub fn provision_one(address: &str, code: &str, ssid: &str, password: &str) {
    if state().lock().expect("runtime").running {
        return;
    }
    let address = address.to_owned();
    let code = code.to_owned();
    let ssid = ssid.to_owned();
    let password = password.to_owned();
    {
        let mut state = state().lock().expect("runtime");
        state.running = true;
        state.log = format!("配网中：{}", task_label(&code));
        state.version += 1;
    }
    std::thread::spawn(move || {
        let outcome = crate::blufi_session::provision(&address, &ssid, &password);
        finish_one(&code, &ssid, outcome, 1);
    });
}

/// 批量配网：清单里的编码按扫描结果标记「待配网/未扫到」，再按并发数跑队列。
pub fn start_batch(codes: Vec<String>, settings: Settings) {
    if state().lock().expect("runtime").running {
        return;
    }
    let scanned = state().lock().expect("runtime").scanned.clone();
    let addresses: HashMap<String, String> = scanned
        .iter()
        .map(|device| (device.name.to_uppercase(), device.address.clone()))
        .collect();

    let mut tasks: Vec<Task> = codes.iter().map(|code| Task::new(code)).collect();
    for task in &mut tasks {
        match addresses.get(&task.code.to_uppercase()) {
            Some(_) => task.device = true,
            None => task.status = Status::NotFound,
        }
    }
    let waiting = tasks.iter().filter(|task| task.device).count();
    if waiting == 0 {
        log("清单里没有已扫描到的设备：先扫描，或确认设备在配网模式");
        return;
    }

    {
        let mut state = state().lock().expect("runtime");
        state.running = true;
        state.tasks = tasks.clone();
        state.summary.clear();
        state.log = format!("批量配网：{waiting} 台，并发 {}", settings.concurrency.clamp(1, 5));
        state.version += 1;
    }

    let concurrency = settings.concurrency.clamp(1, 5);
    let retry = settings.retry_once;
    let ssid = settings.ssid.clone();
    let password = settings.password.clone();

    std::thread::spawn(move || {
        let summary = provision::run_batch(&mut tasks, concurrency, retry, |code| {
            let address = addresses.get(&code.to_uppercase()).cloned().unwrap_or_default();
            if address.is_empty() {
                return Outcome::fail("未扫描到这台设备");
            }
            {
                let mut state = state().lock().expect("runtime");
                if let Some(task) = state.tasks.iter_mut().find(|task| task.code == code) {
                    task.status = Status::Running;
                }
                state.log = format!("配网中：{}", task_label(&code));
                state.version += 1;
            }
            let outcome = crate::blufi_session::provision(&address, &ssid, &password);
            record(&code, &ssid, &outcome, 1);
            {
                let mut state = state().lock().expect("runtime");
                if let Some(task) = state.tasks.iter_mut().find(|task| task.code == code) {
                    task.status = if outcome.ok { Status::Success } else { Status::Failed };
                    task.message = outcome.message.clone();
                }
                state.version += 1;
            }
            outcome
        });

        let mut state = state().lock().expect("runtime");
        state.running = false;
        state.tasks = tasks;
        state.summary = format!(
            "成功 {} 台 · 失败 {} 台 · 未扫到 {} 台",
            summary.success, summary.failed, summary.missing
        );
        state.log = "批量配网结束".to_owned();
        state.version += 1;
    });
}

fn finish_one(code: &str, ssid: &str, outcome: Outcome, attempts: u32) {
    record(code, ssid, &outcome, attempts);
    let mut state = state().lock().expect("runtime");
    state.running = false;
    state.log = format!(
        "{}：{}",
        task_label(code),
        if outcome.ok {
            format!("成功（{}）", outcome.message)
        } else {
            format!("失败：{}", outcome.message)
        }
    );
    state.version += 1;
}

/// 一条记录写盘，并把内存里的记录列表刷新。
fn record(code: &str, ssid: &str, outcome: &Outcome, attempts: u32) {
    let Some(store) = store() else { return };
    let label = catalog::lookup(code)
        .map(|location| location.task_label())
        .unwrap_or_else(|| code.to_owned());
    let record = Record {
        t: now_millis(),
        code: code.to_owned(),
        label,
        ok: outcome.ok,
        message: outcome.message.clone(),
        ssid: ssid.to_owned(),
        attempts,
    };
    match store.add_record(record) {
        Ok(history) => {
            let mut state = state().lock().expect("runtime");
            state.history = history;
            state.version += 1;
        }
        Err(error) => log(format!("记录保存失败：{error}")),
    }
}

pub fn load_history() {
    let history = history();
    let mut state = state().lock().expect("runtime");
    state.history = history;
    state.version += 1;
}

pub fn now_millis() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|duration| duration.as_millis() as i64)
        .unwrap_or(0)
}

fn task_label(code: &str) -> String {
    catalog::lookup(code)
        .map(|location| location.task_label())
        .unwrap_or_else(|| code.to_owned())
}

/// 时间戳给记录列表用（本机时区、年-月-日 时:分）。
pub fn format_time(millis: i64) -> String {
    let seconds = (millis / 1000) as i64;
    let days = seconds.div_euclid(86_400);
    let rest = seconds.rem_euclid(86_400);
    let (year, month, day) = civil_from_days(days);
    format!(
        "{year:04}-{month:02}-{day:02} {:02}:{:02}",
        rest / 3600,
        (rest % 3600) / 60
    )
}

/// 1970-01-01 起的天数 → 年月日（Howard Hinnant 的算法，UTC）。
fn civil_from_days(days: i64) -> (i64, u32, u32) {
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let year = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let day = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let month = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    (if month <= 2 { year + 1 } else { year }, month, day)
}
