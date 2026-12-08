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

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
@AutoConfigureMockMvc
class DayAnalysisIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;

    @BeforeEach void reset() {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE day_analyses,changes,revisions,operations CASCADE");
    }

    record Response(int status, JsonNode body) {}
    Response read(String date) throws Exception {
        var response=mvc.perform(get("/api/v1/day-analyses/"+date)).andReturn().getResponse();
        return new Response(response.getStatus(),json.readTree(response.getContentAsString()));
    }
    Response save(String date,String body,String key,String revision) throws Exception {
        var request=put("/api/v1/day-analyses/"+date).contentType(MediaType.APPLICATION_JSON).content(body);
        if(key!=null)request.header("Idempotency-Key",key);
        if(revision!=null)request.header("If-Match",revision);
        var response=mvc.perform(request).andReturn().getResponse();
        return new Response(response.getStatus(),json.readTree(response.getContentAsString()));
    }

    @Test void savesOnceReplaysAndKeepsRevisionHistory() throws Exception {
        String date="2026-09-27";
        assertTrue(read(date).body().path("item").isNull());
        String first="{\"body\":\"这一天的手动分析\",\"context_text\":\"当天提供给模型的资料\",\"source_label\":\"ChatGPT 手动整理\"}";
        String key="analysis-create-"+UUID.randomUUID();
        Response created=save(date,first,key,"\"0\"");
        assertEquals(200,created.status(),created.body().toString());
        String id=created.body().at("/item/id").asText();
        assertEquals("2026-09-27",created.body().at("/item/analysis_date").asText());
        assertEquals(1,created.body().at("/item/revision").asInt());
        assertEquals(id,save(date,first,key,"\"0\"").body().at("/item/id").asText());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM day_analyses",Integer.class));
        assertEquals(412,save(date,first,"analysis-race-"+UUID.randomUUID(),"\"0\"").status());

        String second="{\"body\":\"经人工修改的分析\",\"context_text\":\"更新后的上下文\",\"source_label\":\"ChatGPT 手动整理\"}";
        Response updated=save(date,second,"analysis-update-"+UUID.randomUUID(),"\"1\"");
        assertEquals(200,updated.status(),updated.body().toString());
        assertEquals(2,updated.body().at("/item/revision").asInt());
        assertEquals("经人工修改的分析",read(date).body().at("/item/body").asText());
        assertEquals(412,save(date,first,"analysis-stale-"+UUID.randomUUID(),"\"1\"").status());
        assertEquals(2,db.queryForObject("SELECT count(*) FROM revisions WHERE object_type='day_analysis' AND object_id=?",Integer.class,UUID.fromString(id)));
        assertEquals(2,db.queryForObject("SELECT count(*) FROM changes WHERE object_type='day_analysis' AND object_id=?",Integer.class,UUID.fromString(id)));
    }

    @Test void requiresManualSourceAndBoundedContent() throws Exception {
        String date="2026-09-27";
        assertEquals(428,save(date,"{\"body\":\"内容\",\"context_text\":\"\",\"source_label\":\"ChatGPT 手动整理\"}","analysis-no-revision-"+UUID.randomUUID(),null).status());
        assertEquals(400,save(date,"{\"body\":\"内容\",\"context_text\":\"\",\"source_label\":\"自动生成\"}","analysis-wrong-source-"+UUID.randomUUID(),"\"0\"").status());
        String tooLong="a".repeat(50001);
        String invalid=json.writeValueAsString(java.util.Map.of("body","内容","context_text",tooLong,"source_label","ChatGPT 手动整理"));
        assertEquals(400,save(date,invalid,"analysis-too-long-"+UUID.randomUUID(),"\"0\"").status());
        assertEquals(0,db.queryForObject("SELECT count(*) FROM day_analyses",Integer.class));
    }

    @Test void savesCodexDraftOnlyAfterExplicitPut() throws Exception {
        String date="2026-09-28";
        String payload="{\"body\":\"人工确认后的分析\",\"context_text\":\"当天资料\",\"source_label\":\"Codex · ChatGPT\"}";
        assertEquals(200,save(date,payload,"analysis-codex-"+UUID.randomUUID(),"\"0\"").status());
        assertEquals("Codex · ChatGPT",read(date).body().at("/item/source_label").asText());
    }
}
