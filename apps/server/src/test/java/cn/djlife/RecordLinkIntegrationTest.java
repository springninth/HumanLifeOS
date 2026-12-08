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
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.net.http.*;
import java.math.BigDecimal;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
class RecordLinkIntegrationTest {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    final HttpClient client=HttpClient.newHttpClient();
    record Response(int status,JsonNode body) {}
    @BeforeEach void reset() {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE record_links,daily_events,finance_manual_records,changes,revisions,operations CASCADE");
        db.update("UPDATE change_clock SET value=0 WHERE id=1");
    }
    Response call(String method,String path,Object body,String key,String revision) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path)).header("Content-Type","application/json");
        if(key!=null)request.header("Idempotency-Key",key);
        if(revision!=null)request.header("If-Match",revision);
        request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        var response=client.send(request.build(),HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(),json.readTree(response.body()));
    }
    String key(){return UUID.randomUUID().toString();}
    String event(String day,String title) throws Exception {
        var response=call("POST","/daily-events",Map.of("event_date",day,"category","生活","title",title,"body","经历原记录","status","occurred"),key(),null);
        assertEquals(201,response.status(),response.body().toString());return response.body().at("/item/id").asText();
    }
    String finance(String day,String title) throws Exception {
        var response=call("POST","/finance/manual-records",Map.of("event_date",day,"title",title,"kind","expense","amount","38.50","category","日常","note","餐费"),key(),null);
        assertEquals(200,response.status(),response.body().toString());return response.body().at("/item/id").asText();
    }
    Map<String,Object> link(String event,String finance,boolean reverse) {
        return reverse?Map.of("left_type","finance_manual_record","left_id",finance,"right_type","event","right_id",event):
            Map.of("left_type","event","left_id",event,"right_type","finance_manual_record","right_id",finance);
    }
    String hash(String day) throws Exception {
        var response=call("GET","/range-analyses/context?from="+day+"&to="+day,null,null,null);
        assertEquals(200,response.status(),response.body().toString());return response.body().path("context_hash").asText();
    }
    JsonNode evidence(JsonNode context,String type) {
        for(var item:context.path("evidence"))if(type.equals(item.path("source_type").asText()))return item;
        fail("Missing evidence "+type+": "+context);return null;
    }
    @Test void canonicalLinksAreReversibleVersionedAndNeverChangeMoney() throws Exception {
        String day="2026-10-09",event=event(day,"朋友聚餐"),finance=finance("2026-10-10","聚餐餐费");
        String before=hash(day),operation=key();
        var created=call("POST","/record-links",link(event,finance,false),operation,null);
        assertEquals(200,created.status(),created.body().toString());
        String id=created.body().at("/item/id").asText();
        assertEquals("event",created.body().at("/item/left_type").asText());
        assertEquals(created.body(),call("POST","/record-links",link(event,finance,true),operation,null).body());
        long cursor=db.queryForObject("SELECT value FROM change_clock WHERE id=1",Long.class);
        var duplicate=call("POST","/record-links",link(event,finance,true),key(),null);
        assertEquals(id,duplicate.body().at("/item/id").asText());
        assertEquals(cursor,db.queryForObject("SELECT value FROM change_clock WHERE id=1",Long.class));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM record_links",Integer.class));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM revisions WHERE object_type='record_link'",Integer.class));
        assertNotEquals(before,hash(day));
        var left=call("GET","/record-links?type=event&id="+event,null,null,null).body();
        assertEquals("same_experience",left.path("scope").asText());
        assertEquals(finance,left.at("/items/0/target_id").asText());
        assertTrue(left.at("/items/0/target_available").asBoolean());
        assertEquals("2026-10-10",left.at("/items/0/target_date").asText());
        assertEquals("expense",left.at("/items/0/target_kind").asText());
        var right=call("GET","/record-links?type=finance_manual_record&id="+finance,null,null,null).body();
        assertEquals(event,right.at("/items/0/target_id").asText());
        assertEquals("occurred",right.at("/items/0/target_status").asText());
        var context=call("GET","/context/day?date="+day,null,null,null).body();
        assertEquals(finance,evidence(context,"daily_event").at("/related_manual_finance/0/id").asText());
        assertEquals(id,evidence(context,"record_link").path("id").asText());
        assertTrue(evidence(context,"record_link").path("text").asText().contains("2026-10-10"));
        String relationshipText=evidence(context,"record_link").path("text").asText();
        assertTrue(relationshipText.contains("实际手工金额 38.50"));
        assertTrue(relationshipText.contains("类型 expense"));
        assertTrue(relationshipText.contains("event:"+event+"@1"));
        assertTrue(relationshipText.contains("状态 occurred"));
        assertTrue(relationshipText.contains("finance_manual_record:"+finance+"@1"));
        assertEquals(0,context.path("evidence").findValuesAsText("source_type").stream().filter("finance_manual_record"::equals).count());
        String linked=hash(day);
        assertEquals(428,call("DELETE","/record-links/"+id,null,key(),null).status());
        assertEquals(412,call("DELETE","/record-links/"+id,null,key(),"\"9\"").status());
        String unlinkKey=key();var unlink=call("DELETE","/record-links/"+id,null,unlinkKey,"\"1\"");
        assertEquals(200,unlink.status(),unlink.body().toString());
        assertEquals(2,unlink.body().at("/item/revision").asInt());
        assertEquals(unlink.body(),call("DELETE","/record-links/"+id,null,unlinkKey,"\"1\"").body());
        assertNotEquals(linked,hash(day));assertEquals(before,hash(day));
        assertEquals(0,call("GET","/record-links?type=event&id="+event,null,null,null).body().path("items").size());
        assertEquals(412,call("DELETE","/record-links/"+id,null,key(),"\"1\"").status());
        assertEquals(1,db.queryForObject("SELECT revision FROM daily_events WHERE id=?",Integer.class,UUID.fromString(event)));
        assertEquals(1,db.queryForObject("SELECT revision FROM finance_manual_records WHERE id=?",Integer.class,UUID.fromString(finance)));
        assertEquals(0,new BigDecimal("38.50").compareTo(db.queryForObject("SELECT amount FROM finance_manual_records WHERE id=?",BigDecimal.class,UUID.fromString(finance))));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM finance_manual_records WHERE deleted_at IS NULL",Integer.class));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM daily_events WHERE deleted_at IS NULL",Integer.class));
        var readded=call("POST","/record-links",link(event,finance,false),key(),null);
        assertEquals(200,readded.status());assertNotEquals(id,readded.body().at("/item/id").asText());
        assertEquals(2,call("GET","/history/record_link/"+id,null,null,null).body().path("items").size());
        assertEquals(2,call("GET","/export",null,null,null).body().path("record_links").size());
        String beforeMoneyEdit=hash(day);
        var moneyEdit=call("PATCH","/finance/manual-records/"+finance,
            Map.of("event_date","2026-10-10","title","聚餐餐费","kind","expense","amount","42.75","category","日常","note","餐费修订"),key(),"\"1\"");
        assertEquals(200,moneyEdit.status(),moneyEdit.body().toString());
        assertNotEquals(beforeMoneyEdit,hash(day));
        var editedContext=call("GET","/context/day?date="+day,null,null,null).body();
        var editedRelation=evidence(editedContext,"record_link");
        assertEquals(2,editedRelation.path("finance_revision").asInt());
        assertTrue(editedRelation.path("text").asText().contains("实际手工金额 42.75"));
        assertTrue(editedRelation.path("text").asText().contains("finance_manual_record:"+finance+"@2"));
        assertEquals(0,editedContext.path("evidence").findValuesAsText("source_type").stream().filter("finance_manual_record"::equals).count());
    }
    @Test void optionsAndUnavailableTargetsKeepInspectionWithoutPermittingNewLinks() throws Exception {
        String event=event("2026-10-09","聚餐甲"),later=event("2026-10-10","聚餐乙"),finance=finance("2026-10-09","聚餐支付");
        String q=URLEncoder.encode("聚餐",StandardCharsets.UTF_8);
        var options=call("GET","/record-links/options?type=event&q="+q+"&limit=1",null,null,null);
        assertEquals(200,options.status());assertEquals(1,options.body().path("items").size());
        assertEquals(later,options.body().at("/items/0/id").asText());
        assertEquals(400,call("GET","/record-links/options?type=event&limit=51",null,null,null).status());
        assertEquals(400,call("GET","/record-links/options?type=event&q="+"x".repeat(101),null,null,null).status());
        assertEquals(400,call("GET","/record-links?type=source&id="+event,null,null,null).status());
        assertEquals(400,call("POST","/record-links",Map.of("left_type","event","left_id",event,"right_type","event","right_id",later),key(),null).status());
        assertEquals(409,call("POST","/record-links",link(event,key(),false),key(),null).status());
        String id=call("POST","/record-links",link(event,finance,false),key(),null).body().at("/item/id").asText();
        String hash=hash("2026-10-09");
        assertEquals(200,call("DELETE","/finance/manual-records/"+finance,null,key(),"\"1\"").status());
        var unavailable=call("GET","/record-links?type=event&id="+event,null,null,null).body();
        assertEquals(id,unavailable.at("/items/0/id").asText());assertFalse(unavailable.at("/items/0/target_available").asBoolean());
        assertNotEquals(hash,hash("2026-10-09"));
        var context=call("GET","/context/day?date=2026-10-09",null,null,null).body();
        assertEquals(0,evidence(context,"daily_event").path("related_manual_finance").size());
        assertFalse(evidence(context,"record_link").path("finance_available").asBoolean());
        assertTrue(evidence(context,"record_link").path("finance_amount").isNull());
        assertTrue(evidence(context,"record_link").path("text").asText().contains("已失效，不是有效金额事实"));
        assertFalse(evidence(context,"record_link").path("text").asText().contains("38.50"));
        assertEquals(409,call("POST","/record-links",link(later,finance,false),key(),null).status());
        assertEquals(0,call("GET","/record-links/options?type=finance_manual_record&q="+q,null,null,null).body().path("items").size());
        assertEquals(200,call("POST","/daily-events/"+event+"/delete",null,key(),"\"1\"").status());
        assertFalse(call("GET","/record-links?type=finance_manual_record&id="+finance,null,null,null).body().at("/items/0/target_available").asBoolean());
        assertEquals(409,call("POST","/record-links",link(event,finance,false),key(),null).status());
        assertEquals(200,call("DELETE","/record-links/"+id,null,key(),"\"1\"").status());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM finance_manual_records WHERE id=?",Integer.class,UUID.fromString(finance)));
        assertEquals(2,db.queryForObject("SELECT revision FROM finance_manual_records WHERE id=?",Integer.class,UUID.fromString(finance)));
    }
    @Test void dayContextGroupsSharedFinanceByEventAndSkipsDeletedTargets() throws Exception {
        String day="2026-10-09";
        String first=event(day,"聚餐"),second=event(day,"路程"),unlinked=event(day,"独立事项");
        String older=finance(day,"共同付款"),newer=finance("2026-10-10","后续付款");
        for(var pair:List.of(link(first,older,false),link(first,newer,false),link(second,older,false),link(unlinked,newer,false)))
            assertEquals(200,call("POST","/record-links",pair,key(),null).status());
        var beforeDelete=call("GET","/context/day?date="+day,null,null,null);
        assertEquals(200,beforeDelete.status(),beforeDelete.body().toString());
        for(var item:beforeDelete.body().path("evidence"))if("daily_event".equals(item.path("source_type").asText())&&first.equals(item.path("id").asText())) {
            assertEquals(newer,item.at("/related_manual_finance/0/id").asText());
            assertEquals(older,item.at("/related_manual_finance/1/id").asText());
        }
        assertEquals(200,call("DELETE","/finance/manual-records/"+newer,null,key(),"\"1\"").status());

        var context=call("GET","/context/day?date="+day,null,null,null);
        assertEquals(200,context.status(),context.body().toString());
        Map<String,JsonNode> byId=new HashMap<>();
        for(var item:context.body().path("evidence"))if("daily_event".equals(item.path("source_type").asText()))byId.put(item.path("id").asText(),item);
        assertEquals(Set.of(first,second,unlinked),byId.keySet());
        assertEquals(older,byId.get(first).at("/related_manual_finance/0/id").asText());
        assertEquals(1,byId.get(first).path("related_manual_finance").size());
        assertEquals(older,byId.get(second).at("/related_manual_finance/0/id").asText());
        assertEquals(0,byId.get(unlinked).path("related_manual_finance").size());
        assertFalse(byId.get(first).path("related_manual_finance").get(0).has("event_id"));
    }
}
