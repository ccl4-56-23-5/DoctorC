#include "startup.hpp"

#include <taskschd.h>
#include <objbase.h>
#include <oleauto.h>
#include <shellapi.h>
#include <sddl.h>
#include <ntsecapi.h>
#include <algorithm>
#include <limits>
#include <string_view>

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
        has(L"<RestartOnFailure>") && has(L"<Interval>PT1M</Interval>") && has(L"<Count>1</Count>") &&
        (has(duration) || has(normalized) || (!delay && !has(L"<Delay>")));
}

std::wstring runnerName() {
    return L"Global\\" + taskName(userSid()) + L"-runner";
}

struct Runner {
    HANDLE handle{CreateMutexW(nullptr,FALSE,runnerName().c_str())};
    DWORD state{handle ? WaitForSingleObject(handle,0) : WAIT_FAILED};
    bool owns() const { return state==WAIT_OBJECT_0 || state==WAIT_ABANDONED; }
    ~Runner() {
        if (owns()) ReleaseMutex(handle);
        if (handle) CloseHandle(handle);
    }
};

std::wstring logonIdentity() {
    HANDLE token{};
    if (!OpenProcessToken(GetCurrentProcess(),TOKEN_QUERY,&token)) return {};
    TOKEN_STATISTICS statistics{};
    DWORD size{};
    const bool got=GetTokenInformation(token,TokenStatistics,&statistics,sizeof(statistics),&size);
    CloseHandle(token);
    if (!got) return {};
    PSECURITY_LOGON_SESSION_DATA data{};
    const auto id=statistics.AuthenticationId;
    if (LsaGetLogonSessionData(&statistics.AuthenticationId,&data) != 0 || !data) return {};
    const auto time=data->LogonTime.QuadPart;
    LsaFreeReturnBuffer(data);
    if (!time) return {};
    return std::to_wstring(id.HighPart)+L":"+std::to_wstring(id.LowPart)+L":"+std::to_wstring(time);
}

struct Progress {
    std::wstring session;
    std::wstring timestamp;
    std::wstring current;
    std::wstring firstFailure;
    std::vector<DWORD> plan;
    size_t next{};
    DWORD process{};
    unsigned long long creation{};
    unsigned long long lastAttempt{};
    unsigned started{}, skipped{}, failed{}, unknown{}, scanFailed{};
    unsigned restarts{};
    DWORD recoveryCode{};
    bool planned{}, pending{}, complete{};
};

bool loadProgress(Progress& progress) {
    const auto data=readCheckpoint();
    std::wstring_view remaining(data);
    auto field=[&] {
        auto end=remaining.find(L'\t');
        auto value=remaining.substr(0,end);
        remaining.remove_prefix(end==std::wstring_view::npos ? remaining.size() : end+1);
        return value;
    };
    auto number=[&]<class T>(T& value) {
        unsigned long long parsed{};
        auto digits=field();
        if (digits.empty()) return false;
        for (wchar_t digit : digits) {
            if (digit<L'0' || digit>L'9') return false;
            const auto d=static_cast<unsigned>(digit-L'0');
            if (parsed>(std::numeric_limits<unsigned long long>::max()-d)/10) return false;
            parsed=parsed*10+d;
        }
        if (parsed>std::numeric_limits<T>::max()) return false;
        value=static_cast<T>(parsed);
        return true;
    };
    if (field()!=L"1") return false;
    progress.session=field();
    progress.timestamp=field();
    progress.current=field();
    progress.firstFailure=field();
    size_t count{};
    if (progress.session.empty() || progress.timestamp.empty() ||
        !number(progress.planned) || !number(progress.pending) || !number(progress.complete) ||
        !number(progress.next) || !number(progress.process) || !number(progress.creation) || !number(progress.lastAttempt) ||
        !number(progress.started) || !number(progress.skipped) || !number(progress.failed) ||
        !number(progress.unknown) || !number(progress.scanFailed) || !number(progress.restarts) ||
        !number(progress.recoveryCode) || !number(count) ||
        count>2048 || progress.next>count || (progress.pending && progress.next==count)) return false;
    progress.plan.resize(count);
    for (auto& id : progress.plan) if (!number(id) || !id) return false;
    return remaining.empty();
}

