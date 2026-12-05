package com.statuskeeper.local;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import android.graphics.Bitmap;
import android.net.Uri;
import android.provider.MediaStore;
import java.io.*;
import java.util.*;

/** Private, persistent index of media created by StatusKeeper. Media remains in the user's gallery. */
final class LocalLibrary extends SQLiteOpenHelper {
    private final ContentResolver resolver;
    private final String ownerPackage;
    LocalLibrary(Context context) { super(context, "library.db", null, 4); resolver=context.getContentResolver();ownerPackage=context.getPackageName(); }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE aliases (fingerprint TEXT PRIMARY KEY, uri TEXT NOT NULL)");
        db.execSQL("CREATE TABLE media (fingerprint TEXT PRIMARY KEY, uri TEXT UNIQUE NOT NULL, name TEXT NOT NULL, mime TEXT NOT NULL, date INTEGER NOT NULL, size INTEGER NOT NULL, favorite INTEGER NOT NULL DEFAULT 0, album TEXT NOT NULL DEFAULT '', trashed INTEGER NOT NULL DEFAULT 0, digest TEXT NOT NULL DEFAULT '', source_name TEXT NOT NULL DEFAULT '')");
        createSafetyTables(db);
    }
    private void createSafetyTables(SQLiteDatabase db){
        db.execSQL("CREATE TABLE IF NOT EXISTS suppressed (token TEXT PRIMARY KEY)");
        db.execSQL("CREATE TABLE IF NOT EXISTS replacement_cleanup (old_uri TEXT PRIMARY KEY,new_uri TEXT NOT NULL,digest TEXT NOT NULL,size INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS media_digest_idx ON media(digest,mime,trashed)");
        db.execSQL("CREATE INDEX IF NOT EXISTS aliases_uri_idx ON aliases(uri)");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion) {
        if(oldVersion<2){
            db.execSQL("ALTER TABLE media ADD COLUMN album TEXT NOT NULL DEFAULT ''");
            db.execSQL("ALTER TABLE media ADD COLUMN trashed INTEGER NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE media ADD COLUMN digest TEXT NOT NULL DEFAULT ''");
            db.execSQL("CREATE TABLE aliases (fingerprint TEXT PRIMARY KEY, uri TEXT NOT NULL)");
        }
        if(oldVersion<3)db.execSQL("ALTER TABLE media ADD COLUMN source_name TEXT NOT NULL DEFAULT ''");
        if(oldVersion<4)createSafetyTables(db);
    }
    static final class Entry {
        final Uri uri; final String name,mime; final long date,size;
        Entry(Uri uri,String name,String mime,long date,long size){this.uri=uri;this.name=name;this.mime=mime;this.date=date;this.size=size;}
    }
    private boolean accessible(Uri uri) {
        try(Cursor c=resolver.query(uri,new String[]{MediaStore.MediaColumns._ID},null,null,null)){return c!=null&&c.moveToFirst();}
        catch(Exception e){return false;}
    }
    private Entry entryForUri(Uri uri){
        try(Cursor c=getReadableDatabase().query("media",new String[]{"uri","name","mime","date","size"},"uri=? AND trashed=0",new String[]{uri.toString()},null,null,null)){
            if(c.moveToFirst())return new Entry(uri,c.getString(1),c.getString(2),c.getLong(3),c.getLong(4));
        }return null;
    }
    synchronized Entry findByFingerprint(String key){
        try(Cursor c=getReadableDatabase().query("media",new String[]{"uri","name","mime","date","size"},"fingerprint=? AND trashed=0",new String[]{key},null,null,null)){
            if(c.moveToFirst()){Uri u=Uri.parse(c.getString(0));if(accessible(u))return new Entry(u,c.getString(1),c.getString(2),c.getLong(3),c.getLong(4));}
        }
        try(Cursor c=getReadableDatabase().query("aliases",new String[]{"uri"},"fingerprint=?",new String[]{key},null,null,null)){
            if(c.moveToFirst()){Uri u=Uri.parse(c.getString(0));if(accessible(u))return entryForUri(u);}
        }return null;
    }
    synchronized boolean contains(String key){return findByFingerprint(key)!=null;}
    // The metadata fingerprint is only a UI hint; content is re-read for save/delete decisions.
    synchronized ArrayList<Entry> candidates(String digest,String mime,long size){
        ArrayList<Entry> rows=new ArrayList<>();
        try(Cursor c=getReadableDatabase().query("media",new String[]{"uri","name","mime","date","size"},
            "mime=? AND trashed=0 AND (digest=? OR (digest='' AND (size=? OR size=0)))",
            new String[]{mime,digest,Long.toString(size)},null,null,"date DESC")){
            while(c.moveToNext())rows.add(new Entry(Uri.parse(c.getString(0)),c.getString(1),c.getString(2),c.getLong(3),c.getLong(4)));
        }return rows;
    }
    synchronized boolean matchesIndexed(Uri uri,String sourceName,String mime,long size){
        try(Cursor c=getReadableDatabase().query("media",new String[]{"source_name","mime","size"},"uri=? AND trashed=0",new String[]{uri.toString()},null,null,null)){
            return c.moveToFirst()&&MediaRules.matchesMetadata(sourceName,c.getString(0),mime,c.getString(1),size,c.getLong(2));
        }
    }
    boolean owned(Uri uri){
        if(uri==null||!"content".equals(uri.getScheme())||!MediaStore.AUTHORITY.equals(uri.getAuthority()))return false;
        try(Cursor c=queryOwnedRow(uri)){
            return c!=null&&c.moveToFirst()&&ownerPackage.equals(c.getString(0));
        }catch(Exception e){return false;}
    }
    private Cursor queryOwnedRow(Uri uri){
        if(android.os.Build.VERSION.SDK_INT>=30){
            android.os.Bundle args=new android.os.Bundle();
            args.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED,MediaStore.MATCH_INCLUDE);
            args.putInt(MediaStore.QUERY_ARG_MATCH_PENDING,MediaStore.MATCH_INCLUDE);
            return resolver.query(uri,new String[]{MediaStore.MediaColumns.OWNER_PACKAGE_NAME},args,null);
        }
        return resolver.query(uri,new String[]{MediaStore.MediaColumns.OWNER_PACKAGE_NAME},null,null,null);
    }
    synchronized void linkAlias(String fingerprint,Uri uri){
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();
        try{
            ContentValues history=new ContentValues();history.put("fingerprint","history_"+UUID.randomUUID());
            db.update("media",history,"fingerprint=? AND uri<>?",new String[]{fingerprint,uri.toString()});
            ContentValues a=new ContentValues();a.put("fingerprint",fingerprint);a.put("uri",uri.toString());
            db.insertWithOnConflict("aliases",null,a,SQLiteDatabase.CONFLICT_REPLACE);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    synchronized boolean suppressed(String key,String digest){
        try(Cursor c=getReadableDatabase().rawQuery("SELECT 1 FROM suppressed WHERE token=? OR token=? LIMIT 1",new String[]{"key:"+key,"sha:"+digest})){return c.moveToFirst();}
    }
    private void suppress(SQLiteDatabase db,String token){
        ContentValues v=new ContentValues();v.put("token",token);db.insertWithOnConflict("suppressed",null,v,SQLiteDatabase.CONFLICT_IGNORE);
    }
    private void suppressCopy(SQLiteDatabase db,Uri uri,String digest){
        if(digest!=null&&!digest.isEmpty())suppress(db,"sha:"+digest);
        for(String table:new String[]{"media","aliases"}){
            try(Cursor c=db.query(table,new String[]{"fingerprint"},"uri=?",new String[]{uri.toString()},null,null,null)){
                while(c.moveToNext())suppress(db,"key:"+c.getString(0));
            }
        }
    }
    synchronized void allowManual(String key,String digest){
        getWritableDatabase().delete("suppressed","token=? OR token=?",new String[]{"key:"+key,"sha:"+digest});
    }
    synchronized void record(String key,Uri uri,String name,String mime,long size){recordVerified(key,uri,name,mime,size,name,"");}
    synchronized void recordVerified(String key,Uri uri,String name,String mime,long size,String sourceName,String digest){
        ContentValues v=new ContentValues();v.put("fingerprint",key);v.put("uri",uri.toString());v.put("name",name);v.put("mime",mime);v.put("date",System.currentTimeMillis());v.put("size",size);v.put("source_name",sourceName==null?"":sourceName);v.put("digest",digest);
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();
        try{
            // A reused source URI/metadata must not orphan an earlier, different saved copy.
            ContentValues history=new ContentValues();history.put("fingerprint","history_"+UUID.randomUUID());
            db.update("media",history,"fingerprint=? AND uri<>?",new String[]{key,uri.toString()});
            db.delete("aliases","fingerprint=?",new String[]{key});
            db.insertOrThrow("media",null,v);db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    synchronized void commitReplacement(Uri oldUri,Uri newUri,String digest,String sourceName,long size,String fingerprint,String actualName)throws IOException{
        SQLiteDatabase db=getWritableDatabase();ContentValues v=new ContentValues();
        v.put("uri",newUri.toString());v.put("digest",digest);v.put("source_name",sourceName);v.put("size",size);v.put("date",System.currentTimeMillis());v.put("name",actualName);
        db.beginTransaction();
        try{
            if(db.update("media",v,"uri=? AND trashed=0",new String[]{oldUri.toString()})!=1)throw new IOException("Saved entry disappeared");
            ContentValues alias=new ContentValues();alias.put("uri",newUri.toString());
            db.update("aliases",alias,"uri=?",new String[]{oldUri.toString()});
            linkAlias(fingerprint,newUri);
            ContentValues journal=new ContentValues();journal.put("old_uri",oldUri.toString());journal.put("new_uri",newUri.toString());journal.put("digest",digest);journal.put("size",size);
            db.insertOrThrow("replacement_cleanup",null,journal);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    static final class Cleanup{
        final Uri oldUri,newUri;final String digest;final long size;
        Cleanup(Uri oldUri,Uri newUri,String digest,long size){this.oldUri=oldUri;this.newUri=newUri;this.digest=digest;this.size=size;}
    }
    synchronized ArrayList<Cleanup> pendingCleanup(){
        ArrayList<Cleanup> rows=new ArrayList<>();
        try(Cursor c=getReadableDatabase().query("replacement_cleanup",new String[]{"old_uri","new_uri","digest","size"},null,null,null,null,null)){
            while(c.moveToNext())rows.add(new Cleanup(Uri.parse(c.getString(0)),Uri.parse(c.getString(1)),c.getString(2),c.getLong(3)));
        }return rows;
    }
    synchronized boolean indexed(Uri uri){
        try(Cursor c=getReadableDatabase().query("media",new String[]{"uri"},"uri=?",new String[]{uri.toString()},null,null,null)){return c.moveToFirst();}
    }
    synchronized void finishCleanup(Uri oldUri){getWritableDatabase().delete("replacement_cleanup","old_uri=?",new String[]{oldUri.toString()});}
    String actualName(Uri uri,String fallback){
        try(Cursor c=resolver.query(uri,new String[]{MediaStore.MediaColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst()&&c.getString(0)!=null)return c.getString(0);}
        catch(Exception ignored){}return fallback;
    }
    synchronized ArrayList<Entry> entries(boolean favorites) {
        ArrayList<Entry> rows=new ArrayList<>();
        try(Cursor c=getReadableDatabase().query("media",new String[]{"uri","name","mime","date","size"},favorites?"favorite=1 AND trashed=0":"trashed=0",null,null,null,"date DESC")){
            while(c.moveToNext()){Uri u=Uri.parse(c.getString(0));if(accessible(u))rows.add(new Entry(u,c.getString(1),c.getString(2),c.getLong(3),c.getLong(4)));}
        }return rows;
    }
    synchronized String album(Uri uri) {
        try(Cursor c=getReadableDatabase().query("media",new String[]{"album"},"uri=?",new String[]{uri.toString()},null,null,null)){return c.moveToFirst()?c.getString(0):"";}
    }
    synchronized void setAlbum(Uri uri,String name){ContentValues v=new ContentValues();v.put("album",name.trim());getWritableDatabase().update("media",v,"uri=?",new String[]{uri.toString()});}
    synchronized ArrayList<String> albums(){
        ArrayList<String> out=new ArrayList<>();try(Cursor c=getReadableDatabase().rawQuery("SELECT DISTINCT album FROM media WHERE album!='' AND trashed=0 ORDER BY album",null)){while(c.moveToNext())out.add(c.getString(0));}return out;
    }
    void trash(Uri uri,boolean value)throws IOException{
        synchronized(StatusWorker.SAVE_LOCK){
            if(!indexed(uri)||!owned(uri))throw new IOException("Not an owned saved copy");
            String digest=value?StatusWorker.hash(resolver,uri,()->false).digest:"";
            SQLiteDatabase db=getWritableDatabase();
            if(value){db.beginTransaction();try{suppressCopy(db,uri,digest);db.setTransactionSuccessful();}finally{db.endTransaction();}}
            if(android.os.Build.VERSION.SDK_INT>=30){
                ContentValues media=new ContentValues();media.put(MediaStore.MediaColumns.IS_TRASHED,value?1:0);
                if(resolver.update(uri,media,null,null)<1)throw new IOException("Trash update failed");
            }
            ContentValues v=new ContentValues();v.put("trashed",value?System.currentTimeMillis():0L);
            db.update("media",v,"uri=?",new String[]{uri.toString()});
            if(!value){
                try{digest=StatusWorker.hash(resolver,uri,()->false).digest;}catch(Exception ignored){}
                db.beginTransaction();try{
                    if(!digest.isEmpty())db.delete("suppressed","token=?",new String[]{"sha:"+digest});
                    for(String table:new String[]{"media","aliases"})try(Cursor c=db.query(table,new String[]{"fingerprint"},"uri=?",new String[]{uri.toString()},null,null,null)){
                        while(c.moveToNext())db.delete("suppressed","token=?",new String[]{"key:"+c.getString(0)});
                    }
                    db.setTransactionSuccessful();
                }finally{db.endTransaction();}
            }
        }
    }
    synchronized ArrayList<Entry> trashed(){
        ArrayList<Entry> rows=new ArrayList<>();
        try(Cursor c=getReadableDatabase().query("media",new String[]{"uri","name","mime","date","size"},"trashed>0",null,null,null,"trashed DESC")){
            while(c.moveToNext())rows.add(new Entry(Uri.parse(c.getString(0)),c.getString(1),c.getString(2),c.getLong(3),c.getLong(4)));
        }return rows;
    }
    synchronized void favorite(Uri uri){getWritableDatabase().execSQL("UPDATE media SET favorite=1-favorite WHERE uri=?",new Object[]{uri.toString()});}
    synchronized void rename(Uri uri,String name)throws IOException {
        name=name.trim(); if(name.isEmpty()||name.contains("/")||name.contains("\\"))throw new IOException("Invalid name");
        ContentValues v=new ContentValues();v.put(MediaStore.MediaColumns.DISPLAY_NAME,name);
        if(resolver.update(uri,v,null,null)<1)throw new IOException("Rename failed");
        ContentValues index=new ContentValues();index.put("name",name);getWritableDatabase().update("media",index,"uri=?",new String[]{uri.toString()});
    }
    void delete(Uri uri)throws IOException{
        synchronized(StatusWorker.SAVE_LOCK){
            if(!indexed(uri)||!owned(uri))throw new IOException("Not an owned saved copy");
            String digest=StatusWorker.hash(resolver,uri,()->false).digest;
            SQLiteDatabase db=getWritableDatabase();
            // Persist the user's intent BEFORE deletion so a worker cannot restore the copy.
            db.beginTransaction();try{suppressCopy(db,uri,digest);db.setTransactionSuccessful();}finally{db.endTransaction();}
            if(resolver.delete(uri,null,null)!=1)throw new IOException("Delete failed");
            db.beginTransaction();
            try{
                db.delete("aliases","uri=?",new String[]{uri.toString()});
                db.delete("media","uri=?",new String[]{uri.toString()});
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }
    }
    Uri saveBitmap(Bitmap bitmap)throws IOException {
        String name="statuskeeper_edit_"+System.currentTimeMillis()+"_"+UUID.randomUUID().toString().substring(0,8)+".jpg";
        ContentValues v=new ContentValues();v.put(MediaStore.MediaColumns.DISPLAY_NAME,name);v.put(MediaStore.MediaColumns.MIME_TYPE,"image/jpeg");v.put(MediaStore.MediaColumns.RELATIVE_PATH,"Pictures/StatusKeeper");v.put(MediaStore.MediaColumns.IS_PENDING,1);
        Uri uri=resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),v);if(uri==null)throw new IOException("Insert failed");
        boolean success=false;try{try(OutputStream out=resolver.openOutputStream(uri,"w")){if(out==null||!bitmap.compress(Bitmap.CompressFormat.JPEG,95,out))throw new IOException("Encode failed");}
            v.clear();v.put(MediaStore.MediaColumns.IS_PENDING,0);if(resolver.update(uri,v,null,null)<1)throw new IOException("Publish failed");long size=0;try(Cursor c=resolver.query(uri,new String[]{MediaStore.MediaColumns.SIZE},null,null,null)){if(c!=null&&c.moveToFirst())size=c.getLong(0);}catch(Exception ignored){}record("edit_"+UUID.randomUUID(),uri,name,"image/jpeg",size);success=true;return uri;
        }finally{if(!success)try{resolver.delete(uri,null,null);}catch(Exception ignored){}}
    }
}
