#define UNICODE
#define _UNICODE
#include <windows.h>
#include <shlobj.h>
#include <stdio.h>
#include <wchar.h>
static WCHAR root[MAX_PATH],command[4096],lastDirectory[MAX_PATH];
static int dispatched=0,checks=0;
static DWORD flags=0;static WORD show=0;
static HRESULT privateFolder(HWND w,int f,HANDLE t,DWORD g,LPWSTR p){(void)w;(void)f;(void)t;(void)g;lstrcpyW(p,root);return S_OK;}
static BOOL captureStart(LPCWSTR a,LPWSTR c,LPSECURITY_ATTRIBUTES p,LPSECURITY_ATTRIBUTES t,BOOL inherit,DWORD f,LPVOID env,LPCWSTR dir,LPSTARTUPINFOW s,LPPROCESS_INFORMATION pi){
 (void)a;(void)p;(void)t;(void)inherit;(void)env;(void)dir;dispatched++;lstrcpynW(command,c,4096);lstrcpynW(lastDirectory,dir,MAX_PATH);flags=f;show=s->wShowWindow;pi->hThread=CreateEventW(NULL,FALSE,FALSE,NULL);pi->hProcess=CreateEventW(NULL,FALSE,FALSE,NULL);return TRUE;
}
#define SHGetFolderPathW privateFolder
#define CreateProcessW captureStart
#include "../plugins.h"
#define CHECK(x,n) do{if(!(x)){printf("FAIL %s line=%d\n",n,__LINE__);return 1;}checks++;printf("PASS %s\n",n);}while(0)
int wmain(int argc,WCHAR**argv){
 setvbuf(stdout,NULL,_IONBF,0);
 CHECK(argc==2||argc==3,"private root provided");lstrcpynW(root,argv[1],MAX_PATH);CHECK(CreateDirectoryW(root,NULL)||(argc==3&&GetLastError()==ERROR_ALREADY_EXISTS),"owned fixture root");
 if(argc==3){
    invokePlugin(NULL,L"privacy-curtain",2,NULL,L"");
    if(!wcscmp(argv[2],L"direct")){
        CHECK(dispatched==1 && wcsstr(command,L"plugin.exe\" --lock") && !wcsstr(command,L"powershell"),"verified curtain starts directly");
        CHECK(wcsstr(lastDirectory,L"\\Plugins\\privacy-curtain\\") && (flags&CREATE_NO_WINDOW) && show==SW_SHOWNORMAL,"plugin working directory and GUI mode");
        pluginOpenSettings(NULL,L"privacy-curtain",2,NULL);
        CHECK(dispatched==2 && wcsstr(command,L"plugin.exe\" --settings"),"settings open without activating curtain");
        pluginCheckUpdate(NULL,L"privacy-curtain",2,NULL);
        CHECK(dispatched==3 && wcsstr(command,L"-UpdateOnly"),"update still uses manager");
    } else {
        CHECK(dispatched==1 && wcsstr(command,L"manager.ps1") && !wcsstr(command,L"--lock"),"unverified curtain goes to manager");
    }
    return 0;
 }
 HMENU menu=pluginContextMenu(L"cursor-switcher");WCHAR label[100]={};GetMenuStringW(menu,PLUGIN_CONTEXT_UPDATE,label,100,MF_BYCOMMAND);
 CHECK(GetMenuItemCount(menu)==2&&wcsstr(label,L"更新插件")&&GetMenuItemID(menu,0)==PLUGIN_CONTEXT_UPDATE,"every occupied plugin offers direct GitHub update");DestroyMenu(menu);
 menu=pluginContextMenu(L"batch-renamer");CHECK(GetMenuItemCount(menu)==7&&GetMenuItemID(menu,0)==PLUGIN_CONTEXT_UPDATE&&GetMenuState(menu,PLUGIN_CONTEXT_UPDATE,MF_BYCOMMAND)!=(UINT)-1,"rename tools remain alongside update entry");DestroyMenu(menu);
 menu=pluginContextMenu(L"");CHECK(GetMenuItemCount(menu)==1&&GetMenuState(menu,PLUGIN_CONTEXT_UPDATE,MF_BYCOMMAND)==(UINT)-1,"empty slot only offers slot management");DestroyMenu(menu);
 menu=pluginContextMenu(L"privacy-curtain");
 CHECK(GetMenuItemCount(menu)==3&&GetMenuItemID(menu,0)==PLUGIN_CONTEXT_UPDATE&&GetMenuItemID(menu,1)==PLUGIN_CONTEXT_SETTINGS&&GetMenuItemID(menu,2)==PLUGIN_CONTEXT_MANAGE,"privacy curtain offers update, settings and slot management");
 DestroyMenu(menu);
 pluginCheckUpdate(NULL,L"cursor-switcher",1,NULL);
 CHECK(dispatched==1&&wcsstr(command,L"-UpdateOnly")&&wcsstr(command,L"-RequestedPlugin \"cursor-switcher\""),"right-click dispatch targets exact plugin in update-only mode");
 CHECK(wcsstr(command,L"-HostVersion 1.2.2")&&wcsstr(command,L"-Slot 1"),"host version and slot survive dispatch");
 CHECK((flags&CREATE_NO_WINDOW)&&show==SW_SHOWNORMAL,"no console and visible update result window");
 WCHAR first[4096];lstrcpyW(first,command);invokePlugin(NULL,L"batch-renamer",0,NULL,L"");
 CHECK(dispatched==2&&!wcsstr(command,L"-UpdateOnly")&&wcscmp(command,first),"normal launch remains separate from update mode");
 pluginCheckUpdate(NULL,L"",2,NULL);CHECK(dispatched==2,"empty slot cannot dispatch an update");
 pluginOpenSettings(NULL,L"privacy-curtain",2,NULL);
 CHECK(dispatched==3&&wcsstr(command,L"-RequestedPlugin \"privacy-curtain\"")&&wcsstr(command,L"-Slot 2")&&!wcsstr(command,L"-UpdateOnly"),"privacy settings target the pinned slot");
 WCHAR actionPath[MAX_PATH];swprintf(actionPath,MAX_PATH,L"%ls\\action.txt",lastDirectory);
 HANDLE action=CreateFileW(actionPath,GENERIC_READ,FILE_SHARE_READ,NULL,OPEN_EXISTING,FILE_ATTRIBUTE_NORMAL,NULL);
 WCHAR actionText[32]={0};DWORD bytes=0;
 CHECK(action!=INVALID_HANDLE_VALUE&&ReadFile(action,actionText,sizeof(actionText)-sizeof(WCHAR),&bytes,NULL)&&actionText[0]==0xfeff&&!wcscmp(actionText+1,L"privacy-settings"),"settings action stays distinct from default activation");
 CloseHandle(action);
 printf("RESULT checks=%d failures=0\n",checks);return 0;
}
