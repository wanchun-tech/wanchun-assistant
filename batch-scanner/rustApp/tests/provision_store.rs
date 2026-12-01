//! 配网设置与记录落盘：缺文件、坏 JSON、记录上限。

use nsh_app_app::provision::{Record, MAX_RECORDS};
use nsh_app_app::provision_store::{ProvStore, Settings};

fn record(index: usize) -> Record {
    Record {
        t: index as i64,
        code: format!("X1_S01B06N{index:03}"),
        label: format!("1F-01-{index:02}"),
        ok: index % 2 == 0,
        message: "已联网".to_owned(),
        ssid: "wanchun".to_owned(),
        attempts: 1,
    }
}

#[test]
fn missing_files_fall_back_to_defaults() {
    let dir = tempfile::tempdir().expect("tempdir");
    let store = ProvStore::new(dir.path().join("provision"));
    assert_eq!(store.settings(), Settings::default());
    assert_eq!(store.settings().concurrency, 5);
    assert!(store.history().is_empty());
}

#[test]
fn settings_round_trip_and_clamp() {
    let dir = tempfile::tempdir().expect("tempdir");
    let store = ProvStore::new(dir.path().join("provision"));
    let settings = Settings {
        ssid: "wanchun".to_owned(),
        password: "12345678".to_owned(),
        concurrency: 3,
        retry_once: false,
    };
    store.save_settings(&settings).expect("save");
    assert_eq!(store.settings(), settings);

    // 手改坏并发数：读回来要落在 1..=5
    std::fs::write(
        store.root().join("settings.json"),
        r#"{"ssid":"a","password":"b","concurrency":9,"retryOnce":true}"#,
    )
    .expect("write");
    assert_eq!(store.settings().concurrency, 5);
}

#[test]
fn broken_history_is_treated_as_empty() {
    let dir = tempfile::tempdir().expect("tempdir");
    let store = ProvStore::new(dir.path().join("provision"));
    std::fs::create_dir_all(store.root()).expect("mkdir");
    std::fs::write(store.root().join("history.json"), "not json").expect("write");
    assert!(store.history().is_empty());
}

#[test]
fn history_keeps_newest_and_caps_length() {
    let dir = tempfile::tempdir().expect("tempdir");
    let store = ProvStore::new(dir.path().join("provision"));
    for index in 0..(MAX_RECORDS + 5) {
        store.add_record(record(index)).expect("add");
    }
    let history = store.history();
    assert_eq!(history.len(), MAX_RECORDS);
    assert_eq!(history[0].code, format!("X1_S01B06N{:03}", MAX_RECORDS + 4));

    store.clear_history().expect("clear");
    assert!(store.history().is_empty());
}
