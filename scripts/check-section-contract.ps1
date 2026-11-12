# H0 section contract scanner.
#
# The scanner is intentionally line-oriented and file-based. It catches the section-level
# column-wide access patterns that the H contract forbids; @VanillaCompat adapters are skipped.
# The baseline may only shrink: a count below the baseline is reported as stale so the
# baseline is lowered in the same change that fixes the violation.

[CmdletBinding()]
param(
    [string]$Root,
    [string]$Baseline,
    [switch]$WriteBaseline,
    [switch]$AllowStale
)

$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrEmpty($Root)) {
    $Root = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
}
if ([string]::IsNullOrEmpty($Baseline)) {
    $Baseline = Join-Path (Split-Path -Parent $MyInvocation.MyCommand.Path) 'section-contract-baseline.txt'
}
$Root = (Resolve-Path -LiteralPath $Root).Path

$patterns = [ordered]@{
    'sections-count'          = '\bgetSectionsCount\s*\('
    'sections-array'          = '\bgetSections\s*\('
    'min-max-loop'            = 'for\s*\([^)]*(getMinSection|getMaxSection|minSection|maxSection)'
    'snapshot-loaded-sections' = '\bsnapshotLoadedSections\b'
    'new-section-array'       = 'new\s+LevelChunkSection\s*\[[^\]]*(sectionsCount|sectionCount|getSectionsCount|getSections)'
    'dense-byte-mask'         = 'new\s+byte\s*\[[^\]]*(sectionsCount|sectionCount)'
    'all-block-entities'      = '\bchunk\.getBlockEntities\s*\(\s*\)'
    'all-scheduled-ticks'     = '(blockTicks|fluidTicks)\.getAll\s*\('
    'propagate-light-sources' = '\bpropagateLightSources\b'
}

$excludedPrefixes = @(
    'src/main/java/com/maxy/gametest/',
    'src/main/java/com/maxy/selftest/',
    'src/main/java/com/maxy/client/',
    'src/main/java/com/maxy/command/',
    'src/main/java/com/maxy/debug/'
)

$sourceRoot = Join-Path $Root 'src/main/java/com/maxy'
if (-not (Test-Path -LiteralPath $sourceRoot)) {
    throw "Source root not found: $sourceRoot"
}

$counts = @{}
$samples = @{}

Get-ChildItem -LiteralPath $sourceRoot -Recurse -File -Filter '*.java' | ForEach-Object {
    $file = $_
    $text = Get-Content -LiteralPath $file.FullName -Raw -Encoding UTF8
    if ($text -match '@VanillaCompat') {
        return
    }

    $relative = $file.FullName.Substring($Root.Length).TrimStart([char[]]@('\', '/')) -replace '\\', '/'
    $excluded = $false
    foreach ($prefix in $excludedPrefixes) {
        if ($relative.StartsWith($prefix)) {
            $excluded = $true
            break
        }
    }
    if ($excluded) {
        return
    }

    $lineNumber = 0
    foreach ($line in ($text -split '\r?\n')) {
        $lineNumber++
        $trimmed = $line.TrimStart()
        if ($trimmed.StartsWith('//') -or $trimmed.StartsWith('*') -or $trimmed.StartsWith('/*')) {
            continue
        }

        foreach ($patternId in $patterns.Keys) {
            if ([regex]::IsMatch($line, $patterns[$patternId])) {
                $key = "$relative|$patternId"
                if (-not $counts.ContainsKey($key)) {
                    $counts[$key] = 0
                    $samples[$key] = "$relative`:$lineNumber"
                }
                $counts[$key]++
            }
        }
    }
}

if ($WriteBaseline) {
    $header = @(
        '# H0 section-contract baseline',
        '# Format: path|pattern|count',
        '# This file may only shrink. Re-run with -WriteBaseline after fixing violations.',
        '# Vanilla compatibility adapters annotated with @VanillaCompat are skipped.'
    )
    $body = $counts.GetEnumerator() |
        Sort-Object -Property Name |
        ForEach-Object { "$($_.Key)|$($_.Value)" }
    Set-Content -LiteralPath $Baseline -Value ($header + $body) -Encoding UTF8
    Write-Host "Wrote section-contract baseline: $Baseline ($($counts.Count) entries)"
    exit 0
}

$expected = @{}
if (Test-Path -LiteralPath $Baseline) {
    foreach ($line in (Get-Content -LiteralPath $Baseline -Encoding UTF8)) {
        $trimmed = $line.Trim()
        if ($trimmed.Length -eq 0 -or $trimmed.StartsWith('#')) {
            continue
        }

        $parts = $trimmed -split '\|', 3
        if ($parts.Count -ne 3) {
            throw "Invalid baseline line: $line"
        }

        $expected["$($parts[0])|$($parts[1])"] = [int]$parts[2]
    }
}

$allKeys = @($counts.Keys + $expected.Keys | Sort-Object -Unique)
$newViolations = New-Object System.Collections.Generic.List[string]
$staleEntries = New-Object System.Collections.Generic.List[string]

foreach ($key in $allKeys) {
    $actual = if ($counts.ContainsKey($key)) { [int]$counts[$key] } else { 0 }
    $limit = if ($expected.ContainsKey($key)) { [int]$expected[$key] } else { 0 }

    if ($actual -gt $limit) {
        $sample = if ($samples.ContainsKey($key)) { " sample=$($samples[$key])" } else { '' }
        $newViolations.Add("$key actual=$actual baseline=$limit$sample")
    } elseif ($actual -lt $limit) {
        $staleEntries.Add("$key actual=$actual baseline=$limit")
    }
}

Write-Host "Section contract: new=$($newViolations.Count) stale=$($staleEntries.Count) tracked=$($counts.Count)"

if ($newViolations.Count -gt 0) {
    Write-Host ''
    Write-Host 'NEW section-contract violations:'
    $newViolations | ForEach-Object { Write-Host "  $_" }
}

if ($staleEntries.Count -gt 0) {
    Write-Host ''
    Write-Host 'Stale baseline entries (fix the baseline in the same change):'
    $staleEntries | ForEach-Object { Write-Host "  $_" }
}

if ($newViolations.Count -gt 0 -or ($staleEntries.Count -gt 0 -and -not $AllowStale)) {
    exit 1
}

exit 0
