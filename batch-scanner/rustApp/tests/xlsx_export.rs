//! 导出鲁棒性：sharedStrings、样式保留、自闭合单元格、缺失行、合并单元格、多工作表。

use nsh_app_app::table::{export_workbook, parse_workbook, Slot, Table};
use std::io::{Cursor, Read, Write};
use zip::{write::SimpleFileOptions, ZipArchive, ZipWriter};

const NS: &str = r#"xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main""#;
const REL_NS: &str = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
const PKG_NS: &str = "http://schemas.openxmlformats.org/package/2006/relationships";

const HEADER: &str = r#"<row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c><c r="C1" t="s"><v>2</v></c></row>"#;

/// 第一行登记位：房间/床位用内联字符串，编码用带样式的共享字符串。
const ROW2_SHARED: &str = concat!(
    r#"<row r="2"><c r="A2" s="1" t="inlineStr"><is><t>01</t></is></c>"#,
    r#"<c r="B2" s="1" t="inlineStr"><is><t>01床</t></is></c>"#,
    r#"<c r="C2" s="2" t="s"><v>9</v></c></row>"#
);

const ROW2_SELF_CLOSING: &str = concat!(
    r#"<row r="2"><c r="A2" t="inlineStr"><is><t>01</t></is></c>"#,
    r#"<c r="B2" t="inlineStr"><is><t>01床</t></is></c><c r="C2" s="3"/></row>"#
);

const ROW2_EMPTY: &str = concat!(
    r#"<row r="2"><c r="A2" t="inlineStr"><is><t>01</t></is></c>"#,
    r#"<c r="B2" t="inlineStr"><is><t>01床</t></is></c><c r="C2" t="inlineStr"><is><t/></is></c></row>"#
);

