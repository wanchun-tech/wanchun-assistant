//! 表格存储：`files/offline_tables/index.json` + `sources/<id>.xlsx`，与 Kotlin 版同布局。
//!
//! 索引写入走「临时文件 + rename」，避免写一半掉电把表弄丢；读失败时保留坏文件改名备份。

use crate::numbering::TableDraft;
use crate::table::{create_workbook, parse_workbook, Table};
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};

pub struct Store {
    root: PathBuf,
}

impl Store {
    pub fn new(root: impl Into<PathBuf>) -> Self {
        Self { root: root.into() }
    }

    /// Android 上是 `/data/data/<包名>/files/offline_tables`。
    pub fn root(&self) -> &Path {
        &self.root
    }

    pub fn index_path(&self) -> PathBuf {
        self.root.join("index.json")
    }

    pub fn sources_dir(&self) -> PathBuf {
        self.root.join("sources")
    }

    pub fn source_path(&self, id: &str) -> PathBuf {
        self.sources_dir().join(format!("{id}.xlsx"))
    }

    pub fn ensure(&self) -> Result<(), String> {
        fs::create_dir_all(self.sources_dir()).map_err(|error| format!("创建目录失败：{error}"))
    }

    pub fn load(&self) -> Vec<Table> {
        let Ok(text) = fs::read_to_string(self.index_path()) else {
            return Vec::new();
        };
        match serde_json::from_str::<Vec<Table>>(&text) {
            Ok(tables) => tables,
            Err(_) => {
                // 坏索引先留个备份，再当空表处理，避免一启动就崩。
                let backup = self.root.join("index.json.broken");
                let _ = fs::rename(self.index_path(), backup);
                Vec::new()
            }
        }
    }

    pub fn save(&self, tables: &[Table]) -> Result<(), String> {
        self.ensure()?;
        let text = serde_json::to_string_pretty(tables).map_err(|error| error.to_string())?;
        let tmp = self.root.join("index.json.tmp");
        {
            let mut file = fs::File::create(&tmp).map_err(|error| format!("写索引失败：{error}"))?;
            file.write_all(text.as_bytes())
                .map_err(|error| format!("写索引失败：{error}"))?;
            file.sync_all().ok();
        }
        fs::rename(&tmp, self.index_path()).map_err(|error| format!("替换索引失败：{error}"))
    }

    /// 导入一份 xlsx：复制源文件 + 解析成登记位。
    pub fn import(
        &self,
        display_name: &str,
        bytes: &[u8],
        now_millis: i64,
    ) -> Result<Table, String> {
        self.ensure()?;
        let id = format!("{now_millis}-{}", random_suffix());
        let path = self.source_path(&id);
        fs::write(&path, bytes).map_err(|error| format!("保存原文件失败：{error}"))?;
        match parse_workbook(bytes, &id, display_name, now_millis) {
            Ok(table) => Ok(table),
            Err(error) => {
                let _ = fs::remove_file(path);
                Err(error)
            }
        }
    }

    /// 在手机上创建表格：先生成 xlsx，再按同一套解析得到登记位。
    pub fn create(&self, draft: &TableDraft, now_millis: i64) -> Result<Table, String> {
        let layout = draft.prepare()?;
        let bytes = create_workbook(&layout);
        self.import(&layout.name, &bytes, now_millis)
    }

    pub fn delete(&self, id: &str) -> Result<(), String> {
        let path = self.source_path(id);
        if path.exists() {
            fs::remove_file(path).map_err(|error| format!("删除源文件失败：{error}"))?;
        }
        Ok(())
    }

    pub fn source_bytes(&self, id: &str) -> Result<Vec<u8>, String> {
        fs::read(self.source_path(id)).map_err(|error| format!("读取原文件失败：{error}"))
    }

    pub fn export_to(&self, table: &Table, target: &Path) -> Result<usize, String> {
        let source = self.source_bytes(&table.id)?;
        let exported = crate::table::export_workbook(&source, table)?;
        fs::write(target, &exported).map_err(|error| format!("写导出文件失败：{error}"))?;
        Ok(exported.len())
    }
}

fn random_suffix() -> String {
    use std::time::{SystemTime, UNIX_EPOCH};
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.subsec_nanos())
        .unwrap_or(0);
    format!("{nanos:08x}")
}
