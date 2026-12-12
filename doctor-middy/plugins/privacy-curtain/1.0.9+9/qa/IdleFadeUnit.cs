using System;
using LiteLaunchPrivacyCurtain;
class FadeTests {
    static void Check(bool pass) { if(!pass)throw new Exception("Idle fade regression"); }
    static void Main() {
        var f=new IdleFade();
        Check(f.Shade(0)==0 && f.Shade(15000)==16 && f.Shade(30000)==64 && f.Shade(45000)==143);
        Check(f.Shade(60000)==255 && f.Shade(long.MaxValue)==255);
        for(int t=1;t<=61000;t++) Check(f.Shade(t)>=f.Shade(t-1));
        Check(!f.Consume(49,false,53665,204));
        Check(!f.Consume(49,true,53666,0));
        foreach(uint key in new uint[]{49,97,13,8,27,32}){
            f=new IdleFade();
            Check(f.Consume(key,false,54000,205));
            Check(f.Shade(54000)==0);
            Check(f.Consume(key,false,54100,0));
            Check(f.Consume(key,true,54200,0));
            Check(!f.Consume(key,false,54300,0));
            Check(!f.Consume(key,true,54400,0));
        }
        f=new IdleFade();
        Check(f.Consume(13,false,61000,0) && f.Consume(13,true,61100,0));
        f.Touch(130000);
        Check(f.Shade(130000)==0 && !f.Consume(50,false,130003,0));
        Console.WriteLine("PASS idle curve, threshold, wake press/repeat/release, mouse reset");
    }
}
