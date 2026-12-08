package cn.djlife;

import cn.djlife.platform.CommandBus;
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
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
class FinanceAccountEventIntegrationTest {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired CommandBus commands;
    HttpClient client=HttpClient.newHttpClient();

    @BeforeEach void reset(){
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE finance_source_accounts,finance_accounts,finance_reviews,finance_groups,finance_batches,changes,revisions,operations CASCADE");
        db.update("UPDATE change_clock SET value=0 WHERE id=1");
    }

    JsonNode get(String path)throws Exception{
        var response=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/finance"+path)).GET().build(),HttpResponse.BodyHandlers.ofString());
        return json.createObjectNode().put("status",response.statusCode()).set("body",json.readTree(response.body()));
    }
    UUID account(String platform,String name,String owner,boolean active){UUID id=UUID.randomUUID();db.update("INSERT INTO finance_accounts(id,platform,name,owner,notes,active) VALUES(?,?,?,?,?,?)",id,platform,name,owner,"",active);return id;}
    UUID batch(String name){UUID id=UUID.randomUUID();db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,?,?,?,?,?)",id,name,"hash-"+name,1,1,1);return id;}
    Map<String,Object> observation(String file,String sheet,int row,String time,String amount,String status,String counterparty){
        var raw=new LinkedHashMap<String,Object>();raw.put("原列备注",counterparty+"-raw");raw.put("交易单号展示","original-column");
        var value=new LinkedHashMap<String,Object>();value.put("file",file);value.put("sheet",sheet);value.put("row",row);value.put("counterparty",counterparty);
        value.put("normalized",Map.of("time",time,"amount",amount,"status",status,"direction","支出"));value.put("raw",raw);return value;
    }
    UUID group(UUID batch,String platform,String transaction,List<Map<String,Object>> observations){UUID id=UUID.randomUUID();
        db.update("INSERT INTO finance_groups(id,batch_id,platform,transaction_id,direction,observation_count,variant_count,last_time,search_text,payload) VALUES(?,?,?,?,?,?,?,?,?,?)",
            id,batch,platform,transaction,"支出",observations.size(),1,"2026-09-23 12:00:00","must-not-be-searched",commands.encode(Map.of("observations",observations,"parties",List.of())));return id;}
    String sourceKey(String platform,String file,String sheet)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsString(List.of(platform,file,sheet)).getBytes(StandardCharsets.UTF_8)));}
    void bind(UUID batch,String platform,String file,String sheet,UUID account)throws Exception{db.update("INSERT INTO finance_source_accounts(id,batch_id,source_key,account_id) VALUES(?,?,?,?)",UUID.randomUUID(),batch,sourceKey(platform,file,sheet),account);}

    Map<String,Object> refundObservation(String file,int row,String amount,String status,String refund){
        var value=observation(file,"S",row,"2026-09-23 10:00:00",amount,status,"shop");
        var raw=new LinkedHashMap<String,Object>((Map<String,Object>)value.get("raw"));raw.put("成功退款（元）",refund);value.put("raw",raw);
        return value;
    }

    @Test void refundEvidenceUsesOnlyBoundAccountObservationsAndFilterKeepsGlobalSummary()throws Exception{
        UUID self=account("alipay","本人","self",true),other=account("alipay","其他","other",true),batch=batch("refund-scope");
        UUID mixed=group(batch,"alipay","TX-REFUND",List.of(
            refundObservation("self.csv",2,"20.00","交易成功","5.00"),
            refundObservation("other.csv",3,"99.00","已退款","99.00")));
        group(batch,"alipay","TX-CLEAN",List.of(observation("self.csv","S",4,"2026-09-23 11:00:00","3.00","交易成功","shop")));
        bind(batch,"alipay","self.csv","S",self);bind(batch,"alipay","other.csv","S",other);
        JsonNode list=get("/account-events?account="+self+"&filter=refund").path("body");
        assertEquals(1,list.path("total").asInt());assertEquals(2,list.at("/summary/event_count").asInt());assertEquals(1,list.at("/summary/refund_hint_count").asInt());
        JsonNode evidence=list.at("/items/0/refund_evidence");assertEquals("source_hint_only",evidence.path("mode").asText());
        assertEquals("partial",evidence.path("amount_relation").asText());assertEquals(List.of("5.00"),json.convertValue(evidence.path("refund_amounts"),List.class));
        assertEquals(List.of("20.00"),json.convertValue(evidence.path("payment_amounts"),List.class));
        assertFalse(list.toString().contains("99.00"));
        String eventKey=list.at("/items/0/event_key").asText();
        assertEquals(evidence,get("/account-events/"+eventKey+"?account="+self).at("/body/item/refund_evidence"));
        JsonNode groupReview=get("/groups/"+mixed+"/review").path("body");
        assertEquals(List.of("5.00","99.00"),json.convertValue(groupReview.at("/refund_evidence/refund_amounts"),List.class));
        assertEquals("ambiguous",groupReview.at("/refund_evidence/amount_relation").asText());
        assertEquals(0,get("/account-events?account="+self+"&filter=refund&q=TX-CLEAN").at("/body/total").asInt());
    }

    @Test void aggregatesOnlyObservationLevelEligibleBindingsAcrossBatchesAndPreservesPayload()throws Exception{
        UUID self=account("wechat","本人","self",true),other=account("wechat","家人","other",true),unknown=account("wechat","待确认","unknown",true),inactive=account("wechat","旧账户","self",false);
        UUID first=batch("2026-09-a"),second=batch("2026-09-b");
        UUID firstGroup=group(first,"wechat","TX-100",List.of(
            observation("self.csv","S1",2,"2026-09-20 10:00:00","12.00","支付成功","self-shop"),
            observation("other.csv","S2",3,"2026-09-20 11:00:00","999.00","秘密状态","secret-other"),
            observation("unbound.csv","S3",4,"2026-09-20 12:00:00","77.00","未绑定","unbound-party")));
        UUID secondGroup=group(second,"wechat","TX-100",List.of(observation("self.csv","S1",5,"2026-09-21 09:00:00","13.00","已退款","self-shop")));
        bind(first,"wechat","self.csv","S1",self);bind(first,"wechat","other.csv","S2",other);bind(second,"wechat","self.csv","S1",self);

        JsonNode listing=get("/account-events?account="+self);assertEquals(200,listing.path("status").asInt());JsonNode body=listing.path("body");
        assertEquals("source_events_only",body.path("mode").asText());assertEquals(1,body.at("/summary/event_count").asInt());assertEquals(1,body.at("/summary/repeated_count").asInt());
        assertEquals(1,body.at("/summary/variant_count").asInt());assertEquals(2,body.at("/summary/observation_count").asInt());assertEquals(2,body.at("/summary/batch_count").asInt());assertEquals(2,body.at("/summary/source_count").asInt());
        JsonNode item=body.at("/items/0");assertEquals(2,item.path("observation_count").asInt());assertEquals(2,item.path("variant_count").asInt());assertEquals(List.of("12.00","13.00"),json.convertValue(item.path("amounts"),List.class));
        Set<String> refs=new HashSet<>();item.path("group_refs").forEach(ref->refs.add(ref.path("group_id").asText()));assertEquals(Set.of(firstGroup.toString(),secondGroup.toString()),refs);
        assertEquals(0,get("/account-events?account="+self+"&q=secret-other").at("/body/total").asInt());assertEquals(1,get("/account-events?account="+self+"&q=original-column").at("/body/total").asInt());
        JsonNode detail=get("/account-events/"+item.path("event_key").asText()+"?account="+self).at("/body/item");assertEquals(2,detail.path("observations").size());
        Set<String> hashes=new HashSet<>();detail.path("observations").forEach(o->hashes.add(o.path("content_hash").asText()));assertEquals(Set.of("hash-2026-09-a","hash-2026-09-b"),hashes);
        detail.path("observations").forEach(o->assertEquals("self-shop-raw",o.at("/raw/原列备注").asText()));assertFalse(detail.toString().contains("secret-other"));
        String payloadBefore=db.queryForObject("SELECT payload FROM finance_groups WHERE id=?",String.class,secondGroup);
        db.update("UPDATE finance_source_accounts SET account_id=NULL,revision=revision+1 WHERE batch_id=? AND source_key=?",second,sourceKey("wechat","self.csv","S1"));
        JsonNode rebound=get("/account-events?account="+self).path("body");assertEquals(1,rebound.at("/items/0/observation_count").asInt());assertEquals(1,rebound.at("/items/0/batch_count").asInt());
        assertEquals(payloadBefore,db.queryForObject("SELECT payload FROM finance_groups WHERE id=?",String.class,secondGroup));
        assertEquals(404,get("/account-events/"+item.path("event_key").asText()+"?account="+account("wechat","另一个本人","self",true)).path("status").asInt());
        assertEquals(409,get("/account-events?account="+other).path("status").asInt());assertEquals(409,get("/account-events?account="+unknown).path("status").asInt());assertEquals(409,get("/account-events?account="+inactive).path("status").asInt());
    }

    @Test void filtersAfterAggregationKeepsGlobalSummaryAndPaginatesInStableOrder()throws Exception{
        UUID self=account("wechat","分页本人","self",true),batch=batch("page");bind(batch,"wechat","page.csv","S",self);
        for(int i=0;i<52;i++)group(batch,"wechat",String.format("TX-%03d",i),List.of(observation("page.csv","S",i+1,String.format("2026-09-22 10:%02d:00",i%60),"1.00","成功","party-"+i)));
        group(batch,"wechat","VARIANT",List.of(observation("page.csv","S",100,"2026-09-23 10:00:00","2.00","成功","needle"),observation("page.csv","S",101,"2026-09-23 11:00:00","3.00","退款","needle")));
        JsonNode first=get("/account-events?account="+self).path("body"),next=get("/account-events?account="+self+"&offset=50").path("body");
        assertEquals(53,first.path("total").asInt());assertEquals(50,first.path("items").size());assertEquals(3,next.path("items").size());assertEquals(53,next.at("/summary/event_count").asInt());
        assertNotEquals(first.at("/items/49/event_key").asText(),next.at("/items/0/event_key").asText());assertEquals("VARIANT",first.at("/items/0/transaction_id").asText());
        JsonNode filtered=get("/account-events?account="+self+"&filter=variants&q=needle").path("body");assertEquals(1,filtered.path("total").asInt());assertEquals(53,filtered.at("/summary/event_count").asInt());
        assertEquals(400,get("/account-events?account="+self+"&filter=bad").path("status").asInt());assertEquals(400,get("/account-events?account="+self+"&offset=-1").path("status").asInt());
    }
}
