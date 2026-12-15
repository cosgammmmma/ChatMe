#requires -Version 5.1
<#
.SYNOPSIS
    Force-stops and launches only an isolated ChatMe test package.
#>
param(
    [Parameter(Mandatory)][string] $Serial,
    [Parameter(Mandatory)][ValidateSet('app.chatme.coredev','app.chatme.coredev.perf')][string] $Package,
    [Parameter(Mandatory)][string] $OutFile,
    [string] $Baseline,
    [string] $Scenario = 'empty',
    [ValidateRange(5, 101)][int] $Runs = 11,
    [ValidateRange(1, 60)][int] $SettleSeconds = 3
)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Invoke-ChatAdb {
    $response = & adb -s $Serial shell @args 2>&1
    if ($LASTEXITCODE -ne 0) { throw "adb $args failed ($LASTEXITCODE): $response" }
    return ($response -join "`n").Trim()
}

function Read-ChatMetric([string] $Response, [string] $Pattern) {
    if ($Response -notmatch $Pattern) { throw "Missing Android metric matching $Pattern" }
    return $Matches[1]
}

function Get-ChatMedian([double[]] $Values) {
    $sorted = $Values | Sort-Object
    $index = $Values.Count -shr 1
    if ($Values.Count % 2) { return $sorted[$index] }
    return ($sorted[$index] + $sorted[$index - 1]) / 2
}

if (Test-Path -LiteralPath $OutFile) { throw "Output already exists: $OutFile" }
$version = Read-ChatMetric (Invoke-ChatAdb dumpsys package $Package) 'versionName=(\S+)'
$conditions = [ordered]@{
    package = $Package
    device = Invoke-ChatAdb getprop ro.build.fingerprint
    scenario = $Scenario
    runs = $Runs
    settleSeconds = $SettleSeconds
}
if (-not $conditions.device) { throw 'Device fingerprint unavailable' }
if ($Baseline) {
    $previous = Get-Content -LiteralPath $Baseline -Raw | ConvertFrom-Json
    foreach ($key in $conditions.Keys) {
        if ($previous.conditions.$key -cne $conditions[$key]) { throw "Baseline mismatch: $key" }
    }
    $reference = [double] $previous.medianStartupMs
    if ($reference -le 0) { throw 'Baseline median must be positive' }
}

# -S force-stops the package. Discard the first launch (migration, first-run work).
$samples = for ($i = 0; $i -le $Runs; $i++) {
    $launch = Invoke-ChatAdb am start -S -W -n "$Package/app.chatme.MainActivity"
    if ($launch -notmatch '(?m)^Status:\s*ok\s*$' -or
        ($launch -match 'LaunchState:\s*(\S+)' -and $Matches[1] -ne 'COLD')) {
        throw "Expected a successful cold start: $launch"
    }
    $elapsed = [int] (Read-ChatMetric $launch '(?m)^TotalTime:\s*(\d+)')
    if ($elapsed -le 0) { throw "Invalid launch time: $launch" }
    Start-Sleep -Seconds $SettleSeconds
    if ((Invoke-ChatAdb dumpsys window) -notmatch ('(?m)mCurrentFocus=.*\s' + [regex]::Escape($Package) + '/')) {
        throw "ChatMe does not have focus; dismiss system dialogs before measuring."
    }
    if ($i -eq 0) { continue }
    $memory = Invoke-ChatAdb dumpsys meminfo $Package
    $graphics = Invoke-ChatAdb dumpsys gfxinfo $Package
    $pss = [int] (Read-ChatMetric $memory '(?m)^\s*TOTAL(?:\s+PSS:)?\s+(\d+)')
    $frames = [int] (Read-ChatMetric $graphics 'Total frames rendered:\s*(\d+)')
    $jank = [int] (Read-ChatMetric $graphics 'Janky frames:\s*(\d+)')
    if ($pss -le 0 -or $frames -le 0 -or $jank -gt $frames) {
        throw "Invalid memory or frame counters at run $i"
    }
    [pscustomobject]@{
        startupMs = $elapsed
        pssKiB = $pss
        frames = $frames
        jankyFrames = $jank
        jankPercent = [math]::Round(100 * $jank / $frames, 3)
    }
}

$report = [ordered]@{
    version = $version
    measuredAt = [DateTimeOffset]::Now.ToString('o')
    conditions = $conditions
    medianStartupMs = Get-ChatMedian $samples.startupMs
    medianPssKiB = Get-ChatMedian $samples.pssKiB
    medianJankPercent = Get-ChatMedian $samples.jankPercent
    samples = $samples
}
if ($Baseline) {
    $report.baselineVersion = $previous.version
    $report.baselineMs = $reference
    $report.changePercent = [math]::Round(100 * ($report.medianStartupMs - $reference) / $reference, 3)
    $report.withinTenPercent = (10 * $report.medianStartupMs -le 11 * $reference)
}
$report | ConvertTo-Json -Depth 4 | Out-File -LiteralPath $OutFile -NoClobber -Encoding utf8
[pscustomobject] $report | Select-Object -Property * -ExcludeProperty samples
if ($Baseline -and -not $report.withinTenPercent) { throw "Cold launch regression exceeds 10%. See $OutFile" }
