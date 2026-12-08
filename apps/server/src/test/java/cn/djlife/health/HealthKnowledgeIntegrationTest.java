package cn.djlife.health;

import cn.djlife.ai.TestAiCatalog;
import cn.djlife.knowledge.KnowledgeAccess;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import java.time.LocalDate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,properties={
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test",
    "lifeos.health.worker-enabled=false","lifeos.understanding.worker-enabled=false",
    "lifeos.knowledge.semantic-worker-enabled=false","lifeos.vault-path="})
@AutoConfigureMockMvc @org.springframework.context.annotation.Import(TestAiCatalog.class)
class HealthKnowledgeIntegrationTest {
    @Autowired JdbcTemplate db;@Autowired HealthService health;@Autowired KnowledgeAccess knowledge;@Autowired cn.djlife.knowledge.KnowledgeQueryService canonical;
    @Autowired MockMvc mvc;@Autowired ObjectMapper json;
    UUID connection;
    @BeforeEach void reset(){
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        // Range context also selects memory; retained fixtures can reference revisions
        // removed by this reset and poison its surrounding read transaction.
        db.execute("TRUNCATE memory_items,operations,changes,revisions,health_observations,health_sync_runs,health_qr_sessions,health_connections CASCADE");
        db.update("UPDATE health_knowledge_policy SET enabled=false,allow_sleep=true,allow_heart_rate=true,allow_activity=true,allow_spo2=false,allow_stress=false,allow_workouts=false,revision=1,updated_at=now()");
        connection=UUID.randomUUID();db.update("INSERT INTO health_connections(id,region,state,account_hash) VALUES(?,'cn','disconnected','private-account-hash')",connection);
    }
    @AfterEach void restore(){db.update("UPDATE health_knowledge_policy SET enabled=false,allow_sleep=true,allow_heart_rate=true,allow_activity=true,allow_spo2=false,allow_stress=false,allow_workouts=false,revision=1,updated_at=now()");}
    Map<String,Object> observation(String metric,String key,Map<String,Object> normalized,Object raw){var item=new LinkedHashMap<String,Object>();item.put("metric",metric);item.put("source_key",key);item.put("identity_basis","fixture");item.put("source_schema_version","fixture-v1");item.put("source_payload",raw);item.put("normalized",normalized);item.put("collected_at","2026-10-28T12:00:00+08:00");return item;}
    void fixtures(){
        health.record(connection,observation("daily_activity","steps-secret",Map.of("at","2026-10-28T08:00:00+08:00","source_kind","steps","steps",4321,"distance_m",2800,"step_calories_kcal",140),Map.of("secret","raw-activity")));
        health.record(connection,observation("heart_rate","hr-secret",Map.of("at","2026-10-28T09:00:00+08:00","bpm",71,"sample_type","resting"),Map.of("secret","raw-heart")));
        var norm=new LinkedHashMap<String,Object>();norm.put("start_at","2026-10-27T23:00:00+08:00");norm.put("end_at","2026-10-28T07:00:00+08:00");norm.put("duration_minutes",480);norm.put("time_asleep_minutes",430);norm.put("time_awake_minutes",50);norm.put("sleep_score",88);norm.put("is_nap",false);norm.put("stages",List.of(Map.of("name","unverified-secret","minutes",430)));
        health.record(connection,observation("sleep","sleep-secret",norm,Map.of("sid","same","value",Map.of("is_uncomplete",false,"items",List.of(Map.of("state","deep-secret","start_time","1","end_time","61"))))));
    }
    JsonNode patch(String key,String match,String body)throws Exception{return json.readTree(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/api/v1/health/knowledge-policy").contentType(MediaType.APPLICATION_JSON).header("Idempotency-Key",key).header("If-Match",match).content(body)).andReturn().getResponse().getContentAsString());}
    @Test void policyDefaultsOffRequiresConcurrencyAndIsIdempotent()throws Exception{
        JsonNode before=json.readTree(mvc.perform(get("/api/v1/health/knowledge-policy")).andReturn().getResponse().getContentAsString());assertFalse(before.path("enabled").asBoolean());assertEquals(0,before.at("/coverage/day_count").asInt());
        assertEquals(428,mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/api/v1/health/knowledge-policy").contentType(MediaType.APPLICATION_JSON).header("Idempotency-Key","health-policy-a").content("{\"enabled\":true,\"allowed_metrics\":[\"sleep\"]}")).andReturn().getResponse().getStatus());
        JsonNode saved=patch("health-policy-b","\"1\"","{\"enabled\":true,\"allowed_metrics\":[\"sleep\"]}");assertTrue(saved.path("enabled").asBoolean());assertEquals(2,saved.path("revision").asInt());
        assertEquals(saved,patch("health-policy-b","\"1\"","{\"enabled\":true,\"allowed_metrics\":[\"sleep\"]}"));
        assertEquals(412,mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/api/v1/health/knowledge-policy").contentType(MediaType.APPLICATION_JSON).header("Idempotency-Key","health-policy-c").header("If-Match","\"1\"").content("{\"enabled\":false,\"allowed_metrics\":[\"sleep\"]}")).andReturn().getResponse().getStatus());
    }
    @Test void knowledgeIsSanitizedAndDisconnectDoesNotRevokeSavedData()throws Exception{
        fixtures();patch("health-policy-d","\"1\"","{\"enabled\":true,\"allowed_metrics\":[\"sleep\",\"heart_rate\",\"activity\"]}");
        var page=knowledge.query(new KnowledgeAccess.Query("健康",List.of("health_day"),LocalDate.parse("2026-10-28"),LocalDate.parse("2026-10-28"),false,false,null,5,5000));assertEquals(1,((List<?>)page.get("items")).size());
        var id=(Map<?,?>)((List<?>)page.get("items")).get(0);var item=(Map<?,?>)knowledge.read(new KnowledgeAccess.Read("health_day",id.get("id").toString(),id.get("version").toString(),0,5000)).get("item");String encoded=json.writeValueAsString(item);
        assertTrue(encoded.contains("4321"));assertTrue(encoded.contains("430"));assertTrue(encoded.contains("71"));assertFalse(encoded.contains("raw-heart"));assertFalse(encoded.contains("steps-secret"));assertFalse(encoded.contains("private-account-hash"));assertFalse(encoded.contains("deep-secret"));assertFalse(encoded.contains("unverified-secret"));assertFalse(encoded.contains("samples"));String body=item.get("text").toString();assertTrue(body.contains("活动："));assertTrue(body.contains("睡眠："));assertTrue(body.contains("心率："));assertFalse(body.matches("(?s).*[0-9a-f]{8}-[0-9a-f-]{27,}.*"));assertFalse(body.contains("{"));assertFalse(body.contains("source_refs"));
        health.disconnect();assertEquals(1,((List<?>)knowledge.query(new KnowledgeAccess.Query("",List.of("health_day"),null,null,true,false,null,5,5000)).get("items")).size());
    }
    @Test void scopeOnlyChangeChangesVersionAndWithdrawalBlocksAllNewReads()throws Exception{
        fixtures();patch("health-policy-e","\"1\"","{\"enabled\":true,\"allowed_metrics\":[\"sleep\"]}");var first=(Map<?,?>)((List<?>)knowledge.query(new KnowledgeAccess.Query("",List.of("health_day"),null,null,true,false,null,5,5000)).get("items")).get(0);String old=first.get("version").toString();assertNotNull(canonical.semanticIdentity("health_day","2026-10-28"));var sleepOnly=(Map<?,?>)knowledge.read(new KnowledgeAccess.Read("health_day","2026-10-28",old,0,5000)).get("item");String sleepBody=sleepOnly.get("text").toString();assertTrue(sleepBody.contains("睡眠："));assertFalse(sleepBody.contains("活动："));assertFalse(sleepBody.contains("心率："));
        patch("health-policy-f","\"2\"","{\"enabled\":true,\"allowed_metrics\":[\"sleep\",\"activity\"]}");var second=(Map<?,?>)((List<?>)knowledge.query(new KnowledgeAccess.Query("",List.of("health_day"),null,null,true,false,null,5,5000)).get("items")).get(0);assertNotEquals(old,second.get("version"));assertThrows(RuntimeException.class,()->knowledge.read(new KnowledgeAccess.Read("health_day","2026-10-28",old,0,100)));
        patch("health-policy-g","\"3\"","{\"enabled\":false,\"allowed_metrics\":[\"sleep\",\"activity\"]}");assertTrue(((List<?>)knowledge.query(new KnowledgeAccess.Query("",List.of("health_day"),null,null,true,false,null,5,5000)).get("items")).isEmpty());assertNull(canonical.semanticIdentity("health_day","2026-10-28"));assertThrows(RuntimeException.class,()->knowledge.read(new KnowledgeAccess.Read("health_day","2026-10-28",null,0,100)));
    }
    @Test void sourceReferencesAreBoundedWithoutChangingAggregateCoverage()throws Exception{
        for(int i=0;i<35;i++)health.record(connection,observation("heart_rate","hr-"+i,Map.of("at",String.format("2026-10-28T%02d:%02d:00+08:00",i%24,i),"bpm",60+i,"sample_type","sample"),Map.of("private",i)));
        patch("health-policy-j","\"1\"","{\"enabled\":true,\"allowed_metrics\":[\"heart_rate\"]}");var page=knowledge.query(new KnowledgeAccess.Query("",List.of("health_day"),null,null,true,false,null,5,5000));var identity=(Map<?,?>)((List<?>)page.get("items")).get(0);var item=(Map<?,?>)knowledge.read(new KnowledgeAccess.Read("health_day","2026-10-28",identity.get("version").toString(),0,5000)).get("item");var fields=(Map<?,?>)item.get("fields");assertEquals(35,fields.get("source_refs_total"));assertEquals(10,((List<?>)fields.get("source_refs")).size());assertEquals(true,fields.get("source_refs_truncated"));assertEquals(35,((Map<?,?>)fields.get("heart_rate")).get("sample_count"));
    }
    @Test void selectedDayAndRangeContextIncludeOnlyWhileGranted()throws Exception{
        fixtures();patch("health-policy-h","\"1\"","{\"enabled\":true,\"allowed_metrics\":[\"activity\"]}");String day=mvc.perform(get("/api/v1/context/day").param("date","2026-10-28")).andReturn().getResponse().getContentAsString();assertTrue(day.contains("health_day"));assertTrue(day.contains("4321"));JsonNode dayJson=json.readTree(day);String version=dayJson.at("/health_refs/0/version").asText();assertFalse(version.isBlank());
        var identity=(Map<?,?>)((List<?>)knowledge.query(new KnowledgeAccess.Query("",List.of("health_day"),LocalDate.parse("2026-10-28"),LocalDate.parse("2026-10-28"),false,false,null,1,2000)).get("items")).get(0);
        assertEquals(identity.get("version"),version);
        var canonicalRead=knowledge.read(new KnowledgeAccess.Read("health_day","2026-10-28",version,0,2000)).get("item");
        JsonNode healthEvidence=java.util.stream.StreamSupport.stream(dayJson.path("evidence").spliterator(),false).filter(item->"health_day".equals(item.path("source_type").asText())).findFirst().orElseThrow();
        assertEquals(json.readTree(json.writeValueAsString(((Map<?,?>)canonicalRead).get("fields"))),healthEvidence.path("fields"));
        assertEquals(((Map<?,?>)canonicalRead).get("text"),healthEvidence.path("text").asText());
        assertEquals(identity.get("title"),healthEvidence.path("title").asText());
        assertTrue(healthEvidence.at("/fields/sleep").isNull());assertTrue(healthEvidence.at("/fields/heart_rate").isNull());
        String range=mvc.perform(get("/api/v1/range-analyses/context").param("from","2026-10-28").param("to","2026-10-28")).andReturn().getResponse().getContentAsString();assertTrue(range.contains("health_day"));
        patch("health-policy-i","\"2\"","{\"enabled\":false,\"allowed_metrics\":[\"activity\"]}");assertFalse(mvc.perform(get("/api/v1/context/day").param("date","2026-10-28")).andReturn().getResponse().getContentAsString().contains("health_day"));
        String cached=json.writeValueAsString(Map.of("context_text","cached health block 4321","health_refs",List.of(Map.of("id","2026-10-28","version",version))));var rejected=mvc.perform(post("/api/v1/day-analyses/2026-10-28/draft").contentType(MediaType.APPLICATION_JSON).content(cached)).andReturn().getResponse();assertEquals(409,rejected.getStatus());assertTrue(rejected.getContentAsString().contains("HEALTH_CONTEXT_STALE"));
    }
    @Test void newMetricsStayPrivateUntilExplicitPolicyAndChangeKnowledgeVersion()throws Exception{
        var date="2026-10-28T08:00:00+08:00";
        health.record(connection,observation("spo2","oxygen-private",Map.of("at",date,"spo2_pct",97),Map.of("secret","oxygen-raw")));
        health.record(connection,observation("stress","stress-private",Map.of("at",date,"score",0),Map.of("secret","stress-raw")));
        health.record(connection,observation("workouts","workout-private",Map.of("start_at",date,"end_at","2026-10-28T08:15:14+08:00","duration_minutes",15,"activity_type","walking","distance_m",633.0,"calories_kcal",0.0),Map.of("secret","workout-raw")));
        health.record(connection,observation("workouts","workout-private-2",Map.of("start_at","2026-10-28T10:00:00+08:00","end_at","2026-10-28T10:30:00+08:00","duration_minutes",30,"activity_type","core_training","avg_heart_rate_bpm",105),Map.of("secret","workout-raw-2")));
        var initial=health.knowledgePolicy();assertFalse(((List<?>)initial.get("allowed_metrics")).contains("spo2"));assertFalse(((List<?>)initial.get("allowed_metrics")).contains("stress"));assertFalse(((List<?>)initial.get("allowed_metrics")).contains("workouts"));
        patch("extra-policy-a","\"1\"","{\"enabled\":true,\"allowed_metrics\":[\"sleep\"]}");
        assertTrue(((List<?>)knowledge.query(new KnowledgeAccess.Query("",List.of("health_day"),null,null,true,false,null,5,5000)).get("items")).isEmpty());
        patch("extra-policy-b","\"2\"","{\"enabled\":true,\"allowed_metrics\":[\"spo2\",\"stress\",\"workouts\"]}");
        var page=knowledge.query(new KnowledgeAccess.Query("",List.of("health_day"),null,null,true,false,null,5,5000));var identity=(Map<?,?>)((List<?>)page.get("items")).get(0);String version=identity.get("version").toString();var read=(Map<?,?>)knowledge.read(new KnowledgeAccess.Read("health_day","2026-10-28",version,0,5000)).get("item");String text=read.get("text").toString();assertTrue(text.contains("97%"));assertTrue(text.contains("压力分数"));assertTrue(text.contains("专项运动"));assertTrue(text.contains("walking"));assertTrue(text.contains("core_training"));assertTrue(text.contains("08:15:14"));assertTrue(text.contains("10:00:00"));assertTrue(text.contains("平均心率 105"));assertFalse(json.writeValueAsString(read).contains("oxygen-raw"));assertFalse(json.writeValueAsString(read).contains("workout-raw"));assertEquals(1,((List<?>)knowledge.query(new KnowledgeAccess.Query("核心训练",List.of("health_day"),null,null,true,false,null,5,5000)).get("items")).size());
        patch("extra-policy-c","\"3\"","{\"enabled\":true,\"allowed_metrics\":[\"spo2\"]}");var next=(Map<?,?>)((List<?>)knowledge.query(new KnowledgeAccess.Query("",List.of("health_day"),null,null,true,false,null,5,5000)).get("items")).get(0);assertNotEquals(version,next.get("version"));assertThrows(RuntimeException.class,()->knowledge.read(new KnowledgeAccess.Read("health_day","2026-10-28",version,0,100)));String limited=knowledge.read(new KnowledgeAccess.Read("health_day","2026-10-28",next.get("version").toString(),0,5000)).get("item").toString();assertFalse(limited.contains("压力分数"));assertFalse(limited.contains("专项运动"));assertTrue(((List<?>)knowledge.query(new KnowledgeAccess.Query("核心训练",List.of("health_day"),null,null,true,false,null,5,5000)).get("items")).isEmpty());
    }
}
