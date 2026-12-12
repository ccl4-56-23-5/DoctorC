using System;
using System.Diagnostics;
using System.Reflection;
using System.Windows.Forms;
using LiteLaunchPrivacyCurtain;

// Compile with CURTAIN_TEST and /main:CurtainFixture. Use a disposable
// test profile initialized by verify.ps1. The target runs in its own process.
sealed class CurtainFixture {
    static int Target(){
        using(var form=new Form {Text="LiteLaunch Input Probe",Width=460,Height=160,StartPosition=FormStartPosition.CenterScreen})
        using(var field=new TextBox {AccessibleName="Probe",Left=24,Top=22,Width=360})
        using(var label=new Label {Text="Ready",Left=24,Top=63,Width=360})
        using(var timeout=new Timer {Interval=39000}){
            bool passed=false;
            field.TextChanged+=(s,e)=>{
                passed=field.Text=="probe42";
                label.Text=passed?"PASS probe42":"Received "+field.Text.Length+" characters";
                if(passed)timeout.Interval=2000;
            };
            form.Controls.Add(field);form.Controls.Add(label);
            timeout.Tick+=(s,e)=>form.Close();
            timeout.Start();
            Application.Run(form);
            return passed?0:1;
        }
    }
    [STAThread] static int Main(string[] args){
        if(String.IsNullOrEmpty(Environment.GetEnvironmentVariable("LITELAUNCH_CURTAIN_TEST_DATA")))return 2;
        Native.SetProcessDpiAwarenessContext(new IntPtr(-4));
        Application.EnableVisualStyles();
        if(args.Length>0)return Target();
        const BindingFlags flags=BindingFlags.NonPublic|BindingFlags.Instance;
        var guard=new Guard(40);
        var fade=(IdleFade)typeof(Guard).GetField("fade",flags).GetValue(guard);
        var pointer=(CurtainPointer)typeof(Guard).GetField("pointer",flags).GetValue(guard);
        bool observed=false,received=false;
        using(var target=Process.Start(Application.ExecutablePath,"target"))
        using(var timer=new Timer {Interval=200}){
            var clock=Stopwatch.StartNew();
            bool ready=false;
            timer.Tick+=(s,e)=>{
                if(!ready && clock.ElapsedMilliseconds>1200){fade.Touch(-60000);ready=true;}
                if(!ready)return;
                int shade=(int)typeof(Guard).GetField("shade",flags).GetValue(guard);
                if(shade==255 && pointer.Hidden)observed=true;
                if(target.HasExited){
                    received=target.ExitCode==0 && shade==255 && pointer.Hidden;
                    Console.WriteLine("Target exit="+target.ExitCode+" shade="+shade+" cursorHideAccepted="+pointer.Hidden);
                    timer.Stop();typeof(Guard).GetMethod("Stop",flags).Invoke(guard,null);
                }
            };
            timer.Start();Application.Run(guard);
        }
        Console.WriteLine("Observed="+observed+" received="+received+" restored="+!pointer.Hidden);
        return observed && received && !pointer.Hidden?0:1;
    }
}
