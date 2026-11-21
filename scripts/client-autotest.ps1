[CmdletBinding()]
param(
    [string]$WorldName = 'maxy-autotest',
    [string]$SourceWorld = 'maxy-entity-repro',
    [int]$TimeoutSeconds = 900,
    [int]$CompleteExitTimeoutSeconds = 180,
    [string]$LightTargets = '',
    [string]$LightPlace = '',
    [string]$Teleport = '',
    [string]$TeleportDimension = '',
    [switch]$LightOnly,
    [switch]$ResetWorld
)

$ErrorActionPreference = 'Stop'

$RepoRoot = Split-Path -Parent $PSScriptRoot
$Gradle = Join-Path $RepoRoot 'gradlew.bat'
$RunRoot = Join-Path $RepoRoot 'run'
$SaveRoot = Join-Path $RunRoot 'saves'
$SourcePath = Join-Path $RunRoot $SourceWorld
$TestSave = Join-Path $SaveRoot $WorldName
$LogDir = Join-Path $RunRoot 'logs'
$ClientLog = Join-Path $LogDir 'client-autotest.log'
$ClientErr = Join-Path $LogDir 'client-autotest-stderr.log'
$SourceLevelDat = Join-Path $SourcePath 'level.dat'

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

if ($SourceWorld -notmatch '^[A-Za-z0-9._-]+$') {
    throw "SourceWorld must match [A-Za-z0-9._-]+: $SourceWorld"
}

if (-not (Test-Path -LiteralPath $Gradle)) {
    throw "gradlew.bat not found at $Gradle"
}

if (-not (Test-Path -LiteralPath $SourcePath)) {
    throw "Source world not found at $SourcePath"
}

New-Item -ItemType Directory -Force -Path $SaveRoot | Out-Null
New-Item -ItemType Directory -Force -Path $LogDir | Out-Null

$sourceBefore = $null
if (Test-Path -LiteralPath $SourceLevelDat) {
    $sourceBefore = Get-Item -LiteralPath $SourceLevelDat
}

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

Remove-Item -LiteralPath $ClientLog, $ClientErr -Force -ErrorAction SilentlyContinue

