package com.statuskeeper.local;
import java.util.EnumSet;
/** Pure rules: preview only until a verified production entitlement service exists. */
final class PremiumPolicy {
 enum Feature { BULK_SAVE, AUTO_SAVE, AUDIO_EXPORT, VIDEO_TRIM, VAULT_IMPORT }
 private final EnumSet<Feature> locked;
 PremiumPolicy(EnumSet<Feature> locked){this.locked=locked.clone();}
 static PremiumPolicy defaults(){return new PremiumPolicy(EnumSet.allOf(Feature.class));}
 boolean allows(Feature f,boolean preview,boolean subscribed){return !preview||subscribed||!locked.contains(f);}
 boolean locked(Feature f){return locked.contains(f);}
}
