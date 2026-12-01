package com.statuskeeper.local;
import org.junit.Test;
import static org.junit.Assert.*;
public class MediaRulesTest {
 @Test public void hexHandlesUnsignedBytes(){assertEquals("00ff1080",MediaRules.hex(new byte[]{0,-1,16,-128}));}
 @Test public void convertsSeconds(){assertEquals(30000000L,MediaRules.secondsToUs(30));}
 @Test(expected=IllegalArgumentException.class) public void rejectsNegative(){MediaRules.secondsToUs(-1);}
}