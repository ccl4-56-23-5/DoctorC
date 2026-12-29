#include "startup.hpp"

#include <sddl.h>
#include <shellapi.h>
#include <shlobj.h>
#include <tlhelp32.h>
#include <algorithm>
#include <optional>

namespace relay {
namespace {

#ifdef STARTRELAY_TEST
constexpr wchar_t runKey[] = L"Software\\StartupRelayFixtureRun";
constexpr wchar_t approvedKey[] = L"Software\\StartupRelayFixtureApproved\\";
constexpr wchar_t dataName[] = L"StartupRelayFixture";
constexpr wchar_t fixtureMachineRun32[] = L"Software\\StartupRelayFixture\\MachineRun32";
#else
constexpr wchar_t runKey[] = L"Software\\Microsoft\\Windows\\CurrentVersion\\Run";
constexpr wchar_t approvedKey[] = L"Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\StartupApproved\\";
constexpr wchar_t dataName[] = L"StartupRelay";
#endif

constexpr wchar_t machineRunKey[] = L"Software\\Microsoft\\Windows\\CurrentVersion\\Run";

struct Key {
    HKEY handle{};
    Key(HKEY base, const std::wstring& path, REGSAM access, bool create = false) {
        if (create)
            RegCreateKeyExW(base, path.c_str(), 0, nullptr, 0, access, nullptr, &handle, nullptr);
        else
            RegOpenKeyExW(base, path.c_str(), 0, access, &handle);
    }
    ~Key() { if (handle) RegCloseKey(handle); }
    Key(const Key&) = delete;
    Key& operator=(const Key&) = delete;
};

struct Value {
    DWORD type{};
    std::vector<BYTE> bytes;
};

std::optional<Value> readValue(HKEY key, const wchar_t* name) {
    if (!key) return {};
    Value result;
    DWORD size{};
    if (RegQueryValueExW(key, name, nullptr, &result.type, nullptr, &size) != ERROR_SUCCESS ||
        size > 65536) return {};
    result.bytes.resize(size + 2 * sizeof(wchar_t));
    if (RegQueryValueExW(key, name, nullptr, &result.type, result.bytes.data(), &size) != ERROR_SUCCESS)
        return {};
    result.bytes.resize(size);
    return result;
}

std::wstring stringValue(HKEY key, const wchar_t* name, DWORD* type = nullptr) {
    auto value = readValue(key, name);
    if (!value || (value->type != REG_SZ && value->type != REG_EXPAND_SZ) ||
        value->bytes.size() % sizeof(wchar_t)) return {};
    if (type) *type = value->type;
    std::wstring result(value->bytes.size() / sizeof(wchar_t), L'\0');
    if (!result.empty()) memcpy(result.data(), value->bytes.data(), value->bytes.size());
    result.resize(wcslen(result.c_str()));
    return result;
}

DWORD number(HKEY key, const wchar_t* name, DWORD fallback = 0) {
    DWORD result{}, size = sizeof(result);
    if (!key || RegGetValueW(key, nullptr, name, RRF_RT_REG_DWORD, nullptr, &result, &size) != ERROR_SUCCESS)
        return fallback;
    return result;
}

bool setNumber(HKEY key, const wchar_t* name, DWORD value) {
    return key && RegSetValueExW(key, name, 0, REG_DWORD,
        reinterpret_cast<const BYTE*>(&value), sizeof(value)) == ERROR_SUCCESS;
}

bool setString(HKEY key, const wchar_t* name, const std::wstring& value, DWORD type = REG_SZ) {
    return key && RegSetValueExW(key, name, 0, type, reinterpret_cast<const BYTE*>(value.c_str()),
        static_cast<DWORD>((value.size() + 1) * sizeof(wchar_t))) == ERROR_SUCCESS;
}

std::wstring knownPath(REFKNOWNFOLDERID id) {
    PWSTR path{};
    if (FAILED(SHGetKnownFolderPath(id, 0, nullptr, &path))) return {};
    std::wstring result(path);
    CoTaskMemFree(path);
    return result;
}

std::wstring dataPath() {
    auto root = knownPath(FOLDERID_LocalAppData);
    return root.empty() ? root : root + L"\\" + dataName;
}

std::wstring startupPath(bool common = false) {
#ifdef STARTRELAY_TEST
    return common || dataPath().empty() ? L"" : dataPath() + L"\\Startup";
#else
    return knownPath(common ? FOLDERID_CommonStartup : FOLDERID_Startup);
#endif
}

std::wstring originalPath(const Entry& item) {
    auto folder = startupPath(item.source == Source::CommonFolder);
    return folder.empty() ? folder : folder + L"\\" + item.name;
}

std::wstring backupPath(DWORD id) {
    auto folder = dataPath();
    return folder.empty() ? folder : folder + L"\\" + std::to_wstring(id) + L".lnk";
}

bool sameText(const std::wstring& a, const std::wstring& b) {
    return CompareStringOrdinal(a.c_str(), -1, b.c_str(), -1, TRUE) == CSTR_EQUAL;
}

bool safeShortcutName(const std::wstring& name) {
    return name.size() > 4 && sameText(name.substr(name.size() - 4), L".lnk") &&
        name.find_first_of(L"\\/:") == std::wstring::npos;
}

bool validShortcut(const std::wstring& path) {
    WIN32_FILE_ATTRIBUTE_DATA info{};
    return !path.empty() && GetFileAttributesExW(path.c_str(), GetFileExInfoStandard, &info) &&
        !(info.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT)) &&
        info.nFileSizeHigh == 0 && info.nFileSizeLow > 0 && info.nFileSizeLow <= 1024 * 1024;
}

std::optional<std::vector<BYTE>> shortcutBytes(const std::wstring& path) {
    if (!validShortcut(path)) return {};
    HANDLE file = CreateFileW(path.c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING,
        FILE_FLAG_OPEN_REPARSE_POINT, nullptr);
    if (file == INVALID_HANDLE_VALUE) return {};
    BY_HANDLE_FILE_INFORMATION info{};
    DWORD length{};
    std::optional<std::vector<BYTE>> result;
    if (GetFileInformationByHandle(file, &info) &&
        !(info.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT)) &&
        info.nFileSizeHigh == 0 && info.nFileSizeLow > 0 && info.nFileSizeLow <= 1024 * 1024) {
        std::vector<BYTE> bytes(info.nFileSizeLow);
        if (ReadFile(file, bytes.data(), info.nFileSizeLow, &length, nullptr) && length == info.nFileSizeLow)
            result = std::move(bytes);
    }
    CloseHandle(file);
    return result;
}

bool writeShortcut(const std::wstring& path, const std::vector<BYTE>& bytes) {
    auto temporary = path + L".relay-tmp";
    HANDLE file = CreateFileW(temporary.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_NEW,
        FILE_ATTRIBUTE_NORMAL, nullptr);
    if (file == INVALID_HANDLE_VALUE) return false;
    DWORD length{};
    bool ok = WriteFile(file, bytes.data(), static_cast<DWORD>(bytes.size()), &length, nullptr) &&
        length == bytes.size() && FlushFileBuffers(file);
    CloseHandle(file);
    if (ok && MoveFileExW(temporary.c_str(), path.c_str(), MOVEFILE_WRITE_THROUGH)) return true;
    DeleteFileW(temporary.c_str());
    return false;
}

