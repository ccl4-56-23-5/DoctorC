package local.bookdoctorc;

import android.view.Gravity;
import android.widget.*;

final class DanmakuOptions {
    static TextView button(MainActivity a,ShelfUi ui){
        TextView v=ui.text("弹幕",14,DesignHome.podcast(ui.dark).accent(),true);
        v.setGravity(Gravity.CENTER);

        v.setContentDescription("内嵌弹幕设置");
        v.setOnClickListener(anchor->show(a,ui));
        Transitions.attachPress(v,.94f);
        return v;
    }

    private static void show(MainActivity a,ShelfUi ui){
        var prefs=a.getSharedPreferences("embedded_comments",0);
        LinearLayout panel=ui.column();
        var colors=DesignHome.podcast(ui.dark);
        var tint=android.content.res.ColorStateList.valueOf(colors.accent());
        int gap=ui.dp(22);
        LinearLayout header=ui.row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(ui.text("弹幕设置",22,colors.ink(),true),new LinearLayout.LayoutParams(0,-2,1));
        android.app.Dialog dialog=new android.app.Dialog(a);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        TextView done=ui.text("完成",15,colors.accent(),true);
        done.setGravity(Gravity.CENTER);
        done.setOnClickListener(v->dialog.dismiss());
        header.addView(done,new LinearLayout.LayoutParams(ui.dp(56),ui.dp(48)));
        panel.addView(header);
        ui.spacer(panel,8);
        panel.setPadding(gap,ui.dp(14),gap,gap);
        Switch enabled=new Switch(a);
        enabled.setText("内嵌弹幕");
        enabled.setTextColor(colors.ink());
        enabled.setTextSize(16);
        enabled.setPadding(ui.dp(14),0,ui.dp(14),0);
        enabled.setBackground(ui.rounded(colors.selected(),16));
        enabled.setTrackTintList(new android.content.res.ColorStateList(
            new int[][]{{android.R.attr.state_checked},{}},new int[]{colors.accent(),colors.muted()}));
        enabled.setThumbTintList(android.content.res.ColorStateList.valueOf(0xffffffff));
        enabled.setChecked(prefs.getBoolean("enabled",false));
        enabled.setOnCheckedChangeListener((v,on)->prefs.edit().putBoolean("enabled",on).apply());
        enabled.setMinHeight(ui.dp(48));
        panel.addView(enabled,new LinearLayout.LayoutParams(-1,ui.dp(54)));
        String[] names={"显示区域","字体大小","透明度","屏蔽等级"};
        String[] keys={"area","size","transparency","level"},units={"%","sp","%"," 级"};
        int[] min={10,10,0,0},max={100,40,100,10},defaults={50,18,20,0};
        for(int i=0;i<4;i++){
            final int n=i;
            ui.spacer(panel,14);
            LinearLayout row=ui.row();
            row.addView(ui.text(names[n],15,colors.ink(),true),new LinearLayout.LayoutParams(0,-2,1));
            TextView label=ui.text("",14,colors.accent(),true);
            row.addView(label);
            panel.addView(row);
            SeekBar slider=new SeekBar(a);
            slider.setThumbTintList(tint);slider.setProgressTintList(tint);
            slider.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(colors.rule()));
            slider.setContentDescription(names[i]);
            slider.setMin(min[i]);slider.setMax(max[i]);
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onStartTrackingTouch(SeekBar s){}
                public void onStopTrackingTouch(SeekBar s){}
                public void onProgressChanged(SeekBar s,int p,boolean user){
                    label.setText(a.getString(R.string.comment_value,p,units[n]));
                    if(user)prefs.edit().putInt(keys[n],p).apply();
                }
            });
            slider.setProgress(prefs.getInt(keys[i],defaults[i]));
            label.setText(a.getString(R.string.comment_value,slider.getProgress(),units[i]));
            panel.addView(slider,new LinearLayout.LayoutParams(-1,ui.dp(44)));
        }
        TextView hint=ui.text("",13,colors.muted(),false);
        hint.setText(a.getString(R.string.comment_status,ClmPlayback.get(a).getCommentStatus()));
        panel.addView(hint);
        ScrollView scroll=new GentleEdge.Scroll(a);scroll.addView(panel);
        dialog.setContentView(scroll);
        var window=dialog.getWindow();
        window.setBackgroundDrawable(ui.rounded(colors.canvas(),24));
        boolean wide=a.getResources().getConfiguration().screenWidthDp>=600;
        window.setGravity(wide?Gravity.END|Gravity.CENTER_VERTICAL:Gravity.BOTTOM);
        window.setDimAmount(.4f);
        dialog.setCanceledOnTouchOutside(true);
        dialog.show();
        window.setLayout(Math.min(ui.dp(390),a.getResources().getDisplayMetrics().widthPixels-ui.dp(24)),-2);
        var attrs=window.getAttributes();
        if(wide)attrs.x=ui.dp(14);else attrs.y=ui.dp(12);
        window.setAttributes(attrs);
        panel.setAlpha(0f);
        panel.setTranslationY(ui.dp(16));
        panel.animate().alpha(1).translationY(0).setDuration(260).setInterpolator(Transitions.EASE).start();
    }
}
