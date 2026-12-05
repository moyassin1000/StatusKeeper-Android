package com.statuskeeper.local;
final class MediaRules {
    private MediaRules(){}
    static boolean isExactDuplicate(String sourceDigest,String savedDigest,String sourceName,String savedSourceName,String sourceMime,String savedMime,long sourceSize,long savedSize){
        // SHA-256 covers every byte, including encoded video duration, frames and audio.
        boolean sameName=savedSourceName==null||savedSourceName.isEmpty()||savedSourceName.equals(sourceName);
        boolean sameSize=sourceSize<=0||savedSize==sourceSize;
        return sourceDigest!=null&&!sourceDigest.isEmpty()&&sourceDigest.equals(savedDigest)&&sameName&&sameSize&&sourceMime!=null&&sourceMime.equals(savedMime);
    }
    static boolean sameBytes(String a,long aSize,String b,long bSize){
        return a!=null&&a.matches("[0-9a-f]{64}")&&a.equals(b)&&aSize>0&&aSize==bSize;
    }
    static boolean matchesMetadata(String sourceName,String savedName,String mime,String savedMime,long size,long savedSize){
        return mime!=null&&mime.equals(savedMime)&&size>0&&(savedSize==0||size==savedSize)
            &&(savedName==null||savedName.isEmpty()||savedName.equals(sourceName));
    }
    static String hex(byte[] bytes){StringBuilder out=new StringBuilder(bytes.length*2);for(byte b:bytes){int n=b&255;out.append("0123456789abcdef".charAt(n>>>4));out.append("0123456789abcdef".charAt(n&15));}return out.toString();}
    static long secondsToUs(long seconds){if(seconds<0||seconds>86400)throw new IllegalArgumentException("Invalid time");return seconds*1000000L;}
    static boolean matchesDocumentId(String id,boolean business){
        if(id==null)return false;
        int colon=id.indexOf(':');if(colon<0)return false;
        String path=id.substring(colon+1).replaceAll("/+$","").toLowerCase(java.util.Locale.ROOT);
        String pkg=business?"com.whatsapp.w4b":"com.whatsapp";
        String name=business?"whatsapp business":"whatsapp";
        String modern="android/media/"+pkg+"/"+name+"/media",legacy=name+"/media";
        return path.equals(modern)||path.equals(modern+"/.statuses")||path.equals(legacy)||path.equals(legacy+"/.statuses")
            ||path.equals(modern.substring(0,modern.lastIndexOf('/')))||path.equals(name)||path.equals("android/media/"+pkg);
    }
}