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
    LocalLibrary(Context context) { super(context, "library.db", null, 1); resolver=context.getContentResolver(); }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE media (fingerprint TEXT PRIMARY KEY, uri TEXT UNIQUE NOT NULL, name TEXT NOT NULL, mime TEXT NOT NULL, date INTEGER NOT NULL, size INTEGER NOT NULL, favorite INTEGER NOT NULL DEFAULT 0)");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int oldVersion,int newVersion) { throw new IllegalStateException("Unsupported migration"); }
    static final class Entry {
        final Uri uri; final String name,mime; final long date,size;
        Entry(Uri uri,String name,String mime,long date,long size){this.uri=uri;this.name=name;this.mime=mime;this.date=date;this.size=size;}
    }
    private boolean accessible(Uri uri) {
        try(Cursor c=resolver.query(uri,new String[]{MediaStore.MediaColumns._ID},null,null,null)){return c!=null&&c.moveToFirst();}
        catch(Exception e){return false;}
    }
    synchronized boolean contains(String key) {
        try(Cursor c=getReadableDatabase().query("media",new String[]{"uri"},"fingerprint=?",new String[]{key},null,null,null)){
            return c.moveToFirst() && accessible(Uri.parse(c.getString(0)));
        }
    }
    synchronized void record(String key,Uri uri,String name,String mime,long size){
        ContentValues v=new ContentValues();v.put("fingerprint",key);v.put("uri",uri.toString());v.put("name",name);v.put("mime",mime);v.put("date",System.currentTimeMillis());v.put("size",size);
        getWritableDatabase().insertWithOnConflict("media",null,v,SQLiteDatabase.CONFLICT_REPLACE);
    }
    synchronized ArrayList<Entry> entries(boolean favorites) {
        ArrayList<Entry> rows=new ArrayList<>();
        try(Cursor c=getReadableDatabase().query("media",new String[]{"uri","name","mime","date","size"},favorites?"favorite=1":null,null,null,null,"date DESC")){
            while(c.moveToNext()){Uri u=Uri.parse(c.getString(0));if(accessible(u))rows.add(new Entry(u,c.getString(1),c.getString(2),c.getLong(3),c.getLong(4)));}
        }return rows;
    }
    synchronized void favorite(Uri uri){getWritableDatabase().execSQL("UPDATE media SET favorite=1-favorite WHERE uri=?",new Object[]{uri.toString()});}
    synchronized void rename(Uri uri,String name)throws IOException {
        name=name.trim(); if(name.isEmpty()||name.contains("/")||name.contains("\\"))throw new IOException("Invalid name");
        ContentValues v=new ContentValues();v.put(MediaStore.MediaColumns.DISPLAY_NAME,name);
        if(resolver.update(uri,v,null,null)<1)throw new IOException("Rename failed");
        ContentValues index=new ContentValues();index.put("name",name);getWritableDatabase().update("media",index,"uri=?",new String[]{uri.toString()});
    }
    synchronized void delete(Uri uri)throws IOException {
        if(resolver.delete(uri,null,null)<1&&accessible(uri))throw new IOException("Delete failed");
        getWritableDatabase().delete("media","uri=?",new String[]{uri.toString()});
    }
    Uri saveBitmap(Bitmap bitmap)throws IOException {
        String name="statuskeeper_edit_"+System.currentTimeMillis()+".jpg";
        ContentValues v=new ContentValues();v.put(MediaStore.MediaColumns.DISPLAY_NAME,name);v.put(MediaStore.MediaColumns.MIME_TYPE,"image/jpeg");v.put(MediaStore.MediaColumns.RELATIVE_PATH,"Pictures/StatusKeeper");v.put(MediaStore.MediaColumns.IS_PENDING,1);
        Uri uri=resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),v);if(uri==null)throw new IOException("Insert failed");
        boolean success=false;try{try(OutputStream out=resolver.openOutputStream(uri,"w")){if(out==null||!bitmap.compress(Bitmap.CompressFormat.JPEG,95,out))throw new IOException("Encode failed");}
            v.clear();v.put(MediaStore.MediaColumns.IS_PENDING,0);if(resolver.update(uri,v,null,null)<1)throw new IOException("Publish failed");record("edit_"+UUID.randomUUID(),uri,name,"image/jpeg",0);success=true;return uri;
        }finally{if(!success)try{resolver.delete(uri,null,null);}catch(Exception ignored){}}
    }
}
