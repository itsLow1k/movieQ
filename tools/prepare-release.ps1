param([switch]$AllowUnsigned)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$projectRoot = Split-Path -Parent $PSScriptRoot
Push-Location $projectRoot
try {
    python tools/check_structure.py
    if ($LASTEXITCODE -ne 0) { throw 'Source structure check failed' }
    & ./gradlew.bat :app:testDebugUnitTest :app:lintRelease :app:assembleRelease :app:bundleRelease --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'Release build or checks failed' }
    $version = ConvertFrom-StringData (Get-Content -Raw version.properties)
    $metadata = Get-Content -Raw app/build/outputs/apk/release/output-metadata.json | ConvertFrom-Json
    if ($metadata.elements.Count -ne 1) { throw 'Expected one release APK' }
    $apkPath = Join-Path $projectRoot "app/build/outputs/apk/release/$($metadata.elements[0].outputFile)"
    $verification = Join-Path $projectRoot 'app/build/reports/release-verification.json'
    $verifyArguments = @('tools/verify_release.py', $apkPath, '--output', $verification)
    if (Test-Path app/release/app-release.apk) { $verifyArguments += @('--reference-apk', 'app/release/app-release.apk') }
    if ($AllowUnsigned) { $verifyArguments += '--allow-unsigned' }
    python @verifyArguments
    if ($LASTEXITCODE -ne 0) { throw 'APK verification failed; unsigned candidates require -AllowUnsigned' }
    $verified = Get-Content -Raw $verification | ConvertFrom-Json
    $suffix = if ($verified.signed) { '' } else { '-unsigned' }
    $outputDir = Join-Path $projectRoot "build/distributions/$($version.versionName)$suffix"
    New-Item -ItemType Directory -Force -Path $outputDir | Out-Null
    $artifactName = "movieQ-$($version.versionName)$suffix"
    Copy-Item -LiteralPath $verification -Destination (Join-Path $outputDir 'verification.json')
    Copy-Item -LiteralPath $apkPath -Destination (Join-Path $outputDir "$artifactName.apk")
    Copy-Item -LiteralPath app/build/outputs/bundle/release/app-release.aab -Destination (Join-Path $outputDir "$artifactName.aab")
    Copy-Item -LiteralPath app/build/outputs/mapping/release/mapping.txt -Destination (Join-Path $outputDir 'mapping.txt')
    if (-not $verified.signed) {
        'Unsigned release candidate. Configure the original signing key and rebuild before installation/distribution.' |
            Set-Content -LiteralPath (Join-Path $outputDir 'NOT-SIGNED.txt') -Encoding utf8
    } elseif (Test-Path (Join-Path $outputDir 'NOT-SIGNED.txt')) {
        Remove-Item -LiteralPath (Join-Path $outputDir 'NOT-SIGNED.txt')
    }
    Get-ChildItem -LiteralPath $outputDir -File | Where-Object Extension -In '.apk', '.aab' |
        ForEach-Object { "$( (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant() )  $($_.Name)" } |
        Set-Content -LiteralPath (Join-Path $outputDir 'SHA256SUMS.txt') -Encoding ascii
    Write-Output "Release artifacts: $outputDir"
} finally {
    Pop-Location
}
