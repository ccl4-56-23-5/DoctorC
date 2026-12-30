using System;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Security.Principal;
using System.Text;
using System.Threading;

namespace LiteLaunchPrivacyCurtain {
    static class Store {
        static readonly string Local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
#if CURTAIN_TEST
        public static readonly string Root = Path.GetFullPath(Environment.GetEnvironmentVariable("LITELAUNCH_CURTAIN_TEST_DATA")
            ?? Path.Combine(Local, "MiddyDoctorC", "PrivacyCurtain"));
        static readonly string Legacy = Path.GetFullPath(Environment.GetEnvironmentVariable("LITELAUNCH_CURTAIN_TEST_LEGACY")
            ?? Path.Combine(Local, "CodexPrivacyCurtain", "data"));
#else
        public static readonly string Root = Path.Combine(Local, "MiddyDoctorC", "PrivacyCurtain");
        static readonly string Legacy = Path.Combine(Local, "CodexPrivacyCurtain", "data");
#endif
        const int Iterations = 180000;
        static readonly string PasswordFile = Path.Combine(Root, "password.dpapi");
        public static readonly string Pipe = GetPipeName();
        public static bool HasPassword { get { return File.Exists(PasswordFile); } }

        static string GetPipeName() {
            using (var hash = SHA256.Create())
                return "LiteLaunchPrivacyCurtain-" + BitConverter.ToString(hash.ComputeHash(
                    Encoding.UTF8.GetBytes(Root + WindowsIdentity.GetCurrent().User.Value))).Replace("-", "").Substring(0, 24);
        }

        public static bool Valid(string password) {
            return password != null && password.Length >= 6 && password.Length <= 32
                && password.All(c => c >= '0' && c <= '9');
        }

        public static void ImportLegacy() {
            string legacyFile = Path.Combine(Legacy, "password.dpapi");
            if (HasPassword || !File.Exists(legacyFile)) return;
            WithPasswordLock(() => {
                if (HasPassword) return false;
                byte[] encrypted = File.ReadAllBytes(legacyFile);
                Decode(encrypted);
                WriteRecord(encrypted);
                return true;
            });
        }

        public static void RequirePassword() {
            if (!HasPassword) throw new InvalidOperationException("请先设置解锁密码。");
            Decode(File.ReadAllBytes(PasswordFile));
        }

        public static bool ChangePassword(string current, string replacement, bool firstSetup) {
            if (!Valid(replacement)) throw new ArgumentException("密码须为6–32位数字。");
            return WithPasswordLock(() => {
                if (firstSetup ? HasPassword : !HasPassword || !Check(current)) return false;
                var salt = new byte[24];
                using (var random = RandomNumberGenerator.Create()) random.GetBytes(salt);
                byte[] hash = Derive(replacement, salt, Iterations);
                byte[] raw = Encoding.UTF8.GetBytes(Json.Write(new {
                    salt = Convert.ToBase64String(salt), hash = Convert.ToBase64String(hash), iterations = Iterations
                }));
                WriteRecord(ProtectedData.Protect(raw, null, DataProtectionScope.CurrentUser));
                return true;
            });
        }

        public static bool Check(string password) {
            if (!Valid(password) || !HasPassword) return false;
            var record = Decode(File.ReadAllBytes(PasswordFile));
            byte[] actual = Derive(password, record.Salt, record.Iterations);
            int difference = 0;
            for (int i = 0; i < record.Hash.Length; i++) difference |= actual[i] ^ record.Hash[i];
            return difference == 0;
        }

        static byte[] Derive(string password, byte[] salt, int iterations) {
            using (var key = new Rfc2898DeriveBytes(password, salt, iterations, HashAlgorithmName.SHA256))
                return key.GetBytes(32);
        }

        static PasswordRecord Decode(byte[] encrypted) {
            var document = Json.Read(Encoding.UTF8.GetString(ProtectedData.Unprotect(
                encrypted, null, DataProtectionScope.CurrentUser)));
            var record = new PasswordRecord {
                Salt = Convert.FromBase64String(Json.Str(document, "salt")),
                Hash = Convert.FromBase64String(Json.Str(document, "hash")),
                Iterations = Convert.ToInt32(document["iterations"])
            };
            if (record.Salt.Length != 24 || record.Hash.Length != 32 || record.Iterations != Iterations)
                throw new InvalidDataException("密码记录的格式不受支持。");
            return record;
        }

        static bool WithPasswordLock(Func<bool> update) {
            using (var mutex = new Mutex(false, "Local\\" + Pipe + "-password")) {
                bool acquired;
                try { acquired = mutex.WaitOne(5000); }
                catch (AbandonedMutexException) { acquired = true; }
                if (!acquired) throw new TimeoutException("另一个窗口正在保存密码。");
                try { return update(); }
                finally { mutex.ReleaseMutex(); }
            }
        }

        static void WriteRecord(byte[] protectedBytes) {
            Directory.CreateDirectory(Root);
            string temporary = PasswordFile + "." + Guid.NewGuid().ToString("N") + ".tmp";
            try {
                File.WriteAllBytes(temporary, protectedBytes);
                if (HasPassword) File.Replace(temporary, PasswordFile, null);
                else File.Move(temporary, PasswordFile);
            } finally {
                if (File.Exists(temporary)) File.Delete(temporary);
            }
        }

        public static void Log(string message) {
            try {
                Directory.CreateDirectory(Root);
                File.AppendAllText(Path.Combine(Root, "lifecycle.log"), DateTime.Now.ToString("o") + " " + message + Environment.NewLine);
            } catch (IOException) { }
              catch (UnauthorizedAccessException) { }
        }

        sealed class PasswordRecord {
            public byte[] Salt;
            public byte[] Hash;
            public int Iterations;
        }
    }
}
