<#
.SYNOPSIS
    一键打包择栖 ZeQi Windows 便携桌面分发包（Tauri 2 轻量壳 + 精简 JRE 21 + Patchright + 可选内置便携 Chrome）。
.EXAMPLE
    .\scripts\package-desktop.ps1
    产出 ~95MB 轻量版便携包（自动优先本机 Chrome，兜底 Windows 原生 Edge）。
.EXAMPLE
    .\scripts\package-desktop.ps1 -IncludeChrome
    产出 ~210MB 全内置便携版（自动剥离 Installer 冗余后打包正式版 Chrome 到 runtime/chrome，真正零外部依赖）。
.PARAMETER OutDir
指定项目发布目录下的产物子目录。相对路径以项目发布目录为基准，可通过 ZEQI_DIST_ROOT 设置项目发布目录。
#>
[CmdletBinding()]
param(
    [switch]$IncludeChrome,
    [string]$ChromeDir = '',
    [switch]$SkipFrontend,
    [switch]$SkipBackend,
    [switch]$SkipTauri,
    [switch]$SkipZip,
    [string]$OutDir = '',
    [string]$Version = ''
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
Set-Location $RepoRoot

function Resolve-AppVersion {
    param([string]$OverrideVersion)
    if ($OverrideVersion -and $OverrideVersion.Trim()) {
        return ($OverrideVersion.Trim() -replace '^[vV]', '')
    }
    $gradleFile = Join-Path $RepoRoot 'build.gradle.kts'
    if (Test-Path $gradleFile) {
        $content = Get-Content $gradleFile -Raw -Encoding UTF8
        if ($content -match '(?m)^\s*version\s*=\s*"([^"]+)"') {
            return $Matches[1].Trim()
        }
    }
    throw '无法从 build.gradle.kts 解析版本号，请通过 -Version 参数显式指定'
}

function Resolve-Jdk21Home {
    if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\jlink.exe'))) {
        return $env:JAVA_HOME
    }
    $candidates = @(
        (Join-Path $RepoRoot '..\.tools\jdk21'),
        "$env:USERPROFILE\.gradle\jdks"
    )
    foreach ($dir in $candidates) {
        if (Test-Path $dir) {
            $found = Get-ChildItem $dir -Directory -ErrorAction SilentlyContinue |
                Where-Object { Test-Path (Join-Path $_.FullName 'bin\jlink.exe') } |
                Select-Object -First 1
            if ($found) { return $found.FullName }
        }
    }
    throw '未找到包含 jlink.exe 的 JDK 21，请设置 JAVA_HOME 或将 JDK 21 放于 ..\.tools\jdk21'
}

function Resolve-NodeExe {
    $cmd = Get-Command node.exe -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $fallback = 'C:\Program Files\nodejs\node.exe'
    if (Test-Path $fallback) { return $fallback }
    throw '未找到 node.exe，请先安装 Node.js'
}

function Get-DirSizeMB([string]$PathToMeasure) {
    if (-not (Test-Path -LiteralPath $PathToMeasure)) { return 0.0 }
    $item = Get-Item -LiteralPath $PathToMeasure
    if ($item -is [System.IO.FileInfo]) {
        return [math]::Round($item.Length / 1MB, 2)
    }
    $sum = (Get-ChildItem -LiteralPath $PathToMeasure -Recurse -File -ErrorAction SilentlyContinue | Measure-Object Length -Sum).Sum
    if ($null -eq $sum) { $sum = 0 }
    return [math]::Round($sum / 1MB, 2)
}

function Assert-NoReparsePoint([string]$AbsolutePath, [switch]$Tree) {
    for ($path = $AbsolutePath; $path; $path = [IO.Path]::GetDirectoryName($path)) {
        $item = Get-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue
        if ($item -and ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw "打包路径包含重解析点：$path"
        }
    }
    if ($Tree -and (Test-Path -LiteralPath $AbsolutePath -PathType Container)) {
        $pending = [System.Collections.Generic.Stack[string]]::new()
        $pending.Push($AbsolutePath)
        while ($pending.Count -gt 0) {
            foreach ($child in Get-ChildItem -LiteralPath ($pending.Pop()) -Force) {
                if ($child.Attributes -band [IO.FileAttributes]::ReparsePoint) {
                    throw "打包目录包含重解析点：$($child.FullName)"
                }
                if ($child.PSIsContainer) { $pending.Push($child.FullName) }
            }
        }
    }
}

