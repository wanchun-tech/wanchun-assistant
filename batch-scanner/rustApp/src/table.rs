//! 表格模型与 XLSX 读写（与 Kotlin 版 `XlsxWorkbook.kt` / `OfflineTableStore.kt` 同口径）。
//!
//! - 读：找前 20 行里同时有「房间号」「设备编码/设备编号」的表头，可选「床位号」；
//!   房间号向下填充，有床位号时每个床位一个登记位。
//! - 写：只改本次登记的单元格（inlineStr，保留前导零），其余 zip 条目原样复制。
//! - 建表：生成两列/三列的最小 xlsx。

use roxmltree::{Document, Node};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::io::{Cursor, Read, Write};
use std::ops::Bound::{Excluded, Unbounded};
use zip::{ZipArchive, ZipWriter, write::SimpleFileOptions};

use crate::numbering::TableLayout;

pub const REL_NS: &str = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
pub const MAIN_NS: &str = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";
const STRICT_MAIN_NS: &str = "http://purl.oclc.org/ooxml/spreadsheetml/main";
const STRICT_REL_NS: &str = "http://purl.oclc.org/ooxml/officeDocument/relationships";
const PACKAGE_REL_NS: &str = "http://schemas.openxmlformats.org/package/2006/relationships";

#[derive(Serialize, Deserialize, Clone, Debug, Default, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Slot {
    pub sheet: String,
    pub row: u32,
    pub column: u32,
    pub room: String,
    #[serde(default)]
    pub bed: String,
    #[serde(default)]
    pub device_id: String,
    #[serde(default)]
    pub raw: String,
    #[serde(default)]
    pub created_at: i64,
}

impl Slot {
    pub fn label(&self) -> String {
        if self.room.is_empty() {
            return "未命名位置".to_owned();
        }
        if self.bed.is_empty() {
            return format!("{} 房间", self.room);
        }
        let bed = if self.bed.ends_with('床') {
            self.bed.clone()
        } else {
            format!("{} 号床", self.bed)
        };
        format!("{} 房间 · {}", self.room, bed)
    }
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Table {
    pub id: String,
    pub name: String,
    pub sheet_name: String,
    pub sheet_path: String,
    pub has_beds: bool,
    pub imported_at: i64,
    pub slots: Vec<Slot>,
}

impl Table {
    pub fn filled(&self) -> usize {
        self.slots.iter().filter(|slot| !slot.device_id.is_empty()).count()
    }

    pub fn next_slot(&self) -> Option<&Slot> {
        self.slots.iter().find(|slot| slot.device_id.is_empty())
    }

    /// 写一个登记位；`row` 是 Excel 行号（与 slot.row 同义）。
    pub fn assign(&mut self, row: u32, device_id: &str, raw: &str, created_at: i64) {
        for slot in &mut self.slots {
            if slot.row == row {
                slot.device_id = device_id.to_owned();
                slot.raw = raw.to_owned();
                slot.created_at = created_at;
            }
        }
    }

