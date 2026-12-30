using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Reflection;
using System.Security.Cryptography;
using System.Threading;
using System.Windows.Forms;

namespace LiteLaunchPrivacyCurtain {
    static class EmbeddedArt {
        internal static Stream Open(string file) {
            var stream = Assembly.GetExecutingAssembly().GetManifestResourceStream(file);
            if (stream == null) throw new InvalidOperationException("缺少内嵌图像 " + file);
            return stream;
        }

        public static Image Load(string file) {
            using (var stream = Open(file))
            using (var image = Image.FromStream(stream))
                return new Bitmap(image);
        }

        public static string Hash(string file) {
            using (var stream = Open(file))
            using (var hash = SHA256.Create())
                return BitConverter.ToString(hash.ComputeHash(stream)).Replace("-", "");
        }
    }

    static class Program {
        [STAThread]
        static int Main(string[] args) {
            string mode = args.Length == 0 ? "--lock" : args[0];
            try {
                Native.SetProcessDpiAwarenessContext(new IntPtr(-4));
                Application.EnableVisualStyles();
                Application.SetCompatibleTextRenderingDefault(false);

                switch (mode) {
                    case "--status":
                        Console.WriteLine(Json.Write(Client.Status()));
                        return 0;
                    case "--guard":
#if CURTAIN_TEST
                        RunGuard(args.Length == 3 && args[1] == "--test-seconds"
                            ? Math.Max(1, Math.Min(5, int.Parse(args[2]))) : 5);
#else
                        RunGuard(0);
#endif
                        return 0;
                    case "--settings":
                        Store.ImportLegacy();
                        ShowSettings();
                        return 0;
                    case "--lock":
                        Store.ImportLegacy();
                        if (!Store.HasPassword && !ShowSettings()) return 0;
                        RunGuard(0);
                        return 0;
#if CURTAIN_TEST
                    case "--test-create-password":
                        return Store.ChangePassword(null, Console.ReadLine(), true) ? 0 : 3;
                    case "--test-change-password":
                        return Store.ChangePassword(Console.ReadLine(), Console.ReadLine(), false) ? 0 : 3;
                    case "--test-migrate-password":
                        Store.ImportLegacy();
                        return Store.Check(Console.ReadLine()) ? 0 : 3;
                    case "--settings-ui-test":
                        PasswordSettingsForm.VerifyUi(args[1]);
                        return 0;
                    case "--test-lock":
                        Store.ImportLegacy();
                        RunGuard(5);
                        return 0;
                    case "--test-unlock":
                        Console.WriteLine(Json.Write(Client.Request(new { command = "unlock", password = Console.ReadLine() })));
                        return 0;
#endif
                    default:
                        throw new ArgumentException("插件参数无效。");
                }
            } catch (Exception error) {
                if (mode == "--lock" || mode == "--settings")
                    MessageBox.Show(error.Message, "你看你马", MessageBoxButtons.OK, MessageBoxIcon.Warning);
                else Console.Error.WriteLine(error.Message);
                return 1;
            }
        }

        static bool IsLocked(Dictionary<string, object> state) {
            return state != null && state.ContainsKey("locked") && (bool)state["locked"];
        }

        static bool Acquire(Mutex mutex, int timeout) {
            try { return mutex.WaitOne(timeout); }
            catch (AbandonedMutexException) { return true; }
        }

        static void RunGuard(int seconds) {
#if CURTAIN_TEST
            if (seconds == 0) seconds = 5;
#endif
            // The host launches this process asynchronously. Start the message loop
            // here instead of probing an empty pipe and launching another CLR.
            using (var mutex = new Mutex(false, Client.GuardName)) {
                if (!Acquire(mutex, 0)) {
                    // A second click may race either initialization or shutdown.
                    // Only report success if the existing curtain confirms it.
                    try {
                        if (IsLocked(Client.Request(new { command="status" }, 2000))) return;
                    } catch (TimeoutException) { }
                      catch (IOException) { }
                    if (!Acquire(mutex, 1000))
                        throw new InvalidOperationException("已有幕布进程，但无法确认其状态。");
                }
                try {
                    using (var guard = new Guard(seconds)) Application.Run(guard);
                } finally { mutex.ReleaseMutex(); }
            }
        }

        static bool ShowSettings() {
            bool created;
            using (var mutex = new Mutex(true, "Local\\" + Store.Pipe + "-settings", out created)) {
                if (!created) return false;
                if (IsLocked(Client.Status() as Dictionary<string, object>))
                    throw new InvalidOperationException("请先输入密码解锁，再修改密码。");
                using (var form = new PasswordSettingsForm(!Store.HasPassword)) form.ShowDialog();
                return Store.HasPassword;
            }
        }
    }
}
