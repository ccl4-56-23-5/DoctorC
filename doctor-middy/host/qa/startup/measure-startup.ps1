#requires -Version 7.2
<#
.SYNOPSIS
Compare installed privacy-curtain slot launches. Supply old/new host and plugin
source directories, the Zig executable and an unused temporary WorkRoot.
.DESCRIPTION
Runs paired A/B then B/A. Uses the real slot dispatcher, an isolated catalog,
a private DPAPI test record and one off-screen window per physical display.
All durations are from invokePlugin to managed Main, full WM_PAINT returns,
UI dispatch of a test digit, digit redraw and wallpaper. Does not measure
physical hooks, topmost order, cursor/toolbar behavior or monitor scan-out.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$OldHost,
    [Parameter(Mandatory)][string]$NewHost,
    [Parameter(Mandatory)][string]$OldPlugin,
    [Parameter(Mandatory)][string]$NewPlugin,
    [Parameter(Mandatory)][string]$Compiler,
    [Parameter(Mandatory)][string]$WorkRoot,
    [ValidateRange(1,100)][int]$Rounds=3
)
$ErrorActionPreference = 'Stop'
$WorkRoot = [IO.Path]::GetFullPath($WorkRoot)
if (Test-Path -LiteralPath $WorkRoot) { throw 'WorkRoot already exists. Choose a fresh directory.' }
$Compiler = (Get-Item -LiteralPath $Compiler).FullName
foreach ($source in $OldHost,$NewHost,$OldPlugin,$NewPlugin) {
    $path = (Get-Item -LiteralPath $source).FullName.TrimEnd('\') + '\'
    if (($WorkRoot+'\').StartsWith($path,[StringComparison]::OrdinalIgnoreCase)) {
        throw 'WorkRoot must be outside all source directories.'
    }
}
New-Item -ItemType Directory -Path $WorkRoot | Out-Null

function Replace-Required([string]$Value,[string]$Needle,[string]$Replacement) {
    if (!$Value.Contains($Needle)) { throw "Unsupported source. Missing $Needle" }
    return $Value.Replace($Needle,$Replacement)
}

function Add-StartupProbe([string]$Source) {
    $build = Get-Content -Raw -LiteralPath "$Source\build.ps1"
    $build = Replace-Required $build "'/target:exe'" "'/target:winexe'"
    Set-Content -NoNewline -LiteralPath "$Source\build.ps1" -Value $build -Encoding utf8

    $main = Get-Content -Raw -LiteralPath "$Source\Program.cs"
    $mode = 'string mode = args.Length == 0 ? "--lock" : args[0];'
    $main = Replace-Required $main $mode ('long entryTime=System.Diagnostics.Stopwatch.GetTimestamp(); '+$mode+' StartupProbe.Start(mode,entryTime);')
    $main = Replace-Required $main 'if (!Store.HasPassword && !ShowSettings()) return 0;' 'if(!Store.HasPassword) throw new InvalidOperationException("Missing QA password");'
    $main = Replace-Required $main 'Store.ChangePassword(null, Console.ReadLine(), true)' 'Store.ChangePassword(null, "78234095", true)'
    $main = Replace-Required $main 'MessageBox.Show(error.Message, "你看你马", MessageBoxButtons.OK, MessageBoxIcon.Warning);' 'StartupProbe.Error(error);'
    $main = Replace-Required $main 'else Console.Error.WriteLine(error.Message);' 'else StartupProbe.Error(error);'
    Set-Content -NoNewline -LiteralPath "$Source\Program.cs" -Value $main -Encoding utf8

    $code = Get-Content -Raw -LiteralPath "$Source\PrivacyCurtain.cs"
    $code = Replace-Required $code 'Bounds=r; ShowInTaskbar=false; TopMost=true;' 'probeBounds=new Rectangle(SystemInformation.VirtualScreen.Right+200,0,r.Width,r.Height); Bounds=probeBounds; ShowInTaskbar=false; TopMost=false;'
    $code = Replace-Required $code 'kh=Native.SetWindowsHookEx(13,kb,Native.GetModuleHandle(null),0); mh=Native.SetWindowsHookEx(14,ms,Native.GetModuleHandle(null),0);' 'kh=mh=IntPtr.Zero;'
    $code = Replace-Required $code 'if(kh==IntPtr.Zero||mh==IntPtr.Zero)throw new InvalidOperationException("无法注册实体输入拦截；Win32="+Marshal.GetLastWin32Error());' ''
    $code = Replace-Required $code 'toolbars.Check();' ''
    $code = Replace-Required $code 'foreach(var f in forms)Native.SetWindowPos(f.Handle,new IntPtr(-1),0,0,0,0,0x13);' ''
    $code = Replace-Required $code 'if(value==255)pointer.Hide();else if(pointer.Hidden)pointer.Restore();' ''
    $code = Replace-Required $code 'if(shade!=255 && pointer.Hidden)pointer.Restore();' ''
    if ($code -match 'Native\.SetWindowsHookEx\(|toolbars\.Check\(|pointer\.(Hide|Restore)\(|TopMost\s*=\s*true') {
        throw 'Unexpected desktop interaction left in QA sources.'
    }
    $code = Replace-Required $code 'if(testSeconds>0)until=DateTime.UtcNow.AddSeconds(testSeconds);' 'StartupProbe.Prepare();until=DateTime.UtcNow.AddSeconds(15);'
    $code = Replace-Required $code 'if(DateTime.UtcNow>=until)' 'if(StartupProbe.Finished){Stop();return;} if(DateTime.UtcNow>=until)'
    $arm = @'
clock.Start();
            dispatch.BeginInvoke((Action)(()=>StartupProbe.Arm(()=>{
                if(!locked || checking || !session.IsSafe)Environment.Exit(92);
                Key(49);
                if(digits.Length!=1 || forms.Any(f=>f.ProbeDigits!=1))Environment.Exit(93);
            })));
'@
    $code = Replace-Required $code 'clock.Start();' $arm
    $paint = @'
readonly Rectangle probeBounds;
    internal int ProbeDigits = -1;
    bool probeFrame;
    protected override void SetVisibleCore(bool value) {
        if(value) {
            Bounds=probeBounds;
            if(Native.Bounds(Handle)!=probeBounds || probeBounds.IntersectsWith(SystemInformation.VirtualScreen))Environment.Exit(94);
        }
        base.SetVisibleCore(value);
    }
    protected override void WndProc(ref System.Windows.Forms.Message m) {
        base.WndProc(ref m);
        if(m.Msg==0x000f && probeFrame) {
            probeFrame=false;
            StartupProbe.Painted(this,backdrop!=null && backdrop.Size==ClientSize);
        }
    }
    protected override void OnPaint(PaintEventArgs e) {
'@
    $code = Replace-Required $code 'protected override void OnPaint(PaintEventArgs e) {' $paint
    $shade = 'if(Shade>0)using(var b=new SolidBrush(Color.FromArgb(Shade,Color.Black)))e.Graphics.FillRectangle(b,clip);'
    $code = Replace-Required $code $shade ($shade + ' ProbeDigits=digitCount; probeFrame=e.ClipRectangle.Contains(ClientRectangle);')
    $code += [Environment]::NewLine + (Get-Content -Raw -LiteralPath "$PSScriptRoot\StartupProbe.cs")
    Set-Content -NoNewline -LiteralPath "$Source\PrivacyCurtain.cs" -Value $code -Encoding utf8
}

function Invoke-Isolated([string]$Dir,[string]$Executable,[string]$Argument,[string]$Result) {
    $info = [Diagnostics.ProcessStartInfo]::new($Executable)
    $info.WorkingDirectory = $Dir
    $info.UseShellExecute = $false
    $info.CreateNoWindow = $true
    $info.ArgumentList.Add($Argument)
    $info.Environment['LOCALAPPDATA'] = "$Dir\profile"
    $info.Environment['LITELAUNCH_CURTAIN_TEST_DATA'] = "$Dir\data"
    $info.Environment['LITELAUNCH_CURTAIN_TEST_LEGACY'] = "$Dir\legacy"
    $info.Environment['MIDDY_QA_RESULT'] = $Result
    $p = [Diagnostics.Process]::Start($info)
    try {
        if (!$p.WaitForExit(20000) -or $p.ExitCode -ne 0) {
            throw "QA process failed: $Executable ($($p.ExitCode))"
        }
    } finally { $p.Dispose() }
}

function New-Fixture([string]$Label,[string]$HostDir,[string]$PluginDir) {
    $HostDir = (Get-Item -LiteralPath $HostDir).FullName
    $dir = "$WorkRoot\$Label"
    $src = "$dir\src"
    $appData = "$dir\profile\MiddyDoctorC\Plugins"
    $installed = "$dir\Plugins\privacy-curtain"
    New-Item -ItemType Directory -Path $appData | Out-Null
    Copy-Item -LiteralPath $PluginDir -Destination $src -Recurse
    Add-StartupProbe $src
    $prior = $env:LITELAUNCH_WORKSPACE
    try {
        $env:LITELAUNCH_WORKSPACE = $dir
        & "$src\build.ps1" -TestBuild -OutputDirectory "$dir\bin" | Out-Host
    } finally { $env:LITELAUNCH_WORKSPACE = $prior }
    $definition = Get-Content -Raw -LiteralPath "$src\version.json" | ConvertFrom-Json
    $version = $definition.version.Split('+')[0]
    $exe = "$installed\$version\plugin.exe"
    New-Item -ItemType Directory -Path "$installed\$version" | Out-Null
    Copy-Item -LiteralPath "$dir\bin\PrivacyCurtain-QA.exe" -Destination $exe
    $identity = (Get-Item -LiteralPath $exe).VersionInfo
    if ($identity.ProductName -cne $definition.productName -or $identity.FileVersion -ne "$version.0") {
        throw "Invalid test executable $exe"
    }
    $plugins = if (Test-Path "$HostDir\plugins\manager.ps1") { "$HostDir\plugins" } else { $HostDir }
    $ui = if (Test-Path "$HostDir\update\ui.ps1") { "$HostDir\update\ui.ps1" } else { "$HostDir\ui.ps1" }
    $catalog = Get-Content -Raw -LiteralPath "$plugins\catalog.json" | ConvertFrom-Json
    $entry = @($catalog.plugins | Where-Object id -CEQ 'privacy-curtain')
    if ($entry.Count -ne 1) { throw 'Missing or ambiguous embedded catalog entry.' }
    $entry = $entry[0]
    $entry.version = $version
    $entry.minHostVersion = $definition.minimumHost
    $entry.productName = $definition.productName
    $entry.releaseTag = "middydoctorc-privacy-curtain-v$version"
    $entry.asset = "MiddyDoctorC-Plugin-PrivacyCurtain-$version-x64.exe"
    $entry.sha256 = (Get-FileHash -LiteralPath $exe -Algorithm SHA256).Hash
    $entry | ConvertTo-Json | Set-Content "$installed\installed.json" -Encoding utf8NoBOM
    $catalog | ConvertTo-Json -Depth 8 | Set-Content "$dir\catalog.json" -Encoding utf8NoBOM
    Copy-Item -LiteralPath "$dir\catalog.json" -Destination "$appData\catalog-cache.json"

    # Keep the normal manager startup path. Suppress its interactive error paths.
    $manager = Get-Content -Raw -LiteralPath "$plugins\manager.ps1"
    $manager = Replace-Required $manager 'if($LibraryOnly){throw $_}' 'exit 91'
    $manager = Replace-Required $manager "}catch{Write-PluginLaunchLog 'launch-error'" "}catch{exit 92;Write-PluginLaunchLog 'launch-error'"
    $manager = Replace-Required $manager '$uiKey=if($RequestedPlugin' 'exit 93; $uiKey=if($RequestedPlugin'
    Set-Content "$dir\manager.ps1" -Value $manager -Encoding utf8BOM
    $resources = [ordered]@{
        '303'="$dir\manager.ps1"; '304'="$dir\catalog.json"; '305'=$ui
        '110'="$plugins\renamer.ico"; '111'="$plugins\cursor.ico"; '112'="$src\assets\icon.ico"
    }
    $rc = @('// Test resources','#pragma code_page(65001)') + @(foreach ($key in $resources.Keys) {
        '{0} RCDATA "{1}"' -f $key,$resources[$key].Replace('\','\\')
    })
    $rc | Set-Content "$dir\fixture.rc" -Encoding utf8NoBOM
    $extra = @()
    if (Test-Path "$HostDir\curtain-launch.h") { $extra += "$HostDir\vendor\cjson\cJSON.c" }
    Push-Location $dir
    try {
        & $Compiler rc /fo fixture.res fixture.rc | Out-Host
        if ($LASTEXITCODE) { throw "Resource build failed: $Label" }
        & $Compiler cc -target x86_64-windows-gnu -std=c11 -Os -municode -I $HostDir "$PSScriptRoot\dispatch.c" @extra fixture.res -o MiddyDoctorC.exe -luser32 -lshell32 -lole32 -luuid -lbcrypt -lversion | Out-Host
        if ($LASTEXITCODE) { throw "Dispatcher build failed: $Label" }
    } finally { Pop-Location }
    Invoke-Isolated $dir $exe '--test-create-password' "$dir\seed"
    if (!(Test-Path "$dir\data\password.dpapi")) { throw 'Missing isolated password record.' }
    return $dir
}

function Measure-Launch([string]$Label,[int]$Round) {
    $dir = "$WorkRoot\$Label"
    $result = "$dir\round-$Round.json"
    $sessionRoot = "$dir\profile\MiddyDoctorC\PluginSessions"
    Invoke-Isolated $dir "$dir\MiddyDoctorC.exe" "$dir\profile" $result
    if ((Test-Path $sessionRoot) -ne ($Label -eq 'old')) { throw "Unexpected launch route in $dir" }
    $watch = [Diagnostics.Stopwatch]::StartNew()
    while (!(Test-Path -LiteralPath $result)) {
        if (Test-Path "$result.error") { throw (Get-Content -Raw -LiteralPath "$result.error") }
        if ($watch.Elapsed.TotalSeconds -gt 45) { throw "No complete off-screen frame and test digit in $dir" }
        Start-Sleep -Milliseconds 30
    }
    $data = Get-Content -Raw -LiteralPath $result | ConvertFrom-Json
    $guard = Get-Process -Id $data.pid -ErrorAction SilentlyContinue
    if ($guard -and !$guard.WaitForExit(20000)) { throw "Guard did not exit: $result" }
    if (Test-Path "$result.error") { throw (Get-Content -Raw -LiteralPath "$result.error") }
    $data | Add-Member -NotePropertyMembers @{variant=$Label; round=$Round} -PassThru
}

function Get-Median([double[]]$Numbers) {
    $sorted = @($Numbers | Sort-Object)
    $mid = [int][Math]::Floor($sorted.Count / 2)
    if ($sorted.Count % 2) { return $sorted[$mid] }
    return [Math]::Round(($sorted[$mid-1] + $sorted[$mid])/2,3)
}

$null = New-Fixture old $OldHost $OldPlugin
$null = New-Fixture new $NewHost $NewPlugin
$rows = @(for ($i=1; $i -le $Rounds; $i++) {
    $order = if ($i % 2) { 'old','new' } else { 'new','old' }
    foreach ($variant in $order) {
        Write-Host "Round $i/$Rounds $variant"
        Measure-Launch $variant $i
    }
})
$layouts = @($rows | ForEach-Object { ($_.sizes | Sort-Object) -join ',' } | Sort-Object -Unique)
if ($layouts.Count -ne 1) { throw 'Screen sizes changed between runs.' }
$summary = foreach ($label in 'old','new') {
    $set = @($rows | Where-Object variant -EQ $label)
    $medians = [ordered]@{variant=$label; observations=$set.Count; screens=$layouts[0]}
    foreach ($field in 'pluginMainMs','firstAllMs','inputReadyMs','firstDigitDrawnMs','wallpaperAllMs') {
        $medians[$field] = Get-Median $set.$field
    }
    [pscustomobject]$medians
}
[pscustomobject]@{median=$summary; runs=$rows} | ConvertTo-Json -Depth 6 | Set-Content "$WorkRoot\results.json" -Encoding utf8
$summary
