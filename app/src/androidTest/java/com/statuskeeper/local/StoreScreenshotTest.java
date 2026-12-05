package com.statuskeeper.local;

import android.app.*;
import android.content.*;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;

import static org.junit.Assert.*;

public final class StoreScreenshotTest {
    private final Instrumentation ins=InstrumentationRegistry.getInstrumentation();
    private final Context ctx=ins.getTargetContext();
    private final UiAutomation ui=ins.getUiAutomation();
    private MainActivity activity;
    private File dir;
    private void pause(long ms){SystemClock.sleep(ms);ins.waitForIdleSync();}
    private void shell(String cmd)throws Exception{
        try(ParcelFileDescriptor p=ui.executeShellCommand(cmd); InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(p)){byte[] b=new byte[4096];while(in.read(b)!=-1){}}
    }
    private void click(int id){
        ins.runOnMainSync(()->{View v=activity.findViewById(id);assertNotNull("view "+id,v);assertTrue("invisible "+id,v.isShown());v.performClick();});
        pause(800);
    }
    private AccessibilityNodeInfo find(AccessibilityNodeInfo n,String id,String phrase){
        if(n==null)return null;
        String t=String.valueOf(n.getText());
        if((id!=null && id.equals(n.getViewIdResourceName())) || (phrase!=null && t.toLowerCase(Locale.ROOT).contains(phrase.toLowerCase(Locale.ROOT))))return n;
        for(int i=0;i<n.getChildCount();i++){AccessibilityNodeInfo x=find(n.getChild(i),id,phrase);if(x!=null)return x;}
        return null;
    }
    private boolean press(String id,String text,long timeout)throws Exception{
        long until=SystemClock.uptimeMillis()+timeout;
        do{
            AccessibilityNodeInfo n=find(ui.getRootInActiveWindow(),id,text);
            if(n!=null && n.isVisibleToUser() && n.isEnabled()){
                Rect r=new Rect();n.getBoundsInScreen(r);
                if(!r.isEmpty()){shell("input tap "+r.centerX()+" "+r.centerY());pause(700);return true;}
            }
            pause(250);
        }while(SystemClock.uptimeMillis()<until);
        return false;
    }
    private void screenshot(String name)throws Exception{
        pause(900);
        Bitmap b=ui.takeScreenshot();
        assertNotNull(b);
        try(FileOutputStream f=new FileOutputStream(new File(dir,name+".png"))){assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,f));}
        finally{b.recycle();}
    }
    private int gridCount(){
        final int[] out={0};
        ins.runOnMainSync(()->{GridView g=activity.findViewById(R.id.grid);out[0]=g.getAdapter()==null?0:g.getAdapter().getCount();});
        return out[0];
    }
    private boolean waitGrid(int count,long timeout){
        long end=SystemClock.uptimeMillis()+timeout;
        while(SystemClock.uptimeMillis()<end){if(gridCount()>=count){pause(1200);return true;}pause(250);}
        return false;
    }
    private void firstThumb(){
        ins.runOnMainSync(()->{GridView g=activity.findViewById(R.id.grid);assertTrue(g.getChildCount()>0);View thumb=g.getChildAt(0).findViewById(R.id.thumbnail);assertNotNull(thumb);thumb.performClick();});
        pause(1600);
    }
    private void back()throws Exception{shell("input keyevent 4");pause(900);}
    private void seedSaved()throws Exception{
        LocalLibrary lib=new LocalLibrary(ctx);
        try{
            String[] names=ins.getContext().getAssets().list("store-demo");
            assertNotNull(names);Arrays.sort(names);
            for(String n:names){
                boolean video=n.endsWith(".mp4");
                String mime=video?"video/mp4":"image/jpeg";
                ContentValues values=new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME,"Demo-"+n);
                values.put(MediaStore.MediaColumns.MIME_TYPE,mime);
                values.put(MediaStore.MediaColumns.RELATIVE_PATH,(video?"Movies":"Pictures")+"/StatusKeeper");
                values.put(MediaStore.MediaColumns.IS_PENDING,1);
                Uri u=ctx.getContentResolver().insert(video?MediaStore.Video.Media.EXTERNAL_CONTENT_URI:MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values);
                assertNotNull(u);
                long size=0;MessageDigest sha=MessageDigest.getInstance("SHA-256");
                try(InputStream in=ins.getContext().getAssets().open("store-demo/"+n);OutputStream out=ctx.getContentResolver().openOutputStream(u)){
                    assertNotNull(out);byte[] buf=new byte[65536];int k;while((k=in.read(buf))!=-1){out.write(buf,0,k);sha.update(buf,0,k);size+=k;}
                }
                ContentValues done=new ContentValues();done.put(MediaStore.MediaColumns.IS_PENDING,0);ctx.getContentResolver().update(u,done,null,null);
                StringBuilder digest=new StringBuilder();for(byte b:sha.digest())digest.append(String.format(Locale.ROOT,"%02x",b&255));
                lib.recordVerified("demo-"+n,u,"Demo-"+n,mime,size,n,digest.toString());
                if(n.startsWith("01")||n.startsWith("02")||n.startsWith("03"))lib.favorite(u);
                SystemClock.sleep(30);
            }
        }finally{lib.close();}
    }
    @Test public void capture()throws Exception{
        dir=new File(ctx.getFilesDir(),"store-capture");assertTrue(dir.isDirectory()||dir.mkdirs());
        ctx.getSharedPreferences("statuskeeper_settings",Context.MODE_PRIVATE).edit()
          .putString("app_language","ar").putBoolean("onboarding_done",true).putBoolean("guided_link_v21",true)
          .putBoolean("test_ads_enabled",false).putBoolean("background_scan",false).putBoolean("auto_save",false)
          .putInt("appearance",0).putInt("grid_columns",3).commit();
        activity=(MainActivity)ins.startActivitySync(new Intent(ctx,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        pause(1700);
        screenshot("01-home");
        // Try the actual system folder picker. No simulated permission grant.
        boolean linked=false;
        try{
            click(R.id.connectButton);
            boolean picked=press("com.google.android.documentsui:id/action_menu_select","use this folder",5000)
                ||press("com.android.documentsui:id/action_menu_select","use this folder",2000)
                ||press(null,"استخدام هذا المجلد",2000);
            if(picked){
                press("android:id/button1","allow",4000);
                linked=waitGrid(2,8000);
            }
            if(linked){
                screenshot("02-statuses");
                click(R.id.imagesFilter);assertTrue(waitGrid(1,3000));firstThumb();screenshot("03-status-preview");
                if(press("com.statuskeeper.local:id/previewSave",null,2500)){
                    pause(2000);
                    if(press("com.statuskeeper.local:id/previewSave",null,2500)
                        &&press(null,"الملف موجود بالفعل",2500)) screenshot("04-duplicate");
                }
                // Back out of any duplicate dialog and preview, if present.
                if(find(ui.getRootInActiveWindow(),"com.statuskeeper.local:id/previewClose",null)==null)back();
                if(!press("com.statuskeeper.local:id/previewClose",null,1800))back();
            }else{
                back();pause(500);
            }
        }catch(Exception e){android.util.Log.w("StoreCapture","Source picker unavailable",e);try{back();}catch(Exception ignored){}}
        // Fresh emulator library contains only synthetic, local sample media.
        seedSaved();
        // Return to actual main activity if an external picker remains.
        activity=(MainActivity)ins.startActivitySync(new Intent(ctx,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP));
        pause(1300);click(R.id.savedTab);click(R.id.allFilter);assertTrue(waitGrid(6,10000));screenshot("05-saved-library");
        click(R.id.imagesFilter);assertTrue(waitGrid(1,3000));firstThumb();screenshot("06-image-preview");
        assertTrue(press("com.statuskeeper.local:id/previewEdit",null,3000));pause(1200);screenshot("07-image-editor");
        assertTrue(press("com.statuskeeper.local:id/previewClose",null,3000));
        click(R.id.videosFilter);assertTrue(waitGrid(1,5000));firstThumb();
        if(press("com.statuskeeper.local:id/previewTrim",null,3000)){pause(900);screenshot("08-video-tools");}
        assertTrue(press("com.statuskeeper.local:id/previewClose",null,3000));
        click(R.id.favoritesTab);click(R.id.allFilter);assertTrue(waitGrid(1,5000));screenshot("09-favorites");
        click(R.id.settingsTab);screenshot("10-settings");
        // Vault window is FLAG_SECURE: intentionally do not bypass Android's screenshot protection.
        back();
    }
}