package com.statuskeeper.local;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import androidx.annotation.NonNull;
import androidx.work.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

public final class StatusWorker extends Worker {
    static final Object SAVE_LOCK=new Object();
    private static final Object SEEN_LOCK=new Object();
    private static final String JOB="statuskeeper_periodic_scan";
    private static final String PREF="statuskeeper_settings";
    public StatusWorker(@NonNull Context context,@NonNull WorkerParameters parameters){super(context,parameters);}
    static void schedule(Context context){
        SharedPreferences p=context.getSharedPreferences(PREF,Context.MODE_PRIVATE);
        WorkManager manager=WorkManager.getInstance(context);
        if(!p.getBoolean("background_scan",false)){manager.cancelUniqueWork(JOB);return;}
        PeriodicWorkRequest request=new PeriodicWorkRequest.Builder(StatusWorker.class,15,TimeUnit.MINUTES)
            .setConstraints(new Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()).build();
        manager.enqueueUniquePeriodicWork(JOB,ExistingPeriodicWorkPolicy.KEEP,request);
    }
    static int newCount(SharedPreferences p,boolean business,List<String> keys){
        synchronized(SEEN_LOCK){
            String field=business?"seen_business_v2":"seen_personal_v2";
            Set<String> previous=new HashSet<>(p.getStringSet(field,Collections.emptySet()));
            boolean baseline=p.contains(field);
            LinkedHashSet<String> current=new LinkedHashSet<>(keys);
            int count=0;
            if(baseline)for(String k:current)if(!previous.contains(k))count++;
            // The source holds a rolling set of currently visible statuses.
            p.edit().putStringSet(field,new HashSet<>(current)).apply();
            return count;
        }
    }
    private static final class Entry{
        String id,name,mime;long modified,size;
        boolean directory(){return DocumentsContract.Document.MIME_TYPE_DIR.equals(mime);}
        boolean video(){return mime.startsWith("video/")||name.toLowerCase(Locale.ROOT).matches(".*\\.(mp4|3gp|mov|mkv)$");}
        boolean image(){return mime.startsWith("image/")||name.toLowerCase(Locale.ROOT).matches(".*\\.(jpg|jpeg|png|webp|heic)$");}
        String extension(){String n=name.toLowerCase(Locale.ROOT);int i=n.lastIndexOf('.');String ext=i>=0?n.substring(i+1):"";return ext.matches("jpg|jpeg|png|webp|heic|mp4|3gp|mov|mkv")?ext:video()?"mp4":"jpg";}
        String mediaType(){if(video()&&mime.startsWith("video/")||!video()&&mime.startsWith("image/"))return mime;
            switch(extension()){case "png":return "image/png";case "webp":return "image/webp";case "heic":return "image/heic";case "3gp":return "video/3gpp";case "mov":return "video/quicktime";case "mkv":return "video/x-matroska";default:return video()?"video/mp4":"image/jpeg";}}
    }
    private List<Entry> children(ContentResolver resolver,Uri tree,String id)throws IOException{
        ArrayList<Entry> rows=new ArrayList<>();
        String[] columns={DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE,DocumentsContract.Document.COLUMN_LAST_MODIFIED,DocumentsContract.Document.COLUMN_SIZE};
        try(Cursor c=resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree,id),columns,null,null,null)){
            if(c==null)throw new IOException("No directory");
            while(c.moveToNext()&&!isStopped()){Entry row=new Entry();row.id=c.getString(0);row.name=c.isNull(1)?"":c.getString(1);row.mime=c.isNull(2)?"":c.getString(2);row.modified=c.getLong(3);row.size=c.getLong(4);rows.add(row);}
        }return rows;
    }
    private String statuses(ContentResolver r,Uri tree,String id,int depth,boolean business)throws IOException{
        if(id.toLowerCase(Locale.ROOT).endsWith("/.statuses"))return id;
        if(depth<=0||isStopped())return null;
        List<Entry> rows=children(r,tree,id);
        for(Entry e:rows)if(e.directory()&&e.name.equalsIgnoreCase(".Statuses"))return e.id;
        for(Entry e:rows)if(e.directory()&&(e.name.equalsIgnoreCase("Media")||e.name.equalsIgnoreCase(business?"WhatsApp Business":"WhatsApp")||e.name.equalsIgnoreCase(business?"com.whatsapp.w4b":"com.whatsapp"))){
            String next=statuses(r,tree,e.id,depth-1,business);if(next!=null)return next;
        }return null;
    }
    static LocalLibrary.Entry save(Context context,LocalLibrary library,Uri source,String fingerprint,String mime,String ext,boolean video,long size,BooleanSupplier stopped)throws IOException{
        return save(context,library,source,fingerprint,mime,ext,video,size,"",null,stopped);
    }
    static LocalLibrary.Entry save(Context context,LocalLibrary library,Uri source,String fingerprint,String mime,String ext,boolean video,long size,String sourceName,BooleanSupplier stopped)throws IOException{
        return save(context,library,source,fingerprint,mime,ext,video,size,sourceName,null,stopped);
    }
    static LocalLibrary.Entry save(Context context,LocalLibrary library,Uri source,String fingerprint,String mime,String ext,boolean video,long size,String sourceName,LocalLibrary.Entry replacing,BooleanSupplier stopped)throws IOException{
        synchronized(SAVE_LOCK){
            if(stopped.getAsBoolean())return null;
            LocalLibrary.Entry byFingerprint=library.findByFingerprint(fingerprint);
            if(byFingerprint!=null&&(replacing==null||!byFingerprint.uri.equals(replacing.uri)))return byFingerprint;
            ContentResolver r=context.getContentResolver();
            String name=replacing!=null?replacing.name:"status_"+System.currentTimeMillis()+"_"+UUID.randomUUID().toString().substring(0,8)+"."+ext;
            ContentValues v=new ContentValues();v.put(MediaStore.MediaColumns.DISPLAY_NAME,name);v.put(MediaStore.MediaColumns.MIME_TYPE,mime);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH,(video?"Movies":"Pictures")+"/StatusKeeper");v.put(MediaStore.MediaColumns.IS_PENDING,1);
            java.security.MessageDigest digest;try{digest=java.security.MessageDigest.getInstance("SHA-256");}catch(java.security.NoSuchAlgorithmException e){throw new IOException(e);}
            Uri out=r.insert(video?MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY):MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),v);
            if(out==null)throw new IOException("Cannot create file");boolean success=false;long actual=0;
            try{
                try(InputStream in=r.openInputStream(source);OutputStream target=r.openOutputStream(out,"w")){
                    if(in==null||target==null)throw new IOException("No stream");byte[] buffer=new byte[65536];int n;
                    while((n=in.read(buffer))!=-1){if(stopped.getAsBoolean())throw new IOException("Cancelled");target.write(buffer,0,n);digest.update(buffer,0,n);actual+=n;}
                }
                if(stopped.getAsBoolean())throw new IOException("Cancelled");
                String hash=MediaRules.hex(digest.digest());
                // SHA-256 includes the complete encoded video, so a changed duration/frame is not a match.
                LocalLibrary.Entry duplicate=library.findDuplicate(hash,sourceName,mime,actual);
                if(duplicate!=null&&(replacing==null||!duplicate.uri.equals(replacing.uri))){
                    if(replacing!=null)library.delete(replacing.uri);
                    library.linkAlias(fingerprint,duplicate.uri);
                    return duplicate;
                }
                v.clear();v.put(MediaStore.MediaColumns.IS_PENDING,0);if(r.update(out,v,null,null)<1)throw new IOException("Publish failed");
                if(replacing!=null)library.replaceSaved(replacing.uri,out,hash,sourceName,actual);
                else{library.record(fingerprint,out,name,mime,actual,sourceName);library.setDigest(out,hash);}
                success=true;return null;
            }finally{if(!success)try{r.delete(out,null,null);}catch(Exception ignored){}}
        }
    }
    @NonNull @Override public Result doWork(){
        Context c=getApplicationContext();SharedPreferences p=c.getSharedPreferences(PREF,Context.MODE_PRIVATE);
        if(!p.getBoolean("background_scan",false))return Result.success();
        boolean auto=p.getBoolean("auto_save",false),notify=p.getBoolean("status_alerts",false);
        if(!auto&&!notify)return Result.success();
        long deadline=SystemClock.elapsedRealtime()+6*60*1000L;
        int fresh=0,copies=0;
        try(LocalLibrary lib=new LocalLibrary(c)){
            for(boolean business:new boolean[]{false,true}){
                if(isStopped()||!p.getBoolean("background_scan",false))break;
                String stored=p.getString(business?"tree_business":"tree_personal","");
                if(stored.isEmpty())continue;
                try{
                    Uri tree=Uri.parse(stored);if(!MainActivity.matchesSourceTree(tree,business))continue;
                    boolean granted=false;for(UriPermission permission:c.getContentResolver().getPersistedUriPermissions())if(permission.isReadPermission()&&tree.equals(permission.getUri())){granted=true;break;}
                    if(!granted)continue;
                    String folder=statuses(c.getContentResolver(),tree,DocumentsContract.getTreeDocumentId(tree),5,business);if(folder==null)continue;
                    List<Entry> entries=children(c.getContentResolver(),tree,folder);ArrayList<String> keys=new ArrayList<>();
                    for(Entry e:entries){if(e.directory()||(!e.image()&&!e.video()))continue;Uri uri=DocumentsContract.buildDocumentUriUsingTree(tree,e.id);
                        String fingerprint="saved_"+uri+"|"+e.modified+"|"+e.size;keys.add(fingerprint);
                        if(auto&&p.getBoolean("auto_save",false)&&copies<30&&e.size<=100*1024*1024L&&SystemClock.elapsedRealtime()<deadline&&!isStopped()&&!lib.contains(fingerprint)){
                            try{LocalLibrary.Entry duplicate=save(c,lib,uri,fingerprint,e.mediaType(),e.extension(),e.video(),e.size,e.name,()->isStopped()||!p.getBoolean("background_scan",false)||!p.getBoolean("auto_save",false)||SystemClock.elapsedRealtime()>=deadline);if(duplicate==null)copies++;}catch(IOException ignored){}
                        }
                    }
                    fresh+=newCount(p,business,keys);
                }catch(Exception ignored){/* Revoked grants or unsupported providers: next refresh can retry. */}
            }
        }catch(Exception e){return Result.retry();}
        if(notify&&fresh>0&&!isStopped()&&p.getBoolean("background_scan",false)&&p.getBoolean("status_alerts",false))notify(c,fresh);
        return Result.success();
    }
    private static void notify(Context c,int count){
        android.content.res.Configuration cfg=new android.content.res.Configuration(c.getResources().getConfiguration());cfg.setLocale(Locale.forLanguageTag(c.getSharedPreferences(PREF,Context.MODE_PRIVATE).getString("app_language","ar")));Context localized=c.createConfigurationContext(cfg);
        if(Build.VERSION.SDK_INT>=33&&c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)return;
        NotificationManager m=c.getSystemService(NotificationManager.class);if(m==null||!m.areNotificationsEnabled())return;
        m.createNotificationChannel(new NotificationChannel("statuses",localized.getString(R.string.ui_191),NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent open=PendingIntent.getActivity(c,0,new Intent(c,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        m.notify(10,new Notification.Builder(c,"statuses").setSmallIcon(R.drawable.ic_gallery).setContentTitle("StatusSaveKit").setContentText(count+localized.getString(R.string.ui_250)).setContentIntent(open).setAutoCancel(true).build());
    }
}