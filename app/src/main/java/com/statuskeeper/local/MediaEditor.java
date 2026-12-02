package com.statuskeeper.local;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.media.MediaMetadataRetriever;
import android.provider.MediaStore;
import android.widget.Toast;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.transformer.*;
import java.io.*;
import java.util.UUID;

@androidx.annotation.OptIn(markerClass=androidx.media3.common.util.UnstableApi.class)
final class MediaEditor {
    private final Activity context;
    private final LocalLibrary library;
    private Transformer transformer;
    private File output;
    private AlertDialog dialog;
    private volatile boolean cancelled;
    private Runnable finished;
    MediaEditor(Activity context,LocalLibrary library){this.context=context;this.library=library;}

    static Bitmap decode(Context context,Uri uri)throws IOException{
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.getContentResolver(),uri),(decoder,info,source)->{
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            int width=info.getSize().getWidth(),height=info.getSize().getHeight();
            double scale=Math.min(1.0,2400.0/Math.max(width,height));
            decoder.setTargetSize(Math.max(1,(int)Math.round(width*scale)),Math.max(1,(int)Math.round(height*scale)));
        });
    }

    void export(Uri uri,boolean audio,long start,long end,Runnable finished){
        this.finished=finished;
        dialog=new AlertDialog.Builder(context).setTitle(context.getString(audio?R.string.ui_041:R.string.ui_038))
            .setMessage(context.getString(R.string.ui_241)).setCancelable(false)
            .setNegativeButton(context.getString(R.string.ui_007),(d,w)->cancel()).create();
        dialog.show();
        new Thread(()->{
            try{
                MediaMetadataRetriever r=new MediaMetadataRetriever();
                long duration;boolean hasAudio;
                try{
                    r.setDataSource(context,uri);
                    duration=Long.parseLong(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
                    hasAudio="yes".equalsIgnoreCase(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO));
                }finally{r.release();}
                context.runOnUiThread(()->{
                    if(cancelled)return;
                    if(audio&&!hasAudio){fail(context.getString(R.string.preview_no_audio));return;}
                    if(!audio&&(start<0||start>=duration||end<=start||end>duration+1000)){fail(context.getString(R.string.ui_242));return;}
                    begin(uri,audio,start,Math.min(end,duration));
                });
            }catch(Exception e){context.runOnUiThread(()->{if(!cancelled)fail(context.getString(R.string.ui_244));});}
        }).start();
    }
    private void begin(Uri uri,boolean audio,long start,long end){
        if(cancelled)return;
        try{
            output=File.createTempFile("statuskeeper_",".mp4",context.getCacheDir());
            if(!output.delete())throw new IOException("Temp path");
            MediaItem.Builder media=new MediaItem.Builder().setUri(uri);
            if(!audio)media.setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder().setStartPositionMs(start).setEndPositionMs(end).build());
            EditedMediaItem.Builder edited=new EditedMediaItem.Builder(media.build());
            if(audio)edited.setRemoveVideo(true);
            Transformer.Builder builder=new Transformer.Builder(context).setAudioMimeType(MimeTypes.AUDIO_AAC);
            if(!audio)builder.setVideoMimeType(MimeTypes.VIDEO_H264);
            transformer=builder.addListener(new Transformer.Listener(){
                @Override public void onCompleted(Composition composition,ExportResult result){
                    File file=output;transformer=null;
                    new Thread(()->{
                        try{
                            if(cancelled)return;
                            publish(file,audio);
                            context.runOnUiThread(()->{if(!cancelled){Toast.makeText(context,context.getString(audio?R.string.preview_audio_saved:R.string.preview_video_saved),Toast.LENGTH_LONG).show();close();}});
                        }catch(Exception ex){context.runOnUiThread(()->{if(!cancelled)fail(context.getString(R.string.ui_246));});}
                        finally{file.delete();}
                    }).start();
                }
                @Override public void onError(Composition composition,ExportResult result,ExportException exception){fail(context.getString(R.string.ui_247));}
            }).build();
            transformer.start(edited.build(),output.getAbsolutePath());
        }catch(Exception e){fail(context.getString(R.string.ui_248));}
    }
    private void publish(File file,boolean audio)throws IOException{
        ContentResolver resolver=context.getContentResolver();
        String name="statuskeeper_"+System.currentTimeMillis()+"_"+UUID.randomUUID().toString().substring(0,8)+(audio?".m4a":".mp4");
        String mime=audio?"audio/mp4":"video/mp4";long size=file.length();
        ContentValues v=new ContentValues();v.put(MediaStore.MediaColumns.DISPLAY_NAME,name);v.put(MediaStore.MediaColumns.MIME_TYPE,mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH,(audio?"Music":"Movies")+"/StatusKeeper");v.put(MediaStore.MediaColumns.IS_PENDING,1);
        Uri dest=resolver.insert(audio?MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY):MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),v);
        if(dest==null)throw new IOException("Insert");boolean ok=false;
        try{
            try(InputStream in=new FileInputStream(file);OutputStream out=resolver.openOutputStream(dest)){
                if(out==null)throw new IOException("Output");byte[] buf=new byte[65536];int n;
                while((n=in.read(buf))!=-1){if(cancelled)throw new IOException("Cancelled");out.write(buf,0,n);}
            }
            if(cancelled)throw new IOException("Cancelled");
            v.clear();v.put(MediaStore.MediaColumns.IS_PENDING,0);if(resolver.update(dest,v,null,null)<1)throw new IOException("Publish");
            if(!audio)library.record("edit_"+UUID.randomUUID(),dest,name,mime,size);ok=true;
        }finally{if(!ok)try{resolver.delete(dest,null,null);}catch(Exception ignored){}}
    }
    void cancel(){if(cancelled)return;cancelled=true;if(transformer!=null)transformer.cancel();if(output!=null)output.delete();close();}
    private void fail(String message){if(cancelled)return;cancelled=true;if(transformer!=null)transformer.cancel();if(output!=null)output.delete();Toast.makeText(context,message,Toast.LENGTH_LONG).show();close();}
    private void close(){if(dialog!=null&&dialog.isShowing())dialog.dismiss();if(finished!=null){Runnable callback=finished;finished=null;callback.run();}}
}
