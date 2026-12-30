using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.IO.Pipes;
using System.Linq;
using System.Runtime.InteropServices;
using System.Security.AccessControl;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Forms;

namespace LiteLaunchPrivacyCurtain {
static class Json {
    public static string Write(object o) { return new JavaScriptSerializer().Serialize(o); }
    public static Dictionary<string,object> Read(string s) { return new JavaScriptSerializer().Deserialize<Dictionary<string,object>>(s); }
    public static string Str(Dictionary<string,object> d,string key,string fallback="") { return d.ContainsKey(key) ? Convert.ToString(d[key]) : fallback; }
}
static class Native {
    public delegate IntPtr Hook(int code,IntPtr w,IntPtr l);
    [StructLayout(LayoutKind.Sequential)] public struct Kbd { public uint vk,scan,flags,time; public UIntPtr extra; }
    [StructLayout(LayoutKind.Sequential)] public struct Mouse { public Point pt; public uint data,flags,time; public UIntPtr extra; }
    [DllImport("user32.dll",SetLastError=true)] public static extern IntPtr SetWindowsHookEx(int id,Hook callback,IntPtr module,uint thread);
    [DllImport("user32.dll")] public static extern bool UnhookWindowsHookEx(IntPtr hook);
    [DllImport("user32.dll")] public static extern IntPtr CallNextHookEx(IntPtr hook,int code,IntPtr w,IntPtr l);
    [DllImport("kernel32.dll",CharSet=CharSet.Unicode)] public static extern IntPtr GetModuleHandle(string s);
    [DllImport("user32.dll",SetLastError=true)] public static extern bool SetWindowDisplayAffinity(IntPtr h,uint affinity);
    [DllImport("user32.dll",SetLastError=true)] public static extern bool GetWindowDisplayAffinity(IntPtr h,out uint affinity);
    [DllImport("user32.dll")] public static extern bool SetLayeredWindowAttributes(IntPtr h,uint color,byte alpha,uint flags);
    [DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr h,IntPtr after,int x,int y,int cx,int cy,uint flags);
    [DllImport("user32.dll")] public static extern bool SetProcessDpiAwarenessContext(IntPtr context);
    [DllImport("user32.dll")] public static extern int GetDpiForSystem();
    [DllImport("dwmapi.dll")] public static extern int DwmSetWindowAttribute(IntPtr h,int attribute,ref int value,int size);
    [DllImport("kernel32.dll")] public static extern IntPtr GetConsoleWindow();
    [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h,int cmd);
    [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
    [StructLayout(LayoutKind.Sequential)] public struct Rect {public int left,top,right,bottom;}
    [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr h,out Rect r);
    [DllImport("user32.dll",EntryPoint="GetWindowLongPtrW")] public static extern IntPtr GetWindowLongPtr(IntPtr h,int index);
    public static Rectangle Bounds(IntPtr h){Rect r;if(!GetWindowRect(h,out r))throw new InvalidOperationException("Cannot read curtain bounds");return Rectangle.FromLTRB(r.left,r.top,r.right,r.bottom);}
    [DllImport("ntdll.dll")] static extern int RtlGetVersion(ref OSVERSIONINFO info);
    [StructLayout(LayoutKind.Sequential,CharSet=CharSet.Unicode)] struct OSVERSIONINFO { public int size,major,minor,build,platform; [MarshalAs(UnmanagedType.ByValTStr,SizeConst=128)] public string csd; }
    public static int Build { get { var i=new OSVERSIONINFO(); i.size=Marshal.SizeOf(i); RtlGetVersion(ref i); return i.build; } }
}
// Leave the desktop, cursor position, cursor scheme and input routing intact.
// Cursor.Hide only affects the calling input queue on a click-through curtain.
sealed class CurtainPointer : IDisposable {
    [DllImport("Magnification.dll")] static extern bool MagInitialize();
    [DllImport("Magnification.dll")] static extern bool MagUninitialize();
    [DllImport("Magnification.dll")] static extern bool MagShowSystemCursor(bool show);
    bool initialized;
    public bool Hidden {get;private set;}
    public void Hide() {
        if(Hidden)return;
        try {
            if(!initialized)initialized=MagInitialize();
            if(initialized)Hidden=MagShowSystemCursor(false);
        } catch(DllNotFoundException){} catch(EntryPointNotFoundException){}
    }
    public void Restore() {
        if(!initialized)return;
        try {
            if(Hidden && !MagShowSystemCursor(true))return;
            Hidden=false;
        } finally {
            if(!Hidden){MagUninitialize();initialized=false;}
        }
    }
    public void Dispose(){Restore();}
}
// Each display configuration owns one batch. The worker does not touch any
// windows. Once published, the bitmaps are only read on the UI thread.
sealed class WallpaperSet : IDisposable {
    public static readonly Color Paper = Color.FromArgb(255,250,239);
    readonly Dictionary<Size,Bitmap> frames=new Dictionary<Size,Bitmap>();
    public int Count { get { return frames.Count; } }
    public Bitmap Find(Size size) {
        Bitmap frame;
        return frames.TryGetValue(size,out frame) ? frame : null;
    }
    public static WallpaperSet Build(Size[] sizes) {
        var result=new WallpaperSet();
        try {
            using(var stream=EmbeddedArt.Open("wallpaper.jpg"))
            using(var image=Image.FromStream(stream)) {
                foreach(var size in sizes) {
                    if(result.frames.ContainsKey(size))continue;
                    var frame=new Bitmap(size.Width,size.Height,System.Drawing.Imaging.PixelFormat.Format32bppPArgb);
                    result.frames.Add(size,frame);
                    using(var g=Graphics.FromImage(frame)) {
                        g.Clear(Paper);
                        g.SmoothingMode=SmoothingMode.AntiAlias;
                        g.InterpolationMode=InterpolationMode.HighQualityBicubic;
                        float fit=Math.Min((float)size.Width/image.Width,(float)size.Height/image.Height);
                        g.DrawImage(image,new RectangleF((size.Width-image.Width*fit)/2f,
                            (size.Height-image.Height*fit)/2f,image.Width*fit,image.Height*fit));
                    }
                }
            }
            return result;
        } catch { result.Dispose();throw; }
    }
    public void Dispose() {
        foreach(var image in frames.Values)image.Dispose();
        frames.Clear();
    }
}
class Curtain : Form {
    static readonly Lazy<string> hash=new Lazy<string>(()=>EmbeddedArt.Hash("wallpaper.jpg"));
    public static string WallpaperHash { get {return hash.Value;} }
    int digitCount;
    string message="直接输入密码，按 Enter 解锁";
    public Curtain(Rectangle r) { FormBorderStyle=FormBorderStyle.None; AutoScaleMode=AutoScaleMode.None; StartPosition=FormStartPosition.Manual; Bounds=r; ShowInTaskbar=false; TopMost=true; BackColor=WallpaperSet.Paper; DoubleBuffered=true; }
    protected override bool ShowWithoutActivation { get { return true; } }
    protected override CreateParams CreateParams { get { var p=base.CreateParams; p.ExStyle|=0x08000000|0x20|0x80000|0x80; return p; } }
    public void VerifyAffinity() { uint a; if(!Native.SetWindowDisplayAffinity(Handle,0x11)||!Native.GetWindowDisplayAffinity(Handle,out a)||a!=0x11)throw new InvalidOperationException("截图排除不可用；未启用幕布。Win32="+Marshal.GetLastWin32Error()); Native.SetLayeredWindowAttributes(Handle,0,255,2); }
    public int Shade;
    Bitmap backdrop;
    public void SetBackdrop(Bitmap image) {
        backdrop=image;
        Invalidate();
    }
    float PanelScale { get { return Math.Max(.6f,Math.Min(DeviceDpi/96f,Math.Min(ClientSize.Width/600f,ClientSize.Height/400f))); } }
    Rectangle FeedbackBounds {
        get {
            float sc=PanelScale;
            return Rectangle.Intersect(ClientRectangle,Rectangle.FromLTRB(
                (int)Math.Floor(ClientSize.Width/2f-233*sc),(int)Math.Floor(ClientSize.Height-138*sc),
                (int)Math.Ceiling(ClientSize.Width/2f+233*sc),(int)Math.Ceiling(ClientSize.Height-62*sc)));
        }
    }
    public void SetFeedback(int count,string text) {
        if(digitCount==count && message==text)return;
        digitCount=count;
        message=text;
        // Run on the dispatched UI callback, never inside the input hook.
        Invalidate(FeedbackBounds);
        Update();
    }
    protected override void OnPaint(PaintEventArgs e) {
        base.OnPaint(e);
        if(Shade==255){e.Graphics.Clear(Color.Black);return;}
        Rectangle clip=Rectangle.Intersect(ClientRectangle,e.ClipRectangle);
        if(clip.IsEmpty)return;
        if(backdrop!=null && backdrop.Size==ClientSize)e.Graphics.DrawImage(backdrop,clip,clip,GraphicsUnit.Pixel);
        else using(var paper=new SolidBrush(BackColor))e.Graphics.FillRectangle(paper,clip);
        // The panel remains per-window: equal pixel sizes may have different DPI.
        var panel=e.Graphics.Save();
        try { PaintPanel(e.Graphics); }
        finally { e.Graphics.Restore(panel); }
        if(clip.IntersectsWith(FeedbackBounds)){
            var state=e.Graphics.Save();
            try { PaintFeedback(e.Graphics); }
            finally { e.Graphics.Restore(state); }
        }
        if(Shade>0)using(var b=new SolidBrush(Color.FromArgb(Shade,Color.Black)))e.Graphics.FillRectangle(b,clip);
    }
    void PositionPanel(Graphics g) {
        float sc=PanelScale;
        g.TranslateTransform(ClientSize.Width/2f,ClientSize.Height-130*sc);
        g.ScaleTransform(sc,sc);
    }
    void PaintPanel(Graphics g) {
        g.SmoothingMode=SmoothingMode.AntiAlias;
        PositionPanel(g);
        using(var b=new SolidBrush(Color.FromArgb(224,255,252,244)))g.FillRectangle(b,-233,-8,466,116);
        Draw(g,"Enter 解锁  ·  Backspace 删除  ·  Esc 清空",new Font("Microsoft YaHei UI",12,GraphicsUnit.Pixel),Color.FromArgb(128,99,74),69);
    }
    void PaintFeedback(Graphics g) {
        PositionPanel(g);
        var ink=Color.FromArgb(91,46,24);
        if(digitCount==0) Draw(g,"隐私幕布已开启",new Font("Microsoft YaHei UI",16,FontStyle.Bold,GraphicsUnit.Pixel),ink,3);
        else {
            // All 32 positions fit on the panel, including at fractional DPI.
            g.SmoothingMode=SmoothingMode.AntiAlias;
            using(var b=new SolidBrush(ink))
                for(int i=0;i<digitCount;i++)g.FillEllipse(b,(i-(digitCount-1)*.5f)*13-5,10,10,10);
        }
        Draw(g,message,new Font("Microsoft YaHei UI",40f/3,GraphicsUnit.Pixel),Color.FromArgb(102,67,44),38);
    }
    static void Draw(Graphics g,string text,Font f,Color c,float y) { using(f)using(var b=new SolidBrush(c))using(var sf=new StringFormat {Alignment=StringAlignment.Center})g.DrawString(text,f,b,new PointF(0,y),sf); }
}
class Guard : ApplicationContext {
    readonly Control dispatch=new Control(); readonly List<Curtain> forms=new List<Curtain>();
    Native.Hook kb,ms; IntPtr kh,mh; SessionWatch session; System.Windows.Forms.Timer timer; volatile bool locked,stopping; string digits="",message="直接输入密码，按 Enter 解锁"; bool checking; int fails; DateTime retry=DateTime.MinValue; DateTime until=DateTime.MaxValue;
    long physicalKeys,physicalMouse,injectedKeys,injectedMouse; string lastError="";
    readonly IdleFade fade=new IdleFade();
    readonly Stopwatch clock=new Stopwatch();
    long nextTop;
    readonly ToolbarGuard toolbars=new ToolbarGuard();
    Task<WallpaperSet> loading;
    WallpaperSet wallpaper;
    protected override void Dispose(bool disposing){
        if(disposing){stopping=true;Cleanup();dispatch.Dispose();}
        base.Dispose(disposing);
    }
    readonly CurtainPointer pointer=new CurtainPointer();
    int shade;
    void SetShade(int value) {
        if(shade==value)return;
        shade=value;
        if(value==255)pointer.Hide();else if(pointer.Hidden)pointer.Restore();
        foreach(var f in forms){f.Shade=value;f.Invalidate();}
    }
    void Tick(object sender,EventArgs e) {
        if(DateTime.UtcNow>=until){Store.Log("test timer expired");Stop();return;}
        long now=clock.ElapsedMilliseconds;
        SetShade(fade.Shade(now));
        if(loading!=null && loading.IsCompleted)ApplyWallpaper();
        if(now<nextTop)return;
        if(shade!=255 && pointer.Hidden)pointer.Restore();
        nextTop=now+100;
        toolbars.Check();
        foreach(var f in forms)Native.SetWindowPos(f.Handle,new IntPtr(-1),0,0,0,0,0x13);
    }
    public Guard(int testSeconds) {
        dispatch.CreateControl(); kb=Keyboard; ms=Mouse;
        if(testSeconds>0)until=DateTime.UtcNow.AddSeconds(testSeconds);
        try {
            if(Native.Build<19041)throw new InvalidOperationException("需要 Windows 10 2004 或更新版本。");
            session=new SessionWatch(SessionUnsafe);
            Store.RequirePassword();
            Rebuild();
            kh=Native.SetWindowsHookEx(13,kb,Native.GetModuleHandle(null),0); mh=Native.SetWindowsHookEx(14,ms,Native.GetModuleHandle(null),0);
            if(kh==IntPtr.Zero||mh==IntPtr.Zero)throw new InvalidOperationException("无法注册实体输入拦截；Win32="+Marshal.GetLastWin32Error());
            if(!session.CheckNow())throw new InvalidOperationException("Windows 会话状态已变化；幕布未启用。");
            locked=true;
            Present();
            toolbars.Check();
            new Thread(PipeLoop){IsBackground=true,Name="PrivacyCurtain IPC"}.Start();
            Store.Log("guard started pid="+Process.GetCurrentProcess().Id+" testSeconds="+testSeconds);
            Microsoft.Win32.SystemEvents.DisplaySettingsChanged+=DisplayChanged;
            clock.Start();
            timer=new System.Windows.Forms.Timer {Interval=50}; timer.Tick+=Tick; timer.Start();
        } catch { Dispose();throw; }
    }
    void SessionUnsafe(string reason){
        Store.Log("session safety: "+reason);
        if(stopping)return;
        try {
            if(locked && !dispatch.InvokeRequired)Stop();
            else dispatch.BeginInvoke((Action)Stop);
        } catch(InvalidOperationException){}
    }
    void DisplayChanged(object sender,EventArgs e) {
        if(stopping)return;
        try{dispatch.BeginInvoke((Action)(()=>{
            if(stopping)return;
            try{Rebuild();}catch(Exception ex){lastError=ex.Message;Store.Log("display rebuild failed: "+ex.Message);Stop();}
        }));}catch(InvalidOperationException){}
    }
    void Rebuild() {
        CloseCurtains();
        foreach(var screen in Screen.AllScreens) {
            var f=new Curtain(screen.Bounds){Shade=shade};
            forms.Add(f);
            f.VerifyAffinity();
        }
        if(forms.Count==0)throw new InvalidOperationException("未找到可用的显示器。");
        if(locked)Present();
    }
    void Present() {
        // Every window has capture exclusion and the guard is ready for keys
        // before any curtain is visible. A pending redraw cannot reset input.
        foreach(var f in forms) {
            f.SetFeedback(digits.Length,message);
            f.Show();
            Native.ShowWindow(f.Handle,8);
            f.Update();
        }
        Size[] sizes=forms.Select(f=>f.ClientSize).ToArray();
        loading=Task.Run(()=>WallpaperSet.Build(sizes));
    }
    void ApplyWallpaper() {
        var job=loading;
        loading=null;
        if(job.IsFaulted) {
            Store.Log("wallpaper unavailable: "+job.Exception.GetBaseException().GetType().Name);
            return; // The opaque fallback remains interactive.
        }
        wallpaper=job.Result;
        foreach(var f in forms)f.SetBackdrop(wallpaper.Find(f.ClientSize));
    }
    void CloseCurtains() {
        foreach(var f in forms)f.Dispose();
        forms.Clear();
        if(wallpaper!=null){wallpaper.Dispose();wallpaper=null;}
        if(loading!=null) {
            // Never block exit or a monitor change on JPEG decoding. A stale
            // job can only dispose its own frames, never touch a new window.
            loading.ContinueWith(job=>{
                if(job.IsFaulted)Store.Log("discarded wallpaper: "+job.Exception.GetBaseException().GetType().Name);
                else job.Result.Dispose();
            },TaskScheduler.Default);
            loading=null;
        }
    }
    void Render() { foreach(var f in forms)f.SetFeedback(digits.Length,message); }
    IntPtr Keyboard(int code,IntPtr w,IntPtr l) {
        if(code<0||!locked||session==null||!session.IsSafe)return Native.CallNextHookEx(kh,code,w,l);
        var k=(Native.Kbd)Marshal.PtrToStructure(l,typeof(Native.Kbd));
        if((k.flags&0x12)!=0){Interlocked.Increment(ref injectedKeys);return Native.CallNextHookEx(kh,code,w,l);}
        Interlocked.Increment(ref physicalKeys);
        bool up=(k.flags&0x80)!=0;
        bool consumed=fade.Consume(k.vk,up,clock.ElapsedMilliseconds,shade);
        if(!up)SetShade(0);
        if(consumed)return new IntPtr(1);
        if((!up && k.vk!=13)||(up && k.vk==13)){uint v=k.vk; dispatch.BeginInvoke((Action)(()=>Key(v)));}
        return new IntPtr(1);
    }
    IntPtr Mouse(int code,IntPtr w,IntPtr l) {
        if(code<0||!locked||session==null||!session.IsSafe)return Native.CallNextHookEx(mh,code,w,l);
        var m=(Native.Mouse)Marshal.PtrToStructure(l,typeof(Native.Mouse));
        if((m.flags&3)!=0){Interlocked.Increment(ref injectedMouse);return Native.CallNextHookEx(mh,code,w,l);}
        Interlocked.Increment(ref physicalMouse);fade.Touch(clock.ElapsedMilliseconds);SetShade(0);return new IntPtr(1);
    }
    void Key(uint v) {
        if(!locked||checking)return;
        if(v==27){digits="";message="已清空；请输入密码";}
        else if(v==8){if(digits.Length>0)digits=digits.Substring(0,digits.Length-1);}
        else if(v==13){TryPassword(digits,null);return;}
        else if(digits.Length<32){if(v>=48&&v<=57)digits+=(char)v;else if(v>=96&&v<=105)digits+=(char)('0'+v-96);}
        Render();
    }
    void TryPassword(string p,Action<object> done) {
        if(checking){if(done!=null)done(new{ok=false,error="正在验证"});return;}
        if(DateTime.UtcNow<retry){message="尝试过多，请稍后再试";digits="";Render();if(done!=null)done(new{ok=false,error=message});return;}
        checking=true; message="正在验证…";Render();
        ThreadPool.QueueUserWorkItem(_=> { bool ok=false;string error="";try{ok=Store.Check(p);}catch(Exception ex){error=ex.Message;}
            if(stopping)return;
            try {
                dispatch.BeginInvoke((Action)(()=>{
                    if(stopping)return;
                    checking=false;digits="";
                    if(ok){
                        Store.Log(done==null?"physical keyboard password accepted":"IPC password accepted");
                        if(done!=null)done(new{ok=true,locked=false});
                        Stop();
                    } else {
                        fails++;
                        if(fails>=5)retry=DateTime.UtcNow.AddSeconds(Math.Min(30,5*(fails-4)));
                        message=error.Length>0?"密码记录异常，请通过系统安全选项恢复":"密码不正确，请重新输入";
                        Render();
                        if(done!=null)done(new{ok=false,error=message});
                    }
                }));
            } catch(InvalidOperationException){if(!stopping)throw;}
        });
    }
    object Status() {
        var windows=forms.Select(f=>{var b=Native.Bounds(f.Handle);uint affinity;bool a=Native.GetWindowDisplayAffinity(f.Handle,out affinity);long style=Native.GetWindowLongPtr(f.Handle,-20).ToInt64();return new{handle=f.Handle.ToInt64(),x=b.X,y=b.Y,width=b.Width,height=b.Height,visible=Native.IsWindowVisible(f.Handle),topmost=(style&8)!=0,clickThrough=(style&0x20)!=0,noActivate=(style&0x8000000)!=0,captureExcluded=a&&affinity==0x11};}).ToArray();
        var screens=Screen.AllScreens;bool covered=locked&&screens.Length==windows.Length&&screens.All(s=>windows.Any(w=>w.visible&&w.topmost&&w.x==s.Bounds.X&&w.y==s.Bounds.Y&&w.width==s.Bounds.Width&&w.height==s.Bounds.Height));
        return new {version=PluginVersion.Display,hiddenToolbarCount=toolbars.Count,shade=shade,cursorHideAccepted=pointer.Hidden,locked=locked,monitors=forms.Count,allCurtainsVisible=locked&&windows.All(w=>w.visible),coverageVerified=covered,monitorBounds=windows,wallpaperSha256=Curtain.WallpaperHash,wallpaperReady=wallpaper!=null&&forms.All(f=>wallpaper.Find(f.ClientSize)!=null),wallpaperFrameCount=wallpaper==null?0:wallpaper.Count,captureAffinity=locked&&windows.All(w=>w.captureExcluded)?"WDA_EXCLUDEFROMCAPTURE":"none",physicalInputBlocked=locked&&session!=null&&session.IsSafe,injectedInputAllowed=true,sessionNotificationsRegistered=session!=null&&session.Registered,systemSessionSafe=session!=null&&session.IsSafe,sessionMonitorHandle=session==null?0:session.Handle.ToInt64(),physicalKeyboardEvents=Interlocked.Read(ref physicalKeys),physicalMouseEvents=Interlocked.Read(ref physicalMouse),injectedKeyboardEvents=Interlocked.Read(ref injectedKeys),injectedMouseEvents=Interlocked.Read(ref injectedMouse),testAutoRelease=until!=DateTime.MaxValue,lastError=lastError};
    }
    void PipeLoop() {
        var acl=new PipeSecurity();acl.SetAccessRuleProtection(true,false);acl.AddAccessRule(new PipeAccessRule(WindowsIdentity.GetCurrent().User,PipeAccessRights.FullControl,AccessControlType.Allow));
        while(!stopping)try{using(var pipe=new NamedPipeServerStream(Store.Pipe,PipeDirection.InOut,1,PipeTransmissionMode.Byte,PipeOptions.Asynchronous,4096,4096,acl)){
            pipe.WaitForConnection();using(var r=new StreamReader(pipe,Encoding.UTF8,false,4096,true))using(var w=new StreamWriter(pipe,new UTF8Encoding(false),4096,true){AutoFlush=true}) {
                var read=r.ReadLineAsync();if(!read.Wait(3000))continue;string line=read.Result;if(line==null||line.Length>4096)continue;
                var q=Json.Read(line);object result=null;using(var done=new ManualResetEvent(false)){
                    dispatch.BeginInvoke((Action)(()=>{string cmd=Json.Str(q,"command");if(cmd=="status"){result=Status();done.Set();}
#if CURTAIN_TEST
                        else if(cmd=="unlock"){TryPassword(Json.Str(q,"password"),o=>{result=o;done.Set();});}
#endif
                        else{result=new{ok=false,error="未知命令"};done.Set();}}));
                    if(!done.WaitOne(10000))result=new{ok=false,error="UI timeout"};w.WriteLine(Json.Write(result));
                }
            }
        }}catch(Exception){if(!stopping)Thread.Sleep(100);}
    }
    void Cleanup() {
        locked=false;
        if(timer!=null){timer.Dispose();timer=null;}
        Microsoft.Win32.SystemEvents.DisplaySettingsChanged-=DisplayChanged;
        toolbars.Dispose();pointer.Dispose();
        if(kh!=IntPtr.Zero){Native.UnhookWindowsHookEx(kh);kh=IntPtr.Zero;}
        if(mh!=IntPtr.Zero){Native.UnhookWindowsHookEx(mh);mh=IntPtr.Zero;}
        if(session!=null){session.Dispose();session=null;}
        CloseCurtains();
    }
    void Stop(){if(stopping)return;Store.Log("guard stopping");stopping=true;Cleanup();System.Windows.Forms.Timer t=new System.Windows.Forms.Timer{Interval=300};t.Tick+=(s,e)=>{t.Dispose();ExitThread();};t.Start();}
    protected override void ExitThreadCore(){stopping=true;Cleanup();base.ExitThreadCore();}
}
static class Client {
    public static Dictionary<string,object> Request(object q,int wait=800,string pipeName=null) { using(var pipe=new NamedPipeClientStream(".",pipeName??Store.Pipe,PipeDirection.InOut,PipeOptions.Asynchronous)) { pipe.Connect(wait);using(var r=new StreamReader(pipe,Encoding.UTF8,false,4096,true))using(var w=new StreamWriter(pipe,new UTF8Encoding(false),4096,true){AutoFlush=true}){w.WriteLine(Json.Write(q));var t=r.ReadLineAsync();if(!t.Wait(12000))throw new TimeoutException("幕布未响应");return Json.Read(t.Result);} } }
    public static string GuardName { get { return "Local\\" + Store.Pipe + "-guard"; } }
    static bool HasGuard() {
        Mutex mutex;
        if(!Mutex.TryOpenExisting(GuardName,out mutex))return false;
        mutex.Dispose();
        return true;
    }
    public static object Status() {
        if(HasGuard()) {
            try {return Request(new{command="status"},2000);}
            catch(TimeoutException){}catch(IOException){}
            if(HasGuard())throw new InvalidOperationException("幕布进程仍在运行，但状态通道不可用；不能确认已解锁。");
        }
        return new{version=PluginVersion.Display,shade=0,locked=false,running=false};
    }
}
}
