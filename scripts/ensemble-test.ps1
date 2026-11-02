[CmdletBinding()]
param(
    [switch]$SkipBuild,
    [switch]$SkipUnitTests,
    [switch]$SkipGameTests,
    [switch]$SkipServer,
    [switch]$RunClient,
    [int]$ServerTimeoutSeconds = 300,
    [int]$ClientTimeoutSeconds = 1800
)

$ErrorActionPreference = 'Stop'

$RepoRoot = Split-Path -Parent $PSScriptRoot
$Gradle = Join-Path $RepoRoot 'gradlew.bat'
$LogDir = Join-Path $RepoRoot 'run\logs'
$ReportPath = Join-Path $LogDir 'ensemble-test-report.txt'
$LatestLog = Join-Path $LogDir 'latest.log'
$Head = ''
$Dirty = 'unknown'
try {
    $Head = (& git -C $RepoRoot rev-parse --short HEAD 2>$null | Select-Object -First 1)
    $Dirty = if ([string]::IsNullOrWhiteSpace((& git -C $RepoRoot status --porcelain 2>$null))) { 'no' } else { 'yes' }
} catch {
    $Head = ''
}
New-Item -ItemType Directory -Force -Path $LogDir | Out-Null

$script:Results = @()
$script:Failures = 0
$script:Started = Get-Date

function Add-Result {
    param(
        [string]$Layer,
        [string]$Name,
        [string]$Status,
        [string]$Detail = '',
        [string]$Snippet = ''
    )

    $script:Results += [pscustomobject]@{
        Layer   = $Layer
        Name    = $Name
        Status  = $Status
        Detail  = $Detail
        Snippet = $Snippet
    }

    if ($Status -eq 'FAIL') {
        $script:Failures++
    }

    $color = 'Gray'
    if ($Status -eq 'PASS') { $color = 'Green' }
    elseif ($Status -eq 'FAIL') { $color = 'Red' }
    elseif ($Status -eq 'MANUAL') { $color = 'Yellow' }
    elseif ($Status -eq 'SKIP') { $color = 'DarkGray' }

    Write-Host ("[{0}] {1} {2} {3}" -f $Status, $Layer, $Name, $Detail) -ForegroundColor $color
}

function Get-LogTail {
    param([string]$Path, [int]$Lines = 40)

    if (-not (Test-Path -LiteralPath $Path)) {
        return ''
    }

    try {
        return ((Get-Content -LiteralPath $Path -Tail $Lines -ErrorAction Stop) -join [Environment]::NewLine)
    } catch {
        return ''
    }
}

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