bool missingFile(const std::wstring& path) {
    if (path.empty() || GetFileAttributesW(path.c_str()) != INVALID_FILE_ATTRIBUTES) return false;
    DWORD error = GetLastError();
    return error == ERROR_FILE_NOT_FOUND || error == ERROR_PATH_NOT_FOUND;
}

struct Target { std::wstring path, args; };

std::optional<Target> parseTarget(const std::wstring& line) {
    const auto begin=line.find_first_not_of(L" \t");
    if (begin==line.npos) return {};
    const bool quoted=line[begin]==L'"';
    const auto start=begin+quoted;
    if (line.size()<start+7 || line[start+1]!=L':' || line[start+2]!=L'\\') return {};
    auto end=line.find(L'"',start);
    if (!quoted) {
        // Updaters may omit quotes around Program Files paths.
        end=start;
        while ((end=line.find_first_of(L" \t\"",end))!=line.npos) {
            if (line[end]==L'"') return {};
            if (end>=start+4 && sameText(line.substr(end-4,4),L".exe")) break;
            if (end+1<line.size() && (line[end+1]==L'-' || line[end+1]==L'/')) return {};
            ++end;
        }
        if (end==line.npos) end=line.size();
    } else if (end==line.npos) return {};
    auto path=line.substr(start,end-start);
    if (path.size()<7 || path.find_first_of(L":/*?\"",2)!=path.npos ||
        !sameText(path.substr(path.size()-4),L".exe")) return {};
    const auto tail=end+quoted;
    if (tail<line.size() && line[tail]!=L' ' && line[tail]!=L'\t') return {};
    const auto args=line.find_first_not_of(L" \t",tail);
    return Target{path,args==line.npos ? L"" : line.substr(args)};
}

bool missingRunTarget(const Entry& item) {
    std::wstring command = item.command;
    if (item.type == REG_EXPAND_SZ) {
        const DWORD size = ExpandEnvironmentStringsW(command.c_str(), nullptr, 0);
        if (!size || size > 32768) return false;
        std::wstring expanded(size, L'\0');
        const DWORD written = ExpandEnvironmentStringsW(command.c_str(), expanded.data(), size);
        if (!written || written > size) return false;
        expanded.resize(written - 1);
        command = std::move(expanded);
    }
    auto target=parseTarget(command);
    if (!target) return false;
    const auto& path=target->path;
    const wchar_t drive[]{path[0], L':', L'\\', L'\0'};
    return GetDriveTypeW(drive) == DRIVE_FIXED && missingFile(path);
}

bool enabled(HKEY hive, const wchar_t* category, const std::wstring& name) {
    Key approval(hive, std::wstring(approvedKey) + category, KEY_QUERY_VALUE | KEY_WOW64_64KEY);
    auto value = readValue(approval.handle, name.c_str());
    if (!value) return true;
    return value->type == REG_BINARY && value->bytes.size() >= 4 &&
        (value->bytes[0] == 2 || value->bytes[0] == 4 || value->bytes[0] == 6);
}

struct ApprovalLocation { HKEY hive; const wchar_t* category; };

bool systemStartupSource(Source source) {
    return source == Source::MachineRun || source == Source::MachineRun32 || source == Source::CommonFolder;
}

bool folderSource(Source source) {
    return source == Source::UserFolder || source == Source::CommonFolder;
}

ApprovalLocation approvalLocation(Source source) {
    switch (source) {
    case Source::UserRun: return {HKEY_CURRENT_USER, L"Run"};
    case Source::UserFolder: return {HKEY_CURRENT_USER, L"StartupFolder"};
    case Source::MachineRun: return {HKEY_LOCAL_MACHINE, L"Run"};
#ifdef STARTRELAY_TEST
    case Source::MachineRun32: return {HKEY_CURRENT_USER, L"Run32"};
#else
    case Source::MachineRun32: return {HKEY_LOCAL_MACHINE, L"Run32"};
#endif
    case Source::CommonFolder: return {HKEY_LOCAL_MACHINE, L"StartupFolder"};
    }
    return {nullptr, L""};
}

bool supportedApproval(const std::optional<Value>& value) {
    return !value || (value->type == REG_BINARY && value->bytes.size() == 12 &&
        value->bytes[0] >= 2 && value->bytes[0] <= 7 &&
        value->bytes[1] == 0 && value->bytes[2] == 0 && value->bytes[3] == 0);
}

struct RunLocation { HKEY hive; const wchar_t* path; REGSAM view; };

RunLocation runLocation(Source source) {
    if (source == Source::UserRun) return {HKEY_CURRENT_USER, runKey, KEY_WOW64_64KEY};
#ifdef STARTRELAY_TEST
    if (source == Source::MachineRun32) return {HKEY_CURRENT_USER, fixtureMachineRun32, KEY_WOW64_64KEY};
#endif
    return {HKEY_LOCAL_MACHINE, machineRunKey,
        static_cast<REGSAM>(source == Source::MachineRun32 ? KEY_WOW64_32KEY : KEY_WOW64_64KEY)};
}

void readRun(std::vector<Entry>& result, Source source) {
    const auto location = runLocation(source);
    const auto approval = approvalLocation(source);
    Key key(location.hive, location.path, KEY_QUERY_VALUE | location.view);
    if (!key.handle) return;
    std::vector<wchar_t> name(16384);
    for (DWORD index = 0;; ++index) {
        DWORD size = static_cast<DWORD>(name.size());
        auto status = RegEnumValueW(key.handle, index, name.data(), &size, nullptr, nullptr, nullptr, nullptr);
        if (status == ERROR_NO_MORE_ITEMS) break;
        if (status != ERROR_SUCCESS) return;
        if (!size) continue;
        Entry item{source, std::wstring(name.data(), size)};
        item.command = stringValue(key.handle, item.name.c_str(), &item.type);
        item.enabled = enabled(approval.hive, approval.category, item.name);
        item.targetMissing = missingRunTarget(item);
        item.eligible = source == Source::UserRun && !item.command.empty() && !item.targetMissing &&
            !sameText(item.name, L"StartupRelay");
        if (!item.command.empty()) result.push_back(std::move(item));
    }
}

void readFolder(std::vector<Entry>& result, Source source, bool common) {
    auto folder = startupPath(common);
    if (folder.empty()) return;
    WIN32_FIND_DATAW found{};
    HANDLE search = FindFirstFileW((folder + L"\\*").c_str(), &found);
    if (search == INVALID_HANDLE_VALUE) return;
    do {
        if (found.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_HIDDEN)) continue;
        if (sameText(found.cFileName, L"desktop.ini")) continue;
        Entry item{source, found.cFileName, folder + L"\\" + found.cFileName};
        item.enabled = enabled(common ? HKEY_LOCAL_MACHINE : HKEY_CURRENT_USER, L"StartupFolder", item.name);
        item.eligible = !common && safeShortcutName(item.name) && validShortcut(item.command);
        result.push_back(std::move(item));
    } while (FindNextFileW(search, &found));
    FindClose(search);
}

std::wstring itemsKey() { return std::wstring(settingsKey) + L"\\Items"; }
std::wstring itemKey(DWORD id) { return itemsKey() + L"\\" + std::to_wstring(id); }

