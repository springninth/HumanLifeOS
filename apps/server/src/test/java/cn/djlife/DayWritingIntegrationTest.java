package cn.djlife;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import org.springframework.http.MediaType;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,properties={
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path=",
    "lifeos.understanding.worker-enabled=false","lifeos.history-answers.worker-enabled=false",
    "lifeos.knowledge.semantic-worker-enabled=false","lifeos.knowledge-archives.worker-enabled=false",
    "lifeos.health.worker-enabled=false"
})
@AutoConfigureMockMvc
@Transactional
class DayWritingIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Test void keepsFullDocumentsIdentityAndHonestTimeBasis() throws Exception {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        var same=UUID.randomUUID();var backfill=UUID.randomUUID();var deleted=UUID.randomUUID();var journal=UUID.randomUUID();
        db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis,created_at,content_doc) VALUES(?,?,?,?::date,'user_supplied',?::timestamptz,?::jsonb)",same,"第一段\n完整正文","第一段\n完整正文","2001-02-03","2001-02-03T01:00:00Z","{\"type\":\"doc\",\"content\":[]}");
        db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis,created_at) VALUES(?,?,?,?::date,'user_supplied',?::timestamptz)",backfill,"补记原文","补记原文","2001-02-03","2001-02-05T01:00:00Z");
        db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis,deleted_at) VALUES(?,?,?,?::date,'user_supplied',now())",deleted,"已删除","已删除","2001-02-03");
        db.update("INSERT INTO journals(id,journal_date,body,created_at) VALUES(?,?::date,?,?::timestamptz)",journal,"2001-02-03","独立日记","2001-02-04T01:00:00Z");
        var sourceA=UUID.randomUUID();var sourceB=UUID.randomUUID();
        for(var row:java.util.List.of(new Object[]{sourceB,"z.md","末尾原文\n\n保留空行","2001-02-03",true},new Object[]{sourceA,"a.md","第一份原文","2001-02-03",true},new Object[]{UUID.randomUUID(),"hidden.md","不应显示","2001-02-03",false},new Object[]{UUID.randomUUID(),"other.md","其他日期","2001-02-04",true},new Object[]{UUID.randomUUID(),"blank.md","  \n ","2001-02-03",true}))
            db.update("INSERT INTO source_documents(id,vault_key,relative_path,title,body,content_hash,document_date,present,source_modified_at) VALUES(?,'fixture',?,?,?,'hash',?::date,?,now())",row[0],row[1],row[1],row[2],row[3],row[4]);
        var response=mvc.perform(get("/api/v1/day-writing/2001-02-03")).andReturn().getResponse();
        assertEquals(200,response.getStatus());
        var body=json.readTree(response.getContentAsString());var entries=body.path("entries");
        assertEquals(3,entries.size());assertEquals(same.toString(),entries.get(0).path("id").asText());
        assertEquals("recorded_same_day",entries.get(0).path("time_basis").asText());
        assertEquals("doc",entries.get(0).path("content_doc").path("type").asText());
        assertEquals(journal.toString(),entries.get(1).path("id").asText());assertEquals("undated",entries.get(1).path("time_basis").asText());
        assertEquals(backfill.toString(),entries.get(2).path("id").asText());assertEquals("backfilled",entries.get(2).path("time_basis").asText());
        assertEquals("第一段\n完整正文\n\n独立日记\n\n补记原文",body.path("body").asText());
        var expanded=mvc.perform(get("/api/v1/day-writing/2001-02-03").param("include_sources","true")).andReturn().getResponse();assertEquals(200,expanded.getStatus());var full=json.readTree(expanded.getContentAsString());var all=full.path("entries");assertEquals(5,all.size());
        assertEquals(same.toString(),all.get(0).path("id").asText());assertEquals(journal.toString(),all.get(1).path("id").asText());assertEquals(backfill.toString(),all.get(2).path("id").asText());
        assertEquals(sourceA.toString(),all.get(3).path("id").asText());assertEquals(sourceB.toString(),all.get(4).path("id").asText());assertEquals("source",all.get(3).path("source_type").asText());assertEquals("a.md",all.get(3).path("title").asText());assertTrue(all.get(3).path("content_doc").isNull());assertTrue(all.get(3).path("recorded_at").isNull());assertEquals("2001-02-03",all.get(3).path("occurred_on").asText());assertEquals("undated",all.get(3).path("time_basis").asText());assertEquals("第一段\n完整正文\n\n独立日记\n\n补记原文\n\n第一份原文\n\n末尾原文\n\n保留空行",full.path("body").asText());
    }

    @Test void projectsOneCaptureToConfirmedPhaseDaysWithoutCopyingItsBody() throws Exception {
        String key="phase-capture-"+UUID.randomUUID();
        var created=mvc.perform(post("/api/v1/captures").header("Idempotency-Key",key).contentType(MediaType.APPLICATION_JSON)
            .content("{\"content\":\"一份阶段回顾原文\",\"occurred_on\":\"2003-04-10\",\"date_basis\":\"user_supplied\",\"source_label\":\"阶段回顾\",\"phase_dates\":[\"2003-04-12\",\"2003-04-11\",\"2003-04-12\",\"2003-04-10\"]}"))
            .andReturn().getResponse();
        assertEquals(201,created.getStatus());var item=json.readTree(created.getContentAsString()).path("item");String id=item.path("id").asText();
        assertEquals("[\"2003-04-11\",\"2003-04-12\"]",item.path("phase_dates").toString());
        assertEquals("[\"2003-04-11\",\"2003-04-12\"]",json.readTree(mvc.perform(get("/api/v1/captures/"+id)).andReturn().getResponse().getContentAsString()).at("/item/phase_dates").toString());
        assertEquals("[\"2003-04-11\",\"2003-04-12\"]",json.readTree(mvc.perform(get("/api/v1/history/capture/"+id)).andReturn().getResponse().getContentAsString()).at("/items/0/snapshot/phase_dates").toString());
        var projection=json.readTree(mvc.perform(get("/api/v1/day-writing/2003-04-11")).andReturn().getResponse().getContentAsString());
        assertEquals(0,projection.path("entries").size());assertEquals("",projection.path("body").asText());
        assertEquals(id,projection.at("/phase_references/0/id").asText());assertEquals("阶段回顾",projection.at("/phase_references/0/title").asText());assertEquals("2003-04-10",projection.at("/phase_references/0/occurred_on").asText());
        var preserved=mvc.perform(patch("/api/v1/captures/"+id).header("Idempotency-Key","phase-preserve-"+UUID.randomUUID()).header("If-Match","\"1\"").contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"修订阶段回顾原文\"}"))
            .andReturn().getResponse();
        assertEquals(200,preserved.getStatus());assertEquals("[\"2003-04-11\",\"2003-04-12\"]",json.readTree(preserved.getContentAsString()).at("/item/phase_dates").toString());
        var cleared=mvc.perform(patch("/api/v1/captures/"+id).header("Idempotency-Key","phase-clear-"+UUID.randomUUID()).header("If-Match","\"2\"").contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"修订阶段回顾原文\",\"phase_dates\":[]}"))
            .andReturn().getResponse();
        assertEquals(200,cleared.getStatus());assertEquals(0,json.readTree(cleared.getContentAsString()).at("/item/phase_dates").size());
        assertEquals(0,json.readTree(mvc.perform(get("/api/v1/day-writing/2003-04-11")).andReturn().getResponse().getContentAsString()).path("phase_references").size());
        var attached=mvc.perform(patch("/api/v1/captures/"+id).header("Idempotency-Key","phase-attach-"+UUID.randomUUID()).header("If-Match","\"3\"").contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"修订阶段回顾原文\",\"phase_dates\":[\"2003-04-11\"]}"))
            .andReturn().getResponse();
        assertEquals(200,attached.getStatus());db.update("UPDATE captures SET deleted_at=now() WHERE id=?",UUID.fromString(id));
        assertEquals(0,json.readTree(mvc.perform(get("/api/v1/day-writing/2003-04-11")).andReturn().getResponse().getContentAsString()).path("phase_references").size());
    }
}
