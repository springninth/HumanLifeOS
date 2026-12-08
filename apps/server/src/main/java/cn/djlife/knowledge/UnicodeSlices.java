package cn.djlife.knowledge;

import cn.djlife.platform.ApiException;

/** Offsets and budgets remain UTF-16 units, but a boundary never splits a surrogate pair. */
final class UnicodeSlices {
    private UnicodeSlices() {}

    static String prefix(String value,int maxUnits) {
        int end=safeEnd(value,0,maxUnits);
        return value.substring(0,end);
    }

    static String read(String value,int start,int maxUnits) {
        if(start<0||start>value.length())throw new ApiException(400,"KNOWLEDGE_INVALID_INPUT","正文位置超出范围。");
        if(betweenPair(value,start))throw new ApiException(400,"KNOWLEDGE_INVALID_TEXT_BOUNDARY","start 位于 Unicode 字符中间，请使用上一次返回的 next_start。");
        int end=safeEnd(value,start,maxUnits);
        if(end==start&&start<value.length())throw new ApiException(400,"KNOWLEDGE_CHAR_LIMIT","max_chars 无法容纳此完整 Unicode 字符，请至少使用 2 个 UTF-16 单位。");
        return value.substring(start,end);
    }

    private static int safeEnd(String value,int start,int maxUnits) {
        int end=(int)Math.min((long)value.length(),(long)start+Math.max(0,maxUnits));
        return betweenPair(value,end)?end-1:end;
    }

    private static boolean betweenPair(String value,int offset) {
        return offset>0&&offset<value.length()&&Character.isHighSurrogate(value.charAt(offset-1))&&Character.isLowSurrogate(value.charAt(offset));
    }
}
