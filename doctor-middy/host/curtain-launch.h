#pragma once
#include <bcrypt.h>
#include <winver.h>
#define CJSON_HIDE_SYMBOLS
#include "vendor/cjson/cJSON.h"

// Only an already installed, verified curtain can skip the PowerShell manager.
// Unknown layouts, catalog updates and incomplete installs go through the manager.
static BOOL curtainDirectory(LPCWSTR path) {
    DWORD a=GetFileAttributesW(path);
    return a!=INVALID_FILE_ATTRIBUTES && (a&FILE_ATTRIBUTE_DIRECTORY) && !(a&FILE_ATTRIBUTE_REPARSE_POINT);
}
static HANDLE curtainOpen(LPCWSTR path) {
    return CreateFileW(path,GENERIC_READ,FILE_SHARE_READ,NULL,OPEN_EXISTING,
                       FILE_FLAG_OPEN_REPARSE_POINT|FILE_FLAG_SEQUENTIAL_SCAN,NULL);
}
static BYTE *curtainRead(HANDLE f,DWORD minimum,DWORD maximum,DWORD *size) {
    BY_HANDLE_FILE_INFORMATION info;
    if(f==INVALID_HANDLE_VALUE || !GetFileInformationByHandle(f,&info) ||
       (info.dwFileAttributes&(FILE_ATTRIBUTE_DIRECTORY|FILE_ATTRIBUTE_REPARSE_POINT)) ||
       info.nFileSizeHigh || info.nFileSizeLow<minimum || info.nFileSizeLow>maximum)return NULL;
    *size=info.nFileSizeLow;
    BYTE *data=malloc(*size+1); DWORD read=0;
    if(!data || !ReadFile(f,data,*size,&read,NULL) || read!=*size){free(data);return NULL;}
    data[*size]=0;
    return data;
}
static cJSON *curtainReadJson(LPCWSTR path) {
    HANDLE f=curtainOpen(path); DWORD size=0;
    if(f==INVALID_HANDLE_VALUE)return NULL;
    BYTE *bytes=curtainRead(f,2,256*1024,&size);
    CloseHandle(f);
    if(!bytes)return NULL;
    cJSON *doc=memchr(bytes,0,size)?NULL:cJSON_ParseWithLengthOpts((char*)bytes,size+1,NULL,1);
    free(bytes);
    return doc;
}
static const char *curtainField(const cJSON *object,const char *name) {
    const cJSON *field=cJSON_GetObjectItemCaseSensitive(object,name);
    return cJSON_IsString(field)?field->valuestring:"";
}
static const cJSON *curtainEntry(const cJSON *catalog) {
    const cJSON *plugins=cJSON_GetObjectItemCaseSensitive(catalog,"plugins"),*entry=NULL,*item=NULL;
    if(cJSON_GetNumberValue(cJSON_GetObjectItemCaseSensitive(catalog,"schemaVersion"))!=1 ||
       !cJSON_IsArray(plugins) || cJSON_GetArraySize(plugins)>40)return NULL;
    cJSON_ArrayForEach(item,plugins) {
        if(strcmp(curtainField(item,"id"),"privacy-curtain"))continue;
        if(entry)return NULL;
        entry=item;
    }
    return entry;
}
// Three bounded decimal components, also used to construct the directory name.
static ULONGLONG curtainVersion(const char *s) {
    ULONGLONG value=0;
    for(int i=0;i<3;i++) {
        unsigned part=0;
        if(*s<'0'||*s>'9')return 0;
        if(*s=='0' && s[1]>='0' && s[1]<='9')return 0;
        do {
            part=part*10+(*s++-'0');
            if(part>65535)return 0;
        } while(*s>='0'&&*s<='9');
        value=(value<<16)|part;
        if(i<2 && *s++!='.')return 0;
    }
    return *s?0:value;
}
static BOOL curtainDigest(HANDLE file,const char *expected) {
    if(strlen(expected)!=64)return FALSE;
    DWORD size=0;
    BYTE *data=curtainRead(file,4096,64*1024*1024,&size);
    if(!data)return FALSE;
    BYTE digest[32]; BCRYPT_ALG_HANDLE algorithm=NULL;
    BOOL ok=BCryptOpenAlgorithmProvider(&algorithm,BCRYPT_SHA256_ALGORITHM,NULL,0)==0;
    if(ok){
        ok=BCryptHash(algorithm,NULL,0,data,size,digest,sizeof(digest))==0;
        BCryptCloseAlgorithmProvider(algorithm,0);
    }
    free(data);
    if(!ok)return FALSE;
    char hex[65];
    for(unsigned i=0;i<sizeof(digest);i++)sprintf(hex+i*2,"%02X",digest[i]);
    return !_stricmp(hex,expected);
}
static BOOL curtainProduct(LPCWSTR path,ULONGLONG version) {
    DWORD ignored=0,size=GetFileVersionInfoSizeW(path,&ignored);
    if(!size || size>1024*1024)return FALSE;
    void *data=malloc(size); UINT bytes=0; VS_FIXEDFILEINFO *info=NULL;
    WORD *language=NULL; WCHAR *product=NULL,query[96]; BOOL ok=FALSE;
    if(data && GetFileVersionInfoW(path,0,size,data) &&
       VerQueryValueW(data,L"\\",(void**)&info,&bytes) && bytes>=sizeof(*info) &&
       info->dwSignature==VS_FFI_SIGNATURE &&
       (((ULONGLONG)info->dwFileVersionMS<<32)|info->dwFileVersionLS)==(version<<16) &&
       VerQueryValueW(data,L"\\VarFileInfo\\Translation",(void**)&language,&bytes) && bytes>=4) {
        swprintf(query,96,L"\\StringFileInfo\\%04x%04x\\ProductName",language[0],language[1]);
        ok=VerQueryValueW(data,query,(void**)&product,&bytes) && bytes && !wcscmp(product,L"LiteLaunch Privacy Curtain");
    }
    free(data);
    return ok;
}
static BOOL curtainLaunchInstalled(LPCWSTR root,LPCWSTR hostVersion,BOOL settings) {
    WCHAR path[MAX_PATH],dir[MAX_PATH],exe[MAX_PATH],command[MAX_PATH+32];
    char hv[32]; BOOL launched=FALSE;
    HANDLE binary=INVALID_HANDLE_VALUE;
    cJSON *local=NULL,*catalog=NULL,*cache=NULL;
    DWORD len=GetModuleFileNameW(NULL,path,MAX_PATH);
    if(!len || len>=MAX_PATH || wcslen(root)>MAX_PATH-50 ||
       !WideCharToMultiByte(CP_UTF8,0,hostVersion,-1,hv,sizeof(hv),NULL,NULL))return FALSE;
    WCHAR *slash=wcsrchr(path,L'\\');
    if(!slash || slash-path>MAX_PATH-80)return FALSE;
    *slash=0;
    lstrcatW(path,L"\\Plugins");if(!curtainDirectory(path))return FALSE;
    lstrcatW(path,L"\\privacy-curtain");if(!curtainDirectory(path))return FALSE;
    swprintf(dir,MAX_PATH,L"%ls\\installed.json",path);
    local=curtainReadJson(dir);
    if(!local)goto finish;
    const char *v=curtainField(local,"version"),*hash=curtainField(local,"sha256");
    ULONGLONG version=curtainVersion(v),minimum=curtainVersion(curtainField(local,"minHostVersion"));
    if(!version || !minimum || minimum>curtainVersion(hv) ||
       strcmp(curtainField(local,"id"),"privacy-curtain") ||
       strcmp(curtainField(local,"productName"),"LiteLaunch Privacy Curtain"))goto finish;
    HRSRC resource=FindResourceW(NULL,MAKEINTRESOURCEW(304),RT_RCDATA);
    if(!resource)goto finish;
    const char *bytes=LockResource(LoadResource(NULL,resource));
    if(!bytes)goto finish;
    catalog=cJSON_ParseWithLength(bytes,SizeofResource(NULL,resource));
    const cJSON *entry=curtainEntry(catalog);
    ULONGLONG builtin=curtainVersion(curtainField(entry,"version"));
    if(!builtin || version<builtin || (version==builtin && _stricmp(hash,curtainField(entry,"sha256"))))goto finish;
    swprintf(dir,MAX_PATH,L"%ls\\Plugins",root);
    DWORD attrs=GetFileAttributesW(dir);
    if(attrs!=INVALID_FILE_ATTRIBUTES) {
        if(!(attrs&FILE_ATTRIBUTE_DIRECTORY) || (attrs&FILE_ATTRIBUTE_REPARSE_POINT))goto finish;
    } else if(GetLastError()!=ERROR_FILE_NOT_FOUND && GetLastError()!=ERROR_PATH_NOT_FOUND)goto finish;
    lstrcatW(dir,L"\\catalog-cache.json");
    if(GetFileAttributesW(dir)!=INVALID_FILE_ATTRIBUTES) {
        cache=curtainReadJson(dir);
        const cJSON *cached=curtainEntry(cache);
        ULONGLONG cv=curtainVersion(curtainField(cached,"version"));
        if(!cv || cv>version || (cv==version && _stricmp(hash,curtainField(cached,"sha256"))))goto finish;
    } else if(GetLastError()!=ERROR_FILE_NOT_FOUND && GetLastError()!=ERROR_PATH_NOT_FOUND)goto finish;

    swprintf(dir,MAX_PATH,L"%ls\\%hs",path,v);
    if(!curtainDirectory(dir))goto finish;
    swprintf(exe,MAX_PATH,L"%ls\\plugin.exe",dir);
    // Hold the read-only share until CreateProcess has opened the verified image.
    binary=curtainOpen(exe);
    if(!curtainDigest(binary,hash) || !curtainProduct(exe,version))goto finish;
    swprintf(command,MAX_PATH+32,L"\"%ls\" %ls",exe,settings?L"--settings":L"--lock");
    STARTUPINFOW start={0};PROCESS_INFORMATION process={0};
    start.cb=sizeof(start);start.dwFlags=STARTF_USESHOWWINDOW;start.wShowWindow=SW_SHOWNORMAL;
    launched=CreateProcessW(exe,command,NULL,NULL,FALSE,CREATE_NO_WINDOW,NULL,dir,&start,&process);
    if(launched){CloseHandle(process.hThread);CloseHandle(process.hProcess);}
finish:
    if(binary!=INVALID_HANDLE_VALUE)CloseHandle(binary);
    cJSON_Delete(cache);cJSON_Delete(catalog);cJSON_Delete(local);
    return launched;
}