function Resolve-PackageOutputPath([string]$Path, [string]$ProjectDist) {
    $candidate = if ([IO.Path]::IsPathRooted($Path)) { $Path } else { Join-Path $ProjectDist $Path }
    $absolute = [IO.Path]::GetFullPath($candidate)
    $prefix = $ProjectDist.TrimEnd('\') + '\'
    if (-not $absolute.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase)) {
        throw "打包输出路径必须位于 $ProjectDist 下"
    }
    Assert-NoReparsePoint $absolute
    return $absolute
}

function Merge-PackageChecksums([string]$Existing, [string]$Destination, [System.Collections.IDictionary]$Updates) {
    $entries = [ordered]@{}
    if (Test-Path -LiteralPath $Existing) {
        foreach ($line in Get-Content -LiteralPath $Existing -Encoding UTF8) {
            if ($line -match '^(?<hash>[a-f0-9]{64})\s+\*?(?<name>[^\\/:]+)$') {
                $entries[$Matches.name] = $Matches.hash.ToLowerInvariant()
            }
        }
    }
    foreach ($name in $Updates.Keys) { $entries[$name] = $Updates[$name] }
    [IO.File]::WriteAllLines($Destination, [string[]]@(
        foreach ($name in $entries.Keys) { "$($entries[$name])  $name" }
    ), [Text.UTF8Encoding]::new($false))
}

function Publish-PackageOutputs([System.Collections.IDictionary]$Outputs, [string]$Recovery) {
    $saved = [ordered]@{}
    $installed = [ordered]@{}
    New-Item -ItemType Directory -Path $Recovery | Out-Null
    try {
        foreach ($destination in $Outputs.Keys) {
            if (Test-Path -LiteralPath $destination) {
                $backup = Join-Path $Recovery ([IO.Path]::GetFileName($destination))
                Move-Item -LiteralPath $destination -Destination $backup
                $saved[$destination] = $backup
            }
            Move-Item -LiteralPath $Outputs[$destination] -Destination $destination
            $installed[$destination] = $Outputs[$destination]
        }
    } catch {
        foreach ($destination in $installed.Keys) {
            Move-Item -LiteralPath $destination -Destination $installed[$destination]
        }
        foreach ($destination in $saved.Keys) {
            Move-Item -LiteralPath $saved[$destination] -Destination $destination
        }
        throw
    }
}

$AppVersion = Resolve-AppVersion -OverrideVersion $Version
if ($AppVersion -notmatch '^[a-zA-Z0-9][a-zA-Z0-9.+-]*$') { throw '无效的包版本号' }
$JdkHome = Resolve-Jdk21Home
$env:JAVA_HOME = $JdkHome
$env:Path = "$JdkHome\bin;$env:USERPROFILE\.cargo\bin;$env:Path"
$NodeExe = Resolve-NodeExe
$env:Path = "$([IO.Path]::GetDirectoryName($NodeExe));$env:Path"

