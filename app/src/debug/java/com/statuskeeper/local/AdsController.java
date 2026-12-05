package com.statuskeeper.local;

import android.app.Activity;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.Toast;
import com.google.android.gms.ads.AdListener;
import com.google.android.gms.ads.AdError;
import com.google.android.gms.ads.FullScreenContentCallback;
import com.google.android.gms.ads.rewarded.RewardedAd;
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback;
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
    private static final String TEST_REWARDED="ca-app-pub-3940256099942544/5224354917";
    private static long nextRewardShow;
    private long rewardLoadedAt,rewardRetryAt;
    private RewardedAd rewarded;
    private boolean rewardLoading,rewardShowing;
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
    private boolean billingBlocked;
    void setBillingBlocked(boolean blocked){
        if(billingBlocked==blocked)return;
        billingBlocked=blocked;generation++;consentBusy=false;consentUpdated=false;formPending=false;privacyPending=false;
        rewarded=null;rewardLoading=false;dropBanner();refresh();
    }
    boolean enabled(){return prefs.getBoolean(OPT_IN,false)&&!billingBlocked;}
    void setEnabled(boolean enabled){
        prefs.edit().putBoolean(OPT_IN,enabled).apply();
        generation++;consentBusy=false;consentUpdated=false;formPending=false;privacyPending=false;retryAfter=0;
        rewarded=null;rewardLoading=false;rewardRetryAt=0;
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
        if(rewardShowing){hide();return;}
        if(!enabled()){
            rewarded=null;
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
        if(!AdsPolicy.mayRequest(true,enabled(),billingBlocked,surface(),consent!=null&&consent.canRequestAds())){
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
        preloadRewarded();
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
        dropBanner();rewarded=null;rewardLoading=false;generation++;consentBusy=true;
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
    private boolean rewardAllowed(){
        return active()&&enabled()&&initialized&&consentUpdated&&!consentBusy&&!formPending&&!privacyPending&&consent!=null&&consent.canRequestAds();
    }
    boolean rewardReady(){
        return rewardAllowed()&&!rewardShowing&&RewardFlow.ready(rewarded!=null,rewardLoadedAt,SystemClock.elapsedRealtime(),nextRewardShow);
    }
    private void preloadRewarded(){
        long now=SystemClock.elapsedRealtime();
        if(!rewardAllowed()||rewardLoading||rewardShowing||now<rewardRetryAt||now<nextRewardShow)return;
        if(rewarded!=null&&now-rewardLoadedAt<RewardFlow.MAX_AGE_MS)return;
        rewarded=null;rewardLoading=true;
        int token=generation;
        try{
            RewardedAd.load(activity,TEST_REWARDED,new AdRequest.Builder().build(),new RewardedAdLoadCallback(){
                @Override public void onAdLoaded(RewardedAd ad){
                    if(!active()||token!=generation)return;
                    rewardLoading=false;
                    if(rewardAllowed()){rewarded=ad;rewardLoadedAt=SystemClock.elapsedRealtime();}
                }
                @Override public void onAdFailedToLoad(LoadAdError error){
                    if(!active()||token!=generation)return;
                    rewardLoading=false;rewardRetryAt=SystemClock.elapsedRealtime()+60000L;
                }
            });
        }catch(RuntimeException ex){rewardLoading=false;rewardRetryAt=now+60000L;}
    }
    void showRewarded(java.util.function.IntConsumer callback){
        if(!rewardReady()||!resumed){callback.accept(RewardFlow.UNAVAILABLE);return;}
        RewardedAd ad=rewarded;rewarded=null;rewardShowing=true;hide();
        nextRewardShow=SystemClock.elapsedRealtime()+RewardFlow.COOLDOWN_MS;
        RewardFlow.Session session=new RewardFlow.Session();
        final int token=generation;
        java.util.function.IntConsumer finish=result->{
            if(!session.finish())return;
            rewardShowing=false;
            if(!active()||token!=generation)return;
            callback.accept(result);
            refresh();
        };
        try{
            ad.setFullScreenContentCallback(new FullScreenContentCallback(){
                @Override public void onAdDismissedFullScreenContent(){finish.accept(session.result());}
                @Override public void onAdFailedToShowFullScreenContent(AdError error){finish.accept(RewardFlow.UNAVAILABLE);}
            });
            ad.show(activity,reward->session.earn());
        }catch(RuntimeException e){finish.accept(RewardFlow.UNAVAILABLE);}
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
        alive=false;generation++;rewarded=null;root.removeCallbacks(layoutCheck);root.removeOnLayoutChangeListener(layoutListener);dropBanner();
    }
}
