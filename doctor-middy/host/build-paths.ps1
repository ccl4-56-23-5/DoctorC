# Build paths shared by the host, installer and QA. No machine-specific paths are published.
$liteLaunchVersion = '1.2.2'
$liteLaunchDisplayVersion = '1.2.2+38'
$liteLaunchRepository = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$liteLaunchWorkspace = $liteLaunchRepository
$workspaceCandidate = [IO.Path]::GetFullPath((Join-Path $liteLaunchRepository '..\..\..'))
if ((Split-Path (Split-Path (Split-Path $liteLaunchRepository -Parent) -Parent) -Leaf) -eq 'source' -and
    (Test-Path -LiteralPath (Join-Path $workspaceCandidate 'tool') -PathType Container)) {
    $liteLaunchWorkspace = $workspaceCandidate
}
if ($env:LITELAUNCH_WORKSPACE) { $liteLaunchWorkspace = [IO.Path]::GetFullPath($env:LITELAUNCH_WORKSPACE) }
$liteLaunchBuildRoot = Join-Path $liteLaunchWorkspace ('.cache\MiddyDoctorC\' + $liteLaunchDisplayVersion)
$liteLaunchOutputRoot = Join-Path $liteLaunchWorkspace ('output\MiddyDoctorC\' + $liteLaunchDisplayVersion)
$liteLaunchPayloadRoot = Join-Path $liteLaunchBuildRoot 'payload'
$liteLaunchCompiler = $env:LITELAUNCH_COMPILER
if (-not $liteLaunchCompiler) {
    $compilerCandidates = @(
        (Join-Path $liteLaunchWorkspace 'tool\Win\zig-x86_64-windows-0.17.1\zig.exe'),
        (Join-Path $liteLaunchRepository 'tools\zig\zig-x86_64-windows-0.17.1\zig.exe')
    )
    $liteLaunchCompiler = $compilerCandidates | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1
    if (-not $liteLaunchCompiler) { $liteLaunchCompiler = 'zig' }
}
$liteLaunchInnoCompiler = $env:LITELAUNCH_INNO_COMPILER
if (-not $liteLaunchInnoCompiler) {
    $innoCandidates = @(
        (Join-Path ${env:ProgramFiles(x86)} 'Inno Setup 6\ISCC.exe'),
        (Join-Path $liteLaunchWorkspace 'tool\Win\InnoSetup-6.7.4\ISCC.exe'),
        (Join-Path $liteLaunchRepository 'tools\inno\compiler\ISCC.exe')
    )
    $liteLaunchInnoCompiler = $innoCandidates | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1
    if (-not $liteLaunchInnoCompiler) { $liteLaunchInnoCompiler = 'ISCC' }
}
$env:ZIG_GLOBAL_CACHE_DIR = Join-Path $liteLaunchBuildRoot 'zig-global-cache'
$env:ZIG_LOCAL_CACHE_DIR = Join-Path $liteLaunchBuildRoot 'zig-local-cache'

function Build-MiddyPluginJson([string]$Compiler,[string]$Directory) {
    $obj=Join-Path $Directory 'cJSON.o'
    & $Compiler cc -target x86_64-windows-gnu -std=c11 -Os -DCJSON_HIDE_SYMBOLS -c (Join-Path $liteLaunchRepository 'host\vendor\cjson\cJSON.c') -o $obj
    if($LASTEXITCODE){throw 'Plugin JSON compilation failed'}
    return $obj
}
