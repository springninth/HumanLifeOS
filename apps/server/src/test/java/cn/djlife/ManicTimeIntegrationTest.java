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

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
class ManicTimeIntegrationTest {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    final HttpClient client=HttpClient.newHttpClient();

    @BeforeEach void reset(){
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE manictime_days CASCADE");
    }
    record Response(int status,JsonNode body){}
    Response request(String method,String path,Object payload) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path));
        if(payload!=null)builder.header("Content-Type","application/json");
        builder.method(method,payload==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
        var response=client.send(builder.build(),HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(),json.readTree(response.body()));
    }
    Map<String,Object> row(int report,String hour,int app,String name,int seconds){
        return Map.of("report_id",report,"hour_local",hour,"common_id",app,"application",name,"seconds",seconds);
    }
    Map<String,Object> payload(List<Map<String,Object>> rows){
        return payload("2026-09-24",rows);
    }
    Map<String,Object> payload(String date,List<Map<String,Object>> rows){
        return Map.of("date",date,"source_id","local-manic-time-reports",
            "source_version","ManicTime/Applications@1.0.0.0","observations",rows);
    }
    @Test void importsIdempotentlyReplacesAtomicallyAndMakesActivityOnlyDayDiscoverable() throws Exception {
        String day="2026-09-24",hour="2026-09-24 08:00:00";
        assertFalse(request("GET","/manictime/day?date="+day,null).body().path("available").asBoolean());
        var first=payload(List.of(row(3,hour,1,"Code",1200),row(3,hour,2,"Browser",800)));
        Response created=request("POST","/manictime/day-import",first);
        assertEquals(200,created.status(),created.body().toString());
        assertTrue(created.body().path("changed").asBoolean());
        assertEquals(2000,created.body().path("total_seconds").asInt());
        assertEquals(2,created.body().path("applications").size());
        assertEquals(1,created.body().path("hours").size());
        assertEquals(hour,created.body().at("/hours/0/hour_local").asText());
        String imported=created.body().path("imported_at").asText();
        Response repeat=request("POST","/manictime/day-import",payload(List.of(row(3,hour,2,"Browser",800),row(3,hour,1,"Code",1200))));
        assertEquals(200,repeat.status(),repeat.body().toString());
        assertFalse(repeat.body().path("changed").asBoolean());
        assertEquals(imported,repeat.body().path("imported_at").asText());
        assertEquals(2,db.queryForObject("SELECT count(*) FROM manictime_observations",Integer.class));
        Response range=request("GET","/context/range?from="+day+"&to="+day,null);
        assertEquals(1,range.body().at("/days/0/app_activity").asInt());
        assertEquals(1,range.body().at("/totals/evidence_days").asInt());
        assertEquals(1,range.body().at("/totals/app_activity").asInt());
        assertEquals(0,request("GET","/context/day?date="+day,null).body().path("evidence").size());
        Response replaced=request("POST","/manictime/day-import",payload(List.of(row(3,hour,1,"Code",100))));
        assertTrue(replaced.body().path("changed").asBoolean());
        assertEquals(100,replaced.body().path("total_seconds").asInt());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM manictime_observations",Integer.class));
    }
    @Test void keepsSmallSourceHourlyOveragesAndExplainsThemOnlyOnAffectedDays() throws Exception {
        for(var sample:List.of(Map.entry("2026-09-11",3602),Map.entry("2026-09-17",3603))){
            String date=sample.getKey(),hour=date+(date.equals("2026-09-11")?" 10:00:00":" 18:00:00");
            Response imported=request("POST","/manictime/day-import",payload(date,List.of(
                row(3,hour,1,"Code",1800),row(3,hour,2,"Browser",sample.getValue()-1800))));
            assertEquals(200,imported.status(),imported.body().toString());
            Response fetched=request("GET","/manictime/day?date="+date,null);
            assertEquals(sample.getValue().intValue(),fetched.body().path("total_seconds").asInt());
            assertEquals(sample.getValue().intValue(),fetched.body().at("/hours/0/seconds").asInt());
            assertTrue(fetched.body().path("note").asText().contains("来源小时汇总含最多5秒误差，未截断"));
        }
        String date="2026-09-24",hour=date+" 08:00:00";
        Response ordinary=request("POST","/manictime/day-import",payload(List.of(row(3,hour,1,"Code",3600))));
        assertEquals(200,ordinary.status(),ordinary.body().toString());
        assertFalse(request("GET","/manictime/day?date="+date,null).body().path("note").asText().contains("来源小时汇总"));
        Response edge=request("POST","/manictime/day-import",payload(List.of(
            row(3,hour,1,"Code",3600),row(3,hour,2,"Browser",5))));
        assertEquals(200,edge.status(),edge.body().toString());
        assertEquals(3605,edge.body().at("/hours/0/seconds").asInt());
    }
    @Test void rejectsInvalidOrEmptySnapshotWithoutErasingPriorRows() throws Exception {
        String hour="2026-09-24 08:00:00";
        assertEquals(200,request("POST","/manictime/day-import",payload(List.of(row(3,hour,1,"Code",600)))).status());
        List<List<Map<String,Object>>> invalid=List.of(
            List.of(),
            List.of(row(3,"2026-09-25 08:00:00",1,"Code",600)),
            List.of(row(3,hour,1,"Code",1803),row(3,hour,2,"Browser",1803)),
            List.of(row(3,hour,1,"Code",3601)),
            List.of(row(3,hour,1,"Code",100),row(3,hour,1,"Code",100)),
            List.of(row(3,"2026-09-24 08:30:00",1,"Code",100)),
            List.of(row(3,hour,1," ",100)));
        for(var rows:invalid)assertEquals(400,request("POST","/manictime/day-import",payload(rows)).status(),rows.toString());
        assertEquals(600,request("GET","/manictime/day?date=2026-09-24",null).body().path("total_seconds").asInt());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM manictime_observations",Integer.class));
    }

    @Test void trendAggregatesOnlyRecordedDaysAndReflectsSnapshotReplacement() throws Exception {
        String base="/manictime/trend?from=2026-09-24&to=2026-10-02";
        Response empty=request("GET",base,null);
        assertEquals(200,empty.status());
        assertEquals(0,empty.body().path("recorded_days").asInt());
        assertEquals(0,empty.body().path("daily").size());
        assertEquals(0,empty.body().path("monthly").size());
        assertEquals(0,empty.body().path("applications").size());

        assertEquals(200,request("POST","/manictime/day-import",payload("2026-09-24",List.of(
            row(3,"2026-09-24 08:00:00",1,"Code",1200),
            row(3,"2026-09-24 08:00:00",2,"Browser",800)))).status());
        assertEquals(200,request("POST","/manictime/day-import",payload("2026-10-02",List.of(
            row(4,"2026-10-02 09:00:00",1,"Code",500),
            row(4,"2026-10-02 09:00:00",3,"Game Launcher",600)))).status());
        Response trend=request("GET",base,null);
        assertEquals(200,trend.status(),trend.body().toString());
        assertEquals("2026-09-24",trend.body().path("from").asText());
        assertEquals("2026-10-02",trend.body().path("to").asText());
        assertEquals(2,trend.body().path("recorded_days").asInt());
        assertEquals(3100,trend.body().path("total_seconds").asInt());
        assertEquals(2,trend.body().path("daily").size());
        assertEquals("2026-09-24",trend.body().at("/daily/0/date").asText());
        assertEquals("2026-10-02",trend.body().at("/daily/1/date").asText());
        assertEquals(2,trend.body().path("monthly").size());
        assertEquals("2026-09",trend.body().at("/monthly/0/month").asText());
        assertEquals(2000,trend.body().at("/monthly/0/total_seconds").asInt());
        assertEquals("2026-10",trend.body().at("/monthly/1/month").asText());
        assertEquals(1100,trend.body().at("/monthly/1/total_seconds").asInt());
        assertEquals(1700,trend.body().at("/applications/0/seconds").asInt());
        assertEquals("Code",trend.body().at("/applications/0/name").asText());
        assertEquals(800,trend.body().at("/applications/1/seconds").asInt());

        assertEquals(200,request("POST","/manictime/day-import",payload("2026-09-24",List.of(
            row(3,"2026-09-24 08:00:00",1,"Code",100)))).status());
        Response replaced=request("GET",base,null);
        assertEquals(1200,replaced.body().path("total_seconds").asInt());
        assertEquals(600,replaced.body().at("/applications/0/seconds").asInt());
        assertEquals(2,replaced.body().path("applications").size());
        assertFalse(replaced.body().path("applications").findValuesAsText("name").contains("Browser"));
    }

    @Test void trendRejectsInvalidOrOversizedRanges() throws Exception {
        for(String range:List.of(
            "from=2026-10-02&to=2026-09-24",
            "from=2024-01-01&to=2026-01-01",
            "from=2026-02-30&to=2026-03-01")){
            assertEquals(400,request("GET","/manictime/trend?"+range,null).status(),range);
        }
        assertEquals(200,request("GET","/manictime/trend?from=2024-01-01&to=2025-12-30",null).status());
    }
}
