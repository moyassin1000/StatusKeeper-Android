package com.statuskeeper.local;
import org.junit.Test;
import static org.junit.Assert.*;
public class RewardFlowTest{
 @Test public void cacheAndCooldown(){
  assertTrue(RewardFlow.ready(true,100,200,0));
  assertFalse(RewardFlow.ready(false,100,200,0));
  assertFalse(RewardFlow.ready(true,100,200,201));
  assertFalse(RewardFlow.ready(true,100,100+RewardFlow.MAX_AGE_MS,0));
 }
 @Test public void rewardOnlyWhenEarnedAndFinishOnce(){
  RewardFlow.Session s=new RewardFlow.Session();
  assertEquals(RewardFlow.SKIPPED,s.result());
  s.earn();assertEquals(RewardFlow.EARNED,s.result());
  assertTrue(s.finish());assertFalse(s.finish());
  RewardFlow.Session skipped=new RewardFlow.Session();
  skipped.finish();skipped.earn();assertEquals(RewardFlow.SKIPPED,skipped.result());
 }
}
