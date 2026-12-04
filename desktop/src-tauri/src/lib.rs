mod updater;

use serde::Serialize;
use std::fs::{self, OpenOptions};
use std::io::{Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Emitter, Manager, Url, WebviewUrl, WebviewWindowBuilder, WindowEvent};

#[cfg(windows)]
use std::os::windows::io::AsRawHandle;
#[cfg(windows)]
use std::os::windows::process::CommandExt;

#[cfg(windows)]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

const DEFAULT_PORT: u16 = 9527;
const HEALTH_POLL_TIMEOUT_SECS: u64 = 55;
const GRACEFUL_SHUTDOWN_TIMEOUT_MS: u64 = 5_000;

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct StartupState {
    phase: String,
    message: String,
    log_tail: String,
    port: u16,
    logs_dir: String,
}

#[derive(Clone, Debug)]
struct LaunchLayout {
    mode: &'static str,
    work_dir: PathBuf,
    jar_path: PathBuf,
    java_exe: PathBuf,
    runtime_dir: Option<PathBuf>,
    data_dir: Option<PathBuf>,
    template_db: Option<PathBuf>,
    logs_dir: PathBuf,
    launcher_log: PathBuf,
}

#[cfg(windows)]
struct WinJobGuard {
    handle: windows_sys::Win32::Foundation::HANDLE,
}

#[cfg(windows)]
unsafe impl Send for WinJobGuard {}
#[cfg(windows)]
unsafe impl Sync for WinJobGuard {}

#[cfg(windows)]
impl WinJobGuard {
    fn create() -> Option<Self> {
        use windows_sys::Win32::System::JobObjects::{
            CreateJobObjectW, JobObjectExtendedLimitInformation, SetInformationJobObject,
            JOBOBJECT_EXTENDED_LIMIT_INFORMATION, JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE,
        };
        unsafe {
            let handle = CreateJobObjectW(std::ptr::null(), std::ptr::null());
            if handle.is_null() {
                return None;
            }
            let mut info: JOBOBJECT_EXTENDED_LIMIT_INFORMATION = std::mem::zeroed();
            info.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
            let ok = SetInformationJobObject(
                handle,
                JobObjectExtendedLimitInformation,
                &info as *const _ as *const _,
                std::mem::size_of::<JOBOBJECT_EXTENDED_LIMIT_INFORMATION>() as u32,
            );
            if ok == 0 {
                windows_sys::Win32::Foundation::CloseHandle(handle);
                return None;
            }
            Some(Self { handle })
        }
    }

    fn assign(&self, child: &Child) {
        use windows_sys::Win32::System::JobObjects::AssignProcessToJobObject;
        unsafe {
            let raw = child.as_raw_handle();
            let _ = AssignProcessToJobObject(self.handle, raw as _);
        }
    }
}

#[cfg(windows)]
impl Drop for WinJobGuard {
    fn drop(&mut self) {
        unsafe {
            windows_sys::Win32::Foundation::CloseHandle(self.handle);
        }
    }
}

struct BackendHandle {
    child: Option<Child>,
    port: u16,
    shutdown_token: String,
    #[cfg(windows)]
    _job: Option<WinJobGuard>,
}

struct AppState {
    layout: Mutex<Option<LaunchLayout>>,
    backend: Mutex<Option<BackendHandle>>,
    startup: Mutex<StartupState>,
    splash_url: Mutex<Option<Url>>,
    quitting: Arc<AtomicBool>,
}

impl AppState {
    fn new() -> Self {
        Self {
            layout: Mutex::new(None),
            backend: Mutex::new(None),
            startup: Mutex::new(StartupState {
                phase: "starting".into(),
                message: "正在初始化择栖桌面环境…".into(),
                log_tail: String::new(),
                port: DEFAULT_PORT,
                logs_dir: String::new(),
            }),
            splash_url: Mutex::new(None),
            quitting: Arc::new(AtomicBool::new(false)),
        }
    }
}

#[tauri::command]
fn get_startup_state(state: tauri::State<'_, AppState>) -> StartupState {
    state.startup.lock().map(|g| g.clone()).unwrap_or(StartupState {
        phase: "starting".into(),
        message: "正在唤醒本地服务引擎…".into(),
        log_tail: String::new(),
        port: DEFAULT_PORT,
        logs_dir: String::new(),
    })
}

