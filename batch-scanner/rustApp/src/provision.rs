//! 批量配网的任务模型与调度：清单匹配、并发队列、失败重试、结果与记录。
//!
//! 这里不碰蓝牙：真正的单台配网由调用方以闭包传入（真机是 blec + BLUFI，
//! 单测里是假实现），所以排队/并发/重试/统计都能离线覆盖。

use crate::catalog::{self, Location, Kind};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Mutex;

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Status {
    Waiting,
    NotFound,
    Running,
    Success,
    Failed,
}

impl Status {
    pub fn text(self) -> &'static str {
        match self {
            Status::Waiting => "等待",
            Status::NotFound => "未扫到",
            Status::Running => "配网中",
            Status::Success => "成功",
            Status::Failed => "失败",
        }
    }
}

#[derive(Clone, Debug)]
pub struct Task {
    pub code: String,
    pub location: Option<Location>,
    pub status: Status,
    pub message: String,
    pub attempts: u32,
    /// 扫描列表里是否有这台（连着才可配）。
    pub device: bool,
}

impl Task {
    pub fn new(code: &str) -> Self {
        Self {
            code: code.to_owned(),
            location: catalog::lookup(code),
            status: Status::Waiting,
            message: String::new(),
            attempts: 0,
            device: false,
        }
    }

    pub fn label(&self) -> String {
        self.location
            .as_ref()
            .map(Location::task_label)
            .unwrap_or_else(|| self.code.clone())
    }

    pub fn status_text(&self) -> &'static str {
        if self.status == Status::Waiting && self.device {
            "待配网"
        } else {
            self.status.text()
        }
    }
}

/// 从粘贴的清单文本提取编码：一行一台，允许「房间号 + 编码」两列。
pub fn parse_codes(text: &str) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    for raw in text.split(['\r', '\n', ',', '，', ';', '；']) {
        let mut value = raw.trim();
        if value.is_empty() {
            continue;
        }
        let parts: Vec<&str> = value.split_whitespace().collect();
        if parts.len() > 1 {
            value = parts[parts.len() - 1];
        }
        if !value.is_empty() && !out.iter().any(|item| item == value) {
            out.push(value.to_owned());
        }
    }
    out
}

#[derive(Clone, Debug, PartialEq)]
pub struct Outcome {
    pub ok: bool,
    pub message: String,
}

impl Outcome {
    pub fn ok(message: &str) -> Self {
        Self {
            ok: true,
            message: message.to_owned(),
        }
    }

    pub fn fail(message: &str) -> Self {
        Self {
            ok: false,
            message: message.to_owned(),
        }
    }
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Summary {
    pub success: usize,
    pub failed: usize,
    pub missing: usize,
}

/// 一次批量配网：只跑 `device` 为 true 的任务，按并发数取队列，失败可选重试一次。
///
/// `run` 会被多个线程同时调用，必须自己保证线程安全（真机实现内部串行化 GATT）。
pub fn run_batch<F>(tasks: &mut [Task], concurrency: usize, retry: bool, run: F) -> Summary
where
    F: Fn(&str) -> Outcome + Sync,
{
    let concurrency = concurrency.clamp(1, 5);
    let indices: Vec<usize> = tasks
        .iter()
        .enumerate()
        .filter(|(_, task)| task.device)
        .map(|(index, _)| index)
        .collect();

    let mut summary = Summary::default();
    for task in tasks.iter() {
        if !task.device && matches!(task.status, Status::Waiting | Status::NotFound) {
            summary.missing += 1;
        }
    }
    if indices.is_empty() {
        return summary;
    }

    let cursor = AtomicUsize::new(0);
    let results: Mutex<Vec<(usize, Outcome, u32)>> = Mutex::new(Vec::new());

    std::thread::scope(|scope| {
        for _ in 0..concurrency.min(indices.len()) {
            scope.spawn(|| loop {
                let at = cursor.fetch_add(1, Ordering::SeqCst);
                let Some(&index) = indices.get(at) else {
                    break;
                };
                let code = tasks[index].code.clone();
                let mut attempts = 1;
                let mut outcome = run(&code);
                if !outcome.ok && retry {
                    attempts = 2;
                    outcome = run(&code);
                }
                results
                    .lock()
                    .expect("results")
                    .push((index, outcome, attempts));
            });
        }
    });

    for (index, outcome, attempts) in results.into_inner().expect("results") {
        let task = &mut tasks[index];
        task.attempts = attempts;
        task.status = if outcome.ok {
            Status::Success
        } else {
            Status::Failed
        };
        task.message = outcome.message;
        if outcome.ok {
            summary.success += 1;
        } else {
            summary.failed += 1;
        }
    }
    summary
}

/// 复制结果用的四列：编码 / 位置 / 状态 / 说明。
pub fn report(tasks: &[Task], ssid: &str, now: &str) -> String {
    let mut text = format!("希卡立批量配网结果  {now}\nWiFi：{ssid}\n");
    for task in tasks {
        text.push_str(&format!(
            "{}\t{}\t{}\t{}\n",
            task.code,
            task.location
                .as_ref()
                .map(Location::task_label)
                .unwrap_or_default(),
            task.status_text(),
            task.message
        ));
    }
    text
}

/// 一条配网记录（时间 / 位置 / 编码 / 结果 / 说明 / WiFi / 尝试次数）。
#[derive(Clone, Debug, PartialEq, serde::Serialize, serde::Deserialize)]
pub struct Record {
    pub t: i64,
    pub code: String,
    pub label: String,
    pub ok: bool,
    pub message: String,
    pub ssid: String,
    pub attempts: u32,
}

pub const MAX_RECORDS: usize = 1000;

/// 记录按新的在前，最多留 1000 条。
pub fn add_record(history: &mut Vec<Record>, record: Record) {
    history.insert(0, record);
    history.truncate(MAX_RECORDS);
}

pub fn history_report(history: &[Record], time_of: impl Fn(i64) -> String) -> String {
    let mut text = String::new();
    for record in history {
        text.push_str(&format!(
            "{}\t{}\t{}\t{}\t{}\t{}\n",
            time_of(record.t),
            record.label,
            record.code,
            if record.ok { "成功" } else { "失败" },
            record.message,
            record.ssid
        ));
    }
    text
}

/// 从扫描列表里挑待配网的设备（跳过已成功/已配过的）。
pub fn pending_from_scan<'a>(
    scanned: &'a [String],
    statuses: &std::collections::HashMap<String, Status>,
    provisioned: &std::collections::HashMap<String, i64>,
    limit: usize,
) -> Vec<&'a String> {
    scanned
        .iter()
        .filter(|name| catalog::is_hicaray(name))
        .filter(|name| !matches!(statuses.get(*name), Some(Status::Success) | Some(Status::Running)))
        .filter(|name| !provisioned.contains_key(*name))
        .take(limit)
        .collect()
}

/// 按类型/楼层/房间过滤扫描列表（页面上的筛选）。
pub fn filter_scan(
    names: &[(String, Option<Location>)],
    kind: Option<Kind>,
    floor: Option<&str>,
    room: Option<&str>,
) -> Vec<(String, Option<Location>)> {
    names
        .iter()
        .filter(|(_, location)| match location {
            Some(location) => {
                location.matches_kind(kind)
                    && floor.is_none_or(|wanted| location.floor == wanted)
                    && room.is_none_or(|wanted| location.room == wanted)
            }
            None => kind.is_none() && floor.is_none() && room.is_none(),
        })
        .cloned()
        .collect()
}
