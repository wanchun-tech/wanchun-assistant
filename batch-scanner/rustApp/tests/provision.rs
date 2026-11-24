//! 清单、队列、并发、重试、结果与记录的离线测试。

use nsh_app_app::catalog::{self, Kind};
use nsh_app_app::provision::*;
use std::collections::HashMap;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Arc;

#[test]
fn catalog_has_all_devices() {
    assert_eq!(catalog::all_codes().len(), 266);
    assert_eq!(catalog::FLOORS.len(), 4);
    assert_eq!(catalog::FLOORS[0].name, "2楼");
    let x1 = catalog::all_codes()
        .iter()
        .filter(|code| code.starts_with("X1_"))
        .count();
    let l4p = catalog::all_codes()
        .iter()
        .filter(|code| code.starts_with("L4P_"))
        .count();
    assert_eq!(x1, 184);
    assert_eq!(l4p, 82);
}

#[test]
fn lookup_and_labels() {
    let location = catalog::lookup("X1_S01B06N772").expect("位置");
    assert_eq!(location.floor, "3A楼");
    assert_eq!(location.room, "3A01");
    assert_eq!(location.bed, "1");
    assert_eq!(location.kind, Kind::X1);
    assert_eq!(location.spot_label(), "3A01 · 1床");
    assert_eq!(location.task_label(), "3A01-1床 · X1");

    let lower = catalog::lookup("x1_s01b06n772").expect("大小写不敏感");
    assert_eq!(lower.room, "3A01");
    assert!(catalog::lookup("不存在的设备").is_none());

    let l4p = catalog::lookup("L4P_S02B03N662").expect("L4P");
    assert_eq!(l4p.kind, Kind::L4P);
    assert_eq!(l4p.task_label(), "201 · L4P");
}

#[test]
fn hicaray_names() {
    assert!(catalog::is_hicaray("X1_S01B06N772"));
    assert!(catalog::is_hicaray("L4P_S02B03N466"));
    assert!(!catalog::is_hicaray("X1LTE_S01B06N001"));
    assert!(!catalog::is_hicaray("L4PLTE_S02B03N001"));
    assert!(!catalog::is_hicaray("MI_Band"));
}

