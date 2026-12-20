$ErrorActionPreference='Stop'
. "$PSScriptRoot\set-build-cache.ps1"
$work=Join-Path $liteLaunchBuildRoot ('profile-qa-'+[guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $work | Out-Null
$exe="$work\check.exe"
& $liteLaunchCompiler cc -target x86_64-windows-gnu -std=c11 -Os -municode "$PSScriptRoot\test-data-paths.c" -o $exe -lshell32
if($LASTEXITCODE){throw 'Compile failed'}
function Verify-Migration([int]$Expected,[string]$Scenario){
 & $exe $work
 if($LASTEXITCODE -ne $Expected){throw $Scenario}
 "PASS $Scenario"
}
$old="$work\LiteLaunch";$new="$work\MiddyDoctorC"
Verify-Migration 0 'fresh install'
New-Item -ItemType Directory -Path "$old\PrivacyCurtain","$old\Plugins","$old\Rename"|Out-Null
$data=@{}
foreach($name in 'LiteLaunch.ini','LiteLaunch.ini.bak','LiteLaunch.initial.ini','plugins.ini','PrivacyCurtain\password.dpapi','Rename\settings.ini','Plugins\catalog-cache.json'){
 [IO.File]::WriteAllBytes("$old\$name",[guid]::NewGuid().ToByteArray())
 $data[$name.Replace('LiteLaunch','MiddyDoctorC')]=(Get-FileHash -LiteralPath "$old\$name").Hash
}
New-Item -ItemType File -Path "$old\MiddyDoctorC.ini"|Out-Null
Verify-Migration 1 'file conflict'
if(!(Test-Path "$old\LiteLaunch.ini")){throw 'source changed'}
Rename-Item -LiteralPath "$old\MiddyDoctorC.ini" -NewName 'marker'
Verify-Migration 0 'upgrade'
if(Test-Path $old){throw 'old directory remains'}
Verify-Migration 0 'repeat startup'
Rename-Item -LiteralPath "$new\MiddyDoctorC.ini.bak" -NewName 'LiteLaunch.ini.bak'
Verify-Migration 0 'resume partial migration'
New-Item -ItemType Directory -Path $old|Out-Null
Verify-Migration 1 'two directories'
Rename-Item -LiteralPath $old -NewName 'retired'
New-Item -ItemType Junction -Path $old -Target "$work\retired"|Out-Null
Verify-Migration 1 'junction rejected'
[IO.Directory]::Delete($old)
foreach($name in $data.Keys){if((Get-FileHash -LiteralPath "$new\$name").Hash -ne $data[$name]){throw $name}}
"PASS all fixture bytes preserved"
