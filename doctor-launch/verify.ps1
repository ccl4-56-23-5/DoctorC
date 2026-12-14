param([string]$FixturePath)

$ErrorActionPreference = 'Stop'
$workspace = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..')).Path
$fixture = if ($FixturePath) { [IO.Path]::GetFullPath($FixturePath) } elseif (Test-Path -LiteralPath (Join-Path $PSScriptRoot '.build\LaunchDoctorCFixture.exe')) { Join-Path $PSScriptRoot '.build\LaunchDoctorCFixture.exe' } else { Join-Path $workspace '.cache\LaunchDoctorC\0.1.9beta+10\LaunchDoctorCFixture.exe' }
$fixtureRoot = Join-Path $env:LOCALAPPDATA 'StartupRelayFixture'
$folder = Join-Path $fixtureRoot Startup
$run = 'HKCU:\Software\StartupRelayFixtureRun'
$approved = 'HKCU:\Software\StartupRelayFixtureApproved\Run'
$settings = 'HKCU:\Software\StartupRelayFixture'
$sid = [System.Security.Principal.WindowsIdentity]::GetCurrent().User.Value
$task = "StartupRelayFixture-$sid"
$external = "StartupRelayFixture-LiteLaunch-$sid"
$marker = Join-Path $folder 'order.txt'
$background = $null

function Assert($Condition, [string]$Message) {
    if (!$Condition) { throw $Message }
}

function Invoke-Fixture([string]$Arguments, [int]$Expected = 0) {
    $app = Start-Process -FilePath $fixture -ArgumentList $Arguments -WindowStyle Hidden -Wait -PassThru
    Assert ($app.ExitCode -eq $Expected) "$Arguments returned $($app.ExitCode), expected $Expected"
}

function Set-Run([string]$Name, [string]$Value, [string]$Type = 'String') {
    New-ItemProperty -LiteralPath $run -Name $Name -Value $Value -PropertyType $Type -Force | Out-Null
}

function Assert-Run([string]$Name, [bool]$Exists) {
    $entry = Get-ItemProperty -LiteralPath $run -Name $Name -ErrorAction SilentlyContinue
    Assert (($null -ne $entry) -eq $Exists) "Unexpected source registry state for $Name"
}

Assert (Test-Path -LiteralPath $fixture) 'Build the fixture with build.ps1 -Fixture first'
Assert (!(Test-Path -LiteralPath $fixtureRoot)) 'Fixture directory already exists'
foreach ($key in @($run, 'HKCU:\Software\StartupRelayFixtureApproved', $settings)) {
    Assert (!(Test-Path -LiteralPath $key)) "Fixture key already exists: $key"
}
Assert (!(Get-ScheduledTask -TaskName $task -ErrorAction SilentlyContinue)) 'Fixture task already exists'
Assert (!(Get-ScheduledTask -TaskName $external -ErrorAction SilentlyContinue)) 'External fixture task already exists'