struct Records {
    std::vector<Managed> active;
    std::vector<Entry> exclusions;
};

Records readRecords() {
    Key items(HKEY_CURRENT_USER, itemsKey(), KEY_ENUMERATE_SUB_KEYS);
    Records result;
    if (!items.handle) return result;
    for (DWORD index = 0;; ++index) {
        wchar_t name[32];
        DWORD size = ARRAYSIZE(name);
        auto status = RegEnumKeyExW(items.handle, index, name, &size, nullptr, nullptr, nullptr, nullptr);
        if (status == ERROR_NO_MORE_ITEMS) break;
        if (status == ERROR_MORE_DATA) continue;
        if (status != ERROR_SUCCESS) break;
        wchar_t* end{};
        unsigned long id = wcstoul(name, &end, 10);
        if (!id || *end || std::to_wstring(id) != name) continue;
        Key key(HKEY_CURRENT_USER, itemKey(id), KEY_QUERY_VALUE);
        DWORD mode = number(key.handle, L"Mode");
        DWORD source = number(key.handle, L"Source", MAXDWORD);
        if (mode < 1 || mode > 4 || source > static_cast<DWORD>(Source::CommonFolder) ||
            (mode != 4 && source > static_cast<DWORD>(Source::UserFolder))) continue;
        Entry entry{static_cast<Source>(source), stringValue(key.handle, L"Name")};
        if (entry.name.empty() || (folderSource(entry.source) && !safeShortcutName(entry.name))) continue;
        entry.command = stringValue(key.handle, L"Command", &entry.type);
        if (!folderSource(entry.source)) entry.targetMissing = missingRunTarget(entry);
        const auto approval=approvalLocation(entry.source);
        entry.enabled=enabled(approval.hive,approval.category,entry.name);
        if (mode == 2)
            result.exclusions.push_back(std::move(entry));
        else
            result.active.push_back({std::move(entry), id, number(key.handle, L"Rank", id), mode == 3,
                mode == 4, number(key.handle,L"NativeWasEnabled") != 0});
    }
    std::sort(result.active.begin(), result.active.end(), [](const Managed& a, const Managed& b) {
        return a.rank == b.rank ? a.id < b.id : a.rank < b.rank;
    });
    return result;
}

bool sourceMatchesBackup(const Entry& current, const Managed& item) {
    if (!folderSource(current.source))
        return current.type == item.entry.type && current.command == item.entry.command;
    auto original = shortcutBytes(originalPath(current));
    auto backup = shortcutBytes(backupPath(item.id));
    return original && backup && *original == *backup;
}

bool suppress(const Entry& current, const Managed& item) {
    if (!sourceMatchesBackup(current, item)) return false;
    if (current.source == Source::UserFolder) return DeleteFileW(originalPath(current).c_str()) != FALSE;
    Key run(HKEY_CURRENT_USER, runKey, KEY_QUERY_VALUE | KEY_SET_VALUE | KEY_WOW64_64KEY);
    DWORD type{};
    auto command = stringValue(run.handle, current.name.c_str(), &type);
    return type == item.entry.type && command == item.entry.command &&
        RegDeleteValueW(run.handle, current.name.c_str()) == ERROR_SUCCESS;
}

bool restoreOriginal(const Managed& item) {
    const auto& entry = item.entry;
    if (entry.source == Source::UserFolder) {
        auto destination = originalPath(entry);
        if (!missingFile(destination)) return validShortcut(destination);
        auto bytes = shortcutBytes(backupPath(item.id));
        return bytes && writeShortcut(destination, *bytes);
    }
    Key run(HKEY_CURRENT_USER, runKey, KEY_QUERY_VALUE | KEY_SET_VALUE | KEY_WOW64_64KEY, true);
    if (!run.handle) return false;
    auto status = RegQueryValueExW(run.handle, entry.name.c_str(), nullptr, nullptr, nullptr, nullptr);
    if (status == ERROR_SUCCESS) return true;
    return status == ERROR_FILE_NOT_FOUND && !entry.command.empty() &&
        setString(run.handle, entry.name.c_str(), entry.command, entry.type) &&
        RegFlushKey(run.handle) == ERROR_SUCCESS;
}

}

std::wstring userSid() {
    HANDLE token{};
    if (!OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token)) return {};
    DWORD size{};
    GetTokenInformation(token, TokenUser, nullptr, 0, &size);
    std::vector<BYTE> data(size);
    std::wstring result;
    if (size && GetTokenInformation(token, TokenUser, data.data(), size, &size)) {
        LPWSTR sid{};
        if (ConvertSidToStringSidW(reinterpret_cast<TOKEN_USER*>(data.data())->User.Sid, &sid)) {
            result = sid;
            LocalFree(sid);
        }
    }
    CloseHandle(token);
    return result;
}

Lock::Lock() {
    auto sid = userSid();
    if (sid.empty()) return;
    auto name = L"Global\\" + std::wstring(dataName) + L"-" + sid;
    handle = CreateMutexW(nullptr, FALSE, name.c_str());
    if (handle) {
        DWORD result = WaitForSingleObject(handle, 3000);
        acquired = result == WAIT_OBJECT_0 || result == WAIT_ABANDONED;
    }
}

Lock::~Lock() {
    if (acquired) ReleaseMutex(handle);
    if (handle) CloseHandle(handle);
}

std::wstring executablePath() {
    std::wstring result(32768, L'\0');
    DWORD size = GetModuleFileNameW(nullptr, result.data(), static_cast<DWORD>(result.size()));
    if (!size || size >= result.size()) return {};
    result.resize(size);
    return result;
}

std::wstring savedShortcutPath(DWORD id) { return backupPath(id); }

std::wstring sourceName(Source source) {
    switch (source) {
    case Source::UserRun: return L"当前用户 · 注册表";
    case Source::UserFolder: return L"当前用户 · 启动文件夹";
    case Source::MachineRun: return L"所有用户 · 注册表";
    case Source::MachineRun32: return L"所有用户 · 32 位注册表";
    case Source::CommonFolder: return L"所有用户 · 启动文件夹";
    }
    return {};
}

std::wstring readSummary() {
    Key key(HKEY_CURRENT_USER, settingsKey, KEY_QUERY_VALUE);
    return stringValue(key.handle, L"LastRun");
}

bool writeSummary(const std::wstring& summary) {
    Key key(HKEY_CURRENT_USER, settingsKey, KEY_SET_VALUE);
    return setString(key.handle, L"LastRun", summary);
}

std::wstring readCheckpoint() {
    Key key(HKEY_CURRENT_USER, settingsKey, KEY_QUERY_VALUE);
    return stringValue(key.handle, L"RunCheckpoint");
}

bool writeCheckpoint(const std::wstring& checkpoint) {
    Key key(HKEY_CURRENT_USER, settingsKey, KEY_SET_VALUE);
    return setString(key.handle, L"RunCheckpoint",checkpoint);
}

Preferences preferences() {
    Key key(HKEY_CURRENT_USER, settingsKey, KEY_QUERY_VALUE);
    DWORD timing = number(key.handle, L"Timing", MAKELONG(30, 3));
    return {std::min<DWORD>(LOWORD(timing), 600), std::min<DWORD>(HIWORD(timing) & 0x7fff, 120),
        (timing & 0x80000000) != 0};
}

