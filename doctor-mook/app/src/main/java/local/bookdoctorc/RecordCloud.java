package local.bookdoctorc;

import android.app.AlertDialog;
import android.security.keystore.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import android.content.SharedPreferences;
import java.time.LocalDate;
import android.database.sqlite.SQLiteDatabase;
import android.widget.*;
import android.util.Base64;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;

/** Device snapshots are disjoint. Imported rows cannot be exported again. */
final class RecordCloud {
    private static final String FILE="https://dav.jianguoyun.com/dav/MookDoctorC-records-v1.json";
    private static final int LIMIT=16*1024*1024;
    static void show(MainActivity a,Library library){
        LinearLayout box=new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad=(int)(22*a.getResources().getDisplayMetrics().density);
        box.setPadding(pad,pad/2,pad,0);
        EditText user=new EditText(a), password=new EditText(a);
        user.setHint("坚果云邮箱");
        user.setInputType(33);
        SharedPreferences store=a.getSharedPreferences("record_cloud",0);
        password.setHint(store.contains("token")?"留空使用已绑定账号":"第三方应用密码");
        password.setInputType(129);
        password.setSaveEnabled(false);
        box.addView(user); box.addView(password);
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle("坚果云 · 记录同步")
            .setMessage("每天首次打开自动同步，凭据加密保存在本机。上次成功："+store.getString("day","暂无")+"。\n请在坚果云安全选项中添加应用密码。合并各设备的记录、进度和每日时长，同名条目按设备保留。云盘根目录保存可读JSON，不上传原文件、封面或设置。")
            .setView(box).setNeutralButton("解除绑定",null).setNegativeButton("取消",null).setPositiveButton("开始同步",null).show();
        dialog.getButton(-3).setEnabled(store.contains("token"));
        dialog.getButton(-3).setOnClickListener(v->{
            if(running.get()){a.toast("同步中，请稍后再试");return;}
            store.edit().remove("token").remove("day").apply();
            dialog.dismiss();a.toast("已停止自动同步并移除本机凭据");
        });
        dialog.getButton(-1).setOnClickListener(v->{
            String mail=user.getText().toString().trim(), key=password.getText().toString();
            if(mail.isEmpty()&&key.isEmpty()&&store.contains("token")){
                dialog.dismiss();launch(a,library,store,null);return;
            }
            if(mail.isEmpty()||key.isEmpty()){password.setError("请填写邮箱和应用密码");return;}
            password.setText("");dialog.dismiss();
            String auth="Basic "+Base64.encodeToString((mail+":"+key).getBytes(StandardCharsets.UTF_8),Base64.NO_WRAP);
            launch(a,library,store,auth);
        });
    }

