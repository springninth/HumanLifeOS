package cn.djlife;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.http.MediaType;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
@AutoConfigureMockMvc
class DatedCaptureIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;

    @BeforeEach void reset(){
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE jobs,captures,changes,revisions,operations CASCADE");
    }
    record Response(int status,JsonNode body){}
    Response request(String method,String path,String body,String key,String revision) throws Exception {
        var builder=method.equals("GET")?get("/api/v1"+path):method.equals("POST")?post("/api/v1"+path):patch("/api/v1"+path);
        if(key!=null)builder.header("Idempotency-Key",key);
        if(revision!=null)builder.header("If-Match",revision);
        if(body!=null)builder.contentType(MediaType.APPLICATION_JSON).content(body);
        var response=mvc.perform(builder).andReturn().getResponse();
        return new Response(response.getStatus(),json.readTree(response.getContentAsString()));
    }
    @Test void usesSuppliedDateAcrossDayRangeAndMonthlyViewsWithoutLosingProvenance() throws Exception {
        String key="dated-capture-"+UUID.randomUUID();
        String payload="{\"content\":\"过去的真实记录\",\"occurred_on\":\"2020-04-03\",\"date_basis\":\"user_supplied\",\"source_label\":\"手机记录.md\"}";
        Response created=request("POST","/captures",payload,key,null);
        assertEquals(201,created.status(),created.body().toString());
        String id=created.body().at("/item/id").asText();
        assertEquals(id,request("POST","/captures",payload,key,null).body().at("/item/id").asText());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM captures WHERE id=?",Integer.class,UUID.fromString(id)));

        Response day=request("GET","/context/day?date=2020-04-03",null,null,null);
        assertEquals(200,day.status(),day.body().toString());
        JsonNode dated=null;
        for(JsonNode item:day.body().path("evidence"))if(id.equals(item.path("id").asText()))dated=item;
        assertNotNull(dated,day.body().toString());
        assertEquals("手机记录.md",dated.path("source_label").asText());
        assertEquals("user_supplied",dated.path("date_basis").asText());
        assertEquals("imported",dated.path("record_origin").asText());
        Response range=request("GET","/context/range?from=2020-04-03&to=2020-04-03",null,null,null);
        assertEquals(1,range.body().at("/days/0/captures").asInt());
        Response insights=request("GET","/insights?from=2020-04-01&to=2020-04-30",null,null,null);
        assertEquals(1,insights.body().at("/monthly/0/captures").asInt());

        Response changed=request("PATCH","/captures/"+id,"{\"content\":\"补充后的记录\"}","dated-update-"+UUID.randomUUID(),"\"1\"");
        assertEquals(200,changed.status(),changed.body().toString());
        assertEquals("2020-04-03",changed.body().at("/item/occurred_on").asText());
        assertEquals("手机记录.md",changed.body().at("/item/source_label").asText());
        assertEquals("过去的真实记录",changed.body().at("/item/original_content").asText());
        assertEquals("补充后的记录",changed.body().at("/item/content").asText());
        assertEquals(1,request("GET","/context/range?from=2020-04-03&to=2020-04-03",null,null,null).body().at("/days/0/captures").asInt());

        Response cleared=request("PATCH","/captures/"+id,
            "{\"content\":\"补充后的记录\",\"occurred_on\":null,\"date_basis\":null,\"source_label\":null}",
            "dated-clear-"+UUID.randomUUID(),"\"2\"");
        assertEquals(200,cleared.status(),cleared.body().toString());
        assertTrue(cleared.body().at("/item/occurred_on").isNull());
        assertTrue(cleared.body().at("/item/date_basis").isNull());
        assertTrue(cleared.body().at("/item/source_label").isNull());
        assertEquals("过去的真实记录",cleared.body().at("/item/original_content").asText());
        assertEquals(0,request("GET","/context/range?from=2020-04-03&to=2020-04-03",null,null,null).body().at("/days/0/captures").asInt());
    }
}
