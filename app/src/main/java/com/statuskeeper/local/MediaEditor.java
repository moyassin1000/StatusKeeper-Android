package com.statuskeeper.local;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.media.MediaMetadataRetriever;
import android.provider.MediaStore;
import android.text.*;
import android.widget.Toast;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.effect.Presentation;
import androidx.media3.transformer.*;
import com.google.zxing.*;
import com.google.zxing.common.*;
import com.google.zxing.qrcode.QRCodeWriter;
import java.io.*;
import java.util.*;

@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class MediaEditor {
    private final Activity context;
    private final LocalLibrary library;
    private Transformer transformer;
    private File output;
    private AlertDialog dialog;
    private volatile boolean cancelled;
    private int done, tool, param;
    private long duration,start,end;
    private Uri uri;
    private Runnable finished;
    MediaEditor(Activity context,LocalLibrary library){this.context=context;this.library=library;}
    static Bitmap decode(Context context,Uri uri)throws IOException {
        BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;
        try(InputStream in=context.getContentResolver().openInputStream(uri)){BitmapFactory.decodeStream(in,null,o);}
        if(o.outWidth<=0||o.outHeight<=0)throw new IOException("Invalid image");
        o.inSampleSize=1;while(Math.max(o.outWidth,o.outHeight)/o.inSampleSize>2400)o.inSampleSize*=2;
        o.inJustDecodeBounds=false;try(InputStream in=context.getContentResolver().openInputStream(uri)){Bitmap b=BitmapFactory.decodeStream(in,null,o);if(b==null)throw new IOException("Decode failed");return b;}
    }
    static Bitmap qr(String value)throws Exception {
        if(value.length()>1500)throw new IllegalArgumentException("QR too long");
        Map<EncodeHintType,Object> hints=new EnumMap<>(EncodeHintType.class);hints.put(EncodeHintType.CHARACTER_SET,"UTF-8");
        BitMatrix m=new QRCodeWriter().encode(value,BarcodeFormat.QR_CODE,768,768,hints);
        Bitmap b=Bitmap.createBitmap(768,768,Bitmap.Config.ARGB_8888);int[] pixels=new int[768*768];
        for(int y=0;y<768;y++)for(int x=0;x<768;x++)pixels[y*768+x]=m.get(x,y)?Color.BLACK:Color.WHITE;
        b.setPixels(pixels,0,768,0,0,768,768);return b;
    }
    static String readQr(Bitmap b)throws Exception {
        int w=b.getWidth(),h=b.getHeight();int[] pixels=new int[w*h];b.getPixels(pixels,0,w,0,0,w,h);
        return new MultiFormatReader().decode(new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(w,h,pixels)))).getText();
    }
    static Bitmap textCard(String text,int color){
        Bitmap b=Bitmap.createBitmap(1080,1920,Bitmap.Config.ARGB_8888);Canvas c=new Canvas(b);
        Paint bg=new Paint();bg.setShader(new LinearGradient(0,0,1080,1920,color,0xff0b101b,Shader.TileMode.CLAMP));c.drawRect(0,0,1080,1920,bg);
        TextPaint p=new TextPaint(Paint.ANTI_ALIAS_FLAG);p.setColor(Color.WHITE);p.setTextSize(64);p.setTypeface(Typeface.create("sans-serif",Typeface.BOLD));
        StaticLayout layout=StaticLayout.Builder.obtain(text,0,text.length(),p,900).setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(12,1).build();
        while(layout.getHeight()>1500&&p.getTextSize()>24){p.setTextSize(p.getTextSize()-4);layout=StaticLayout.Builder.obtain(text,0,text.length(),p,900).setAlignment(Layout.Alignment.ALIGN_CENTER).build();}
        if(layout.getHeight()>1500)throw new IllegalArgumentException("Text too long");
        c.save();c.translate(90,(1920-layout.getHeight())/2f);layout.draw(c);c.restore();return b;
    }
    void export(Uri uri,int tool,long start,long end,int param,Runnable finished){
        this.uri=uri;this.tool=tool;this.start=start;this.end=end;this.param=param;this.finished=finished;
        dialog=new AlertDialog.Builder(context).setTitle(context.getString(R.string.ui_240)).setMessage(context.getString(R.string.ui_241)).setCancelable(false).setNegativeButton(context.getString(R.string.ui_007),(d,w)->cancel()).create();dialog.show();
        new Thread(()->{try{MediaMetadataRetriever r=new MediaMetadataRetriever();try{r.setDataSource(context,uri);duration=Long.parseLong(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));}finally{r.release();}
            context.runOnUiThread(()->{if(!cancelled){if(tool==5&&(start>=duration||end>duration+1000)){fail(context.getString(R.string.ui_242));return;}if(tool==6&&(duration/(param*1000L)>100)){fail(context.getString(R.string.ui_243));return;}next();}});
        }catch(Exception e){context.runOnUiThread(()->{if(!cancelled)fail(context.getString(R.string.ui_244));});}}).start();
    }
    private void next(){
        if(cancelled)return;
        long s=tool==6?done*param*1000L:tool==5?start:0;
        if(s>=duration){complete();return;}
        long e=tool==6?Math.min(duration,s+param*1000L):tool==5?Math.min(end,duration):duration;
        try{
            output=File.createTempFile("statuskeeper_",".mp4",context.getCacheDir());if(!output.delete())throw new IOException("Temp path");
            MediaItem.Builder media=new MediaItem.Builder().setUri(uri);
            if(tool==5||tool==6)media.setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(s).setEndPositionMs(e).build());
            EditedMediaItem.Builder edited=new EditedMediaItem.Builder(media.build());
            if(tool==8)edited.setRemoveVideo(true);
            if(tool==7)edited.setEffects(new Effects(Collections.emptyList(),Collections.singletonList(Presentation.createForHeight(param))));
            Transformer.Builder builder=new Transformer.Builder(context).setAudioMimeType(MimeTypes.AUDIO_AAC);
            if(tool!=8)builder.setVideoMimeType(MimeTypes.VIDEO_H264);
            transformer=builder.addListener(new Transformer.Listener(){
                @Override public void onCompleted(Composition composition,ExportResult result){
                    File file=output;transformer=null;
                    new Thread(()->{try{if(cancelled){file.delete();return;}publish(file,tool==8);file.delete();context.runOnUiThread(()->{if(cancelled)return;done++;if(tool==6){dialog.setMessage(context.getString(R.string.ui_207)+done+context.getString(R.string.ui_245));next();}else complete();});}catch(Exception ex){file.delete();context.runOnUiThread(()->{if(!cancelled)fail(context.getString(R.string.ui_246));});}}).start();
                }
                @Override public void onError(Composition composition,ExportResult result,ExportException exception){fail(context.getString(R.string.ui_247));}
            }).build();
            transformer.start(edited.build(),output.getAbsolutePath());
        }catch(Exception e1){fail(context.getString(R.string.ui_248));}
    }
    private void publish(File file,boolean audio)throws IOException{
        ContentResolver resolver=context.getContentResolver();String name="statuskeeper_"+System.currentTimeMillis()+(audio?".m4a":".mp4");
        String mime=audio?"audio/mp4":"video/mp4";long size=file.length();
        ContentValues v=new ContentValues();v.put(MediaStore.MediaColumns.DISPLAY_NAME,name);v.put(MediaStore.MediaColumns.MIME_TYPE,mime);v.put(MediaStore.MediaColumns.RELATIVE_PATH,(audio?"Music":"Movies")+"/StatusKeeper");v.put(MediaStore.MediaColumns.IS_PENDING,1);
        Uri dest=resolver.insert(audio?MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY):MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),v);
        if(dest==null)throw new IOException("Insert");boolean ok=false;
        try{try(InputStream in=new FileInputStream(file);OutputStream out=resolver.openOutputStream(dest)){if(out==null)throw new IOException("Output");byte[] buf=new byte[65536];int n;while((n=in.read(buf))!=-1){if(cancelled)throw new IOException("Cancelled");out.write(buf,0,n);}}
            v.clear();v.put(MediaStore.MediaColumns.IS_PENDING,0);if(resolver.update(dest,v,null,null)<1)throw new IOException("Publish");
            if(!audio)library.record("edit_"+UUID.randomUUID(),dest,name,mime,size);ok=true;
        }finally{if(!ok)resolver.delete(dest,null,null);}
    }
    void cancel(){if(cancelled)return;cancelled=true;if(transformer!=null)transformer.cancel();if(output!=null)output.delete();close();}
    private void complete(){Toast.makeText(context,context.getString(R.string.ui_207)+done+context.getString(R.string.ui_249),Toast.LENGTH_LONG).show();close();}
    private void fail(String message){if(cancelled)return;cancelled=true;if(transformer!=null)transformer.cancel();if(output!=null)output.delete();Toast.makeText(context,message,Toast.LENGTH_LONG).show();close();}
    private void close(){if(dialog!=null&&dialog.isShowing())dialog.dismiss();if(finished!=null){Runnable callback=finished;finished=null;callback.run();}}
}