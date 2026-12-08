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
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
class ContextRangeIntegrationTest {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired CommandBus commands;
    @Autowired ObjectMapper json;
    final HttpClient client=HttpClient.newHttpClient();

    @BeforeEach void reset(){
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE finance_groups,finance_batches,collections,tasks,projects,captures,journals,source_documents,changes,revisions,operations CASCADE");
    }
    record Response(int status,JsonNode body){}
    Response get(String path) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path)).GET().build();
        var response=client.send(request,HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(),json.readTree(response.body()));
    }
    void source(String path,String body,String day,boolean present){
        db.update("INSERT INTO source_documents(id,vault_key,relative_path,title,body,content_hash,document_date,present,source_modified_at) VALUES(?,?,?,?,?,?,CAST(? AS date),?,now())",
            UUID.randomUUID(),"test",path,path,body,"hash",day,present);
    }
    UUID task(String title,String planned,String status,String completed){
        UUID id=UUID.randomUUID();
        db.update("INSERT INTO tasks(id,title,notes,status,planned_date,completed_at) VALUES(?,?,?,?,CAST(? AS date),CAST(? AS timestamptz))",
            id,title,"note",status,planned,completed);
        return id;
    }
    void financeGroup(UUID batch,String name,String... times){
        UUID id=UUID.randomUUID();
        var observations=java.util.Arrays.stream(times).map(time -> Map.of("normalized",Map.of("time",time,"direction","支出","amount","1.00","status","交易成功"),"raw",Map.of())).toList();
        db.update("INSERT INTO finance_groups(id,batch_id,platform,transaction_id,direction,observation_count,variant_count,last_time,search_text,payload) VALUES(?,?,?,?,?,?,?,?,?,?)",
            id,batch,"alipay",name,"支出",times.length,1,times[times.length-1],"sample",commands.encode(Map.of("observations",observations,"parties",List.of())));
    }
    @Test void countsDatedEvidenceByShanghaiDayAndPreservesTaskProvenance() throws Exception {
        source("one.md","entry","2026-09-20",true);
        source("empty.md","  ","2026-09-20",true);
        source("absent.md","entry","2026-09-20",false);
        source("undated.md","entry",null,true);
        db.update("INSERT INTO journals(id,journal_date,body) VALUES(?,DATE '2026-09-20',?)",UUID.randomUUID(),"journal");
        db.update("INSERT INTO journals(id,journal_date,body) VALUES(?,DATE '2026-09-21',?)",UUID.randomUUID(),"  ");
        db.update("INSERT INTO captures(id,content,original_content,created_at) VALUES(?,?,?,CAST(? AS timestamptz))",UUID.randomUUID(),"capture","capture","2026-09-19T16:30:00Z");
        db.update("INSERT INTO captures(id,content,original_content,created_at,deleted_at) VALUES(?,?,?,CAST(? AS timestamptz),now())",UUID.randomUUID(),"deleted","deleted","2026-09-19T16:30:00Z");
        UUID done=task("both","2026-09-20","done","2026-09-20T16:30:00Z");
        UUID project=UUID.randomUUID();
        db.update("INSERT INTO projects(id,title,status) VALUES(?,?,?)",project,"保研","active");
        db.update("UPDATE tasks SET project_id=? WHERE id=?",project,done);
        task("undated planned",null,"todo",null);
        task("only plan","2026-09-21","todo",null);
        UUID collection=UUID.randomUUID(),cover=UUID.randomUUID();
        db.update("INSERT INTO collections(id,title,kind,occurred_on,amount) VALUES(?,?,?,DATE '2026-09-20',?)",collection,"item","other",new java.math.BigDecimal("25.50"));
        db.update("INSERT INTO collection_images(id,collection_id,filename,content_type,content,bytes,sha256) VALUES(?,?,?,?,?,?,?)",cover,collection,"cover.png","image/png",new byte[]{1,2,3},3,"a".repeat(64));
        db.update("INSERT INTO collections(id,title,kind) VALUES(?,?,?)",UUID.randomUUID(),"undated","other");
        UUID batch=UUID.randomUUID();
        db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,?,?,?,?,?)",batch,batch.toString(),"hash",1,2,3);
        financeGroup(batch,"across","2026-09-20 08:00:00","2026-09-21 08:00:00");
        financeGroup(batch,"same-day","2026-09-20 09:00:00");

        Response r=get("/context/range?from=2026-09-20&to=2026-09-22&finance_batch="+batch);
        assertEquals(200,r.status(),r.body().toString());
        assertEquals("evidence_coverage_only",r.body().path("mode").asText());
        assertEquals(3,r.body().path("days").size());
        assertEquals("2026-09-22",r.body().at("/days/2/date").asText());
        JsonNode first=r.body().at("/days/0"),second=r.body().at("/days/1"),third=r.body().at("/days/2");
        for(String key:List.of("source_diaries","manual_journals","captures","planned_tasks","collections"))assertEquals(1,first.path(key).asInt(),key);
        assertEquals(0,first.path("completed_tasks").asInt());
        assertEquals(2,first.path("finance_groups").asInt());
        assertEquals(1,second.path("planned_tasks").asInt());
        assertEquals(1,second.path("completed_tasks").asInt());
        assertEquals(1,second.path("finance_groups").asInt());
        assertEquals(0,third.path("finance_groups").asInt());
        assertEquals(0,third.path("captures").asInt());
        assertEquals(3,r.body().at("/totals/finance_groups").asInt());
        assertEquals(2,r.body().at("/totals/evidence_days").asInt());
        assertEquals(2,r.body().at("/totals/planned_tasks").asInt());

        Response day=get("/context/day?date=2026-09-20");
        assertEquals(200,day.status(),day.body().toString());
        JsonNode plan=null,item=null;
        for(JsonNode evidence:day.body().path("evidence")){
            if("planned_task".equals(evidence.path("source_type").asText()))plan=evidence;
            if("collection".equals(evidence.path("source_type").asText())&&collection.toString().equals(evidence.path("id").asText()))item=evidence;
        }
        assertNotNull(plan);
        assertNotNull(item);
        assertEquals(done.toString(),plan.path("id").asText());
        assertEquals("done",plan.path("status").asText());
        assertEquals("2026-09-20",plan.path("planned_date").asText());
        assertEquals("保研",plan.path("project_title").asText());
        assertEquals("planned_task:"+done+"@1",plan.path("reference").asText());
        assertEquals("25.5",item.path("amount").asText());
        assertEquals(1,item.path("image_count").asInt());
        assertEquals(cover.toString(),item.path("cover_image_id").asText());
        assertEquals(400,get("/context/range?from=2026-09-21&to=2026-09-20").status());
        assertEquals(400,get("/context/range?from=2026-01-01&to=2027-01-02").status());
        assertEquals(400,get("/context/range?from=wrong&to=2026-09-20").status());
        assertEquals(404,get("/context/range?from=2026-09-20&to=2026-09-20&finance_batch="+UUID.randomUUID()).status());
    }
}