    /// 撤销最后一条（createdAt 最大的已填位）。
    pub fn undo_last(&mut self) -> Option<String> {
        let last = self
            .slots
            .iter()
            .filter(|slot| !slot.device_id.is_empty() && slot.created_at > 0)
            .max_by_key(|slot| slot.created_at)
            .cloned()?;
        for slot in &mut self.slots {
            if slot.row == last.row {
                slot.device_id.clear();
                slot.raw.clear();
                slot.created_at = 0;
            }
        }
        Some(last.label())
    }
}

fn column_ref(column: u32) -> String {
    let mut value = column;
    let mut out = String::new();
    while value > 0 {
        value -= 1;
        out.push((b'A' + (value % 26) as u8) as char);
        value /= 26;
    }
    out.chars().rev().collect()
}

fn column_from_ref(reference: &str) -> u32 {
    let mut value = 0;
    for ch in reference.chars() {
        if !ch.is_ascii_alphabetic() {
            break;
        }
        value = value * 26 + (ch.to_ascii_uppercase() as u32 - 'A' as u32 + 1);
    }
    value
}

/// 「123.0」这种整数写法还原成「123」，与 Kotlin 侧一致。
fn normalize_number(value: &str) -> String {
    let trimmed = value.trim();
    let (int_part, frac) = match trimmed.split_once('.') {
        Some(parts) => parts,
        None => return trimmed.to_owned(),
    };
    let digits = int_part.trim_start_matches('-');
    if digits.is_empty()
        || !digits.chars().all(|ch| ch.is_ascii_digit())
        || frac.is_empty()
        || !frac.chars().all(|ch| ch == '0')
    {
        return trimmed.to_owned();
    }
    int_part.to_owned()
}

fn read_zip_entry(archive: &mut ZipArchive<Cursor<Vec<u8>>>, path: &str) -> Result<String, String> {
    let mut entry = archive
        .by_name(path)
        .map_err(|_| format!("缺少 {path}"))?;
    let mut text = String::new();
    entry
        .read_to_string(&mut text)
        .map_err(|error| error.to_string())?;
    Ok(text)
}

type Rows = BTreeMap<u32, BTreeMap<u32, String>>;

fn spreadsheet_element(node: Node<'_, '_>, name: &str) -> bool {
    node.has_tag_name((MAIN_NS, name)) || node.has_tag_name((STRICT_MAIN_NS, name))
}

fn unqualified_attr<'a>(node: Node<'a, '_>, name: &str) -> Option<&'a str> {
    // roxmltree's string lookup matches local names in every namespace.
    node.attributes()
        .find(|attr| attr.namespace().is_none() && attr.name() == name)
        .map(|attr| attr.value())
}

/// workbook.xml.rels 里 worksheet 的 Id → 实际路径。
fn sheet_paths<'a>(doc: &'a Document<'_>) -> Vec<(&'a str, String)> {
    doc.root_element()
        .children()
        .filter(|node| node.has_tag_name((PACKAGE_REL_NS, "Relationship")))
        .filter_map(|node| {
            let relation_type = unqualified_attr(node, "Type")?;
            let (namespace, kind) = relation_type.rsplit_once('/')?;
            if !matches!(namespace, REL_NS | STRICT_REL_NS)
                || kind != "worksheet"
                || unqualified_attr(node, "TargetMode") == Some("External")
            {
                return None;
            }
            Some((
                unqualified_attr(node, "Id")?,
                normalize_zip_path(unqualified_attr(node, "Target")?),
            ))
        })
        .collect()
}

fn normalize_zip_path(target: &str) -> String {
    let raw = target.trim_start_matches('/');
    let path = if raw.starts_with("xl/") {
        raw.to_owned()
    } else {
        format!("xl/{raw}")
    };
    let mut parts: Vec<&str> = Vec::new();
    for part in path.split('/') {
        match part {
            "" | "." => {}
            ".." => {
                parts.pop();
            }
            other => parts.push(other),
        }
    }
    parts.join("/")
}

fn sheet_entries<'a>(doc: &'a Document<'_>) -> impl Iterator<Item = (&'a str, &'a str)> {
    doc.root_element()
        .children()
        .filter(|node| spreadsheet_element(*node, "sheets"))
        .flat_map(|node| node.children())
        .filter(|node| spreadsheet_element(*node, "sheet"))
        .filter_map(|node| {
            let rel_id = node
                .attribute((REL_NS, "id"))
                .or_else(|| node.attribute((STRICT_REL_NS, "id")))
                .or_else(|| unqualified_attr(node, "id"))?; // 兼容旧模板中的无命名空间属性。
            Some((unqualified_attr(node, "name").unwrap_or_default(), rel_id))
        })
}

fn concatenate_text(node: Node<'_, '_>, element: &str) -> String {
    node.descendants()
        .filter(|child| spreadsheet_element(*child, element))
        .flat_map(|child| child.children().filter(|text| text.is_text()))
        .filter_map(|text| text.text())
        .collect()
}

fn shared_strings(doc: &Document<'_>) -> Vec<String> {
    doc.root_element()
        .children()
        .filter(|node| spreadsheet_element(*node, "si"))
        .map(|node| concatenate_text(node, "t"))
        .collect()
}

fn cell_value(cell: Node<'_, '_>, strings: &[String]) -> String {
    match unqualified_attr(cell, "t").unwrap_or_default() {
        "inlineStr" => concatenate_text(cell, "t"),
        "s" => cell
            .children()
            .find(|node| spreadsheet_element(*node, "v"))
            .and_then(|node| node.text()?.trim().parse::<usize>().ok())
            .and_then(|index| strings.get(index))
            .cloned()
            .unwrap_or_default(),
        _ => normalize_number(&concatenate_text(cell, "v")),
    }
}

