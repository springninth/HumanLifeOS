package cn.djlife;

import cn.djlife.platform.CommandBus;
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

import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
@AutoConfigureMockMvc
class RangeAnalysisIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired CommandBus commands;

    @BeforeEach void reset() {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE range_analyses,memory_items,finance_batches,manual_activities,manictime_days,steam_local_snapshots,captures,changes,revisions,operations CASCADE");
    }

    JsonNode getJson(String path) throws Exception {
        var response=mvc.perform(get(path)).andReturn().getResponse();
        assertEquals(200,response.getStatus(),response.getContentAsString());
        return json.readTree(response.getContentAsString());
    }

    @Test void selectedDaysCarryRealEvidenceAndBoundaries() throws Exception {
        UUID capture=UUID.randomUUID();
        db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,?,?,?,?)",
            capture,"10月1日提交材料；10月2日计划检查。","10月1日提交材料；10月2日计划检查。",LocalDate.parse("2026-10-01"),"source_date");
        UUID manual=UUID.randomUUID();
        db.update("INSERT INTO manual_activities(id,activity_date,kind,name,duration_seconds,note) VALUES(?,?,?,?,?,?)",
            manual,LocalDate.parse("2026-10-02"),"game","测试游戏",1800,"人工确认");
        db.update("INSERT INTO manictime_days(activity_date,source_id,source_version,digest,total_seconds) VALUES(?,?,?,?,?)",
            LocalDate.parse("2026-10-02"),"test","v1","digest",1200);
        db.update("INSERT INTO manictime_observations(activity_date,report_id,hour_local,common_id,application,seconds) VALUES(?,?,?,?,?,?)",
            LocalDate.parse("2026-10-02"),1,java.sql.Timestamp.valueOf("2026-10-02 12:00:00"),7,"测试应用",1200);
        db.update("INSERT INTO steam_local_snapshots(account_name,profile_key,content_digest,observed_at,game_count,installed_count,playtime_known_count) VALUES(?,?,?,?,?,?,?)",
            "zijiang666","profile","steam-digest",java.sql.Timestamp.valueOf("2026-10-03 00:00:00"),1,1,1);
        db.update("INSERT INTO steam_local_games(snapshot_id,appid,name,installed,last_played_at) VALUES((SELECT max(id) FROM steam_local_snapshots),?,?,?,?)",
            10,"Steam 测试游戏",true,java.sql.Timestamp.valueOf("2026-10-02 12:00:00"));
        UUID batch=UUID.randomUUID(), group=UUID.randomUUID();
        db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,?,?,?,?,?)",
            batch,batch.toString(),"finance-digest",1,1,1);
        var observation=Map.of("normalized",Map.of("time","2026-10-01 12:00:00","amount","18.00","status","交易成功","direction","支出"),
            "raw",Map.of("交易类型","餐饮"),"counterparty","测试商户");
        db.update("INSERT INTO finance_groups(id,batch_id,platform,transaction_id,direction,observation_count,variant_count,last_time,search_text,payload) VALUES(?,?,?,?,?,?,?,?,?,?)",
            group,batch,"alipay","test-transaction","支出",1,1,"2026-10-01 12:00:00","test",commands.encode(Map.of("observations",List.of(observation),"parties",List.of())));

        String url="/api/v1/range-analyses/context?from=2026-10-01&to=2026-10-02&finance_batch="+batch;
        JsonNode result=getJson(url), days=result.path("days");
        assertEquals(2,days.size());
        assertTrue(result.path("context_text").asText().contains("提交材料"));
        assertTrue(result.path("context_text").asText().contains("测试商户"));
        assertTrue(result.path("context_text").asText().contains("测试应用"));
        assertTrue(result.path("context_text").asText().contains("Steam 测试游戏"));
        assertTrue(result.path("context_text").asText().contains("人工确认"));
        assertTrue(result.path("context_text").asText().length()<=15000);
        assertEquals("2026-10-01",days.get(0).path("date").asText());
        assertEquals("2026-10-02",days.get(1).path("date").asText());
        assertTrue(getJson("/api/v1/range-analyses/context?from=2026-10-01&to=2026-10-02")
            .path("context_text").asText().contains("账单批次 未选择"));
        assertEquals(400,mvc.perform(get("/api/v1/range-analyses/context?from=2026-09-01&to=2026-10-02")).andReturn().getResponse().getStatus());
    }

    @Test void saveReplaysAndDetectsChangedSource() throws Exception {
        UUID capture=UUID.randomUUID();
        db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,?,?,?,?)",
            capture,"旧素材","旧素材",LocalDate.parse("2026-10-01"),"source_date");
        String base="/api/v1/range-analyses?from=2026-10-01&to=2026-10-02";
        String context=getJson("/api/v1/range-analyses/context?from=2026-10-01&to=2026-10-02").path("context_text").asText();
        String payload=json.writeValueAsString(Map.of("body","人工确认后的跨日分析","context_text",context,"source_label","ChatGPT 手动整理"));
        String key="range-create-"+UUID.randomUUID();
        var request=put(base).contentType(MediaType.APPLICATION_JSON).content(payload).header("Idempotency-Key",key).header("If-Match","\"0\"");
        var first=mvc.perform(request).andReturn().getResponse();
        assertEquals(200,first.getStatus(),first.getContentAsString());
        String id=json.readTree(first.getContentAsString()).at("/item/id").asText();
        assertEquals(id,json.readTree(mvc.perform(put(base).contentType(MediaType.APPLICATION_JSON).content(payload).header("Idempotency-Key",key).header("If-Match","\"0\"")).andReturn().getResponse().getContentAsString()).at("/item/id").asText());
        assertFalse(getJson(base).path("possibly_stale").asBoolean());
        db.update("UPDATE captures SET content=?,revision=revision+1 WHERE id=?","新素材",capture);
        assertTrue(getJson(base).path("possibly_stale").asBoolean());
        assertEquals(412,mvc.perform(put(base).contentType(MediaType.APPLICATION_JSON).content(payload)
            .header("Idempotency-Key","range-conflict-"+UUID.randomUUID()).header("If-Match","\"0\"")).andReturn().getResponse().getStatus());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM range_analyses",Integer.class));
    }

    @Test void reportsSourceAndContextOmissionsWithoutSilentTruncation() throws Exception {
        for(int i=0;i<25;i++) {
            UUID id=UUID.randomUUID();
            db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,?,?,?,?)",
                id,"证据"+i+"："+"长内容".repeat(260),"原始内容"+i,LocalDate.parse("2026-10-01"),"source_date");
        }
        JsonNode result=getJson("/api/v1/range-analyses/context?from=2026-10-01&to=2026-10-01");
        assertTrue(result.path("context_text").asText().length()<=15000);
        assertTrue(result.path("omissions").toString().contains("source_limit"));
        assertTrue(result.path("omissions").toString().contains("item_text_truncated"));
        assertTrue(result.at("/days/0/evidence").size()<=20);
        assertTrue(result.path("omissions").toString().contains("context_limit"));
    }

    @Test void currentMemoryChangesRangeHashAndChangedSourceExcludesIt() throws Exception {
        UUID source=UUID.randomUUID(), memory=UUID.randomUUID();
        db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis) VALUES(?,?,?,?,?)",
            source,"来源正文","来源正文",LocalDate.parse("2026-09-20"),"source_date");
        db.update("INSERT INTO memory_items(id,claim,kind,source_type,source_id,source_revision) VALUES(?,?,?,?,?,1)",
            memory,"长期事实 A","fact","capture",source);
        String url="/api/v1/range-analyses/context?from=2026-10-01&to=2026-10-01";
        JsonNode first=getJson(url);
        assertTrue(first.path("context_text").asText().contains("长期事实 A"));
        assertEquals(1,first.at("/memory_context/selected_count").asInt());
        JsonNode dayPreview=getJson("/api/v1/day-analyses/2026-10-01/memory-context");
        assertEquals(1,dayPreview.path("selected_count").asInt());
        assertEquals(first.at("/memory_context/context_hash").asText(),dayPreview.path("context_hash").asText());
        assertEquals("2026-10-01",dayPreview.path("date").asText());
        db.update("UPDATE memory_items SET claim='长期事实 B',revision=revision+1 WHERE id=?",memory);
        JsonNode edited=getJson(url);
        assertNotEquals(first.path("context_hash"),edited.path("context_hash"));
        assertTrue(edited.path("context_text").asText().contains("长期事实 B"));
        db.update("UPDATE captures SET content='来源修订',revision=revision+1 WHERE id=?",source);
        JsonNode outdated=getJson(url);
        assertEquals(0,outdated.at("/memory_context/selected_count").asInt());
        assertEquals(1,outdated.at("/memory_context/excluded_needs_review").asInt());
        assertFalse(outdated.path("context_text").asText().contains("长期事实 B"));
        assertNotEquals(edited.path("context_hash"),outdated.path("context_hash"));
        db.update("UPDATE memory_items SET status='retired',revision=revision+1 WHERE id=?",memory);
        assertNotEquals(outdated.path("context_hash"),getJson(url).path("context_hash"));
    }
}
