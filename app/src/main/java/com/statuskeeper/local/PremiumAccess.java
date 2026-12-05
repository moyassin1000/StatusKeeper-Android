package com.statuskeeper.local;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.widget.Toast;
import org.json.JSONObject;
import java.net.URL;
import javax.net.ssl.HttpsURLConnection;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.concurrent.atomic.AtomicBoolean;

/** Debug-only, opt-in preview. Preferences and public config NEVER grant real paid access.
 * Release remains entirely free until server-verified Play entitlements are implemented.
 */
final class PremiumAccess {
 private static final String URL_CONFIG="https://raw.githubusercontent.com/moyassin1000/StatusKeeper-Android/premium-preview/monetization/preview-policy.json";
 private static final AtomicBoolean FETCHING=new AtomicBoolean(false);
 private static final String PREF="premium_preview_v1";
 private static SharedPreferences prefs(Context c){return c.getSharedPreferences(PREF,Context.MODE_PRIVATE);}
 private static int mode(Context c){return BuildConfig.DEBUG?prefs(c).getInt("mode",0):0;}
 static boolean simulatedPremium(Context c){return mode(c)==2;}
 static PremiumPolicy parse(String raw)throws Exception{
   JSONObject root=new JSONObject(raw);
   if(!(root.get("schema") instanceof Integer)||root.getInt("schema")!=1)throw new IllegalArgumentException("schema");
   JSONObject features=root.getJSONObject("premium_features");
   if(features.length()!=PremiumPolicy.Feature.values().length)throw new IllegalArgumentException("features");
   EnumSet<PremiumPolicy.Feature> set=EnumSet.noneOf(PremiumPolicy.Feature.class);
   for(PremiumPolicy.Feature f:PremiumPolicy.Feature.values()){
      Object value=features.get(f.name());if(!(value instanceof Boolean))throw new IllegalArgumentException("type");
      if(Boolean.TRUE.equals(value))set.add(f);
   }
   return new PremiumPolicy(set);
 }
 private static PremiumPolicy policy(Context c){
   try{return parse(prefs(c).getString("policy",""));}catch(Exception e){return PremiumPolicy.defaults();}
 }
 static boolean allowed(Context c,PremiumPolicy.Feature f){int m=mode(c);return m==0||policy(c).allows(f,true,m==2);}
 static boolean require(Activity a,PremiumPolicy.Feature f){
   if(allowed(a,f))return true;
   new AlertDialog.Builder(a).setTitle("🔒 "+a.getString(R.string.premium_title))
     .setMessage(R.string.premium_locked_preview)
     .setPositiveButton(R.string.premium_options,(d,w)->show(a,null))
     .setNegativeButton(android.R.string.cancel,null).show();return false;
 }
 static String mark(Context c,String text,PremiumPolicy.Feature f){return allowed(c,f)?text:"🔒 "+text;}
 static void show(Activity a,Runnable changed){
   if(!BuildConfig.DEBUG)return;
   int m=mode(a);
   new AlertDialog.Builder(a).setTitle(R.string.premium_title).setMessage(R.string.premium_preview_notice)
    .setPositiveButton(R.string.premium_options,(d,w)->new AlertDialog.Builder(a).setTitle(R.string.premium_options)
      .setSingleChoiceItems(new String[]{a.getString(R.string.premium_off),a.getString(R.string.premium_free),a.getString(R.string.premium_simulated)},m,(choice,which)->{
        prefs(a).edit().putInt("mode",which).apply();choice.dismiss();if(changed!=null)changed.run();
      }).setNegativeButton(android.R.string.cancel,null).show())
    .setNeutralButton(R.string.premium_sync,(d,w)->sync(a,changed))
    .setNegativeButton(android.R.string.cancel,null).show();
 }
 // Explicit refresh; no user identifier or media sent. Strict host, size, schema and time limits.
 private static void sync(Activity a,Runnable changed){
   if(!BuildConfig.DEBUG||!FETCHING.compareAndSet(false,true))return;
   Context c=a.getApplicationContext();
   new Thread(()->{
     boolean ok=false; HttpsURLConnection conn=null;
     try{
       conn=(HttpsURLConnection)new URL(URL_CONFIG).openConnection();
       conn.setInstanceFollowRedirects(false);conn.setConnectTimeout(5000);conn.setReadTimeout(5000);conn.setUseCaches(false);
       if(conn.getResponseCode()!=200)throw new java.io.IOException("http");
       try(InputStream in=conn.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
         byte[] buf=new byte[1024];int n;while((n=in.read(buf))!=-1){if(out.size()+n>8192)throw new java.io.IOException("size");out.write(buf,0,n);}
         String raw=new String(out.toByteArray(),StandardCharsets.UTF_8);parse(raw);
         ok=prefs(c).edit().putString("policy",raw).commit();
       }
     }catch(Exception ignored){}finally{if(conn!=null)conn.disconnect();FETCHING.set(false);}
     final boolean success=ok;
     a.runOnUiThread(()->{if(!a.isDestroyed()&&!a.isFinishing()){Toast.makeText(a,success?R.string.premium_sync_ok:R.string.premium_sync_failed,Toast.LENGTH_LONG).show();if(success&&changed!=null)changed.run();}});
   },"premium-preview-policy").start();
 }
}
