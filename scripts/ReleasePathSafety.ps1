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

function Resolve-ZeQiDistRoot([string]$Requested) {
    if (-not $Requested) { $Requested = 'E:\dist\ZeQi' }
    $absolute = [IO.Path]::GetFullPath($Requested).TrimEnd('\')
    $SharedDist = 'E:\dist'
    if ($absolute.StartsWith('\\?\') -or $absolute.StartsWith('\\.\') -or
        [IO.Path]::GetPathRoot($absolute).TrimEnd('\') -ieq $absolute -or $absolute -ieq $SharedDist -or
        ($absolute.StartsWith($SharedDist + '\', [StringComparison]::OrdinalIgnoreCase) -and
            $absolute -ine 'E:\dist\ZeQi' -and
            -not $absolute.StartsWith('E:\dist\ZeQi\', [StringComparison]::OrdinalIgnoreCase))) {
        throw '请为择栖指定独立发布目录'
    }
    Assert-NoReparsePoint $absolute
    return $absolute
}
