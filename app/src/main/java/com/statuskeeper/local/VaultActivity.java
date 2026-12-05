package com.statuskeeper.local;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.hardware.biometrics.BiometricPrompt;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.security.keystore.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.security.KeyStore;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

public final class VaultActivity extends Activity {
    private static final String ALIAS="statuskeeper_vault_v1";
    private static final int MAX=16*1024*1024, PICK=201;
    private final java.util.concurrent.ExecutorService io=java.util.concurrent.Executors.newSingleThreadExecutor();
    private final ArrayList<Item> items=new ArrayList<>();
    private LinearLayout list;
    private boolean unlocked=false, busy=false;
    private CancellationSignal auth;
    private static final class Item {final File file;final String name,mime;final byte[] bytes;
        Item(File f,String n,String m,byte[] b){file=f;name=n;mime=m;bytes=b;}}
    @Override protected void attachBaseContext(Context base){
        String lang=base.getSharedPreferences("statuskeeper_settings",MODE_PRIVATE).getString("app_language","ar");
        android.content.res.Configuration cfg=new android.content.res.Configuration(base.getResources().getConfiguration());
        Locale locale=Locale.forLanguageTag(lang);cfg.setLocale(locale);cfg.setLayoutDirection(locale);
        super.attachBaseContext(base.createConfigurationContext(cfg));
    }
    @Override public void onCreate(Bundle state){super.onCreate(state);setTheme(R.style.AppThemeDark);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setLayoutDirection(View.LAYOUT_DIRECTION_LOCALE);root.setBackgroundColor(0xff0b101b);
        int pad=dp(16);root.setPadding(pad,pad,pad,pad);
        if(Build.VERSION.SDK_INT>=35)root.setOnApplyWindowInsetsListener((v,insets)->{android.graphics.Insets b=insets.getInsets(WindowInsets.Type.systemBars());v.setPadding(pad+b.left,pad+b.top,pad+b.right,pad+b.bottom);return insets;});
        TextView title=text(getString(R.string.ui_221),24);root.addView(title);
        TextView note=text(getString(R.string.ui_222),14);root.addView(note);
        Button unlock=new Button(this);unlock.setText(getString(R.string.ui_223));unlock.setOnClickListener(v->authenticate(this::refresh));root.addView(unlock);
        Button add=new Button(this);add.setText(PremiumAccess.mark(this,getString(R.string.ui_224),PremiumPolicy.Feature.VAULT_IMPORT));add.setOnClickListener(v->{
            if(!PremiumAccess.require(this,PremiumPolicy.Feature.VAULT_IMPORT))return;
            Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"image/*","video/*"});i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);try{startActivityForResult(i,PICK);}catch(Exception e){message(getString(R.string.ui_225));}
        });root.addView(add);
        ScrollView scroll=new ScrollView(this);list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);scroll.addView(list);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);root.requestApplyInsets();
    }
    private int dp(int v){return Math.round(v*getResources().getDisplayMetrics().density);}
    private TextView text(String s,int size){TextView t=new TextView(this);t.setTextColor(Color.WHITE);t.setTextSize(size);t.setText(s);t.setPadding(0,dp(10),0,dp(10));return t;}
    private void message(String s){if(!isFinishing()&&!isDestroyed())Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    private File directory(){File f=new File(getNoBackupFilesDir(),"vault");if(!f.exists()&&!f.mkdirs())throw new IllegalStateException("Vault directory");return f;}
    private javax.crypto.SecretKey key()throws Exception{
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);
        if(!store.containsAlias(ALIAS)){
            File[] existing=directory().listFiles((dir,name)->name.endsWith(".vault"));
            if(existing!=null&&existing.length>0)throw new IllegalStateException("Encryption key unavailable");
            KeyGenParameterSpec.Builder spec=new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
              .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).setUserAuthenticationRequired(true);
            if(Build.VERSION.SDK_INT>=30)spec.setUserAuthenticationParameters(60,KeyProperties.AUTH_BIOMETRIC_STRONG|KeyProperties.AUTH_DEVICE_CREDENTIAL);
            else spec.setUserAuthenticationValidityDurationSeconds(60);
            KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");generator.init(spec.build());generator.generateKey();
        }
        return (javax.crypto.SecretKey)store.getKey(ALIAS,null);
    }
    private void authenticate(Runnable action){
        if(busy)return;
        KeyguardManager guard=getSystemService(KeyguardManager.class);
        if(guard==null||!guard.isDeviceSecure()){message(getString(R.string.ui_226));return;}
        try{
            // Create the auth-bound key before requesting authentication.
            key();
            BiometricPrompt.Builder builder=new BiometricPrompt.Builder(this).setTitle(getString(R.string.ui_227)).setSubtitle(getString(R.string.ui_228));
            if(Build.VERSION.SDK_INT>=30)builder.setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG|android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL);
            else builder.setDeviceCredentialAllowed(true);
            auth=new CancellationSignal();
            builder.build().authenticate(auth,getMainExecutor(),new BiometricPrompt.AuthenticationCallback(){
                @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result){if(isFinishing()||isDestroyed())return;unlocked=true;action.run();}
                @Override public void onAuthenticationError(int code,CharSequence error){unlocked=false;clearList();message(error.toString());}
            });
        }catch(Exception e){message(getString(R.string.ui_229));}
    }
    private byte[] bounded(InputStream in,int max)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[65536];int n,total=0;
        while((n=in.read(buf))!=-1){total+=n;if(total>max)throw new IOException("File too large");out.write(buf,0,n);}return out.toByteArray();
    }
    private Item read(File f)throws Exception{
        byte[] iv,ciphertext;
        try(DataInputStream in=new DataInputStream(new FileInputStream(f))){if(in.readInt()!=0x53564c54)throw new IOException("Invalid vault");int n=in.readUnsignedByte();if(n!=12)throw new IOException("Invalid IV");iv=new byte[n];in.readFully(iv);ciphertext=bounded(in,MAX+65536);}
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,iv));cipher.updateAAD(f.getName().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        byte[] clear=cipher.doFinal(ciphertext);
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(clear))){String name=in.readUTF(),mime=in.readUTF();int size=in.readInt();if(size<0||size>MAX||size!=in.available())throw new IOException("Invalid payload");byte[] data=new byte[size];in.readFully(data);return new Item(f,name,mime,data);}
        finally{Arrays.fill(clear,(byte)0);}
    }
    private void importFile(Uri uri)throws Exception{
        if(!PremiumAccess.allowed(this,PremiumPolicy.Feature.VAULT_IMPORT))throw new IOException("Preview feature locked");
        ContentResolver resolver=getContentResolver();String mime=resolver.getType(uri);if(mime==null||!(mime.startsWith("image/")||mime.startsWith("video/")))throw new IOException("Unsupported file");
        String name="media";try(android.database.Cursor c=resolver.query(uri,new String[]{android.provider.OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst()&&c.getString(0)!=null)name=c.getString(0);}
        name=name.replaceAll("[/\\\\]","_");if(name.length()>200)name=name.substring(0,200);
        byte[] data;try(InputStream in=resolver.openInputStream(uri)){if(in==null)throw new IOException("Input");data=bounded(in,MAX);}
        File file=new File(directory(),UUID.randomUUID()+".vault"),tmp=new File(directory(),file.getName()+".tmp");
        ByteArrayOutputStream packed=new ByteArrayOutputStream();try(DataOutputStream d=new DataOutputStream(packed)){d.writeUTF(name);d.writeUTF(mime);d.writeInt(data.length);d.write(data);}finally{Arrays.fill(data,(byte)0);}
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key());cipher.updateAAD(file.getName().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        byte[] plain=packed.toByteArray();byte[] encrypted;try{encrypted=cipher.doFinal(plain);}finally{Arrays.fill(plain,(byte)0);}
        try{try(FileOutputStream stream=new FileOutputStream(tmp);DataOutputStream d=new DataOutputStream(stream)){d.writeInt(0x53564c54);d.writeByte(cipher.getIV().length);d.write(cipher.getIV());d.write(encrypted);d.flush();stream.getFD().sync();}if(!tmp.renameTo(file))throw new IOException("Save failed");}finally{tmp.delete();}
    }
    private void clearList(){items.clear();if(list!=null)list.removeAllViews();}
    private void refresh(){
        if(!unlocked||busy)return;busy=true;io.execute(()->{ArrayList<Item> result=new ArrayList<>();try{File[] files=directory().listFiles((d,n)->n.endsWith(".vault"));if(files!=null)for(File f:files){Item item=read(f);Arrays.fill(item.bytes,(byte)0);result.add(new Item(f,item.name,item.mime,new byte[0]));}
            runOnUiThread(()->{busy=false;if(!unlocked||isDestroyed())return;clearList();items.addAll(result);for(Item i:items){Button b=new Button(this);b.setText(i.name);b.setOnClickListener(v->options(i));list.addView(b);}if(items.isEmpty())list.addView(text(getString(R.string.ui_230),16));});
        }catch(Exception e){runOnUiThread(()->{busy=false;unlocked=false;clearList();message(getString(R.string.ui_231));});}});
    }
    private void options(Item item){
        new AlertDialog.Builder(this).setTitle(item.name).setItems(new String[]{getString(R.string.ui_232),getString(R.string.ui_233)},(d,w)->{
            if(w==0)new AlertDialog.Builder(this).setTitle(getString(R.string.ui_234)).setMessage(getString(R.string.ui_235)).setPositiveButton(getString(R.string.ui_236),(a,b)->authenticate(()->runJob(()->export(item.file),getString(R.string.ui_237)))).setNegativeButton(getString(R.string.ui_007),null).show();
            else new AlertDialog.Builder(this).setTitle(getString(R.string.ui_021)).setPositiveButton(getString(R.string.ui_022),(a,b)->authenticate(()->runJob(()->{if(!item.file.delete())throw new IOException("Delete");},getString(R.string.ui_023)))).setNegativeButton(getString(R.string.ui_007),null).show();
        }).show();
    }
    private void export(File f)throws Exception{
        Item i=read(f);boolean video=i.mime.startsWith("video/");ContentValues v=new ContentValues();v.put(MediaStore.MediaColumns.DISPLAY_NAME,i.name);v.put(MediaStore.MediaColumns.MIME_TYPE,i.mime);v.put(MediaStore.MediaColumns.RELATIVE_PATH,(video?"Movies":"Pictures")+"/StatusKeeper");v.put(MediaStore.MediaColumns.IS_PENDING,1);
        ContentResolver r=getContentResolver();Uri dest=r.insert(video?MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY):MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),v);
        boolean ok=false;try{if(dest==null)throw new IOException("Insert");try(OutputStream out=r.openOutputStream(dest)){if(out==null)throw new IOException("Output");out.write(i.bytes);}v.clear();v.put(MediaStore.MediaColumns.IS_PENDING,0);if(r.update(dest,v,null,null)<1)throw new IOException("Publish");ok=true;}finally{Arrays.fill(i.bytes,(byte)0);if(!ok&&dest!=null)r.delete(dest,null,null);}
    }
    private interface Job{void run()throws Exception;}
    private void runJob(Job job,String success){if(busy)return;busy=true;io.execute(()->{try{job.run();runOnUiThread(()->{busy=false;message(success);refresh();});}catch(Exception e){runOnUiThread(()->{busy=false;message(getString(R.string.ui_238));});}});}
    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(request==PICK&&result==RESULT_OK&&data!=null&&data.getData()!=null){if(!PremiumAccess.require(this,PremiumPolicy.Feature.VAULT_IMPORT))return;Uri uri=data.getData();authenticate(()->runJob(()->importFile(uri),getString(R.string.ui_239)));}}
    @Override protected void onStop(){super.onStop();unlocked=false;clearList();}
    @Override protected void onDestroy(){if(auth!=null)auth.cancel();io.shutdown();super.onDestroy();}
}