fn worksheet_data<'a, 'input>(doc: &'a Document<'input>) -> Option<Node<'a, 'input>> {
    doc.root_element()
        .children()
        .find(|node| spreadsheet_element(*node, "sheetData"))
}

fn rows_in<'a, 'input>(data: Node<'a, 'input>) -> impl Iterator<Item = (u32, Node<'a, 'input>)> {
    data.children()
        .filter(|node| spreadsheet_element(*node, "row"))
        .enumerate()
        .map(|(index, node)| {
            let row = unqualified_attr(node, "r").and_then(|value| value.parse().ok());
            (row.unwrap_or(index as u32 + 1), node)
        })
}

fn cells_in<'a, 'input>(row: Node<'a, 'input>) -> impl Iterator<Item = (u32, Node<'a, 'input>)> {
    row.children()
        .filter(|node| spreadsheet_element(*node, "c"))
        .enumerate()
        .map(|(index, node)| {
            let column = unqualified_attr(node, "r")
                .map(column_from_ref)
                .filter(|value| *value > 0);
            (column.unwrap_or(index as u32 + 1), node)
        })
}

fn parse_rows(doc: &Document<'_>, strings: &[String]) -> Rows {
    let mut rows = Rows::new();
    for (number, row) in worksheet_data(doc).into_iter().flat_map(rows_in) {
        for (column, cell) in cells_in(row) {
            rows.entry(number)
                .or_default()
                .insert(column, cell_value(cell, strings));
        }
    }
    rows
}

fn parse_xml(xml: &str) -> Result<Document<'_>, String> {
    Document::parse(xml).map_err(|error| format!("XLSX XML 格式错误：{error}"))
}

/// 解析表格：第一张能找到表头且有登记位的工作表。
pub fn parse_workbook(
    bytes: &[u8],
    id: &str,
    display_name: &str,
    imported_at: i64,
) -> Result<Table, String> {
    let mut archive =
        ZipArchive::new(Cursor::new(bytes.to_vec())).map_err(|error| error.to_string())?;
    let workbook = read_zip_entry(&mut archive, "xl/workbook.xml")?;
    let rels = read_zip_entry(&mut archive, "xl/_rels/workbook.xml.rels")?;
    let workbook = parse_xml(&workbook)?;
    let rels = parse_xml(&rels)?;
    let paths = sheet_paths(&rels);
    let strings = match archive.by_name("xl/sharedStrings.xml") {
        Ok(mut entry) => {
            let mut xml = String::new();
            entry
                .read_to_string(&mut xml)
                .map_err(|error| error.to_string())?;
            shared_strings(&parse_xml(&xml)?)
        }
        Err(_) => Vec::new(),
    };

    for (name, rel_id) in sheet_entries(&workbook) {
        let Some((_, path)) = paths.iter().find(|(rid, _)| *rid == rel_id) else {
            continue;
        };
        let sheet_xml = match archive.by_name(path) {
            Ok(mut entry) => {
                let mut xml = String::new();
                entry
                    .read_to_string(&mut xml)
                    .map_err(|error| error.to_string())?;
                xml
            }
            Err(_) => continue,
        };
        let rows = parse_rows(&parse_xml(&sheet_xml)?, &strings);
        if let Some(table) = build_table(&rows, id, display_name, imported_at, name, path) {
            return Ok(table);
        }
    }
    Err("未找到含「房间号」和「设备编码」且有可登记位置的工作表".to_owned())
}

