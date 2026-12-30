// Same slot entry point in both hosts, with an isolated profile and QPC origin.
#ifndef _WIN32_WINNT
#define _WIN32_WINNT 0x0A00
#endif
#include <windows.h>
#include <shlobj.h>
#include <wchar.h>
#include <stdio.h>
static WCHAR path[MAX_PATH];
static HRESULT privateRoot(HWND a,int b,HANDLE c,DWORD d,LPWSTR folder){
    (void)a;(void)b;(void)c;(void)d;lstrcpyW(folder,path);return S_OK;
}
#define SHGetFolderPathW privateRoot
#define MessageBoxW(...) (ExitProcess(90),0)
#include "plugins.h"
int wmain(int argc, WCHAR **argv) {
    LARGE_INTEGER start;
    WCHAR tick[32];
    if(argc!=2 || wcslen(argv[1])>=MAX_PATH-90)return 1;
    lstrcpynW(path,argv[1],MAX_PATH);
    QueryPerformanceCounter(&start);
    swprintf(tick,32,L"%lld",(long long)start.QuadPart);
    if(!SetEnvironmentVariableW(L"MIDDY_QA_QPC",tick))return 2;
    invokePlugin(NULL,L"privacy-curtain",2,NULL,L"");
    return 0;
}
