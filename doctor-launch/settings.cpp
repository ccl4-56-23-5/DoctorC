#include "startup.hpp"
#include <commctrl.h>
#include <windowsx.h>
#include <algorithm>
#include <optional>
#include <cwctype>

namespace relay {
namespace {

enum Id { Search = 101, Scan, Filter, Entries, Rules, Delay, Gap, Automatic, Save, Sequence, Up, Down,
    Original, Stagger, Block, RemoveInvalid };
enum class Mode { Original, Stagger, Block, ReadOnly };
constexpr COLORREF base = RGB(244,245,247), aside = RGB(249,250,251), line = RGB(223,227,232);
constexpr COLORREF ink = RGB(27,31,36), muted = RGB(96,104,115), white = RGB(255,255,255);
constexpr COLORREF blue = RGB(30,90,153), blueBg = RGB(234,241,249);
constexpr COLORREF orange = RGB(136,78,15), orangeBg = RGB(251,240,217);
constexpr COLORREF green = RGB(31,105,77), greenBg = RGB(230,244,237);
constexpr COLORREF greyBg = RGB(235,238,242), red = RGB(168,47,54), redBg = RGB(250,233,234);
constexpr DWORD windowStyle = WS_OVERLAPPEDWINDOW | WS_CLIPCHILDREN;
constexpr DWORD windowEx = WS_EX_COMPOSITED | WS_EX_CONTROLPARENT;

struct Row {
    Entry entry;
    std::optional<Managed> record;
    Mode mode{};
    std::wstring note;
    DWORD ordinal{};
    bool external{};
    bool conflict{};
    bool stale{};
};

void fill(HDC dc, const RECT& r, COLORREF color) {
    HBRUSH brush = CreateSolidBrush(color);
    FillRect(dc, &r, brush);
    DeleteObject(brush);
}

std::wstring windowText(HWND window) {
    const int size = GetWindowTextLengthW(window);
    std::wstring result(size + 1, L'\0');
    GetWindowTextW(window, result.data(), size + 1);
    result.resize(size);
    return result;
}

std::wstring lower(std::wstring text) {
    for (auto& c : text) c = towlower(c);
    return text;
}

class Settings {
public:
    HWND window{};
    static LRESULT CALLBACK proc(HWND, UINT, WPARAM, LPARAM);
    bool testLayout();
private:
    HWND header{}, counts{}, search{}, scan{}, summary{}, filter{}, list{}, rules{}, chosen{}, selectionState{}, empty{};
    HWND ruleTitle{}, delayLabel{}, gapLabel{}, delay{}, gap{}, automatic{}, save{}, queueTitle{}, sequence{},
        up{}, down{}, original{}, stagger{}, block{}, details{}, removeInvalid{};
    HFONT body{}, strong{}, heading{}, small{}, mono{};
    HBRUSH surface{}, form{}, statusBrush{};
    HICON fallback{};
    std::vector<HICON> icons;
    std::vector<Row> rows;
    std::vector<size_t> visible;
    std::vector<size_t> order;
    std::wstring lastMessage;
    RECT rail{}, lowerBar{}, activity{};
    UINT dpi{96};
    int selection{-1}, queueSelection{-1};
    bool taskReady{}, narrow{}, showingRules{}, resizingDpi{};
    bool highContrast{};
    Preferences displayedRules{};

