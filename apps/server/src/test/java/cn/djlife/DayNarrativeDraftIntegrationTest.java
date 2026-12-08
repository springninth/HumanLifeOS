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
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
@AutoConfigureMockMvc
class DayNarrativeDraftIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;

    @BeforeEach void reset() {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE day_narrative_drafts,journals,changes,revisions,operations CASCADE");
    }

    record Response(int status, JsonNode body) {}
    Response read(String date) throws Exception {
        var response=mvc.perform(get("/api/v1/day-narrative-drafts/"+date)).andReturn().getResponse();
        return new Response(response.getStatus(),json.readTree(response.getContentAsString()));
    }
    Response save(String date,String payload,String revision) throws Exception {
        var response=mvc.perform(put("/api/v1/day-narrative-drafts/"+date)
            .contentType(MediaType.APPLICATION_JSON)
            .header("Idempotency-Key","narrative-"+UUID.randomUUID())
            .header("If-Match",revision).content(payload)).andReturn().getResponse();
        return new Response(response.getStatus(),json.readTree(response.getContentAsString()));
    }

    @Test void savesReadsUpdatesAndExportsWithoutChangingJournal() throws Exception {
        String date="2026-09-29";
        db.update("INSERT INTO journals(id,journal_date,body) VALUES(?,?,?)",UUID.randomUUID(),LocalDate.parse(date),"正式日记原文");
        assertTrue(read(date).body().path("item").isNull());

        String initial="{\"body\":\"一天的叙事草稿\",\"context_text\":\"规则提纲上下文\",\"source_label\":\"规则提纲\"}";
        Response created=save(date,initial,"\"0\"");
        assertEquals(200,created.status(),created.body().toString());
        assertEquals(date,created.body().at("/item/draft_date").asText());
        assertEquals(1,created.body().at("/item/revision").asInt());
        String id=created.body().at("/item/id").asText();
        assertEquals("一天的叙事草稿",read(date).body().at("/item/body").asText());
        assertEquals(412,save(date,initial,"\"0\"").status());

        String edited="{\"body\":\"人工编辑后的叙事\",\"context_text\":\"确认后的来源快照\",\"source_label\":\"人工编辑\"}";
        Response updated=save(date,edited,"\"1\"");
        assertEquals(200,updated.status(),updated.body().toString());
        assertEquals(2,updated.body().at("/item/revision").asInt());
        assertEquals(412,save(date,initial,"\"1\"").status());
        assertEquals(2,db.queryForObject("SELECT count(*) FROM revisions WHERE object_type='day_narrative_draft' AND object_id=?",Integer.class,UUID.fromString(id)));

        assertEquals("正式日记原文",db.queryForObject("SELECT body FROM journals WHERE journal_date=?",String.class,LocalDate.parse(date)));
        JsonNode export=json.readTree(mvc.perform(get("/api/v1/export")).andReturn().getResponse().getContentAsString());
        assertEquals(16,export.path("schema_version").asInt());
        assertTrue(export.path("finance_ledger_events").isArray());
        assertTrue(export.path("finance_ledger_relations").isArray());
        assertEquals(1,export.path("day_narrative_drafts").size());
        assertEquals("人工编辑后的叙事",export.at("/day_narrative_drafts/0/body").asText());
    }
}
