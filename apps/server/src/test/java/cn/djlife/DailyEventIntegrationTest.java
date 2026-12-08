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
import java.util.UUID;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
class DailyEventIntegrationTest {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    final HttpClient client=HttpClient.newHttpClient();

    @BeforeEach void reset(){
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE daily_events,collections,projects,captures,changes,revisions,operations CASCADE");
    }

    record Response(int status,JsonNode body){}
    Response request(String method,String path,Object payload,String key,String revision) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path));
        if(key!=null)builder.header("Idempotency-Key",key);
        if(revision!=null)builder.header("If-Match","\""+revision+"\"");
        if(payload!=null)builder.header("Content-Type","application/json");
        builder.method(method,payload==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
        var response=client.send(builder.build(),HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(),json.readTree(response.body()));
    }
    @Test void keepsTwoEventsFullTextAndLinksAcrossEditContextAndTrash() throws Exception {
        UUID project=UUID.randomUUID(),capture=UUID.randomUUID(),collection=UUID.randomUUID();
        db.update("INSERT INTO projects(id,title,status) VALUES(?,?,'active')",project,"申请");
        db.update("INSERT INTO captures(id,content,original_content) VALUES(?,?,?)",capture,"原始邮件摘录","原始邮件摘录");
        db.update("INSERT INTO collections(id,title,kind,occurred_on) VALUES(?,?,?,DATE '2026-09-03')",collection,"准考证","other");
        var first=java.util.Map.of("event_date","2026-09-03","category","邮件往来","title","赵老师回信","body","完整正文\n\n第二段：请补材料。","status","occurred","project_id",project.toString(),"source_capture_id",capture.toString(),"collection_id",collection.toString());
        var second=java.util.Map.of("event_date","2026-09-03","category","考核与行程","title","苏州机试行程","body","D3142 停运；改签待定。","status","changed");
        String key1=UUID.randomUUID().toString(),key2=UUID.randomUUID().toString();
        Response created=request("POST","/daily-events",first,key1,null);
        assertEquals(201,created.status(),created.body().toString());
        String id=created.body().at("/item/id").asText();
        assertEquals(id,request("POST","/daily-events",first,key1,null).body().at("/item/id").asText());
        assertEquals(409,request("POST","/daily-events",second,key1,null).status());
        assertEquals(201,request("POST","/daily-events",second,key2,null).status());
        Response listed=request("GET","/daily-events?date=2026-09-03",null,null,null);
        assertEquals(2,listed.body().path("items").size());
        assertEquals("完整正文\n\n第二段：请补材料。",request("GET","/daily-events/"+id,null,null,null).body().at("/item/body").asText());
        assertEquals(1,request("GET","/daily-events?q=%E8%B5%B5%E8%80%81%E5%B8%88",null,null,null).body().path("items").size());
        JsonNode evidence=request("GET","/context/day?date=2026-09-03",null,null,null).body().path("evidence");
        JsonNode eventEvidence=null;
        for(JsonNode item:evidence)if(id.equals(item.path("id").asText()))eventEvidence=item;
        assertNotNull(eventEvidence);
        assertEquals("daily_event",eventEvidence.path("source_type").asText());
        assertEquals("完整正文\n\n第二段：请补材料。",eventEvidence.path("text").asText());
        assertEquals("daily_event:"+id+"@1",eventEvidence.path("reference").asText());
        assertEquals(collection.toString(),eventEvidence.path("collection_id").asText());
        assertEquals(2,request("GET","/context/range?from=2026-09-03&to=2026-09-04",null,null,null).body().at("/totals/daily_events").asInt());
        assertEquals(2,request("GET","/insights?from=2026-09-03&to=2026-09-04",null,null,null).body().at("/monthly/0/daily_events").asInt());

        var edited=java.util.Map.of("event_date","2026-09-04","category","申请与活动材料","title","回信与补交材料","body","完整新正文","status","planned","project_id",project.toString());
        assertEquals(428,request("PATCH","/daily-events/"+id,edited,UUID.randomUUID().toString(),null).status());
        assertEquals(412,request("PATCH","/daily-events/"+id,edited,UUID.randomUUID().toString(),"2").status());
        Response updated=request("PATCH","/daily-events/"+id,edited,UUID.randomUUID().toString(),"1");
        assertEquals(200,updated.status(),updated.body().toString());
        assertEquals(2,updated.body().at("/item/revision").asInt());
        assertEquals(1,request("GET","/daily-events?date=2026-09-03",null,null,null).body().path("items").size());
        assertEquals(1,request("GET","/daily-events?date=2026-09-04",null,null,null).body().path("items").size());
        assertEquals("planned",request("GET","/context/day?date=2026-09-04",null,null,null).body().path("evidence").get(0).path("status").asText());
        assertEquals(200,request("POST","/daily-events/"+id+"/delete",null,UUID.randomUUID().toString(),"2").status());
        assertEquals(0,request("GET","/daily-events?date=2026-09-04",null,null,null).body().path("items").size());
        assertEquals(1,request("GET","/daily-events?date=2026-09-04&trash=true",null,null,null).body().path("items").size());
        assertEquals(1,request("GET","/context/range?from=2026-09-03&to=2026-09-04",null,null,null).body().at("/totals/daily_events").asInt());
        assertEquals(200,request("POST","/daily-events/"+id+"/restore",null,UUID.randomUUID().toString(),"3").status());
        assertEquals(1,request("GET","/daily-events?date=2026-09-04",null,null,null).body().path("items").size());
        assertEquals(4,request("GET","/history/daily_event/"+id,null,null,null).body().path("items").size());
    }

    @Test void sourceRevisionRequiresExplicitConfirmationAndKeepsHistory() throws Exception {
        UUID source=UUID.randomUUID();
        db.update("INSERT INTO captures(id,content,original_content) VALUES(?,?,?)",source,"原文","原文");
        Map<String,Object> event=Map.of("event_date","2026-09-03","category","邮件","title","申请结果","body","已收到回复", "source_capture_id",source.toString(),"source_excerpt","邮件第一段");
        Response created=request("POST","/daily-events",event,UUID.randomUUID().toString(),null);
        assertEquals(201,created.status(),created.body().toString());
        String id=created.body().at("/item/id").asText();
        assertEquals("current",created.body().at("/item/source_review_state").asText());
        assertEquals(1,created.body().at("/item/source_capture_revision").asInt());
        assertEquals("邮件第一段",created.body().at("/item/source_excerpt").asText());
        db.update("UPDATE captures SET content='改动后原文',revision=2 WHERE id=?",source);
        assertEquals("changed",request("GET","/daily-events/"+id,null,null,null).body().at("/item/source_review_state").asText());
        assertEquals(412,request("POST","/daily-events/"+id+"/confirm-source",Map.of("expected_source_revision",1),UUID.randomUUID().toString(),"1").status());
        assertEquals(412,request("POST","/daily-events",Map.of("event_date","2026-09-03","category","邮件","title","旧预览","body","正文","source_capture_id",source.toString(),"expected_source_revision",1),UUID.randomUUID().toString(),null).status());
        assertEquals(2,request("GET","/daily-events?date=2026-09-03",null,null,null).body().at("/items/0/source_current_revision").asInt());
        JsonNode context=request("GET","/context/day?date=2026-09-03",null,null,null).body().path("evidence");
        JsonNode eventEvidence=null;
        for(JsonNode candidate:context)if(id.equals(candidate.path("id").asText()))eventEvidence=candidate;
        assertNotNull(eventEvidence);
        assertEquals("changed",eventEvidence.path("source_review_state").asText());
        Map<String,Object> edit=Map.of("event_date","2026-09-03","category","邮件","title","申请结果","body","人工整理后的正文", "source_capture_id",source.toString(),"source_excerpt","应被忽略的新摘录");
        Response edited=request("PATCH","/daily-events/"+id,edit,UUID.randomUUID().toString(),"1");
        assertEquals(200,edited.status(),edited.body().toString());
        assertEquals("changed",edited.body().at("/item/source_review_state").asText());
        assertEquals(1,edited.body().at("/item/source_capture_revision").asInt());
        assertEquals("邮件第一段",edited.body().at("/item/source_excerpt").asText());
        String key=UUID.randomUUID().toString();
        Response confirmed=request("POST","/daily-events/"+id+"/confirm-source",Map.of("expected_source_revision",2),key,"2");
        assertEquals(200,confirmed.status(),confirmed.body().toString());
        assertEquals("current",confirmed.body().at("/item/source_review_state").asText());
        assertEquals(2,confirmed.body().at("/item/source_capture_revision").asInt());
        assertEquals("邮件第一段",confirmed.body().at("/item/source_excerpt").asText());
        assertEquals(3,confirmed.body().at("/item/revision").asInt());
        assertEquals(confirmed.body(),request("POST","/daily-events/"+id+"/confirm-source",Map.of("expected_source_revision",2),key,"2").body());
        assertEquals(409,request("POST","/daily-events/"+id+"/confirm-source",Map.of("source_excerpt","不同内容"),key,"2").status());
        assertEquals(428,request("POST","/daily-events/"+id+"/confirm-source",Map.of(),UUID.randomUUID().toString(),null).status());
        assertEquals(412,request("POST","/daily-events/"+id+"/confirm-source",Map.of(),UUID.randomUUID().toString(),"2").status());
        assertEquals(3,request("GET","/history/daily_event/"+id,null,null,null).body().path("items").size());
    }

    @Test void legacyUntrackedAndDeletedSourceCannotBeConfirmed() throws Exception {
        UUID source=UUID.randomUUID(),eventId=UUID.randomUUID();
        db.update("INSERT INTO captures(id,content,original_content) VALUES(?,?,?)",source,"旧来源","旧来源");
        db.update("INSERT INTO daily_events(id,event_date,category,title,body,source_capture_id) VALUES(?,DATE '2026-09-03','邮件','旧事件','正文',?)",eventId,source);
        assertEquals("untracked",request("GET","/daily-events/"+eventId,null,null,null).body().at("/item/source_review_state").asText());
        db.update("UPDATE captures SET deleted_at=now(),revision=revision+1 WHERE id=?",source);
        assertEquals("deleted",request("GET","/daily-events/"+eventId,null,null,null).body().at("/item/source_review_state").asText());
        assertEquals(409,request("POST","/daily-events/"+eventId+"/confirm-source",Map.of(),UUID.randomUUID().toString(),"1").status());
        Map<String,Object> newEvent=Map.of("event_date","2026-09-03","category","邮件","title","新事件","body","正文","source_capture_id",source.toString());
        assertEquals(409,request("POST","/daily-events",newEvent,UUID.randomUUID().toString(),null).status());
    }

    @Test void changingAndRemovingSourceRefreshesOrClearsSnapshot() throws Exception {
        UUID first=UUID.randomUUID(),second=UUID.randomUUID();
        db.update("INSERT INTO captures(id,content,original_content) VALUES(?,?,?)",first,"甲","甲");
        db.update("INSERT INTO captures(id,content,original_content,revision) VALUES(?,?,?,3)",second,"乙","乙");
        Map<String,Object> linked=Map.of("event_date","2026-09-03","category","材料","title","证据","body","正文","source_capture_id",first.toString(),"source_excerpt","甲摘录");
        Response created=request("POST","/daily-events",linked,UUID.randomUUID().toString(),null);
        assertEquals(201,created.status(),created.body().toString());
        String id=created.body().at("/item/id").asText();
        Map<String,Object> switched=Map.of("event_date","2026-09-03","category","材料","title","证据","body","正文","source_capture_id",second.toString(),"source_excerpt","乙摘录","expected_source_revision",3);
        Response updated=request("PATCH","/daily-events/"+id,switched,UUID.randomUUID().toString(),"1");
        assertEquals(200,updated.status(),updated.body().toString());
        assertEquals(3,updated.body().at("/item/source_capture_revision").asInt());
        assertEquals("乙摘录",updated.body().at("/item/source_excerpt").asText());
        Map<String,Object> unlinked=Map.of("event_date","2026-09-03","category","材料","title","证据","body","正文");
        Response removed=request("PATCH","/daily-events/"+id,unlinked,UUID.randomUUID().toString(),"2");
        assertEquals(200,removed.status(),removed.body().toString());
        assertEquals("none",removed.body().at("/item/source_review_state").asText());
        assertTrue(removed.body().at("/item/source_capture_revision").isNull());
        assertTrue(removed.body().at("/item/source_excerpt").isNull());
    }

    @Test void findsActiveEventsByCaptureAcrossDatesAndKeepsOtherFilters() throws Exception {
        UUID source=UUID.randomUUID(),other=UUID.randomUUID();
        db.update("INSERT INTO captures(id,content,original_content) VALUES(?,? ,?)",source,"完整来源","完整来源");
        db.update("INSERT INTO captures(id,content,original_content) VALUES(?,? ,?)",other,"别的来源","别的来源");
        UUID active=UUID.randomUUID(),deleted=UUID.randomUUID();
        db.update("INSERT INTO daily_events(id,event_date,category,title,body,source_capture_id) VALUES(?,DATE '2026-09-04','邮件','跨日事项','完整正文',?)",active,source);
        db.update("INSERT INTO daily_events(id,event_date,category,title,body,source_capture_id,deleted_at) VALUES(?,DATE '2026-09-03','邮件','旧事项','已删除',?,now())",deleted,source);
        db.update("INSERT INTO daily_events(id,event_date,category,title,body,source_capture_id) VALUES(?,DATE '2026-09-04','邮件','其他事项','完整正文',?)",UUID.randomUUID(),other);
        String filter="/daily-events?source_capture_id="+source;
        Response found=request("GET",filter,null,null,null);
        assertEquals(200,found.status());
        assertEquals(1,found.body().path("items").size());
        assertEquals(active.toString(),found.body().at("/items/0/id").asText());
        assertEquals("2026-09-04",found.body().at("/items/0/event_date").asText());
        assertEquals(0,request("GET",filter+"&date=2026-09-03",null,null,null).body().path("items").size());
        assertEquals(1,request("GET",filter+"&from=2026-09-03&to=2026-09-04&q=%E8%B7%A8%E6%97%A5",null,null,null).body().path("items").size());
        assertEquals(0,request("GET",filter+"&q=%E5%85%B6%E4%BB%96",null,null,null).body().path("items").size());
        assertEquals(deleted.toString(),request("GET",filter+"&trash=true",null,null,null).body().at("/items/0/id").asText());
        assertEquals(400,request("GET",filter+"&date=2026-09-03&from=2026-09-03&to=2026-09-04",null,null,null).status());
    }
}
