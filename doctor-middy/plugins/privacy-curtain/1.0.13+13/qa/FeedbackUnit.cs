using System;
using System.Collections;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Runtime.Serialization;
using System.Windows.Forms;

// Run against an x64 build, with --benchmark for a timing-only comparison
// against older versions. No desktop hooks, pipe, password profile or Enter.
static class FeedbackUnit {
    [DllImport("user32.dll")] static extern bool SetProcessDpiAwarenessContext(IntPtr context);
    const BindingFlags Instance = BindingFlags.NonPublic|BindingFlags.Public|BindingFlags.Instance;
    static void Check(bool ok,string reason) {
        if(!ok)throw new InvalidOperationException(reason);
    }

    static void Paint(Form form,Bitmap image,Rectangle region) {
        using(var graphics=Graphics.FromImage(image)) {
            graphics.SetClip(region);
            using(var e=new PaintEventArgs(graphics,region))
                form.GetType().GetMethod("OnPaint",Instance).Invoke(form,new object[]{e});
        }
    }
    static int CountDots(Bitmap image,int row) {
        int count=0;
        bool previous=false;
        for(int x=0;x<image.Width;x++) {
            bool dark=image.GetPixel(x,row).R<150;
            if(dark&&!previous)count++;
            previous=dark;
        }
        return count;
    }
    static void CheckPixels(Type curtain,Size size) {
        var cache=curtain.Assembly.GetType("LiteLaunchPrivacyCurtain.WallpaperSet",true);
        using(var wallpaper=(IDisposable)cache.GetMethod("Build").Invoke(null,new object[]{new[]{size,size}}))
        using(var form=(Form)Activator.CreateInstance(curtain,new Rectangle(Point.Empty,size)))
        using(var image=new Bitmap(form.ClientSize.Width,form.ClientSize.Height))
        using(var full=new Bitmap(image.Width,image.Height)) {
            var feedback=curtain.GetMethod("SetFeedback");
            var bounds=(Rectangle)curtain.GetProperty("FeedbackBounds",Instance).GetValue(form,null);
            var scale=(float)curtain.GetProperty("PanelScale",Instance).GetValue(form,null);
            var shade=curtain.GetField("Shade");
            Check((int)cache.GetProperty("Count").GetValue(wallpaper,null)==1,"identical sizes must share one frame");
            Paint(form,image,form.ClientRectangle);
            Check(image.GetPixel(image.Width/2,image.Height/2).ToArgb()==form.BackColor.ToArgb(),"opaque first frame");
            foreach(int n in new[]{1,2,24,25,31,32,31,1,0}) {
                feedback.Invoke(form,new object[]{n,n==0?"已清空":"输入测试"});
                if(n==24) {
                    shade.SetValue(form,255);
                    var frame=cache.GetMethod("Find").Invoke(wallpaper,new object[]{size});
                    curtain.GetMethod("SetBackdrop").Invoke(form,new[]{frame});
                    Paint(form,image,form.ClientRectangle);
                    Check(image.GetPixel(image.Width/2,image.Height/2).ToArgb()==Color.Black.ToArgb(),"blackout during wallpaper handoff");
                    shade.SetValue(form,0);
                    Paint(form,image,form.ClientRectangle);
                    Check(image.GetPixel(image.Width/2,image.Height/2).ToArgb()!=form.BackColor.ToArgb(),"wallpaper displayed");
                }
                Paint(form,image,bounds);
                Paint(form,full,form.ClientRectangle);
                for(int y=bounds.Top-1;y<=bounds.Bottom;y++)
                    for(int x=bounds.Left-1;x<=bounds.Right;x++)
                        Check(image.GetPixel(x,y)==full.GetPixel(x,y),"partial render mismatch");
                if(n>0) {
                    using(var strip=image.Clone(bounds,image.PixelFormat))
                        Check(CountDots(strip,(int)Math.Round(image.Height-115*scale)-bounds.Top)==n,"wrong dot count "+n);
                }
            }
            shade.SetValue(form,255);
            Paint(form,image,form.ClientRectangle);
            Check(image.GetPixel(image.Width/2,image.Height/2).ToArgb()==Color.Black.ToArgb(),"blackout");
            shade.SetValue(form,0);
            Paint(form,image,form.ClientRectangle);
            Check(image.GetPixel(image.Width/2,image.Height/2)==full.GetPixel(image.Width/2,image.Height/2),"wake");
        }
    }
    [STAThread] static int Main(string[] args) {
        try {
            SetProcessDpiAwarenessContext(new IntPtr(-4));
            Application.EnableVisualStyles();
            var assembly=Assembly.LoadFrom(args[0]);
            var guardType=assembly.GetType("LiteLaunchPrivacyCurtain.Guard",true);
            var curtain=assembly.GetType("LiteLaunchPrivacyCurtain.Curtain",true);
            if(args.Length>1 && args[1]=="--pixels-only") {
                CheckPixels(curtain,new Size(1280,720));
                CheckPixels(curtain,new Size(493,321));
                return 0;
            }
            // Skip Guard's real session monitor and input hooks. Only these fields
            // are needed for the UI callback Key and the subsequent Render.
            var guard=FormatterServices.GetUninitializedObject(guardType);
            var list=guardType.GetField("forms",Instance);
            var forms=(IList)Activator.CreateInstance(list.FieldType);
            list.SetValue(guard,forms);
            guardType.GetField("locked",Instance).SetValue(guard,true);
            guardType.GetField("digits",Instance).SetValue(guard,"");
            guardType.GetField("message",Instance).SetValue(guard,"直接输入密码，按 Enter 解锁");
            var key=(Action<uint>)Delegate.CreateDelegate(typeof(Action<uint>),guard,guardType.GetMethod("Key",Instance));
            int paints=0;
            long area=0,total=0;
            IDisposable wallpaper=null;
            try {
                foreach(var screen in Screen.AllScreens) {
                    var rect=new Rectangle(SystemInformation.VirtualScreen.Right+200,0,screen.Bounds.Width,screen.Bounds.Height);
                    var f=(Form)Activator.CreateInstance(curtain,rect);
                    f.TopMost=false;
                    forms.Add(f);
                    curtain.GetMethod("VerifyAffinity").Invoke(f,null);
                    f.Show();
                    f.Update();
                    Check(!f.Bounds.IntersectsWith(SystemInformation.VirtualScreen),"probe must be offscreen");
                    total+=f.ClientSize.Width*f.ClientSize.Height;
                    f.Paint+=(s,e)=>{paints++;area+=e.ClipRectangle.Width*e.ClipRectangle.Height;};
                    Console.WriteLine("Window {0}, DPI {1}",f.ClientSize,f.DeviceDpi);
                }
                var cache=assembly.GetType("LiteLaunchPrivacyCurtain.WallpaperSet");
                if(cache!=null) {
                    var sizes=new List<Size>();
                    foreach(Form f in forms)sizes.Add(f.ClientSize);
                    wallpaper=(IDisposable)cache.GetMethod("Build").Invoke(null,new object[]{sizes.ToArray()});
                    foreach(Form f in forms) {
                        var frame=cache.GetMethod("Find").Invoke(wallpaper,new object[]{f.ClientSize});
                        curtain.GetMethod("SetBackdrop").Invoke(f,new[]{frame});
                        f.Update();
                    }
                }
                var clock=new Stopwatch();
                var times=new List<double>();
                bool benchmark=args.Length>1 && args[1]=="--benchmark";
                for(int round=0;round<3;round++) {
                    foreach(uint vk in new uint[]{49,98,51,100,53,102,8,103,56,27}) {
                        paints=0;area=0;
                        clock.Restart();
                        key(vk);
                        if(benchmark)foreach(Form f in forms)f.Update();
                        clock.Stop();
                        Check(paints==forms.Count,"one synchronous paint per screen");
                        if(!benchmark)Check(area>0 && area<total,"feedback must only invalidate a subregion");
                        times.Add(clock.Elapsed.TotalMilliseconds);
                    }
                }
                double first=times[0];
                times.Sort();
                Console.WriteLine("N={0} first={1:F3} median={2:F3} p95={3:F3} ms, last paint {4}/{5} pixels",
                    times.Count,first,(times[14]+times[15])/2,times[28],area,total);
                if(!benchmark) {
                    var count=curtain.GetField("digitCount",Instance);
                    for(int n=1;n<=32;n++) {
                        key(n%2==0?48u:96u);
                        foreach(Form f in forms)Check((int)count.GetValue(f)==n,"input sequence");
                    }
                    paints=0;
                    key(49);key(65);
                    Check(paints==0,"invalid or excess key repainted");
                    key(8);
                    foreach(Form f in forms)Check((int)count.GetValue(f)==31,"backspace");
                    key(27);
                    foreach(Form f in forms)Check((int)count.GetValue(f)==0,"escape");
                    CheckPixels(curtain,new Size(1280,720));
                    CheckPixels(curtain,new Size(493,321));
                }
            } finally {foreach(Form f in forms)f.Dispose();if(wallpaper!=null)wallpaper.Dispose();}
            return 0;
        } catch(Exception error) {Console.Error.WriteLine(error);return 1;}
    }
}