bool savePreferences(const Preferences& value) {
    Key key(HKEY_CURRENT_USER, settingsKey, KEY_SET_VALUE, true);
    DWORD timing = MAKELONG(value.delay, value.gap);
    if (value.automatic) timing |= 0x80000000;
    return setNumber(key.handle, L"Timing", timing);
}

std::vector<Entry> discover() {
    std::vector<Entry> result;
    readRun(result, Source::UserRun);
    readFolder(result, Source::UserFolder, false);
#ifndef STARTRELAY_TEST
    readRun(result, Source::MachineRun);
    readFolder(result, Source::CommonFolder, true);
#endif
    readRun(result, Source::MachineRun32);
    std::sort(result.begin(), result.end(), [](const Entry& a, const Entry& b) {
        if (a.source != b.source) return a.source < b.source;
        return CompareStringOrdinal(a.name.c_str(), -1, b.name.c_str(), -1, TRUE) == CSTR_LESS_THAN;
    });
    return result;
}

bool sameEntry(const Entry& first, const Entry& second) {
    return first.source == second.source && sameText(first.name, second.name);
}

std::vector<Managed> managedEntries() { return readRecords().active; }

std::vector<Managed> queue() {
    auto items = managedEntries();
    std::erase_if(items, [](const Managed& item) { return item.blocked; });
    return items;
}

bool canBlockStartup(const Entry& entry) {
    return entry.enabled && (entry.eligible || (entry.source == Source::UserRun &&
        entry.targetMissing && !sameText(entry.name, L"StartupRelay"))) && !hasIndependentStartup(entry);
}

static bool saveAndSuppress(const Entry& entry, bool blocked) {
    if (!canBlockStartup(entry) || (!blocked && !entry.eligible)) return false;
    auto existing = managedEntries();
    for (const auto& item : existing)
        if (sameEntry(entry, item.entry)) return false;
    Key root(HKEY_CURRENT_USER, settingsKey, KEY_QUERY_VALUE | KEY_SET_VALUE, true);
    DWORD id = number(root.handle, L"NextId", 1);
    if (!id || id == MAXDWORD || !setNumber(root.handle, L"NextId", id + 1) ||
        RegFlushKey(root.handle) != ERROR_SUCCESS) return false;
    std::wstring backup;
    if (entry.source == Source::UserFolder) {
        backup = backupPath(id);
        auto bytes = shortcutBytes(originalPath(entry));
        if (backup.empty() || !bytes) return false;
        auto folder = dataPath();
        if (!CreateDirectoryW(folder.c_str(), nullptr) && GetLastError() != ERROR_ALREADY_EXISTS) return false;
        if (!writeShortcut(backup, *bytes)) return false;
    }
    const DWORD rank = existing.empty() ? id : std::max(id, existing.back().rank + 1);
    Key saved(HKEY_CURRENT_USER, itemKey(id), KEY_SET_VALUE, true);
    const bool committed = setNumber(saved.handle, L"Source", static_cast<DWORD>(entry.source)) &&
        setString(saved.handle, L"Name", entry.name) && setString(saved.handle, L"Command",
            entry.source == Source::UserRun ? entry.command : L"",
            entry.source == Source::UserRun ? entry.type : REG_SZ) &&
        setNumber(saved.handle, L"Rank", rank) && setNumber(saved.handle, L"Mode", blocked ? 3 : 1) &&
        RegFlushKey(saved.handle) == ERROR_SUCCESS;
    if (committed && suppress(entry, {entry, id, rank})) return true;
    if (RegDeleteTreeW(HKEY_CURRENT_USER, itemKey(id).c_str()) == ERROR_SUCCESS && !backup.empty())
        DeleteFileW(backup.c_str());
    return false;
}

bool takeOver(const Entry& entry) { return saveAndSuppress(entry, false); }
bool blockStartup(const Entry& entry) { return saveAndSuppress(entry, true); }

bool setBlocked(const Managed& item, bool blocked) {
    if (hasIndependentStartup(item.entry) || (!blocked && (item.entry.targetMissing || !item.entry.enabled))) return false;
    const auto original = discover();
    const auto current = std::find_if(original.begin(), original.end(), [&](const Entry& entry) {
        return sameEntry(entry, item.entry);
    });
    if (current != original.end() && current->enabled && !suppress(*current, item)) return false;
    Key key(HKEY_CURRENT_USER, itemKey(item.id), KEY_QUERY_VALUE | KEY_SET_VALUE);
    const DWORD previous = number(key.handle, L"Mode");
    if (previous != 1 && previous != 3) return false;
    if (!setNumber(key.handle, L"Mode", blocked ? 3 : 1)) return false;
    if (RegFlushKey(key.handle) == ERROR_SUCCESS) return true;
    setNumber(key.handle, L"Mode", previous);
    return false;
}

StartupAccess windowsStartupAccess(const Entry& entry, bool enable) {
    if (sameText(entry.name,L"StartupRelay") || hasIndependentStartup(entry) ||
        (enable && entry.targetMissing)) return StartupAccess::Unavailable;
    if ((entry.source == Source::UserFolder || entry.source == Source::CommonFolder) &&
        !safeShortcutName(entry.name)) return StartupAccess::Unavailable;
    const auto location = approvalLocation(entry.source);
    const auto path = std::wstring(approvedKey)+location.category;
    Key readable(location.hive, path, KEY_QUERY_VALUE | KEY_WOW64_64KEY);
    if (!supportedApproval(readValue(readable.handle, entry.name.c_str()))) return StartupAccess::Unavailable;
    if (!systemStartupSource(entry.source)) return StartupAccess::Direct;
    Key writable(location.hive, path, KEY_QUERY_VALUE | KEY_SET_VALUE | KEY_WOW64_64KEY);
    return writable.handle ? StartupAccess::Direct : StartupAccess::Elevation;
}

static bool rememberNativeChoice(const Entry& entry) {
    const auto records=readRecords();
    if (std::any_of(records.exclusions.begin(),records.exclusions.end(),[&](const Entry& known) {
        return sameEntry(known,entry);
    })) return true;
    Key root(HKEY_CURRENT_USER, settingsKey, KEY_QUERY_VALUE | KEY_SET_VALUE, true);
    const DWORD id=number(root.handle,L"NextId",1);
    if (!id || id==MAXDWORD || !setNumber(root.handle,L"NextId",id+1) ||
        RegFlushKey(root.handle)!=ERROR_SUCCESS) return false;
    Key record(HKEY_CURRENT_USER,itemKey(id),KEY_SET_VALUE,true);
    if (setNumber(record.handle,L"Source",static_cast<DWORD>(entry.source)) &&
        setString(record.handle,L"Name",entry.name) && setNumber(record.handle,L"Mode",2) &&
        RegFlushKey(record.handle)==ERROR_SUCCESS) return true;
    RegDeleteTreeW(HKEY_CURRENT_USER,itemKey(id).c_str());
    return false;
}

