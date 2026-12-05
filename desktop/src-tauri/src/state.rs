use std::path::PathBuf;
use std::process::Child;
use std::sync::atomic::AtomicBool;
use std::sync::{Arc, Mutex};

use serde::Serialize;
use tauri::{AppHandle, Emitter, Manager, Url};

#[cfg(windows)]
use crate::platform::WinJobGuard;

pub(crate) const DEFAULT_PORT: u16 = 9527;

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct StartupState {
    pub(crate) phase: String,
    pub(crate) message: String,
    pub(crate) log_tail: String,
    pub(crate) port: u16,
    pub(crate) logs_dir: String,
}

#[derive(Clone, Debug)]
pub(crate) struct LaunchLayout {
    pub(crate) mode: &'static str,
    pub(crate) work_dir: PathBuf,
    pub(crate) jar_path: PathBuf,
    pub(crate) java_exe: PathBuf,
    pub(crate) runtime_dir: Option<PathBuf>,
    pub(crate) data_dir: Option<PathBuf>,
    pub(crate) template_db: Option<PathBuf>,
    pub(crate) logs_dir: PathBuf,
    pub(crate) launcher_log: PathBuf,
}

pub(crate) struct BackendHandle {
    pub(crate) child: Option<Child>,
    pub(crate) port: u16,
    pub(crate) shutdown_token: String,
    #[cfg(windows)]
    pub(crate) _job: Option<WinJobGuard>,
}

pub(crate) struct AppState {
    pub(crate) layout: Mutex<Option<LaunchLayout>>,
    pub(crate) backend: Mutex<Option<BackendHandle>>,
    pub(crate) startup: Mutex<StartupState>,
    pub(crate) splash_url: Mutex<Option<Url>>,
    pub(crate) quitting: Arc<AtomicBool>,
}

impl AppState {
    pub(crate) fn new() -> Self {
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

pub(crate) fn update_startup_state(app: &AppHandle, next: StartupState) {
    if let Ok(mut guard) = app.state::<AppState>().startup.lock() {
        *guard = next.clone();
    }
    let _ = app.emit("startup-state", next);
}