$EditionName = if ($IncludeChrome -or $ChromeDir) { 'ZeQi-Portable-Full' } else { 'ZeQi-Portable-Lite' }
$ProjectDist = if ($env:ZEQI_DIST_ROOT) {
    [IO.Path]::GetFullPath($env:ZEQI_DIST_ROOT).TrimEnd('\')
} else {
    Join-Path $RepoRoot 'dist-desktop'
}
if ([IO.Path]::GetPathRoot($ProjectDist).TrimEnd('\') -ieq $ProjectDist) {
    throw '请为择栖指定独立发布目录'
}
if (-not $OutDir) { $OutDir = $EditionName }
$PackageDir = (Resolve-PackageOutputPath $OutDir $ProjectDist).TrimEnd('\')
$DistParent = Split-Path -LiteralPath $PackageDir
$Staging = Resolve-PackageOutputPath (Join-Path $ProjectDist '.staging') $ProjectDist
$PackageLeaf = Split-Path -Path $PackageDir -Leaf
$ZipName = "$EditionName-v$AppVersion-win-x64.zip"
$ChecksumName = "SHA256SUMS-v$AppVersion.txt"
$TemplateName = 'zeqi.db.template'
if ($PackageDir -ieq $Staging -or $PackageDir.StartsWith($Staging + '\', [StringComparison]::OrdinalIgnoreCase) -or
    $PackageLeaf -in @($ZipName, $ChecksumName, $TemplateName)) {
    throw '输出目录与打包保留路径冲突'
}

Write-Host "============================================================" -ForegroundColor Cyan
Write-Host "  择栖 ZeQi v$AppVersion Windows 便携桌面打包 ($EditionName)" -ForegroundColor Cyan
Write-Host "  JDK 21 : $JdkHome"
Write-Host "  Node   : $NodeExe"
Write-Host "  输出目录: $PackageDir"
Write-Host "============================================================" -ForegroundColor Cyan

# 1. 构建前端静态资源
if (-not $SkipFrontend) {
    Write-Host "`n[1/7] 构建前端静态资源..." -ForegroundColor Yellow
    Push-Location (Join-Path $RepoRoot 'front')
    try {
        & $NodeExe node_modules/typescript/bin/tsc --noEmit
        if ($LASTEXITCODE -ne 0) { throw 'TypeScript 检查失败' }
        & $NodeExe node_modules/next/dist/bin/next build
        if ($LASTEXITCODE -ne 0) { throw 'Next.js 静态构建失败' }
        & $NodeExe scripts/copy-dist.mjs
        if ($LASTEXITCODE -ne 0) { throw '复制前端产物到 src/main/resources/dist 失败' }
    } finally {
        Pop-Location
    }
}

# 2. 构建精简 bootJar（排除无用 driver-bundle）与 patchright-driver
if (-not $SkipBackend) {
    Write-Host "`n[2/7] 构建后端精简 bootJar..." -ForegroundColor Yellow
    & .\gradlew.bat bootJar --offline --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'Gradle bootJar 构建失败' }
}

$BootJar = Get-ChildItem (Join-Path $RepoRoot 'build\libs') -Filter '*.jar' -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -notlike '*-plain.jar' } |
    Sort-Object LastWriteTime -Descending |
    Select-Object -First 1
if (-not $BootJar) { throw '未找到 build/libs 下的 bootJar，请移除 -SkipBackend 重新构建' }

$PatchrightPkg = Join-Path $RepoRoot 'build\patchright-driver\package'
if (-not (Test-Path (Join-Path $PatchrightPkg 'cli.js'))) {
    Write-Host '  未检测到 patchright-driver，正在自动执行 installPatchrightDriver...' -ForegroundColor Yellow
    & .\gradlew.bat installPatchrightDriver --console=plain
    if ($LASTEXITCODE -ne 0) { throw '自动安装 patchright-driver 失败，请检查网络与 npm 环境' }
}
if (-not (Test-Path (Join-Path $PatchrightPkg 'cli.js'))) {
    throw "未找到 $PatchrightPkg\cli.js，请先运行 .\gradlew.bat installPatchrightDriver"
}

# 3. 编译 Tauri 2 桌面壳 Release
$TauriExe = Join-Path $RepoRoot 'desktop\src-tauri\target\release\zeqi-desktop.exe'
if (-not $SkipTauri) {
    Write-Host "`n[3/7] 编译 Tauri 2 Release 轻量桌面壳..." -ForegroundColor Yellow
    Push-Location (Join-Path $RepoRoot 'desktop\src-tauri')
    try {
        & cargo build --release
        if ($LASTEXITCODE -ne 0) { throw 'Cargo 编译 Tauri 桌面壳失败' }
    } finally {
        Pop-Location
    }
}
if (-not (Test-Path $TauriExe)) { throw "未找到 Tauri 可执行文件: $TauriExe" }

# 4. 在独立目录装配，校验完成后再替换发布文件
Write-Host "`n[4/7] 装配便携目录结构..." -ForegroundColor Yellow
$StageRoot = Resolve-PackageOutputPath (Join-Path $Staging ([Guid]::NewGuid().ToString('N'))) $ProjectDist
$OutDir = Join-Path (Join-Path $StageRoot 'package') $PackageLeaf
$AppDir = Join-Path $OutDir 'app'
$TemplateDir = Join-Path $AppDir 'template'
$RuntimeDir = Join-Path $OutDir 'runtime'
$JreDir = Join-Path $RuntimeDir 'jre'
$NodeDir = Join-Path $RuntimeDir 'node'
$DriverDir = Join-Path $RuntimeDir 'patchright-driver'
$DataDir = Join-Path $OutDir 'data'

New-Item -ItemType Directory -Path $AppDir, $TemplateDir, $RuntimeDir, $NodeDir, $DriverDir, $DataDir -Force | Out-Null

foreach ($source in @($TauriExe, $BootJar.FullName, $NodeExe)) { Assert-NoReparsePoint $source }
Assert-NoReparsePoint $PatchrightPkg -Tree
Copy-Item -LiteralPath $TauriExe -Destination (Join-Path $OutDir 'ZeQi.exe') -Force
Copy-Item -LiteralPath $BootJar.FullName -Destination (Join-Path $AppDir 'zeqi.jar') -Force
Copy-Item -LiteralPath $NodeExe -Destination (Join-Path $NodeDir 'node.exe') -Force
Copy-Item -LiteralPath $PatchrightPkg -Destination (Join-Path $DriverDir 'package') -Recurse -Force
foreach ($legalFile in @('LICENSE', 'NOTICE', 'THIRD_PARTY_NOTICES.md')) {
    $legalSource = Join-Path $RepoRoot $legalFile
    if (-not (Test-Path -LiteralPath $legalSource)) { throw "缺少分发合规文件：$legalFile" }
    Assert-NoReparsePoint $legalSource
    Copy-Item -LiteralPath $legalSource -Destination (Join-Path $OutDir $legalFile) -Force
}
$VersionMarker = Join-Path $RepoRoot 'build\patchright-driver\.version'
if (Test-Path $VersionMarker) {
    Assert-NoReparsePoint $VersionMarker
    Copy-Item -LiteralPath $VersionMarker -Destination (Join-Path $DriverDir '.version') -Force
}

# 5. 使用 jlink 裁剪精简 Java 21 运行时
Write-Host "`n[5/7] 使用 jlink 生成精简 Java 21 JRE..." -ForegroundColor Yellow
$JlinkModules = @(
    'java.base',
    'java.compiler',
    'java.desktop',
    'java.instrument',
    'java.logging',
    'java.management',
    'java.naming',
    'java.net.http',
    'java.prefs',
    'java.rmi',
    'java.scripting',
    'java.security.jgss',
    'java.security.sasl',
    'java.sql',
    'java.transaction.xa',
    'java.xml',
    'jdk.crypto.ec',
    'jdk.httpserver',
    'jdk.jfr',
    'jdk.management',
    'jdk.naming.dns',
    'jdk.unsupported',
    'jdk.zipfs'
) -join ','

& (Join-Path $JdkHome 'bin\jlink.exe') `
    --add-modules $JlinkModules `
    --strip-debug `
    --no-man-pages `
    --no-header-files `
    --compress=zip-6 `
    --output $JreDir
if ($LASTEXITCODE -ne 0) { throw 'jlink 生成精简 JRE 失败' }

# 6. 生成 100% 脱敏的纯净模板库 app/template/zeqi.db
Write-Host "`n[6/7] 生成脱敏纯净模板数据库..." -ForegroundColor Yellow
$SourceDb = Join-Path $RepoRoot 'db\zeqi.db'
if (-not (Test-Path $SourceDb)) {
    throw "未找到源数据库 $SourceDb"
}
Assert-NoReparsePoint $SourceDb
$TemplateToolsDir = Join-Path $StageRoot 'template-tools'
Assert-NoReparsePoint $TemplateToolsDir
New-Item -ItemType Directory -Path $TemplateToolsDir | Out-Null
Add-Type -AssemblyName System.IO.Compression.FileSystem
$bootArchive = [IO.Compression.ZipFile]::OpenRead((Join-Path $AppDir 'zeqi.jar'))
try {
    # 直接使用随便携包分发的 SQLite 驱动和它依赖的日志接口。
    $runtimeLibs = @($bootArchive.Entries | Where-Object {
        $_.FullName -match '^BOOT-INF/lib/(sqlite-jdbc|slf4j-api)-[^/]+\.jar$' -and
        $_.Name -notmatch '-(sources|javadoc)\.jar$'
    })
    if (@($runtimeLibs | Where-Object Name -like 'sqlite-jdbc-*').Count -ne 1) {
        throw '后端运行包中应包含一份 sqlite-jdbc 驱动，请重新构建 bootJar'
    }
    $TemplateClasspath = foreach ($entry in $runtimeLibs) {
        $libraryPath = Join-Path $TemplateToolsDir $entry.Name
        Assert-NoReparsePoint $libraryPath
        [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $libraryPath)
        $libraryPath
    }
} finally {
    $bootArchive.Dispose()
}
& (Join-Path $JdkHome 'bin\java.exe') -cp ($TemplateClasspath -join [IO.Path]::PathSeparator) (Join-Path $RepoRoot 'scripts\BuildCleanTemplateDb.java') $SourceDb (Join-Path $TemplateDir 'zeqi.db')
if ($LASTEXITCODE -ne 0) { throw '生成纯净模板库失败' }

# 7. 可选：内置便携 Chrome（剥离 Installer 等冗余目录）
if ($IncludeChrome -or $ChromeDir) {
    Write-Host "`n[7/7] 打包内置便携 Chrome 到 runtime/chrome..." -ForegroundColor Yellow
    $ChromeOut = Join-Path $RuntimeDir 'chrome'
    New-Item -ItemType Directory -Path $ChromeOut -Force | Out-Null

    $SrcChrome = $ChromeDir
    if (-not $SrcChrome) {
        $LocalPortable = Join-Path $RepoRoot 'runtime\chrome'
        if (Test-Path (Join-Path $LocalPortable 'chrome.exe')) {
            $SrcChrome = $LocalPortable
        } else {
            $SystemChromeDir = Join-Path $env:ProgramFiles 'Google\Chrome\Application'
            if (Test-Path (Join-Path $SystemChromeDir 'chrome.exe')) {
                $SrcChrome = $SystemChromeDir
            }
        }
    }
    if (-not $SrcChrome -or -not (Test-Path $SrcChrome)) {
        throw '启用了 -IncludeChrome，但未找到 Chrome 目录，请通过 -ChromeDir 指定便携 Chrome 目录'
    }
    $SrcChrome = (Resolve-Path -LiteralPath $SrcChrome).Path
    Assert-NoReparsePoint $SrcChrome -Tree

    # 用 robocopy 排除 Installer（内含 ~110MB 重复安装压缩包）与 SetupMetrics
    & robocopy $SrcChrome $ChromeOut /E /XD Installer SetupMetrics Temp /XF new_chrome.exe old_chrome.exe /NFL /NDL /NJH /NJS /NC /NS | Out-Null
    if ($LASTEXITCODE -ge 8) {
        throw "复制便携 Chrome 失败 (robocopy exit=$LASTEXITCODE)"
    }
    if (-not (Test-Path (Join-Path $ChromeOut 'chrome.exe'))) {
        throw "打包后未在 $ChromeOut 中找到 chrome.exe，请检查源目录结构"
    }
} else {
    Write-Host "`n[7/7] 轻量版模式：跳过内置 Chrome（运行时将自动优先本机 Chrome，兜底 Windows 原生 Edge）" -ForegroundColor Yellow
}

# 写入面向用户的简洁使用说明
$ReadmeText = @"
择栖 ZeQi v$AppVersion — 便携桌面版使用说明
====================================

1. 直接双击 ZeQi.exe 启动（无黑框，首次启动约 3~8 秒自动初始化本地数据库）。
2. 关闭主窗口会最小化到右下角系统托盘，后台监控与 AI 深度研判不受影响；
   如需彻底退出，请右键托盘图标点击「退出择栖」。
3. 抓岗浏览器采用按需懒启动：只有点击「去登录 / 增量快扫 / 全量采集」时才会弹出受控浏览器，
   且默认直连不污染你日常使用的浏览器插件与账号。
4. 你的全部个人数据（数据库、登录态、图片简历、日志）统一保存在本目录的 data\ 文件夹内：
   - 升级新版本时，保留 data\ 文件夹，覆盖其他文件即可无损升级；
   - 如遇到报错，右键托盘点击「打开日志目录」，查看或脱敏提供 launcher.log 与 zeqi.log 以便排查。
5. 许可与防倒卖声明：
   本软件依据 PolyForm Noncommercial License 1.0.0 面向个人求职免费提供，严禁任何商业用途或收费转卖
   （如你通过付费渠道购得本安装包，请警惕倒卖）。官方主页：https://github.com/banbanzhige/zeqi
   完整许可与第三方开源声明请查阅同目录的 LICENSE、NOTICE 与 THIRD_PARTY_NOTICES.md。
"@
[System.IO.File]::WriteAllText((Join-Path $OutDir '使用说明.txt'), $ReadmeText, [System.Text.UTF8Encoding]::new($false))

# 打印详细体积统计
Write-Host "`n================ 便携包体积明细（解压后） ================" -ForegroundColor Green
$Items = @(
    @{ Name = 'ZeQi.exe (Tauri 2 桌面壳)'; Path = (Join-Path $OutDir 'ZeQi.exe') },
    @{ Name = 'app/zeqi.jar (后端+前端)'; Path = (Join-Path $AppDir 'zeqi.jar') },
    @{ Name = 'app/template/zeqi.db (纯净模板库)'; Path = (Join-Path $TemplateDir 'zeqi.db') },
    @{ Name = 'runtime/jre (jlink 精简 Java 21)'; Path = $JreDir },
    @{ Name = 'runtime/node/node.exe'; Path = (Join-Path $NodeDir 'node.exe') },
    @{ Name = 'runtime/patchright-driver'; Path = $DriverDir },
    @{ Name = 'runtime/chrome (内置便携 Chrome)'; Path = (Join-Path $RuntimeDir 'chrome') }
)
foreach ($it in $Items) {
    if (Test-Path $it.Path) {
        Write-Host ("  {0,-38} {1,8:N2} MB" -f $it.Name, (Get-DirSizeMB $it.Path))
    }
}
Write-Host ("  {0,-38} {1,8:N2} MB" -f '目录总计（解压后）', (Get-DirSizeMB $OutDir)) -ForegroundColor Cyan

Assert-NoReparsePoint $StageRoot -Tree
$RequiredFiles = @('ZeQi.exe', 'LICENSE', 'NOTICE', 'THIRD_PARTY_NOTICES.md', 'app/zeqi.jar', 'app/template/zeqi.db',
    'runtime/jre/bin/java.exe', 'runtime/node/node.exe', 'runtime/patchright-driver/package/cli.js')
if ($IncludeChrome -or $ChromeDir) { $RequiredFiles += 'runtime/chrome/chrome.exe' }
foreach ($relative in $RequiredFiles) {
    $file = Get-Item -LiteralPath (Join-Path $OutDir $relative)
    if ($file.PSIsContainer -or $file.Length -le 0) { throw "打包文件无效：$relative" }
}

$ReleaseTemplatePath = Resolve-PackageOutputPath (Join-Path $DistParent $TemplateName) $ProjectDist
$StagedTemplate = Join-Path $StageRoot $TemplateName
Copy-Item -LiteralPath (Join-Path $TemplateDir 'zeqi.db') -Destination $StagedTemplate
$Hashes = [ordered]@{}
$Outputs = [ordered]@{}
$Outputs[$PackageDir] = $OutDir
if (-not $SkipZip) {
    $ZipPath = Resolve-PackageOutputPath (Join-Path $DistParent $ZipName) $ProjectDist
    $StagedZip = Join-Path $StageRoot $ZipName
    Write-Host "`n正在生成分发压缩包: $ZipPath ..." -ForegroundColor Yellow
    Compress-Archive -LiteralPath $OutDir -DestinationPath $StagedZip -CompressionLevel Optimal
    $archive = [IO.Compression.ZipFile]::OpenRead($StagedZip)
    try {
        foreach ($relative in $RequiredFiles) {
            $entryName = "$PackageLeaf/$relative"
            $entry = $archive.GetEntry($entryName)
            if (-not $entry) {
                $entry = $archive.GetEntry($entryName.Replace('/', '\'))
            }
            if (-not $entry) { throw "压缩包缺少文件：$relative" }
            $stream = $entry.Open()
            try {
                $archiveHash = (Get-FileHash -InputStream $stream -Algorithm SHA256).Hash
                $stagedHash = (Get-FileHash -LiteralPath (Join-Path $OutDir $relative) -Algorithm SHA256).Hash
                if ($archiveHash -ne $stagedHash) { throw "压缩包文件校验失败：$relative" }
            } finally {
                $stream.Dispose()
            }
        }
    } finally {
        $archive.Dispose()
    }
    $Hashes[$ZipName] = (Get-FileHash -LiteralPath $StagedZip -Algorithm SHA256).Hash.ToLowerInvariant()
    $Outputs[$ZipPath] = $StagedZip
}
$Hashes[$TemplateName] = (Get-FileHash -LiteralPath $StagedTemplate -Algorithm SHA256).Hash.ToLowerInvariant()
$Outputs[$ReleaseTemplatePath] = $StagedTemplate
$ChecksumPath = Resolve-PackageOutputPath (Join-Path $DistParent $ChecksumName) $ProjectDist
$StagedChecksums = Join-Path $StageRoot $ChecksumName
$Outputs[$ChecksumPath] = $StagedChecksums

$LockPath = Resolve-PackageOutputPath (Join-Path $Staging 'publish.lock') $ProjectDist
$PublishLock = [IO.File]::Open($LockPath, 'OpenOrCreate', 'ReadWrite', 'None')
try {
    foreach ($destination in $Outputs.Keys) { Assert-NoReparsePoint $destination -Tree }
    if (Test-Path -LiteralPath $PackageDir) {
        $unexpected = Get-ChildItem -LiteralPath $PackageDir -Force |
            Where-Object { $_.Name -notin @('ZeQi.exe', 'app', 'runtime', 'data', '使用说明.txt') } |
            Select-Object -First 1
        $personalData = (Test-Path -LiteralPath (Join-Path $PackageDir 'data')) -and
            (Get-ChildItem -LiteralPath (Join-Path $PackageDir 'data') -Force | Select-Object -First 1)
        if (-not (Test-Path -LiteralPath (Join-Path $PackageDir 'ZeQi.exe') -PathType Leaf) -or
            -not (Test-Path -LiteralPath (Join-Path $PackageDir 'app\zeqi.jar') -PathType Leaf) -or
            $unexpected -or $personalData) {
            throw "输出路径包含当前打包无法替换的文件，请选择另一个输出目录：$PackageDir"
        }
    }
    foreach ($destination in $Outputs.Keys) {
        if ($destination -ine $PackageDir -and (Test-Path -LiteralPath $destination -PathType Container)) {
            throw "发布文件路径已被目录占用：$destination"
        }
    }
    [IO.Directory]::CreateDirectory($DistParent) | Out-Null
    Merge-PackageChecksums $ChecksumPath $StagedChecksums $Hashes
    Publish-PackageOutputs $Outputs (Join-Path $StageRoot 'previous')
} finally {
    $PublishLock.Dispose()
}

Assert-NoReparsePoint $StageRoot -Tree
Remove-Item -LiteralPath $StageRoot -Recurse -Force
Write-Host "已发布便携包及校验清单：$PackageDir / $ChecksumPath" -ForegroundColor Green
