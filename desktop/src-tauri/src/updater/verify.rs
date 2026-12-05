use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::path::Path;

use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use ed25519_dalek::{Signature, VerifyingKey};
use sha2::{Digest, Sha256};

use super::fs_guard::{assert_plain_path, copy_synced};
use super::model::ManifestComponent;

const MAX_ZIP_EXTRACT_BYTES: u64 = 512 * 1024 * 1024;
pub(super) const ALLOWED_FILE_TARGETS: &[&str] = &["app/zeqi.jar", "app/template/zeqi.db"];
pub(super) const ALLOWED_DIR_TARGETS: &[&str] = &["runtime/patchright-driver", "runtime/jre", "runtime/node"];
pub(super) const ALLOWED_LEGAL_ENTRIES: &[&str] = &["LICENSE", "NOTICE", "THIRD_PARTY_NOTICES.md"];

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

pub(super) fn validate_component_whitelist(id: &str, comp: &ManifestComponent) -> Result<(), String> {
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
        "zip-bundle" => {
            if target != "." {
                return Err(format!("zip-bundle 仅允许根目录白名单释放 ({id}): {target}"));
            }
            if comp.allowed_entries.is_empty() {
                return Err(format!("zip-bundle 缺少 allowedEntries ({id})"));
            }
            let mut seen = std::collections::BTreeSet::new();
            for entry in &comp.allowed_entries {
                let s = entry.as_str();
                if !is_bundle_file_target(s) && !ALLOWED_DIR_TARGETS.contains(&s) {
                    return Err(format!("zip-bundle 条目不在白名单内: {entry}"));
                }
                if !seen.insert(s.to_ascii_lowercase()) {
                    return Err(format!("zip-bundle 存在重复目标: {entry}"));
                }
            }
        }
        other => return Err(format!("不支持自动替换的组件类型 ({id}): {other}")),
    }
    Ok(())
}

fn is_bundle_file_target(entry: &str) -> bool {
    ALLOWED_FILE_TARGETS.contains(&entry) || ALLOWED_LEGAL_ENTRIES.contains(&entry)
}

pub(super) fn verify_bundle_dir_complete(dir: &Path, target: &str) -> Result<(), String> {
    if !dir.is_dir() {
        return Err(format!("更新包缺少目标目录: {target}"));
    }
    let marker = match target {
        "runtime/patchright-driver" => "package/cli.js",
        "runtime/jre" => "bin/java.exe",
        "runtime/node" => "node.exe",
        _ => return Err(format!("未知运行时目录目标: {target}")),
    };
    let marker_path = dir.join(marker);
    let meta = fs::metadata(&marker_path)
        .map_err(|_| format!("更新包目录 {target} 缺少关键文件 {marker}"))?;
    if !meta.is_file() || meta.len() == 0 {
        return Err(format!("更新包目录 {target} 关键文件 {marker} 无效"));
    }
    Ok(())
}

enum ZipEntryPolicy<'a> {
    Any,
    FlatFiles(&'a [String]),
    Bundle(&'a [String]),
}

pub(super) fn extract_zip_safely(
    zip_path: &Path,
    dest_dir: &Path,
    allowed_flat_entries: Option<&[String]>,
) -> Result<(), String> {
    let policy = match allowed_flat_entries {
        Some(allowed) => ZipEntryPolicy::FlatFiles(allowed),
        None => ZipEntryPolicy::Any,
    };
    extract_zip_with_policy(zip_path, dest_dir, policy)
}

pub(super) fn extract_bundle_safely(
    zip_path: &Path,
    dest_dir: &Path,
    allowed_entries: &[String],
) -> Result<(), String> {
    extract_zip_with_policy(zip_path, dest_dir, ZipEntryPolicy::Bundle(allowed_entries))
}

fn is_allowed_bundle_dir(norm: &str, allowed: &[String]) -> bool {
    allowed.iter().any(|entry| {
        let e = entry.as_str();
        if ALLOWED_DIR_TARGETS.contains(&e) {
            norm == e || norm.starts_with(&format!("{e}/")) || e.starts_with(&format!("{norm}/"))
        } else {
            e.starts_with(&format!("{norm}/"))
        }
    })
}

fn is_allowed_bundle_file(norm: &str, allowed: &[String]) -> bool {
    allowed.iter().any(|entry| {
        let e = entry.as_str();
        if ALLOWED_DIR_TARGETS.contains(&e) {
            norm.starts_with(&format!("{e}/"))
        } else {
            norm == e
        }
    })
}

fn extract_zip_with_policy(
    zip_path: &Path,
    dest_dir: &Path,
    policy: ZipEntryPolicy<'_>,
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

        match policy {
            ZipEntryPolicy::Any => {}
            ZipEntryPolicy::FlatFiles(allowed) => {
                if entry.is_dir() {
                    continue;
                }
                let flat_name = rel_path.to_string_lossy().replace('\\', "/");
                if !allowed.iter().any(|a| a == &flat_name) {
                    return Err(format!("压缩包包含白名单外条目: {flat_name}"));
                }
            }
            ZipEntryPolicy::Bundle(allowed) => {
                let norm = rel_path.to_string_lossy().replace('\\', "/");
                let norm = norm.trim_end_matches('/');
                if norm.is_empty() {
                    if entry.is_dir() {
                        continue;
                    }
                    return Err("压缩包包含空路径条目".into());
                }
                if entry.is_dir() {
                    if !is_allowed_bundle_dir(norm, allowed) {
                        return Err(format!("压缩包包含白名单外目录: {norm}"));
                    }
                } else if !is_allowed_bundle_file(norm, allowed) {
                    return Err(format!("压缩包包含白名单外条目: {norm}"));
                }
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

pub(super) fn sha256_eq(a: &str, b: &str) -> bool {
    a.len() == 64 && b.len() == 64 && a.eq_ignore_ascii_case(b)
}

pub(super) fn prepare_verified_file(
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
