#pragma once
#include <windows.h>
#include <wchar.h>
#include <shlobj.h>

// Reject links and collisions. Renaming in place keeps ACLs and protected bytes.
// Interrupted migrations resume from the first file still using its legacy name.
static int profileEntry(const WCHAR *path, BOOL directory) {
    DWORD attrs=GetFileAttributesW(path);
    if(attrs==INVALID_FILE_ATTRIBUTES) {
        DWORD err=GetLastError();
        return (err==ERROR_FILE_NOT_FOUND||err==ERROR_PATH_NOT_FOUND)?0:-1;
    }
    if((attrs&FILE_ATTRIBUTE_REPARSE_POINT)||!!(attrs&FILE_ATTRIBUTE_DIRECTORY)!=directory)return -1;
    return 1;
}
static BOOL migrateProfile(const WCHAR *base) {
    WCHAR old[MAX_PATH],current[MAX_PATH],from[MAX_PATH],to[MAX_PATH];
    if(!base||!*base||wcslen(base)+wcslen(L"\\MiddyDoctorC\\MiddyDoctorC.initial.ini.tmp")>=MAX_PATH)return FALSE;
    swprintf(old,MAX_PATH,L"%ls\\LiteLaunch",base);
    swprintf(current,MAX_PATH,L"%ls\\MiddyDoctorC",base);
    int a=profileEntry(old,TRUE),b=profileEntry(current,TRUE);
    if(a<0||b<0||(a&&b))return FALSE;
    if(!a&&!b)return TRUE;
    static const WCHAR *suffix[]={L".ini",L".ini.bak",L".initial.ini",L".ini.tmp",L".ini.bak.tmp",L".initial.ini.tmp"};
    for(int pass=0;pass<2;pass++){
        const WCHAR *root=(!pass&&a)?old:current;
        for(size_t i=0;i<sizeof(suffix)/sizeof(suffix[0]);i++){
            swprintf(from,MAX_PATH,L"%ls\\LiteLaunch%ls",root,suffix[i]);
            swprintf(to,MAX_PATH,L"%ls\\MiddyDoctorC%ls",root,suffix[i]);
            int src=profileEntry(from,FALSE),dst=profileEntry(to,FALSE);
            if(src<0||dst<0||(src&&dst))return FALSE;
            if(pass&&src&&!MoveFileW(from,to))return FALSE;
        }
        if(!pass&&a&&!MoveFileW(old,current))return FALSE;
    }
    return TRUE;
}
static BOOL ensureProfile(void) {
    WCHAR base[MAX_PATH];
    if(FAILED(SHGetFolderPathW(NULL,CSIDL_LOCAL_APPDATA|CSIDL_FLAG_CREATE,NULL,SHGFP_TYPE_CURRENT,base)))return FALSE;
    HANDLE lock=CreateMutexW(NULL,FALSE,L"Local\\MiddyDoctorC.ProfileMigration");
    if(!lock)return FALSE;
    DWORD status=WaitForSingleObject(lock,10000);
    BOOL ok=FALSE;
    if(status==WAIT_OBJECT_0||status==WAIT_ABANDONED){
        ok=migrateProfile(base);
        ReleaseMutex(lock);
    }
    CloseHandle(lock);
    return ok;
}