fn build_table(
    rows: &Rows,
    id: &str,
    display_name: &str,
    imported_at: i64,
    sheet_name: &str,
    sheet_path: &str,
) -> Option<Table> {
    let mut header = 0u32;
    let mut room_column = 0u32;
    let mut bed_column = 0u32;
    let mut code_column = 0u32;

    for (row_number, cells) in rows.iter() {
        if *row_number > 20 {
            break;
        }
        let mut room = None;
        let mut bed = None;
        let mut code = None;
        for (column, value) in cells {
            match value.trim() {
                "房间号" => room = Some(*column),
                "床位号" => bed = Some(*column),
                "设备编码" | "设备编号" => code = Some(*column),
                _ => {}
            }
        }
        if let (Some(room), Some(code)) = (room, code) {
            header = *row_number;
            room_column = room;
            bed_column = bed.unwrap_or(0);
            code_column = code;
            break;
        }
    }
    if header == 0 {
        return None;
    }

    let has_beds = bed_column > 0;
    let mut current_room = String::new();
    let mut slots = Vec::new();
    let max_row = rows.keys().next_back().copied().unwrap_or(header);
    for row_number in (header + 1)..=max_row {
        let empty = std::collections::BTreeMap::new();
        let cells = rows.get(&row_number).unwrap_or(&empty);
        let room_cell = cells.get(&room_column).map(|v| v.trim()).unwrap_or("");
        if !room_cell.is_empty() {
            current_room = room_cell.to_owned();
        }
        let bed = if has_beds {
            cells
                .get(&bed_column)
                .map(|v| v.trim().to_owned())
                .unwrap_or_default()
        } else {
            String::new()
        };
        if current_room.is_empty() || (has_beds && bed.is_empty()) {
            continue;
        }
        if !has_beds && room_cell.is_empty() {
            continue;
        }
        slots.push(Slot {
            sheet: sheet_name.to_owned(),
            row: row_number,
            column: code_column,
            room: current_room.clone(),
            bed,
            device_id: cells
                .get(&code_column)
                .map(|value| value.trim().to_owned())
                .unwrap_or_default(),
            raw: String::new(),
            created_at: 0,
        });
    }
    if slots.is_empty() {
        return None;
    }

    Some(Table {
        id: id.to_owned(),
        name: display_name.to_owned(),
        sheet_name: sheet_name.to_owned(),
        sheet_path: sheet_path.to_owned(),
        has_beds,
        imported_at,
        slots,
    })
}

fn escape_xml(value: &str) -> String {
    value
        .replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
}

/// 生成最小表格（房间 / 床位 + 设备编码），与 Kotlin `XlsxWorkbook.create` 同结构。
pub fn create_workbook(layout: &TableLayout) -> Vec<u8> {
    let has_beds = !layout.beds.is_empty();
    let headers = if has_beds {
        vec!["房间号", "床位号", "设备编码"]
    } else {
        vec!["房间号", "设备编码"]
    };

    fn append_row(xml: &mut String, row: u32, values: &[&str]) {
        xml.push_str(&format!("<row r=\"{row}\">"));
        for (index, value) in values.iter().enumerate() {
            let reference = format!("{}{}", column_ref(index as u32 + 1), row);
            xml.push_str(&format!(
                "<c r=\"{reference}\" t=\"inlineStr\"><is><t xml:space=\"preserve\">{}</t></is></c>",
                escape_xml(value)
            ));
        }
        xml.push_str("</row>");
    }

    let mut sheet = format!("<worksheet xmlns=\"{MAIN_NS}\"><sheetData>");
    append_row(&mut sheet, 1, &headers);
    let mut row = 2;
    for room in &layout.rooms {
        if has_beds {
            for bed in &layout.beds {
                append_row(&mut sheet, row, &[room, bed]);
                row += 1;
            }
        } else {
            append_row(&mut sheet, row, &[room]);
            row += 1;
        }
    }
    sheet.push_str("</sheetData></worksheet>");

    let package = "http://schemas.openxmlformats.org/package/2006";
    let part = "application/vnd.openxmlformats-officedocument.spreadsheetml";

    let mut output = ZipWriter::new(Cursor::new(Vec::new()));
    let options = SimpleFileOptions::default();
    let mut add = |path: &str, body: &str| {
        output
            .start_file(path, options)
            .expect("start file");
        output.write_all(body.as_bytes()).expect("write");
    };
    add(
        "[Content_Types].xml",
        &format!(
            "<Types xmlns=\"{package}/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/xl/workbook.xml\" ContentType=\"{part}.sheet.main+xml\"/><Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"{part}.worksheet+xml\"/></Types>"
        ),
    );
    add(
        "_rels/.rels",
        &format!(
            "<Relationships xmlns=\"{package}/relationships\"><Relationship Id=\"rId1\" Type=\"{REL_NS}/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>"
        ),
    );
    add(
        "xl/workbook.xml",
        &format!(
            "<workbook xmlns=\"{MAIN_NS}\" xmlns:r=\"{REL_NS}\"><sheets><sheet name=\"设备登记\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>"
        ),
    );
    add(
        "xl/_rels/workbook.xml.rels",
        &format!(
            "<Relationships xmlns=\"{package}/relationships\"><Relationship Id=\"rId1\" Type=\"{REL_NS}/worksheet\" Target=\"worksheets/sheet1.xml\"/></Relationships>"
        ),
    );
    add("xl/worksheets/sheet1.xml", &sheet);
    output.finish().expect("finish").into_inner()
}

