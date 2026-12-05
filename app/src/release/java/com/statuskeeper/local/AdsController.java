package com.statuskeeper.local;
import android.app.Activity;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.FrameLayout;
final class AdsController {
 AdsController(Activity a,SharedPreferences p,View host,FrameLayout slot,View root){host.setVisibility(View.GONE);}
 void setBillingBlocked(boolean blocked){}
 boolean available(){return false;}
 boolean enabled(){return false;}
 void setEnabled(boolean enabled){}
 void setContentEligible(boolean eligible){}
 void resume(){}
 void pause(){}
 void focus(boolean focused){}
 void privacyOptions(){}
 boolean rewardReady(){return false;}
 void showRewarded(java.util.function.IntConsumer callback){callback.accept(RewardFlow.UNAVAILABLE);}
 void destroy(){}
}
