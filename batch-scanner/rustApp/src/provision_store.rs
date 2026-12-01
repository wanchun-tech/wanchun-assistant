//! 配网设置与记录：都落在应用私有目录，JSON 一份一个文件。
//!
//! 记录新的在前、最多 1000 条（与 Kotlin 版同一口径）。

use crate::provision::{add_record, Record, MAX_RECORDS};
use serde::{Deserialize, Serialize};
use std::fs;
use std::path::{Path, PathBuf};

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Settings {
    pub ssid: String,
    pub password: String,
    pub concurrency: usize,
    pub retry_once: bool,
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            ssid: String::new(),
            password: String::new(),
            concurrency: 5,
            retry_once: true,
        }
    }
}

pub struct ProvStore {
    root: PathBuf,
}

impl ProvStore {
    pub fn new(root: impl Into<PathBuf>) -> Self {
        Self { root: root.into() }
    }

    /// Android 上是 `files/provision`。
    pub fn root(&self) -> &Path {
        &self.root
    }

    fn settings_path(&self) -> PathBuf {
        self.root.join("settings.json")
    }

    fn history_path(&self) -> PathBuf {
        self.root.join("history.json")
    }

    pub fn settings(&self) -> Settings {
        fs::read_to_string(self.settings_path())
            .ok()
            .and_then(|text| serde_json::from_str(&text).ok())
            .map(|settings: Settings| Settings {
                concurrency: settings.concurrency.clamp(1, 5),
                ..settings
            })
            .unwrap_or_default()
    }

    pub fn save_settings(&self, settings: &Settings) -> Result<(), String> {
        fs::create_dir_all(&self.root).map_err(|error| format!("创建目录失败：{error}"))?;
        let text = serde_json::to_string_pretty(settings).map_err(|error| error.to_string())?;
        fs::write(self.settings_path(), text).map_err(|error| format!("保存设置失败：{error}"))
    }

    pub fn history(&self) -> Vec<Record> {
        fs::read_to_string(self.history_path())
            .ok()
            .and_then(|text| serde_json::from_str::<Vec<Record>>(&text).ok())
            .unwrap_or_default()
    }

    pub fn add_record(&self, record: Record) -> Result<Vec<Record>, String> {
        let mut history = self.history();
        add_record(&mut history, record);
        fs::create_dir_all(&self.root).map_err(|error| format!("创建目录失败：{error}"))?;
        let text = serde_json::to_string_pretty(&history).map_err(|error| error.to_string())?;
        fs::write(self.history_path(), text).map_err(|error| format!("保存记录失败：{error}"))?;
        Ok(history)
    }

    pub fn clear_history(&self) -> Result<(), String> {
        if self.history_path().exists() {
            fs::remove_file(self.history_path()).map_err(|error| format!("清空记录失败：{error}"))?;
        }
        Ok(())
    }

    pub fn clear_wifi(&self) -> Result<(), String> {
        let mut settings = self.settings();
        settings.ssid.clear();
        settings.password.clear();
        self.save_settings(&settings)
    }
}

pub const HISTORY_LIMIT: usize = MAX_RECORDS;
