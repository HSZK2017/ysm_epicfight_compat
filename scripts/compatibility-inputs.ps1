function Get-YsmCompatibilityInputs([string] $ProjectRoot) {
    $mixinRoot = Join-Path $ProjectRoot 'src/main/java/com/ysmef/compat/mixin'
    $files = @(Get-ChildItem -LiteralPath $mixinRoot -Filter '*.java' -File -Recurse)
    foreach ($relative in @(
        'src/main/resources/ysm_epicfight_compat.mixins.json',
        'src/main/resources/ysm_epicfight_compat.eftlm.mixins.json',
        'src/test/java/com/ysmef/compat/contract/MixinTargetSignatureTest.java',
        'src/test/java/com/ysmef/compat/contract/RenderScopeTargetContractTest.java',
        'build.gradle', 'gradle.properties'
    )) {
        $files += Get-Item -LiteralPath (Join-Path $ProjectRoot $relative)
    }
    foreach ($file in ($files | Sort-Object FullName)) {
        $relative = [System.IO.Path]::GetRelativePath($ProjectRoot, $file.FullName).Replace('\', '/')
        $content = [System.IO.File]::ReadAllText($file.FullName).Replace("`r`n", "`n").Replace("`r", "`n")
        $hash = [System.Security.Cryptography.SHA256]::HashData([System.Text.Encoding]::UTF8.GetBytes($content))
        @{ path = $relative; sha256 = [System.Convert]::ToHexString($hash).ToLowerInvariant() }
    }
}