#[test]
fn parse_codes_handles_two_columns() {
    // 与 Kotlin 版一致：逗号也当分隔符，所以「202,编码」里的 202 会单独成项；
    // 用制表符/空格分隔时只取最后一段（房间号 + 编码两列）。
    let codes = parse_codes("201	X1_S01B06N772
202,X1_S01B06N817，L4P_S02B03N662

X1_S01B06N772");
    assert_eq!(
        codes,
        vec![
            "X1_S01B06N772".to_owned(),
            "202".to_owned(),
            "X1_S01B06N817".to_owned(),
            "L4P_S02B03N662".to_owned()
        ]
    );
}

#[test]
fn batch_runs_with_concurrency_and_reports() {
    let mut tasks: Vec<Task> = ["X1_S01B06N772", "X1_S01B06N773", "X1_S01B06N774"]
        .iter()
        .map(|code| Task {
            device: true,
            ..Task::new(code)
        })
        .collect();
    tasks.push(Task::new("X1_S01B06N999")); // 没扫到

    let live = Arc::new(AtomicUsize::new(0));
    let peak = Arc::new(AtomicUsize::new(0));
    let summary = run_batch(&mut tasks, 2, true, {
        let live = live.clone();
        let peak = peak.clone();
        move |code| {
            let now = live.fetch_add(1, Ordering::SeqCst) + 1;
            peak.fetch_max(now, Ordering::SeqCst);
            std::thread::sleep(std::time::Duration::from_millis(30));
            live.fetch_sub(1, Ordering::SeqCst);
            if code.ends_with("773") {
                Outcome::ok("已联网")
            } else {
                Outcome::fail("设备未回报联网结果")
            }
        }
    });

    assert!(peak.load(Ordering::SeqCst) <= 2, "并发不超过 2");
    assert_eq!(summary.success, 1);
    assert_eq!(summary.failed, 2);
    assert_eq!(summary.missing, 1);
    for task in &tasks {
        if task.code.ends_with("773") {
            assert_eq!(task.status, Status::Success);
            assert_eq!(task.attempts, 1);
        }
    }
}

#[test]
fn retry_runs_twice_and_succeeds() {
    let mut tasks = vec![Task {
        device: true,
        ..Task::new("X1_S01B06N772")
    }];
    let calls = Arc::new(AtomicUsize::new(0));
    let summary = run_batch(&mut tasks, 1, true, {
        let calls = calls.clone();
        move |_| {
            let attempt = calls.fetch_add(1, Ordering::SeqCst) + 1;
            if attempt == 1 {
                Outcome::fail("第一次失败")
            } else {
                Outcome::ok("已联网")
            }
        }
    });
    assert_eq!(calls.load(Ordering::SeqCst), 2);
    assert_eq!(summary.success, 1);
    assert_eq!(tasks[0].attempts, 2);
    assert_eq!(tasks[0].status, Status::Success);
}

#[test]
fn no_retry_keeps_failure() {
    let mut tasks = vec![Task {
        device: true,
        ..Task::new("X1_S01B06N772")
    }];
    let calls = Arc::new(AtomicUsize::new(0));
    run_batch(&mut tasks, 1, false, {
        let calls = calls.clone();
        move |_| {
            calls.fetch_add(1, Ordering::SeqCst);
            Outcome::fail("超时")
        }
    });
    assert_eq!(calls.load(Ordering::SeqCst), 1);
    assert_eq!(tasks[0].status, Status::Failed);
    assert_eq!(tasks[0].attempts, 1);
}

#[test]
fn report_has_four_columns() {
    let mut tasks = vec![Task {
        device: true,
        ..Task::new("X1_S01B06N772")
    }];
    tasks[0].status = Status::Success;
    tasks[0].message = "已联网".to_owned();
    let text = report(&tasks, "WANCHUN-2.4G", "11-25 10:00");
    let row = text.lines().nth(2).expect("数据行");
    let columns: Vec<&str> = row.split('\t').collect();
    assert_eq!(columns.len(), 4);
    assert_eq!(columns[0], "X1_S01B06N772");
    assert_eq!(columns[1], "3A01-1床 · X1");
    assert_eq!(columns[2], "成功");
    assert_eq!(columns[3], "已联网");
}

#[test]
fn records_cap_at_1000_and_newest_first() {
    let mut history = Vec::new();
    for index in 0..1005 {
        add_record(
            &mut history,
            Record {
                t: index,
                code: format!("X{index}"),
                label: String::new(),
                ok: true,
                message: String::new(),
                ssid: String::new(),
                attempts: 1,
            },
        );
    }
    assert_eq!(history.len(), MAX_RECORDS);
    assert_eq!(history[0].code, "X1004");
    assert_eq!(history[999].code, "X5");

    let text = history_report(&history, |t| format!("t{t}"));
    assert!(text.starts_with("t1004\t"));
}

#[test]
fn pending_and_filters() {
    let scanned = vec![
        "X1_S01B06N772".to_owned(),
        "X1_S01B06N773".to_owned(),
        "L4P_S02B03N662".to_owned(),
        "X1LTE_S01B06N001".to_owned(),
    ];
    let mut statuses = HashMap::new();
    statuses.insert("X1_S01B06N772".to_owned(), Status::Success);
    let provisioned = HashMap::new();
    let pending = pending_from_scan(&scanned, &statuses, &provisioned, 5);
    assert_eq!(pending, vec![&"X1_S01B06N773".to_owned(), &"L4P_S02B03N662".to_owned()]);

    let entries: Vec<(String, Option<catalog::Location>)> = scanned
        .iter()
        .map(|name| (name.clone(), catalog::lookup(name)))
        .collect();
    let only_l4p = filter_scan(&entries, Some(Kind::L4P), None, None);
    assert_eq!(only_l4p.len(), 1);
    let floor_3a = filter_scan(&entries, None, Some("3A楼"), None);
    assert_eq!(floor_3a.len(), 2);
    let room = filter_scan(&entries, None, Some("3A楼"), Some("3A01"));
    assert_eq!(room.len(), 2);
}
