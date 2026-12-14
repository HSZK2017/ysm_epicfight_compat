[CmdletBinding()]
param(
    [switch]$RequireForkContracts,
    [string]$Tag
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$projectRoot = Split-Path -Parent $PSScriptRoot
$propertiesPath = Join-Path $projectRoot 'gradle.properties'
$properties = Get-Content -LiteralPath $propertiesPath

function Get-ProjectProperty([string] $name, [string[]] $lines = $properties) {
    $line = $lines | Where-Object { $_ -cmatch "^$([regex]::Escape($name))=(.*)$" } | Select-Object -First 1
    if ($null -eq $line) {
        throw "Missing $name in gradle.properties"
    }
    return $line.Substring($name.Length + 1).Trim()
}

$modName = Get-ProjectProperty 'mod_name'
$modId = Get-ProjectProperty 'mod_id'
$modVersion = Get-ProjectProperty 'mod_version'
if ($env:GITHUB_REF_TYPE -eq 'tag') {
    $expectedTag = "V$modVersion"
    if ($env:GITHUB_REF_NAME -clike 'model-core/*') {
        $coreProperties = Get-Content -LiteralPath (Join-Path $projectRoot 'model-core/gradle.properties')
        $coreVersion = Get-ProjectProperty 'model_core_version' $coreProperties
        $expectedTag = "model-core/v$coreVersion"
    }
    if ($env:GITHUB_REF_NAME -cne $expectedTag) {
        throw "GitHub tag '$env:GITHUB_REF_NAME' must match $expectedTag"
    }
}
if ($PSBoundParameters.ContainsKey('Tag') -and $Tag -cne "V$modVersion") {
    throw "Release tag '$Tag' must match V$modVersion"
}
$minecraftVersion = Get-ProjectProperty 'minecraft_version'
$libsDir = Join-Path $projectRoot 'build/libs'
$sumPath = Join-Path $libsDir 'SHA256SUMS.txt'
if ($RequireForkContracts -and (Test-Path -LiteralPath $sumPath -PathType Leaf)) {
    Remove-Item -LiteralPath $sumPath
}
$expectedName = "$modName-$minecraftVersion-$modVersion-all.jar"
$jarPath = Join-Path $libsDir $expectedName

if (-not (Test-Path -LiteralPath $jarPath -PathType Leaf)) {
    throw "Release JAR not found: $jarPath"
}
$allJars = @(Get-ChildItem -LiteralPath $libsDir -Filter '*-all.jar' -File)
if ($allJars.Count -ne 1) {
    throw "Expected one release JAR after a clean build; found $($allJars.Count): $($allJars.Name -join ', ')"
}

Add-Type -AssemblyName System.IO.Compression
$archive = [System.IO.Compression.ZipFile]::OpenRead($jarPath)
try {
    if (@($archive.Entries | Where-Object { $_.FullName.StartsWith('com/ysmef/smoke/') }).Count -gt 0) {
        throw 'The client smoke harness must not be present in the release JAR.'
    }
    $requiredEntries = @(
        'META-INF/mods.toml'
        'META-INF/jarjar/metadata.json'
        "$modId.mixins.json"
        "$modId.eftlm.mixins.json"
        "$modId.refmap.json"
        "$modId/writer_fingerprint.txt"
    )
    foreach ($name in $requiredEntries) {
        $entry = $archive.GetEntry($name)
        if ($null -eq $entry -or $entry.Length -eq 0) {
            throw "Release JAR is missing a non-empty $name"
        }
    }

    function Read-ArchiveText([string] $name) {
        $reader = [System.IO.StreamReader]::new($archive.GetEntry($name).Open())
        try { return $reader.ReadToEnd() } finally { $reader.Dispose() }
    }

    $modsToml = Read-ArchiveText 'META-INF/mods.toml'
    if ($modsToml -notmatch "(?m)^modId\s*=\s*`"$([regex]::Escape($modId))`"\s*$" -or
        $modsToml -notmatch "(?m)^version\s*=\s*`"$([regex]::Escape($modVersion))`"\s*$") {
        throw 'Release JAR mod ID or version does not match gradle.properties'
    }

    $fingerprint = Read-ArchiveText "$modId/writer_fingerprint.txt"
    if ($fingerprint -notmatch '(?m)^[0-9a-f]{16}$') {
        throw 'Release JAR has no valid conversion-writer fingerprint'
    }
    if ($RequireForkContracts) {
        $reportPath = Join-Path $projectRoot 'build/compatibility-results/summary.json'
        if (-not (Test-Path -LiteralPath $reportPath -PathType Leaf)) {
            throw 'Run scripts/verify-compatibility.ps1 for both supported forks before release verification.'
        }
        $matrix = Get-Content -LiteralPath $reportPath -Raw | ConvertFrom-Json
        if ($matrix.releaseSha256 -ne (Get-FileHash -LiteralPath $jarPath -Algorithm SHA256).Hash.ToLowerInvariant()) {
            throw 'The release JAR is not the artifact packaged by the compatibility matrix.'
        }
        . (Join-Path $PSScriptRoot 'compatibility-inputs.ps1')
        $currentInputs = @(Get-YsmCompatibilityInputs $projectRoot)
        $recordedInputs = @($matrix.inputs | ForEach-Object { [ordered]@{ path = $_.path; sha256 = $_.sha256 } })
        if (($currentInputs | ConvertTo-Json -Depth 4 -Compress) -ne ($recordedInputs | ConvertTo-Json -Depth 4 -Compress)) {
            throw 'Fork contracts describe different mixin inputs; run the compatibility matrix again.'
        }
        foreach ($fork in @('open', 'modern')) {
            $rows = @($matrix.forks | Where-Object { $_.fork -eq $fork })
            if ($rows.Count -ne 1) { throw "Expected exactly one contract report for $fork." }
            Assert-YsmForkInputs $rows[0] (Split-Path -Parent $reportPath)
            foreach ($required in @('officialYsmTargetsMatchThePackagedJar', 'everyConfiguredMixinIsCoveredBySomeContract',
                                    'suppliedForkTargetsMatchTheirSource', 'suppliedForkTargetsMatchTheirJar')) {
                if ($rows[0].passed -cnotcontains $required) {
                    throw "Missing required $fork YSM signature contract: $required"
                }
            }
        }
    }

    $jarJarMetadata = Read-ArchiveText 'META-INF/jarjar/metadata.json' | ConvertFrom-Json
    foreach ($notice in 'NOTICE.txt', 'Apache-2.0.txt', 'MPL-2.0.txt') {
        if ($null -eq $archive.GetEntry("META-INF/ysmef-licenses/$notice")) {
            throw "Missing decoder notice $notice"
        }
    }
    foreach ($coordinate in 'com.github.luben:zstd-jni', 'org.glavo:webp', 'org.glavo:avif') {
        $group, $artifact = $coordinate.Split(':')
        $declared = @($jarJarMetadata.jars | Where-Object {
            $_.identifier.group -eq $group -and $_.identifier.artifact -eq $artifact
        })
        if ($declared.Count -ne 1) {
            throw "Release JAR must declare exactly one bundled $coordinate dependency"
        }
        $nestedJar = $archive.GetEntry([string] $declared[0].path)
        if ($null -eq $nestedJar -or $nestedJar.Length -eq 0) {
            throw "Release JAR is missing its declared $coordinate nested JAR"
        }
    }
} finally {
    $archive.Dispose()
}

$hash = (Get-FileHash -LiteralPath $jarPath -Algorithm SHA256).Hash.ToLowerInvariant()
if ($RequireForkContracts) {
    [System.IO.File]::WriteAllText($sumPath, "$hash  $expectedName`n", [System.Text.UTF8Encoding]::new($false))
    Write-Output "Wrote checksums to $sumPath"
}
Write-Output "Verified $expectedName (SHA-256: $hash)"