/// 导出：只改本次登记的单元格，其余 zip 条目按原字节复制。
pub fn export_workbook(source: &[u8], table: &Table) -> Result<Vec<u8>, String> {
    let changes: Vec<&Slot> = table
        .slots
        .iter()
        .filter(|slot| slot.created_at > 0 && !slot.device_id.is_empty())
        .collect();
    if changes.is_empty() {
        return Ok(source.to_vec());
    }

    let mut archive =
        ZipArchive::new(Cursor::new(source.to_vec())).map_err(|error| error.to_string())?;
    let mut sheet_xml = String::new();
    {
        let mut entry = archive
            .by_name(&table.sheet_path)
            .map_err(|_| "工作表结构不完整".to_owned())?;
        entry
            .read_to_string(&mut sheet_xml)
            .map_err(|error| error.to_string())?;
    }
    let sheet_xml = write_cells(&sheet_xml, changes)?;

    let mut output = ZipWriter::new(Cursor::new(Vec::new()));
    for index in 0..archive.len() {
        let mut entry = archive.by_index(index).map_err(|error| error.to_string())?;
        let name = entry.name().map_err(|error| error.to_string())?.to_string();
        if entry.is_dir() {
            continue;
        }
        let options = SimpleFileOptions::default().compression_method(entry.compression());
        output
            .start_file(name.clone(), options)
            .map_err(|error| error.to_string())?;
        if name == table.sheet_path {
            output
                .write_all(sheet_xml.as_bytes())
                .map_err(|error| error.to_string())?;
        } else {
            let mut bytes = Vec::new();
            entry
                .read_to_end(&mut bytes)
                .map_err(|error| error.to_string())?;
            output
                .write_all(&bytes)
                .map_err(|error| error.to_string())?;
        }
    }
    Ok(output
        .finish()
        .map_err(|error| error.to_string())?
        .into_inner())
}

/// Replace only the target XML ranges, preserving the rest of the worksheet byte for byte.
fn write_cells(sheet_xml: &str, changes: Vec<&Slot>) -> Result<String, String> {
    let doc = parse_xml(sheet_xml)?;
    let data = worksheet_data(&doc).ok_or("工作表结构不完整")?;
    let rows: BTreeMap<_, _> = rows_in(data).collect();
    let mut pending = BTreeMap::<u32, BTreeMap<u32, &str>>::new();
    for slot in changes {
        pending
            .entry(slot.row)
            .or_default()
            .insert(slot.column, &slot.device_id);
    }

    let mut edits = Vec::new();
    let mut missing_rows = String::new();
    for (row, columns) in pending {
        if let Some(&node) = rows.get(&row) {
            let prefix = element_prefix(sheet_xml, node);
            let cells: BTreeMap<_, _> = cells_in(node).collect();
            let mut appended = String::new();
            for (column, value) in columns {
                let reference = format!("{}{}", column_ref(column), row);
                if let Some(&cell) = cells.get(&column) {
                    let opening = cell_opening(sheet_xml, cell);
                    let replacement =
                        inline_cell(&opening, element_prefix(sheet_xml, cell), &reference, value);
                    edits.push((cell.range(), replacement));
                } else {
                    let cell = inline_cell(&format!("<{prefix}c"), prefix, &reference, value);
                    if let Some((_, next)) = cells
                        .range((
                            Excluded(column),
                            Unbounded,
                        ))
                        .next()
                    {
                        let at = next.range().start;
                        edits.push((at..at, cell));
                    } else {
                        appended.push_str(&cell);
                    }
                }
            }
            if !appended.is_empty() {
                edits.push(append_children(sheet_xml, node, appended));
            }
        } else {
            let prefix = element_prefix(sheet_xml, data);
            let mut new_row = format!("<{prefix}row r=\"{row}\">");
            for (column, value) in columns {
                let reference = format!("{}{}", column_ref(column), row);
                new_row.push_str(&inline_cell(
                    &format!("<{prefix}c"),
                    prefix,
                    &reference,
                    value,
                ));
            }
            new_row.push_str(&format!("</{prefix}row>"));
            if let Some((_, next)) = rows
                .range((Excluded(row), Unbounded))
                .next()
            {
                let at = next.range().start;
                edits.push((at..at, new_row));
            } else {
                missing_rows.push_str(&new_row);
            }
        }
    }
    if !missing_rows.is_empty() {
        edits.push(append_children(sheet_xml, data, missing_rows));
    }

    edits.sort_by_key(|(range, _)| (range.start, range.end));
    let mut output = String::with_capacity(sheet_xml.len());
    let mut from = 0;
    for (range, replacement) in edits {
        output.push_str(&sheet_xml[from..range.start]);
        output.push_str(&replacement);
        from = range.end;
    }
    output.push_str(&sheet_xml[from..]);
    Ok(output)
}

