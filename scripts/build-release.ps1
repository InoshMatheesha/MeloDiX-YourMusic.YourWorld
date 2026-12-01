# One-command signed release build:
#   powershell -ExecutionPolicy Bypass -File scripts\build-release.ps1
#
# Fetches the bundled Node runtime if needed, builds with Tauri (which signs
# melodix.exe, the NSIS plugins, the uninstaller and the installer through
# scripts\sign.ps1), then prints each signature and the installer's SHA-256 for
# the release notes.

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

$local = Join-Path $root 'signing\local.ps1'
if (Test-Path $local) { . $local }

$env:Path = "$env:USERPROFILE\.cargo\bin;C:\msys64\mingw64\bin;$env:Path"
# The Tauri NSIS bundler looks for signtool itself (SDK only, not PATH).
if ($env:MELODIX_SIGNTOOL -and -not $env:TAURI_WINDOWS_SIGNTOOL_PATH) {
    $env:TAURI_WINDOWS_SIGNTOOL_PATH = $env:MELODIX_SIGNTOOL
}

& (Join-Path $PSScriptRoot 'fetch-node.ps1')   # throws if the runtime can't be verified

# Re-running on an already-built tree is fine: signtool replaces the existing
# signature. Tauri may warn that the bundle type was already patched in; that
# marker is only used by Tauri's updater plugin, which Melodix does not use.

if (-not (Test-Path (Join-Path $root 'node_modules\@tauri-apps\cli'))) { npm install --no-audit --no-fund }
npx tauri build
if ($LASTEXITCODE -ne 0) { throw 'tauri build failed' }

$version = (Get-Content (Join-Path $root 'src-tauri\tauri.conf.json') -Raw | ConvertFrom-Json).version
$setup = Join-Path $root "src-tauri\target\release\bundle\nsis\Melodix_${version}_x64-setup.exe"
# Only the installer is checked here: Tauri signs a patched copy of melodix.exe
# for the installer, then puts the original (unsigned) binary back in
# target\release, so that file says nothing about what users get.
$s = Get-AuthenticodeSignature $setup
$who = if ($s.SignerCertificate) { $s.SignerCertificate.Subject } else { 'UNSIGNED' }
Write-Host ("{0}`n  signer: {1}  status: {2}" -f $setup, $who, $s.Status)
Write-Host "SHA-256: $((Get-FileHash $setup -Algorithm SHA256).Hash)"
