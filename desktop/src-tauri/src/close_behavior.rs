use std::fs;
use std::path::{Path, PathBuf};

use crate::platform::fallback_logs_dir;

/// 点击桌面端主窗口关闭按钮（×）时的行为策略。
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub(crate) enum CloseBehavior {
    /// 每次弹窗询问（最小化到托盘 / 直接退出）
    Ask = 0,
    /// 直接隐藏主窗口到右下角系统托盘，保持后台任务运行
    Tray = 1,
    /// 优雅停止本地后端服务并直接退出程序
    Exit = 2,
}

impl CloseBehavior {
    pub(crate) fn parse_strict(raw: &str) -> Option<Self> {
        match raw.trim().to_ascii_lowercase().as_str() {
            "ask" => Some(Self::Ask),
            "tray" => Some(Self::Tray),
            "exit" => Some(Self::Exit),
            _ => None,
        }
    }

    pub(crate) fn parse_or_default(raw: &str) -> Self {
        Self::parse_strict(raw).unwrap_or(Self::Ask)
    }

    pub(crate) const fn from_u8(val: u8) -> Self {
        match val {
            1 => Self::Tray,
            2 => Self::Exit,
            _ => Self::Ask,
        }
    }

    pub(crate) const fn as_u8(self) -> u8 {
        self as u8
    }

    pub(crate) const fn as_str(self) -> &'static str {
        match self {
            Self::Ask => "ask",
            Self::Tray => "tray",
            Self::Exit => "exit",
        }
    }

    /// 当系统托盘不可用时，所有关闭策略统一降级为直接退出，避免隐藏窗口后无托盘入口唤回或退出。
    pub(crate) const fn effective_for_tray(self, tray_available: bool) -> Self {
        if tray_available {
            self
        } else {
            Self::Exit
        }
    }
}

pub(crate) fn desktop_pref_file(file_name: &str) -> PathBuf {
    if let Ok(exe) = std::env::current_exe() {
        if let Some(exe_dir) = exe.parent() {
            if exe_dir.join("app").join("zeqi.jar").is_file() {
                return exe_dir.join("data").join(file_name);
            }
        }
    }
    fallback_logs_dir()
        .parent()
        .map(|p| p.to_path_buf())
        .unwrap_or_else(|| PathBuf::from("."))
        .join(file_name)
}

fn close_behavior_file() -> PathBuf {
    desktop_pref_file("close-behavior.txt")
}

pub(crate) fn load_preferred_close_behavior() -> CloseBehavior {
    load_close_behavior_from(&close_behavior_file())
}

pub(crate) fn save_preferred_close_behavior(behavior: CloseBehavior) -> Result<(), String> {
    save_close_behavior_to(&close_behavior_file(), behavior)
}

fn load_close_behavior_from(path: &Path) -> CloseBehavior {
    fs::read_to_string(path)
        .map(|s| CloseBehavior::parse_or_default(&s))
        .unwrap_or(CloseBehavior::Ask)
}

fn save_close_behavior_to(path: &Path, behavior: CloseBehavior) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("无法创建配置目录: {e}"))?;
    }
    fs::write(path, behavior.as_str()).map_err(|e| format!("保存关闭行为配置失败: {e}"))
}

pub(crate) fn is_loopback_workbench_url(url: &tauri::Url) -> bool {
    let scheme = url.scheme();
    if scheme != "http" && scheme != "https" {
        return false;
    }
    matches!(url.host_str(), Some("127.0.0.1" | "localhost"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_strict_and_defaults_safely() {
        assert_eq!(CloseBehavior::parse_strict("ask"), Some(CloseBehavior::Ask));
        assert_eq!(CloseBehavior::parse_strict(" TRAY "), Some(CloseBehavior::Tray));
        assert_eq!(CloseBehavior::parse_strict("Exit"), Some(CloseBehavior::Exit));
        assert_eq!(CloseBehavior::parse_strict("invalid"), None);
        assert_eq!(CloseBehavior::parse_or_default("unknown"), CloseBehavior::Ask);
        assert_eq!(CloseBehavior::parse_or_default(""), CloseBehavior::Ask);

        for b in [CloseBehavior::Ask, CloseBehavior::Tray, CloseBehavior::Exit] {
            assert_eq!(CloseBehavior::from_u8(b.as_u8()), b);
            assert_eq!(CloseBehavior::parse_strict(b.as_str()), Some(b));
        }
    }

    #[test]
    fn round_trips_close_behavior_file() {
        let dir = std::env::temp_dir().join(format!("zeqi-close-pref-test-{}", std::process::id()));
        let file = dir.join("close-behavior.txt");
        let _ = fs::remove_dir_all(&dir);

        assert_eq!(load_close_behavior_from(&file), CloseBehavior::Ask);
        save_close_behavior_to(&file, CloseBehavior::Tray).expect("save tray");
        assert_eq!(load_close_behavior_from(&file), CloseBehavior::Tray);
        save_close_behavior_to(&file, CloseBehavior::Exit).expect("save exit");
        assert_eq!(load_close_behavior_from(&file), CloseBehavior::Exit);
        fs::write(&file, "corrupted").expect("write corrupted");
        assert_eq!(load_close_behavior_from(&file), CloseBehavior::Ask);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn recognizes_only_loopback_http_workbench_urls() {
        assert!(is_loopback_workbench_url(&tauri::Url::parse("http://127.0.0.1:9527/").unwrap()));
        assert!(is_loopback_workbench_url(&tauri::Url::parse("http://localhost:6866/env-config").unwrap()));
        assert!(!is_loopback_workbench_url(&tauri::Url::parse("tauri://localhost/index.html").unwrap()));
        assert!(!is_loopback_workbench_url(&tauri::Url::parse("http://tauri.localhost/").unwrap()));
        assert!(!is_loopback_workbench_url(&tauri::Url::parse("https://example.com/").unwrap()));
        assert!(!is_loopback_workbench_url(&tauri::Url::parse("about:blank").unwrap()));
    }

    #[test]
    fn falls_back_to_exit_when_tray_is_unavailable() {
        for b in [CloseBehavior::Ask, CloseBehavior::Tray, CloseBehavior::Exit] {
            assert_eq!(b.effective_for_tray(true), b);
            assert_eq!(b.effective_for_tray(false), CloseBehavior::Exit);
        }
    }
}