fn sheet_xml(body: &str, tail: &str) -> String {
    format!(r#"<worksheet {NS}><sheetData>{body}</sheetData>{tail}</worksheet>"#)
}

/// 造一个接近真实 Office 导出的表：共享字符串 + 单元格样式 + 第二个工作表。
fn workbook(sheet1: &str) -> Vec<u8> {
    let mut zip = ZipWriter::new(Cursor::new(Vec::new()));
    let options = SimpleFileOptions::default();
    let parts: Vec<(&str, String)> = vec![
        (
            "[Content_Types].xml",
            concat!(
                r#"<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">"#,
                r#"<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>"#,
                r#"<Default Extension="xml" ContentType="application/xml"/>"#,
                r#"<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>"#,
                r#"<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>"#,
                r#"<Override PartName="/xl/worksheets/sheet2.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>"#,
                r#"<Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/>"#,
                r#"<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>"#,
                r#"</Types>"#
            )
            .to_owned(),
        ),
        (
            "_rels/.rels",
            format!(
                r#"<Relationships xmlns="{PKG_NS}"><Relationship Id="rId1" Type="{REL_NS}/officeDocument" Target="xl/workbook.xml"/></Relationships>"#
            ),
        ),
        (
            "xl/workbook.xml",
            format!(
                r#"<workbook {NS} xmlns:r="{REL_NS}"><sheets><sheet name="设备登记" sheetId="1" r:id="rId1"/><sheet name="说明" sheetId="2" r:id="rId2"/></sheets></workbook>"#
            ),
        ),
        (
            "xl/_rels/workbook.xml.rels",
            format!(
                r#"<Relationships xmlns="{PKG_NS}"><Relationship Id="rId1" Type="{REL_NS}/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="{REL_NS}/worksheet" Target="/xl/worksheets/sheet2.xml"/><Relationship Id="rId3" Type="{REL_NS}/sharedStrings" Target="sharedStrings.xml"/></Relationships>"#
            ),
        ),
        (
            "xl/sharedStrings.xml",
            format!(
                r#"<sst {NS} count="3" uniqueCount="3"><si><t>房间号</t></si><si><t>床位号</t></si><si><t>设备编码</t></si></sst>"#
            ),
        ),
        (
            "xl/styles.xml",
            format!(
                r#"<styleSheet {NS}><cellXfs count="3"><xf numFmtId="0"/><xf numFmtId="0"/><xf numFmtId="0"/></cellXfs></styleSheet>"#
            ),
        ),
        ("xl/worksheets/sheet1.xml", sheet1.to_owned()),
        (
            "xl/worksheets/sheet2.xml",
            format!(
                r#"<worksheet {NS}><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>别的表</t></is></c></row></sheetData></worksheet>"#
            ),
        ),
    ];
    for (path, body) in parts {
        zip.start_file(path, options).expect("start");
        zip.write_all(body.as_bytes()).expect("write");
    }
    zip.finish().expect("finish").into_inner()
}

fn parse(source: &[u8]) -> Table {
    parse_workbook(source, "id", "旧表.xlsx", 1).expect("parse")
}

fn entry(bytes: &[u8], path: &str) -> String {
    let mut archive = ZipArchive::new(Cursor::new(bytes.to_vec())).expect("archive");
    let mut text = String::new();
    archive
        .by_name(path)
        .expect("entry")
        .read_to_string(&mut text)
        .expect("read");
    text
}

#[test]
fn keeps_style_when_overwriting_shared_string_cell() {
    let body = format!("{HEADER}{ROW2_SHARED}");
    let source = workbook(&sheet_xml(&body, ""));
    let mut table = parse(&source);
    assert_eq!(table.slots.len(), 1);
    assert_eq!(table.slots[0].device_id, "");

    table.assign(2, "X1_NEW0001", "X1_NEW0001", 10);
    let exported = export_workbook(&source, &table).expect("export");
    let xml = entry(&exported, "xl/worksheets/sheet1.xml");

    assert!(xml.contains(r#"s="2""#), "样式保留：{xml}");
    assert!(xml.contains("X1_NEW0001"));
    assert!(!xml.contains("<v>9</v>"), "旧值清掉：{xml}");
    assert_eq!(xml.matches(r#"r="C2""#).count(), 1);

    let reread = parse(&exported);
    assert_eq!(reread.slots[0].device_id, "X1_NEW0001");
}

#[test]
fn writes_into_self_closing_cell() {
    let body = format!("{HEADER}{ROW2_SELF_CLOSING}");
    let source = workbook(&sheet_xml(&body, ""));
    let mut table = parse(&source);
    assert_eq!(table.slots[0].device_id, "");
    table.assign(2, "X1_NEW0002", "X1_NEW0002", 10);

    let xml = entry(&export_workbook(&source, &table).expect("export"), "xl/worksheets/sheet1.xml");
    assert!(xml.contains("X1_NEW0002"), "{xml}");
    assert!(xml.contains(r#"s="3""#), "空单元格的样式保留：{xml}");
}

#[test]
fn creates_missing_row_in_order_and_keeps_merges() {
    let tail = r#"<mergeCells count="1"><mergeCell ref="A1:C1"/></mergeCells>"#;
    let body = format!("{HEADER}{ROW2_EMPTY}");
    let source = workbook(&sheet_xml(&body, tail));
    let mut table = parse(&source);
    table.slots.push(Slot {
        sheet: table.sheet_name.clone(),
        row: 5,
        column: 3,
        room: "02".to_owned(),
        bed: "01床".to_owned(),
        device_id: String::new(),
        raw: String::new(),
        created_at: 0,
    });
    table.assign(5, "X1_NEW0005", "X1_NEW0005", 10);

    let xml = entry(&export_workbook(&source, &table).expect("export"), "xl/worksheets/sheet1.xml");
    assert!(xml.contains(r#"<row r="5">"#), "{xml}");
    assert!(xml.contains(r#"<mergeCell ref="A1:C1"/>"#), "合并单元格原样保留");
    let last = xml.rfind("<row r=\"").expect("rows");
    assert!(xml[last..].starts_with(r#"<row r="5">"#));
}

#[test]
fn untouched_other_parts_stay_byte_identical() {
    let body = format!("{HEADER}{ROW2_SHARED}");
    let source = workbook(&sheet_xml(&body, ""));
    let mut table = parse(&source);
    table.assign(2, "X1_NEW0003", "X1_NEW0003", 10);
    let exported = export_workbook(&source, &table).expect("export");

    assert!(entry(&exported, "xl/worksheets/sheet2.xml").contains("别的表"));
    assert_eq!(entry(&exported, "xl/styles.xml"), entry(&source, "xl/styles.xml"));
    assert_eq!(entry(&exported, "xl/sharedStrings.xml"), entry(&source, "xl/sharedStrings.xml"));
}
