# 构建 MCP Server 分发件：wheel + 免安装 zip + SHA256
#
# 用法（仓库根目录或本目录都行）：
#   powershell -ExecutionPolicy Bypass -File tools/mcp_server/build-package.ps1
#
# 产物在 tools/mcp_server/dist/：
#   tsg_mcp-1.0.0-py3-none-any.whl   pip 安装用
#   tsg-mcp-1.0.0.zip                免安装包（解压即用，离线可装）
#   SHA256SUMS.txt
param(
    [string]$OutDir = (Join-Path $PSScriptRoot 'dist')
)

$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$version = '1.0.0'

if (-not (Get-Command python -ErrorAction SilentlyContinue)) {
    Write-Error '需要 Python 3.9+ 才能构建 wheel'
}

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
Remove-Item -LiteralPath (Join-Path $OutDir '*.whl') -Force -ErrorAction SilentlyContinue
Remove-Item -LiteralPath (Join-Path $OutDir '*.zip') -Force -ErrorAction SilentlyContinue

# ── 0) 构建 wheel 需要 setuptools（3.12 的精简 Python 可能没带）────────────
& python -c 'import setuptools' 2>$null
if ($LASTEXITCODE -ne 0) {
    Write-Host '本机缺少 setuptools，尝试安装…' -ForegroundColor Yellow
    & python -m pip install --quiet setuptools
    if ($LASTEXITCODE -ne 0) { throw '缺少 setuptools 且安装失败；请先执行 python -m pip install setuptools' }
}

# ── 1) wheel（--no-build-isolation：离线也能构建，只依赖本机 setuptools）──
Push-Location $here
try {
    & python -m pip wheel . --no-deps --no-build-isolation -w $OutDir 2>&1 | Select-Object -Last 3
    if ($LASTEXITCODE -ne 0) { throw 'pip wheel 失败' }
} finally {
    Pop-Location
}
$wheel = Get-ChildItem -LiteralPath $OutDir -Filter '*.whl' | Select-Object -First 1
if (-not $wheel) { throw '没有生成 wheel' }

# ── 2) 免安装 zip ───────────────────────────────────────────────────────────
$stage = Join-Path $env:TEMP ('tsg-mcp-pack-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force -Path $stage | Out-Null
$files = @('tsg_mcp_server.py', 'install-mcp.ps1', 'install-mcp.sh', 'README.md', 'pyproject.toml', 'Dockerfile')
foreach ($f in $files) { Copy-Item -LiteralPath (Join-Path $here $f) -Destination (Join-Path $stage $f) -Force }
Copy-Item -LiteralPath $wheel.FullName -Destination (Join-Path $stage $wheel.Name) -Force

$zip = Join-Path $OutDir ("tsg-mcp-$version.zip")
if (Test-Path $zip) { Remove-Item -LiteralPath $zip -Force }
Compress-Archive -Path (Join-Path $stage '*') -DestinationPath $zip -CompressionLevel Optimal
Remove-Item -LiteralPath $stage -Recurse -Force

# ── 3) 校验和 ───────────────────────────────────────────────────────────────
$sums = @()
foreach ($f in @($wheel.FullName, $zip)) {
    $h = (Get-FileHash -LiteralPath $f -Algorithm SHA256).Hash.ToLower()
    $sums += ("{0}  {1}" -f $h, (Split-Path -Leaf $f))
}
Set-Content -LiteralPath (Join-Path $OutDir 'SHA256SUMS.txt') -Value $sums -Encoding ASCII

Write-Host ''
Write-Host ("wheel : {0}  ({1:N0} bytes)" -f $wheel.Name, $wheel.Length) -ForegroundColor Green
Write-Host ("zip   : {0}  ({1:N0} bytes)" -f (Split-Path -Leaf $zip), (Get-Item $zip).Length) -ForegroundColor Green
Write-Host ("校验和：{0}" -f (Join-Path $OutDir 'SHA256SUMS.txt')) -ForegroundColor DarkGray
