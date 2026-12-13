# archive/macos-wip-1212

2026-12-10 macOS 桌面壳 WIP 中，12-12 被撤下的两笔。单独存档是因为它们
既不在 PR #19 的 head（ccc621d），也不在工作树里。

## 复核依据（2026-12-13）

- `tauri.conf.json` 在 ccc621d 的 bundle 段只有 4 个 png/ico，无 `icons/icon.icns`、
  无 `macOS.minimumSystemVersion`
- `discovery.rs:124-125` 在 ccc621d 与工作树中都仍是 `exe_dir.join("app").join("zeqi.jar")`，
  无 `.ancestors()` 便携根查找

## 内容

1. `desktop/src-tauri/src/backend/discovery.rs` +8：macOS 的 `.app` 把可执行文件放在
   `Contents/MacOS`，便携根目录位于祖先层，改用 `.ancestors()` 向上找 `app/zeqi.jar`。
2. `desktop/src-tauri/tauri.conf.json` +5：`icons/icon.icns` 加入 bundle icon 列表；
   新增 `macOS.minimumSystemVersion: "11.0"`。

## 应用

    git show archive/macos-wip-1212:macos-wip-1212.patch | git apply -
