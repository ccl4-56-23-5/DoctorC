param([string]$InnoCompiler,[string]$Compiler,[string]$ApplicationExe,[switch]$ReusePluginPackages)
$ErrorActionPreference='Stop'
. "$PSScriptRoot\qa\set-build-cache.ps1"
if (-not $Compiler) { $Compiler = $liteLaunchCompiler }
if (-not $InnoCompiler) { $InnoCompiler = $liteLaunchInnoCompiler }
& "$PSScriptRoot\build-update-bridge.ps1" -Compiler $Compiler
$payload=[IO.Path]::GetFullPath($liteLaunchPayloadRoot)
New-Item -ItemType Directory -Path $payload -Force|Out-Null
if($ApplicationExe){
 $ApplicationExe=[IO.Path]::GetFullPath($ApplicationExe)
 if((Get-Item -LiteralPath $ApplicationExe).VersionInfo.FileVersion -notin @($liteLaunchVersion,($liteLaunchVersion+'.0'))){throw 'Application version mismatch'}
 if($ApplicationExe -ine (Join-Path $payload 'MiddyDoctorC.exe')){Copy-Item -LiteralPath $ApplicationExe -Destination "$payload\MiddyDoctorC.exe" -Force}
 New-Item -ItemType Directory -Path "$payload\icons" -Force|Out-Null
 Get-ChildItem -LiteralPath "$PSScriptRoot\icons" -File|ForEach-Object {Copy-Item -LiteralPath $_.FullName -Destination "$payload\icons" -Force}
 foreach($name in 'README.md','安装使用说明.md'){Copy-Item -LiteralPath "$PSScriptRoot\$name" -Destination $payload -Force}
 Copy-Item -LiteralPath "$PSScriptRoot\README.md" -Destination "$payload\使用说明.md" -Force
 Copy-Item -LiteralPath "$PSScriptRoot\vendor\LICENSE.txt" -Destination "$payload\NanoSVG-LICENSE.txt" -Force
}else{& "$PSScriptRoot\build.ps1" -Compiler $Compiler -OutputDirectory $payload -ReusePluginPackages:$ReusePluginPackages}
& "$PSScriptRoot\qa\assert-updater-embedded.ps1" -ApplicationExe "$payload\MiddyDoctorC.exe"
$notices="SCINTILLA 5.6.6`r`n"+[IO.File]::ReadAllText("$PSScriptRoot\vendor\scintilla\License.txt")+"`r`nNANOSVG`r`n"+[IO.File]::ReadAllText("$PSScriptRoot\vendor\LICENSE.txt")
$notices+="`r`ncJSON 1.7.19`r`n"+[IO.File]::ReadAllText("$PSScriptRoot\vendor\cjson\LICENSE")
[IO.File]::WriteAllText("$payload\THIRD-PARTY-NOTICES.txt",$notices,(New-Object Text.UTF8Encoding($true)))
New-Item -ItemType Directory -Force -Path $liteLaunchOutputRoot | Out-Null
& $InnoCompiler "/DBuildRoot=$liteLaunchBuildRoot" "/DPayloadRoot=$liteLaunchPayloadRoot" "/DOutputRoot=$liteLaunchOutputRoot" "$PSScriptRoot\installer.iss"
if($LASTEXITCODE -ne 0){throw 'Installer compilation failed'}
Get-FileHash -LiteralPath (Join-Path $liteLaunchOutputRoot ('MiddyDoctorC-Setup-'+$liteLaunchVersion+'-x64.exe'))
