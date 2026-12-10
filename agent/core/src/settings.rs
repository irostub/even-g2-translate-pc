//! 앱 설정(토큰 제외). 토큰은 OS 자격 증명 저장소에 따로 둔다.

use serde::{Deserialize, Serialize};
use std::path::Path;

pub const DEFAULT_SERVER: &str = "https://g2t.nirobase.me";
pub const DEFAULT_HOTKEY: &str = "Ctrl+Shift+Space";

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Settings {
    pub server_url: String,
    pub hotkey: String,
    pub notify_success: bool,
}

impl Default for Settings {
    fn default() -> Self {
        Settings {
            server_url: DEFAULT_SERVER.to_string(),
            hotkey: DEFAULT_HOTKEY.to_string(),
            notify_success: false,
        }
    }
}

impl Settings {
    pub fn validate(&self) -> Result<(), String> {
        if crate::api::normalize_server_url(&self.server_url).is_none() {
            return Err("서버 주소는 https://로 시작해야 합니다(http://는 localhost만 가능)".to_string());
        }
        if self.hotkey.trim().is_empty() {
            return Err("단축키를 입력하세요".to_string());
        }
        Ok(())
    }

    /// 파일이 없거나 깨져 있으면 기본값.
    pub fn load(path: &Path) -> Settings {
        std::fs::read_to_string(path)
            .ok()
            .and_then(|s| serde_json::from_str::<Settings>(&s).ok())
            .unwrap_or_default()
    }

    pub fn save(&self, path: &Path) -> Result<(), String> {
        if let Some(dir) = path.parent() {
            std::fs::create_dir_all(dir)
                .map_err(|e| format!("설정 폴더를 만들지 못했습니다: {e}"))?;
        }
        let json = serde_json::to_string_pretty(self).map_err(|e| e.to_string())?;
        std::fs::write(path, json).map_err(|e| format!("설정을 저장하지 못했습니다: {e}"))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn defaults_are_valid() {
        assert!(Settings::default().validate().is_ok());
    }

    #[test]
    fn rejects_bad_server_and_empty_hotkey() {
        let mut s = Settings::default();
        s.server_url = "g2t.example.com".into();
        assert!(s.validate().is_err());
        s.server_url = "http://g2t.example.com".into();
        assert!(s.validate().is_err());
        s.server_url = "http://localhost:8080".into();
        assert!(s.validate().is_ok());
        let mut s = Settings::default();
        s.hotkey = "  ".into();
        assert!(s.validate().is_err());
    }

    #[test]
    fn load_falls_back_to_default_and_roundtrips() {
        let dir = std::env::temp_dir().join(format!("g2t-settings-test-{}", std::process::id()));
        let path = dir.join("settings.json");
        assert_eq!(Settings::load(&path), Settings::default());

        let s = Settings {
            server_url: "http://127.0.0.1:8080".into(),
            hotkey: "Ctrl+Alt+T".into(),
            notify_success: true,
        };
        s.save(&path).unwrap();
        assert_eq!(Settings::load(&path), s);

        std::fs::write(&path, "{ broken").unwrap();
        assert_eq!(Settings::load(&path), Settings::default());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn partial_json_uses_defaults_for_missing_fields() {
        let s: Settings = serde_json::from_str(r#"{"notifySuccess":true}"#).unwrap();
        assert!(s.notify_success);
        assert_eq!(s.hotkey, DEFAULT_HOTKEY);
    }
}
