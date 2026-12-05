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
    static final class Suppressed extends IOException{}
    static final class ReplacementPending extends IOException{}
    static final class FileHash{
        final String digest;final long size;
        FileHash(String digest,long size){this.digest=digest;this.size=size;}
    }
    private static java.security.MessageDigest sha()throws IOException{
        try{return java.security.MessageDigest.getInstance("SHA-256");}catch(java.security.NoSuchAlgorithmException e){throw new IOException(e);}
    }
    private static void check(BooleanSupplier stopped)throws IOException{
        if(stopped.getAsBoolean()||Thread.currentThread().isInterrupted())throw new IOException("Cancelled");
    }
    static FileHash hash(ContentResolver r,Uri uri,BooleanSupplier stopped)throws IOException{
        java.security.MessageDigest md=sha();long size=0;
        try(InputStream in=r.openInputStream(uri)){
            if(in==null)throw new IOException("Unreadable file");
            byte[] buf=new byte[65536];int n;
            while((n=in.read(buf))!=-1){check(stopped);if(n>0){md.update(buf,0,n);size+=n;}}
        }
        check(stopped);
        if(size<=0)throw new IOException("Empty file");
        return new FileHash(MediaRules.hex(md.digest()),size);
    }
    private static boolean same(FileHash a,FileHash b){return MediaRules.sameBytes(a.digest,a.size,b.digest,b.size);}
    private static boolean verify(ContentResolver r,Uri uri,FileHash expected,BooleanSupplier stop)throws IOException{
        return same(expected,hash(r,uri,stop));
    }
    private static boolean exact(ContentResolver r,LocalLibrary lib,Uri uri,String sourceName,String mime,FileHash source,BooleanSupplier stop)throws IOException{
        check(stop);
        if(!lib.owned(uri)||!lib.matchesIndexed(uri,sourceName,mime,source.size))return false;
        return verify(r,uri,source,stop);
    }
    private static FileHash sourceHash(ContentResolver r,Uri source,long expected,BooleanSupplier stop)throws IOException{
        FileHash actual=hash(r,source,stop);
        if(expected>0&&actual.size!=expected)throw new IOException("Source size changed; refresh");
        return actual;
    }
    static void deleteExact(Context context,LocalLibrary lib,Uri source,String sourceName,String mime,long size,LocalLibrary.Entry expected,BooleanSupplier stop)throws IOException{
        synchronized(SAVE_LOCK){
            ContentResolver r=context.getContentResolver();
            FileHash original=sourceHash(r,source,size,stop);
            if(source.equals(expected.uri)||!exact(r,lib,expected.uri,sourceName,mime,original,stop))throw new IOException("The file changed; nothing deleted");
            check(stop);
            lib.delete(expected.uri);
        }
    }
    // Recovery is conservative: only remove an old, app-owned copy after the new indexed
    // copy AND the old copy are re-read and independently match the authorized byte hash.
    private static boolean cleanupOne(ContentResolver r,LocalLibrary lib,LocalLibrary.Cleanup row,BooleanSupplier stop){
        try{
            check(stop);
            if(row.oldUri.equals(row.newUri)||lib.indexed(row.oldUri)||!lib.indexed(row.newUri)||!lib.owned(row.newUri))return false;
            FileHash expected=new FileHash(row.digest,row.size);
            if(!verify(r,row.newUri,expected,stop))return false;
            if(!lib.owned(row.oldUri)){
                try(Cursor c=r.query(row.oldUri,new String[]{MediaStore.MediaColumns._ID},null,null,null)){
                    if(c!=null&&!c.moveToFirst()){lib.finishCleanup(row.oldUri);return true;}
                }
                return false;
            }
            if(!verify(r,row.oldUri,expected,stop))return false;
            check(stop);
            if(r.delete(row.oldUri,null,null)!=1)return false;
            lib.finishCleanup(row.oldUri);return true;
        }catch(Exception ex){return false;}
    }
    static void recover(Context context,LocalLibrary lib,BooleanSupplier stop){
        synchronized(SAVE_LOCK){
            int attempts=0;
            for(LocalLibrary.Cleanup row:lib.pendingCleanup()){
                if(attempts++>=4||stop.getAsBoolean())break;
                cleanupOne(context.getContentResolver(),lib,row,stop);
            }
        }
    }
    static LocalLibrary.Entry save(Context context,LocalLibrary library,Uri source,String fingerprint,String mime,String ext,boolean video,long size,boolean automatic,String sourceName,LocalLibrary.Entry replacing,BooleanSupplier stopped)throws IOException{
        synchronized(SAVE_LOCK){
            check(stopped);
            ContentResolver r=context.getContentResolver();
            if(automatic&&library.suppressed(fingerprint,""))throw new Suppressed();
            FileHash original=sourceHash(r,source,size,stopped);
            if(automatic&&library.suppressed(fingerprint,original.digest))throw new Suppressed();
            if(replacing!=null){
                if(automatic||source.equals(replacing.uri)||!exact(r,library,replacing.uri,sourceName,mime,original,stopped))throw new IOException("Replacement no longer matches");
            }else{
                // Never trust a cached fingerprint or stored digest alone.
                for(LocalLibrary.Entry candidate:library.candidates(original.digest,mime,original.size)){
                    check(stopped);
                    if(candidate.uri.equals(source))continue;
                    boolean matches=false;
                    try{matches=exact(r,library,candidate.uri,sourceName,mime,original,stopped);}catch(IOException ex){check(stopped);}
                    if(matches){
                        library.linkAlias(fingerprint,candidate.uri);
                        if(!automatic)library.allowManual(fingerprint,original.digest);
                        return candidate;
                    }
                }
            }
            check(stopped);
            String name=replacing!=null?replacing.name:"status_"+System.currentTimeMillis()+"_"+UUID.randomUUID().toString().substring(0,8)+"."+ext;
            ContentValues v=new ContentValues();v.put(MediaStore.MediaColumns.DISPLAY_NAME,name);v.put(MediaStore.MediaColumns.MIME_TYPE,mime);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH,(video?"Movies":"Pictures")+"/StatusKeeper");v.put(MediaStore.MediaColumns.IS_PENDING,1);
            Uri out=r.insert(video?MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY):MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),v);
            if(out==null)throw new IOException("Cannot create file");
            boolean indexed=false;
            try{
                java.security.MessageDigest md=sha();long actual=0;
                try(InputStream in=r.openInputStream(source);OutputStream target=r.openOutputStream(out,"w")){
                    if(in==null||target==null)throw new IOException("No stream");
                    byte[] buffer=new byte[65536];int n;
                    while((n=in.read(buffer))!=-1){check(stopped);if(n>0){target.write(buffer,0,n);md.update(buffer,0,n);actual+=n;}}
                    target.flush();
                }
                if(!same(original,new FileHash(MediaRules.hex(md.digest()),actual))||!verify(r,out,original,stopped))throw new IOException("Copy verification failed");
                check(stopped);
                if(replacing!=null&&!exact(r,library,replacing.uri,sourceName,mime,original,stopped))throw new IOException("Previous copy changed");
                v.clear();v.put(MediaStore.MediaColumns.IS_PENDING,0);
                if(r.update(out,v,null,null)!=1)throw new IOException("Publish failed");
                String actualName=library.actualName(out,name);
                if(replacing!=null){
                    library.commitReplacement(replacing.uri,out,original.digest,sourceName,original.size,fingerprint,actualName);
                    indexed=true;
                    library.allowManual(fingerprint,original.digest);
                    if(!cleanupOne(r,library,new LocalLibrary.Cleanup(replacing.uri,out,original.digest,original.size),stopped))throw new ReplacementPending();
                }else{
                    library.recordVerified(fingerprint,out,actualName,mime,original.size,sourceName,original.digest);
                    indexed=true;
                    if(!automatic)library.allowManual(fingerprint,original.digest);
                }
                return null;
            }finally{
                // If index commit is uncertain, fail closed: preserve the verified copy.
                if(!indexed)try{if(!library.indexed(out)&&library.owned(out))r.delete(out,null,null);}catch(Exception ignored){}
            }
        }
    }
    @NonNull @Override public Result doWork(){
        Context c=getApplicationContext();SharedPreferences p=c.getSharedPreferences(PREF,Context.MODE_PRIVATE);
        if(!p.getBoolean("background_scan",false))return Result.success();
        boolean auto=PremiumAccess.allowed(c,PremiumPolicy.Feature.AUTO_SAVE)&&p.getBoolean("auto_save",false),notify=p.getBoolean("status_alerts",false);
        if(!auto&&!notify)return Result.success();
        long deadline=SystemClock.elapsedRealtime()+6*60*1000L;
        int fresh=0,copies=0;
        try(LocalLibrary lib=new LocalLibrary(c)){
            recover(c,lib,()->isStopped()||SystemClock.elapsedRealtime()>=deadline);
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
                        if(auto&&PremiumAccess.allowed(c,PremiumPolicy.Feature.AUTO_SAVE)&&p.getBoolean("auto_save",false)&&copies<30&&e.size<=100*1024*1024L&&SystemClock.elapsedRealtime()<deadline&&!isStopped()&&!lib.contains(fingerprint)){
                            try{copies++;save(c,lib,uri,fingerprint,e.mediaType(),e.extension(),e.video(),e.size,true,e.name,null,()->isStopped()||!p.getBoolean("background_scan",false)||!p.getBoolean("auto_save",false)||!PremiumAccess.allowed(c,PremiumPolicy.Feature.AUTO_SAVE)||SystemClock.elapsedRealtime()>=deadline);}catch(IOException ignored){}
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