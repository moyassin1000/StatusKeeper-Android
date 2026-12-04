package com.statuskeeper.local;
import org.junit.Test;
import static org.junit.Assert.*;
public class AdsPolicyTest {
 @Test public void allConditionsRequired(){
   assertTrue(AdsPolicy.mayRequest(true,true,false,true,true));
   assertFalse(AdsPolicy.mayRequest(false,true,false,true,true));
   assertFalse(AdsPolicy.mayRequest(true,false,false,true,true));
   assertFalse(AdsPolicy.mayRequest(true,true,true,true,true));
   assertFalse(AdsPolicy.mayRequest(true,true,false,false,true));
   assertFalse(AdsPolicy.mayRequest(true,true,false,true,false));
 }
 @Test public void noFakePurchase(){assertFalse(AdsPolicy.hasVerifiedAdFreeEntitlement());}
}
