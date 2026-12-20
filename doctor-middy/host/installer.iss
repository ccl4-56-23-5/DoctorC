#ifndef BuildRoot
#error Build this installer with build-installer.ps1 so paths are resolved consistently.
#endif
[Setup]
AppId={{AA91BC95-36ED-4203-8942-CC6327501020}
AppName=MiddyDoctorC
AppVersion=1.2.1+37
VersionInfoVersion=1.2.1.0
VersionInfoProductVersion=1.2.1.0
VersionInfoProductName=MiddyDoctorC
VersionInfoDescription=MiddyDoctorC Setup
AppPublisher=DoctorC
DefaultDirName={code:GetInstallDir}
; Resolve legacy and running installations ourselves, including both registry views.
UsePreviousAppDir=no
UsePreviousTasks=yes
UsePreviousGroup=yes
DisableDirPage=no
DirExistsWarning=no
DefaultGroupName=MiddyDoctorC
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
DisableProgramGroupPage=yes
WizardStyle=modern
SetupIconFile=app.ico
UninstallDisplayIcon={app}\MiddyDoctorC.exe
OutputDir={#OutputRoot}
OutputBaseFilename=MiddyDoctorC-Setup-1.2.1-x64
Compression=lzma2
SolidCompression=yes
CloseApplications=yes
RestartApplications=no
SetupMutex=Local\LiteLaunch.Setup.v1
UninstallDisplayName=MiddyDoctorC

[Languages]
Name: chinese; MessagesFile: "ChineseSimplified.isl"

[Tasks]
Name: desktopicon; Description: "创建桌面快捷方式"; GroupDescription: "快捷方式："
Name: autostart; Description: "开机静默启动（不弹窗、不产生通知）"; GroupDescription: "启动选项："; Flags: unchecked

[Files]
Source: "{#BuildRoot}\LiteLaunch-UpdateBridge.dll"; Flags: dontcopy
Source: "{#PayloadRoot}\MiddyDoctorC.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#PayloadRoot}\icons\*"; DestDir: "{app}\icons"; Flags: ignoreversion
Source: "{#PayloadRoot}\*.md"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#PayloadRoot}\NanoSVG-LICENSE.txt"; DestDir: "{app}"; Flags: ignoreversion

Source: "{#PayloadRoot}\THIRD-PARTY-NOTICES.txt"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\MiddyDoctorC"; Filename: "{app}\MiddyDoctorC.exe"; WorkingDir: "{app}"
Name: "{autodesktop}\MiddyDoctorC"; Filename: "{app}\MiddyDoctorC.exe"; WorkingDir: "{app}"; Tasks: desktopicon

[Registry]
; Optional verified plugins may sit beside the downloaded Setup. Remember the
; source directory so a first plugin click can install that exact catalog asset.
Root: HKCU; Subkey: "Software\LiteLaunch"; ValueType: string; ValueName: "PackageSource"; ValueData: "{src}"

[Run]
Filename: "{app}\MiddyDoctorC.exe"; Parameters: "--hidden"; Description: "启动MiddyDoctorC（中键唤醒）"; Flags: nowait postinstall skipifsilent

[UninstallRun]
Filename: "{app}\MiddyDoctorC.exe"; Parameters: "--disable-startup"; Flags: runhidden waituntilterminated; RunOnceId: "DisableLiteLaunchStartup"

[Code]
#include "installer-detection.iss"
#include "installer-shutdown.iss"

procedure RemoveOldShortcut(const LinkPath, OldFolder: String);
var
  Shell, Link: Variant;
begin
  if not FileExists(LinkPath) then Exit;
  try
    Shell := CreateOleObject('WScript.Shell');
    Link := Shell.CreateShortcut(LinkPath);
    if CompareText(Link.TargetPath, AddBackslash(OldFolder) + 'LiteLaunch.exe') = 0 then
      DeleteFile(LinkPath);
  except
    Log('Could not inspect old shortcut: ' + GetExceptionMessage);
  end;
end;

procedure CurStepChanged(CurStep: TSetupStep);
var
  StartupParameter, OldFolder: String;
  ExitCode: Integer;
begin
  if CurStep = ssPostInstall then
  begin
    if WizardIsTaskSelected('autostart') then
      StartupParameter := '--enable-startup'
    else
      StartupParameter := '--disable-startup';
    if not Exec(ExpandConstant('{app}\MiddyDoctorC.exe'), StartupParameter,
      ExpandConstant('{app}'), SW_HIDE, ewWaitUntilTerminated, ExitCode) then
      RaiseException('无法运行MiddyDoctorC的开机启动配置程序。');
    if ExitCode <> 0 then
      RaiseException('无法更新MiddyDoctorC的开机启动任务。请查看%LOCALAPPDATA%\MiddyDoctorC\startup.log。');
    OldFolder := ExpandConstant('{app}');
    if MovedFrom <> '' then OldFolder := MovedFrom;
    RemoveOldShortcut(ExpandConstant('{userdesktop}\轻启 LiteLaunch.lnk'), OldFolder);
    RemoveOldShortcut(ExpandConstant('{userprograms}\轻启 LiteLaunch.lnk'), OldFolder);
    RemoveOldShortcut(ExpandConstant('{userdesktop}\LiteLaunch.lnk'), OldFolder);
    RemoveOldShortcut(ExpandConstant('{userprograms}\LiteLaunch.lnk'), OldFolder);
    if LegacyHost and (ExistingInstallDir <> '') and (CompareText(OldFolder, ExistingInstallDir) = 0) then
      DeleteFile(ExpandConstant('{app}\LiteLaunch.exe'));
  end;
end;
