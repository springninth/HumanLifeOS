package cn.djlife.ai;
import cn.djlife.knowledge.answers.*;
import cn.djlife.platform.*;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path=","lifeos.understanding.worker-enabled=false","lifeos.knowledge.semantic-worker-enabled=false","lifeos.history-answers.worker-enabled=false"})
@AutoConfigureMockMvc @Import({TestAiCatalog.class,AiControlIntegrationTest.Configuration.class})
class AiControlIntegrationTest {
 static class Fake implements HistoryAnswerProvider {
  ObjectMapper json=new ObjectMapper();Runnable duringPlan;int plans,answers;
  public String model(){return "gpt-6-sol";}
  public JsonNode invoke(String stage,String input){assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());if(stage.equals("plan")){plans++;if(duringPlan!=null)duringPlan.run();var q=new LinkedHashMap<String,Object>();q.put("q","隔离不存在");q.put("types",List.of("capture"));q.put("from",null);q.put("to",null);q.put("match","literal");q.put("version_intent","current");return json.valueToTree(Map.of("queries",List.of(q),"relation_hops",0,"reason","isolated plan"));}answers++;return json.valueToTree(Map.of("text","资料不足。","citations",List.of(),"limitations",List.of("未检索到资料")));}
 }
 @TestConfiguration static class Configuration {@Bean @Primary Fake fake(){return new Fake();}}
 @Autowired JdbcTemplate db;@Autowired MockMvc mvc;@Autowired ObjectMapper json;@Autowired AiRuntimeSettings settings;@Autowired AiCallGate gate;@Autowired TestAiCatalog.Catalog catalog;@Autowired HistoryAnswerService service;@Autowired Fake fake;
 @BeforeEach void reset(){assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));assertEquals(54339,db.queryForObject("SELECT inet_server_port()",Integer.class));db.execute("TRUNCATE knowledge_answer_turns,knowledge_conversations,captures,journals,understanding_jobs,memory_items,revisions,changes,operations CASCADE");db.update("UPDATE change_clock SET value=0 WHERE id=1");db.update("UPDATE understanding_settings SET history_memory=jsonb_set(history_memory,'{enabled}','false'),history_scan_cursor=NULL,history_scan_complete=false");db.update("UPDATE ai_runtime_settings SET model=NULL,effort=NULL,paused=false,revision=1,last_runtime=NULL");db.update("UPDATE understanding_settings SET auto_enabled=false,auto_memory_enabled=false");db.update("UPDATE knowledge_semantic_settings SET enabled=false");catalog.fail=false;catalog.exhausted=false;catalog.unknown=false;catalog.read(true,false);fake.duringPlan=null;fake.plans=0;fake.answers=0;}
 JsonNode call(MockHttpServletRequestBuilder request,Object body,int status)throws Exception{request.contentType(MediaType.APPLICATION_JSON);if(body!=null)request.content(json.writeValueAsString(body)).header("Idempotency-Key",UUID.randomUUID().toString());var response=mvc.perform(request).andReturn().getResponse();String text=response.getContentAsString(StandardCharsets.UTF_8);assertEquals(status,response.getStatus(),text);return json.readTree(text);}
 JsonNode queued()throws Exception{return queued("隔离问题？");}
 JsonNode queued(String question)throws Exception{var c=call(post("/api/v1/knowledge/conversations"),Map.of("title","隔离设置问答"),201).path("conversation");var q=new LinkedHashMap<String,Object>();q.put("question",question);q.put("parent_turn_id",null);q.put("expected_conversation_revision",c.path("revision").asLong());return call(post("/api/v1/knowledge/conversations/"+c.path("id").asText()+"/turns"),q,202);}
 JsonNode state(JsonNode task)throws Exception{return call(get("/api/v1/knowledge/conversations/"+task.at("/conversation/id").asText()+"/turns/"+task.at("/turn/id").asText()),null,200).path("turn");}
 void save(String model,String effort,boolean paused){long revision=settings.selection().settings_revision();settings.save(new AiRuntimeSettings.Input(model,effort,paused),"\""+revision+"\"",UUID.randomUUID().toString());}
 @Test void queueTitlesStripOnlyExactGeneratedPageContextBeforeProjection()throws Exception{
  String suffix="。请以此作为提问背景，按问题需要检索相关历史；页面范围不是全部证据范围，仍遵守已有资料授权。\n\n";
  String contextual="当前查看：财务 · 2026-10-01 至 2026-10-29"+suffix+"昨天买了什么";
  var withContext=queued(contextual);var ordinary=queued("普通历史问题");var nearMatch=queued("当前查看：财务"+suffix.stripTrailing()+"昨天买了什么");
  var queue=call(get("/api/v1/ai/queue"),null,200);assertEquals(3,queue.path("total").asInt());
  Map<String,String> titles=new HashMap<>();for(var item:queue.path("items"))titles.put(item.at("/locator/turn_id").asText(),item.path("title").asText());
  assertEquals("昨天买了什么",titles.get(withContext.at("/turn/id").asText()));
  assertEquals("普通历史问题",titles.get(ordinary.at("/turn/id").asText()));
  assertTrue(titles.get(nearMatch.at("/turn/id").asText()).startsWith("当前查看：财务"));
  assertEquals(contextual,db.queryForObject("SELECT question FROM knowledge_answer_turns WHERE id=?",String.class,UUID.fromString(withContext.at("/turn/id").asText())));
 }
 @Test void sharedSelectionFreezesEachStageAndRejectsUnsupportedEffortWithoutInference()throws Exception{
  save("gpt-6-sol","high",false);var task=queued();fake.duringPlan=()->save("gpt-6-luna","low",false);assertTrue(service.runOne());var done=state(task);assertEquals("succeeded",done.path("status").asText());assertEquals("gpt-6-sol",done.at("/stage_runtimes/plan/model").asText());assertEquals("high",done.at("/stage_runtimes/plan/effort").asText());assertEquals("gpt-6-luna",done.at("/stage_runtimes/answer/model").asText());assertEquals("low",done.at("/stage_runtimes/answer/effort").asText());assertEquals(1,fake.plans);assertEquals(1,fake.answers);assertEquals("AI_MODEL_UNAVAILABLE",assertThrows(ApiException.class,()->save("gpt-6-luna","ultra",false)).code);
 }
 @Test void midstagePausePreservesAnswerGrantAndResumeDoesNotReplanOrReviveFailedTurns()throws Exception{
  var task=queued();fake.duringPlan=()->save("gpt-6-sol",null,true);assertTrue(service.runOne());var paused=state(task);assertEquals("queued",paused.path("status").asText());assertEquals("answer",paused.path("stage").asText());assertEquals(1,paused.at("/grant/remaining").asInt());assertEquals(0,fake.answers);assertFalse(service.runOne());save("gpt-6-sol",null,false);assertTrue(service.runOne());assertEquals(1,fake.plans);assertEquals(1,fake.answers);db.update("UPDATE knowledge_answer_turns SET status='failed',stage='answer' WHERE id=?",UUID.fromString(task.at("/turn/id").asText()));save("gpt-6-sol",null,true);save("gpt-6-sol",null,false);assertFalse(service.runOne());
 }
 @Test void knownQuotaResetRequiresSuccessfulReadonlyRefreshUnknownRetainsHonestStateAndGetDoesNotProbe()throws Exception{
  var task=queued();catalog.exhausted=true;catalog.read(true,false);assertFalse(service.runOne());assertEquals("queued",state(task).path("status").asText());catalog.fail=true;catalog.read(true,false);assertEquals("quota_wait",gate.reason(false));assertTrue((Boolean)CodexAccountCatalog.map(catalog.read(false,false).get("limits")).get("waiting_for_refresh"));catalog.fail=false;catalog.exhausted=false;catalog.unknown=true;catalog.read(true,false);assertEquals("unknown",CodexAccountCatalog.map(catalog.read(false,false).get("limits")).get("state"));int probes=catalog.probes;call(get("/api/v1/ai/runtime"),null,200);call(get("/api/v1/ai/settings"),null,200);call(get("/api/v1/ai/queue"),null,200);assertEquals(probes,catalog.probes);assertEquals(0,fake.plans);catalog.unknown=false;catalog.read(true,false);assertNull(gate.reason(false));assertTrue(service.runOne());assertEquals(1,fake.plans);assertEquals(1,fake.answers);
 }
 @Test void pausedSettingsAndQueueAreReadOnlyAndExposeOriginalLocator()throws Exception{
  var task=queued();save("gpt-6-sol",null,true);int probes=catalog.probes;var list=call(get("/api/v1/ai/queue"),null,200);assertEquals(task.at("/turn/id").asText(),list.at("/items/0/locator/turn_id").asText());assertEquals("paused",list.at("/items/0/reason").asText());assertFalse(service.runOne());assertEquals(0,fake.plans);assertEquals(probes,catalog.probes);assertEquals("AI_PAUSED",assertThrows(ApiException.class,()->gate.begin()).code);
 }
 @Test void automaticDailyBudgetWaitKeepsOriginalReasonAndResumeTimeWithoutModelOrGetMutation()throws Exception{
  UUID source=UUID.randomUUID(),job=UUID.randomUUID();String body="隔离自动记忆预算等待。";db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,?,?,'2026-10-25','user_supplied')",source,body,body);db.update("INSERT INTO understanding_jobs(id,source_type,source_id,source_revision,source_hash,source_text,source_date,model,trigger_type,schema_version,status,automatic_memory,error_code,message,memory_next_attempt_at) VALUES(?,'capture',?,1,?,?, '2026-10-25','gpt-6-sol','auto',2,'paused',true,'AUTO_MEMORY_DAILY_LIMIT','本日自动整理尝试预算已用完，将按策略跨日继续',now()+interval '1 day')",job,source,cn.djlife.analysis.RangeEvidenceService.hash(body),body);int probes=catalog.probes;
  var list=call(get("/api/v1/ai/queue"),null,200);assertEquals(1,list.path("total").asInt());var item=list.path("items").get(0);assertEquals("budget_wait",item.path("reason").asText());assertEquals("paused",item.path("stored_status").asText());assertEquals("AUTO_MEMORY_DAILY_LIMIT",item.path("error_code").asText());assertTrue(item.path("message").asText().contains("跨日继续"));assertTrue(item.path("automatic_memory").asBoolean());assertFalse(item.path("next_attempt_at").isNull());assertEquals(source.toString(),item.at("/locator/source_id").asText());assertEquals("2026-10-25",item.at("/locator/source_date").asText());assertEquals(1,list.at("/counts/waiting").asInt());assertEquals("paused",db.queryForObject("SELECT status FROM understanding_jobs WHERE id=?",String.class,job));assertEquals(0,fake.plans);assertEquals(0,fake.answers);assertEquals(probes,catalog.probes);
 }

}
