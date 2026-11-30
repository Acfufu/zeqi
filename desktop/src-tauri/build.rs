fn main() {
    tauri_build::try_build(
        tauri_build::Attributes::new().app_manifest(
            tauri_build::AppManifest::new().commands(&[
                "get_startup_state",
                "open_logs_dir",
                "retry_backend",
                "set_window_theme",
            ]),
        ),
    )
    .expect("failed to run tauri-build");
}
