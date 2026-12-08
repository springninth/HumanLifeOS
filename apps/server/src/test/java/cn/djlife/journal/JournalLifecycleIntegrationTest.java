package cn.djlife.journal;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path=","lifeos.understanding.worker-enabled=false","lifeos.knowledge.semantic-worker-enabled=false"})
@AutoConfigureMockMvc class JournalLifecycleIntegrationTest {
 @Autowired JdbcTemplate db;@Autowired MockMvc mvc;@Autowired ObjectMapper json;
 @BeforeEach void reset(){assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));assertEquals(54339,db.queryForObject("SELECT inet_server_port()",Integer.class));db.execute("TRUNCATE journals,captures,daily_events,memory_items,changes,revisions,operations CASCADE");db.update("UPDATE understanding_settings SET auto_enabled=false,auto_memory_enabled=false");}
 JsonNode call(MockHttpServletRequestBuilder req,Object body,String rev,int status)throws Exception{req.header("Idempotency-Key",UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON);if(rev!=null)req.header("If-Match",rev);if(body!=null)req.content(json.writeValueAsString(body));var r=mvc.perform(req).andReturn().getResponse();assertEquals(status,r.getStatus(),r.getContentAsString());return json.readTree(r.getContentAsString());}
 @Test void dateMoveDeleteRestorePreservesIdentityAndEvidenceBoundaries()throws Exception{
  String text="fixture uniquely identifies journal",date="2026-10-01",next="2026-10-02",occupied="2026-10-03";
  String id=call(put("/api/v1/journals/"+date),Map.of("body",text),"\"0\"",200).at("/item/id").asText();
  call(post("/api/v1/memories"),Map.of("claim","fixture memory","kind","fact","source_type","journal","source_id",id,"expected_source_revision",1),null,201);
  call(put("/api/v1/journals/"+occupied),Map.of("body","other"),"\"0\"",200);
  call(patch("/api/v1/journals/by-id/"+id),Map.of("journal_date",occupied),"\"1\"",409);
  var moved=call(patch("/api/v1/journals/by-id/"+id),Map.of("journal_date",next),"\"1\"",200).path("item");assertEquals(id,moved.path("id").asText());assertEquals(text,moved.path("body").asText());assertEquals(2,moved.path("revision").asInt());
  assertFalse(call(get("/api/v1/context/day?date="+date),null,null,200).toString().contains(text));assertTrue(call(get("/api/v1/day-writing/"+next),null,null,200).toString().contains(text));
  call(post("/api/v1/journals/by-id/"+id+"/delete"),null,"\"1\"",412);call(post("/api/v1/journals/by-id/"+id+"/delete"),null,"\"2\"",200);
  assertTrue(call(get("/api/v1/journals/"+next),null,null,200).path("item").isNull());assertFalse(call(get("/api/v1/day-writing/"+next),null,null,200).toString().contains(text));assertFalse(call(get("/api/v1/context/day?date="+next),null,null,200).toString().contains(text));
  assertFalse(call(get("/api/v1/search").param("q",text),null,null,200).path("groups").toString().contains(id));assertFalse(call(post("/api/v1/knowledge/query"),Map.of("q",text,"types",List.of("journal"),"match","literal"),null,200).toString().contains(id));
  assertEquals(0,call(get("/api/v1/memories/context"),null,null,200).path("items").size());assertEquals(false,db.queryForObject("SELECT available FROM understanding_sources WHERE source_type='journal' AND source_id=?",Boolean.class,UUID.fromString(id)));
  assertTrue(call(get("/api/v1/journals/trash"),null,null,200).toString().contains(id));assertEquals(3,call(get("/api/v1/journals/by-id/"+id),null,null,200).at("/item/revision").asInt());
  assertTrue(call(get("/api/v1/history/journal/"+id),null,null,200).path("items").size()>=3);String newId=call(put("/api/v1/journals/"+next),Map.of("body","new journal"),"\"0\"",200).at("/item/id").asText();assertNotEquals(id,newId);
  call(post("/api/v1/journals/by-id/"+id+"/restore"),null,"\"3\"",409);
  assertEquals("new journal",call(get("/api/v1/journals/"+next),null,null,200).at("/item/body").asText());
  var restored=call(post("/api/v1/journals/by-id/"+id+"/restore"),Map.of("journal_date","2026-10-04"),"\"3\"",200).path("item");assertEquals(id,restored.path("id").asText());assertEquals(text,restored.path("body").asText());assertTrue(call(get("/api/v1/day-writing/2026-10-04"),null,null,200).toString().contains(text));assertFalse(call(get("/api/v1/journals/trash"),null,null,200).toString().contains(id));assertEquals(true,db.queryForObject("SELECT available FROM understanding_sources WHERE source_type='journal' AND source_id=?",Boolean.class,UUID.fromString(id)));
 }
 @Test void deletionRemovesPreviouslyCurrentJournalMemoryFromModelContext()throws Exception{
  String id=call(put("/api/v1/journals/2026-10-10"),Map.of("body","fixture direct memory source"),"\"0\"",200).at("/item/id").asText();
  call(post("/api/v1/memories"),Map.of("claim","fixture direct memory","kind","fact","source_type","journal","source_id",id,"expected_source_revision",1),null,201);
  assertEquals(1,call(get("/api/v1/memories/context"),null,null,200).path("items").size());call(post("/api/v1/journals/by-id/"+id+"/delete"),null,"\"1\"",200);
  assertEquals(0,call(get("/api/v1/memories/context"),null,null,200).path("items").size());
  var restored=call(post("/api/v1/journals/by-id/"+id+"/restore"),null,"\"2\"",200).path("item");assertEquals(id,restored.path("id").asText());assertEquals("2026-10-10",restored.path("journal_date").asText());
 }
 @Test void dateAndBodyAreAtomicOnConflictAndSuccess()throws Exception{
  String original="fixture original",replacement="fixture replacement";
  String id=call(put("/api/v1/journals/2026-10-11"),Map.of("body",original),"\"0\"",200).at("/item/id").asText();
  call(put("/api/v1/journals/2026-10-12"),Map.of("body","occupied"),"\"0\"",200);
  call(patch("/api/v1/journals/by-id/"+id),Map.of("journal_date","2026-10-12","body",replacement),"\"1\"",409);
  assertEquals(original,call(get("/api/v1/journals/2026-10-11"),null,null,200).at("/item/body").asText());
  var saved=call(patch("/api/v1/journals/by-id/"+id),Map.of("journal_date","2026-10-13","body",replacement),"\"1\"",200).path("item");
  assertEquals(id,saved.path("id").asText());assertEquals("2026-10-13",saved.path("journal_date").asText());assertEquals(replacement,saved.path("body").asText());assertEquals(2,saved.path("revision").asInt());
 }
}

