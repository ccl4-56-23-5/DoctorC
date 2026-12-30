// Appended only to disposable instrumented plugin sources by measure-startup.ps1.
#if CURTAIN_TEST
namespace LiteLaunchPrivacyCurtain {
    static class StartupProbe {
        static readonly HashSet<Curtain> drawn = new HashSet<Curtain>();
        static readonly HashSet<Curtain> finished = new HashSet<Curtain>();
        static int screens;
        static long start, entry, first, ready, typed, wall, release;
        static Action testInput;
        static string result;
        static string Env(string name) { return Environment.GetEnvironmentVariable("MIDDY_QA_" + name); }
        internal static void Start(string mode, long now) {
            result=Env("RESULT");
            if(String.IsNullOrEmpty(result) || String.IsNullOrEmpty(Environment.GetEnvironmentVariable("LITELAUNCH_CURTAIN_TEST_DATA")))
                Environment.Exit(90);
            if(mode=="--test-create-password")return;
            start=long.Parse(Env("QPC"));
            // An old --lock spawns --guard. Carry the original entry timestamp
            // into the child; both processes share the same QPC time base.
            if(mode=="--lock")Environment.SetEnvironmentVariable("MIDDY_QA_ENTRY",now.ToString());
            entry=long.Parse(Env("ENTRY"));
        }
        internal static void Prepare() { screens=Screen.AllScreens.Length; }
        internal static void Arm(Action input) {
            testInput=input;
            TryInput();
        }
        internal static void Painted(Curtain form,bool wallpaper) {
            long now=Stopwatch.GetTimestamp();
            if(form.Bounds.IntersectsWith(SystemInformation.VirtualScreen))Environment.Exit(91);
            if(drawn.Add(form) && drawn.Count==screens)first=now;
            if(wallpaper && finished.Add(form) && finished.Count==screens)wall=now;
            TryInput();
            WriteIfReady();
        }
        static void TryInput() {
            if(testInput==null || first==0 || ready!=0)return;
            ready=Stopwatch.GetTimestamp();
            testInput();
            typed=Stopwatch.GetTimestamp();
            WriteIfReady();
        }
        static double Ms(long value) {return Math.Round((value-start)*1000.0/Stopwatch.Frequency,3);}
        static void WriteIfReady() {
            if(typed==0 || wall==0 || release!=0)return;
            release=Stopwatch.GetTimestamp()+Stopwatch.Frequency;
            var data=new {
                pluginMainMs=Ms(entry), firstAllMs=Ms(first), inputReadyMs=Ms(ready),
                firstDigitDrawnMs=Ms(typed), wallpaperAllMs=Ms(wall),
                sizes=drawn.Select(f=>f.ClientSize.Width+"x"+f.ClientSize.Height).ToArray(),
                pid=Process.GetCurrentProcess().Id
            };
            File.WriteAllText(result+".tmp",Json.Write(data));
            File.Move(result+".tmp",result);
        }
        internal static bool Finished { get {return release!=0 && Stopwatch.GetTimestamp()>=release;} }
        internal static void Error(Exception ex) {
            File.WriteAllText(result+".error",ex.ToString());
        }
    }
}
#endif
