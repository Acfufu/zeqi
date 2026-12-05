use std::fs::File;
use std::io::Read;
use std::path::Path;
use std::time::{SystemTime, UNIX_EPOCH};

const BUILD_INFO_FILES: &[&str] = &[
    "BOOT-INF/classes/META-INF/build-info.properties",
    "META-INF/build-info.properties",
];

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

pub(super) fn valid_version(raw: &str) -> bool {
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

pub(super) fn now_epoch_string() -> String {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs().to_string())
        .unwrap_or_else(|_| "0".into())
}
