package cn.djlife.understanding;

import cn.djlife.platform.ApiException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ChunkPlannerTest {
    final ObjectMapper json=new ObjectMapper();
    @Test void originalIsCoveredExactlyOnceAndInputsRespectUtf16Limit() {
        String raw="A"+"🙂".repeat(20000)+"尾\n"+"Paragraph of synthetic scenery.\n\n".repeat(4000);assertTrue(raw.length()<200000);
        int cursor=0;StringBuilder joined=new StringBuilder();for(var segment:ChunkPlanner.plan(raw)){assertEquals(cursor,segment.core_start());assertTrue(segment.core_end()>cursor);assertTrue(segment.input_end()-segment.input_start()<=12000);assertBoundary(raw,segment.core_start());assertBoundary(raw,segment.core_end());assertBoundary(raw,segment.input_start());assertBoundary(raw,segment.input_end());joined.append(raw,segment.core_start(),segment.core_end());cursor=segment.core_end();}assertEquals(raw,joined.toString());assertEquals(raw.length(),cursor);
    }
    @Test void shortTextRemainsSingleAndMaximumSourceIsExplicit() {
        assertEquals(1,ChunkPlanner.plan("字".repeat(12000)).size());assertFalse(ChunkPlanner.plan("字".repeat(200000)).isEmpty());assertThrows(ApiException.class,()->ChunkPlanner.plan("字".repeat(200001)));
    }
    @Test void duplicateQuotesResolveOccurrencesAndContextCannotOwnAnotherCore() {
        String raw="买游戏。中间。买游戏。";var run=new LinkedHashMap<String,Object>(Map.of("source_text",raw,"chunk_id",UUID.randomUUID().toString(),"input_start",0,"input_end",raw.length(),"core_start",7,"core_end",raw.length()));
        assertNull(ChunkEvidence.start(run,json.valueToTree(Map.of("quote","买游戏。","quote_occurrence",1))));assertEquals(7,ChunkEvidence.start(run,json.valueToTree(Map.of("quote","买游戏。","quote_occurrence",2))));assertThrows(ApiException.class,()->ChunkEvidence.start(run,json.valueToTree(Map.of("quote","买游戏。","quote_occurrence",3))));
    }
    @Test void orderedRichDocMapsOnlyFirstTaggedOccurrence() {
        String quote="花20元买了游戏。",raw=quote+"〔已登记〕\n第二天："+quote;String target=UUID.randomUUID().toString();
        var doc=json.valueToTree(Map.of("type","doc","content",List.of(Map.of("type","paragraph","content",List.of(Map.of("type","text","text",quote),Map.of("type","lifeReference","attrs",Map.of("targets",List.of(Map.of("type","finance_manual_record","id",target)))))),Map.of("type","paragraph","content",List.of(Map.of("type","text","text","第二天："+quote))))));
        assertEquals(1,RichSpanReferences.resolve(raw,doc,0,quote.length(),quote).targets().size());int second=raw.lastIndexOf(quote);var later=RichSpanReferences.resolve(raw,doc,second,second+quote.length(),quote);assertTrue(later.targets().isEmpty());assertFalse(later.ambiguous());
    }
    @Test void unalignableTaggedDocumentIsExplicitlyAmbiguous() {
        String raw="游戏。再次游戏。";var doc=json.valueToTree(Map.of("type","doc","content",List.of(Map.of("type","paragraph","content",List.of(Map.of("type","text","text","原文丢失的前缀游戏。"),Map.of("type","lifeReference","attrs",Map.of("targets",List.of(Map.of("type","collection","id",UUID.randomUUID().toString())))))))));
        assertTrue(RichSpanReferences.resolve(raw,doc,0,3,"游戏。").ambiguous());
    }
    static void assertBoundary(String value,int offset){assertFalse(offset>0&&offset<value.length()&&Character.isHighSurrogate(value.charAt(offset-1))&&Character.isLowSurrogate(value.charAt(offset)));}
}
