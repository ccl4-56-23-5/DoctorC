package local.bookdoctorc;

import android.app.Dialog;
import android.content.SharedPreferences;
import android.view.*;
import android.widget.*;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import static android.view.ViewGroup.LayoutParams.*;

final class CloudForm {
    private final MainActivity a;
    private final ShelfUi ui;
    private final SharedPreferences store;
    private final Library library;
    private final DesignHome.Palette colors;
    private final LinearLayout form;
    private final Dialog dialog;

    CloudForm(MainActivity a,ShelfUi ui,SharedPreferences store,Library library){
        this.a=a;this.ui=ui;this.store=store;this.library=library;
        colors=DesignHome.profile(ui.dark);
        form=ui.column();
        dialog=new Dialog(a);
    }
    private TextView action(String name,boolean primary){
        TextView button=ui.text(name,15,primary?colors.paper():colors.accent(),true);
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(ui.dp(48));
        button.setPadding(ui.dp(12),0,ui.dp(12),0);
        button.setBackground(ContinuousShape.card(primary?colors.accent():colors.selected(),ui.dp(18)));
        Transitions.attachPress(button,.96f);
        return button;
    }
    private EditText field(String title,String hint,int type){
        ui.spacer(form,14);
        form.addView(ui.text(title,14,colors.ink(),true));
        ui.spacer(form,6);
        LinearLayout row=ui.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(ContinuousShape.card(colors.canvas(),ui.dp(16)));
        EditText input=new EditText(a);
        input.setSingleLine();
        input.setInputType(type);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        input.setBackground(null);
        input.setPadding(ui.dp(14),0,ui.dp(10),0);
        input.setHint(hint);
        input.setTextSize(15);
        input.setTextColor(colors.ink());
        input.setHintTextColor(colors.muted());
        input.setContentDescription(title);
        row.addView(input,new LinearLayout.LayoutParams(0,ui.dp(50),1));
        form.addView(row,MATCH_PARENT,WRAP_CONTENT);
        if(type==129){
            TextView toggle=action("查看",false);
            row.addView(toggle);
            toggle.setOnClickListener(v->{
                boolean reveal=input.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod;
                int end=input.getSelectionEnd();
                input.setTransformationMethod(reveal?null:android.text.method.PasswordTransformationMethod.getInstance());
                input.setSelection(Math.max(0,end));
                toggle.setText(reveal?"隐藏":"查看");
            });
        }
        return input;
    }
    void show(){
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window window=dialog.getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        window.setBackgroundDrawable(ContinuousShape.card(colors.paper(),ui.dp(28)));
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        ScrollView scroll=new ScrollView(a);
        scroll.addView(form);
        int pad=ui.dp(22);
        form.setPadding(pad,pad,pad,pad);
        form.setFocusableInTouchMode(true);
        form.addView(ui.text("坚果云同步",23,colors.ink(),true));
        ui.spacer(form,6);
        form.addView(ui.text(store.contains("day")?"上次成功  "+store.getString("day",""):"仅同步阅读、音乐与播客记录",14,colors.muted(),false));
        EditText user=field("邮箱","坚果云账号",33);
        EditText password=field("应用密码","在坚果云安全选项中生成",129);
        EditText folder=field("同步文件夹","根目录下的文件夹名",1);
        folder.setText(store.getString("draftFolder",store.getString("folder","mook")));
        String sealed=store.getString("draft",store.getString("token",null));
        if(sealed!=null)try{
            String basic=RecordCloud.crypt(sealed,false);
            String[] pair=new String(Base64.decode(basic.substring(6),2),StandardCharsets.UTF_8).split(":",2);
            user.setText(pair[0]);password.setText(pair[1]);
        }catch(Exception e){a.toast("无法读取本机凭据，请重新输入");}
        ui.spacer(form,8);
        form.addView(ui.text("只填一级目录名，缺失时自动创建。同步成功后每天首次打开自动同步，云端记录为明文。",13,colors.muted(),false));
        ui.spacer(form,18);
        LinearLayout buttons=ui.row();
        TextView cancel=action("取消",false), submit=action("开始同步",true);
        buttons.addView(cancel,new LinearLayout.LayoutParams(0,WRAP_CONTENT,1));
        buttons.addView(new Space(a),ui.dp(10),1);
        buttons.addView(submit,new LinearLayout.LayoutParams(0,WRAP_CONTENT,2));
        form.addView(buttons,MATCH_PARENT,WRAP_CONTENT);
        cancel.setOnClickListener(v->dialog.dismiss());
        submit.setOnClickListener(v->{
            if(RecordCloud.running.get()){a.toast("记录正在同步");return;}
            String mail=user.getText().toString().trim(),key=password.getText().toString().trim();
            String name=folder.getText().toString().trim();
            if(!android.util.Patterns.EMAIL_ADDRESS.matcher(mail).matches()){user.setError("请填写完整邮箱");return;}
            if(key.isEmpty()){password.setError("请输入应用密码");return;}
            if(!RecordCloud.validFolder(name)){folder.setError("请填写一级文件夹名，例如mook");return;}
            String auth="Basic "+Base64.encodeToString((mail+":"+key).getBytes(StandardCharsets.UTF_8),2);
            dialog.dismiss();
            RecordCloud.launch(a,library,store,auth,name);
        });
        if(sealed!=null){
            TextView forget=ui.text(store.contains("token")?"解除绑定并清除配置":"清除本机配置",14,colors.accent(),true);
            forget.setGravity(Gravity.CENTER);
            form.addView(forget,MATCH_PARENT,ui.dp(48));
            forget.setOnClickListener(v->{
                if(RecordCloud.running.get()){a.toast("记录正在同步");return;}
                store.edit().remove("token").remove("day").remove("folder").remove("draft").remove("draftFolder").apply();
                dialog.dismiss();a.toast("已清除本机配置，云端记录保留");
            });
        }
        dialog.setContentView(scroll);
        window.setLayout(Math.min(ui.dp(430),a.getResources().getDisplayMetrics().widthPixels-ui.dp(36)),WRAP_CONTENT);
        dialog.show();
    }
}
