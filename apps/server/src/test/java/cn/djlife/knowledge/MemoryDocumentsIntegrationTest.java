package cn.djlife.knowledge;

import cn.djlife.memory.MemoryDocuments;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipFile;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path=","lifeos.ai-execution-enabled=false","lifeos.knowledge-archives.worker-enabled=false"})
@AutoConfigureMockMvc @Transactional
class MemoryDocumentsIntegrationTest {
 @Autowired JdbcTemplate db; @Autowired MemoryDocuments documents; @Autowired MockMvc mvc; @Autowired ObjectMapper json;
 @Autowired KnowledgeArchiveExporter exporter; @MockitoBean KnowledgeArchiveJobs jobs;
 static final Path directory=createRoot();
 static Path createRoot(){try{return Files.createTempDirectory("lifeos-memory-docs-");}catch(Exception e){throw new RuntimeException(e);}}
 @org.springframework.test.context.DynamicPropertySource static void properties(org.springframework.test.context.DynamicPropertyRegistry registry){registry.add("lifeos.project-root",()->directory.toString());}
 @Test void downloadsAllMemoriesAndIncludesDocumentsInArchive() throws Exception {
  assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
  UUID source=UUID.randomUUID();
  db.update("INSERT INTO captures(id,content,original_content) VALUES(?,?,?)",source,"隔离来源","隔离来源");
  String marker="document-test-"+UUID.randomUUID();
  for(int i=0;i<105;i++)db.update("INSERT INTO memory_items(id,claim,kind,source_type,source_id,source_revision) VALUES(?,?,'fact','capture',?,1)",UUID.randomUUID(),marker+"-"+i,source);
  UUID retiredId=UUID.randomUUID();
  db.update("INSERT INTO memory_items(id,claim,kind,status,source_type,source_id,source_revision) VALUES(?,?,'fact','retired','capture',?,1)",retiredId,marker+"-retired",source);
  // Online reading must cover the same canonical records as complete Markdown export.
  var first=json.readTree(mvc.perform(get("/api/v1/memories")
      .param("status","active").param("kind","fact").param("q",marker)
      .param("limit","12").param("offset","0")).andReturn().getResponse().getContentAsString());
  assertEquals(105,first.path("total").asInt());
  assertEquals(12,first.path("items").size());
  assertTrue(first.path("has_more").asBoolean());
  assertEquals(12,first.path("next_offset").asInt());

  var last=json.readTree(mvc.perform(get("/api/v1/memories")
      .param("status","active").param("kind","fact").param("q",marker)
      .param("limit","12").param("offset","96")).andReturn().getResponse().getContentAsString());
  assertEquals(105,last.path("total").asInt());
  assertEquals(9,last.path("items").size());
  assertFalse(last.path("has_more").asBoolean());

  var archived=json.readTree(mvc.perform(get("/api/v1/memories")
      .param("status","retired").param("q",marker+"-retired")).andReturn().getResponse().getContentAsString());
  assertEquals(1,archived.path("total").asInt());
  assertEquals("retired",archived.path("items").get(0).path("status").asText());
  var direct=json.readTree(mvc.perform(get("/api/v1/memories/"+retiredId)).andReturn().getResponse().getContentAsString());
  assertEquals(retiredId.toString(),direct.path("item").path("id").asText());

  var response=mvc.perform(get("/api/v1/memories/documents/fact.md")).andReturn().getResponse();
  assertEquals(200,response.getStatus());assertTrue(response.getContentType().contains("text/markdown"));
  String markdown=response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
  for(int i=0;i<105;i++)assertTrue(markdown.contains(marker+"-"+i),"missing "+i);
  assertFalse(markdown.contains(marker+"-retired"));
  assertTrue(documents.render("history").markdown().contains(marker+"-retired"));
  assertEquals(404,mvc.perform(get("/api/v1/memories/documents/unknown.md")).andReturn().getResponse().getStatus());
  Files.createDirectories(directory.resolve("scripts"));
  for(String name:List.of("knowledge_client.py","knowledge_archive.py","knowledge_errors.py","knowledge_mcp.py"))Files.copy(Path.of("..","..","scripts",name),directory.resolve("scripts").resolve(name));
  UUID job=UUID.randomUUID();Path archiveRoot=directory.resolve(".runtime/knowledge-archives");Files.createDirectories(archiveRoot);Path folder=archiveRoot.resolve(job.toString()),zip=archiveRoot.resolve(job+".zip");
  when(jobs.directory(job)).thenReturn(folder);when(jobs.zip(job)).thenReturn(zip);
  exporter.export(Map.of("id",job,"options",Map.of("include_archived",false,"include_history",false,"include_assets",false,"include_originals",false)));
  try(var archive=new ZipFile(zip.toFile())){
   var entry=archive.getEntry("memory-documents/事实与近况.md");assertNotNull(entry);
   String exported=new String(archive.getInputStream(entry).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
   assertTrue(exported.contains(marker+"-104"));assertFalse(exported.contains(marker+"-retired"));
   assertNull(archive.getEntry("memory-documents/过去的认识.md"));
   assertNotNull(archive.getEntry("manifest.json"));
  }
 }
}
