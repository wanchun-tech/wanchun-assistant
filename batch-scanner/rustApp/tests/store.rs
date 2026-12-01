//! 存储：导入/建表/保存/原子替换/坏索引容错。

use nsh_app_app::numbering::TableDraft;
use nsh_app_app::store::Store;

fn fixture() -> Vec<u8> {
    std::fs::read("tests/fixtures/demo.xlsx").expect("fixture")
}

#[test]
fn import_save_load_roundtrip() {
    let dir = tempfile::tempdir().expect("tempdir");
    let store = Store::new(dir.path().join("offline_tables"));

    let table = store.import("旧版表格.xlsx", &fixture(), 1000).expect("import");
    assert_eq!(table.slots.len(), 4);
    assert!(store.source_path(&table.id).exists());

    store.save(&[table.clone()]).expect("save");
    let loaded = store.load();
    assert_eq!(loaded.len(), 1);
    assert_eq!(loaded[0].id, table.id);
    assert_eq!(loaded[0].slots[1].device_id, "X1_OLD0002");
}

#[test]
fn create_table_and_assign() {
    let dir = tempfile::tempdir().expect("tempdir");
    let store = Store::new(dir.path().join("offline_tables"));

    let mut draft = TableDraft::default();
    draft.name = "3A楼".to_owned();
    draft.room_count = "3".to_owned();
    let table = store.create(&draft, 2000).expect("create");
    assert_eq!(table.slots.len(), 6);
    assert_eq!(table.slots[0].label(), "01 房间 · 01床");

    let mut table = table;
    table.assign(table.slots[0].row, "X1_S01B06N772", "X1_S01B06N772", 3000);
    table.assign(table.slots[1].row, "X1_S01B06N773", "X1_S01B06N773", 3001);
    store.save(&[table.clone()]).expect("save");

    let loaded = store.load();
    assert_eq!(loaded[0].filled(), 2);
    assert_eq!(loaded[0].next_slot().map(|slot| slot.label()), Some("02 房间 · 01床".to_owned()));
}

#[test]
fn export_writes_file_and_keeps_other_cells() {
    let dir = tempfile::tempdir().expect("tempdir");
    let store = Store::new(dir.path().join("offline_tables"));
    let mut table = store.import("旧版表格.xlsx", &fixture(), 4000).expect("import");
    table.assign(table.slots[2].row, "X1_NEW0003", "X1_NEW0003", 5000);

    let target = dir.path().join("out.xlsx");
    let written = store.export_to(&table, &target).expect("export");
    assert!(written > 0);

    let bytes = std::fs::read(&target).expect("read export");
    let reread = nsh_app_app::table::parse_workbook(&bytes, "t", "out.xlsx", 0).expect("parse");
    assert_eq!(reread.slots[2].device_id, "X1_NEW0003");
    assert_eq!(reread.slots[0].device_id, "X1_OLD0001");
}

#[test]
fn broken_index_is_tolerated() {
    let dir = tempfile::tempdir().expect("tempdir");
    let store = Store::new(dir.path().join("offline_tables"));
    store.ensure().expect("ensure");
    std::fs::write(store.index_path(), b"{not json").expect("write broken");

    assert!(store.load().is_empty());
    assert!(store.root().join("index.json.broken").exists());

    store.save(&[]).expect("save empty");
    assert!(store.load().is_empty());
}

#[test]
fn delete_removes_source() {
    let dir = tempfile::tempdir().expect("tempdir");
    let store = Store::new(dir.path().join("offline_tables"));
    let table = store.import("旧版表格.xlsx", &fixture(), 6000).expect("import");
    let path = store.source_path(&table.id);
    assert!(path.exists());
    store.delete(&table.id).expect("delete");
    assert!(!path.exists());
}

/// 0.6.0（Kotlin 版）写出的 index.json：camelCase 字段 + 未知字段，升级后必须照读不误。
#[test]
fn reads_index_written_by_legacy_kotlin_app() {
    let dir = tempfile::tempdir().expect("tempdir");
    let store = Store::new(dir.path().join("offline_tables"));
    store.ensure().expect("ensure");
    std::fs::write(
        store.index_path(),
        r#"[
  {
    "id": "1755000000000-3f2b1c4d-aaaa-bbbb-cccc-ddddeeeeffff",
    "name": "旧版表格.xlsx",
    "sheetName": "设备登记",
    "sheetPath": "xl/worksheets/sheet1.xml",
    "hasBeds": true,
    "importedAt": 1755000000000,
    "legacyFlag": true,
    "slots": [
      {"sheet":"设备登记","row":2,"column":3,"room":"01","bed":"01床","deviceId":"X1_OLD0001","raw":"X1_OLD0001","createdAt":1755000000001},
      {"sheet":"设备登记","row":3,"column":3,"room":"01","bed":"02床","deviceId":"","raw":"","createdAt":0}
    ]
  }
]"#,
    )
    .expect("write legacy index");

    let loaded = store.load();
    assert_eq!(loaded.len(), 1);
    assert_eq!(loaded[0].name, "旧版表格.xlsx");
    assert_eq!(loaded[0].slots.len(), 2);
    assert_eq!(loaded[0].filled(), 1);
    assert_eq!(loaded[0].slots[0].device_id, "X1_OLD0001");
    assert_eq!(loaded[0].next_slot().map(|slot| slot.label()), Some("01 房间 · 02床".to_owned()));

    // 再存一次后仍然是同一份数据（写回不丢字段）
    store.save(&loaded).expect("save");
    let again = store.load();
    assert_eq!(again[0], loaded[0]);
}
