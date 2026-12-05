use std::fs;
use std::path::PathBuf;

use crate::platform::fallback_logs_dir;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum DesktopTheme {
    Celadon,
    Whale,
    Light,
    Dark,
}

impl DesktopTheme {
    pub(crate) fn parse(raw: &str) -> Self {
        match raw.trim().to_ascii_lowercase().as_str() {
            "dark" => Self::Dark,
            "light" => Self::Light,
            "whale" => Self::Whale,
            _ => Self::Celadon,
        }
    }

    fn as_str(self) -> &'static str {
        match self {
            Self::Celadon => "celadon",
            Self::Whale => "whale",
            Self::Light => "light",
            Self::Dark => "dark",
        }
    }

    /// Windows COLORREF (0x00BBGGRR)
    const fn caption_colorref(self) -> u32 {
        match self {
            // 宋瓷天青画布 #EBF0EC
            Self::Celadon => rgb_to_colorref(0xEB, 0xF0, 0xEC),
            // 大肥鱼海雾浅蓝画布 #EBF2FA
            Self::Whale => rgb_to_colorref(0xEB, 0xF2, 0xFA),
            // 经典冷灰画布 #E9EEF5
            Self::Light => rgb_to_colorref(0xE9, 0xEE, 0xF5),
            // 深邃冷炭画布 #080B11
            Self::Dark => rgb_to_colorref(0x08, 0x0B, 0x11),
        }
    }

    const fn text_colorref(self) -> u32 {
        match self {
            Self::Celadon => rgb_to_colorref(0x1E, 0x2B, 0x27),
            Self::Whale => rgb_to_colorref(0x1E, 0x25, 0x43),
            Self::Light => rgb_to_colorref(0x0F, 0x17, 0x2A),
            Self::Dark => rgb_to_colorref(0xF1, 0xF5, 0xF9),
        }
    }

    const fn border_colorref(self) -> u32 {
        match self {
            Self::Celadon => rgb_to_colorref(0xD2, 0xDD, 0xD5),
            Self::Whale => rgb_to_colorref(0xCB, 0xDC, 0xEF),
            Self::Light => rgb_to_colorref(0xD7, 0xE0, 0xEC),
            Self::Dark => rgb_to_colorref(0x26, 0x2E, 0x3F),
        }
    }

    const fn is_dark(self) -> bool {
        matches!(self, Self::Dark)
    }
}

const fn rgb_to_colorref(r: u8, g: u8, b: u8) -> u32 {
    (r as u32) | ((g as u32) << 8) | ((b as u32) << 16)
}

fn theme_pref_file() -> PathBuf {
    if let Ok(exe) = std::env::current_exe() {
        if let Some(exe_dir) = exe.parent() {
            if exe_dir.join("app").join("zeqi.jar").is_file() {
                return exe_dir.join("data").join("window-theme.txt");
            }
        }
    }
    fallback_logs_dir()
        .parent()
        .map(|p| p.to_path_buf())
        .unwrap_or_else(|| PathBuf::from("."))
        .join("window-theme.txt")
}

pub(crate) fn load_preferred_window_theme() -> DesktopTheme {
    fs::read_to_string(theme_pref_file())
        .map(|s| DesktopTheme::parse(&s))
        .unwrap_or(DesktopTheme::Celadon)
}

pub(crate) fn save_preferred_window_theme(theme: DesktopTheme) {
    let path = theme_pref_file();
    if let Some(parent) = path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    let _ = fs::write(path, theme.as_str());
}

pub(crate) fn apply_window_theme(win: &tauri::WebviewWindow, theme: DesktopTheme) {
    let _ = win.set_theme(Some(if theme.is_dark() {
        tauri::Theme::Dark
    } else {
        tauri::Theme::Light
    }));

    #[cfg(windows)]
    {
        use std::ffi::c_void;
        use windows_sys::Win32::Graphics::Dwm::DwmSetWindowAttribute;

        const DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1: u32 = 19;
        const DWMWA_USE_IMMERSIVE_DARK_MODE: u32 = 20;
        const DWMWA_BORDER_COLOR: u32 = 34;
        const DWMWA_CAPTION_COLOR: u32 = 35;
        const DWMWA_TEXT_COLOR: u32 = 36;

        if let Ok(hwnd) = win.hwnd() {
            let raw_hwnd = hwnd.0 as windows_sys::Win32::Foundation::HWND;
            let dark_flag: u32 = if theme.is_dark() { 1 } else { 0 };
            let caption_color: u32 = theme.caption_colorref();
            let text_color: u32 = theme.text_colorref();
            let border_color: u32 = theme.border_colorref();

            unsafe {
                let hr = DwmSetWindowAttribute(
                    raw_hwnd,
                    DWMWA_USE_IMMERSIVE_DARK_MODE,
                    &dark_flag as *const u32 as *const c_void,
                    std::mem::size_of::<u32>() as u32,
                );
                if hr != 0 {
                    let _ = DwmSetWindowAttribute(
                        raw_hwnd,
                        DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1,
                        &dark_flag as *const u32 as *const c_void,
                        std::mem::size_of::<u32>() as u32,
                    );
                }
                let _ = DwmSetWindowAttribute(
                    raw_hwnd,
                    DWMWA_CAPTION_COLOR,
                    &caption_color as *const u32 as *const c_void,
                    std::mem::size_of::<u32>() as u32,
                );
                let _ = DwmSetWindowAttribute(
                    raw_hwnd,
                    DWMWA_TEXT_COLOR,
                    &text_color as *const u32 as *const c_void,
                    std::mem::size_of::<u32>() as u32,
                );
                let _ = DwmSetWindowAttribute(
                    raw_hwnd,
                    DWMWA_BORDER_COLOR,
                    &border_color as *const u32 as *const c_void,
                    std::mem::size_of::<u32>() as u32,
                );
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::DesktopTheme;

    #[test]
    fn desktop_theme_parses_and_encodes_win32_bgr_colorref() {
        assert_eq!(DesktopTheme::parse("celadon"), DesktopTheme::Celadon);
        assert_eq!(DesktopTheme::parse("WHALE"), DesktopTheme::Whale);
        assert_eq!(DesktopTheme::parse("LIGHT"), DesktopTheme::Light);
        assert_eq!(DesktopTheme::parse("dark"), DesktopTheme::Dark);
        assert_eq!(DesktopTheme::parse("unknown"), DesktopTheme::Celadon);

        // Windows COLORREF 采用 0x00BBGGRR 字节序
        assert_eq!(DesktopTheme::Celadon.caption_colorref(), 0x00EC_F0EB);
        assert_eq!(DesktopTheme::Whale.caption_colorref(), 0x00FA_F2EB);
        assert_eq!(DesktopTheme::Light.caption_colorref(), 0x00F5_EEE9);
        assert_eq!(DesktopTheme::Dark.caption_colorref(), 0x0011_0B08);
        assert!(DesktopTheme::Dark.is_dark());
        assert!(!DesktopTheme::Celadon.is_dark());
        assert!(!DesktopTheme::Whale.is_dark());
    }
}
