package cn.djlife.memory;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class AutomaticMemoryContextTest {
 @Test void meaningfulOverlappingChineseKeywordAndRealMatchSpanAreRetained(){assertTrue(AutomaticMemoryContext.keywords("今天继续做毕设").contains("毕设"));assertEquals(12345,AutomaticMemoryContext.historyStart(Map.of("match",Map.of("scope","text_span","start",12345))));assertEquals(0,AutomaticMemoryContext.historyStart(Map.of("match",Map.of("scope","structured_fields"))));}
 @Test void literalMatchReplacesEarlierHybridPassageOfSameVersion(){
  var ref=Map.<String,Object>of("type","journal","id","long-day","version","7");
  var hybrid=Map.<String,Object>of("reference",ref,"match",Map.of("scope","text_span","start",10));
  var literal=Map.<String,Object>of("reference",ref,"match",Map.of("scope","text_span","start",1800));
  var hits=new LinkedHashMap<String,Map<String,Object>>();var literalSources=new HashSet<String>();
  AutomaticMemoryContext.collect(hits,Map.of("items",List.of(hybrid)));
  AutomaticMemoryContext.collectLiteral(hits,literalSources,Map.of("items",List.of(Map.of("reference",ref,"match",Map.of("scope","text_span","start",-1)))));
  assertEquals(10,AutomaticMemoryContext.historyStart(hits.get("journal:long-day")));
  AutomaticMemoryContext.collectLiteral(hits,literalSources,Map.of("items",List.of(literal)));
  assertEquals(1800,AutomaticMemoryContext.historyStart(hits.get("journal:long-day")));
  assertEquals(ref,hits.get("journal:long-day").get("reference"));
 }
}
