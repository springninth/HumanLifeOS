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

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
class GlobalSearchIntegrationTest {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    final HttpClient client=HttpClient.newHttpClient();

    @BeforeEach void reset(){
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE finance_ledger_events,finance_groups,finance_batches,memory_items,daily_events,collections,source_documents,journals,tasks,projects,captures,changes,revisions,operations CASCADE");
    }
    record Response(int status,JsonNode body){}
    Response search(String suffix) throws Exception {
        var response=client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/search"+suffix)).GET().build(),HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(),json.readTree(response.body()));
    }
    JsonNode group(JsonNode root,String type){
        for(JsonNode group:root.path("groups"))if(type.equals(group.path("type").asText()))return group;
        fail("Missing search group: "+type);return null;
    }

    @Test void groupsCurrentRecordsAndSearchesBodyWithoutExposingSourceHash() throws Exception {
        UUID capture=UUID.randomUUID(),deleted=UUID.randomUUID(),journal=UUID.randomUUID(),event=UUID.randomUUID(),source=UUID.randomUUID(),missing=UUID.randomUUID();
        db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,?,?,DATE '2026-09-03','user_supplied')",capture,"收到樱花邮件","收到樱花邮件");
        db.update("INSERT INTO captures(id,content,original_content,deleted_at) VALUES(?,?,?,now())",deleted,"樱花已删除","樱花已删除");
        db.update("INSERT INTO journals(id,journal_date,body) VALUES(?,DATE '2026-09-03',?)",journal,"今天写了很长的樱花日记");
        db.update("INSERT INTO daily_events(id,event_date,category,title,body,status) VALUES(?,DATE '2026-09-03','邮件','回信',?,'occurred')",event,"樱花相关的完整事件内容");
        db.update("INSERT INTO source_documents(id,vault_key,relative_path,title,body,content_hash,document_date,source_modified_at) VALUES(?,'test','a.md','资料','樱花原文',repeat('a',64),DATE '2026-09-03',now())",source);
        db.update("INSERT INTO source_documents(id,vault_key,relative_path,title,body,content_hash,document_date,source_modified_at,present) VALUES(?,'test','b.md','旧资料','樱花失效',repeat('b',64),DATE '2026-09-03',now(),false)",missing);
        Response response=search("?q=%E6%A8%B1%E8%8A%B1");
        assertEquals(200,response.status(),response.body().toString());
        assertEquals(1,group(response.body(),"capture").path("total").asInt());
        assertEquals(1,group(response.body(),"journal").path("total").asInt());
        assertEquals(1,group(response.body(),"event").path("total").asInt());
        assertEquals(1,group(response.body(),"source").path("total").asInt());
        assertEquals("2026-09-03",group(response.body(),"capture").at("/items/0/date").asText());
        assertFalse(response.body().toString().contains("content_hash"));
        assertFalse(response.body().toString().contains(missing.toString()));
        assertEquals(400,search("?q=x&offset=-1").status());
    }
}
