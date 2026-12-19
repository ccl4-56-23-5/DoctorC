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
    private static final okhttp3.OkHttpClient HTTP=new okhttp3.OkHttpClient.Builder()
        .followRedirects(false).retryOnConnectionFailure(false)
        .readTimeout(30,java.util.concurrent.TimeUnit.SECONDS).build();
    private static final int LIMIT=16*1024*1024;
    static void show(MainActivity a, Library library, ShelfUi ui){
        new CloudForm(a,ui,a.getSharedPreferences("record_cloud",0),library).show();
    }
    static final java.util.concurrent.atomic.AtomicBoolean running=new java.util.concurrent.atomic.AtomicBoolean();
    static void daily(MainActivity a,Library library){
        SharedPreferences store=a.getSharedPreferences("record_cloud",0);
        if(due(store.contains("token"),store.getString("day",""),LocalDate.now()))
            launch(a,library,store,null,store.getString("folder",""));
    }
    static boolean due(boolean bound,String success,LocalDate today){
        return bound&&!today.toString().equals(success);
    }
    static void launch(MainActivity a,Library library,SharedPreferences store,String supplied,String folder){
        if(!running.compareAndSet(false,true)){a.toast("记录正在同步");return;}
        if(supplied!=null)a.toast("正在验证并同步记录…");
        new Thread(()->{
            try{
                String sealed=supplied!=null?crypt(supplied,true):store.getString("token","");
                String auth=supplied!=null?supplied:crypt(sealed,false);
                if(supplied!=null && !store.edit().putString("draft",sealed).putString("draftFolder",folder).commit())
                    throw new IOException("无法保存配置");
                int count=sync(a,library.getWritableDatabase(),auth,folder);
                if(!store.edit().putString("day",LocalDate.now().toString()).putString("token",sealed).putString("folder",folder).commit())
                    throw new IOException("无法保存同步状态");
                a.runOnUiThread(()->{if(!a.isDestroyed()){
                    a.recordsUpdated();a.toast("记录同步完成，读取其他设备记录 "+count+" 条");
                }});
            }catch(Exception ex){
                String msg=ex.getClass()==IOException.class?ex.getMessage():ex instanceof IOException?"网络连接失败，请稍后重试":ex instanceof java.security.GeneralSecurityException?"无法读取本机凭据，请重新绑定":"本机或云端记录处理失败";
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
    static boolean validFolder(String name){
        return !name.isEmpty() && !name.equals(".") && !name.equals("..")
            && name.chars().noneMatch(c->c<32 || "/\\:*?\"<>|".indexOf(c)>=0);
    }
    static String directory(String folder) throws IOException {
        if(folder.isEmpty()) return "https://dav.jianguoyun.com/dav/";
        if(!validFolder(folder)) throw new IOException("文件夹名称无效");
        return "https://dav.jianguoyun.com/dav/"+URLEncoder.encode(folder,"UTF-8").replace("+","%20")+"/";
    }
    private static okhttp3.Request.Builder request(String path,String auth){
        return new okhttp3.Request.Builder().url(path).header("Authorization",auth);
    }
    static IOException failure(String stage,int status){
        String reason=switch(status){
            case 401->"请检查邮箱和应用密码";
            case 403->"访问被拒绝，请检查授权与文件夹权限";
            case 404,409->"请检查同步文件夹";
            case 412->"记录已变化，请重新同步";
            case 429->"请求过于频繁，请稍后重试";
            default->"坚果云请求失败";
        };
        return new IOException(stage+" HTTP "+status+" · "+reason);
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
    private static synchronized int sync(MainActivity a,SQLiteDatabase db,String auth,String folder)throws Exception{
        String device=a.getSharedPreferences("record_cloud",0).getString("recordsDevice",null);
        if(device==null){
            device=UUID.randomUUID().toString();
            if(!a.getSharedPreferences("record_cloud",0).edit().putString("recordsDevice",device).commit())throw new IOException("无法保存同步标识");
        }
        String dir=directory(folder), file=dir+"MookDoctorC-records-v1.json";
        JSONObject root;String etag=null;
        boolean missing;
        try(okhttp3.Response get=HTTP.newCall(request(file,auth).build()).execute()){
            int status=get.code();
            missing=status==404;
            if(missing)root=new JSONObject().put("version",1).put("devices",new JSONObject());
            else{
                if(status!=200)throw failure("读取记录",status);
                etag=get.header("ETag");
                if(etag==null||etag.startsWith("W/"))throw new IOException("缺少有效版本标记，已停止覆盖");
                root=new JSONObject(new String(read(get.body().byteStream()),StandardCharsets.UTF_8));
            }
        }
        if(missing && !folder.isEmpty()){
            int code;
            try(okhttp3.Response check=HTTP.newCall(request(dir,auth).header("Depth","0")
                    .method("PROPFIND",null).build()).execute()){
                code=check.code();
            }
            if(code==404){
                try(okhttp3.Response mk=HTTP.newCall(request(dir,auth).method("MKCOL",null).build()).execute()){
                    if(mk.code()!=201 && mk.code()!=405)throw failure("创建文件夹",mk.code());
                }
            }else if(code!=207 && code!=200)throw failure("检查文件夹",code);
        }
        if(root.getInt("version")!=1)throw new IOException("不支持的记录版本");
        JSONObject devices=root.getJSONObject("devices");
        devices.put(device,snapshot(db,a.getSharedPreferences("clm_player",0)));
        byte[] data=root.toString().getBytes(StandardCharsets.UTF_8);
        if(data.length>LIMIT)throw new IOException("记录超过16MB，已停止同步");
        okhttp3.Request upload=request(file,auth)
            .header(etag==null?"If-None-Match":"If-Match",etag==null?"*":etag)
            .put(okhttp3.RequestBody.create(data,okhttp3.MediaType.get("application/json; charset=utf-8"))).build();
        try(okhttp3.Response put=HTTP.newCall(upload).execute()){
            int status=put.code();
            if(status!=200&&status!=201&&status!=204)throw failure("上传记录",status);
        }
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
