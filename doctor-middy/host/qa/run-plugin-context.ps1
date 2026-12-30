param([string]$PluginExe)
$ErrorActionPreference='Stop'
. "$PSScriptRoot\set-build-cache.ps1"
$source=Split-Path $PSScriptRoot -Parent;$workspace=$liteLaunchWorkspace
$build=Join-Path $liteLaunchBuildRoot 'plugin-context-qa';New-Item -ItemType Directory -Force -Path $build|Out-Null
$compiler=$liteLaunchCompiler
$rc=@('// Fixture resources','#pragma code_page(65001)')
foreach($pair in @(@(303,"$source\plugins\manager.ps1"),@(304,"$source\plugins\catalog.json"),@(305,"$source\update\ui.ps1"),@(110,"$source\plugins\renamer.ico"),@(111,"$source\plugins\cursor.ico"),@(112,"$source\..\plugins\privacy-curtain\1.0.13+13\assets\icon.ico"))){$rc+=($pair[0].ToString()+' RCDATA "'+$pair[1].Replace('\','\\')+'"')}
$rc|Set-Content -LiteralPath "$build\fixture.rc" -Encoding utf8
& $compiler rc /fo "$build\fixture.res" "$build\fixture.rc"
if($LASTEXITCODE -ne 0){throw 'Context fixture resources failed'}
& $compiler cc -target x86_64-windows-gnu -std=c11 -Os -municode "$PSScriptRoot\plugin_context_test.c" "$build\fixture.res" -o "$build\context-test.exe" -luser32 -lshell32 -lole32 -luuid -lversion -lbcrypt "$source\vendor\cjson\cJSON.c"
if($LASTEXITCODE -ne 0){throw 'Context fixture compilation failed'}
$owned=Join-Path $build ('LL_CONTEXT_QA_'+[guid]::NewGuid().ToString('N'))
& "$build\context-test.exe" $owned
if($LASTEXITCODE -ne 0){throw 'Context dispatch regression failed'}
if($PluginExe){
    # captureStart records the dispatch, no plugin or PowerShell child is run.
    $testDir=Join-Path $owned 'custom install'
    New-Item -ItemType Directory -Path $testDir | Out-Null
    $testApp=Join-Path $testDir 'MiddyDoctorC.exe'
    Copy-Item "$build\context-test.exe" $testApp
    . "$source\plugins\manager.ps1" -LibraryOnly -HostVersion $liteLaunchVersion -HostExecutable $testApp
    $builtin=Read-PluginCatalog (Get-Content "$source\plugins\catalog.json" -Raw | ConvertFrom-Json)
    $item=$builtin.plugins | Where-Object id -ceq 'privacy-curtain'
    Install-PluginBinary $PluginExe $item
    $plugin=Get-InstalledPlugin $item
    $record="$testDir\Plugins\privacy-curtain\installed.json"
    function Test-CurtainDispatch([string]$Mode,[string]$Cache){
        $profile=Join-Path $owned ([guid]::NewGuid().ToString('N'))
        if($Cache){
            $dir=New-Item -ItemType Directory -Path "$profile\MiddyDoctorC\Plugins" -Force
            $Cache | Set-Content -LiteralPath "$dir\catalog-cache.json" -Encoding utf8
        }
        & $testApp $profile $Mode
        if($LASTEXITCODE){throw "Privacy dispatch failed $Mode"}
    }
    Test-CurtainDispatch direct
    $cache=Get-Content "$source\plugins\catalog.json" -Raw | ConvertFrom-Json
    $cached=$cache.plugins | Where-Object id -ceq 'privacy-curtain'
    Test-CurtainDispatch direct ($cache|ConvertTo-Json -Depth 10)
    $cached.version='1.0.12'
    Test-CurtainDispatch direct ($cache|ConvertTo-Json -Depth 10)
    $cached.version='99.0.0'
    Test-CurtainDispatch fallback ($cache|ConvertTo-Json -Depth 10)
    $cached.version=$item.version
    $cached.sha256='0'*64
    Test-CurtainDispatch fallback ($cache|ConvertTo-Json -Depth 10)
    Test-CurtainDispatch fallback '{broken'
    foreach($field in 'version','minHostVersion','productName','sha256'){
        $bad=$plugin.Record.PSObject.Copy()
        $bad.$field=if($field -eq 'minHostVersion'){'99.0.0'}else{'invalid'}
        $bad|ConvertTo-Json|Set-Content $record
        Test-CurtainDispatch fallback
    }
    $plugin.Record|ConvertTo-Json|Set-Content $record
    [IO.File]::AppendAllText($plugin.Path,'modified')
    Test-CurtainDispatch fallback
}
