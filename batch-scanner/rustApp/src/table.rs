//! 表格模型与 XLSX 读写（与 Kotlin 版 `XlsxWorkbook.kt` / `OfflineTableStore.kt` 同口径）。
//!
//! - 读：找前 20 行里同时有「房间号」「设备编码/设备编号」的表头，可选「床位号」；
//!   房间号向下填充，有床位号时每个床位一个登记位。
//! - 写：只改本次登记的单元格（inlineStr，保留前导零），其余 zip 条目原样复制。
//! - 建表：生成两列/三列的最小 xlsx。

use serde::{Deserialize, Serialize};
use std::io::{Cursor, Read, Write};
use zip::{write::SimpleFileOptions, ZipArchive, ZipWriter};

use crate::numbering::TableLayout;

pub const REL_NS: &str = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
pub const MAIN_NS: &str = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";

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

/// 取 XML 标签上的属性值：`name="value"`（够用即可，不引入完整解析器）。
fn attr<'a>(tag: &'a str, name: &str) -> Option<&'a str> {
    let needle = format!("{name}=\"");
    let mut from = 0;
    while let Some(found) = tag[from..].find(&needle) {
        let at = from + found;
        // 必须落在标签属性位置（前面是空白），避免 `r:id` 命中 `id`
        let prev = tag[..at].chars().next_back();
        if prev == Some(' ') || prev == Some('\t') || prev == Some('\n') {
            let value_start = at + needle.len();
            let end = tag[value_start..].find('"')?;
            return Some(&tag[value_start..value_start + end]);
        }
        from = at + needle.len();
    }
    None
}

fn text_between(block: &str, tag: &str) -> Vec<String> {
    let open = format!("<{tag}");
    let close = format!("</{tag}>");
    let mut out = Vec::new();
    let mut from = 0;
    while let Some(found) = block[from..].find(&open) {
        let at = from + found;
        let Some(content_start) = block[at..].find('>') else { break };
        let content_start = at + content_start + 1;
        let Some(content_end) = block[content_start..].find(&close) else { break };
        out.push(unescape_xml(&block[content_start..content_start + content_end]));
        from = content_start + content_end + close.len();
    }
    out
}

fn unescape_xml(value: &str) -> String {
    value
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
}

fn blocks<'a>(xml: &'a str, name: &str) -> Vec<&'a str> {
    let open = format!("<{name}");
    let close = format!("</{name}>");
    let mut out = Vec::new();
    let mut from = 0;
    while let Some(found) = xml[from..].find(&open) {
        let at = from + found;
        let end = match xml[at..].find(&close) {
            Some(offset) => at + offset + close.len(),
            None => xml.len(),
        };
        out.push(&xml[at..end]);
        from = end;
    }
    out
}

