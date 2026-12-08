package cn.djlife.understanding;

import cn.djlife.platform.ApiException;
import cn.djlife.knowledge.*;
import org.springframework.boot.test.mock.mockito.SpyBean;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BiFunction;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** Fake transport only. Every destructive setup is guarded by both database and isolated port. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path=","lifeos.understanding.worker-enabled=false","lifeos.knowledge.semantic-worker-enabled=false"})
@AutoConfigureMockMvc @Import({AutomaticMemoryIntegrationTest.Configuration.class,cn.djlife.ai.TestAiCatalog.class})
class AutomaticMemoryIntegrationTest {
    static class Fake implements UnderstandingProvider {
        ObjectMapper json=new ObjectMapper();int calls;String failure;JsonNode seen;boolean expectAutomatic=true;BiFunction<String,JsonNode,JsonNode> answer;
        public String model(){return "fake-automatic-memory";}
        public JsonNode understand(String text,String context)throws Exception{assertFalse(TransactionSynchronizationManager.isActualTransactionActive());calls++;seen=json.readTree(context);assertEquals(expectAutomatic,seen.at("/automatic_memory/enabled").asBoolean());assertTrue(context.length()<=32000);if(failure!=null)throw new ApiException(503,failure,"isolated failure");return answer==null?json.valueToTree(Map.of("candidates",List.of(),"memory_candidates",List.of(),"association_candidates",List.of())):answer.apply(text,seen);}
    }
    @TestConfiguration static class Configuration {@Bean @Primary Fake automaticFake(){return new Fake();}}
    @Autowired MockMvc mvc;@Autowired JdbcTemplate db;@Autowired ObjectMapper json;@Autowired Fake fake;@Autowired RecordUnderstandingWorker worker;@Autowired RecordUnderstandingService service;@Autowired cn.djlife.health.HealthService health;@Autowired cn.djlife.knowledge.answers.HistoryAnswerEvidence historyEvidence;@Autowired cn.djlife.memory.MemoryContextService memoryContextService;@SpyBean SharedKnowledgeAccess knowledge;
    @BeforeEach void reset(){assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));assertEquals(54339,db.queryForObject("SELECT inet_server_port()",Integer.class));db.execute("TRUNCATE memory_items,memory_understanding_candidates,understanding_record_links,understanding_candidates,understanding_jobs,captures,journals,daily_events,finance_manual_records,projects,manictime_observations,manictime_days,health_observations,health_connections,changes,revisions,operations CASCADE");db.update("UPDATE health_knowledge_policy SET enabled=false");db.update("UPDATE change_clock SET value=0 WHERE id=1");db.update("UPDATE understanding_settings SET history_memory=jsonb_set(history_memory,'{enabled}','false'),history_scan_cursor=NULL,history_scan_complete=false");db.update("UPDATE understanding_settings SET auto_enabled=false,auto_memory_enabled=false,memory_daily_attempt_limit=8,memory_record_daily_attempt_limit=8,memory_retry_cooldown_seconds=60,memory_attempts_today=0,memory_usage_day=NULL");db.update("UPDATE knowledge_semantic_settings SET enabled=false");db.update("UPDATE ai_runtime_settings SET model=NULL,effort=NULL,paused=false");org.mockito.Mockito.reset(knowledge);fake.calls=0;fake.failure=null;fake.expectAutomatic=true;fake.answer=null;}
    @AfterEach void closePolicy(){db.update("UPDATE understanding_settings SET auto_enabled=false,auto_memory_enabled=false");db.update("UPDATE health_knowledge_policy SET enabled=false");}
    String key(){return UUID.randomUUID().toString();}
    JsonNode call(MockHttpServletRequestBuilder request,Object body,int status)throws Exception{request.contentType(MediaType.APPLICATION_JSON);if(body!=null)request.content(json.writeValueAsString(body)).header("Idempotency-Key",key());var response=mvc.perform(request).andReturn().getResponse();String text=response.getContentAsString(StandardCharsets.UTF_8);assertEquals(status,response.getStatus(),text);return json.readTree(text);}
    JsonNode capture(String text)throws Exception{return call(post("/api/v1/captures"),Map.of("content",text,"occurred_on","2026-10-24","date_basis","user_supplied"),201).path("item");}
    JsonNode captureOn(String text,String date)throws Exception{var body=new LinkedHashMap<String,Object>();body.put("content",text);if(date!=null){body.put("occurred_on",date);body.put("date_basis","user_supplied");}return call(post("/api/v1/captures"),body,201).path("item");}
    JsonNode state(JsonNode source)throws Exception{return call(get("/api/v1/record-understanding/capture/"+source.path("id").asText()),null,200);}
    void enabled(int daily,int perRecord)throws Exception{call(put("/api/v1/record-understanding/settings"),Map.of("auto_memory_enabled",true,"memory_daily_attempt_limit",daily,"memory_record_daily_attempt_limit",perRecord,"memory_retry_cooldown_seconds",60),200);assertTrue(db.queryForObject("SELECT enabled FROM knowledge_semantic_settings",Boolean.class));db.update("UPDATE knowledge_semantic_settings SET enabled=false");}
    JsonNode output(String quote,String claim,String basis,String action,String significance,JsonNode context){
        var automation=new LinkedHashMap<String,Object>();automation.put("action",action);automation.put("reliability","high");automation.put("significance",significance);var targets=context.at("/automatic_memory/memories");automation.put("target",action.equals("create")?null:Map.of("type","memory","id",targets.get(0).path("id").asText(),"version",targets.get(0).path("version").asText()));
        var evidence=new ArrayList<Map<String,Object>>();evidence.add(Map.of("evidence_id","current","quote",quote));if(basis.equals("inferred")||action.equals("reinforce")){boolean found=false;for(var packet:context.at("/automatic_memory/evidence"))if(!packet.path("evidence_id").asText().equals("current")&&packet.path("text").asText().contains("偏好回合制策略游戏")){evidence.add(Map.of("evidence_id",packet.path("evidence_id").asText(),"quote",packet.path("text").asText()));found=true;break;}if(basis.equals("inferred"))assertTrue(found,"real history text must have been supplied, not only a profile");}
        automation.put("evidence",evidence);automation.put("reason","isolated bounded evidence");var item=new LinkedHashMap<String,Object>();item.put("quote",quote);item.put("claim",claim);item.put("basis",basis);item.put("kind","preference");item.put("reason","isolated supported preference");item.put("change_proposal",null);item.put("automation",automation);return json.valueToTree(Map.of("candidates",List.of(),"association_candidates",List.of(),"memory_candidates",List.of(item)));
    }
    JsonNode temporalOutput(String quote,String claim,String action,String significance,JsonNode context){var result=(com.fasterxml.jackson.databind.node.ObjectNode)output(quote,claim,"explicit",action,significance,context);((com.fasterxml.jackson.databind.node.ObjectNode)result.at("/memory_candidates/0")).put("temporal_scope","current_self_report");return result;}
    JsonNode synthesisOutput(String quote,String claim,String action,JsonNode context,String historyMarker){
        var evidence=new ArrayList<Map<String,Object>>();evidence.add(Map.of("evidence_id","current","quote",quote));for(var packet:context.at("/automatic_memory/evidence"))if(packet.path("evidence_id").asText().startsWith("history:")&&packet.path("text").asText().contains(historyMarker)){evidence.add(Map.of("evidence_id",packet.path("evidence_id").asText(),"quote",packet.path("text").asText()));break;}
        var automation=new LinkedHashMap<String,Object>();automation.put("action",action);automation.put("reliability","high");automation.put("significance","ordinary");automation.put("reason","隔离多日原文阶段综合");automation.put("target",action.equals("create")?null:Map.of("type","memory","id",context.at("/automatic_memory/memories/0/id").asText(),"version",context.at("/automatic_memory/memories/0/version").asText()));automation.put("evidence",evidence);
        return json.valueToTree(Map.of("candidates",List.of(),"association_candidates",List.of(),"memory_candidates",List.of(Map.of("quote",quote,"claim",claim,"kind","fact","basis","inferred","reason","隔离多日原文支持","temporal_scope","current_synthesis","automation",automation))));
    }
    void historyCapture(String text,String date){UUID id=UUID.randomUUID();db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,?,?,?::date,'user_supplied')",id,text,text,date);}
    UUID project(String title){UUID id=UUID.randomUUID();db.update("INSERT INTO projects(id,title,status) VALUES(?,?,'active')",id,title);return id;}
    JsonNode workOutput(String quote,JsonNode context,String reliability,String basis){
        JsonNode target=context.at("/association_options/items/0");assertEquals("project",target.path("type").asText(),context.toPrettyString());
        var link=new LinkedHashMap<String,Object>();link.put("quote",quote);link.put("reason","原文明确提及该已登记项目");link.put("target_type","project");link.put("target_id",target.path("id").asText());link.put("target_version",target.path("version").asText());link.put("fact_slot",null);link.put("automation",Map.of("reliability",reliability,"basis",basis));
        return json.valueToTree(Map.of("candidates",List.of(),"memory_candidates",List.of(),"association_candidates",List.of(link)));
    }
    @Test void automaticMemoryReceivesObservationBackgroundWithoutEvidencePromotion()throws Exception{
        UUID connection=UUID.randomUUID();db.update("INSERT INTO health_connections(id,region,state) VALUES(?,'cn','disconnected')",connection);
        db.update("UPDATE health_knowledge_policy SET enabled=true,allow_sleep=false,allow_heart_rate=false,allow_activity=true");
        health.record(connection,Map.of("metric","daily_activity","source_key","isolated-health","source_payload",Map.of("fixture",true),"normalized",Map.of("at","2026-10-28T08:00:00+08:00","source_kind","steps","steps",4123)));
        db.update("INSERT INTO manictime_days(activity_date,source_id,source_version,digest,total_seconds) VALUES('2026-10-28','fixture','v1',?,3600)","1".repeat(64));
        db.update("INSERT INTO manictime_observations(activity_date,report_id,hour_local,common_id,application,seconds) VALUES('2026-10-28',1,'2026-10-28 09:00:00',7,'隔离写作软件',3600)");
        enabled(8,8);var source=captureOn("我今天整理了自己的安排。","2026-10-28");assertTrue(worker.runOne());
        var observed=fake.seen.path("observation_context");assertEquals("2026-10-28",observed.path("source_date").asText());assertEquals("used",state(source).at("/job/observation_context/state").asText());assertTrue(observed.path("items").toString().contains("health_day"));assertTrue(observed.path("items").toString().contains("manictime"));assertFalse(fake.seen.at("/automatic_memory/evidence").toString().contains("health_day"));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM memory_items",Integer.class));
    }
    @Test void directHighProjectContextAutoAcceptsAndAppearsBesideOriginalDayRecord()throws Exception{
        UUID project=project("毕业设计项目");enabled(8,8);String quote="我在毕业设计项目继续开发。";
        fake.answer=(text,context)->workOutput(quote,context,"high","explicit_context");var source=capture(quote);assertTrue(worker.runOne());
        var candidate=state(source).at("/association_candidates/0");assertEquals("accepted",candidate.path("status").asText());assertEquals("automatic",candidate.path("acceptance_origin").asText());assertEquals("model",candidate.path("binding_origin").asText());
        var day=call(get("/api/v1/context/day").param("date","2026-10-24"),null,200);JsonNode sourceDay=null;for(var item:day.path("evidence"))if(item.path("source_type").asText().equals("capture")&&item.path("id").asText().equals(source.path("id").asText()))sourceDay=item;assertNotNull(sourceDay);
        assertEquals(1,sourceDay.at("/work_associations/total").asInt());assertEquals(project.toString(),sourceDay.at("/work_associations/items/0/target/id").asText());assertTrue(sourceDay.at("/work_associations/items/0/target/version_current").asBoolean());assertEquals(quote,sourceDay.path("text").asText());
        var relation=call(post("/api/v1/knowledge/relations"),Map.of("anchor",Map.of("type","capture","id",source.path("id").asText(),"version","1"),"direction","out","types",List.of("project"),"limit",20),200);
        assertEquals("automatic_association",relation.at("/items/0/relationship").asText());assertEquals("system_derived",relation.at("/items/0/evidence_class").asText());
        assertEquals(0,db.queryForObject("SELECT count(*) FROM daily_events",Integer.class));assertEquals(0,db.queryForObject("SELECT count(*) FROM tasks",Integer.class));
    }
    @Test void projectRecallToleratesCaseAndWhitespaceInDirectName()throws Exception{
        UUID id=project("Ren RE论文");
        var matches=(List<?>)knowledge.relatedWork("今天继续做renre论文的修改。").get("items");
        assertTrue(matches.stream().anyMatch(value -> value instanceof Map<?,?> item && id.toString().equals(item.get("id").toString()) && ((Number)item.get("score")).intValue()>=1000));
        UUID shortName=project("Go");
        var incidental=(List<?>)knowledge.relatedWork("今天搜索Google资料。").get("items");
        assertTrue(incidental.stream().noneMatch(value -> value instanceof Map<?,?> item && shortName.toString().equals(item.get("id").toString()) && ((Number)item.get("score")).intValue()>=1000));
    }
    @Test void projectSourcesSortBySourceDateWhenOlderRecordsAreAddedLater()throws Exception{
        UUID id=project("毕业设计项目");enabled(8,8);
        String newer="今天继续毕业设计项目。";fake.answer=(text,context)->workOutput(newer,context,"high","explicit_context");captureOn(newer,"2026-10-24");assertTrue(worker.runOne());
        String older="以前推进毕业设计项目。";fake.answer=(text,context)->workOutput(older,context,"high","explicit_context");captureOn(older,"2026-10-01");assertTrue(worker.runOne());
        var result=call(get("/api/v1/projects/"+id),null,200).path("source_associations");
        assertEquals(2,result.size());assertEquals(newer,result.get(0).path("quote").asText());assertEquals(older,result.get(1).path("quote").asText());
    }
    @Test void uncertainAssociationStaysPendingAndNeverChangesWorkState()throws Exception{
        project("毕业设计项目");enabled(8,8);String quote="可能和毕业设计项目有关。";fake.answer=(text,context)->workOutput(quote,context,"medium","inferred");var source=capture(quote);assertTrue(worker.runOne());
        var candidate=state(source).at("/association_candidates/0");assertEquals("pending",candidate.path("status").asText());assertEquals("review",candidate.at("/automation/decision").asText());assertFalse(worker.runOne());assertEquals(1,fake.calls);
        assertEquals(0,db.queryForObject("SELECT count(*) FROM understanding_associations WHERE status='accepted'",Integer.class));
    }
    @Test void cachedSuccessCanApplyAssociationWithoutAnotherModelCallAndHonorsTargetVersion()throws Exception{
        UUID target=project("毕业设计项目");enabled(8,8);String quote="我在毕业设计项目继续开发。";fake.answer=(text,context)->workOutput(quote,context,"high","explicit_context");var source=capture(quote);
        var run=service.claim();assertNotNull(run);UUID id=UUID.fromString(run.get("id").toString()),token=UUID.fromString(run.get("lease_token").toString());var output=fake.understand(quote,service.modelContext(run));service.preserveOutput(id,token,output);service.complete(id,token,output);
        assertEquals("pending",state(source).at("/association_candidates/0/status").asText());db.update("UPDATE projects SET revision=revision+1 WHERE id=?",target);
        assertTrue(worker.runOne());var candidate=state(source).at("/association_candidates/0");assertEquals("pending",candidate.path("status").asText());assertEquals("TARGET_REVISION_MISMATCH",candidate.at("/automation/reason_code").asText());assertEquals(1,fake.calls);assertEquals("succeeded",state(source).at("/job/status").asText());
    }
    @Test void rejectedAutomaticWorkTargetDoesNotDamageSuccessfulMemoryApply()throws Exception{
        UUID target=project("毕业设计项目");enabled(8,8);String memoryQuote="我喜欢策略类游戏。",workQuote="我在毕业设计项目继续开发。";
        fake.answer=(text,context)->{var result=(com.fasterxml.jackson.databind.node.ObjectNode)output(memoryQuote,"偏好策略游戏","explicit","create","ordinary",context);result.set("association_candidates",workOutput(workQuote,context,"high","explicit_context").path("association_candidates"));return result;};
        var source=capture(memoryQuote+workQuote);var run=service.claim();assertNotNull(run);UUID id=UUID.fromString(run.get("id").toString()),token=UUID.fromString(run.get("lease_token").toString());var result=fake.understand(run.get("source_text").toString(),service.modelContext(run));service.preserveOutput(id,token,result);service.complete(id,token,result);
        db.update("UPDATE projects SET revision=revision+1 WHERE id=?",target);service.applyAutomatic(run);
        assertEquals(1,db.queryForObject("SELECT count(*) FROM memory_items WHERE origin='automatic'",Integer.class));assertEquals("pending",state(source).at("/association_candidates/0/status").asText());assertEquals("TARGET_REVISION_MISMATCH",state(source).at("/association_candidates/0/automation/reason_code").asText());assertEquals("succeeded",state(source).at("/job/status").asText());assertEquals(1,fake.calls);
    }
    @Test void humanRejectionCannotBeReacceptedByAutomaticRecovery()throws Exception{
        project("毕业设计项目");enabled(8,8);String quote="毕业设计项目也许相关。";fake.answer=(text,context)->workOutput(quote,context,"medium","inferred");var source=capture(quote);assertTrue(worker.runOne());var candidate=state(source).at("/association_candidates/0");
        call(post("/api/v1/record-understanding/capture/"+source.path("id").asText()+"/confirm"),Map.of("source_revision",1,"selections",List.of(),"association_selections",List.of(Map.of("candidate_id",candidate.path("id").asText(),"revision",candidate.path("revision").asLong(),"action","reject"))),200);
        assertEquals("rejected",state(source).at("/association_candidates/0/status").asText());assertFalse(worker.runOne());assertEquals(1,fake.calls);
    }
    @Test void humanRevokeAndRebindPreserveOriginalDecisionAgainstCachedAutoApply()throws Exception{
        project("毕业设计项目");UUID replacement=project("新项目");enabled(8,8);String quote="我在毕业设计项目继续开发。";fake.answer=(text,context)->workOutput(quote,context,"high","explicit_context");var source=capture(quote);assertTrue(worker.runOne());
        var accepted=state(source).at("/association_candidates/0");String candidateId=accepted.path("id").asText(),jobId=state(source).at("/job/id").asText();
        var revoked=call(post("/api/v1/record-associations/"+candidateId+"/revoke").header("If-Match","\""+accepted.path("revision").asText()+"\""),Map.of("reason","人工取消"),200).path("item");
        assertEquals("revoked",revoked.path("status").asText());service.applyAutomatic(Map.of("id",jobId,"automatic_memory",true));assertEquals("revoked",state(source).at("/association_candidates/0/status").asText());
        var chosen=new LinkedHashMap<String,Object>();chosen.put("type","project");chosen.put("id",replacement.toString());chosen.put("version","1");chosen.put("project_version",null);
        var rebound=call(post("/api/v1/record-associations/"+candidateId+"/rebind").header("If-Match","\""+revoked.path("revision").asText()+"\""),Map.of("source_revision",1,"target",chosen,"reason","人工选择正确项目"),200).path("item");
        assertEquals("accepted",rebound.path("status").asText());assertEquals("human",rebound.path("acceptance_origin").asText());assertEquals("manual",rebound.path("binding_origin").asText());service.applyAutomatic(Map.of("id",jobId,"automatic_memory",true));
        assertEquals(replacement.toString(),state(source).at("/association_candidates/0/target/id").asText());assertEquals(1,fake.calls);
    }
    @Test void legacyManualSchemaConfirmationRecordsHumanAcceptance()throws Exception{
        project("毕业设计项目");fake.expectAutomatic=false;String quote="我在毕业设计项目继续开发。";fake.answer=(text,context)->{var result=(com.fasterxml.jackson.databind.node.ObjectNode)workOutput(quote,context,"high","explicit_context");((com.fasterxml.jackson.databind.node.ObjectNode)result.at("/association_candidates/0")).remove("automation");return result;};
        var source=capture(quote);call(post("/api/v1/record-understanding/capture/"+source.path("id").asText()+"/generate"),Map.of("source_revision",1),202);assertTrue(worker.runOne());
        var candidate=state(source).at("/association_candidates/0");assertEquals("pending",candidate.path("status").asText());assertTrue(candidate.path("automation").isNull());
        call(post("/api/v1/record-understanding/capture/"+source.path("id").asText()+"/confirm"),Map.of("source_revision",1,"selections",List.of(),"association_selections",List.of(Map.of("candidate_id",candidate.path("id").asText(),"revision",candidate.path("revision").asLong(),"action","accept"))),200);
        var accepted=state(source).at("/association_candidates/0");assertEquals("accepted",accepted.path("status").asText());assertEquals("human",accepted.path("acceptance_origin").asText());assertEquals("model",accepted.path("binding_origin").asText());
    }
    @Test void oneAutomaticCallAcceptsRealTaskContextAndMemoryButLeavesFinanceForReview()throws Exception{
        UUID work=project("工作A"),task=UUID.randomUUID(),oldBill=UUID.randomUUID();db.update("INSERT INTO tasks(id,title,project_id,status) VALUES(?,'毕设任务',?,'todo')",task,work);db.update("INSERT INTO finance_manual_records(id,event_date,title,kind,amount) VALUES(?,'2026-10-24','旧账','expense',33.00)",oldBill);enabled(8,8);
        String memoryQuote="我长期偏好策略游戏。",taskQuote="今天继续处理毕设任务。",moneyQuote="今天花了20元。";
        fake.answer=(text,context)->{var item=context.at("/association_options/items/0");assertEquals("task",item.path("type").asText(),context.toPrettyString());var result=(com.fasterxml.jackson.databind.node.ObjectNode)output(memoryQuote,"偏好策略游戏","explicit","create","ordinary",context);
            var association=new LinkedHashMap<String,Object>();association.put("quote",taskQuote);association.put("reason","明确指向当前毕设任务");association.put("target_type","task");association.put("target_id",task.toString());association.put("target_version",item.path("version").asText());association.put("fact_slot",null);association.put("automation",Map.of("reliability","high","basis","explicit_context"));result.set("association_candidates",json.valueToTree(List.of(association)));
            var candidate=new LinkedHashMap<String,Object>();candidate.put("quote",moneyQuote);candidate.put("classification","occurred");candidate.put("event",null);candidate.put("collection",null);candidate.put("finance",Map.of("event_date","2026-10-24","title","今天支出","kind","expense","amount","20.00","category","其他","note",""));result.set("candidates",json.valueToTree(List.of(candidate)));return result;};
        var source=capture(memoryQuote+taskQuote+moneyQuote);assertTrue(worker.runOne());var view=state(source);var actions=call(get("/api/v1/day-writing/2026-10-24/actions"),null,200).at("/items/0");assertEquals("accepted",actions.at("/project_associations/0/status").asText());assertEquals("automatic",actions.at("/project_associations/0/acceptance_origin").asText());assertEquals("pending",actions.at("/money_candidates/0/status").asText());assertFalse(actions.has("memory_candidates"));assertEquals("accepted",view.at("/association_candidates/0/status").asText());assertEquals("automatic",view.at("/association_candidates/0/acceptance_origin").asText());assertEquals("pending",view.at("/candidates/0/status").asText());assertEquals(1,db.queryForObject("SELECT count(*) FROM memory_items WHERE origin='automatic'",Integer.class));assertEquals("todo",db.queryForObject("SELECT status FROM tasks WHERE id=?",String.class,task));assertEquals(33.00,db.queryForObject("SELECT amount FROM finance_manual_records WHERE id=?",java.math.BigDecimal.class,oldBill).doubleValue());assertEquals(1,db.queryForObject("SELECT count(*) FROM finance_manual_records",Integer.class));assertEquals(1,fake.calls);
    }
    @Test void newerExplicitSelfReportCreatesSuccessorAndKeepsOldClaimAndEvidence()throws Exception{
        enabled(8,8);fake.answer=(text,context)->temporalOutput(text,"偏好策略游戏","create","ordinary",context);captureOn("我偏好策略游戏。","2025-01-01");assertTrue(worker.runOne());String old=db.queryForObject("SELECT id::text FROM memory_items",String.class);
        fake.answer=(text,context)->temporalOutput(text,"现在偏好动作游戏","evolve","ordinary",context);var source=captureOn("我现在不喜欢策略游戏，转而偏好动作游戏。","2026-01-01");assertTrue(worker.runOne());
        String next=db.queryForObject("SELECT id::text FROM memory_items WHERE status='active'",String.class);assertNotEquals(old,next);assertEquals("retired",db.queryForObject("SELECT status FROM memory_items WHERE id::text=?",String.class,old));assertEquals("偏好策略游戏",db.queryForObject("SELECT claim FROM memory_items WHERE id::text=?",String.class,old));assertEquals("2026-01-01",call(get("/api/v1/memories/"+next),null,200).at("/item/observed_on").asText());assertEquals("successor",state(source).at("/memory_candidates/0/transition_direction").asText());assertEquals("automatic",state(source).at("/memory_receipts/0/operation_origin").asText());
        var former=call(get("/api/v1/memories/"+old),null,200).path("item");assertEquals("replaced_by",former.at("/replacement_relations/0/relationship").asText());assertEquals(next,former.at("/replacement_relations/0/new_memory/id").asText());assertEquals(1,call(get("/api/v1/memories/"+old+"/evidence"),null,200).path("total").asInt());assertEquals(1,call(get("/api/v1/memories/context"),null,200).path("items").size());
    }
    @Test void humanOldClaimGetsAutomaticSuccessorWithoutEditingOriginalWording()throws Exception{
        var source=captureOn("我偏好策略游戏。","2025-01-01");String old=call(post("/api/v1/memories"),Map.of("claim","偏好策略游戏","kind","preference","source_type","capture","source_id",source.path("id").asText(),"expected_source_revision",1),201).at("/item/id").asText();enabled(8,8);
        fake.answer=(text,context)->temporalOutput(text,"现在偏好动作游戏","evolve","ordinary",context);captureOn("我现在不喜欢策略游戏，转而偏好动作游戏。","2026-01-01");assertTrue(worker.runOne());
        assertEquals("偏好策略游戏",db.queryForObject("SELECT claim FROM memory_items WHERE id::text=?",String.class,old));assertEquals("manual",db.queryForObject("SELECT origin FROM memory_items WHERE id::text=?",String.class,old));assertEquals("retired",db.queryForObject("SELECT status FROM memory_items WHERE id::text=?",String.class,old));assertEquals(1,db.queryForObject("SELECT count(*) FROM memory_items WHERE origin='automatic' AND status='active'",Integer.class));
    }
    @Test void lateImportedOlderSelfReportBecomesHistoricalPredecessor()throws Exception{
        enabled(8,8);fake.answer=(text,context)->temporalOutput(text,"现在偏好动作游戏","create","ordinary",context);captureOn("我现在偏好动作游戏。","2026-01-01");assertTrue(worker.runOne());String current=db.queryForObject("SELECT id::text FROM memory_items WHERE status='active'",String.class);
        long currentRevision=db.queryForObject("SELECT revision FROM memory_items WHERE id::text=?",Long.class,current);int recordedVersions=db.queryForObject("SELECT count(*) FROM revisions WHERE object_type='memory_item' AND object_id::text=?",Integer.class,current);
        fake.answer=(text,context)->temporalOutput(text,"那时偏好策略游戏","evolve","ordinary",context);var older=captureOn("我当时不喜欢动作游戏，而是偏好策略游戏。","2025-01-01");assertTrue(worker.runOne());
        var candidate=state(older).at("/memory_candidates/0");assertEquals("accepted",candidate.path("status").asText(),candidate.toPrettyString());assertEquals("predecessor",candidate.path("transition_direction").asText());assertEquals(current,db.queryForObject("SELECT id::text FROM memory_items WHERE status='active'",String.class));assertEquals(1,db.queryForObject("SELECT count(*) FROM memory_items WHERE status='retired' AND origin='automatic'",Integer.class));var target=call(get("/api/v1/memories/"+current),null,200).path("item");assertEquals("replaces",target.at("/replacement_relations/0/relationship").asText());assertEquals("predecessor",target.at("/replacement_relations/0/transition_direction").asText());
        assertEquals(currentRevision,target.path("revision").asLong());assertEquals(recordedVersions,db.queryForObject("SELECT count(*) FROM revisions WHERE object_type='memory_item' AND object_id::text=?",Integer.class,current));
    }
    @Test void laterExplicitReinforcementProtectsCurrentStateFromMiddleDatedHistory()throws Exception{
        enabled(8,8);fake.answer=(text,context)->temporalOutput(text,"偏好策略游戏","create","ordinary",context);captureOn("我偏好策略游戏。","2020-01-01");assertTrue(worker.runOne());String current=db.queryForObject("SELECT id::text FROM memory_items",String.class);
        fake.answer=(text,context)->temporalOutput(text,"现在仍偏好策略游戏","reinforce","ordinary",context);captureOn("我现在仍偏好策略游戏。","2026-01-01");assertTrue(worker.runOne());assertEquals("2026-01-01",call(get("/api/v1/memories/"+current),null,200).at("/item/observed_on").asText());
        fake.answer=(text,context)->temporalOutput(text,"那时偏好动作游戏","evolve","ordinary",context);captureOn("我当时不喜欢策略游戏，更偏好动作游戏。","2023-01-01");assertTrue(worker.runOne());assertEquals(current,db.queryForObject("SELECT id::text FROM memory_items WHERE status='active'",String.class));assertEquals(1,db.queryForObject("SELECT count(*) FROM memory_understanding_candidates WHERE replacement_applied AND transition_direction='predecessor'",Integer.class));
    }
    @Test void overlappingDatedSynthesisEvolvesExplicitFactAndReachesKnowledge()throws Exception{
        enabled(8,8);fake.answer=(text,context)->{var result=(com.fasterxml.jackson.databind.node.ObjectNode)temporalOutput(text,"尚不能独立搭建实验流程","create","ordinary",context);((com.fasterxml.jackson.databind.node.ObjectNode)result.at("/memory_candidates/0")).put("kind","fact");return result;};
        captureOn("我还不能独立搭建实验流程。","2026-10-25");assertTrue(worker.runOne());String old=db.queryForObject("SELECT id::text FROM memory_items WHERE status='active'",String.class);
        historyCapture("我开始学习独立搭建实验流程。","2026-10-22");String current="我现在能独立搭建实验流程，也持续复盘。";fake.answer=(text,context)->synthesisOutput(current,"逐步学会独立搭建实验流程","evolve",context,"开始学习");var source=captureOn(current,"2026-10-28");assertTrue(worker.runOne());
        var completed=state(source);var candidate=completed.at("/memory_candidates/0");assertEquals("accepted",candidate.path("status").asText(),candidate.toPrettyString());assertEquals("successor",candidate.path("transition_direction").asText());assertEquals(1,completed.at("/job/automatic_memory/effects/refined").asInt());assertEquals(0,completed.at("/job/automatic_memory/effects/exceptions").asInt());String next=db.queryForObject("SELECT id::text FROM memory_items WHERE status='active'",String.class);assertNotEquals(old,next);assertEquals("retired",db.queryForObject("SELECT status FROM memory_items WHERE id::text=?",String.class,old));
        var memory=call(get("/api/v1/memories/"+next),null,200).path("item");assertEquals("2026-10-22",memory.at("/observation_range/from").asText());assertEquals("2026-10-28",memory.at("/observation_range/to").asText());assertEquals(2,memory.at("/observation_range/independent_sources").asInt());assertEquals("2026-10-28",memory.path("observed_on").asText());assertEquals("2026-10-22",memory.at("/automation/observation_range/from").asText());assertEquals("2026-10-22",memory.at("/replacement_relations/0/new_memory/observation_range/from").asText());
        var knowledge=call(post("/api/v1/knowledge/read"),Map.of("type","memory","id",next),200).path("item");assertEquals("2026-10-28",knowledge.at("/observation_range/to").asText());var memoryContext=call(get("/api/v1/memories/context"),null,200);assertEquals(1,memoryContext.path("items").size());assertTrue(memoryContextService.modelContext().get("context_text").toString().contains("原文观察 2026-10-22 至 2026-10-28"));
        var packed=call(post("/api/v1/knowledge/context"),Map.of("references",List.of(Map.of("type","memory","id",next,"version",memory.path("revision").asText())),"budget_chars",12000),200);assertEquals("2026-10-28",packed.at("/items/0/observation_range/to").asText(),packed.toPrettyString());assertTrue(packed.path("context_text").asText().contains("\"observation_range\""));
        db.update("UPDATE captures SET content='旧观察资料已修订',revision=revision+1 WHERE content='我开始学习独立搭建实验流程。'");var stale=call(get("/api/v1/memories/"+next),null,200).path("item");assertTrue(stale.path("observation_range").isNull());assertEquals("needs_review",stale.path("source_review_state").asText());
    }
    @Test void inferredSynthesisCanBecomeSuccessorAndLatePredecessor()throws Exception{
        enabled(8,8);historyCapture("我开始学习整理项目周报。","2026-10-21");String initial="我正在学习整理项目周报。";fake.answer=(text,context)->synthesisOutput(initial,"逐步学习整理项目周报","create",context,"开始学习");var first=captureOn(initial,"2026-10-25");assertTrue(worker.runOne());String old=db.queryForObject("SELECT id::text FROM memory_items WHERE status='active'",String.class);assertEquals("2026-10-25",call(get("/api/v1/memories/"+old),null,200).at("/item/observed_on").asText());
        historyCapture("我逐步能够独立整理项目周报。","2026-10-24");String latest="我现在能够独立整理项目周报。";fake.answer=(text,context)->synthesisOutput(latest,"能够独立整理项目周报","evolve",context,"逐步能够");var second=captureOn(latest,"2026-10-28");assertTrue(worker.runOne());assertEquals("successor",state(second).at("/memory_candidates/0/transition_direction").asText());String active=db.queryForObject("SELECT id::text FROM memory_items WHERE status='active'",String.class);assertNotEquals(old,active);assertEquals("retired",db.queryForObject("SELECT status FROM memory_items WHERE id::text=?",String.class,old));
        historyCapture("那时我刚尝试独立整理项目周报。","2026-10-18");String backfill="那时我尝试独立整理项目周报。";fake.answer=(text,context)->synthesisOutput(backfill,"尝试独立整理项目周报","evolve",context,"刚尝试");var third=captureOn(backfill,"2026-10-20");assertTrue(worker.runOne());assertEquals("predecessor",state(third).at("/memory_candidates/0/transition_direction").asText());assertEquals(active,db.queryForObject("SELECT id::text FROM memory_items WHERE status='active'",String.class));assertEquals(2,db.queryForObject("SELECT count(*) FROM memory_items WHERE status='retired'",Integer.class));assertEquals("2026-10-18",state(third).at("/memory_candidates/0/automation/observation_range/from").asText());
        var historical=json.readTree("{\"queries\":[{\"q\":\"整理项目周报\",\"types\":[\"memory\"],\"from\":null,\"to\":null,\"match\":\"literal\",\"version_intent\":\"historical\"}],\"relation_hops\":1,\"reason\":\"询问阶段变化\"}");
        var evidence=historyEvidence.freeze(historical,"我整理项目周报的能力如何变化？",Map.of("references",List.of(Map.of("type","memory","id",active,"version","1"))));var items=(List<?>)evidence.get("items");
        var retiredItem=items.stream().map(v->(Map<?,?>)v).filter(v->old.equals(((Map<?,?>)v.get("reference")).get("id"))).findFirst().orElseThrow(()->new AssertionError(evidence));var activeItem=items.stream().map(v->(Map<?,?>)v).filter(v->active.equals(((Map<?,?>)v.get("reference")).get("id"))).findFirst().orElseThrow(()->new AssertionError(evidence));
        assertEquals(true,retiredItem.get("historical_memory"));assertEquals("2026-10-25",((Map<?,?>)retiredItem.get("observation_range")).get("to"));assertEquals("2026-10-28",((Map<?,?>)activeItem.get("observation_range")).get("to"));assertEquals("2026-10-28",activeItem.get("observed_on").toString());
        var currentPlan=((com.fasterxml.jackson.databind.node.ObjectNode)historical.deepCopy());((com.fasterxml.jackson.databind.node.ObjectNode)currentPlan.at("/queries/0")).put("version_intent","current");var currentEvidence=historyEvidence.freeze(currentPlan,"我现在能否整理项目周报？",Map.of("references",List.of(Map.of("type","memory","id",active,"version","1"))));assertFalse(((List<?>)currentEvidence.get("items")).stream().map(v->(Map<?,?>)v).anyMatch(v->old.equals(((Map<?,?>)v.get("reference")).get("id"))));
    }
    @Test void explicitRefinementClearsPriorSynthesisRange()throws Exception{
        enabled(8,8);historyCapture("我开始练习整理课程周报。","2026-10-22");String first="我正在练习整理课程周报。";fake.answer=(text,context)->synthesisOutput(first,"逐步练习整理课程周报","create",context,"开始练习");captureOn(first,"2026-10-28");assertTrue(worker.runOne());String id=db.queryForObject("SELECT id::text FROM memory_items WHERE status='active'",String.class);assertEquals("2026-10-28",call(get("/api/v1/memories/"+id),null,200).at("/item/observation_range/to").asText());
        String correction="我现在明确是在整理实验记录，不是课程周报。";fake.answer=(text,context)->{var result=(com.fasterxml.jackson.databind.node.ObjectNode)temporalOutput(text,"我整理的是实验记录","refine","ordinary",context);((com.fasterxml.jackson.databind.node.ObjectNode)result.at("/memory_candidates/0")).put("kind","fact");return result;};var source=captureOn(correction,"2026-10-29");assertTrue(worker.runOne());assertEquals("accepted",state(source).at("/memory_candidates/0/status").asText());var revised=call(get("/api/v1/memories/"+id),null,200).path("item");assertEquals("current",revised.path("source_review_state").asText());assertTrue(revised.path("observation_range").isNull());assertFalse("current_synthesis".equals(revised.at("/automation/temporal_scope").asText()));
    }
    @Test void synthesisNeedsIndependentCrossDayEvidenceAndDatedCurrentSource()throws Exception{
        enabled(8,8);fake.answer=(text,context)->{var result=(com.fasterxml.jackson.databind.node.ObjectNode)temporalOutput(text,"尚不能独立整理课程资料","create","ordinary",context);((com.fasterxml.jackson.databind.node.ObjectNode)result.at("/memory_candidates/0")).put("kind","fact");return result;};captureOn("我尚不能独立整理课程资料。","2026-10-20");assertTrue(worker.runOne());
        historyCapture("我尝试独立整理课程资料。","2026-10-28");String sameDay="我今天独立整理课程资料。";fake.answer=(text,context)->synthesisOutput(sameDay,"逐步能够独立整理课程资料","evolve",context,"尝试独立");var same=captureOn(sameDay,"2026-10-28");assertTrue(worker.runOne());assertEquals("SYNTHESIS_DATED_EVIDENCE_REQUIRED",state(same).at("/memory_candidates/0/automation/exception_reason").asText());
        historyCapture("我继续学习独立整理课程资料。","2026-10-27");String unknown="我正在学习独立整理课程资料。";fake.answer=(text,context)->synthesisOutput(unknown,"逐步学习独立整理课程资料","evolve",context,"继续学习");var noDate=captureOn(unknown,null);assertTrue(worker.runOne());assertEquals("SYNTHESIS_DATED_EVIDENCE_REQUIRED",state(noDate).at("/memory_candidates/0/automation/exception_reason").asText());
        String copied="我反复整理课程资料。";historyCapture(copied,"2026-10-26");fake.answer=(text,context)->synthesisOutput(copied,"反复整理课程资料","evolve",context,"反复整理");var duplicate=captureOn(copied,"2026-10-29");assertTrue(worker.runOne());assertEquals("SYNTHESIS_DATED_EVIDENCE_REQUIRED",state(duplicate).at("/memory_candidates/0/automation/exception_reason").asText());assertEquals(1,db.queryForObject("SELECT count(*) FROM memory_items WHERE status='active'",Integer.class));
    }
    @Test void sameDayUnknownAndFutureDatesKeepEvolutionForReview()throws Exception{
        enabled(8,8);fake.answer=(text,context)->temporalOutput(text,"偏好策略游戏","create","ordinary",context);captureOn("我偏好策略游戏。","2026-01-01");assertTrue(worker.runOne());fake.answer=(text,context)->temporalOutput(text,"现在偏好动作游戏","evolve","ordinary",context);
        var same=captureOn("我现在不喜欢策略游戏，转而偏好动作游戏。","2026-01-01");assertTrue(worker.runOne());assertEquals("TEMPORAL_ORDER_SAME_DAY",state(same).at("/memory_candidates/0/automation/exception_reason").asText());
        var unknown=captureOn("我现在不喜欢策略游戏，转而偏好动作游戏。",null);assertTrue(worker.runOne());assertEquals("TEMPORAL_ORDER_UNKNOWN",state(unknown).at("/memory_candidates/0/automation/exception_reason").asText());
        String tomorrow=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).plusDays(1).toString();
        var future=captureOn("我现在不喜欢策略游戏，转而偏好动作游戏。",tomorrow);assertTrue(worker.runOne());assertEquals("FUTURE_SOURCE_DATE",state(future).at("/memory_candidates/0/automation/exception_reason").asText());assertEquals(1,db.queryForObject("SELECT count(*) FROM memory_items",Integer.class));
    }
    @Test void returningToRetiredPreferenceCreatesNewPeriodIdentity()throws Exception{
        enabled(8,8);fake.answer=(text,context)->temporalOutput(text,"偏好策略游戏","create","ordinary",context);captureOn("我偏好策略游戏。","2024-01-01");assertTrue(worker.runOne());String first=db.queryForObject("SELECT id::text FROM memory_items WHERE status='active'",String.class);
        fake.answer=(text,context)->temporalOutput(text,"偏好动作游戏","evolve","ordinary",context);captureOn("我现在不喜欢策略游戏，转而偏好动作游戏。","2025-01-01");assertTrue(worker.runOne());String second=db.queryForObject("SELECT id::text FROM memory_items WHERE status='active'",String.class);
        fake.answer=(text,context)->temporalOutput(text,"偏好策略游戏","evolve","ordinary",context);captureOn("我现在又偏好策略游戏，不再偏好动作游戏。","2026-01-01");assertTrue(worker.runOne());String third=db.queryForObject("SELECT id::text FROM memory_items WHERE status='active'",String.class);assertNotEquals(first,third);assertNotEquals(second,third);assertEquals("retired",db.queryForObject("SELECT status FROM memory_items WHERE id::text=?",String.class,first));assertEquals(3,db.queryForObject("SELECT count(*) FROM memory_items",Integer.class));
    }
    @Test void historicalQuestionCanReadRetiredTransitionWhileCurrentContextUsesActiveOnly()throws Exception{
        enabled(8,8);fake.answer=(text,context)->temporalOutput(text,"偏好策略游戏","create","ordinary",context);captureOn("我偏好策略游戏。","2025-01-01");assertTrue(worker.runOne());String old=db.queryForObject("SELECT id::text FROM memory_items WHERE status='active'",String.class);
        fake.answer=(text,context)->temporalOutput(text,"偏好动作游戏","evolve","ordinary",context);captureOn("我现在不喜欢策略游戏，转而偏好动作游戏。","2026-01-01");assertTrue(worker.runOne());String current=db.queryForObject("SELECT id::text FROM memory_items WHERE status='active'",String.class);
        var historical=json.readTree("{\"queries\":[{\"q\":\"偏好动作游戏\",\"types\":[\"memory\"],\"from\":null,\"to\":null,\"match\":\"literal\",\"version_intent\":\"historical\"}],\"relation_hops\":1,\"reason\":\"询问偏好变化\"}");
        var evidence=historyEvidence.freeze(historical,"我的游戏偏好如何变化？",Map.of("references",List.of(Map.of("type","memory","id",current,"version","1"))));var items=(List<?>)evidence.get("items");assertTrue(items.stream().map(v->(Map<?,?>)v).anyMatch(v->old.equals(((Map<?,?>)v.get("reference")).get("id"))&&Boolean.TRUE.equals(v.get("historical_memory"))),evidence.toString());assertTrue(items.stream().map(v->(Map<?,?>)v).anyMatch(v->current.equals(((Map<?,?>)v.get("reference")).get("id"))),evidence.toString());assertTrue(((List<?>)evidence.get("paths")).stream().anyMatch(v->((Map<?,?>)v).toString().contains("memory_transition")),evidence.toString());
        var currentPlan=((com.fasterxml.jackson.databind.node.ObjectNode)historical.deepCopy());((com.fasterxml.jackson.databind.node.ObjectNode)currentPlan.at("/queries/0")).put("version_intent","current");var currentEvidence=historyEvidence.freeze(currentPlan,"我现在偏好什么游戏？",Map.of("references",List.of(Map.of("type","memory","id",current,"version","1"))));assertFalse(((List<?>)currentEvidence.get("items")).stream().map(v->(Map<?,?>)v).anyMatch(v->old.equals(((Map<?,?>)v.get("reference")).get("id"))));assertEquals(1,call(get("/api/v1/memories/context"),null,200).path("items").size());
    }
    @Test void createsReinforcesAndRefinesOneMemoryThenSharesEvidenceAndHistory()throws Exception{
        enabled(8,8);fake.answer=(text,context)->output(text,"偏好策略游戏","explicit","create","ordinary",context);var first=capture("我喜欢策略类游戏。");assertTrue(worker.runOne());String memory=db.queryForObject("SELECT id::text FROM memory_items",String.class);assertEquals("automatic",db.queryForObject("SELECT origin FROM memory_items",String.class));assertEquals(0,db.queryForObject("SELECT count(*) FROM memory_understanding_candidates WHERE status='pending'",Integer.class));
        fake.answer=(text,context)->output(text,"更愿意选择回合制策略游戏","explicit","reinforce","ordinary",context);var second=capture("我现在偏好回合制策略游戏。");assertTrue(worker.runOne());assertEquals(1,db.queryForObject("SELECT count(*) FROM memory_items",Integer.class));assertEquals("偏好策略游戏",db.queryForObject("SELECT claim FROM memory_items",String.class));assertTrue(fake.seen.at("/automatic_memory/evidence").toString().contains("我喜欢策略类游戏"));
        fake.answer=(text,context)->output(text,"当前偏好回合制策略游戏","inferred","refine","ordinary",context);var third=capture("我也偏好回合制策略游戏，最近更明确了。");assertTrue(worker.runOne());assertEquals("succeeded",state(third).at("/job/status").asText());assertEquals(1,db.queryForObject("SELECT count(*) FROM memory_items",Integer.class));assertEquals("当前偏好回合制策略游戏",db.queryForObject("SELECT claim FROM memory_items",String.class));
        var read=call(post("/api/v1/knowledge/read"),Map.of("type","memory","id",memory),200).path("item");assertEquals("system_derived_claim",read.path("evidence_class").asText());assertEquals("inferred",read.at("/fields/basis").asText());assertTrue(read.at("/evidence_summary/independent_current").asInt()>=2);assertEquals(1,call(get("/api/v1/memories/context"),null,200).path("items").size());assertFalse(read.path("fields").toString().contains("evidence_snapshot"));
        var old=call(post("/api/v1/knowledge/read"),Map.of("type","memory","id",memory,"version","1"),200).path("item");assertEquals("偏好策略游戏",old.path("text").asText());assertEquals(1,old.at("/evidence_summary/sources").asInt());
        db.update("INSERT INTO editor_record_links(record_type,record_id,reference_id,target_type,target_id) VALUES ('capture',?,?, 'collection',?)",UUID.fromString(second.path("id").asText()),UUID.randomUUID(),UUID.randomUUID());assertEquals(1,call(get("/api/v1/memories/context"),null,200).path("items").size(),"unrelated relation does not change original support");
        db.update("UPDATE captures SET content='这条旧依据已更正',revision=revision+1 WHERE id=?",UUID.fromString(second.path("id").asText()));var changed=call(get("/api/v1/memories/"+memory),null,200).path("item");assertEquals("needs_review",changed.path("source_review_state").asText());assertEquals(0,call(get("/api/v1/memories/context"),null,200).path("items").size());assertEquals(3,fake.calls);
    }
    @Test void majorConflictRemainsAnActionableHumanException()throws Exception{
        enabled(8,8);fake.answer=(text,context)->output(text,"偏好策略游戏","explicit","create","ordinary",context);capture("我喜欢策略类游戏。");worker.runOne();String old=db.queryForObject("SELECT id::text FROM memory_items",String.class);
        fake.answer=(text,context)->output(text,"现在更喜欢动作游戏","explicit","conflict","major",context);var source=capture("我现在不喜欢策略游戏，更喜欢动作游戏。");assertTrue(worker.runOne());var ready=state(source);var candidate=ready.at("/memory_candidates/0");assertEquals("pending",candidate.path("status").asText());assertTrue(candidate.path("replace_confirmable").asBoolean(),ready.toPrettyString());assertEquals("active",db.queryForObject("SELECT status FROM memory_items WHERE id::text=?",String.class,old));
        call(post("/api/v1/record-understanding/capture/"+source.path("id").asText()+"/confirm"),Map.of("source_revision",1,"selections",List.of(),"memory_selections",List.of(Map.of("candidate_id",candidate.path("id").asText(),"revision",candidate.path("revision").asLong(),"action","replace","expected_replaced_memory_revision",1))),200);assertEquals("retired",db.queryForObject("SELECT status FROM memory_items WHERE id::text=?",String.class,old));
    }
    @Test void authorizationIsIndependentAndClosingItStopsQueuedCalls()throws Exception{
        var old=capture("开启前的资料不回扫。");enabled(8,8);assertTrue(state(old).path("job").isNull());var source=capture("新保存的资料。");assertTrue(state(source).at("/job/automatic_memory/enabled").asBoolean());assertFalse(call(get("/api/v1/record-understanding/settings"),null,200).path("auto_enabled").asBoolean());call(put("/api/v1/record-understanding/settings"),Map.of("auto_memory_enabled",false),200);assertFalse(worker.runOne());assertEquals(0,fake.calls);assertEquals(0,db.queryForObject("SELECT count(*) FROM memory_items",Integer.class));
    }
    @Test void dailyWindowsResumeOnlyUnsuccessfulChunksWithoutManualAll()throws Exception{
        enabled(1,1);var source=capture(("A quiet synthetic paragraph about scenery and light.\n\n").repeat(520));assertTrue(worker.runOne());var first=state(source);assertEquals(1,first.at("/job/progress/succeeded_chunks").asInt());assertEquals("used",first.at("/chunks/0/history_context/state").asText());assertTrue(first.at("/job/history_context").isNull());String chunk=first.at("/chunks/0/id").asText();assertFalse(worker.runOne());assertEquals("waiting_budget",state(source).at("/job/automatic_memory/state").asText());
        int total=first.at("/job/progress/total_chunks").asInt();for(int i=1;i<total;i++){db.update("UPDATE understanding_settings SET memory_usage_day=((now() AT TIME ZONE 'Asia/Shanghai')::date-1)");db.update("UPDATE understanding_jobs SET memory_attempt_day=((now() AT TIME ZONE 'Asia/Shanghai')::date-1),memory_next_attempt_at=now()-interval '1 second' WHERE automatic_memory AND status='paused'");assertTrue(worker.runOne());if(i+1<total)assertFalse(worker.runOne());}
        var done=state(source);assertEquals("succeeded",done.at("/job/status").asText());assertEquals(chunk,done.at("/chunks/0/id").asText());for(var part:done.path("chunks"))assertEquals(1,part.path("attempt").asInt());assertEquals(total,fake.calls);
    }
    @Test void raisedBudgetsWakePausedWorkTodayWithoutRepeatingCompletedChunks() throws Exception {
        enabled(1,1);
        var source=capture(("A quiet synthetic paragraph about scenery and light.\n\n").repeat(520));
        assertTrue(worker.runOne());
        var firstChunk=state(source).at("/chunks/0/id").asText();
        assertFalse(worker.runOne());
        assertEquals("AUTO_MEMORY_DAILY_LIMIT",state(source).at("/job/error_code").asText());
        call(put("/api/v1/record-understanding/settings"),Map.of("memory_daily_attempt_limit",100),200);
        assertFalse(worker.runOne());
        assertEquals(1,fake.calls);
        call(put("/api/v1/record-understanding/settings"),Map.of("memory_record_daily_attempt_limit",8),200);
        assertEquals("queued",state(source).at("/job/status").asText());
        assertTrue(worker.runOne());
        var resumed=state(source);
        assertEquals(firstChunk,resumed.at("/chunks/0/id").asText());
        assertEquals(1,resumed.at("/chunks/0/attempt").asInt());
        assertEquals(2,resumed.at("/job/progress/succeeded_chunks").asInt());
        assertEquals(2,fake.calls);
    }

    @Test void workerRechecksNewBudgetForJobsAlreadyWaitingFromAnOlderRelease() throws Exception {
        enabled(1,1);
        capture("今天先完成的一条记录。");
        assertTrue(worker.runOne());
        var source=capture("今天预算变更前等待的一条记录。");
        assertFalse(worker.runOne());
        assertEquals("AUTO_MEMORY_DAILY_LIMIT",state(source).at("/job/error_code").asText());
        db.update("UPDATE understanding_settings SET memory_daily_attempt_limit=100");
        assertTrue(worker.runOne());
        assertEquals("succeeded",state(source).at("/job/status").asText());
        assertEquals(2,fake.calls);
    }

    @Test void retryCooldownAndDailyLimitPreserveTheSourceAndUseNoRealProvider()throws Exception{
        enabled(2,2);fake.failure="CODEX_NETWORK_UNAVAILABLE";var source=capture("一份只用于隔离失败恢复的正文。");assertTrue(worker.runOne());assertFalse(worker.runOne());assertEquals(1,fake.calls);assertEquals("waiting_retry",state(source).at("/job/automatic_memory/state").asText());db.update("UPDATE understanding_jobs SET memory_next_attempt_at=now()-interval '1 second'");fake.failure=null;assertTrue(worker.runOne());assertEquals("succeeded",state(source).at("/job/status").asText());assertEquals("一份只用于隔离失败恢复的正文。",db.queryForObject("SELECT content FROM captures",String.class));assertEquals(2,fake.calls);
    }
    @Test void persistedSuccessfulOutputRecoversAutomaticApplicationWithoutAnotherModelCall()throws Exception{
        enabled(8,8);fake.answer=(text,context)->output(text,"偏好策略游戏","explicit","create","ordinary",context);var source=capture("我喜欢策略类游戏。");var run=service.claim();assertNotNull(run);var id=UUID.fromString(run.get("id").toString());var token=UUID.fromString(run.get("lease_token").toString());var result=fake.understand(run.get("source_text").toString(),service.modelContext(run));service.preserveOutput(id,token,result);service.complete(id,token,result);
        assertEquals(0,db.queryForObject("SELECT count(*) FROM memory_items",Integer.class));assertEquals("succeeded",state(source).at("/job/status").asText());assertTrue(worker.runOne());assertEquals(1,db.queryForObject("SELECT count(*) FROM memory_items",Integer.class));assertEquals(1,fake.calls);assertFalse(worker.runOne());
    }
    @Test void experienceReinforcementKeepsOneIdentityAcrossDifferentWording()throws Exception{
        enabled(8,8);fake.answer=(text,context)->{var result=output(text,"参与毕业设计项目开发","explicit","create","ordinary",context);((com.fasterxml.jackson.databind.node.ObjectNode)result.at("/memory_candidates/0")).put("kind","experience");return result;};capture("我参与了毕业设计项目开发。");assertTrue(worker.runOne());String id=db.queryForObject("SELECT id::text FROM memory_items",String.class);
        fake.answer=(text,context)->{assertEquals(id,context.at("/automatic_memory/memories/0/id").asText());var result=output(text,"完成了毕设项目中的开发工作","explicit","reinforce","ordinary",context);((com.fasterxml.jackson.databind.node.ObjectNode)result.at("/memory_candidates/0")).put("kind","experience");return result;};capture("我完成了毕业设计项目中的开发工作。");assertTrue(worker.runOne());assertEquals(1,db.queryForObject("SELECT count(*) FROM memory_items",Integer.class));assertEquals(id,db.queryForObject("SELECT id::text FROM memory_items",String.class));assertEquals("参与毕业设计项目开发",db.queryForObject("SELECT claim FROM memory_items",String.class));
    }
    @Test void realCanonicalDeepHistoryPassageIsSuppliedAtTheSemanticHitSpan()throws Exception{
        var history=capture("synthetic scenery. ".repeat(800)+"我曾经完成毕设原型验证。");int start=db.queryForObject("SELECT length(content)-length('我曾经完成毕设原型验证。') FROM captures WHERE id=?",Integer.class,UUID.fromString(history.path("id").asText()));
        enabled(8,8);doAnswer(invocation->{KnowledgeAccess.Query query=invocation.getArgument(0);if(query.types().contains("memory"))return invocation.callRealMethod();return Map.of("items",List.of(Map.of("reference",Map.of("type","capture","id",history.path("id").asText(),"version","1"),"match",Map.of("scope","text_span","start",start,"end",start+12))));}).when(knowledge).query(any(KnowledgeAccess.Query.class));
        fake.answer=(text,context)->{boolean found=false;for(var evidence:context.at("/automatic_memory/evidence"))if(evidence.path("text").asText().contains("我曾经完成毕设原型验证")){assertEquals(start,evidence.path("start").asInt());found=true;}assertTrue(found,"the canonical tail passage, not the first 700 chars, must reach the same model call");return json.valueToTree(Map.of("candidates",List.of(),"memory_candidates",List.of(),"association_candidates",List.of()));};capture("今天继续做毕设。");assertTrue(worker.runOne());assertEquals(1,fake.calls);
    }
    @Test void literalTailOverridesHybridAndSupportsSynthesis()throws Exception{
        String lead="无关的旅行见闻。".repeat(200), passage="我开始学习独立搭建实验流程。", oldText=lead+passage; UUID id=UUID.randomUUID();
        db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,?,?,'2026-10-22','user_supplied')",id,oldText,oldText);
        enabled(8,8);doAnswer(invocation->{KnowledgeAccess.Query query=invocation.getArgument(0);if(query.types().contains("memory"))return invocation.callRealMethod();int start="hybrid".equals(query.match())?0:lead.length();return Map.of("items",List.of(Map.of("reference",Map.of("type","capture","id",id.toString(),"version","1"),"match",Map.of("scope","text_span","start",start,"end",start+passage.length()))));}).when(knowledge).query(any(KnowledgeAccess.Query.class));
        String current="我现在能独立搭建实验流程，也持续复盘。";fake.answer=(text,context)->{var packet=context.at("/automatic_memory/evidence/1");assertEquals(lead.length(),packet.path("start").asInt());assertTrue(packet.path("text").asText().contains(passage));return synthesisOutput(current,"逐步学会独立搭建实验流程","create",context,"开始学习");};
        var source=captureOn(current,"2026-10-28");assertTrue(worker.runOne());var candidate=state(source).at("/memory_candidates/0");assertEquals("accepted",candidate.path("status").asText(),candidate.toPrettyString());assertEquals(lead.length(),db.queryForObject("SELECT (e->>'quote_start')::int FROM memory_understanding_candidates c CROSS JOIN LATERAL jsonb_array_elements(c.automation->'evidence') e WHERE e->'source_reference'->>'id'=?",Integer.class,id.toString()));String memory=db.queryForObject("SELECT id::text FROM memory_items WHERE status='active'",String.class);assertTrue(call(post("/api/v1/knowledge/read"),Map.of("type","memory","id",memory),200).toString().contains("逐步学会独立搭建实验流程"));assertEquals(1,call(get("/api/v1/memories/context"),null,200).path("items").size());
        String later="我现在独立搭建实验流程，并能指导他人。";fake.answer=(text,context)->{assertEquals(memory,context.at("/automatic_memory/memories/0/id").asText());return synthesisOutput(later,"能够独立搭建实验流程并指导他人","evolve",context,"开始学习");};var nextSource=captureOn(later,"2026-10-30");assertTrue(worker.runOne());assertEquals("accepted",state(nextSource).at("/memory_candidates/0/status").asText());String next=db.queryForObject("SELECT id::text FROM memory_items WHERE status='active'",String.class);assertNotEquals(memory,next);assertTrue(call(post("/api/v1/knowledge/read"),Map.of("type","memory","id",next),200).toString().contains("能够独立搭建实验流程并指导他人"));assertEquals(1,call(get("/api/v1/memories/context"),null,200).path("items").size());
    }
    @Test void emptyHybridStillReadsTwoDatedSourcesAndPublishesOnlyUsedHistory()throws Exception{
        String first="我在细胞培养研究中持续写实验笔记。",second="我继续整理细胞培养研究的实验笔记。";
        for(var entry:List.of(Map.entry(first,"2026-10-22"),Map.entry(second,"2026-10-25"))){UUID id=UUID.randomUUID();db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,?,?,?::date,'user_supplied')",id,entry.getKey(),entry.getKey(),entry.getValue());}
        enabled(8,8);int[] historyQueries={0};doAnswer(invocation->{KnowledgeAccess.Query query=invocation.getArgument(0);if(query.types().contains("capture")){historyQueries[0]++;if("hybrid".equals(query.match()))return Map.of("items",List.of());}return invocation.callRealMethod();}).when(knowledge).query(any(KnowledgeAccess.Query.class));
        String current="我今天也在整理细胞培养研究笔记。";fake.answer=(text,context)->{
            var packets=new ArrayList<JsonNode>();for(var evidence:context.at("/automatic_memory/evidence"))if(evidence.path("evidence_id").asText().startsWith("history:"))packets.add(evidence);
            assertEquals(2,packets.size(),context.toPrettyString());assertNotEquals(packets.get(0).path("date").asText(),packets.get(1).path("date").asText());
            var evidence=new ArrayList<Map<String,Object>>();evidence.add(Map.of("evidence_id","current","quote",current));for(var packet:packets)evidence.add(Map.of("evidence_id",packet.path("evidence_id").asText(),"quote",packet.path("text").asText()));
            var automation=new LinkedHashMap<String,Object>();automation.put("action","create");automation.put("reliability","high");automation.put("significance","ordinary");automation.put("target",null);automation.put("evidence",evidence);automation.put("reason","多篇隔离资料的共同主题");
            return json.valueToTree(Map.of("candidates",List.of(),"association_candidates",List.of(),"memory_candidates",List.of(Map.of("quote",current,"claim","持续关注细胞培养研究","basis","inferred","kind","preference","reason","多日记录支持","automation",automation))));
        };
        var source=captureOn(current,"2026-10-28");assertTrue(worker.runOne());assertEquals(1,fake.calls);assertTrue(historyQueries[0]<=4);var viewed=state(source);assertEquals("used",viewed.at("/job/history_context/state").asText());assertEquals(2,viewed.at("/job/history_context/coverage/included_sources").asInt());assertEquals(2,viewed.at("/job/history_context/coverage/dated_days").asInt());assertEquals(1,db.queryForObject("SELECT count(*) FROM memory_items",Integer.class));
        var found=call(post("/api/v1/knowledge/query"),Map.of("q","持续关注细胞培养研究","types",List.of("memory"),"match","literal"),200);assertTrue(found.path("items").size()>0);
        var pinned=viewed.at("/job/history_context/items/0/reference/version").asText();String oldId=viewed.at("/job/history_context/items/0/reference/id").asText();db.update("UPDATE captures SET content='旧资料已修订',revision=revision+1 WHERE id::text=?",oldId);assertEquals(pinned,state(source).at("/job/history_context/items/0/reference/version").asText());assertEquals(1,fake.calls);
        fake.failure="CODEX_TIMEOUT";var failedSource=captureOn("细胞培养研究还有新记录。","2026-10-29");assertTrue(worker.runOne());assertEquals("prepared",state(failedSource).at("/job/history_context/state").asText());
    }
    @Test void copiesOfCurrentSourceCannotBecomeIndependentHistoryEvidence()throws Exception{
        String same="我在细胞培养研究中写实验笔记。";for(String date:List.of("2026-10-22","2026-10-25")){UUID id=UUID.randomUUID();db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,?,?,?::date,'user_supplied')",id,same,same,date);}
        enabled(8,8);fake.answer=(text,context)->{assertEquals(1,context.at("/automatic_memory/evidence").size(),context.toPrettyString());var automation=new LinkedHashMap<String,Object>();automation.put("action","create");automation.put("reliability","high");automation.put("significance","ordinary");automation.put("target",null);automation.put("evidence",List.of(Map.of("evidence_id","current","quote",same)));automation.put("reason","隔离重复资料");return json.valueToTree(Map.of("candidates",List.of(),"association_candidates",List.of(),"memory_candidates",List.of(Map.of("quote",same,"claim","持续关注细胞培养研究","basis","inferred","kind","preference","reason","隔离重复资料","automation",automation))));};
        var source=captureOn(same,"2026-10-28");assertTrue(worker.runOne());assertEquals(0,state(source).at("/job/history_context/coverage/included_sources").asInt());assertEquals("INSUFFICIENT_INDEPENDENT_EVIDENCE",state(source).at("/memory_candidates/0/automation/exception_reason").asText());assertEquals(0,db.queryForObject("SELECT count(*) FROM memory_items",Integer.class));
    }
    @Test void derivedEventAndItsCaptureCountAsOneHistoricalSource()throws Exception{
        UUID original=UUID.randomUUID(),event=UUID.randomUUID();String body="我整理了细胞培养研究笔记。";
        db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,?,?,'2026-10-26','user_supplied')",original,body,body);
        db.update("INSERT INTO daily_events(id,event_date,category,title,body,status,source_capture_id,source_capture_revision) VALUES(?,'2026-10-27','研究','细胞培养研究笔记',?,'occurred',?,1)",event,body,original);
        enabled(8,8);var source=captureOn("今天继续细胞培养研究笔记整理。","2026-10-28");assertTrue(worker.runOne());
        var evidence=fake.seen.at("/automatic_memory/evidence");assertEquals(2,evidence.size(),fake.seen.toPrettyString());assertEquals(1,state(source).at("/job/history_context/coverage/included_sources").asInt());
        String upstreamHash=RecordUnderstandingService.hash(body);assertEquals(upstreamHash,evidence.get(1).path("independent_key").asText());
    }
    @Test void distinctStructuredSourcesWithEmptyNotesDoNotShareAnIdentity()throws Exception{
        for(var entry:List.of(Map.entry("细胞培养资料甲","2026-10-26"),Map.entry("细胞培养资料乙","2026-10-27")))db.update("INSERT INTO collections(id,title,kind,notes,occurred_on) VALUES(?,?,'other','',?::date)",UUID.randomUUID(),entry.getKey(),entry.getValue());
        enabled(8,8);var source=captureOn("今天继续整理细胞培养资料。","2026-10-28");assertTrue(worker.runOne());var items=state(source).at("/job/history_context/items");assertEquals(2,items.size(),items.toString());for(var item:items)assertEquals("collection",item.at("/reference/type").asText());
    }

}
