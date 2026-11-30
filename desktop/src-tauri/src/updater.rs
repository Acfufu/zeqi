use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use ed25519_dalek::{Signature, VerifyingKey};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::path::{Component, Path, PathBuf};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

/// 后端向桌面壳移交「立即重启并应用已校验更新」的专用退出码。
pub const EXIT_CODE_APPLY_UPDATE: i32 = 42;

/// 与 Java UpdateTrustAnchor.PRODUCTION_PUBLIC_KEY_HEX 保持字节级一致的 32 字节 Ed25519 生产公钥。
pub const PRODUCTION_PUBLIC_KEY: [u8; 32] = [
    0x94, 0xb5, 0xb3, 0x12, 0xf4, 0x41, 0xff, 0x6c, 0xb7, 0x19, 0xf0, 0x9f, 0x79, 0x8e, 0x38, 0xd4,
    0x16, 0x98, 0x7d, 0x7d, 0x10, 0x69, 0x0f, 0x15, 0xaa, 0xe1, 0x4a, 0x39, 0x11, 0x56, 0xd5, 0x6a,
];

const UPDATER_DIR: &str = ".updater";
const PENDING_FILE: &str = "pending-update.json";
const INSTALLED_FILE: &str = "installed-manifest.json";
const LAST_OUTCOME_FILE: &str = "last-outcome.json";
const MAX_ZIP_EXTRACT_BYTES: u64 = 512 * 1024 * 1024;
const ALLOWED_FILE_TARGETS: &[&str] = &["app/zeqi.jar", "app/template/zeqi.db"];
const ALLOWED_DIR_TARGETS: &[&str] = &["runtime/patchright-driver", "runtime/jre", "runtime/node"];
const ALLOWED_LEGAL_ENTRIES: &[&str] = &["LICENSE", "NOTICE", "THIRD_PARTY_NOTICES.md"];

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PendingUpdateDescriptor {
    pub schema_version: u32,
    pub from_version: String,
    pub target_version: String,
    pub created_at: Option<String>,
    pub mode: Option<String>,
    pub manifest_base64: String,
    pub signature_base64: String,
    pub db_backup_path: Option<String>,
    pub database_path: Option<String>,
    #[serde(default)]
    pub components: Vec<StagedComponent>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct StagedComponent {
    pub id: String,
    pub kind: String,
    pub target: String,
    pub staged_relative_path: String,
    #[serde(default)]
    pub allowed_entries: Vec<String>,
    pub sha256: String,
    pub size: u64,
    pub version: Option<String>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ManifestPayload {
    pub schema_version: u32,
    pub version: String,
    pub min_shell_version: Option<String>,
    #[serde(default)]
    pub components: BTreeMap<String, ManifestComponent>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ManifestComponent {
    pub version: Option<String>,
    pub kind: String,
    pub target: String,
    pub asset: Option<String>,
    #[serde(default)]
    pub allowed_entries: Vec<String>,
    pub size: u64,
    pub sha256: String,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct InstalledManifest {
    pub schema_version: u32,
    pub version: String,
    pub shell_version: String,
    pub updated_at: String,
    #[serde(default)]
    pub components: BTreeMap<String, InstalledComponent>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct InstalledComponent {
    pub version: Option<String>,
    pub sha256: String,
    pub size: u64,
    pub last_modified_millis: u64,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct LastUpdateOutcome {
    pub status: String,
    pub from_version: String,
    pub target_version: String,
    pub message: String,
    pub timestamp: String,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
enum JournalPhase {
    Applying,
    RolledBack,
    Committed,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct JournalEntry {
    target: String,
    is_dir: bool,
    had_original: bool,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct UpdateJournal {
    nonce: String,
    phase: JournalPhase,
    from_version: String,
    target_version: String,
    entries: Vec<JournalEntry>,
    staged_files: Vec<String>,
    database_snapshot: bool,
    installed: Option<InstalledManifest>,
}

const JOURNAL_FILE: &str = "tx-journal.json";
const BUILD_INFO_FILES: &[&str] = &[
    "BOOT-INF/classes/META-INF/build-info.properties",
    "META-INF/build-info.properties",
];

/// 已替换程序文件，等待新版后端的健康自检。
#[derive(Debug)]
pub struct AppliedUpdateTx {
    work_dir: PathBuf,
    data_dir: PathBuf,
    journal: UpdateJournal,
    manifest: ManifestPayload,
    shell_version: String,
    applied_ids: Vec<String>,
    pub from_version: String,
    pub target_version: String,
}

pub fn pending_update_path(data_dir: &Path) -> PathBuf {
    data_dir.join(UPDATER_DIR).join(PENDING_FILE)
}

pub fn has_pending_update(data_dir: &Path) -> bool {
    pending_update_path(data_dir).is_file()
}

pub fn has_update_journal(data_dir: &Path) -> bool {
    !matches!(
        fs::symlink_metadata(data_dir.join(UPDATER_DIR).join(JOURNAL_FILE)),
        Err(e) if e.kind() == io::ErrorKind::NotFound
    )
}

fn write_last_outcome(data_dir: &Path, status: &str, from: &str, target: &str, message: &str) {
    let outcome = LastUpdateOutcome {
        status: status.into(),
        from_version: normalize_version(from),
        target_version: normalize_version(target),
        message: message.into(),
        timestamp: now_epoch_string(),
    };
    let _ = write_json_durable(
        &data_dir.join(UPDATER_DIR).join(LAST_OUTCOME_FILE),
        &outcome,
    );
}

/// 必须先于便携 JAR 和运行时的布局探测执行。
pub fn recover_interrupted_update(work_dir: &Path, data_dir: &Path) -> Result<bool, String> {
    if !has_update_journal(data_dir) {
        return Ok(false);
    }
    let (work, data) = verified_roots(work_dir, data_dir)?;
    let path = journal_path(&data);
    assert_plain_path(&path)?;
    let raw = fs::read(&path).map_err(|e| format!("读取更新事务日志失败: {e}"))?;
    let mut journal: UpdateJournal =
        serde_json::from_slice(&raw).map_err(|e| format!("解析更新事务日志失败: {e}"))?;
    finish_transaction(&work, &data, &mut journal)?;
    Ok(true)
}

pub fn apply_pending_update(
    work_dir: &Path,
    data_dir: &Path,
    current_shell_version: &str,
    public_key: &[u8; 32],
) -> Result<Option<AppliedUpdateTx>, String> {
    if !has_pending_update(data_dir) {
        return Ok(None);
    }
    let (work, data) = verified_roots(work_dir, data_dir)?;
    let path = pending_update_path(&data);
    assert_plain_path(&path)?;
    if has_update_journal(&data) {
        return Err("仍有一笔更新事务等待恢复".into());
    }
    let raw = fs::read(&path).map_err(|e| format!("读取待应用更新票据失败: {e}"))?;
    let pending: PendingUpdateDescriptor = match serde_json::from_slice(&raw) {
        Ok(pending) => pending,
        Err(e) => {
            remove_file_if_present(&path)?;
            return Err(format!("解析待应用更新票据失败: {e}"));
        }
    };
    match apply_pending_inner(&work, &data, current_shell_version, public_key, &pending) {
        Ok(tx) => Ok(tx),
        Err(err) => {
            // 已经开始替换的事务要保留交接票据，待下次启动恢复。
            if !has_update_journal(&data) && path.is_file() {
                remove_file_if_present(&path)?;
                write_last_outcome(
                    &data,
                    "ERROR",
                    &pending.from_version,
                    &pending.target_version,
                    "更新文件未能应用，已保留当前版本。可在启动日志中查看原因。",
                );
            }
            Err(err)
        }
    }
}

fn apply_pending_inner(
    work: &Path,
    data: &Path,
    shell_version: &str,
    public_key: &[u8; 32],
    pending: &PendingUpdateDescriptor,
) -> Result<Option<AppliedUpdateTx>, String> {
    if pending.schema_version != 1 || pending.components.is_empty() {
        return Err("更新票据协议不受支持或没有待替换组件".into());
    }
    let bytes = BASE64
        .decode(pending.manifest_base64.trim())
        .map_err(|e| format!("清单 Base64 解码失败: {e}"))?;
    verify_ed25519(public_key, &bytes, &pending.signature_base64)?;
    let manifest: ManifestPayload =
        serde_json::from_slice(&bytes).map_err(|e| format!("已验签清单解析失败: {e}"))?;
    let target = normalize_version(&manifest.version);
    if manifest.schema_version != 1
        || !valid_version(&manifest.version)
        || target != normalize_version(&pending.target_version)
    {
        return Err("已验签清单的协议或目标版本与票据不符".into());
    }
    if let Some(min_shell) = manifest
        .min_shell_version
        .as_deref()
        .filter(|v| !v.trim().is_empty())
    {
        if !valid_version(min_shell) || compare_versions(shell_version, min_shell) < 0 {
            return Err("当前桌面壳低于清单要求的最低兼容版本".into());
        }
    }

    let current_jar = work.join("app").join("zeqi.jar");
    assert_plain_path(&current_jar)?;
    let disk_version = read_app_version(&current_jar)?;
    if compare_versions(&target, &disk_version) <= 0 {
        remove_file_if_present(&pending_update_path(data))?;
        return Ok(None);
    }
    // 票据是针对当时安装的组件集计算的。安装基线变了要重新检查，不能直接套用旧差异集。
    if !valid_version(&pending.from_version)
        || compare_versions(&disk_version, &pending.from_version) != 0
    {
        return Err("当前安装已变更，请重新检查更新".into());
    }

    let staging = data.join(UPDATER_DIR).join("staging");
    assert_plain_path(&staging)?;
    let staging = fs::canonicalize(&staging).map_err(|e| format!("找不到更新暂存目录: {e}"))?;
    if !staging.starts_with(data) {
        return Err("更新暂存目录越出数据目录".into());
    }

    let mut journal = UpdateJournal {
        nonce: new_nonce(),
        phase: JournalPhase::Applying,
        from_version: disk_version,
        target_version: target,
        entries: Vec::new(),
        staged_files: Vec::new(),
        database_snapshot: pending.db_backup_path.is_some(),
        installed: None,
    };
    let scratch = journal_scratch(data, &journal);
    assert_plain_path(&scratch)?;
    fs::create_dir(&scratch).map_err(|e| format!("创建更新事务目录失败: {e}"))?;

    let mut applied_ids = Vec::new();
    let result = (|| {
        for (idx, sc) in pending.components.iter().enumerate() {
            let comp = manifest
                .components
                .get(&sc.id)
                .ok_or_else(|| format!("票据组件 {} 未在清单中声明", sc.id))?;
            if applied_ids.contains(&sc.id)
                || comp.kind != sc.kind
                || comp.target != sc.target
                || !sha256_eq(&comp.sha256, &sc.sha256)
                || comp.allowed_entries != sc.allowed_entries
                || comp.size != sc.size
            {
                return Err(format!("组件 {} 重复或与已签名清单不一致", sc.id));
            }
            validate_component_whitelist(&sc.id, comp)?;
            let staged_rel = sanitize_relative_path(&sc.staged_relative_path)?;
            let staged = data.join(&staged_rel);
            assert_plain_path(&staged)?;
            let staged =
                fs::canonicalize(&staged).map_err(|e| format!("更新暂存文件不存在: {e}"))?;
            if !staged.starts_with(&staging) || !staged.is_file() {
                return Err("暂存文件路径越界或类型不符".into());
            }
            if fs::metadata(&staged).map_err(|e| e.to_string())?.len() != comp.size {
                return Err(format!("组件 {} 大小校验失败", sc.id));
            }
            match comp.kind.as_str() {
                "file" => {
                    let path = plan_entry(work, &scratch, &mut journal, &comp.target, false)?;
                    prepare_verified_file(&staged, &path, comp)?;
                }
                "zip-dir" => {
                    let path = plan_entry(work, &scratch, &mut journal, &comp.target, true)?;
                    let archive = scratch.join(format!("verified-{idx}.zip"));
                    prepare_verified_file(&staged, &archive, comp)?;
                    extract_zip_safely(&archive, &path, None)?;
                    remove_file_if_present(&archive)?;
                }
                "zip-files" => {
                    let unpacked = scratch.join(format!("unpack-{idx}"));
                    let archive = scratch.join(format!("verified-{idx}.zip"));
                    prepare_verified_file(&staged, &archive, comp)?;
                    extract_zip_safely(&archive, &unpacked, Some(&comp.allowed_entries))?;
                    remove_file_if_present(&archive)?;
                    for name in &comp.allowed_entries {
                        let prepared = plan_entry(work, &scratch, &mut journal, name, false)?;
                        rename_with_retry(&unpacked.join(name), &prepared)
                            .map_err(|e| format!("整理更新文件 {name} 失败: {e}"))?;
                    }
                }
                _ => unreachable!("validated component"),
            }
            applied_ids.push(sc.id.clone());
            journal.staged_files.push(sc.staged_relative_path.clone());
        }
        if pending.mode.as_deref() == Some("NEXT_BOOT") {
            journal.database_snapshot |= snapshot_database_at_cutover(work, data, pending)?;
        }
        write_json_durable(&journal_path(data), &journal)?;
        for (i, entry) in journal.entries.iter().enumerate() {
            let target_path = work.join(&entry.target);
            assert_path_safe_under_work(work, &target_path)?;
            if let Some(parent) = target_path.parent() {
                fs::create_dir_all(parent).map_err(|e| format!("创建目标父目录失败: {e}"))?;
            }
            if entry.had_original {
                rename_with_retry(&target_path, &scratch.join(format!("old-{i}")))
                    .map_err(|e| format!("备份 {} 失败: {e}", target_path.display()))?;
            }
            rename_with_retry(&scratch.join(format!("new-{i}")), &target_path)
                .map_err(|e| format!("写入 {} 失败: {e}", target_path.display()))?;
        }
        Ok(())
    })();

    if let Err(err) = result {
        if has_update_journal(data) {
            if let Err(restore_err) = finish_transaction(work, data, &mut journal) {
                return Err(format!("{err}；{restore_err}"));
            }
            return Err(err);
        }
        let _ = remove_tree_if_present(&scratch);
        return Err(err);
    }

    Ok(Some(AppliedUpdateTx {
        work_dir: work.into(),
        data_dir: data.into(),
        shell_version: normalize_version(shell_version),
        from_version: journal.from_version.clone(),
        target_version: journal.target_version.clone(),
        journal,
        manifest,
        applied_ids,
    }))
}

impl AppliedUpdateTx {
    pub fn commit(mut self) -> Result<(), String> {
        self.journal.installed = Some(self.installed_manifest()?);
        self.journal.phase = JournalPhase::Committed;
        write_json_durable(&journal_path(&self.data_dir), &self.journal)?;
        finish_transaction(&self.work_dir, &self.data_dir, &mut self.journal)
    }

    pub fn rollback(mut self) -> Result<(), String> {
        finish_transaction(&self.work_dir, &self.data_dir, &mut self.journal)
    }

    fn installed_manifest(&self) -> Result<InstalledManifest, String> {
        let path = self.data_dir.join(UPDATER_DIR).join(INSTALLED_FILE);
        assert_plain_path(&path)?;
        let mut components = fs::read(path)
            .ok()
            .and_then(|b| serde_json::from_slice::<InstalledManifest>(&b).ok())
            .map(|m| m.components)
            .unwrap_or_default();
        for id in &self.applied_ids {
            let comp = &self.manifest.components[id];
            let modified = fs::metadata(self.work_dir.join(&comp.target))
                .and_then(|m| m.modified())
                .ok()
                .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                .map(|d| d.as_millis() as u64)
                .unwrap_or(0);
            components.insert(
                id.clone(),
                InstalledComponent {
                    version: comp.version.clone(),
                    sha256: comp.sha256.to_ascii_lowercase(),
                    size: comp.size,
                    last_modified_millis: modified,
                },
            );
        }
        Ok(InstalledManifest {
            schema_version: 1,
            version: self.target_version.clone(),
            shell_version: self.shell_version.clone(),
            updated_at: now_epoch_string(),
            components,
        })
    }
}

fn plan_entry(
    work: &Path,
    scratch: &Path,
    journal: &mut UpdateJournal,
    target: &str,
    is_dir: bool,
) -> Result<PathBuf, String> {
    if journal.entries.iter().any(|entry| entry.target == target) {
        return Err(format!("更新目标重复: {target}"));
    }
    let path = work.join(target);
    assert_path_safe_under_work(work, &path)?;
    let had_original = present(&path)?;
    if had_original {
        if is_dir {
            assert_plain_tree(&path)?;
        } else if !path.is_file() {
            return Err(format!("目标不是普通文件: {target}"));
        }
    }
    let index = journal.entries.len();
    journal.entries.push(JournalEntry {
        target: target.into(),
        is_dir,
        had_original,
    });
    Ok(scratch.join(format!("new-{index}")))
}

fn verified_roots(work: &Path, data: &Path) -> Result<(PathBuf, PathBuf), String> {
    assert_plain_path(work)?;
    assert_plain_path(data)?;
    let work = fs::canonicalize(work).map_err(|e| format!("无法解析安装目录: {e}"))?;
    let data = fs::canonicalize(data).map_err(|e| format!("无法解析数据目录: {e}"))?;
    if data != work.join("data") {
        return Err("更新数据目录不在当前便携安装内".into());
    }
    Ok((work, data))
}

fn journal_path(data: &Path) -> PathBuf {
    data.join(UPDATER_DIR).join(JOURNAL_FILE)
}

fn journal_scratch(data: &Path, journal: &UpdateJournal) -> PathBuf {
    data.join(UPDATER_DIR).join(format!("tx-{}", journal.nonce))
}

fn validate_journal(journal: &UpdateJournal) -> Result<(), String> {
    if journal.nonce.is_empty()
        || journal.nonce.len() > 64
        || !journal
            .nonce
            .bytes()
            .all(|b| b.is_ascii_digit() || b == b'-')
    {
        return Err("事务编号格式无效".into());
    }
    let mut targets = std::collections::BTreeSet::new();
    for entry in &journal.entries {
        let allowed = if entry.is_dir {
            ALLOWED_DIR_TARGETS.contains(&entry.target.as_str())
        } else {
            ALLOWED_FILE_TARGETS.contains(&entry.target.as_str())
                || ALLOWED_LEGAL_ENTRIES.contains(&entry.target.as_str())
        };
        if !allowed || !targets.insert(&entry.target) {
            return Err("事务日志包含白名单外或重复目标".into());
        }
    }
    Ok(())
}

fn finish_transaction(work: &Path, data: &Path, journal: &mut UpdateJournal) -> Result<(), String> {
    validate_journal(journal)?;
    let scratch = journal_scratch(data, journal);
    assert_plain_path(&scratch)?;
    if journal.phase == JournalPhase::Applying {
        if !scratch.is_dir() {
            return Err("更新事务缺少备份目录，需核对安装文件".into());
        }
        if let Err(errors) = restore_backups_reverse(work, &scratch, &journal.entries) {
            write_last_outcome(
                data,
                "ERROR",
                &journal.from_version,
                &journal.target_version,
                "更新恢复暂未完成。备份已保留，下次启动会继续恢复。",
            );
            return Err(format!("恢复更新事务失败: {}", errors.join("；")));
        }
        journal.phase = JournalPhase::RolledBack;
        write_json_durable(&journal_path(data), journal)?;
    }

    let (status, message) = if journal.phase == JournalPhase::Committed {
        let installed = journal.installed.as_ref().ok_or("已提交事务缺少安装记录")?;
        write_json_durable(&data.join(UPDATER_DIR).join(INSTALLED_FILE), installed)?;
        let staging = data.join(UPDATER_DIR).join("staging");
        for file in &journal.staged_files {
            let path = data.join(sanitize_relative_path(file)?);
            if !path.starts_with(&staging) || path == staging {
                return Err("事务日志中的暂存文件越界".into());
            }
            remove_file_if_present(&path)?;
            if let Some(parent) = path.parent().filter(|p| *p != staging) {
                let _ = fs::remove_dir(parent);
            }
        }
        ("SUCCESS", format!("已升级至 v{}。", journal.target_version))
    } else {
        (
            "ROLLED_BACK",
            format!("更新未完成，已恢复至 v{}。", journal.from_version),
        )
    };
    remove_file_if_present(&pending_update_path(data))?;
    remove_tree_if_present(&scratch)?;
    let message = if journal.database_snapshot {
        format!("{message} 数据库备份保存在数据目录的 backups 文件夹。")
    } else {
        message
    };
    write_last_outcome(
        data,
        status,
        &journal.from_version,
        &journal.target_version,
        &message,
    );
    remove_file_if_present(&journal_path(data))
}

fn restore_backups_reverse(
    work: &Path,
    scratch: &Path,
    entries: &[JournalEntry],
) -> Result<(), Vec<String>> {
    let mut errors = Vec::new();
    for (i, entry) in entries.iter().enumerate().rev() {
        let target = work.join(&entry.target);
        let backup = scratch.join(format!("old-{i}"));
        let prepared = scratch.join(format!("new-{i}"));
        let result: Result<(), String> = (|| {
            assert_path_safe_under_work(work, &target)?;
            assert_plain_path(&backup)?;
            assert_plain_path(&prepared)?;
            let target_present = present(&target)?;
            let prepared_present = present(&prepared)?;
            let backup_present = present(&backup)?;
            if entry.had_original && !backup_present {
                return if target_present && prepared_present {
                    Ok(())
                } else {
                    Err("无法确认目标已还原，原组件备份缺失".into())
                };
            }
            if target_present {
                if prepared_present {
                    return Err("目标与待应用组件同时存在，无法安全恢复".into());
                }
                if entry.is_dir {
                    assert_plain_tree(&target)?;
                }
                // 先把新版移回暂存。这样恢复旧版后即使立刻断电，目录状态也能证明该项已还原。
                rename_with_retry(&target, &prepared).map_err(|e| e.to_string())?;
            }
            if entry.had_original {
                if entry.is_dir {
                    assert_plain_tree(&backup)?;
                }
                rename_with_retry(&backup, &target).map_err(|e| e.to_string())?;
            }
            Ok(())
        })();
        if let Err(err) = result {
            errors.push(format!("{}: {err}", entry.target));
        }
    }
    if errors.is_empty() {
        Ok(())
    } else {
        Err(errors)
    }
}

fn present(path: &Path) -> Result<bool, String> {
    match fs::symlink_metadata(path) {
        Ok(_) => Ok(true),
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(false),
        Err(e) => Err(e.to_string()),
    }
}

fn remove_file_if_present(path: &Path) -> Result<(), String> {
    assert_plain_path(path)?;
    match fs::remove_file(path) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == io::ErrorKind::NotFound => Ok(()),
        Err(e) => Err(format!("删除 {} 失败: {e}", path.display())),
    }
}

fn remove_tree_if_present(path: &Path) -> Result<(), String> {
    assert_plain_path(path)?;
    if present(path)? {
        assert_plain_tree(path)?;
        fs::remove_dir_all(path).map_err(|e| format!("清理 {} 失败: {e}", path.display()))?;
    }
    Ok(())
}

fn copy_synced(from: &Path, to: &Path) -> Result<(), String> {
    assert_plain_path(from)?;
    assert_plain_path(to)?;
    let mut input = File::open(from).map_err(|e| e.to_string())?;
    let mut output = File::create_new(to).map_err(|e| e.to_string())?;
    io::copy(&mut input, &mut output).map_err(|e| e.to_string())?;
    output.sync_all().map_err(|e| e.to_string())
}

fn prepare_verified_file(
    from: &Path,
    to: &Path,
    component: &ManifestComponent,
) -> Result<(), String> {
    copy_synced(from, to)?;
    let size = fs::metadata(to).map_err(|e| e.to_string())?.len();
    let hash = sha256_file_hex(to).map_err(|e| e.to_string())?;
    if size != component.size || !sha256_eq(&hash, &component.sha256) {
        return Err(format!("组件 {} 复制后校验失败", component.target));
    }
    Ok(())
}

fn rename_with_retry(from: &Path, to: &Path) -> io::Result<()> {
    let mut last_err = None;
    for attempt in 0..20 {
        match durable_rename(from, to) {
            Ok(()) => return Ok(()),
            Err(e) => {
                last_err = Some(e);
                if attempt < 19 {
                    std::thread::sleep(Duration::from_millis(150));
                }
            }
        }
    }
    Err(last_err.unwrap_or_else(|| io::Error::other("rename failed")))
}

#[cfg(windows)]
fn durable_rename(from: &Path, to: &Path) -> io::Result<()> {
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::Storage::FileSystem::{
        MoveFileExW, MOVEFILE_REPLACE_EXISTING, MOVEFILE_WRITE_THROUGH,
    };
    let wide = |p: &Path| {
        p.as_os_str()
            .encode_wide()
            .chain(std::iter::once(0))
            .collect::<Vec<_>>()
    };
    // 不允许跨盘复制。事务目录与应用文件位于同一便携安装。
    let result = unsafe {
        MoveFileExW(
            wide(from).as_ptr(),
            wide(to).as_ptr(),
            MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH,
        )
    };
    if result == 0 {
        Err(io::Error::last_os_error())
    } else {
        Ok(())
    }
}

#[cfg(not(windows))]
fn durable_rename(from: &Path, to: &Path) -> io::Result<()> {
    fs::rename(from, to)?;
    if let Some(parent) = to.parent() {
        File::open(parent)?.sync_all()?;
    }
    if let Some(parent) = from.parent().filter(|p| Some(*p) != to.parent()) {
        File::open(parent)?.sync_all()?;
    }
    Ok(())
}

fn write_json_durable(path: &Path, value: &impl Serialize) -> Result<(), String> {
    assert_plain_path(path)?;
    let tmp = path.with_extension(format!("{}.tmp", new_nonce()));
    let result = (|| {
        let mut file = File::create_new(&tmp).map_err(|e| e.to_string())?;
        serde_json::to_writer_pretty(&mut file, value).map_err(|e| e.to_string())?;
        file.sync_all().map_err(|e| e.to_string())?;
        drop(file);
        rename_with_retry(&tmp, path).map_err(|e| e.to_string())
    })();
    if result.is_err() {
        let _ = remove_file_if_present(&tmp);
    }
    result
}

fn new_nonce() -> String {
    let now = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    format!("{now}-{}", std::process::id())
}

fn snapshot_database_at_cutover(
    work: &Path,
    data: &Path,
    pending: &PendingUpdateDescriptor,
) -> Result<bool, String> {
    let source = configured_database_path(work)?.unwrap_or_else(|| data.join("db").join("zeqi.db"));
    assert_plain_path(&source)?;
    if let Some(raw) = pending.database_path.as_deref() {
        let path = Path::new(raw);
        let expected = if path.is_absolute() {
            path.to_path_buf()
        } else {
            data.join(sanitize_relative_path(raw)?)
        };
        assert_plain_path(&expected)?;
        if fs::canonicalize(&expected).map_err(|e| e.to_string())?
            != fs::canonicalize(&source).map_err(|e| e.to_string())?
        {
            return Err("当前数据库路径与预约更新时不一致，请重新检查或选择立即更新".into());
        }
    }
    if !present(&source)? {
        return if pending.database_path.is_none() && pending.db_backup_path.is_none() {
            Ok(false)
        } else {
            Err("实际切换前找不到待备份的数据库".into())
        };
    }
    if !source.is_file() {
        return Err("待备份的数据库不是普通文件".into());
    }
    let file_name = source
        .file_name()
        .ok_or("缺少数据库文件名")?
        .to_string_lossy();
    // WAL 与回滚日志包含数据库内容，SQLite 共享内存索引可从 WAL 重建。
    let files = [
        (source.clone(), "zeqi.db"),
        (
            source.with_file_name(format!("{file_name}-wal")),
            "zeqi.db-wal",
        ),
        (
            source.with_file_name(format!("{file_name}-journal")),
            "zeqi.db-journal",
        ),
    ];
    let fingerprint = |path: &Path| -> Result<Option<String>, String> {
        assert_plain_path(path)?;
        if !present(path)? {
            return Ok(None);
        }
        if !path.is_file() {
            return Err("数据库日志不是普通文件".into());
        }
        Ok(Some(sha256_file_hex(path).map_err(|e| e.to_string())?))
    };
    let before = files
        .iter()
        .map(|(path, _)| fingerprint(path))
        .collect::<Result<Vec<_>, _>>()?;
    let backups = data.join("backups");
    assert_plain_path(&backups)?;
    fs::create_dir_all(&backups).map_err(|e| e.to_string())?;
    let nonce = new_nonce();
    let temp = backups.join(format!(".cutover-{nonce}.tmp"));
    let dest = backups.join(format!(
        "zeqi-pre-v{}-{nonce}-cutover",
        normalize_version(&pending.from_version)
    ));
    assert_plain_path(&dest)?;
    fs::create_dir(&temp).map_err(|e| e.to_string())?;
    let result = (|| {
        for ((path, name), expected) in files.iter().zip(&before) {
            let Some(expected) = expected else { continue };
            let output = temp.join(name);
            copy_synced(path, &output)?;
            if sha256_file_hex(&output).map_err(|e| e.to_string())? != *expected {
                return Err("复制期间数据库发生变化，暂缓更新".into());
            }
        }
        let after = files
            .iter()
            .map(|(path, _)| fingerprint(path))
            .collect::<Result<Vec<_>, _>>()?;
        if after != before {
            return Err("备份期间数据库仍有写入，暂缓更新".into());
        }
        rename_with_retry(&temp, &dest).map_err(|e| e.to_string())?;
        Ok(true)
    })();
    if result.is_err() {
        let _ = remove_tree_if_present(&temp);
    } else {
        let _ = prune_database_backups(&backups);
    }
    result
}

fn configured_database_path(work: &Path) -> Result<Option<PathBuf>, String> {
    let Some(value) = ["SPRING_DATASOURCE_URL", "ZEQI_DB_URL"]
        .iter()
        .find_map(|name| std::env::var(name).ok().filter(|v| !v.trim().is_empty()))
    else {
        return Ok(None);
    };
    let raw = value
        .trim()
        .strip_prefix("jdbc:sqlite:")
        .ok_or("数据源不是可备份的 SQLite 文件")?;
    let file = raw.split('?').next().unwrap_or_default();
    if file.starts_with("file:/") {
        return tauri::Url::parse(file)
            .ok()
            .and_then(|uri| uri.to_file_path().ok())
            .map(Some)
            .ok_or_else(|| "无法识别 SQLite 数据库地址".into());
    }
    let path = Path::new(file.strip_prefix("file:").unwrap_or(file));
    if path.as_os_str().is_empty() || path == Path::new(":memory:") {
        return Err("数据源缺少可备份的 SQLite 数据库文件".into());
    }
    Ok(Some(work.join(path)))
}

fn prune_database_backups(dir: &Path) -> Result<(), String> {
    assert_plain_path(dir)?;
    let mut entries = Vec::new();
    for item in fs::read_dir(dir).map_err(|e| e.to_string())? {
        let item = item.map_err(|e| e.to_string())?;
        let path = item.path();
        let name = item.file_name();
        let name = name.to_string_lossy();
        let meta = fs::symlink_metadata(&path).map_err(|e| e.to_string())?;
        if !is_link_or_reparse(&path, &meta) && name.starts_with("zeqi-pre-v") {
            if (meta.is_file() && name.ends_with(".db"))
                || (meta.is_dir() && name.ends_with("-cutover") && owns_database_snapshot(&path))
            {
                entries.push((meta.modified().unwrap_or(UNIX_EPOCH), path));
            }
        }
    }
    entries.sort_by(|a, b| b.cmp(a));
    for (_, path) in entries.into_iter().skip(5) {
        if path.is_dir() {
            remove_tree_if_present(&path)?;
        } else {
            remove_file_if_present(&path)?;
        }
    }
    Ok(())
}

fn owns_database_snapshot(path: &Path) -> bool {
    path.join("zeqi.db").is_file()
        && fs::read_dir(path).is_ok_and(|mut items| {
            items.all(|item| {
                item.is_ok_and(|item| {
                    item.file_type().is_ok_and(|kind| kind.is_file())
                        && matches!(
                            item.file_name().to_str(),
                            Some("zeqi.db" | "zeqi.db-wal" | "zeqi.db-shm" | "zeqi.db-journal")
                        )
                })
            })
        })
}

pub fn read_app_version(path: &Path) -> Result<String, String> {
    let file = File::open(path).map_err(|e| format!("读取当前后端构建版本失败: {e}"))?;
    let mut archive =
        zip::ZipArchive::new(file).map_err(|e| format!("解析当前后端 JAR 失败: {e}"))?;
    for name in BUILD_INFO_FILES {
        if let Ok(entry) = archive.by_name(name) {
            let mut text = String::new();
            entry
                .take(8192)
                .read_to_string(&mut text)
                .map_err(|e| e.to_string())?;
            for line in text.lines() {
                if let Some((key, value)) = line.split_once('=') {
                    if key.trim() == "build.version" && valid_version(value) {
                        return Ok(normalize_version(value));
                    }
                }
            }
        }
    }
    Err("当前后端 JAR 缺少有效的 build.version".into())
}

pub fn verify_ed25519(
    public_key: &[u8; 32],
    payload: &[u8],
    sig_base64: &str,
) -> Result<(), String> {
    let key = VerifyingKey::from_bytes(public_key)
        .map_err(|e| format!("初始化 Ed25519 公钥失败: {e}"))?;
    let sig_bytes = BASE64
        .decode(sig_base64.trim())
        .map_err(|e| format!("签名 Base64 解码失败: {e}"))?;
    let sig_arr: [u8; 64] = sig_bytes
        .try_into()
        .map_err(|_| "Ed25519 签名长度必须为 64 字节".to_string())?;
    key.verify_strict(payload, &Signature::from_bytes(&sig_arr))
        .map_err(|_| "更新清单 Ed25519 数字签名校验失败，已拒绝应用".to_string())
}

fn validate_component_whitelist(id: &str, comp: &ManifestComponent) -> Result<(), String> {
    let target = comp.target.trim().replace('\\', "/");
    let lower = target.to_ascii_lowercase();
    if target.contains("..")
        || target.starts_with('/')
        || target.contains(':')
        || lower == "data"
        || lower.starts_with("data/")
    {
        return Err(format!("拒绝非法目标路径 ({id}): {target}"));
    }
    match comp.kind.as_str() {
        "file" => {
            if !ALLOWED_FILE_TARGETS.contains(&target.as_str()) {
                return Err(format!("文件目标不在白名单内 ({id}): {target}"));
            }
        }
        "zip-dir" => {
            if !ALLOWED_DIR_TARGETS.contains(&target.as_str()) {
                return Err(format!("目录目标不在白名单内 ({id}): {target}"));
            }
        }
        "zip-files" => {
            if target != "." {
                return Err(format!("zip-files 仅允许根目录白名单释放 ({id}): {target}"));
            }
            if comp.allowed_entries.is_empty() {
                return Err(format!("zip-files 缺少 allowedEntries ({id})"));
            }
            for entry in &comp.allowed_entries {
                if !ALLOWED_LEGAL_ENTRIES.contains(&entry.as_str()) {
                    return Err(format!("zip-files 条目不在白名单内: {entry}"));
                }
            }
        }
        other => return Err(format!("不支持自动替换的组件类型 ({id}): {other}")),
    }
    Ok(())
}

fn extract_zip_safely(
    zip_path: &Path,
    dest_dir: &Path,
    allowed_flat_entries: Option<&[String]>,
) -> Result<(), String> {
    assert_plain_path(dest_dir)?;
    fs::create_dir(dest_dir).map_err(|e| format!("创建临时解压目录失败: {e}"))?;

    let file = File::open(zip_path).map_err(|e| format!("打开更新压缩包失败: {e}"))?;
    let mut archive =
        zip::ZipArchive::new(file).map_err(|e| format!("解析 ZIP 更新包失败: {e}"))?;
    let mut total_written: u64 = 0;

    for i in 0..archive.len() {
        let mut entry = archive
            .by_index(i)
            .map_err(|e| format!("读取 ZIP 条目失败: {e}"))?;
        if entry.is_symlink() {
            return Err("拒绝包含符号链接的更新压缩包".into());
        }
        let Some(rel_path) = entry.enclosed_name().map(|p| p.to_path_buf()) else {
            return Err(format!("检测到非法 ZIP 路径（Zip-Slip）: {}", entry.name()));
        };

        if let Some(allowed) = allowed_flat_entries {
            if entry.is_dir() {
                continue;
            }
            let flat_name = rel_path.to_string_lossy().replace('\\', "/");
            if !allowed.iter().any(|a| a == &flat_name) {
                return Err(format!("压缩包包含白名单外条目: {flat_name}"));
            }
        }

        let out_path = dest_dir.join(&rel_path);
        if entry.is_dir() {
            fs::create_dir_all(&out_path).map_err(|e| format!("创建解压子目录失败: {e}"))?;
            continue;
        }
        if let Some(parent) = out_path.parent() {
            fs::create_dir_all(parent).map_err(|e| format!("创建解压父目录失败: {e}"))?;
        }
        let mut out_file =
            File::create_new(&out_path).map_err(|e| format!("写入解压文件失败: {e}"))?;
        let mut buf = [0u8; 32768];
        loop {
            let n = entry
                .read(&mut buf)
                .map_err(|e| format!("读取压缩条目内容失败: {e}"))?;
            if n == 0 {
                break;
            }
            total_written = total_written.saturating_add(n as u64);
            if total_written > MAX_ZIP_EXTRACT_BYTES {
                return Err("更新压缩包解压体积超过安全上限".into());
            }
            out_file
                .write_all(&buf[..n])
                .map_err(|e| format!("写出解压文件失败: {e}"))?;
        }
        out_file
            .sync_all()
            .map_err(|e| format!("保存解压文件失败: {e}"))?;
    }

    Ok(())
}

fn sanitize_relative_path(raw: &str) -> Result<PathBuf, String> {
    let normalized = raw.trim().replace('\\', "/");
    let p = Path::new(&normalized);
    let mut clean = PathBuf::new();
    for comp in p.components() {
        match comp {
            Component::Normal(seg) => clean.push(seg),
            Component::CurDir => {}
            _ => return Err(format!("拒绝非法相对路径: {raw}")),
        }
    }
    if clean.as_os_str().is_empty() {
        return Err("相对路径不能为空".into());
    }
    Ok(clean)
}

pub(crate) fn assert_plain_path(path: &Path) -> Result<(), String> {
    let ancestors: Vec<_> = path.ancestors().collect();
    for ancestor in ancestors.into_iter().rev() {
        match fs::symlink_metadata(ancestor) {
            Ok(meta) if is_link_or_reparse(ancestor, &meta) => {
                return Err(format!(
                    "拒绝含符号链接或重解析点的路径: {}",
                    ancestor.display()
                ));
            }
            Ok(_) => {}
            Err(e) if e.kind() == io::ErrorKind::NotFound => {}
            Err(e) => return Err(format!("检查 {} 失败: {e}", ancestor.display())),
        }
    }
    Ok(())
}

fn is_link_or_reparse(path: &Path, meta: &fs::Metadata) -> bool {
    if meta.file_type().is_symlink() {
        return true;
    }
    #[cfg(windows)]
    {
        use std::os::windows::fs::MetadataExt;
        use windows_sys::Win32::Storage::FileSystem::FILE_ATTRIBUTE_REPARSE_POINT;
        if meta.file_attributes() & FILE_ATTRIBUTE_REPARSE_POINT != 0 {
            return !windows_reparse_tag(path).is_some_and(is_benign_windows_reparse_tag);
        }
    }
    #[cfg(not(windows))]
    let _ = path;
    false
}

/// 仅放行不会重定向路径的 Windows 系统透明标签（OneDrive / Cloud Files API 与 WOF 压缩），
/// 所有符号链接、NTFS 目录联接点（MOUNT_POINT）、应用别名与未知标签一律拒绝。
#[cfg(any(windows, test))]
fn is_benign_windows_reparse_tag(tag: u32) -> bool {
    const IO_REPARSE_TAG_CLOUD: u32 = 0x9000_001A;
    const IO_REPARSE_TAG_CLOUD_MASK: u32 = 0x0000_F000;
    const IO_REPARSE_TAG_ONEDRIVE: u32 = 0x8000_0021;
    const IO_REPARSE_TAG_WOF: u32 = 0x8000_0017;

    (tag & !IO_REPARSE_TAG_CLOUD_MASK) == IO_REPARSE_TAG_CLOUD
        || tag == IO_REPARSE_TAG_ONEDRIVE
        || tag == IO_REPARSE_TAG_WOF
}

#[cfg(windows)]
fn windows_reparse_tag(path: &Path) -> Option<u32> {
    use std::os::windows::ffi::OsStrExt;
    use windows_sys::Win32::Foundation::INVALID_HANDLE_VALUE;
    use windows_sys::Win32::Storage::FileSystem::{FindClose, FindFirstFileW, WIN32_FIND_DATAW};

    let mut wide: Vec<u16> = path.as_os_str().encode_wide().collect();
    if path.parent().is_some() {
        while matches!(wide.last(), Some(&b) if b == b'\\' as u16 || b == b'/' as u16) {
            wide.pop();
        }
    }
    if wide.is_empty() {
        return None;
    }
    wide.push(0);

    let mut data: WIN32_FIND_DATAW = unsafe { std::mem::zeroed() };
    let handle = unsafe { FindFirstFileW(wide.as_ptr(), &mut data) };
    if handle == INVALID_HANDLE_VALUE {
        return None;
    }
    unsafe {
        FindClose(handle);
    }
    Some(data.dwReserved0)
}

fn assert_plain_tree(path: &Path) -> Result<(), String> {
    assert_plain_path(path)?;
    let mut dirs = vec![path.to_path_buf()];
    while let Some(dir) = dirs.pop() {
        for child in fs::read_dir(dir).map_err(|e| e.to_string())? {
            let child = child.map_err(|e| e.to_string())?.path();
            let meta = fs::symlink_metadata(&child).map_err(|e| e.to_string())?;
            if is_link_or_reparse(&child, &meta) {
                return Err(format!("拒绝操作含重解析点的目录: {}", child.display()));
            }
            if meta.is_dir() {
                dirs.push(child);
            }
        }
    }
    Ok(())
}

fn assert_path_safe_under_work(work: &Path, target: &Path) -> Result<(), String> {
    if !target.starts_with(work) || target == work || target.starts_with(work.join("data")) {
        return Err(format!("更新目标越出允许的安装路径: {}", target.display()));
    }
    assert_plain_path(target)
}

pub fn sha256_file_hex(path: &Path) -> io::Result<String> {
    let mut file = File::open(path)?;
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 65536];
    loop {
        let n = file.read(&mut buf)?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Ok(hex::encode(hasher.finalize()))
}

fn sha256_eq(a: &str, b: &str) -> bool {
    a.len() == 64 && b.len() == 64 && a.eq_ignore_ascii_case(b)
}

pub fn normalize_version(raw: &str) -> String {
    let trimmed = raw.trim();
    let stripped = trimmed
        .strip_prefix('v')
        .or_else(|| trimmed.strip_prefix('V'))
        .unwrap_or(trimmed)
        .trim();
    if stripped.is_empty() {
        "0.0.0".to_string()
    } else {
        stripped.to_string()
    }
}

fn version_parts(version: &str) -> (&str, Option<&str>, Option<&str>) {
    let (core_and_pre, build) = version
        .split_once('+')
        .map_or((version, None), |(v, b)| (v, Some(b)));
    let (core, pre) = core_and_pre
        .split_once('-')
        .map_or((core_and_pre, None), |(v, p)| (v, Some(p)));
    (core, pre, build)
}

fn numeric(id: &str) -> bool {
    !id.is_empty() && id.bytes().all(|b| b.is_ascii_digit())
}

fn valid_version(raw: &str) -> bool {
    if raw.trim().trim_start_matches(['v', 'V']).trim().is_empty() {
        return false;
    }
    let version = normalize_version(raw);
    let (core, pre, build) = version_parts(&version);
    let valid_id =
        |id: &str| !id.is_empty() && id.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-');
    let no_leading_zero = |id: &str| id.len() == 1 || !id.starts_with('0');
    core.split('.').count() == 3
        && core.split('.').all(|id| numeric(id) && no_leading_zero(id))
        && pre.is_none_or(|p| {
            p.split('.')
                .all(|id| valid_id(id) && (!numeric(id) || no_leading_zero(id)))
        })
        && build.is_none_or(|b| b.split('.').all(valid_id))
}

pub fn compare_versions(a: &str, b: &str) -> i32 {
    use std::cmp::Ordering::*;
    let (a, b) = (normalize_version(a), normalize_version(b));
    let (core_a, pre_a, _) = version_parts(&a);
    let (core_b, pre_b, _) = version_parts(&b);
    let numeric_cmp = |x: &str, y: &str| x.len().cmp(&y.len()).then_with(|| x.cmp(y));
    for (x, y) in core_a.split('.').zip(core_b.split('.')) {
        let order = numeric_cmp(x, y);
        if order != Equal {
            return order as i32;
        }
    }
    let core_order = core_a.split('.').count().cmp(&core_b.split('.').count());
    if core_order != Equal {
        return core_order as i32;
    }
    match (pre_a, pre_b) {
        (None, None) => 0,
        (None, Some(_)) => 1,
        (Some(_), None) => -1,
        (Some(x), Some(y)) => {
            for (left, right) in x.split('.').zip(y.split('.')) {
                let order = match (numeric(left), numeric(right)) {
                    (true, true) => numeric_cmp(left, right),
                    (true, false) => Less,
                    (false, true) => Greater,
                    _ => left.cmp(right),
                };
                if order != Equal {
                    return order as i32;
                }
            }
            x.split('.').count().cmp(&y.split('.').count()) as i32
        }
    }
}

fn now_epoch_string() -> String {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs().to_string())
        .unwrap_or_else(|_| "0".into())
}

#[cfg(test)]
mod tests {
    use super::*;
    use ed25519_dalek::{Signer, SigningKey};
    use zip::write::SimpleFileOptions;

    fn make_keypair() -> (SigningKey, [u8; 32]) {
        let seed: [u8; 32] = [7u8; 32];
        let sk = SigningKey::from_bytes(&seed);
        let pk = sk.verifying_key().to_bytes();
        (sk, pk)
    }

    fn write_zip(path: &Path, entries: &[(&str, &[u8])]) {
        let f = File::create(path).expect("create zip");
        let mut zw = zip::ZipWriter::new(f);
        let opts = SimpleFileOptions::default();
        for (name, data) in entries {
            zw.start_file(*name, opts).expect("start zip entry");
            zw.write_all(data).expect("write zip entry");
        }
        zw.finish().expect("finish zip");
    }

    fn setup_portable_env(tag: &str) -> (PathBuf, PathBuf) {
        let root = std::env::temp_dir().join(format!(
            "zeqi-updater-test-{}-{}-{}",
            tag,
            std::process::id(),
            SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap()
                .as_nanos()
        ));
        let _ = fs::remove_dir_all(&root);
        let data = root.join("data");
        fs::create_dir_all(root.join("app")).unwrap();
        fs::create_dir_all(root.join("runtime").join("patchright-driver")).unwrap();
        fs::create_dir_all(data.join(".updater").join("staging").join("1.4.1")).unwrap();
        write_zip(
            &root.join("app").join("zeqi.jar"),
            &[(
                "BOOT-INF/classes/META-INF/build-info.properties",
                b"build.version=1.4.0\n",
            )],
        );
        fs::write(root.join("LICENSE"), b"OLD-LICENSE").unwrap();
        fs::write(root.join("NOTICE"), b"OLD-NOTICE").unwrap();
        fs::write(root.join("THIRD_PARTY_NOTICES.md"), b"OLD-TPN").unwrap();
        fs::write(
            root.join("runtime")
                .join("patchright-driver")
                .join(".version"),
            b"1.62.0",
        )
        .unwrap();
        fs::write(data.join("personal.txt"), b"USER-RESUME-DO-NOT-TOUCH").unwrap();
        (root, data)
    }

    #[test]
    fn interrupted_swap_recovers_even_when_the_installed_jar_is_missing() {
        let (root, data) = setup_portable_env("interrupted");
        let (root, data) = verified_roots(&root, &data).unwrap();
        let mut journal = fixture_journal();
        let scratch = journal_scratch(&data, &journal);
        fs::create_dir(&scratch).unwrap();
        let target = root.join("app/zeqi.jar");
        let new_jar = plan_entry(&root, &scratch, &mut journal, "app/zeqi.jar", false).unwrap();
        fs::write(&new_jar, b"prepared replacement").unwrap();
        fs::write(pending_update_path(&data), b"pending fixture").unwrap();
        write_json_durable(&journal_path(&data), &journal).unwrap();
        durable_rename(&target, &scratch.join("old-0")).unwrap();
        assert!(!target.exists());

        assert!(recover_interrupted_update(&root, &data).unwrap());
        assert_eq!(read_app_version(&target).unwrap(), "1.4.0");
        assert!(!has_pending_update(&data));
        assert!(!has_update_journal(&data));
        assert!(!recover_interrupted_update(&root, &data).unwrap());
        remove_tree_if_present(&root).unwrap();
    }

    #[test]
    fn recovery_retains_journal_and_backup_until_it_can_restore_every_target() {
        let (root, data) = setup_portable_env("rollback-retry");
        let (root, data) = verified_roots(&root, &data).unwrap();
        let mut journal = fixture_journal();
        let scratch = journal_scratch(&data, &journal);
        fs::create_dir(&scratch).unwrap();
        let target = root.join("app/zeqi.jar");
        let prepared = plan_entry(&root, &scratch, &mut journal, "app/zeqi.jar", false).unwrap();
        fs::write(&prepared, b"new jar").unwrap();
        write_json_durable(&journal_path(&data), &journal).unwrap();
        durable_rename(&target, &scratch.join("old-0")).unwrap();
        durable_rename(&prepared, &target).unwrap();
        // 模拟恢复前发现事务暂存位置不能安全写入。
        fs::create_dir(&prepared).unwrap();
        assert!(recover_interrupted_update(&root, &data).is_err());
        assert!(has_update_journal(&data));
        assert!(scratch.join("old-0").is_file());
        let outcome: LastUpdateOutcome = serde_json::from_slice(
            &fs::read(data.join(UPDATER_DIR).join(LAST_OUTCOME_FILE)).unwrap(),
        )
        .unwrap();
        assert_eq!(outcome.status, "ERROR");
        fs::remove_dir(&prepared).unwrap();
        assert!(recover_interrupted_update(&root, &data).unwrap());
        assert_eq!(read_app_version(&target).unwrap(), "1.4.0");
        assert!(!has_update_journal(&data));
        remove_tree_if_present(&root).unwrap();
    }

    fn fixture_journal() -> UpdateJournal {
        UpdateJournal {
            nonce: new_nonce(),
            phase: JournalPhase::Applying,
            from_version: "1.4.0".into(),
            target_version: "1.4.1".into(),
            entries: Vec::new(),
            staged_files: Vec::new(),
            database_snapshot: false,
            installed: None,
        }
    }

    #[test]
    fn semver_compares_numeric_prerelease_parts_and_ignores_build_metadata() {
        assert!(compare_versions("v1.4.1-rc.10", "1.4.1-rc.9") > 0);
        assert!(compare_versions("1.4.1-rc.9", "1.4.1-rc.beta") < 0);
        assert_eq!(compare_versions("1.4.1+x", "1.4.1+y"), 0);
        assert!(!valid_version("1.4.1-rc.01"));
    }

    #[test]
    fn apply_commit_and_rollback_preserve_user_data_and_verify_ed25519() {
        let (sk, pk) = make_keypair();
        let (root, data) = setup_portable_env("commit");

        let new_jar = data
            .join(".updater")
            .join("staging")
            .join("1.4.1")
            .join("zeqi-app-v1.4.1.jar");
        fs::write(&new_jar, b"NEW-JAR-V141-BYTES").unwrap();
        let jar_sha = sha256_file_hex(&new_jar).unwrap();

        let legal_zip = data
            .join(".updater")
            .join("staging")
            .join("1.4.1")
            .join("zeqi-legal-v1.4.1.zip");
        write_zip(
            &legal_zip,
            &[
                ("LICENSE", b"NEW-LICENSE"),
                ("NOTICE", b"NEW-NOTICE"),
                ("THIRD_PARTY_NOTICES.md", b"NEW-TPN"),
            ],
        );
        let legal_sha = sha256_file_hex(&legal_zip).unwrap();

        let manifest = ManifestPayload {
            schema_version: 1,
            version: "1.4.1".into(),
            min_shell_version: Some("1.1.0".into()),
            components: BTreeMap::from([
                (
                    "app".into(),
                    ManifestComponent {
                        version: Some("1.4.1".into()),
                        kind: "file".into(),
                        target: "app/zeqi.jar".into(),
                        asset: Some("zeqi-app-v1.4.1.jar".into()),
                        allowed_entries: vec![],
                        size: fs::metadata(&new_jar).unwrap().len(),
                        sha256: jar_sha.clone(),
                    },
                ),
                (
                    "legal".into(),
                    ManifestComponent {
                        version: Some("1.4.1".into()),
                        kind: "zip-files".into(),
                        target: ".".into(),
                        asset: Some("zeqi-legal-v1.4.1.zip".into()),
                        allowed_entries: vec![
                            "LICENSE".into(),
                            "NOTICE".into(),
                            "THIRD_PARTY_NOTICES.md".into(),
                        ],
                        size: fs::metadata(&legal_zip).unwrap().len(),
                        sha256: legal_sha.clone(),
                    },
                ),
            ]),
        };

        let manifest_bytes = serde_json::to_vec(&manifest).unwrap();
        let sig_b64 = BASE64.encode(sk.sign(&manifest_bytes).to_bytes());
        let pending = PendingUpdateDescriptor {
            schema_version: 1,
            from_version: "1.4.0".into(),
            target_version: "1.4.1".into(),
            created_at: Some("2026-12-01T00:00:00Z".into()),
            mode: Some("NOW".into()),
            manifest_base64: BASE64.encode(&manifest_bytes),
            signature_base64: sig_b64,
            db_backup_path: None,
            database_path: None,
            components: vec![
                StagedComponent {
                    id: "app".into(),
                    kind: "file".into(),
                    target: "app/zeqi.jar".into(),
                    staged_relative_path: ".updater/staging/1.4.1/zeqi-app-v1.4.1.jar".into(),
                    allowed_entries: vec![],
                    sha256: jar_sha,
                    size: fs::metadata(&new_jar).unwrap().len(),
                    version: Some("1.4.1".into()),
                },
                StagedComponent {
                    id: "legal".into(),
                    kind: "zip-files".into(),
                    target: ".".into(),
                    staged_relative_path: ".updater/staging/1.4.1/zeqi-legal-v1.4.1.zip".into(),
                    allowed_entries: vec![
                        "LICENSE".into(),
                        "NOTICE".into(),
                        "THIRD_PARTY_NOTICES.md".into(),
                    ],
                    sha256: legal_sha,
                    size: fs::metadata(&legal_zip).unwrap().len(),
                    version: Some("1.4.1".into()),
                },
            ],
        };
        fs::write(
            pending_update_path(&data),
            serde_json::to_vec(&pending).unwrap(),
        )
        .unwrap();
        let (newer_install, newer_data) = setup_portable_env("stale-pending");
        let newer_jar = newer_install.join("app/zeqi.jar");
        write_zip(
            &newer_jar,
            &[(
                "BOOT-INF/classes/META-INF/build-info.properties",
                b"build.version=1.4.2\n",
            )],
        );
        fs::write(
            pending_update_path(&newer_data),
            serde_json::to_vec(&pending).unwrap(),
        )
        .unwrap();
        assert!(
            apply_pending_update(&newer_install, &newer_data, "1.1.0", &pk)
                .unwrap()
                .is_none()
        );
        assert_eq!(read_app_version(&newer_jar).unwrap(), "1.4.2");
        assert!(!has_pending_update(&newer_data));
        remove_tree_if_present(&newer_install).unwrap();

        // 1. 正常应用并提交
        let tx = apply_pending_update(&root, &data, "1.1.0", &pk)
            .expect("apply should succeed")
            .expect("tx should exist");
        assert_eq!(
            fs::read(root.join("app").join("zeqi.jar")).unwrap(),
            b"NEW-JAR-V141-BYTES"
        );
        assert_eq!(fs::read(root.join("LICENSE")).unwrap(), b"NEW-LICENSE");
        assert_eq!(
            fs::read(data.join("personal.txt")).unwrap(),
            b"USER-RESUME-DO-NOT-TOUCH"
        );
        tx.commit().unwrap();
        assert!(!has_pending_update(&data));
        assert!(data.join(".updater").join(INSTALLED_FILE).is_file());
        assert!(data.join(".updater").join(LAST_OUTCOME_FILE).is_file());

        // 2. 模拟应用后自检失败 -> 自动回滚
        let (root2, data2) = setup_portable_env("rollback");
        let new_jar2 = data2
            .join(".updater")
            .join("staging")
            .join("1.4.1")
            .join("zeqi-app-v1.4.1.jar");
        fs::write(&new_jar2, b"BROKEN-NEW-JAR").unwrap();
        let jar2_sha = sha256_file_hex(&new_jar2).unwrap();
        let manifest2 = ManifestPayload {
            schema_version: 1,
            version: "1.4.1".into(),
            min_shell_version: Some("1.1.0".into()),
            components: BTreeMap::from([(
                "app".into(),
                ManifestComponent {
                    version: Some("1.4.1".into()),
                    kind: "file".into(),
                    target: "app/zeqi.jar".into(),
                    asset: Some("zeqi-app-v1.4.1.jar".into()),
                    allowed_entries: vec![],
                    size: fs::metadata(&new_jar2).unwrap().len(),
                    sha256: jar2_sha.clone(),
                },
            )]),
        };
        let mb2 = serde_json::to_vec(&manifest2).unwrap();
        let sig2 = BASE64.encode(sk.sign(&mb2).to_bytes());
        let pending2 = PendingUpdateDescriptor {
            schema_version: 1,
            from_version: "1.4.0".into(),
            target_version: "1.4.1".into(),
            created_at: None,
            mode: Some("NOW".into()),
            manifest_base64: BASE64.encode(&mb2),
            signature_base64: sig2,
            db_backup_path: None,
            database_path: None,
            components: vec![StagedComponent {
                id: "app".into(),
                kind: "file".into(),
                target: "app/zeqi.jar".into(),
                staged_relative_path: ".updater/staging/1.4.1/zeqi-app-v1.4.1.jar".into(),
                allowed_entries: vec![],
                sha256: jar2_sha,
                size: fs::metadata(&new_jar2).unwrap().len(),
                version: Some("1.4.1".into()),
            }],
        };
        fs::write(
            pending_update_path(&data2),
            serde_json::to_vec(&pending2).unwrap(),
        )
        .unwrap();

        let tx2 = apply_pending_update(&root2, &data2, "1.1.0", &pk)
            .expect("apply should stage")
            .expect("tx2");
        assert_eq!(
            fs::read(root2.join("app").join("zeqi.jar")).unwrap(),
            b"BROKEN-NEW-JAR"
        );
        tx2.rollback().unwrap();
        assert_eq!(
            read_app_version(&root2.join("app").join("zeqi.jar")).unwrap(),
            "1.4.0"
        );
        assert_eq!(
            fs::read(data2.join("personal.txt")).unwrap(),
            b"USER-RESUME-DO-NOT-TOUCH"
        );
        let outcome: LastUpdateOutcome = serde_json::from_slice(
            &fs::read(data2.join(".updater").join(LAST_OUTCOME_FILE)).unwrap(),
        )
        .unwrap();
        assert_eq!(outcome.status, "ROLLED_BACK");

        let _ = fs::remove_dir_all(&root);
        let _ = fs::remove_dir_all(&root2);
    }

    #[test]
    fn rejects_tampered_signature_and_data_dir_or_zip_slip() {
        let (sk, pk) = make_keypair();
        let (root, data) = setup_portable_env("security");
        let new_jar = data
            .join(".updater")
            .join("staging")
            .join("1.4.1")
            .join("zeqi-app-v1.4.1.jar");
        fs::write(&new_jar, b"NEW-JAR").unwrap();
        let jar_sha = sha256_file_hex(&new_jar).unwrap();

        // Case 1: 篡改签名拒绝
        let manifest = ManifestPayload {
            schema_version: 1,
            version: "1.4.1".into(),
            min_shell_version: None,
            components: BTreeMap::from([(
                "app".into(),
                ManifestComponent {
                    version: Some("1.4.1".into()),
                    kind: "file".into(),
                    target: "app/zeqi.jar".into(),
                    asset: Some("zeqi-app-v1.4.1.jar".into()),
                    allowed_entries: vec![],
                    size: 7,
                    sha256: jar_sha.clone(),
                },
            )]),
        };
        let mb = serde_json::to_vec(&manifest).unwrap();
        let mut bad_sig = sk.sign(&mb).to_bytes();
        bad_sig[0] ^= 0xFF;
        let bad_pending = PendingUpdateDescriptor {
            schema_version: 1,
            from_version: "1.4.0".into(),
            target_version: "1.4.1".into(),
            created_at: None,
            mode: Some("NOW".into()),
            manifest_base64: BASE64.encode(&mb),
            signature_base64: BASE64.encode(bad_sig),
            db_backup_path: None,
            database_path: None,
            components: vec![StagedComponent {
                id: "app".into(),
                kind: "file".into(),
                target: "app/zeqi.jar".into(),
                staged_relative_path: ".updater/staging/1.4.1/zeqi-app-v1.4.1.jar".into(),
                allowed_entries: vec![],
                sha256: jar_sha.clone(),
                size: 7,
                version: Some("1.4.1".into()),
            }],
        };
        fs::write(
            pending_update_path(&data),
            serde_json::to_vec(&bad_pending).unwrap(),
        )
        .unwrap();
        let err = apply_pending_update(&root, &data, "1.1.0", &pk).unwrap_err();
        assert!(err.contains("签名校验失败"), "unexpected err: {err}");
        assert_eq!(
            read_app_version(&root.join("app").join("zeqi.jar")).unwrap(),
            "1.4.0"
        );

        // Case 2: 目标试图指向 data/ 被白名单拦截
        let evil_comp = ManifestComponent {
            version: Some("1.4.1".into()),
            kind: "file".into(),
            target: "data/zeqi.db".into(),
            asset: Some("evil.db".into()),
            allowed_entries: vec![],
            size: 7,
            sha256: jar_sha.clone(),
        };
        assert!(validate_component_whitelist("evil", &evil_comp).is_err());

        // Case 3: Zip-Slip 被拦截
        let evil_zip = data
            .join(".updater")
            .join("staging")
            .join("1.4.1")
            .join("evil.zip");
        write_zip(&evil_zip, &[("../escaped.txt", b"pwn")]);
        let unpack = root.join("unpack-test");
        assert!(extract_zip_safely(&evil_zip, &unpack, None).is_err());

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn production_public_key_is_valid_ed25519_point() {
        let vk = VerifyingKey::from_bytes(&PRODUCTION_PUBLIC_KEY).expect("valid production pubkey");
        assert_eq!(
            hex::encode(vk.to_bytes()),
            "94b5b312f441ff6cb719f09f798e38d416987d7d10690f15aae14a391156d56a"
        );
    }

    #[test]
    fn rust_verifies_signature_generated_by_jdk21_sign_tool() {
        // 由 scripts/SignUpdateManifest.java (JDK 21 Ed25519) 实际签发的跨语言互操作测试向量
        let pub_hex = "f0f60913cc206d96caa119afd0112a799206c870411c2670c83482ac327b1a87";
        let pub_vec = hex::decode(pub_hex).expect("decode hex");
        let pub_bytes: [u8; 32] = pub_vec.try_into().expect("32 bytes");
        let payload = br#"{"version":"1.4.1"}"#;
        let sig_b64 = "tIeuMUMwSxrlx6DnzBUH/iwor3JRT8X/s3PQQQHmN7FO1qQYEIuiGantZUwj/ufRK8Fl/lppMCFg74smKe/8AA==";

        assert!(verify_ed25519(&pub_bytes, payload, sig_b64).is_ok());
        assert!(verify_ed25519(&pub_bytes, br#"{"version":"1.4.2"}"#, sig_b64).is_err());
    }

    #[test]
    fn benign_windows_reparse_tags_allow_cloud_and_wof_but_reject_redirects() {
        assert!(is_benign_windows_reparse_tag(0x9000_001A)); // IO_REPARSE_TAG_CLOUD
        assert!(is_benign_windows_reparse_tag(0x9000_101A)); // IO_REPARSE_TAG_CLOUD_1
        assert!(is_benign_windows_reparse_tag(0x9000_601A)); // IO_REPARSE_TAG_CLOUD_6
        assert!(is_benign_windows_reparse_tag(0x9000_F01A)); // IO_REPARSE_TAG_CLOUD_F
        assert!(is_benign_windows_reparse_tag(0x8000_0021)); // IO_REPARSE_TAG_ONEDRIVE
        assert!(is_benign_windows_reparse_tag(0x8000_0017)); // IO_REPARSE_TAG_WOF

        assert!(!is_benign_windows_reparse_tag(0xA000_000C)); // IO_REPARSE_TAG_SYMLINK
        assert!(!is_benign_windows_reparse_tag(0xA000_0003)); // IO_REPARSE_TAG_MOUNT_POINT
        assert!(!is_benign_windows_reparse_tag(0xA000_001D)); // IO_REPARSE_TAG_LX_SYMLINK
        assert!(!is_benign_windows_reparse_tag(0x8000_001B)); // IO_REPARSE_TAG_APPEXECLINK
        assert!(!is_benign_windows_reparse_tag(0));
    }

    #[cfg(windows)]
    #[test]
    fn rejects_ntfs_junctions_in_plain_path_and_tree() {
        let base = std::env::temp_dir().join(format!(
            "zeqi-junction-test-{}-{}",
            std::process::id(),
            new_nonce()
        ));
        let real_target = base.join("outside");
        let work_box = base.join("work");
        let junction = work_box.join("staging");
        fs::create_dir_all(&real_target).unwrap();
        fs::create_dir_all(&work_box).unwrap();

        let output = std::process::Command::new("cmd")
            .args(["/C", "mklink", "/J"])
            .arg(&junction)
            .arg(&real_target)
            .output()
            .expect("invoke mklink /J");
        if !output.status.success() {
            // 受限沙箱环境可能禁止创建 NTFS 重解析点；普通 Windows 会话下会完整执行以下断言
            let _ = fs::remove_dir_all(&base);
            return;
        }

        assert_eq!(windows_reparse_tag(&junction), Some(0xA000_0003));
        let extended = PathBuf::from(format!(r"\\?\{}", junction.display()));
        assert_eq!(windows_reparse_tag(&extended), Some(0xA000_0003));
        assert!(assert_plain_path(&junction).is_err());
        assert!(assert_plain_path(&junction.join("app.jar")).is_err());
        assert!(assert_plain_tree(&work_box).is_err());

        // 删除目标使联接点悬空后也必须继续拒绝
        fs::remove_dir(&real_target).unwrap();
        assert!(assert_plain_path(&junction).is_err());

        let _ = fs::remove_dir(&junction);
        let _ = fs::remove_dir_all(&base);
    }
}
