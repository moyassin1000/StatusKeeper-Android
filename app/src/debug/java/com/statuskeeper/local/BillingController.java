package com.statuskeeper.local;

import android.app.Activity;
import android.app.AlertDialog;
import android.util.Base64;
import android.widget.Toast;
import com.android.billingclient.api.*;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/**
 * Explicitly enabled license-test build only. No mutable preference grants ownership.
 * Unknown billing state blocks ads, not media saving. No receipt/token stored or logged.
 * Production must use backend verification and be enabled only when live ads exist.
 */
final class BillingController {
    static final String PRODUCT="statuskeeper_premium";
    private final Activity activity;
    private final Consumer<Boolean> changed;
    private final PublicKey key;
    private BillingClient client;
    private boolean alive=true,connecting,checking,flow,known,owned,pending;
    BillingController(Activity activity,Consumer<Boolean> changed){
        this.activity=activity;this.changed=changed;PublicKey parsed=null;
        if(BuildConfig.BILLING_TEST_ENABLED)try{
            parsed=KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(Base64.decode(BuildConfig.PLAY_PUBLIC_KEY,Base64.DEFAULT)));
        }catch(Exception ignored){}
        key=parsed;
    }
    private boolean configured(){return key!=null&&BuildConfig.BILLING_TEST_ENABLED;}
    boolean owned(){return owned;}
    boolean blocksAds(){return configured()&&(!known||owned||checking||flow);}
    private void notifyAds(){changed.accept(blocksAds());}
    private boolean active(){return alive&&!activity.isDestroyed()&&!activity.isFinishing();}
    private void post(Runnable r){activity.runOnUiThread(()->{if(active())r.run();});}
    private void message(int res){if(active())Toast.makeText(activity,res,Toast.LENGTH_LONG).show();}
    void resume(){if(configured()&&!flow&&!checking)refresh(false,null);}
    private void connect(Runnable ready,boolean user){
        if(!configured()){if(user)message(R.string.billing_unavailable);return;}
        if(client!=null&&client.isReady()){ready.run();return;}
        if(connecting){if(user)message(R.string.billing_checking);return;}
        connecting=true;
        try{
            if(client==null)client=BillingClient.newBuilder(activity.getApplicationContext())
                .setListener((result,purchases)->post(()->{
                    flow=false;known=false;notifyAds();
                    if(result.getResponseCode()==BillingClient.BillingResponseCode.USER_CANCELED){refresh(false,null);return;}
                    if(result.getResponseCode()==BillingClient.BillingResponseCode.OK||result.getResponseCode()==BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED){
                        refresh(true,null);
                    }else message(R.string.billing_error);
                }))
                .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                .enableAutoServiceReconnection().build();
            client.startConnection(new BillingClientStateListener(){
                @Override public void onBillingSetupFinished(BillingResult result){post(()->{
                    connecting=false;
                    if(result.getResponseCode()==BillingClient.BillingResponseCode.OK)ready.run();
                    else if(user)message(R.string.billing_error);
                });}
                @Override public void onBillingServiceDisconnected(){post(()->{connecting=false;});}
            });
        }catch(RuntimeException ex){connecting=false;if(user)message(R.string.billing_error);}
    }
    private boolean signed(Purchase p){
        try{
            if(p==null||!activity.getPackageName().equals(p.getPackageName())||!p.getProducts().contains(PRODUCT)||p.getPurchaseToken().isEmpty())return false;
            Signature verifier=Signature.getInstance("SHA1withRSA");verifier.initVerify(key);
            verifier.update(p.getOriginalJson().getBytes(StandardCharsets.UTF_8));
            return verifier.verify(Base64.decode(p.getSignature(),Base64.DEFAULT));
        }catch(Exception ex){return false;}
    }
    private void finishCheck(boolean success,boolean user,Runnable after){
        checking=false;if(!success)known=false;notifyAds();
        if(user)message(!success?R.string.billing_error:owned?R.string.billing_owned:pending?R.string.billing_pending:R.string.billing_not_owned);
        if(success&&after!=null)after.run();
    }
    private void refresh(boolean user,Runnable after){
        if(!configured()||flow||checking){if(user)message(R.string.billing_checking);return;}
        connect(()->{
            if(checking||flow)return;
            checking=true;notifyAds();
            try{
                client.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build(),
                    (result,purchases)->post(()->{
                        if(result.getResponseCode()!=BillingClient.BillingResponseCode.OK){finishCheck(false,user,null);return;}
                        Purchase match=null;pending=false;
                        for(Purchase p:purchases){
                            if(!p.getProducts().contains(PRODUCT))continue;
                            if(!signed(p)){known=false;owned=false;finishCheck(false,user,null);return;}
                            if(p.getPurchaseState()==Purchase.PurchaseState.PURCHASED){match=p;break;}
                            if(p.getPurchaseState()==Purchase.PurchaseState.PENDING)pending=true;
                        }
                        if(match==null){owned=false;known=true;finishCheck(true,user,after);return;}
                        if(match.isAcknowledged()){owned=true;known=true;finishCheck(true,user,after);return;}
                        // Valid signed PURCHASED receipt; no entitlement for pending purchases.
                        // Client-only acknowledgment is for license tests; never consume the product.
                        try{
                            client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(match.getPurchaseToken()).build(),
                                ack->post(()->{
                                    boolean ok=ack.getResponseCode()==BillingClient.BillingResponseCode.OK;
                                    owned=ok;known=ok;finishCheck(ok,user,ok?after:null);
                                }));
                        }catch(RuntimeException ex){known=false;owned=false;finishCheck(false,user,null);}
                    }));
            }catch(RuntimeException ex){finishCheck(false,user,null);}
        },user);
    }
    void show(){
        AlertDialog.Builder d=new AlertDialog.Builder(activity).setTitle(R.string.ads_remove);
        if(!configured()){d.setMessage(R.string.billing_unavailable).setPositiveButton(android.R.string.ok,null).show();return;}
        d.setMessage(owned?R.string.billing_owned:R.string.billing_test_notice)
            .setNeutralButton(R.string.billing_restore,(a,b)->refresh(true,null))
            .setNegativeButton(android.R.string.cancel,null);
        if(!owned)d.setPositiveButton(R.string.billing_price,(a,b)->refresh(false,()->{
            if(owned){message(R.string.billing_owned);return;}
            if(pending){message(R.string.billing_pending);return;}
            queryProduct();
        }));
        d.show();
    }
    private void queryProduct(){
        if(!active()||!configured()||owned||pending||!known||flow)return;
        QueryProductDetailsParams.Product product=QueryProductDetailsParams.Product.newBuilder().setProductId(PRODUCT).setProductType(BillingClient.ProductType.INAPP).build();
        try{
            client.queryProductDetailsAsync(QueryProductDetailsParams.newBuilder().setProductList(Collections.singletonList(product)).build(),
                (result,details)->post(()->{
                    if(result.getResponseCode()!=BillingClient.BillingResponseCode.OK){message(R.string.billing_error);return;}
                    List<ProductDetails> products=details.getProductDetailsList();
                    if(products.size()!=1||!PRODUCT.equals(products.get(0).getProductId())){message(R.string.billing_unavailable);return;}
                    ProductDetails p=products.get(0);
                    List<ProductDetails.OneTimePurchaseOfferDetails> offers=p.getOneTimePurchaseOfferDetailsList();
                    // Console must have exactly one active permanent buy option, no rent/preorder.
                    if(offers==null||offers.size()!=1){message(R.string.billing_unavailable);return;}
                    ProductDetails.OneTimePurchaseOfferDetails offer=offers.get(0);
                    if(offer.getPreorderDetails()!=null||offer.getRentalDetails()!=null){message(R.string.billing_unavailable);return;}
                    String price=offer.getFormattedPrice();
                    new AlertDialog.Builder(activity).setTitle(R.string.ads_remove)
                        .setMessage(activity.getString(R.string.billing_confirm,price))
                        .setPositiveButton(R.string.billing_buy,(d,w)->launch(p,offer))
                        .setNegativeButton(android.R.string.cancel,null).show();
                }));
        }catch(RuntimeException ex){message(R.string.billing_error);}
    }
    private void launch(ProductDetails p,ProductDetails.OneTimePurchaseOfferDetails offer){
        if(!active()||owned||pending||flow||checking||!known||client==null||!client.isReady()){message(R.string.billing_error);return;}
        flow=true;notifyAds();
        try{
            BillingFlowParams.ProductDetailsParams item=BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(p).setOfferToken(offer.getOfferToken()).build();
            BillingResult result=client.launchBillingFlow(activity,BillingFlowParams.newBuilder().setProductDetailsParamsList(Collections.singletonList(item)).build());
            if(result.getResponseCode()!=BillingClient.BillingResponseCode.OK){flow=false;notifyAds();if(result.getResponseCode()==BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED)refresh(true,null);else message(R.string.billing_error);}
        }catch(RuntimeException ex){flow=false;notifyAds();message(R.string.billing_error);}
    }
    void destroy(){alive=false;if(client!=null){client.endConnection();client=null;}}
}
