using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text;

namespace LiteLaunchPrivacyCurtain {
    sealed class ToolbarGuard : IDisposable {
        [DllImport("user32.dll", CharSet=CharSet.Unicode)]
        static extern IntPtr FindWindowEx(IntPtr parent, IntPtr after, string cls, string title);
        [DllImport("user32.dll")]
        static extern uint GetWindowThreadProcessId(IntPtr window, out int pid);
        [DllImport("user32.dll", CharSet=CharSet.Unicode)]
        static extern int GetClassName(IntPtr window, StringBuilder name, int size);
        [DllImport("user32.dll")]
        static extern bool ShowWindowAsync(IntPtr window, int command);

        const string StatusBar = "wetype.statusbar.window";
        readonly Dictionary<IntPtr,int> hidden = new Dictionary<IntPtr,int>();
        public int Count { get { return hidden.Count; } }

        public void Check() {
            IntPtr window = IntPtr.Zero;
            for(int i=0;i<32;i++) {
                window = FindWindowEx(IntPtr.Zero,window,StatusBar,null);
                if(window==IntPtr.Zero) break;
                if(!Native.IsWindowVisible(window)) continue;
                int pid;
                if(GetWindowThreadProcessId(window,out pid)==0) continue;
                try {
                    using(var owner=Process.GetProcessById(pid)) {
                        if(!owner.ProcessName.StartsWith("wetype_",StringComparison.OrdinalIgnoreCase)) continue;
                    }
                } catch(ArgumentException) { continue; }
                  catch(InvalidOperationException) { continue; }
                  catch(System.ComponentModel.Win32Exception) { continue; }
                if(ShowWindowAsync(window,0)) hidden[window]=pid;
            }
        }

        public void Dispose() {
            foreach(var item in hidden) {
                int pid;
                var name=new StringBuilder(128);
                if(GetWindowThreadProcessId(item.Key,out pid)!=0 && pid==item.Value &&
                   GetClassName(item.Key,name,name.Capacity)>0 && name.ToString()==StatusBar)
                    ShowWindowAsync(item.Key,8); // SW_SHOWNA, ordered after pending hides.
            }
            hidden.Clear();
        }
    }
}
