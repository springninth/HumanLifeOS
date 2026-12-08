package cn.djlife.knowledge.answers;
import cn.djlife.knowledge.*;
import cn.djlife.platform.CommandBus;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class PlannedObservationEvidenceTest {
 final ObjectMapper json=new ObjectMapper();
 JsonNode plan(String from,String to,String intent)throws Exception {
  return json.readTree("{\"queries\":[{\"q\":\"睡眠步数电脑综合\",\"types\":[\"health_day\",\"manictime\"],\"from\":"+from+",\"to\":"+to+",\"match\":\"literal\",\"version_intent\":\""+intent+"\"}],\"relation_hops\":0,\"reason\":\"isolated\"}");
 }
 @Test void zeroLexicalMatchesStillReadPlannedObservationsAndKeepMetrics()throws Exception {
  var access=mock(KnowledgeAccess.class);var db=mock(JdbcTemplate.class);
  when(db.queryForObject(anyString(),eq(Boolean.class))).thenReturn(true);
  when(access.query(any())).thenAnswer(call->{KnowledgeAccess.Query q=call.getArgument(0);if(!q.q().isEmpty())return Map.of("items",List.of());String type=q.types().get(0);return Map.of("items",List.of(Map.of("reference",Map.of("type",type,"id","2026-10-22","version","v1"),"date","2026-10-22")),"total",1,"has_more",false);});
  when(access.read(any())).thenReturn(Map.of("item",Map.of("available",true),"as_of","isolated"));
  when(access.context(any())).thenAnswer(call->{KnowledgeAccess.Context c=call.getArgument(0);boolean health=c.references().get(0).type().equals("health_day");return Map.of("items",List.of(Map.of("text",health?"metadata ".repeat(100):"电脑前台观测 7200秒","fields",health?Map.of("sleep",Map.of("total_asleep_minutes",420),"activity",Map.of("steps",7654)):Map.of("total_seconds",7200))));});
  var evidence=new HistoryAnswerEvidence(access,json,new CommandBus(null,json),db).freeze(plan("\"2026-10-22\"","\"2026-10-28\"","current"),"isolated",Map.of("page_context",Map.of("page","个人认识")));
  String context=evidence.get("context_text").toString();assertTrue(context.contains("420"));assertTrue(context.contains("7654"));assertTrue(context.contains("7200"));assertTrue(context.contains("validated_plan"));
  assertEquals(2,((List<?>)evidence.get("items")).size());
  verify(access).query(argThat(q->q.q().isEmpty()&&q.types().equals(List.of("health_day"))&&q.from().toString().equals("2026-10-22")&&q.to().toString().equals("2026-10-28")));
 }
 @Test void broadHistoricalOrUndatedPlansDoNotEnumerate()throws Exception {
  var parent=Map.<String,Object>of("page_context",Map.of("page","个人认识"));
  for(JsonNode p:List.of(plan("null","null","current"),plan("\"2026-01-01\"","\"2026-10-28\"","current"),plan("\"2026-10-22\"","\"2026-10-28\"","historical")))assertSame(parent,HistoryAnswerEvidence.observationScope(p,parent));
 }
 @Test void unauthorizedHealthIsNotQueried()throws Exception {
  var access=mock(KnowledgeAccess.class);var db=mock(JdbcTemplate.class);when(db.queryForObject(anyString(),eq(Boolean.class))).thenReturn(false);when(access.query(any())).thenReturn(Map.of("items",List.of(),"total",0));
  var evidence=new HistoryAnswerEvidence(access,json,new CommandBus(null,json),db).freeze(plan("\"2026-10-22\"","\"2026-10-28\"","current"),"isolated",Map.of());
  verify(access,never()).query(argThat(q->q.q().isEmpty()&&q.types().contains("health_day")));
  assertTrue(evidence.get("context_text").toString().contains("not_authorized"));
 }
}
