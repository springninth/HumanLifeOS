package cn.djlife;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

@SpringBootTest(properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
@AutoConfigureMockMvc
class ObjectReadIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @BeforeEach void reset() {
        assertEquals("lifeos_test", db.queryForObject("SELECT current_database()", String.class));
        db.execute("TRUNCATE collections,tasks,projects CASCADE");
    }

    @Test void exactReadsPreserveIdentityLinksDeletionAndReadOnlyState() throws Exception {
        UUID p1=UUID.randomUUID(),p2=UUID.randomUUID();
        UUID t1=UUID.randomUUID(),t2=UUID.randomUUID(),t3=UUID.randomUUID();
        UUID c1=UUID.randomUUID(),c2=UUID.randomUUID();
        db.update("INSERT INTO projects(id,title,description,status) VALUES(?,?,?,?)",p1,"同名项目","第一个项目","active");
        db.update("INSERT INTO projects(id,title,description,status) VALUES(?,?,?,?)",p2,"同名项目","第二个项目","paused");
        db.update("INSERT INTO tasks(id,title,notes,project_id,status) VALUES(?,?,?,?,?)",t1,"任务一","",p1,"todo");
        db.update("INSERT INTO tasks(id,title,notes,project_id,status) VALUES(?,?,?,?,?)",t2,"任务二","",p1,"doing");
        db.update("INSERT INTO tasks(id,title,notes,project_id,status) VALUES(?,?,?,?,?)",t3,"任务三","",p2,"done");
        db.update("INSERT INTO collections(id,title,kind,notes,project_id) VALUES(?,?,?,?,?)",c1,"同名藏品","other","第一个",p1);
        db.update("INSERT INTO collections(id,title,kind,notes,project_id,deleted_at) VALUES(?,?,?,?,?,now())",c2,"同名藏品","other","第二个",p2);
        long cursor=db.queryForObject("SELECT value FROM change_clock WHERE id=1",Long.class);
        long changes=db.queryForObject("SELECT count(*) FROM changes",Long.class);
        long revisions=db.queryForObject("SELECT count(*) FROM revisions",Long.class);
        long operations=db.queryForObject("SELECT count(*) FROM operations",Long.class);

        JsonNode project=getOk("/api/v1/projects/"+p1);
        assertEquals(p1.toString(),project.at("/item/id").asText());
        assertEquals(1,project.at("/item/revision").asInt());
        assertEquals(2,project.path("tasks").size());
        assertTrue(project.path("tasks").toString().contains(t1.toString()));
        assertTrue(project.path("tasks").toString().contains(t2.toString()));
        assertFalse(project.path("tasks").toString().contains(t3.toString()));
        assertEquals(p1.toString(),getOk("/api/v1/tasks/"+t1).at("/project/id").asText());
        assertEquals(t1.toString(),getOk("/api/v1/tasks/"+t1).at("/item/id").asText());
        JsonNode first=getOk("/api/v1/collections/"+c1),deleted=getOk("/api/v1/collections/"+c2);
        assertEquals(c1.toString(),first.at("/item/id").asText());
        assertEquals("第一个",first.at("/item/notes").asText());
        assertEquals(p1.toString(),first.at("/project/id").asText());
        assertEquals(c2.toString(),deleted.at("/item/id").asText());
        assertEquals("第二个",deleted.at("/item/notes").asText());
        assertEquals(p2.toString(),deleted.at("/project/id").asText());
        assertFalse(deleted.at("/item/deleted_at").isNull());
        assertEquals(cursor,db.queryForObject("SELECT value FROM change_clock WHERE id=1",Long.class));
        assertEquals(changes,db.queryForObject("SELECT count(*) FROM changes",Long.class));
        assertEquals(revisions,db.queryForObject("SELECT count(*) FROM revisions",Long.class));
        assertEquals(operations,db.queryForObject("SELECT count(*) FROM operations",Long.class));
    }

    @Test void missingAndMalformedIdsReturn404And400() throws Exception {
        UUID absent=UUID.randomUUID();
        for(String type:new String[]{"projects","tasks","collections"}) {
            assertEquals(404,status("/api/v1/"+type+"/"+absent));
            assertEquals(400,status("/api/v1/"+type+"/not-a-uuid"));
        }
    }

    private JsonNode getOk(String path) throws Exception {
        var response=mvc.perform(get(path)).andReturn().getResponse();
        assertEquals(200,response.getStatus(),response.getContentAsString());
        return json.readTree(response.getContentAsString());
    }
    private int status(String path) throws Exception { return mvc.perform(get(path)).andReturn().getResponse().getStatus(); }
}
