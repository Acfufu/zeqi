<#
.SYNOPSIS
    择栖 ZeQi 标准化 GitHub Release 一键校验与发布脚本（支持 Dry-Run 与 Draft 草稿防呆）。
.DESCRIPTION
    自动执行五道发版门禁：
      1. 单源版本号 8 处一致性核验（Gradle / YAML / 前端 / 桌面壳 / 更新日志）
      2. Git 分支、干净工作区与 Tag 状态校验
      3. 全内置便携包、模板库、SHA256SUMS、update-manifest.json 与 Ed25519 签名全量核验
      4. 从 doc/更新日志.md 自动生成规范 Release Notes（零 Emoji）
      5. 自动定位本机 gh CLI 并创建 GitHub Release（默认 --draft 草稿，人工确认后再点 Publish）
.EXAMPLE
    .\scripts\publish-release.ps1 -DryRun
    本地全量预检并生成 release-notes 预览，不推送 Git、不操作 GitHub。
.EXAMPLE
    .\scripts\publish-release.ps1
    推送 main 与 vX.Y.Z Tag，并在 GitHub 创建 Draft 草稿 Release 上传全部 9 个标准资产。
.EXAMPLE
    .\scripts\publish-release.ps1 -Publish
    直接创建正式（非草稿）GitHub Release（会立即触发桌面端在线自更新检查）。
