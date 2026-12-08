package cn.djlife;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
@AutoConfigureMockMvc
class CollectionCategoryIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;

    private String key(){return "category-test-"+UUID.randomUUID();}
    private JsonNode body(org.springframework.mock.web.MockHttpServletResponse response) throws Exception {
        return json.readTree(response.getContentAsString());
    }
    private org.springframework.mock.web.MockHttpServletResponse createCategory(String name,String key) throws Exception {
        return mvc.perform(post("/api/v1/collection-categories").contentType(MediaType.APPLICATION_JSON)
            .header("Idempotency-Key",key).content(json.writeValueAsString(java.util.Map.of("label",name)))).andReturn().getResponse();
    }
    private org.springframework.mock.web.MockHttpServletResponse createCollection(String kind) throws Exception {
        return mvc.perform(post("/api/v1/collections").contentType(MediaType.APPLICATION_JSON)
            .header("Idempotency-Key",key()).content(json.writeValueAsString(java.util.Map.of("title","分类测试物品","kind",kind,"notes","")))).andReturn().getResponse();
    }
    @Test void migrateCategoriesAndManageWithoutLosingUsedItems() throws Exception {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        JsonNode initial=body(mvc.perform(get("/api/v1/collection-categories")).andReturn().getResponse());
        for(String code:new String[]{"device","box","game","photo","ticket","trip","other"})
            assertTrue(initial.path("items").findValuesAsText("code").contains(code),code);

        String suffix=UUID.randomUUID().toString();
        String originalLabel="我的镜头-"+suffix;
        String renamedLabel="我的相机-"+suffix;
        String restoredLabel="我的老相机-"+suffix;
        String operation=key();
        var created=createCategory("  "+originalLabel+"  ",operation);
        assertEquals(201,created.getStatus(),created.getContentAsString());
        JsonNode category=body(created).path("item");
        String code=category.path("code").asText();
        assertTrue(code.startsWith("user:"));
        assertEquals(originalLabel,category.path("label").asText());
        assertEquals(code,body(createCategory("  "+originalLabel+"  ",operation)).at("/item/code").asText());
        assertEquals(409,createCategory(originalLabel,key()).getStatus());

        var made=createCollection(code);
        assertEquals(201,made.getStatus(),made.getContentAsString());
        JsonNode collection=body(made).path("item");
        String collectionId=collection.path("id").asText();
        assertEquals(400,createCollection("user:unknown").getStatus());

        var renamed=mvc.perform(patch("/api/v1/collection-categories/"+code)
            .contentType(MediaType.APPLICATION_JSON).header("Idempotency-Key",key())
            .header("If-Match","\"1\"").content(json.writeValueAsString(java.util.Map.of("label",renamedLabel))))
            .andReturn().getResponse();
        assertEquals(200,renamed.getStatus(),renamed.getContentAsString());
        var archived=mvc.perform(post("/api/v1/collection-categories/"+code+"/archive")
            .header("Idempotency-Key",key()).header("If-Match","\"2\""))
            .andReturn().getResponse();
        assertEquals(200,archived.getStatus(),archived.getContentAsString());
        assertEquals(409,createCollection(code).getStatus());
        JsonNode listing=body(mvc.perform(get("/api/v1/collections")).andReturn().getResponse()).path("items");
        JsonNode retained=null;
        for(JsonNode row:listing) if(collectionId.equals(row.path("id").asText())) retained=row;
        assertNotNull(retained);
        assertEquals(renamedLabel,retained.path("kind_label").asText());
        JsonNode categories=body(mvc.perform(get("/api/v1/collection-categories")).andReturn().getResponse()).path("items");
        boolean counted=false;
        for(JsonNode row:categories) if(code.equals(row.path("code").asText())) {
            assertEquals(1,row.path("item_count").asInt());
            counted=true;
        }
        assertTrue(counted);

        var saved=mvc.perform(patch("/api/v1/collections/"+collectionId).contentType(MediaType.APPLICATION_JSON)
            .header("Idempotency-Key",key()).header("If-Match","\"1\"")
            .content(json.writeValueAsString(java.util.Map.of("title","分类测试物品已改","kind",code,"notes",""))))
            .andReturn().getResponse();
        assertEquals(200,saved.getStatus(),saved.getContentAsString());
        var duplicate=createCategory(renamedLabel,key());
        assertEquals(201,duplicate.getStatus(),duplicate.getContentAsString());
        var conflict=mvc.perform(post("/api/v1/collection-categories/"+code+"/restore")
            .header("Idempotency-Key",key()).header("If-Match","\"3\""))
            .andReturn().getResponse();
        assertEquals(409,conflict.getStatus());
        var renamedArchived=mvc.perform(patch("/api/v1/collection-categories/"+code)
            .contentType(MediaType.APPLICATION_JSON).header("Idempotency-Key",key())
            .header("If-Match","\"3\"").content(json.writeValueAsString(java.util.Map.of("label",restoredLabel))))
            .andReturn().getResponse();
        assertEquals(200,renamedArchived.getStatus());
        var restored=mvc.perform(post("/api/v1/collection-categories/"+code+"/restore")
            .header("Idempotency-Key",key()).header("If-Match","\"4\""))
            .andReturn().getResponse();
        assertEquals(200,restored.getStatus(),restored.getContentAsString());
        assertEquals(201,createCollection(code).getStatus());
    }
}
