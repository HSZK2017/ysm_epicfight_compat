[CmdletBinding()]
param(
    [string]$OpenSource = $env:YSM_OPEN_SOURCE,
    [string]$ModernSource = $env:YSM_MODERN_SOURCE,
    [string]$OpenJar = $env:YSM_OPEN_JAR,
    [string]$ModernJar = $env:YSM_MODERN_JAR,
    [switch]$Offline
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'compatibility-inputs.ps1')
$contractInputs = @(Get-YsmCompatibilityInputs $projectRoot)
$resultsRoot = Join-Path $projectRoot 'build/compatibility-results'
New-Item -ItemType Directory -Path $resultsRoot -Force | Out-Null

$targets = @(
    @{ Name = 'open'; Source = $OpenSource; Jar = $OpenJar }
    @{ Name = 'modern'; Source = $ModernSource; Jar = $ModernJar }
)
# Validate the whole matrix before running either entry; missing inputs cannot become skipped tests.
foreach ($target in $targets) {
    if ([string]::IsNullOrWhiteSpace($target.Source) -or -not (Test-Path -LiteralPath $target.Source -PathType Container)) {
        throw "Supply the $($target.Name) YSM source checkout (OpenSource/ModernSource or YSM_OPEN_SOURCE/YSM_MODERN_SOURCE)."
    }
    $target.Source = (Resolve-Path -LiteralPath $target.Source).Path
    if ([string]::IsNullOrWhiteSpace($target.Jar) -or -not (Test-Path -LiteralPath $target.Jar -PathType Leaf)) {
        throw "Supply the $($target.Name) YSM JAR (OpenJar/ModernJar or YSM_OPEN_JAR/YSM_MODERN_JAR)."
    }
    $target.Jar = (Resolve-Path -LiteralPath $target.Jar).Path
}

$summary = @()
Push-Location -LiteralPath $projectRoot
try {
    foreach ($target in $targets) {
        $arguments = @('testForkContracts', '--no-daemon',
            "-Dysmef.fork=$($target.Name)", "-Dysmef.fork.source=$($target.Source)")
        if (-not [string]::IsNullOrWhiteSpace($target.Jar)) { $arguments += "-Dysmef.fork.jar=$($target.Jar)" }
        if ($Offline) { $arguments += '--offline' }
        $log = Join-Path $resultsRoot "$($target.Name).log"
        & (Join-Path $projectRoot 'gradlew.bat') @arguments *> $log
        if ($LASTEXITCODE -ne 0) {
            Get-Content -LiteralPath $log -Tail 45
            throw "$($target.Name) YSM signature contract failed."
        }
        $report = Join-Path $projectRoot 'build/test-results/testForkContracts/TEST-com.ysmef.compat.contract.MixinTargetSignatureTest.xml'
        [xml]$xml = Get-Content -LiteralPath $report -Raw
        $required = @('officialYsmTargetsMatchThePackagedJar', 'everyConfiguredMixinIsCoveredBySomeContract',
            'suppliedForkTargetsMatchTheirSource')
        if (-not [string]::IsNullOrWhiteSpace($target.Jar)) { $required += 'suppliedForkTargetsMatchTheirJar' }
        foreach ($name in $required) {
            $cases = @($xml.testsuite.testcase | Where-Object { $_.name -eq "$name()" -or $_.name -eq $name })
            if ($cases.Count -ne 1 -or $null -ne $cases[0].SelectSingleNode('skipped|failure|error')) {
                throw "Required contract did not pass: $($target.Name)/$name"
            }
        }
        Copy-Item -LiteralPath $report -Destination (Join-Path $resultsRoot "$($target.Name).xml") -Force
        $jarHash = if ([string]::IsNullOrWhiteSpace($target.Jar)) { $null } else {
            (Get-FileHash -LiteralPath $target.Jar -Algorithm SHA256).Hash.ToLowerInvariant()
        }
        $summary += @{ fork = $target.Name; source = $target.Source; jar = $target.Jar; jarSha256 = $jarHash; passed = $required }
        Write-Output "Verified $($target.Name) YSM contracts ($($required.Count) required checks)."
    }
    $packageArguments = @('jarJar', '--no-daemon')
    if ($Offline) { $packageArguments += '--offline' }
    & (Join-Path $projectRoot 'gradlew.bat') @packageArguments *> (Join-Path $resultsRoot 'package.log')
    if ($LASTEXITCODE -ne 0) { throw 'Could not package the verified sources.' }
    $releaseJars = @(Get-ChildItem -LiteralPath (Join-Path $projectRoot 'build/libs') -Filter '*-all.jar' -File)
    if ($releaseJars.Count -ne 1) { throw 'Expected exactly one release JAR; run a clean build first.' }
    $releaseHash = (Get-FileHash -LiteralPath $releaseJars[0].FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    $currentInputs = @(Get-YsmCompatibilityInputs $projectRoot)
    if (($contractInputs | ConvertTo-Json -Depth 4 -Compress) -ne ($currentInputs | ConvertTo-Json -Depth 4 -Compress)) {
        throw 'Mixin contract inputs changed during verification; run the matrix again.'
    }
    @{ inputs = $contractInputs; releaseSha256 = $releaseHash; forks = $summary } | ConvertTo-Json -Depth 5 |
        Set-Content -LiteralPath (Join-Path $resultsRoot 'summary.json') -Encoding utf8
} finally {
    Pop-Location
}