bool setWindowsStartup(const Entry& entry, const Managed* saved, bool enable) {
    if (windowsStartupAccess(entry, enable) != StartupAccess::Direct ||
        (saved && !sameEntry(entry, saved->entry))) return false;
    const auto original = discover();
    const auto current = std::find_if(original.begin(),original.end(),[&](const Entry& candidate) {
        return sameEntry(entry,candidate);
    });
    if (!saved && (current == original.end() || current->type != entry.type || current->command != entry.command)) return false;
    if (saved && current != original.end() && !sourceMatchesBackup(*current,*saved)) return false;
    const auto location = approvalLocation(entry.source);
    Key approval(location.hive,std::wstring(approvedKey)+location.category,
        KEY_QUERY_VALUE | KEY_SET_VALUE | KEY_WOW64_64KEY,true);
    if (!approval.handle) return false;
    const auto previous = readValue(approval.handle,entry.name.c_str());
    if (!supportedApproval(previous)) return false;
    BYTE status[12]{};
    const bool family = previous && previous->bytes[0] >= 6;
    status[0] = enable ? (family ? 6 : 2) : (family ? 7 : 3);
    if (!enable) {
        FILETIME now{};
        GetSystemTimeAsFileTime(&now);
        memcpy(status+4,&now,sizeof(now));
    }
    auto rollback = [&] {
        if (previous) RegSetValueExW(approval.handle,entry.name.c_str(),0,previous->type,previous->bytes.data(),
            static_cast<DWORD>(previous->bytes.size()));
        else RegDeleteValueW(approval.handle,entry.name.c_str());
        RegFlushKey(approval.handle);
    };
    if (RegSetValueExW(approval.handle,entry.name.c_str(),0,REG_BINARY,status,sizeof(status)) != ERROR_SUCCESS)
        return false;
    if (RegFlushKey(approval.handle) != ERROR_SUCCESS || (saved && !restore(*saved,true)) ||
        (!saved && enable && !systemStartupSource(entry.source) && !rememberNativeChoice(entry))) {
        rollback();
        return false;
    }
    return true;
}

bool setSystemStartup(Source source, const std::wstring& name, bool enable) {
    if (!systemStartupSource(source) || name.empty()) return false;
    Lock lock;
    if (!lock) return false;
    const auto entries = discover();
    const auto entry = std::find_if(entries.begin(),entries.end(),[&](const Entry& item) {
        return item.source == source && sameText(item.name,name);
    });
    return entry != entries.end() && (entry->enabled == enable || setWindowsStartup(*entry,nullptr,enable));
}

DWORD requestSystemStartupChange(HWND owner, const Entry& entry, bool enable) {
    const auto executable = executablePath();
    if (executable.empty()) return ERROR_FILE_NOT_FOUND;
    std::wstring arguments = L"--system-startup " + std::to_wstring(static_cast<DWORD>(entry.source)) +
        (enable ? L" on \"" : L" off \"");
    size_t slashes = 0;
    for (const auto c : entry.name) {
        if (c == L'\\') { ++slashes; continue; }
        arguments.append(c == L'"' ? slashes*2+1 : slashes,L'\\');
        arguments.push_back(c);
        slashes = 0;
    }
    arguments.append(slashes*2,L'\\');
    arguments.push_back(L'"');
    SHELLEXECUTEINFOW info{sizeof(info)};
    info.fMask = SEE_MASK_NOCLOSEPROCESS | SEE_MASK_NOASYNC | SEE_MASK_FLAG_NO_UI | SEE_MASK_NO_CONSOLE;
    info.hwnd = owner;
    info.lpVerb = L"runas";
    info.lpFile = executable.c_str();
    info.lpParameters = arguments.c_str();
    info.nShow = SW_HIDE;
    if (!ShellExecuteExW(&info)) return GetLastError();
    if (!info.hProcess) return ERROR_INVALID_HANDLE;
    DWORD result = ERROR_GEN_FAILURE;
    const auto wait = WaitForSingleObject(info.hProcess,15000);
    if (wait == WAIT_OBJECT_0) GetExitCodeProcess(info.hProcess,&result);
    else if (wait == WAIT_TIMEOUT) result = ERROR_TIMEOUT;
    CloseHandle(info.hProcess);
    return result;
}

bool canDelayStartup(const Entry& entry) {
    return !entry.command.empty() && !entry.targetMissing &&
        (!folderSource(entry.source) || (safeShortcutName(entry.name) && validShortcut(entry.command))) &&
        windowsStartupAccess(entry,false) != StartupAccess::Unavailable;
}

static const Entry* findOriginal(const std::vector<Entry>& originals, const Entry& entry) {
    const auto found = std::find_if(originals.begin(),originals.end(),[&](const Entry& candidate) {
        return sameEntry(entry,candidate);
    });
    return found == originals.end() ? nullptr : &*found;
}

bool originalConflict(const Managed& item, const std::vector<Entry>& originals) {
    const auto current=findOriginal(originals,item.entry);
    if (!current) return item.retainedOriginal;
    return (!item.retainedOriginal && current->enabled) || !sourceMatchesBackup(*current,item);
}

bool canRetire(const Managed& item, const std::vector<Entry>& originals) {
    if (item.entry.targetMissing) return true;
    const auto current = findOriginal(originals,item.entry);
    if (current) return !sourceMatchesBackup(*current,item);
    return item.retainedOriginal;
}

bool retireStale(const Managed& item) {
    const auto records = managedEntries();
    const auto found = std::find_if(records.begin(),records.end(),[&](const Managed& saved) {
        return saved.id == item.id && sameEntry(saved.entry,item.entry) &&
            saved.entry.type == item.entry.type && saved.entry.command == item.entry.command &&
            saved.blocked == item.blocked && saved.retainedOriginal == item.retainedOriginal;
    });
    if (found == records.end() || !canRetire(*found,discover())) return false;
    // Mode 5 keeps the old backup without restoring it or excluding a new registration.
    Key saved(HKEY_CURRENT_USER,itemKey(item.id),KEY_SET_VALUE);
    const auto shortcut=folderSource(item.entry.source) ? backupPath(item.id) : std::wstring{};
    const bool archiveShortcut=!shortcut.empty() && !missingFile(shortcut);
    if (archiveShortcut) {
        const auto bytes=shortcutBytes(shortcut);
        if (!bytes || RegSetValueExW(saved.handle,L"Shortcut",0,REG_BINARY,bytes->data(),
            static_cast<DWORD>(bytes->size()))!=ERROR_SUCCESS) return false;
    }
    if (!setNumber(saved.handle,L"Mode",5) || RegFlushKey(saved.handle)!=ERROR_SUCCESS) return false;
    if (archiveShortcut) DeleteFileW(shortcut.c_str());
    return true;
}

bool queueReady(const Managed& item, const std::vector<Entry>& originals) {
    if (item.blocked || item.entry.targetMissing || hasIndependentStartup(item.entry)) return false;
    const auto current=findOriginal(originals,item.entry);
    if (!item.retainedOriginal) return item.entry.enabled && !current;
    return !item.entry.enabled && current && !current->enabled && !current->targetMissing &&
        sourceMatchesBackup(*current,item) && windowsStartupAccess(*current,false)!=StartupAccess::Unavailable;
}

static DWORD applyNativeMode(HWND owner, const Entry& entry, bool enable, const Managed* saved = nullptr) {
    const auto access=windowsStartupAccess(entry,enable);
    if (access == StartupAccess::Elevation) return requestSystemStartupChange(owner,entry,enable);
    if (access == StartupAccess::Unavailable) return ERROR_ACCESS_DENIED;
    Lock lock;
    return lock && setWindowsStartup(entry,saved,enable) ? ERROR_SUCCESS : ERROR_ACCESS_DENIED;
}

