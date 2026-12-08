package cn.djlife.understanding;

import cn.djlife.platform.ApiException;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path=","lifeos.understanding.worker-enabled=false"})
@AutoConfigureMockMvc
@Import(RecordUnderstandingIntegrationTest.FakeConfiguration.class)
class RecordUnderstandingIntegrationTest {
    static class FakeProvider implements UnderstandingProvider {
        final AtomicInteger calls=new AtomicInteger();final List<String> seenTexts=new ArrayList<>(),seenContexts=new ArrayList<>();JsonNode output;String failCode;
        public String model() { return "isolated-test-model"; }
        public JsonNode understand(String text,String context) {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(),"model call must not hold database transaction");calls.incrementAndGet();seenTexts.add(text);seenContexts.add(context);assertTrue(context.length()<=32000);
            if(failCode!=null)throw new ApiException(503,failCode,"隔离模拟失败");return output;
        }
    }
    @TestConfiguration static class FakeConfiguration { @Bean @Primary FakeProvider fakeProvider() { return new FakeProvider(); } }
    @Autowired MockMvc mvc;@Autowired JdbcTemplate db;@Autowired ObjectMapper json;
    @Autowired FakeProvider provider;@Autowired RecordUnderstandingWorker worker;@Autowired RecordUnderstandingService service;@Autowired cn.djlife.health.HealthService health;
    @BeforeEach void reset() {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        assertEquals(54339,db.queryForObject("SELECT inet_server_port()",Integer.class));
        db.execute("TRUNCATE finance_batches,manual_activities,memory_items,memory_understanding_candidates,understanding_record_links,understanding_candidates,understanding_jobs,editor_record_links,inbox_decisions,captures,journals,daily_events,finance_manual_records,collections,manictime_observations,manictime_days,health_observations,health_connections,changes,revisions,operations CASCADE");
        db.update("UPDATE health_knowledge_policy SET enabled=false");db.update("UPDATE change_clock SET value=0 WHERE id=1");db.update("UPDATE understanding_settings SET auto_enabled=false");provider.calls.set(0);provider.seenTexts.clear();provider.seenContexts.clear();provider.failCode=null;provider.output=null;
    }
    @AfterEach void resetAutomaticMode() { db.update("UPDATE understanding_settings SET auto_enabled=false");db.update("UPDATE health_knowledge_policy SET enabled=false"); }
    String key() { return UUID.randomUUID().toString(); }
    int count(String table) { return db.queryForObject("SELECT count(*) FROM "+table,Integer.class); }
    JsonNode call(MockHttpServletRequestBuilder request,Object body,String key,String revision,int status) throws Exception {
        request.contentType(MediaType.APPLICATION_JSON);if(body!=null)request.content(json.writeValueAsString(body));if(key!=null)request.header("Idempotency-Key",key);if(revision!=null)request.header("If-Match",revision);
        var response=mvc.perform(request).andReturn().getResponse();assertEquals(status,response.getStatus(),response.getContentAsString());return json.readTree(response.getContentAsString());
    }
    JsonNode capture(String text) throws Exception { return call(post("/api/v1/captures"),Map.of("content",text,"occurred_on","2026-10-01","date_basis","user_supplied"),key(),null,201).get("item"); }
    JsonNode state(String type,String id) throws Exception { return call(get("/api/v1/record-understanding/"+type+"/"+id),null,null,null,200); }
    JsonNode generate(String type,String id,long revision) throws Exception { return call(post("/api/v1/record-understanding/"+type+"/"+id+"/generate"),Map.of("source_revision",revision),key(),null,202); }
    Map<String,Object> event(String quote) { return Map.of("event_date","2026-10-01","category","生活","title","生活经历","body",quote,"status","occurred"); }
    Map<String,Object> finance() { return Map.of("event_date","2026-10-01","title","实际支付","kind","expense","amount","20.00","category","娱乐","note",""); }
    Map<String,Object> collection() { return Map.of("title","游戏","kind","game","notes","","occurred_on","2026-10-01"); }
    Map<String,Object> candidate(String quote,String classification,Object event,Object finance,Object collection) { var result=new LinkedHashMap<String,Object>();result.put("quote",quote);result.put("classification",classification);result.put("event",event);result.put("finance",finance);result.put("collection",collection);return result; }
    void output(Object... candidates) { provider.output=json.valueToTree(Map.of("candidates",List.of(candidates),"memory_candidates",List.of())); }
    Map<String,Object> selections(long revision,JsonNode... candidates) { return Map.of("source_revision",revision,"selections",Arrays.stream(candidates).map(c->Map.of("candidate_id",c.get("id").asText(),"revision",c.get("revision").asLong())).toList()); }
    Map<String,Object> memory(String quote,String claim,String kind) {return Map.of("quote",quote,"claim",claim,"kind",kind,"reason","本人明确表达，不从购买行为推断。","basis","explicit");}

    @Test void suggestedProjectRequiresConfirmationAndReusesSameTitle()throws Exception{
        String quote="计划启动隔离测试项目。",title="隔离项目建议-"+key(),id=capture(quote).path("id").asText();
        var suggestion=new LinkedHashMap<>(candidate(quote,"planned",null,null,null));suggestion.put("project_suggestion",Map.of("title",title));
        generate("capture",id,1);output(suggestion);assertTrue(worker.runOne());
        var state=state("capture",id);assertFalse(state.at("/candidates/0/confirmable").asBoolean());
        var actions=call(get("/api/v1/day-writing/2026-10-01/actions"),null,null,null,200);var proposed=actions.at("/items/0/project_suggestions/0");assertEquals(title,proposed.path("title").asText());
        assertEquals(0,db.queryForObject("SELECT count(*) FROM projects WHERE title=?",Integer.class,title));
        call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),selections(1,state.at("/candidates/0")),key(),null,409);
        assertEquals(0,count("daily_events"));assertEquals(0,count("finance_manual_records"));
        var input=Map.of("source_revision",1,"job_id",state.at("/job/id").asText(),"quote",quote,"quote_start",0,"quote_end",quote.length(),"title",title);
        String requestKey=key();var result=call(post("/api/v1/record-understanding/capture/"+id+"/project-association"),input,requestKey,null,200);assertTrue(result.path("created").asBoolean());
        var retry=call(post("/api/v1/record-understanding/capture/"+id+"/project-association"),input,key(),null,200);assertFalse(retry.path("created").asBoolean());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM projects WHERE title=?",Integer.class,title));
        assertEquals(0,call(get("/api/v1/day-writing/2026-10-01/actions"),null,null,null,200).at("/items/0/project_suggestions").size());
        call(patch("/api/v1/captures/"+id),Map.of("content","更新正文"),key(),"\"1\"",200);
        call(post("/api/v1/record-understanding/capture/"+id+"/project-association"),input,key(),null,412);
    }
    @Test void datedObservationContextIsBoundedAndPreparedUntilFakeProviderReturns()throws Exception{
        UUID connection=UUID.randomUUID();db.update("INSERT INTO health_connections(id,region,state) VALUES(?,'cn','disconnected')",connection);
        db.update("UPDATE health_knowledge_policy SET enabled=true,allow_sleep=true,allow_heart_rate=false,allow_activity=true,allow_spo2=true,allow_stress=true,allow_workouts=true");
        for(int i=0;i<7;i++){var day=java.time.LocalDate.of(2026,10,28).minusDays(i);String date=day.toString();
            health.record(connection,Map.of("metric","daily_activity","source_key","fixture:"+date,"source_payload",Map.of("fixture",date),"normalized",Map.of("at",date+"T08:00:00+08:00","source_kind","steps","steps",4000+i)));
            db.update("INSERT INTO manictime_days(activity_date,source_id,source_version,digest,total_seconds) VALUES(?,'fixture','v1',?,3600)",day,String.format("%064d",i+1));
            db.update("INSERT INTO manictime_observations(activity_date,report_id,hour_local,common_id,application,seconds) VALUES(?,1,?::timestamp,7,'隔离写作软件',3600)",day,date+" 09:00:00");
        }
        health.record(connection,Map.of("metric","sleep","source_key","fixture:sleep","source_payload",Map.of("fixture","sleep"),"normalized",Map.of("start_at","2026-10-28T00:00:00+08:00","end_at","2026-10-28T07:00:00+08:00","duration_minutes",420,"time_asleep_minutes",400,"time_awake_minutes",20,"is_nap",false)));
        health.record(connection,Map.of("metric","spo2","source_key","fixture:spo2","source_payload",Map.of("fixture","spo2"),"normalized",Map.of("at","2026-10-28T08:00:00+08:00","spo2_pct",97)));
        health.record(connection,Map.of("metric","stress","source_key","fixture:stress","source_payload",Map.of("fixture","stress"),"normalized",Map.of("at","2026-10-28T08:01:00+08:00","score",0)));
        health.record(connection,Map.of("metric","workouts","source_key","fixture:workout","source_payload",Map.of("fixture","workout"),"normalized",Map.of("start_at","2026-10-28T09:00:00+08:00","end_at","2026-10-28T09:15:00+08:00","duration_minutes",15,"activity_type","walking")));
        var source=call(post("/api/v1/captures"),Map.of("content","这周我记录了自己的安排。","occurred_on","2026-10-28","date_basis","user_supplied"),key(),null,201).path("item");String id=source.path("id").asText();generate("capture",id,1);
        provider.failCode="CODEX_TIMEOUT";assertTrue(worker.runOne());var failed=state("capture",id).path("job");assertEquals("failed",failed.path("status").asText());assertEquals("prepared",failed.at("/observation_context/state").asText());var first=json.readTree(provider.seenContexts.get(0)).path("observation_context");assertEquals("2026-10-22",first.path("from").asText());assertEquals("2026-10-28",first.path("to").asText());assertEquals(7,first.at("/coverage/candidates/health_day").asInt());assertEquals(7,first.at("/coverage/candidates/manictime").asInt());assertEquals("2026-10-28",first.at("/items/0/date").asText());assertTrue(first.path("items").size()>0);assertTrue(first.toString().length()<=4000);String mainDay=first.at("/items/0/excerpt").asText();assertTrue(mainDay.contains("睡眠 400分钟"),mainDay);assertTrue(mainDay.contains("血氧均值 97%"),mainDay);assertTrue(mainDay.contains("设备压力均分 0"),mainDay);assertTrue(mainDay.contains("walking"),mainDay);assertFalse(mainDay.contains("心率"),mainDay);assertFalse(mainDay.contains("fixture"),mainDay);
        provider.failCode=null;provider.output=json.valueToTree(Map.of("candidates",List.of(),"memory_candidates",List.of()));generate("capture",id,1);assertTrue(worker.runOne());var used=state("capture",id).path("job");assertEquals("succeeded",used.path("status").asText());assertEquals("used",used.at("/observation_context/state").asText());assertEquals(2,provider.calls.get());
        db.update("UPDATE health_knowledge_policy SET enabled=false");var closed=call(post("/api/v1/captures"),Map.of("content","另一篇隔离记录。","occurred_on","2026-10-28","date_basis","user_supplied"),key(),null,201).path("item");generate("capture",closed.path("id").asText(),1);assertTrue(worker.runOne());var privateContext=json.readTree(provider.seenContexts.get(2)).path("observation_context");assertEquals("not_authorized",privateContext.at("/coverage/unavailable/health_day").asText());for(var item:privateContext.path("items"))assertNotEquals("health_day",item.at("/reference/type").asText());
        var undated=call(post("/api/v1/captures"),Map.of("content","没有日期的隔离记录。"),key(),null,201).path("item");generate("capture",undated.path("id").asText(),1);assertTrue(worker.runOne());assertTrue(state("capture",undated.path("id").asText()).at("/job/observation_context").isNull());assertFalse(json.readTree(provider.seenContexts.get(3)).has("observation_context"));
    }
    @Test void longRecordKeepsObservationSnapshotOnChunkAndMarksOnlyPersistedOutputUsed()throws Exception{
        db.update("INSERT INTO manictime_days(activity_date,source_id,source_version,digest,total_seconds) VALUES('2026-10-28','fixture','v1',repeat('a',64),900)");
        db.update("INSERT INTO manictime_observations(activity_date,report_id,hour_local,common_id,application,seconds) VALUES('2026-10-28',1,'2026-10-28 09:00:00',7,'隔离写作软件',900)");
        String id=call(post("/api/v1/captures"),Map.of("content","隔离长文。".repeat(3000),"occurred_on","2026-10-28","date_basis","user_supplied"),key(),null,201).at("/item/id").asText();
        generate("capture",id,1);provider.failCode="CODEX_TIMEOUT";assertTrue(worker.runOne());var prepared=state("capture",id);assertTrue(prepared.path("chunks").size()>0);assertEquals("prepared",prepared.at("/chunks/0/observation_context/state").asText());assertTrue(prepared.at("/job/observation_context").isNull());assertTrue(provider.seenContexts.get(0).contains("前台观测"));
        provider.failCode=null;provider.output=json.valueToTree(Map.of("candidates",List.of(),"memory_candidates",List.of()));call(post("/api/v1/record-understanding/capture/"+id+"/generate"),Map.of("source_revision",1,"call_budget",1),key(),null,202);assertTrue(worker.runOne());var used=state("capture",id);assertEquals("used",used.at("/chunks/0/observation_context/state").asText());assertEquals("succeeded",used.at("/chunks/0/status").asText());assertTrue(used.at("/job/observation_context").isNull());
    }
    void memoryOutput(List<?> records,List<?> memories) {provider.output=json.valueToTree(Map.of("candidates",records,"memory_candidates",memories));}
    Map<String,Object> memorySelections(long revision,JsonNode ready,String action) {return Map.of("source_revision",revision,"selections",List.of(),"memory_selections",java.util.stream.StreamSupport.stream(ready.path("memory_candidates").spliterator(),false).map(c->Map.of("candidate_id",c.path("id").asText(),"revision",c.path("revision").asLong(),"action",action)).toList());}

    @Test void defaultsOffManualJobsCacheVersionAndConfirmCompositeWithoutChangingProse() throws Exception {
        String quote="花20元买了游戏。";JsonNode source=capture(quote);String id=source.get("id").asText();
        assertFalse(call(get("/api/v1/record-understanding/settings"),null,null,null,200).path("auto_enabled").asBoolean());assertEquals(0,count("understanding_jobs"));
        var first=generate("capture",id,1);assertEquals(first.at("/job/id"),generate("capture",id,1).at("/job/id"));assertEquals(1,count("understanding_jobs"));
        output(candidate(quote,"occurred",event(quote),finance(),collection()));assertTrue(worker.runOne());assertEquals(1,provider.calls.get());
        var ready=state("capture",id);assertEquals("succeeded",ready.at("/job/status").asText());assertTrue(ready.at("/candidates/0/confirmable").asBoolean());
        String operation=key();var payload=selections(1,ready.at("/candidates/0"));var accepted=call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),payload,operation,null,200);
        assertEquals(3,accepted.at("/receipts/0/targets").size());assertEquals(1,count("daily_events"));assertEquals(1,count("collections"));assertEquals(1,count("finance_manual_records"));assertEquals(1,count("record_links"));assertEquals(3,count("understanding_record_links"));
        JsonNode persisted=call(get("/api/v1/captures/"+id),null,null,null,200).get("item");assertEquals(source.get("content"),persisted.get("content"));assertEquals(1,persisted.get("revision").asLong());
        assertEquals(accepted,call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),payload,operation,null,200));
        call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),payload,key(),null,200);assertEquals(1,count("finance_manual_records"));generate("capture",id,1);assertFalse(worker.runOne());assertEquals(1,provider.calls.get());
        var day=call(get("/api/v1/context/day").param("date","2026-10-01"),null,null,null,200);assertTrue(day.path("evidence").toString().contains("daily_event"));assertTrue(day.path("evidence").toString().contains(id));assertTrue(day.path("evidence").toString().contains("source_review_state"));
    }
    @Test void automaticModeQueuesOnlyNewSavesAndCancellationCanBeRequestedManually() throws Exception {
        var old=capture("旧记录。");call(put("/api/v1/record-understanding/settings"),Map.of("auto_enabled",true),key(),null,200);assertEquals(0,count("understanding_jobs"));
        String quote="今天散步。";var source=capture(quote);String id=source.get("id").asText();assertEquals("queued",state("capture",id).at("/job/status").asText());
        call(put("/api/v1/record-understanding/settings"),Map.of("auto_enabled",false),key(),null,200);assertEquals("cancelled",state("capture",id).at("/job/status").asText());assertFalse(worker.runOne());
        generate("capture",id,1);assertEquals("manual",db.queryForObject("SELECT trigger_type FROM understanding_jobs",String.class));output(candidate(quote,"occurred",event(quote),null,null));assertTrue(worker.runOne());assertTrue(state("capture",old.path("id").asText()).get("job").isNull());
    }
    @Test void editedSourceInvalidatesBothInflightResultAndOldConfirmation() throws Exception {
        String quote="今天散步。";var source=capture(quote);String id=source.path("id").asText();generate("capture",id,1);var claimed=service.claim();output(candidate(quote,"occurred",event(quote),null,null));
        call(patch("/api/v1/captures/"+id),Map.of("content","修正后的正文。"),key(),"\"1\"",200);service.complete(UUID.fromString(claimed.get("id").toString()),UUID.fromString(claimed.get("lease_token").toString()),provider.output);
        assertEquals("stale",state("capture",id).at("/job/status").asText());assertEquals(0,count("understanding_candidates"));
        generate("capture",id,2);output(candidate("修正后的正文。","occurred",event("修正后的正文。"),null,null));worker.runOne();var candidate=state("capture",id).at("/candidates/0");call(patch("/api/v1/captures/"+id),Map.of("content","第三版。"),key(),"\"2\"",200);
        call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),selections(2,candidate),key(),null,412);assertEquals(0,count("daily_events"));
    }
    @Test void journalEventsKeepSourceRevisionInDayRangeAndMemoryBoundaries() throws Exception {
        String quote="今天去散步。";var journal=call(put("/api/v1/journals/2026-10-01"),Map.of("body",quote),key(),"\"0\"",200).get("item");String id=journal.path("id").asText();generate("journal",id,1);output(candidate(quote,"occurred",event(quote),null,null));worker.runOne();
        var confirmed=call(post("/api/v1/record-understanding/journal/"+id+"/confirm"),selections(1,state("journal",id).at("/candidates/0")),key(),null,200);String eventId=confirmed.at("/receipts/0/targets/0/id").asText();
        var read=call(get("/api/v1/daily-events/"+eventId),null,null,null,200);assertEquals(id,read.at("/item/source_journal_id").asText());assertEquals("current",read.at("/item/source_review_state").asText());
        call(post("/api/v1/memories"),Map.of("claim","当日散步经历","kind","experience","source_type","daily_event","source_id",eventId,"expected_source_revision",1),key(),null,201);
        var context=call(get("/api/v1/range-analyses/context").param("from","2026-10-01").param("to","2026-10-01"),null,null,null,200);assertTrue(context.path("context_text").asText().contains("来源日记 "+id+"@1"));
        call(put("/api/v1/journals/2026-10-01"),Map.of("body","修正日记。"),key(),"\"1\"",200);assertEquals("changed",call(get("/api/v1/daily-events/"+eventId),null,null,null,200).at("/item/source_review_state").asText());assertEquals("upstream_changed",call(get("/api/v1/memories"),null,null,null,200).at("/items/0/source_review_state").asText());
        call(post("/api/v1/memories"),Map.of("claim","不应直接采纳","kind","experience","source_type","daily_event","source_id",eventId),key(),null,409);
    }
    @Test void inputLimitIsExplicitAndProviderRetriesAreBoundedWithoutModelFactWrites() throws Exception {
        var oversized=capture("长".repeat(12001));assertEquals(2,call(get("/api/v1/record-understanding/capture/"+oversized.path("id").asText()+"/plan?source_revision=1"),null,null,null,200).path("chunk_count").asInt());assertEquals(0,count("understanding_jobs"));
        call(put("/api/v1/record-understanding/settings"),Map.of("auto_enabled",true),key(),null,200);var auto=capture("长".repeat(12001));assertEquals("paused",state("capture",auto.path("id").asText()).at("/job/status").asText());assertEquals("LONG_RECORD_AUTH_REQUIRED",state("capture",auto.path("id").asText()).at("/job/error_code").asText());call(put("/api/v1/record-understanding/settings"),Map.of("auto_enabled",false),key(),null,200);
        var source=capture("短正文。");String id=source.path("id").asText();generate("capture",id,1);provider.failCode="CODEX_TIMEOUT";worker.runOne();assertEquals("failed",state("capture",id).at("/job/status").asText());generate("capture",id,1);worker.runOne();call(post("/api/v1/record-understanding/capture/"+id+"/generate"),Map.of("source_revision",1),key(),null,409);assertEquals(2,provider.calls.get());assertEquals(0,count("daily_events"));assertEquals(0,count("finance_manual_records"));
    }
    @Test void invalidModelQuoteRollsBackCandidatesAndMultilineEvidenceIsAccepted() throws Exception {
        String quote="第一行\n第二行。";var source=capture(quote);String id=source.path("id").asText();generate("capture",id,1);output(candidate("不存在的原文。","occurred",event("不存在的原文。"),null,null));worker.runOne();assertEquals("failed",state("capture",id).at("/job/status").asText());assertEquals(0,count("understanding_candidates"));
        generate("capture",id,1);output(candidate(quote,"occurred",event(quote),null,null));worker.runOne();var ready=state("capture",id);assertEquals(quote,ready.at("/candidates/0/quote").asText());assertEquals(quote.length(),ready.at("/candidates/0/quote_end").asInt());assertTrue(ready.at("/candidates/0/confirmable").asBoolean());
    }
    @Test void plansNegationAndUncertaintyStayUnconfirmableInConcentratedInbox() throws Exception {
        String[] quotes={"计划明天买游戏。","没有买游戏。","可能买过游戏。"};String missing="确实去散步了，但日期忘记了。";var source=capture(String.join("",quotes)+missing);String id=source.path("id").asText();generate("capture",id,1);output(candidate(quotes[0],"planned",event(quotes[0]),finance(),null),candidate(quotes[1],"negated",event(quotes[1]),finance(),null),candidate(quotes[2],"uncertain",event(quotes[2]),finance(),null),candidate(missing,"occurred",json.createObjectNode().putNull("event_date").put("category","生活").put("title","散步").put("body",missing).put("status","occurred"),null,null));worker.runOne();var ready=state("capture",id);
        for(JsonNode candidate:ready.get("candidates")) { assertFalse(candidate.path("confirmable").asBoolean());call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),selections(1,candidate),key(),null,409); }
        var inbox=call(get("/api/v1/review-inbox").param("kind","understanding"),null,null,null,200);assertEquals(4,ready.path("candidates").size());assertEquals(1,inbox.path("total").asInt());assertEquals("occurred",inbox.at("/items/0/classification").asText());assertEquals(id,inbox.at("/items/0/source_id").asText());JsonNode attention=inbox.at("/items/0");
        call(post("/api/v1/review-inbox/decisions"),Map.of("action","dismiss","items",List.of(Map.of("kind","understanding","id",attention.get("id").asText(),"review_token",attention.get("review_token").asText()))),key(),null,200);assertEquals(0,call(get("/api/v1/review-inbox").param("kind","understanding"),null,null,null,200).path("total").asInt());assertEquals(0,count("daily_events"));
    }
    @Test void oneParagraphTwoEventsOnlyTaggedSentenceUsesExistingFinanceAndCollection() throws Exception {
        String first="花20元买了游戏。",second="花20元吃了晚饭。",ref=key();
        var document=Map.of("type","doc","content",List.of(Map.of("type","paragraph","content",List.of(Map.of("type","text","text",first),Map.of("type","lifeReference","attrs",Map.of("refId",ref,"label","已登记","targets",List.of())),Map.of("type","text","text",second)))));
        var capture=call(post("/api/v1/captures"),Map.of("content",first+"〔已登记〕"+second,"occurred_on","2026-10-01","date_basis","user_supplied","content_doc",document,"reference_operations",List.of(Map.of("ref_id",ref,"finance",Map.of("mode","create","input",finance()),"collection",Map.of("mode","create","input",collection())))),key(),null,201).get("item");String id=capture.path("id").asText();
        generate("capture",id,1);output(candidate(first,"occurred",event(first),finance(),collection()),candidate(second,"occurred",event(second),finance(),null));worker.runOne();var ready=state("capture",id);assertTrue(ready.at("/candidates/0/proposal/finance").isNull());assertEquals(2,ready.at("/candidates/0/existing_targets").size());assertTrue(ready.at("/candidates/1/proposal/finance").isObject());assertEquals(0,ready.at("/candidates/1/existing_targets").size());
        var accepted=call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),selections(1,ready.at("/candidates/0"),ready.at("/candidates/1")),key(),null,200);assertEquals(2,count("finance_manual_records"));assertEquals(1,count("collections"));assertEquals(2,count("daily_events"));assertEquals(3,accepted.at("/receipts/0/targets").size());
    }
    @Test void overlappingQuotesCannotCreateDuplicateClassesAndInvalidConfirmationIsAtomic() throws Exception {
        String text="今天花20元买了游戏。";var source=capture(text);String id=source.path("id").asText();generate("capture",id,1);output(candidate("花20元买了游戏。","occurred",event(text),finance(),collection()),candidate(text,"occurred",event(text),finance(),collection()));worker.runOne();var ready=state("capture",id);
        call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),selections(1,ready.at("/candidates/0"),ready.at("/candidates/1")),key(),null,409);assertEquals(0,count("finance_manual_records"));assertEquals(0,count("collections"));assertEquals(0,count("daily_events"));
        JsonNode selected=ready.at("/candidates/0");var invalid=json.readTree(selected.get("proposal").toString());((com.fasterxml.jackson.databind.node.ObjectNode)invalid.get("collection")).put("kind","not-a-category");call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),Map.of("source_revision",1,"selections",List.of(Map.of("candidate_id",selected.path("id").asText(),"revision",1,"proposal",invalid))),key(),null,400);assertEquals(0,count("daily_events"));assertEquals(0,count("collections"));assertEquals(0,count("finance_manual_records"));
    }
    @Test void oneModelCallProducesCompositeFactsAndExplicitMemoryWithAtomicRetry() throws Exception {
        String buy="今天花20元买了游戏。",preference="这两个月我一直更喜欢回合制策略游戏。",help="以后帮助我请先给中文简短步骤。",text=buy+preference+help+"我还没开始玩。";
        String id=capture(text).path("id").asText();generate("capture",id,1);memoryOutput(List.of(candidate(buy,"occurred",event(buy),finance(),collection())),List.of(memory(preference,preference,"preference"),memory(help,help,"preference")));assertTrue(worker.runOne());assertEquals(1,provider.calls.get());var ready=state("capture",id);assertTrue(ready.at("/job/memory_supported").asBoolean());assertEquals(2,ready.path("memory_candidates").size());assertEquals(0,count("memory_items"));
        var payload=new LinkedHashMap<String,Object>(memorySelections(1,ready,"accept"));payload.put("selections",selections(1,ready.at("/candidates/0")).get("selections"));String frozen=key();var saved=call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),payload,frozen,null,200);assertEquals(2,saved.path("memory_receipts").size());assertEquals(2,count("memory_items"));assertEquals(1,count("finance_manual_records"));assertEquals(1,count("collections"));assertEquals(1,count("daily_events"));assertEquals(0,count("manual_activities"));assertEquals(text,db.queryForObject("SELECT content FROM captures WHERE id=?",String.class,UUID.fromString(id)));
        assertEquals("understanding_confirmed",saved.at("/memory_receipts/0/target/item/origin").asText());call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),payload,frozen,null,200);call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),payload,key(),null,200);assertEquals(2,count("memory_items"));payload.put("source_revision",2);call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),payload,frozen,null,409);
    }
    @Test void futureHelpMemoryNeedsNoEventDateAndRejectHasDurableReceipt() throws Exception {
        String quote="以后请用中文分步骤帮助我。";String id=call(post("/api/v1/captures"),Map.of("content",quote),key(),null,201).at("/item/id").asText();generate("capture",id,1);memoryOutput(List.of(),List.of(memory(quote,quote,"preference")));worker.runOne();var ready=state("capture",id);assertTrue(ready.at("/source/date").isNull());assertTrue(ready.at("/memory_candidates/0/confirmable").asBoolean());
        var inbox=call(get("/api/v1/review-inbox?kind=understanding"),null,null,null,200);assertTrue(inbox.toString().contains("\"candidate_kind\":\"memory\""));var payload=memorySelections(1,ready,"reject");String frozen=key();var rejected=call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),payload,frozen,null,200);assertEquals("rejected",rejected.at("/memory_receipts/0/status").asText());assertTrue(rejected.at("/memory_receipts/0/target").isNull());call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),payload,frozen,null,200);call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),payload,key(),null,200);assertEquals(0,count("memory_items"));assertEquals(0,count("daily_events"));
        call(patch("/api/v1/captures/"+id),Map.of("content",quote+"今天补充。"),key(),"\"1\"",200);generate("capture",id,2);worker.runOne();var next=state("capture",id);var accepted=call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),memorySelections(2,next,"accept"),key(),null,200);assertEquals(1,count("memory_items"));assertTrue(accepted.at("/memory_receipts/0/target/item/source_date").isNull());
    }
    @Test void exactCurrentManualMemoryIsReusedAndStaleExactMemoryBlocksDuplicate() throws Exception {
        String quote="我一直喜欢策略游戏。";String first=capture(quote).path("id").asText();var manual=call(post("/api/v1/memories"),Map.of("claim",quote,"kind","preference","source_type","capture","source_id",first,"expected_source_revision",1),key(),null,201).path("item");String second=capture(quote).path("id").asText();generate("capture",second,1);memoryOutput(List.of(),List.of(memory(quote,quote,"preference")));worker.runOne();var ready=state("capture",second);var reused=call(post("/api/v1/record-understanding/capture/"+second+"/confirm"),memorySelections(1,ready,"accept"),key(),null,200);assertEquals(manual.path("id").asText(),reused.at("/memory_receipts/0/target/id").asText());assertFalse(reused.at("/memory_receipts/0/created").asBoolean());assertEquals("manual",reused.at("/memory_receipts/0/target/item/origin").asText());assertEquals(1,count("memory_items"));
        call(patch("/api/v1/captures/"+first),Map.of("content","更正后的认识。"),key(),"\"1\"",200);String third=capture(quote).path("id").asText();generate("capture",third,1);memoryOutput(List.of(candidate(quote,"occurred",event(quote),finance(),null)),List.of(memory(quote,quote,"preference")));worker.runOne();var blocked=state("capture",third);assertFalse(blocked.at("/memory_candidates/0/confirmable").asBoolean());assertEquals("changed",blocked.at("/memory_candidates/0/existing_memory/source_review_state").asText());var payload=new LinkedHashMap<String,Object>(memorySelections(1,blocked,"accept"));payload.put("selections",selections(1,blocked.at("/candidates/0")).get("selections"));call(post("/api/v1/record-understanding/capture/"+third+"/confirm"),payload,key(),null,409);assertEquals(1,count("memory_items"));assertEquals(0,count("finance_manual_records"));assertEquals(0,count("daily_events"));
    }
    @Test void sourceChangesInvalidateConfirmationThenManualCorrectionPreservesHistory() throws Exception {
        String quote="我希望帮助时先给简短步骤。",id=capture(quote).path("id").asText();generate("capture",id,1);memoryOutput(List.of(),List.of(memory(quote,quote,"preference")));worker.runOne();var ready=state("capture",id);var saved=call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),memorySelections(1,ready,"accept"),key(),null,200);String memoryId=saved.at("/memory_receipts/0/target/id").asText();
        call(patch("/api/v1/captures/"+id),Map.of("content","现在请先详细解释。"),key(),"\"1\"",200);assertTrue(state("capture",id).at("/memory_candidates/0/stale").asBoolean());call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),memorySelections(1,ready,"accept"),key(),null,412);var context=call(get("/api/v1/memories/context"),null,null,null,200);assertEquals(0,context.path("items").size());
        var input=Map.of("claim","现在请先详细解释。","kind","preference","source_type","capture","source_id",id,"expected_source_revision",2);var edited=call(patch("/api/v1/memories/"+memoryId),input,key(),"\"1\"",200);assertEquals("manual",edited.at("/item/origin").asText());assertEquals("current",edited.at("/item/source_review_state").asText());assertTrue(edited.at("/item/evidence_quote").isNull());var history=call(get("/api/v1/history/memory_item/"+memoryId),null,null,null,200);assertTrue(history.toString().contains("understanding_confirmed"));call(post("/api/v1/memories/"+memoryId+"/retire"),null,key(),"\"2\"",200);assertFalse(state("capture",id).at("/memory_receipts/0/target/available").asBoolean());
    }
    @Test void legacySuccessfulSchemaIsCachedAndExplicitFailedRetryUpgrades() throws Exception {
        String quote="散步。",id=capture(quote).path("id").asText();generate("capture",id,1);db.update("UPDATE understanding_jobs SET schema_version=1");provider.output=json.valueToTree(Map.of("candidates",List.of()));worker.runOne();var old=generate("capture",id,1);assertFalse(old.at("/job/memory_supported").asBoolean());assertEquals(1,provider.calls.get());assertFalse(worker.runOne());
        String next=capture("我希望中文帮助。").path("id").asText();generate("capture",next,1);db.update("UPDATE understanding_jobs SET schema_version=1 WHERE source_id=?",UUID.fromString(next));provider.failCode="CODEX_FAILED";worker.runOne();provider.failCode=null;var retry=generate("capture",next,1);assertTrue(retry.at("/job/memory_supported").asBoolean());memoryOutput(List.of(),List.of(memory("我希望中文帮助。","我希望中文帮助。","preference")));worker.runOne();assertEquals(1,state("capture",next).path("memory_candidates").size());
    }
    @Test void schemaTwoMissingMemoryArrayAndNonliteralMemoryCannotBecomeFacts() throws Exception {
        String quote="今天买了游戏。",id=capture(quote).path("id").asText();generate("capture",id,1);provider.output=json.valueToTree(Map.of("candidates",List.of()));worker.runOne();assertEquals("failed",state("capture",id).at("/job/status").asText());assertEquals(0,count("memory_items"));assertNotNull(db.queryForObject("SELECT output_json FROM understanding_jobs",String.class));
        String second=capture("我一直喜欢棋类。").path("id").asText();generate("capture",second,1);memoryOutput(List.of(),List.of(memory("不存在的原文","我喜欢所有游戏。","preference")));worker.runOne();assertEquals("failed",state("capture",second).at("/job/status").asText());assertEquals(0,count("memory_understanding_candidates"));assertEquals(0,count("memory_items"));
        String third=capture(quote).path("id").asText();generate("capture",third,1);output(candidate(quote,"occurred",event(quote),finance(),collection()));worker.runOne();var ready=state("capture",third);assertEquals(0,ready.path("memory_candidates").size());call(post("/api/v1/record-understanding/capture/"+third+"/confirm"),selections(1,ready.at("/candidates/0")),key(),null,200);assertEquals(0,count("memory_items"));
    }
    @Test void dayActionsOfferExistingMoneyCandidateAndConfirmExactlyOnce() throws Exception {
        String quote="午餐花了20元。";var source=capture(quote);String id=source.path("id").asText();
        generate("capture",id,1);output(candidate(quote,"occurred",null,finance(),null));assertTrue(worker.runOne());
        var actions=call(get("/api/v1/day-writing/2026-10-01/actions"),null,null,null,200);var item=actions.at("/items/0");
        assertEquals(id,item.path("source_id").asText());assertEquals(1,item.path("source_revision").asInt());assertEquals("succeeded",item.at("/job/status").asText());
        var money=item.at("/money_candidates/0");assertEquals("20.00",money.at("/proposal/finance/amount").asText());assertTrue(money.path("confirmable").asBoolean());assertFalse(item.has("memory_candidates"));
        String operation=key();call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),selections(1,money),operation,null,200);call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),selections(1,money),operation,null,200);
        assertEquals(1,count("finance_manual_records"));assertEquals(quote,call(get("/api/v1/captures/"+id),null,null,null,200).at("/item/content").asText());
        assertEquals(0,call(get("/api/v1/day-writing/2026-10-01/actions"),null,null,null,200).at("/items/0/money_candidates").size());
        var day=call(get("/api/v1/context/day?date=2026-10-01"),null,null,null,200);assertTrue(day.path("evidence").toString().contains("finance_manual_record"));
    }

    @Test void explicitProjectCreationUsesRealJobSpanAndPreventsDuplicatesAndRevival() throws Exception {
        String title="全新项目"+key();String quote="今天推进新项目。";var source=capture(quote);String id=source.path("id").asText();String url="/api/v1/record-understanding/capture/"+id+"/project-association";
        call(post(url),Map.of("source_revision",1,"job_id",key(),"quote_start",0,"quote_end",quote.length(),"quote",quote,"title","未完成项目"),key(),null,404);
        assertEquals(0,db.queryForObject("SELECT count(*) FROM projects WHERE title='未完成项目'",Integer.class));
        generate("capture",id,1);output(candidate(quote,"occurred",null,null,null));assertTrue(worker.runOne());var state=state("capture",id);String job=state.at("/job/id").asText();
        var input=Map.of("source_revision",1,"job_id",job,"quote_start",0,"quote_end",quote.length(),"quote",quote,"title",title);String operation=key();
        var first=call(post(url),input,operation,null,200);assertTrue(first.path("created").asBoolean());assertEquals("accepted",first.at("/item/status").asText());assertEquals("manual",first.at("/item/binding_origin").asText());assertEquals("human",first.at("/item/acceptance_origin").asText());
        String project=first.at("/project/id").asText(),association=first.at("/item/id").asText();assertEquals(project,call(post(url),input,operation,null,200).at("/project/id").asText());
        var second=call(post(url),input,key(),null,200);assertFalse(second.path("created").asBoolean());assertEquals(association,second.at("/item/id").asText());assertEquals(1,db.queryForObject("SELECT count(*) FROM projects WHERE title=?",Integer.class,title));
         Map<String,Object> explicitExisting=new LinkedHashMap<>(input);
         explicitExisting.put("mode","existing");explicitExisting.put("project_id",project);explicitExisting.put("project_version",first.at("/project/version").asText());
         var chosen=call(post(url),explicitExisting,key(),null,200);
         assertFalse(chosen.path("created").asBoolean());assertEquals(project,chosen.at("/project/id").asText());assertEquals(association,chosen.at("/item/id").asText());
         Map<String,Object> changedVersion=new LinkedHashMap<>(explicitExisting);changedVersion.put("project_version","999");
         call(post(url),changedVersion,key(),null,409);
         Map<String,Object> strictNew=new LinkedHashMap<>(input);strictNew.put("mode","new");
         call(post(url),strictNew,key(),null,409);
         assertEquals(1,db.queryForObject("SELECT count(*) FROM projects WHERE title=?",Integer.class,title));
        var actions=call(get("/api/v1/day-writing/2026-10-01/actions"),null,null,null,200);assertEquals(project,actions.at("/items/0/project_associations/0/target/id").asText());
        assertEquals(quote,call(get("/api/v1/captures/"+id),null,null,null,200).at("/item/content").asText());assertEquals(1,call(get("/api/v1/captures/"+id),null,null,null,200).at("/item/revision").asInt());
        call(post("/api/v1/record-associations/"+association+"/revoke"),Map.of("reason","不再关联"),key(),"\"1\"",200);call(post(url),input,key(),null,409);
        call(post(url),Map.of("source_revision",1,"job_id",job,"quote_start",0,"quote_end",2,"quote","错误","title","不应创建"),key(),null,412);assertEquals(0,db.queryForObject("SELECT count(*) FROM projects WHERE title='不应创建'",Integer.class));
    }

    @Test void dayActionsCanReferenceExistingFinanceWithoutSecondEntry() throws Exception {
        UUID existing=UUID.randomUUID();db.update("INSERT INTO finance_manual_records(id,event_date,title,kind,amount) VALUES(?,'2026-10-01','午餐','expense',20.00)",existing);
        String quote="午餐花了20元。";var source=capture(quote);String id=source.path("id").asText();generate("capture",id,1);
        var association=Map.of("quote",quote,"reason","相同金额和日期，需本人核对","target_type","finance_manual_record","target_id",existing.toString(),"target_version","1","fact_slot","finance");
        provider.output=json.valueToTree(Map.of("candidates",List.of(candidate(quote,"occurred",null,null,null)),"memory_candidates",List.of(),"association_candidates",List.of(association)));
        assertTrue(worker.runOne());var actions=call(get("/api/v1/day-writing/2026-10-01/actions"),null,null,null,200);var reference=actions.at("/items/0/finance_references/0");
        assertEquals(existing.toString(),reference.at("/target/id").asText());assertTrue(reference.path("confirmable").asBoolean(),actions.toString());
        var payload=Map.of("source_revision",1,"selections",List.of(),"association_selections",List.of(Map.of("candidate_id",reference.path("id").asText(),"revision",reference.path("revision").asLong(),"action","accept")));
        String op=key();call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),payload,op,null,200);call(post("/api/v1/record-understanding/capture/"+id+"/confirm"),payload,op,null,200);
        assertEquals(1,count("finance_manual_records"));var after=call(get("/api/v1/day-writing/2026-10-01/actions"),null,null,null,200);assertEquals("accepted",after.at("/items/0/finance_references/0/status").asText());
        assertEquals(0,after.at("/items/0/money_candidates").size());assertEquals(quote,call(get("/api/v1/captures/"+id),null,null,null,200).at("/item/content").asText());
    }

}
