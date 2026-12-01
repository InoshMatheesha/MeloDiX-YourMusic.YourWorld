# Code-signs one file for the Melodix build. Tauri calls this for melodix.exe
# and for the NSIS installer (see bundle.windows.signCommand in tauri.conf.json).
#
# Where the certificate comes from, first match wins:
#   1. MELODIX_SIGN_PFX (+ MELODIX_SIGN_PASSWORD): a .pfx file
#   2. MELODIX_SIGN_THUMBPRINT: a certificate in Cert:\CurrentUser\My
#   3. A code-signing certificate for CN=MoOdY69 in Cert:\CurrentUser\My
# With none of these the file is left unsigned and the build carries on, so
# anyone can still build Melodix from source.
#
# signtool: MELODIX_SIGNTOOL, else the newest Windows SDK one, else
# signtool.exe on PATH.
#
# Machine-specific settings (signtool path, thumbprint...) can go in
# signing/local.ps1, which is git-ignored, e.g.:
#   $env:MELODIX_SIGNTOOL = 'C:\path\to\signtool.exe'
#
# Every signature is timestamped (RFC 3161), so it stays valid after the
# certificate itself expires.

param([Parameter(Mandatory = $true)][string]$File)

$ErrorActionPreference = 'Stop'
$local = Join-Path (Split-Path -Parent $PSScriptRoot) 'signing\local.ps1'
if (Test-Path $local) { . $local }
$Publisher = 'CN=MoOdY69'
$TimestampServers = @(
    'http://timestamp.digicert.com',
    'http://timestamp.sectigo.com',
    'http://timestamp.globalsign.com/tsa/r6advanced1'
)

function Find-SignTool {
    if ($env:MELODIX_SIGNTOOL -and (Test-Path $env:MELODIX_SIGNTOOL)) { return $env:MELODIX_SIGNTOOL }
    $kits = Join-Path ${env:ProgramFiles(x86)} 'Windows Kits\10\bin'
    if (Test-Path $kits) {
        $found = Get-ChildItem $kits -Recurse -Filter signtool.exe -ErrorAction SilentlyContinue |
            Where-Object { $_.FullName -match '\\x64\\' } | Sort-Object FullName -Descending | Select-Object -First 1
        if ($found) { return $found.FullName }
    }
    $onPath = Get-Command signtool.exe -ErrorAction SilentlyContinue
    if ($onPath) { return $onPath.Source }
    return $null
}

# Certificate arguments for signtool, or $null when there is nothing to sign with.
function Get-CertArgs {
    if ($env:MELODIX_SIGN_PFX) {
        if (-not (Test-Path $env:MELODIX_SIGN_PFX)) { throw "MELODIX_SIGN_PFX not found: $env:MELODIX_SIGN_PFX" }
        $a = @('/f', $env:MELODIX_SIGN_PFX)
        if ($env:MELODIX_SIGN_PASSWORD) { $a += @('/p', $env:MELODIX_SIGN_PASSWORD) }
        return $a
    }
    $thumb = $env:MELODIX_SIGN_THUMBPRINT
    if (-not $thumb) {
        $cert = Get-ChildItem Cert:\CurrentUser\My -CodeSigningCert -ErrorAction SilentlyContinue |
            Where-Object { $_.Subject -eq $Publisher -and $_.HasPrivateKey -and $_.NotAfter -gt (Get-Date) } |
            Sort-Object NotAfter -Descending | Select-Object -First 1
        if ($cert) { $thumb = $cert.Thumbprint }
    }
    if ($thumb) { return @('/s', 'My', '/sha1', $thumb) }
    return $null
}

# Third-party files that already carry a valid signature (e.g. Microsoft's
# WebView2Loader.dll) keep it instead of being re-signed as ours.
$existing = Get-AuthenticodeSignature -LiteralPath $File
if ($existing.Status -eq 'Valid') {
    Write-Host "Already validly signed by $($existing.SignerCertificate.Subject): $File"
    exit 0
}

$certArgs = Get-CertArgs
if (-not $certArgs) {
    Write-Warning "No signing certificate found: '$File' is left unsigned."
    exit 0
}
$signtool = Find-SignTool
if (-not $signtool) { throw 'signtool.exe not found. Set MELODIX_SIGNTOOL to its full path.' }

foreach ($ts in $TimestampServers) {
    & $signtool sign @certArgs /fd SHA256 /tr $ts /td SHA256 /d 'Melodix' /du 'https://github.com/InoshMatheesha/MeloDiX-YourMusic.YourWorld' $File
    if ($LASTEXITCODE -eq 0) {
        Write-Host "Signed: $File"
        exit 0
    }
    Write-Warning "Signing with timestamp server $ts failed; trying the next one."
}
throw "Could not sign '$File' (all timestamp servers failed)."
