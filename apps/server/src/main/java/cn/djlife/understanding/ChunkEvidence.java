package cn.djlife.understanding;

import cn.djlife.platform.ApiException;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** Models identify an exact occurrence; only the server assigns global source coordinates. */
public final class ChunkEvidence {
    private ChunkEvidence() {}
    public static Integer start(Map<String,Object> job,JsonNode candidate) {
        String original=job.get("source_text").toString(),quote=candidate.path("quote").asText();
        if(quote.isEmpty())throw invalid("原文依据为空。");
        if(job.get("chunk_id")==null) {int at=original.indexOf(quote);if(at<0||original.indexOf(quote,at+1)>=0)throw invalid("引用必须是唯一的逐字原文。");validateBoundary(original,at,at+quote.length());return at;}
        JsonNode occurrence=candidate.get("quote_occurrence");if(occurrence==null||!occurrence.isIntegralNumber()||!occurrence.canConvertToInt()||occurrence.asInt()<1||occurrence.asInt()>12000)throw invalid("引用需给出输入段中从1起的quote_occurrence。");
        int left=((Number)job.get("input_start")).intValue(),right=((Number)job.get("input_end")).intValue();String input=original.substring(left,right);int at=-1;
        for(int n=0;n<occurrence.asInt();n++){at=input.indexOf(quote,at+1);if(at<0)throw invalid("引用次数/原文无法核对。");}
        int global=left+at,coreStart=((Number)job.get("core_start")).intValue(),coreEnd=((Number)job.get("core_end")).intValue();
        validateBoundary(original,global,global+quote.length());
        // Context belongs to another core; its output remains in the chunk audit but cannot create a second fact.
        return global<coreStart||global>=coreEnd?null:global;
    }
    private static void validateBoundary(String text,int start,int end){for(int offset:new int[]{start,end})if(offset>0&&offset<text.length()&&Character.isHighSurrogate(text.charAt(offset-1))&&Character.isLowSurrogate(text.charAt(offset)))throw invalid("引用不能拆分完整Unicode字符。");}
    private static ApiException invalid(String text){return new ApiException(400,"INVALID_UNDERSTANDING_OUTPUT",text);}
}
