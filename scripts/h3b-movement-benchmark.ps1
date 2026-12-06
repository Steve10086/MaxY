[CmdletBinding()]
param(
    [string]$WorldName = 'maxy-h3b-move',
    [string]$SourceSave = 'maxy-autotest',
    [string]$Dimension = 'maxy:maxy_tall',
    [string]$Teleport = '331.339,4.602,-179.081',
    [int]$TimeoutSeconds = 1800,
    [int]$CompleteExitTimeoutSeconds = 120,
    [int]$ServerTickWindow = 100,
    [switch]$ServerTickPercentiles,
    [switch]$ForceVanilla,
    [switch]$ResetWorld
)

$ErrorActionPreference = 'Stop'

$RepoRoot = Split-Path -Parent $PSScriptRoot
$Gradle = Join-Path $RepoRoot 'gradlew.bat'
$RunRoot = Join-Path $RepoRoot 'run'
$SaveRoot = Join-Path $RunRoot 'saves'
$SourcePath = Join-Path $SaveRoot $SourceSave
$TestSave = Join-Path $SaveRoot $WorldName
$LogDir = Join-Path $RunRoot 'logs'
$ConsoleLog = Join-Path $LogDir 'h3b-movement-console.log'
$ErrorLog = Join-Path $LogDir 'h3b-movement-stderr.log'
$SummaryLog = Join-Path $LogDir 'h3b-movement-summary.txt'
$CsvLog = Join-Path $LogDir 'h3b-movement-ticks.csv'
$OptionsFile = Join-Path $RunRoot 'options.txt'
$OptionsBackup = Join-Path $LogDir 'h3b-options-backup.txt'

function Read-SharedText {
    param([string]$Path)

    if (-not (Test-Path -LiteralPath $Path)) {
        return ''
    }

    $stream = $null
    $reader = $null
    try {
        $stream = [System.IO.File]::Open(
            $Path,
            [System.IO.FileMode]::Open,
            [System.IO.FileAccess]::Read,
            [System.IO.FileShare]::ReadWrite)
        $reader = New-Object System.IO.StreamReader($stream)
        return $reader.ReadToEnd()
    } catch {
        return ''
    } finally {
        if ($null -ne $reader) {
            $reader.Dispose()
        } elseif ($null -ne $stream) {
            $stream.Dispose()
        }
    }
}

function Stop-ProcessTree {
    param([System.Diagnostics.Process]$Process)

    if ($null -eq $Process -or $Process.HasExited) {
        return $false
    }

    & taskkill.exe /PID $Process.Id /T /F 2>&1 | Out-Null
    [void]$Process.WaitForExit(10000)
    return $true
}

if ($WorldName -notmatch '^[A-Za-z0-9._-]+$') {
    throw "WorldName must match [A-Za-z0-9._-]+: $WorldName"
}

if (-not (Test-Path -LiteralPath $Gradle)) {
    throw "gradlew.bat not found at $Gradle"
}

if (-not (Test-Path -LiteralPath $SourcePath)) {
    throw "Source save not found at $SourcePath"
}

New-Item -ItemType Directory -Force -Path $SaveRoot | Out-Null
New-Item -ItemType Directory -Force -Path $LogDir | Out-Null

# The options as they are now, not an old copy: the restore at the end must give the player's own video settings back.
Copy-Item -LiteralPath $OptionsFile -Destination $OptionsBackup -Force

if ($ResetWorld -and (Test-Path -LiteralPath $TestSave)) {
    Write-Host "> removing existing test world $TestSave" -ForegroundColor Yellow
    Remove-Item -LiteralPath $TestSave -Recurse -Force
}

if (-not (Test-Path -LiteralPath $TestSave)) {
    Write-Host "> copying $SourcePath to $TestSave" -ForegroundColor Cyan
    Copy-Item -LiteralPath $SourcePath -Destination $TestSave -Recurse -Force
} else {
    Write-Host "> using existing test world $TestSave" -ForegroundColor Cyan
}

Remove-Item -LiteralPath $ConsoleLog, $ErrorLog, $SummaryLog, $CsvLog -Force -ErrorAction SilentlyContinue

