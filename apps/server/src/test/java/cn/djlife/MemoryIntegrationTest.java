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
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
class MemoryIntegrationTest {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    final HttpClient client=HttpClient.newHttpClient();

    @BeforeEach void reset(){
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE memory_items,daily_events,captures,changes,revisions,operations CASCADE");
    }

    record Response(int status,JsonNode body){}
    Response request(String method,String path,Object payload,String key,String rev) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path));
        if(key!=null)builder.header("Idempotency-Key",key);
        if(rev!=null)builder.header("If-Match","\""+rev+"\"");
        if(payload!=null)builder.header("Content-Type","application/json");
        builder.method(method,payload==null?HttpRequest.BodyPublishers.noBody():
            HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
        var response=client.send(builder.build(),HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(),json.readTree(response.body()));
    }

    @Test void evidenceChangeRequiresReviewAndExplicitResave() throws Exception {
        UUID source=UUID.randomUUID();
        db.update("INSERT INTO captures(id,content,original_content) VALUES(?,?,?)",source,"学校来信确认面试","学校来信确认面试");
        var input=Map.of("claim","学校确认了面试","kind","fact","source_type","capture",
            "source_id",source.toString(),"expected_source_revision",1);
        String key=UUID.randomUUID().toString();
        Response created=request("POST","/memories",input,key,null);
        assertEquals(201,created.status(),created.body().toString());
        String id=created.body().at("/item/id").asText();
        assertEquals(created.body(),request("POST","/memories",input,key,null).body());
        assertEquals("capture:"+source+"@1",request("GET","/memories/context",null,null,null).body().at("/items/0/source_reference").asText());
        db.update("UPDATE captures SET content='更正后的来信',revision=revision+1 WHERE id=?",source);
        assertEquals("changed",request("GET","/memories/"+id,null,null,null).body().at("/item/source_review_state").asText());
        assertEquals(0,request("GET","/memories/context",null,null,null).body().path("items").size());
        assertEquals(1,request("GET","/memories/status",null,null,null).body().at("/counts/needs_review").asInt());
        assertEquals(412,request("PATCH","/memories/"+id,input,UUID.randomUUID().toString(),"1").status());
        var reviewed=Map.of("claim","来信更正后的事实","kind","fact","source_type","capture",
            "source_id",source.toString(),"expected_source_revision",2);
        Response edit=request("PATCH","/memories/"+id,reviewed,UUID.randomUUID().toString(),"1");
        assertEquals(200,edit.status(),edit.body().toString());
        assertEquals("current",edit.body().at("/item/source_review_state").asText());
        assertEquals(2,edit.body().at("/item/revision").asInt());
        assertEquals(412,request("POST","/memories/"+id+"/retire",null,UUID.randomUUID().toString(),"1").status());
        assertEquals(200,request("POST","/memories/"+id+"/retire",null,UUID.randomUUID().toString(),"2").status());
        assertEquals(0,request("GET","/memories/context",null,null,null).body().path("items").size());
        assertEquals(3,request("GET","/history/memory_item/"+id,null,null,null).body().path("items").size());
    }

    @Test void rejectsUnsourcedMemoryAndTracksDeletedDailyEventAndBudget() throws Exception {
        assertEquals(400,request("POST","/memories",Map.of("claim","没有来源","kind","fact"),
            UUID.randomUUID().toString(),null).status());
        UUID source=UUID.randomUUID();
        db.update("INSERT INTO daily_events(id,event_date,category,title,body,status) VALUES(?,DATE '2026-09-03','学习','阅读','读完论文','occurred')",source);
        var input=Map.of("claim","读完论文","kind","experience","source_type","daily_event","source_id",source.toString());
        Response created=request("POST","/memories",input,UUID.randomUUID().toString(),null);
        assertEquals(201,created.status(),created.body().toString());
        assertEquals(400,request("GET","/memories/context?budget_tokens=10",null,null,null).status());
        assertEquals(1,request("GET","/memories/context?budget_tokens=256",null,null,null).body().path("items").size());
        db.update("UPDATE daily_events SET deleted_at=now(),revision=revision+1 WHERE id=?",source);
        String id=created.body().at("/item/id").asText();
        assertEquals("deleted",request("GET","/memories/"+id,null,null,null).body().at("/item/source_review_state").asText());
        assertEquals(0,request("GET","/memories/context",null,null,null).body().path("items").size());
    }
}
