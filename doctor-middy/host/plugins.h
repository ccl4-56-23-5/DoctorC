#pragma once
#include "curtain-launch.h"
#define MIDDY_PLUGIN_HOST_VERSION L"1.2.2"
static BOOL pluginPaths(WCHAR *root,WCHAR *ini){
    if(FAILED(SHGetFolderPathW(NULL,CSIDL_LOCAL_APPDATA,NULL,SHGFP_TYPE_CURRENT,root))||wcslen(root)>MAX_PATH-70)return FALSE;
    lstrcatW(root,L"\\MiddyDoctorC");CreateDirectoryW(root,NULL);swprintf(ini,MAX_PATH,L"%ls\\plugins.ini",root);return TRUE;
}
static void pluginSlot(int slot,WCHAR *id,WCHAR *label){
    WCHAR root[MAX_PATH],ini[MAX_PATH],key[24];id[0]=label[0]=0;if(!pluginPaths(root,ini))return;
    swprintf(key,24,L"Slot%d",slot);const WCHAR *defaultId=slot==0?L"batch-renamer":slot==1?L"cursor-switcher":L"";
    const WCHAR *defaultName=slot==0?L"批量重命名":slot==1?L"鼠标指针":L"添加插件";
    GetPrivateProfileStringW(L"Slots",key,defaultId,id,64,ini);GetPrivateProfileStringW(L"Labels",key,defaultName,label,128,ini);
    if(!id[0])lstrcpyW(label,L"添加插件");
    if(!wcscmp(id,L"ever-rename")){lstrcpyW(id,L"batch-renamer");lstrcpyW(label,L"批量重命名");}
    for(int i=0;id[i];i++)if(!((id[i]>=L'a'&&id[i]<=L'z')||(id[i]>=L'0'&&id[i]<=L'9')||id[i]==L'-')){id[0]=0;lstrcpyW(label,L"添加插件");break;}
}
static BOOL pluginWriteResource(int resourceId,LPCWSTR file){
    HRSRC resource=FindResourceW(NULL,MAKEINTRESOURCEW(resourceId),RT_RCDATA);if(!resource)return FALSE;
    DWORD size=SizeofResource(NULL,resource),written=0;const void *data=LockResource(LoadResource(NULL,resource));
    HANDLE handle=CreateFileW(file,GENERIC_WRITE,0,NULL,CREATE_NEW,FILE_ATTRIBUTE_NORMAL,NULL);if(handle==INVALID_HANDLE_VALUE)return FALSE;
    BOOL ok=WriteFile(handle,data,size,&written,NULL)&&written==size;CloseHandle(handle);return ok;
}
enum { PLUGIN_CONTEXT_MANAGE=110, PLUGIN_CONTEXT_UPDATE=111, PLUGIN_CONTEXT_SETTINGS=112 };
static const WCHAR *pluginRenameMenuNames[]={L"后悔药",L"记忆功能",L"设置",L"设置联动修改"};
static HMENU pluginContextMenu(LPCWSTR id){
    HMENU menu=CreatePopupMenu();
    if(id[0])AppendMenuW(menu,MF_STRING,PLUGIN_CONTEXT_UPDATE,L"更新插件…");
    if(!wcscmp(id,L"batch-renamer"))AppendMenuW(menu,MF_SEPARATOR,0,NULL);
    if(!wcscmp(id,L"batch-renamer"))for(int i=0;i<4;i++)AppendMenuW(menu,MF_STRING,100+i,pluginRenameMenuNames[i]);
    if(!wcscmp(id,L"privacy-curtain"))AppendMenuW(menu,MF_STRING,PLUGIN_CONTEXT_SETTINGS,L"插件设置…");
    AppendMenuW(menu,MF_STRING,PLUGIN_CONTEXT_MANAGE,L"管理此插件槽…");return menu;
}
static void invokePluginMode(HWND owner,LPCWSTR id,int slot,HWND source,LPCWSTR action,BOOL updateOnly){
    static LONG sessionSerial=0;
    WCHAR root[MAX_PATH],ini[MAX_PATH],folder[MAX_PATH],script[MAX_PATH],catalog[MAX_PATH],actionPath[MAX_PATH],exe[MAX_PATH],host[MAX_PATH],command[6*MAX_PATH+300];
    if(!pluginPaths(root,ini))goto failed;
    if(!updateOnly && id && !wcscmp(id,L"privacy-curtain") &&
       (!action || !*action || !wcscmp(action,L"privacy-settings")) &&
       curtainLaunchInstalled(root,MIDDY_PLUGIN_HOST_VERSION,action && *action))return;
    lstrcatW(root,L"\\PluginSessions");CreateDirectoryW(root,NULL);
    swprintf(folder,MAX_PATH,L"%ls\\%lu-%llu-%ld",root,GetCurrentProcessId(),(unsigned long long)GetTickCount64(),InterlockedIncrement(&sessionSerial));if(!CreateDirectoryW(folder,NULL))goto failed;
    swprintf(script,MAX_PATH,L"%ls\\manager.ps1",folder);swprintf(catalog,MAX_PATH,L"%ls\\catalog.json",folder);swprintf(actionPath,MAX_PATH,L"%ls\\action.txt",folder);
    if(!pluginWriteResource(303,script)||!pluginWriteResource(304,catalog))goto failed;
    {WCHAR ui[MAX_PATH];swprintf(ui,MAX_PATH,L"%ls\\ui.ps1",folder);if(!pluginWriteResource(305,ui))goto failed;}
    {WCHAR iconFile[MAX_PATH];swprintf(iconFile,MAX_PATH,L"%ls\\renamer.ico",folder);if(!pluginWriteResource(110,iconFile))goto failed;swprintf(iconFile,MAX_PATH,L"%ls\\cursor.ico",folder);if(!pluginWriteResource(111,iconFile))goto failed;swprintf(iconFile,MAX_PATH,L"%ls\\privacy-curtain.ico",folder);if(!pluginWriteResource(112,iconFile))goto failed;}
    {HANDLE file=CreateFileW(actionPath,GENERIC_WRITE,0,NULL,CREATE_NEW,FILE_ATTRIBUTE_NORMAL,NULL);DWORD bytes=0;WORD bom=0xfeff;
     if(file==INVALID_HANDLE_VALUE)goto failed;BOOL ok=WriteFile(file,&bom,2,&bytes,NULL);DWORD size=(DWORD)(wcslen(action?action:L"")*sizeof(WCHAR));
     if(ok)ok=WriteFile(file,action?action:L"",size,&bytes,NULL)&&bytes==size;CloseHandle(file);if(!ok)goto failed;}
    if(!GetSystemDirectoryW(exe,MAX_PATH)||!GetModuleFileNameW(NULL,host,MAX_PATH))goto failed;lstrcatW(exe,L"\\WindowsPowerShell\\v1.0\\powershell.exe");
    swprintf(command,sizeof(command)/sizeof(command[0]),L"\"%ls\" -NoProfile -STA -ExecutionPolicy Bypass -File \"%ls\" -CatalogPath \"%ls\" -HostVersion %ls -HostExecutable \"%ls\" -RequestedPlugin \"%ls\" -Slot %d -SourceWindow %llu -ActionFile \"%ls\" %ls",exe,script,catalog,MIDDY_PLUGIN_HOST_VERSION,host,id?id:L"",slot,(unsigned long long)(UINT_PTR)source,actionPath,updateOnly?L"-UpdateOnly":L"");
    /* CREATE_NO_WINDOW suppresses the PowerShell console. SW_HIDE also hides
       its first WinForms dialog, leaving an invisible manager holding the UI
       mutex. Interactive plugin windows must receive SW_SHOWNORMAL. */
    {STARTUPINFOW start={0};PROCESS_INFORMATION process={0};start.cb=sizeof(start);start.dwFlags=STARTF_USESHOWWINDOW;start.wShowWindow=SW_SHOWNORMAL;
     if(!CreateProcessW(exe,command,NULL,NULL,FALSE,CREATE_NO_WINDOW,NULL,folder,&start,&process))goto failed;CloseHandle(process.hThread);CloseHandle(process.hProcess);return;}
failed:MessageBoxW(owner,L"无法打开插件管理，请检查用户目录和Windows PowerShell。",L"MiddyDoctorC插件",MB_ICONWARNING);
}
static void invokePlugin(HWND owner,LPCWSTR id,int slot,HWND source,LPCWSTR action){invokePluginMode(owner,id,slot,source,action,FALSE);}
static void pluginCheckUpdate(HWND owner,LPCWSTR id,int slot,HWND source){if(id[0])invokePluginMode(owner,id,slot,source,L"",TRUE);}
static void pluginOpenSettings(HWND owner,LPCWSTR id,int slot,HWND source){
    if(!wcscmp(id,L"privacy-curtain"))invokePlugin(owner,id,slot,source,L"privacy-settings");
}
static void pluginRenameCommand(HWND owner,HWND source,int dpi,LPCWSTR action){(void)dpi;invokePlugin(owner,L"batch-renamer",-1,source,action);}
static HWND pluginRenameActiveWindow(void){return NULL;}
