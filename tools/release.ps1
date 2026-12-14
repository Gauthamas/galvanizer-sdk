<#
.SYNOPSIS
  Builds the files for a Galvanizer GitHub Release in build\release, in one command.

.DESCRIPTION
  1. Publishes galvanizer-core, -bar, -mapper-slm and -android (native libraries for arm64-v8a and x86_64) to
     build\release\galvanizer-repo, a folder in Maven layout with .pom, .module and checksum files. Not mavenLocal.
  2. Checks that the mapper's AAR has the native libraries for both ABIs.
  3. Zips the folder as build\release\galvanizer-repo-<version>.zip (the folder is the zip's top entry).
  4. Copies the model from -ModelPath into build\release with <model>.sha256 and LICENSE-MODEL.txt (a placeholder
     unless -ModelLicensePath is given; a LICENSE-MODEL.txt already in build\release is kept).
     The model is never stored in the repository.
  5. With -SampleApk, builds the sample app (debug, both ABIs) and copies it as galvanizer-sample-<version>-debug.apk.
  6. Writes build\release\SHA256SUMS.txt (zip, model, sample APK) and prints the files to attach to the Release.

  The version comes from galvanizer.version in gradle.properties. Gradle runs without a daemon and stops when done.

  Needs: a JDK for Gradle, the Android SDK (ANDROID_HOME or sdk.dir in local.properties) with NDK 29.0.13113456 and
  CMake 3.31.6, and a llama.cpp checkout at the commit pinned in galvanizer-mapper-slm\build.gradle.kts
  (default ..\GalvanizerDeps\llama.cpp next to this repository, or -LlamaDir).

.EXAMPLE
  .\tools\release.ps1 -ModelPath D:\models\smollm2-135m-generic100v2-q4_0.gguf -SampleApk
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$ModelPath,
    [string]$LlamaDir,
    [string]$ModelLicensePath,
    [switch]$SampleApk
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version 3.0
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$root = Split-Path -Parent $PSScriptRoot
$release = Join-Path $root 'build\release'
$repo = Join-Path $release 'galvanizer-repo'
$abis = @('arm64-v8a', 'x86_64')

function Get-Sha256([string]$path) { (Get-FileHash -Algorithm SHA256 -LiteralPath $path).Hash.ToLowerInvariant() }

# Version: the one line in gradle.properties.
$versionLine = Get-Content -LiteralPath (Join-Path $root 'gradle.properties') | Where-Object { $_ -match '^\s*galvanizer\.version\s*=' }
if (-not $versionLine) { throw 'galvanizer.version is missing from gradle.properties' }
$version = ($versionLine -split '=', 2)[1].Trim()

$model = Get-Item -LiteralPath $ModelPath
if ($model.PSIsContainer) { throw "-ModelPath is a folder: $ModelPath" }
if ($ModelLicensePath -and -not (Test-Path -LiteralPath $ModelLicensePath -PathType Leaf)) { throw "-ModelLicensePath not found: $ModelLicensePath" }
Write-Host "Galvanizer $version -> $release"

# Fresh output each run (an existing LICENSE-MODEL.txt is kept, so a filled-in licence survives).
New-Item -ItemType Directory -Force -Path $release | Out-Null
Get-ChildItem -LiteralPath $release -Force | Where-Object { $_.Name -ne 'LICENSE-MODEL.txt' } | Remove-Item -Recurse -Force

# 1. Publish (and build the sample) in one Gradle run, without a daemon, the Kotlin compiler in the same process.
$gradleArgs = @('--no-daemon', '-Pkotlin.compiler.execution.strategy=in-process', ('-Pabis=' + ($abis -join ',')))
if ($LlamaDir) { $gradleArgs += ('-PllamaDir=' + (Resolve-Path -LiteralPath $LlamaDir).Path) }
$gradleArgs += 'publishAllPublicationsToReleaseRepository'
if ($SampleApk) { $gradleArgs += ':galvanizer-sample:assembleDebug' }
Push-Location $root
try {
    & (Join-Path $root 'gradlew.bat') @gradleArgs
    if ($LASTEXITCODE -ne 0) { throw "Gradle failed (exit $LASTEXITCODE)" }
} finally { Pop-Location }

# 2. Every module present, and the mapper's AAR has the native libraries for both ABIs.
$group = Join-Path $repo 'in\gauthama\galvanizer'
foreach ($m in 'galvanizer-core', 'galvanizer-bar', 'galvanizer-mapper-slm', 'galvanizer-android') {
    if (-not (Test-Path -LiteralPath (Join-Path $group "$m\$version\$m-$version.pom"))) { throw "$m $version was not published" }
}
$aar = Join-Path $group "galvanizer-mapper-slm\$version\galvanizer-mapper-slm-$version.aar"
$zip = [System.IO.Compression.ZipFile]::OpenRead($aar)
try {
    foreach ($abi in $abis) {
        $so = @($zip.Entries | Where-Object { $_.FullName -like "jni/$abi/*.so" } | ForEach-Object { $_.Name })
        if (-not ($so -contains 'libgalvslm.so')) { throw "galvanizer-mapper-slm AAR has no jni/$abi/libgalvslm.so" }
        Write-Host ("  {0}: {1}" -f $abi, ($so -join ', '))
    }
} finally { $zip.Dispose() }

# 3. Zip with forward slashes in the entry names (Compress-Archive in Windows PowerShell 5.1 writes backslashes).
$zipName = "galvanizer-repo-$version.zip"
$zipPath = Join-Path $release $zipName
$out = [System.IO.Compression.ZipFile]::Open($zipPath, [System.IO.Compression.ZipArchiveMode]::Create)
try {
    $base = (Resolve-Path -LiteralPath $release).Path.TrimEnd('\') + '\'
    Get-ChildItem -LiteralPath $repo -Recurse -File | Sort-Object FullName | ForEach-Object {
        $entry = $_.FullName.Substring($base.Length).Replace('\', '/')
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($out, $_.FullName, $entry, [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
    }
} finally { $out.Dispose() }

# 4. Model, its checksum file and the licence.
$modelDest = Join-Path $release $model.Name
Copy-Item -LiteralPath $model.FullName -Destination $modelDest
$modelHash = Get-Sha256 $modelDest
Set-Content -LiteralPath "$modelDest.sha256" -Value "$modelHash  $($model.Name)" -Encoding ascii
$licence = Join-Path $release 'LICENSE-MODEL.txt'
if ($ModelLicensePath) {
    Copy-Item -LiteralPath $ModelLicensePath -Destination $licence -Force
} elseif (-not (Test-Path -LiteralPath $licence)) {
    Set-Content -LiteralPath $licence -Encoding ascii -Value @(
        "Licence for $($model.Name)",
        '',
        'TODO: fill in before publishing the Release.',
        '- The base model, its licence and where it comes from.',
        '- The fine-tuning (data and changes), and the licence of the fine-tuned weights.',
        '- Any notice the base model licence requires to travel with the file.'
    )
}

# 5. Sample APK.
$apkName = $null
if ($SampleApk) {
    $apkName = "galvanizer-sample-$version-debug.apk"
    Copy-Item -LiteralPath (Join-Path $root 'galvanizer-sample\build\outputs\apk\debug\galvanizer-sample-debug.apk') -Destination (Join-Path $release $apkName)
}

# 6. SHA256SUMS.txt (sha256sum format, so `sha256sum -c SHA256SUMS.txt` works).
$summed = @($zipName, $model.Name) + @($apkName | Where-Object { $_ })
$lines = $summed | ForEach-Object { '{0}  {1}' -f (Get-Sha256 (Join-Path $release $_)), $_ }
Set-Content -LiteralPath (Join-Path $release 'SHA256SUMS.txt') -Value $lines -Encoding ascii

$attach = $summed + @("$($model.Name).sha256", 'LICENSE-MODEL.txt', 'SHA256SUMS.txt')
Write-Host ''
Write-Host "Attach to the GitHub Release (from $release):"
foreach ($f in $attach) {
    $len = (Get-Item -LiteralPath (Join-Path $release $f)).Length
    Write-Host ('  {0,-48} {1,12} bytes' -f $f, $len)
}
if (-not $ModelLicensePath) { Write-Host 'LICENSE-MODEL.txt: fill it in before publishing (it is kept between runs).' }
