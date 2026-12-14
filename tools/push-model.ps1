<#
.SYNOPSIS
  Puts the Galvanizer model file on a device for one app, in the external files folder of the app (files/models).

.DESCRIPTION
  Short forms:
  - the app: its application id, or a part of it that matches exactly one installed app ("notes", "expense.debug");
  - the model file: -ModelPath, else the environment variable GALVANIZER_MODEL, else the one .gguf file in
    build\release of this repository (written by tools\release.ps1);
  - the device: -Serial, else the one ready device; with several, the emulator if exactly one is running.
  Then it checks that the app is installed, creates files/models with adb shell mkdir -p, pushes the file, and
  compares its size on the device with the local file. The file is stored as base100v2.gguf, the name the app reads
  (-DeviceName to change it).

.EXAMPLE
  .\tools\push-model.ps1 notes
  .\tools\push-model.ps1 com.example.notes D:\models\base100v2.gguf
  .\tools\push-model.ps1 -AppId com.example.notes -ModelPath .\base100v2.gguf -Serial emulator-5554
  setx GALVANIZER_MODEL D:\models\base100v2.gguf   # once, so the model path can be left out
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true, Position = 0)][string]$AppId,
    [Parameter(Position = 1)][string]$ModelPath,
    [string]$Serial,
    [string]$DeviceName = 'base100v2.gguf'
)

$ErrorActionPreference = 'Stop'

function Stop-WithCause([string]$cause, [string]$todo) {
    Write-Host "FAILED: $cause" -ForegroundColor Red
    Write-Host "What to do: $todo"
    exit 1
}

# adb: on PATH, else in the SDK named by ANDROID_HOME or ANDROID_SDK_ROOT.
$adb = (Get-Command adb -ErrorAction SilentlyContinue).Source
if (-not $adb) {
    foreach ($sdk in @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT)) {
        if ($sdk -and (Test-Path -LiteralPath (Join-Path $sdk 'platform-tools\adb.exe'))) { $adb = Join-Path $sdk 'platform-tools\adb.exe'; break }
    }
}
if (-not $adb) { Stop-WithCause 'adb was not found.' 'Install the Android SDK platform-tools, and put adb on PATH or set ANDROID_HOME.' }

# The model file: -ModelPath, else GALVANIZER_MODEL, else the one .gguf in build\release of this repository.
if (-not $ModelPath) { $ModelPath = $env:GALVANIZER_MODEL }
if (-not $ModelPath) {
    $found = @(Get-ChildItem -Path (Join-Path $PSScriptRoot '..\build\release') -Filter *.gguf -File -ErrorAction SilentlyContinue)
    if ($found.Count -eq 1) { $ModelPath = $found[0].FullName }
    elseif ($found.Count -gt 1) { Stop-WithCause ("build\release has several .gguf files: " + (($found | ForEach-Object Name) -join ', ')) 'Pass the model file with -ModelPath, or set GALVANIZER_MODEL.' }
    else { Stop-WithCause 'No model file given.' 'Pass it as the second argument or with -ModelPath, or set it once: setx GALVANIZER_MODEL <path to base100v2.gguf> (then open a new terminal).' }
}
if (-not (Test-Path -LiteralPath $ModelPath -PathType Leaf)) { Stop-WithCause "No file at $ModelPath." 'Pass the path of the model file (base100v2.gguf) with -ModelPath, or fix GALVANIZER_MODEL.' }
$local = Get-Item -LiteralPath $ModelPath
if ($AppId -notmatch '^[A-Za-z0-9_.]+$') { Stop-WithCause "'$AppId' is not an application id or a part of one." 'Pass the applicationId of the app, for example com.example.notes, or a part of it, for example notes.' }

# Exactly one device, or the one named with -Serial.
$devices = @(& $adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\S' } | ForEach-Object {
    $parts = $_ -split '\s+'; [pscustomobject]@{ Serial = $parts[0]; State = $parts[1] } })
if ($Serial) {
    $d = $devices | Where-Object { $_.Serial -eq $Serial }
    if (-not $d) { Stop-WithCause "adb does not see the device $Serial." 'Check the serial with: adb devices' }
    if ($d.State -ne 'device') { Stop-WithCause "The device $Serial is $($d.State)." 'Unlock it and accept the USB debugging prompt, then run this again.' }
} else {
    $ready = @($devices | Where-Object { $_.State -eq 'device' })
    if ($ready.Count -eq 0) {
        $other = ($devices | ForEach-Object { "$($_.Serial) ($($_.State))" }) -join ', '
        Stop-WithCause ("adb sees no ready device" + $(if ($other) { ": $other" } else { '.' })) 'Connect a device with USB debugging on, or start an emulator, then run this again.'
    }
    if ($ready.Count -gt 1) {
        $emulators = @($ready | Where-Object { $_.Serial -like 'emulator-*' })
        if ($emulators.Count -ne 1) { Stop-WithCause ("adb sees several devices: " + (($ready | ForEach-Object Serial) -join ', ')) 'Choose one with -Serial <serial>.' }
        Write-Host "Several devices are connected; using the emulator $($emulators[0].Serial) (-Serial to choose another)."
        $ready = $emulators
    }
    $Serial = $ready[0].Serial
}

function Invoke-Adb { & $adb -s $Serial @args }

# The app must be installed: the external files folder belongs to it. A part of an id must match exactly one app.
$pm = (Invoke-Adb shell pm path $AppId 2>&1) -join ' '
if ($pm -notmatch 'package:') {
    $apps = @(Invoke-Adb shell pm list packages $AppId 2>&1 | ForEach-Object { "$_".Trim() } | Where-Object { $_ -like 'package:*' } | ForEach-Object { $_.Substring(8) })
    if ($apps.Count -eq 0) { Stop-WithCause "No app on $Serial matches '$AppId'." 'Install the app (run it once from Android Studio or Gradle), then run this again.' }
    if ($apps.Count -gt 1) { Stop-WithCause ("'$AppId' matches several apps on ${Serial}: " + ($apps -join ', ')) 'Pass more of the application id, or all of it.' }
    $AppId = $apps[0]
    Write-Host "App: $AppId"
}

$dir = "/sdcard/Android/data/$AppId/files/models"
$target = "$dir/$DeviceName"
Invoke-Adb shell mkdir -p $dir | Out-Null
if ($LASTEXITCODE -ne 0) { Stop-WithCause "adb shell mkdir -p $dir failed." 'Check that the device is unlocked and has free storage, then run this again.' }

Write-Host "Pushing $($local.Name) ($($local.Length) bytes) to $Serial ..."
Invoke-Adb push $local.FullName $target
if ($LASTEXITCODE -ne 0) { Stop-WithCause 'adb push failed.' 'Check the free storage on the device and the connection, then run this again.' }

$remote = ((Invoke-Adb shell stat -c %s $target) -join '').Trim()
if ($remote -ne [string]$local.Length) { Stop-WithCause "Size on the device is '$remote' bytes, the local file has $($local.Length)." 'Run this again; if it repeats, check the free storage on the device.' }

Write-Host "Path on the device: $target"
Write-Host "OK: model file pushed to $AppId on $Serial ($remote bytes, sizes match)."
