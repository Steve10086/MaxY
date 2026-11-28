[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$Command,
    [Parameter(Mandatory = $true)]
    [string]$SuccessPattern,
    [string]$FailurePattern = '',
    [string]$WorldName = 'maxy-command',
    [string]$SourceWorld = 'maxy-entity-repro',
    [int]$TimeoutSeconds = 240,
    [int]$CompleteExitTimeoutSeconds = 60,
    [switch]$ResetWorld
)

$ErrorActionPreference = 'Stop'

$RepoRoot = Split-Path -Parent $PSScriptRoot
$Gradle = Join-Path $RepoRoot 'gradlew.bat'
$RunRoot = Join-Path $RepoRoot 'run'
$SaveRoot = Join-Path $RunRoot 'saves'
$SourcePath = Join-Path $RunRoot $SourceWorld
if (-not (Test-Path -LiteralPath $SourcePath)) {
    $SourcePath = Join-Path $SaveRoot $SourceWorld
}
$TestSave = Join-Path $SaveRoot $WorldName
$LogDir = Join-Path $RunRoot 'logs'
$LogPath = Join-Path $LogDir ("client-command-" + $WorldName + ".log")
$ErrPath = Join-Path $LogDir ("client-command-" + $WorldName + ".stderr.log")

if (-not (Test-Path -LiteralPath $Gradle)) {
    throw "gradlew.bat not found at $Gradle"
}
if (-not (Test-Path -LiteralPath $SourcePath)) {
    throw "Source world not found at $SourcePath"
}

New-Item -ItemType Directory -Force -Path $SaveRoot | Out-Null
New-Item -ItemType Directory -Force -Path $LogDir | Out-Null

if ($ResetWorld -and (Test-Path -LiteralPath $TestSave)) {
    Write-Host "> removing existing command world $TestSave" -ForegroundColor Yellow
    Remove-Item -LiteralPath $TestSave -Recurse -Force
}
if (-not (Test-Path -LiteralPath $TestSave)) {
    Write-Host "> copying $SourcePath to $TestSave" -ForegroundColor Cyan
    Copy-Item -LiteralPath $SourcePath -Destination $TestSave -Recurse -Force
}

Remove-Item -LiteralPath $LogPath, $ErrPath -Force -ErrorAction SilentlyContinue

$gradleCommand = "gradlew.bat runClient --console=plain " +
    "-PmaxyCommandWorld=`"$WorldName`" " +
    "-PmaxyCommand=`"$Command`" " +
    "-PmaxyCommandSuccess=`"$SuccessPattern`" " +
    "-PmaxyCommandFailure=`"$FailurePattern`" " +
    "-PmaxyCommandTimeoutTicks=2400"

Write-Host "> running command '$Command' in world '$WorldName'" -ForegroundColor Cyan
$process = Start-Process -FilePath $env:ComSpec `
    -ArgumentList '/c', $gradleCommand `
    -WorkingDirectory $RepoRoot `
    -RedirectStandardOutput $LogPath `
    -RedirectStandardError $ErrPath `
    -PassThru `
    -WindowStyle Hidden

$deadline = (Get-Date).AddSeconds($TimeoutSeconds)
$complete = $false
$exitedInTime = $true
$resultLine = ''

try {
    while ((Get-Date) -lt $deadline) {
        Start-Sleep -Seconds 1
        if (Test-Path -LiteralPath $LogPath) {
            $text = [string](Get-Content -LiteralPath $LogPath -Raw -ErrorAction SilentlyContinue)
            $match = [regex]::Match($text, '(?m)^.*\[MaxYCommand\] RESULT .*$')
            if ($match.Success) {
                $complete = $true
                $resultLine = $match.Value.Trim()
                break
            }
        }
        if ($process.HasExited) {
            break
        }
    }

    if ($complete) {
        $exitDeadline = (Get-Date).AddSeconds($CompleteExitTimeoutSeconds)
        while (-not $process.HasExited -and (Get-Date) -lt $exitDeadline) {
            Start-Sleep -Seconds 1
        }
        $exitedInTime = $process.HasExited
    }
} finally {
    if (-not $process.HasExited) {
        & taskkill.exe /PID $process.Id /T /F 2>&1 | Out-Null
        [void]$process.WaitForExit(10000)
    }
}

$text = ''
$text = ''
if (Test-Path -LiteralPath $LogPath) {
    $text = [string](Get-Content -LiteralPath $LogPath -Raw)
}
$match = [regex]::Match($text, '(?m)^.*\[MaxYCommand\] RESULT .*$')
if ($match.Success) {
    $resultLine = $match.Value.Trim()
}

# A result that is printed but a client that does not exit is the save-and-quit hang: a failure, not a pass.
if (-not $exitedInTime) {
    Write-Host "EXIT_TIMEOUT: the client did not exit within $CompleteExitTimeoutSeconds s after the result: $resultLine" -ForegroundColor Red
    exit 3
}

if ([string]::IsNullOrWhiteSpace($resultLine)) {
    Write-Host "COMMAND_RESULT=TIMEOUT" -ForegroundColor Red
    exit 2
}

Write-Host $resultLine
if ($resultLine -match 'status=PASS') {
    exit 0
}
if ($resultLine -match 'status=FAIL') {
    exit 1
}
exit 2
