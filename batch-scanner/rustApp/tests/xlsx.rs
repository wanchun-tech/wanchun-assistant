//! XLSX 读写验证：读 App 导出的真实文件；导出只改本次登记的单元格。

use calamine::{open_workbook, Data, Reader, Xlsx};
use std::io::{Cursor, Read, Write};
use zip::{write::SimpleFileOptions, ZipArchive, ZipWriter};

const FIXTURE: &str = "tests/fixtures/demo.xlsx";
const SHEET: &str = "xl/worksheets/sheet1.xml";

fn cell_text(range: &calamine::Range<Data>, row: u32, col: u32) -> String {
    range
        .get_value((row, col))
        .map(|value| match value {
            Data::String(text) => text.clone(),
            Data::Empty => String::new(),
            other => format!("{other:?}"),
        })
        .unwrap_or_default()
}

#[test]
fn reads_exported_xlsx() {
    let mut workbook: Xlsx<_> = open_workbook(FIXTURE).expect("open");
    let sheet_names = workbook.sheet_names().to_vec();
    assert_eq!(sheet_names, vec!["设备登记".to_string()]);

    let range = workbook.worksheet_range("设备登记").expect("sheet");
    assert_eq!(range.get_size(), (5, 3));
    // 表头
    assert_eq!(cell_text(&range, 0, 0), "房间号");
    assert_eq!(cell_text(&range, 0, 1), "床位号");
    assert_eq!(cell_text(&range, 0, 2), "设备编码");
    // 已登记的那一行（App 之前写入的 X1_OLD0001）+ 未登记的空单元格
    assert_eq!(cell_text(&range, 1, 0), "01");
    assert_eq!(cell_text(&range, 1, 2), "X1_OLD0001");
    assert_eq!(cell_text(&range, 2, 2), "X1_OLD0002");
    assert_eq!(cell_text(&range, 3, 2), "");
}

/// 只改一个单元格，其余条目按原字节复制：这就是导出要的语义。
fn patch_cell(source: &[u8], row: u32, column: &str, value: &str) -> Vec<u8> {
    let mut archive = ZipArchive::new(Cursor::new(source)).expect("zip");
    let mut sheet_xml = String::new();
    archive
        .by_name(SHEET)
        .expect("sheet entry")
        .read_to_string(&mut sheet_xml)
        .expect("read sheet");

    let row_tag = format!("<row r=\"{row}\">");
    let start = sheet_xml.find(&row_tag).expect("row") + row_tag.len();
    let end = start + sheet_xml[start..].find("</row>").expect("row end");
    let cell = format!(
        "<c r=\"{column}{row}\" t=\"inlineStr\"><is><t xml:space=\"preserve\">{value}</t></is></c>"
    );
    sheet_xml.replace_range(start..end, &format!("{}{}", &sheet_xml[start..end], cell));

    let mut output = ZipWriter::new(Cursor::new(Vec::new()));
    let mut wrote_sheet = false;
    for index in 0..archive.len() {
        let mut entry = archive.by_index(index).expect("entry");
        let options = SimpleFileOptions::default().compression_method(entry.compression());
        let name = entry.name().expect("name").to_string();
        output.start_file(name.clone(), options).expect("start file");
        if name == SHEET {
            output.write_all(sheet_xml.as_bytes()).expect("write sheet");
            wrote_sheet = true;
        } else {
            let mut bytes = Vec::new();
            entry.read_to_end(&mut bytes).expect("read entry");
            output.write_all(&bytes).expect("write entry");
        }
    }
    if !wrote_sheet {
        output
            .start_file(SHEET, SimpleFileOptions::default())
            .expect("add sheet");
        output.write_all(sheet_xml.as_bytes()).expect("write sheet");
    }
    output.finish().expect("finish").into_inner()
}

#[test]
fn export_writes_one_cell_and_keeps_the_rest() {
    let source = std::fs::read(FIXTURE).expect("fixture");
    let patched = patch_cell(&source, 4, "C", "X1_TEST0003");

    let mut workbook = Xlsx::new(Cursor::new(patched)).expect("open patched");
    let range = workbook.worksheet_range("设备登记").expect("sheet");
    assert_eq!(cell_text(&range, 3, 2), "X1_TEST0003", "写入的单元格");
    assert_eq!(cell_text(&range, 1, 2), "X1_OLD0001", "已有编码没被改动");
    assert_eq!(cell_text(&range, 0, 0), "房间号", "表头还在");
    assert_eq!(range.get_size(), (5, 3), "行数不变");
}