# Full path: cmd does not search the working directory when NoDefaultCurrentDirectoryInExePath is set.
$command = "$Gradle runClient --console=plain -PmaxyQuickPlayWorld=$WorldName"
if (-not [string]::IsNullOrWhiteSpace($LightTargets)) {
    $command = "$command -PmaxyAutotestLightTargets=$LightTargets"
}
if (-not [string]::IsNullOrWhiteSpace($LightPlace)) {
    $command = "$command -PmaxyAutotestLightPlace=$LightPlace"
}
if (-not [string]::IsNullOrWhiteSpace($Teleport)) {
    $command = "$command -PmaxyAutotestTeleport=$Teleport"
}
if (-not [string]::IsNullOrWhiteSpace($TeleportDimension)) {
    $command = "$command -PmaxyAutotestTeleportDimension=$TeleportDimension"
}
if ($LightOnly) {
    $command = "$command -PmaxyAutotestLightOnly=true"
}
Write-Host "> starting $command" -ForegroundColor Cyan
$process = Start-Process -FilePath $env:ComSpec `
    -ArgumentList '/c', $command `
    -WorkingDirectory $RepoRoot `
    -RedirectStandardOutput $ClientLog `
    -RedirectStandardError $ClientErr `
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
        Start-Sleep -Seconds 1
        $text = Read-SharedText -Path $ClientLog
        if ($text -match '\[MaxYAutoTest\] COMPLETE') {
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
}

$text = Read-SharedText -Path $ClientLog
$errText = Read-SharedText -Path $ClientErr
if (-not [string]::IsNullOrWhiteSpace($errText)) {
    Add-Content -LiteralPath $ClientLog -Value ([Environment]::NewLine + '----- stderr -----' + [Environment]::NewLine + $errText)
    $text += [Environment]::NewLine + $errText
}

$clientLines = @([regex]::Matches($text, '(?m)^.*\[MaxYAutoTest\] CLIENT .*$') | ForEach-Object { $_.Value })
$serverLines = @([regex]::Matches($text, '(?m)^.*\[MaxYAutoTest\] SERVER .*$') | ForEach-Object { $_.Value })
$edgeLines = @([regex]::Matches($text, '(?m)^.*\[MaxYAutoTest\] EDGE(?:[ _]).*$') | ForEach-Object { $_.Value })
$churnLines = @([regex]::Matches($text, '(?m)^.*\[MaxYAutoTest\] CHURN .*$') | ForEach-Object { $_.Value })
$moveLines = @([regex]::Matches($text, '(?m)^.*\[MaxYAutoTest\] (ACTIVE|MOVE|STATE|SANITY) .*$') | ForEach-Object { $_.Value })
$failureLines = @([regex]::Matches($text, '(?m)^.*\[MaxYAutoTest\] FAILURE .*$') | ForEach-Object { $_.Value })
$warningLines = @([regex]::Matches($text, '(?m)^.*\[MaxYAutoTest\] WARNING .*$') | ForEach-Object { $_.Value })
$resultLines = @([regex]::Matches($text, '(?m)^.*\[MaxYAutoTest\] RESULT .*$') | ForEach-Object { $_.Value })
$resultLine = if ($resultLines.Count -gt 0) { $resultLines[$resultLines.Count - 1] } else { '' }
$lightCheckLines = @([regex]::Matches($text, '(?m)^.*\[MaxYAutoTest\] LIGHT_CHECK .*$') | ForEach-Object { $_.Value })
$lightCompareLines = @([regex]::Matches($text, '(?m)^.*\[MaxYClientLight\] compare light .*$') | ForEach-Object { $_.Value })
$lightSkyMismatchLines = @($lightCompareLines | Where-Object {
    $_ -match 'skyBrightness client=\S+ server=\S+ match=false' -or
    $_ -match 'rawBrightness client=\S+ server=\S+ match=false'
})
$lightStructureLines = @([regex]::Matches($text, '(?m)^.*\[MaxYClientLight\] compare structure .*$') | ForEach-Object { $_.Value })
$lightMissingClientChunkLines = @($lightStructureLines | Where-Object { $_ -match 'chunk client=false server=true' })

$exitCode = -1
$process.Refresh()
if ($process.HasExited) {
    try {
        $exitCode = [int]$process.ExitCode
    } catch {
        $exitCode = -1
    }
}

$sourceAfter = $null
if (Test-Path -LiteralPath $SourceLevelDat) {
    $sourceAfter = Get-Item -LiteralPath $SourceLevelDat
}
$sourceUnchanged = $false
if ($null -ne $sourceBefore -and $null -ne $sourceAfter) {
    $sourceUnchanged = $sourceBefore.Length -eq $sourceAfter.Length -and
        $sourceBefore.LastWriteTimeUtc -eq $sourceAfter.LastWriteTimeUtc
}

$resultStatus = ''
if ($resultLine -match 'status=([^\s]+)') {
    $resultStatus = $matches[1]
}

$reasons = New-Object System.Collections.Generic.List[string]
if ($timedOut) {
    $reasons.Add("timeout after ${TimeoutSeconds}s without [MaxYAutoTest] COMPLETE")
} elseif (-not $complete) {
    $reasons.Add('client exited without [MaxYAutoTest] COMPLETE')
}
if ($complete -and $resultStatus -eq 'FAIL') {
    $reasons.Add('harness RESULT status is FAIL')
}
if ($complete -and [string]::IsNullOrWhiteSpace($resultLine)) {
    $reasons.Add('COMPLETE was logged without a RESULT line')
}
foreach ($line in $failureLines) {
    if ($line -match '\[MaxYAutoTest\] FAILURE (.+)$') {
        $reasons.Add($matches[1])
    }
}
$edgeFatalLines = @($edgeLines | Where-Object { $_ -match 'failure=true' })
if ($complete -and $edgeFatalLines.Count -gt 0 -and $resultStatus -ne 'FAIL') {
    $reasons.Add("EDGE reported $($edgeFatalLines.Count) fatal FLICKER position(s) without RESULT FAIL")
}
if (-not [string]::IsNullOrWhiteSpace($LightTargets)) {
    if ($lightCompareLines.Count -eq 0) {
        $reasons.Add('light targets requested but no [MaxYClientLight] comparison line was logged')
    }
    if ($lightSkyMismatchLines.Count -gt 0) {
        $reasons.Add("client/server sky light mismatch in $($lightSkyMismatchLines.Count) comparison line(s)")
    }
    if ($lightMissingClientChunkLines.Count -gt 0) {
        $reasons.Add("light check target chunk was not loaded on the client in $($lightMissingClientChunkLines.Count) comparison line(s)")
    }
}
if (-not $complete) {
    $errorPattern = 'Encountered an unexpected exception|Exception in thread|crash report|Failed to load|Failed to start|Could not execute entrypoint'
    if ($text -match $errorPattern) {
        $reasons.Add('client log contains a startup or runtime error')
    }
}

$verdict = 'PASS'
if ($reasons.Count -gt 0) {
    $verdict = 'FAIL'
} elseif ($resultStatus -eq 'PASS_WITH_WARNINGS' -or $warningLines.Count -gt 0) {
    $verdict = 'PASS_WITH_WARNINGS'
}

Write-Host ''
Write-Host 'MaxY client freecam autotest' -ForegroundColor Cyan
Write-Host "script: $PSCommandPath"
Write-Host "log: $ClientLog"
Write-Host "testWorld: $TestSave"
Write-Host "sourceWorld: $SourcePath"
if (-not [string]::IsNullOrWhiteSpace($LightTargets)) {
    Write-Host "lightTargets: $LightTargets"
}
if (-not [string]::IsNullOrWhiteSpace($Teleport)) {
    Write-Host "teleport: $Teleport"
}
if (-not [string]::IsNullOrWhiteSpace($TeleportDimension)) {
    Write-Host "teleportDimension: $TeleportDimension"
}
if ($LightOnly) {
    Write-Host "lightOnly: true"
}
Write-Host "complete: $complete"
Write-Host "result: $resultStatus"
Write-Host "clientExitCode: $exitCode"
Write-Host "timedOut: $timedOut"
Write-Host "killedForTimeout: $killedForTimeout"
Write-Host "killedAfterComplete: $killedAfterComplete"
Write-Host "sourceLevelDatUnchanged: $sourceUnchanged"
Write-Host "verdict: $verdict"

if ($clientLines.Count -gt 0) {
    Write-Host ''
    Write-Host 'Client samples:' -ForegroundColor Cyan
    foreach ($line in $clientLines) {
        Write-Host $line
    }
}

if ($serverLines.Count -gt 0) {
    Write-Host ''
    Write-Host 'Server samples:' -ForegroundColor Cyan
    foreach ($line in $serverLines) {
        Write-Host $line
    }
}

if ($edgeLines.Count -gt 0) {
    Write-Host ''
    Write-Host 'Edge scan:' -ForegroundColor Cyan
    foreach ($line in $edgeLines) {
        Write-Host $line
    }
}

if ($churnLines.Count -gt 0) {
    Write-Host ''
    Write-Host 'Continuous scan:' -ForegroundColor Cyan
    foreach ($line in $churnLines) {
        Write-Host $line
    }
}

if ($moveLines.Count -gt 0) {
    Write-Host ''
    Write-Host 'Freecam actions:' -ForegroundColor Cyan
    foreach ($line in $moveLines) {
        Write-Host $line
    }
}

if ($lightCheckLines.Count -gt 0 -or $lightCompareLines.Count -gt 0) {
    Write-Host ''
    Write-Host 'Light checks:' -ForegroundColor Cyan
    foreach ($line in $lightCheckLines) {
        Write-Host $line
    }
    foreach ($line in $lightCompareLines) {
        if ($lightSkyMismatchLines -contains $line) {
            Write-Host $line -ForegroundColor Red
        } else {
            Write-Host $line
        }
    }
    foreach ($line in $lightStructureLines) {
        if ($lightMissingClientChunkLines -contains $line) {
            Write-Host $line -ForegroundColor Red
        } else {
            Write-Host $line
        }
    }
}

if (-not [string]::IsNullOrWhiteSpace($resultLine)) {
    Write-Host ''
    Write-Host 'Result summary:' -ForegroundColor Cyan
    Write-Host $resultLine
}

if ($warningLines.Count -gt 0) {
    Write-Host ''
    Write-Host 'Warnings:' -ForegroundColor Yellow
    foreach ($line in $warningLines) {
        Write-Host $line -ForegroundColor Yellow
    }
}

if ($reasons.Count -gt 0) {
    Write-Host ''
    Write-Host 'Failure reasons:' -ForegroundColor Red
    foreach ($reason in $reasons) {
        Write-Host "- $reason" -ForegroundColor Red
    }
}

if (-not $complete) {
    $tail = ''
    if (Test-Path -LiteralPath $ClientLog) {
        $tail = (Get-Content -LiteralPath $ClientLog -Tail 40 -ErrorAction SilentlyContinue) -join [Environment]::NewLine
    }
    if (-not [string]::IsNullOrWhiteSpace($tail)) {
        Write-Host ''
        Write-Host 'Log tail:' -ForegroundColor DarkYellow
        Write-Host $tail
    }
}

if ($verdict -eq 'PASS' -or $verdict -eq 'PASS_WITH_WARNINGS') {
    exit 0
}

exit 1
