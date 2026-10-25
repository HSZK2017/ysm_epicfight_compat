[CmdletBinding()]
param(
    # Which JUnit XML directory to summarize. `test` is the regression suite; `testProbes` is
    # the explicit probe run, whose skipped count is expected to be high (private corpora).
    [string]$TaskName = 'test',
    # Fail when more than this fraction of the suite was skipped. A green regression suite that
    # skipped a quarter of itself says much less than its test count suggests; before the probe
    # classes were split out this happened silently on every clean CI run.
    [double]$MaxSkipRatio = 0.25
)

$ErrorActionPreference = 'Stop'

$resultDir = Join-Path $PSScriptRoot "..\build\test-results\$TaskName"
$reports = @(Get-ChildItem -LiteralPath $resultDir -Filter 'TEST-*.xml' -File -ErrorAction SilentlyContinue)
if ($reports.Count -eq 0) {
    throw "No JUnit XML reports were produced in $resultDir."
}

$rows = foreach ($report in $reports) {
    [xml]$document = Get-Content -LiteralPath $report.FullName -Raw
    $suite = $document.testsuite
    [pscustomobject]@{
        Name = [string]$suite.name
        Tests = [int]$suite.tests
        Skipped = [int]$suite.skipped
        Failures = [int]$suite.failures + [int]$suite.errors
    }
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

if ($skipRatio -gt $MaxSkipRatio) {
    throw ("Skipped {0:P1} of the {1} tests, over the {2:P1} limit. A run this incomplete must not " +
        "be reported as a pass: either supply the fixtures (see docs/TESTING.md) or mark the " +
        "affected classes @Tag(""probe"") if they are tools rather than regression tests.") -f `
        $skipRatio, $tests, $MaxSkipRatio
}
