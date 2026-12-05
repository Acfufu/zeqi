use tauri::{ipc::Invoke, AppHandle, Manager, Wry};

use crate::backend::{self, spawn_backend_worker, stop_backend_gracefully};
use crate::state::{AppState, StartupState, DEFAULT_PORT};
use crate::theme::{apply_window_theme, save_preferred_window_theme, DesktopTheme};

pub(crate) fn invoke_handler() -> impl Fn(Invoke<Wry>) -> bool + Send + Sync + 'static {
    tauri::generate_handler![get_startup_state, open_logs_dir, retry_backend, set_window_theme]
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
    backend::open_logs_dir(app)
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