fn inline_cell(opening: &str, prefix: &str, reference: &str, value: &str) -> String {
    format!(
        "{opening} r=\"{reference}\" t=\"inlineStr\"><{prefix}is><{prefix}t xml:space=\"preserve\">{}</{prefix}t></{prefix}is></{prefix}c>",
        escape_xml(value)
    )
}

fn cell_opening(xml: &str, cell: Node<'_, '_>) -> String {
    let offset = cell.range().start;
    let mut opening = xml[offset..opening_end(xml, cell) - 1]
        .trim_end_matches('/')
        .to_owned();
    for attr in cell.attributes().rev() {
        if attr.namespace().is_none() && matches!(attr.name(), "r" | "t") {
            let start = attr.range().start - offset;
            let end = attr.range().end - offset;
            let whitespace = opening[..start].trim_end().len();
            opening.replace_range(whitespace..end, "");
        }
    }
    opening.truncate(opening.trim_end().len());
    opening
}

fn element_qname<'a>(xml: &'a str, node: Node<'_, '_>) -> &'a str {
    xml[node.range().start + 1..]
        .split([' ', '\t', '\n', '\r', '/', '>'])
        .next()
        .expect("element name")
}

fn element_prefix<'a>(xml: &'a str, node: Node<'_, '_>) -> &'a str {
    let qname = element_qname(xml, node);
    qname.rfind(':').map_or("", |colon| &qname[..=colon])
}

fn opening_end(xml: &str, node: Node<'_, '_>) -> usize {
    // Attribute ranges include quoted values, which may themselves contain '>'.
    let after_attributes = node
        .attributes()
        .last()
        .map_or(node.range().start, |attr| attr.range().end);
    // Namespace declarations are excluded from attributes, so respect quotes in the remainder.
    let mut quote = None;
    for (offset, ch) in xml[after_attributes..].char_indices() {
        match quote {
            Some(end) if ch == end => quote = None,
            None if ch == '\'' || ch == '"' => quote = Some(ch),
            None if ch == '>' => return after_attributes + offset + 1,
            _ => {}
        }
    }
    unreachable!("parsed XML start tag")
}