    HWND make(const wchar_t*, const wchar_t*, DWORD, int = 0, DWORD = 0);
    int px(int value) const { return MulDiv(value, dpi, 96); }
    void create();
    void loadFonts();
    void layout();
    void invalidate();
    void refresh(bool applyScan, const std::wstring& message = {});
    void showRows(const Entry* preserve = nullptr);
    void updateActions();
    void handle(int id, int notification);
    void switchMode(Mode mode);
    void orderBy(int direction);
    void storeRules();
    void draw(const DRAWITEMSTRUCT& item);
    HICON icon(size_t index);
    void releaseIcons();
    const Row* selected() const;
    bool permits(const Row& row, Mode mode) const;
};

HWND Settings::make(const wchar_t* kind, const wchar_t* text, DWORD style, int id, DWORD ex) {
    return CreateWindowExW(ex, kind, text, WS_CHILD | WS_VISIBLE | WS_CLIPSIBLINGS | style,
        0,0,0,0, window, reinterpret_cast<HMENU>(static_cast<INT_PTR>(id)), GetModuleHandleW(nullptr), nullptr);
}

void Settings::create() {
    dpi = GetDpiForWindow(window);
    HIGHCONTRASTW contrast{sizeof(contrast)};
    highContrast = SystemParametersInfoW(SPI_GETHIGHCONTRAST, sizeof(contrast), &contrast, 0) &&
        (contrast.dwFlags & HCF_HIGHCONTRASTON);
    surface = CreateSolidBrush(highContrast ? GetSysColor(COLOR_WINDOW) : base);
    form = CreateSolidBrush(highContrast ? GetSysColor(COLOR_WINDOW) : aside);
    statusBrush = CreateSolidBrush(highContrast ? GetSysColor(COLOR_WINDOW) : greyBg);
    header = make(L"STATIC", title, SS_LEFT);
    counts = make(L"STATIC", L"", SS_LEFT);
    search = make(L"EDIT", L"", WS_TABSTOP | ES_AUTOHSCROLL, Search, WS_EX_CLIENTEDGE);
    SendMessageW(search, EM_SETCUEBANNER, FALSE, reinterpret_cast<LPARAM>(L"搜索名称或来源"));
    scan = make(L"BUTTON", L"立即扫描", WS_TABSTOP | (highContrast ? BS_PUSHBUTTON : BS_OWNERDRAW), Scan);
    summary = make(L"STATIC", L"", SS_LEFT | SS_ENDELLIPSIS);
    filter = make(L"COMBOBOX", L"", WS_TABSTOP | CBS_DROPDOWNLIST | WS_VSCROLL, Filter);
    for (auto text : {L"所有启动项", L"延迟队列", L"Windows已启用", L"已禁用", L"旧备份"})
        SendMessageW(filter, CB_ADDSTRING, 0, reinterpret_cast<LPARAM>(text));
    SendMessageW(filter, CB_SETCURSEL, 0, 0);
    rules = make(L"BUTTON", L"操作面板", WS_TABSTOP, Rules);
    list = make(L"LISTBOX", L"启动项", WS_TABSTOP | WS_VSCROLL | LBS_NOTIFY |
        LBS_OWNERDRAWFIXED | LBS_HASSTRINGS | LBS_NOINTEGRALHEIGHT, Entries);
    chosen = make(L"STATIC", L"", SS_LEFT | SS_ENDELLIPSIS);
    selectionState = make(L"STATIC", L"", SS_LEFT | SS_ENDELLIPSIS);
    empty = make(L"STATIC", L"没有匹配的启动项", SS_CENTER);
    original = make(L"BUTTON", L"原生启动", WS_TABSTOP, Original);
    stagger = make(L"BUTTON", L"队列延迟", WS_TABSTOP, Stagger);
    block = make(L"BUTTON", L"原生禁用", WS_TABSTOP, Block);
    removeInvalid = make(L"BUTTON", L"清理残留", WS_TABSTOP, RemoveInvalid);
    details = make(L"STATIC", L"", SS_LEFT | SS_ENDELLIPSIS);
    ruleTitle = make(L"STATIC", L"接力规则", SS_LEFT);
    delayLabel = make(L"STATIC", L"登录延迟（秒）", SS_LEFT);
    delay = make(L"EDIT", L"", WS_TABSTOP | ES_NUMBER | ES_RIGHT, Delay, WS_EX_CLIENTEDGE);
    gapLabel = make(L"STATIC", L"启动间隔（秒）", SS_LEFT);
    gap = make(L"EDIT", L"", WS_TABSTOP | ES_NUMBER | ES_RIGHT, Gap, WS_EX_CLIENTEDGE);
    automatic = make(L"BUTTON", L"自动接管新启动项", WS_TABSTOP | BS_AUTOCHECKBOX, Automatic);
    save = make(L"BUTTON", L"保存规则", WS_TABSTOP, Save);
    queueTitle = make(L"STATIC", L"延迟队列 · 预计发起", SS_LEFT);
    sequence = make(L"LISTBOX", L"延迟队列", WS_TABSTOP | WS_VSCROLL | LBS_NOTIFY |
        LBS_OWNERDRAWFIXED | LBS_HASSTRINGS | LBS_NOINTEGRALHEIGHT, Sequence);
    up = make(L"BUTTON", L"上移", WS_TABSTOP, Up);
    down = make(L"BUTTON", L"下移", WS_TABSTOP, Down);
    SendMessageW(delay, EM_SETLIMITTEXT, 3, 0);
    SendMessageW(gap, EM_SETLIMITTEXT, 3, 0);
    auto prefs = preferences();
    SetWindowTextW(delay, std::to_wstring(prefs.delay).c_str());
    SetWindowTextW(gap, std::to_wstring(prefs.gap).c_str());
    SendMessageW(automatic, BM_SETCHECK, prefs.automatic ? BST_CHECKED : BST_UNCHECKED, 0);
    loadFonts();
    refresh(true);
}

void Settings::loadFonts() {
    HFONT previous[]{body,strong,heading,small,mono};
    auto font = [&](int size, int weight, const wchar_t* family = L"Microsoft YaHei UI") {
        return CreateFontW(-px(size), 0,0,0,weight,FALSE,FALSE,FALSE,DEFAULT_CHARSET,
            OUT_DEFAULT_PRECIS,CLIP_DEFAULT_PRECIS,CLEARTYPE_QUALITY,DEFAULT_PITCH,family);
    };
    body = font(13,FW_NORMAL); strong = font(15,FW_SEMIBOLD); heading = font(23,FW_BOLD);
    small = font(12,FW_NORMAL); mono = font(13,FW_NORMAL,L"Consolas");
    EnumChildWindows(window, [](HWND child, LPARAM family) -> BOOL {
        SendMessageW(child, WM_SETFONT, family, FALSE);
        return TRUE;
    }, reinterpret_cast<LPARAM>(body));
    SendMessageW(header, WM_SETFONT, reinterpret_cast<WPARAM>(heading), FALSE);
    for (HWND child : {chosen,ruleTitle,queueTitle}) SendMessageW(child, WM_SETFONT, reinterpret_cast<WPARAM>(strong), FALSE);
    for (HWND child : {delay,gap}) SendMessageW(child, WM_SETFONT, reinterpret_cast<WPARAM>(mono), FALSE);
    SendMessageW(list, LB_SETITEMHEIGHT, 0, px(52));
    SendMessageW(sequence, LB_SETITEMHEIGHT, 0, px(34));
    for (auto old : previous) if (old) DeleteObject(old);
}

void Settings::invalidate() {
    RedrawWindow(window, nullptr, nullptr,
        RDW_INVALIDATE | RDW_ERASE | RDW_ALLCHILDREN | RDW_FRAME | RDW_UPDATENOW);
}

void Settings::layout() {
    if (!list) return;
    RECT client{};
    GetClientRect(window, &client);
    const int w = MulDiv(client.right,96,dpi), h = MulDiv(client.bottom,96,dpi);
    if (w < 610 || h < 430) return;
    narrow = w < 760;
    struct Placement { HWND child; int x,y,w,h; bool visible; };
    std::vector<Placement> pos;
    auto place = [&](HWND child,int x,int y,int width,int height,bool visible=true) {
        pos.push_back({child,x,y,width,height,visible});
    };
    auto box = [&](int x,int y,int width,int height) {
        return RECT{px(x),px(y),px(x+width),px(y+height)};
    };
    const int searchWidth = narrow ? 166 : 210;
    const bool listVisible = !narrow || !showingRules;
    const bool ruleVisible = !narrow || showingRules;
    const int split = narrow ? w : w-320;
    const int railX = narrow ? 0 : split;
    const int inner = (narrow ? w : 320)-36;
    rail = ruleVisible ? box(railX,94,w-railX,h-122) : RECT{};
    lowerBar = box(0,h-28,w,28);
    activity = box(0,57,w,37);
    place(header,18,9,215,40);
    place(counts,230,19,std::max(108,w-searchWidth-374),23);
    place(search,w-searchWidth-117,14,searchWidth,29);
    place(scan,w-105,13,87,30);
    place(summary,18,h-23,w-36,20);
    place(filter,18,62,165,190,listVisible);
    place(rules,w-139,61,121,27,narrow);
    place(list,18,105,split-31,h-145,listVisible && !visible.empty());
    place(empty,18,175,split-31,24,listVisible && visible.empty());
    const int x=railX+18;
    place(chosen,x,107,inner,23,ruleVisible);
    place(selectionState,x,132,inner,19,ruleVisible);
    const int group=(inner-12)/3;
    place(original,x,158,group,29,ruleVisible);
    place(stagger,x+group+6,158,group,29,ruleVisible);
    place(block,x+(group+6)*2,158,group,29,ruleVisible);
    const auto selectedRow=selected();
    const bool canRemove=selectedRow && (selectedRow->stale || (!selectedRow->record &&
        selectedRow->entry.targetMissing && selectedRow->entry.source==Source::UserRun));
    if (canRemove) SetWindowTextW(removeInvalid,selectedRow->stale ? L"移除旧记录" : L"清理残留");
    place(details,x,196,canRemove ? inner-100 : inner,20,ruleVisible);
    place(removeInvalid,x+inner-90,190,90,28,ruleVisible && canRemove);
    place(ruleTitle,x,232,inner,22,ruleVisible);
    const int half=(inner-10)/2;
    place(delayLabel,x,258,half,18,ruleVisible);
    place(gapLabel,x+half+10,258,half,18,ruleVisible);
    place(delay,x,280,half,26,ruleVisible);
    place(gap,x+half+10,280,half,26,ruleVisible);
    place(automatic,x,313,inner-91,26,ruleVisible);
    place(save,x+inner-85,312,85,28,ruleVisible);
    place(queueTitle,x,354,inner,22,ruleVisible);
    place(sequence,x,376,inner,std::max(18,h-449),ruleVisible);
    place(up,x,h-65,66,26,ruleVisible);
    place(down,x+73,h-65,66,26,ruleVisible);
    SetWindowTextW(rules, showingRules ? L"返回启动项" : L"操作面板");
    constexpr UINT flags = SWP_NOZORDER | SWP_NOACTIVATE | SWP_NOREDRAW | SWP_NOCOPYBITS;
    HDWP batch = BeginDeferWindowPos(static_cast<int>(pos.size()));
    for (const auto& p : pos) {
        if (!batch) break;
        batch = DeferWindowPos(batch,p.child,nullptr,px(p.x),px(p.y),px(p.x+p.w)-px(p.x),px(p.y+p.h)-px(p.y),
            flags | (p.visible ? SWP_SHOWWINDOW : SWP_HIDEWINDOW));
    }
    if (!batch || !EndDeferWindowPos(batch)) {
        for (const auto& p : pos)
            SetWindowPos(p.child,nullptr,px(p.x),px(p.y),px(p.x+p.w)-px(p.x),px(p.y+p.h)-px(p.y),
                flags | (p.visible ? SWP_SHOWWINDOW : SWP_HIDEWINDOW));
    }
    invalidate();
}

void Settings::releaseIcons() {
    for (auto handle : icons) if (handle && handle != fallback) DestroyIcon(handle);
    icons.clear();
}

HICON Settings::icon(size_t index) {
    if (!fallback) fallback = LoadIconW(nullptr, IDI_APPLICATION);
    if (!icons[index]) {
        const auto& row = rows[index];
        auto loaded = loadEntryIcon(row.entry,row.record ? &*row.record : nullptr);
        icons[index] = loaded ? loaded : fallback;
    }
    return icons[index];
}

const Row* Settings::selected() const {
    return selection < 0 || static_cast<size_t>(selection) >= visible.size() ? nullptr : &rows[visible[selection]];
}

bool Settings::permits(const Row& row, Mode mode) const {
    if (row.external || row.conflict || row.mode == mode) return false;
    if (mode == Mode::Stagger) return taskReady && !row.entry.targetMissing &&
        ((row.record && !row.record->retainedOriginal) || canDelayStartup(row.entry));
    return windowsStartupAccess(row.entry,mode==Mode::Original)!=StartupAccess::Unavailable;
}

void Settings::updateActions() {
    const auto row = selected();
    const bool canEnable = row && permits(*row,Mode::Original);
    const bool canDisable = row && permits(*row,Mode::Block);
    const bool canDelay = row && permits(*row,Mode::Stagger);
    const bool enableAsAdmin = canEnable && windowsStartupAccess(row->entry,true)==StartupAccess::Elevation;
    const bool disableAsAdmin = canDisable && windowsStartupAccess(row->entry,false)==StartupAccess::Elevation;
    const bool delayAsAdmin = canDelay && row->entry.enabled &&
        windowsStartupAccess(row->entry,false)==StartupAccess::Elevation;
    EnableWindow(original, canEnable);
    EnableWindow(stagger, canDelay);
    EnableWindow(block, canDisable);
    SendMessageW(original,BCM_SETSHIELD,0,enableAsAdmin);
    SendMessageW(block,BCM_SETSHIELD,0,disableAsAdmin);
    SendMessageW(stagger,BCM_SETSHIELD,0,delayAsAdmin);
    EnableWindow(up,queueSelection > 0);
    EnableWindow(down,queueSelection >= 0 && static_cast<size_t>(queueSelection+1) < order.size());
    std::wstring information;
    SetWindowTextW(chosen,row ? row->entry.name.c_str() : L"启动方式");
    SetWindowTextW(selectionState,row ? (sourceName(row->entry.source)+L" · "+row->note).c_str()
        : L"选择启动项以更改其启动方式");
    if (row) {
        information = row->entry.command.empty() ? row->entry.name : row->entry.command;
        if (row->external) information = L"外部计划任务 · 请在对应应用中修改自启动";
        else if (enableAsAdmin || disableAsAdmin || delayAsAdmin) information = L"系统级启动项 · 更改原生状态时需管理员授权";
    }
    SetWindowTextW(details,information.c_str());
    layout();
}

void Settings::showRows(const Entry* preserve) {
    const auto searchFor = lower(windowText(search));
    const int tab = static_cast<int>(SendMessageW(filter,CB_GETCURSEL,0,0));
    SendMessageW(list,LB_RESETCONTENT,0,0);
    visible.clear();
    selection = -1;
    for (size_t i=0;i<rows.size();++i) {
        const auto& row = rows[i];
        const bool disabled = row.mode == Mode::Block;
        if ((tab==1 && !row.ordinal) || (tab==2 && row.mode!=Mode::Original) ||
            (tab==3 && !disabled) || (tab==4 && (!row.record || !row.record->blocked))) continue;
        if (!searchFor.empty() && lower(row.entry.name+L" "+sourceName(row.entry.source)).find(searchFor)==std::wstring::npos)
            continue;
        if (preserve && sameEntry(*preserve,row.entry)) selection = static_cast<int>(visible.size());
        visible.push_back(i);
        SendMessageW(list,LB_ADDSTRING,0,reinterpret_cast<LPARAM>(row.entry.name.c_str()));
    }
    SendMessageW(list,LB_SETCURSEL,selection,0);
    updateActions();
    InvalidateRect(list,nullptr,FALSE);
}

void Settings::refresh(bool applyScan, const std::wstring& message) {
    Entry preserve;
    const auto current = selected();
    const bool hadSelection = current != nullptr;
    if (hadSelection) preserve = current->entry;
    const DWORD selectedId = queueSelection >= 0 && static_cast<size_t>(queueSelection) < order.size() &&
        rows[order[queueSelection]].record ? rows[order[queueSelection]].record->id : 0;
    Lock lock;
    if (!lock) {
        SetWindowTextW(summary,L"启动项正在更新，请稍后重试。");
        return;
    }
    displayedRules = preferences();
    taskReady = ensureTask(displayedRules.delay);
    const unsigned failures=taskReady ? relay::scan(applyScan ? ScanScope::All : ScanScope::RefreshManaged) : 0;
    auto records = managedEntries();
    auto discoveries = discover();
    SendMessageW(list,LB_RESETCONTENT,0,0);
    SendMessageW(sequence,LB_RESETCONTENT,0,0);
    releaseIcons();
    rows.clear(); order.clear();
    queueSelection = -1;
    DWORD ordinal = 0;
    for (const auto& item : records) {
        const bool external = hasIndependentStartup(item.entry);
        const bool conflict = originalConflict(item,discoveries);
        const bool scheduled = queueReady(item,discoveries);
        const auto mode = external ? Mode::ReadOnly : scheduled ? Mode::Stagger :
            item.retainedOriginal && item.entry.enabled ? Mode::Original : Mode::Block;
        std::wstring state = scheduled ? L"队列延迟" : external ? L"独立计划任务" : conflict ? L"原启动入口已变化" :
            mode==Mode::Original ? L"原生启动" :
            item.entry.targetMissing ? L"程序缺失" : item.blocked ? L"旧备份 · 已停用" : L"Windows已禁用";
        rows.push_back({item.entry,item,mode,state,scheduled ? ++ordinal : 0,external,conflict,
            !scheduled && (conflict || item.entry.targetMissing) && canRetire(item,discoveries)});
        if (scheduled) {
            if (item.id == selectedId) queueSelection = static_cast<int>(order.size());
            order.push_back(rows.size()-1);
            SendMessageW(sequence,LB_ADDSTRING,0,reinterpret_cast<LPARAM>(item.entry.name.c_str()));
        }
    }
    for (const auto& item : discoveries) {
        if (std::any_of(records.begin(),records.end(),[&](const Managed& record){return sameEntry(item,record.entry);}))
            continue;
        const bool external = hasIndependentStartup(item);
        Row row{item,{},Mode::ReadOnly,L"仅显示",0,external};
        if (external) row.note = L"独立计划任务";
        else if (!item.enabled) { row.note = L"Windows已禁用"; row.mode=Mode::Block; }
        else if (item.targetMissing) row.note = L"程序缺失";
        else { row.note=L"Windows已启用"; row.mode=Mode::Original; }
        rows.push_back(std::move(row));
    }
    icons.resize(rows.size());
    SendMessageW(sequence,LB_SETCURSEL,queueSelection,0);
    showRows(hadSelection ? &preserve : nullptr);
    auto totals = std::to_wstring(rows.size()) + L"项启动 · " + std::to_wstring(order.size()) + L"项延迟";
    SetWindowTextW(counts,totals.c_str());
    lastMessage = !taskReady ? L"延迟队列的登录任务尚未就绪" : failures ? L"扫描完成 · 部分原启动入口仍在使用" :
        !message.empty() ? message : applyScan ? L"扫描完成" : L"启动设置已更新";
    const auto report = readQueueSummary();
    if (!report.empty()) lastMessage += L"  /  " + report;
    SetWindowTextW(summary,lastMessage.c_str());
    invalidate();
}

void Settings::switchMode(Mode mode) {
    auto selectedRow = selected();
    if (!selectedRow || !permits(*selectedRow,mode)) return;
    const auto row = *selectedRow;
    const auto result=changeStartupMode(window,row.entry,row.record ? &*row.record : nullptr,
        mode==Mode::Stagger,mode==Mode::Original);
    refresh(false,result==ERROR_CANCELLED ? L"已取消管理员授权" :
        result ? L"未能更新启动方式，请核对入口变化或权限" : mode==Mode::Block ? L"Windows启动项已禁用" :
        mode==Mode::Stagger ? L"已加入延迟队列" : L"Windows启动项已启用");
}

void Settings::orderBy(int direction) {
    if (queueSelection < 0 || static_cast<size_t>(queueSelection) >= order.size()) return;
    const auto item = *rows[order[queueSelection]].record;
    bool ok{};
    { Lock lock; if (lock) ok = move(item,direction); }
    refresh(false,ok ? L"已调整启动顺序" : L"无法调整启动顺序");
}

void Settings::storeRules() {
    BOOL delayOK{}, gapOK{};
    const DWORD initial=GetDlgItemInt(window,Delay,&delayOK,FALSE);
    const DWORD interval=GetDlgItemInt(window,Gap,&gapOK,FALSE);
    if (!delayOK || !gapOK || initial>600 || interval>120) {
        SetWindowTextW(summary,L"登录延迟为0–600秒，启动间隔为0–120秒。");
        return;
    }
    bool saved{};
    { Lock lock; if (lock) {
        const auto previous=preferences();
        if (ensureTask(initial)) {
            saved=savePreferences({initial,interval,SendMessageW(automatic,BM_GETCHECK,0,0)==BST_CHECKED});
            if (!saved) ensureTask(previous.delay);
        }
    } }
    refresh(saved,saved ? L"规则已保存" : L"规则保存失败");
}

void Settings::handle(int id, int notification) {
    if (id==Search && notification==EN_CHANGE) {
        const auto row=selected();
        const auto entry=row ? std::optional<Entry>(row->entry) : std::nullopt;
        showRows(entry ? &*entry : nullptr);
    }
    if (id==Filter && notification==CBN_SELCHANGE) showRows();
    if (id==Entries && notification==LBN_SELCHANGE) {
        selection=static_cast<int>(SendMessageW(list,LB_GETCURSEL,0,0));
        if (selection>=0 && static_cast<size_t>(selection)<visible.size()) {
            const auto item=std::find(order.begin(),order.end(),visible[selection]);
            queueSelection=item==order.end() ? -1 : static_cast<int>(item-order.begin());
            SendMessageW(sequence,LB_SETCURSEL,queueSelection,0);
        }
        updateActions();
    }
    if (id==Entries && notification==LBN_DBLCLK && narrow && selected()) {
        showingRules=true;
        layout();
    }
    if (id==Sequence && notification==LBN_SELCHANGE) {
        queueSelection=static_cast<int>(SendMessageW(sequence,LB_GETCURSEL,0,0));
        updateActions();
    }
    if (notification!=BN_CLICKED) return;
    switch(id) {
    case Scan: refresh(true); break;
    case Rules: showingRules=!showingRules; layout(); break;
    case Save: storeRules(); break;
    case Original: switchMode(Mode::Original); break;
    case Stagger: switchMode(Mode::Stagger); break;
    case Block: switchMode(Mode::Block); break;
    case RemoveInvalid: {
        const auto row=selected();
        if (!row) break;
        bool removed{};
        if (row->record) {
            if (!row->stale) break;
            const auto saved=*row->record;
            const auto message=L"移除「"+saved.entry.name+L"」的旧队列记录？\n\n"
                L"保留Windows中的新登记及其启用或禁用状态。移除后可重新选择启动方式。";
            if (MessageBoxW(window,message.c_str(),title,MB_YESNO|MB_DEFBUTTON2|MB_ICONQUESTION)!=IDYES) break;
            { Lock lock; if (lock) removed=retireStale(saved); }
            refresh(false,removed ? L"已移除旧记录，Windows启动项未更改" : L"启动项已变化，请重新核对");
            break;
        }
        if (!row->entry.targetMissing) break;
        { Lock lock; if (lock) removed=removeInvalidStartup(row->entry); }
        refresh(false,removed ? L"已从Windows移除失效启动项，原值已备份" : L"未清理，启动项可能已发生变化");
        break;
    }
    case Up: orderBy(-1); break;
    case Down: orderBy(1); break;
    }
}

void Settings::draw(const DRAWITEMSTRUCT& item) {
    HDC dc=item.hDC;
    const bool focused=(item.itemState & ODS_FOCUS) != 0;
    const bool selected=(item.itemState & ODS_SELECTED) != 0;
    const auto foreground=highContrast ? GetSysColor(selected ? COLOR_HIGHLIGHTTEXT : COLOR_WINDOWTEXT) : ink;
    const auto faded=highContrast ? foreground : muted;
    auto lineText=[&](const std::wstring& text,RECT rect,HFONT font,COLORREF color,UINT align=DT_LEFT) {
        SelectObject(dc,font);
        SetTextColor(dc,color);
        DrawTextW(dc,text.c_str(),-1,&rect,align|DT_VCENTER|DT_SINGLELINE|DT_NOPREFIX|DT_END_ELLIPSIS);
    };
    const auto oldFont=GetCurrentObject(dc,OBJ_FONT);
    const int oldMode=SetBkMode(dc,TRANSPARENT);
    const auto r=item.rcItem;
    if (item.CtlID==Scan) {
        fill(dc,r,selected ? RGB(19,65,113) : blue);
        lineText(L"立即扫描",r,strong,white,DT_CENTER);
        if(focused) DrawFocusRect(dc,&r);
    } else {
        fill(dc,r,highContrast ? GetSysColor(selected ? COLOR_HIGHLIGHT : COLOR_WINDOW) :
            selected ? blueBg : white);
        if(item.itemID!=UINT_MAX) {
            const bool primary=item.CtlID==Entries;
            const auto& indices=primary ? visible : order;
            if(item.itemID<indices.size()) {
                const size_t i=indices[item.itemID];
                const auto& row=rows[i];
                if(primary) {
                    if(selected && !highContrast) fill(dc,{r.left,r.top,r.left+px(3),r.bottom},blue);
                    DrawIconEx(dc,r.left+px(15),r.top+px(14),icon(i),px(24),px(24),0,nullptr,DI_NORMAL);
                    const auto chip=row.ordinal ? L"#"+std::to_wstring(row.ordinal)+L" · +"+
                        std::to_wstring(displayedRules.delay+(row.ordinal-1)*displayedRules.gap)+L"s" : row.note;
                    SIZE nameSize{}, chipSize{};
                    SelectObject(dc,strong);
                    GetTextExtentPoint32W(dc,row.entry.name.c_str(),static_cast<int>(row.entry.name.size()),&nameSize);
                    SelectObject(dc,small);
                    GetTextExtentPoint32W(dc,chip.c_str(),static_cast<int>(chip.size()),&chipSize);
                    const LONG start=r.left+px(51);
                    const LONG chipWidth=std::max<LONG>(px(58),chipSize.cx+px(16));
                    const LONG nameEnd=std::min(start+nameSize.cx,r.right-px(24)-chipWidth);
                    lineText(row.entry.name,{start,r.top+px(5),nameEnd+1,r.top+px(28)},strong,foreground);
                    lineText(sourceName(row.entry.source),{start,r.top+px(29),r.right-px(16),r.bottom-px(5)},small,faded);
                    const auto fg=highContrast ? foreground : row.conflict || row.entry.targetMissing ? red :
                        row.external ? blue : row.mode==Mode::Original ? green : row.mode==Mode::Stagger ? orange : muted;
                    RECT badge{nameEnd+px(9),r.top+px(8),nameEnd+px(9)+chipWidth,r.top+px(26)};
                    if(!highContrast) fill(dc,badge,fg==green ? greenBg : fg==orange ? orangeBg :
                        fg==red ? redBg : fg==blue ? blueBg : greyBg);
                    lineText(chip,badge,small,fg,DT_CENTER);
                } else {
                    auto seconds=displayedRules.delay+(row.ordinal-1)*displayedRules.gap;
                    lineText(L"+"+std::to_wstring(seconds)+L"s",{r.left+px(8),r.top,r.left+px(63),r.bottom},mono,
                        highContrast ? foreground : orange);
                    DrawIconEx(dc,r.left+px(65),r.top+px(9),icon(i),px(16),px(16),0,nullptr,DI_NORMAL);
                    lineText(row.entry.name,{r.left+px(89),r.top,r.right-px(5),r.bottom},body,foreground);
                }
                if(!highContrast) fill(dc,{r.left,r.bottom-1,r.right,r.bottom},line);
            }
        }
        if(focused) DrawFocusRect(dc,&r);
    }
    if(oldFont) SelectObject(dc,oldFont);
    SetBkMode(dc,oldMode);
}

LRESULT CALLBACK Settings::proc(HWND hwnd,UINT message,WPARAM w,LPARAM l) {
    auto self=reinterpret_cast<Settings*>(GetWindowLongPtrW(hwnd,GWLP_USERDATA));
    if(message==WM_NCCREATE) {
        self=static_cast<Settings*>(reinterpret_cast<CREATESTRUCTW*>(l)->lpCreateParams);
        self->window=hwnd;
        SetWindowLongPtrW(hwnd,GWLP_USERDATA,reinterpret_cast<LONG_PTR>(self));
    }
    if(!self) return DefWindowProcW(hwnd,message,w,l);
    switch(message) {
    case WM_CREATE: self->create();return 0;
    case WM_SIZE: if(w!=SIZE_MINIMIZED && !self->resizingDpi) self->layout();return 0;
    case WM_EXITSIZEMOVE: self->layout();return 0;
    case WM_GETMINMAXINFO: {
        RECT size{0,0,self->px(640),self->px(460)};
        AdjustWindowRectExForDpi(&size,windowStyle,FALSE,windowEx,self->dpi);
        auto limits=reinterpret_cast<MINMAXINFO*>(l);
        limits->ptMinTrackSize={size.right-size.left,size.bottom-size.top};
        return 0;
    }
    case WM_DPICHANGED: {
        self->resizingDpi=true;
        self->dpi=HIWORD(w);
        auto rect=reinterpret_cast<RECT*>(l);
        SetWindowPos(hwnd,nullptr,rect->left,rect->top,rect->right-rect->left,rect->bottom-rect->top,
            SWP_NOZORDER|SWP_NOACTIVATE);
        self->loadFonts();
        self->resizingDpi=false;
        if(!IsIconic(hwnd)) self->layout();
        return 0;
    }
    case WM_ERASEBKGND: return 1;
    case WM_PAINT: {
        PAINTSTRUCT p{};
        HDC dc=BeginPaint(hwnd,&p);
        RECT client{};
        GetClientRect(hwnd,&client);
        FillRect(dc,&client,self->surface);
        if(!self->highContrast) {
            FillRect(dc,&self->rail,self->form);
            FillRect(dc,&self->activity,self->statusBrush);
            fill(dc,{self->activity.left,self->activity.bottom-1,self->activity.right,self->activity.bottom},line);
            fill(dc,{self->rail.left,self->rail.top,self->rail.left+1,self->rail.bottom},line);
            fill(dc,{self->lowerBar.left,self->lowerBar.top,self->lowerBar.right,self->lowerBar.top+1},line);
        }
        EndPaint(hwnd,&p);
        return 0;
    }
    case WM_CTLCOLORSTATIC:
    case WM_CTLCOLORBTN: {
        if(self->highContrast) break;
        HDC dc=reinterpret_cast<HDC>(w);
        HWND child=reinterpret_cast<HWND>(l);
        const bool rail=child==self->ruleTitle || child==self->delayLabel || child==self->gapLabel ||
            child==self->automatic || child==self->queueTitle || child==self->chosen ||
            child==self->selectionState || child==self->details;
        SetTextColor(dc,ink);
        SetBkMode(dc,OPAQUE);
        SetBkColor(dc,rail ? aside : base);
        return reinterpret_cast<LRESULT>(rail ? self->form : self->surface);
    }
    case WM_DRAWITEM: self->draw(*reinterpret_cast<DRAWITEMSTRUCT*>(l));return TRUE;
    case WM_MEASUREITEM: {
        auto item=reinterpret_cast<MEASUREITEMSTRUCT*>(l);
        item->itemHeight=self->px(item->CtlID==Entries ? 52 : 34);
        return TRUE;
    }
    case WM_COMMAND: self->handle(LOWORD(w),HIWORD(w));return 0;
    case WM_DESTROY: {
        self->releaseIcons();
        const HGDIOBJ objects[]{self->body,self->strong,self->heading,self->small,self->mono,self->surface,
            self->form,self->statusBrush};
        for(auto h : objects)
            if(h) DeleteObject(h);
        PostQuitMessage(0);return 0;
    }
    }
    return DefWindowProcW(hwnd,message,w,l);
}

bool Settings::testLayout() {
    const UINT actual=GetDpiForWindow(window);
    SetWindowTextW(search,L"ConflictProbe");
    if (visible.size()!=1) return false;
    SendMessageW(list,LB_SETCURSEL,0,0);
    handle(Entries,LBN_SELCHANGE);
    if (!selected() || !selected()->stale || windowText(removeInvalid)!=L"移除旧记录" ||
        !(GetWindowLongPtrW(removeInvalid,GWL_STYLE)&WS_VISIBLE)) return false;
    for(int width : {960,1010,698,660,960}) {
        SetWindowPos(window,nullptr,0,0,MulDiv(width,actual,96),MulDiv(600,actual,96),SWP_NOMOVE|SWP_NOZORDER);
        RECT client{}, bounds{};
        GetClientRect(window,&client);
        GetWindowRect(list,&bounds);
        MapWindowPoints(nullptr,window,reinterpret_cast<POINT*>(&bounds),2);
        if(bounds.left<0 || bounds.right>client.right || bounds.bottom>client.bottom) return false;
        if(narrow) {
            const auto listStyle=GetWindowLongPtrW(list,GWL_STYLE);
            handle(Rules,BN_CLICKED);
            refresh(false);
            const auto ruleStyle=GetWindowLongPtrW(sequence,GWL_STYLE);
            if(!(listStyle & WS_VISIBLE) || !(ruleStyle & WS_VISIBLE) ||
                !(GetWindowLongPtrW(removeInvalid,GWL_STYLE)&WS_VISIBLE) ||
                (GetWindowLongPtrW(list,GWL_STYLE)&WS_VISIBLE)) return false;
            handle(Rules,BN_CLICKED);
        }
    }
    SetWindowTextW(search,L"Recover");
    if (visible.size()!=1 || rows[visible.front()].entry.name!=L"Recover") return false;
    SendMessageW(list,LB_SETCURSEL,0,0);
    handle(Entries,LBN_SELCHANGE);
    handle(Block,BN_CLICKED);
    const auto parked=selected();
    if (!parked || parked->record || parked->entry.enabled || parked->mode!=Mode::Block) return false;
    handle(Original,BN_CLICKED);
    const auto restored=selected();
    return restored && !restored->record && restored->mode==Mode::Original;
}

}

int openSettings(HINSTANCE instance,int show,bool test) {
    INITCOMMONCONTROLSEX controls{sizeof(controls),ICC_STANDARD_CLASSES};
    InitCommonControlsEx(&controls);
    WNDCLASSEXW klass{sizeof(klass)};
    klass.lpfnWndProc=Settings::proc;
    klass.hInstance=instance;
    klass.hCursor=LoadCursorW(nullptr,IDC_ARROW);
    klass.hIcon=LoadIconW(instance,MAKEINTRESOURCEW(101));
    klass.hIconSm=static_cast<HICON>(LoadImageW(instance,MAKEINTRESOURCEW(101),IMAGE_ICON,
        GetSystemMetrics(SM_CXSMICON),GetSystemMetrics(SM_CYSMICON),LR_SHARED));
    klass.lpszClassName=L"StartupRelay.Settings";
    if(!RegisterClassExW(&klass)) return 1;
    Settings settings;
    const auto dpi=GetDpiForSystem();
    HWND window=CreateWindowExW(windowEx,klass.lpszClassName,title,windowStyle,
        CW_USEDEFAULT,CW_USEDEFAULT,MulDiv(960,dpi,96),MulDiv(620,dpi,96),nullptr,nullptr,instance,&settings);
    if(!window) return 1;
    if(test) {
        const bool passed=settings.testLayout();
        DestroyWindow(window);
        return passed ? 0 : 20;
    }
    ShowWindow(window,show);
    MSG message{};
    while(GetMessageW(&message,nullptr,0,0)>0) {
        if(message.message==WM_KEYDOWN && GetKeyState(VK_CONTROL)<0 && message.wParam=='F') {
            SetFocus(GetDlgItem(window,Search));
            SendDlgItemMessageW(window,Search,EM_SETSEL,0,-1);
        } else if(message.message==WM_SYSKEYDOWN && GetKeyState(VK_MENU)<0 &&
            message.hwnd==GetDlgItem(window,Sequence) && (message.wParam==VK_UP || message.wParam==VK_DOWN)) {
            SendMessageW(window,WM_COMMAND,MAKEWPARAM(message.wParam==VK_UP ? Up : Down,BN_CLICKED),0);
        } else if(!IsDialogMessageW(window,&message)) {
            TranslateMessage(&message);
            DispatchMessageW(&message);
        }
    }
    return static_cast<int>(message.wParam);
}
}
