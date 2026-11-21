<#
.SYNOPSIS
Starts the dev client with one P3-B mod set, in its own game directory.

.DESCRIPTION
Each set gets run/compat/client-<Set>/ with its own mods, saves and logs, so worlds and configs of
different sets never mix and run/ stays untouched. On first use the directory gets run/options.txt,
run/config and the jars already in run/mods (Sodium, Iris); later runs only refresh the set's jars.
Mod jars come from run/compat/jars.

.EXAMPLE
.\scripts\compat-client.ps1 -Set tb
.\scripts\compat-client.ps1 -Set yung -ForceVanilla
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('none', 'tb', 'litho', 'ru', 'yung')]
    [string]$Set,
    # Vanilla whole-chunk generation (MaxY off) in the same directory set, for side-by-side checks.
    [switch]$ForceVanilla
)

$ErrorActionPreference = 'Stop'
$RepoRoot = Split-Path -Parent $PSScriptRoot
$RunRoot = Join-Path $RepoRoot 'run'
$Jars = Join-Path $RunRoot 'compat\jars'
$Sets = @{
    'none'  = @()
    'tb'    = @('TerraBlender-*', 'GlitchCore-*', 'BiomesOPlenty-*')
    'litho' = @('lithostitched-*', 'tectonic-*', 'Terralith_*')
    'ru'    = @('biolith-*', 'lithostitched-*', 'regions-unexplored-*')
    'yung'  = @('YungsApi-*', 'YungsBetterDungeons-*', 'YungsBetterMineshafts-*', 'YungsBetterStrongholds-*')
}

$Name = if ($ForceVanilla) { "client-$Set-vanilla" } else { "client-$Set" }
$GameDir = Join-Path $RunRoot "compat\$Name"
$Mods = Join-Path $GameDir 'mods'

if (-not (Test-Path -LiteralPath $GameDir)) {
    New-Item -ItemType Directory -Force -Path $Mods | Out-Null
    foreach ($item in @('options.txt', 'config')) {
        $source = Join-Path $RunRoot $item
        if (Test-Path -LiteralPath $source) {
            Copy-Item -LiteralPath $source -Destination $GameDir -Recurse
        }
    }
    Get-ChildItem -LiteralPath (Join-Path $RunRoot 'mods') -Filter '*.jar' | Copy-Item -Destination $Mods
}

# The set's jars (replaced each run, so a newer download in run/compat/jars is picked up).
foreach ($pattern in $Sets.Values | ForEach-Object { $_ } | Sort-Object -Unique) {
    Get-ChildItem -LiteralPath $Mods -Filter "$pattern.jar" -ErrorAction SilentlyContinue | Remove-Item
}
foreach ($pattern in $Sets[$Set]) {
    $jar = Get-ChildItem -LiteralPath $Jars -Filter "$pattern.jar" | Select-Object -First 1
    if ($null -eq $jar) {
        throw "No jar matching $pattern.jar in $Jars"
    }
    Copy-Item -LiteralPath $jar.FullName -Destination $Mods
}

Write-Host "MaxY compat client: set '$Set' in $GameDir"
Get-ChildItem -LiteralPath $Mods -Filter '*.jar' | ForEach-Object { Write-Host "  mod: $($_.Name)" }

$arguments = @('runClient', "-PmaxyClientDir=$GameDir")
if ($ForceVanilla) {
    $arguments += '-PmaxyForceVanilla'
}
& (Join-Path $RepoRoot 'gradlew.bat') @arguments