fn append_children(
    xml: &str,
    parent: Node<'_, '_>,
    child: String,
) -> (std::ops::Range<usize>, String) {
    let open_end = opening_end(xml, parent);
    let qname = element_qname(xml, parent);
    if &xml[open_end - 2..open_end] == "/>" {
        return (open_end - 2..open_end, format!(">{child}</{qname}>"));
    }
    let at = xml[..parent.range().end]
        .rfind("</")
        .expect("parsed XML closing tag");
    (at..at, child)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::store::Store;

    fn prefixed_workbook(main_ns: &str, rel_ns: &str) -> Vec<u8> {
        let parts = [
            (
                "xl/workbook.xml",
                format!(
                    r#"<book:workbook xmlns:book='{main_ns}' xmlns:rel='{rel_ns}' xmlns:r='urn:extension'>
                        <book:sheets><book:sheet name='外部同名属性' r:id='real'/><book:sheet name='合成 &amp; 回归' r:id='decoy' rel:id='real'/></book:sheets>
                    </book:workbook>"#
                ),
            ),
            (
                "xl/_rels/workbook.xml.rels",
                format!(
                    r#"<pkg:Relationships xmlns:pkg='{PACKAGE_REL_NS}' xmlns:other='urn:extension'>
                        <other:Relationship Id='real' Type='{rel_ns}/worksheet' Target='wrong.xml'/>
                        <pkg:Relationship Id='real' Type='{rel_ns}/worksheet' Target='worksheets/prefixed.xml'/>
                    </pkg:Relationships>"#
                ),
            ),
            (
                "xl/sharedStrings.xml",
                format!(
                    r#"<strings:sst xmlns:strings='{main_ns}' xmlns:e='urn:extension'>
                        <e:si><e:t>前置干扰项</e:t></e:si>
                        <strings:si><strings:r><strings:t>房间</strings:t></strings:r><strings:r><strings:t>号</strings:t></strings:r></strings:si>
                        <strings:si><strings:t>设备编码</strings:t></strings:si>
                    </strings:sst>"#
                ),
            ),
            (
                "xl/worksheets/prefixed.xml",
                format!(
                    r#"<ws:worksheet xmlns:ws='{main_ns}' xmlns:ext='urn:extension'>
                        <ws:sheetData xmlns:cell='{main_ns}'>
                            <ws:row r='1'><cell:c r='A1' t='s'><cell:v>0</cell:v></cell:c><cell:c r='B1' t='s'><cell:v>1</cell:v></cell:c></ws:row>
                            <ext:row r='2'><cell:c r='A2'><cell:v>999</cell:v></cell:c></ext:row>
                            <ws:row r='2'>
                                <cell:c r='A2' t='inlineStr'><cell:is><ext:t>干扰项</ext:t><cell:t>01</cell:t></cell:is></cell:c>
                                <ext:c r='B2'/>
                                <target:c xmlns:target='{main_ns}' ext:t='keep > this' r = 'B2' s='3'/>
                            </ws:row>
                            <ws:row r='3'><cell:c r='A3'><cell:v>2.0</cell:v></cell:c><cell:c r='C3'/></ws:row>
                        </ws:sheetData>
                    </ws:worksheet>"#
                ),
            ),
        ];
        let mut output = ZipWriter::new(Cursor::new(Vec::new()));
        for (path, xml) in parts {
            output
                .start_file(path, SimpleFileOptions::default())
                .unwrap();
            output.write_all(xml.as_bytes()).unwrap();
        }
        output.finish().unwrap().into_inner()
    }

    #[test]
    fn prefixed_workbook_scan_export_and_reimport() {
        const CODE: &str = "0007421";
        let raw = format!(r#"{{"deviceId":"{CODE}"}}"#);
        let image = qrcode::QrCode::new(raw.as_bytes())
            .unwrap()
            .render::<image::Luma<u8>>()
            .min_dimensions(160, 160)
            .build();
        let mut png = Cursor::new(Vec::new());
        image.write_to(&mut png, image::ImageFormat::Png).unwrap();
        let decoded = crate::qr::decode_photo(png.get_ref()).unwrap();
        let code = crate::qr::extract_device_id(&decoded);
        assert_eq!(code, CODE);

        for (main_ns, rel_ns) in [(MAIN_NS, REL_NS), (STRICT_MAIN_NS, STRICT_REL_NS)] {
            let source = prefixed_workbook(main_ns, rel_ns);
            let temp = tempfile::tempdir().unwrap();
            let store = Store::new(temp.path());
            let mut table = store.import("synthetic.xlsx", &source, 1).unwrap();
            assert_eq!(table.sheet_name, "合成 & 回归");
            assert_eq!(table.slots.len(), 2);
            assert_eq!(table.slots[0].room, "01");
            assert_eq!(table.slots[1].room, "2");
            assert_eq!(table.next_slot().unwrap().row, 2);
            table.assign(2, &code, &decoded, 2);
            table.assign(3, "0007422", "0007422", 3);
            let output = temp.path().join("exported.xlsx");
            store.export_to(&table, &output).unwrap();
            let bytes = std::fs::read(output).unwrap();
            let mut zip = ZipArchive::new(Cursor::new(bytes.clone())).unwrap();
            let xml = read_zip_entry(&mut zip, &table.sheet_path).unwrap();
            assert!(xml.contains("ext:t='keep > this' s='3'"));
            assert!(xml.contains("<ext:c r='B2'/>"));
            assert!(xml.contains("<target:is><target:t"));
            assert!(xml.find("<ws:c r=\"B3\"").unwrap() < xml.find("<cell:c r='C3'").unwrap());
            let reopened = store.import("exported.xlsx", &bytes, 4).unwrap();
            assert_eq!(reopened.slots[0].device_id, CODE);
            assert_eq!(reopened.slots[1].device_id, "0007422");
        }
    }
}
