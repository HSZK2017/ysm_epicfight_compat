function Get-YsmCompatibilityInputs([string] $ProjectRoot) {
    $mixinRoot = Join-Path $ProjectRoot 'src/main/java/com/ysmef/compat/mixin'
    $files = @(Get-ChildItem -LiteralPath $mixinRoot -Filter '*.java' -File -Recurse)
    foreach ($relative in @(
        'src/main/resources/ysm_epicfight_compat.mixins.json',
        'src/main/resources/ysm_epicfight_compat.eftlm.mixins.json',
        'src/test/java/com/ysmef/compat/contract/MixinTargetSignatureTest.java',
        'src/test/java/com/ysmef/compat/contract/RenderScopeTargetContractTest.java',
        'build.gradle', 'gradle.properties', 'scripts/compatibility-inputs.ps1',
        'scripts/verify-compatibility.ps1', 'scripts/verify-release.ps1'
    )) {
        $files += Get-Item -LiteralPath (Join-Path $ProjectRoot $relative)
    }
    foreach ($file in ($files | Sort-Object FullName)) {
        $relative = [System.IO.Path]::GetRelativePath($ProjectRoot, $file.FullName).Replace('\', '/')
        $content = [System.IO.File]::ReadAllText($file.FullName).Replace("`r`n", "`n").Replace("`r", "`n")
        $hash = [System.Security.Cryptography.SHA256]::HashData([System.Text.Encoding]::UTF8.GetBytes($content))
        [ordered]@{ path = $relative; sha256 = [System.Convert]::ToHexString($hash).ToLowerInvariant() }
    }
}

# Cover both source roots consulted by MixinTargetSignatureTest, including newly added
# files which may shadow a ModernYSM Forge fallback. Sort relative paths ordinally.
function Get-YsmForkSourceHash([string] $Fork, [string] $Source) {
    $roots = if ($Fork -eq 'open') { 'src/main/java' } else { 'common/src/main/java', 'forge/src/main/java' }
    $paths = [System.Collections.Generic.List[string]]::new()
    foreach ($root in $roots) {
        $dir = Join-Path $Source $root
        foreach ($file in (Get-ChildItem -LiteralPath $dir -Recurse -File -Filter '*.java' -Force -ErrorAction Stop)) {
            $paths.Add([System.IO.Path]::GetRelativePath($Source, $file.FullName).Replace('\', '/'))
        }
    }
    if (!$paths.Count) { throw "No Java sources for $Fork in $Source" }
    $paths.Sort([StringComparer]::Ordinal)
    $lines = [System.Text.StringBuilder]::new()
    foreach ($path in $paths) {
        $digest = (Get-FileHash -LiteralPath (Join-Path $Source $path) -Algorithm SHA256 -ErrorAction Stop).Hash
        [void]$lines.Append($digest).Append(' ').Append($path).Append([char]10)
    }
    $hash = [System.Security.Cryptography.SHA256]::HashData([System.Text.Encoding]::UTF8.GetBytes($lines.ToString()))
    [System.Convert]::ToHexString($hash).ToLowerInvariant()
}

function Assert-YsmForkInputs($Row, [string] $ReportDirectory) {
    $jarHash = (Get-FileHash -LiteralPath $Row.jar -Algorithm SHA256 -ErrorAction Stop).Hash
    if ($jarHash -ne $Row.jarSha256) { throw "$($Row.fork) YSM JAR changed. Rerun the compatibility matrix." }
    if ((Get-YsmForkSourceHash $Row.fork $Row.source) -ne $Row.sourceSha256) {
        throw "$($Row.fork) YSM source changed. Rerun the compatibility matrix."
    }
    $xmlPath = Join-Path $ReportDirectory "$($Row.fork).xml"
    if ((Get-FileHash -LiteralPath $xmlPath -Algorithm SHA256 -ErrorAction Stop).Hash -ne $Row.reportSha256) {
        throw "Changed $($Row.fork) contract XML."
    }
    [xml]$xml = Get-Content -LiteralPath $xmlPath -Raw
    foreach ($name in $Row.passed) {
        $cases = @($xml.testsuite.testcase | Where-Object { $_.name -ceq "$name()" -or $_.name -ceq $name })
        if ($cases.Count -ne 1 -or $null -ne $cases[0].SelectSingleNode('skipped|failure|error')) {
            throw "Required contract did not pass: $($Row.fork)/$name"
        }
    }
}
