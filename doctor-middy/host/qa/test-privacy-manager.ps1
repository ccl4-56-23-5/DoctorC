param([Parameter(Mandatory)][string]$PluginExe,[string]$PreviousExe,[string]$PreviousCatalog)
$ErrorActionPreference='Stop'
$source=Split-Path $PSScriptRoot -Parent
. (Join-Path $source 'plugins\manager.ps1') -LibraryOnly -HostVersion '1.2.2'
$PluginRoot=Join-Path ([IO.Path]::GetTempPath()) ('LiteLaunchPrivacyManagerQA-'+[Guid]::NewGuid().ToString('N'))
$HostExecutable=Join-Path $PluginRoot 'custom install\MiddyDoctorC.exe'
$destination=Join-Path $PluginRoot 'custom install\Plugins'
$builtin=Read-PluginCatalog (Get-Content -LiteralPath (Join-Path $source 'plugins\catalog.json') -Raw -Encoding UTF8 | ConvertFrom-Json)
$catalog=Read-PluginCatalog (Get-Content -LiteralPath (Join-Path $source '..\distribution\MiddyDoctorC-plugins.json') -Raw -Encoding UTF8 | ConvertFrom-Json)
$offline=$builtin.plugins | Where-Object id -ceq 'privacy-curtain'
if($PreviousExe){
    # Seed with the previous host's catalog before switching the test to this build.
    $currentBuiltin=$builtin
    try {
        if($PreviousCatalog){$builtin=Read-PluginCatalog (Get-Content -LiteralPath $PreviousCatalog -Raw -Encoding UTF8 | ConvertFrom-Json)}
        $previous=$builtin.plugins | Where-Object id -ceq 'privacy-curtain'
        if(!$previous){throw 'Previous privacy curtain catalog entry missing.'}
        Install-PluginBinary $PreviousExe $previous
    } finally { $builtin=$currentBuiltin }
}
$curtain=$catalog.plugins | Where-Object id -ceq 'privacy-curtain'
Install-PluginBinary $PluginExe $curtain
$installed=Get-InstalledPlugin $curtain
if($installed.Record.version -ne $curtain.version -or !$installed.Path.StartsWith($destination+'\') -or
   (Resolve-PluginForLaunch $offline).Path -ine $installed.Path){
    throw '隐私幕布安装身份错误。'
}
if(Should-LaunchAfterInstall $curtain){throw '安装或更新不能开启幕布。'}
foreach($ordinary in ($catalog.plugins | Where-Object id -cne 'privacy-curtain')){
    if((Get-PluginRoot $ordinary.id) -ne $PluginRoot){throw "Unexpected sibling path"}
    if(!(Should-LaunchAfterInstall $ordinary)){throw '原插件安装行为改变。'}
}
function Start-Process {
    param($FilePath,$ArgumentList,$WorkingDirectory,$WindowStyle,[switch]$PassThru)
    [pscustomobject]@{ Id=1; Path=$FilePath; Arguments=$ArgumentList }
}
$activation=Launch-InstalledPlugin $curtain
$settings=Launch-InstalledPlugin $curtain 'privacy-settings'
if($activation.Arguments -cne '--lock' -or $settings.Arguments -cne '--settings' -or
   $activation.Path -ine $installed.Path -or $settings.Path -ine $installed.Path){
    throw '隐私幕布启动和设置入口未正确区分。'
}
'PASS verified managed installation, no activation on update, left-click --lock, settings --settings'
