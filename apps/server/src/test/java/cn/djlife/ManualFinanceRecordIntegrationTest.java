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
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
class ManualFinanceRecordIntegrationTest {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    final HttpClient client=HttpClient.newHttpClient();
    record Response(int status,JsonNode body) {}

    @BeforeEach void reset() {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE finance_manual_records,finance_accounts,collections,changes,revisions,operations CASCADE");
        db.update("UPDATE change_clock SET value=0 WHERE id=1");
    }

    Response call(String method,String path,Object body,String key,String revision) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path))
            .header("Content-Type","application/json");
        if(key!=null) request.header("Idempotency-Key",key);
        if(revision!=null) request.header("If-Match",revision);
        request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        var response=client.send(request.build(),HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(),json.readTree(response.body()));
    }

    Map<String,Object> input(String date,String kind,String amount) {
        var result=new LinkedHashMap<String,Object>();
        result.put("event_date",date);result.put("title","人工录入");result.put("kind",kind);
        result.put("amount",amount);result.put("category","日常");result.put("note","真实金额");
        result.put("account_id",null);result.put("collection_id",null);
        return result;
    }

    @Test void manualMoneyRemainsSeparateAndAffectsDayAndRangeEvidence() throws Exception {
        String day="2026-10-09",path="/finance/manual-records";
        String key=UUID.randomUUID().toString();
        var expense=call("POST",path,input(day,"expense","100.01"),key,null);
        assertEquals(200,expense.status(),expense.body().toString());
        assertEquals(expense.body(),call("POST",path,input(day,"expense","100.01"),key,null).body());
        assertEquals(409,call("POST",path,input(day,"expense","100.02"),key,null).status());
        String id=expense.body().at("/item/id").asText();
        assertEquals(0,new BigDecimal("100.01").compareTo(expense.body().at("/item/amount").decimalValue()));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM finance_manual_records",Integer.class));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM revisions WHERE object_type='finance_manual_record'",Integer.class));

        assertEquals(200,call("POST",path,input(day,"refund","110.02"),UUID.randomUUID().toString(),null).status());
        assertEquals(200,call("POST",path,input(day,"transfer","500.00"),UUID.randomUUID().toString(),null).status());
        var listing=call("GET",path+"?from="+day+"&to="+day,null,null,null);
        assertEquals(3,listing.body().at("/summary/count").asInt());
        assertEquals(0,new BigDecimal("100.01").compareTo(listing.body().at("/summary/expense").decimalValue()));
        assertEquals(0,new BigDecimal("110.02").compareTo(listing.body().at("/summary/refund").decimalValue()));
        assertEquals(0,new BigDecimal("500.00").compareTo(listing.body().at("/summary/transfer").decimalValue()));
        assertEquals(0,new BigDecimal("-10.01").compareTo(listing.body().at("/summary/net_expense").decimalValue()));
        assertEquals("manual_only",listing.body().path("scope").asText());
        assertEquals(400,call("GET",path+"?from=2025-01-01&to=2026-10-09",null,null,null).status());

        var dayContext=call("GET","/context/day?date="+day,null,null,null);
        assertEquals(3,dayContext.body().path("evidence").findValuesAsText("source_type").stream()
            .filter("finance_manual_record"::equals).count());
        var coverage=call("GET","/context/range?from=2026-10-08&to=2026-10-10",null,null,null);
        assertEquals(3,coverage.body().at("/totals/finance_manual_records").asInt());
        assertEquals(1,coverage.body().at("/totals/evidence_days").asInt());
        var range=call("GET","/range-analyses/context?from=2026-10-09&to=2026-10-09",null,null,null);
        assertEquals(200,range.status(),range.body().toString());
        String before=range.body().path("context_hash").asText();
        assertTrue(range.body().path("context_text").asText().contains("finance_manual_record:"+id));

        var updated=input(day,"income","0.01");
        assertEquals(428,call("PATCH",path+"/"+id,updated,UUID.randomUUID().toString(),null).status());
        assertEquals(412,call("PATCH",path+"/"+id,updated,UUID.randomUUID().toString(),"\"9\"").status());
        var edit=call("PATCH",path+"/"+id,updated,UUID.randomUUID().toString(),"\"1\"");
        assertEquals(2,edit.body().at("/item/revision").asInt());
        assertNotEquals(before,call("GET","/range-analyses/context?from=2026-10-09&to=2026-10-09",null,null,null).body().path("context_hash").asText());
        assertEquals(412,call("DELETE",path+"/"+id,null,UUID.randomUUID().toString(),"\"1\"").status());
        var deleted=call("DELETE",path+"/"+id,null,UUID.randomUUID().toString(),"\"2\"");
        assertEquals(3,deleted.body().at("/item/revision").asInt());
        assertFalse(deleted.body().at("/item/deleted_at").isNull());
        assertEquals(2,call("GET",path+"?from="+day+"&to="+day,null,null,null).body().at("/summary/count").asInt());
        var trash=call("GET",path+"?from="+day+"&to="+day+"&trash=true",null,null,null).body();
        assertEquals(id,trash.at("/items/0/id").asText());
        assertEquals(0,trash.at("/summary/count").asInt());
        var restored=call("POST",path+"/"+id+"/restore",null,UUID.randomUUID().toString(),"\"3\"");
        assertEquals(4,restored.body().at("/item/revision").asInt());
        assertTrue(restored.body().at("/item/deleted_at").isNull());
        assertEquals(3,call("GET",path+"?from="+day+"&to="+day,null,null,null).body().at("/summary/count").asInt());
    }
}
