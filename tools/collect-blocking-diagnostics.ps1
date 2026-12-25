<#
Read-only device capture for LIMITR blocking failures. Requires Android platform-tools and
an authorized USB-debugging connection. Does not launch/stop apps, change settings or upload data.
Run immediately after failure, before toggling accessibility or restarting LIMITR.
#>
[CmdletBinding()]
param(
    [string]$Serial,
    [string]$AdbPath,
    [string]$OutputDirectory = (Join-Path (Get-Location) ('limitr-diagnostics-' + (Get-Date -Format 'yyyyMMdd-HHmmss')))
)

$ErrorActionPreference = 'Stop'
if (-not $AdbPath) {
    $adbCommand = Get-Command adb -ErrorAction SilentlyContinue
    if ($adbCommand) { $AdbPath = $adbCommand.Source }
    elseif ($env:LOCALAPPDATA -and (Test-Path (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'))) {
        $AdbPath = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
    } else { throw 'Android platform-tools not found. Supply -AdbPath with the path to adb.exe.' }
}

$deviceLines = (& $AdbPath devices) -split '\r?\n'
if ($LASTEXITCODE -ne 0) { throw 'Could not list Android devices.' }
$authorized = @($deviceLines | ForEach-Object { if ($_ -match '^(\S+)\s+device$') { $Matches[1] } })
if (-not $Serial) {
    if ($authorized.Count -ne 1) { throw 'Connect and authorize one phone, or select the intended phone with -Serial.' }
    $Serial = $authorized[0]
}
if ($Serial -notin $authorized) { throw 'The selected phone is not connected and authorized for USB debugging.' }

function Read-Device([string[]]$DeviceArguments) {
    $result = & $AdbPath -s $Serial @DeviceArguments 2>&1
    if ($LASTEXITCODE -ne 0) { throw "Diagnostic command failed: $($DeviceArguments -join ' ')" }
    return ($result -join "`n")
}

$package = 'com.khadka.Limitr'
$component = "$package/com.khadka.limitr.services.blockerServices.AppLaunchDetector"
$device = [ordered]@{}
foreach ($property in @('ro.product.manufacturer', 'ro.product.model', 'ro.build.version.release',
    'ro.build.version.sdk', 'ro.build.version.incremental', 'ro.build.version.security_patch')) {
    $device[$property] = (Read-Device @('shell', 'getprop', $property)).Trim()
}
$enabled = (Read-Device @('shell', 'settings', 'get', 'secure', 'enabled_accessibility_services')).Trim().Split(':')
$device['limitr_accessibility_enabled_in_settings'] = $component -in $enabled
$device['accessibility_enabled_global'] = (Read-Device @('shell', 'settings', 'get', 'secure', 'accessibility_enabled')).Trim()
$packageDump = Read-Device @('shell', 'dumpsys', 'package', $package)
$version = ($packageDump -split "`n" | Where-Object { $_ -match 'versionCode=|versionName=|firstInstallTime=|lastUpdateTime=|stopped=' }) -join "`n"
$services = Read-Device @('shell', 'dumpsys', 'activity', 'services', $package)
$exits = Read-Device @('shell', 'dumpsys', 'activity', 'exit-info', $package)
$blocking = Read-Device @('logcat', '-d', '-v', 'brief', '-s', 'LimitrBlocking:I', '*:S')

# Retain complete crash entries only when they identify LIMITR as the crashing process.
# Do not write other apps' crash messages or the general system log to the output directory.
$crashes = Read-Device @('logcat', '-b', 'crash', '-d', '-v', 'long', '-t', '200')
$entries = [regex]::Matches($crashes, '(?ms)^\[\s+(?:\d{4}-)?\d{2}-\d{2}\s[^\r\n]*\]\r?\n.*?(?=^\[\s+(?:\d{4}-)?\d{2}-\d{2}\s|\z)')
$appCrashes = ($entries | ForEach-Object { $_.Value } | Where-Object {
    $_ -match '(?m)^(?:Process:|Cmdline:) com\.khadka\.Limitr(?:,|\s|$)'
}) -join "`n"

New-Item -ItemType Directory -Path $OutputDirectory -Force | Out-Null
$device | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $OutputDirectory 'device.json') -Encoding UTF8
$version | Set-Content -LiteralPath (Join-Path $OutputDirectory 'installed-version.txt') -Encoding UTF8
$services | Set-Content -LiteralPath (Join-Path $OutputDirectory 'limitr-services.txt') -Encoding UTF8
$exits | Set-Content -LiteralPath (Join-Path $OutputDirectory 'limitr-process-exits.txt') -Encoding UTF8
$blocking | Set-Content -LiteralPath (Join-Path $OutputDirectory 'limitr-blocking-log.txt') -Encoding UTF8
$(if ($appCrashes) { $appCrashes } else { 'No identifiable LIMITR crash entry; the log may be empty, expired or use an unsupported format.' }) |
    Set-Content -LiteralPath (Join-Path $OutputDirectory 'limitr-crashes.txt') -Encoding UTF8
Write-Output "Saved local diagnostics to $((Resolve-Path -LiteralPath $OutputDirectory).Path)"
Write-Output 'Review these files before sharing; exception messages can contain app-specific details. Nothing was uploaded.'
