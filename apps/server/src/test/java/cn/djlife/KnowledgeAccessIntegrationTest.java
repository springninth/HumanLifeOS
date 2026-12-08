package cn.djlife;

import cn.djlife.knowledge.KnowledgeAccess;
import cn.djlife.analysis.RangeEvidenceService;
import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.LocalDate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
class KnowledgeAccessIntegrationTest {
    @Autowired KnowledgeAccess knowledge;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired CommandBus commands;
    @Autowired RangeEvidenceService range;
    @BeforeEach void reset() {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE captures,journals,source_documents,projects,collections,finance_batches,memory_items,manictime_days,steam_local_snapshots,manual_activities,intake_assets,editor_assets,changes,revisions,operations CASCADE");
    }
    UUID capture(String text,String day) {
        UUID id=UUID.randomUUID();db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis,source_label) VALUES(?,?,?,?,?,?)",id,text,text,day==null?null:LocalDate.parse(day),day==null?null:"source_date","不能成为标题");return id;
    }
    KnowledgeAccess.Query query(List<String> types,String q,String from,String to,String cursor,Integer budget,int limit) {
        return new KnowledgeAccess.Query(q,types,from==null?null:LocalDate.parse(from),to==null?null:LocalDate.parse(to),true,false,cursor,limit,budget);
    }
    @SuppressWarnings("unchecked") List<Map<String,Object>> items(Map<String,Object> result) {return (List<Map<String,Object>>)result.get("items");}
    @SuppressWarnings("unchecked") Map<String,Object> read(String type,String id,String version,int start,int max) {return (Map<String,Object>)knowledge.read(new KnowledgeAccess.Read(type,id,version,start,max)).get("item");}

    @Test void allHistoryChineseAndUnknownDatesPageWithoutDuplicates() {
        capture("# 跨年资料\n中文学习 A","2018-01-01");capture("# 跨年资料\n中文学习 B","2026-10-01");UUID undated=capture("# 跨年资料\n中文学习 C",null);
        String cursor=null;Set<String> ids=new HashSet<>();List<Map<String,Object>> collected=new ArrayList<>();
        do {var result=knowledge.query(query(List.of("capture"),"中文","2010-01-01","2030-12-31",cursor,12000,1));assertEquals(3L,result.get("total"));for(var item:items(result)){assertTrue(ids.add(item.get("id").toString()));collected.add(item);}cursor=(String)result.get("next_cursor");}while(cursor!=null);
        assertEquals(3,ids.size());assertEquals(undated.toString(),collected.get(2).get("id"));assertNull(collected.get(2).get("date"));assertEquals("跨年资料",collected.get(2).get("title"));assertFalse(collected.get(2).get("excerpt").toString().contains("跨年资料"));
        assertEquals(2L,knowledge.query(new KnowledgeAccess.Query("",List.of("capture"),null,null,false,false,null,20,12000)).get("total"),"explicit false excludes unknown dates even without date filters");
        assertEquals(3L,knowledge.query(new KnowledgeAccess.Query("",List.of("capture"),null,null,null,false,null,20,12000)).get("total"),"default empty browsing includes undated history");
        UUID richCapture=capture("投影正文",null);String richDoc="{\"type\":\"doc\",\"content\":[{\"type\":\"heading\",\"attrs\":{\"level\":1},\"content\":[{\"type\":\"text\",\"text\":\"富文专属标题\"}]},{\"type\":\"paragraph\",\"content\":[{\"type\":\"text\",\"text\":\"富文独立段落\"}]}]}";
        db.update("UPDATE captures SET content_doc=?::jsonb WHERE id=?",richDoc,richCapture);
        assertEquals(1L,knowledge.query(query(List.of("capture"),"富文专属标题",null,null,null,12000,20)).get("total"));assertEquals(1L,knowledge.query(query(List.of("capture"),"富文独立段落",null,null,null,12000,20)).get("total"));
        UUID journal=UUID.randomUUID();db.update("INSERT INTO journals(id,journal_date,body,content_doc) VALUES(?,'2018-01-01','日记投影',?::jsonb)",journal,richDoc);
        assertEquals(1L,knowledge.query(query(List.of("journal"),"富文专属标题",null,null,null,12000,20)).get("total"));
        capture("literal\\a 与 DJlife\\_OS",null);
        assertEquals(1L,knowledge.query(query(List.of("capture"),"DJlife_OS",null,null,null,12000,20)).get("total"));assertEquals(0L,knowledge.query(query(List.of("capture"),"literala",null,null,null,12000,20)).get("total"),"backslash before a letter is not a Markdown punctuation escape");
    }
    @Test void directUpdatesDeletesInvalidateCursorIncludingObservationVersion() {
        UUID a=capture("中文一","2025-01-01");UUID b=capture("中文二","2026-01-01");var first=knowledge.query(query(List.of("capture"),"",null,null,null,12000,1));String cursor=first.get("next_cursor").toString();db.update("UPDATE captures SET content='更新但不改revision' WHERE id=?",a);
        assertThrows(ApiException.class,()->knowledge.query(query(List.of("capture"),"",null,null,cursor,12000,1)));
        first=knowledge.query(query(List.of("capture"),"",null,null,null,12000,1));String second=first.get("next_cursor").toString();db.update("DELETE FROM captures WHERE id=?",b);assertThrows(ApiException.class,()->knowledge.query(query(List.of("capture"),"",null,null,second,12000,1)));
        db.update("INSERT INTO manictime_days(activity_date,source_id,source_version,digest,total_seconds) VALUES('2026-01-01','synthetic','v1',?,10)","a".repeat(64));
        db.update("INSERT INTO manictime_observations VALUES('2026-01-01',1,'2026-01-01 10:00',1,'Google Chrome',10)");var observation=read("manictime","2026-01-01",null,0,50000);assertEquals("current",observation.get("source_review_state"),"external connector source_id is not a record UUID");assertTrue(observation.get("text").toString().contains("Google Chrome"));assertEquals(1L,knowledge.query(query(List.of("manictime"),"Google Chrome",null,null,null,12000,20)).get("total"),"actual application names are searchable");String version=observation.get("version").toString();var observationContext=knowledge.context(new KnowledgeAccess.Context(List.of(new KnowledgeAccess.Reference("manictime","2026-01-01",version)),12000));assertEquals(observation.get("observations"),items(observationContext).get(0).get("observations"));assertTrue(((List<?>)observationContext.get("omissions")).isEmpty(),"hourly summary is coverage, not total omission");assertFalse(((List<?>)observationContext.get("coverage_notes")).isEmpty());db.update("UPDATE manictime_observations SET seconds=11");assertNotEquals(version,read("manictime","2026-01-01",null,0,50000).get("version"));assertThrows(ApiException.class,()->read("manictime","2026-01-01",version,0,50000));
    }
    @Test void originalLongTextAndRetainedHistoryNeverBecomeCurrentFallback() {
        String original="# DJlife\\_OS\n[链接](https://example.invalid)\n"+"长正文🙂".repeat(12000);UUID id=capture(original,"2020-02-01");commands.record("capture",commands.one("SELECT * FROM captures WHERE id=?",id),"created","knowledge-1");
        db.update("UPDATE captures SET content='修改正文',revision=2 WHERE id=?",id);commands.record("capture",commands.one("SELECT * FROM captures WHERE id=?",id),"updated","knowledge-2");
        StringBuilder rebuilt=new StringBuilder();Integer start=0;while(start!=null){var item=read("capture",id.toString(),"1",start,12345);assertEquals(item.get("text"),item.get("projection"));assertTrue(item.get("text").toString().length()<=12345);assertEquals("historical",item.get("version_state"));rebuilt.append(item.get("text"));start=(Integer)item.get("next_start");}assertEquals(original,rebuilt.toString());assertEquals("修改正文",read("capture",id.toString(),null,0,50000).get("text"));assertThrows(ApiException.class,()->read("capture",id.toString(),"99",0,50000));
    }
    @Test void budgetsAccountForMetadataAndUnavailableObjectsAreExplicit() {
        UUID id=capture("# 有标题\n"+"资料".repeat(1000),null);var result=knowledge.query(query(List.of("capture"),"",null,null,null,256,20));assertEquals(true,items(result).get(0).get("truncated"));String version=read("capture",id.toString(),null,0,1).get("version").toString();var context=knowledge.context(new KnowledgeAccess.Context(List.of(new KnowledgeAccess.Reference("capture",id.toString(),version)),700));assertTrue(((Number)context.get("used_chars")).intValue()<=700);assertFalse(((List<?>)context.get("omissions")).isEmpty());
        UUID event=UUID.randomUUID(),memory=UUID.randomUUID();
        db.update("INSERT INTO daily_events(id,event_date,category,title,status,source_capture_id,source_capture_revision) VALUES(?,'2026-10-01','学习','原记录学习','occurred',?,1)",event,id);
        db.update("INSERT INTO memory_items(id,claim,kind,source_type,source_id,source_revision) VALUES(?,'学习声明','fact','daily_event',?,1)",memory,event);
        assertEquals("current",read("memory",memory.toString(),null,0,100).get("source_review_state"));
        db.update("UPDATE captures SET revision=2 WHERE id=?",id);
        assertEquals("needs_review",read("memory",memory.toString(),null,0,100).get("source_review_state"),"unchanged event revision cannot hide changed original source");
        db.update("UPDATE captures SET deleted_at=now() WHERE id=?",id);assertEquals(false,read("capture",id.toString(),null,0,50000).get("available"));assertEquals("unavailable",read("memory",memory.toString(),null,0,100).get("source_review_state"));assertTrue(items(knowledge.query(query(List.of("capture"),"",null,null,null,12000,20))).isEmpty());assertTrue(items(knowledge.context(new KnowledgeAccess.Context(List.of(new KnowledgeAccess.Reference("capture",id.toString(),version)),12000))).isEmpty());
    }
    @Test void indexedSourceAndInternalRangeShareExactOriginalAndVersion() {
        UUID id=UUID.randomUUID();String body="# 来源中文\n原文计划去旅行\n已发生学习";
        db.update("INSERT INTO source_documents(id,vault_key,relative_path,title,body,content_hash,document_date,source_modified_at) VALUES(?,'test','日记/2024-03-01.md','来源中文',?,?,'2024-03-01',now())",id,body,"f".repeat(64));
        var item=read("source",id.toString(),"1",0,50000);assertEquals(body,item.get("text"));var result=range.build(LocalDate.parse("2024-03-01"),LocalDate.parse("2024-03-01"),null);String encoded;try{encoded=json.writeValueAsString(result);}catch(Exception ex){throw new RuntimeException(ex);}assertTrue(encoded.contains(id.toString()));assertTrue(encoded.contains("原文计划去旅行"));assertTrue(encoded.contains("source:"+id+"@1"));
    }
    @Test void steamSnapshotDateIdentityAndLedgerRemainTypedFacts() {
        Long snapshot=db.queryForObject("INSERT INTO steam_local_snapshots(account_name,profile_key,content_digest,observed_at,game_count,installed_count,playtime_known_count) VALUES('zijiang666',?,?,'2026-01-01 18:00:00+00',1,1,1) RETURNING id",Long.class,"a".repeat(64),"b".repeat(64));db.update("INSERT INTO steam_local_games VALUES(?,123,'测试游戏',true,100,'2025-01-01')",snapshot);
        var item=read("steam",snapshot+":123",null,0,50000);assertEquals("2026-01-02",item.get("date"));assertEquals("steam_snapshot",item.get("evidence_class"));assertTrue(item.get("text").toString().contains("not daily session"));var capabilities=knowledge.capabilities();assertEquals(14,((List<?>)capabilities.get("types")).size());assertTrue(((List<?>)capabilities.get("unsupported")).contains("raw_finance_consumption"));
        UUID batch=UUID.randomUUID(),group=UUID.randomUUID(),event=UUID.randomUUID();db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,'synthetic',?,1,1,1)",batch,"c".repeat(64));
        db.update("INSERT INTO finance_groups VALUES(?,?,'wechat','synthetic','expense',1,1,'2026-01-01','原始线索','{}')",group,batch);
        assertTrue(items(knowledge.query(query(List.of("finance_ledger_event"),"",null,null,null,12000,20))).isEmpty(),"raw groups are not consumption facts");
        db.update("INSERT INTO finance_ledger_events(id,batch_id,group_id,kind,event_date,amount,title,category,origin) VALUES(?,?,?,'expense','2026-01-01',20,'已整理消费','游戏','rules_wechat_merchant_v1')",event,batch,group);
        var ledger=read("finance_ledger_event",event.toString(),null,0,50000);assertEquals("ledger_fact",ledger.get("evidence_class"));assertEquals(batch.toString(),((Map<?,?>)ledger.get("fields")).get("batch_id"));assertEquals(group.toString(),((Map<?,?>)ledger.get("fields")).get("group_id"));
        UUID manual=UUID.randomUUID();db.update("INSERT INTO finance_manual_records(id,event_date,title,kind,amount,category) VALUES(?,'2026-01-01','手填同额','expense',20,'游戏')",manual);
        var combined=knowledge.query(query(List.of("finance_manual_record","finance_ledger_event"),"",null,null,null,12000,20));assertEquals(2,items(combined).size());
        var context=knowledge.context(new KnowledgeAccess.Context(List.of(new KnowledgeAccess.Reference("finance_ledger_event",event.toString(),"1"),new KnowledgeAccess.Reference("finance_manual_record",manual.toString(),"1")),12000));assertEquals(2,items(context).size());assertEquals(ledger.get("fields"),items(context).get(0).get("fields"));assertTrue(context.get("context_text").toString().contains(group.toString()));assertTrue(context.get("context_text").toString().contains("20.00"));assertTrue(context.get("context_text").toString().contains("expense"));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->db.update("INSERT INTO steam_local_snapshots(account_name,profile_key,content_digest,observed_at,game_count,installed_count,playtime_known_count) VALUES('other',?, ?,now(),0,0,0)","x".repeat(64),"y".repeat(64)),"schema also excludes other accounts");
        ApiException missing=assertThrows(ApiException.class,()->read("steam","99999999:123",null,0,1));assertEquals(404,missing.status);
    }
    @Test void sourceFilesAndEditorAssetsAreMetadataReferencesNotCopiedFacts() {
        UUID id=capture("原文链接","2026-10-01"),file=UUID.randomUUID(),asset=UUID.randomUUID();String hash="b".repeat(64);
        db.update("INSERT INTO intake_assets(sha256,bytes) VALUES(?,3)",hash);db.update("INSERT INTO intake_source_locations(id,asset_sha256,batch,relative_path,source_created_at,file_modified_at) VALUES(?,?,'synthetic','原文件.md','2020-01-01 18:00:00+00',now())",file,hash);db.update("INSERT INTO intake_capture_references(id,capture_id,source_id,locator) VALUES(?,?,?,'line:1')",UUID.randomUUID(),id,file);
        db.update("INSERT INTO editor_assets(id,name,mime_type,size,kind,sha256,content) VALUES(?,'附件.txt','text/plain',3,'file',?,?)",asset,"c".repeat(64),new byte[]{1,2,3});db.update("INSERT INTO editor_asset_links VALUES('capture',?,?)",id,asset);
        var item=read("capture",id.toString(),null,0,100);assertTrue(item.get("related_references").toString().contains(file.toString()));assertTrue(item.get("related_references").toString().contains("/download"));assertTrue(item.get("assets").toString().contains("/content"));assertFalse(item.get("assets").toString().contains("content="));
        var context=knowledge.context(new KnowledgeAccess.Context(List.of(new KnowledgeAccess.Reference("capture",id.toString(),"1")),12000));assertTrue(context.get("context_text").toString().contains(file.toString()));assertTrue(context.get("context_text").toString().contains(asset.toString()));assertEquals(1L,db.queryForObject("SELECT count(*) FROM captures",Long.class));
        var fileQuery=knowledge.query(query(List.of("source_file"),"原文件","2020-01-01","2020-01-03",null,12000,20));assertEquals(1,items(fileQuery).size());var fileRead=read("source_file",file.toString(),null,0,50000);assertEquals("2020-01-02",fileRead.get("date"));assertEquals("metadata_snapshot",fileRead.get("text_scope"));assertEquals("file_created_at",fileRead.get("date_basis"));assertEquals(hash,fileRead.get("content_hash"));
    }
}
