<#
.SYNOPSIS
Unified dedicated-server benchmark, CPU/memory profiling, and behavior-verification harness for MaxY 1.1.

.DESCRIPTION
Covers requirements #1-#7:
  - spawn-gen / spawn-load: Static world creation/pregen + in-place settle (fresh & restart)
  - tp-gen / tp-load: Static teleport generation & disk reload (real POST_TELEPORT path)
  - move-x / move-y: Multi-speed non-teleport movement (verifies postTpTickets=0)
  - dh: Pure-server Distant Horizons rough + saved-overlay hash consistency
  - gendigest / ringorder: Generation block-hash & 3-ring design verification
  - height-pair: Height-independence comparison (Deep 8192 vs Deep 1000000)

Universal profiling switches open to EVERY scenario:
  -ProfileJfr   : Records JFR profile around the dedicated server JVM and extracts top CPU hot methods
  -ProfileHeap  : Takes a post-settle GC.heap_info + GC.class_histogram snapshot OUTSIDE timed windows
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('spawn-gen', 'spawn-load', 'tp-gen', 'tp-load', 'move-x', 'move-y', 'dh', 'dh-suite', 'dh-real', 'gendigest', 'ringorder', 'custom')]
    [string]$Scenario,

    [Parameter(Mandatory = $true)]
    [string]$Label,

    [string]$SaveTemplate = 'Deep 8192',
    [string]$Rings = '6,8,14',
    [string]$Speeds = '6_12_24_36',
    [int]$SecondsPerSpeed = 20,
    [int]$TpX = 32000,
    [int]$TpY = 120,
    [int]$TpZ = 32000,
    [string]$CustomCommand = '',
    [string]$DhSelector = 'all',
    [string]$OutDir = '',
    [switch]$ReuseWorld,
    [switch]$ForceVanilla,
    [switch]$WithDh,
    [string]$DhModJar = '..\maxy-dh\neoforge\build\libs\DistantHorizons-neoforge-3.3.3-1.21.1.jar',
    [string]$LevelSeed = '',
    [switch]$ProfileJfr,
    [switch]$ProfileHeap,
    [int]$TimeoutSeconds = 900,
    [string]$JdkBin = 'C:\Program Files\Java\zulu21.32.17-ca-jdk21.0.2-win_x64\bin'
)

$ErrorActionPreference = 'Stop'
$RepoRoot = Split-Path -Parent $PSScriptRoot
$Gradle = Join-Path $RepoRoot 'gradlew.bat'
$ServerDir = Join-Path $RepoRoot "run\bench-$Label"
$BenchOutDir = if ([string]::IsNullOrWhiteSpace($OutDir)) {
    Join-Path $RepoRoot "run\bench-results\$Label"
} elseif ([System.IO.Path]::IsPathRooted($OutDir)) {
    $OutDir
} else {
    Join-Path $RepoRoot $OutDir
}
$LogDir = Join-Path $RepoRoot 'run\logs'
New-Item -ItemType Directory -Force -Path $BenchOutDir, $LogDir | Out-Null

$ringParts = $Rings -split ','
if ($ringParts.Count -ne 3) { throw "Rings must be 'inner,outer,far', got: $Rings" }
$inner = [int]$ringParts[0].Trim()
$outer = [int]$ringParts[1].Trim()
$far   = [int]$ringParts[2].Trim()

$effectiveReuse = $ReuseWorld.IsPresent -or ($Scenario -in @('spawn-load', 'tp-load'))
if (-not $effectiveReuse) {
    if (Test-Path -LiteralPath $ServerDir) {
        Remove-Item -LiteralPath $ServerDir -Recurse -Force
    }
    New-Item -ItemType Directory -Force -Path (Join-Path $ServerDir 'config'), (Join-Path $ServerDir 'world') | Out-Null
    if ($SaveTemplate -ne 'VANILLA') {
        $TemplatePath = Join-Path $RepoRoot "run\saves\$SaveTemplate"
        if (-not (Test-Path -LiteralPath $TemplatePath)) {
            throw "Save template not found: $TemplatePath"
        }
        Copy-Item -Path (Join-Path $TemplatePath '*') -Destination (Join-Path $ServerDir 'world') -Recurse -Force
    }
} else {
    if (-not (Test-Path -LiteralPath (Join-Path $ServerDir 'world'))) {
        throw "ReuseWorld requested but world does not exist at $ServerDir\world"
    }
}