bool saveProgress(const Progress& progress) {
    if (progress.plan.size()>2048) return false;
    std::wstring saved=L"1\t"+progress.session+L"\t"+progress.timestamp;
    auto label=[&](std::wstring value) {
        for (auto& c : value) if (c<L' ') c=L' ';
        saved+=L'\t';
        saved+=value;
    };
    auto number=[&](auto value) { saved+=L'\t'; saved+=std::to_wstring(value); };
    label(progress.current);
    label(progress.firstFailure);
    number(progress.planned); number(progress.pending); number(progress.complete);
    number(progress.next); number(progress.process); number(progress.creation); number(progress.lastAttempt);
    number(progress.started); number(progress.skipped); number(progress.failed);
    number(progress.unknown); number(progress.scanFailed); number(progress.restarts);
    number(progress.recoveryCode); number(progress.plan.size());
    for (auto id : progress.plan) number(id);
    return writeCheckpoint(saved);
}

std::wstring summary(const Progress& progress, const wchar_t* status) {
    auto result=progress.timestamp+L" · "+status+L" · 已发起 "+std::to_wstring(progress.started)+
        L" 项 · 略过 "+std::to_wstring(progress.skipped)+L" 项 · 启动失败 "+
        std::to_wstring(progress.failed)+L" 项 · 接管失败 "+std::to_wstring(progress.scanFailed)+L" 项";
    if (progress.unknown || progress.pending)
        result+=L" · 未确认 "+std::to_wstring(progress.unknown+(progress.pending ? 1 : 0))+L" 项";
    if (progress.restarts) {
        result+=L" · 续跑 "+std::to_wstring(progress.restarts)+L" 次";
        if (progress.recoveryCode) {
            wchar_t code[32]{};
            swprintf(code,ARRAYSIZE(code),L" (0x%08lX)",static_cast<unsigned long>(progress.recoveryCode));
            result+=code;
        }
    }
    if (!progress.current.empty()) result+=(progress.pending ? L" · 尝试中 " : L" · 最近处理 ")+progress.current;
    if (!progress.firstFailure.empty()) result+=L" · 首个启动失败项 "+progress.firstFailure;
    return result;
}

std::wstring nowLabel() {
    SYSTEMTIME now{};
    GetLocalTime(&now);
    wchar_t date[32]{};
    swprintf(date,ARRAYSIZE(date),L"%04u-%02u-%02u %02u:%02u:%02u",
        now.wYear,now.wMonth,now.wDay,now.wHour,now.wMinute,now.wSecond);
    return date;
}

bool independentlyRegistered(const Entry& entry, const std::vector<Entry>& entries) {
    return std::any_of(entries.begin(),entries.end(),[&](const Entry& current){return sameEntry(entry,current);});
}

unsigned long long creationTime(HANDLE process) {
    FILETIME created{}, exited{}, kernel{}, user{};
    if (!GetProcessTimes(process,&created,&exited,&kernel,&user)) return 0;
    return (static_cast<unsigned long long>(created.dwHighDateTime)<<32) | created.dwLowDateTime;
}

bool processAlive(const Progress& progress) {
    if (!progress.process || !progress.creation) return false;
    HANDLE process=OpenProcess(SYNCHRONIZE | PROCESS_QUERY_LIMITED_INFORMATION,FALSE,progress.process);
    if (!process) return false;
    const bool alive=WaitForSingleObject(process,0)==WAIT_TIMEOUT && creationTime(process)==progress.creation;
    CloseHandle(process);
    return alive;
}

