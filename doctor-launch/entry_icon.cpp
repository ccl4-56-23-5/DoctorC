#include "startup.hpp"

#include <shlobj.h>
#include <shellapi.h>
#include <cwctype>

namespace relay {
namespace {

std::wstring expand(const std::wstring& value) {
    const DWORD size = ExpandEnvironmentStringsW(value.c_str(), nullptr, 0);
    if (!size || size > 32768) return {};
    std::wstring result(size, L'\0');
    DWORD written = ExpandEnvironmentStringsW(value.c_str(), result.data(), size);
    if (!written || written > size) return {};
    result.resize(written - 1);
    return result;
}

bool localFile(const std::wstring& path) {
    if (path.size() < 4 || !iswalpha(path[0]) || path[1] != L':' ||
        (path[2] != L'\\' && path[2] != L'/')) return false;
    wchar_t drive[] = {path[0], L':', L'\\', L'\0'};
    if (GetDriveTypeW(drive) != DRIVE_FIXED) return false;
    DWORD attributes = GetFileAttributesW(path.c_str());
    if (attributes == INVALID_FILE_ATTRIBUTES ||
        (attributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT | FILE_ATTRIBUTE_OFFLINE)))
        return false;
    // Inspect the opened resource's effective volume before asking the Shell to read it.
    HANDLE file = CreateFileW(path.c_str(), FILE_READ_ATTRIBUTES, FILE_SHARE_READ | FILE_SHARE_WRITE |
        FILE_SHARE_DELETE, nullptr, OPEN_EXISTING, FILE_FLAG_OPEN_REPARSE_POINT, nullptr);
    if (file == INVALID_HANDLE_VALUE) return false;
    wchar_t finalPath[MAX_PATH]{};
    const DWORD written = GetFinalPathNameByHandleW(file, finalPath, ARRAYSIZE(finalPath), VOLUME_NAME_DOS);
    CloseHandle(file);
    if (written < 7 || written >= ARRAYSIZE(finalPath) || finalPath[5] != L':') return false;
    wchar_t effectiveDrive[] = {finalPath[4], L':', L'\\', L'\0'};
    return GetDriveTypeW(effectiveDrive) == DRIVE_FIXED;
}

HICON fileIcon(const std::wstring& path, int index) {
    if (!localFile(path)) return nullptr;
    HICON icon{};
    ExtractIconExW(path.c_str(), index, &icon, nullptr, 1);
    return icon;
}

HICON executableIcon(std::wstring path) {
    if (path.empty()) return nullptr;
    const auto split = path.find_last_of(L"\\/");
    const auto extension = path.find_last_of(L'.');
    if (extension == std::wstring::npos || (split != std::wstring::npos && extension < split)) path += L".exe";
    if (path.find_first_of(L"\\/:") == std::wstring::npos) {
        wchar_t system[MAX_PATH]{};
        UINT size = GetSystemDirectoryW(system, ARRAYSIZE(system));
        if (!size || size >= ARRAYSIZE(system)) return nullptr;
        path = std::wstring(system) + L'\\' + path;
    }
    return fileIcon(path, 0);
}

HICON commandIcon(const Entry& entry) {
    auto command = entry.type == REG_EXPAND_SZ ? expand(entry.command) : entry.command;
    const auto begin = command.find_first_not_of(L" \t");
    if (begin == std::wstring::npos) return nullptr;
    if (command[begin] == L'"') {
        auto end = command.find(L'"', begin + 1);
        if (end == std::wstring::npos) return nullptr;
        return executableIcon(command.substr(begin + 1, end - begin - 1));
    }
    auto end = command.find_first_of(L" \t", begin);
    for (int candidate = 0; candidate < 16; ++candidate) {
        if (auto icon = executableIcon(command.substr(begin, end - begin))) return icon;
        if (end == std::wstring::npos) break;
        end = command.find_first_of(L" \t", end + 1);
    }
    return nullptr;
}

HICON shortcutIcon(const std::wstring& path) {
    if (!localFile(path)) return nullptr;
    IShellLinkW* link{};
    if (FAILED(CoCreateInstance(CLSID_ShellLink, nullptr, CLSCTX_INPROC_SERVER, IID_IShellLinkW,
        reinterpret_cast<void**>(&link)))) return nullptr;
    IPersistFile* persistence{};
    HICON icon{};
    if (SUCCEEDED(link->QueryInterface(IID_IPersistFile, reinterpret_cast<void**>(&persistence)))) {
        if (SUCCEEDED(persistence->Load(path.c_str(), STGM_READ))) {
            wchar_t location[MAX_PATH]{};
            int index{};
            if (SUCCEEDED(link->GetIconLocation(location, ARRAYSIZE(location), &index)) && location[0])
                icon = fileIcon(expand(location), index);
            if (!icon && SUCCEEDED(link->GetPath(location, ARRAYSIZE(location), nullptr, SLGP_RAWPATH)) && location[0])
                icon = executableIcon(expand(location));
        }
        persistence->Release();
    }
    link->Release();
    return icon;
}

}

HICON loadEntryIcon(const Entry& entry, const Managed* managed) {
    if (entry.source == Source::UserFolder || entry.source == Source::CommonFolder) {
        const auto path = managed ? savedShortcutPath(managed->id) : entry.command;
        if (path.size() >= 4 && CompareStringOrdinal(path.c_str() + path.size() - 4, 4, L".lnk", 4, TRUE) == CSTR_EQUAL)
            return shortcutIcon(path);
        return fileIcon(path, 0);
    }
    return commandIcon(entry);
}

}
