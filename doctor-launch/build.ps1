param([switch]$Fixture,[string]$ZigPath,[string]$InnoPath,[string]$WorkDir,[string]$DeliveryDir)

$ErrorActionPreference = 'Stop'
$workspace = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..\..'))
$localZig = Join-Path $workspace 'tool\Win\zig-x86_64-windows-0.17.1\zig.exe'
$localInno = Join-Path $workspace 'tool\Win\InnoSetup-6.7.4\ISCC.exe'
$personalWorkspace = Test-Path -LiteralPath $localZig
$work = if ($WorkDir) { [IO.Path]::GetFullPath($WorkDir) } elseif ($personalWorkspace) {
    Join-Path $workspace '.cache\LaunchDoctorC\0.1.10beta+11'
} else { Join-Path $PSScriptRoot '.build' }
$delivery = if ($DeliveryDir) { [IO.Path]::GetFullPath($DeliveryDir) } elseif ($personalWorkspace) {
    Join-Path $workspace 'output\LaunchDoctorC\0.1.10beta+11'
} else { Join-Path $PSScriptRoot 'dist' }
$zig = if ($ZigPath) { [IO.Path]::GetFullPath($ZigPath) } elseif ($personalWorkspace) {
    $localZig
} else { (Get-Command zig.exe).Source }
$inno = if (!$Fixture) {
    if ($InnoPath) { [IO.Path]::GetFullPath($InnoPath) } elseif (Test-Path -LiteralPath $localInno) {
        $localInno
    } else { (Get-Command ISCC.exe).Source }
}
New-Item -ItemType Directory -Force -Path $work, $delivery | Out-Null

$binary = Join-Path $work $(if ($Fixture) { 'LaunchDoctorCFixture.exe' } else { 'LaunchDoctorC.exe' })
$definitions = @('-DUNICODE', '-D_UNICODE')
if ($Fixture) { $definitions += '-DSTARTRELAY_TEST' }
Push-Location -LiteralPath $PSScriptRoot
try {
    $resource = [IO.Path]::ChangeExtension($binary, '.res')
    & $zig rc "/fo$resource" -- app.rc
    if ($LASTEXITCODE -ne 0) { throw "Resource build failed ($LASTEXITCODE)" }
    $sources = @('main.cpp', 'settings.cpp', 'startup.cpp', 'scheduler.cpp', 'entry_icon.cpp', $resource)
    $libraries = @('-lcomctl32', '-luser32', '-lgdi32', '-ladvapi32', '-lshell32', '-lole32',
        '-loleaut32', '-luuid', '-lsecur32')
    & $zig c++ -target x86_64-windows-gnu -std=c++20 -Os -s -municode '-Wl,--subsystem,windows' -Wno-unused-command-line-argument -fno-exceptions @definitions -o $binary @sources @libraries
    if ($LASTEXITCODE -ne 0) { throw "Native build failed ($LASTEXITCODE)" }
    $reader = [IO.BinaryReader]::new([IO.File]::OpenRead($binary))
    try {
        $reader.BaseStream.Position = 0x3c
        $header = $reader.ReadUInt32()
        $reader.BaseStream.Position = $header
        if ($reader.ReadUInt32() -ne 0x4550) { throw 'Executable has an invalid PE header' }
        $reader.BaseStream.Position = $header + 24 + 68
        if ($reader.ReadUInt16() -ne 2) { throw 'LaunchDoctorC must use the Windows GUI subsystem' }
    } finally { $reader.Dispose() }
    if (!$Fixture) {
        & $inno "/DBuiltExe=$binary" "/DDeliveryDir=$delivery" (Join-Path $PSScriptRoot 'installer.iss')
        if ($LASTEXITCODE -ne 0) { throw "Installer build failed ($LASTEXITCODE)" }
    }
    Get-Item -LiteralPath $binary
    if (!$Fixture) { Get-Item -LiteralPath (Join-Path $delivery 'LaunchDoctorC-0.1.10beta+11-x64-setup.exe') }
} finally {
    Pop-Location
}