static DWORD saveRetainedQueue(const Entry& entry) {
    Key root(HKEY_CURRENT_USER,settingsKey,KEY_SET_VALUE | KEY_QUERY_VALUE,true);
    const auto id=number(root.handle,L"NextId",1);
    if (!id || id==MAXDWORD || !setNumber(root.handle,L"NextId",id+1) ||
        RegFlushKey(root.handle)!=ERROR_SUCCESS) return 0;
    const auto existing=managedEntries();
    const auto rank=existing.empty() ? id : std::max(id,existing.back().rank+1);
    if (folderSource(entry.source)) {
        const auto bytes=shortcutBytes(entry.command);
        const auto folder=dataPath();
        if (!bytes || folder.empty() ||
            (!CreateDirectoryW(folder.c_str(),nullptr) && GetLastError()!=ERROR_ALREADY_EXISTS) ||
            !writeShortcut(backupPath(id),*bytes)) return 0;
    }
    Key saved(HKEY_CURRENT_USER,itemKey(id),KEY_SET_VALUE,true);
    if (setString(saved.handle,L"Name",entry.name) &&
        setString(saved.handle,L"Command",entry.command,folderSource(entry.source) ? REG_SZ : entry.type) &&
        setNumber(saved.handle,L"Source",static_cast<DWORD>(entry.source)) &&
        setNumber(saved.handle,L"Rank",rank) && setNumber(saved.handle,L"NativeWasEnabled",entry.enabled) &&
        setNumber(saved.handle,L"Mode",4) && RegFlushKey(saved.handle)==ERROR_SUCCESS) return id;
    RegDeleteTreeW(HKEY_CURRENT_USER,itemKey(id).c_str());
    if (folderSource(entry.source)) DeleteFileW(backupPath(id).c_str());
    return 0;
}

DWORD changeStartupMode(HWND owner, const Entry& entry, const Managed* saved, bool delay, bool enable) {
    if (saved && !saved->retainedOriginal) {
        if (!delay) return applyNativeMode(owner,saved->entry,enable,saved);
        Lock lock;
        if (!lock) return ERROR_BUSY;
        if (saved->entry.enabled) return setBlocked(*saved,false) ? ERROR_SUCCESS : ERROR_ACCESS_DENIED;
        if (!setWindowsStartup(saved->entry,saved,true)) return ERROR_ACCESS_DENIED;
        const auto originals=discover();
        const auto current=findOriginal(originals,entry);
        if (current && takeOver(*current)) return ERROR_SUCCESS;
        if (current) setWindowsStartup(*current,nullptr,false);
        return ERROR_ACCESS_DENIED;
    }

    Entry current;
    DWORD staged = 0;
    {
        Lock lock;
        if (!lock) return ERROR_BUSY;
        const auto originals=discover();
        const auto found=findOriginal(originals,entry);
        if (!found || (saved && !sourceMatchesBackup(*found,*saved)) ||
            (!saved && (found->command!=entry.command || found->type!=entry.type))) return ERROR_FILE_NOT_FOUND;
        current=*found;
        if (delay && !canDelayStartup(current)) return ERROR_ACCESS_DENIED;
        if (delay && !saved) {
            const auto existing=managedEntries();
            if (std::any_of(existing.begin(),existing.end(),[&](const Managed& row){return sameEntry(row.entry,current);}))
                return ERROR_BUSY;
            staged=saveRetainedQueue(current);
            if (!staged) return ERROR_WRITE_FAULT;
        }
    }

    const bool desired = !delay && enable;
    const auto outcome=current.enabled == desired ? ERROR_SUCCESS : applyNativeMode(owner,current,desired);
    if (outcome != ERROR_SUCCESS && !staged) return outcome;
    if ((outcome != ERROR_SUCCESS && staged) || (!delay && saved)) {
        Lock lock;
        if (!lock) return ERROR_BUSY;
        const auto id=staged ? staged : saved->id;
        if (RegDeleteTreeW(HKEY_CURRENT_USER,itemKey(id).c_str())!=ERROR_SUCCESS) return ERROR_WRITE_FAULT;
        if (folderSource(entry.source)) DeleteFileW(backupPath(id).c_str());
    }
    return outcome;
}

bool restoreDelayedApprovals() {
    const auto originals=discover();
    for (const auto& item : managedEntries()) {
        if (!item.retainedOriginal || !item.nativeWasEnabled) continue;
        const auto current=findOriginal(originals,item.entry);
        if (current && !current->enabled && sourceMatchesBackup(*current,item) &&
            applyNativeMode(nullptr,*current,true)!=ERROR_SUCCESS) return false;
    }
    return true;
}

bool removeInvalidStartup(const Entry& entry) {
    if (entry.source != Source::UserRun || !entry.targetMissing || !missingRunTarget(entry)) return false;
    auto records=managedEntries();
    if (std::any_of(records.begin(),records.end(),[&](const Managed& item) { return sameEntry(item.entry,entry); }))
        return false;
    Key run(HKEY_CURRENT_USER,runKey,KEY_QUERY_VALUE | KEY_SET_VALUE | KEY_WOW64_64KEY);
    DWORD type{};
    if (stringValue(run.handle,entry.name.c_str(),&type) != entry.command || type != entry.type) return false;
    Key approval(HKEY_CURRENT_USER,std::wstring(approvedKey)+L"Run",KEY_QUERY_VALUE | KEY_SET_VALUE | KEY_WOW64_64KEY);
    auto previous = readValue(approval.handle,entry.name.c_str());
    Key backup(HKEY_CURRENT_USER,std::wstring(settingsKey)+L"\\Removed",KEY_QUERY_VALUE | KEY_SET_VALUE,true);
    if (!backup.handle) return false;
    const DWORD id=number(backup.handle,L"Next",1);
    if (!id || id==MAXDWORD || !setNumber(backup.handle,L"Next",id+1) || RegFlushKey(backup.handle)!=ERROR_SUCCESS)
        return false;
    Key record(HKEY_CURRENT_USER,std::wstring(settingsKey)+L"\\Removed\\"+std::to_wstring(id),KEY_SET_VALUE,true);
    if (!setString(record.handle,L"Name",entry.name) || !setString(record.handle,L"Command",entry.command,type)) return false;
    if (previous && RegSetValueExW(record.handle,L"Approval",0,previous->type,previous->bytes.data(),
        static_cast<DWORD>(previous->bytes.size())) != ERROR_SUCCESS) return false;
    if (RegFlushKey(record.handle) != ERROR_SUCCESS || !missingRunTarget(entry) ||
        stringValue(run.handle,entry.name.c_str(),&type) != entry.command || type != entry.type)
        return false;
    if (RegDeleteValueW(run.handle,entry.name.c_str()) != ERROR_SUCCESS) return false;
    if (previous) RegDeleteValueW(approval.handle,entry.name.c_str());
    return RegFlushKey(run.handle)==ERROR_SUCCESS;
}

