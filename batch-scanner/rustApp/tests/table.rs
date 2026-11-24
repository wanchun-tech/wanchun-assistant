//! 表格模型：读真实导出文件、建表回读、导出只改目标单元格。

use nsh_app_app::numbering::{export_file_name, NumberingRule, TableDraft, TableLayout};
use nsh_app_app::table::{create_workbook, export_workbook, parse_workbook};

fn fixture() -> Vec<u8> {
    std::fs::read("tests/fixtures/demo.xlsx").expect("fixture")
}

#[test]
fn parses_exported_workbook() {
    let table = parse_workbook(&fixture(), "t1", "旧版表格.xlsx", 1).expect("parse");
    assert_eq!(table.sheet_name, "设备登记");
    assert_eq!(table.sheet_path, "xl/worksheets/sheet1.xml");
    assert!(table.has_beds);
    assert_eq!(table.slots.len(), 4);
    assert_eq!(table.slots[0].room, "01");
    assert_eq!(table.slots[0].bed, "01床");
    assert_eq!(table.slots[0].device_id, "X1_OLD0001");
    assert_eq!(table.slots[1].bed, "02床");
    assert_eq!(table.slots[1].device_id, "X1_OLD0002");
    assert_eq!(table.filled(), 2);
    assert_eq!(table.next_slot().map(|slot| slot.label()), Some("02 房间 · 01床".to_owned()));
}

#[test]
fn creates_and_reads_back() {
    let layout = TableLayout {
        name: "3A楼设备登记.xlsx".to_owned(),
        rooms: NumberingRule {
            prefix: "3A".to_owned(),
            ..NumberingRule::default()
        }
        .labels(3, "房号")
        .expect("rooms"),
        beds: NumberingRule {
            suffix: "床".to_owned(),
            ..NumberingRule::default()
        }
        .labels(2, "床号")
        .expect("beds"),
    };
    assert_eq!(layout.row_count(), 6);

    let bytes = create_workbook(&layout);
    let table = parse_workbook(&bytes, "t2", &layout.name, 2).expect("parse created");
    assert_eq!(table.slots.len(), 6);
    assert_eq!(table.slots[0].room, "3A01");
    assert_eq!(table.slots[0].bed, "01床");
    assert_eq!(table.slots[5].room, "3A03");
    assert_eq!(table.slots[5].bed, "02床");
}

#[test]
fn export_writes_only_registered_cells() {
    let mut table = parse_workbook(&fixture(), "t1", "旧版表格.xlsx", 1).expect("parse");
    table.assign(4, "X1_NEW0003", "X1_NEW0003", 100);
    let exported = export_workbook(&fixture(), &table).expect("export");

    let reread = parse_workbook(&exported, "t1", "旧版表格.xlsx", 1).expect("re-read");
    assert_eq!(reread.slots.len(), 4, "行数不变");
    assert_eq!(reread.slots[0].device_id, "X1_OLD0001", "旧编码保留");
    assert_eq!(reread.slots[1].device_id, "X1_OLD0002");
    assert_eq!(reread.slots[2].device_id, "X1_NEW0003", "新编码写入");
    assert_eq!(reread.slots[2].label(), "02 房间 · 01床");
}

#[test]
fn numbering_rules() {
    let rooms = NumberingRule {
        prefix: "3A".to_owned(),
        start: "1".to_owned(),
        width: "2".to_owned(),
        suffix: String::new(),
        skip_four: true,
    };
    assert_eq!(rooms.labels(4, "房号").expect("labels"), ["3A01", "3A02", "3A03", "3A05"]);
    assert!(NumberingRule { prefix: String::new(), start: "x".to_owned(), ..NumberingRule::default() }
        .labels(1, "房号")
        .is_err());
}

#[test]
fn draft_prepare_and_file_name() {
    let mut draft = TableDraft::default();
    draft.name = "3A楼".to_owned();
    draft.room_count = "2".to_owned();
    let layout = draft.prepare().expect("prepare");
    assert_eq!(layout.name, "3A楼.xlsx");
    assert_eq!(layout.row_count(), 4);
    assert_eq!(export_file_name("3A/楼.xlsx"), "3A_楼-已填写.xlsx");
}