New-Item -ItemType Directory -Force -Path (Join-Path $ServerDir 'config') | Out-Null
$modsDir = Join-Path $ServerDir 'mods'
if ($WithDh -or $Scenario -eq 'dh-real') {
    New-Item -ItemType Directory -Force -Path $modsDir | Out-Null
    $resolvedDhJar = if ([System.IO.Path]::IsPathRooted($DhModJar)) { $DhModJar } else { Join-Path $RepoRoot $DhModJar }
    if (-not (Test-Path -LiteralPath $resolvedDhJar)) {
        throw "Distant Horizons mod jar not found: $resolvedDhJar"
    }
    Copy-Item -LiteralPath $resolvedDhJar -Destination $modsDir -Force
} elseif (Test-Path -LiteralPath $modsDir) {
    Remove-Item -LiteralPath $modsDir -Recurse -Force
}
Get-ChildItem -Path (Join-Path $RepoRoot 'run\config\*.toml') -ErrorAction SilentlyContinue |
    ForEach-Object { Copy-Item -LiteralPath $_.FullName -Destination (Join-Path $ServerDir 'config') -Force }
Set-Content -LiteralPath (Join-Path $ServerDir 'config\maxy-view-rings.properties') -Value "#MaxY view rings in chunks`nfar=$far`nouter=$outer" -Encoding UTF8
Set-Content -LiteralPath (Join-Path $ServerDir 'eula.txt') -Value 'eula=true' -Encoding ASCII

$baseProps = @()
$basePropsFile = Join-Path $RepoRoot 'run\server.properties'
if (Test-Path -LiteralPath $basePropsFile) {
    $baseProps = Get-Content -LiteralPath $basePropsFile |
        Where-Object { $_ -notmatch '^(level-name|view-distance|simulation-distance|level-seed|online-mode|spawn-protection|max-tick-time)=' }
}
$baseProps += @(
    'level-name=world',
    "view-distance=$far",
    "simulation-distance=$inner",
    'online-mode=false',
    'spawn-protection=0',
    'max-tick-time=-1'
)
if (-not [string]::IsNullOrWhiteSpace($LevelSeed)) {
    $baseProps += "level-seed=$LevelSeed"
}
Set-Content -LiteralPath (Join-Path $ServerDir 'server.properties') -Value $baseProps -Encoding ASCII

$cmd = switch ($Scenario) {
    'spawn-gen'  { "maxy bench static ${Label}_static $inner $outer $far" }
    'spawn-load' { "maxy bench static ${Label}_static_reload $inner $outer $far" }
    'tp-gen'     { "maxy bench tp ${Label}_tp_gen $TpX $TpY $TpZ $inner $outer $far" }
    'tp-load'    { "maxy bench tp ${Label}_tp_load $TpX $TpY $TpZ $inner $outer $far" }
    'move-x'     { "maxy bench move ${Label}_move_x $TpX $TpY $TpZ x $Speeds $SecondsPerSpeed $inner $outer $far" }
    'move-y'     { "maxy bench move ${Label}_move_y $TpX $TpY $TpZ -y $Speeds $SecondsPerSpeed $inner $outer $far" }
    'dh'         { "maxy bench dh ${Label}_dh 0 0 6 8" }
    'dh-suite'   { "maxy bench dhsuite ${Label}_dh $DhSelector" }
    'dh-real'    { "maxy bench dhreal ${Label}_dhreal $DhSelector" }
    'gendigest'  { "maxy gendigest 0 0 2 -2 10 up || maxy gendigest 0 0 2 -14 -4 up" }
    'ringorder'  { "maxy ringorder 760000 40 200000 4 0/$inner/$outer/$far" }
    'custom'     { if ([string]::IsNullOrWhiteSpace($CustomCommand)) { throw 'CustomCommand required' }; $CustomCommand }
}

$stamp = Get-Date -Format 'HHmmss'
$ConsoleLog = Join-Path $BenchOutDir "$Scenario-$stamp.log"
$ErrLog = Join-Path $BenchOutDir "$Scenario-$stamp.err.log"
$JfrFile = Join-Path $BenchOutDir "$Scenario-$stamp.jfr"
$HeapFile = Join-Path $BenchOutDir "$Scenario-$stamp-heap.txt"

