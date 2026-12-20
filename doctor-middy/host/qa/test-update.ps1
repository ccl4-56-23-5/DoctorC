. "$PSScriptRoot\..\build-paths.ps1"
$ErrorActionPreference='Stop'
$source=Split-Path -Parent $PSScriptRoot
. "$source\update\github-update.ps1" -LibraryOnly
$workspace=$liteLaunchWorkspace
$setup=Join-Path $workspace 'output\MiddyDoctorC\1.2.0+36\MiddyDoctorC-Setup-1.2.0-x64.exe'
$script:checks=0
function Check($Value,[string]$Name){if(-not $Value){throw "FAIL $Name"};$script:checks++;"PASS $Name"}
function Reject([scriptblock]$Action,[string]$Name){$caught=$false;try{& $Action|Out-Null}catch{$caught=$true};Check $caught $Name}
Check ((Resolve-Repository 'https://github.com/ccl4-56-23-5/DoctorC/') -eq 'ccl4-56-23-5/DoctorC') 'GitHub project URL normalized'
Check ((Resolve-Repository 'ccl4-56-23-5/DoctorC.git') -eq 'ccl4-56-23-5/DoctorC') 'owner repo and git suffix accepted'
Check ((Get-OfficialRepository) -ceq 'ccl4-56-23-5/DoctorC') 'official repository fixed'
Check ((Get-OfficialReleaseEndpoint) -ceq 'https://api.github.com/repos/ccl4-56-23-5/DoctorC/releases?per_page=100') 'official release endpoint fixed'
Reject {Resolve-Repository 'other/repo'} 'another GitHub repository rejected'
Reject {Resolve-Repository 'https://example.com/owner/repo'} 'foreign project host rejected'
Reject {Resolve-Repository 'https://github.com/owner/repo?token=anything'} 'query credentials not accepted'
Reject {Resolve-Repository 'owner/..'} 'invalid repository path rejected'
Check ((Get-StableVersion 'v1.2.0') -eq [version]'1.2.0.0') 'stable version normalization'
Reject {Get-StableVersion 'v1.2.0-beta'} 'prerelease version rejected'
$file=Get-Item -LiteralPath $setup;$hash=(Get-FileHash -LiteralPath $setup).Hash
Check ((Get-UpdateFileHash $setup) -eq $hash) 'runtime SHA-256 works without Get-FileHash cmdlet'
$release=[pscustomobject]@{tag_name='middydoctorc-v1.2.0+36';draft=$false;prerelease=$false;assets=@([pscustomobject]@{name='MiddyDoctorC-Setup-1.2.0-x64.exe';state='uploaded';size=$file.Length;digest=('sha256:'+$hash);browser_download_url='https://github.com/ccl4-56-23-5/DoctorC/releases/download/middydoctorc-v1.2.0%2B36/MiddyDoctorC-Setup-1.2.0-x64.exe'})}
$published=Get-Content -LiteralPath "$PSScriptRoot\production-release-1.2.0.json" -Raw | ConvertFrom-Json
$publishedPlan=Get-UpdatePlan $published (Get-OfficialRepository) '1.1.3'
Check ($publishedPlan.UpdateAvailable -and $publishedPlan.Asset.Url -ceq $published.assets[0].browser_download_url) 'DoctorC release snapshot resolves the published installer URL'
$foreign=[pscustomobject]@{tag_name='mookdoctorc-v9.0.0+4'}
$component=[pscustomobject]@{tag_name='middydoctorc-privacy-curtain-v9.0.0'}
$preview=[pscustomobject]@{tag_name='middydoctorc-v9.0.0+8';prerelease=$true}
Check ((Select-HostRelease @($foreign,$component,$preview,$release)).tag_name -eq $release.tag_name) 'shared repository selects only the host stable release'
Reject {Select-HostRelease @($foreign,$component,$preview)} 'no cross-product fallback'
$asset=Get-ReleaseAsset $release 'ccl4-56-23-5/DoctorC';Assert-Download $setup $asset
Check ($asset.Name -eq 'MiddyDoctorC-Setup-1.2.0-x64.exe') 'installer asset selected and fully validated'
$release.assets[0].name='MiddyDoctorC.exe';Reject {Get-ReleaseAsset $release 'ccl4-56-23-5/DoctorC'} 'portable EXE never selected';$release.assets[0].name=$asset.Name
$release.draft=$true;Reject {Get-ReleaseAsset $release 'ccl4-56-23-5/DoctorC'} 'draft release rejected';$release.draft=$false
$release.prerelease=$true;Reject {Get-ReleaseAsset $release 'ccl4-56-23-5/DoctorC'} 'prerelease release rejected';$release.prerelease=$false
$release.assets[0].digest='';Reject {Get-ReleaseAsset $release 'ccl4-56-23-5/DoctorC'} 'missing digest rejected';$release.assets[0].digest='sha256:'+$hash
$release.assets[0].browser_download_url='https://github.com/other/repo/releases/download/middydoctorc-v1.2.0%2B36/'+$asset.Name;Reject {Get-ReleaseAsset $release 'ccl4-56-23-5/DoctorC'} 'installer from another repo rejected'
$asset.SHA256='0'*64;Reject {Assert-Download $setup $asset} 'modified installer rejected';$asset.SHA256=$hash
$asset.Version=[version]'2.0.0.0';Reject {Assert-Download $setup $asset} 'wrong installer version rejected';$asset.Version=[version]'1.2.0.0'
$release.assets[0].browser_download_url=$asset.Url
$plan=Get-UpdatePlan $release 'ccl4-56-23-5/DoctorC' '1.0.21'
Check ($plan.UpdateAvailable -and $plan.Asset.Name -eq $asset.Name) 'legacy host resolves installer without requiring MiddyDoctorC.exe'
$plan=Get-UpdatePlan $release 'ccl4-56-23-5/DoctorC' '1.0.25'
Check ($plan.UpdateAvailable -and $plan.Version -eq [version]'1.2.0.0') 'previous installer host resolves newer release'
$release.assets=@()
Check (-not (Get-UpdatePlan $release 'ccl4-56-23-5/DoctorC' '1.2.0').UpdateAvailable) 'same version does not require an unused asset'
Check (-not (Get-UpdatePlan $release 'ccl4-56-23-5/DoctorC' '2.0.0').UpdateAvailable) 'newer installed version is not downgraded'
Reject {Get-UpdatePlan $release 'ccl4-56-23-5/DoctorC' '1.0.25'} 'newer release without installer is rejected'
$release.assets=@([pscustomobject]@{name=$asset.Name;state='uploaded';size=$file.Length;digest=('sha256:'+$hash);browser_download_url=$asset.Url})
$release.assets+= $release.assets[0]
Reject {Get-UpdatePlan $release 'ccl4-56-23-5/DoctorC' '1.0.25'} 'duplicate installer assets rejected'
$release.assets=@($release.assets[0])
$plugin=[pscustomobject]@{name='MiddyDoctorC-Plugin-CursorSwitcher-1.0.1-x64.exe';state='uploaded'}
$portable=[pscustomobject]@{name='MiddyDoctorC.exe';state='uploaded'}
$release.assets=@($plugin,$portable,$release.assets[0])
Check ((Get-UpdatePlan $release 'ccl4-56-23-5/DoctorC' '1.0.25').Asset.Name -eq $asset.Name) 'plugin and portable attachments cannot replace host installer'
$release.assets[2].state='new'
Reject {Get-UpdatePlan $release 'ccl4-56-23-5/DoctorC' '1.0.25'} 'incomplete asset upload rejected'
$release.assets[2].state='uploaded'
$release.assets[2].size=1
Reject {Get-UpdatePlan $release 'ccl4-56-23-5/DoctorC' '1.0.25'} 'abnormal installer size rejected'
$release.assets[2].size=$file.Length
$release.draft=$true
Reject {Get-UpdatePlan $release 'ccl4-56-23-5/DoctorC' '1.2.0'} 'draft rejected even for equal version'
$release.draft=$false
$args=Get-SetupArguments 'D:\Applications With Spaces\LiteLaunch\MiddyDoctorC.exe' $true
Check ($args.Contains('/DIR="D:\Applications With Spaces\LiteLaunch"')) 'existing install directory correctly quoted'
Check ($args.Contains('/MERGETASKS="autostart"')) 'enabled startup retained in wizard'
Check ((Get-SetupArguments 'D:\Apps\LiteLaunch\MiddyDoctorC.exe' $false).Contains('/MERGETASKS="!autostart"')) 'disabled startup retained in wizard'
Check ($args -notmatch 'VERYSILENT|SUPPRESSMSGBOXES|FORCECLOSE|/SILENT') 'normal visible wizard requires user interaction'
Reject {Get-SetupArguments 'D:\MiddyDoctorC.exe' $false} 'disk-root installation target rejected'
$tokens=$null;$errors=$null;[void][Management.Automation.Language.Parser]::ParseFile("$source\update\github-update.ps1",[ref]$tokens,[ref]$errors);Check ($errors.Count -eq 0) 'updater PowerShell parses cleanly'
$updater=[IO.File]::ReadAllText("$source\update\github-update.ps1")
Check ($updater -notmatch 'update-settings\.json|RepositoryUrl') 'legacy custom repository configuration ignored'
Check ($updater -notmatch 'Windows\.Forms\.TextBox|YesNo|DialogResult') 'repository and update confirmation controls absent'
Check ($updater -match 'Assert-Download \$download \$asset' -and $updater -match 'Start-Process -FilePath \$download') 'validated installer opens from the direct update action'
Check ($updater -match 'Set-LiteLaunchUpdateState \$view \$CurrentVersion \$latest' -and $updater -notmatch 'timer.Interval=1800') 'version result stays available for reading'
"RESULT checks=$script:checks failures=0"
