package com.statuskeeper.local;
import org.junit.Test;
import static org.junit.Assert.*;
public class SaveSafetyTest{
 private final String a="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
 private final String b="1123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
 @Test public void fullHashAndLength(){assertTrue(MediaRules.sameBytes(a,10,a,10));assertFalse(MediaRules.sameBytes(a,10,b,10));assertFalse(MediaRules.sameBytes(a,10,a,9));assertFalse(MediaRules.sameBytes(a,0,a,0));assertFalse(MediaRules.sameBytes("abc",10,"abc",10));}
 @Test public void metadataAndLegacy(){assertTrue(MediaRules.matchesMetadata("a.mp4","a.mp4","video/mp4","video/mp4",10,10));assertFalse(MediaRules.matchesMetadata("a.mp4","b.mp4","video/mp4","video/mp4",10,10));assertFalse(MediaRules.matchesMetadata("a.mp4","a.mp4","video/mp4","video/3gpp",10,10));assertTrue(MediaRules.matchesMetadata("a.mp4","","video/mp4","video/mp4",10,0));}
}
