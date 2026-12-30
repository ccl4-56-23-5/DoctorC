param([string]$ResultsRoot)
$ErrorActionPreference = 'Stop'
$source = Split-Path -Parent $PSScriptRoot
if (!$ResultsRoot) { $ResultsRoot = Join-Path ([IO.Path]::GetTempPath()) ('LiteLaunchCurtainQA-'+[Guid]::NewGuid().ToString('N')) }
$ResultsRoot = [IO.Path]::GetFullPath($ResultsRoot)
if (Test-Path -LiteralPath $ResultsRoot) { throw '请选择新的测试目录。' }
$legacy = Join-Path $ResultsRoot 'old-data'
$current = Join-Path $ResultsRoot 'new-data'
$checked = [Collections.Generic.List[string]]::new()
function Confirm([bool]$Match,[string]$Description) {
    if (!$Match) { throw $Description }
    $checked.Add($Description)
}

$build = & (Join-Path $source 'build.ps1') -TestBuild -OutputDirectory $ResultsRoot
$exe = $build.FullName
function Invoke-Fixture([string[]]$Command,[string]$DataRoot=$current,[string[]]$InputLines=@(),[switch]$StartOnly) {
    $launch = [Diagnostics.ProcessStartInfo]::new($exe)
    $launch.UseShellExecute=$false
    $launch.CreateNoWindow=$true
    $launch.RedirectStandardInput=$true
    $launch.RedirectStandardOutput=$true
    $launch.RedirectStandardError=$true
    foreach ($argument in $Command) { $launch.ArgumentList.Add($argument) }
    $launch.Environment['LITELAUNCH_CURTAIN_TEST_DATA']=$DataRoot
    $launch.Environment['LITELAUNCH_CURTAIN_TEST_LEGACY']=$legacy
    $process = [Diagnostics.Process]::Start($launch)
    if ($StartOnly) {
        $process.StandardInput.Close()
        return $process
    }
    try {
        foreach ($line in $InputLines) { $process.StandardInput.WriteLine($line) }
        $process.StandardInput.Close()
        if (!$process.WaitForExit(15000)) { $process.Kill(); throw '测试进程超时。' }
        $output = $process.StandardOutput.ReadToEnd()
        $errors = $process.StandardError.ReadToEnd()
        if ($process.ExitCode -notin 0,3) { throw ("测试进程退出 "+$process.ExitCode+" "+$errors) }
        [pscustomobject]@{Text=$output; ExitCode=$process.ExitCode}
    } finally { $process.Dispose() }
}

$csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
$feedbackExe=Join-Path $ResultsRoot 'FeedbackUnit.exe'
& $csc /nologo /optimize+ /codepage:65001 /platform:x64 "/out:$feedbackExe" (Join-Path $PSScriptRoot 'FeedbackUnit.cs')
if($LASTEXITCODE){throw 'Feedback test compile failed'}
& $feedbackExe $exe
Confirm ($LASTEXITCODE -eq 0) '双排数字键、退格、清空、32位逐位绘制、局部刷新与整帧像素一致'
$fadeExe=Join-Path $ResultsRoot 'IdleFadeUnit.exe'
& $csc /nologo "/out:$fadeExe" (Join-Path $source 'IdleFade.cs') (Join-Path $PSScriptRoot 'IdleFadeUnit.cs')
if($LASTEXITCODE){throw 'Fade test compile failed'}
& $fadeExe
Confirm ($LASTEXITCODE -eq 0) '渐暗曲线、阈值、唤醒按键与鼠标计时'
$unitExe = Join-Path $ResultsRoot 'SessionSafetyUnit.exe'

& $csc /nologo /platform:x64 "/out:$unitExe" /r:System.Windows.Forms.dll /r:System.Web.Extensions.dll (Join-Path $source 'SessionSafety.cs') (Join-Path $PSScriptRoot 'SessionSafetyUnit.cs')
if ($LASTEXITCODE -ne 0) { throw '会话测试编译失败。' }
$unit = & $unitExe | ConvertFrom-Json
Confirm ($LASTEXITCODE -eq 0 -and @($unit).Count -ge 20 -and !($unit | Where-Object {!$_.passed})) '会话状态判定、断开连接与锁屏通知测试'