$command = "$Gradle runClient --console=plain -PmaxyQuickPlayWorld=$WorldName"
$command = "$command -PmaxyMovementBenchmark=true"
$command = "$command -PmaxyBenchmarkCsv=logs/h3b-movement-ticks.csv"
if ($ForceVanilla) {
    $command = "$command -PmaxyForceVanilla=true"
}
if ($ServerTickPercentiles) {
    $command = "$command -PmaxyBenchmarkPeriodic=true -PmaxyBenchmarkWindow=$ServerTickWindow"
}
if (-not [string]::IsNullOrWhiteSpace($Teleport)) {
    $command = "$command -PmaxyAutotestTeleport=$Teleport"
}
if (-not [string]::IsNullOrWhiteSpace($Dimension)) {
    $command = "$command -PmaxyAutotestTeleportDimension=$Dimension"
}
Write-Host "> starting $command" -ForegroundColor Cyan
$process = Start-Process -FilePath $env:ComSpec `
    -ArgumentList '/c', $command `
    -WorkingDirectory $RepoRoot `
    -RedirectStandardOutput $ConsoleLog `
    -RedirectStandardError $ErrorLog `
    -PassThru `
    -WindowStyle Hidden

$deadline = (Get-Date).AddSeconds($TimeoutSeconds)
$complete = $false
$timedOut = $false
$killedForTimeout = $false
$killedAfterComplete = $false
$text = ''

try {
    while ((Get-Date) -lt $deadline) {
        Start-Sleep -Seconds 2
        $text = Read-SharedText -Path $ConsoleLog
        if ($text -match '\[MaxYMovementBenchmark\] COMPLETE') {
            $complete = $true
            break
        }
        if ($process.HasExited) {
            break
        }
    }

    if (-not $complete -and (Get-Date) -ge $deadline) {
        $timedOut = $true
    }

    if ($complete) {
        $exitDeadline = (Get-Date).AddSeconds($CompleteExitTimeoutSeconds)
        while (-not $process.HasExited -and (Get-Date) -lt $exitDeadline) {
            Start-Sleep -Seconds 1
        }
        if (-not $process.HasExited) {
            $killedAfterComplete = Stop-ProcessTree -Process $process
        }
    }
} finally {
    if (-not $process.HasExited) {
        $killedForTimeout = Stop-ProcessTree -Process $process
    }
    if (Test-Path -LiteralPath $OptionsBackup) {
        Copy-Item -LiteralPath $OptionsBackup -Destination $OptionsFile -Force
    }
}

$text = Read-SharedText -Path $ConsoleLog
$errText = Read-SharedText -Path $ErrorLog
if (-not [string]::IsNullOrWhiteSpace($errText)) {
    Add-Content -LiteralPath $ConsoleLog -Value ([Environment]::NewLine + '----- stderr -----' + [Environment]::NewLine + $errText)
    $text += [Environment]::NewLine + $errText
}

$patterns = @(
    '\[MaxYMovementBenchmark\] (WORLD_READY|SCENARIO_START|PLAYER_PREPARE|SETTLE_FLUSH|SETTLE_DONE|SETTLE_TIMEOUT|PLAN_ARM|PLAN_DRAIN_START|PLAN_DRAIN_DONE|WINDOW_START|WINDOW |WINDOW_OPS|WINDOW_STATE|WINDOW_WORST|PLAN_DONE|RESTORE|COMPLETE)',
    '\[MaxYBenchmark\] serverTick',
    '\[MaxYBenchmark\] fullTick',
    '\[MaxYBenchmark\] sectionQueues',
    "Can't keep up",
    'Running .*ms behind'
)
$summary = New-Object System.Collections.Generic.List[string]
$summary.Add("H3b movement benchmark generated $(Get-Date -Format o)")
$summary.Add("complete=$complete timedOut=$timedOut killedAfterComplete=$killedAfterComplete")
foreach ($pattern in $patterns) {
    foreach ($match in [regex]::Matches($text, "(?m)^.*$pattern.*$")) {
        $summary.Add($match.Value)
    }
}
$summary | Set-Content -LiteralPath $SummaryLog -Encoding UTF8

Write-Host "complete=$complete timedOut=$timedOut killedAfterComplete=$killedAfterComplete"
Write-Host "console=$ConsoleLog"
Write-Host "summary=$SummaryLog"
Write-Host "csv=$CsvLog"
if (-not $complete) {
    exit 2
}