static std::vector<unsigned> versionParts(std::wstring part) {
    if (part.starts_with(L"app-")) part.erase(0,4);
    if (part.starts_with(L"v")) part.erase(0,1);
    std::vector<unsigned> values;
    size_t start=0;
    for (;;) {
        const auto dot=part.find(L'.',start);
        const auto digits=part.substr(start,dot-start);
        if (digits.empty() || digits.size()>9 || digits.find_first_not_of(L"0123456789")!=digits.npos) return {};
        values.push_back(wcstoul(digits.c_str(),nullptr,10));
        if (dot==part.npos) break;
        start=dot+1;
    }
    if (values.size()<2) return {};
    while (!values.empty() && !values.back()) values.pop_back();
    return values;
}

// Compare the executable as launch() does. Never normalize the arguments.
static bool compatibleRunCommand(const Entry& old, const Entry& next) {
    if (old.type!=next.type || next.targetMissing) return false;
    const auto before=parseTarget(old.command), after=parseTarget(next.command);
    if (!before || !after || before->args!=after->args) return false;
    const auto& a=before->path;
    const auto& b=after->path;
    if (b.find(L"\\..\\")!=b.npos || b.find(L"\\.\\")!=b.npos) return false;
    const auto attr=GetFileAttributesW(b.c_str());
    if (attr==INVALID_FILE_ATTRIBUTES || (attr&(FILE_ATTRIBUTE_DIRECTORY|FILE_ATTRIBUTE_REPARSE_POINT)))
        return false;
    if (sameText(a,b)) return true;
    // Otherwise allow only a single, strictly increasing version directory.
    size_t start=3;
    if (!sameText(a.substr(0,start),b.substr(0,start))) return false;
    for (;;) {
        auto i=a.find(L'\\',start), j=b.find(L'\\',start);
        if (i==a.npos || j==b.npos) return false;
        auto x=a.substr(start,i-start), y=b.substr(start,j-start);
        if (!sameText(x,y)) {
            auto previous=versionParts(x), updated=versionParts(y);
            return start!=3 && !previous.empty() && updated>previous && sameText(a.substr(i),b.substr(j));
        }
        start=i+1;
    }
}

static bool refreshCommand(const Entry& entry, Managed& item) {
    const auto location=runLocation(entry.source);
    Key run(location.hive,location.path,KEY_QUERY_VALUE|location.view);
    Key saved(HKEY_CURRENT_USER,itemKey(item.id),KEY_QUERY_VALUE|KEY_SET_VALUE);
    DWORD type{};
    if (!run.handle || !saved.handle || stringValue(run.handle,entry.name.c_str(),&type)!=entry.command ||
        type!=entry.type || stringValue(saved.handle,L"Command",&type)!=item.entry.command ||
        type!=item.entry.type || !setString(saved.handle,L"Command",entry.command,entry.type) ||
        RegFlushKey(saved.handle)!=ERROR_SUCCESS) return false;
    item.entry=entry;
    return true;
}

unsigned scan(ScanScope scope) {
    const bool managedOnly=scope!=ScanScope::All;
    auto records = readRecords();
    bool automatic = preferences().automatic;
    unsigned failures{};
    for (const auto& entry : discover()) {
        if (hasIndependentStartup(entry)) continue;
        auto managed = std::find_if(records.active.begin(), records.active.end(),
            [&](const Managed& item) { return sameEntry(entry, item.entry); });
        if (managed != records.active.end()) {
            if (scope==ScanScope::RefreshRetained && !managed->retainedOriginal) continue;
            const bool identical=sourceMatchesBackup(entry,*managed);
            if (managed->retainedOriginal && identical) continue;
            const bool reconcile=!folderSource(entry.source) &&
                entry.enabled!=managed->retainedOriginal &&
                windowsStartupAccess(entry,false)!=StartupAccess::Unavailable &&
                compatibleRunCommand(managed->entry,entry);
            if (reconcile && !identical && !refreshCommand(entry,*managed)) { ++failures; continue; }
            if (managed->retainedOriginal || (managedOnly && !reconcile)) continue;
            if (!managed->blocked && entry.targetMissing) continue;
            if (entry.enabled && !suppress(entry, *managed)) ++failures;
            continue;
        }
        if (managedOnly || !automatic || !entry.eligible || !entry.enabled) continue;
        auto excludes = [&](const Entry& item) { return sameEntry(entry, item); };
        if (std::any_of(records.exclusions.begin(), records.exclusions.end(), excludes)) continue;
        if (!takeOver(entry)) ++failures;
    }
    return failures;
}

bool restore(const Managed& item, bool rememberExclusion) {
    if (!item.retainedOriginal && !restoreOriginal(item)) return false;
    if (rememberExclusion) {
        Key key(HKEY_CURRENT_USER, itemKey(item.id), KEY_SET_VALUE);
        if (!setNumber(key.handle, L"Mode", 2) || RegFlushKey(key.handle) != ERROR_SUCCESS) return false;
    } else if (RegDeleteTreeW(HKEY_CURRENT_USER, itemKey(item.id).c_str()) != ERROR_SUCCESS) {
        return false;
    }
    if (folderSource(item.entry.source)) DeleteFileW(backupPath(item.id).c_str());
    return true;
}

bool move(const Managed& item, int direction) {
    auto items = queue();
    const auto originals = discover();
    std::erase_if(items, [&](const Managed& candidate) {
        return !queueReady(candidate,originals);
    });
    auto current = std::find_if(items.begin(), items.end(), [&](const Managed& row) { return row.id == item.id; });
    if (current == items.end()) return false;
    if ((direction < 0 && current == items.begin()) || (direction > 0 && current + 1 == items.end())) return true;
    auto other = current + direction;
    Key first(HKEY_CURRENT_USER, itemKey(current->id), KEY_SET_VALUE);
    Key second(HKEY_CURRENT_USER, itemKey(other->id), KEY_SET_VALUE);
    if (!setNumber(first.handle, L"Rank", other->rank)) return false;
    if (setNumber(second.handle, L"Rank", current->rank)) return true;
    setNumber(first.handle, L"Rank", current->rank);
    return false;
}

static bool startWithoutConsole(std::wstring command, const wchar_t* executable = nullptr,
                                const wchar_t* directory = nullptr) {
    STARTUPINFOW startup{sizeof(startup)};
    startup.dwFlags = STARTF_FORCEOFFFEEDBACK;
    PROCESS_INFORMATION process{};
    DWORD previous{};
    const bool controlled=SetThreadErrorMode(SEM_FAILCRITICALERRORS | SEM_NOOPENFILEERRORBOX |
        SEM_NOGPFAULTERRORBOX,&previous) != FALSE;
    const bool started=!command.empty() && CreateProcessW(executable,command.data(),nullptr,nullptr,FALSE,
        CREATE_NO_WINDOW,nullptr,directory,&startup,&process);
    const auto error=command.empty() ? ERROR_INVALID_PARAMETER : GetLastError();
    if (controlled) SetThreadErrorMode(previous,nullptr);
    if (!started) { SetLastError(error); return false; }
    CloseHandle(process.hThread);
    CloseHandle(process.hProcess);
    return true;
}

static bool batchScript(const std::wstring& path) {
    return path.size() > 4 && (sameText(path.substr(path.size()-4),L".cmd") ||
        sameText(path.substr(path.size()-4),L".bat"));
}

