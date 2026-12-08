package cn.djlife;

import com.fasterxml.jackson.databind.*;
import cn.djlife.knowledge.KnowledgeAccess;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
@AutoConfigureMockMvc
class EditorReferenceIntegrationTest {
    @Autowired MockMvc mvc;@Autowired JdbcTemplate db;@Autowired ObjectMapper json;@Autowired KnowledgeAccess knowledge;
    @BeforeEach void reset() {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE editor_record_links,captures,journals,tasks,projects,collection_images,collections,finance_manual_records,finance_ledger_events,finance_batches,steam_local_snapshots,manictime_observations,manictime_days,changes,revisions,operations CASCADE");
        db.update("UPDATE change_clock SET value=0 WHERE id=1");
    }
    String key() { return UUID.randomUUID().toString(); }
    Map<String,Object> node(String ref,List<?> targets) { return Map.of("type","lifeReference","attrs",Map.of("refId",ref,"label","收支与游戏","targets",targets)); }
    Map<String,Object> doc(Object... nodes) { return Map.of("type","doc","content",List.of(Map.of("type","paragraph","content",List.of(nodes)))); }
    Map<String,Object> money(String amount) { return Map.of("mode","create","input",Map.of("event_date","2026-10-13","title","买游戏","kind","expense","amount",amount,"category","娱乐","note","")); }
    Map<String,Object> collection() { return Map.of("mode","create","input",Map.of("title","测试游戏","kind","game","notes","","occurred_on","2026-10-13")); }
    Map<String,Object> op(String ref) { return Map.of("ref_id",ref,"finance",money("20.00"),"collection",collection()); }
    Map<String,Object> capture(Object doc,Object operations) { return Map.of("content","花20元买了一个游戏。","content_doc",doc,"reference_operations",operations); }
    JsonNode call(MockHttpServletRequestBuilder req,Object body,String key,String revision,int status) throws Exception {
        req.contentType(MediaType.APPLICATION_JSON);if(body!=null)req.content(json.writeValueAsString(body));if(key!=null)req.header("Idempotency-Key",key);if(revision!=null)req.header("If-Match",revision);
        var response=mvc.perform(req).andReturn().getResponse();assertEquals(status,response.getStatus(),response.getContentAsString());return json.readTree(response.getContentAsString());
    }
    int count(String table) { return db.queryForObject("SELECT count(*) FROM "+table,Integer.class); }

