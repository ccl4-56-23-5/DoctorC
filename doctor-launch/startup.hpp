#pragma once

#define NOMINMAX
#include <windows.h>
#include <string>
#include <vector>

namespace relay {

inline constexpr wchar_t title[] = L"LaunchDoctorC";
#ifdef STARTRELAY_TEST
inline constexpr wchar_t settingsKey[] = L"Software\\StartupRelayFixture";
#else
inline constexpr wchar_t settingsKey[] = L"Software\\StartupRelay";
#endif

enum class Source : DWORD { UserRun, UserFolder, MachineRun, MachineRun32, CommonFolder };
enum class StartupAccess { Unavailable, Direct, Elevation };

struct Entry {
    Source source{};
    std::wstring name;
    std::wstring command;
    DWORD type{};
    bool enabled{true};
    bool eligible{true};
    bool targetMissing{};
};

struct Managed {
    Entry entry;
    DWORD id{};
    DWORD rank{};
    bool blocked{};
    bool retainedOriginal{};
    bool nativeWasEnabled{};
};

struct Preferences {
    DWORD delay{30};
    DWORD gap{3};
    bool automatic{false};
};

class Lock {
public:
    Lock();
    ~Lock();
    explicit operator bool() const { return acquired; }
    Lock(const Lock&) = delete;
    Lock& operator=(const Lock&) = delete;
private:
    HANDLE handle{};
    bool acquired{};
};

std::wstring userSid();
std::wstring executablePath();
std::wstring sourceName(Source source);
std::wstring readSummary();
bool writeSummary(const std::wstring& summary);
std::wstring readCheckpoint();
bool writeCheckpoint(const std::wstring& checkpoint);
std::wstring readQueueSummary();
Preferences preferences();
bool savePreferences(const Preferences& value);
std::vector<Entry> discover();
std::vector<Managed> managedEntries();
std::vector<Managed> queue();
enum class ScanScope { All, RefreshManaged, RefreshRetained };
unsigned scan(ScanScope scope = ScanScope::All);
bool sameEntry(const Entry& first, const Entry& second);
bool takeOver(const Entry& item);
bool blockStartup(const Entry& item);
bool setBlocked(const Managed& item, bool blocked);
bool canBlockStartup(const Entry& item);
StartupAccess windowsStartupAccess(const Entry& item, bool enabled);
bool setWindowsStartup(const Entry& item, const Managed* saved, bool enabled);
DWORD requestSystemStartupChange(HWND owner, const Entry& item, bool enabled);
bool setSystemStartup(Source source, const std::wstring& name, bool enabled);
bool canDelayStartup(const Entry& entry);
bool originalConflict(const Managed& item, const std::vector<Entry>& originals);
bool queueReady(const Managed& item, const std::vector<Entry>& originals);
DWORD changeStartupMode(HWND owner, const Entry& entry, const Managed* saved, bool delay, bool enable);
bool restoreDelayedApprovals();
bool removeInvalidStartup(const Entry& item);
bool canRetire(const Managed& item, const std::vector<Entry>& originals);
bool retireStale(const Managed& item);
bool restore(const Managed& item, bool rememberExclusion);
bool move(const Managed& item, int direction);
bool launch(const Managed& item);
bool alreadyActive(const Entry& entry);
std::wstring savedShortcutPath(DWORD id);
HICON loadEntryIcon(const Entry& entry, const Managed* managed);
bool removeLocalState();
bool ensureTask(DWORD delay);
bool hasIndependentStartup(const Entry& entry);
bool removeTask();
int runQueue(DWORD previousExit = 0);
int runScheduledQueue();
int openSettings(HINSTANCE instance, int show, bool test = false);

}
