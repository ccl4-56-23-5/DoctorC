#include "startup.hpp"
#include <shellapi.h>

namespace {
using namespace relay;
int unregister() {
    {
        Lock lock;
        if (!lock) return 2;
        if (scan(ScanScope::RefreshRetained)) return 6;
    }
    if (!restoreDelayedApprovals()) return 6;
    Lock lock;
    if (!lock) return 2;
    for (const auto& item : managedEntries())
        if (!restore(item, false)) return 3;
    if (!removeTask()) return 4;
    return removeLocalState() ? 0 : 5;
}

#ifdef STARTRELAY_TEST
int testCommand(int count, wchar_t** args) {
    if (count == 4 && std::wstring(args[1]) == L"--test-mode") {
        const std::wstring wanted=args[2];
        if (wanted!=L"native" && wanted!=L"disabled" && wanted!=L"delay") return 27;
        for (const auto& item : managedEntries())
            if (item.entry.name==args[3]) return changeStartupMode(nullptr,item.entry,&item,wanted==L"delay",wanted==L"native") ? 28 : 0;
        for (const auto& entry : discover())
            if (entry.name==args[3]) return changeStartupMode(nullptr,entry,nullptr,wanted==L"delay",wanted==L"native") ? 28 : 0;
        return 27;
    }
    Lock lock;
    if (!lock) return 10;
    std::wstring command = args[1];
    if (command == L"--test-config" && count == 5) {
        Preferences prefs{wcstoul(args[2], nullptr, 10), wcstoul(args[3], nullptr, 10), args[4][0] == L'1'};
        return ensureTask(prefs.delay) && savePreferences(prefs) ? 0 : 11;
    }
    if (command == L"--test-scan") {
        return scan() ? 12 : 0;
    }
    if (command == L"--test-reset-run") return writeCheckpoint(L"") ? 0 : 25;
    if (command == L"--test-observe-run") return writeSummary(readQueueSummary()) ? 0 : 26;
    if (count != 3) return 13;
    if (command == L"--test-icon") {
        auto check = [](const Entry& entry, const Managed* managed) {
            auto icon = loadEntryIcon(entry, managed);
            if (!icon) return 19;
            DestroyIcon(icon);
            return 0;
        };
        for (const auto& item : queue())
            if (item.entry.name == args[2]) return check(item.entry, &item);
        for (const auto& entry : discover())
            if (entry.name == args[2]) return check(entry, nullptr);
        return 18;
    }
    if (command == L"--test-windows-off" || command == L"--test-windows-on") {
        const bool enable=command==L"--test-windows-on";
        for (const auto& item : managedEntries())
            if (item.entry.name == args[2]) return setWindowsStartup(item.entry,&item,enable) ? 0 : 23;
        for (const auto& entry : discover())
            if (entry.name == args[2]) return setWindowsStartup(entry,nullptr,enable) ? 0 : 23;
    }
    if (command == L"--test-clean") {
        for (const auto& entry : discover())
            if (entry.name == args[2]) return removeInvalidStartup(entry) ? 0 : 24;
    }
    if (command == L"--test-take" || command == L"--test-block") {
        for (const auto& entry : discover())
            if (entry.name == args[2]) return
                (command == L"--test-take" ? takeOver(entry) : blockStartup(entry)) ? 0 : 14;
    }
    for (const auto& item : managedEntries()) {
        if (item.entry.name != args[2]) continue;
        if (command == L"--test-retire") return retireStale(item) ? 0 : 29;
        if (command == L"--test-restore") return restore(item, true) ? 0 : 15;
        if (command == L"--test-up") return move(item, -1) ? 0 : 16;
        if (command == L"--test-park") return setBlocked(item, true) ? 0 : 21;
        if (command == L"--test-resume") return setBlocked(item, false) ? 0 : 22;
    }
    return 17;
}
#endif

}

int WINAPI wWinMain(HINSTANCE instance, HINSTANCE, PWSTR, int show) {
    if (FAILED(CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED | COINIT_DISABLE_OLE1DDE))) return 1;
    int count{};
    LPWSTR* args = CommandLineToArgvW(GetCommandLineW(), &count);
    int result = 1;
    if (args && count == 1) {
        result = openSettings(instance, show);
    } else if (args && count > 1) {
        std::wstring command = args[1];
        if (command == L"--run" && count == 2) result = runScheduledQueue();
        else if (command == L"--worker" && count == 2) result = runQueue();
        else if (command == L"--worker" && count == 3) {
            wchar_t* end{};
            const auto code=wcstoul(args[2],&end,10);
            if (*args[2] && !*end) result=runQueue(code);
        }
        else if (command == L"--system-startup" && count == 5) {
            const std::wstring action=args[3];
            if (args[2][0] >= L'2' && args[2][0] <= L'4' && !args[2][1] &&
                (action == L"on" || action == L"off")) {
                const auto source=static_cast<Source>(args[2][0]-L'0');
                result=setSystemStartup(source,args[4],action == L"on") ? 0 : ERROR_ACCESS_DENIED;
            }
        } else if (command == L"--register" && count == 2) {
            Lock lock;
            if (lock) {
                auto prefs = preferences();
                result = ensureTask(prefs.delay) && savePreferences(prefs) ? 0 : 1;
                if (!result) {
                    scan(ScanScope::RefreshManaged);
                    for (const auto& item : managedEntries())
                        if (item.blocked) setWindowsStartup(item.entry,&item,false);
                }
            }
        } else if (command == L"--unregister" && count == 2) result = unregister();
#ifdef STARTRELAY_TEST
        else if (command == L"--test-resize" && count == 2) result = openSettings(instance, SW_HIDE, true);
        else result = testCommand(count, args);
#endif
    }
    if (args) LocalFree(args);
    CoUninitialize();
    return result;
}
