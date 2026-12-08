package cn.djlife.memory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,properties={
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test",
    "lifeos.vault-path=","lifeos.understanding.worker-enabled=false",
    "lifeos.knowledge.semantic-worker-enabled=false","lifeos.history-answers.worker-enabled=false"
})
@AutoConfigureMockMvc
class FocusNoteIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;

    @BeforeEach void clean() {
        db.update("DELETE FROM operations WHERE id LIKE 'focus-note-%'");
        db.update("DELETE FROM memory_focus_notes");
    }

    @AfterEach void cleanFixtures() {
        db.update("DELETE FROM captures WHERE content=?","原记录不能被便笺删除");
        db.update("DELETE FROM operations WHERE id LIKE 'focus-note-%'");
        db.update("DELETE FROM memory_focus_notes");
    }

    private JsonNode createNote(String body,String key,int status) throws Exception {
        return json.readTree(mvc.perform(post("/api/v1/memories/focus-notes")
                .header("Idempotency-Key",key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("body",body))))
            .andExpect(status().is(status)).andReturn().getResponse().getContentAsByteArray());
    }

    private JsonNode getNotes() throws Exception {
        return json.readTree(mvc.perform(get("/api/v1/memories/focus-notes"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }

    @Test void preservesExactWordsOrdersNewestAndMakesPostIdempotent() throws Exception {
        String first="  保留我原来的措辞，不要替我整理。  ";
        JsonNode created=createNote(first,"focus-note-create-1",201);
        assertEquals(first,created.at("/item/body").asText());
        assertTrue(created.at("/item/id").isTextual());
        assertTrue(created.at("/item/created_at").isTextual());

        JsonNode replay=createNote(first,"focus-note-create-1",201);
        assertEquals(created.at("/item/id").asText(),replay.at("/item/id").asText());
        Thread.sleep(5);
        JsonNode second=createNote("第二条关注", "focus-note-create-2",201);

        JsonNode listed=getNotes();
        assertEquals(2,listed.path("items").size());
        assertEquals(second.at("/item/id").asText(),listed.at("/items/0/id").asText());
        assertEquals(first,listed.at("/items/1/body").asText());
    }

    @Test void rejectsBlankOversizeAndRequiresReplayKey() throws Exception {
        createNote(" \n\t ","focus-note-blank",400);
        createNote("x".repeat(1001),"focus-note-too-long",400);
        mvc.perform(post("/api/v1/memories/focus-notes")
                .contentType(MediaType.APPLICATION_JSON).content("{\"body\":\"缺少操作号\"}"))
            .andExpect(status().isBadRequest());
        assertEquals(0,getNotes().path("items").size());
    }

    @Test void deletesOnlyTheDedicatedNoteAndExportsRemainingNotes() throws Exception {
        UUID unrelated=UUID.randomUUID();
        db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,?,?,current_date,'user_supplied')",unrelated,"原记录不能被便笺删除","原记录不能被便笺删除");
        UUID removed=UUID.fromString(createNote("会删除的便笺","focus-note-delete-1",201).at("/item/id").asText());
        createNote("会保留并导出的便笺","focus-note-delete-2",201);

        mvc.perform(delete("/api/v1/memories/focus-notes/{id}",removed))
            .andExpect(status().isOk()).andExpect(result ->
                assertTrue(json.readTree(result.getResponse().getContentAsByteArray()).path("deleted").asBoolean()));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM captures WHERE id=?",Integer.class,unrelated));
        assertEquals(1,getNotes().path("items").size());

        JsonNode exported=json.readTree(mvc.perform(get("/api/v1/export"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        assertEquals(27,exported.path("schema_version").asInt());
        assertEquals("会保留并导出的便笺",exported.at("/memory_focus_notes/0/body").asText());
        mvc.perform(delete("/api/v1/memories/focus-notes/{id}",removed))
            .andExpect(status().isNotFound());
    }
}
