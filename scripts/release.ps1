<#
.SYNOPSIS
    Local helper to verify a clean MaxY release jar and create/push a version tag
    to trigger the GitHub Actions Build & Release workflow.

.EXAMPLE
    .\scripts\release.ps1 1.0.0
    .\scripts\release.ps1 1.0.0 -Push
#>
param(
    [Parameter(Mandatory = $true)]
    [string]$Version,
    [switch]$Push,
    [switch]$UpdateGradleProperties
)

$ErrorActionPreference = 'Stop'
$Version = $Version.TrimStart('v')
$Tag = "v$Version"
$Root = Resolve-Path (Join-Path $PSScriptRoot '..')
Set-Location $Root

if ($UpdateGradleProperties) {
    $gp = Join-Path $Root 'gradle.properties'
    $content = Get-Content $gp -Raw
    $updated = [regex]::Replace($content, '(?m)^mod_version=.*$', "mod_version=$Version")
    Set-Content -Path $gp -Value $updated -NoNewline
    Write-Host "Updated gradle.properties -> mod_version=$Version"
}

Write-Host "Building & verifying MaxY $Version release jar..."
& .\gradlew.bat test jar "-Pmod_version=$Version" --console=plain
if ($LASTEXITCODE -ne 0) { throw "Gradle build failed with exit code $LASTEXITCODE" }

$jarPath = Join-Path $Root "build\libs\maxy-$Version.jar"
if (-not (Test-Path $jarPath)) { throw "Expected jar not found: $jarPath" }

$forbidden = 'com/maxy/gametest/|com/maxy/selftest/|CameraPath|CameraRecorder|PlayDemoRecorder|MaxYClientAutoTest|MaxYCommandRunner|MaxYMovementBenchmark|CreateWorldProbe|ClientSparseCommand|MaxYClientLightCommand|gameteststructures/'
$entries = & jar tf $jarPath
$leaked = $entries | Where-Object { $_ -match $forbidden }
if ($leaked) {
    Write-Error ("Dev/test files leaked into release jar:`n" + ($leaked -join "`n"))
    exit 1
}

$hash = (Get-FileHash -Algorithm SHA256 $jarPath).Hash.ToLower()
Write-Host "Verified clean release jar: $jarPath"
Write-Host "SHA256: $hash"

if ($Push) {
    git tag -a $Tag -m "MaxY $Version"
    git push origin $Tag
    Write-Host "Pushed tag $Tag -> GitHub Actions will build and publish the release."
} else {
    Write-Host ""
    Write-Host "Next steps to publish via GitHub Actions:"
    Write-Host "  git tag -a $Tag -m `"MaxY $Version`""
    Write-Host "  git push origin $Tag"
}
