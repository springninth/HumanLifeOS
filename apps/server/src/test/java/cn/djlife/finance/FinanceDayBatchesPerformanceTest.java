package cn.djlife.finance;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path=","lifeos.understanding.worker-enabled=false"})
@AutoConfigureMockMvc class FinanceDayBatchesPerformanceTest {
 @MockitoSpyBean JdbcTemplate db;@Autowired MockMvc mvc;@Autowired ObjectMapper json;
 @BeforeEach void reset(){assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));assertEquals(54339,db.queryForObject("SELECT inet_server_port()",Integer.class));db.execute("TRUNCATE finance_reviews,finance_groups,finance_batches,changes,revisions,operations CASCADE");}
 UUID batch(String name){UUID id=UUID.randomUUID();db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,?,?,1,1,1)",id,name,"0".repeat(64));return id;}
 void group(UUID batch,String last,String... times)throws Exception{var obs=new ArrayList<Map<String,Object>>();for(String t:times)obs.add(Map.of("normalized",Map.of("time",t)));db.update("INSERT INTO finance_groups(id,batch_id,platform,transaction_id,direction,observation_count,variant_count,last_time,search_text,payload) VALUES(?,?,'wechat',?,'expense',?,1,?,'',?)",UUID.randomUUID(),batch,UUID.randomUUID().toString(),times.length,last,json.writeValueAsString(Map.of("observations",obs)));}
 com.fasterxml.jackson.databind.JsonNode read(String day)throws Exception{var r=mvc.perform(get("/api/v1/finance/day-batches").param("date",day)).andReturn().getResponse();assertEquals(200,r.getStatus(),r.getContentAsString());return json.readTree(r.getContentAsString()).path("items");}
 @Test void skipProvenOldBatchButKeepCrossDayUnknownAndNewBatch()throws Exception{
  UUID old=batch("fixture-old");group(old,"2026-10-01 12:00:00","2026-10-01 12:00:00");
  UUID cross=batch("fixture-cross");group(cross,"2026-10-04 12:00:00","2026-10-02 10:00:00","2026-10-04 12:00:00");
  UUID unknown=batch("fixture-unknown");group(unknown,"","2026-10-02 09:00:00");clearInvocations(db);
  var found=read("2026-10-02");assertEquals(2,found.size());assertTrue(found.toString().contains("fixture-cross"));assertTrue(found.toString().contains("fixture-unknown"));
  verify(db,never()).queryForList("SELECT payload FROM finance_groups WHERE batch_id=?",old);verify(db).queryForList("SELECT payload FROM finance_groups WHERE batch_id=?",cross);verify(db).queryForList("SELECT payload FROM finance_groups WHERE batch_id=?",unknown);
  UUID fresh=batch("fixture-new");group(fresh,"2026-10-02 10:00:00","2026-10-02 10:00:00");assertEquals(3,read("2026-10-02").size());assertEquals(0,read("2026-11-01").size());
  db.update("UPDATE finance_groups SET last_time=?,payload=? WHERE batch_id=?","2026-11-01 10:00:00",json.writeValueAsString(Map.of("observations",List.of(Map.of("normalized",Map.of("time","2026-11-01 10:00:00"))))),old);
  db.update("UPDATE finance_batches SET revision=revision+1 WHERE id=?",old);var revised=read("2026-11-01");assertEquals(1,revised.size());assertTrue(revised.toString().contains("fixture-old"));
 }
}