/// workbook.xml.rels 里 worksheet 的 Id → 实际路径。
fn sheet_paths(rels_xml: &str) -> Vec<(String, String)> {
    let mut out = Vec::new();
    for tag in blocks(rels_xml, "Relationship") {
        let relation_type = attr(tag, "Type").unwrap_or_default();
        if !relation_type.ends_with("/worksheet") {
            continue;
        }
        if let (Some(id), Some(target)) = (attr(tag, "Id"), attr(tag, "Target")) {
            out.push((id.to_owned(), normalize_zip_path(target)));
        }
    }
    out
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

fn sheet_entries(workbook_xml: &str) -> Vec<(String, String)> {
    let mut out = Vec::new();
    for tag in blocks(workbook_xml, "sheet") {
        let name = attr(tag, "name").unwrap_or_default().to_owned();
        let rel_id = attr(tag, "r:id")
            .or_else(|| attr(tag, "id"))
            .unwrap_or_default()
            .to_owned();
        out.push((name, rel_id));
    }
    out
}

fn shared_strings(xml: &str) -> Vec<String> {
    blocks(xml, "si")
        .into_iter()
        .map(|item| text_between(item, "t").join(""))
        .collect()
}

type Rows = std::collections::BTreeMap<u32, std::collections::BTreeMap<u32, String>>;

fn cell_value(cell: &str, strings: &[String]) -> String {
    let cell_type = attr(cell, "t").unwrap_or_default();
    match cell_type {
        "inlineStr" => text_between(cell, "t").join(""),
        "s" => {
            let index: usize = text_between(cell, "v")
                .first()
                .and_then(|value| value.trim().parse().ok())
                .unwrap_or(usize::MAX);
            strings.get(index).cloned().unwrap_or_default()
        }
        _ => normalize_number(&text_between(cell, "v").join("")),
    }
}

fn parse_rows(xml: &str, strings: &[String]) -> Rows {
    let mut rows: Rows = Rows::new();
    let mut row_fallback = 0u32;
    for row_tag in blocks(xml, "row") {
        row_fallback += 1;
        let row_number = attr(row_tag, "r")
            .and_then(|value| value.parse().ok())
            .unwrap_or(row_fallback);
        let mut column_fallback = 0u32;
        for cell in blocks(row_tag, "c") {
            column_fallback += 1;
            let column = attr(cell, "r")
                .map(column_from_ref)
                .filter(|value| *value > 0)
                .unwrap_or(column_fallback);
            let value = cell_value(cell, strings);
            rows.entry(row_number).or_default().insert(column, value);
        }
    }
    rows
}

/// 解析表格：第一张能找到表头且有登记位的工作表。
pub fn parse_workbook(
    bytes: &[u8],
    id: &str,
    display_name: &str,
    imported_at: i64,
) -> Result<Table, String> {
    let mut archive = ZipArchive::new(Cursor::new(bytes.to_vec())).map_err(|error| error.to_string())?;
    let workbook = read_zip_entry(&mut archive, "xl/workbook.xml")?;
    let rels = read_zip_entry(&mut archive, "xl/_rels/workbook.xml.rels")?;
    let paths = sheet_paths(&rels);
    let strings = match archive.by_name("xl/sharedStrings.xml") {
        Ok(mut entry) => {
            let mut xml = String::new();
            entry.read_to_string(&mut xml).map_err(|error| error.to_string())?;
            shared_strings(&xml)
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
                entry.read_to_string(&mut xml).map_err(|error| error.to_string())?;
                xml
            }
            Err(_) => continue,
        };
        let rows = parse_rows(&sheet_xml, &strings);
        if let Some(table) = build_table(&rows, id, display_name, imported_at, &name, path) {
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
            cells.get(&bed_column).map(|v| v.trim().to_owned()).unwrap_or_default()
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
    for slot in changes {
        sheet_xml = write_cell(&sheet_xml, slot.row, slot.column, &slot.device_id);
    }

    let mut output = ZipWriter::new(Cursor::new(Vec::new()));
    for index in 0..archive.len() {
        let mut entry = archive.by_index(index).map_err(|error| error.to_string())?;
        let name = entry.name().map_err(|error| error.to_string())?.to_string();
        if entry.is_dir() {
            continue;
        }
        let options = SimpleFileOptions::default().compression_method(entry.compression());
        output.start_file(name.clone(), options).map_err(|error| error.to_string())?;
        if name == table.sheet_path {
            output
                .write_all(sheet_xml.as_bytes())
                .map_err(|error| error.to_string())?;
        } else {
            let mut bytes = Vec::new();
            entry.read_to_end(&mut bytes).map_err(|error| error.to_string())?;
            output.write_all(&bytes).map_err(|error| error.to_string())?;
        }
    }
    Ok(output.finish().map_err(|error| error.to_string())?.into_inner())
}

/// 把一行里的目标单元格写成文本（inlineStr）；没有该单元格时按列顺序插入。
fn write_cell(sheet_xml: &str, row: u32, column: u32, value: &str) -> String {
    let row_open = format!("<row r=\"{row}\"");
    let Some(row_start) = sheet_xml.find(&row_open) else {
        return sheet_xml.to_owned();
    };
    let Some(row_end_offset) = sheet_xml[row_start..].find("</row>") else {
        return sheet_xml.to_owned();
    };
    let row_end = row_start + row_end_offset;
    let cell_xml = format!(
        "<c r=\"{}{}\" t=\"inlineStr\"><is><t xml:space=\"preserve\">{}</t></is></c>",
        column_ref(column),
        row,
        escape_xml(value)
    );
    let reference = format!("{}{}", column_ref(column), row);

    // 找这一行里同列引用（兼容自闭合 <c .../> 与 <c ...>…</c>）
    let row_body = &sheet_xml[row_start..row_end];
    if let Some(found) = row_body.find(&format!("r=\"{reference}\"")) {
        let cell_start = row_start + row_body[..found].rfind('<').unwrap_or(0);
        let after = &sheet_xml[cell_start..row_end];
        let cell_end = if let Some(self_close) = after.find("/>") {
            if let Some(tag_close) = after.find('>') {
                if tag_close < self_close {
                    let close = after.find("</c>").unwrap_or(tag_close);
                    cell_start + close + 4
                } else {
                    cell_start + self_close + 2
                }
            } else {
                cell_start + self_close + 2
            }
        } else {
            cell_start + after.find("</c>").unwrap_or(0) + 4
        };
        let mut out = String::with_capacity(sheet_xml.len() + cell_xml.len());
        out.push_str(&sheet_xml[..cell_start]);
        out.push_str(&cell_xml);
        out.push_str(&sheet_xml[cell_end..]);
        return out;
    }

    // 没有该单元格：插到行内合适位置（比目标列大的第一个单元格前）
    let mut insert_at = row_end;
    let mut search = row_start;
    while let Some(found) = sheet_xml[search..row_end].find("<c r=\"") {
        let at = search + found;
        let reference_start = at + 6;
        let reference_end = sheet_xml[reference_start..]
            .find('"')
            .map(|offset| reference_start + offset)
            .unwrap_or(reference_start);
        let other = &sheet_xml[reference_start..reference_end];
        if column_from_ref(other) > column {
            insert_at = at;
            break;
        }
        search = at + 5;
    }

    let mut out = String::with_capacity(sheet_xml.len() + cell_xml.len());
    out.push_str(&sheet_xml[..insert_at]);
    out.push_str(&cell_xml);
    out.push_str(&sheet_xml[insert_at..]);
    out
}
