param([string]$Compiler,[string]$InnoCompiler,[string]$ApplicationExe,[switch]$ReusePluginPackages)
$ErrorActionPreference='Stop'
$source=Join-Path $PSScriptRoot 'host'
& "$source\build-installer.ps1" -Compiler $Compiler -InnoCompiler $InnoCompiler -ApplicationExe $ApplicationExe -ReusePluginPackages:$ReusePluginPackages
