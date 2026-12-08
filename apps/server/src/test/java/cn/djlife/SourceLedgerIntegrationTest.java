package cn.djlife;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.http.MediaType;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
@AutoConfigureMockMvc
class SourceLedgerIntegrationTest {
    @TempDir static Path root;
    @DynamicPropertySource static void sourceRoot(DynamicPropertyRegistry registry) { registry.add("lifeos.source-root",()->root.toString()); }
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;

    @BeforeEach void reset() {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE intake_capture_references,intake_source_locations,intake_assets,jobs,captures,changes,revisions,operations CASCADE");
    }
    record Response(int status,JsonNode body,byte[] bytes) {}
    Response postJson(String path,String body,String key) throws Exception {
        var response=mvc.perform(post("/api/v1/intake"+path).header("Idempotency-Key",key)
            .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse();
        return new Response(response.getStatus(),json.readTree(response.getContentAsString()),response.getContentAsByteArray());
    }
    Response getJson(String path) throws Exception {
        var response=mvc.perform(get("/api/v1/intake"+path)).andReturn().getResponse();
        return new Response(response.getStatus(),json.readTree(response.getContentAsString()),response.getContentAsByteArray());
    }
    static String hash(byte[] bytes) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
    static String payload(String name,String sha) { return "{\"items\":[{\"relative_path\":\""+name+"\",\"expected_sha256\":\""+sha+"\"}]}"; }
    static Path stage(String batch,String name,byte[] bytes) throws Exception {
        Path file=root.resolve(batch).resolve(name); Files.createDirectories(file.getParent()); Files.write(file,bytes); return file;
    }
    String capture() {
        UUID id=UUID.randomUUID(); db.update("INSERT INTO captures(id,content,original_content) VALUES(?,?,?)",id,"test","test"); return id.toString();
    }

    @Test void registersAtomicallyDeduplicatesContentAndLinksMultipleSources() throws Exception {
        byte[] a="source A".getBytes(); byte[] b="source B".getBytes();
        stage("batch-a","a.txt",a); stage("batch-a","sub/b.txt",b); stage("batch-b","copy.txt",a);
        String body="{\"items\":[{\"relative_path\":\"a.txt\",\"expected_sha256\":\""+hash(a)+"\"},{\"relative_path\":\"sub/b.txt\",\"expected_sha256\":\""+hash(b)+"\"}]}";
        Response first=postJson("/batches/batch-a/sources",body,"source-atomic-001");
        assertEquals(200,first.status(),first.body().toString());
        assertEquals(2,first.body().path("items").size());
        assertEquals(first.body(),postJson("/batches/batch-a/sources",body,"source-atomic-001").body());
        assertEquals(first.body().at("/items/0/id").asText(),postJson("/batches/batch-a/sources",body,"source-atomic-002").body().at("/items/0/id").asText());
        Response copy=postJson("/batches/batch-b/sources",payload("copy.txt",hash(a)),"source-copy-001");
        assertEquals(200,copy.status(),copy.body().toString());
        assertEquals(2,db.queryForObject("SELECT count(*) FROM intake_assets",Integer.class));
        assertEquals(3,db.queryForObject("SELECT count(*) FROM intake_source_locations",Integer.class));
        String capture=capture(); String id1=first.body().at("/items/0/source_id").asText(); String id2=copy.body().at("/items/0/source_id").asText();
        String refs="{\"items\":[{\"source_id\":\""+id1+"\",\"locator\":\"line 2\"},{\"source_id\":\""+id2+"\"}]}";
        Response linked=postJson("/captures/"+capture+"/references",refs,"source-link-001");
        assertEquals(200,linked.status(),linked.body().toString());
        assertEquals(2,linked.body().path("items").size());
        assertEquals(2,postJson("/captures/"+capture+"/references",refs,"source-link-002").body().path("items").size());
        Response read=getJson("/captures/"+capture+"/references");
        assertEquals(200,read.status()); assertEquals("verified",read.body().at("/items/0/status").asText());
        var pending=mvc.perform(get("/api/v1/intake/sources/"+id1+"/download")).andReturn();
        var download=mvc.perform(asyncDispatch(pending)).andReturn().getResponse();
        assertEquals(200,download.getStatus()); assertArrayEquals(a,download.getContentAsByteArray());
        assertEquals(2,db.queryForObject("SELECT count(*) FROM intake_capture_references",Integer.class));
    }

    @Test void rejectsTraversalMismatchChangedLocationAndChangedDownload() throws Exception {
        byte[] valid="good".getBytes(); byte[] changed="bad".getBytes();
        Path file=stage("batch-safe","good.txt",valid);
        assertEquals(400,postJson("/batches/batch-safe/sources",payload("../outside.txt",hash(valid)),"source-travel-001").status());
        assertEquals(400,postJson("/batches/../sources",payload("good.txt",hash(valid)),"source-travel-002").status());
        Response mismatch=postJson("/batches/batch-safe/sources",payload("good.txt",hash(changed)),"source-mismat-001");
        assertEquals(409,mismatch.status(),mismatch.body().toString());
        assertEquals(0,db.queryForObject("SELECT count(*) FROM intake_source_locations",Integer.class));
        Response good=postJson("/batches/batch-safe/sources",payload("good.txt",hash(valid)),"source-valid-001");
        assertEquals(200,good.status(),good.body().toString());
        String id=good.body().at("/items/0/source_id").asText();
        Files.write(file,changed);
        assertEquals(409,postJson("/batches/batch-safe/sources",payload("good.txt",hash(changed)),"source-change-001").status());
        assertEquals(409,mvc.perform(get("/api/v1/intake/sources/"+id+"/download")).andReturn().getResponse().getStatus());
        String capture=capture();
        postJson("/captures/"+capture+"/references","{\"items\":[{\"source_id\":\""+id+"\"}]}","source-link-003");
        assertEquals("changed",getJson("/captures/"+capture+"/references").body().at("/items/0/status").asText());
        Files.delete(file);
        assertEquals("missing",getJson("/captures/"+capture+"/references").body().at("/items/0/status").asText());
    }

    @Test void rejectsSymlinkWhenSupported() throws Exception {
        byte[] content="outside".getBytes(); Path target=stage("other-batch","outside.txt",content);
        Path link=root.resolve("safe-link"); Files.createDirectories(link);
        try { Files.createSymbolicLink(link.resolve("link.txt"),target); }
        catch(UnsupportedOperationException | java.io.IOException | SecurityException e) { return; }
        assertEquals(400,postJson("/batches/safe-link/sources",payload("link.txt",hash(content)),"source-symlink-001").status());
    }

    @Test void failedBatchAndFailedReferenceListLeaveNoPartialRows() throws Exception {
        byte[] first="first".getBytes(); byte[] second="second".getBytes();
        stage("batch-atomic","first.txt",first); stage("batch-atomic","second.txt",second);
        String invalid="{\"items\":[{\"relative_path\":\"first.txt\",\"expected_sha256\":\""+hash(first)+"\"},{\"relative_path\":\"second.txt\",\"expected_sha256\":\""+hash(first)+"\"}]}";
        assertEquals(409,postJson("/batches/batch-atomic/sources",invalid,"source-atomic-003").status());
        assertEquals(0,db.queryForObject("SELECT count(*) FROM intake_assets",Integer.class));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM intake_source_locations",Integer.class));
        String id=postJson("/batches/batch-atomic/sources",payload("first.txt",hash(first)),"source-atomic-004").body().at("/items/0/source_id").asText();
        String capture=capture();
        String links="{\"items\":[{\"source_id\":\""+id+"\"},{\"source_id\":\""+UUID.randomUUID()+"\"}]}";
        assertEquals(404,postJson("/captures/"+capture+"/references",links,"source-atomic-005").status());
        assertEquals(0,db.queryForObject("SELECT count(*) FROM intake_capture_references",Integer.class));
    }

    @Test void previewsOnlyVerifiedImagesAndRejectsChangedOrMissingFiles() throws Exception {
        byte[] png=new byte[]{(byte)137,80,78,71,13,10,26,10,5};
        Path file=stage("preview-batch","picture.bin",png);
        String id=postJson("/batches/preview-batch/sources",payload("picture.bin",hash(png)),"preview-register-001")
            .body().at("/items/0/source_id").asText();
        var pending=mvc.perform(get("/api/v1/intake/sources/"+id+"/preview")).andReturn();
        var preview=mvc.perform(asyncDispatch(pending)).andReturn().getResponse();
        assertEquals(200,preview.getStatus()); assertEquals("image/png",preview.getContentType());
        assertArrayEquals(png,preview.getContentAsByteArray());
        Files.write(file,new byte[]{1,2,3});
        assertEquals(409,mvc.perform(get("/api/v1/intake/sources/"+id+"/preview")).andReturn().getResponse().getStatus());
        Files.delete(file);
        assertEquals(404,mvc.perform(get("/api/v1/intake/sources/"+id+"/preview")).andReturn().getResponse().getStatus());
        byte[] text="plain text".getBytes(); stage("preview-batch","text.txt",text);
        String textId=postJson("/batches/preview-batch/sources",payload("text.txt",hash(text)),"preview-register-002")
            .body().at("/items/0/source_id").asText();
        assertEquals(415,mvc.perform(get("/api/v1/intake/sources/"+textId+"/preview")).andReturn().getResponse().getStatus());
    }
}