std::wstring lastSchedulerFailure() {
    auto sid=userSid();
    Com<ITaskFolder> root;
    if (sid.empty() || !connect(root)) return {};
    BString name(taskName(sid));
    Com<IRegisteredTask> task;
    LONG result{};
    if (FAILED(root->GetTask(name.value,task.out())) ||
        FAILED(task->get_LastTaskResult(&result)) || result==0 || result==SCHED_S_TASK_RUNNING) return {};
    wchar_t code[48]{};
    swprintf(code,ARRAYSIZE(code),L" · 任务结果 0x%08lX",static_cast<unsigned long>(result));
    return code;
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
        L"<ExecutionTimeLimit>PT0S</ExecutionTimeLimit>"
        L"<RestartOnFailure><Interval>PT1M</Interval><Count>1</Count></RestartOnFailure></Settings>"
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

std::wstring readQueueSummary() {
    Progress progress;
    if (!loadProgress(progress)) {
        auto legacy=readSummary();
        return legacy.empty() ? legacy : L"旧版完成记录 · "+legacy;
    }
    if (progress.complete) return summary(progress,L"队列结束");
    if (processAlive(progress)) return summary(progress,L"正在执行");
    return summary(progress,L"上次队列未完成")+lastSchedulerFailure();
}

int runScheduledQueue() {
    const auto path=executablePath();
    if (path.empty()) return 2;
    DWORD result{};
    for (int attempt=0; attempt<2; ++attempt) {
        std::wstring command=L"\""+path+L"\" --worker";
        if (attempt) command+=L" "+std::to_wstring(result);
        STARTUPINFOW startup{sizeof(startup)};
        startup.dwFlags=STARTF_USESHOWWINDOW;
        startup.wShowWindow=SW_HIDE;
        PROCESS_INFORMATION child{};
        result=2;
        if (CreateProcessW(path.c_str(),command.data(),nullptr,nullptr,FALSE,CREATE_NO_WINDOW,
            nullptr,nullptr,&startup,&child)) {
            CloseHandle(child.hThread);
            if (WaitForSingleObject(child.hProcess,INFINITE)==WAIT_OBJECT_0)
                GetExitCodeProcess(child.hProcess,&result);
            CloseHandle(child.hProcess);
            if (!result) return 0;
        }
        if (!attempt) Sleep(3000);
    }
    return static_cast<int>(result);
}

int runQueue(DWORD previousExit) {
    Runner runner;
    if (!runner.owns()) return runner.state==WAIT_TIMEOUT ? 0 : 2;
    const auto session=logonIdentity();
    if (session.empty()) return 2;
    Progress progress;
    DWORD gap{};
    {
        Lock lock;
        if (!lock) return 2;
        if (!loadProgress(progress) || progress.session!=session) {
            progress={};
            progress.session=session;
            progress.timestamp=nowLabel();
        }
        if (progress.complete) return 0;
        if (progress.process || previousExit) ++progress.restarts;
        if (previousExit) progress.recoveryCode=previousExit;
        progress.process=GetCurrentProcessId();
        progress.creation=creationTime(GetCurrentProcess());
        if (!saveProgress(progress)) return 2;
        gap = preferences().gap;
        if (progress.pending) {
            ++progress.unknown;
            ++progress.next;
            progress.pending=false;
            if (!saveProgress(progress)) return 2;
        }
        if (!progress.planned) {
            const auto original=discover();
            for (const auto& item : queue()) {
                if (item.entry.targetMissing || !item.entry.enabled || hasIndependentStartup(item.entry) ||
                    independentlyRegistered(item.entry,original)) ++progress.skipped;
                else progress.plan.push_back(item.id);
            }
            progress.planned=true;
            if (!saveProgress(progress)) return 2;
        }
    }
    for (; progress.next<progress.plan.size();) {
        if (progress.lastAttempt && gap) {
            const auto nextAllowed=progress.lastAttempt+static_cast<unsigned long long>(gap)*1000;
            const auto now=GetTickCount64();
            if (now<nextAllowed && now>=progress.lastAttempt)
                Sleep(static_cast<DWORD>(nextAllowed-now));
        }
        Lock lock;
        if (!lock) return 2;
        const auto current = queue();
        const auto item=std::find_if(current.begin(),current.end(),[&](const Managed& row) {
            return row.id==progress.plan[progress.next];
        });
        if (item==current.end() || item->entry.targetMissing || !item->entry.enabled ||
            hasIndependentStartup(item->entry) || independentlyRegistered(item->entry,discover()) ||
            alreadyActive(item->entry)) ++progress.skipped;
        else {
            progress.pending=true;
            progress.current=item->entry.name.substr(0,120);
            progress.lastAttempt=GetTickCount64();
            if (!saveProgress(progress)) return 2;
            if (launch(*item)) ++progress.started;
            else {
                const DWORD error=GetLastError();
                ++progress.failed;
                if (progress.firstFailure.empty()) progress.firstFailure=progress.current+
                    L" (Win32 "+std::to_wstring(error)+L")";
            }
            progress.lastAttempt=GetTickCount64();
        }
        ++progress.next;
        progress.pending=false;
        if (!saveProgress(progress)) return 2;
    }
    {
        Lock lock;
        if (!lock) return 2;
        progress.scanFailed=scan();
        progress.complete=true;
        if (!saveProgress(progress)) return 2;
        writeSummary(summary(progress,L"队列结束"));
    }
    return 0;
}

}