$gradleArgs = @(
    'runServer', '--console=plain',
    "-PmaxyServerDir=$ServerDir",
    "-PmaxyServerCommand=$cmd",
    "-PmaxyBenchDir=$BenchOutDir",
    "-PmaxyBenchSpawnLabel=${Label}_${Scenario}_prepare",
    '-PmaxyBenchProfileSpawn=true'
)
if ($ForceVanilla) {
    $gradleArgs += '-PmaxyForceVanilla=true'
}
if ($ProfileJfr) {
    $gradleArgs += "-PmaxyJfr=$JfrFile"
}

Write-Host "> [$Scenario] label=$Label save='$SaveTemplate' reuse=$effectiveReuse rings=$Rings cmd='$cmd'" -ForegroundColor Cyan
$argLine = ($gradleArgs | ForEach-Object { if ($_ -match '\s') { "`"$_`"" } else { $_ } }) -join ' '
$Launcher = Join-Path $BenchOutDir "$Scenario-$stamp-launch.cmd"
Set-Content -LiteralPath $Launcher -Value "@echo off`r`ncall `"$Gradle`" $argLine`r`n" -Encoding ASCII
$proc = Start-Process -FilePath $env:ComSpec `
    -ArgumentList '/c', "`"$Launcher`"" `
    -WorkingDirectory $RepoRoot `
    -RedirectStandardOutput $ConsoleLog `
    -RedirectStandardError $ErrLog `
    -PassThru `
    -WindowStyle Hidden

$deadline = (Get-Date).AddSeconds($TimeoutSeconds)
$heapTaken = $false
$gamePid = $null

try {
    while (-not $proc.HasExited -and (Get-Date) -lt $deadline) {
        Start-Sleep -Seconds 2
        if ($ProfileHeap -and -not $heapTaken -and (Test-Path -LiteralPath $ConsoleLog)) {
            $content = Get-Content -LiteralPath $ConsoleLog -Raw -ErrorAction SilentlyContinue
            if ($content -match 'MAXYBENCH_PROFILE_SUMMARY' -and $content -notmatch 'SERVERCMD done') {
                $jps = & (Join-Path $JdkBin 'jps.exe') -l 2>$null | Where-Object { $_ -match 'net\.neoforged\.devlaunch\.Main' } | Select-Object -First 1
                if ($jps) {
                    $gamePid = ($jps -split '\s+')[0]
                    $jcmd = Join-Path $JdkBin 'jcmd.exe'
                    & $jcmd $gamePid GC.heap_info > $HeapFile 2>&1
                    & $jcmd $gamePid GC.class_histogram >> $HeapFile 2>&1
                    $heapTaken = $true
                    Write-Host "  Captured post-phase heap snapshot -> $HeapFile" -ForegroundColor DarkGray
                }
            }
        }
    }
    if (-not $proc.HasExited) {
        Write-Warning "Benchmark timed out after ${TimeoutSeconds}s; terminating process tree."
        & taskkill.exe /PID $proc.Id /T /F 2>&1 | Out-Null
        exit 2
    }
} finally {
    if (-not $proc.HasExited) {
        & taskkill.exe /PID $proc.Id /T /F 2>&1 | Out-Null
    }
}

if ($ProfileJfr -and (Test-Path -LiteralPath $JfrFile)) {
    $jfrTool = Join-Path $JdkBin 'jfr.exe'
    $jfrSummary = Join-Path $BenchOutDir "$Scenario-$stamp-jfr-summary.txt"
    & $jfrTool summary $JfrFile > $jfrSummary 2>&1
    Write-Host "  JFR summary -> $jfrSummary" -ForegroundColor DarkGray
}

Write-Host "=== BENCH SUMMARY ($Scenario / $Label) ===" -ForegroundColor Green
if (Test-Path -LiteralPath $ConsoleLog) {
    Select-String -Path $ConsoleLog -Pattern 'MaxYSpawnPregen|MAXYBENCH|GENDIGEST total|RINGORDER total|RINGAUDIT|Can''t keep up|/ERROR\]' |
        ForEach-Object { Write-Host $_.Line }
}
Write-Host "Artifacts: $BenchOutDir" -ForegroundColor Cyan
exit $proc.ExitCode
