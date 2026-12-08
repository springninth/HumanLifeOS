package cn.djlife.analysis;

import cn.djlife.ai.TestAiCatalog;
import cn.djlife.health.HealthService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** Synthetic source rows only, with a database and port guard before destructive setup. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,properties={
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test",
    "lifeos.health.worker-enabled=false","lifeos.understanding.worker-enabled=false",
    "lifeos.knowledge.semantic-worker-enabled=false","lifeos.vault-path="})
@AutoConfigureMockMvc @Import(TestAiCatalog.class)
class StatisticsWorkspaceIntegrationTest {
    @Autowired JdbcTemplate db;@Autowired MockMvc mvc;@Autowired ObjectMapper json;@Autowired HealthService health;
    @BeforeEach void reset(){
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        assertEquals(54339,db.queryForObject("SELECT inet_server_port()",Integer.class));
        db.execute("TRUNCATE health_observations,health_sync_runs,health_qr_sessions,health_connections,manictime_observations,manictime_days,finance_ledger_relations,finance_ledger_events,finance_groups,finance_batches,finance_manual_records,collection_images,collections,source_documents,daily_events,journals,captures CASCADE");
    }
    private JsonNode read(String query,int status)throws Exception{
        var response=mvc.perform(get("/api/v1/statistics-workspace?"+query)).andReturn().getResponse();
        assertEquals(status,response.getStatus(),response.getContentAsString());return json.readTree(response.getContentAsString());
    }
    private void healthRecord(UUID connection,String metric,String key,Map<String,Object> normalized){
        var item=new LinkedHashMap<String,Object>();
        item.put("metric",metric);item.put("source_key",key);item.put("identity_basis","synthetic");
        item.put("source_schema_version","fixture-v1");item.put("source_payload",Map.of("value",Map.of("synthetic",true)));
        item.put("normalized",normalized);item.put("source_time",1);item.put("zone_offset",28800);
        item.put("zone_name","Asia/Shanghai");item.put("collected_at","2026-10-27T09:00:00+08:00");
        health.record(connection,item);
    }
    @Test void dailySeriesSeparatesMissingDaysAndManualActivityAndHealth()throws Exception{
        db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,'合成记录','合成记录',?,'user_supplied')",
            UUID.randomUUID(),LocalDate.parse("2026-10-26"));
        db.update("INSERT INTO finance_manual_records(id,event_date,title,kind,amount) VALUES(?,?,'合成消费','expense',12.50)",
            UUID.randomUUID(),LocalDate.parse("2026-10-26"));
        db.update("INSERT INTO manictime_days(activity_date,source_id,source_version,digest,total_seconds) VALUES(?,'fixture','v1',?,3600)",
            LocalDate.parse("2026-10-26"),"1".repeat(64));
        UUID connection=UUID.randomUUID();db.update("INSERT INTO health_connections(id,region,state) VALUES(?,'cn','disconnected')",connection);
        healthRecord(connection,"daily_activity","steps:fixture",Map.of("at","2026-10-26T08:00:00+08:00",
            "source_kind","steps","steps",1000,"distance_m",800,"step_calories_kcal",20));
        healthRecord(connection,"sleep","sleep:fixture",Map.of("start_at","2026-10-26T23:00:00+08:00",
            "end_at","2026-10-27T07:00:00+08:00","duration_minutes",480,"time_asleep_minutes",450,"time_awake_minutes",30));
        healthRecord(connection,"heart_rate","heart:fixture",Map.of("at","2026-10-27T08:00:00+08:00",
            "bpm",72,"sample_type","passive"));
        healthRecord(connection,"spo2","spo2:fixture:1",Map.of("at","2026-10-27T09:00:00+08:00","spo2_pct",96));
        healthRecord(connection,"spo2","spo2:fixture:2",Map.of("at","2026-10-27T10:00:00+08:00","spo2_pct",98));
        healthRecord(connection,"stress","stress:fixture:0",Map.of("at","2026-10-26T12:00:00+08:00","score",0));
        healthRecord(connection,"workouts","workout:fixture:cross-midnight",Map.of("start_at","2026-10-26T23:55:00+08:00","end_at","2026-10-27T00:10:00+08:00","duration_minutes",0,"activity_type","walking"));
        JsonNode output=read("from=2026-10-26&to=2026-10-27&batch=",200);
        assertEquals(2,output.path("days").size());assertTrue(output.path("batch_id").isNull());
        assertEquals(2,output.at("/days/0/record_count").asInt()); // capture + manual finance record
        assertEquals(2,output.at("/days/0/sample_counts/records").asInt());
        assertEquals(12.5,output.at("/days/0/manual_expense").asDouble());
        assertEquals(3600,output.at("/days/0/manictime_seconds").asInt());
        assertEquals(1000,output.at("/days/0/steps").asInt());
        assertTrue(output.at("/days/0/sleep_minutes").isNull());
        assertEquals(450,output.at("/days/1/sleep_minutes").asInt());
        assertEquals(72.0,output.at("/days/1/heart_rate_avg_bpm").asDouble());
        assertEquals(1,output.at("/days/1/heart_rate_samples").asInt());
        assertEquals(97.0,output.at("/days/1/spo2_avg_pct").asDouble());assertEquals(2,output.at("/days/1/spo2_samples").asInt());assertTrue(output.at("/days/1/covered/spo2").asBoolean());
        assertTrue(output.at("/days/0/spo2_avg_pct").isNull());assertEquals(0,output.at("/days/0/spo2_samples").asInt());assertFalse(output.at("/days/0/covered/spo2").asBoolean());
        assertEquals(0.0,output.at("/days/0/stress_avg_score").asDouble());assertEquals(1,output.at("/days/0/stress_samples").asInt());assertTrue(output.at("/days/0/covered/stress").asBoolean());assertTrue(output.at("/days/1/stress_avg_score").isNull());
        assertEquals(0,output.at("/days/0/workout_minutes").asInt());assertEquals(1,output.at("/days/0/workout_count").asInt());assertTrue(output.at("/days/0/covered/workouts").asBoolean());
        assertTrue(output.at("/days/1/workout_minutes").isNull());assertEquals(0,output.at("/days/1/workout_count").asInt());assertFalse(output.at("/days/1/covered/workouts").asBoolean());
        assertEquals(2,output.at("/days/1/sample_counts/spo2_samples").asInt());assertEquals(1,output.at("/days/0/sample_counts/stress_samples").asInt());assertEquals(1,output.at("/days/0/sample_counts/workout_sessions").asInt());
        assertEquals(1,output.at("/coverage/spo2_days").asInt());assertEquals(1,output.at("/coverage/stress_days").asInt());assertEquals(1,output.at("/coverage/workouts_days").asInt());
        assertTrue(output.at("/definitions/workout_minutes").asText().contains("开始日"));assertTrue(output.at("/definitions/stress_avg_score").asText().contains("0 是有效观测"));
        assertTrue(output.at("/days/1/manual_expense").isNull());
        assertFalse(output.at("/days/1/covered/manual_expense").asBoolean());
        assertTrue(output.at("/days/0/candidate_expense").isNull());
        assertTrue(output.at("/days/0/ledger_expense").isNull());
        assertEquals(1,output.at("/coverage/record_days").asInt());
    }
    @Test void specifiedBatchKeepsCandidateAndRecordedLedgerSeparateAndEmptyBatchDoesNotSelectLatest()throws Exception{
        UUID batch=UUID.randomUUID(),group=UUID.randomUUID();
        db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,'fixture-batch',?,1,1,1)",batch,"0".repeat(64));
        String payload="{\"observations\":[{\"normalized\":{\"amount\":\"20.00\",\"time\":\"2026-10-26T12:00:00+08:00\",\"status\":\"交易成功\"},\"raw\":{\"商品名称\":\"合成午餐\"}}]}";
        db.update("INSERT INTO finance_groups(id,batch_id,platform,transaction_id,direction,observation_count,variant_count,last_time,search_text,payload) VALUES(?,?,'wechat','fixture-tx','支出',1,1,'2026-10-26','fixture',?)",group,batch,payload);
        db.update("INSERT INTO finance_ledger_events(id,batch_id,group_id,kind,event_date,amount,title,category,origin) VALUES(?,?,?,'expense',?,18.00,'合成午餐','餐饮','user_relation')",
            UUID.randomUUID(),batch,group,LocalDate.parse("2026-10-26"));
        JsonNode selected=read("from=2026-10-26&to=2026-10-26&batch="+batch,200);
        assertEquals(batch.toString(),selected.path("batch_id").asText());
        assertEquals(20.0,selected.at("/days/0/candidate_expense").asDouble());
        assertEquals(18.0,selected.at("/days/0/ledger_expense").asDouble());
        assertTrue(selected.at("/days/0/covered/candidate_expense").asBoolean());
        assertTrue(selected.at("/days/0/covered/ledger_expense").asBoolean());
        JsonNode empty=read("from=2026-10-26&to=2026-10-26&batch=",200);
        assertTrue(empty.at("/days/0/candidate_expense").isNull());
        assertTrue(empty.at("/days/0/ledger_expense").isNull());
    }
    @Test void acceptsLongExistingRangeAndRejectsMoreThan731Days()throws Exception{
        JsonNode output=read("from=2026-01-01&to=2026-10-27&batch=",200);
        assertEquals(300,output.path("days").size());
        read("from=2024-01-01&to=2026-01-02",400);
    }
}
