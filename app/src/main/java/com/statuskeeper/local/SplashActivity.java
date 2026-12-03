package com.statuskeeper.local;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.view.*;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;

/** Short local brand animation; never blocks on network, permission or background work. */
public final class SplashActivity extends Activity {
    private ValueAnimator animation;
    private boolean resumed, launched;
    private boolean shown;
    private BrandView mark;
    private LinearLayout content;
    private TextView brand, tagline;
    private static final int MIDNIGHT=0xff0d0929;

    @Override protected void attachBaseContext(Context base){
        String language=base.getSharedPreferences("statuskeeper_settings",MODE_PRIVATE).getString("app_language","ar");
        Configuration configuration=new Configuration(base.getResources().getConfiguration());
        Locale locale=Locale.forLanguageTag(language);
        configuration.setLocale(locale);configuration.setLayoutDirection(locale);
        super.attachBaseContext(base.createConfigurationContext(configuration));
    }

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        // Launcher taps on an existing task should return to that task, not create another Home.
        if(!isTaskRoot() && Intent.ACTION_MAIN.equals(getIntent().getAction()) && getIntent().hasCategory(Intent.CATEGORY_LAUNCHER)){
            launched=true;finish();return;
        }
        shown=state!=null && state.getBoolean("intro_shown",false);
        FrameLayout root=new FrameLayout(this);
        root.setBackground(new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
            new int[]{MIDNIGHT,0xff171035,MIDNIGHT}));
        content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER);content.setPadding(dp(20),dp(12),dp(20),dp(12));
        FrameLayout.LayoutParams center=new FrameLayout.LayoutParams(-1,-2,Gravity.CENTER);
        root.addView(content,center);
        mark=new BrandView(this);
        int screenWidth=getResources().getDisplayMetrics().widthPixels;
        int screenHeight=getResources().getDisplayMetrics().heightPixels;
        int iconSize=Math.min(dp(218),Math.min((int)(screenWidth*.70f),(int)(screenHeight*.44f)));
        content.addView(mark,new LinearLayout.LayoutParams(iconSize,iconSize));
        brand=new TextView(this);brand.setText(R.string.ui_145);brand.setTextColor(Color.WHITE);
        brand.setTextSize(30);brand.setGravity(Gravity.CENTER);brand.setTypeface(Typeface.create("sans-serif-medium",Typeface.BOLD));
        brand.setMaxLines(1);brand.setAutoSizeTextTypeUniformWithConfiguration(18,30,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        LinearLayout.LayoutParams titleParams=new LinearLayout.LayoutParams(-1,-2);titleParams.topMargin=dp(14);
        content.addView(brand,titleParams);
        tagline=new TextView(this);tagline.setText(R.string.splash_tagline);tagline.setTextColor(0xffc8b9f9);
        tagline.setTextSize(15);tagline.setGravity(Gravity.CENTER);tagline.setLetterSpacing(.04f);
        LinearLayout.LayoutParams taglineParams=new LinearLayout.LayoutParams(-1,-2);taglineParams.topMargin=dp(8);
        content.addView(tagline,taglineParams);
        brand.setAlpha(0f);tagline.setAlpha(0f);
        setContentView(root);
        if(Build.VERSION.SDK_INT>=35){
            root.setOnApplyWindowInsetsListener((v,insets)->{
                Insets bars=insets.getInsets(WindowInsets.Type.systemBars());
                v.setPadding(bars.left,bars.top,bars.right,bars.bottom);return insets;
            });root.requestApplyInsets();
        }
    }
    @Override protected void onResume(){
        super.onResume();resumed=true;
        if(launched)return;
        if(shown || !ValueAnimator.areAnimatorsEnabled()){openHome();return;}
        shown=true;
        animation=ValueAnimator.ofFloat(0f,1f);
        animation.setDuration(1650L);
        animation.setInterpolator(new android.view.animation.LinearInterpolator());
        animation.addUpdateListener(a->{
            float t=(float)a.getAnimatedValue();
            mark.progress(t);
            float title=BrandView.ease(t,.60f,.80f),sub=BrandView.ease(t,.73f,.90f);
            brand.setAlpha(title);brand.setTranslationY(dp(10)*(1f-title));
            tagline.setAlpha(sub);
            content.setAlpha(1f-.15f*BrandView.ease(t,.93f,1f));
        });
        animation.addListener(new AnimatorListenerAdapter(){
            @Override public void onAnimationEnd(Animator animator){if(resumed&&!launched)openHome();}
        });
        animation.start();
    }
    @Override protected void onPause(){
        resumed=false;stopAnimation();super.onPause();
    }
    @Override protected void onSaveInstanceState(Bundle state){
        state.putBoolean("intro_shown",shown);super.onSaveInstanceState(state);
    }
    @Override protected void onDestroy(){stopAnimation();super.onDestroy();}
    private void stopAnimation(){
        if(animation!=null){animation.removeAllListeners();animation.removeAllUpdateListeners();animation.cancel();animation=null;}
    }
    private void openHome(){
        if(launched||!resumed||isFinishing()||isDestroyed())return;
        launched=true;stopAnimation();
        Intent home=new Intent(this,MainActivity.class);
        home.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(home);
        finish();
        overridePendingTransition(android.R.anim.fade_in,android.R.anim.fade_out);
    }
    private int dp(float n){return Math.round(n*getResources().getDisplayMetrics().density);}

    private static final class BrandView extends View{
        private final Drawable ring,video,photo,save,whole;
        private final Paint glow=new Paint(Paint.ANTI_ALIAS_FLAG);
        private float t;
        BrandView(Context c){
            super(c);
            ring=c.getDrawable(R.drawable.splash_ring).mutate();
            video=c.getDrawable(R.drawable.splash_video).mutate();
            photo=c.getDrawable(R.drawable.splash_photo).mutate();
            save=c.getDrawable(R.drawable.splash_save).mutate();
            whole=c.getDrawable(R.drawable.ic_logo).mutate();
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        void progress(float p){t=p;invalidate();}
        static float ease(float v,float a,float b){
            float x=Math.max(0f,Math.min(1f,(v-a)/(b-a)));
            return x*x*(3f-2f*x);
        }
        @Override protected void onSizeChanged(int w,int h,int oldw,int oldh){
            super.onSizeChanged(w,h,oldw,oldh);
            float edge=Math.min(w,h),radius=edge*.50f;
            if(radius>0)glow.setShader(new RadialGradient(w*.5f,h*.5f,radius,new int[]{0x554f23bb,0x223f157f,0x003f157f},null,Shader.TileMode.CLAMP));
            int size=Math.round(edge*.74f);
            for(Drawable d:new Drawable[]{ring,video,photo,save,whole})d.setBounds(-size/2,-size/2,size-size/2,size-size/2);
        }
        private void part(Canvas c,Drawable d,float reveal,float dx,float dy,float scale,float rotation){
            if(reveal<=0)return;
            int count=c.save();c.translate(dx,dy);c.rotate(rotation);c.scale(scale,scale);
            d.setAlpha(Math.round(255*reveal));d.draw(c);c.restoreToCount(count);
        }
        @Override protected void onDraw(Canvas canvas){
            super.onDraw(canvas);
            float w=getWidth(),h=getHeight(),edge=Math.min(w,h);
            canvas.drawCircle(w/2,h/2,edge*.5f,glow);
            int count=canvas.save();canvas.translate(w/2,h/2);
            float r=ease(t,0f,.38f),p=ease(t,.08f,.48f),v=ease(t,.15f,.53f),s=ease(t,.28f,.64f);
            float complete=ease(t,.65f,.79f);
            float bounce=1f+.055f*(float)Math.sin(Math.PI*ease(t,.62f,.90f));
            canvas.scale(bounce,bounce);
            if(complete<1f){
                part(canvas,ring,r*(1-complete),0,0,.70f+.30f*r,-48f*(1-r));
                part(canvas,video,v*(1-complete),edge*.23f*(1-v),-edge*.10f*(1-v),.78f+.22f*v,15f*(1-v));
                part(canvas,photo,p*(1-complete),-edge*.23f*(1-p),-edge*.07f*(1-p),.78f+.22f*p,-15f*(1-p));
                part(canvas,save,s*(1-complete),0,edge*.20f*(1-s),.60f+.40f*s,0);
            }
            if(complete>0)part(canvas,whole,complete,0,0,1,0);
            canvas.restoreToCount(count);
        }
    }
}