#>
[CmdletBinding()]
param(
    [string]$Version = '',
    [string]$DistRoot = '',
    [string]$Repo = 'banbanzhige/zeqi',
    [switch]$DryRun,
    [switch]$Publish,
    [switch]$SkipPush,
    [switch]$AllowDirty,
    [switch]$AllowNonMain
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$OutputEncoding = [System.Text.Encoding]::UTF8

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path

function Resolve-AppVersion([string]$Override) {
    if ($Override -and $Override.Trim()) { return ($Override.Trim() -replace '^[vV]', '') }
    $gradle = Get-Content -LiteralPath (Join-Path $RepoRoot 'build.gradle.kts') -Raw -Encoding UTF8
    if ($gradle -match '(?m)^version\s*=\s*"([^"]+)"') { return $Matches[1].Trim() }
    throw '无法从 build.gradle.kts 解析 version'
}

function Resolve-GhExe {
    $cmd = Get-Command gh -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $candidates = @(
        'C:\Program Files\GitHub CLI\gh.exe',
        'C:\Program Files (x86)\GitHub CLI\gh.exe',
        (Join-Path $env:LOCALAPPDATA 'Programs\GitHub CLI\gh.exe'),
        (Join-Path $env:USERPROFILE 'scoop\shims\gh.exe')
    )
    foreach ($p in $candidates) {
        if ($p -and (Test-Path -LiteralPath $p -PathType Leaf)) { return $p }
    }
    throw '未找到 GitHub CLI (gh.exe)，请先安装：winget install GitHub.cli 并执行 gh auth login'
}

function Resolve-JavaExe {
    $candidates = New-Object System.Collections.Generic.List[string]
    if ($env:JAVA_HOME) { $candidates.Add((Join-Path $env:JAVA_HOME 'bin\java.exe')) }
    $toolsRoot = Join-Path (Split-Path -Parent $RepoRoot) '.tools\jdk21'
    if (Test-Path -LiteralPath $toolsRoot) {
        Get-ChildItem -LiteralPath $toolsRoot -Directory -ErrorAction SilentlyContinue | ForEach-Object {
            $candidates.Add((Join-Path $_.FullName 'bin\java.exe'))
        }
    }
    foreach ($baseDir in @('C:\Program Files\Eclipse Adoptium', 'C:\Program Files\Java')) {
        if (Test-Path -LiteralPath $baseDir) {
            Get-ChildItem -LiteralPath $baseDir -Directory -ErrorAction SilentlyContinue | Sort-Object Name -Descending | ForEach-Object {
                $candidates.Add((Join-Path $_.FullName 'bin\java.exe'))
            }
        }
    }
    $cmd = Get-Command java -ErrorAction SilentlyContinue
    if ($cmd) { $candidates.Add($cmd.Source) }
    foreach ($c in $candidates) {
        if ($c -and (Test-Path -LiteralPath $c -PathType Leaf)) {
            $javac = Join-Path (Split-Path -Parent $c) 'javac.exe'
            if (Test-Path -LiteralPath $javac -PathType Leaf) { return $c }
        }
    }
    throw '未找到完整 JDK 21（含 javac.exe，用于运行 SignUpdateManifest.java 校验 Ed25519 签名），请设置 JAVA_HOME'
}

function Resolve-UpdatePublicKey {
    $pkgScript = Get-Content -LiteralPath (Join-Path $RepoRoot 'scripts\package-desktop.ps1') -Raw -Encoding UTF8
    if ($pkgScript -match "\`$UpdatePublicKey\s*=\s*'([0-9a-fA-F]{64})'") {
        return $Matches[1].ToLowerInvariant()
    }
    throw '无法从 scripts/package-desktop.ps1 读取内置 Ed25519 公钥'
}

function Assert-VersionSync([string]$Expected) {
    $checks = [ordered]@{
        'build.gradle.kts'                = @{ Path = 'build.gradle.kts'; Regex = '(?m)^version\s*=\s*"([^"]+)"' }
        'application.yaml'                = @{ Path = 'src\main\resources\application.yaml'; Regex = '(?m)^\s+version:\s*([^\s#]+)' }
        'front/package.json'              = @{ Path = 'front\package.json'; Regex = '"version"\s*:\s*"([^"]+)"' }
        'front/server.config.js'          = @{ Path = 'front\server.config.js'; Regex = "(?m)^\s*version\s*:\s*['""]([^'""]+)['""]" }
        'front/lib/brand.ts (version)'    = @{ Path = 'front\lib\brand.ts'; Regex = "APP_VERSION\s*\|\|\s*'([^']+)'" }
        'front/lib/brand.ts (CHANGELOG)'  = @{ Path = 'front\lib\brand.ts'; Regex = "CHANGELOG\s*:[^=]+=\s*\[\s*\{\s*version\s*:\s*'([^']+)'" }
        'desktop/tauri.conf.json'         = @{ Path = 'desktop\src-tauri\tauri.conf.json'; Regex = '"version"\s*:\s*"([^"]+)"' }
        'desktop/Cargo.toml'              = @{ Path = 'desktop\src-tauri\Cargo.toml'; Regex = '(?m)^version\s*=\s*"([^"]+)"' }
    }
    $mismatches = @()
    foreach ($label in $checks.Keys) {
        $spec = $checks[$label]
        $fullPath = Join-Path $RepoRoot $spec.Path
        if (-not (Test-Path -LiteralPath $fullPath)) {
            $mismatches += "$label -> 文件不存在"
            continue
        }
        $raw = Get-Content -LiteralPath $fullPath -Raw -Encoding UTF8
        if ($raw -match $spec.Regex) {
            $actual = $Matches[1].Trim()
            if ($actual -cne $Expected) {
                $mismatches += "$label -> $actual (期望 $Expected)"
            }
        } else {
            $mismatches += "$label -> 未匹配到版本号"
        }
    }
    if ($mismatches.Count -gt 0) {
        throw ("单源版本号校验未通过：`n  - " + ($mismatches -join "`n  - "))
    }
}

function Extract-ChangelogSection([string]$ExpectedVersion) {
    $changelogPath = Join-Path $RepoRoot 'doc\更新日志.md'
    $raw = Get-Content -LiteralPath $changelogPath -Raw -Encoding UTF8
    $pattern = "(?ms)^##\s+v$([regex]::Escape($ExpectedVersion))\b[^\r\n]*\r?\n(?<body>.*?)(?=^##\s+v\d|\z)"
    $m = [regex]::Match($raw, $pattern)
    if (-not $m.Success) {
        throw "doc/更新日志.md 中未找到 ## v$ExpectedVersion 章节，请先补齐更新日志"
    }
    $headerLine = ($m.Value -split "`r?`n")[0].Trim()
    $body = $m.Groups['body'].Value.Trim() -replace '(\r?\n---\s*)+$', ''
    return @{ Header = $headerLine; Body = $body.Trim() }
}

$AppVersion = Resolve-AppVersion -Override $Version
$TagName = "v$AppVersion"
if (-not $DistRoot -or -not $DistRoot.Trim()) {
    $DistRoot = if ($env:ZEQI_DIST_ROOT) { $env:ZEQI_DIST_ROOT } else { 'E:\dist\ZeQi' }
}
$DistRoot = [IO.Path]::GetFullPath($DistRoot).TrimEnd('\')

Write-Host '============================================================' -ForegroundColor Cyan
Write-Host "  择栖 ZeQi $TagName GitHub Release 校验与发布流水线" -ForegroundColor Cyan
Write-Host "  仓库   : $Repo" -ForegroundColor Cyan
Write-Host "  产物目录: $DistRoot" -ForegroundColor Cyan
Write-Host "  模式   : $(if ($DryRun) { 'Dry-Run 预检（不写远端）' } elseif ($Publish) { '正式发布（Publish）' } else { '草稿发布（Draft · 推荐）' })" -ForegroundColor Cyan
Write-Host '============================================================' -ForegroundColor Cyan

# 1. 单源版本号全量核验
Write-Host "`n[1/5] 核验 8 处单源版本号与更新日志..." -ForegroundColor Yellow
Assert-VersionSync -Expected $AppVersion
$Changelog = Extract-ChangelogSection -ExpectedVersion $AppVersion
Write-Host "  ✓ 8 处版本号均为 $AppVersion，已匹配更新日志：$($Changelog.Header)" -ForegroundColor Green

# 2. Git 洁净度与分支核验
Write-Host "`n[2/5] 核验 Git 分支与工作区状态..." -ForegroundColor Yellow
Push-Location $RepoRoot
try {
    $branch = (git rev-parse --abbrev-ref HEAD).Trim()
    if (-not $AllowNonMain -and $branch -cne 'main') {
        throw "当前分支为 $branch，请在 main 分支执行发版（或加 -AllowNonMain）"
    }
    $dirty = git status --porcelain
    if ($dirty -and (-not $AllowDirty -or -not $DryRun)) {
        if (-not $AllowDirty) {
            throw "Git 工作区存在未提交改动，请先提交清理后再发版：`n$($dirty -join "`n")"
        }
        Write-Warning '已启用 -AllowDirty（仅限预检），正式发版前请先提交全部改动'
    }
    $headSha = (git rev-parse --short HEAD).Trim()
    Write-Host "  ✓ 分支 $branch @ $headSha" -ForegroundColor Green
} finally {
    Pop-Location
}

# 3. 产物完整性、SHA256SUMS 与 Ed25519 验签
Write-Host "`n[3/5] 核验全内置便携包、SHA256 与 Ed25519 签名..." -ForegroundColor Yellow
$FullZipName = "ZeQi-Portable-Full-$TagName-win-x64.zip"
$FullZipPath = Join-Path $DistRoot $FullZipName
$TemplateName = 'zeqi.db.template'
$TemplatePath = Join-Path $DistRoot $TemplateName
$ChecksumName = "SHA256SUMS-$TagName.txt"
$ChecksumPath = Join-Path $DistRoot $ChecksumName
$AssetsDir = Join-Path $DistRoot "release-assets-$TagName"
$ManifestPath = Join-Path $AssetsDir 'update-manifest.json'
$ManifestSigPath = Join-Path $AssetsDir 'update-manifest.json.sig'

foreach ($must in @($FullZipPath, $TemplatePath, $ChecksumPath, $ManifestPath, $ManifestSigPath)) {
    if (-not (Test-Path -LiteralPath $must -PathType Leaf)) {
        throw "缺少必传发版文件：$must（请先运行 .\scripts\package-desktop.ps1 -IncludeChrome -SkipFrontend -EmitUpdateArtifacts）"
    }
}

$manifest = Get-Content -LiteralPath $ManifestPath -Raw -Encoding UTF8 | ConvertFrom-Json
if ($manifest.schemaVersion -ne 1 -or $manifest.version -cne $AppVersion) {
    throw "update-manifest.json 版本不匹配：actual=$($manifest.version), expected=$AppVersion"
}
if (-not $manifest.fullPackageUrl -or -not $manifest.fullPackageUrl.EndsWith("/$FullZipName")) {
    throw "update-manifest.json 的 fullPackageUrl 未指向全内置包 $FullZipName：$($manifest.fullPackageUrl)"
}

# 逐个校验 manifest 中的 5 个差量组件
$UploadAssets = New-Object System.Collections.Generic.List[string]
$UploadAssets.Add($FullZipPath)
$UploadAssets.Add($TemplatePath)
$UploadAssets.Add($ChecksumPath)

foreach ($prop in $manifest.components.PSObject.Properties) {
    $compName = $prop.Name
    $comp = $prop.Value
    $assetFile = Join-Path $AssetsDir $comp.asset
    if (-not (Test-Path -LiteralPath $assetFile -PathType Leaf)) {
        throw "update-manifest.json 引用的组件文件缺失：$assetFile"
    }
    $actualSize = (Get-Item -LiteralPath $assetFile).Length
    $actualSha = (Get-FileHash -LiteralPath $assetFile -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actualSize -ne [long]$comp.size -or $actualSha -cne $comp.sha256.ToLowerInvariant()) {
        throw "组件 $compName ($($comp.asset)) 大小或 SHA256 与清单不符"
    }
    if ($comp.asset -cne $TemplateName) {
        $UploadAssets.Add($assetFile)
    }
}
$UploadAssets.Add($ManifestPath)
$UploadAssets.Add($ManifestSigPath)

# 校验 SHA256SUMS 内容严格等于本次主包 + 模板库，且无旧 Lite 脏条目
$ExpectedSums = [ordered]@{
    $TemplateName = (Get-FileHash -LiteralPath $TemplatePath -Algorithm SHA256).Hash.ToLowerInvariant()
    $FullZipName  = (Get-FileHash -LiteralPath $FullZipPath -Algorithm SHA256).Hash.ToLowerInvariant()
}
$ActualSums = [ordered]@{}
foreach ($line in (Get-Content -LiteralPath $ChecksumPath -Encoding UTF8)) {
    if (-not $line.Trim()) { continue }
    if ($line -match '^(?<hash>[a-f0-9]{64})\s+\*?(?<name>[^\\/:]+)$') {
        $ActualSums[$Matches.name] = $Matches.hash.ToLowerInvariant()
    } else {
        throw "SHA256SUMS 格式异常：$line"
    }
}
if ($ActualSums.Count -ne $ExpectedSums.Count) {
    throw "$ChecksumName 包含多余或缺失条目（当前：$($ActualSums.Keys -join ', ')；期望：$($ExpectedSums.Keys -join ', ')）"
}
foreach ($k in $ExpectedSums.Keys) {
    if (-not $ActualSums.Contains($k) -or $ActualSums[$k] -cne $ExpectedSums[$k]) {
        throw "$ChecksumName 中 $k 哈希不匹配"
    }
}

# 使用仓库内置公钥真实验证 Ed25519 签名
$JavaExe = Resolve-JavaExe
$PubKey = Resolve-UpdatePublicKey
$SignTool = Join-Path $RepoRoot 'scripts\SignUpdateManifest.java'
& $JavaExe $SignTool verify $PubKey $ManifestPath $ManifestSigPath
if ($LASTEXITCODE -ne 0) {
    throw 'Ed25519 签名校验失败！请重新运行带签名的打包命令'
}

Write-Host "  ✓ 全部 $($UploadAssets.Count) 个发布资产完整性、SHA256SUMS 与 Ed25519 签名校验通过：" -ForegroundColor Green
foreach ($f in $UploadAssets) {
    $mb = [math]::Round(((Get-Item -LiteralPath $f).Length / 1MB), 2)
    Write-Host ("    - {0,-44} ({1,7:N2} MB)" -f (Split-Path -Leaf $f), $mb) -ForegroundColor DarkGray
}

# 4. 生成标准化 Release Notes
Write-Host "`n[4/5] 生成标准化 Release Notes..." -ForegroundColor Yellow
$FullZipMB = [math]::Round(((Get-Item -LiteralPath $FullZipPath).Length / 1MB), 1)
$ChecksumText = (Get-Content -LiteralPath $ChecksumPath -Raw -Encoding UTF8).Trim()
$NotesPath = Join-Path $DistRoot "release-notes-$TagName.md"
$NotesContent = @"
## 更新亮点

$($Changelog.Body)

---

## 下载与快速使用（Windows 全内置便携版）

1. 下载下方 **``$FullZipName``**（约 $FullZipMB MB，已内置运行环境与开源 Chromium 浏览器，零依赖直接运行）。
2. 解压到不含中文与空格的路径（如 ``D:\ZeQi``），双击 **``ZeQi.exe``** 即可启动，按内置「5 步上手向导」点选完成配置。
3. **老用户升级**：
   - 可直接在择栖左下角版本弹窗中一键在线安全热更新（自动 Ed25519 验签、升级前热备数据库、异常自动回滚）；
   - 如需手动升级，保留原有 ``data/`` 目录并覆盖其余程序文件即可无损迁移。
4. 源码运行用户可单独下载 ``zeqi.db.template``（4 张静态字典表，零个人数据）并重命名为 ``db/zeqi.db``。

> 说明：本页其余 ``zeqi-*.jar / .zip / .exe`` 与 ``update-manifest.json(.sig)`` 供桌面端安全热更新器按组件差量下载与验签，普通用户无需手动下载。

---

## SHA256 校验值

``````text
$ChecksumText
``````

---

> 许可说明：本项目依据 [PolyForm Noncommercial License 1.0.0](https://github.com/$Repo/blob/main/LICENSE) 公开源码，个人求职与非商业用途永久免费，禁止未经授权商用。
"@
[System.IO.File]::WriteAllText($NotesPath, $NotesContent + "`n", [System.Text.UTF8Encoding]::new($false))
Write-Host "  ✓ 已生成 Release Notes：$NotesPath" -ForegroundColor Green

# 5. 检查 gh CLI 与执行发布
Write-Host "`n[5/5] 校验 GitHub CLI 与发布通道..." -ForegroundColor Yellow
$GhExe = Resolve-GhExe
Write-Host "  gh CLI : $GhExe" -ForegroundColor DarkGray

if ($DryRun) {
    Write-Host "`n[Dry-Run 完成] 以上检查全部通过，未执行 git push 或 gh release create。" -ForegroundColor Green
    Write-Host "确认无误后执行以下命令创建 Draft 草稿 Release：" -ForegroundColor Cyan
    Write-Host "  .\scripts\publish-release.ps1" -ForegroundColor White
    exit 0
}

& $GhExe auth status | Out-Null
if ($LASTEXITCODE -ne 0) {
    throw 'GitHub CLI 未登录，请先执行 gh auth login'
}

# 防止覆盖已有 Release
$existingRelease = $false
try {
    & $GhExe release view $TagName --repo $Repo 1>$null 2>$null
    if ($LASTEXITCODE -eq 0) { $existingRelease = $true }
} catch {}
if ($existingRelease) {
    throw "远端仓库 $Repo 已存在 Release $TagName，为防止误覆盖已中止；如需重发请先在 GitHub 删除旧草稿或升级版本号"
}

Push-Location $RepoRoot
try {
    if (-not $SkipPush) {
        Write-Host "  推送分支 $branch 至 origin..." -ForegroundColor Yellow
        git push origin $branch
        if ($LASTEXITCODE -ne 0) { throw "git push origin $branch 失败" }
    }

    $localTagSha = (git rev-parse -q --verify "refs/tags/$TagName" 2>$null)
    $headFullSha = (git rev-parse HEAD).Trim()
    if (-not $localTagSha) {
        git tag -a $TagName -m "Release $TagName"
        if ($LASTEXITCODE -ne 0) { throw "创建本地 Tag $TagName 失败" }
    } else {
        $tagCommit = (git rev-list -n 1 $TagName).Trim()
        if ($tagCommit -cne $headFullSha) {
            throw "本地已存在 Tag $TagName，但指向 $tagCommit 而非当前 HEAD ($headFullSha)，请人工核对后再发版"
        }
    }

    if (-not $SkipPush) {
        Write-Host "  推送 Tag $TagName 至 origin..." -ForegroundColor Yellow
        git push origin $TagName
        if ($LASTEXITCODE -ne 0) { throw "git push origin $TagName 失败" }
    }
} finally {
    Pop-Location
}

$ghArgs = @(
    'release', 'create', $TagName,
    '--repo', $Repo,
    '--title', "择栖 ZeQi $TagName",
    '--notes-file', $NotesPath
)
if (-not $Publish) {
    $ghArgs += '--draft'
}
foreach ($asset in $UploadAssets) {
    $ghArgs += $asset
}

Write-Host "`n正在上传 $($UploadAssets.Count) 个资产并创建 GitHub Release ($TagName)..." -ForegroundColor Yellow
& $GhExe @ghArgs
if ($LASTEXITCODE -ne 0) {
    throw 'gh release create 失败'
}

Write-Host "`n✓ GitHub Release $TagName 创建完成！" -ForegroundColor Green
if (-not $Publish) {
    Write-Host "  当前为 Draft 草稿状态，请打开 https://github.com/$Repo/releases 核对无误后点击「Publish release」正式上线。" -ForegroundColor Cyan
}
