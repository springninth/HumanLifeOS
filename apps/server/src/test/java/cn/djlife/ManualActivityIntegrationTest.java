package cn.djlife;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
class ManualActivityIntegrationTest {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    final HttpClient client=HttpClient.newHttpClient();

    @BeforeEach void reset() {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE manual_activities, manictime_days CASCADE");
    }

    record Response(int status, JsonNode body) {}
    Response request(String method,String path,Object payload) throws Exception {
        return request(method,path,payload,null);
    }
    Response request(String method,String path,Object payload,String operationKey) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path));
        if(payload!=null)builder.header("Content-Type","application/json");
        if(operationKey!=null)builder.header("Idempotency-Key",operationKey);
        builder.method(method,payload==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
        var response=client.send(builder.build(),HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(),json.readTree(response.body()));
    }

    Map<String,Object> manual(String date,String name,int seconds) {
        return Map.of("date",date,"kind","game","name",name,"duration_seconds",seconds,"steam_account_id","12345","steam_app_id",730);
    }
    Map<String,Object> importDay(String date,String name,int seconds) {
        return Map.of("date",date,"source_id","local-manic-time-reports","source_version","test-1",
            "observations",List.of(Map.of("report_id",3,"hour_local",date+" 09:00:00","common_id",7,"application",name,"seconds",seconds)));
    }

    @Test void keyedCreateReplaysSameActivityAndRejectsChangedPayload() throws Exception {
        String key="manual-"+UUID.randomUUID();
        var original=manual("2026-09-24","Portal 2",1800);
        Response first=request("POST","/manual-activities",original,key);
        assertEquals(200,first.status(),first.body().toString());
        assertTrue(first.body().hasNonNull("id"),first.body().toString());
        assertEquals(key,first.body().path("operation_id").asText());
        Response replay=request("POST","/manual-activities",original,key);
        assertEquals(200,replay.status(),replay.body().toString());
        assertEquals(first.body(),replay.body());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM manual_activities",Integer.class));
        assertEquals(1,request("GET","/manual-activities?date=2026-09-24",null).body().path("activities").size());

        Response reused=request("POST","/manual-activities",manual("2026-09-24","Portal 3",1800),key);
        assertEquals(409,reused.status(),reused.body().toString());
        assertEquals("IDEMPOTENCY_KEY_REUSED",reused.body().path("code").asText());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM manual_activities",Integer.class));
    }

    @Test void editMoveDeleteAndRevisionConflict() throws Exception {
        Response created=request("POST","/manual-activities",manual("2026-09-24","Portal 2",1800));
        assertEquals(200,created.status(),created.body().toString());
        String id=created.body().path("id").asText();
        assertEquals("unmatched",created.body().path("relationship_status").asText());
        assertEquals(1800,request("GET","/manual-activities?date=2026-09-24",null).body().path("combined_known_seconds").asInt());
        assertEquals(409,request("PATCH","/manual-activities/"+id,Map.of("date","2026-09-25","kind","game","name","Portal 2","revision",2)).status());
        Response moved=request("PATCH","/manual-activities/"+id,Map.of("date","2026-09-25","kind","game","name","Portal 2","duration_seconds",1200,"revision",1));
        assertEquals(200,moved.status(),moved.body().toString());
        assertEquals(2,moved.body().path("revision").asInt());
        assertEquals(0,request("GET","/manual-activities?date=2026-09-24",null).body().path("activities").size());
        assertEquals(1,request("GET","/manual-activities?date=2026-09-25",null).body().path("activities").size());
        assertEquals(409,request("DELETE","/manual-activities/"+id,Map.of("revision",1)).status());
        assertEquals(200,request("DELETE","/manual-activities/"+id,Map.of("revision",2)).status());
        assertEquals(0,request("GET","/manual-activities?date=2026-09-25",null).body().path("activities").size());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM manual_activities WHERE deleted_at IS NOT NULL",Integer.class));
    }

    @Test void importSuggestsOverlapAndConfirmationPreventsDoubleCountingThroughReimport() throws Exception {
        Response created=request("POST","/manual-activities",manual("2026-09-24","Portal 2",1800));
        assertEquals(200,created.status(),created.body().toString());
        String id=created.body().path("id").asText();
        assertEquals(200,request("POST","/manictime/day-import",importDay("2026-09-24","portal-2",1200)).status());
        Response pending=request("GET","/manual-activities?date=2026-09-24",null);
        assertEquals("possible_overlap",pending.body().at("/activities/0/relationship_status").asText());
        assertEquals(1,pending.body().at("/activities/0/possible_overlaps").size());
        assertEquals(1200,pending.body().path("combined_known_seconds").asInt());
        assertEquals(1800,pending.body().path("unresolved_manual_seconds").asInt());
        var confirmation=Map.of("revision",1,"decision","same_activity","manic_common_id",7,"manic_application","portal-2");
        Response confirmed=request("PUT","/manual-activities/"+id+"/reconciliation",confirmation);
        assertEquals(200,confirmed.status(),confirmed.body().toString());
        assertEquals("same_activity",confirmed.body().path("relationship_status").asText());
        assertEquals(2,confirmed.body().path("revision").asInt());
        assertEquals(200,request("PUT","/manual-activities/"+id+"/reconciliation",confirmation).status());
        assertEquals(1200,request("GET","/manual-activities?date=2026-09-24",null).body().path("combined_known_seconds").asInt());
        assertEquals(200,request("POST","/manictime/day-import",importDay("2026-09-24","portal-2",900)).status());
        Response after=request("GET","/manual-activities?date=2026-09-24",null);
        assertEquals("source_changed",after.body().at("/activities/0/relationship_status").asText());
        assertEquals(900,after.body().path("combined_known_seconds").asInt());
        assertEquals(1800,after.body().path("unresolved_manual_seconds").asInt());
        assertEquals(1800,after.body().at("/activities/0/duration_seconds").asInt());
        assertEquals(2,after.body().at("/activities/0/revision").asInt());
        Response reconfirmed=request("PUT","/manual-activities/"+id+"/reconciliation",
            Map.of("revision",2,"decision","same_activity","manic_common_id",7,"manic_application","portal-2"));
        assertEquals(200,reconfirmed.status(),reconfirmed.body().toString());
        assertEquals("same_activity",reconfirmed.body().path("relationship_status").asText());
        assertEquals(3,reconfirmed.body().path("revision").asInt());
        assertEquals(200,request("PUT","/manual-activities/"+id+"/reconciliation",
            Map.of("revision",2,"decision","same_activity","manic_common_id",7,"manic_application","portal-2")).status());
        Response separate=request("PUT","/manual-activities/"+id+"/reconciliation",
            Map.of("revision",3,"decision","separate","manic_common_id",7,"manic_application","portal-2"));
        assertEquals(200,separate.status(),separate.body().toString());
        assertEquals(2700,request("GET","/manual-activities?date=2026-09-24",null).body().path("combined_known_seconds").asInt());
        Response moved=request("PATCH","/manual-activities/"+id,
            Map.of("date","2026-09-25","kind","game","name","Portal 2","duration_seconds",1800,"revision",4));
        assertEquals(200,moved.status(),moved.body().toString());
        assertEquals("unmatched",moved.body().path("relationship_status").asText());
        assertTrue(moved.body().path("reconciliation").isNull());
    }

    @Test void unrelatedImportChangesDoNotInvalidateConfirmationAndMissingSourceDoes() throws Exception {
        String date="2026-09-24";
        String id=request("POST","/manual-activities",manual(date,"Portal 2",1800)).body().path("id").asText();
        assertEquals(200,request("POST","/manictime/day-import",importDay(date,"Portal 2",1200)).status());
        assertEquals(200,request("PUT","/manual-activities/"+id+"/reconciliation",
            Map.of("revision",1,"decision","separate","manic_common_id",7,"manic_application","Portal 2")).status());
        var withOther=Map.of("date",date,"source_id","local-manic-time-reports","source_version","test-2",
            "observations",List.of(
                Map.of("report_id",3,"hour_local",date+" 09:00:00","common_id",7,"application","Portal 2","seconds",1200),
                Map.of("report_id",4,"hour_local",date+" 10:00:00","common_id",8,"application","Browser","seconds",600)));
        assertEquals(200,request("POST","/manictime/day-import",withOther).status());
        Response unchanged=request("GET","/manual-activities?date="+date,null);
        assertEquals("separate",unchanged.body().at("/activities/0/relationship_status").asText());
        assertEquals(3600,unchanged.body().path("combined_known_seconds").asInt());
        var changedMatch=Map.of("date",date,"source_id","local-manic-time-reports","source_version","test-3",
            "observations",List.of(
                Map.of("report_id",3,"hour_local",date+" 09:00:00","common_id",7,"application","Portal 2","seconds",900),
                Map.of("report_id",4,"hour_local",date+" 10:00:00","common_id",8,"application","Browser","seconds",600)));
        assertEquals(200,request("POST","/manictime/day-import",changedMatch).status());
        Response changed=request("GET","/manual-activities?date="+date,null);
        assertEquals("source_changed",changed.body().at("/activities/0/relationship_status").asText());
        assertEquals(1500,changed.body().path("combined_known_seconds").asInt());
        assertEquals(1800,changed.body().path("unresolved_manual_seconds").asInt());
        assertEquals(200,request("POST","/manictime/day-import",importDay(date,"Browser",600)).status());
        Response missing=request("GET","/manual-activities?date="+date,null);
        assertEquals("source_missing",missing.body().at("/activities/0/relationship_status").asText());
        assertEquals(600,missing.body().path("combined_known_seconds").asInt());
        assertEquals(1800,missing.body().path("unresolved_manual_seconds").asInt());
        assertEquals(400,request("PUT","/manual-activities/"+id+"/reconciliation",
            Map.of("revision",2,"decision","separate","manic_common_id",7,"manic_application","Portal 2")).status());
    }

    @Test void noteEditPreservesConfirmationButNameEditClearsIt() throws Exception {
        String date="2026-09-24";
        String id=request("POST","/manual-activities",manual(date,"Portal 2",1800)).body().path("id").asText();
        assertEquals(200,request("POST","/manictime/day-import",importDay(date,"Portal 2",1200)).status());
        assertEquals(200,request("PUT","/manual-activities/"+id+"/reconciliation",
            Map.of("revision",1,"decision","separate","manic_common_id",7,"manic_application","Portal 2")).status());
        Response noted=request("PATCH","/manual-activities/"+id,Map.of("date",date,"kind","game","name","Portal 2",
            "duration_seconds",1800,"steam_account_id","12345","steam_app_id",730,"note","补充说明","revision",2));
        assertEquals(200,noted.status(),noted.body().toString());
        assertEquals("separate",noted.body().path("relationship_status").asText());
        Response renamed=request("PATCH","/manual-activities/"+id,Map.of("date",date,"kind","game","name","Portal 3",
            "duration_seconds",1800,"steam_account_id","12345","steam_app_id",730,"note","补充说明","revision",3));
        assertEquals(200,renamed.status(),renamed.body().toString());
        assertEquals("unmatched",renamed.body().path("relationship_status").asText());
        assertTrue(renamed.body().path("reconciliation").isNull());
        assertNull(db.queryForObject("SELECT manic_observation_fingerprint FROM manual_activities WHERE id=?",String.class,java.util.UUID.fromString(id)));
    }

    @Test void clockTimeNoteEditKeepsRelationshipButDurationEditClearsIt() throws Exception {
        String date="2026-09-24";
        Response created=request("POST","/manual-activities",Map.of("date",date,"kind","software","name","Reader",
            "start_local","09:00:00","end_local","09:30:00"));
        String id=created.body().path("id").asText();
        assertEquals(200,request("POST","/manictime/day-import",importDay(date,"Reader",1200)).status());
        assertEquals(200,request("PUT","/manual-activities/"+id+"/reconciliation",
            Map.of("revision",1,"decision","same_activity","manic_common_id",7,"manic_application","Reader")).status());
        Response noted=request("PATCH","/manual-activities/"+id,Map.of("date",date,"kind","software","name","Reader",
            "start_local","09:00:00","end_local","09:30:00","note","补充","revision",2));
        assertEquals(200,noted.status(),noted.body().toString());
        assertEquals("same_activity",noted.body().path("relationship_status").asText());
        Response extended=request("PATCH","/manual-activities/"+id,Map.of("date",date,"kind","software","name","Reader",
            "start_local","09:00:00","end_local","09:45:00","note","补充","revision",3));
        assertEquals(200,extended.status(),extended.body().toString());
        assertEquals("possible_overlap",extended.body().path("relationship_status").asText());
        assertTrue(extended.body().path("reconciliation").isNull());
    }

    @Test void derivesDurationFromEnteredClockTimes() throws Exception {
        Response created=request("POST","/manual-activities",Map.of("date","2026-09-24","kind","software",
            "name","Reader","start_local","13:00:00","end_local","13:45:00"));
        assertEquals(200,created.status(),created.body().toString());
        assertEquals(2700,created.body().path("duration_seconds").asInt());
        assertEquals(2700,request("GET","/manual-activities?date=2026-09-24",null).body().path("combined_known_seconds").asInt());
    }
}
