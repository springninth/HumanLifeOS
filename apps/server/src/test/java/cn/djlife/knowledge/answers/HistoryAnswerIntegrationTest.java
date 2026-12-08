package cn.djlife.knowledge.answers;

import cn.djlife.platform.*;
import cn.djlife.analysis.AiFailure;
import cn.djlife.knowledge.*;
import org.springframework.boot.test.mock.mockito.SpyBean;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.http.MediaType;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path=","lifeos.understanding.worker-enabled=false","lifeos.knowledge.semantic-worker-enabled=false","lifeos.history-answers.worker-enabled=false"})
@AutoConfigureMockMvc @Import({HistoryAnswerIntegrationTest.Configuration.class,cn.djlife.ai.TestAiCatalog.class})
class HistoryAnswerIntegrationTest {
 static class Fake implements HistoryAnswerProvider {
  ObjectMapper json=new ObjectMapper();JsonNode plan;int plans,answers;boolean failAnswer,invalidCitation,timeoutProfile;String preferVersion;JsonNode lastPlan,lastAnswer;
  public String model(){return "fake-two-stage-history";}
  public JsonNode invoke(String stage,String input)throws Exception{assertFalse(TransactionSynchronizationManager.isActualTransactionActive());var data=json.readTree(input);if(stage.equals("profile")){
   if(timeoutProfile){timeoutProfile=false;throw AiFailure.exception("CODEX_TIMEOUT");}
   lastAnswer=data;
   var ids=new ArrayList<String>();
   for(JsonNode memory:data.path("memories"))ids.add(memory.path("id").asText());
   var observations=new ArrayList<String>();
   for(JsonNode item:data.path("life_evidence"))observations.add(item.path("id").asText());
   return json.valueToTree(Map.of("overview","阶段之间的变化来自多份记录。", "memory_ids",ids,"life_evidence_ids",observations,
       "domains",List.of(Map.of("title","学习与实践","body","先明确方向，随后将它落实到实践。","memory_ids",ids,"life_evidence_ids",observations))));
  }
  if(stage.equals("plan")){plans++;lastPlan=data;assertEquals("Asia/Shanghai",data.path("timezone").asText());assertFalse(data.path("today").asText().isBlank());return plan;}
   answers++;lastAnswer=data;assertTrue(input.length()<=15000);if(failAnswer)throw new ApiException(429,"CODEX_RATE_LIMITED","isolated quota");var citations=new ArrayList<Object>();JsonNode selected=null;for(var item:data.at("/evidence/items"))if(selected==null||Objects.equals(preferVersion,item.at("/reference/version").asText()))selected=item;
   if(data.at("/parent/memory_topic").isTextual()){
    for(var item:data.at("/evidence/items")){
     var text=item.path("text").asText();
     citations.add(Map.of("evidence_id",item.path("evidence_id").asText(),"quote",HistoryAnswerEvidence.prefix(text,30)));
    }
    var observations=new ArrayList<String>();
    for(var item:data.path("life_evidence"))observations.add(item.path("id").asText());
    return json.valueToTree(Map.of("text",data.at("/question").asText().startsWith("请根据这些")?"隔离主题阶段一。\n\n隔离主题阶段二。":"隔离主题认识正文。","citations",citations,"limitations",List.of(),"life_evidence_ids",observations));
   }
   if(invalidCitation)citations.add(Map.of("evidence_id","invented","quote","not an original quote"));else if(selected!=null)citations.add(Map.of("evidence_id",selected.path("evidence_id").asText(),"quote",HistoryAnswerEvidence.prefix(selected.path("text").asText(),40)));
   return json.valueToTree(Map.of("text",selected==null?"资料不足，无法确定。":"根据固定证据作答。","citations",citations,"limitations",List.of("只覆盖本次有界检索。")));
  }
 }
 @TestConfiguration static class Configuration {@Bean @Primary Fake historyFake(){return new Fake();}}
 @SpyBean SharedKnowledgeAccess knowledge; @SpyBean cn.djlife.memory.TopicMemoryWriter topicWriter; @Autowired HistoryAnswerEvidence historyEvidence;
 @Autowired MockMvc mvc;@Autowired JdbcTemplate db;@Autowired ObjectMapper json;@Autowired Fake fake;@Autowired HistoryAnswerService service;@Autowired cn.djlife.memory.MemoryProfileService profiles;@Autowired CommandBus commands;
 @BeforeEach void reset(){org.mockito.Mockito.reset(knowledge);assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));assertEquals(54339,db.queryForObject("SELECT inet_server_port()",Integer.class));db.execute("TRUNCATE finance_batches,finance_manual_records,steam_local_snapshots,memory_profile_runs,knowledge_answer_turns,knowledge_conversations,editor_record_links,captures,journals,source_documents,projects,tasks,daily_events,collections,manictime_observations,manictime_days,health_observations,health_connections,understanding_jobs,memory_items,revisions,changes,operations CASCADE");db.update("UPDATE health_knowledge_policy SET enabled=false,allow_sleep=true,allow_heart_rate=true,allow_activity=true");db.update("UPDATE change_clock SET value=0 WHERE id=1");db.update("UPDATE understanding_settings SET history_memory=jsonb_set(history_memory,'{enabled}','false'),history_scan_cursor=NULL,history_scan_complete=false");db.update("UPDATE understanding_settings SET auto_enabled=false,auto_memory_enabled=false");db.update("UPDATE knowledge_semantic_settings SET enabled=false");db.update("UPDATE ai_runtime_settings SET model=NULL,effort=NULL,paused=false");fake.plans=0;fake.answers=0;fake.failAnswer=false;fake.invalidCitation=false;fake.timeoutProfile=false;fake.preferVersion=null;fake.plan=plan("无此隔离资料","capture","current",0);}
 @AfterEach void restoreHealthAuthorization(){db.update("UPDATE understanding_settings SET memory_daily_attempt_limit=8,memory_record_daily_attempt_limit=8");db.update("UPDATE health_knowledge_policy SET enabled=false,allow_sleep=true,allow_heart_rate=true,allow_activity=true");}
 JsonNode call(MockHttpServletRequestBuilder request,Object body,int expected)throws Exception{return call(request,body,expected,UUID.randomUUID().toString());}
 JsonNode call(MockHttpServletRequestBuilder request,Object body,int expected,String key)throws Exception{request.contentType(MediaType.APPLICATION_JSON);if(body!=null)request.content(json.writeValueAsString(body)).header("Idempotency-Key",key);var response=mvc.perform(request).andReturn().getResponse();String text=response.getContentAsString(StandardCharsets.UTF_8);assertEquals(expected,response.getStatus(),text);return json.readTree(text);}
 JsonNode plan(String q,String type,String version,int hops){var query=new LinkedHashMap<String,Object>();query.put("q",q);query.put("types",List.of(type));query.put("from",null);query.put("to",null);query.put("match","literal");query.put("version_intent",version);return json.valueToTree(Map.of("queries",List.of(query),"relation_hops",hops,"reason","isolated natural-language plan"));}
 JsonNode create()throws Exception{return call(post("/api/v1/knowledge/conversations"),Map.of("title","隔离问答"),201).path("conversation");}
 JsonNode ask(JsonNode conversation,String question,UUID parent)throws Exception{return ask(conversation,question,parent,null);}
 JsonNode ask(JsonNode conversation,String question,UUID parent,Map<String,Object> pageContext)throws Exception{var input=new LinkedHashMap<String,Object>();input.put("question",question);input.put("parent_turn_id",parent);input.put("expected_conversation_revision",conversation.path("revision").asLong());if(pageContext!=null)input.put("page_context",pageContext);return call(post("/api/v1/knowledge/conversations/"+conversation.path("id").asText()+"/turns"),input,202);}
 JsonNode getTurn(JsonNode result)throws Exception{return call(get("/api/v1/knowledge/conversations/"+result.at("/conversation/id").asText()+"/turns/"+result.at("/turn/id").asText()),null,200);}
 UUID capture(String text,String date){UUID id=UUID.randomUUID();db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,?,?,?::date,'user_supplied')",id,text,text,date);return id;}
 @Test void topicAnswerPersistsOneCanonicalMemoryWithDatedEvidence() throws Exception {
  capture("隔离主题的第一份记录，准备材料。","2026-07-13");
  capture("隔离主题的另一份记录，比较两个选择。","2026-09-11");
  db.update("INSERT INTO finance_manual_records(id,event_date,title,kind,amount) VALUES(?,?::date,'报名材料打印','expense',15.50)",UUID.randomUUID(),"2026-08-01");
  db.update("INSERT INTO finance_manual_records(id,event_date,title,kind,amount) VALUES(?,?::date,'阶段外购物','expense',99)",UUID.randomUUID(),"2026-10-01");
  db.update("INSERT INTO manictime_days(activity_date,source_id,source_version,digest,total_seconds) VALUES(?::date,'fixture','v1',?,3600)","2026-08-01","c".repeat(64));
  var conversation=create();
  var path="/api/v1/knowledge/conversations/"+conversation.path("id").asText()+"/turns";
  var input=Map.of("question","整理这段经历","memory_topic","隔离主题","expected_conversation_revision",conversation.path("revision").asLong());
  var result=call(post(path),input,202);
  assertTrue(service.runOne());
  var done=getTurn(result).path("turn");
  assertEquals("succeeded",done.path("status").asText(),done.path("message").asText());
  assertEquals(0,fake.plans);
  assertEquals(1,fake.answers);
  var id=done.at("/answer/memory_id").asText();
  var memory=call(get("/api/v1/memories/"+id),null,200).path("item");
  assertEquals("隔离主题认识正文。",memory.path("claim").asText());
  assertEquals("automatic",memory.path("origin").asText());
  var observations=memory.at("/automation/life_evidence");
  assertTrue(observations.toString().contains("报名材料打印"));
  assertFalse(observations.toString().contains("阶段外购物"));
  assertTrue(observations.toString().contains("电脑前台活动"));
  assertFalse(observations.toString().contains("健康设备记录"));
  for(var observation:observations){
   assertEquals("2026-07-13",observation.path("from").asText());
   assertEquals("2026-09-11",observation.path("to").asText());
  }
  assertEquals(2,memory.at("/evidence_summary/independent_current").asInt());
  assertEquals(2,call(get("/api/v1/memories/"+id+"/evidence"),null,200).path("items").size());
  assertEquals(1,db.queryForObject("SELECT count(*) FROM memory_items",Integer.class));

  db.update("UPDATE memory_items SET automation='{\"effect\":\"reinforce\"}'::jsonb WHERE id=?::uuid",id);
  conversation=create();
  var retry=call(post("/api/v1/knowledge/conversations/"+conversation.path("id").asText()+"/turns"),input,202);
  assertTrue(service.runOne());
  assertEquals(id,getTurn(retry).at("/turn/answer/memory_id").asText());
  assertEquals(1,db.queryForObject("SELECT count(*) FROM memory_items",Integer.class));

  UUID detached=UUID.randomUUID();
  db.update("""
      INSERT INTO memory_items(id,claim,kind,source_type,source_id,source_revision,origin,basis)
      SELECT ?,claim,kind,source_type,source_id,source_revision,origin,basis FROM memory_items WHERE id=?::uuid
      """,detached,id);
  db.update("UPDATE knowledge_answer_turns SET answer=jsonb_set(answer,'{memory_id}',to_jsonb(?::text)) WHERE id=?::uuid",
      detached.toString(),result.at("/turn/id").asText());
  conversation=create();
  var reread=call(post("/api/v1/knowledge/conversations/"+conversation.path("id").asText()+"/turns"),input,202);
  assertTrue(service.runOne());
  assertEquals(id,getTurn(reread).at("/turn/answer/memory_id").asText());
  assertEquals(2,db.queryForObject("SELECT count(*) FROM memory_items",Integer.class));
 }

 @Test void historyWorkerDiscoversAndSavesTopicWithoutAnAskAndSharesDailyBudget() throws Exception {
  for(var date:List.of("2026-08-13","2026-09-11","2026-07-04")) {
   UUID id=capture("隔离主题原文，记录于"+date+"，已完成准备。",date);
   db.update("UPDATE captures SET source_label=? WHERE id=?","隔离主题事项 · 内容日期 "+date,id);
  }
  service.discoverAutomaticTopics();
  assertEquals(0,db.queryForObject("SELECT count(*) FROM knowledge_answer_turns",Integer.class));
  db.update("""
      UPDATE understanding_settings SET auto_memory_enabled=true,
          history_memory='{"enabled":true,"types":["capture"],"from":"2026-08-01","to":null,"include_undated":false}',
          memory_usage_day=(now() AT TIME ZONE 'Asia/Shanghai')::date,
          memory_attempts_today=memory_daily_attempt_limit
      """);
  service.discoverAutomaticTopics();
  service.discoverAutomaticTopics();
  assertEquals(1,db.queryForObject("SELECT count(*) FROM knowledge_answer_turns",Integer.class));
  assertFalse(service.runOne());
  assertEquals(0,fake.answers);
  db.update("UPDATE understanding_settings SET memory_attempts_today=0");
  assertTrue(service.runOne());
  var saved=call(get("/api/v1/memories?status=active&kind=experience&historical_topics=true&limit=6"),null,200);
  assertEquals(1,saved.path("total").asInt(),db.queryForObject("SELECT coalesce(error_code,status) FROM knowledge_answer_turns",String.class));
  var item=saved.at("/items/0");
  assertEquals("隔离主题",item.at("/automation/topic").asText());
  assertEquals(2,item.at("/evidence_summary/independent_current").asInt());
  assertEquals("2026-08-13",item.at("/observation_range/from").asText());
  assertEquals("2026-09-11",item.at("/observation_range/to").asText());
  assertEquals(1,db.queryForObject("SELECT memory_attempts_today FROM understanding_settings",Integer.class));
  assertEquals(1,fake.answers);
  service.discoverAutomaticTopics();
  assertEquals(1,db.queryForObject("SELECT count(*) FROM knowledge_answer_turns",Integer.class));
 }

 @Test void automaticTopicResavesStoredMultilineAnswerWithoutSpendingAnotherAttempt() throws Exception {
  for(var date:List.of("2026-08-13","2026-09-11")){
   UUID id=capture("隔离主题原文，写于"+date+"。",date);
   db.update("UPDATE captures SET source_label='隔离主题事项' WHERE id=?",id);
  }
  db.update("""
      UPDATE understanding_settings SET auto_memory_enabled=true,
          history_memory='{"enabled":true,"types":["capture"],"from":null,"to":null,"include_undated":false}',
          memory_usage_day=(now() AT TIME ZONE 'Asia/Shanghai')::date,memory_daily_attempt_limit=1,
          memory_record_daily_attempt_limit=1,memory_attempts_today=0
      """);
  doThrow(new ApiException(400,"INVALID_REQUEST","older validator rejected newlines"))
      .doCallRealMethod().when(topicWriter).save(eq("隔离主题"),any(),anyMap(),any());
  service.discoverAutomaticTopics();
  assertTrue(service.runOne());
  assertEquals("failed",db.queryForObject("SELECT status FROM knowledge_answer_turns",String.class));
  assertEquals(0,db.queryForObject("SELECT count(*) FROM memory_items",Integer.class));
  service.discoverAutomaticTopics();
  assertTrue(service.runOne());
  assertEquals("succeeded",db.queryForObject("SELECT status FROM knowledge_answer_turns",String.class));
  assertEquals("隔离主题阶段一。 隔离主题阶段二。",db.queryForObject("SELECT claim FROM memory_items",String.class));
  assertEquals(1,fake.answers);
  assertEquals(1,db.queryForObject("SELECT memory_attempts_today FROM understanding_settings",Integer.class));
 }

 @Test void profileUsesDatedIndependentEvidenceAndArchiveOrdersBeforePagination() throws Exception {
  UUID recent=capture("最近记录：投入新的学习项目。","2026-10-20");
  UUID old=capture("旧记录：开始寻找课题方向。","2026-07-11");
  UUID future=capture("日期异常的原文。","2099-03-04");
  for(var source:List.of(recent,old,future)){
   call(post("/api/v1/memories"),Map.of("claim","在这次记录时，本人表示开始寻找课题。","kind","fact",
       "source_type","capture","source_id",source.toString(),"expected_source_revision",1),201);
  }
  db.update("UPDATE memory_items SET origin='automatic' WHERE source_id=?",old);
  var archive=call(get("/api/v1/memories?limit=1"),null,200);
  assertEquals(recent.toString(),archive.at("/items/0/source_id").asText());
  assertEquals("开始寻找课题。",call(get("/api/v1/memories?limit=1&offset=1"),null,200).at("/items/0/reading_claim").asText());
  assertEquals("future",call(get("/api/v1/memories?limit=1&offset=2"),null,200).at("/items/0/chronology/group").asText());
  assertTrue(call(get("/api/v1/memories/profile"),null,200).path("item").isNull());
  assertFalse(profiles.runOnce());
  db.update("""
      UPDATE understanding_settings SET auto_memory_enabled=true, memory_attempts_today=0,memory_usage_day=NULL,
          history_memory='{"enabled":true,"types":["capture"],"from":null,"to":null,"include_undated":false}'
      """);
  assertTrue(profiles.runOnce());
  var profile=call(get("/api/v1/memories/profile"),null,200).path("item");
  assertEquals("2026-10-20",profile.path("as_of").asText());
  assertEquals(2,profile.path("memory_ids").size());
  assertEquals("学习与实践",profile.at("/domains/0/title").asText());
  assertFalse(profiles.runOnce());
  assertEquals(1,db.queryForObject("SELECT memory_attempts_today FROM understanding_settings",Integer.class));
 }

 @Test void profileCanSynthesizeFromObservedLifeWithoutADiaryAndRespectsHealthScope() throws Exception {
  var date=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).minusDays(1);
  UUID connection=UUID.randomUUID();
  db.update("INSERT INTO health_connections(id,region,state,account_hash) VALUES(?,'cn','disconnected','fixture')",connection);
  db.update("INSERT INTO health_observations(id,connection_id,metric,source_key,identity_basis,source_schema_version,source_payload,normalized,source_hash,observed_date,collected_at) VALUES(?,?,'daily_activity','profile-steps','fixture','v1','{}'::jsonb,?::jsonb,?,?,now())",
      UUID.randomUUID(),connection,commands.encode(Map.of("at",date+"T08:00:00+08:00","source_kind","steps","steps",4321)),"d".repeat(64),date);
  db.update("INSERT INTO manictime_days(activity_date,source_id,source_version,digest,total_seconds) VALUES(?,'fixture','v1',?,3600)",date,"c".repeat(64));
  db.update("INSERT INTO finance_manual_records(id,event_date,title,kind,amount) VALUES(?,?,'private merchant fixture','expense',15.50)",UUID.randomUUID(),date);
  db.update("UPDATE health_knowledge_policy SET enabled=true,allow_sleep=false,allow_heart_rate=false,allow_activity=true");
  db.update("""
      UPDATE understanding_settings SET auto_memory_enabled=true,memory_attempts_today=0,memory_usage_day=NULL,
          history_memory='{"enabled":true,"types":["capture"],"from":null,"to":null,"include_undated":false}'
      """);
  fake.timeoutProfile=true;
  assertTrue(profiles.runOnce());
  assertEquals("failed",db.queryForObject("SELECT status FROM memory_profile_runs",String.class));
  assertTrue(profiles.runOnce());
  assertEquals(2,db.queryForObject("SELECT attempt_count FROM memory_profile_runs",Integer.class));
  assertEquals(2,db.queryForObject("SELECT memory_attempts_today FROM understanding_settings",Integer.class));
  assertFalse(profiles.runOnce());
  assertEquals(0,fake.lastAnswer.path("memories").size());
  String input=fake.lastAnswer.path("life_evidence").toString();
  assertTrue(input.contains("4321"));
  assertTrue(input.contains("3600"));
  assertTrue(input.contains("15.50")||input.contains("15.5"));
  assertFalse(input.contains("private merchant"));
  assertFalse(input.contains("心率"));
  var profile=call(get("/api/v1/memories/profile"),null,200).path("item");
  assertEquals(3,profile.path("life_evidence_ids").size());
  assertEquals(date.toString(),profile.path("as_of").asText());
  assertEquals(3,profile.path("life_evidence").size());
  assertEquals(3,profile.at("/domains/0/life_evidence_ids").size());
 }

 @Test void selectedWeekBrowsesAuthorizedDailyEvidenceEvenWhenPlanOnlyFindsDeveloperLog()throws Exception{
  UUID connection=UUID.randomUUID();db.update("INSERT INTO health_connections(id,region,state,account_hash) VALUES(?,'cn','disconnected','fixture-hash')",connection);
  for(int i=0;i<7;i++){
   var date=java.time.LocalDate.of(2026,10,22).plusDays(i);String day=date.toString();
   db.update("INSERT INTO manictime_days(activity_date,source_id,source_version,digest,total_seconds) VALUES(?,'fixture','v1',?,3600)",date,String.format("%064d",i+1));
   db.update("INSERT INTO manictime_observations(activity_date,report_id,hour_local,common_id,application,seconds) VALUES(?,1,?::timestamp,7,'写作软件',3600)",date,day+" 09:00:00");
   db.update("INSERT INTO health_observations(id,connection_id,metric,source_key,identity_basis,source_schema_version,source_payload,normalized,source_hash,observed_date,collected_at) VALUES(?,?,'daily_activity',?,'fixture','v1','{}'::jsonb,?::jsonb,?,?,now())",UUID.randomUUID(),connection,"steps-"+day,commands.encode(Map.of("at",day+"T08:00:00+08:00","source_kind","steps","steps",4000+i)),String.format("%064d",i+11),date);
  }
  UUID inRange=capture("十月二十四日写了真实记录。","2026-10-24"),developerLog=capture("开发日志：另一日的软件变更。","2026-10-01"),journal=UUID.randomUUID(),source=UUID.randomUUID(),event=UUID.randomUUID();
  var weekCaptures=new HashSet<String>();weekCaptures.add(inRange.toString());for(int i=0;i<7;i++)weekCaptures.add(capture("选期生活记录第"+i+"篇。",java.time.LocalDate.of(2026,10,22).plusDays(i).toString()).toString());
  db.update("INSERT INTO journals(id,journal_date,body) VALUES(?,'2026-10-25','这天的真实日记。')",journal);
  db.update("INSERT INTO source_documents(id,vault_key,relative_path,title,body,content_hash,document_date,source_modified_at) VALUES(?,'fixture','day.md','真实日记来源','原文件内容',?,'2026-10-26',now())",source,"f".repeat(64));
  db.update("INSERT INTO daily_events(id,event_date,category,title,body,status) VALUES(?,'2026-10-27','生活','真实生活事件','事件正文','occurred')",event);
  db.update("UPDATE health_knowledge_policy SET enabled=true,allow_sleep=false,allow_heart_rate=false,allow_activity=true");fake.plan=plan("开发日志","capture","current",0);
  Map<String,Object> context=Map.of("from","2026-10-22","to","2026-10-28","page","day");var turn=ask(create(),"总结我选的这七天",null,context);
  assertTrue(service.runOne());var done=getTurn(turn).path("turn");assertEquals("succeeded",done.path("status").asText(),done.toPrettyString());assertEquals("2026-10-22",fake.lastPlan.at("/page_context/from").asText());assertEquals("day",fake.lastPlan.at("/page_context/page").asText());
  assertEquals("2026-10-22",json.readTree(db.queryForObject("SELECT parent_context::text FROM knowledge_answer_turns WHERE id=?",String.class,UUID.fromString(turn.at("/turn/id").asText()))).at("/page_context/from").asText());
  int health=0,manic=0,personal=0;var scopedTypes=new HashSet<String>();var includedCaptures=new HashSet<String>();for(var item:done.at("/evidence/items")){String type=item.at("/reference/type").asText();if(type.equals("health_day"))health++;if(type.equals("manictime"))manic++;if(type.equals("capture")&&item.at("/reference/id").asText().equals(inRange.toString()))personal++;if(item.path("selected_date_scope").asBoolean()){scopedTypes.add(type);if(type.equals("capture"))includedCaptures.add(item.at("/reference/id").asText());String date=item.path("date").asText();assertTrue(date.compareTo("2026-10-22")>=0&&date.compareTo("2026-10-28")<=0,date);}}
  assertEquals(7,health,done.at("/evidence/coverage/date_scope").toPrettyString());assertEquals(7,manic);assertEquals(1,personal);assertEquals(weekCaptures,includedCaptures,done.at("/evidence/coverage").toPrettyString());assertTrue(scopedTypes.containsAll(Set.of("capture","journal","source","daily_event","manictime","health_day")),scopedTypes.toString());assertTrue(done.at("/evidence/items").toString().contains(developerLog.toString()));assertTrue(done.at("/evidence/context_text").asText().length()<=15000);assertEquals(1,fake.answers);
  db.update("UPDATE health_knowledge_policy SET enabled=false");var closed=ask(create(),"总结我选的这七天",null,context);assertTrue(service.runOne());var blocked=getTurn(closed).path("turn");assertEquals("succeeded",blocked.path("status").asText(),blocked.toPrettyString());for(var item:blocked.at("/evidence/items"))assertNotEquals("health_day",item.at("/reference/type").asText());assertTrue(blocked.at("/evidence/coverage/date_scope/sources").toString().contains("not_authorized"));assertFalse(blocked.at("/evidence/context_text").asText().contains("4000"));
  var empty=ask(create(),"总结接下来的两天",null,Map.of("from","2026-10-30","to","2026-10-31","page","day"));assertTrue(service.runOne());var emptySources=getTurn(empty).at("/turn/evidence/coverage/date_scope/sources");assertEquals(6,emptySources.size());for(var sourceCoverage:emptySources){String type=sourceCoverage.path("type").asText();assertEquals(type.equals("health_day")?"not_authorized":"no_records",sourceCoverage.path("state").asText(),sourceCoverage.toPrettyString());if(!type.equals("health_day"))assertEquals(0,sourceCoverage.path("total").asInt());}
 }
 @Test void pageContextRejectsInvalidOrExcessiveRangesWithoutChangingLegacyRequest()throws Exception{
  var conversation=create();for(var scope:List.of(Map.of("from","2026-10-29","to","2026-10-22","page","life"),Map.of("from","2020-01-01","to","2026-10-28","page","life"),Map.of("from","2026-10-22","to","2026-10-28","page",""))){var body=Map.of("question","选期总结","expected_conversation_revision",conversation.path("revision").asLong(),"page_context",scope);call(post("/api/v1/knowledge/conversations/"+conversation.path("id").asText()+"/turns"),body,400);}
  var legacy=ask(conversation,"普通历史问题",null);assertTrue(legacy.at("/turn/id").isTextual());assertTrue(json.readTree(db.queryForObject("SELECT parent_context::text FROM knowledge_answer_turns WHERE id=?",String.class,UUID.fromString(legacy.at("/turn/id").asText()))).isEmpty());
 }
 @Test void applicationForegroundEvidenceCanBePlannedAndTraversedWithoutNewFacts()throws Exception{
  db.update("INSERT INTO manictime_days(activity_date,source_id,source_version,digest,total_seconds) VALUES('2026-10-28','fixture','v1',?,5400)","a".repeat(64));
  db.update("INSERT INTO manictime_observations(activity_date,report_id,hour_local,common_id,application,seconds) VALUES('2026-10-28',1,'2026-10-28 09:00',7,'写作软件',3000),('2026-10-28',2,'2026-10-28 10:00',8,'浏览器',2400)");
  UUID source=capture("我写作时引用了软件前台观测。","2026-10-28");
  db.update("INSERT INTO editor_record_links(record_type,record_id,reference_id,target_type,target_id) VALUES('capture',?,?,'manictime_app','2026-10-28:7')",source,UUID.randomUUID());
  int priorActivities=db.queryForObject("SELECT count(*) FROM manual_activities",Integer.class);fake.plan=plan("写作软件","manictime_app","current",1);
  var result=ask(create(),"写作软件当天有多少前台观测？",null);assertTrue(service.runOne());var done=getTurn(result).path("turn");assertEquals("succeeded",done.path("status").asText(),done.toPrettyString());
  assertTrue(fake.lastPlan.path("supported_types").toString().contains("manictime_app"));assertEquals(1,fake.answers);
  boolean app=false,capture=false,linked=false;for(var item:done.at("/evidence/items")){String type=item.at("/reference/type").asText();if(type.equals("manictime_app")){app=true;assertEquals("2026-10-28:7",item.at("/reference/id").asText());assertEquals("observation_summary",item.path("scope").asText());assertTrue(item.path("text").asText().contains("3000"));assertTrue(item.path("text").asText().contains("5400"));assertTrue(item.path("text").asText().contains("不是注意力"));}if(type.equals("capture")&&item.at("/reference/id").asText().equals(source.toString()))capture=true;}
  for(var path:done.at("/evidence/paths"))if(path.toString().contains("inline_reference")&&path.toString().contains("2026-10-28:7")&&path.toString().contains(source.toString()))linked=true;
  assertTrue(app);assertTrue(capture);assertTrue(linked,done.at("/evidence/coverage").toPrettyString());assertEquals(priorActivities,db.queryForObject("SELECT count(*) FROM manual_activities",Integer.class));
 }
 @Test void plannedQueriesUseRealCanonicalTypesDatesAndTwoHopPathsWithPinnedQuotes()throws Exception{
  UUID source=capture("我开始了隔离毕设原型。","2020-01-03"),project=UUID.randomUUID(),event=UUID.randomUUID();db.update("INSERT INTO projects(id,title,status) VALUES(?,'隔离毕设工程','active')",project);db.update("INSERT INTO daily_events(id,event_date,category,title,body,status,source_capture_id,source_capture_revision,project_id) VALUES(?,'2020-01-03','学习','原型开始','隔离原型形成','occurred',?,1,?)",event,source,project);
  var plan=plan("隔离毕设","capture","current",2);((com.fasterxml.jackson.databind.node.ObjectNode)plan.at("/queries/0")).put("from","2020-01-01").put("to","2020-01-10");fake.plan=plan;
  var conversation=create();String submitKey=UUID.randomUUID().toString();var payload=new LinkedHashMap<String,Object>();payload.put("question","我的毕设是从哪条记录开始，又属于哪个项目？");payload.put("parent_turn_id",null);payload.put("expected_conversation_revision",conversation.path("revision").asLong());String url="/api/v1/knowledge/conversations/"+conversation.path("id").asText()+"/turns";var result=call(post(url),payload,202,submitKey);assertEquals(result.path("turn").path("id"),call(post(url),payload,202,submitKey).path("turn").path("id"));assertEquals(1,db.queryForObject("SELECT count(*) FROM knowledge_answer_turns",Integer.class));assertTrue(service.runOne());var done=getTurn(result).path("turn");assertEquals("succeeded",done.path("status").asText(),done.toPrettyString());assertEquals(1,fake.plans);assertEquals(1,fake.answers);boolean two=false,foundProject=false;for(var path:done.at("/evidence/paths"))if(path.path("edges").size()==2)two=true;for(var item:done.at("/evidence/items"))if(item.at("/reference/id").asText().equals(project.toString()))foundProject=true;assertTrue(two,done.toPrettyString());assertTrue(foundProject);assertEquals(source.toString(),done.at("/answer/citations/0/reference/id").asText());for(int i=0;i<2;i++)getTurn(result);assertEquals(1,fake.plans);assertEquals(1,fake.answers);assertFalse(done.path("evidence_current").isEmpty());
 }
 @Test void followupAndSameKeyRecoveryContinueOnlyFailedAnswerWithoutTreatingAiTextAsEvidence()throws Exception{
  capture("隔离毕设经历原话。","2020-01-03");fake.plan=plan("隔离毕设","capture","current",0);var first=ask(create(),"毕设经历是什么？",null);service.runOne();var parent=getTurn(first);fake.failAnswer=true;var second=ask(parent.path("conversation"),"后来呢？",UUID.fromString(parent.at("/turn/id").asText()));service.runOne();var failed=getTurn(second);assertEquals("failed",failed.at("/turn/status").asText());assertEquals("CODEX_RATE_LIMITED",failed.at("/turn/error_code").asText());assertEquals(2,fake.plans);assertTrue(fake.lastPlan.at("/parent/not_original_evidence").asBoolean());assertEquals(parent.at("/turn/id").asText(),fake.lastPlan.at("/parent/turn_id").asText());for(var item:failed.at("/turn/evidence/items"))assertNotEquals("根据固定证据作答。",item.path("text").asText());
  String url="/api/v1/knowledge/conversations/"+second.at("/conversation/id").asText()+"/turns/"+second.at("/turn/id").asText()+"/retry",key=UUID.randomUUID().toString();fake.failAnswer=false;call(post(url),Map.of(),202,key);call(post(url),Map.of(),202,key);assertTrue(service.runOne());assertEquals(2,fake.plans);assertEquals(3,fake.answers);assertEquals("succeeded",getTurn(second).at("/turn/status").asText());assertFalse(service.runOne());
 }
 @Test void historicalIntentReadsRetainedVersionAndReportsUnavailableHistoricalRelations()throws Exception{
  UUID source=capture("隔离毕设新版说明。","2020-01-03");db.update("UPDATE captures SET revision=2 WHERE id=?",source);var old=new LinkedHashMap<String,Object>();old.put("id",source.toString());old.put("revision",1);old.put("content","隔离毕设旧版原话。");old.put("original_content","隔离毕设旧版原话。");old.put("occurred_on","2020-01-03");old.put("date_basis","user_supplied");db.update("INSERT INTO revisions(object_type,object_id,revision,snapshot) VALUES('capture',?,1,?)",source,commands.encode(old));fake.plan=plan("隔离毕设","capture","historical",1);fake.preferVersion="1";var result=ask(create(),"以前的毕设原话是什么？",null);service.runOne();var done=getTurn(result).path("turn");assertEquals("succeeded",done.path("status").asText(),done.toPrettyString());assertEquals("1",done.at("/answer/citations/0/reference/version").asText());assertTrue(done.at("/answer/citations/0/quote").asText().contains("旧版"));assertTrue(done.at("/evidence/coverage/omissions").toString().contains("historical_relations_unavailable"));call(post("/api/v1/knowledge/read"),Map.of("type","capture","id",source.toString(),"version","999"),409);assertEquals("2",call(post("/api/v1/knowledge/versions"),Map.of("type","capture","id",source.toString()),200).at("/current_reference/version").asText());
 }
 @Test void laterPreciseHistoricalQueryRetainsTailAndVersionInAnswer()throws Exception{
  String lead="无关旅行见闻。".repeat(180),tail="后来我独立完成实验流程。";UUID source=capture(lead+tail,"2020-01-03");db.update("UPDATE captures SET revision=2 WHERE id=?",source);var old=new LinkedHashMap<String,Object>();old.put("id",source.toString());old.put("revision",1);old.put("content","以前我还在学习实验流程。");old.put("original_content","以前我还在学习实验流程。");old.put("occurred_on","2020-01-03");old.put("date_basis","user_supplied");db.update("INSERT INTO revisions(object_type,object_id,revision,snapshot) VALUES('capture',?,1,?)",source,commands.encode(old));
  var first=plan("实验流程","capture","current",0).at("/queries/0").deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)first).put("match","hybrid");var second=plan("独立完成","capture","historical",0).at("/queries/0").deepCopy();fake.plan=json.valueToTree(Map.of("queries",List.of(first,second),"relation_hops",0,"reason","比较实验流程变化"));
  doAnswer(invocation->{KnowledgeAccess.Query query=invocation.getArgument(0);int start="hybrid".equals(query.match())?0:lead.length();return Map.of("items",List.of(Map.of("reference",Map.of("type","capture","id",source.toString(),"version","2"),"match",Map.of("scope","text_span","start",start,"end",start+tail.length()))));}).when(knowledge).query(any(KnowledgeAccess.Query.class));
  var result=ask(create(),"我的实验流程能力如何变化？",null);assertTrue(service.runOne());var done=getTurn(result).path("turn");assertEquals("succeeded",done.path("status").asText(),done.toPrettyString());assertTrue(done.at("/answer/citations/0/quote").asText().contains(tail));assertEquals(lead.length(),done.at("/answer/citations/0/actual_span/start").asInt());assertTrue(done.at("/evidence/items").toString().contains("以前我还在学习实验流程"));assertTrue(fake.lastAnswer.at("/evidence/items").toString().contains(tail));
 }
 @Test void memoryOnlyPlanIncludesBoundedOriginalSupportAtRecordedOffset()throws Exception{
  String lead="无关的日常记录。".repeat(180),quote="我独立完成了实验流程。",body=lead+quote;UUID source=capture(body,"2020-01-03"),memory=UUID.randomUUID();String hash=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8)));db.update("INSERT INTO memory_items(id,claim,kind,source_type,source_id,source_revision,evidence_quote,source_hash) VALUES(?,?,'fact','capture',?,1,?,?)",memory,"独立完成实验流程",source,quote,hash);
  UUID job=UUID.randomUUID();db.update("UPDATE memory_items SET origin='understanding_confirmed' WHERE id=?",memory);db.update("INSERT INTO understanding_jobs(id,source_type,source_id,source_revision,source_hash,source_text,model,status,message) VALUES(?,'capture',?,1,?,?,'fake','succeeded','fixture')",job,source,hash,body);db.update("INSERT INTO memory_understanding_candidates(id,job_id,source_type,source_id,source_revision,source_hash,quote,quote_start,quote_end,claim,kind,reason,status,accepted_memory_id,accepted_memory_revision,dedupe_key) VALUES(?,?,'capture',?,1,?,?,?,?,?,'fact','fixture','accepted',?,1,?)",UUID.randomUUID(),job,source,hash,quote,lead.length(),body.length(),"独立完成实验流程",memory,UUID.randomUUID().toString());
  fake.plan=plan("实验流程","memory","current",0);var result=ask(create(),"我完成实验流程的依据是什么？",null);assertTrue(service.runOne());var done=getTurn(result).path("turn");assertEquals("succeeded",done.path("status").asText(),done.toPrettyString());JsonNode sourceItem=null;for(var item:done.at("/evidence/items"))if(source.toString().equals(item.at("/reference/id").asText()))sourceItem=item;assertNotNull(sourceItem,done.toPrettyString());assertEquals(quote,sourceItem.path("text").asText());assertEquals(lead.length(),sourceItem.at("/actual_span/start").asInt());assertEquals(1,done.at("/evidence/coverage/memory_support/calls").asInt());assertTrue(fake.lastAnswer.at("/evidence/items").toString().contains(quote));assertTrue(done.at("/evidence/paths").toString().contains("confirmed_memory_evidence"));var limited=historyEvidence.freeze(fake.plan,"实验流程依据",Map.of("padding","x".repeat(15000)));assertTrue(json.valueToTree(limited.get("items")).toString().contains(memory.toString()));assertTrue(json.valueToTree(limited.get("coverage")).toString().contains("memory_support_path_budget"),limited.toString());var withHops=historyEvidence.freeze(plan("实验流程","memory","current",1),"实验流程依据",Map.of());var paths=(List<?>)withHops.get("paths");var ids=new HashSet<String>();for(Object raw:paths){var path=(Map<?,?>)raw;for(Object e:(List<?>)path.get("edges")){var edge=(Map<?,?>)e;if("confirmed_memory_evidence".equals(edge.get("relationship")))assertTrue(ids.add(edge.get("id").toString()));}}assertFalse(ids.isEmpty());doThrow(new IllegalStateException("fixture unavailable")).when(knowledge).relations(any(KnowledgeAccess.Relations.class));var unavailable=historyEvidence.freeze(fake.plan,"实验流程依据",Map.of());assertTrue(json.valueToTree(unavailable.get("items")).toString().contains(memory.toString()));assertTrue(json.valueToTree(unavailable.get("coverage")).toString().contains("memory_support_relations_unavailable"));
 }
 @Test void sharedFileDoesNotExpandIntoUnrelatedSiblingRecords()throws Exception{
  UUID source=capture("隔离团队的负责人保持不变。","2020-01-03"),file=UUID.randomUUID();var sourceRef=Map.of("type","capture","id",source.toString(),"version","1");var fileRef=Map.of("type","source_file","id",file.toString(),"version","1");int[] fileCalls={0};doAnswer(invocation->{KnowledgeAccess.Relations query=invocation.getArgument(0);if(query.anchor().type().equals("source_file")){fileCalls[0]++;return Map.of("state","current","items",List.of());}if(query.anchor().id().equals(source.toString()))return Map.of("state","current","items",List.of(Map.of("id","shared-file","relationship","registered_source_file","direction","out","source",Map.of("reference",sourceRef),"target",Map.of("reference",fileRef))));return invocation.callRealMethod();}).when(knowledge).relations(any(KnowledgeAccess.Relations.class));doAnswer(invocation->{KnowledgeAccess.Query q=invocation.getArgument(0);if("共享文件".equals(q.q()))return Map.of("items",List.of(Map.of("reference",fileRef)));return invocation.callRealMethod();}).when(knowledge).query(any(KnowledgeAccess.Query.class));var multi=(com.fasterxml.jackson.databind.node.ObjectNode)plan("隔离团队","capture","current",2);var mixed=(com.fasterxml.jackson.databind.node.ObjectNode)plan("共享文件","source_file","current",2).at("/queries/0").deepCopy();mixed.set("types",json.valueToTree(List.of("source","source_file","capture","journal")));((com.fasterxml.jackson.databind.node.ArrayNode)multi.path("queries")).add(mixed);fake.plan=multi;var result=ask(create(),"团队负责人是否变化？",null);assertTrue(service.runOne());var done=getTurn(result).path("turn");assertEquals("succeeded",done.path("status").asText());assertEquals(0,fileCalls[0]);assertEquals(source.toString(),done.at("/answer/citations/0/reference/id").asText());assertTrue(done.at("/evidence/coverage/omissions").toString().contains("shared_source_file_bridge_skipped"));historyEvidence.freeze(plan("共享文件","source_file","current",2),"定位文件",Map.of());assertTrue(fileCalls[0]>0);
 }
 @Test void lexicalFallbackKeepsWholePhrasesAndBoundsOtherLanguages(){
  for(String query:List.of("English project ownership","实验记录 团队进展","research-notes.pdf")){var terms=HistoryAnswerEvidence.fallbackTerms(query);assertEquals(query,terms.get(0));assertTrue(terms.size()<=3);assertEquals(new HashSet<>(terms).size(),terms.size());}
 }
 @Test void hybridFailureUsesExactAndLaterSpecificTermsWithinBound()throws Exception{
  UUID source=capture("实验记录中展示新的负责人职责。","2020-01-03");var terms=new ArrayList<String>();doAnswer(invocation->{KnowledgeAccess.Query q=invocation.getArgument(0);if("hybrid".equals(q.match()))throw new IllegalStateException("offline semantic fixture");terms.add(q.q());assertEquals(java.time.LocalDate.parse("2020-01-01"),q.from());assertEquals(java.time.LocalDate.parse("2020-01-31"),q.to());return invocation.callRealMethod();}).when(knowledge).query(any(KnowledgeAccess.Query.class));var plan=(com.fasterxml.jackson.databind.node.ObjectNode)plan("ProjectName 实验记录负责人职责","capture","current",0);((com.fasterxml.jackson.databind.node.ObjectNode)plan.at("/queries/0")).put("match","hybrid").put("from","2020-01-01").put("to","2020-01-31");fake.plan=plan;var result=ask(create(),"负责人职责是什么？",null);assertTrue(service.runOne());var done=getTurn(result).path("turn");assertEquals("succeeded",done.path("status").asText());assertEquals(source.toString(),done.at("/answer/citations/0/reference/id").asText());assertTrue(terms.size()<=3);assertEquals("ProjectName 实验记录负责人职责",terms.get(0));assertTrue(terms.contains("责人职责"),terms.toString());
 }
 @Test void noEvidenceCannotInventCitationAndRetryPreservesQuestionAndSuccessfulPlan()throws Exception{
  fake.invalidCitation=true;var result=ask(create(),"没有资料时能确定吗？",null);service.runOne();var failed=getTurn(result).path("turn");assertEquals("failed",failed.path("status").asText());assertEquals("CODEX_INVALID_OUTPUT",failed.path("error_code").asText());assertTrue(failed.at("/evidence/items").isEmpty());assertFalse(failed.path("plan").isNull());fake.invalidCitation=false;call(post("/api/v1/knowledge/conversations/"+result.at("/conversation/id").asText()+"/turns/"+result.at("/turn/id").asText()+"/retry"),Map.of(),202);service.runOne();assertEquals(1,fake.plans);var done=getTurn(result).path("turn");assertEquals("succeeded",done.path("status").asText());assertTrue(done.at("/answer/citations").isEmpty());assertEquals("没有资料时能确定吗？",done.path("question").asText());assertEquals(0,db.queryForObject("SELECT count(*) FROM memory_items",Integer.class));
 }
 @Test void expiredLeaseIsObservedWithoutGetMutationAndOnlyExplicitGrantRestarts()throws Exception{
  var result=ask(create(),"隔离lease问题？",null);UUID id=UUID.fromString(result.at("/turn/id").asText());db.update("UPDATE knowledge_answer_turns SET status='running',lease_token=?,lease_until=now()-interval '1 second',plan_attempts=1,grant_remaining=1,grant_used=1 WHERE id=?",UUID.randomUUID(),id);var observed=getTurn(result).path("turn");assertEquals("interrupted",observed.path("status").asText());assertEquals("running",observed.path("stored_status").asText());assertEquals("running",db.queryForObject("SELECT status FROM knowledge_answer_turns WHERE id=?",String.class,id));assertEquals(0,fake.plans);call(post("/api/v1/knowledge/conversations/"+result.at("/conversation/id").asText()+"/turns/"+id+"/retry"),Map.of(),202);service.runOne();assertEquals(1,fake.plans);assertEquals("succeeded",getTurn(result).at("/turn/status").asText());
 }
 @Test void completeLongOriginalStaysStoredWhileActualAnswerPacketRespectsBudget()throws Exception{
  String original="隔离长文素材。"+"synthetic scenery ".repeat(4000);UUID id=capture(original,"2020-01-03");fake.plan=plan("隔离长文","capture","current",0);var result=ask(create(),"隔离长文说明了什么？",null);service.runOne();var done=getTurn(result).path("turn");assertEquals("succeeded",done.path("status").asText(),done.toPrettyString());assertTrue(done.at("/evidence/context_text").asText().length()<=15000);assertTrue(done.at("/evidence/coverage/partial").asBoolean());assertEquals(original,db.queryForObject("SELECT content FROM captures WHERE id=?",String.class,id));assertTrue(done.at("/evidence/coverage/omissions").toString().contains("partial"));
 }
}
