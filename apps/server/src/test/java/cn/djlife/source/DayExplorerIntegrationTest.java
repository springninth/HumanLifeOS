package cn.djlife.source;

import cn.djlife.ai.TestAiCatalog;
import cn.djlife.health.HealthService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** All writes are synthetic fixtures guarded to the isolated lifeos_test database. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,properties={
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test",
    "lifeos.health.worker-enabled=false","lifeos.understanding.worker-enabled=false",
    "lifeos.knowledge.semantic-worker-enabled=false","lifeos.vault-path="})
@AutoConfigureMockMvc
@Import(TestAiCatalog.class)
class DayExplorerIntegrationTest {
    @MockitoSpyBean JdbcTemplate db;@Autowired MockMvc mvc;@Autowired ObjectMapper json;@Autowired HealthService health;
    @BeforeEach void reset(){
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        assertEquals(54339,db.queryForObject("SELECT inet_server_port()",Integer.class));
        db.execute("TRUNCATE health_observations,health_sync_runs,health_qr_sessions,health_connections,manictime_observations,manictime_days,finance_groups,finance_batches,finance_manual_records,collection_images,collections,source_documents,daily_events,journals,captures CASCADE");
    }
    private JsonNode read(String url,int status)throws Exception{
        var response=mvc.perform(get(url)).andReturn().getResponse();
        assertEquals(status,response.getStatus(),response.getContentAsString());
        return json.readTree(response.getContentAsString());
    }
    private Map<String,Object> healthRecord(String metric,String key,String at,Map<String,Object> normalized){
        var out=new LinkedHashMap<String,Object>();
        out.put("metric",metric);out.put("source_key",key);out.put("identity_basis","provider_time");
        out.put("source_schema_version","synthetic-v1");out.put("source_payload",Map.of("sid","fixture","value",Map.of("synthetic",true)));
        out.put("normalized",normalized);out.put("source_time",1);out.put("zone_offset",28800);
        out.put("zone_name","Asia/Shanghai");out.put("collected_at",at);return out;
    }
    @Test void railSelectionAndStatsUseExistingSourcesAndKeepMissingValuesNull()throws Exception{
        UUID first=UUID.randomUUID(),second=UUID.randomUUID(),collection=UUID.randomUUID(),image=UUID.randomUUID(),connection=UUID.randomUUID();
        db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,?,?,?,'user_supplied')",
            first,"当天原文片段一","当天原文片段一",java.time.LocalDate.parse("2026-10-26"));
        db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,?,?,?,'user_supplied')",
            second,"当天原文片段二","当天原文片段二",java.time.LocalDate.parse("2026-10-27"));
        db.update("INSERT INTO collections(id,title,kind,occurred_on) VALUES(?,?,'photo',?)",collection,"真实上传图片",java.time.LocalDate.parse("2026-10-26"));
        db.update("INSERT INTO collection_images(id,collection_id,filename,content_type,content,bytes,sha256) VALUES(?,?,?,'image/png',?,?,?)",
            image,collection,"fixture.png",new byte[]{1,2,3},3,"0".repeat(64));
        db.update("INSERT INTO finance_manual_records(id,event_date,title,kind,amount) VALUES(?,?,'合成支出','expense',12.50)",
            UUID.randomUUID(),java.time.LocalDate.parse("2026-10-26"));
        db.update("INSERT INTO manictime_days(activity_date,source_id,source_version,digest,total_seconds) VALUES(?,'fixture','v1',?,3600)",
            java.time.LocalDate.parse("2026-10-26"),"1".repeat(64));
        db.update("INSERT INTO health_connections(id,region,state) VALUES(?,'cn','disconnected')",connection);
        String at="2026-10-26T08:00:00+08:00";
        health.record(connection,healthRecord("daily_activity","steps:fixture",at,
            Map.of("at",at,"source_kind","steps","steps",1000,"distance_m",800,"step_calories_kcal",20)));
        health.record(connection,healthRecord("sleep","sleep:fixture","2026-10-27T07:00:00+08:00",
            Map.of("start_at","2026-10-27T01:00:00+08:00","end_at","2026-10-27T07:00:00+08:00",
                "duration_minutes",360,"time_asleep_minutes",340,"time_awake_minutes",20)));
        JsonNode view=read("/api/v1/day-explorer?from=2026-10-26&to=2026-10-27&selected_from=2026-10-26&selected_to=2026-10-27&limit=1",200);
        assertEquals(2,view.at("/rail/days").size());
        assertEquals(first.toString(),view.at("/rail/days/0/summary/reference").asText().split(":")[1].split("@")[0]);
        assertEquals(image.toString(),view.at("/rail/days/0/cover/image_id").asText());
        assertEquals(1000,view.at("/rail/days/0/health/steps").asInt());
        assertTrue(view.at("/rail/days/0/health/sleep_minutes").isNull());
        assertEquals(340,view.at("/rail/days/1/health/sleep_minutes").asInt());
        assertEquals(3600,view.at("/stats/computer/total_seconds").asInt());
        assertEquals(1000,view.at("/stats/steps/total").asInt());
        assertEquals(340,view.at("/stats/sleep/total_asleep_minutes").asInt());
        assertEquals(12.5,view.at("/stats/spending/manual_expense_amount").asDouble());
        assertTrue(view.at("/stats/spending/candidate_expense_amount").isNull());
        assertEquals(1,view.at("/selection/items").size());assertTrue(view.at("/selection/has_more").asBoolean());
        assertTrue(view.at("/selection/total").asInt()>1);
        assertEquals("capture",view.at("/selection/items/0/source_type").asText());
    }
    @Test void rangePaginationPreservesEmptyDocumentsAndSkipsEmptyDates()throws Exception{
        db.update("INSERT INTO source_documents(id,vault_key,relative_path,title,body,content_hash,document_date,source_modified_at) VALUES(?,?,?,?,?,?,?,now())",
            UUID.randomUUID(),"fixture","empty.md","empty","","0".repeat(64),java.time.LocalDate.parse("2026-10-01"));
        db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,?,?,?,'user_supplied')",
            UUID.randomUUID(),"fixture","fixture",java.time.LocalDate.parse("2026-10-03"));
        String base="/api/v1/day-explorer?from=2026-10-01&to=2026-10-03&selected_from=2026-10-01&selected_to=2026-10-03&limit=1";
        JsonNode first=read(base,200),second=read(base+"&offset=1",200),past=read(base+"&offset=2",200);
        assertEquals(2,first.at("/selection/total").asInt());
        assertEquals("source",first.at("/selection/items/0/source_type").asText());
        assertEquals("capture",second.at("/selection/items/0/source_type").asText());
        assertFalse(second.at("/selection/has_more").asBoolean());
        assertEquals(0,past.at("/selection/items").size());
    }
    @Test void healthOnlyDayIsIncludedWhenAuthorized()throws Exception{
        UUID connection=UUID.randomUUID();
        db.update("INSERT INTO health_connections(id,region,state) VALUES(?,'cn','disconnected')",connection);
        String at="2026-10-02T08:00:00+08:00";
        health.record(connection,healthRecord("daily_activity","steps:only",at,Map.of("at",at,"source_kind","steps","steps",1000,"distance_m",800,"step_calories_kcal",20)));
        db.update("UPDATE health_knowledge_policy SET enabled=true,allow_activity=true");
        try {
            JsonNode day=read("/api/v1/context/day?date=2026-10-02",200);
            JsonNode range=read("/api/v1/day-explorer?from=2026-10-01&to=2026-10-03&selected_from=2026-10-01&selected_to=2026-10-03",200);
            assertTrue(day.at("/evidence").toString().contains("health_day"));
            assertEquals(day.at("/evidence").size(),range.at("/selection/total").asInt());
            assertEquals("health_day",range.at("/selection/items/0/source_type").asText());
        } finally {db.update("UPDATE health_knowledge_policy SET enabled=false");}
    }
    @Test void linkOnlyDayWithDeletedEndpointsIsIncluded()throws Exception{
        UUID event=UUID.randomUUID(),finance=UUID.randomUUID();
        db.update("INSERT INTO daily_events(id,event_date,category,title,deleted_at) VALUES(?,'2026-10-02','fixture','event',now())",event);
        db.update("INSERT INTO finance_manual_records(id,event_date,title,kind,amount,deleted_at) VALUES(?,'2026-10-02','money','expense',1,now())",finance);
        db.update("INSERT INTO record_links(id,left_type,left_id,right_type,right_id) VALUES(?,'event',?,'finance_manual_record',?)",UUID.randomUUID(),event,finance);
        JsonNode day=read("/api/v1/context/day?date=2026-10-02",200);
        JsonNode range=read("/api/v1/day-explorer?from=2026-10-01&to=2026-10-03&selected_from=2026-10-01&selected_to=2026-10-03",200);
        assertEquals(1,day.at("/evidence").size());
        assertEquals(1,range.at("/selection/total").asInt());
        assertEquals("record_link",range.at("/selection/items/0/source_type").asText());
    }
    @Test void healthRangeMatchesSingleDayAcrossTenDaysAndMidnight()throws Exception{
        UUID connection=UUID.randomUUID();db.update("INSERT INTO health_connections(id,region,state) VALUES(?,'cn','disconnected')",connection);
        for(int day=1;day<=10;day++){
            String at=String.format("2026-10-%02dT08:00:00+08:00",day);
            health.record(connection,healthRecord("daily_activity","steps:"+day,at,Map.of("at",at,"source_kind","steps","steps",day*100,"distance_m",day*50,"step_calories_kcal",20)));
        }
        health.record(connection,healthRecord("sleep","sleep:midnight","2026-10-05T07:00:00+08:00",Map.of("start_at","2026-10-04T23:00:00+08:00","end_at","2026-10-05T07:00:00+08:00","duration_minutes",480,"time_asleep_minutes",450,"time_awake_minutes",30)));
        var range=health.range(java.time.LocalDate.parse("2026-10-01"),java.time.LocalDate.parse("2026-10-10"));
        var days=(List<?>)range.get("days");
        for(int i=0;i<10;i++){
            var date=java.time.LocalDate.parse("2026-10-01").plusDays(i);var single=health.day(date);var item=(Map<?,?>)days.get(i);
            assertEquals(((Map<?,?>)single.get("activity")).get("steps"),item.get("steps"));
            assertEquals(((Map<?,?>)single.get("sleep")).get("total_asleep_minutes"),item.get("sleep_minutes"));
            assertEquals(((Map<?,?>)single.get("heart_rate")).get("sample_count"),item.get("heart_rate_samples"));
        }
    }
    @Test void healthRangeReadsSyncCoverageOnceAndKeepsDaySemantics(){
        UUID connection=UUID.randomUUID();db.update("INSERT INTO health_connections(id,region,state,last_sync_at) VALUES(?,'cn','disconnected',now())",connection);
        db.update("INSERT INTO health_sync_runs(id,connection_id,state,start_date,end_date) VALUES(?,?,'partial','2026-10-04','2026-10-10')",UUID.randomUUID(),connection);
        clearInvocations(db);var range=health.range(java.time.LocalDate.parse("2026-10-01"),java.time.LocalDate.parse("2026-10-15"));
        verify(db,times(1)).queryForList("SELECT state,start_date,end_date FROM health_sync_runs WHERE state IN ('succeeded','partial') ORDER BY created_at DESC LIMIT 1");
        for(var item:(List<?>)range.get("days")){var row=(Map<?,?>)item;var date=java.time.LocalDate.parse(row.get("date").toString());var expected=date.isBefore(java.time.LocalDate.parse("2026-10-04"))||date.isAfter(java.time.LocalDate.parse("2026-10-10"))?"stale":"partial";assertEquals(expected,row.get("coverage"));}
        var single=health.day(java.time.LocalDate.parse("2026-10-01"));assertEquals("stale",((Map<?,?>)single.get("coverage")).get("state"));
    }
    @Test void serverTimingReportsOnlyNamedDurations()throws Exception{
        db.update("INSERT INTO health_connections(id,region,state) VALUES(?,'cn','disconnected')",UUID.randomUUID());
        var response=mvc.perform(get("/api/v1/day-explorer?from=2026-10-01&to=2026-10-01&selected_from=2026-10-01&selected_to=2026-10-01")).andReturn().getResponse();
        assertEquals(200,response.getStatus(),response.getContentAsString());String header=response.getHeader("Server-Timing");assertNotNull(header);
        for(String name:List.of("finance","context_range","health","manic","summaries","covers","evidence_dates","day_context","health_connection","health_sql","health_parse","health_aggregate_sql","health_coverage","health_summary"))assertTrue(header.matches("(?s).*\\b"+name+";dur=[0-9]+\\.[0-9]{3}.*"),header);
        assertFalse(header.contains("2026-10-01"));assertEquals("2026-10-01",json.readTree(response.getContentAsString()).at("/selection/from").asText());
    }
    @Test void heartRangeMatchesDayForNormalAndNonstandardSamples()throws Exception{
        UUID connection=UUID.randomUUID();db.update("INSERT INTO health_connections(id,region,state) VALUES(?,'cn','disconnected')",connection);
        Object[] values={60,71,0,-5,"72",null,72.9,true,"invalid"};
        for(int i=0;i<values.length;i++){String day=i<4?"2026-10-01":"2026-10-02",at=day+"T08:00:00+08:00";var normalized=new LinkedHashMap<String,Object>();normalized.put("at",at);if(values[i]!=null)normalized.put("bpm",values[i]);health.record(connection,healthRecord("heart_rate","hr:"+i,at,normalized));}
        var result=health.range(java.time.LocalDate.parse("2026-10-01"),java.time.LocalDate.parse("2026-10-03"));var days=(List<?>)result.get("days");
        for(int i=0;i<3;i++){var day=java.time.LocalDate.parse("2026-10-01").plusDays(i);var single=health.day(day);var heart=(Map<?,?>)single.get("heart_rate");var row=(Map<?,?>)days.get(i);assertEquals(heart.get("sample_count"),row.get("heart_rate_samples"));assertEquals(heart.get("avg_bpm"),row.get("heart_rate_avg_bpm"));assertEquals(heart.get("min_bpm"),row.get("heart_rate_min_bpm"));assertEquals(heart.get("max_bpm"),row.get("heart_rate_max_bpm"));}
    }
    @Test void activityOxygenAndStressRangeMatchesDayIncludingUnusualValues()throws Exception{
        UUID connection=UUID.randomUUID();db.update("INSERT INTO health_connections(id,region,state) VALUES(?,'cn','disconnected')",connection);
        for(int i=1;i<=3;i++){String day="2026-10-0"+i,at=day+"T08:00:00+08:00";health.record(connection,healthRecord("daily_activity","a:"+i,at,Map.of("at",at,"source_kind","steps","steps",i*100)));health.record(connection,healthRecord("spo2","o:"+i,at,Map.of("at",at,"spo2_pct",95+i)));health.record(connection,healthRecord("stress","s:"+i,at,Map.of("at",at,"score",i*10)));}
        db.update("UPDATE health_observations SET normalized=jsonb_set(normalized,'{steps}',to_jsonb('123'::text)) WHERE source_key='a:2'");
        db.update("UPDATE health_observations SET normalized=jsonb_set(normalized,'{spo2_pct}',to_jsonb('98'::text)) WHERE source_key='o:2'");
        db.update("UPDATE health_observations SET normalized=normalized-'score' WHERE source_key='s:2'");
        var rows=(List<?>)health.range(java.time.LocalDate.parse("2026-10-01"),java.time.LocalDate.parse("2026-10-04")).get("days");var rail=(List<?>)health.railRange(java.time.LocalDate.parse("2026-10-01"),java.time.LocalDate.parse("2026-10-04"),null).get("days");
        for(int i=0;i<rows.size();i++){var full=(Map<?,?>)rows.get(i);var compact=(Map<?,?>)rail.get(i);for(String field:List.of("date","steps","sleep_minutes","coverage"))assertEquals(full.get(field),compact.get(field));assertEquals(4,compact.size());}
        for(int i=0;i<4;i++){var d=java.time.LocalDate.parse("2026-10-01").plusDays(i);var day=health.day(d);var row=(Map<?,?>)rows.get(i);var a=(Map<?,?>)day.get("activity");var o=(Map<?,?>)day.get("spo2");var t=(Map<?,?>)day.get("stress");assertEquals(a==null?null:a.get("steps"),row.get("steps"));assertEquals(o.get("sample_count"),row.get("spo2_samples"));assertEquals(o.get("avg_pct"),row.get("spo2_avg_pct"));assertEquals(o.get("min_pct"),row.get("spo2_min_pct"));assertEquals(t.get("sample_count"),row.get("stress_samples"));assertEquals(t.get("avg_score"),row.get("stress_avg_score"));}
    }
    @Test void invalidWindowOrSelectionIsRejectedBeforeReading()throws Exception{
        read("/api/v1/day-explorer?from=2026-09-01&to=2026-10-02&selected_from=2026-10-01&selected_to=2026-10-02",400);
        read("/api/v1/day-explorer?from=2026-10-01&to=2026-10-20&selected_from=2026-09-30&selected_to=2026-10-02",400);
        read("/api/v1/day-explorer?from=2026-10-01&to=2026-10-20&selected_from=2026-10-01&selected_to=2026-10-02&limit=101",400);
    }
    @Test void longSourceHeaderStillLeavesOriginalBodyForRailPreview()throws Exception{
        String header="日期：2026-10-01\nSHA256: "+"a".repeat(64)+"\n来源路径："+"fixture/".repeat(30)+"\n";
        assertTrue(header.length()>160);
        String body=header+"真正的当天正文：完成了合成测试任务。";
        db.update("INSERT INTO source_documents(id,vault_key,relative_path,title,body,content_hash,document_date,source_modified_at) VALUES(?,?,?,?,?,?,?,now())",
            UUID.randomUUID(),"fixture","fixture/day.md","合成日记",body,"0".repeat(64),java.time.LocalDate.parse("2026-10-01"));
        JsonNode view=read("/api/v1/day-explorer?from=2026-10-01&to=2026-10-01&selected_from=2026-10-01&selected_to=2026-10-01",200);
        String excerpt=view.at("/rail/days/0/summary/text").asText();
        assertTrue(excerpt.contains("真正的当天正文"));
        assertTrue(excerpt.length()<=1600);
        assertEquals("source",view.at("/rail/days/0/summary/source_type").asText());
    }

    @Test void monthSelectionReadsFinanceBatchOnceAndDoesNotDigestWholeKnowledgeCorpus()throws Exception{
        UUID batch=UUID.randomUUID();
        db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,?,?,1,31,31)",batch,batch.toString(),"fixture-hash");
        var first=java.time.LocalDate.parse("2026-10-01");
        for(int i=0;i<31;i++) {
            String day=first.plusDays(i).toString();
            var observation=Map.of("normalized",Map.of("time",day+" 12:00:00","amount","2.00","status","交易成功","direction","支出"),
                "raw",Map.of("交易类型","午餐"),"counterparty","合成商户");
            db.update("INSERT INTO finance_groups(id,batch_id,platform,transaction_id,direction,observation_count,variant_count,last_time,search_text,payload) VALUES(?,?,'alipay',?,'支出',1,1,?,'fixture',?)",
                UUID.randomUUID(),batch,"fixture-"+i,day+" 12:00:00",json.writeValueAsString(Map.of("observations",List.of(observation))));
        }
        clearInvocations(db);
        JsonNode view=read("/api/v1/day-explorer?from=2026-10-01&to=2026-10-31&selected_from=2026-10-01&selected_to=2026-10-31",200);
        var queries=mockingDetails(db).getInvocations().stream()
            .filter(call->call.getMethod().getName().equals("queryForList")||call.getMethod().getName().equals("queryForObject"))
            .filter(call->call.getArguments().length>0&&call.getArgument(0) instanceof String)
            .map(call->call.<String>getArgument(0)).toList();
        assertEquals(1,queries.stream().filter(sql->sql.startsWith("SELECT id,batch_id,platform,direction,payload FROM finance_groups")).count());
        assertEquals(1,queries.stream().filter(sql->sql.startsWith("SELECT r.* FROM finance_reviews")).count());
        assertEquals(1,queries.stream().filter(sql->sql.startsWith("SELECT id,content_hash FROM finance_batches")).count());
        assertFalse(queries.stream().anyMatch(sql->sql.contains("row_to_json(t)")||sql.contains("array_agg(application")),queries.toString());
        assertEquals(31,view.at("/selection/total").asInt());
        assertEquals(31,view.at("/stats/records/by_type/finance_groups").asInt());
        assertEquals(31,view.at("/stats/spending/candidate_count").asInt());
        assertEquals(62,view.at("/stats/spending/candidate_expense_amount").asInt());
        for(JsonNode item:view.at("/selection/items")) {
            assertEquals("finance_observation",item.path("source_type").asText());
            assertTrue(item.path("reference").asText().endsWith("@fixture-hash"));
            assertEquals(batch.toString(),item.path("finance_batch_id").asText());
        }
    }

    private UUID financeBatch() {
        UUID batch=UUID.randomUUID();
        db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,?,?,1,2,2)",batch,batch.toString(),"window-fixture-hash");
        return batch;
    }
    private UUID financeGroup(UUID batch,String lastTime,String... days)throws Exception {
        UUID id=UUID.randomUUID();var observations=new ArrayList<Map<String,Object>>();
        for(String day:days)observations.add(Map.of("normalized",Map.of("time",day+" 12:00:00","amount","2.00","status","交易成功","direction","支出"),"raw",Map.of("交易类型","午餐"),"counterparty","合成商户"));
        db.update("INSERT INTO finance_groups(id,batch_id,platform,transaction_id,direction,observation_count,variant_count,last_time,search_text,payload) VALUES(?,?,'alipay',?,'支出',?,1,?,'fixture',?)",id,batch,id.toString(),observations.size(),lastTime,json.writeValueAsString(Map.of("observations",observations)));
        return id;
    }
    private long financePayloadReads() {
        return mockingDetails(db).getInvocations().stream().filter(call->call.getMethod().getName().equals("queryForList")&&call.getArguments().length>0&&call.getArgument(0) instanceof String)
            .map(call->call.<String>getArgument(0)).filter(sql->sql.startsWith("SELECT id,batch_id,platform,direction,payload FROM finance_groups")).count();
    }
    @Test void windowAfterEveryKnownGroupSkipsPayloadAndRetainsBatchIdentity()throws Exception {
        UUID batch=financeBatch();financeGroup(batch,"2026-03-04 12:00:00","2026-03-04");financeGroup(batch,"2026-01-01 12:00:00","2026-01-01");
        clearInvocations(db);
        JsonNode view=read("/api/v1/day-explorer?from=2026-10-01&to=2026-10-31&selected_from=2026-10-28&selected_to=2026-10-28",200);
        assertEquals(0,financePayloadReads());assertEquals(31,view.at("/rail/days").size());
        assertEquals(batch.toString(),view.at("/stats/spending/batch_id").asText());
        assertEquals(0,view.at("/stats/spending/candidate_count").asInt());assertEquals(0,view.at("/selection/total").asInt());
        assertEquals(0,view.at("/stats/records/by_type/finance_groups").asInt());
    }
    @Test void overlappingWindowKeepsAllCrossDayObservationsIncludingLastDay()throws Exception {
        UUID batch=financeBatch();UUID group=financeGroup(batch,"2026-11-02 12:00:00","2026-10-31","2026-11-02");
        for(String day:List.of("2026-10-31","2026-11-02")) {
            clearInvocations(db);JsonNode view=read("/api/v1/day-explorer?from="+day+"&to="+day+"&selected_from="+day+"&selected_to="+day,200);
            assertEquals(1,financePayloadReads());assertEquals(1,view.at("/selection/total").asInt());
            assertEquals(group.toString(),view.at("/selection/items/0/id").asText());assertEquals(2,view.at("/selection/items/0/event_dates").size());
            assertTrue(view.at("/selection/items/0/reference").asText().endsWith("@window-fixture-hash"));
            assertEquals(1,view.at("/stats/records/by_type/finance_groups").asInt());
        }
    }
    @Test void anyUnknownOrNoncanonicalGroupBoundFallsBackToFullPayload()throws Exception {
        UUID batch=financeBatch();financeGroup(batch,"2026-03-04 12:00:00","2026-03-04");UUID current=financeGroup(batch,"","2026-10-31");
        for(String unknown:List.of("","unknown","2026-02-30 12:00:00","2026-10-31","2026-10-31T12:00:00")) {
            db.update("UPDATE finance_groups SET last_time=? WHERE id=?",unknown,current);clearInvocations(db);
            JsonNode view=read("/api/v1/day-explorer?from=2026-10-31&to=2026-10-31&selected_from=2026-10-31&selected_to=2026-10-31",200);
            assertEquals(1,financePayloadReads(),unknown);assertEquals(1,view.at("/selection/total").asInt(),unknown);
            assertEquals(current.toString(),view.at("/selection/items/0/id").asText());assertEquals(1,view.at("/stats/spending/candidate_count").asInt());
        }
    }
}
