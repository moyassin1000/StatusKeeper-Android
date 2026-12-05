package com.statuskeeper.local;
import org.junit.Test;
import static org.junit.Assert.*;
public class MediaRulesTest {
 @Test public void exactDuplicateRequiresSameBytesNameTypeAndSize(){
  assertTrue(MediaRules.isExactDuplicate("abc","abc","clip.mp4","clip.mp4","video/mp4","video/mp4",120,120));
  assertFalse(MediaRules.isExactDuplicate("abc","def","clip.mp4","clip.mp4","video/mp4","video/mp4",120,120));
  assertFalse(MediaRules.isExactDuplicate("abc","abc","clip.mp4","other.mp4","video/mp4","video/mp4",120,120));
  assertFalse(MediaRules.isExactDuplicate("abc","abc","clip.mp4","clip.mp4","video/mp4","video/3gpp",120,120));
  assertFalse(MediaRules.isExactDuplicate("abc","abc","clip.mp4","clip.mp4","video/mp4","video/mp4",121,120));
  assertTrue(MediaRules.isExactDuplicate("abc","abc","clip.mp4","","video/mp4","video/mp4",120,120));
 }
 @Test public void hexHandlesUnsignedBytes(){assertEquals("00ff1080",MediaRules.hex(new byte[]{0,-1,16,-128}));}
 @Test public void convertsSeconds(){assertEquals(30000000L,MediaRules.secondsToUs(30));}
 @Test(expected=IllegalArgumentException.class) public void rejectsNegative(){MediaRules.secondsToUs(-1);}
 @Test public void personalFolder(){assertTrue(MediaRules.matchesDocumentId("primary:Android/media/com.whatsapp/WhatsApp/Media",false));}
 @Test public void businessFolder(){assertTrue(MediaRules.matchesDocumentId("primary:Android/media/com.whatsapp.w4b/WhatsApp Business/Media/.Statuses",true));}
 @Test public void rejectOtherSource(){assertFalse(MediaRules.matchesDocumentId("primary:Android/media/com.whatsapp.w4b/WhatsApp Business/Media",false));}
 @Test public void rejectBroadFolders(){assertFalse(MediaRules.matchesDocumentId("primary:Android/media",false));assertFalse(MediaRules.matchesDocumentId("primary:",false));}
 @Test public void legacyPath(){assertTrue(MediaRules.matchesDocumentId("primary:WhatsApp/Media/.Statuses/",false));}
}