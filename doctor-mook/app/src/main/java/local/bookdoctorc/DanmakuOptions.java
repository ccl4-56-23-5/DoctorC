package local.bookdoctorc;

import android.view.Gravity;
import android.widget.*;

final class DanmakuOptions {
    static TextView button(MainActivity a,ShelfUi ui){
        TextView v=ui.text("弹幕",14,0xffeef4ff,true);
        v.setGravity(Gravity.CENTER);
        v.setBackground(ui.rounded(0x99101620,22));
        v.setContentDescription("内嵌弹幕设置");
        v.setOnClickListener(anchor->show(a,ui));
        Transitions.attachPress(v,.94f);
        return v;
    }

    private static void show(MainActivity a,ShelfUi ui){
        var prefs=a.getSharedPreferences("embedded_comments",0);
        LinearLayout panel=ui.column();
        int gap=ui.dp(20);
        panel.setPadding(gap,ui.dp(8),gap,gap);
        Switch enabled=new Switch(a);
        enabled.setText("内嵌弹幕");
        enabled.setChecked(prefs.getBoolean("enabled",false));
        enabled.setOnCheckedChangeListener((v,on)->prefs.edit().putBoolean("enabled",on).apply());
        enabled.setMinHeight(ui.dp(48));
        panel.addView(enabled);
        String[] names={"显示区域","字体大小","透明度","屏蔽等级"};
        String[] keys={"area","size","transparency","level"},units={"%","sp","%"," 级"};
        int[] min={10,10,0,0},max={100,40,100,10},defaults={50,18,20,0};
        for(int i=0;i<4;i++){
            final int n=i;
            TextView label=new TextView(a);
            panel.addView(label);
            SeekBar slider=new SeekBar(a);
            slider.setContentDescription(names[i]);
            slider.setMin(min[i]);slider.setMax(max[i]);
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onStartTrackingTouch(SeekBar s){}
                public void onStopTrackingTouch(SeekBar s){}
                public void onProgressChanged(SeekBar s,int p,boolean user){
                    label.setText(names[n]+"     "+p+units[n]);
                    if(user)prefs.edit().putInt(keys[n],p).apply();
                }
            });
            slider.setProgress(prefs.getInt(keys[i],defaults[i]));
            label.setText(names[i]+"     "+slider.getProgress()+units[i]);
            panel.addView(slider,new LinearLayout.LayoutParams(-1,ui.dp(44)));
        }
        TextView hint=new TextView(a);
        hint.setText(ClmPlayback.get(a).getCommentStatus()+"\n屏蔽等级越高，仅保留权重更高的弹幕。");
        panel.addView(hint);
        ScrollView scroll=new GentleEdge.Scroll(a);scroll.addView(panel);
        new android.app.AlertDialog.Builder(a).setTitle("弹幕设置").setView(scroll).setPositiveButton("完成",null).show();
    }
}
