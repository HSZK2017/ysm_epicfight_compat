[CmdletBinding()]
param(
    # `test` includes all cases; `testProbes` is a focused diagnostic subset.
    [string]$TaskName = 'test',
    [string]$ResultsDirectory,
    # Fail when more than this fraction of the suite was skipped. A green regression suite that
    # skipped a quarter of itself says much less than its test count suggests; before the probe
    # classes were split out this happened silently on every clean CI run.
    [double]$MaxSkipRatio = 0.25
)

$ErrorActionPreference = 'Stop'

$resultDir = if ($ResultsDirectory) { $ResultsDirectory } else {
    Join-Path $PSScriptRoot "..\build\test-results\$TaskName"
}
$reports = @(Get-ChildItem -LiteralPath $resultDir -Filter 'TEST-*.xml' -File -ErrorAction SilentlyContinue)
if ($reports.Count -eq 0) {
    throw "No JUnit XML reports were produced in $resultDir."
}

$rows = foreach ($report in $reports) {
    # Diagnostic stdout can make an XML report hundreds of MB. Read its metadata without
    # materializing that output as a PowerShell string and a second DOM copy.
    $reader = [System.Xml.XmlReader]::Create($report.FullName)
    $row = $null
    try {
        while ($reader.Read()) {
            if ($reader.NodeType -eq [System.Xml.XmlNodeType]::Element -and $reader.Name -eq 'testsuite') {
                if ($null -ne $row) { throw "Unexpected nested test suite in $($report.FullName)" }
                $row = [pscustomobject]@{
                    Name = $reader.GetAttribute('name')
                    Tests = [int]$reader.GetAttribute('tests')
                    Skipped = [int]$reader.GetAttribute('skipped')
                    Failures = [int]$reader.GetAttribute('failures') + [int]$reader.GetAttribute('errors')
                }
                break
            }
        }
    } finally {
        $reader.Dispose()
    }
    if ($null -eq $row) { throw "No test suite in $($report.FullName)" }
    # XmlReader can itself materialize a huge CDATA node. Only the suite header is needed
    # for counts; separately reject an unfinished report by checking its closing element.
    $stream = [System.IO.File]::OpenRead($report.FullName)
    try {
        $length = [int][Math]::Min(4096, $stream.Length)
        [void]$stream.Seek(-$length, [System.IO.SeekOrigin]::End)
        $tail = [byte[]]::new($length)
        if ($stream.Read($tail, 0, $length) -ne $length -or
                [System.Text.Encoding]::UTF8.GetString($tail) -notmatch '</testsuite>\s*$') {
            throw "Incomplete JUnit report: $($report.FullName)"
        }
    } finally {
        $stream.Dispose()
    }
    $row
}

$tests = ($rows | Measure-Object -Property Tests -Sum).Sum
$skipped = ($rows | Measure-Object -Property Skipped -Sum).Sum
$failures = ($rows | Measure-Object -Property Failures -Sum).Sum
$executed = $tests - $skipped
if ($executed -le 0) {
    throw "No tests executed: $tests discovered, $skipped skipped."
}
$skipRatio = [math]::Round($skipped / $tests, 4)

$summary = @(
    '# Test results',
    '',
    "Discovered: $tests · Executed: $executed · Skipped: $skipped ($($skipRatio.ToString('P1'))) · Failed: $failures",
    '',
    'Suites with skipped tests:',
    '',
    '| Suite | Skipped / Total |',
    '| --- | ---: |'
)
foreach ($row in ($rows | Where-Object { $_.Skipped -gt 0 } |
        Sort-Object -Property @{Expression = 'Skipped'; Descending = $true}, Name)) {
    $summary += "| $($row.Name) | $($row.Skipped) / $($row.Tests) |"
}
if ($skipped -eq 0) {
    $summary += '| None | 0 |'
}

$text = $summary -join "`n"
Write-Output $text
if ($env:GITHUB_STEP_SUMMARY) {
    Add-Content -LiteralPath $env:GITHUB_STEP_SUMMARY -Value $text
}

if ($failures -gt 0) {
    throw "$failures test failures or executor errors were recorded; this run did not pass."
}
if ($skipRatio -gt $MaxSkipRatio) {
    throw ("Skipped {0:P1} of the {1} tests, over the {2:P1} limit. A run this incomplete must not " +
        "be reported as a complete pass. Supply the fixtures (see docs/TESTING.md); do not hide " +
        "correctness assertions by changing their tags.") -f `
        $skipRatio, $tests, $MaxSkipRatio
}
