package cn.djlife.ai;
import cn.djlife.analysis.CodexDayAnalysisService;
import cn.djlife.knowledge.answers.CodexHistoryAnswerProvider;
import cn.djlife.understanding.CodexUnderstandingProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.ai.api-key-file=${java.io.tmpdir}/lifeos-api-fixture-key","lifeos.vault-path=","lifeos.understanding.worker-enabled=false","lifeos.history-answers.worker-enabled=false","lifeos.knowledge.semantic-worker-enabled=false"})
@AutoConfigureMockMvc @Import(TestAiCatalog.class)
class AiApiIntegrationTest {
 @Autowired JdbcTemplate db;@Autowired MockMvc mvc;@Autowired ObjectMapper json;@Autowired AiRuntimeSettings settings;@Autowired AiCallGate gate;@Autowired AiApiCredential credential;@Autowired cn.djlife.understanding.RecordUnderstandingWorker worker;@Autowired CodexUnderstandingProvider understanding;@Autowired CodexHistoryAnswerProvider answers;@Autowired CodexDayAnalysisService analysis;
 @Test void draftAndAllProvidersUseSelectedApiWithoutPersistingSecret()throws Exception{
  assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));assertEquals(54339,db.queryForObject("SELECT inet_server_port()",Integer.class));
  Path keyPath=Path.of(System.getProperty("java.io.tmpdir"),"lifeos-api-fixture-key");Files.deleteIfExists(keyPath);db.update("UPDATE ai_runtime_settings SET provider='codex_chatgpt',api_base_url='',paused=false,revision=1,model=NULL,effort=NULL WHERE id=1");
  var calls=new AtomicInteger();var output=new java.util.concurrent.atomic.AtomicReference<>("{}");var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
  server.createContext("/v1/models",e->{assertEquals("Bearer fixture-secret",e.getRequestHeaders().getFirst("Authorization"));byte[] b="{\"data\":[{\"id\":\"fixture-model\"}]}".getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(200,b.length);e.getResponseBody().write(b);e.close();});
  server.createContext("/v1/chat/completions",e->{assertEquals("Bearer fixture-secret",e.getRequestHeaders().getFirst("Authorization"));var body=json.readTree(e.getRequestBody());assertEquals("fixture-model",body.path("model").asText());calls.incrementAndGet();byte[] b=json.writeValueAsBytes(Map.of("choices",List.of(Map.of("message",Map.of("content",output.get())))));e.sendResponseHeaders(200,b.length);e.getResponseBody().write(b);e.close();});server.start();
  try{
   String base="http://127.0.0.1:"+server.getAddress().getPort()+"/v1";
   var saved=mvc.perform(put("/api/v1/ai/api-config").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("base_url",base,"api_key","fixture-secret")))).andReturn().getResponse();assertEquals(200,saved.getStatus(),saved.getContentAsString());assertFalse(saved.getContentAsString().contains("fixture-secret"));
   var models=mvc.perform(post("/api/v1/ai/models").contentType(MediaType.APPLICATION_JSON).content("{}" )).andReturn().getResponse();assertEquals(200,models.getStatus(),models.getContentAsString());assertEquals("fixture-model",json.readTree(models.getContentAsString()).at("/models/0/id").asText());assertEquals("codex_chatgpt",settings.selection().provider());
   settings.save(new AiRuntimeSettings.Input("fixture-model",null,false,"openai_compatible"),"\"2\"",UUID.randomUUID().toString());
   var providerState=mvc.perform(get("/api/v1/day-analyses/provider")).andReturn().getResponse();assertEquals(200,providerState.getStatus());var status=json.readTree(providerState.getContentAsString());assertTrue(status.path("connected").asBoolean());assertTrue(status.path("configured").asBoolean());assertTrue(status.path("ready").asBoolean());assertTrue(status.path("verification_not_tested").asBoolean());assertEquals("fixture-model",status.path("model").asText());
   org.springframework.test.util.ReflectionTestUtils.setField(analysis,"executionEnabled",false);try{var disabled=assertThrows(cn.djlife.platform.ApiException.class,()->analysis.polishWriting(LocalDate.parse("2026-10-01"),"fixture"));assertEquals("AI_DISABLED",disabled.code);}finally{org.springframework.test.util.ReflectionTestUtils.setField(analysis,"executionEnabled",true);}
   try(var active=gate.begin()){credential.save("new-fixture-secret");assertEquals("fixture-secret",gate.apiKey());assertEquals("openai_compatible",active.selection().provider());}credential.save("fixture-secret");
   assertTrue(understanding.understand("fixture","{}",2).isObject());assertTrue(answers.invoke("plan","fixture").isObject());assertTrue(answers.invoke("answer","fixture").isObject());assertEquals("{}",analysis.polishWriting(LocalDate.parse("2026-10-01"),"fixture").get("body"));var draft=(Map<?,?>)org.springframework.test.util.ReflectionTestUtils.invokeMethod(analysis,"draft",LocalDate.parse("2026-10-01"),"fixture");assertEquals("API · 兼容通道",draft.get("source_label"));assertEquals("openai_compatible",draft.get("provider"));assertEquals("fixture-model",draft.get("model"));assertEquals(5,calls.get());
   var capture=mvc.perform(post("/api/v1/captures").header("Idempotency-Key",UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content("{\"content\":\"fixture invalid output\",\"occurred_on\":\"2026-10-01\",\"date_basis\":\"user_supplied\"}")).andReturn().getResponse();assertEquals(201,capture.getStatus(),capture.getContentAsString());String source=json.readTree(capture.getContentAsString()).at("/item/id").asText();
   var generate=mvc.perform(post("/api/v1/record-understanding/capture/"+source+"/generate").header("Idempotency-Key",UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content("{\"source_revision\":1}")).andReturn().getResponse();assertEquals(202,generate.getStatus(),generate.getContentAsString());assertTrue(worker.runOne());
   var state=mvc.perform(get("/api/v1/record-understanding/capture/"+source)).andReturn().getResponse();assertEquals("failed",json.readTree(state.getContentAsString()).at("/job/status").asText());
   output.set("{\"candidates\":[],\"memory_candidates\":[],\"association_candidates\":[]}");var retry=mvc.perform(post("/api/v1/record-understanding/capture/"+source+"/generate").header("Idempotency-Key",UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content("{\"source_revision\":1}")).andReturn().getResponse();assertEquals(202,retry.getStatus(),retry.getContentAsString());assertTrue(worker.runOne());
   state=mvc.perform(get("/api/v1/record-understanding/capture/"+source)).andReturn().getResponse();assertEquals("succeeded",json.readTree(state.getContentAsString()).at("/job/status").asText());
   db.update("DELETE FROM day_analyses WHERE analysis_date='2099-12-30'");
   var savedAnalysis=mvc.perform(put("/api/v1/day-analyses/2099-12-30").header("If-Match","\"0\"").header("Idempotency-Key",UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("body","fixture","context_text","fixture","source_label","API · 兼容通道")))).andReturn().getResponse();assertEquals(200,savedAnalysis.getStatus(),savedAnalysis.getContentAsString());assertEquals("API · 兼容通道",db.queryForObject("SELECT source_label FROM day_analyses WHERE analysis_date='2099-12-30'",String.class));db.update("DELETE FROM day_analyses WHERE analysis_date='2099-12-30'");
   assertEquals(0,db.queryForObject("SELECT count(*) FROM operations o WHERE row_to_json(o)::text LIKE '%fixture-secret%'",Integer.class));
  }finally{server.stop(0);Files.deleteIfExists(keyPath);db.update("UPDATE ai_runtime_settings SET provider='codex_chatgpt',api_base_url='',model=NULL,effort=NULL,paused=false,revision=1 WHERE id=1");}
 }
}

