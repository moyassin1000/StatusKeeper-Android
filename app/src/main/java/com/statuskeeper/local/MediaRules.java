package com.statuskeeper.local;
final class MediaRules {
    private MediaRules(){}
    static String hex(byte[] bytes){StringBuilder out=new StringBuilder(bytes.length*2);for(byte b:bytes){int n=b&255;out.append("0123456789abcdef".charAt(n>>>4));out.append("0123456789abcdef".charAt(n&15));}return out.toString();}
    static long secondsToUs(long seconds){if(seconds<0||seconds>86400)throw new IllegalArgumentException("Invalid time");return seconds*1000000L;}
}