#[tauri::command]
fn open_logs_dir(app: AppHandle) -> Result<(), String> {
    let state = app.state::<AppState>();
    let dir = state
        .layout
        .lock()
        .ok()
        .and_then(|g| g.as_ref().map(|l| l.logs_dir.clone()))
        .unwrap_or_else(|| fallback_logs_dir());
    let _ = fs::create_dir_all(&dir);
    open_path_in_os(&dir)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum DesktopTheme {
    Celadon,
    Whale,
    Light,
    Dark,
}

impl DesktopTheme {
    fn parse(raw: &str) -> Self {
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

fn load_preferred_window_theme() -> DesktopTheme {
    fs::read_to_string(theme_pref_file())
        .map(|s| DesktopTheme::parse(&s))
        .unwrap_or(DesktopTheme::Celadon)
}

fn save_preferred_window_theme(theme: DesktopTheme) {
    let path = theme_pref_file();
    if let Some(parent) = path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    let _ = fs::write(path, theme.as_str());
}

fn apply_window_theme(win: &tauri::WebviewWindow, theme: DesktopTheme) {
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

#[tauri::command]
fn set_window_theme(app: AppHandle, theme: String) {
    let parsed = DesktopTheme::parse(&theme);
    if let Some(win) = app.get_webview_window("main") {
        apply_window_theme(&win, parsed);
    }
    save_preferred_window_theme(parsed);
}

#[tauri::command]
fn retry_backend(app: AppHandle) -> Result<(), String> {
    // 重试时保留启动页窗口，不能隐藏或跳转 about:blank，确保用户能持续看到进度/错误与重试按钮
    stop_backend_gracefully(&app, false);
    spawn_backend_worker(app);
    Ok(())
}

fn fallback_logs_dir() -> PathBuf {
    std::env::current_exe()
        .ok()
        .and_then(|p| p.parent().map(|d| d.join("data").join("logs")))
        .unwrap_or_else(|| PathBuf::from("."))
}

fn open_path_in_os(path: &Path) -> Result<(), String> {
    #[cfg(windows)]
    {
        Command::new("explorer")
            .arg(path)
            .spawn()
            .map_err(|e| format!("无法打开目录: {e}"))?;
        Ok(())
    }
    #[cfg(target_os = "macos")]
    {
        Command::new("open")
            .arg(path)
            .spawn()
            .map_err(|e| format!("无法打开目录: {e}"))?;
        Ok(())
    }
    #[cfg(all(unix, not(target_os = "macos")))]
    {
        Command::new("xdg-open")
            .arg(path)
            .spawn()
            .map_err(|e| format!("无法打开目录: {e}"))?;
        Ok(())
    }
}

fn open_external_url(url: &str) {
    let parsed = match Url::parse(url) {
        Ok(u) if u.scheme() == "http" || u.scheme() == "https" => u,
        _ => return,
    };
    let safe_url = parsed.as_str();

    #[cfg(windows)]
    {
        use std::ffi::OsStr;
        use std::os::windows::ffi::OsStrExt;
        use windows_sys::Win32::UI::Shell::ShellExecuteW;
        use windows_sys::Win32::UI::WindowsAndMessaging::SW_SHOWNORMAL;

        let verb: Vec<u16> = OsStr::new("open")
            .encode_wide()
            .chain(std::iter::once(0))
            .collect();
        let target: Vec<u16> = OsStr::new(safe_url)
            .encode_wide()
            .chain(std::iter::once(0))
            .collect();
        unsafe {
            ShellExecuteW(
                std::ptr::null_mut(),
                verb.as_ptr(),
                target.as_ptr(),
                std::ptr::null(),
                std::ptr::null(),
                SW_SHOWNORMAL,
            );
        }
    }
    #[cfg(target_os = "macos")]
    {
        let _ = Command::new("open").arg(safe_url).spawn();
    }
    #[cfg(all(unix, not(target_os = "macos")))]
    {
        let _ = Command::new("xdg-open").arg(safe_url).spawn();
    }
}

fn generate_shutdown_token() -> String {
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let pid = std::process::id() as u128;
    let stack_addr = (&nanos as *const u128) as usize as u128;
    let mix1 = nanos ^ (pid.wrapping_mul(0x9E37_79B9_7F4A_7C15));
    let mix2 = stack_addr.wrapping_mul(0xBF58_476D_1CE4_E5B9) ^ (nanos >> 17);
    format!("{:016x}{:016x}", mix1 as u64, mix2 as u64)
}

fn rotate_launcher_log(log_path: &Path) {
    if let Some(parent) = log_path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    if log_path.is_file() {
        let prev = log_path.with_file_name("launcher.prev.log");
        let _ = fs::remove_file(&prev);
        let _ = fs::rename(log_path, &prev);
    }
}

fn append_launcher_log(log_path: &Path, line: &str) {
    if let Some(parent) = log_path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    if let Ok(mut f) = OpenOptions::new().create(true).append(true).open(log_path) {
        let secs = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_secs())
            .unwrap_or(0);
        let _ = writeln!(f, "[launcher ts={}] {}", secs, line);
    }
}

fn read_log_tail(log_path: &Path, max_lines: usize) -> String {
    let content = match fs::read_to_string(log_path) {
        Ok(c) => c,
        Err(_) => return String::new(),
    };
    let lines: Vec<&str> = content.lines().collect();
    let start = lines.len().saturating_sub(max_lines);
    lines[start..].join("\n")
}

const FALLBACK_PORTS: &[u16] = &[19527, 29527, 39527];

fn is_port_available(port: u16) -> bool {
    if port == 0 {
        return false;
    }
    let addr = SocketAddr::from(([127, 0, 0, 1], port));
    // 先探测 127.0.0.1 是否有现有监听（覆盖 0.0.0.0 与 127.0.0.1 监听，且不触发 Windows 防火墙弹窗）
    if TcpStream::connect_timeout(&addr, Duration::from_millis(50)).is_ok() {
        return false;
    }
    // 再验证本地回环绑定（过滤 Windows Hyper-V 保留端口段或独占占用）
    TcpListener::bind(("127.0.0.1", port)).is_ok()
}

fn choose_available_port_with_candidates(
    preferred: u16,
    fallbacks: &[u16],
    env_override: Option<u16>,
) -> u16 {
    if let Some(p) = env_override {
        if is_port_available(p) {
            return p;
        }
    }
    if is_port_available(preferred) {
        return preferred;
    }
    for &candidate in fallbacks {
        if candidate != preferred && is_port_available(candidate) {
            return candidate;
        }
    }
    TcpListener::bind(("127.0.0.1", 0))
        .ok()
        .and_then(|l| l.local_addr().ok().map(|a| a.port()))
        .unwrap_or(preferred)
}

fn choose_available_port(preferred: u16) -> u16 {
    let env_override = std::env::var("ZEQI_PORT")
        .ok()
        .and_then(|s| s.trim().parse::<u16>().ok())
        .filter(|&p| p > 0);
    choose_available_port_with_candidates(preferred, FALLBACK_PORTS, env_override)
}

fn parse_health_response_version(raw: &str) -> Option<String> {
    let (head, body) = raw.split_once("\r\n\r\n").or_else(|| raw.split_once("\n\n"))?;
    if !head.contains(" 200 ") {
        return None;
    }
    let json_start = body.find('{')?;
    let json_end = body.rfind('}')?;
    if json_end < json_start {
        return None;
    }
    let val: serde_json::Value = serde_json::from_str(&body[json_start..=json_end]).ok()?;
    if val.get("status").and_then(|v| v.as_str()) != Some("UP") {
        return None;
    }
    if val.get("service").and_then(|v| v.as_str()) != Some("ZeQi") {
        return None;
    }
    if val.get("ready").and_then(|v| v.as_bool()) == Some(false) {
        return None;
    }
    Some(
        val.get("version")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim()
            .to_string(),
    )
}

fn http_check_health_version(port: u16) -> Option<String> {
    let addr: SocketAddr = ([127, 0, 0, 1], port).into();
    let mut stream = TcpStream::connect_timeout(&addr, Duration::from_millis(350)).ok()?;
    let _ = stream.set_read_timeout(Some(Duration::from_millis(600)));
    let _ = stream.set_write_timeout(Some(Duration::from_millis(400)));
    let req = format!(
        "GET /api/health HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nConnection: close\r\n\r\n"
    );
    if stream.write_all(req.as_bytes()).is_err() {
        return None;
    }
    let mut data = Vec::with_capacity(1024);
    let mut chunk = [0u8; 512];
    while data.len() < 4096 {
        match stream.read(&mut chunk) {
            Ok(0) => break,
            Ok(n) => data.extend_from_slice(&chunk[..n]),
            Err(_) => break,
        }
    }
    if data.is_empty() {
        return None;
    }
    let text = String::from_utf8_lossy(&data);
    parse_health_response_version(&text)
}

fn http_post_shutdown(port: u16, token: &str) -> bool {
    let addr: SocketAddr = ([127, 0, 0, 1], port).into();
    let Ok(mut stream) = TcpStream::connect_timeout(&addr, Duration::from_millis(500)) else {
        return false;
    };
    let _ = stream.set_read_timeout(Some(Duration::from_millis(1200)));
    let _ = stream.set_write_timeout(Some(Duration::from_millis(500)));
    let req = format!(
        "POST /api/system/shutdown HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nX-ZeQi-Shutdown-Token: {token}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
    );
    if stream.write_all(req.as_bytes()).is_err() {
        return false;
    }
    let mut buf = [0u8; 256];
    match stream.read(&mut buf) {
        Ok(n) if n > 0 => String::from_utf8_lossy(&buf[..n]).contains(" 200 "),
        _ => false,
    }
}

fn find_java_executable(runtime_dir: Option<&Path>, repo_root: Option<&Path>) -> Option<PathBuf> {
    let candidates_in = |base: &Path| -> Vec<PathBuf> {
        #[cfg(windows)]
        {
            vec![
                base.join("bin").join("javaw.exe"),
                base.join("bin").join("java.exe"),
            ]
        }
        #[cfg(not(windows))]
        {
            vec![base.join("bin").join("java")]
        }
    };

    // 1. 便携内置精简 JRE（优先级最高）
    if let Some(rt) = runtime_dir {
        for cand in candidates_in(&rt.join("jre")) {
            if cand.is_file() {
                return Some(cand);
            }
        }
    }

    // 2. 环境变量 JAVA_HOME
    if let Ok(java_home) = std::env::var("JAVA_HOME") {
        let trimmed = java_home.trim();
        if !trimmed.is_empty() {
            for cand in candidates_in(Path::new(trimmed)) {
                if cand.is_file() {
                    return Some(cand);
                }
            }
        }
    }

    // 3. 开发仓库外层 ../.tools/jdk21/*
    if let Some(root) = repo_root {
        if let Some(parent) = root.parent() {
            let jdk_dir = parent.join(".tools").join("jdk21");
            if let Ok(entries) = fs::read_dir(&jdk_dir) {
                for entry in entries.flatten() {
                    for cand in candidates_in(&entry.path()) {
                        if cand.is_file() {
                            return Some(cand);
                        }
                    }
                }
            }
        }
    }

    // 4. PATH 兜底
    #[cfg(windows)]
    {
        if let Ok(path_env) = std::env::var("PATH") {
            for entry in std::env::split_paths(&path_env) {
                let javaw = entry.join("javaw.exe");
                if javaw.is_file() {
                    return Some(javaw);
                }
                let java = entry.join("java.exe");
                if java.is_file() {
                    return Some(java);
                }
            }
        }
    }
    #[cfg(not(windows))]
    {
        if let Ok(path_env) = std::env::var("PATH") {
            for entry in std::env::split_paths(&path_env) {
                let java = entry.join("java");
                if java.is_file() {
                    return Some(java);
                }
            }
        }
    }

    None
}

fn find_repo_jar(repo_root: &Path) -> Option<PathBuf> {
    let libs = repo_root.join("build").join("libs");
    let current_version_jar = libs.join(format!("zeqi-{}.jar", env!("CARGO_PKG_VERSION")));
    if current_version_jar.is_file() {
        return Some(current_version_jar);
    }
    let mut candidates: Vec<(SystemTime, PathBuf)> = Vec::new();
    if let Ok(entries) = fs::read_dir(&libs) {
        for entry in entries.flatten() {
            let p = entry.path();
            if p.extension().and_then(|e| e.to_str()) == Some("jar") {
                let name = p.file_name().and_then(|n| n.to_str()).unwrap_or("");
                if !name.ends_with("-plain.jar") {
                    let modified = p
                        .metadata()
                        .and_then(|m| m.modified())
                        .unwrap_or(UNIX_EPOCH);
                    candidates.push((modified, p));
                }
            }
        }
    }
    candidates.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| b.1.cmp(&a.1)));
    candidates.into_iter().next().map(|(_, p)| p)
}

fn discover_launch_layout() -> Result<LaunchLayout, String> {
    let exe_dir = std::env::current_exe()
        .map_err(|e| format!("无法获取当前可执行文件路径: {e}"))?
        .parent()
        .ok_or_else(|| "无法解析程序所在目录".to_string())?
        .to_path_buf();

    // 1. 便携分发目录：<exe_dir>/app/zeqi.jar
    let portable_jar = exe_dir.join("app").join("zeqi.jar");
    if portable_jar.is_file() {
        let runtime_dir = exe_dir.join("runtime");
        let data_dir = exe_dir.join("data");
        let logs_dir = data_dir.join("logs");
        let template_db = exe_dir.join("app").join("template").join("zeqi.db");
        let java_exe = find_java_executable(Some(&runtime_dir), None).ok_or_else(|| {
            format!(
                "未找到 Java 21 运行时（已检查 {} 与系统 JAVA_HOME）。请确认安装包 runtime/jre 目录完整。",
                runtime_dir.join("jre").display()
            )
        })?;
        return Ok(LaunchLayout {
            mode: "PORTABLE",
            work_dir: exe_dir.clone(),
            jar_path: portable_jar,
            java_exe,
            runtime_dir: Some(runtime_dir),
            data_dir: Some(data_dir),
            template_db: template_db.is_file().then_some(template_db),
            launcher_log: logs_dir.join("launcher.log"),
            logs_dir,
        });
    }

    // 2. 开发调试模式：从 exe 目录或当前目录向上寻找源码仓库根目录
    let mut probe = Some(exe_dir.as_path());
    while let Some(dir) = probe {
        if dir.join("build.gradle.kts").is_file() {
            let jar_path = find_repo_jar(dir).ok_or_else(|| {
                format!(
                    "开发模式下未找到后端 JAR（请先在仓库目录执行 gradlew bootJar）：{}",
                    dir.join("build").join("libs").display()
                )
            })?;
            let runtime_opt = dir.join("runtime");
            let runtime_dir = runtime_opt.is_dir().then_some(runtime_opt);
            let java_exe = find_java_executable(runtime_dir.as_deref(), Some(dir))
                .ok_or_else(|| "未找到 JDK/JRE 21，请配置 JAVA_HOME 或保留 ../.tools/jdk21".to_string())?;
            let logs_dir = dir.join("target").join("logs");
            return Ok(LaunchLayout {
                mode: "DEV_REPO",
                work_dir: dir.to_path_buf(),
                jar_path,
                java_exe,
                runtime_dir,
                data_dir: None,
                template_db: None,
                launcher_log: logs_dir.join("launcher.log"),
                logs_dir,
            });
        }
        probe = dir.parent();
    }

    Err(format!(
        "未找到择栖核心程序 app/zeqi.jar（当前目录: {}），请重新解压完整分发包。",
        exe_dir.display()
    ))
}

fn update_startup_state(app: &AppHandle, next: StartupState) {
    if let Ok(mut guard) = app.state::<AppState>().startup.lock() {
        *guard = next.clone();
    }
    let _ = app.emit("startup-state", next);
}

fn stop_backend_gracefully(app: &AppHandle, detach_webview: bool) {
    let handle_opt = app.state::<AppState>().backend.lock().ok().and_then(|mut g| g.take());
    let Some(mut handle) = handle_opt else {
        return;
    };

    let log_path = app
        .state::<AppState>()
        .layout
        .lock()
        .ok()
        .and_then(|g| g.as_ref().map(|l| l.launcher_log.clone()));

    if let Some(ref lp) = log_path {
        append_launcher_log(
            lp,
            &format!("收到退出信号，向 127.0.0.1:{} 发送优雅停机请求", handle.port),
        );
    }

    // 仅在真正退出应用时断开主工作台 WebView 的 SSE 长连接；retry_backend 必须保留启动页以展示重试进度与错误信息
    if detach_webview {
        if let Some(win) = app.get_webview_window("main") {
            let _ = win.hide();
            if let Ok(blank) = Url::parse("about:blank") {
                let _ = win.navigate(blank);
            }
        }
    }

    let _ = http_post_shutdown(handle.port, &handle.shutdown_token);

    if let Some(mut child) = handle.child.take() {
        let deadline = Instant::now() + Duration::from_millis(GRACEFUL_SHUTDOWN_TIMEOUT_MS);
        let mut exited_cleanly = false;
        while Instant::now() < deadline {
            match child.try_wait() {
                Ok(Some(status)) => {
                    exited_cleanly = true;
                    if let Some(ref lp) = log_path {
                        append_launcher_log(lp, &format!("后端进程已优雅退出: {}", status));
                    }
                    break;
                }
                Ok(None) => std::thread::sleep(Duration::from_millis(120)),
                Err(_) => break,
            }
        }
        if !exited_cleanly {
            if let Some(ref lp) = log_path {
                append_launcher_log(lp, "优雅停机超时，强制结束后端子进程树");
            }
            #[cfg(windows)]
            {
                let pid = child.id().to_string();
                let _ = Command::new("taskkill")
                    .args(["/PID", &pid, "/T", "/F"])
                    .creation_flags(CREATE_NO_WINDOW)
                    .output();
            }
            let _ = child.kill();
            let _ = child.wait();
        }
    }
}

fn spawn_backend_worker(app: AppHandle) {
    std::thread::spawn(move || {
        if let Ok(exe) = std::env::current_exe() {
            if let Some(work) = exe.parent() {
                let data = work.join("data");
                if updater::has_update_journal(&data) {
                    let logs = data.join("logs");
                    update_startup_state(&app, StartupState {
                        phase: "updating".into(),
                        message: "正在恢复上一次中断的更新…".into(),
                        log_tail: String::new(),
                        port: DEFAULT_PORT,
                        logs_dir: logs.display().to_string(),
                    });
                    if let Err(err) = updater::recover_interrupted_update(work, &data) {
                        show_update_recovery_error(&app, &logs, &err);
                        return;
                    }
                }
            }
        }
        let mut layout = match discover_launch_layout() {
            Ok(l) => l,
            Err(err) => {
                let fallback_dir = fallback_logs_dir();
                let log_file = fallback_dir.join("launcher.log");
                append_launcher_log(&log_file, &format!("布局探测失败: {err}"));
                update_startup_state(
                    &app,
                    StartupState {
                        phase: "error".into(),
                        message: err,
                        log_tail: read_log_tail(&log_file, 25),
                        port: DEFAULT_PORT,
                        logs_dir: fallback_dir.display().to_string(),
                    },
                );
                return;
            }
        };

        rotate_launcher_log(&layout.launcher_log);
        append_launcher_log(
            &layout.launcher_log,
            &format!(
                "启动择栖桌面壳 mode={} work_dir={} jar={} java={}",
                layout.mode,
                layout.work_dir.display(),
                layout.jar_path.display(),
                layout.java_exe.display()
            ),
        );

        if let Ok(mut guard) = app.state::<AppState>().layout.lock() {
            *guard = Some(layout.clone());
        }

        // 便携模式下启动后端前检查并应用已验签的待定更新（支持立即重启与下次启动两种模式）
        let mut active_update_tx: Option<updater::AppliedUpdateTx> = None;
        if layout.mode == "PORTABLE" {
            if let Some(ref data_dir) = layout.data_dir {
                if updater::has_pending_update(data_dir) {
                    append_launcher_log(
                        &layout.launcher_log,
                        "检测到待应用更新票据，开始二次验签与原子替换…",
                    );
                    update_startup_state(
                        &app,
                        StartupState {
                            phase: "updating".into(),
                            message: "正在校验数字签名并应用择栖新版本…".into(),
                            log_tail: String::new(),
                            port: DEFAULT_PORT,
                            logs_dir: layout.logs_dir.display().to_string(),
                        },
                    );
                    match updater::apply_pending_update(
                        &layout.work_dir,
                        data_dir,
                        env!("CARGO_PKG_VERSION"),
                        &updater::PRODUCTION_PUBLIC_KEY,
                    ) {
                        Ok(Some(tx)) => {
                            append_launcher_log(
                                &layout.launcher_log,
                                &format!(
                                    "已完成组件原子替换（v{} -> v{}），准备拉起新版后端进行健康自检",
                                    tx.from_version, tx.target_version
                                ),
                            );
                            // 运行时入口或模板库可能随组件一起变更。
                            match discover_launch_layout() {
                                Ok(next) => layout = next,
                                Err(err) => {
                                    rollback_and_restart(app, &layout, tx, &err);
                                    return;
                                }
                            }
                            active_update_tx = Some(tx);
                        }
                        Ok(None) => {}
                        Err(err) => {
                            if updater::has_update_journal(data_dir) {
                                show_update_recovery_error(&app, &layout.logs_dir, &err);
                                return;
                            }
                            append_launcher_log(
                                &layout.launcher_log,
                                &format!("应用待定更新未通过校验，已保留现有版本继续启动: {err}"),
                            );
                        }
                    }
                }
            }
        }

        let port = choose_available_port(DEFAULT_PORT);
        if port != DEFAULT_PORT {
            append_launcher_log(
                &layout.launcher_log,
                &format!(
                    "首选端口 {} 不可用，已自动切换至空闲端口 {}",
                    DEFAULT_PORT, port
                ),
            );
        }
        let shutdown_token = generate_shutdown_token();

        let starting_msg = match active_update_tx.as_ref() {
            Some(tx) => format!("正在启动择栖 v{} 并验证服务健康…", tx.target_version),
            None => format!("正在启动择栖后端引擎（127.0.0.1:{}）…", port),
        };
        update_startup_state(
            &app,
            StartupState {
                phase: if active_update_tx.is_some() { "updating".into() } else { "starting".into() },
                message: starting_msg,
                log_tail: String::new(),
                port,
                logs_dir: layout.logs_dir.display().to_string(),
            },
        );

        let (log_file, err_file) = match OpenOptions::new()
            .create(true)
            .append(true)
            .open(&layout.launcher_log)
            .and_then(|file| file.try_clone().map(|stderr| (file, stderr)))
        {
            Ok(f) => f,
            Err(e) => {
                if let Some(tx) = active_update_tx.take() {
                    rollback_and_restart(app, &layout, tx, &format!("无法写入启动日志: {e}"));
                    return;
                }
                update_startup_state(
                    &app,
                    StartupState {
                        phase: "error".into(),
                        message: format!("无法写入启动日志文件（请检查目录写入权限）: {e}"),
                        log_tail: String::new(),
                        port,
                        logs_dir: layout.logs_dir.display().to_string(),
                    },
                );
                return;
            }
        };

        let mut cmd = Command::new(&layout.java_exe);
        cmd.current_dir(&layout.work_dir)
            .arg("-Dfile.encoding=UTF-8")
            .arg("-Dstdout.encoding=UTF-8")
            .arg("-Dstderr.encoding=UTF-8")
            .arg("-Xms128m")
            .arg("-Xmx768m")
            .arg("-jar")
            .arg(&layout.jar_path)
            .env("ZEQI_RUN_MODE", "desktop")
            .env("ZEQI_SHELL_VERSION", env!("CARGO_PKG_VERSION"))
            .env("ZEQI_UPDATER_PROTOCOL", "1")
            .env("SERVER_ADDRESS", "127.0.0.1")
            .env("SERVER_PORT", port.to_string())
            .env("ZEQI_SHUTDOWN_TOKEN", &shutdown_token)
            .stdin(Stdio::null())
            .stdout(Stdio::from(log_file))
            .stderr(Stdio::from(err_file));

        if let Some(ref rt) = layout.runtime_dir {
            cmd.env("ZEQI_RUNTIME_DIR", rt);
        }
        if let Some(ref data) = layout.data_dir {
            cmd.env("ZEQI_DATA_DIR", data);
        }
        if let Some(ref tpl) = layout.template_db {
            cmd.env("ZEQI_DB_TEMPLATE", tpl);
        }
        #[cfg(windows)]
        {
            cmd.creation_flags(CREATE_NO_WINDOW);
            if let Ok(sys_root) = std::env::var("SystemRoot") {
                cmd.arg(format!("-Djdk.net.unixdomain.tmpdir={}\\Temp", sys_root));
            }
        }

        let child = match cmd.spawn() {
            Ok(c) => c,
            Err(e) => {
                append_launcher_log(&layout.launcher_log, &format!("拉起 Java 进程失败: {e}"));
                if let Some(tx) = active_update_tx.take() {
                    rollback_and_restart(app, &layout, tx, &format!("拉起新版 Java 进程失败: {e}"));
                    return;
                }
                update_startup_state(
                    &app,
                    StartupState {
                        phase: "error".into(),
                        message: format!("拉起 Java 后端失败: {e}"),
                        log_tail: read_log_tail(&layout.launcher_log, 25),
                        port,
                        logs_dir: layout.logs_dir.display().to_string(),
                    },
                );
                return;
            }
        };
        let spawned_pid = child.id();

        #[cfg(windows)]
        let job = {
            let j = WinJobGuard::create();
            if let Some(ref guard) = j {
                guard.assign(&child);
            }
            j
        };

        if let Ok(mut guard) = app.state::<AppState>().backend.lock() {
            *guard = Some(BackendHandle {
                child: Some(child),
                port,
                shutdown_token,
                #[cfg(windows)]
                _job: job,
            });
        }

        let start = Instant::now();
        let timeout = Duration::from_secs(HEALTH_POLL_TIMEOUT_SECS);
        while start.elapsed() < timeout {
            if app.state::<AppState>().quitting.load(Ordering::SeqCst) {
                return;
            }

            if let Some(live_ver) = http_check_health_version(port) {
                if let Some(tx) = active_update_tx.take() {
                    let norm_live = updater::normalize_version(&live_ver);
                    if norm_live != tx.target_version {
                        let reason = format!(
                            "健康检查返回版本 v{}，与预期 v{} 不符",
                            norm_live, tx.target_version
                        );
                        rollback_and_restart(app, &layout, tx, &reason);
                        return;
                    }
                    append_launcher_log(
                        &layout.launcher_log,
                        &format!("择栖 v{} 更新自检通过，提交更新事务", tx.target_version),
                    );
                    if let Err(err) = tx.commit() {
                        append_launcher_log(&layout.launcher_log, &format!("提交更新事务失败: {err}"));
                        stop_backend_gracefully(&app, false);
                        // 再读持久事务，按实际记录的提交状态完成清理或回滚。
                        spawn_backend_worker(app);
                        return;
                    }
                }

                append_launcher_log(
                    &layout.launcher_log,
                    &format!("后端健康检查通过（v{}），用时 {} ms，跳转主工作台", live_ver, start.elapsed().as_millis()),
                );
                update_startup_state(
                    &app,
                    StartupState {
                        phase: "ready".into(),
                        message: "服务已就绪，正在进入择栖工作台…".into(),
                        log_tail: String::new(),
                        port,
                        logs_dir: layout.logs_dir.display().to_string(),
                    },
                );
                if let Some(win) = app.get_webview_window("main") {
                    if let Ok(url) = Url::parse(&format!("http://127.0.0.1:{port}/")) {
                        let _ = win.navigate(url);
                    }
                }

                // 便携模式下持续监听当前后端子进程：若收到退出码 42 且存在待应用更新，自动原地切换并重启
                if layout.mode == "PORTABLE" {
                    watch_backend_for_update_restart(app, layout, spawned_pid);
                }
                return;
            }

            // 检测 Java 子进程是否已异常提前退出，避免白等超时
            let exited_status = app
                .state::<AppState>()
                .backend
                .lock()
                .ok()
                .and_then(|mut g| {
                    g.as_mut()
                        .and_then(|h| h.child.as_mut())
                        .and_then(|c| c.try_wait().ok().flatten())
                });

            if let Some(status) = exited_status {
                if let Some(tx) = active_update_tx.take() {
                    rollback_and_restart(app, &layout, tx, &format!("新版本进程提前退出（{status}）"));
                    return;
                }
                let msg = format!("择栖后端进程提前退出（退出码: {}），请查看下方日志排查。", status);
                append_launcher_log(&layout.launcher_log, &msg);
                if status.code() == Some(updater::EXIT_CODE_APPLY_UPDATE)
                    && update_restart_is_pending(&app, &layout)
                {
                    stop_backend_gracefully(&app, false);
                    restart_for_update(app, &layout);
                    return;
                }
                update_startup_state(
                    &app,
                    StartupState {
                        phase: "error".into(),
                        message: msg,
                        log_tail: read_log_tail(&layout.launcher_log, 25),
                        port,
                        logs_dir: layout.logs_dir.display().to_string(),
                    },
                );
                return;
            }

            std::thread::sleep(Duration::from_millis(250));
        }

        let timeout_msg = format!(
            "等待本地服务就绪超时（{} 秒，端口 {}），请点击下方打开日志目录检查报错。",
            HEALTH_POLL_TIMEOUT_SECS, port
        );
        append_launcher_log(&layout.launcher_log, &timeout_msg);
        if let Some(tx) = active_update_tx.take() {
            rollback_and_restart(app, &layout, tx, "新版本启动健康检查超时");
            return;
        }
        update_startup_state(
            &app,
            StartupState {
                phase: "error".into(),
                message: timeout_msg,
                log_tail: read_log_tail(&layout.launcher_log, 25),
                port,
                logs_dir: layout.logs_dir.display().to_string(),
            },
        );
    });
}

fn show_update_recovery_error(app: &AppHandle, logs: &Path, detail: &str) {
    let log = logs.join("launcher.log");
    let log_tail = if updater::assert_plain_path(&log).is_ok() {
        append_launcher_log(&log, detail);
        read_log_tail(&log, 25)
    } else {
        String::new()
    };
    update_startup_state(app, StartupState {
        phase: "error".into(),
        message: "更新恢复暂未完成，已保留备份。请关闭占用安装文件的程序后点击重试。".into(),
        log_tail,
        port: DEFAULT_PORT,
        logs_dir: logs.display().to_string(),
    });
}

fn rollback_and_restart(app: AppHandle, layout: &LaunchLayout, tx: updater::AppliedUpdateTx, reason: &str) {
    append_launcher_log(&layout.launcher_log, &format!("开始恢复更新: {reason}"));
    stop_backend_gracefully(&app, false);
    match tx.rollback() {
        Ok(()) => spawn_backend_worker(app),
        Err(err) => show_update_recovery_error(&app, &layout.logs_dir, &err),
    }
}

fn update_restart_is_pending(app: &AppHandle, layout: &LaunchLayout) -> bool {
    !app.state::<AppState>().quitting.load(Ordering::SeqCst)
        && layout.mode == "PORTABLE"
        && layout.data_dir.as_deref().is_some_and(updater::has_pending_update)
}

fn restart_for_update(app: AppHandle, layout: &LaunchLayout) {
    append_launcher_log(&layout.launcher_log, "收到后端更新重启请求，切回启动页");
    update_startup_state(&app, StartupState {
        phase: "updating".into(),
        message: "正在重启并应用择栖新版本…".into(),
        log_tail: String::new(),
        port: DEFAULT_PORT,
        logs_dir: layout.logs_dir.display().to_string(),
    });
    if let Some(win) = app.get_webview_window("main") {
        if let Ok(guard) = app.state::<AppState>().splash_url.lock() {
            if let Some(splash) = guard.as_ref() {
                let _ = win.navigate(splash.clone());
            }
        }
        let _ = win.show();
    }
    if !app.state::<AppState>().quitting.load(Ordering::SeqCst) {
        spawn_backend_worker(app);
    }
}

fn watch_backend_for_update_restart(
    app: AppHandle,
    layout: LaunchLayout,
    expected_pid: u32,
) {
    loop {
        std::thread::sleep(Duration::from_millis(350));
        if app.state::<AppState>().quitting.load(Ordering::SeqCst) {
            return;
        }
        let exit_code_opt: Option<Option<i32>> = {
            let state = app.state::<AppState>();
            let Ok(mut guard) = state.backend.lock() else {
                return;
            };
            let Some(handle) = guard.as_mut() else {
                return;
            };
            let Some(child) = handle.child.as_mut() else {
                return;
            };
            if child.id() != expected_pid {
                return;
            }
            match child.try_wait() {
                Ok(Some(status)) => {
                    let code = status.code();
                    // 进程已退出，立即释放 BackendHandle 以便 Windows 释放 JAR 句柄
                    *guard = None;
                    Some(code)
                }
                Ok(None) => None,
                Err(_) => return,
            }
        };

        if let Some(code) = exit_code_opt {
            if code == Some(updater::EXIT_CODE_APPLY_UPDATE) && update_restart_is_pending(&app, &layout) {
                restart_for_update(app, &layout);
            }
            return;
        }
    }
}

fn show_and_focus_main(app: &AppHandle) {
    if let Some(win) = app.get_webview_window("main") {
        let _ = win.unminimize();
        let _ = win.show();
        let _ = win.set_focus();
    }
}

fn setup_tray(app: &AppHandle) -> tauri::Result<()> {
    let open_item = MenuItem::with_id(app, "open", "打开择栖工作台", true, None::<&str>)?;
    let logs_item = MenuItem::with_id(app, "logs", "打开日志目录", true, None::<&str>)?;
    let data_item = MenuItem::with_id(app, "data", "打开数据目录", true, None::<&str>)?;
    let sep = PredefinedMenuItem::separator(app)?;
    let quit_item = MenuItem::with_id(app, "quit", "退出择栖", true, None::<&str>)?;

    let menu = Menu::with_items(app, &[&open_item, &logs_item, &data_item, &sep, &quit_item])?;

    let mut builder = TrayIconBuilder::with_id("zeqi-tray")
        .menu(&menu)
        .tooltip("择栖 ZeQi · AI 求职决策工作台")
        .show_menu_on_left_click(false)
        .on_menu_event(|app, event| match event.id().as_ref() {
            "open" => show_and_focus_main(app),
            "logs" => {
                let _ = open_logs_dir(app.clone());
            }
            "data" => {
                let dir = app
                    .state::<AppState>()
                    .layout
                    .lock()
                    .ok()
                    .and_then(|g| {
                        g.as_ref().map(|l| {
                            l.data_dir
                                .clone()
                                .unwrap_or_else(|| l.work_dir.clone())
                        })
                    })
                    .unwrap_or_else(|| PathBuf::from("."));
                let _ = fs::create_dir_all(&dir);
                let _ = open_path_in_os(&dir);
            }
            "quit" => {
                app.state::<AppState>().quitting.store(true, Ordering::SeqCst);
                let handle = app.clone();
                std::thread::spawn(move || {
                    stop_backend_gracefully(&handle, true);
                    handle.exit(0);
                });
            }
            _ => {}
        })
        .on_tray_icon_event(|tray, event| {
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = event
            {
                show_and_focus_main(tray.app_handle());
            }
        });

    if let Some(icon) = app.default_window_icon() {
        builder = builder.icon(icon.clone());
    }
    builder.build(app)?;
    Ok(())
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        .manage(AppState::new())
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            show_and_focus_main(app);
        }))
        .invoke_handler(tauri::generate_handler![
            get_startup_state,
            open_logs_dir,
            retry_backend,
            set_window_theme
        ])
        .setup(|app| {
            let app_handle = app.handle().clone();
            setup_tray(&app_handle)?;

            let main_win = WebviewWindowBuilder::new(
                app,
                "main",
                WebviewUrl::App("index.html".into()),
            )
            .title("择栖 ZeQi · AI 求职决策工作台")
            .inner_size(1400.0, 900.0)
            .min_inner_size(1024.0, 680.0)
            .center()
            .resizable(true)
            .on_page_load(|window, event| {
                let url = event.url();
                if (url.scheme() == "tauri" || url.host_str() == Some("tauri.localhost"))
                    && (url.path() == "/" || url.path() == "/index.html")
                {
                    if let Ok(mut splash) = window.state::<AppState>().splash_url.lock() {
                        *splash = Some(url.clone());
                    }
                }
            })
            .on_navigation(|url| {
                // 允许 tauri 内部启动页与本机回环工作台；外部网页链接（如 Boss 岗位原链/背调来源）交由系统浏览器打开
                let scheme = url.scheme();
                if scheme == "tauri" || scheme == "asset" {
                    return true;
                }
                if scheme == "http" || scheme == "https" {
                    let host = url.host_str().unwrap_or("");
                    if host == "127.0.0.1" || host == "localhost" || host == "tauri.localhost" {
                        return true;
                    }
                    open_external_url(url.as_str());
                    return false;
                }
                true
            })
            .on_new_window(|url, _features| {
                // target="_blank" 外链统一交由系统默认浏览器打开，避免弹出多余 WebView2 窗口
                let scheme = url.scheme();
                if scheme == "http" || scheme == "https" {
                    open_external_url(url.as_str());
                }
                tauri::webview::NewWindowResponse::Deny
            })
            .build()?;

            apply_window_theme(&main_win, load_preferred_window_theme());

            let handle_for_close = app.handle().clone();
            main_win.on_window_event(move |event| {
                if let WindowEvent::CloseRequested { api, .. } = event {
                    if !handle_for_close
                        .state::<AppState>()
                        .quitting
                        .load(Ordering::SeqCst)
                    {
                        // 点击主窗口关闭按钮默认最小化到系统托盘，避免后台抓岗或 AI 分析队列中断
                        api.prevent_close();
                        if let Some(w) = handle_for_close.get_webview_window("main") {
                            let _ = w.hide();
                        }
                    }
                }
            });

            spawn_backend_worker(app_handle);
            Ok(())
        })
        .build(tauri::generate_context!())
        .expect("启动择栖桌面壳失败")
        .run(|app_handle, event| {
            if let tauri::RunEvent::ExitRequested { .. } | tauri::RunEvent::Exit = event {
                app_handle
                    .state::<AppState>()
                    .quitting
                    .store(true, Ordering::SeqCst);
                stop_backend_gracefully(app_handle, true);
            }
        });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn choose_port_falls_back_deterministically_then_ephemeral() {
        // 1. 占用一个临时首选端口，确认自动命中首个空闲候选端口
        let busy_preferred = TcpListener::bind(("127.0.0.1", 0)).expect("bind preferred");
        let p_preferred = busy_preferred.local_addr().unwrap().port();

        let free_probe = TcpListener::bind(("127.0.0.1", 0)).expect("bind free candidate");
        let p_candidate = free_probe.local_addr().unwrap().port();
        drop(free_probe);

        let chosen = choose_available_port_with_candidates(p_preferred, &[p_candidate], None);
        assert_eq!(chosen, p_candidate);

        // 2. 首选端口与所有候选端口均被占用时，回退至系统分配的随机可用高位端口
        let busy_candidate = TcpListener::bind(("127.0.0.1", 0)).expect("bind busy candidate");
        let p_busy_candidate = busy_candidate.local_addr().unwrap().port();

        let ephemeral =
            choose_available_port_with_candidates(p_preferred, &[p_busy_candidate], None);
        assert_ne!(ephemeral, 0);
        assert_ne!(ephemeral, p_preferred);
        assert_ne!(ephemeral, p_busy_candidate);

        // 3. 显式环境变量覆盖（空闲时优先采用）
        let free_env = TcpListener::bind(("127.0.0.1", 0)).expect("bind env port");
        let p_env = free_env.local_addr().unwrap().port();
        drop(free_env);

        let chosen_env =
            choose_available_port_with_candidates(p_preferred, &[p_busy_candidate], Some(p_env));
        assert_eq!(chosen_env, p_env);
    }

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

    #[test]
    fn find_repo_jar_prefers_current_crate_version_over_older_jars() {
        let tmp = std::env::temp_dir().join(format!("zeqi-jar-test-{}", std::process::id()));
        let libs = tmp.join("build").join("libs");
        let _ = fs::remove_dir_all(&tmp);
        fs::create_dir_all(&libs).expect("create libs");
        fs::write(libs.join("zeqi-1.0.0.jar"), b"old").expect("write old jar");
        let expected_name = format!("zeqi-{}.jar", env!("CARGO_PKG_VERSION"));
        fs::write(libs.join(&expected_name), b"new").expect("write current jar");
        fs::write(libs.join("zeqi-9.9.9-plain.jar"), b"plain").expect("write plain jar");

        let found = find_repo_jar(&tmp).expect("should find jar");
        assert_eq!(found.file_name().and_then(|n| n.to_str()), Some(expected_name.as_str()));
        let _ = fs::remove_dir_all(&tmp);
    }

    #[test]
    fn parse_health_response_extracts_version_only_for_healthy_zeqi() {
        let ok = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n\r\n{\"status\":\"UP\",\"service\":\"ZeQi\",\"version\":\"1.4.1\"}";
        assert_eq!(parse_health_response_version(ok).as_deref(), Some("1.4.1"));

        let down = "HTTP/1.1 200 OK\r\n\r\n{\"status\":\"DOWN\",\"service\":\"ZeQi\",\"version\":\"1.4.1\"}";
        assert!(parse_health_response_version(down).is_none());

        let other = "HTTP/1.1 500 Internal Server Error\r\n\r\n{\"status\":\"UP\",\"service\":\"ZeQi\",\"version\":\"1.4.1\"}";
        assert!(parse_health_response_version(other).is_none());

        let starting = "HTTP/1.1 200 OK\r\n\r\n{\"status\":\"UP\",\"service\":\"ZeQi\",\"version\":\"1.4.1\",\"ready\":false}";
        assert!(parse_health_response_version(starting).is_none());
    }

    #[test]
    fn workbench_remote_acl_allows_only_set_window_theme() {
        use tauri::ipc::Origin;

        let mut ctx: tauri::Context<tauri::Wry> = tauri::generate_context!();
        let authority = ctx.runtime_authority_mut();
        let loopback_url = tauri::Url::parse("http://127.0.0.1:9527/boss").expect("parse loopback url");
        let loopback_origin = Origin::Remote { url: loopback_url };
        let external_url = tauri::Url::parse("https://example.com/").expect("parse external url");
        let external_origin = Origin::Remote { url: external_url };

        // 工作台回环 HTTP（根路径 / 子路由 / query / localhost）仅允许调用 set_window_theme
        for allowed_url in [
            "http://127.0.0.1:9527/",
            "http://127.0.0.1:9527/boss?tab=config",
            "http://localhost:9527/env-config?tab=ai",
        ] {
            let origin = Origin::Remote {
                url: tauri::Url::parse(allowed_url).expect("parse allowed loopback url"),
            };
            assert!(
                authority
                    .resolve_access("set_window_theme", "main", "main", &origin)
                    .is_some(),
                "loopback workbench origin {allowed_url} should be allowed to call set_window_theme"
            );
        }
        assert!(
            authority
                .resolve_access("open_logs_dir", "main", "main", &loopback_origin)
                .is_none(),
            "loopback workbench origin must NOT be allowed to call open_logs_dir"
        );
        assert!(
            authority
                .resolve_access("retry_backend", "main", "main", &loopback_origin)
                .is_none(),
            "loopback workbench origin must NOT be allowed to call retry_backend"
        );
        // 任意第三方远端域名一律拒绝
        assert!(
            authority
                .resolve_access("set_window_theme", "main", "main", &external_origin)
                .is_none(),
            "external remote origin must NOT be allowed to call set_window_theme"
        );
        // 本地启动页允许调用全部启动/主题命令
        for cmd in ["get_startup_state", "open_logs_dir", "retry_backend", "set_window_theme"] {
            assert!(
                authority
                    .resolve_access(cmd, "main", "main", &Origin::Local)
                    .is_some(),
                "local splash origin should be allowed to call {cmd}"
            );
        }
    }
}
