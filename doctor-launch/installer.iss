#define ProductVersion "0.1.10beta+11"

[Setup]
AppId={{836340D4-4452-4736-80F3-34BA343CD44F}
AppName=LaunchDoctorC
AppVersion={#ProductVersion}
VersionInfoVersion=0.1.10.11
DefaultDirName={localappdata}\Programs\LaunchDoctorC
DefaultGroupName=LaunchDoctorC
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0.14393
OutputDir={#DeliveryDir}
OutputBaseFilename=LaunchDoctorC-{#ProductVersion}-x64-setup
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
SetupIconFile=assets\launchdoctor.ico
UninstallDisplayIcon={app}\LaunchDoctorC.exe
CloseApplications=yes

[Files]
Source: "{#BuiltExe}"; DestDir: "{app}"; DestName: "LaunchDoctorC.exe"; Flags: ignoreversion

[Icons]
Name: "{userprograms}\LaunchDoctorC"; Filename: "{app}\LaunchDoctorC.exe"

[Run]
Filename: "{app}\LaunchDoctorC.exe"; Description: "打开LaunchDoctorC"; Flags: postinstall nowait skipifsilent

[Code]
procedure CurStepChanged(CurStep: TSetupStep);
var
  ResultCode: Integer;
begin
  if CurStep <> ssPostInstall then
    Exit;
  if (not Exec(ExpandConstant('{app}\LaunchDoctorC.exe'), '--register', '',
      SW_HIDE, ewWaitUntilTerminated, ResultCode)) or (ResultCode <> 0) then
    RaiseException('无法启用当前用户的登录任务。请检查 Windows 任务计划程序。');
  DeleteFile(ExpandConstant('{app}\StartupRelay.exe'));
  DeleteFile(ExpandConstant('{userprograms}\启动接力.lnk'));
end;

procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
var
  ResultCode: Integer;
begin
  if CurUninstallStep <> usUninstall then
    Exit;
  if (not Exec(ExpandConstant('{app}\LaunchDoctorC.exe'), '--unregister', '',
      SW_HIDE, ewWaitUntilTerminated, ResultCode)) or (ResultCode <> 0) then
  begin
    SuppressibleMsgBox('未能恢复启动项或移除登录任务。请检查LaunchDoctorC后再卸载。', mbError, MB_OK, IDOK);
    Abort;
  end;
end;
