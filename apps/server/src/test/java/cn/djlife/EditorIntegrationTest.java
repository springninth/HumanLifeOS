package cn.djlife;

import com.fasterxml.jackson.databind.*;
import cn.djlife.backup.DatabaseBackups;
import org.junit.jupiter.api.io.TempDir;
import javax.sql.DataSource;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
@AutoConfigureMockMvc
class EditorIntegrationTest {
    record OldCaptureInput(String content,java.time.LocalDate occurred_on,String date_basis,String source_label) {}
    record OldJournalInput(String body) {}
    @Autowired MockMvc mvc; @Autowired JdbcTemplate db; @Autowired ObjectMapper json; @Autowired DataSource dataSource; @TempDir Path temporary;
    String key() { return "editor-test-"+UUID.randomUUID(); }
    JsonNode doc(String asset) throws Exception { return json.readTree("{\"type\":\"doc\",\"content\":[{\"type\":\"paragraph\",\"content\":[{\"type\":\"text\",\"text\":\"正文\"}]},{\"type\":\"image\",\"attrs\":{\"assetId\":\""+asset+"\",\"src\":\"/api/v1/editor-assets/"+asset+"/content\",\"width\":50}}]}"); }
    JsonNode imageDoc(String asset,Integer width,String align) {
        var attrs=json.createObjectNode().put("assetId",asset).put("src","/api/v1/editor-assets/"+asset+"/content");
        if(width!=null)attrs.put("width",width);if(align!=null)attrs.put("align",align);
        var image=json.createObjectNode().put("type","image").set("attrs",attrs);
        return json.createObjectNode().put("type","doc").set("content",json.createArrayNode().add(image));
    }
    @Test void imageSizingAlignmentRoundTripsWithoutChangingAssetOrInvalidWrites() throws Exception {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        byte[] png={(byte)137,80,78,71,13,10,26,10,77};
        var upload=mvc.perform(multipart("/api/v1/editor-assets").file(new MockMultipartFile("file","layout.png","image/png",png)).header("Idempotency-Key",key())).andReturn().getResponse();
        assertEquals(201,upload.getStatus(),upload.getContentAsString());String asset=json.readTree(upload.getContentAsString()).at("/item/id").asText();
        JsonNode resized=imageDoc(asset,37,"left");
        var saved=mvc.perform(post("/api/v1/captures").header("Idempotency-Key",key()).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("content","图片布局","content_doc",resized)))).andReturn().getResponse();
        assertEquals(201,saved.getStatus(),saved.getContentAsString());String capture=json.readTree(saved.getContentAsString()).at("/item/id").asText();
        assertEquals(resized,json.readTree(mvc.perform(get("/api/v1/captures/"+capture)).andReturn().getResponse().getContentAsString()).at("/item/content_doc"));
        assertArrayEquals(png,mvc.perform(get("/api/v1/editor-assets/"+asset+"/content")).andReturn().getResponse().getContentAsByteArray());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM editor_asset_links WHERE record_id=? AND asset_id=?",Integer.class,UUID.fromString(capture),UUID.fromString(asset)));
        JsonNode legacy=imageDoc(asset,50,null);var old=mvc.perform(post("/api/v1/captures").header("Idempotency-Key",key()).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("content","旧图兼容","content_doc",legacy)))).andReturn().getResponse();
        assertEquals(201,old.getStatus(),old.getContentAsString());assertFalse(json.readTree(old.getContentAsString()).at("/item/content_doc/content/0/attrs").has("align"));
        int captures=db.queryForObject("SELECT count(*) FROM captures",Integer.class),links=db.queryForObject("SELECT count(*) FROM editor_asset_links",Integer.class);
        var fractional=imageDoc(asset,37,"left").deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)fractional.at("/content/0/attrs")).put("width",37.5);
        var nonTextAlign=imageDoc(asset,37,"left").deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)nonTextAlign.at("/content/0/attrs")).put("align",1);
        for(JsonNode invalid:List.of(imageDoc(asset,9,"left"),imageDoc(asset,101,"left"),fractional,imageDoc(asset,37,"wide"),nonTextAlign)) {
            var rejected=mvc.perform(post("/api/v1/captures").header("Idempotency-Key",key()).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("content","非法图片布局","content_doc",invalid)))).andReturn().getResponse();
            assertEquals(400,rejected.getStatus(),rejected.getContentAsString());
        }
        assertEquals(captures,db.queryForObject("SELECT count(*) FROM captures",Integer.class));assertEquals(links,db.queryForObject("SELECT count(*) FROM editor_asset_links",Integer.class));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM editor_assets WHERE id=?",Integer.class,UUID.fromString(asset)));
    }
    @Test void imageLibraryListsOnlyAssetsLinkedIntoSavedDocuments() throws Exception {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        byte[] linkedBytes={(byte)137,80,78,71,13,10,26,10,51},orphanBytes={(byte)137,80,78,71,13,10,26,10,52};
        var linkedUpload=mvc.perform(multipart("/api/v1/editor-assets").file(new MockMultipartFile("file","library-linked.png","image/png",linkedBytes)).header("Idempotency-Key",key())).andReturn().getResponse();
        var orphanUpload=mvc.perform(multipart("/api/v1/editor-assets").file(new MockMultipartFile("file","library-orphan.png","image/png",orphanBytes)).header("Idempotency-Key",key())).andReturn().getResponse();
        String linked=json.readTree(linkedUpload.getContentAsString()).at("/item/id").asText(),orphan=json.readTree(orphanUpload.getContentAsString()).at("/item/id").asText();
        var capture=mvc.perform(post("/api/v1/captures").header("Idempotency-Key",key()).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("content","视觉素材","content_doc",doc(linked))))).andReturn().getResponse();
        assertEquals(201,capture.getStatus(),capture.getContentAsString());
        var response=mvc.perform(get("/api/v1/editor-assets").param("kind","image").param("q","library-").param("offset","0")).andReturn().getResponse();
        assertEquals(200,response.getStatus(),response.getContentAsString());JsonNode result=json.readTree(response.getContentAsString());
        assertEquals(1,result.path("items").size());assertEquals(linked,result.at("/items/0/id").asText());assertEquals("library-linked.png",result.at("/items/0/name").asText());assertTrue(result.at("/items/0/url").asText().endsWith(linked+"/content"));assertFalse(result.toString().contains(orphan));assertFalse(result.path("has_more").asBoolean());
    }
    @Test void oldCaptureOperationFingerprintRemainsCompatible() throws Exception {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        String k=key(); OldCaptureInput payload=new OldCaptureInput("old client",null,null,null);
        var saved=mvc.perform(post("/api/v1/captures").header("Idempotency-Key",k).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload))).andReturn().getResponse(); assertEquals(201,saved.getStatus());
        String hash=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(List.of("capture.create",payload,""))));
        assertEquals(hash,db.queryForObject("SELECT request_hash FROM operations WHERE id=?",String.class,k));
    }
    @Test void rejectsUnsafeNodesAndServesAttachmentsWithoutExecution() throws Exception {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        byte[] oversizedImage=new byte[12*1024*1024+1];
        byte[] signature={(byte)137,80,78,71,13,10,26,10}; System.arraycopy(signature,0,oversizedImage,0,signature.length);
        var oversized=mvc.perform(multipart("/api/v1/editor-assets").file(new MockMultipartFile("file","oversized.png","application/octet-stream",oversizedImage)).header("Idempotency-Key",key())).andReturn().getResponse();
        assertEquals(400,oversized.getStatus(),oversized.getContentAsString());
        byte[] bytes="<script>alert(1)</script>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String k=key();
        var upload=mvc.perform(multipart("/api/v1/editor-assets").file(new MockMultipartFile("file","test.html","text/html",bytes)).header("Idempotency-Key",k)).andReturn().getResponse();
        assertEquals(201,upload.getStatus()); String id=json.readTree(upload.getContentAsString()).at("/item/id").asText();
        assertEquals("file",json.readTree(upload.getContentAsString()).at("/item/kind").asText());
        var download=mvc.perform(get("/api/v1/editor-assets/"+id+"/content")).andReturn().getResponse();
        assertEquals("application/octet-stream",download.getContentType()); assertTrue(download.getHeader("Content-Disposition").startsWith("attachment")); assertArrayEquals(bytes,download.getContentAsByteArray());
        var conflict=mvc.perform(multipart("/api/v1/editor-assets").file(new MockMultipartFile("file","other.html","text/html",bytes)).header("Idempotency-Key",k)).andReturn().getResponse(); assertEquals(409,conflict.getStatus());
        for(String unsafe:List.of("{\"type\":\"doc\",\"content\":[{\"type\":\"script\"}]}",doc(id).toString(),"{\"type\":\"doc\",\"content\":[{\"type\":\"paragraph\",\"content\":[{\"type\":\"text\",\"text\":\"x\",\"marks\":[{\"type\":\"link\",\"attrs\":{\"href\":\"javascript:alert(1)\"}}]}]}]}")) {
            var response=mvc.perform(post("/api/v1/captures").header("Idempotency-Key",key()).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("content","unsafe","content_doc",json.readTree(unsafe))))).andReturn().getResponse(); assertEquals(400,response.getStatus(),response.getContentAsString());
        }
        var linked=mvc.perform(post("/api/v1/captures").header("Idempotency-Key",key()).contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"attachment\",\"content_doc\":{\"type\":\"doc\",\"content\":[{\"type\":\"attachment\",\"attrs\":{\"assetId\":\""+id+"\",\"name\":\"test.html\"}}]}}")).andReturn().getResponse(); assertEquals(201,linked.getStatus());
    }
    @Test void richDocumentsAssetsCompatibilityAndAtomicity() throws Exception {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        byte[] png={(byte)137,80,78,71,13,10,26,10,42};
        String uploadKey=key();
        var upload=mvc.perform(multipart("/api/v1/editor-assets").file(new MockMultipartFile("file","sample.png","image/png",png)).header("Idempotency-Key",uploadKey)).andReturn().getResponse();
        assertEquals(201,upload.getStatus(),upload.getContentAsString());
        String asset=json.readTree(upload.getContentAsString()).at("/item/id").asText();
        for(String k:List.of(uploadKey,key())) {
            var retry=mvc.perform(multipart("/api/v1/editor-assets").file(new MockMultipartFile("file","sample.png","image/png",png)).header("Idempotency-Key",k)).andReturn().getResponse();
            assertEquals(asset,json.readTree(retry.getContentAsString()).at("/item/id").asText());
        }
        assertArrayEquals(png,mvc.perform(get("/api/v1/editor-assets/"+asset+"/content")).andReturn().getResponse().getContentAsByteArray());
        String createKey=key(), payload=json.writeValueAsString(Map.of("content","正文".repeat(20001),"content_doc",doc(asset)));
        var created=mvc.perform(post("/api/v1/captures").header("Idempotency-Key",createKey).contentType(MediaType.APPLICATION_JSON).content(payload)).andReturn().getResponse();
        assertEquals(201,created.getStatus(),created.getContentAsString());
        String id=json.readTree(created.getContentAsString()).at("/item/id").asText();
        assertEquals(doc(asset),json.readTree(mvc.perform(get("/api/v1/captures/"+id)).andReturn().getResponse().getContentAsString()).at("/item/content_doc"));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM editor_asset_links WHERE record_id=?",Integer.class,UUID.fromString(id)));
        var retry=mvc.perform(post("/api/v1/captures").header("Idempotency-Key",createKey).contentType(MediaType.APPLICATION_JSON).content(payload)).andReturn().getResponse();
        assertEquals(id,json.readTree(retry.getContentAsString()).at("/item/id").asText());
        var conflict=mvc.perform(patch("/api/v1/captures/"+id).header("Idempotency-Key",key()).header("If-Match","\"2\"").contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"lost\"}")).andReturn().getResponse();
        assertEquals(412,conflict.getStatus());
        var invalid=mvc.perform(patch("/api/v1/captures/"+id).header("Idempotency-Key",key()).header("If-Match","\"1\"").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("content","bad","content_doc",doc(UUID.randomUUID().toString()))))).andReturn().getResponse();
        assertEquals(400,invalid.getStatus());
        assertEquals(1,db.queryForObject("SELECT revision FROM captures WHERE id=?",Integer.class,UUID.fromString(id)));
        var patched=mvc.perform(patch("/api/v1/captures/"+id).header("Idempotency-Key",key()).header("If-Match","\"1\"").contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"plain\"}")).andReturn().getResponse();
        assertEquals(200,patched.getStatus()); assertTrue(json.readTree(patched.getContentAsString()).at("/item/content_doc").isNull());
        assertEquals(0,db.queryForObject("SELECT count(*) FROM editor_asset_links WHERE record_id=?",Integer.class,UUID.fromString(id)));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM editor_assets WHERE id=?",Integer.class,UUID.fromString(asset)));
        assertTrue(db.queryForObject("SELECT snapshot FROM revisions WHERE object_type='capture' AND object_id=? AND revision=1",String.class,UUID.fromString(id)).contains(asset));
        JsonNode table=json.readTree("{\"type\":\"doc\",\"content\":[{\"type\":\"table\",\"content\":[{\"type\":\"tableRow\",\"content\":[{\"type\":\"tableCell\",\"attrs\":{\"colspan\":1,\"rowspan\":1,\"colwidth\":null},\"content\":[{\"type\":\"paragraph\",\"content\":[{\"type\":\"text\",\"text\":\"cell\"}]}]}]}]}]}");
        var tableSave=mvc.perform(patch("/api/v1/captures/"+id).header("Idempotency-Key",key()).header("If-Match","\"2\"").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("content","cell","content_doc",table)))).andReturn().getResponse();
        assertEquals(200,tableSave.getStatus(),tableSave.getContentAsString()); assertEquals(table,json.readTree(tableSave.getContentAsString()).at("/item/content_doc"));
        String date="2199-"+String.format("%02d-%02d",new Random().nextInt(12)+1,new Random().nextInt(28)+1);
        db.update("DELETE FROM journals WHERE journal_date=?::date",date);
        var journal=mvc.perform(put("/api/v1/journals/"+date).header("Idempotency-Key",key()).header("If-Match","\"0\"").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("body","长".repeat(100001),"content_doc",doc(asset))))).andReturn().getResponse();
        assertEquals(200,journal.getStatus(),journal.getContentAsString());
        assertEquals(doc(asset),json.readTree(mvc.perform(get("/api/v1/journals/"+date)).andReturn().getResponse().getContentAsString()).at("/item/content_doc"));
        var backups=new DatabaseBackups(dataSource,json,"jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos",System.getenv("LIFEOS_DB_PASSWORD"),System.getenv("LIFEOS_PROJECT_ROOT"),temporary.resolve("backups").toString());
        UUID backupId=UUID.randomUUID(); String restored=null;
        try {
            backups.start(backupId); Map<String,Object> manifest=null; long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
            while(System.nanoTime()<deadline) { manifest=backups.read(backupId); if(!Set.of("creating","verifying").contains(manifest.get("status"))) break; Thread.sleep(100); }
            assertNotNull(manifest); assertEquals("verified",manifest.get("status"),manifest.toString());
            assertTrue(manifest.get("tables").toString().contains("editor_assets")); assertTrue(manifest.get("tables").toString().contains("editor_asset_links"));
            restored=backups.restoreCopy(backupId);
            try(var c=DriverManager.getConnection("jdbc:postgresql://127.0.0.1:54339/"+restored,"lifeos",System.getenv("LIFEOS_DB_PASSWORD")); var stmt=c.prepareStatement("SELECT content FROM editor_assets WHERE id=?")) {
                stmt.setObject(1,UUID.fromString(asset)); try(var r=stmt.executeQuery()) { assertTrue(r.next()); assertArrayEquals(png,r.getBytes(1)); }
                try(var links=c.createStatement(); var r=links.executeQuery("SELECT count(*) FROM editor_asset_links WHERE asset_id='"+asset+"'")) { assertTrue(r.next()); assertTrue(r.getInt(1)>0); }
            }
        } finally { if(restored!=null) db.execute("DROP DATABASE "+restored+" WITH (FORCE)"); backups.close(); }
        var plain=mvc.perform(put("/api/v1/journals/"+date).header("Idempotency-Key",key()).header("If-Match","\"1\"").contentType(MediaType.APPLICATION_JSON).content("{\"body\":\"old client\"}")).andReturn().getResponse();
        assertEquals(200,plain.getStatus()); assertTrue(json.readTree(plain.getContentAsString()).at("/item/content_doc").isNull());
    }
}
