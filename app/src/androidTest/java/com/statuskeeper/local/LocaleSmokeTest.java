package com.statuskeeper.local;
import android.content.Context;
import android.content.res.Configuration;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Locale;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
@RunWith(AndroidJUnit4.class)
public class LocaleSmokeTest {
 @Test public void settingsTranslations(){
   Context base=InstrumentationRegistry.getInstrumentation().getTargetContext();
   String[] tags={"ar","en","fr","es"},expected={"الإعدادات","Settings","Paramètres","Ajustes"};
   for(int i=0;i<tags.length;i++){Configuration cfg=new Configuration(base.getResources().getConfiguration());cfg.setLocale(Locale.forLanguageTag(tags[i]));
     assertEquals(expected[i],base.createConfigurationContext(cfg).getString(R.string.ui_086));}
 }
 @Test public void privateDatabaseOpens(){Context base=InstrumentationRegistry.getInstrumentation().getTargetContext();try(LocalLibrary lib=new LocalLibrary(base)){assertTrue(lib.getReadableDatabase().isOpen());}}
}