function Read-SharedFrom {
    param([string]$Path, [long]$Offset)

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
        if ($stream.Length -lt $Offset) {
            $Offset = 0
        }
        [void]$stream.Seek($Offset, [System.IO.SeekOrigin]::Begin)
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

function Invoke-GradleStep {
    param(
        [string]$Layer,
        [string]$Name,
        [string[]]$Arguments,
        [string]$LogName,
        [string]$PassPattern = '',
        [switch]$NoResult,
        [int]$TailLines = 40
    )

    $logPath = Join-Path $LogDir $LogName
    Write-Host ("> gradlew " + ($Arguments -join ' ')) -ForegroundColor Cyan
    $output = & $Gradle @Arguments '--console=plain' 2>&1 | Tee-Object -FilePath $logPath
    $exit = $LASTEXITCODE
    $text = ($output | Out-String)
    $success = $exit -eq 0
    if ($success -and $PassPattern -ne '' -and $text -notmatch $PassPattern) {
        $success = $false
    }

    if (-not $NoResult) {
        if ($success) {
            Add-Result $Layer $Name 'PASS' 'exit=0'
        } else {
            Add-Result $Layer $Name 'FAIL' "exit=$exit" (Get-LogTail $logPath $TailLines)
        }
    }

    return [pscustomobject]@{
        ExitCode = $exit
        Text     = $text
        LogPath  = $logPath
        Success  = $success
    }
}

function Test-GameTestCount {
    param([string]$Text, [string]$LogPath)

    $expected = @(Get-ChildItem -Path (Join-Path $RepoRoot 'src\main\java\com\maxy\gametest') -Filter '*.java' -ErrorAction SilentlyContinue |
        Select-String -Pattern '@GameTest\(').Count
    $match = [regex]::Match($Text, 'All (\d+) required tests passed')
    if (-not $match.Success -and (Test-Path -LiteralPath $LatestLog)) {
        $latest = Read-SharedText $LatestLog
        $match = [regex]::Match($latest, 'All (\d+) required tests passed')
    }

    if (-not $match.Success) {
        Add-Result 'L1' 'runGameTestServer' 'FAIL' 'did not find "All N required tests passed"' (Get-LogTail $LogPath 60)
        return
    }

    $actual = [int]$match.Groups[1].Value
    if ($actual -lt $expected -or $actual -le 0) {
        Add-Result 'L1' 'runGameTestServer' 'FAIL' "only $actual of $expected required tests passed" (Get-LogTail $LogPath 60)
        return
    }

    Add-Result 'L1' 'runGameTestServer' 'PASS' "$actual/$expected required tests passed"
}

function Invoke-ServerSmoke {
    param([int]$TimeoutSeconds)

    $eulaPath = Join-Path $RepoRoot 'run\eula.txt'
    $eulaAccepted = $false
    if (Test-Path -LiteralPath $eulaPath) {
        try {
            $eulaText = Get-Content -LiteralPath $eulaPath -Raw -ErrorAction Stop
            $eulaAccepted = $eulaText -match '(?im)^\s*eula\s*=\s*true\s*$'
        } catch {
            $eulaAccepted = $false
        }
    }

    if (-not $eulaAccepted) {
        Add-Result 'L2' 'runServer smoke' 'SKIP' 'run/eula.txt is missing or not accepted; set eula=true to enable'
        return
    }

    $serverLog = Join-Path $LogDir 'ensemble-server.log'
    $serverErr = Join-Path $LogDir 'ensemble-server-stderr.log'
    Remove-Item -LiteralPath $serverLog, $serverErr -Force -ErrorAction SilentlyContinue

    $offset = 0L
    if (Test-Path -LiteralPath $LatestLog) {
        $offset = (Get-Item -LiteralPath $LatestLog).Length
    }

    Write-Host "> starting runServer (server log smoke)" -ForegroundColor Cyan
    $process = Start-Process -FilePath $env:ComSpec `
        -ArgumentList '/c', 'gradlew.bat runServer --console=plain' `
        -WorkingDirectory $RepoRoot `
        -RedirectStandardOutput $serverLog `
        -RedirectStandardError $serverErr `
        -PassThru `
        -WindowStyle Hidden

    $marker = $false
    $text = ''
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    try {
        while ((Get-Date) -lt $deadline) {
            Start-Sleep -Milliseconds 1500
            if (Test-Path -LiteralPath $LatestLog) {
                $length = (Get-Item -LiteralPath $LatestLog).Length
                if ($length -lt $offset) {
                    $offset = 0L
                }
            }
            $chunk = Read-SharedFrom -Path $LatestLog -Offset $offset
            if ($chunk.Length -gt 0) {
                $text += $chunk
                $offset += [System.Text.Encoding]::UTF8.GetByteCount($chunk)
            }
            if ($text -match 'MaxY dimension maxy:maxy_tall minBuildHeight=-64 height=1024') {
                $marker = $true
                break
            }
            if ($process.HasExited) {
                break
            }
        }
    } finally {
        if (-not $process.HasExited) {
            & taskkill.exe /PID $process.Id /T /F 2>&1 | Out-Null
            [void]$process.WaitForExit(5000)
        }
        if (-not $process.HasExited) {
            Stop-Process -Id $process.Id -Force -ErrorAction SilentlyContinue
        }
    }

    $errorPattern = 'Failed to load|Failed to start|Encountered an unexpected exception|Exception in server tick loop|crash report'
    $errors = [regex]::IsMatch($text, $errorPattern)
    if ($marker -and -not $errors) {
        Add-Result 'L2' 'runServer smoke' 'PASS' '1024 dimension startup marker found; process tree stopped'
        return
    }

    $snippet = Get-LogTail $LatestLog 60
    if ([string]::IsNullOrWhiteSpace($snippet)) {
        $snippet = Get-LogTail $serverLog 60
    }
    if ($marker) {
        Add-Result 'L2' 'runServer smoke' 'FAIL' 'startup marker found but the server log contains errors' $snippet
    } else {
        Add-Result 'L2' 'runServer smoke' 'FAIL' "startup marker not found within ${TimeoutSeconds}s" $snippet
    }
}

function Write-ManualSteps {
    Write-Host ''
    Write-Host 'Manual client and restart steps (L3/L4):' -ForegroundColor Yellow
    Write-Host '  1. Run: .\gradlew.bat runClient --console=plain'
    Write-Host '  2. Enter a world and run /maxy selftest; wait for "MaxY selftest: N passed, 0 failed".'
    Write-Host '  3. Run /maxy persisttest setup; wait for "setup complete, restart world then run /maxy persisttest check".'
    Write-Host '  4. Quit to title or restart the client, then re-enter the same world.'
    Write-Host '  5. Run /maxy persisttest check; expect "MaxY persisttest: PASS".'
    Write-Host '  6. Run /maxy persisttest clear when the check is done.'
    Write-Host '  Do not use /save-all: it requires permission level 4 and the test player only has level 2.'
    Write-Host '  /maxy save (permission 2) calls saveEverything(true, true, true) if a manual save is needed.'
}

function Write-Report {
    param([string]$Verdict)

    $lines = New-Object System.Collections.Generic.List[string]
    $lines.Add('MaxY ensemble test report')
    $lines.Add('status: generated by scripts/ensemble-test.ps1; do not edit as a status document')
    $lines.Add('scope: current overlay demo; not design-level acceptance')
    $lines.Add('authority: docs/design.md + docs/readme.txt')
    $lines.Add('head: ' + $(if ([string]::IsNullOrWhiteSpace($Head)) { 'unknown' } else { $Head }))
    $lines.Add('dirty: ' + $Dirty)
    $lines.Add('started: ' + $script:Started.ToString('yyyy-MM-dd HH:mm:ss'))
    $lines.Add('finished: ' + (Get-Date).ToString('yyyy-MM-dd HH:mm:ss'))
    $lines.Add('repo: ' + $RepoRoot)
    $lines.Add('verdict: ' + $Verdict)
    $lines.Add('')
    $lines.Add('Automated results:')
    foreach ($result in $script:Results) {
        $line = ("[{0}] {1} {2} {3}" -f $result.Status, $result.Layer, $result.Name, $result.Detail).TrimEnd()
        $lines.Add($line)
        if (-not [string]::IsNullOrWhiteSpace($result.Snippet)) {
            foreach ($snippetLine in ($result.Snippet -split "\r?\n")) {
                $lines.Add('    ' + $snippetLine)
            }
        }
    }

    $lines.Add('')
    $lines.Add('Manual client and restart steps (L3/L4):')
    $lines.Add('  1. .\gradlew.bat runClient --console=plain')
    $lines.Add('  2. /maxy selftest -> "MaxY selftest: N passed, 0 failed"')
    $lines.Add('  3. /maxy persisttest setup -> "setup complete, restart world then run /maxy persisttest check"')
    $lines.Add('  4. Quit to title or restart the client, then re-enter the same world')
    $lines.Add('  5. /maxy persisttest check -> "MaxY persisttest: PASS"')
    $lines.Add('  6. /maxy persisttest clear')
    $lines.Add('  /save-all requires permission level 4 and is not used by these steps.')
    $lines.Add('  /maxy save requires permission level 2 and uses saveEverything(true, true, true).')
    $lines.Add('')
    $lines.Add('Logs: ' + $LogDir)
    [System.IO.File]::WriteAllLines(
        $ReportPath,
        $lines,
        (New-Object System.Text.UTF8Encoding($false)))
}

Write-Host 'MaxY ensemble test' -ForegroundColor Magenta
Write-Host ("repo:   " + $RepoRoot)
Write-Host ("report: " + $ReportPath)

if (-not $SkipBuild) {
    Invoke-GradleStep -Layer 'L0' -Name 'compileJava' -Arguments @('compileJava') -LogName 'ensemble-compile.log' | Out-Null
} else {
    Add-Result 'L0' 'compileJava' 'SKIP' 'requested by parameter'
}

if (-not $SkipUnitTests) {
    $unit = Invoke-GradleStep -Layer 'L0' -Name 'test' -Arguments @('test') -LogName 'ensemble-unit-test.log' -NoResult
    $testCount = 0
    $testFailures = 0
    $resultsDir = Join-Path $RepoRoot 'build\test-results\test'
    if (Test-Path -LiteralPath $resultsDir) {
        foreach ($xmlFile in Get-ChildItem -LiteralPath $resultsDir -Filter '*.xml' -ErrorAction SilentlyContinue) {
            try {
                [xml]$xml = Get-Content -LiteralPath $xmlFile.FullName -Raw
                $suite = $xml.testsuite
                if ($null -ne $suite) {
                    $testCount += [int]$suite.tests
                    $testFailures += [int]$suite.failures + [int]$suite.errors
                }
            } catch {
            }
        }
    }

    if ($unit.ExitCode -eq 0 -and $testFailures -eq 0) {
        Add-Result 'L0' 'test' 'PASS' "$testCount test(s)"
    } else {
        Add-Result 'L0' 'test' 'FAIL' "exit=$($unit.ExitCode) tests=$testCount failures=$testFailures" (Get-LogTail $unit.LogPath 60)
    }
} else {
    Add-Result 'L0' 'test' 'SKIP' 'requested by parameter'
}

if (-not $SkipGameTests) {
    $gameTest = Invoke-GradleStep -Layer 'L1' -Name 'runGameTestServer' -Arguments @('runGameTestServer') -LogName 'ensemble-gametest.log' -NoResult
    if ($gameTest.ExitCode -ne 0) {
        Add-Result 'L1' 'runGameTestServer' 'FAIL' "exit=$($gameTest.ExitCode)" (Get-LogTail $gameTest.LogPath 60)
    } else {
        Test-GameTestCount -Text $gameTest.Text -LogPath $gameTest.LogPath
    }
} else {
    Add-Result 'L1' 'runGameTestServer' 'SKIP' 'requested by parameter'
}

if (-not $SkipBuild) {
    Invoke-GradleStep -Layer 'L0' -Name 'build' -Arguments @('build') -LogName 'ensemble-build.log' | Out-Null
} else {
    Add-Result 'L0' 'build' 'SKIP' 'requested by parameter'
}

if (-not $SkipServer) {
    Invoke-ServerSmoke -TimeoutSeconds $ServerTimeoutSeconds
} else {
    Add-Result 'L2' 'runServer smoke' 'SKIP' 'requested by parameter'
}

if ($RunClient) {
    Write-Host '> starting runClient (no automated keyboard or window input)' -ForegroundColor Cyan
    $clientLog = Join-Path $LogDir 'ensemble-client.log'
    $clientErr = Join-Path $LogDir 'ensemble-client-stderr.log'
    Remove-Item -LiteralPath $clientLog, $clientErr -Force -ErrorAction SilentlyContinue
    $client = Start-Process -FilePath $env:ComSpec `
        -ArgumentList '/c', 'gradlew.bat runClient --console=plain' `
        -WorkingDirectory $RepoRoot `
        -RedirectStandardOutput $clientLog `
        -RedirectStandardError $clientErr `
        -PassThru
    Write-ManualSteps
    Write-Host "Client started. Finish the manual steps, then close the game window." -ForegroundColor Yellow
    $deadline = (Get-Date).AddSeconds($ClientTimeoutSeconds)
    while (-not $client.HasExited -and (Get-Date) -lt $deadline) {
        Start-Sleep -Seconds 2
    }
    if (-not $client.HasExited) {
        & taskkill.exe /PID $client.Id /T /F 2>&1 | Out-Null
        [void]$client.WaitForExit(5000)
    }
    Add-Result 'L3/L4' 'runClient manual session' 'MANUAL' 'client process ended; verify chat results manually' (Get-LogTail $clientLog 40)
} else {
    Add-Result 'L3' 'client selftest' 'MANUAL' 'run .\gradlew.bat runClient and /maxy selftest'
    Add-Result 'L4' 'restart persistence' 'MANUAL' '/maxy persisttest setup -> restart world -> /maxy persisttest check'
    Write-ManualSteps
}

$verdict = 'PASS'
if ($script:Failures -gt 0) {
    $verdict = 'FAIL'
}

Write-Report -Verdict $verdict
Write-Host ''
if ($verdict -eq 'PASS') {
    Write-Host "Result: PASS (manual L3/L4 steps still required unless already verified)" -ForegroundColor Green
} else {
    Write-Host "Result: FAIL ($($script:Failures) failure(s))" -ForegroundColor Red
}
Write-Host ("Report: " + $ReportPath)
if ($script:Failures -gt 0) {
    exit 1
}
exit 0
