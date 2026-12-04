package com.statuskeeper.local;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.Toast;
import com.google.android.gms.ads.AdListener;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.AdSize;
import com.google.android.gms.ads.AdView;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.MobileAds;
import com.google.android.ump.ConsentInformation;
import com.google.android.ump.ConsentRequestParameters;
import com.google.android.ump.UserMessagingPlatform;

/** Test-only, opt-in, one banner; never access media, URIs or file metadata. */
final class AdsController {
    private static final String TEST_BANNER="ca-app-pub-3940256099942544/9214589741";
    private static final String OPT_IN="test_ads_enabled";
    private final Activity activity;
    private final SharedPreferences prefs;
    private final View host,root;
    private final FrameLayout slot;
    private ConsentInformation consent;
    private AdView banner;
    private boolean alive=true,resumed,focused,eligible,consentBusy,consentUpdated,formPending,privacyPending,initializing,initialized,loaded,playing;
    private long retryAfter;
    private int generation, bannerWidth;
    private final Runnable layoutCheck=this::refresh;
    private final View.OnLayoutChangeListener layoutListener=(v,l,t,r,b,ol,ot,or_,ob)->{
        if(r-l!=or_-ol || b-t!=ob-ot)rootPost();
    };
    AdsController(Activity a,SharedPreferences p,View host,FrameLayout slot,View root){
        this.activity=a;this.prefs=p;this.host=host;this.slot=slot;this.root=root;
        host.setVisibility(View.GONE);
        root.addOnLayoutChangeListener(layoutListener);
    }
    private void rootPost(){if(alive){root.removeCallbacks(layoutCheck);root.post(layoutCheck);}}
    boolean available(){return true;}
    boolean enabled(){return prefs.getBoolean(OPT_IN,false)&&!AdsPolicy.hasVerifiedAdFreeEntitlement();}
    void setEnabled(boolean enabled){
        prefs.edit().putBoolean(OPT_IN,enabled).apply();
        generation++;consentBusy=false;consentUpdated=false;formPending=false;privacyPending=false;retryAfter=0;
        if(!enabled)dropBanner();
        refresh();
    }
    void resume(){resumed=true;refresh();}
    void pause(){resumed=false;refresh();}
    void focus(boolean focused){this.focused=focused;refresh();}
    void setContentEligible(boolean eligible){this.eligible=eligible;refresh();}
    private boolean active(){return alive&&!activity.isFinishing()&&!activity.isDestroyed();}
    private boolean surface(){return resumed&&focused&&eligible;}
    private void refresh(){
        if(!active())return;
        if(!enabled()){
            dropBanner();
            return;
        }
        if(privacyPending&&resumed&&focused&&!consentBusy){
            privacyPending=false;
            showPrivacyForm();
            return;
        }
        if(!surface()||consentBusy){hide();return;}
        if(!consentUpdated){
            hide();
            if(!consentBusy&&SystemClock.elapsedRealtime()>=retryAfter)updateConsent();
            return;
        }
        if(formPending&&!consentBusy){
            showConsentForm();
            return;
        }
        if(!AdsPolicy.mayRequest(true,enabled(),AdsPolicy.hasVerifiedAdFreeEntitlement(),surface(),consent!=null&&consent.canRequestAds())){
            dropBanner();return;
        }
        if(!initialized){
            if(!initializing&&SystemClock.elapsedRealtime()>=retryAfter){
                initializing=true;
                // Google initialization can perform work; keep it off the UI thread.
                new Thread(()->{
                    try{MobileAds.initialize(activity.getApplicationContext(),status->activity.runOnUiThread(()->{
                        if(!active())return;
                        initializing=false;initialized=true;refresh();
                    }));}
                    catch(RuntimeException e){activity.runOnUiThread(()->{
                        if(!active())return;
                        initializing=false;retryAfter=SystemClock.elapsedRealtime()+60000;
                    });}
                },"sk-test-ads-init").start();
            }
            return;
        }
        int pixels=root.getWidth()-root.getPaddingLeft()-root.getPaddingRight();
        int width=(int)(pixels/activity.getResources().getDisplayMetrics().density);
        int height=(int)(root.getHeight()/activity.getResources().getDisplayMetrics().density);
        if(width<320||height<620){hide();return;}
        if(banner!=null&&width!=bannerWidth)dropBanner();
        if(banner==null){
            if(SystemClock.elapsedRealtime()<retryAfter)return;
            requestBanner(width);
        }else if(loaded){
            host.setVisibility(View.VISIBLE);
            if(!playing){banner.resume();playing=true;}
        }
    }
    private void updateConsent(){
        consentBusy=true;
        int token=generation;
        consent=UserMessagingPlatform.getConsentInformation(activity);
        try{
            consent.requestConsentInfoUpdate(activity,new ConsentRequestParameters.Builder().build(),()->{
                if(!active()||token!=generation)return;
                consentBusy=false;consentUpdated=true;formPending=true;refresh();
            },error->{
                if(!active()||token!=generation)return;
                consentBusy=false;consentUpdated=false;retryAfter=SystemClock.elapsedRealtime()+60000;
                hide();
            });
        }catch(RuntimeException e){consentBusy=false;retryAfter=SystemClock.elapsedRealtime()+60000;hide();}
    }
    private void showConsentForm(){
        consentBusy=true;formPending=false;
        int token=generation;
        try{
            UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity,error->{
                if(!active()||token!=generation)return;
                consentBusy=false;
                if(error!=null){consentUpdated=false;retryAfter=SystemClock.elapsedRealtime()+60000;dropBanner();return;}
                refresh();
            });
        }catch(RuntimeException e){consentBusy=false;consentUpdated=false;retryAfter=SystemClock.elapsedRealtime()+60000;hide();}
    }
    void privacyOptions(){
        if(!enabled()||!consentUpdated||consent==null){
            Toast.makeText(activity,R.string.ads_privacy_unavailable,Toast.LENGTH_LONG).show();return;
        }
        if(consent.getPrivacyOptionsRequirementStatus()!=ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED){
            Toast.makeText(activity,R.string.ads_privacy_unavailable,Toast.LENGTH_LONG).show();return;
        }
        privacyPending=true;
        if(resumed&&focused){privacyPending=false;showPrivacyForm();}
    }
    private void showPrivacyForm(){
        if(consentBusy)return;
        dropBanner();consentBusy=true;
        int token=generation;
        try{
            UserMessagingPlatform.showPrivacyOptionsForm(activity,error->{
                if(!active()||token!=generation)return;
                consentBusy=false;
                if(error!=null){
                    consentUpdated=false;retryAfter=SystemClock.elapsedRealtime()+60000;
                    Toast.makeText(activity,R.string.ads_privacy_unavailable,Toast.LENGTH_SHORT).show();return;
                }
                refresh();
            });
        }catch(RuntimeException e){consentBusy=false;consentUpdated=false;retryAfter=SystemClock.elapsedRealtime()+60000;}
    }
    private void requestBanner(int width){
        AdView ad=new AdView(activity);
        banner=ad;bannerWidth=width;loaded=false;playing=true;
        ad.setAdUnitId(TEST_BANNER);
        ad.setAdSize(AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(activity,width));
        ad.setAdListener(new AdListener(){
            @Override public void onAdLoaded(){
                if(!active()||banner!=ad)return;
                loaded=true;refresh();
            }
            @Override public void onAdFailedToLoad(LoadAdError error){
                if(!active()||banner!=ad)return;
                retryAfter=SystemClock.elapsedRealtime()+60000;dropBanner();
            }
        });
        slot.addView(ad,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        try{ad.loadAd(new AdRequest.Builder().build());}
        catch(RuntimeException e){retryAfter=SystemClock.elapsedRealtime()+60000;dropBanner();}
    }
    private void hide(){
        if(host.getVisibility()!=View.GONE)host.setVisibility(View.GONE);
        if(banner!=null&&playing){banner.pause();playing=false;}
    }
    private void dropBanner(){
        hide();
        if(banner!=null){AdView old=banner;banner=null;old.setAdListener(null);slot.removeView(old);old.destroy();}
        loaded=false;playing=false;bannerWidth=0;
    }
    void destroy(){
        alive=false;generation++;root.removeCallbacks(layoutCheck);root.removeOnLayoutChangeListener(layoutListener);dropBanner();
    }
}