$previous = '704829136'
$replacement = '618407295'
Confirm ((Invoke-Fixture @('--test-create-password') $legacy @($previous)).ExitCode -eq 0) '已有Codex密码夹具'
$legacyFile = Join-Path $legacy 'password.dpapi'
$legacyDigest = (Get-FileHash -LiteralPath $legacyFile).Hash
Confirm ((Invoke-Fixture @('--test-migrate-password') $current @($previous)).ExitCode -eq 0) '迁移DPAPI记录，沿用原密码'
Confirm ((Get-FileHash -LiteralPath (Join-Path $current 'password.dpapi')).Hash -ceq $legacyDigest) '本地迁移保留加密记录原字节'
Confirm ((Invoke-Fixture @('--test-change-password') $current @('381962075',$replacement)).ExitCode -eq 3) '错误当前密码被拒绝'
Confirm ((Invoke-Fixture @('--test-change-password') $current @($previous,$replacement)).ExitCode -eq 0) '用当前密码完成改密'
Confirm ((Invoke-Fixture @('--test-migrate-password') $current @($replacement)).ExitCode -eq 0) '再次启动保留新密码'
Confirm ((Invoke-Fixture @('--test-migrate-password') $current @($previous)).ExitCode -eq 3) '修改后拒绝旧密码'
Confirm ((Get-FileHash -LiteralPath $legacyFile).Hash -ceq $legacyDigest) '旧密码记录未被改写'
Confirm ((Invoke-Fixture @('--settings-ui-test',$ResultsRoot)).ExitCode -eq 0) '首设密码和改密表单在不同DPI和配色下通过'

Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class CurtainSessionCheck {
    [DllImport("user32.dll",CharSet=CharSet.Unicode)] public static extern IntPtr FindWindow(string cls,IntPtr title);
    [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
    [DllImport("user32.dll")] public static extern bool ShowWindowAsync(IntPtr h,int cmd);
    [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h,out uint pid);
    [DllImport("user32.dll",SetLastError=true)]
    public static extern bool PostMessage(IntPtr window,uint message,IntPtr w,IntPtr l);
}
'@
function Read-Guard { (Invoke-Fixture @('--status')).Text | ConvertFrom-Json }
function Wait-TestGuard([Diagnostics.Process]$Process) {
    $clock=[Diagnostics.Stopwatch]::StartNew()
    do {
        if ($Process.HasExited) { throw ('测试幕布提前退出 '+$Process.StandardError.ReadToEnd()) }
        $state=Read-Guard
        if ($state.locked -and $state.coverageVerified -and $state.testAutoRelease) {
            [uint32]$owner=0
            $null=[CurtainSessionCheck]::GetWindowThreadProcessId([IntPtr][long]$state.sessionMonitorHandle,[ref]$owner)
            Confirm ($owner -eq $Process.Id) '启动进程直接承载幕布'
            return $state
        }
        Start-Sleep -Milliseconds 30
    } while ($clock.ElapsedMilliseconds -lt 4000)
    throw '未观测到测试幕布'
}
function Close-TestGuard([Diagnostics.Process]$Process) {
    try {
        # Give the isolated test build's own five-second timeout priority.
        if (!$Process.WaitForExit(7000)) { $Process.Kill();throw '测试幕布未按时退出。' }
        if ($Process.ExitCode -ne 0) { throw $Process.StandardError.ReadToEnd() }
    } finally { $Process.Dispose() }
}

$bar=[CurtainSessionCheck]::FindWindow("wetype.statusbar.window",[IntPtr]::Zero)
$visible=[CurtainSessionCheck]::IsWindowVisible($bar)
$probe = Invoke-Fixture @('--test-lock') -StartOnly
try {
$active = Wait-TestGuard $probe
if($visible){
    Start-Sleep -Milliseconds 180
    Confirm (!$([CurtainSessionCheck]::IsWindowVisible($bar))) "幕布隐藏微信状态栏"
    $null=[CurtainSessionCheck]::ShowWindowAsync($bar,8)
    Start-Sleep -Milliseconds 400
    Confirm (![CurtainSessionCheck]::IsWindowVisible($bar)) "重新弹出的状态栏再次隐藏"
}
if(!$active.locked){throw ('未观测到测试幕布：'+($active|ConvertTo-Json -Compress))}
Confirm ($active.locked -and $active.testAutoRelease -and $active.coverageVerified -and
    $active.captureAffinity -ceq 'WDA_EXCLUDEFROMCAPTURE' -and $active.physicalInputBlocked) ('实际屏幕覆盖与截图排除，显示器数 '+$active.monitors)
$session = [Diagnostics.Process]::GetCurrentProcess().SessionId
Confirm ([CurtainSessionCheck]::PostMessage([IntPtr][long]$active.sessionMonitorHandle,0x02b1,[IntPtr]7,[IntPtr]$session)) '向测试窗发送模拟锁屏通知'
} finally { Close-TestGuard $probe }
$finished=Read-Guard
if($bar -ne [IntPtr]::Zero){Confirm ([CurtainSessionCheck]::IsWindowVisible($bar) -eq $visible) "原状态栏可见性恢复"}
Confirm (!$finished.locked -and !$finished.running) '通知后关闭幕布并释放输入'

$bar=[CurtainSessionCheck]::FindWindow("wetype.statusbar.window",[IntPtr]::Zero)
$visible=[CurtainSessionCheck]::IsWindowVisible($bar)
$probe = Invoke-Fixture @('--test-lock') -StartOnly
try {
$second = Wait-TestGuard $probe
Confirm ((Invoke-Fixture @('--test-lock')).ExitCode -eq 0 -and !$probe.HasExited) '重复启动保留同一个幕布进程'
$ready = Read-Guard
$deadline=[DateTime]::UtcNow.AddSeconds(2)
while ($ready.locked -and !$ready.wallpaperReady -and [DateTime]::UtcNow -lt $deadline) {
    Start-Sleep -Milliseconds 50
    $ready=Read-Guard
}
$sizes=@($ready.monitorBounds | ForEach-Object { "$($_.width)x$($_.height)" } | Sort-Object -Unique)
Confirm ($ready.wallpaperReady -and $ready.wallpaperFrameCount -eq $sizes.Count -and
    $ready.sessionMonitorHandle -eq $second.sessionMonitorHandle) '壁纸加载后每种屏幕尺寸只生成一帧，幕布保持原实例'
Confirm ((Invoke-Fixture @('--test-unlock') $current @($replacement)).Text | ConvertFrom-Json | ForEach-Object ok) '隔离密码夹具验证幕布解锁'
} finally { Close-TestGuard $probe }
$finished=Read-Guard
if($bar -ne [IntPtr]::Zero){Confirm ([CurtainSessionCheck]::IsWindowVisible($bar) -eq $visible) "原状态栏可见性恢复"}
Confirm (!$finished.locked -and !$finished.running) '密码验证后守护进程退出'
[pscustomobject]@{passed=$checked; sessionChecks=@($unit).Count; monitorCount=$active.monitors} |
    ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $ResultsRoot 'verification.json') -Encoding utf8
$checked
