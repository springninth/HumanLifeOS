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
class ReviewInboxIntegrationTest {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    final HttpClient client=HttpClient.newHttpClient();

    @BeforeEach void reset(){
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE inbox_decisions,memory_items,daily_events,record_candidates,finance_groups,finance_batches,captures,changes,revisions,operations CASCADE");
    }
    record Response(int status,JsonNode body){}
    Response get(String path)throws Exception{
        var response=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path)).GET().build(),HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(),json.readTree(response.body()));
    }
    Response postDecision(String key,Object body)throws Exception{
        var response=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/review-inbox/decisions"))
            .header("Content-Type","application/json").header("Idempotency-Key",key)
            .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(),json.readTree(response.body()));
    }
    Map<String,Object> choice(JsonNode row){return Map.of("kind",row.path("kind").asText(),"id",row.path("id").asText(),"review_token",row.path("review_token").asText());}
    Map<String,Object> request(List<Map<String,Object>> rows,String action,String until,UUID batch){
        var body=new LinkedHashMap<String,Object>();body.put("items",rows);body.put("action",action);
        if(until!=null)body.put("until",until);if(batch!=null)body.put("batch",batch.toString());return body;
    }
    UUID capture(String content){UUID id=UUID.randomUUID();db.update("INSERT INTO captures(id,content,original_content) VALUES(?,?,?)",id,content,content);return id;}
    UUID candidate(UUID source,int position,String title,String status,String day){
        UUID id=UUID.randomUUID();db.update("INSERT INTO record_candidates(id,source_type,source_id,source_revision,quote_start,quote_end,quote,classification,suggested_title,suggested_date,extractor_version,status) VALUES(?,'capture',?,1,?,?,?,'purchase',?,CAST(? AS date),'test',?)",
            id,source,position,position+1,"证据"+position,title,day,status);return id;
    }
    UUID batch(String name){UUID id=UUID.randomUUID();db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,?,'hash',1,1,1)",id,name);return id;}
    UUID group(UUID batch,String transaction,List<Map<String,Object>> observations)throws Exception{
        UUID id=UUID.randomUUID();var payload=Map.of("parties",List.of("商户"+transaction),"observations",observations);
        db.update("INSERT INTO finance_groups(id,batch_id,platform,transaction_id,direction,observation_count,variant_count,last_time,search_text,payload) VALUES(?,?,'wechat',?,'支出',?,1,'2026-09-21 12:00:00',?,?)",
            id,batch,transaction,observations.size(),transaction,json.writeValueAsString(payload));return id;
    }
    Map<String,Object> observation(String type){return Map.of("normalized",Map.of("amount","12.00","time","2026-09-21 12:00:00","status","成功"),"raw",Map.of("交易类型",type));}

    @Test void combinesEffectivePendingWithStableUnifiedPagesAndNoWrites()throws Exception{
        UUID source=capture("来源片段");
        for(int i=0;i<31;i++)candidate(source,i,"候选"+i,"pending","2026-09-20");
        UUID staleCandidate=candidate(source,40,"过期候选","pending",null);
        candidate(source,41,"已忽略","dismissed","2026-09-22");
        db.update("UPDATE captures SET revision=2 WHERE id=?",source);
        UUID currentSource=capture("新的来源");
        candidate(currentSource,50,"当前候选","pending","2026-09-23");
        UUID oldBatch=batch("old");group(oldBatch,"old",List.of(observation("退款")));
        UUID latest=batch("latest");
        db.update("UPDATE finance_batches SET created_at=created_at+interval '1 hour' WHERE id=?",latest);
        UUID refund=group(latest,"refund",List.of(observation("退款")));
        UUID repeated=group(latest,"repeat",List.of(observation("普通"),observation("普通")));
        UUID reviewed=group(latest,"reviewed",List.of(observation("退款")));
        db.update("INSERT INTO finance_reviews(id,status,notes,rule_version) VALUES(?,'reviewed','done',1)",reviewed);
        UUID staleReview=group(latest,"stale-review",List.of(observation("退款")));
        db.update("INSERT INTO finance_reviews(id,status,notes,rule_version) VALUES(?,'reviewed','old',0)",staleReview);
        UUID memorySource=capture("记忆来源");
        UUID memory=UUID.randomUUID();
        db.update("INSERT INTO memory_items(id,claim,kind,source_type,source_id,source_revision) VALUES(?,'需复核的记忆','fact','capture',?,1)",memory,memorySource);
        db.update("UPDATE captures SET revision=2 WHERE id=?",memorySource);
        for(int i=0;i<105;i++)db.update("INSERT INTO memory_items(id,claim,kind,source_type,source_id,source_revision) VALUES(?,?,'fact','capture',?,1)",UUID.randomUUID(),"旧记忆"+i,memorySource);
        int beforeChanges=db.queryForObject("SELECT count(*) FROM changes",Integer.class);
        int beforeReviews=db.queryForObject("SELECT count(*) FROM finance_reviews",Integer.class);

        Response first=get("/review-inbox");assertEquals(200,first.status(),first.body().toString());
        assertEquals(30,first.body().path("items").size());assertEquals(30,first.body().path("limit").asInt());
        assertEquals(latest.toString(),first.body().path("batch_id").asText());
        assertEquals(33,first.body().at("/counts/collection").asInt());
        assertEquals(2,first.body().at("/counts/finance").asInt());
        assertEquals(106,first.body().at("/counts/memory").asInt());
        assertEquals(141,first.body().path("total").asInt());
        assertTrue(first.body().at("/items/0/stale").asBoolean());
        var ids=new HashSet<String>();
        for(int offset=0;offset<141;offset+=30){
            Response page=get("/review-inbox?offset="+offset);assertEquals(200,page.status());
            page.body().path("items").forEach(item->assertTrue(ids.add(item.path("id").asText())));
        }
        assertEquals(141,ids.size());assertTrue(ids.contains(staleCandidate.toString()));assertTrue(ids.contains(refund.toString()));
        assertTrue(ids.contains(staleReview.toString()));assertTrue(ids.contains(memory.toString()));
        assertFalse(ids.contains(repeated.toString()));assertFalse(ids.contains(reviewed.toString()));
        assertEquals(2,get("/review-inbox?kind=finance").body().path("total").asInt());
        assertEquals(106,get("/review-inbox?kind=memory").body().path("total").asInt());
        assertEquals(33,get("/review-inbox?kind=collection").body().path("total").asInt());
        assertEquals(2,get("/review-inbox?kind=finance&batch="+latest).body().path("total").asInt());
        assertEquals(1,get("/review-inbox?kind=finance&batch="+oldBatch).body().path("total").asInt());
        assertEquals(200,get("/candidates/"+staleCandidate).status());
        assertTrue(get("/candidates/"+staleCandidate).body().at("/item/stale").asBoolean());
        assertEquals(404,get("/candidates/"+UUID.randomUUID()).status());
        assertEquals(beforeChanges,db.queryForObject("SELECT count(*) FROM changes",Integer.class));
        assertEquals(beforeReviews,db.queryForObject("SELECT count(*) FROM finance_reviews",Integer.class));
    }

    @Test void emptyAndInvalidRequestsRemainTruthful()throws Exception{
        Response empty=get("/review-inbox");assertEquals(200,empty.status());
        assertTrue(empty.body().path("batch_id").isNull());assertEquals(0,empty.body().path("total").asInt());
        assertEquals(400,get("/review-inbox?kind=unknown").status());
        assertEquals(400,get("/review-inbox?offset=-1").status());
        assertEquals(400,get("/review-inbox?batch=bad").status());
        assertEquals(404,get("/review-inbox?batch="+UUID.randomUUID()).status());
    }

    @Test void persistsSeparateAttentionDecisionsAndResurfacesOnExpiryOrEvidenceChange()throws Exception{
        UUID source=capture("原证据");UUID c=candidate(source,0,"候选","pending","2026-09-20");
        UUID b=batch("attention-test");UUID f=group(b,"refund",List.of(observation("退款")));
        UUID memorySource=capture("记忆来源");UUID m=UUID.randomUUID();
        db.update("INSERT INTO memory_items(id,claim,kind,source_type,source_id,source_revision) VALUES(?,'复核记忆','fact','capture',?,1)",m,memorySource);
        db.update("UPDATE captures SET revision=2 WHERE id=?",memorySource);
        var initial=get("/review-inbox");assertEquals(200,initial.status());
        assertEquals(3,initial.body().path("total").asInt());
        Map<String,JsonNode> rows=new HashMap<>();initial.body().path("items").forEach(row->rows.put(row.path("kind").asText(),row));
        String until=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).plusDays(2).toString();
        var snooze=request(List.of(choice(rows.get("collection")),choice(rows.get("finance"))),"snooze",until,b);
        Response saved=postDecision("snooze-attention-001",snooze);assertEquals(200,saved.status(),saved.body().toString());
        assertEquals(2,saved.body().path("changed").asInt());
        assertEquals(saved.body(),postDecision("snooze-attention-001",snooze).body());
        assertEquals(1,get("/review-inbox").body().path("total").asInt());
        var snoozed=get("/review-inbox?state=snoozed");assertEquals(2,snoozed.body().path("total").asInt());
        assertEquals(2,snoozed.body().at("/state_counts/snoozed").asInt());
        assertEquals(1,snoozed.body().at("/counts/collection").asInt());
        assertEquals(1,snoozed.body().at("/counts/finance").asInt());
        assertEquals(0,snoozed.body().at("/counts/memory").asInt());
        assertEquals(1,get("/review-inbox?kind=collection&state=snoozed").body().path("total").asInt());
        assertEquals(0,get("/review-inbox?kind=collection&state=open").body().path("total").asInt());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM record_candidates WHERE status='pending' AND id=?",Integer.class,c));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM finance_reviews WHERE id=?",Integer.class,f));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM memory_items WHERE status='active' AND id=?",Integer.class,m));

        JsonNode snoozedCollection=null;for(var row:snoozed.body().path("items"))if(row.path("kind").asText().equals("collection"))snoozedCollection=row;
        assertNotNull(snoozedCollection);
        Response restore=postDecision("restore-attention-001",request(List.of(choice(snoozedCollection)),"restore",null,null));
        assertEquals(200,restore.status(),restore.body().toString());
        assertEquals(1,get("/review-inbox?kind=collection").body().path("total").asInt());
        var history=get("/review-inbox/history?kind=collection&id="+c);assertEquals(200,history.status());
        assertEquals(2,history.body().path("total").asInt());
        assertEquals("restore",history.body().at("/items/0/snapshot/decision").asText());
        assertEquals("snooze",history.body().at("/items/1/snapshot/decision").asText());

        db.update("UPDATE inbox_decisions SET snoozed_until=current_date-1 WHERE kind='finance' AND target_id=?",f);
        var expired=get("/review-inbox?kind=finance");assertEquals(1,expired.body().path("total").asInt());
        assertTrue(expired.body().at("/items/0/resurfaced").asBoolean());
        assertEquals(0,get("/review-inbox?kind=finance&state=snoozed").body().path("total").asInt());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM inbox_decisions WHERE kind='finance' AND target_id=? AND decision='snooze'",Integer.class,f));

        JsonNode memoryRow=rows.get("memory");
        Response dismissed=postDecision("dismiss-attention-001",request(List.of(choice(memoryRow)),"dismiss",null,null));
        assertEquals(200,dismissed.status(),dismissed.body().toString());
        assertEquals(1,get("/review-inbox?state=dismissed").body().path("total").asInt());
        db.update("UPDATE captures SET revision=3 WHERE id=?",memorySource);
        var resurfaced=get("/review-inbox?kind=memory");assertEquals(1,resurfaced.body().path("total").asInt());
        assertTrue(resurfaced.body().at("/items/0/resurfaced").asBoolean());
        assertEquals(0,get("/review-inbox?kind=memory&state=dismissed").body().path("total").asInt());
    }

    @Test void rejectsWholeStaleBatchAndSameTokenConcurrentWriters()throws Exception{
        UUID source=capture("来源");UUID one=candidate(source,1,"一","pending",null);UUID two=candidate(source,2,"二","pending",null);
        var page=get("/review-inbox?kind=collection").body();
        Map<String,JsonNode> rows=new HashMap<>();page.path("items").forEach(row->rows.put(row.path("id").asText(),row));
        db.update("UPDATE record_candidates SET revision=revision+1 WHERE id=?",two);
        var invalid=request(List.of(choice(rows.get(one.toString())),choice(rows.get(two.toString()))),"dismiss",null,null);
        Response rejected=postDecision("stale-attention-001",invalid);assertEquals(412,rejected.status(),rejected.body().toString());
        assertEquals(0,db.queryForObject("SELECT count(*) FROM inbox_decisions",Integer.class));
        assertEquals(400,postDecision("bad-attention-001",Map.of("items",List.of(Map.of("kind","collection","id",one.toString(),"review_token",rows.get(one.toString()).path("review_token").asText())))).status());
        var oneRequest=request(List.of(choice(rows.get(one.toString()))),"dismiss",null,null);
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try{
            var a=pool.submit(()->postDecision("concurrent-attention-001",oneRequest));
            var b=pool.submit(()->postDecision("concurrent-attention-002",oneRequest));
            var statuses=Set.of(a.get().status(),b.get().status());assertEquals(Set.of(200,412),statuses);
            assertEquals(1,db.queryForObject("SELECT count(*) FROM inbox_decisions",Integer.class));
            assertEquals(1,db.queryForObject("SELECT count(*) FROM revisions WHERE object_type='inbox_decision'",Integer.class));
        }finally{pool.shutdownNow();}
    }
}
