# 在 Windows 构建机上打正式安装包，并生成升级清单 latest.json。
# 用法：powershell -ExecutionPolicy Bypass -File windows\scripts\build-release.ps1 -SigningKey <私钥文件> [-OutDir <输出目录>]
# 前置：Node.js、Rust（MSVC 工具链）、VS Build Tools；升级签名私钥不进仓库，丢失后已安装的版本将无法再升级。
param(
  [Parameter(Mandatory = $true)][string]$SigningKey,
  [string]$OutDir = (Join-Path $PSScriptRoot '..\release'),
  [string]$DownloadBase = 'https://github.com/boyce-ywr/farport/releases/download'
)
$ErrorActionPreference = 'Stop'
$root = Resolve-Path (Join-Path $PSScriptRoot '..')
$version = (Get-Content (Join-Path $root 'src-tauri\tauri.conf.json') -Raw -Encoding UTF8 | ConvertFrom-Json).version
$package = (Get-Content (Join-Path $root 'package.json') -Raw -Encoding UTF8 | ConvertFrom-Json).version
if ($version -ne $package) { throw "tauri.conf.json（$version）与 package.json（$package）版本不一致。" }
if (-not (Test-Path $SigningKey)) { throw "找不到升级签名私钥：$SigningKey" }

Push-Location $root
try {
  $env:TAURI_SIGNING_PRIVATE_KEY = (Resolve-Path $SigningKey).Path
  if ($null -eq $env:TAURI_SIGNING_PRIVATE_KEY_PASSWORD) { $env:TAURI_SIGNING_PRIVATE_KEY_PASSWORD = '' }
  cmd /c "npm ci --no-audit --no-fund"
  if ($LASTEXITCODE -ne 0) { throw 'npm ci 失败。' }
  # 图标由 app-icon.png 生成，不进仓库。
  cmd /c "npx tauri icon src-tauri\app-icon.png" | Out-Null
  if ($LASTEXITCODE -ne 0) { throw 'tauri icon 失败。' }
  cmd /c "npx tauri build --ci"
  if ($LASTEXITCODE -ne 0) { throw 'tauri build 失败。' }
} finally { Pop-Location }

$name = "Farport_${version}_x64-setup.exe"
$bundle = Join-Path $root "src-tauri\target\release\bundle\nsis\$name"
if (-not (Test-Path $bundle) -or -not (Test-Path "$bundle.sig")) { throw "没有找到安装包或签名：$bundle" }
New-Item -ItemType Directory -Force $OutDir | Out-Null
Copy-Item $bundle, "$bundle.sig" $OutDir -Force
$notes = Join-Path $root "..\docs\releases\windows-$version.md"
$manifest = [ordered]@{
  version   = $version
  notes     = $(if (Test-Path $notes) { "https://github.com/boyce-ywr/farport/releases/tag/win-v$version" } else { '' })
  pub_date  = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
  platforms = [ordered]@{ 'windows-x86_64' = [ordered]@{ signature = [IO.File]::ReadAllText("$bundle.sig").Trim(); url = "$DownloadBase/win-v$version/$name" } }
}
[IO.File]::WriteAllText((Join-Path $OutDir 'latest.json'), ($manifest | ConvertTo-Json -Depth 5), (New-Object Text.UTF8Encoding $false))
$hash = (Get-FileHash (Join-Path $OutDir $name) -Algorithm SHA256).Hash.ToLower()
"$hash  $name" | Set-Content (Join-Path $OutDir 'SHA256SUMS.txt') -Encoding ASCII
Write-Output "已生成：$OutDir"
Get-ChildItem $OutDir | ForEach-Object { Write-Output ("  {0}  {1}" -f $_.Length, $_.Name) }
Write-Output "SHA-256：$hash"
