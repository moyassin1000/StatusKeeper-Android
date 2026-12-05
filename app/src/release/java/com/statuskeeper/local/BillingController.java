package com.statuskeeper.local;
import android.app.Activity;
import android.app.AlertDialog;
import java.util.function.Consumer;
// Ads are absent in release; do not sell an unavailable benefit.
final class BillingController {
 private final Activity activity;
 BillingController(Activity activity,Consumer<Boolean> changed){this.activity=activity;}
 boolean owned(){return false;}
 boolean blocksAds(){return false;}
 void resume(){}
 void destroy(){}
 void show(){new AlertDialog.Builder(activity).setTitle(R.string.ads_remove).setMessage(R.string.billing_unavailable).setPositiveButton(android.R.string.ok,null).show();}
}
