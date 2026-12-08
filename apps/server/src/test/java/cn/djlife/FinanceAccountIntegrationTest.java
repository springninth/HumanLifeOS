package cn.djlife;

import cn.djlife.platform.CommandBus;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.net.*;
import java.net.http.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
class FinanceAccountIntegrationTest {
    static final Path ROOT=Path.of(System.getProperty("java.io.tmpdir"),"lifeos-finance-account-test-"+UUID.randomUUID());
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry){registry.add("lifeos.finance-root",ROOT::toString);}
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired CommandBus commands;
    HttpClient client=HttpClient.newHttpClient();
    record Response(int status,JsonNode body){}
    String key(){return UUID.randomUUID().toString();}
    Response call(String method,String path,Object body,String key,String version)throws Exception{
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/finance"+path)).header("Content-Type","application/json");
        if(key!=null)req.header("Idempotency-Key",key);if(version!=null)req.header("If-Match",version);
        req.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        var response=client.send(req.build(),HttpResponse.BodyHandlers.ofString());return new Response(response.statusCode(),json.readTree(response.body()));
    }
    Map<String,Object> account(String name,String owner,boolean active){return Map.of("platform","wechat","name",name,"owner",owner,"notes","","active",active);}
    String create(String name,String owner,boolean active)throws Exception{return call("POST","/accounts",account(name,owner,active),key(),null).body.at("/item/id").asText();}
    @BeforeEach void reset(){
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE finance_source_accounts,finance_accounts,finance_reviews,finance_groups,finance_batches,changes,revisions,operations CASCADE");
        db.update("UPDATE change_clock SET value=0 WHERE id=1");
    }
    UUID batch() {
        UUID id=UUID.randomUUID();db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,?,?,?,?,?)",id,id.toString(),"hash",2,2,3);
        group(id,"tx1",List.of(Map.of("file","微信一.csv","sheet","Sheet1"),Map.of("file","微信一.csv","sheet","Sheet1")));
        group(id,"tx2",List.of(Map.of("file","微信二.csv","sheet","Sheet2"),Map.of("file","微信一.csv","sheet","Sheet1")));
        return id;
    }
    void group(UUID batch,String transaction,List<Map<String,String>> observations){
        db.update("INSERT INTO finance_groups(id,batch_id,platform,transaction_id,direction,observation_count,variant_count,last_time,search_text,payload) VALUES(?,?,?,?,?,?,?,?,?,?)",UUID.randomUUID(),batch,"wechat",transaction,"支出",observations.size(),1,"2026-09-22","synthetic",commands.encode(Map.of("observations",observations,"parties",List.of())));
    }
    Map<String,Object> binding(UUID batch,String source,String account){var body=new HashMap<String,Object>();body.put("batch_id",batch);body.put("source_key",source);body.put("account_id",account);return body;}
    Map<String,Object> bulk(UUID batch,String account,List<Map<String,Object>> items){return Map.of("batch_id",batch,"account_id",account,"items",items);}
    Map<String,Object> selected(String source,long revision){return Map.of("source_key",source,"revision",revision);}
    List<String> sourceKeys(UUID batch)throws Exception{
        var keys=new ArrayList<String>();
        for(JsonNode item:call("GET","/source-accounts?batch="+batch,null,null,null).body.path("items"))keys.add(item.path("source_key").asText());
        return keys;
    }
    long count(String table){return db.queryForObject("SELECT count(*) FROM "+table,Long.class);}
    @Test void accountDirectoryUniquenessHistoryAndBoundPlatform()throws Exception{
        String id=create("  日常  ","unknown",true);assertEquals("日常",call("GET","/accounts",null,null,null).body.at("/items/0/name").asText());
        assertEquals(409,call("POST","/accounts",account("日常","self",true),key(),null).status());
        var changed=call("PATCH","/accounts/"+id,account("日常","self",true),key(),"\"1\"");assertEquals(2,changed.body.at("/item/revision").asInt());
        assertEquals(2,db.queryForObject("SELECT count(*) FROM revisions WHERE object_type='finance_account' AND object_id=?",Integer.class,UUID.fromString(id)));
        UUID batch=batch();String source=call("GET","/source-accounts?batch="+batch,null,null,null).body.at("/items/0/source_key").asText();
        assertEquals(200,call("PUT","/source-accounts",binding(batch,source,id),key(),"\"0\"").status());
        var other=Map.of("platform","alipay","name","日常","owner","self","notes","","active",true);
        assertEquals(409,call("PATCH","/accounts/"+id,other,key(),"\"2\"").status());
    }
    @Test void bindsDistinctStreamsWithVersionAndIdempotencyWithoutMutatingPayload()throws Exception{
        UUID batch=batch();String before=db.queryForObject("SELECT string_agg(payload,'|' ORDER BY transaction_id) FROM finance_groups WHERE batch_id=?",String.class,batch);
        var listed=call("GET","/source-accounts?batch="+batch,null,null,null).body;
        assertEquals(2,listed.at("/summary/total").asInt());
        JsonNode first=listed.at("/items/0"),second=listed.at("/items/1");assertNotEquals(first.path("source_key"),second.path("source_key"));
        assertEquals(4,listed.at("/items/0/observation_count").asInt()+listed.at("/items/1/observation_count").asInt());
        String a=create("A","self",true),b=create("B","unknown",true);
        var one=binding(batch,first.path("source_key").asText(),a);String operation=key();
        assertEquals(428,call("PUT","/source-accounts",one,key(),null).status());
        assertEquals(400,call("PUT","/source-accounts",binding(batch,"missing",a),key(),"\"0\"").status());
        var saved=call("PUT","/source-accounts",one,operation,"\"0\"");assertEquals(200,saved.status());
        assertEquals(saved.body,call("PUT","/source-accounts",one,operation,"\"0\"").body);
        assertEquals(412,call("PUT","/source-accounts",one,key(),"\"0\"").status());
        assertEquals(200,call("PUT","/source-accounts",binding(batch,second.path("source_key").asText(),b),key(),"\"0\"").status());
        var now=call("GET","/source-accounts?batch="+batch,null,null,null).body;
        assertEquals(2,now.at("/summary/assigned").asInt());assertEquals(1,now.at("/summary/eligible").asInt());
        for(JsonNode item:now.path("items"))assertEquals(item.path("source_key").equals(first.path("source_key"))?a:b,item.at("/account/id").asText());
        assertEquals(412,call("PUT","/source-accounts",binding(batch,first.path("source_key").asText(),null),key(),"\"0\"").status());
        assertEquals(200,call("PUT","/source-accounts",binding(batch,first.path("source_key").asText(),null),key(),"\"1\"").status());
        assertEquals(2,db.queryForObject("SELECT count(*) FROM revisions WHERE object_type='finance_source_account' AND object_id=?",Integer.class,UUID.fromString(saved.body.at("/item/id").asText())));
        assertEquals(before,db.queryForObject("SELECT string_agg(payload,'|' ORDER BY transaction_id) FROM finance_groups WHERE batch_id=?",String.class,batch));
        assertEquals(1,call("GET","/source-accounts?batch="+batch,null,null,null).body.at("/summary/assigned").asInt());
    }
    @Test void inactiveAndWrongPlatformAreRejectedAndOldBindingsRemainVisible()throws Exception{
        UUID batch=batch();String source=call("GET","/source-accounts?batch="+batch,null,null,null).body.at("/items/0/source_key").asText();String id=create("My","self",true);
        assertEquals(400,call("PUT","/source-accounts",binding(batch,source,UUID.randomUUID().toString()),key(),"\"0\"").status());
        String other=call("POST","/accounts",Map.of("platform","alipay","name","Other","owner","self","notes","","active",true),key(),null).body.at("/item/id").asText();
        assertEquals(400,call("PUT","/source-accounts",binding(batch,source,other),key(),"\"0\"").status());
        assertEquals(200,call("PUT","/source-accounts",binding(batch,source,id),key(),"\"0\"").status());
        call("PATCH","/accounts/"+id,account("My","self",false),key(),"\"1\"");
        assertEquals(409,call("PUT","/source-accounts",binding(batch,source,id),key(),"\"1\"").status());
        var listing=call("GET","/source-accounts?batch="+batch,null,null,null).body;
        assertEquals(1,listing.at("/summary/assigned").asInt());assertEquals(0,listing.at("/summary/eligible").asInt());
    }
    @Test void bulkBindsTwoSourcesAtomicallyAndReplayReturnsSameResult()throws Exception{
        UUID batch=batch();String before=db.queryForObject("SELECT string_agg(payload,'|' ORDER BY transaction_id) FROM finance_groups WHERE batch_id=?",String.class,batch);
        List<String> sources=sourceKeys(batch);String account=create("批量本人","self",true);
        var body=bulk(batch,account,List.of(selected(sources.get(0),0),selected(sources.get(1),0)));
        String operation=key();long priorChanges=count("changes");
        var saved=call("POST","/source-accounts/bulk",body,operation,null);
        assertEquals(200,saved.status());assertEquals(2,saved.body.path("count").asInt());assertEquals(2,saved.body.path("items").size());
        assertEquals(2,count("finance_source_accounts"));assertEquals(priorChanges+2,count("changes"));
        assertEquals(2,db.queryForObject("SELECT count(*) FROM revisions WHERE object_type='finance_source_account'",Integer.class));
        assertEquals(saved.body,call("POST","/source-accounts/bulk",body,operation,null).body);
        assertEquals(priorChanges+2,count("changes"));
        assertEquals(409,call("POST","/source-accounts/bulk",bulk(batch,account,List.of(selected(sources.get(0),0))),operation,null).status());
        assertEquals(2,call("GET","/source-accounts?batch="+batch,null,null,null).body.at("/summary/eligible").asInt());
        assertEquals(2,call("GET","/account-events?account="+account,null,null,null).body.at("/summary/source_count").asInt());
        assertEquals(before,db.queryForObject("SELECT string_agg(payload,'|' ORDER BY transaction_id) FROM finance_groups WHERE batch_id=?",String.class,batch));
    }
    @Test void bulkRejectsConflictsWithoutPartialBindingAndCanReuseUnboundRevision()throws Exception{
        UUID batch=batch();List<String> sources=sourceKeys(batch);String self=create("本人","self",true);
        String other=create("其他人","other",true);
        String unknown=create("未知","unknown",true);
        assertEquals(400,call("POST","/source-accounts/bulk",bulk(batch,self,List.of(selected(sources.get(0),0),selected(sources.get(0),0))),key(),null).status());
        assertEquals(400,call("POST","/source-accounts/bulk",bulk(batch,self,List.of(selected(sources.get(0),0),selected("missing",0))),key(),null).status());
        assertEquals(400,call("POST","/source-accounts/bulk",bulk(batch,self,List.of()),key(),null).status());
        assertEquals(400,call("POST","/source-accounts/bulk",bulk(batch,self,Collections.nCopies(101,selected(sources.get(0),0))),key(),null).status());
        assertEquals(400,call("POST","/source-accounts/bulk",bulk(batch,self,List.of(Map.of("source_key",sources.get(0)))),key(),null).status());
        String wrong=call("POST","/accounts",Map.of("platform","alipay","name","支付宝","owner","self","notes","","active",true),key(),null).body.at("/item/id").asText();
        assertEquals(400,call("POST","/source-accounts/bulk",bulk(batch,wrong,List.of(selected(sources.get(0),0),selected(sources.get(1),0))),key(),null).status());
        assertEquals(200,call("PUT","/source-accounts",binding(batch,sources.get(1),self),key(),"\"0\"").status());
        assertEquals(409,call("POST","/source-accounts/bulk",bulk(batch,other,List.of(selected(sources.get(0),0),selected(sources.get(1),1))),key(),null).status());
        assertEquals(200,call("PUT","/source-accounts",binding(batch,sources.get(1),null),key(),"\"1\"").status());
        long changes=count("changes"),revisions=count("revisions"),operations=count("operations");
        assertEquals(412,call("POST","/source-accounts/bulk",bulk(batch,unknown,List.of(selected(sources.get(0),0),selected(sources.get(1),0))),key(),null).status());
        assertEquals(changes,count("changes"));assertEquals(revisions,count("revisions"));assertEquals(operations,count("operations"));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM finance_source_accounts WHERE account_id IS NOT NULL",Integer.class));
        assertEquals(200,call("POST","/source-accounts/bulk",bulk(batch,other,List.of(selected(sources.get(0),0),selected(sources.get(1),2))),key(),null).status());
        assertEquals(2,call("GET","/source-accounts?batch="+batch,null,null,null).body.at("/summary/assigned").asInt());
        assertEquals(0,call("GET","/source-accounts?batch="+batch,null,null,null).body.at("/summary/eligible").asInt());
        assertEquals(409,call("GET","/account-events?account="+other,null,null,null).status());
        assertEquals(200,call("PUT","/source-accounts",binding(batch,sources.get(0),null),key(),"\"1\"").status());
        assertEquals(200,call("PUT","/source-accounts",binding(batch,sources.get(1),null),key(),"\"3\"").status());
        assertEquals(200,call("PATCH","/accounts/"+self,account("本人","self",false),key(),"\"1\"").status());
        changes=count("changes");
        assertEquals(409,call("POST","/source-accounts/bulk",bulk(batch,self,List.of(selected(sources.get(0),2),selected(sources.get(1),4))),key(),null).status());
        assertEquals(changes,count("changes"));
    }
    @Test void concurrentBulkClaimsOfTheSameSourceSerializeAndLeaveOneOwner()throws Exception{
        UUID batch=batch();String source=sourceKeys(batch).get(0);
        String first=create("并发甲","self",true),second=create("并发乙","self",true);
        long changes=count("changes"),operations=count("operations");
        var start=new CountDownLatch(1);
        var pool=Executors.newFixedThreadPool(2);
        try{
            Future<Response> a=pool.submit(()->{start.await();return call("POST","/source-accounts/bulk",bulk(batch,first,List.of(selected(source,0))),key(),null);});
            Future<Response> b=pool.submit(()->{start.await();return call("POST","/source-accounts/bulk",bulk(batch,second,List.of(selected(source,0))),key(),null);});
            start.countDown();
            Response one=a.get(20,TimeUnit.SECONDS),two=b.get(20,TimeUnit.SECONDS);
            assertEquals(Set.of(200,409),Set.of(one.status(),two.status()));
            assertEquals(1,count("finance_source_accounts"));
            assertEquals(changes+1,count("changes"));assertEquals(operations+1,count("operations"));
            assertEquals(1,db.queryForObject("SELECT count(*) FROM revisions WHERE object_type='finance_source_account'",Integer.class));
            assertEquals(one.status()==200?first:second,db.queryForObject("SELECT account_id::text FROM finance_source_accounts WHERE source_key=?",String.class,source));
        }finally{pool.shutdownNow();}
    }
}
