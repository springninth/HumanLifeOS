package cn.djlife.health;

import cn.djlife.ai.TestAiCatalog;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.*;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** Fake cloud boundary; every destructive setup is restricted to lifeos_test on the isolated port. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,properties={
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test",
    "lifeos.health.worker-enabled=false","lifeos.understanding.worker-enabled=false",
    "lifeos.knowledge.semantic-worker-enabled=false","lifeos.vault-path="})
@AutoConfigureMockMvc @Import({HealthIngestionIntegrationTest.Config.class,TestAiCatalog.class})
class HealthIngestionIntegrationTest {
    static class FakeBridge implements HealthBridge {
        List<Map<String,Object>> lines=new ArrayList<>();int startCalls,pollCalls,syncCalls,disconnectCalls;
        String account="account-hash";String expected;
        @Override public Map<String,Object> qrStart(UUID id,String region){startCalls++;return Map.of("state","waiting",
            "qr_image_data_url","data:image/png;base64,AA==","expires_in",300);}
        @Override public Map<String,Object> qrPoll(UUID id,String region,String expectedHash){
            pollCalls++;expected=expectedHash;
            return expectedHash!=null&&!expectedHash.equals(account)?Map.of("state","failed","error_code","ACCOUNT_MISMATCH"):
                Map.of("state","authorized","account_hash",account);
        }
        @Override public void sync(UUID id,String region,LocalDate start,LocalDate end,Consumer<Map<String,Object>> sink){
            syncCalls++;lines.forEach(sink);
        }
        @Override public void disconnect(UUID id){disconnectCalls++;}
    }
    @TestConfiguration static class Config {@Bean @Primary FakeBridge fakeHealthBridge(){return new FakeBridge();}}
    @Autowired JdbcTemplate db;@Autowired HealthService service;@Autowired FakeBridge bridge;
    @Autowired MockMvc mvc;@Autowired ObjectMapper json;@Autowired HealthWorker worker;
    @BeforeEach void reset(){
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        assertEquals(54339,db.queryForObject("SELECT inet_server_port()",Integer.class));
        db.execute("TRUNCATE health_observations,health_sync_runs,health_qr_sessions,health_connections CASCADE");
        bridge.lines.clear();bridge.startCalls=bridge.pollCalls=bridge.syncCalls=bridge.disconnectCalls=0;bridge.account="account-hash";bridge.expected=null;
    }
    private UUID authorize(){var qr=service.qrStart("cn");var result=service.qrPoll(UUID.fromString(qr.get("qr_session_id").toString()));
        assertEquals("authorized",result.get("state"));return UUID.fromString(((Map<?,?>)result.get("connection")).get("id").toString());}
    private Map<String,Object> record(String metric,String key,String at,Map<String,Object> norm){
        var out=new LinkedHashMap<String,Object>();
        out.put("kind","record");out.put("metric",metric);out.put("source_key",key);
        out.put("identity_basis","provider_time");out.put("source_schema_version","mi-fitness-cloud-v1");
        out.put("source_payload",Map.of("time",1,"value",norm));out.put("normalized",norm);
        out.put("source_time",1);out.put("zone_offset",28800);out.put("zone_name","Asia/Shanghai");
        out.put("collected_at",at);return out;
    }
    private Map<String,Object> metric(String name,String state){return Map.of("kind","metric","metric",name,"state",state);}
    @Test void qrApiKeepsCredentialsOutAndReauthorizationReusesConnection(){
        UUID first=authorize();assertEquals(1,bridge.pollCalls);
        assertFalse(json.valueToTree(service.status()).toString().contains("passToken"));
        var disconnected=service.disconnect();assertEquals("disconnected",((Map<?,?>)disconnected.get("connection")).get("state"));
        assertEquals(1,bridge.disconnectCalls);
        UUID second=authorize();assertEquals(first,second);assertEquals("account-hash",bridge.expected);
        assertEquals(1,db.queryForObject("SELECT count(*) FROM health_connections",Integer.class));
        bridge.account="different-account";var qr=service.qrStart("cn");
        assertEquals("failed",service.qrPoll(UUID.fromString(qr.get("qr_session_id").toString())).get("state"));
        assertEquals("account-hash",service.status().get("connection") instanceof Map<?,?> c?c.get("account_hash"):null);
    }
    @Test void syncStoresThreeMetricsAndRepeatedCloudRecordIsIdempotent(){
        authorize();String morning="2026-10-27T08:00:00+08:00";
        bridge.lines.add(record("daily_activity","steps:1",morning,Map.of("at",morning,"source_kind","steps","steps",4200,"distance_m",3100.0,"active_kcal",140.0)));
        bridge.lines.add(record("sleep","sleep:1",morning,Map.of("start_at","2026-10-26T23:00:00+08:00","end_at","2026-10-27T07:00:00+08:00","duration_minutes",480,"time_asleep_minutes",450,"time_awake_minutes",30,"is_nap",false,"stages",List.of())));
        bridge.lines.add(record("heart_rate","heart:1",morning,Map.of("at",morning,"bpm",70,"sample_type","passive")));
        bridge.lines.add(record("heart_rate","heart:2",morning,Map.of("at","2026-10-27T09:00:00+08:00","bpm",90,"sample_type","active")));
        for(String name:List.of("daily_activity","sleep","heart_rate","spo2","stress","workouts"))bridge.lines.add(metric(name,"ok"));
        service.queue(LocalDate.parse("2026-10-27"),LocalDate.parse("2026-10-27"));assertTrue(worker.runOne());
        assertEquals("succeeded",((Map<?,?>)service.status().get("sync")).get("state"));
        var day=service.day(LocalDate.parse("2026-10-27"));
        assertEquals(4200,((Map<?,?>)day.get("activity")).get("steps"));
        assertEquals(450,((Map<?,?>)day.get("sleep")).get("total_asleep_minutes"));
        assertEquals(80.0,((Map<?,?>)day.get("heart_rate")).get("avg_bpm"));
        assertEquals(4,db.queryForObject("SELECT count(*) FROM health_observations",Integer.class));
        service.queue(LocalDate.parse("2026-10-27"),LocalDate.parse("2026-10-27"));assertTrue(worker.runOne());
        assertEquals(4,((Map<?,?>)service.status().get("sync")).get("unchanged"));
        assertEquals(1L,db.queryForObject("SELECT min(revision) FROM health_observations",Long.class));
        var changed=new LinkedHashMap<>(bridge.lines.get(0));var norm=new LinkedHashMap<>((Map<String,Object>)changed.get("normalized"));norm.put("steps",5000);
        changed.put("normalized",norm);changed.put("source_payload",Map.of("time",1,"value",norm));bridge.lines.set(0,changed);
        service.queue(LocalDate.parse("2026-10-27"),LocalDate.parse("2026-10-27"));assertTrue(worker.runOne());
        assertEquals(1,((Map<?,?>)service.status().get("sync")).get("updated"));
        assertEquals(5000,((Map<?,?>)service.day(LocalDate.parse("2026-10-27")).get("activity")).get("steps"));
    }
    @Test void partialAndExpiredAuthKeepStoredMeasurements(){
        authorize();String at="2026-10-27T08:00:00+08:00";
        bridge.lines.add(record("daily_activity","steps:1",at,Map.of("at",at,"source_kind","steps","steps",1000,"distance_m",700.0,"active_kcal",30.0)));
        bridge.lines.add(metric("daily_activity","ok"));
        bridge.lines.add(Map.of("kind","metric","metric","sleep","state","error","error_code","cloud-error"));
        bridge.lines.add(metric("heart_rate","ok"));
        service.queue(LocalDate.parse("2026-10-27"),LocalDate.parse("2026-10-27"));worker.runOne();
        assertEquals("partial",((Map<?,?>)service.status().get("sync")).get("state"));
        assertEquals(1000,((Map<?,?>)service.day(LocalDate.parse("2026-10-27")).get("activity")).get("steps"));
        bridge.lines.clear();bridge.lines.add(Map.of("kind","fatal","error_code","AUTH_EXPIRED"));
        service.queue(LocalDate.parse("2026-10-27"),LocalDate.parse("2026-10-27"));worker.runOne();
        assertEquals("reauth_required",((Map<?,?>)service.status().get("connection")).get("state"));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM health_observations",Integer.class));
    }
    @Test void dayAndRangeApiReadLocalDataWithoutCloudOrAi() throws Exception {
        int capturesBefore=db.queryForObject("SELECT count(*) FROM captures",Integer.class);
        authorize();String at="2026-10-27T08:00:00+08:00";
        service.record(UUID.fromString(((Map<?,?>)service.status().get("connection")).get("id").toString()),
            record("heart_rate","heart:1",at,Map.of("at",at,"bpm",64,"sample_type","resting")));
        var day=service.day(LocalDate.parse("2026-10-27"));assertEquals(64,((Map<?,?>)day.get("heart_rate")).get("resting_bpm"));
        var range=service.range(LocalDate.parse("2026-10-26"),LocalDate.parse("2026-10-27"));
        assertEquals(2,((List<?>)range.get("days")).size());assertEquals(0,bridge.syncCalls);
        var response=mvc.perform(get("/api/v1/health/day").param("date","2026-10-27")).andReturn().getResponse();
        assertEquals(200,response.getStatus());assertEquals(64,json.readTree(response.getContentAsString()).at("/heart_rate/resting_bpm").asInt());
        response=mvc.perform(get("/api/v1/health/range").param("from","2026-10-26").param("to","2026-10-27")).andReturn().getResponse();
        assertEquals(200,response.getStatus());assertEquals(2,json.readTree(response.getContentAsString()).path("days").size());
        assertEquals(capturesBefore,db.queryForObject("SELECT count(*) FROM captures",Integer.class));
    }
    @Test void revisedSleepSnapshotKeepsBothRawRecordsButCountsOneCompleteNight(){
        UUID connection=authorize();String collected="2026-10-27T05:00:00+08:00";
        var early=record("sleep","sleep:early",collected,Map.of("start_at","2026-10-27T01:00:00+08:00",
            "end_at","2026-10-27T02:00:00+08:00","duration_minutes",60,"time_asleep_minutes",60,
            "time_awake_minutes",0,"is_nap",false,"stages",List.of()));
        early.put("source_payload",Map.of("sid","demo-device","time",1,"value",Map.of("bedtime",1,"wake_up_time",2,
            "duration",60,"sleep_awake_duration",0,"is_uncomplete",true)));
        var complete=record("sleep","sleep:complete",collected,Map.of("start_at","2026-10-27T01:00:00+08:00",
            "end_at","2026-10-27T04:00:00+08:00","duration_minutes",180,"time_asleep_minutes",175,
            "time_awake_minutes",5,"is_nap",false,"stages",List.of()));
        complete.put("source_payload",Map.of("sid","demo-device","time",2,"value",Map.of("bedtime",1,"wake_up_time",4,
            "duration",175,"sleep_awake_duration",5,"is_uncomplete",false)));
        assertEquals("added",service.record(connection,early));assertEquals("added",service.record(connection,complete));
        var sleep=(Map<?,?>)service.day(LocalDate.parse("2026-10-27")).get("sleep");
        assertEquals(1,sleep.get("source_count"));assertEquals(175,sleep.get("total_asleep_minutes"));
        var session=(Map<?,?>)((List<?>)sleep.get("sessions")).get(0);
        assertEquals(180,session.get("duration_minutes"));assertEquals(5,session.get("time_awake_minutes"));
        assertEquals(2,db.queryForObject("SELECT count(*) FROM health_observations WHERE metric='sleep'",Integer.class));
    }
    @Test void dayExposesUninterpretedSourceStageCodesAndEmptyRawStages() throws Exception {
        UUID connection=authorize();String collected="2026-10-27T09:00:00+08:00";
        var sleep=record("sleep","sleep:source-codes",collected,Map.of(
            "start_at","2026-10-27T01:00:00+08:00","end_at","2026-10-27T04:00:00+08:00",
            "duration_minutes",180,"time_asleep_minutes",175,"time_awake_minutes",5,
            "stages",List.of(Map.of("stage","awake","minutes",180))));
        sleep.put("source_payload",Map.of("value",Map.of("items",List.of(
            Map.of("state",4,"start_time",0,"end_time",3600),
            Map.of("state",99,"start_time",3600,"end_time",9000),
            Map.of("start_time",9000,"end_time",10800)))));
        assertEquals("added",service.record(connection,sleep));
        var noItems=record("sleep","sleep:no-items",collected,Map.of(
            "start_at","2026-10-27T05:00:00+08:00","end_at","2026-10-27T06:00:00+08:00",
            "duration_minutes",60,"time_asleep_minutes",60,"time_awake_minutes",0));
        assertEquals("added",service.record(connection,noItems));
        var response=mvc.perform(get("/api/v1/health/day").param("date","2026-10-27")).andReturn().getResponse();
        assertEquals(200,response.getStatus());
        var sessions=json.readTree(response.getContentAsString()).at("/sleep/sessions");
        assertEquals(2,sessions.size());
        var coded=sessions.get(0).path("source_stages").size()>0?sessions.get(0):sessions.get(1);
        var empty=sessions.get(0).path("source_stages").size()==0?sessions.get(0):sessions.get(1);
        assertFalse(coded.path("stage_labels_verified").asBoolean());
        assertEquals("4",coded.at("/source_stages/0/code").asText());
        assertEquals(60,coded.at("/source_stages/0/minutes").asInt());
        assertEquals("99",coded.at("/source_stages/1/code").asText());
        assertEquals(90,coded.at("/source_stages/1/minutes").asInt());
        assertEquals("unknown",coded.at("/source_stages/2/code").asText());
        assertEquals(30,coded.at("/source_stages/2/minutes").asInt());
        assertEquals(5,coded.path("time_awake_minutes").asInt());
        assertEquals("awake",coded.at("/stages/0/stage").asText());
        assertFalse(empty.path("stage_labels_verified").asBoolean());
        assertEquals(0,empty.path("source_stages").size());
    }
    @Test void unchangedRawCanRecalculateNormalizedSleepAndEnergyStreamsStayDistinct(){
        UUID connection=authorize();String at="2026-10-27T08:00:00+08:00";
        var sleep=record("sleep","sleep:recalc",at,Map.of("start_at","2026-10-27T01:00:00+08:00",
            "end_at","2026-10-27T04:00:00+08:00","duration_minutes",175,"time_asleep_minutes",170,
            "time_awake_minutes",5));
        sleep.put("source_payload",Map.of("sid","demo-device","time",4,"value",Map.of("duration",175,"sleep_awake_duration",5)));
        assertEquals("added",service.record(connection,sleep));
        sleep.put("normalized",Map.of("start_at","2026-10-27T01:00:00+08:00",
            "end_at","2026-10-27T04:00:00+08:00","duration_minutes",180,"time_asleep_minutes",175,
            "time_awake_minutes",5));
        sleep.put("source_schema_version","mi-fitness-cloud-v2");
        assertEquals("updated",service.record(connection,sleep));
        assertEquals(2L,db.queryForObject("SELECT revision FROM health_observations WHERE metric='sleep'",Long.class));
        assertEquals(175,((Map<?,?>)service.day(LocalDate.parse("2026-10-27")).get("sleep")).get("total_asleep_minutes"));
        var steps=record("daily_activity","steps:1",at,Map.of("at",at,"source_kind","steps","steps",100,
            "distance_m",80.0,"step_calories_kcal",7.0));
        var calories=record("daily_activity","calories:1",at,Map.of("at",at,"source_kind","calories",
            "steps",0,"distance_m",0.0,"device_calories_kcal",30.0));
        service.record(connection,steps);service.record(connection,calories);
        var activity=(Map<?,?>)service.day(LocalDate.parse("2026-10-27")).get("activity");
        assertEquals(7.0,activity.get("step_calories_kcal"));assertEquals(30.0,activity.get("device_calories_kcal"));
        assertNull(activity.get("active_kcal"));
    }
    @Test void interruptedRunRequeuesAndReplaysWithoutDuplicatingStoredFragment(){
        UUID connection=authorize();String at="2026-10-27T08:00:00+08:00";
        var fragment=record("heart_rate","heart:recover",at,Map.of("at",at,"bpm",70,"sample_type","passive"));
        assertEquals("added",service.record(connection,fragment));
        var queued=service.queue(LocalDate.parse("2026-10-27"),LocalDate.parse("2026-10-27"));
        db.update("UPDATE health_sync_runs SET state='running',started_at=now() WHERE id=?",
            UUID.fromString(queued.get("sync_id").toString()));
        assertEquals(1,service.recoverRunning());
        bridge.lines.add(fragment);
        for(String name:List.of("daily_activity","sleep","heart_rate","spo2","stress","workouts"))bridge.lines.add(metric(name,"ok"));
        assertTrue(worker.runOne());
        assertEquals("succeeded",((Map<?,?>)service.status().get("sync")).get("state"));
        assertEquals(1,((Map<?,?>)service.status().get("sync")).get("unchanged"));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM health_observations WHERE metric='heart_rate'",Integer.class));
    }
    @Test void extraSamplesAndCrossMidnightWorkoutKeepSourceIdentityAndEmptyCoverage(){
        UUID connection=authorize();String collected="2026-10-27T08:00:00+08:00";
        var oxygen=record("spo2","spo2:source:1",collected,Map.of("at","2026-10-27T08:00:00+08:00","spo2_pct",96));
        var stressZero=record("stress","stress:source:0",collected,Map.of("at","2026-10-27T09:00:00+08:00","score",0));
        var workout=record("workouts","sport:source:1",collected,Map.of("start_at","2026-10-26T23:55:00+08:00","end_at","2026-10-27T00:10:14+08:00","duration_minutes",14,"activity_type","walking","distance_m",633.0,"calories_kcal",0.0,"avg_heart_rate_bpm",92,"total_steps",810));
        workout.put("source_payload",Map.of("sid","device-source","time",123,"value",Map.of("duration",908,"calories",0,"total_cal",123)));
        assertEquals("added",service.record(connection,oxygen));assertEquals("unchanged",service.record(connection,oxygen));assertEquals("added",service.record(connection,stressZero));assertEquals("added",service.record(connection,workout));
        assertThrows(IllegalArgumentException.class,()->service.record(connection,record("spo2","bad-zero",collected,Map.of("at",collected,"spo2_pct",0))));
        var start=service.day(LocalDate.parse("2026-10-26"));var next=service.day(LocalDate.parse("2026-10-27"));
        assertEquals(1,((Map<?,?>)start.get("workouts")).get("session_count"));assertEquals(14,((Map<?,?>)start.get("workouts")).get("total_duration_minutes"));assertEquals(0.0,((Map<?,?>)start.get("workouts")).get("calories_kcal"));
        assertEquals(0,((Map<?,?>)next.get("workouts")).get("session_count"));assertNull(((Map<?,?>)next.get("workouts")).get("total_duration_minutes"));
        assertEquals(96.0,((Map<?,?>)next.get("spo2")).get("avg_pct"));assertEquals(0.0,((Map<?,?>)next.get("stress")).get("avg_score"));
        var range=(List<?>)service.range(LocalDate.parse("2026-10-26"),LocalDate.parse("2026-10-27")).get("days");assertEquals(14,((Map<?,?>)range.get(0)).get("workout_minutes"));assertEquals(0,((Map<?,?>)range.get(1)).get("workout_count"));assertEquals(96.0,((Map<?,?>)range.get(1)).get("spo2_avg_pct"));
        assertEquals(1L,db.queryForObject("SELECT revision FROM health_observations WHERE metric='spo2'",Long.class));assertEquals(3,db.queryForObject("SELECT count(*) FROM health_observations",Integer.class));
        for(String name:List.of("daily_activity","sleep","heart_rate","spo2","stress","workouts"))bridge.lines.add(Map.of("kind","metric","metric",name,"state","ok","count",name.equals("spo2")?0:1));
        service.queue(LocalDate.parse("2026-10-26"),LocalDate.parse("2026-10-27"));assertTrue(worker.runOne());var sync=json.valueToTree(service.status()).path("sync");assertEquals("succeeded",sync.path("state").asText());assertEquals("ok",sync.at("/metric_result/spo2/state").asText());assertEquals(0,sync.at("/metric_result/spo2/count").asInt());
        bridge.lines.add(0,record("spo2","spo2:invalid",collected,Map.of("at",collected,"spo2_pct",0)));
        service.queue(LocalDate.parse("2026-10-26"),LocalDate.parse("2026-10-27"));assertTrue(worker.runOne());sync=json.valueToTree(service.status()).path("sync");assertEquals("partial",sync.path("state").asText());assertEquals("error",sync.at("/metric_result/spo2/state").asText());assertEquals("HEALTH_RECORD_REJECTED",sync.at("/metric_result/spo2/error_code").asText());assertEquals(3,db.queryForObject("SELECT count(*) FROM health_observations",Integer.class));
    }
}
