//! Unix 终端中断到优雅退出的桥接。
//!
//! 后端在 `backend.rs` 里被 `process_group(0)` 独立成组，终端的 `Ctrl+C` 因此不再下发给
//! Java 子进程。若桌面壳按信号默认处置直接消亡，后端会残留并继续占住端口，所以这里把
//! `SIGINT` / `SIGTERM` 转成应用退出请求，复用托盘「退出择栖」那条幂等优雅停机路径。
//!
//! 处理器里只做 async-signal-safe 的 `write(2)`：向自建 pipe 写一个字节，真正的退出由
//! 观察线程执行，避免在信号上下文中调用 `stop_backend_gracefully`。

use std::io::Read;
use std::os::fd::FromRawFd;
use std::sync::atomic::{AtomicI32, AtomicU32, Ordering};

use tauri::AppHandle;

use crate::tray::initiate_app_exit;

/// 信号写端。pipe 建立成功后才注册处理器，因此处理器内不会见到 -1。
static SIGNAL_WRITE_FD: AtomicI32 = AtomicI32::new(-1);
static SIGNAL_HITS: AtomicU32 = AtomicU32::new(0);

const INTERRUPT_SIGNALS: [libc::c_int; 2] = [libc::SIGINT, libc::SIGTERM];

extern "C" fn on_interrupt(sig: libc::c_int) {
    // 第二次中断（例如优雅停机卡在等待子进程时）恢复默认处置并重新投递，
    // 让用户仍能用 Ctrl+C 终止桌面壳，而不是只能去 kill -9。
    if SIGNAL_HITS.fetch_add(1, Ordering::SeqCst) > 0 {
        unsafe {
            for other in INTERRUPT_SIGNALS {
                libc::signal(other, libc::SIG_DFL);
            }
            libc::raise(sig);
        }
        return;
    }
    let fd = SIGNAL_WRITE_FD.load(Ordering::SeqCst);
    if fd >= 0 {
        let byte: u8 = 1;
        unsafe {
            libc::write(fd, &byte as *const u8 as *const libc::c_void, 1);
        }
    }
}

/// 建立 pipe 与处理器，并启动观察线程；仅在进程首次启动桌面壳时调用一次。
pub(crate) fn watch(app: AppHandle) {
    let mut fds = [0 as libc::c_int; 2];
    if unsafe { libc::pipe(fds.as_mut_ptr()) } != 0 {
        eprintln!("[zeqi] 无法创建信号管道，终端中断将退回默认处置");
        return;
    }
    unsafe {
        let _ = libc::fcntl(fds[0], libc::F_SETFD, libc::FD_CLOEXEC);
        let _ = libc::fcntl(fds[1], libc::F_SETFD, libc::FD_CLOEXEC);
    }
    SIGNAL_WRITE_FD.store(fds[1], Ordering::SeqCst);

    // 读端交给观察线程阻塞等待；写端保持常开，随进程结束回收。
    let mut signal_pipe = unsafe { std::fs::File::from_raw_fd(fds[0]) };
    let handler: extern "C" fn(libc::c_int) = on_interrupt;
    let mut act: libc::sigaction = unsafe { std::mem::zeroed() };
    act.sa_sigaction = handler as libc::sighandler_t;
    act.sa_flags = libc::SA_RESTART;
    unsafe {
        libc::sigemptyset(&mut act.sa_mask);
        for sig in INTERRUPT_SIGNALS {
            libc::sigaction(sig, &act, std::ptr::null_mut());
        }
    }

    std::thread::spawn(move || {
        let mut byte = [0u8; 1];
        // 读端被唤醒即视为退出请求；即使读取报错也不该把用户留在无法 Ctrl+C 的窗口里。
        let _ = signal_pipe.read(&mut byte);
        initiate_app_exit(&app);
    });
}
