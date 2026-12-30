param([string]$Compiler,[switch]$PluginRow)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot\set-build-cache.ps1"
if (-not $Compiler) { $Compiler = $liteLaunchCompiler }
$sourceDirectory = Split-Path -Parent $PSScriptRoot
$workspaceDirectory = $liteLaunchWorkspace
if (-not $Compiler) { $Compiler = $liteLaunchCompiler }
$buildDirectory = Join-Path $liteLaunchBuildRoot 'ui-preview'
New-Item -ItemType Directory -Path $buildDirectory -Force | Out-Null
$jsonObject=Build-MiddyPluginJson $compiler $buildDirectory
$libs = @($jsonObject,'-lbcrypt','-luser32','-lgdi32','-lgdiplus','-lshlwapi','-lshell32','-lole32','-lcomdlg32','-luuid','-ladvapi32','-loleaut32','-lcomctl32','-limm32','-lpropsys','-lversion')
$fixtureObject = Join-Path $buildDirectory 'ui_preview.o'
& $Compiler cc -target x86_64-windows-gnu -std=c11 -Os -c -DLITELAUNCH_NO_RUNTIME_LOG -Wall -Wextra (Join-Path $PSScriptRoot 'ui_preview.c') -o $fixtureObject
if ($LASTEXITCODE -ne 0) { throw 'Panel preview compilation failed' }
$fixtureExe = Join-Path $buildDirectory 'ui_preview.exe'
$resources = Join-Path $buildDirectory 'panel-assets.res'
Push-Location $sourceDirectory
try {
    & $Compiler rc /fo $resources (Join-Path $sourceDirectory 'app.rc')
    if ($LASTEXITCODE -ne 0) { throw 'Panel preview resources failed' }
} finally { Pop-Location }
& $Compiler c++ -target x86_64-windows-gnu -std=c++17 -Os -s -fno-exceptions -fno-rtti -municode (Join-Path $sourceDirectory 'glass.cpp') (Join-Path $sourceDirectory 'startup.cpp') $fixtureObject $resources -o $fixtureExe @libs
if ($LASTEXITCODE -ne 0) { throw 'Panel preview link failed' }
$shots = Join-Path $buildDirectory 'shots'
New-Item -ItemType Directory -Path $shots -Force | Out-Null
if($PluginRow){
    $logo=Join-Path $liteLaunchRepository 'plugins\privacy-curtain\1.0.13+13\assets\icon.png'
    & $fixtureExe $shots --plugin-row $logo
}else{ & $fixtureExe $shots --dialogs }
if ($LASTEXITCODE -ne 0) { throw 'Panel preview rendering failed' }
$rendered = @(Get-ChildItem -LiteralPath $shots -Filter '*.png')
$minimum=if($PluginRow){7}else{12}
if ($rendered.Count -lt $minimum) { throw "Expected at least $minimum preview renders, found $($rendered.Count)" }
[ordered]@{ verifiedUtc = [DateTime]::UtcNow.ToString('o'); fixture = $fixtureExe; fixtureSha256 = (Get-FileHash -LiteralPath $fixtureExe -Algorithm SHA256).Hash; shots = $shots; renders = @($rendered.Name) } | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $buildDirectory 'ui-preview-manifest.json') -Encoding UTF8
Get-ChildItem -LiteralPath $shots -Filter '*.png' | Select-Object Name, Length | Format-Table -AutoSize
