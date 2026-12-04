package com.statuskeeper.local;

/** One gate for all ad requests. Future verified Play entitlement must be applied here. */
final class AdsPolicy {
    private AdsPolicy(){}
    static boolean mayRequest(boolean preview,boolean optedIn,boolean adFree,boolean eligible,boolean consent){
        return preview && optedIn && !adFree && eligible && consent;
    }
    // Billing is intentionally absent. Never unlock paid entitlement from a local toggle.
    static boolean hasVerifiedAdFreeEntitlement(){return false;}
}
