# Downloads the Node.js runtime that Melodix bundles as its sidecar
# (sidecar/runtime/node.exe). It is not kept in git because it is ~90 MB.
#
# The file is the official, OpenJS-signed win-x64 build. It is checked twice
# before use: against the pinned SHA-256 below, and its Authenticode signature
# must be valid and issued to the OpenJS Foundation.
#
# Usage (from the repo root):   powershell -ExecutionPolicy Bypass -File scripts\fetch-node.ps1
# To move to a newer Node, change both $Version and $Sha256 (from the release's SHASUMS256.txt).

param([switch]$Force)

$ErrorActionPreference = 'Stop'
$Version = '24.13.1'
$Sha256  = 'E3BE0545990C90995D7BF3A7AF5D64AF1F2E0FC1BBD9B79C27F7ABC1E9676E50'

$root = Split-Path -Parent $PSScriptRoot
$dest = Join-Path $root 'sidecar\runtime\node.exe'

function Test-NodeExe([string]$path) {
    if (-not (Test-Path $path)) { return $false }
    if ((Get-FileHash $path -Algorithm SHA256).Hash -ne $Sha256) { return $false }
    $sig = Get-AuthenticodeSignature $path
    return ($sig.Status -eq 'Valid' -and $sig.SignerCertificate.Subject -like 'CN=OpenJS Foundation,*')
}

if (-not $Force -and (Test-NodeExe $dest)) {
    Write-Host "node.exe v$Version already present and verified."
    exit 0
}

New-Item -ItemType Directory -Force (Split-Path $dest) | Out-Null
$tmp = "$dest.download"
$url = "https://nodejs.org/dist/v$Version/win-x64/node.exe"
Write-Host "Downloading $url ..."
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
$ProgressPreference = 'SilentlyContinue'
Invoke-WebRequest -Uri $url -OutFile $tmp -UseBasicParsing

if (-not (Test-NodeExe $tmp)) {
    Remove-Item $tmp -Force -ErrorAction SilentlyContinue
    throw "Downloaded node.exe failed verification (hash or OpenJS signature). Not installed."
}
Move-Item $tmp $dest -Force
Write-Host "node.exe v$Version installed and verified: $dest"
