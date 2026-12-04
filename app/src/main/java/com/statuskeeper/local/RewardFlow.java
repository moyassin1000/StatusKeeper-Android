package com.statuskeeper.local;

final class RewardFlow {
    static final int UNAVAILABLE=0,SKIPPED=1,EARNED=2;
    static final long COOLDOWN_MS=120000L,MAX_AGE_MS=2700000L;
    private RewardFlow(){}
    static boolean ready(boolean cached,long loadedAt,long now,long nextShow){
        return cached&&now>=loadedAt&&now-loadedAt<MAX_AGE_MS&&now>=nextShow;
    }
    static final class Session{
        private boolean earned,finished;
        void earn(){if(!finished)earned=true;}
        int result(){return earned?EARNED:SKIPPED;}
        boolean finish(){if(finished)return false;finished=true;return true;}
    }
}
