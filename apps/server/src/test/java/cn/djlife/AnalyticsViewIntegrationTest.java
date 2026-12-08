package cn.djlife;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
@AutoConfigureMockMvc
class AnalyticsViewIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;

    @BeforeEach void reset() {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE analytics_views,finance_batches,changes,revisions,operations CASCADE");
    }

    record Response(int status,JsonNode body) {}
    private Response send(MockHttpServletRequestBuilder request) throws Exception {
        var response=mvc.perform(request).andReturn().getResponse();
        return new Response(response.getStatus(),json.readTree(response.getContentAsString()));
    }
    private MockHttpServletRequestBuilder mutation(MockHttpServletRequestBuilder request,String key,String revision,String body) {
        request.contentType(MediaType.APPLICATION_JSON).header("Idempotency-Key",key);
        if(revision!=null)request.header("If-Match",revision);
        if(body!=null)request.content(body);
        return request;
    }
    private String payload(String name,String from,String to,String batch,String day) {
        return "{\"name\":"+json.valueToTree(name)+",\"from_date\":"+json.valueToTree(from)+
            ",\"to_date\":"+json.valueToTree(to)+",\"finance_batch_id\":"+
            (batch==null?"null":json.valueToTree(batch).toString())+",\"selected_day\":"+
            (day==null?"null":json.valueToTree(day).toString())+"}";
    }
    private Response list(boolean trash) throws Exception { return send(get("/api/v1/analytics/views?trash="+trash)); }
    private int count() { return db.queryForObject("SELECT count(*) FROM analytics_views",Integer.class); }

    @Test void persistsNamedFilterWithIdempotencyRevisionTrashAndRestore() throws Exception {
        UUID batch=UUID.randomUUID();
        db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,?,?,?,?,?)",
            batch,"test-analytics","hash",1,0,0);
        String body=payload("  秋季回顾  ","2026-09-01","2026-09-30",batch.toString(),"2026-09-21");
        Response created=send(mutation(post("/api/v1/analytics/views"),"analytics-create-1",null,body));
        assertEquals(200,created.status(),created.body().toString());
        String id=created.body().at("/item/id").asText();
        assertEquals("秋季回顾",created.body().at("/item/name").asText());
        assertEquals(batch.toString(),created.body().at("/item/finance_batch_id").asText());
        assertEquals(1,created.body().at("/item/revision").asInt());
        assertEquals(created.body(),send(mutation(post("/api/v1/analytics/views"),"analytics-create-1",null,body)).body());
        assertEquals(1,count());
        assertEquals(id,list(false).body().at("/items/0/id").asText());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM revisions WHERE object_type='analytics_view'",Integer.class));
        db.update("DELETE FROM finance_batches WHERE id=?",batch);
        assertEquals(batch.toString(),list(false).body().at("/items/0/finance_batch_id").asText());

        String edit=payload("更新视图","2026-09-01","2026-09-30",null,null);
        Response updated=send(mutation(put("/api/v1/analytics/views/"+id),"analytics-update-1","\"1\"",edit));
        assertEquals(200,updated.status(),updated.body().toString());
        assertTrue(updated.body().at("/item/finance_batch_id").isNull());
        assertEquals(2,updated.body().at("/item/revision").asInt());
        assertEquals(412,send(mutation(put("/api/v1/analytics/views/"+id),"analytics-update-stale","\"1\"",edit)).status());
        assertEquals("更新视图",list(false).body().at("/items/0/name").asText());

        Response deleted=send(mutation(delete("/api/v1/analytics/views/"+id),"analytics-delete-1","\"2\"",null));
        assertEquals(200,deleted.status(),deleted.body().toString());
        assertEquals(3,deleted.body().at("/item/revision").asInt());
        assertFalse(deleted.body().at("/item/deleted_at").isNull());
        assertEquals(0,list(false).body().path("items").size());
        assertEquals(id,list(true).body().at("/items/0/id").asText());
        assertEquals(409,send(mutation(put("/api/v1/analytics/views/"+id),"analytics-edit-deleted","\"3\"",edit)).status());
        Response restored=send(mutation(post("/api/v1/analytics/views/"+id+"/restore"),"analytics-restore-1","\"3\"","{}"));
        assertEquals(200,restored.status(),restored.body().toString());
        assertEquals(4,restored.body().at("/item/revision").asInt());
        assertEquals(1,list(false).body().path("items").size());
        assertEquals(0,list(true).body().path("items").size());
        assertEquals(4,db.queryForObject("SELECT count(*) FROM changes WHERE object_type='analytics_view'",Integer.class));
    }

    @Test void invalidDatesRangeAndBatchDoNotWrite() throws Exception {
        String root="/api/v1/analytics/views";
        assertEquals(400,send(mutation(post(root),"analytics-invalid-1",null,
            payload("test","bad-date","2026-10-01",null,null))).status());
        assertEquals(400,send(mutation(post(root),"analytics-invalid-date",null,
            payload("test","2026-02-30","2026-10-01",null,null))).status());
        assertEquals(400,send(mutation(post(root),"analytics-invalid-2",null,
            payload("test","2026-10-02","2026-10-01",null,null))).status());
        assertEquals(400,send(mutation(post(root),"analytics-invalid-3",null,
            payload("test","2024-01-01","2026-10-01",null,null))).status());
        assertEquals(400,send(mutation(post(root),"analytics-invalid-4",null,
            payload("test","2026-10-01","2026-10-02",null,"2026-10-03"))).status());
        assertEquals(404,send(mutation(post(root),"analytics-invalid-5",null,
            payload("test","2026-10-01","2026-10-02",UUID.randomUUID().toString(),null))).status());
        assertEquals(400,send(mutation(post(root),"analytics-invalid-6",null,
            "{\"name\":\"test\",\"from_date\":\"2026-10-01\",\"to_date\":\"2026-10-02\",\"selected_day\":null}")).status());
        assertEquals(400,send(mutation(post(root),"analytics-invalid-extra",null,
            payload("test","2026-10-01","2026-10-02",null,null).replace("}",",\"extra\":1}"))).status());
        assertEquals(0,count());
        assertEquals(0,db.queryForObject("SELECT count(*) FROM operations",Integer.class));
    }
}