    private static final java.util.concurrent.atomic.AtomicBoolean running=new java.util.concurrent.atomic.AtomicBoolean();
    static void daily(MainActivity a,Library library){
        SharedPreferences store=a.getSharedPreferences("record_cloud",0);
        if(due(store.contains("token"),store.getString("day",""),LocalDate.now()))
            launch(a,library,store,null);
    }
    static boolean due(boolean bound,String success,LocalDate today){
        return bound&&!today.toString().equals(success);
    }
    private static void launch(MainActivity a,Library library,SharedPreferences store,String supplied){
        if(!running.compareAndSet(false,true)){a.toast("记录正在同步");return;}
        if(supplied!=null)a.toast("正在验证并同步记录…");
        new Thread(()->{
            try{
                String sealed=supplied!=null?crypt(supplied,true):store.getString("token","");
                String auth=supplied!=null?supplied:crypt(sealed,false);
                int count=sync(a,library.getWritableDatabase(),auth);
                if(!store.edit().putString("day",LocalDate.now().toString()).putString("token",sealed).commit())
                    throw new IOException("无法保存同步状态");
                a.runOnUiThread(()->{if(!a.isDestroyed()){
                    a.recordsUpdated();a.toast("记录同步完成，读取其他设备记录 "+count+" 条");
                }});
            }catch(Exception ex){
                String msg=ex.getClass()==IOException.class?ex.getMessage():"请检查网络或重新绑定应用密码";
                a.runOnUiThread(()->{if(!a.isDestroyed())a.toast("同步未完成 · "+msg);});
            }finally{running.set(false);}
        },"Mook-records").start();
    }
    static String crypt(String value,boolean encrypt)throws Exception{
        String alias="mook-records-v1";
        java.security.KeyStore keys=java.security.KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        if(encrypt&&!keys.containsAlias(alias)){
            KeyGenerator generator=KeyGenerator.getInstance("AES","AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            generator.generateKey();
        }
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        java.security.Key key=keys.getKey(alias,null);
        if(encrypt){
            cipher.init(Cipher.ENCRYPT_MODE,key);
            return Base64.encodeToString(cipher.getIV(),2)+"."+Base64.encodeToString(cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)),2);
        }
        int split=value.indexOf('.');
        cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,Base64.decode(value.substring(0,split),2)));
        return new String(cipher.doFinal(Base64.decode(value.substring(split+1),2)),StandardCharsets.UTF_8);
    }
    private static HttpURLConnection connect(String auth)throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL(FILE).openConnection();
        c.setInstanceFollowRedirects(false);c.setUseCaches(false);
        c.setConnectTimeout(12000);c.setReadTimeout(30000);
        c.setRequestProperty("Authorization",auth);
        return c;
    }
    private static IOException failure(int status){
        return new IOException(switch(status){
            case 401,403->"请检查坚果云邮箱和第三方应用密码";
            case 412->"另一台设备更新了记录，请重新同步";
            case 429->"请求过于频繁，请稍后重试";
            default->"坚果云同步失败 HTTP "+status;
        });
    }
    static byte[] read(InputStream input)throws IOException{
        try(input;ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buf=new byte[8192];
            for(int n;(n=input.read(buf))!=-1;){
                if(out.size()+n>LIMIT)throw new IOException("记录超过16MB，已停止同步");
                out.write(buf,0,n);
            }
            return out.toByteArray();
        }
    }
    private static synchronized int sync(MainActivity a,SQLiteDatabase db,String auth)throws Exception{
        String device=a.getSharedPreferences("record_cloud",0).getString("recordsDevice",null);
        if(device==null){
            device=UUID.randomUUID().toString();
            if(!a.getSharedPreferences("record_cloud",0).edit().putString("recordsDevice",device).commit())throw new IOException("无法保存同步标识");
        }
        HttpURLConnection get=connect(auth);
        JSONObject root;String etag=null;
        try{
            int status=get.getResponseCode();
            if(status==404)root=new JSONObject().put("version",1).put("devices",new JSONObject());
            else{
                if(status!=200)throw failure(status);
                etag=get.getHeaderField("ETag");
                if(etag==null||etag.startsWith("W/"))throw new IOException("缺少有效版本标记，已停止覆盖");
                root=new JSONObject(new String(read(get.getInputStream()),StandardCharsets.UTF_8));
            }
        }finally{get.disconnect();}
        if(root.getInt("version")!=1)throw new IOException("不支持的记录版本");
        JSONObject devices=root.getJSONObject("devices");
        devices.put(device,snapshot(db,a.getSharedPreferences("clm_player",0)));
        byte[] data=root.toString().getBytes(StandardCharsets.UTF_8);
        if(data.length>LIMIT)throw new IOException("记录超过16MB，已停止同步");
        HttpURLConnection put=connect(auth);
        try{
            put.setRequestMethod("PUT");put.setDoOutput(true);
            put.setFixedLengthStreamingMode(data.length);
            put.setRequestProperty("Content-Type","application/json; charset=utf-8");
            put.setRequestProperty(etag==null?"If-None-Match":"If-Match",etag==null?"*":etag);
            try(OutputStream out=put.getOutputStream()){out.write(data);}
            int status=put.getResponseCode();
            if(status!=200&&status!=201&&status!=204)throw failure(status);
        }finally{put.disconnect();}
        return merge(db,devices,device);
    }
    private static String digest(String text)throws Exception{
        return Base64.encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP|Base64.URL_SAFE|Base64.NO_PADDING);
    }
    static JSONObject snapshot(SQLiteDatabase db,android.content.SharedPreferences prefs)throws Exception{
        JSONObject out=new JSONObject();
        String[] queries={
          "SELECT r.uri,r.day,r.ms,coalesce(b.title,r.title),coalesce(b.author,a.author,''),coalesce(b.chapter,p.chapter,0),coalesce(b.position,p.position,0),coalesce(b.text_offset,p.text_offset,-1),coalesce(b.read_at,p.read_at,0) FROM reading_time r LEFT JOIN books b ON b.id=(SELECT id FROM books WHERE uri=r.uri ORDER BY read_at DESC LIMIT 1) LEFT JOIN record_progress p ON p.uri=r.uri LEFT JOIN record_authors a ON a.uri=r.uri WHERE r.uri NOT LIKE 'record:%'",
          "SELECT album,day,ms,title FROM listening_time WHERE uri NOT LIKE 'record:%'",
          "SELECT uri,day,ms FROM music_time WHERE uri NOT LIKE 'record:%'",
          "SELECT uri,name,folder,bytes,modified,added,plays,last_played,position FROM music_items WHERE last_played>0 AND uri NOT LIKE 'record:%'"};
        for(int i=0;i<queries.length;i++){
            JSONArray rows=new JSONArray();
            try(var c=db.rawQuery(queries[i],null)){
                while(c.moveToNext()){
                    String id=c.getString(0);
                    JSONArray row=new JSONArray().put(digest(id));
                    for(int n=1;n<c.getColumnCount();n++)row.put(c.getString(n));
                    if(i==1)row.put(prefs.getString("resume:"+id,"")).put(prefs.getLong("heard_duration:"+id,0));
                    rows.put(row);
                }
            }
            out.put(TABLES[i],rows);
        }
        return out;
    }
    static final String[] TABLES={"reading_time","listening_time","music_time","music_items"};
    static int merge(SQLiteDatabase db,JSONObject devices,String local)throws Exception{
        int count=0;
        db.beginTransaction();
        try{
            db.execSQL("CREATE TABLE IF NOT EXISTS record_details(uri TEXT PRIMARY KEY,details TEXT)");
            for(Iterator<String> it=devices.keys();it.hasNext();){
                String device=it.next();
                if(device.equals(local))continue;
                JSONObject snapshot=devices.getJSONObject(device);
                for(int i=0;i<4;i++){
                    JSONArray rows=snapshot.getJSONArray(TABLES[i]);
                    for(int n=0;n<rows.length();n++){
                        JSONArray r=rows.getJSONArray(n);
                        String id="record:"+digest(device+"/"+r.getString(0));
                        if(i<3){
                            String day=java.time.LocalDate.parse(r.getString(1)).toString();
                            long ms=r.getLong(2);
                            if(ms<0||ms>8640000000L)throw new IOException("记录时长异常");
                            if(i==0){
                                db.execSQL("INSERT OR REPLACE INTO reading_time(day,uri,title,ms) VALUES(?,?,?,?)",new Object[]{day,id,r.getString(3),ms});
                                db.execSQL("INSERT OR REPLACE INTO record_authors VALUES(?,?)",new Object[]{id,r.getString(4)});
                            }else if(i==1)db.execSQL("INSERT OR REPLACE INTO listening_time VALUES(?,?,?,?,?)",new Object[]{day,id,id,r.getString(3),ms});
                            else db.execSQL("INSERT OR REPLACE INTO music_time VALUES(?,?,?)",new Object[]{day,id,ms});
                            if(i<2)db.execSQL("INSERT OR REPLACE INTO record_details VALUES(?,?)",new Object[]{id,r.toString()});
                        }else db.execSQL("INSERT OR REPLACE INTO music_items(uri,name,folder,folder_id,bytes,modified,added,plays,last_played,position,active,imported) VALUES(?,?,?,?,?,?,?,?,?,?,0,0)",
                            new Object[]{id,r.getString(1),r.getString(2),id,r.getLong(3),r.getLong(4),r.getLong(5),r.getInt(6),r.getLong(7),r.getLong(8)});
                        count++;
                    }
                }
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        return count;
    }
}
