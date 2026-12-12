param([switch]$Online)
. "$PSScriptRoot\..\build-paths.ps1"
$ErrorActionPreference='Stop'
$source=Split-Path $PSScriptRoot -Parent
$workspace=$liteLaunchWorkspace
$out=Join-Path $workspace 'output\MiddyDoctorC\1.2.0+36'
. "$source\update\github-update.ps1" -LibraryOnly
if($Online){
 [Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12
 $releases=Invoke-RestMethod -Uri (Get-OfficialReleaseEndpoint) -Headers @{'User-Agent'='MiddyDoctorC-Updater-QA';Accept='application/vnd.github+json'} -TimeoutSec 25
 $release=Select-HostRelease $releases
}else{
 $tag='middydoctorc-v'+$liteLaunchDisplayVersion
 $name='MiddyDoctorC-Setup-'+$liteLaunchVersion+'-x64.exe'
 $file=Get-Item -LiteralPath (Join-Path $out $name)
 $asset=[pscustomobject]@{
  name=$name;state='uploaded';size=$file.Length;digest=('sha256:'+(Get-FileHash $file.FullName).Hash)
  browser_download_url=('https://github.com/'+(Get-OfficialRepository)+'/releases/download/'+[uri]::EscapeDataString($tag)+'/'+$name)
 }
 $release=[pscustomobject]@{tag_name=$tag;assets=@($asset);draft=$false;prerelease=$false}
}
# The exact 1.0.21 asset predicate that caused the reported error.
$legacyAssets=@($release.assets|Where-Object {$_.name -ceq 'MiddyDoctorC.exe' -and $_.state -eq 'uploaded'})
if($legacyAssets.Count -ne 0){throw 'Legacy failure fixture changed'}
'PASS legacy 1.0.21 predicate reproduced missing MiddyDoctorC.exe against installer-only release'
$plan=Get-UpdatePlan $release 'ccl4-56-23-5/DoctorC' '1.0.21'
if(-not $plan.UpdateAvailable -or $plan.Asset.Name -notlike 'MiddyDoctorC-Setup-*-x64.exe'){throw 'Installer migration failed'}
'PASS same real release resolves verified Setup for legacy and installer hosts'
$plan24=Get-UpdatePlan $release 'ccl4-56-23-5/DoctorC' '1.0.24'
if($plan24.Asset.Name -ne $plan.Asset.Name){throw 'Previous host migration differs'}
$downloadValidated=$false
if($Online){
 $dir=Join-Path $workspace '.cache\MiddyDoctorC\1.2.0+36\online-update'
 New-Item -ItemType Directory -Force -Path $dir|Out-Null
 $path=Join-Path $dir $plan.Asset.Name
 Invoke-WebRequest -UseBasicParsing -Uri $plan.Asset.Url -OutFile $path -TimeoutSec 90 -Headers @{'User-Agent'='MiddyDoctorC-Updater-QA'}
 Assert-Download $path $plan.Asset
 $downloadValidated=$true
 'PASS actual production installer downloaded and product/version/size/SHA-256 validated without execution'
}
$recordName=if($Online){'online-update-verification.json'}else{'production-fixture-verification.json'}
@{checkedUtc=[datetime]::UtcNow.ToString('o');release=$release.tag_name;liveMetadataFetched=[bool]$Online;legacyMissingExeReproduced=$true;newUpdaterChoosesSetup=$true;previousHostChoosesSetup=$true;actualInstallerDownloadedAndValidated=$downloadValidated;installerExecuted=$false}|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $out $recordName) -Encoding UTF8
