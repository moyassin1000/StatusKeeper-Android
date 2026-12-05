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
    LocalLibrary(Context context) { super(context, "library.db", null, 3); resolver=context.getContentResolver(); }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE aliases (fingerprint TEXT PRIMARY KEY, uri TEXT NOT NULL)");
        db.execSQL("CREATE TABLE media (fingerprint TEXT PRIMARY KEY, uri TEXT UNIQUE NOT NULL, name TEXT NOT NULL, mime TEXT NOT NULL, date INTEGER NOT NULL, size INTEGER NOT NULL, favorite INTEGER NOT NULL DEFAULT 0, album TEXT NOT NULL DEFAULT '', trashed INTEGER NOT NULL DEFAULT 0, digest TEXT NOT NULL DEFAULT '', source_name TEXT NOT NULL DEFAULT '')");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion) {
        if(oldVersion<2){
            db.execSQL("ALTER TABLE media ADD COLUMN album TEXT NOT NULL DEFAULT ''");
            db.execSQL("ALTER TABLE media ADD COLUMN trashed INTEGER NOT NULL DEFAULT 0");
            db.execSQL("ALTER TABLE media ADD COLUMN digest TEXT NOT NULL DEFAULT ''");
            db.execSQL("CREATE TABLE aliases (fingerprint TEXT PRIMARY KEY, uri TEXT NOT NULL)");
        }
        if(oldVersion<3)db.execSQL("ALTER TABLE media ADD COLUMN source_name TEXT NOT NULL DEFAULT ''");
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
    synchronized Entry findDuplicate(String digest,String sourceName,String mime,long size){
        if(digest==null||digest.isEmpty())return null;
        try(Cursor c=getReadableDatabase().query("media",new String[]{"uri","name","mime","date","size","source_name","digest"},
            "digest=? AND mime=? AND trashed=0",new String[]{digest,mime},null,null,"date DESC")){
            while(c.moveToNext()){
                Uri u=Uri.parse(c.getString(0));if(!accessible(u))continue;
                if(MediaRules.isExactDuplicate(digest,c.getString(6),sourceName,c.getString(5),mime,c.getString(2),size,c.getLong(4)))
                    return new Entry(u,c.getString(1),c.getString(2),c.getLong(3),c.getLong(4));
            }
        }return null;
    }
    synchronized void linkAlias(String fingerprint,Uri uri){
        ContentValues a=new ContentValues();a.put("fingerprint",fingerprint);a.put("uri",uri.toString());
        getWritableDatabase().insertWithOnConflict("aliases",null,a,SQLiteDatabase.CONFLICT_REPLACE);
    }
    synchronized void record(String key,Uri uri,String name,String mime,long size){record(key,uri,name,mime,size,name);}
    synchronized void record(String key,Uri uri,String name,String mime,long size,String sourceName){
        ContentValues v=new ContentValues();v.put("fingerprint",key);v.put("uri",uri.toString());v.put("name",name);v.put("mime",mime);v.put("date",System.currentTimeMillis());v.put("size",size);v.put("source_name",sourceName==null?"":sourceName);
        SQLiteDatabase db=getWritableDatabase();db.delete("aliases","fingerprint=?",new String[]{key});
        db.insertWithOnConflict("media",null,v,SQLiteDatabase.CONFLICT_REPLACE);
    }
    synchronized void replaceSaved(Uri oldUri,Uri newUri,String digest,String sourceName,long size)throws IOException{
        SQLiteDatabase db=getWritableDatabase();ContentValues v=new ContentValues();
        v.put("uri",newUri.toString());v.put("digest",digest);v.put("source_name",sourceName==null?"":sourceName);v.put("size",size);v.put("date",System.currentTimeMillis());
        db.beginTransaction();
        try{
            if(db.update("media",v,"uri=?",new String[]{oldUri.toString()})<1)throw new IOException("Saved entry disappeared");
            ContentValues alias=new ContentValues();alias.put("uri",newUri.toString());
            db.update("aliases",alias,"uri=?",new String[]{oldUri.toString()});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        boolean removed;
        try{removed=resolver.delete(oldUri,null,null)>0||!accessible(oldUri);}catch(Exception e){removed=!accessible(oldUri);}
        if(!removed){
            db.beginTransaction();
            try{
                ContentValues rollback=new ContentValues();rollback.put("uri",oldUri.toString());
                db.update("media",rollback,"uri=?",new String[]{newUri.toString()});
                db.update("aliases",rollback,"uri=?",new String[]{newUri.toString()});
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
            throw new IOException("Could not remove previous saved copy");
        }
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
    synchronized void trash(Uri uri,boolean value)throws IOException {
        if(android.os.Build.VERSION.SDK_INT>=30){
            ContentValues media=new ContentValues();media.put(MediaStore.MediaColumns.IS_TRASHED,value?1:0);
            if(resolver.update(uri,media,null,null)<1)throw new IOException("Trash update failed");
        }
        ContentValues v=new ContentValues();v.put("trashed",value?System.currentTimeMillis():0L);
        getWritableDatabase().update("media",v,"uri=?",new String[]{uri.toString()});
    }
    synchronized ArrayList<Entry> trashed(){
        ArrayList<Entry> rows=new ArrayList<>();
        try(Cursor c=getReadableDatabase().query("media",new String[]{"uri","name","mime","date","size"},"trashed>0",null,null,null,"trashed DESC")){
            while(c.moveToNext())rows.add(new Entry(Uri.parse(c.getString(0)),c.getString(1),c.getString(2),c.getLong(3),c.getLong(4)));
        }return rows;
    }
    synchronized boolean linkDuplicate(String key,String digest) {
        try(Cursor c=getReadableDatabase().query("media",new String[]{"uri"},"digest=? AND trashed=0",new String[]{digest},null,null,null)){
            while(c.moveToNext()){String u=c.getString(0);if(!accessible(Uri.parse(u)))continue;
                ContentValues a=new ContentValues();a.put("fingerprint",key);a.put("uri",u);getWritableDatabase().insertWithOnConflict("aliases",null,a,SQLiteDatabase.CONFLICT_REPLACE);return true;}
        }return false;
    }
    synchronized void setDigest(Uri uri,String digest){ContentValues v=new ContentValues();v.put("digest",digest);getWritableDatabase().update("media",v,"uri=?",new String[]{uri.toString()});}
    synchronized void favorite(Uri uri){getWritableDatabase().execSQL("UPDATE media SET favorite=1-favorite WHERE uri=?",new Object[]{uri.toString()});}
    synchronized void rename(Uri uri,String name)throws IOException {
        name=name.trim(); if(name.isEmpty()||name.contains("/")||name.contains("\\"))throw new IOException("Invalid name");
        ContentValues v=new ContentValues();v.put(MediaStore.MediaColumns.DISPLAY_NAME,name);
        if(resolver.update(uri,v,null,null)<1)throw new IOException("Rename failed");
        ContentValues index=new ContentValues();index.put("name",name);getWritableDatabase().update("media",index,"uri=?",new String[]{uri.toString()});
    }
    synchronized void delete(Uri uri)throws IOException {
        if(resolver.delete(uri,null,null)<1&&accessible(uri))throw new IOException("Delete failed");
        getWritableDatabase().delete("aliases","uri=?",new String[]{uri.toString()});
        getWritableDatabase().delete("media","uri=?",new String[]{uri.toString()});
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