$upgradeRoot = Join-Path $fixtureRoot 'Program Files\MI\HyperConnect'
$old = Join-Path $upgradeRoot '2.0.4.577\hyperConnect.exe'
$new = Join-Path $upgradeRoot '2.0.6.644\hyperConnect.exe'
try {
    New-Item -ItemType Directory -Path $folder -Force | Out-Null
    New-Item -Path $run, $approved -Force | Out-Null
    $first = '%SystemRoot%\System32\cmd.exe /d /c echo A>>"' + $marker + '"'
    $broken = '"C:\StartupRelayFixture-Missing\NeverExists.exe"'
    $externalExe = Join-Path $folder 'LiteLaunch.exe'
    Copy-Item -LiteralPath "$env:SystemRoot\System32\cmd.exe" -Destination $externalExe
    $link = Join-Path $folder 'B.lnk'
    Set-Run A $first ExpandString
    Set-Run Disabled $broken
    Set-Run Missing $broken
    Set-Run Broken '"StartupRelayFixtureMissingExecutable.exe"'
    Set-Run LiteLaunch-AutoStart ('"' + $externalExe + '" --hidden')
    New-ItemProperty -LiteralPath $approved -Name Disabled -PropertyType Binary -Value ([byte[]](3,0,0,0,0,0,0,0,0,0,0,0)) | Out-Null
    $shell = New-Object -ComObject WScript.Shell
    $shortcut = $shell.CreateShortcut($link)
    $shortcut.TargetPath = "$env:SystemRoot\System32\cmd.exe"
    $shortcut.Arguments = '/d /c echo B>>"' + $marker + '"'
    $shortcut.WorkingDirectory = $folder
    $shortcut.WindowStyle = 7
    $shortcut.IconLocation = "$env:SystemRoot\System32\shell32.dll,0"
    $shortcut.Save()
    $linkHash = (Get-FileHash -LiteralPath $link).Hash
    $parkedLink = Join-Path $folder 'Parked.lnk'
    Copy-Item -LiteralPath $link -Destination $parkedLink
    $parkedCommand = $first -replace 'echo A', 'echo P'
    Set-Run Parked $parkedCommand ExpandString
    Set-Run Recover $parkedCommand ExpandString
    Set-Run NativeSwitch $parkedCommand ExpandString
    Set-Run CleanMissing $broken

    Invoke-Fixture '--register'
    Invoke-Fixture '--test-resize'
    $machineRun = "$settings\MachineRun32"
    $machineApproval = 'HKCU:\Software\StartupRelayFixtureApproved\Run32'
    New-Item -Path $machineRun,$machineApproval -Force | Out-Null
    New-ItemProperty -LiteralPath $machineRun -Name 'System fixture' -Value ('"'+$fixture+'"') | Out-Null
    Invoke-Fixture '--system-startup 3 off "System fixture"'
    Assert ((Get-ItemPropertyValue -LiteralPath $machineApproval -Name 'System fixture')[0] -eq 3) 'System helper did not disable the Run32 item'
    Invoke-Fixture '--system-startup 3 on "System fixture"'
    Assert ((Get-ItemPropertyValue -LiteralPath $machineApproval -Name 'System fixture')[0] -eq 2) 'System helper did not enable the Run32 item'
    Invoke-Fixture '--system-startup 0 off "System fixture"' 1
    Invoke-Fixture '--system-startup 3 off "Unknown system item"' 5
    foreach ($case in @(
        @{Name='System fixture'; Approval=$machineApproval; Path=$machineRun},
        @{Name='NativeSwitch'; Approval=$approved; Path=$run},
        @{Name='Parked.lnk'; Approval='HKCU:\Software\StartupRelayFixtureApproved\StartupFolder'; Link=$parkedLink}
    )) {
        $name=$case.Name
        foreach ($mode in 'delay','disabled','delay','native','disabled','native','delay','native') {
            Invoke-Fixture "--test-mode $mode `"$name`""
            $nativeState=Get-ItemPropertyValue -LiteralPath $case.Approval -Name $name
            Assert ($nativeState[0] -eq $(if ($mode -eq 'native') { 2 } else { 3 })) "Wrong native state for $name / $mode"
            $queueRecord=Get-ChildItem -LiteralPath "$settings\Items" | ForEach-Object { Get-ItemProperty -LiteralPath $_.PSPath } |
                Where-Object { $_.Mode -eq 4 -and $_.Name -eq $name }
            Assert (([bool]$queueRecord) -eq ($mode -eq 'delay')) "Wrong delayed record for $name / $mode"
            if ($case.Link) { Assert ((Get-FileHash -LiteralPath $case.Link).Hash -eq $linkHash) 'Original shortcut changed during mode switch' }
            else { Assert ($null -ne (Get-Item -LiteralPath $case.Path).GetValue($name)) 'Original Run value disappeared during mode switch' }
        }
    }
    $systemMarker=Join-Path $folder 'system-run.txt'
    $systemCommand='"'+$env:SystemRoot+'\System32\cmd.exe" /d /c echo system>>"'+$systemMarker+'"'
    New-ItemProperty -LiteralPath $machineRun -Name 'System fixture' -Value $systemCommand -Force | Out-Null
    Invoke-Fixture '--test-mode delay "System fixture"'
    Invoke-Fixture '--run'
    $deadline=[Diagnostics.Stopwatch]::StartNew()
    while (!(Test-Path -LiteralPath $systemMarker) -and $deadline.Elapsed.TotalSeconds -lt 5) { Start-Sleep -Milliseconds 100 }
    Assert ((Get-Content -LiteralPath $systemMarker) -eq 'system') 'The retained, Windows-disabled Run32 item did not run from the delay queue'
    Invoke-Fixture '--test-mode native "System fixture"'
    Invoke-Fixture '--test-reset-run'
    Remove-Item -LiteralPath $systemMarker
    Invoke-Fixture '--test-windows-off NativeSwitch'
    Assert-Run NativeSwitch $true
    $nativeDisabled = Get-ItemPropertyValue -LiteralPath $approved -Name NativeSwitch
    Assert ($nativeDisabled.Length -eq 12 -and $nativeDisabled[0] -eq 3 -and
        [BitConverter]::ToInt64($nativeDisabled,4) -gt 0) 'Windows disable record is invalid'
    Invoke-Fixture '--test-windows-on NativeSwitch'
    Assert-Run NativeSwitch $true
    $nativeEnabled = Get-ItemPropertyValue -LiteralPath $approved -Name NativeSwitch
    Assert ($nativeEnabled.Length -eq 12 -and $nativeEnabled[0] -eq 2 -and
        [BitConverter]::ToInt64($nativeEnabled,4) -eq 0) 'Windows enable record is invalid'
    Invoke-Fixture '--test-windows-off Parked.lnk'
    Assert (Test-Path -LiteralPath $parkedLink) 'Native disable deleted the original shortcut'
    $linkApproval = 'HKCU:\Software\StartupRelayFixtureApproved\StartupFolder'
    Assert ((Get-ItemPropertyValue -LiteralPath $linkApproval -Name 'Parked.lnk')[0] -eq 3) 'Wrong shortcut approval category'
    Invoke-Fixture '--test-windows-on Parked.lnk'
    Assert ((Get-ItemPropertyValue -LiteralPath $linkApproval -Name 'Parked.lnk')[0] -eq 2) 'Shortcut was not re-enabled'
    Invoke-Fixture '--test-clean NativeSwitch' 24
    Invoke-Fixture '--test-clean CleanMissing'
    Assert-Run CleanMissing $false
    Assert ((Get-ItemPropertyValue -LiteralPath "$settings\Removed\1" -Name Command) -ceq $broken) 'Missing cleanup backup'
    Invoke-Fixture '--test-block Parked'
    Invoke-Fixture '--test-block Parked.lnk'
    Invoke-Fixture '--test-block Recover'
    Assert-Run Parked $false
    Assert (!(Test-Path -LiteralPath $parkedLink)) 'Disabled shortcut remained in Startup'
    Set-Run Parked $parkedCommand ExpandString
    Invoke-Fixture '--test-scan'
    Assert-Run Parked $false
    Invoke-Fixture '--test-restore Recover'
    Assert-Run Recover $true
    Assert-Run NativeSwitch $true
    $trigger = (Get-ScheduledTask -TaskName $task).Triggers[0]
    Assert ($trigger.Delay -eq 'PT30S') "Default trigger delay: $($trigger.Delay)"
    Invoke-Fixture '--test-scan'
    Assert-Run A $true
    Invoke-Fixture '--test-icon A'
    Invoke-Fixture '--test-icon B.lnk'
    Invoke-Fixture '--test-icon Missing' 19
    Invoke-Fixture '--test-take Missing' 14
    $taskXml = @"
<?xml version="1.0" encoding="UTF-16"?>
<Task version="1.2" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">
  <RegistrationInfo><Author>LiteLaunch</Author></RegistrationInfo>
  <Triggers><LogonTrigger><UserId>$sid</UserId></LogonTrigger></Triggers>
  <Principals><Principal id="Author"><UserId>$sid</UserId><LogonType>InteractiveToken</LogonType></Principal></Principals>
  <Actions Context="Author"><Exec><Command>$externalExe</Command><Arguments>--hidden</Arguments></Exec></Actions>
</Task>
"@
    Register-ScheduledTask -TaskName $external -Xml $taskXml | Out-Null
    Invoke-Fixture '--test-take LiteLaunch-AutoStart' 14
    Invoke-Fixture '--test-config 30 3 1'
    Invoke-Fixture '--test-scan'
    Assert-Run A $false
    Assert-Run Disabled $true
    Assert-Run Missing $true
    Assert-Run Broken $false
    Assert-Run LiteLaunch-AutoStart $true
    Disable-ScheduledTask -TaskName $external | Out-Null
    Invoke-Fixture '--test-take LiteLaunch-AutoStart'
    Assert-Run LiteLaunch-AutoStart $false
    Enable-ScheduledTask -TaskName $external | Out-Null
    Set-Run LiteLaunch-AutoStart ('"' + $externalExe + '" --hidden')
    Invoke-Fixture '--test-scan'
    Assert-Run LiteLaunch-AutoStart $true
    Assert (!(Test-Path -LiteralPath $link)) 'Original shortcut was not taken over'
    Assert-Run Recover $true
    Invoke-Fixture '--test-park A'
    Invoke-Fixture '--test-resume A'
    Invoke-Fixture '--test-icon A'
    Invoke-Fixture '--test-icon B.lnk'
    Invoke-Fixture '--test-up B.lnk'
    Invoke-Fixture '--test-up B.lnk'
    $console = "$env:SystemRoot\System32\cmd.exe"
    $backgroundInfo = [Diagnostics.ProcessStartInfo]::new($console, '/d /c ping -n 95 127.0.0.1 >nul')
    $backgroundInfo.UseShellExecute = $false
    $backgroundInfo.CreateNoWindow = $true
    $background = [Diagnostics.Process]::Start($backgroundInfo)
    Set-Run AlreadyRunning ('"' + $console + '"')
    Invoke-Fixture '--test-take AlreadyRunning'
    Set-Run NativeBlocked ($first -replace 'echo A', 'echo X') ExpandString
    Invoke-Fixture '--test-take NativeBlocked'
    New-ItemProperty -LiteralPath $approved -Name NativeBlocked -PropertyType Binary -Value ([byte[]](3,0,0,0,0,0,0,0,0,0,0,0)) | Out-Null
    Set-Run New ($first -replace 'echo A', 'echo N') ExpandString

    $beforeRun = (Get-ScheduledTaskInfo -TaskName $task).LastRunTime
    Start-ScheduledTask -TaskName $task
    $timer = [System.Diagnostics.Stopwatch]::StartNew()
    $maximumPrivate = 0
    $maximumWorkingSet = 0
    $lines = @()
    $lastCount = 0
    $arrivals = @()
    do {
        $process = Get-Process -Name LaunchDoctorCFixture -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($process) {
            $maximumPrivate = [Math]::Max($maximumPrivate, $process.PrivateMemorySize64)
            $maximumWorkingSet = [Math]::Max($maximumWorkingSet, $process.WorkingSet64)
        }
        if (Test-Path -LiteralPath $marker) {
            $lines = @(Get-Content -LiteralPath $marker)
            if ($lines.Count -ne $lastCount) {
                $arrivals += $timer.Elapsed.TotalSeconds
                $lastCount = $lines.Count
            }
        }
        $summary = (Get-Item -LiteralPath $settings).GetValue('LastRun', '')
        $taskInfo = Get-ScheduledTaskInfo -TaskName $task
        $finished = !$process -and $summary -match '队列结束' -and
            $taskInfo.LastRunTime -gt $beforeRun -and $taskInfo.LastTaskResult -eq 0 -and
            (Get-ScheduledTask -TaskName $task).State -eq 'Ready'
        if ($finished) { break }
        Start-Sleep -Milliseconds 120
    } while ($timer.Elapsed.TotalSeconds -lt 20)
    $result = (Get-ScheduledTaskInfo -TaskName $task).LastTaskResult
    Assert ($finished -and !$process) "Worker did not exit after the queue. Task code: $result. Markers: $($lines -join ',')"
    Assert ($result -eq 0) "A handled application launch failure should not fail the scheduled action: $result"
    Assert (($lines -join ',') -eq 'B,A') "Unexpected launch order $($lines -join ',')"
    Assert ($arrivals.Count -eq 2 -and ($arrivals[1] - $arrivals[0]) -ge 2) "Unexpected launch timing ($($arrivals -join ', '))"
    Assert ((Get-ItemPropertyValue -LiteralPath $settings -Name LastRun) -match '已发起 2 项.*略过 3 项.*启动失败 1 项.*Win32 2') 'Worker summary is incorrect'
    Assert ($maximumPrivate -gt 0 -and $maximumWorkingSet -gt 0) 'Could not sample worker memory'

    Invoke-Fixture '--run'
    Assert-Run New $false
    Assert (((Get-Content -LiteralPath $marker) -join ',') -eq 'B,A') 'The same logon ran twice or ran a newly captured entry'
    Invoke-Fixture '--test-park New'
    Invoke-Fixture '--test-park AlreadyRunning'
    Invoke-Fixture '--test-config 30 7 1'
    Invoke-Fixture '--test-reset-run'
    Clear-Content -LiteralPath $marker
    Add-Type -TypeDefinition @'
using System.Runtime.InteropServices;
public static class LaunchDoctorCTest {
    [DllImport("kernel32.dll", SetLastError=true)]
    public static extern bool TerminateProcess(System.IntPtr process, uint code);
}
'@
    $retryPolicy = (Get-ScheduledTask -TaskName $task).Settings
    Assert ($retryPolicy.RestartCount -eq 1 -and $retryPolicy.RestartInterval -eq 'PT1M') 'Scheduler recovery settings do not match'
    Start-ScheduledTask -TaskName $task
    $interruptionWatch=[Diagnostics.Stopwatch]::StartNew()
    do {
        Start-Sleep -Milliseconds 100
        $interruptionLines=@(Get-Content -LiteralPath $marker)
    } while (!$interruptionLines.Count -and $interruptionWatch.Elapsed.TotalSeconds -lt 15)
    Assert (($interruptionLines -join ',') -eq 'B') 'First launch did not reach the recovery fixture'
    $workerMetadata=Get-CimInstance Win32_Process -Filter "Name='LaunchDoctorCFixture.exe'" |
        Where-Object { $_.ExecutablePath -eq $fixture -and $_.CommandLine -match ' --worker$' } |
        Select-Object -First 1
    Assert $workerMetadata 'Could not identify the isolated worker child'
    $worker=Get-Process -Id $workerMetadata.ProcessId
    Assert ($worker -and [LaunchDoctorCTest]::TerminateProcess($worker.Handle,[uint32]3221225786)) 'Could not interrupt the isolated worker'
    Assert ($worker.WaitForExit(5000)) 'Interrupted process did not exit'
    $progress=(Get-ItemPropertyValue -LiteralPath $settings -Name RunCheckpoint) -split ([string][char]9)
    Assert ($progress[3] -eq 'B.lnk') 'The interrupted run did not preserve the last processed item'
    Invoke-Fixture '--test-observe-run'
    Assert ((Get-ItemPropertyValue -LiteralPath $settings -Name LastRun) -match '(上次队列未完成|正在执行).*已发起 1 项') 'The current progress cannot be read after interruption'
    $recoveryClock=[Diagnostics.Stopwatch]::StartNew()
    do {
        Start-Sleep -Milliseconds 350
        $recovered=@(Get-Content -LiteralPath $marker)
    } while ($recovered.Count -lt 2 -and $recoveryClock.Elapsed.TotalSeconds -lt 20)
    $autoRecovery=$recovered.Count -eq 2
    Assert $autoRecovery 'The scheduled supervisor did not resume the interrupted queue'
    Assert ($recoveryClock.Elapsed.TotalSeconds -ge 5) 'Recovery bypassed the configured launch gap'
    $recoveryDeadline=[Diagnostics.Stopwatch]::StartNew()
    do {
        Start-Sleep -Milliseconds 250
        $recovered=@(Get-Content -LiteralPath $marker)
        $finalSummary=Get-ItemPropertyValue -LiteralPath $settings -Name LastRun
        $finished=$finalSummary -match '队列结束.*已发起 2 项.*续跑 1 次.*0xC000013A'
    } while (!$finished -and $recoveryDeadline.Elapsed.TotalSeconds -lt 20)
    Assert ($finished -and ($recovered -join ',') -eq 'B,A') "Recovery did not continue exactly once. Markers: $($recovered -join ','); State: $((Get-ScheduledTask -TaskName $task).State); Code: $((Get-ScheduledTaskInfo -TaskName $task).LastTaskResult)"
    Invoke-Fixture '--test-restore A'
    Invoke-Fixture '--test-scan'
    Assert-Run A $true
    $registry = Get-Item -LiteralPath $run
    Assert ($registry.GetValueKind('A') -eq 'ExpandString') 'Registry value type was not restored'
    Assert ($registry.GetValue('A', '', 'DoNotExpandEnvironmentNames') -ceq $first) 'Raw registry command was not restored'
    foreach ($path in @($old,$new)) {
        New-Item -ItemType Directory -Path (Split-Path $path) -Force | Out-Null
        Copy-Item "$env:SystemRoot\System32\cmd.exe" $path
    }
    $name = 'com.xiaomi.hyperConnect'
    $argsText = ' --auto-launched'
    Set-Run $name ($old+$argsText)
    Invoke-Fixture "--test-take $name"
    $slot = Get-ChildItem "$settings\Items" | Where-Object { $_.GetValue('Name') -eq $name }
    $rank = $slot.GetValue('Rank')
    Set-Run $name ($new+' --changed')
    Invoke-Fixture '--register'
    Assert-Run $name $true
    Assert ($slot.GetValue('Command') -eq ($old+$argsText)) 'Changed arguments were accepted'
    Remove-Item -LiteralPath $old
    Set-Run $name ($new+$argsText)
    Invoke-Fixture '--register'
    Assert-Run $name $false
    Assert ($slot.GetValue('Command') -eq ($new+$argsText) -and $slot.GetValue('Rank') -eq $rank) 'Upgrade lost rank or command'
    Copy-Item $new $old
    Set-Run $name ($old+$argsText)
    Invoke-Fixture '--register'
    Assert-Run $name $true
    Assert ($slot.GetValue('Command') -eq ($new+$argsText)) 'Downgrade accepted'
    Remove-ItemProperty $run $name
    $launchArgs = ' /d /c echo upgraded>>"'+$marker+'"'
    Set-Run Retained ('"'+$old+'"'+$launchArgs)
    Invoke-Fixture '--test-mode delay Retained'
    Set-Run Retained ($new+$launchArgs)
    Invoke-Fixture '--test-park com.xiaomi.hyperConnect'
    Invoke-Fixture '--test-config 30 0 0'
    Invoke-Fixture '--test-reset-run'
    Invoke-Fixture '--run'
    Assert (@(Get-Content $marker | Where-Object { $_ -eq 'upgraded' }).Count -eq 1) 'Updated program did not run exactly once'
    $retained = Get-ChildItem "$settings\Items" | Where-Object { $_.GetValue('Name') -eq 'Retained' }
    Assert ($retained.GetValue('Command') -eq ($new+$launchArgs)) 'Retained command stale'
    Assert-Run Retained $true
    Invoke-Fixture '--unregister'
    Assert ($registry.GetValue($name) -ceq ($new+$argsText)) 'Uninstall restored obsolete command'
    Assert ($registry.GetValue('Retained') -ceq ($new+$launchArgs)) 'Retained upgrade lost'
    Assert-Run Missing $true
    Assert-Run New $true
    Assert-Run Parked $true
    Assert ((Get-FileHash -LiteralPath $parkedLink).Hash -eq $linkHash) 'Disabled shortcut was not restored intact'
    Assert ((Get-FileHash -LiteralPath $link).Hash -eq $linkHash) 'Shortcut contents changed during restore'
    Assert (!(Test-Path -LiteralPath $settings)) 'Fixture app settings remain after unregister'
    Assert (!(Get-ScheduledTask -TaskName $task -ErrorAction SilentlyContinue)) 'Fixture task remains after unregister'
    [pscustomobject]@{
        Queue = ($lines -join ',')
        LaunchGapSeconds = [Math]::Round(($arrivals[1] - $arrivals[0]), 2)
        PrivateMiB = [Math]::Round($maximumPrivate / 1MB, 2)
        WorkingSetMiB = [Math]::Round($maximumWorkingSet / 1MB, 2)
        Trigger = $trigger.Delay
        AutomaticRecovery = $autoRecovery
    }
} finally {
    if ($background -and !$background.HasExited) { $background.Kill() }
    if (Get-ScheduledTask -TaskName $external -ErrorAction SilentlyContinue) {
        Unregister-ScheduledTask -TaskName $external -Confirm:$false
    }
    if (Get-ScheduledTask -TaskName $task -ErrorAction SilentlyContinue) {
        Stop-ScheduledTask -TaskName $task -ErrorAction SilentlyContinue
        Unregister-ScheduledTask -TaskName $task -Confirm:$false -ErrorAction SilentlyContinue
    }
    foreach ($key in @($run, $approved, 'HKCU:\Software\StartupRelayFixtureApproved', $settings)) {
        if (Test-Path -LiteralPath $key) { Remove-Item -LiteralPath $key -Recurse -Force }
    }
    foreach ($name in @('order.txt', 'B.lnk', 'Parked.lnk', 'LiteLaunch.exe')) {
        $path = Join-Path $folder $name
        if (Test-Path -LiteralPath $path) { Remove-Item -LiteralPath $path }
    }
    if (Test-Path -LiteralPath $fixtureRoot) {
        if (Test-Path -LiteralPath $folder) { [IO.Directory]::Delete($folder) }
        foreach ($backup in @(Get-ChildItem -LiteralPath $fixtureRoot -File)) {
            if ($backup.Name -match '^\d+\.lnk(\.relay-tmp)?$') { Remove-Item -LiteralPath $backup.FullName }
        }
        foreach ($file in @($old,$new)) {
            if ($file -and (Test-Path -LiteralPath $file)) { Remove-Item -LiteralPath $file }
        }
        foreach ($sub in @('MI\HyperConnect\2.0.4.577','MI\HyperConnect\2.0.6.644','MI\HyperConnect','MI','')) {
            $dir = Join-Path "$fixtureRoot\Program Files" $sub
            if (Test-Path -LiteralPath $dir) { [IO.Directory]::Delete($dir) }
        }
        [IO.Directory]::Delete($fixtureRoot)
    }
}
