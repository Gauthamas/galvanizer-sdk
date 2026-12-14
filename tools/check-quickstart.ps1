<#
.SYNOPSIS
  Fails if the code in docs/QUICKSTART_FIRST_ACTION.md differs from the sample in samples/quickstart.

.DESCRIPTION
  The sample is the single source of the quick start code. The Kotlin blocks of the quick start, in order, must be:
    1. "// settings.gradle.kts", the marked region of settings.gradle.kts, a blank line, "// app/build.gradle.kts",
       and the marked region of app/build.gradle.kts;
    2. app/src/main/java/com/example/notes/NotesActivity.kt, the whole file;
    3. the marked region of app/src/main/java/com/example/notes/Findings.kt.
  A marked region is the text between the lines "// quickstart:begin" and "// quickstart:end".
  Exit code 0 when they match, 1 when they differ (the first differing line is printed).

.EXAMPLE
  pwsh tools/check-quickstart.ps1
#>
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$sample = Join-Path $root 'samples/quickstart'
$doc = Join-Path $root 'docs/QUICKSTART_FIRST_ACTION.md'

function Read-Text([string]$path) { ([System.IO.File]::ReadAllText($path)) -replace "`r`n", "`n" }

function Get-Region([string]$relative) {
    $text = Read-Text (Join-Path $sample $relative)
    $m = [regex]::Match($text, '(?s)// quickstart:begin\n(.*?)// quickstart:end\n')
    if (-not $m.Success) { throw "no quickstart:begin / quickstart:end region in $relative" }
    $m.Groups[1].Value
}

$expected = @(
    ("// settings.gradle.kts`n" + (Get-Region 'settings.gradle.kts') + "`n// app/build.gradle.kts`n" + (Get-Region 'app/build.gradle.kts')),
    (Read-Text (Join-Path $sample 'app/src/main/java/com/example/notes/NotesActivity.kt')),
    (Get-Region 'app/src/main/java/com/example/notes/Findings.kt')
)
$actual = @([regex]::Matches((Read-Text $doc), '(?s)```kotlin\n(.*?)```') | ForEach-Object { $_.Groups[1].Value })

$failed = $false
if ($actual.Count -ne $expected.Count) {
    Write-Host "FAILED: the quick start has $($actual.Count) Kotlin blocks, the sample gives $($expected.Count)." -ForegroundColor Red
    $failed = $true
}
for ($i = 0; $i -lt [Math]::Min($actual.Count, $expected.Count); $i++) {
    if ($actual[$i] -ceq $expected[$i]) { continue }
    $failed = $true
    $a = $actual[$i] -split "`n"; $e = $expected[$i] -split "`n"
    $n = 0; while ($n -lt [Math]::Min($a.Count, $e.Count) -and $a[$n] -ceq $e[$n]) { $n++ }
    Write-Host "FAILED: Kotlin block $($i + 1) of the quick start differs from the sample at its line $($n + 1):" -ForegroundColor Red
    Write-Host "  quick start: $(if ($n -lt $a.Count) { $a[$n] } else { '(end of block)' })"
    Write-Host "  sample:      $(if ($n -lt $e.Count) { $e[$n] } else { '(end of block)' })"
}
if ($failed) {
    Write-Host 'What to do: change the sample in samples/quickstart, then copy its code into docs/QUICKSTART_FIRST_ACTION.md.'
    exit 1
}
Write-Host "OK: the $($expected.Count) Kotlin blocks of the quick start match samples/quickstart."
