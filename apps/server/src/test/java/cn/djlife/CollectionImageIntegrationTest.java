package cn.djlife;

import cn.djlife.backup.DatabaseBackups;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
@AutoConfigureMockMvc
class CollectionImageIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired DataSource dataSource;
    @TempDir Path temporary;

    private UUID collection() {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        UUID id=UUID.randomUUID();
        db.update("INSERT INTO collections(id,title,kind,notes) VALUES(?,'image test','photo','')",id);
        return id;
    }
    private static byte[] png() { return new byte[]{(byte)137,80,78,71,13,10,26,10,1,2,3}; }
    private org.springframework.mock.web.MockHttpServletResponse upload(UUID collection,String key,byte[] bytes,String filename) throws Exception {
        return mvc.perform(multipart("/api/v1/collections/"+collection+"/images")
            .file(new MockMultipartFile("file",filename,"text/plain",bytes)).header("Idempotency-Key",key)).andReturn().getResponse();
    }
    @Test void uploadReadRetryDeduplicateAndDelete() throws Exception {
        UUID collection=collection(); byte[] bytes=png();
        String key="image-test-"+UUID.randomUUID();
        var first=upload(collection,key,bytes,"sample.png");
        assertEquals(201,first.getStatus(),first.getContentAsString());
        JsonNode body=json.readTree(first.getContentAsString());
        String id=body.at("/item/id").asText();
        assertEquals("image/png",body.at("/item/content_type").asText());
        assertFalse(body.path("item").has("sha256"));
        assertEquals(id,json.readTree(upload(collection,key,bytes,"sample.png").getContentAsString()).at("/item/id").asText());
        assertEquals(id,json.readTree(upload(collection,"image-again-"+UUID.randomUUID(),bytes,"other.png").getContentAsString()).at("/item/id").asText());
        var listed=mvc.perform(get("/api/v1/collections/"+collection+"/images")).andReturn().getResponse();
        assertEquals(1,json.readTree(listed.getContentAsString()).path("items").size());
        var content=mvc.perform(get("/api/v1/collections/"+collection+"/images/"+id+"/content")).andReturn().getResponse();
        assertEquals(200,content.getStatus()); assertEquals(MediaType.IMAGE_PNG_VALUE,content.getContentType()); assertArrayEquals(bytes,content.getContentAsByteArray());
        String deleteKey="image-delete-"+UUID.randomUUID();
        var deleted=mvc.perform(delete("/api/v1/collections/"+collection+"/images/"+id).header("Idempotency-Key",deleteKey)).andReturn().getResponse();
        assertEquals(200,deleted.getStatus());
        assertEquals(deleted.getContentAsString(),mvc.perform(delete("/api/v1/collections/"+collection+"/images/"+id).header("Idempotency-Key",deleteKey)).andReturn().getResponse().getContentAsString());
        assertEquals(404,mvc.perform(get("/api/v1/collections/"+collection+"/images/"+id+"/content")).andReturn().getResponse().getStatus());
        assertEquals(0,json.readTree(mvc.perform(get("/api/v1/collections/"+collection+"/images")).andReturn().getResponse().getContentAsString()).path("items").size());
    }

    @Test void rejectsInvalidMagicAndOversizeAndEnforcesLimit() throws Exception {
        UUID collection=collection();
        assertEquals(415,upload(collection,"image-bad-"+UUID.randomUUID(),"not an image".getBytes(),"fake.png").getStatus());
        byte[] huge=new byte[12*1024*1024+1]; System.arraycopy(png(),0,huge,0,png().length);
        assertEquals(400,upload(collection,"image-huge-"+UUID.randomUUID(),huge,"huge.png").getStatus());
        for(int i=0;i<12;i++) {
            byte[] unique=png(); unique[unique.length-1]=(byte)i;
            assertEquals(201,upload(collection,"image-limit-"+UUID.randomUUID(),unique,"item"+i+".png").getStatus());
        }
        byte[] extra=png(); extra[extra.length-1]=99;
        assertEquals(409,upload(collection,"image-limit-"+UUID.randomUUID(),extra,"extra.png").getStatus());
    }

    @Test void uploadedBytesSurviveVerifiedDatabaseBackupAndRestore() throws Exception {
        UUID collection=collection(); byte[] bytes=png();
        var uploaded=upload(collection,"image-backup-"+UUID.randomUUID(),bytes,"backup.png");
        assertEquals(201,uploaded.getStatus());
        String imageId=json.readTree(uploaded.getContentAsString()).at("/item/id").asText();
        var backups=new DatabaseBackups(dataSource,json,"jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos",
            System.getenv("LIFEOS_DB_PASSWORD"),System.getenv("LIFEOS_PROJECT_ROOT"),temporary.resolve("backups").toString());
        UUID backupId=UUID.randomUUID(); String restored=null;
        try {
            backups.start(backupId);
            Map<String,Object> manifest=null;
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
            while(System.nanoTime()<deadline) {
                manifest=backups.read(backupId);
                if(!"creating".equals(manifest.get("status")) && !"verifying".equals(manifest.get("status"))) break;
                Thread.sleep(100);
            }
            assertNotNull(manifest);
            assertEquals("verified",manifest.get("status"),manifest.toString());
            assertTrue(manifest.get("tables").toString().contains("collection_images"));
            restored=backups.restoreCopy(backupId);
            try(var connection=DriverManager.getConnection("jdbc:postgresql://127.0.0.1:54339/"+restored,"lifeos",System.getenv("LIFEOS_DB_PASSWORD"));
                var statement=connection.prepareStatement("SELECT content FROM collection_images WHERE id=?")) {
                statement.setObject(1,UUID.fromString(imageId));
                try(var rows=statement.executeQuery()) {
                    assertTrue(rows.next()); assertArrayEquals(bytes,rows.getBytes(1));
                }
            }
        } finally {
            if(restored!=null) db.execute("DROP DATABASE "+restored+" WITH (FORCE)");
            backups.close();
        }
    }
}
