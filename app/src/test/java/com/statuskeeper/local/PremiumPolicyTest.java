package com.statuskeeper.local;
import org.junit.Test;
import java.util.EnumSet;
import static org.junit.Assert.*;
public class PremiumPolicyTest {
 @Test public void releaseAndOffNeverLock(){for(PremiumPolicy.Feature f:PremiumPolicy.Feature.values())assertTrue(PremiumPolicy.defaults().allows(f,false,false));}
 @Test public void previewFreeLocksAndSubscriberUnlocks(){for(PremiumPolicy.Feature f:PremiumPolicy.Feature.values()){assertFalse(PremiumPolicy.defaults().allows(f,true,false));assertTrue(PremiumPolicy.defaults().allows(f,true,true));}}
 @Test public void ownerCanIndependentlyConfigureFeatures(){PremiumPolicy p=new PremiumPolicy(EnumSet.of(PremiumPolicy.Feature.AUDIO_EXPORT));for(PremiumPolicy.Feature f:PremiumPolicy.Feature.values())assertEquals(f!=PremiumPolicy.Feature.AUDIO_EXPORT,p.allows(f,true,false));}
 @Test public void copiesInput(){EnumSet<PremiumPolicy.Feature> e=EnumSet.noneOf(PremiumPolicy.Feature.class);PremiumPolicy p=new PremiumPolicy(e);e.add(PremiumPolicy.Feature.BULK_SAVE);assertTrue(p.allows(PremiumPolicy.Feature.BULK_SAVE,true,false));}
}
