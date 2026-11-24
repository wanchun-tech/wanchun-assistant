//! 表格编号规则：前缀 + 补零 + 后缀，可选跳过含 4 的流水号。
//!
//! 与 Kotlin 版 `TableNumbering.kt` 同一口径：跳号后仍生成要求的数量。

pub const MAX_TABLE_ROWS: usize = 10_000;

#[derive(Clone, Debug, PartialEq)]
pub struct NumberingRule {
    pub prefix: String,
    pub start: String,
    pub width: String,
    pub suffix: String,
    pub skip_four: bool,
}

impl Default for NumberingRule {
    fn default() -> Self {
        Self {
            prefix: String::new(),
            start: "1".to_owned(),
            width: "2".to_owned(),
            suffix: String::new(),
            skip_four: false,
        }
    }
}

impl NumberingRule {
    pub fn labels(&self, count: usize, field: &str) -> Result<Vec<String>, String> {
        if self.prefix.chars().count() > 32 || self.suffix.chars().count() > 32 {
            return Err(format!("{field}前缀和后缀各限 32 字，不能包含控制字符"));
        }
        if self
            .prefix
            .chars()
            .chain(self.suffix.chars())
            .any(char::is_control)
        {
            return Err(format!("{field}前缀和后缀各限 32 字，不能包含控制字符"));
        }
        let first: u64 = self
            .start
            .trim()
            .parse()
            .ok()
            .filter(|value| *value <= 999_999_999)
            .ok_or_else(|| format!("{field}起始序号须在 0 到 999999999 之间"))?;
        let digits: usize = self
            .width
            .trim()
            .parse()
            .ok()
            .filter(|value| *value <= 9)
            .ok_or_else(|| format!("{field}补零位数须在 0 到 9 之间"))?;

        let mut number = first;
        let mut labels = Vec::with_capacity(count);
        for _ in 0..count {
            if self.skip_four {
                while number.to_string().contains('4') {
                    let text = number.to_string();
                    let at = text.find('4').expect("4");
                    let next = format!(
                        "{}5{}",
                        &text[..at],
                        "0".repeat(text.len() - at - 1)
                    );
                    number = next.parse().unwrap_or(number + 1);
                }
            }
            labels.push(format!(
                "{}{}{}",
                self.prefix.trim(),
                format!("{number:0digits$}"),
                self.suffix.trim()
            ));
            number += 1;
        }
        Ok(labels)
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct TableLayout {
    pub name: String,
    pub rooms: Vec<String>,
    pub beds: Vec<String>,
}

impl TableLayout {
    pub fn row_count(&self) -> usize {
        self.rooms.len() * self.beds.len().max(1)
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct TableDraft {
    pub name: String,
    pub room_count: String,
    pub room_rule: NumberingRule,
    pub has_beds: bool,
    pub bed_count: String,
    pub bed_rule: NumberingRule,
}

impl Default for TableDraft {
    fn default() -> Self {
        Self {
            name: String::new(),
            room_count: String::new(),
            room_rule: NumberingRule::default(),
            has_beds: true,
            bed_count: "2".to_owned(),
            bed_rule: NumberingRule {
                suffix: "床".to_owned(),
                ..NumberingRule::default()
            },
        }
    }
}

impl TableDraft {
    /// 校验并生成实际的行/床位标签（与 Kotlin `prepare()` 一致）。
    pub fn prepare(&self) -> Result<TableLayout, String> {
        let mut base = self.name.trim().to_string();
        if base.to_lowercase().ends_with(".xlsx") {
            base = base[..base.len() - 5].trim().to_string();
        }
        if base.is_empty()
            || base.chars().count() > 80
            || base
                .chars()
                .any(|ch| matches!(ch, '\\' | '/' | ':' | '*' | '?' | '"' | '<' | '>' | '|') || ch.is_control())
        {
            return Err("请输入 1 至 80 字的有效表名".to_owned());
        }

        let rooms = self.count(&self.room_count, "房间数")?;
        let beds = if self.has_beds {
            self.count(&self.bed_count, "每房床数")?
        } else {
            1
        };
        if rooms * beds > MAX_TABLE_ROWS {
            return Err(format!("一张表最多生成 {MAX_TABLE_ROWS} 个登记位置"));
        }

        Ok(TableLayout {
            name: format!("{base}.xlsx"),
            rooms: self.room_rule.labels(rooms, "房号")?,
            beds: if self.has_beds {
                self.bed_rule.labels(beds, "床号")?
            } else {
                Vec::new()
            },
        })
    }

    fn count(&self, value: &str, label: &str) -> Result<usize, String> {
        value
            .trim()
            .parse()
            .ok()
            .filter(|count| *count >= 1 && *count <= MAX_TABLE_ROWS)
            .ok_or_else(|| format!("{label}须在 1 到 {MAX_TABLE_ROWS} 之间"))
    }
}

/// 导出文件名：去掉扩展名、剔除非法字符，统一加「-已填写」。
pub fn export_file_name(table_name: &str) -> String {
    let base = match table_name.rfind('.') {
        Some(index) => &table_name[..index],
        None => table_name,
    }
    .trim();
    let safe: String = base
        .chars()
        .map(|ch| {
            if matches!(ch, '\\' | '/' | ':' | '*' | '?' | '"' | '<' | '>' | '|') || ch.is_control() {
                '_'
            } else {
                ch
            }
        })
        .take(60)
        .collect();
    let safe = safe.trim();
    format!("{}-已填写.xlsx", if safe.is_empty() { "批量入库" } else { safe })
}
