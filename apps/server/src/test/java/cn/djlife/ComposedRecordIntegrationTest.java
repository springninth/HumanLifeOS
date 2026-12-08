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
import java.net.http.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
class ComposedRecordIntegrationTest {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    final HttpClient client=HttpClient.newHttpClient();
    record Response(int status,JsonNode body) {}

    @BeforeEach void reset() {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE record_links,daily_events,finance_manual_records,collections,finance_accounts,changes,revisions,operations CASCADE");
        db.update("UPDATE change_clock SET value=0 WHERE id=1");
    }
    Response call(String method,String path,Object body,String key) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path)).header("Content-Type","application/json");
        if(key!=null)request.header("Idempotency-Key",key);
        request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        var response=client.send(request.build(),HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(),json.readTree(response.body()));
    }
    String key(){return UUID.randomUUID().toString();}
    Map<String,Object> event(){return Map.of("event_date","2026-10-09","category","生活","title","朋友聚餐","body","当日经历","status","occurred");}
    Map<String,Object> finance(String kind){return Map.of("event_date","2026-10-10","title","聚餐结账","kind",kind,"amount","38.50","category","日常","note","次日支付");}
    Map<String,Object> collection(){return Map.of("title","聚餐票据","kind","ticket","notes","留存票据");}
    Map<String,Object> input(Object collection,Object finance) {
        var body=new LinkedHashMap<String,Object>();body.put("event",event());
        if(collection!=null)body.put("collection",collection);
        if(finance!=null)body.put("finance",finance);
        return body;
    }
    void counts(int collections,int events,int finance,int links,int changes,int operations) {
        assertEquals(collections,db.queryForObject("SELECT count(*) FROM collections",Integer.class));
        assertEquals(events,db.queryForObject("SELECT count(*) FROM daily_events",Integer.class));
        assertEquals(finance,db.queryForObject("SELECT count(*) FROM finance_manual_records",Integer.class));
        assertEquals(links,db.queryForObject("SELECT count(*) FROM record_links",Integer.class));
        assertEquals(changes,db.queryForObject("SELECT count(*) FROM changes",Integer.class));
        assertEquals(changes,db.queryForObject("SELECT count(*) FROM revisions",Integer.class));
        assertEquals(operations,db.queryForObject("SELECT count(*) FROM operations",Integer.class));
        assertEquals((long)changes,db.queryForObject("SELECT value FROM change_clock WHERE id=1",Long.class));
    }

    @Test void createsOneAtomicCommandWithIndependentDatesAndDeduplicatesRetry() throws Exception {
        String key=key();var payload=input(collection(),finance("expense"));
        var created=call("POST","/composed-records",payload,key);
        assertEquals(201,created.status(),created.body().toString());
        JsonNode body=created.body();
        assertEquals(key,body.path("operation_id").asText());
        assertEquals(4,body.path("committed_change_cursor").asLong());
        assertEquals("2026-10-09",body.at("/item/event_date").asText());
        assertEquals("2026-10-09",body.at("/collection/occurred_on").asText());
        assertTrue(body.at("/collection/amount").isNull());
        assertEquals("2026-10-10",body.at("/finance/event_date").asText());
        assertEquals(body.at("/collection/id"),body.at("/item/collection_id"));
        assertEquals(body.at("/collection/id"),body.at("/finance/collection_id"));
        assertEquals("same_experience",body.at("/link/relation_type").asText());
        assertEquals(body.at("/item/id"),body.at("/link/left_id"));
        assertEquals(body.at("/finance/id"),body.at("/link/right_id"));
        assertEquals(body,call("POST","/composed-records",payload,key).body());
        counts(1,1,1,1,4,1);
        assertEquals(409,call("POST","/composed-records",input(collection(),finance("transfer")),key).status());
        assertEquals(body.at("/item/id"),call("GET","/daily-events/"+body.at("/item/id").asText(),null,null).body().at("/item/id"));
        assertEquals(body.at("/finance/id"),call("GET","/finance/manual-records?from=2026-10-10&to=2026-10-10",null,null).body().at("/items/0/id"));
        assertEquals(body.at("/link/id"),call("GET","/record-links?type=event&id="+body.at("/item/id").asText(),null,null).body().at("/items/0/id"));
    }

    @Test void optionalAndExistingCollectionPathsKeepMoneyTypeDistinct() throws Exception {
        assertEquals(400,call("POST","/composed-records",input(null,null),null).status());
        var bare=call("POST","/composed-records",input(null,null),key());
        assertEquals(201,bare.status(),bare.body().toString());
        assertTrue(bare.body().path("collection").isNull());
        assertTrue(bare.body().path("finance").isNull());
        assertTrue(bare.body().path("link").isNull());
        counts(0,1,0,0,1,1);
        var original=call("POST","/collections",Map.of("title","原有票据","kind","ticket","notes","真实凭据"),key());
        assertEquals(201,original.status(),original.body().toString());
        String id=original.body().at("/item/id").asText();
        var input=new LinkedHashMap<String,Object>();input.put("event",event());input.put("collection_id",id);input.put("finance",finance("transfer"));
        var linked=call("POST","/composed-records",input,key());
        assertEquals(201,linked.status(),linked.body().toString());
        assertEquals(id,linked.body().at("/collection/id").asText());
        assertEquals(id,linked.body().at("/finance/collection_id").asText());
        assertEquals("transfer",linked.body().at("/finance/kind").asText());
        var listing=call("GET","/finance/manual-records?from=2026-10-10&to=2026-10-10",null,null);
        assertEquals(0,listing.body().at("/summary/expense").decimalValue().signum());
        assertEquals(0,listing.body().at("/summary/net_expense").decimalValue().signum());
        counts(1,2,1,1,5,3);
    }

    @Test void invalidLateFinanceRollsBackNewCollectionAndAllEvidence() throws Exception {
        var bad=input(collection(),finance("expense"));
        bad.put("finance",Map.of("event_date","2026-10-10","title","结账","kind","expense","amount","0.001"));
        assertEquals(400,call("POST","/composed-records",bad,key()).status());
        counts(0,0,0,0,0,0);
        bad.put("collection",Map.of("title","无效","kind","ticket","notes",""));
        bad.put("event",Map.of("event_date","2026-10-09","category","生活","title","测试","body","正文","project_id",key()));
        assertEquals(404,call("POST","/composed-records",bad,key()).status());
        counts(0,0,0,0,0,0);
        bad.put("event",event());
        bad.put("finance",Map.of("event_date","2026-10-10","title","结账","kind","expense","amount","1.00","account_id",key()));
        assertEquals(400,call("POST","/composed-records",bad,key()).status());
        counts(0,0,0,0,0,0);
        bad.remove("finance");bad.put("collection_id",key());
        assertEquals(400,call("POST","/composed-records",bad,key()).status());
        bad.remove("collection");
        assertEquals(404,call("POST","/composed-records",bad,key()).status());
        counts(0,0,0,0,0,0);
        bad.remove("collection_id");bad.put("collection",Map.of("title","无效","kind","missing","notes",""));
        assertEquals(400,call("POST","/composed-records",bad,key()).status());
        counts(0,0,0,0,0,0);
    }
}
