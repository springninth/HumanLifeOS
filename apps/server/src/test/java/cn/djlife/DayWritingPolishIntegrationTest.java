package cn.djlife;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.MediaType;
import cn.djlife.ai.AiCallGate;
import cn.djlife.analysis.CodexDayAnalysisService;
import cn.djlife.journal.DayWritingController;
import cn.djlife.journal.DayWritingPolishController;
import cn.djlife.platform.ApiException;
import static org.mockito.Mockito.*;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path=","lifeos.ai-execution-enabled=false"})
@AutoConfigureMockMvc @Transactional
class DayWritingPolishIntegrationTest {
 @Autowired JdbcTemplate db; @Autowired MockMvc mvc; @Autowired ObjectMapper json; @Autowired DayWritingController writing;
 @Test void cachesJobsRetainsOldResultAndDetectsChangesWithoutModel() throws Exception {
  assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
  UUID capture=UUID.randomUUID();String date="2002-03-04",url="/api/v1/day-writing/"+date+"/polish";
  db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,?,?,?::date,'user_supplied')",capture,"原文","原文",date);
  var empty=json.readTree(mvc.perform(get(url)).andReturn().getResponse().getContentAsString());assertTrue(empty.path("item").isNull());
  var first=mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content("{}" )).andReturn().getResponse();assertEquals(200,first.getStatus(),first.getContentAsString());
  var firstJson=json.readTree(first.getContentAsString());String id=firstJson.at("/item/id").asText();assertEquals("queued",firstJson.at("/item/status").asText());
  var queue=json.readTree(mvc.perform(get("/api/v1/ai/queue")).andReturn().getResponse().getContentAsString());
  boolean found=false;for(var q:queue.path("items"))if(id.equals(q.path("locator").path("job_id").asText())){found=true;assertEquals("day_writing_polish",q.path("kind").asText());assertEquals(date,q.path("locator").path("date").asText());}assertTrue(found);
  var duplicate=json.readTree(mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content("{}" )).andReturn().getResponse().getContentAsString());assertEquals(id,duplicate.at("/item/id").asText());
  db.update("UPDATE day_writing_polishes SET status='succeeded',body='整理正文' WHERE id=?",UUID.fromString(id));
  var cached=json.readTree(mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content("{}" )).andReturn().getResponse().getContentAsString());assertEquals(id,cached.at("/result/id").asText());assertFalse(cached.path("stale").asBoolean());
  var forced=json.readTree(mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content("{\"force\":true}")).andReturn().getResponse().getContentAsString());assertNotEquals(id,forced.at("/item/id").asText());assertEquals("整理正文",forced.at("/result/body").asText());
  db.update("UPDATE day_writing_polishes SET status='failed' WHERE id=?",UUID.fromString(forced.at("/item/id").asText()));
  db.update("UPDATE captures SET content='原文已变',revision=revision+1 WHERE id=?",capture);
  var changed=json.readTree(mvc.perform(get(url)).andReturn().getResponse().getContentAsString());assertTrue(changed.path("stale").asBoolean());assertEquals("整理正文",changed.at("/result/body").asText());
  var again=json.readTree(mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content("{}" )).andReturn().getResponse().getContentAsString());assertNotEquals(id,again.at("/item/id").asText());
  db.update("UPDATE day_writing_polishes SET status='failed' WHERE id=?",UUID.fromString(again.at("/item/id").asText()));
  var failed=json.readTree(mvc.perform(get(url)).andReturn().getResponse().getContentAsString());assertEquals("failed",failed.at("/item/status").asText());assertEquals("整理正文",failed.at("/result/body").asText());
  db.update("UPDATE captures SET content=?,revision=revision+1 WHERE id=?","超".repeat(15001),capture);
  assertEquals(400,mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content("{}" )).andReturn().getResponse().getStatus());
 }
 @Test void rateLimitRetriesWithCooldownAndKeepsOldResult() throws Exception {
  UUID capture=UUID.randomUUID(),old=UUID.randomUUID(),job=UUID.randomUUID();String date="2003-04-05";
  db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,?,?,?::date,'user_supplied')",capture,"原文","原文",date);
  db.update("INSERT INTO day_writing_polishes(id,writing_date,source_hash,source_snapshot,source_body,status,body,created_at) VALUES(?,?::date,'old','[]'::jsonb,'原文','succeeded','旧稿',now()-interval '1 minute')",old,date);
  db.update("INSERT INTO day_writing_polishes(id,writing_date,source_hash,source_snapshot,source_body,status) VALUES(?,?::date,'new','[]'::jsonb,'原文','queued')",job,date);
  AiCallGate gate=mock(AiCallGate.class);AiCallGate.Permit permit=mock(AiCallGate.Permit.class);when(gate.worker(true)).thenReturn(permit);
  CodexDayAnalysisService model=mock(CodexDayAnalysisService.class);when(model.polishWriting(any(),anyString())).thenThrow(new ApiException(503,"CODEX_RATE_LIMITED","限制"));
  var worker=new DayWritingPolishController(db,writing,json,gate,model);worker.work();
  var row=db.queryForMap("SELECT status,error_code,next_attempt_at>now() AS waiting FROM day_writing_polishes WHERE id=?",job);
  assertEquals("queued",row.get("status"));assertEquals("CODEX_RATE_LIMITED",row.get("error_code"));assertEquals(true,row.get("waiting"));
  var response=json.readTree(mvc.perform(get("/api/v1/day-writing/"+date+"/polish")).andReturn().getResponse().getContentAsString());assertEquals("旧稿",response.at("/result/body").asText());
  worker.work();verify(model,times(1)).polishWriting(any(),anyString());
 }
 @Test void workerPersistsSuccessWithoutChangingSources() throws Exception {
  UUID capture=UUID.randomUUID(),journal=UUID.randomUUID(),job=UUID.randomUUID();String date="2004-05-06";
  db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,?,?,?::date,'user_supplied')",capture,"记录原文","记录原文",date);
  db.update("INSERT INTO journals(id,journal_date,body) VALUES(?,?::date,?)",journal,date,"日记原文");
  db.update("INSERT INTO day_writing_polishes(id,writing_date,source_hash,source_snapshot,source_body,status) VALUES(?,?::date,'hash','[]'::jsonb,'记录原文\n\n日记原文','queued')",job,date);
  AiCallGate gate=mock(AiCallGate.class);AiCallGate.Permit permit=mock(AiCallGate.Permit.class);when(gate.worker(true)).thenReturn(permit);
  CodexDayAnalysisService model=mock(CodexDayAnalysisService.class);
  when(model.polishWriting(any(),anyString())).thenReturn(java.util.Map.of("body","整理后的正文","model","fixture-model","model_runtime",java.util.Map.of("effort","low","settings_revision",7)));
  new DayWritingPolishController(db,writing,json,gate,model).work();
  var row=db.queryForMap("SELECT status,body,model,model_effort,model_settings_revision FROM day_writing_polishes WHERE id=?",job);
  assertEquals("succeeded",row.get("status"));assertEquals("整理后的正文",row.get("body"));assertEquals("fixture-model",row.get("model"));assertEquals("low",row.get("model_effort"));assertEquals(7L,((Number)row.get("model_settings_revision")).longValue());
  var original=db.queryForMap("SELECT content,revision FROM captures WHERE id=?",capture);assertEquals("记录原文",original.get("content"));assertEquals(1L,((Number)original.get("revision")).longValue());
  var diary=db.queryForMap("SELECT body,revision FROM journals WHERE id=?",journal);assertEquals("日记原文",diary.get("body"));assertEquals(1L,((Number)diary.get("revision")).longValue());
  var response=json.readTree(mvc.perform(get("/api/v1/day-writing/"+date+"/polish")).andReturn().getResponse().getContentAsString());assertEquals("整理后的正文",response.at("/result/body").asText());assertEquals("fixture-model",response.at("/result/model").asText());
  verify(model).polishWriting(eq(java.time.LocalDate.parse(date)),eq("记录原文\n\n日记原文"));
 }

}
