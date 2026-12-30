param(
    [string]$OutputDirectory,
    [string]$Compiler = (Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'),
    [switch]$TestBuild
)
$ErrorActionPreference = 'Stop'
$definition = Get-Content -LiteralPath "$PSScriptRoot\version.json" -Raw -Encoding UTF8 | ConvertFrom-Json
$version = ($definition.version -split '\+', 2)[0]
$repository = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..\..'))
$workspace = if ($env:LITELAUNCH_WORKSPACE) { $env:LITELAUNCH_WORKSPACE } else { $repository }
$buildDirectory = Join-Path $workspace ('.cache\MiddyDoctorCPrivacyCurtain\' + $definition.version)
if (!$OutputDirectory) {
    $OutputDirectory = if ($TestBuild) { Join-Path $buildDirectory 'qa' }
                       else { Join-Path $workspace ('output\MiddyDoctorCPrivacyCurtain\' + $definition.version) }
}
$OutputDirectory = [IO.Path]::GetFullPath($OutputDirectory)
New-Item -ItemType Directory -Path $OutputDirectory -Force | Out-Null
$asset = "MiddyDoctorC-Plugin-PrivacyCurtain-$version-x64.exe"
$exe = Join-Path $OutputDirectory $(if ($TestBuild) { 'PrivacyCurtain-QA.exe' } else { $asset })
$assembly = Join-Path $buildDirectory 'VersionInfo.cs'
New-Item -ItemType Directory -Path $buildDirectory -Force | Out-Null
@"
using System.Reflection;
[assembly: AssemblyTitle("$($definition.displayName)")]
[assembly: AssemblyProduct("$($definition.productName)")]
[assembly: AssemblyVersion("$version.0")]
[assembly: AssemblyFileVersion("$version.0")]
[assembly: AssemblyInformationalVersion("$($definition.version)")]
namespace LiteLaunchPrivacyCurtain {
    static class PluginVersion { public const string Display = "$($definition.version)"; }
}
"@ | Set-Content -LiteralPath $assembly -Encoding utf8
$options = if ($TestBuild) { @('/target:exe','/define:CURTAIN_TEST') } else { @('/target:winexe') }
$sources = @('Program.cs','ToolbarGuard.cs','IdleFade.cs','PrivacyCurtain.cs','PasswordStore.cs','PasswordSettingsForm.cs','SessionSafety.cs') |
    ForEach-Object { Join-Path $PSScriptRoot $_ }
$compilerArguments = @(
    '/nologo', '/codepage:65001', '/platform:x64', '/optimize+', ('/out:"' + $exe + '"'),
    ('/win32icon:"' + $PSScriptRoot + '\assets\icon.ico"'),
    ('/resource:"' + $PSScriptRoot + '\assets\wallpaper.jpg",wallpaper.jpg'),
    ('/resource:"' + $PSScriptRoot + '\assets\icon.png",icon.png'),
    '/r:System.Drawing.dll', '/r:System.Windows.Forms.dll', '/r:System.Web.Extensions.dll', '/r:System.Security.dll'
)
$response = Join-Path $buildDirectory $(if ($TestBuild) { 'qa.rsp' } else { 'release.rsp' })
$quotedSources = @($assembly) + $sources | ForEach-Object { '"' + $_ + '"' }
[IO.File]::WriteAllLines($response, [string[]]($compilerArguments + $options + $quotedSources), [Text.UTF8Encoding]::new($true))
& $Compiler ('@' + $response)
if ($LASTEXITCODE -ne 0) { throw '隐私幕布插件编译失败。' }
if (!$TestBuild) {
    [ordered]@{
        id = $definition.id
        name = $definition.displayName
        version = $version
        minHostVersion = $definition.minimumHost
        releaseTag = "middydoctorc-privacy-curtain-v$version"
        asset = $asset
        productName = $definition.productName
        description = '单击开启多屏隐私幕布，右键设置解锁密码'
        sha256 = (Get-FileHash -LiteralPath $exe -Algorithm SHA256).Hash
    } | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $OutputDirectory 'plugin-catalog-entry.json') -Encoding utf8
}
Get-Item -LiteralPath $exe
