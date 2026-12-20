#include "../data_paths.h"
int wmain(int argc,wchar_t **argv){
    if(argc!=2)return 2;
    return migrateProfile(argv[1])?0:1;
}