static bool startBatchScript(const std::wstring& path, const std::wstring& arguments,
                             const wchar_t* directory = nullptr) {
    wchar_t system[MAX_PATH]{};
    const UINT length = GetSystemDirectoryW(system,ARRAYSIZE(system));
    if (!length) return false;
    if (length >= ARRAYSIZE(system)) { SetLastError(ERROR_INSUFFICIENT_BUFFER); return false; }
    const auto shell = std::wstring(system)+L"\\cmd.exe";
    return startWithoutConsole(L"\""+shell+L"\" /d /s /c \"\""+path+L"\" "+arguments+L"\"",
        shell.c_str(),directory);
}

static std::optional<bool> startConsoleShortcut(const std::wstring& path) {
    IShellLinkW* link{};
    if (FAILED(CoCreateInstance(CLSID_ShellLink,nullptr,CLSCTX_INPROC_SERVER,IID_IShellLinkW,
        reinterpret_cast<void**>(&link)))) return {};
    std::optional<bool> result;
    DWORD error{};
    IPersistFile* file{};
    if (SUCCEEDED(link->QueryInterface(IID_IPersistFile,reinterpret_cast<void**>(&file)))) {
        if (SUCCEEDED(file->Load(path.c_str(),STGM_READ))) {
            IShellLinkDataList* metadata{};
            DWORD flags{};
            if (SUCCEEDED(link->QueryInterface(IID_IShellLinkDataList,reinterpret_cast<void**>(&metadata)))) {
                metadata->GetFlags(&flags);
                metadata->Release();
            }
            wchar_t target[MAX_PATH]{}, directory[MAX_PATH]{};
            std::wstring arguments(32768,L'\0');
            if (!(flags & SLDF_RUNAS_USER) &&
                SUCCEEDED(link->GetPath(target,ARRAYSIZE(target),nullptr,0)) && target[0] &&
                SUCCEEDED(link->GetArguments(arguments.data(),static_cast<int>(arguments.size()))) &&
                SUCCEEDED(link->GetWorkingDirectory(directory,ARRAYSIZE(directory)))) {
                const std::wstring executable(target);
                const auto workingDirectory = directory[0] ? directory : nullptr;
                // SHGFI_EXETYPE can report the batch file's interpreter as a console PE.
                if (batchScript(executable)) {
                    result=startBatchScript(executable,arguments.c_str(),workingDirectory);
                } else {
                    SHFILEINFOW info{};
                    const auto image=SHGetFileInfoW(target,0,&info,sizeof(info),SHGFI_EXETYPE);
                    if (LOWORD(image)==IMAGE_NT_SIGNATURE && HIWORD(image)==0)
                        result=startWithoutConsole(L"\""+executable+L"\" "+arguments.c_str(),target,workingDirectory);
                }
                if (result && !*result) error=GetLastError();
            }
        }
        file->Release();
    }
    link->Release();
    if (result && !*result) SetLastError(error);
    return result;
}

bool alreadyActive(const Entry& entry) {
    // A process path alone is insufficient to distinguish invocations with arguments.
    if (folderSource(entry.source) || entry.type!=REG_SZ) return false;
    auto target=entry.command;
    const auto first=target.find_first_not_of(L" \t");
    if (first==std::wstring::npos) return false;
    target=target.substr(first,target.find_last_not_of(L" \t")-first+1);
    if (target.front()==L'"' && target.back()==L'"' && target.size()>2)
        target=target.substr(1,target.size()-2);
    if (target.size()<7 || target[1]!=L':' || target[2]!=L'\\' ||
        target.find(L'"')!=std::wstring::npos || !sameText(target.substr(target.size()-4),L".exe")) return false;
    const auto name=target.substr(target.find_last_of(L'\\')+1);
    DWORD session{};
    if (!ProcessIdToSessionId(GetCurrentProcessId(),&session)) return false;
    HANDLE snapshot=CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS,0);
    if (snapshot==INVALID_HANDLE_VALUE) return false;
    PROCESSENTRY32W process{sizeof(process)};
    bool found=false;
    if (Process32FirstW(snapshot,&process)) do {
        DWORD processSession{};
        if (!sameText(name,process.szExeFile) || !ProcessIdToSessionId(process.th32ProcessID,&processSession) ||
            processSession!=session) continue;
        HANDLE handle=OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION,FALSE,process.th32ProcessID);
        if (!handle) continue;
        wchar_t path[32768]{};
        DWORD length=ARRAYSIZE(path);
        found=QueryFullProcessImageNameW(handle,0,path,&length) && sameText(target,path);
        CloseHandle(handle);
    } while (!found && Process32NextW(snapshot,&process));
    CloseHandle(snapshot);
    return found;
}

bool launch(const Managed& item) {
    if (folderSource(item.entry.source)) {
        auto file = backupPath(item.id);
        if (!validShortcut(file)) { SetLastError(ERROR_FILE_NOT_FOUND); return false; }
        if (const auto console = startConsoleShortcut(file); console.has_value()) return *console;
        SHELLEXECUTEINFOW info{sizeof(info)};
        info.fMask = SEE_MASK_FLAG_NO_UI | SEE_MASK_NOASYNC | SEE_MASK_NO_CONSOLE;
        info.lpFile = file.c_str();
        info.nShow = SW_SHOWDEFAULT;
        return ShellExecuteExW(&info) != FALSE;
    }
    auto command = item.entry.command;
    if (item.entry.type == REG_EXPAND_SZ) {
        DWORD size = ExpandEnvironmentStringsW(command.c_str(), nullptr, 0);
        if (!size || size > 32767) { SetLastError(size ? ERROR_FILENAME_EXCED_RANGE : GetLastError()); return false; }
        std::wstring expanded(size, L'\0');
        DWORD written = ExpandEnvironmentStringsW(command.c_str(), expanded.data(), size);
        if (!written || written > size) { SetLastError(written ? ERROR_INSUFFICIENT_BUFFER : GetLastError()); return false; }
        expanded.resize(written - 1);
        command = std::move(expanded);
    }
    const auto begin = command.find_first_not_of(L" \t");
    if (begin != std::wstring::npos) {
        const bool quoted = command[begin] == L'"';
        const auto start = begin + (quoted ? 1 : 0);
        const auto end = command.find_first_of(quoted ? L"\"" : L" \t",start);
        if (!quoted || end != std::wstring::npos) {
            const auto target = command.substr(start,end-start);
            if (batchScript(target)) {
                const auto argumentStart = end == std::wstring::npos ? end : end+(quoted ? 1 : 0);
                return startBatchScript(target,argumentStart == std::wstring::npos ? L"" : command.substr(argumentStart));
            }
        }
    }
    if (const auto target=parseTarget(command)) {
        auto line=L"\""+target->path+L"\"";
        if (!target->args.empty()) line+=L" "+target->args;
        return startWithoutConsole(std::move(line),target->path.c_str());
    }
    return startWithoutConsole(std::move(command));
}

bool removeLocalState() {
    auto status = RegDeleteTreeW(HKEY_CURRENT_USER, settingsKey);
    if (status != ERROR_SUCCESS && status != ERROR_FILE_NOT_FOUND) return false;
    auto folder = dataPath();
    if (!folder.empty()) RemoveDirectoryW(folder.c_str());
    return true;
}

}
