$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '..')
try {
    & .\gradlew.bat --no-daemon --max-workers=2 :app:lintRelease :app:testDebugUnitTest
    if ($LASTEXITCODE -ne 0) { throw 'Release validation failed' }
    & .\gradlew.bat --no-daemon --max-workers=2 :app:assembleRelease :app:bundleRelease
    if ($LASTEXITCODE -ne 0) { throw 'Release artifact build failed' }

    @(
        'app/build/outputs/apk/release/app-release.apk'
        'app/build/outputs/bundle/release/app-release.aab'
    ) | ForEach-Object {
        $artifact = Get-Item -LiteralPath $_
        $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $_).Hash.ToLowerInvariant()
        Write-Output "$hash  $_ ($($artifact.Length) bytes)"
    }
} finally {
    Pop-Location
}
