#include "startup.hpp"

#include <taskschd.h>
#include <objbase.h>
#include <oleauto.h>
#include <shellapi.h>
#include <sddl.h>
#include <algorithm>

namespace relay {
namespace {

template<class T> class Com {
public:
    T* value{};
    ~Com() { if (value) value->Release(); }
    T** out() { return &value; }
    T* operator->() const { return value; }
};

class BString {
public:
    BSTR value{};
    BString() = default;
    explicit BString(const std::wstring& text) : value(SysAllocString(text.c_str())) {}
    ~BString() { SysFreeString(value); }
    BString(const BString&) = delete;
    BString& operator=(const BString&) = delete;
    std::wstring text() const { return value ? value : L""; }
};

std::wstring taskName(const std::wstring& sid) {
#ifdef STARTRELAY_TEST
    return L"StartupRelayFixture-" + sid;
#else
    return L"StartupRelay-" + sid;
#endif
}

std::wstring xmlText(const std::wstring& text) {
    std::wstring result;
    for (wchar_t character : text) {
        switch (character) {
        case L'&': result += L"&amp;"; break;
        case L'<': result += L"&lt;"; break;
        case L'>': result += L"&gt;"; break;
        default: result += character;
        }
    }
    return result;
}

bool connect(Com<ITaskFolder>& root) {
    constexpr CLSID schedulerClass{0x0f87369f, 0xa4e5, 0x4cfc, {0xbd, 0x3e, 0x73, 0xe6, 0x15, 0x45, 0x72, 0xdd}};
    constexpr IID taskServiceInterface{0x2faba4c7, 0x4da9, 0x4013, {0x96, 0x97, 0x20, 0xcc, 0x3f, 0xd4, 0x0f, 0x85}};
    Com<ITaskService> service;
    if (FAILED(CoCreateInstance(schedulerClass, nullptr, CLSCTX_INPROC_SERVER, taskServiceInterface,
        reinterpret_cast<void**>(service.out())))) return false;
    VARIANT empty{};
    if (FAILED(service->Connect(empty, empty, empty, empty))) return false;
    BString name(L"\\");
    return SUCCEEDED(service->GetFolder(name.value, root.out()));
}

bool matches(IRegisteredTask* task, const std::wstring& path, const std::wstring& sid, DWORD delay) {
    VARIANT_BOOL enabled{};
    BString xml;
    if (FAILED(task->get_Enabled(&enabled)) || enabled != VARIANT_TRUE ||
        FAILED(task->get_Xml(&xml.value))) return false;
    auto definition = xml.text();
    auto has = [&](const std::wstring& part) { return definition.find(part) != std::wstring::npos; };
    auto duration = L"<Delay>PT" + std::to_wstring(delay) + L"S</Delay>";
    std::wstring normalized = L"<Delay>PT";
    if (delay / 60) normalized += std::to_wstring(delay / 60) + L"M";
    if (delay % 60 || !delay) normalized += std::to_wstring(delay % 60) + L"S";
    normalized += L"</Delay>";
    return has(L"<LogonTrigger>") && has(L"<UserId>" + sid + L"</UserId>") &&
        has(L"<Command>" + xmlText(path) + L"</Command>") && has(L"<Arguments>--run</Arguments>") &&
        (has(duration) || has(normalized) || (!delay && !has(L"<Delay>")));
}

bool alreadyRunning(HANDLE& mutex) {
    std::wstring name = L"Global\\" + taskName(userSid()) + L"-runner";
    mutex = CreateMutexW(nullptr, FALSE, name.c_str());
    if (!mutex) return true;
    DWORD result = WaitForSingleObject(mutex, 0);
    return result != WAIT_OBJECT_0 && result != WAIT_ABANDONED;
}

}

bool hasIndependentStartup(const Entry& entry) {
    if (entry.source != Source::UserRun || entry.targetMissing || entry.type != REG_SZ ||
        _wcsicmp(entry.name.c_str(), L"LiteLaunch-AutoStart") != 0) return false;
    int count{};
    auto args = CommandLineToArgvW(entry.command.c_str(), &count);
    if (!args) return false;
    std::wstring executable;
    if (count == 2 && wcscmp(args[1], L"--hidden") == 0) executable = args[0];
    LocalFree(args);
    if (executable.empty()) return false;
    const auto separator = executable.find_last_of(L'\\');
    if (separator == std::wstring::npos ||
        _wcsicmp(executable.c_str() + separator + 1, L"LiteLaunch.exe") != 0) return false;

    auto sid = userSid();
    Com<ITaskFolder> root;
    if (sid.empty() || !connect(root)) return false;
#ifdef STARTRELAY_TEST
    BString name(L"StartupRelayFixture-LiteLaunch-" + sid);
#else
    BString name(L"LiteLaunch-AutoStart-" + sid);
#endif
    Com<IRegisteredTask> task;
    VARIANT_BOOL enabled{};
    BString xml;
    if (FAILED(root->GetTask(name.value, task.out())) ||
        FAILED(task->get_Enabled(&enabled)) || enabled != VARIANT_TRUE ||
        FAILED(task->get_Xml(&xml.value))) return false;

    const auto definition = xml.text();
    if (definition.find(L"<Author>LiteLaunch</Author>") == std::wstring::npos ||
        definition.find(L"<UserId>" + sid + L"</UserId>") == std::wstring::npos ||
        definition.find(L"<Arguments>--hidden</Arguments>") == std::wstring::npos) return false;
    const auto triggerStart = definition.find(L"<LogonTrigger>");
    const auto triggerEnd = definition.find(L"</LogonTrigger>", triggerStart);
    if (triggerStart == std::wstring::npos || triggerEnd == std::wstring::npos) return false;
    const auto trigger = definition.substr(triggerStart, triggerEnd - triggerStart);
    if (trigger.find(L"<Enabled>false</Enabled>") != std::wstring::npos) return false;
    const auto userStart = trigger.find(L"<UserId>");
    const auto userEnd = trigger.find(L"</UserId>", userStart);
    if (userStart == std::wstring::npos || userEnd == std::wstring::npos) return false;
    const auto triggerUser = trigger.substr(userStart + 8, userEnd - userStart - 8);
    if (triggerUser != sid) {
        DWORD sidSize{}, domainSize{};
        SID_NAME_USE type{};
        LookupAccountNameW(nullptr, triggerUser.c_str(), nullptr, &sidSize, nullptr, &domainSize, &type);
        if (!sidSize || !domainSize) return false;
        std::vector<BYTE> accountSid(sidSize);
        std::wstring domain(domainSize, L'\0');
        if (!LookupAccountNameW(nullptr, triggerUser.c_str(), accountSid.data(), &sidSize,
            domain.data(), &domainSize, &type)) return false;
        LPWSTR accountSidText{};
        if (!ConvertSidToStringSidW(accountSid.data(), &accountSidText)) return false;
        const bool sameUser = sid == accountSidText;
        LocalFree(accountSidText);
        if (!sameUser) return false;
    }
    const auto pathStart = definition.find(L"<Command>");
    const auto pathEnd = definition.find(L"</Command>", pathStart);
    if (pathStart == std::wstring::npos || pathEnd == std::wstring::npos) return false;
    return _wcsicmp(definition.substr(pathStart + 9, pathEnd - pathStart - 9).c_str(),
        xmlText(executable).c_str()) == 0;
}

bool ensureTask(DWORD delay) {
    auto sid = userSid();
    auto path = executablePath();
    if (sid.empty() || path.empty()) return false;
    Com<ITaskFolder> root;
    if (!connect(root)) return false;
    BString name(taskName(sid));
    Com<IRegisteredTask> existing;
    if (SUCCEEDED(root->GetTask(name.value, existing.out())) && matches(existing.value, path, sid, delay))
        return true;

    auto working = path.substr(0, path.find_last_of(L'\\'));
    std::wstring delayXml = delay ? L"<Delay>PT" + std::to_wstring(delay) + L"S</Delay>" : L"";
    BString xml(L"<?xml version=\"1.0\" encoding=\"UTF-16\"?>"
        L"<Task version=\"1.2\" xmlns=\"http://schemas.microsoft.com/windows/2004/02/mit/task\">"
        L"<RegistrationInfo><Description>LaunchDoctorC：登录后按延迟队列启动应用。</Description></RegistrationInfo>"
        L"<Triggers><LogonTrigger><Enabled>true</Enabled><UserId>" + sid + L"</UserId>" +
        delayXml + L"</LogonTrigger></Triggers>"
        L"<Principals><Principal id=\"CurrentUser\"><UserId>" + sid +
        L"</UserId><LogonType>InteractiveToken</LogonType><RunLevel>LeastPrivilege</RunLevel></Principal></Principals>"
        L"<Settings><MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>"
        L"<DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>"
        L"<StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>"
        L"<AllowStartOnDemand>true</AllowStartOnDemand><Enabled>true</Enabled>"
        L"<ExecutionTimeLimit>PT0S</ExecutionTimeLimit></Settings>"
        L"<Actions Context=\"CurrentUser\"><Exec><Command>" + xmlText(path) + L"</Command>"
        L"<Arguments>--run</Arguments><WorkingDirectory>" + xmlText(working) +
        L"</WorkingDirectory></Exec></Actions></Task>");
    BString identity(sid);
    VARIANT user{}, empty{};
    user.vt = VT_BSTR;
    user.bstrVal = identity.value;
    Com<IRegisteredTask> task;
    return xml.value && identity.value && SUCCEEDED(root->RegisterTask(name.value, xml.value,
        TASK_CREATE_OR_UPDATE, user, empty, TASK_LOGON_INTERACTIVE_TOKEN, empty, task.out()));
}

bool removeTask() {
    auto sid = userSid();
    if (sid.empty()) return false;
    Com<ITaskFolder> root;
    if (!connect(root)) return false;
    BString name(taskName(sid));
    auto status = root->DeleteTask(name.value, 0);
    return SUCCEEDED(status) || status == HRESULT_FROM_WIN32(ERROR_FILE_NOT_FOUND);
}

int runQueue() {
    HANDLE runner{};
    if (alreadyRunning(runner)) {
        if (runner) CloseHandle(runner);
        return 0;
    }
    unsigned started{}, failed{}, scanFailures{};
    DWORD gap{};
    std::vector<Managed> items;
    std::vector<DWORD> skip;
    {
        Lock lock;
        if (!lock) {
            CloseHandle(runner);
            return 2;
        }
        gap = preferences().gap;
        items = scan(true, &skip, &scanFailures);
    }
    std::wstring failedNames;
    bool attempted = false;
    for (const auto& item : items) {
        if (std::find(skip.begin(), skip.end(), item.id) != skip.end()) continue;
        if (attempted && gap) Sleep(gap * 1000);
        Lock lock;
        if (!lock) {
            ++failed;
            if (failedNames.empty()) failedNames = item.entry.name;
            continue;
        }
        const auto current = queue();
        if (std::none_of(current.begin(), current.end(), [&](const Managed& row) { return row.id == item.id; }))
            continue;
        if (launch(item)) ++started;
        else {
            ++failed;
            if (failedNames.empty()) failedNames = item.entry.name;
        }
        attempted = true;
    }
    {
        Lock lock;
        if (lock) {
            if (started) scan(false, nullptr, &scanFailures);
            SYSTEMTIME now{};
            GetLocalTime(&now);
            wchar_t date[32]{};
            swprintf(date, ARRAYSIZE(date), L"%04u-%02u-%02u %02u:%02u",
                now.wYear, now.wMonth, now.wDay, now.wHour, now.wMinute);
            auto summary = std::wstring(date) + L" 已发起 " + std::to_wstring(started) +
                L" 项 · 略过 " + std::to_wstring(skip.size()) + L" 项 · 启动失败 " + std::to_wstring(failed) +
                L" 项 · 接管失败 " + std::to_wstring(scanFailures) + L" 项";
            if (!failedNames.empty()) summary += L" · 首个启动失败项 " + failedNames.substr(0, 120);
            writeSummary(summary);
        }
    }
    ReleaseMutex(runner);
    CloseHandle(runner);
    return failed || scanFailures ? 1 : 0;
}

}