    @Test void existingJournalPayloadHashesStayCompatibleWithPlainAndRichClients() throws Exception {
        record LegacyRich(String body,Object content_doc) {}
        Object document=doc(Map.of("type","text","text","原有正文"));
        for(int i=0;i<2;i++) {
            String operation=key(),date="2199-10-"+(20+i);
            Object legacy=i==0?Map.of("body","原有正文"):new LegacyRich("原有正文",document);
            call(put("/api/v1/journals/"+date),legacy,operation,"\"0\"",200);
            String expected=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(List.of("journal.save/"+date,legacy,"\"0\""))));
            assertEquals(expected,db.queryForObject("SELECT request_hash FROM operations WHERE id=?",String.class,operation));
        }
    }

    @Test void multiReferenceAndCopiedNodeCreateEachFactOnceWithSafeRetry() throws Exception {
        int existingActivities=count("manual_activities");
        String a=key(),b=key(),operationKey=key();
        var payload=capture(doc(node(a,List.of()),node(a,List.of()),node(b,List.of())),List.of(op(a),Map.of("ref_id",b,"collection",collection())));
        var saved=call(post("/api/v1/captures"),payload,operationKey,null,201);
        assertEquals(1,count("finance_manual_records"));assertEquals(2,count("collections"));assertEquals(3,count("editor_record_links"));assertEquals(existingActivities,count("manual_activities"));
        assertEquals(saved.at("/item/content_doc/content/0/content/0/attrs/targets"),saved.at("/item/content_doc/content/0/content/1/attrs/targets"));
        assertEquals(2,saved.path("reference_receipts").size());assertEquals(1,count("operations"));
        assertTrue(db.queryForObject("SELECT collection_id IS NOT NULL FROM finance_manual_records",Boolean.class));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM collections WHERE amount IS NOT NULL",Integer.class));
        assertEquals(saved,call(post("/api/v1/captures"),payload,operationKey,null,201));
        call(post("/api/v1/captures"),capture(doc(node(a,List.of())),List.of(op(a))),operationKey,null,409);
        assertEquals(1,count("finance_manual_records"));
    }
    @Test void invalidLateFactsAndUnusedOperationsRollBackAllWrites() throws Exception {
        String ref=key();
        call(post("/api/v1/captures"),capture(doc(node(ref,List.of())),List.of(Map.of("ref_id",ref,"collection",collection(),"finance",money("0.001")))),key(),null,400);
        assertEquals(0,count("collections"));assertEquals(0,count("captures"));assertEquals(0,count("changes"));assertEquals(0,count("operations"));
        call(post("/api/v1/captures"),capture(doc(Map.of("type","text","text","只有文字")),List.of(op(ref))),key(),null,400);
        call(post("/api/v1/captures"),capture(doc(node(ref,List.of())),List.of()),key(),null,400);
        assertEquals(0,count("finance_manual_records"));assertEquals(0,count("editor_record_links"));
    }
    @Test void captureVersionConflictCreatesNothingAndDeletingTagKeepsFacts() throws Exception {
        String ref=key();var saved=call(post("/api/v1/captures"),capture(doc(node(ref,List.of())),List.of(op(ref))),key(),null,201);String id=saved.at("/item/id").asText();
        String next=key();call(patch("/api/v1/captures/"+id),capture(doc(node(next,List.of())),List.of(op(next))),key(),"\"2\"",412);
        assertEquals(1,count("collections"));assertEquals(1,count("finance_manual_records"));
        call(patch("/api/v1/captures/"+id),Map.of("content","只保留句子"),key(),"\"1\"",200);
        assertEquals(0,count("editor_record_links"));assertEquals(1,count("collections"));assertEquals(1,count("finance_manual_records"));
    }
    @Test void journalChecksBaselineBeforeCreatingAndSavesCanonicalReferences() throws Exception {
        String ref=key();var body=Map.of("body","今天买游戏。","content_doc",doc(node(ref,List.of())),"reference_operations",List.of(op(ref)));
        call(put("/api/v1/journals/2199-10-13"),body,key(),"\"1\"",412);assertEquals(0,count("collections"));
        var saved=call(put("/api/v1/journals/2199-10-13"),body,key(),"\"0\"",200);
        assertEquals(2,saved.at("/item/content_doc/content/0/content/0/attrs/targets").size());assertEquals(2,count("editor_record_links"));
        call(put("/api/v1/journals/2199-10-13"),body,key(),"\"0\"",412);assertEquals(1,count("collections"));
    }
    @Test void historicalUnavailableReferenceSurvivesButNewReferenceIsRejected() throws Exception {
        String ref=key();var saved=call(post("/api/v1/captures"),capture(doc(node(ref,List.of())),List.of(op(ref))),key(),null,201);String id=saved.at("/item/id").asText();
        db.update("UPDATE finance_manual_records SET deleted_at=now(),revision=revision+1");db.update("UPDATE collections SET deleted_at=now(),revision=revision+1");
        var changed=call(patch("/api/v1/captures/"+id),Map.of("content","原叙述仍在","content_doc",saved.at("/item/content_doc")),key(),"\"1\"",200);
        assertFalse(changed.at("/reference_receipts/0/targets/0/available").asBoolean());
        JsonNode targets=saved.at("/item/content_doc/content/0/content/0/attrs/targets");
        call(post("/api/v1/captures"),Map.of("content","新记录","content_doc",doc(node(key(),json.convertValue(targets,List.class)))),key(),null,409);
        var resolved=call(post("/api/v1/editor-references/resolve"),Map.of("references",List.of(Map.of("ref_id",ref,"targets",targets))),null,null,200);
        assertFalse(resolved.at("/items/0/targets/1/available").asBoolean());
    }
    @Test void existingImportedAndManualMoneyRemainReferencesWithoutNewAccounting() throws Exception {
        UUID batch=UUID.randomUUID(),group=UUID.randomUUID(),ledger=UUID.randomUUID();
        db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,?,?,1,1,1)",batch,key(),"a".repeat(64));
        db.update("INSERT INTO finance_groups(id,batch_id,platform,transaction_id,direction,observation_count,variant_count,last_time,search_text,payload) VALUES(?,?,'wechat',?,'支出',1,1,'2026-10-13','游戏','{}')",group,batch,key());
        db.update("INSERT INTO finance_ledger_events(id,batch_id,group_id,kind,event_date,amount,title,category,origin) VALUES(?,?,?,'expense','2026-10-13',20,'导入游戏账单','娱乐','rules_wechat_merchant_v1')",ledger,batch,group);
        String ref=key();var op=Map.of("ref_id",ref,"finance",Map.of("mode","existing","target_type","finance_ledger_event","target_id",ledger.toString()),"collection",collection());
        call(post("/api/v1/captures"),capture(doc(node(ref,List.of())),List.of(op)),key(),null,201);
        assertEquals(0,count("finance_manual_records"));assertEquals(1,count("finance_ledger_events"));assertEquals(1,count("collections"));
        var options=call(get("/api/v1/editor-reference-options").param("type","finance_ledger_event").param("q","游戏"),null,null,null,200);assertEquals(ledger.toString(),options.at("/items/0/id").asText());assertEquals("已整理账单",options.at("/items/0/source_label").asText());assertTrue(options.at("/items/0").has("summary"));
        call(post("/api/v1/editor-references/resolve"),Map.of("references",List.of(Map.of("ref_id",ref,"targets",List.of(Map.of("type","finance_group","id",group.toString()))))),null,null,400);
        UUID manual=UUID.randomUUID();db.update("INSERT INTO finance_manual_records(id,event_date,title,kind,amount,category,note) VALUES(?,'2026-10-13','已有手填','expense',5,'娱乐','')",manual);
        String second=key();call(post("/api/v1/captures"),capture(doc(node(second,List.of())),List.of(Map.of("ref_id",second,"finance",Map.of("mode","existing","target_type","finance_manual_record","target_id",manual.toString())))),key(),null,201);
        assertEquals(1,count("finance_manual_records"));assertEquals(1,count("finance_ledger_events"));
    }
    @Test void projectAndTaskReferencesResolveIndexAndRejectArchivedWork() throws Exception {
        UUID project=UUID.randomUUID(),task=UUID.randomUUID();
        db.update("INSERT INTO projects(id,title,description,status) VALUES(?,?,?,'active')",project,"编辑器项目","项目摘要");
        db.update("INSERT INTO tasks(id,title,notes,project_id,status,planned_date) VALUES(?,?,?,?,'doing','2026-10-28')",task,"整理素材","任务摘要",project);
        String ref=key();var targets=List.of(Map.of("type","project","id",project.toString()),Map.of("type","task","id",task.toString()));
        var saved=call(post("/api/v1/captures"),capture(doc(node(ref,targets)),List.of()),key(),null,201);
        assertEquals(2,count("editor_record_links"));
        assertEquals(Set.of("project","task"),db.queryForList("SELECT target_type FROM editor_record_links").stream().map(row->row.get("target_type").toString()).collect(java.util.stream.Collectors.toSet()));
        var resolved=call(post("/api/v1/editor-references/resolve"),Map.of("references",List.of(Map.of("ref_id",ref,"targets",targets))),null,null,200);
        assertTrue(resolved.at("/items/0/targets/0/available").asBoolean());assertTrue(resolved.at("/items/0/targets/1/available").asBoolean());
        assertEquals("编辑器项目",resolved.at("/items/0/targets/1/item/project_title").asText());
        var taskOptions=call(get("/api/v1/editor-reference-options").param("type","task").param("q","素材").param("offset","0"),null,null,null,200);
        assertEquals(task.toString(),taskOptions.at("/items/0/id").asText());assertEquals("编辑器项目",taskOptions.at("/items/0/project_title").asText());assertEquals("planned",taskOptions.at("/items/0/date_basis").asText());assertFalse(taskOptions.path("has_more").asBoolean());
        db.update("UPDATE projects SET status='archived',revision=revision+1 WHERE id=?",project);
        assertFalse(call(post("/api/v1/editor-references/resolve"),Map.of("references",List.of(Map.of("ref_id",ref,"targets",targets))),null,null,200).at("/items/0/targets/1/available").asBoolean());
        call(post("/api/v1/captures"),capture(doc(node(key(),targets)),List.of()),key(),null,409);
        assertEquals(0,call(get("/api/v1/editor-reference-options").param("type","task"),null,null,null,200).path("items").size());
        assertNotNull(saved.at("/item/id").textValue());
    }
    @Test void enrichedOptionsArePagedAndDraftCanCombineWorkWithCreatedFacts() throws Exception {
        UUID project=UUID.randomUUID(),task=UUID.randomUUID();db.update("INSERT INTO projects(id,title,description,status) VALUES(?,?,?,'active')",project,"联合作品","说明");
        db.update("INSERT INTO tasks(id,title,notes,project_id,status) VALUES(?,?,?,?,'doing')",task,"联合任务","说明",project);
        Long snapshot=db.queryForObject("INSERT INTO steam_local_snapshots(account_name,profile_key,content_digest,observed_at,game_count,installed_count,playtime_known_count) VALUES('zijiang666',?,?,now(),1,1,1) RETURNING id",Long.class,"c".repeat(64),"d".repeat(64));
        db.update("INSERT INTO steam_local_games(snapshot_id,appid,name,installed,playtime_forever_minutes) VALUES(?,777,'联合游戏',true,10)",snapshot);
        db.update("INSERT INTO manictime_days(activity_date,source_id,source_version,digest,total_seconds) VALUES('2026-10-28','fixture','v1',?,60)","a".repeat(64));
        db.update("INSERT INTO manictime_observations(activity_date,report_id,hour_local,common_id,application,seconds) VALUES('2026-10-28',1,'2026-10-28 09:00',9,'联合软件',60)");
        for(int i=0;i<26;i++)db.update("INSERT INTO collections(id,title,kind,notes,occurred_on) VALUES(?,?, 'game', ?, '2026-10-28')",UUID.randomUUID(),"素材"+i,"摘要"+i);
        UUID pictured=db.queryForObject("SELECT id FROM collections ORDER BY title LIMIT 1",UUID.class),image=UUID.randomUUID();
        db.update("INSERT INTO collection_images(id,collection_id,filename,content_type,content,bytes,sha256) VALUES(?,?,?,'image/png',?,1,?)",image,pictured,"cover.png",new byte[]{1},"a".repeat(64));
        var page=call(get("/api/v1/editor-reference-options").param("type","collection").param("q","素材").param("date","2026-10-28").param("kind","game").param("offset","0"),null,null,null,200);
        assertEquals(25,page.path("items").size());assertTrue(page.path("has_more").asBoolean());assertEquals(0,page.path("offset").asInt());
        assertTrue(page.toString().contains("notes_summary"));assertTrue(page.toString().contains("/images/"+image+"/content"));
        var next=call(get("/api/v1/editor-reference-options").param("type","collection").param("q","素材").param("offset","25"),null,null,null,200);assertEquals(1,next.path("items").size());assertFalse(next.path("has_more").asBoolean());
        call(get("/api/v1/editor-reference-options").param("type","task").param("kind","game"),null,null,null,400);
        String ref=key();var direct=List.of(Map.of("type","project","id",project.toString()),Map.of("type","task","id",task.toString()),Map.of("type","steam","id",snapshot+":777"),Map.of("type","manictime_app","id","2026-10-28:9"));
        var saved=call(post("/api/v1/captures"),capture(doc(node(ref,direct)),List.of(Map.of("ref_id",ref,"finance",money("20.00"),"collection",collection()))),key(),null,201);
        assertEquals(6,count("editor_record_links"));assertEquals(1,count("finance_manual_records"));assertEquals(6,saved.at("/item/content_doc/content/0/content/0/attrs/targets").size());
    }
    @Test @Transactional void nullableLegacyManualFinanceStillAppearsInEmptyAndTitleSearch() throws Exception {
        db.execute("ALTER TABLE finance_manual_records ALTER COLUMN category DROP NOT NULL");
        db.execute("ALTER TABLE finance_manual_records ALTER COLUMN note DROP NOT NULL");
        UUID id=UUID.randomUUID();db.update("INSERT INTO finance_manual_records(id,event_date,title,kind,amount,category,note) VALUES(?,'2026-10-28','历史空字段账目','expense',8,NULL,NULL)",id);
        for(String query:List.of("","历史空字段")) {
            var options=call(get("/api/v1/editor-reference-options").param("type","finance_manual_record").param("q",query),null,null,null,200);
            assertEquals(id.toString(),options.at("/items/0/id").asText(),options.toPrettyString());assertEquals("event",options.at("/items/0/date_basis").asText());
        }
    }
    @Test void steamOptionsUseLatestPerAccountWhileHistoricalReferenceStillResolves() throws Exception {
        Long old=db.queryForObject("INSERT INTO steam_local_snapshots(account_name,profile_key,content_digest,observed_at,game_count,installed_count,playtime_known_count) VALUES('zijiang666',?,?, '2026-10-26 16:30:00+00',1,1,0) RETURNING id",Long.class,"1".repeat(64),"2".repeat(64));
        db.update("INSERT INTO steam_local_games(snapshot_id,appid,name,installed,playtime_forever_minutes,last_played_at) VALUES(?,101,'旧快照游戏',true,NULL,NULL)",old);
        Long current=db.queryForObject("INSERT INTO steam_local_snapshots(account_name,profile_key,content_digest,observed_at,game_count,installed_count,playtime_known_count) VALUES('zijiang666',?,?, '2026-10-27 16:30:00+00',1,1,1) RETURNING id",Long.class,"3".repeat(64),"4".repeat(64));
        db.update("INSERT INTO steam_local_games(snapshot_id,appid,name,installed,playtime_forever_minutes,last_played_at) VALUES(?,102,'当前紫姜游戏',true,120,'2026-10-27 10:00:00+00')",current);
        Long orange=db.queryForObject("INSERT INTO steam_local_snapshots(account_name,profile_key,content_digest,observed_at,game_count,installed_count,playtime_known_count) VALUES('bigorange',?,?, '2026-10-27 17:00:00+00',1,0,0) RETURNING id",Long.class,"5".repeat(64),"6".repeat(64));
        db.update("INSERT INTO steam_local_games(snapshot_id,appid,name,installed,playtime_forever_minutes) VALUES(?,103,'橙子游戏',false,NULL)",orange);
        var all=call(get("/api/v1/editor-reference-options").param("type","steam").param("date","2026-10-28"),null,null,null,200);
        assertEquals(2,all.path("items").size());assertFalse(all.toString().contains("旧快照游戏"));assertTrue(all.toString().contains("当前紫姜游戏"));assertTrue(all.toString().contains("橙子游戏"));assertTrue(all.at("/items/1/cumulative_minutes").isNull()||all.at("/items/0/cumulative_minutes").isNull());
        var one=call(get("/api/v1/editor-reference-options").param("type","steam").param("account","zijiang666").param("q","当前"),null,null,null,200);
        assertEquals(1,one.path("items").size());assertEquals("zijiang666",one.at("/items/0/account").asText());assertEquals("snapshot_observed",one.at("/items/0/date_basis").asText());
        call(get("/api/v1/editor-reference-options").param("type","steam").param("account","other"),null,null,null,400);
        String ref=key(),steamId=old+":101";var target=List.of(Map.of("type","steam","id",steamId));
        var saved=call(post("/api/v1/captures"),capture(doc(node(ref,target)),List.of()),key(),null,201);String captureId=saved.at("/item/id").asText();
        assertEquals(steamId,db.queryForObject("SELECT target_id FROM editor_record_links WHERE record_id=? AND target_type='steam'",String.class,UUID.fromString(captureId)));
        var resolved=call(post("/api/v1/editor-references/resolve"),Map.of("references",List.of(Map.of("ref_id",ref,"targets",target))),null,null,200);
        assertTrue(resolved.at("/items/0/targets/0/available").asBoolean());assertEquals("旧快照游戏",resolved.at("/items/0/targets/0/item/name").asText());assertTrue(resolved.at("/items/0/targets/0/item/cumulative_minutes").isNull());
        @SuppressWarnings("unchecked") Map<String,Object> read=(Map<String,Object>)knowledge.read(new KnowledgeAccess.Read("capture",captureId,null,0,50000)).get("item");
        assertTrue(read.get("related_references").toString().contains(steamId));
    }
    @Test void financeOptionsFilterRealFieldsAndReturnStablePageLocation() throws Exception {
        for(int i=0;i<27;i++)db.update("INSERT INTO finance_manual_records(id,event_date,title,kind,amount,category,note) VALUES(?,?,'便利店','expense',?,'餐饮',?)",UUID.randomUUID(),LocalDate.of(2026,10,1).plusDays(i%4),10+i,"早餐 "+i);
        var first=call(get("/api/v1/editor-reference-options").param("type","finance_manual_record").param("q","便利店").param("from","2026-10-01").param("to","2026-10-04").param("min_amount","10").param("max_amount","40").param("category","餐饮").param("source","manual").param("offset","0"),null,null,null,200);
        assertEquals(27,first.path("total").asInt());assertEquals(25,first.path("limit").asInt());assertEquals(1,first.path("page").asInt());assertEquals(2,first.path("page_count").asInt());assertTrue(first.path("has_more").asBoolean());assertEquals("便利店",first.at("/items/0/merchant").asText());assertEquals("manual",first.at("/items/0/source").asText());assertTrue(first.at("/items/0/platform").isNull());
        var second=call(get("/api/v1/editor-reference-options").param("type","finance_manual_record").param("q","便利店").param("offset","25"),null,null,null,200);assertEquals(27,second.path("total").asInt());assertEquals(2,second.path("page").asInt());assertEquals(2,second.path("items").size());assertFalse(second.path("has_more").asBoolean());
        call(get("/api/v1/editor-reference-options").param("type","finance_manual_record").param("source","ledger"),null,null,null,400);
    }
    @Test void financeBrowsePaginatesBothSourcesInOneGlobalOrder() throws Exception {
        for(int i=0;i<26;i++)db.update("INSERT INTO finance_manual_records(id,event_date,title,kind,amount,category,note) VALUES(?,'2026-10-27','共同商家','expense',12,'餐饮','手动')",UUID.randomUUID());
        UUID batch=UUID.randomUUID(),group=UUID.randomUUID(),ledger=UUID.randomUUID();
        db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,?,?,1,1,1)",batch,key(),"b".repeat(64));
        db.update("INSERT INTO finance_groups(id,batch_id,platform,transaction_id,direction,observation_count,variant_count,last_time,search_text,payload) VALUES(?,?,'wechat',?,'支出',1,1,'2026-10-28','共同商家','{}')",group,batch,key());
        db.update("INSERT INTO finance_ledger_events(id,batch_id,group_id,kind,event_date,amount,title,category,origin) VALUES(?,?,?,'expense','2026-10-28',18,'共同商家','餐饮','rules_wechat_merchant_v1')",ledger,batch,group);
        var first=call(get("/api/v1/editor-reference-options").param("type","finance").param("q","共同商家"),null,null,null,200);
        assertEquals(27,first.path("total").asInt());assertEquals(25,first.path("items").size());assertEquals(2,first.path("page_count").asInt());assertTrue(first.path("has_more").asBoolean());
        assertEquals(ledger.toString(),first.at("/items/0/id").asText());assertEquals("finance_ledger_event",first.at("/items/0/target_type").asText());assertEquals("wechat",first.at("/items/0/platform").asText());assertEquals(batch.toString(),first.at("/items/0/batch_id").asText());
        var second=call(get("/api/v1/editor-reference-options").param("type","finance").param("q","共同商家").param("offset","25"),null,null,null,200);
        assertEquals(2,second.path("items").size());assertFalse(second.path("has_more").asBoolean());assertEquals("finance_manual_record",second.at("/items/0/target_type").asText());
        assertEquals(1,call(get("/api/v1/editor-reference-options").param("type","finance").param("source","ledger"),null,null,null,200).path("total").asInt());
        assertEquals(26,call(get("/api/v1/editor-reference-options").param("type","finance").param("source","manual"),null,null,null,200).path("total").asInt());
        call(post("/api/v1/editor-references/resolve"),Map.of("references",List.of(Map.of("ref_id",key(),"targets",List.of(Map.of("type","finance","id",ledger.toString()))))),null,null,400);
    }
    @Test void manicTimeApplicationIsExactReadOnlyReferenceAndKnowledgeTarget() throws Exception {
        db.update("INSERT INTO manictime_days(activity_date,source_id,source_version,digest,total_seconds) VALUES('2026-10-28','fixture','v1',?,5400)","a".repeat(64));
        db.update("INSERT INTO manictime_observations(activity_date,report_id,hour_local,common_id,application,seconds) VALUES('2026-10-28',1,'2026-10-28 09:00',7,'写作软件',1800),('2026-10-28',2,'2026-10-28 10:00',7,'写作软件',1200),('2026-10-28',3,'2026-10-28 11:00',8,'浏览器',2400)");
        var options=call(get("/api/v1/editor-reference-options").param("type","manictime_app").param("date","2026-10-28").param("q","写作"),null,null,null,200);assertEquals(1,options.path("total").asInt());assertEquals("2026-10-28:7",options.at("/items/0/id").asText());assertEquals(3000,options.at("/items/0/seconds").asInt());assertEquals(5400,options.at("/items/0/total_day_seconds").asInt());assertTrue(options.at("/items/0/note").asText().contains("不是注意力"));
        assertTrue(knowledge.query(new KnowledgeAccess.Query("写作软件",List.of("manictime_app"),null,null,null,null,null,10,2000)).toString().contains("2026-10-28:7"));
        String ref=key();var target=List.of(Map.of("type","manictime_app","id","2026-10-28:7"));var saved=call(post("/api/v1/captures"),capture(doc(node(ref,target)),List.of()),key(),null,201);String captureId=saved.at("/item/id").asText();assertEquals("2026-10-28:7",db.queryForObject("SELECT target_id FROM editor_record_links WHERE record_id=?",String.class,UUID.fromString(captureId)));
        var resolved=call(post("/api/v1/editor-references/resolve"),Map.of("references",List.of(Map.of("ref_id",ref,"targets",target))),null,null,200);assertEquals(3000,resolved.at("/items/0/targets/0/item/seconds").asInt());assertTrue(resolved.at("/items/0/targets/0/available").asBoolean());
        @SuppressWarnings("unchecked") Map<String,Object> app=(Map<String,Object>)knowledge.read(new KnowledgeAccess.Read("manictime_app","2026-10-28:7",null,0,5000)).get("item");assertTrue(app.get("text").toString().contains("写作软件"));assertTrue(app.get("text").toString().contains("3000 秒"));assertTrue(app.get("text").toString().contains("不是注意力"));assertTrue(app.get("fields").toString().contains("fixture"));
        String oldVersion=app.get("version").toString();assertTrue(knowledge.context(new KnowledgeAccess.Context(List.of(new KnowledgeAccess.Reference("manictime_app","2026-10-28:7",oldVersion)),1000)).toString().contains("2026-10-28:7"));
        db.update("UPDATE manictime_days SET source_version='v2' WHERE activity_date='2026-10-28'");
        @SuppressWarnings("unchecked") Map<String,Object> updated=(Map<String,Object>)knowledge.read(new KnowledgeAccess.Read("manictime_app","2026-10-28:7",null,0,5000)).get("item");assertNotEquals(oldVersion,updated.get("version"));
        assertTrue(knowledge.read(new KnowledgeAccess.Read("capture",captureId,null,0,5000)).get("item").toString().contains("2026-10-28:7"));assertEquals(0,count("manual_activities"));
    }
}
