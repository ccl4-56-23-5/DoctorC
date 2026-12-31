param(
    [string]$BuildDirectory,
    [string]$SignedApk,
    [string]$WorkspaceRoot,
    [string]$ClmPlaybackKeyFile,
    [switch]$Offline
)

$ErrorActionPreference = 'Stop'
if (!$WorkspaceRoot) { $WorkspaceRoot = Join-Path $PSScriptRoot '../../..' }
$workspace = (Resolve-Path -LiteralPath $WorkspaceRoot).Path
if (!$BuildDirectory) { $BuildDirectory = Join-Path $workspace '.cache/MookDoctorC-build-1.2.19+70' }
$BuildDirectory = [IO.Path]::GetFullPath($BuildDirectory)
if ($SignedApk) { $SignedApk = [IO.Path]::GetFullPath($SignedApk) }
$gradleOverride = $env:GRADLE_USER_HOME
& (Join-Path $workspace 'tool/启用.ps1')
if ($gradleOverride) { $env:GRADLE_USER_HOME = $gradleOverride }
$gradleArgs = @(':app:assembleRelease', '--project-cache-dir', "$BuildDirectory/gradle",
    "-PbookBuildRoot=$BuildDirectory/app", '--console=plain')
if ($Offline) { $gradleArgs += '--offline' }

$keyRoot = Join-Path $workspace '密钥'
$keyRegistry = Join-Path $keyRoot '密钥.md'
if ($ClmPlaybackKeyFile) {
    $playbackKey = [IO.File]::ReadAllText((Resolve-Path -LiteralPath $ClmPlaybackKeyFile).Path).TrimEnd("`r", "`n")
} elseif (Test-Path -LiteralPath $keyRegistry -PathType Leaf) {
    $keyLine = Get-Content -LiteralPath $keyRegistry -Encoding UTF8 |
        Where-Object { $_ -match '^\s*-\s*BOOKDOCTORC_CLM2_CONTENT_PASSWORD\s*[:：]' } | Select-Object -First 1
    if ($keyLine) {
        $playbackKey = ($keyLine -replace '^\s*-\s*BOOKDOCTORC_CLM2_CONTENT_PASSWORD\s*[:：]\s*','').Trim().Trim([char]96)
    }
}
if ($SignedApk -and !$playbackKey) { throw 'Missing local CLM playback material for a signed release' }
if ($playbackKey) {
    $assetDir = Join-Path $BuildDirectory 'clm-assets'
    $null = [IO.Directory]::CreateDirectory($assetDir)
    $assetPath = Join-Path $assetDir 'mook_clm_playback.bin'
    $stagingAsset = Join-Path $assetDir ('.mook-clm-' + [Guid]::NewGuid().ToString('N'))
    $version = [byte[]]@(1)
    $wrappingKey = [Security.Cryptography.RandomNumberGenerator]::GetBytes(32)
    $nonce = [Security.Cryptography.RandomNumberGenerator]::GetBytes(12)
    $plain = [Text.Encoding]::UTF8.GetBytes($playbackKey)
    $encrypted = [byte[]]::new($plain.Length)
    $tag = [byte[]]::new(16)
    $aes = [Security.Cryptography.AesGcm]::new($wrappingKey, $tag.Length)
    try {
        $aes.Encrypt($nonce, $plain, $encrypted, $tag, $version)
        [IO.File]::WriteAllBytes($stagingAsset, [byte[]]($version + $wrappingKey + $nonce + $encrypted + $tag))
        [IO.File]::Move($stagingAsset, $assetPath, $true)
    } finally {
        $aes.Dispose()
        [Array]::Clear($plain, 0, $plain.Length)
        [Array]::Clear($wrappingKey, 0, $wrappingKey.Length)
        [IO.File]::Delete($stagingAsset)
        Remove-Variable playbackKey, keyLine -ErrorAction SilentlyContinue
    }
    $gradleArgs += "-PbookClmAssetDir=$assetDir"
}

Push-Location -LiteralPath $PSScriptRoot
try {
    # Reuse the exact workspace distribution offline without downloading a second copy.
    $gradle = Join-Path $workspace 'tool/Android/gradle-9.8.2/bin/gradle.bat'
    if (!$Offline -or !(Test-Path -LiteralPath $gradle)) { $gradle = '.\gradlew.bat' }
    & $gradle @gradleArgs
    if ($LASTEXITCODE -ne 0) { throw 'Android build failed' }
} finally {
    Pop-Location
}
$unsigned = Join-Path $BuildDirectory 'app/outputs/apk/release/app-release-unsigned.apk'
if (!$SignedApk) {
    Write-Output $unsigned
    return
}

$secret = Get-Content -LiteralPath $keyRegistry -Encoding UTF8 |
    Where-Object { $_ -match '^\s*-\s*ANDROID_KEYSTORE_PASSWORD\s*[:：]' } | Select-Object -First 1
if (!$secret) { throw 'Signing passphrase entry missing' }
$signer = Join-Path $env:ANDROID_HOME 'build-tools/37.0.0/apksigner.bat'
[IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($SignedApk)) | Out-Null
$env:BOOKDOCTORC_P12_PASSWORD = ($secret -replace '^\s*-\s*ANDROID_KEYSTORE_PASSWORD\s*[:：]\s*','').Trim().Trim([char]96)
try {
    & $signer sign --ks "$keyRoot/release.p12" --ks-type PKCS12 --ks-key-alias bookdoctorc --ks-pass env:BOOKDOCTORC_P12_PASSWORD --key-pass env:BOOKDOCTORC_P12_PASSWORD --out $SignedApk $unsigned
    if ($LASTEXITCODE -ne 0) { throw 'APK signing failed' }
    & $signer verify --verbose --print-certs $SignedApk
    if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed' }
    Write-Output $SignedApk
} finally {
    Remove-Item Env:BOOKDOCTORC_P12_PASSWORD -ErrorAction SilentlyContinue
}
