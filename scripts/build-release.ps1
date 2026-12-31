# Builds the signed release installer into dist\.
#   powershell -ExecutionPolicy Bypass -File scripts\build-release.ps1
# Needs the Rust GNU toolchain, MSYS2 mingw64 and NSIS 3.

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
$local = Join-Path $root 'signing\local.ps1'
if (Test-Path $local) { . $local }
$env:Path = "$env:USERPROFILE\.cargo\bin;C:\msys64\mingw64\bin;$env:Path"

$version = [regex]::Match((Get-Content Cargo.toml -Raw), '(?m)^version = "([^"]+)"').Groups[1].Value
$sign = Join-Path $PSScriptRoot 'sign.ps1'

# NSIS: MELODIX_MAKENSIS, then PATH, then the usual folders.
$nsis = @(
    $env:MELODIX_MAKENSIS,
    (Get-Command makensis.exe -ErrorAction SilentlyContinue).Source,
    "${env:ProgramFiles(x86)}\NSIS\makensis.exe",
    "$env:LOCALAPPDATA\tauri\NSIS\makensis.exe"
) | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
if (-not $nsis) { throw 'makensis.exe not found. Install NSIS 3 or set MELODIX_MAKENSIS.' }

Write-Host "Google sign-in: $(if ($env:MELODIX_GOOGLE_ID) { 'on' } else { 'off' })"
cargo.exe build --release --locked
if ($LASTEXITCODE -ne 0) { throw 'cargo build failed' }

$dist = Join-Path $root 'dist'
New-Item -ItemType Directory -Force $dist | Out-Null
$exe = Join-Path $dist 'melodix.exe'
Copy-Item 'target\release\melodix.exe' $exe -Force
& powershell.exe -NoProfile -ExecutionPolicy Bypass -File $sign $exe
if ($LASTEXITCODE -ne 0) { throw 'signing melodix.exe failed' }

$setup = Join-Path $dist "Melodix_${version}_x64-setup.exe"
& $nsis /V2 "/DVERSION=$version" "/DEXE=$exe" "/DOUT=$setup" "/DSIGN=$sign" (Join-Path $root 'installer\melodix.nsi')
if ($LASTEXITCODE -ne 0) { throw 'makensis failed' }

foreach ($f in $exe, $setup) {
    $s = Get-AuthenticodeSignature $f
    $who = if ($s.SignerCertificate) { "$($s.SignerCertificate.Subject) $($s.SignerCertificate.Thumbprint)" } else { 'UNSIGNED' }
    Write-Host ("{0}`n  signer: {1}" -f $f, $who)
}
Write-Host "SHA-256: $((Get-FileHash $setup -Algorithm SHA256).Hash)"
