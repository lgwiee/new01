# TSG MCP Server 免安装脚本（Windows / PowerShell 5.1+）
#
# 做三件事：
#   1) 检查 Python（>= 3.9）；
#   2) 把 tsg_mcp_server.py 复制到安装目录，并生成 tsg-mcp.cmd 包装器（内置 TSG_API_BASE 默认值）；
#   3) 打印可以直接粘贴的 `claude mcp add ...` 命令。
#
# 用法：
#   .\install-mcp.ps1                              默认装到 %LOCALAPPDATA%\tsg-mcp
#   .\install-mcp.ps1 -InstallDir D:\tools\tsg-mcp
#   .\install-mcp.ps1 -ApiBase http://192.168.1.10:8080
#   .\install-mcp.ps1 -Uninstall                   卸载
param(
    [string]$InstallDir = (Join-Path $env:LOCALAPPDATA 'tsg-mcp'),
    [string]$ApiBase = 'http://127.0.0.1:8080',
    [switch]$Uninstall
)

$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$server = Join-Path $here 'tsg_mcp_server.py'

if ($Uninstall) {
    if (Test-Path $InstallDir) {
        Remove-Item -LiteralPath $InstallDir -Recurse -Force
        Write-Host ("已卸载：" + $InstallDir) -ForegroundColor Green
    } else {
        Write-Host ("安装目录不存在，无需卸载：" + $InstallDir) -ForegroundColor Yellow
    }
    exit 0
}

if (-not (Test-Path $server)) {
    Write-Host ("找不到 tsg_mcp_server.py，请把它和安装脚本放在同一目录：" + $here) -ForegroundColor Red
    exit 2
}

# ── 找 Python（优先 python，其次 py -3）────────────────────────────────────────
$python = $null
foreach ($cand in @('python', 'py')) {
    $cmd = Get-Command $cand -ErrorAction SilentlyContinue
    if (-not $cmd) { continue }
    $arg = if ($cand -eq 'py') { '-3' } else { '-c' }
    $code = if ($cand -eq 'py') { 'print(1)' } else { 'import sys;print(1)' }
    try {
        $ver = & $cmd.Source $arg $code 2>$null
        if ($ver -eq '1') { $python = @{ Exe = $cmd.Source; Pre = $(if ($cand -eq 'py') { @('-3') } else { @() }) }; break }
    } catch { }
}
if (-not $python) {
    Write-Host '没有找到可用的 Python，请先安装 Python 3.9+（勾选 Add to PATH）后重试。' -ForegroundColor Red
    exit 2
}
$pyVer = (& $python.Exe @($python.Pre) '-c' 'import sys;print("%d.%d"%sys.version_info[:2])') 2>$null
$parts = $pyVer.Split('.')
if ([int]$parts[0] -lt 3 -or ([int]$parts[0] -eq 3 -and [int]$parts[1] -lt 9)) {
    Write-Host ("Python 版本过低：" + $pyVer + "，需要 3.9+") -ForegroundColor Red
    exit 2
}
if (-not ($python.Exe -like '*.exe')) { $pythonExe = $python.Exe } else { $pythonExe = $python.Exe }
$pythonArgs = ($python.Pre -join ' ')

# ── 安装 ─────────────────────────────────────────────────────────────────────
New-Item -ItemType Directory -Force -Path $InstallDir | Out-Null
Copy-Item -LiteralPath $server -Destination (Join-Path $InstallDir 'tsg_mcp_server.py') -Force
Copy-Item -LiteralPath (Join-Path $here 'README.md') -Destination (Join-Path $InstallDir 'README.md') -Force -ErrorAction SilentlyContinue

$launcher = Join-Path $InstallDir 'tsg-mcp.cmd'
$lines = @(
    '@echo off',
    'setlocal',
    'rem TSG MCP Server 启动器（由 install-mcp.ps1 生成）',
    ('if not defined TSG_API_BASE set "TSG_API_BASE=' + $ApiBase + '"'),
    ('"' + $pythonExe + '" ' + $(if ($pythonArgs) { $pythonArgs + ' ' } else { '' }) + '"' + (Join-Path $InstallDir 'tsg_mcp_server.py') + '" %*')
)
Set-Content -LiteralPath $launcher -Value $lines -Encoding ASCII
# PowerShell 5.1 的 Set-Content 会写 CRLF；cmd 需要 CRLF，没问题。

Write-Host ''
Write-Host ('安装完成：' + $InstallDir) -ForegroundColor Green
Write-Host ('Python：' + $pyVer + '  ' + $pythonExe) -ForegroundColor DarkGray
Write-Host ''
Write-Host '把它接到 Claude Code（复制整行执行）：' -ForegroundColor Cyan
Write-Host ('  claude mcp add tsg-job -- "' + $launcher + '"') -ForegroundColor White
Write-Host ''
Write-Host '其它宿主（Cursor / Continue / Cherry Studio）配置片段：' -ForegroundColor Cyan
$json = @"
{
  "mcpServers": {
    "tsg-job": {
      "command": $(ConvertTo-Json $launcher),
      "args": [],
      "env": { "TSG_API_BASE": "$ApiBase" }
    }
  }
}
"@
Write-Host $json -ForegroundColor White
Write-Host ''
Write-Host '自检（不依赖宿主）：' -ForegroundColor Cyan
Write-Host ('  echo {"jsonrpc":"2.0","id":1,"method":"initialize","params":{}} | "' + $launcher + '"') -ForegroundColor White
Write-Host ''
Write-Host ('改后端地址：重新执行 .\install-mcp.ps1 -ApiBase http://新地址:端口') -ForegroundColor DarkGray
Write-Host ('卸载：.\install-mcp.ps1 -Uninstall') -ForegroundColor DarkGray
