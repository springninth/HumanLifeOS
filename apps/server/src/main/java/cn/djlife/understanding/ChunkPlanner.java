package cn.djlife.understanding;

import cn.djlife.platform.ApiException;
import java.util.*;

/** Pure deterministic UTF-16 planning; core intervals cover the original exactly once. */
public final class ChunkPlanner {
    public static final int MAX_SOURCE=200000,MAX_INPUT=12000,CORE=11000,CONTEXT=500;
    public record Segment(int index,int core_start,int core_end,int input_start,int input_end,String boundary_warning) {}
    private ChunkPlanner() {}
    public static List<Segment> plan(String text) {
        if(text==null||text.length()>MAX_SOURCE)throw new ApiException(413,"UNDERSTANDING_INPUT_LIMIT","正文最多200000个UTF-16单位。");
        if(text.length()<=MAX_INPUT)return text.isEmpty()?List.of():List.of(new Segment(0,0,text.length(),0,text.length(),null));
        var result=new ArrayList<Segment>();int start=0;
        while(start<text.length()) {
            int target=boundary(text,Math.min(text.length(),start+CORE)),end=target;String warning=null;
            if(target<text.length()) {
                int paragraph=-1,sentence=-1;
                for(int i=start+CORE/2;i<target;i++) {char c=text.charAt(i);if(c=='\n')paragraph=i+1;else if("。！？!?；;.".indexOf(c)>=0)sentence=i+1;}
                if(paragraph>start)end=paragraph;else if(sentence>start)end=sentence;else warning="long_sentence_character_boundary";
            }
            int left=boundary(text,Math.max(0,start-CONTEXT)),right=boundary(text,Math.min(Math.min(text.length(),end+CONTEXT),left+MAX_INPUT));
            result.add(new Segment(result.size(),start,end,left,right,warning));start=end;
        }
        return List.copyOf(result);
    }
    private static int boundary(String text,int offset){return offset>0&&offset<text.length()&&Character.isHighSurrogate(text.charAt(offset-1))&&Character.isLowSurrogate(text.charAt(offset))?offset-1:offset;}
}
