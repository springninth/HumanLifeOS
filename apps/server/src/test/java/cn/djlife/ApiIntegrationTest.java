package cn.djlife;

import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import java.net.*;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import java.nio.file.*;
import java.time.*;
import org.junit.jupiter.api.io.TempDir;
import cn.djlife.source.VaultScanner;
import cn.djlife.source.VaultWriter;
import cn.djlife.source.ConnectorState;
import cn.djlife.backup.DatabaseBackups;
import javax.sql.DataSource;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.DynamicPropertyRegistry;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
class ApiIntegrationTest {
    static Path financeRoot=Path.of(System.getenv().getOrDefault("LIFEOS_PROJECT_ROOT","../.."),".runtime","finance-tests-"+UUID.randomUUID()).toAbsolutePath().normalize();
    @DynamicPropertySource static void financeConfig(DynamicPropertyRegistry registry){registry.add("lifeos.finance-root",()->financeRoot.toString());}
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired VaultScanner scanner;
    @Autowired VaultWriter vaultWriter;
    @Autowired ConnectorState connector;
    @Autowired DataSource dataSource;
    @TempDir Path vault;
    HttpClient client=HttpClient.newHttpClient();
    record Result(int status,JsonNode body) {}
    String key(){return UUID.randomUUID().toString();}
    @BeforeEach void reset() {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE finance_source_accounts,finance_accounts,finance_groups,finance_batches,finance_parties,record_candidates,captures,projects,tasks,journals,changes,revisions,operations,jobs,collections,source_documents CASCADE");
        db.update("UPDATE change_clock SET value=0 WHERE id=1");
        db.update("UPDATE connector_state SET paused=false,revision=1,last_attempt=NULL,last_success=NULL,last_error=NULL,scanned=NULL,changed=NULL,missing=NULL,duration_ms=NULL");
    }
    Result call(String method,String path,Object body,String key,String revision) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path)).header("Content-Type","application/json");
        if(key!=null)builder.header("Idempotency-Key",key);if(revision!=null)builder.header("If-Match",revision);
        builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        var res=client.send(builder.build(),HttpResponse.BodyHandlers.ofString());
        return new Result(res.statusCode(),json.readTree(res.body()));
    }
    Result capture(String content,String op)throws Exception{return call("POST","/captures",Map.of("content",content),op,null);}
    @Test void savesChineseOriginalAndAtomicArtifacts()throws Exception {
        var r=capture("今天开始构建自己的生活系统。\n保留原文。",key());assertEquals(201,r.status);
        assertEquals(r.body.at("/item/content"),r.body.at("/item/original_content"));
        for(String table:List.of("captures","changes","operations","revisions","jobs"))assertEquals(1,db.queryForObject("SELECT count(*) FROM "+table,Integer.class));
        assertEquals("blocked",db.queryForObject("SELECT status FROM jobs",String.class));
    }
    @Test void retryReturnsExactOriginalResult()throws Exception {
        String op=key();var first=capture("回包丢失后重试",op);var second=capture("回包丢失后重试",op);
        assertEquals(first.body,second.body);assertEquals(1,db.queryForObject("SELECT count(*) FROM captures",Integer.class));
        assertEquals(409,capture("同一个键换了内容",op).status);
    }
    @Test void concurrentRetriesCommitOnce()throws Exception {
        var pool=Executors.newFixedThreadPool(6);String op=key();
        try {
            List<Future<Result>> results=new ArrayList<>();
            for(int i=0;i<12;i++)results.add(pool.submit(()->capture("并发请求",op)));
            Set<String> ids=new HashSet<>();for(var future:results){var r=future.get(20,TimeUnit.SECONDS);assertEquals(201,r.status);ids.add(r.body.at("/item/id").asText());}
            assertEquals(1,ids.size());assertEquals(1,db.queryForObject("SELECT count(*) FROM changes",Integer.class));
        }finally{pool.shutdownNow();}
    }
    @Test void revisionsProtectBothWritersAndOriginal()throws Exception {
        String id=capture("原文",key()).body.at("/item/id").asText();String op=key();
        var ok=call("PATCH","/captures/"+id,Map.of("content","人工修改"),op,"\"1\"");assertEquals(200,ok.status);
        var retry=call("PATCH","/captures/"+id,Map.of("content","人工修改"),op,"\"1\"");assertEquals(ok.body,retry.body);
        var stale=call("PATCH","/captures/"+id,Map.of("content","旧页面覆盖"),key(),"\"1\"");assertEquals(412,stale.status);assertEquals("人工修改",stale.body.at("/details/current/content").asText());
        assertEquals("原文",ok.body.at("/item/original_content").asText());assertEquals(2,db.queryForObject("SELECT count(*) FROM revisions",Integer.class));
    }
    @Test void missingPreconditionAndInvalidInputDoNotCommit()throws Exception {
        assertEquals(400,capture("  ",key()).status);assertEquals(400,capture("x".repeat(20001),key()).status);
        String id=capture("真实记录",key()).body.at("/item/id").asText();
        assertEquals(428,call("PATCH","/captures/"+id,Map.of("content","x"),key(),null).status);
        assertEquals(1,db.queryForObject("SELECT value FROM change_clock",Integer.class));
    }
    @Test void deletedRecordsStayOutOfSearchAndCanBeRestored()throws Exception {
        String id=capture("删除与恢复",key()).body.at("/item/id").asText();
        assertEquals(200,call("POST","/captures/"+id+"/delete",Map.of(),key(),"\"1\"").status);
        assertEquals(0,call("GET","/state",null,null,null).body.at("/capture_count").asInt());
        assertEquals(1,call("GET","/state?trash=true",null,null,null).body.at("/capture_count").asInt());
        assertEquals("cancelled",db.queryForObject("SELECT status FROM jobs",String.class));
        assertEquals(200,call("POST","/captures/"+id+"/restore",Map.of(),key(),"\"2\"").status);
        assertEquals(1,call("GET","/state",null,null,null).body.at("/capture_count").asInt());
    }
    @Test void journalConcurrentCreationAndRevisionHistory()throws Exception {
        var a=call("PUT","/journals/2026-09-19",Map.of("body","我的日记"),key(),"\"0\"");assertEquals(200,a.status);
        assertEquals(412,call("PUT","/journals/2026-09-19",Map.of("body","另一页"),key(),"\"0\"").status);
        assertEquals(200,call("PUT","/journals/2026-09-19",Map.of("body","人工定稿"),key(),"\"1\"").status);
        var history=call("GET","/history/journal/"+a.body.at("/item/id").asText(),null,null,null);assertEquals(2,history.body.at("/items").size());
        assertEquals("我的日记",history.body.at("/items/1/snapshot/body").asText());
    }
    @Test void taskCompletionAndReopenRetainHistory()throws Exception {
        var p=call("POST","/projects",Map.of("title","项目","description","","status","active"),key(),null);
        var body=new HashMap<String,Object>(Map.of("title","完成第一步","notes","","status","todo","project_id",p.body.at("/item/id").asText(),"planned_date","2026-09-19"));
        var t=call("POST","/tasks",body,key(),null);assertEquals(201,t.status);String id=t.body.at("/item/id").asText();
        body.put("status","done");var done=call("PATCH","/tasks/"+id,body,key(),"\"1\"");assertEquals(200,done.status);assertFalse(done.body.at("/item/completed_at").isNull());
        body.put("status","todo");var reopened=call("PATCH","/tasks/"+id,body,key(),"\"2\"");assertTrue(reopened.body.at("/item/completed_at").isNull());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM changes WHERE action='completed'",Integer.class));
    }
    @Test void invalidRelationRollsBackClockAndOperation()throws Exception {
        var r=call("POST","/tasks",Map.of("title","孤儿任务","notes","","status","todo","project_id",UUID.randomUUID().toString()),key(),null);
        assertEquals(404,r.status);assertEquals(0,db.queryForObject("SELECT value FROM change_clock",Integer.class));assertEquals(0,db.queryForObject("SELECT count(*) FROM operations",Integer.class));
    }
    @Test void searchChineseAndLiteralPercentAndPaging()throws Exception {
        capture("项目完成 100%",key());capture("保研后的生活",key());
        var result=call("GET","/state?q="+URLEncoder.encode("100%",java.nio.charset.StandardCharsets.UTF_8),null,null,null);
        assertEquals(1,result.body.at("/capture_count").asInt());assertEquals(400,call("GET","/state?offset=-1",null,null,null).status);
    }
    @Test void changeCursorAndExportContainCommittedHistory()throws Exception {
        capture("一",key());capture("二",key());
        var changes=call("GET","/changes?after=1",null,null,null);assertEquals(1,changes.body.at("/items").size());assertEquals(2,changes.body.at("/next_cursor").asInt());
        var exported=call("GET","/export",null,null,null);assertEquals(16,exported.body.at("/schema_version").asInt());assertEquals(2,exported.body.at("/revisions").size());
        assertTrue(exported.body.path("finance_ledger_events").isArray());assertTrue(exported.body.path("finance_ledger_relations").isArray());
    }
    @Test void foreignWebOriginCannotReadOrWrite()throws Exception {
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/state")).header("Origin","https://example.com").GET().build();
        assertEquals(403,client.send(req,HttpResponse.BodyHandlers.ofString()).statusCode());
    }
    @Test void vaultIndexesOnlyDiaryScopeAndTracksRevisionsWithoutWritingFiles()throws Exception {
        Files.createDirectories(vault.resolve("日记"));Files.createDirectories(vault.resolve(".obsidian"));
        Path note=vault.resolve("日记/2026.2.15.md");Files.writeString(note,"原始日记\n第二行");
        Files.writeString(vault.resolve("🎂2026.4.27.md"),"生日记录");
        Files.writeString(vault.resolve("其他笔记.md"),"不要作为日记索引");Files.writeString(vault.resolve(".obsidian/2026.1.1.md"),"隐藏文件");
        assertEquals(2,scanner.scan(vault).get("changed"));assertEquals(0,scanner.scan(vault).get("changed"));
        assertEquals("原始日记\n第二行",Files.readString(note));
        String id=db.queryForObject("SELECT id::text FROM source_documents WHERE relative_path='日记/2026.2.15.md'",String.class);
        Files.writeString(note,"修改后的日记");assertEquals(1,scanner.scan(vault).get("changed"));
        assertEquals(2,call("GET","/sources/"+id,null,null,null).body.at("/item/revision").asInt());
        var history=call("GET","/history/source/"+id,null,null,null);assertEquals("原始日记\n第二行",history.body.at("/items/1/snapshot/body").asText());
        Files.writeString(note,"原始日记\n第二行");scanner.scan(vault);assertEquals(3,call("GET","/sources/"+id,null,null,null).body.at("/item/revision").asInt());
    }
    @Test void missingFilesRetainHistoryAndFailedScanDoesNotEraseIndex()throws Exception {
        Path note=vault.resolve("2026.2.15.md");Files.writeString(note,"保留来源");scanner.scan(vault);
        assertThrows(java.io.IOException.class,()->scanner.scan(vault.resolve("unavailable")));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM source_documents WHERE present=true",Integer.class));
        Files.write(vault.resolve("2026.2.16.md"),new byte[2_000_001]);
        assertThrows(java.io.IOException.class,()->scanner.scan(vault));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM source_documents",Integer.class));
        Files.delete(vault.resolve("2026.2.16.md"));Files.delete(note);assertEquals(1,scanner.scan(vault).get("missing"));
        assertEquals(0,call("GET","/sources",null,null,null).body.at("/total").asInt());
        assertEquals(1,db.queryForObject("SELECT count(*) FROM source_documents",Integer.class));
        Files.writeString(note,"恢复来源");scanner.scan(vault);assertEquals(3,db.queryForObject("SELECT revision FROM source_documents",Integer.class));
    }
    @Test void futureUndatedAndEmptyDiariesHaveExplicitCoverage()throws Exception {
        Files.createDirectories(vault.resolve("日记"));Files.writeString(vault.resolve("2026.2.15.md"),"一天");
        Files.writeString(vault.resolve("日记/2026.2.15.md"),"同一天另一篇");Files.writeString(vault.resolve("2099.1.1.md"),"未来");
        Files.writeString(vault.resolve("日记/无日期.md"),"未标日期");Files.writeString(vault.resolve("2026.2.16.md"),"");scanner.scan(vault);
        var stats=call("GET","/insights?from=2026-01-01&to=2026-12-31",null,null,null);assertEquals(200,stats.status);
        assertEquals(5,stats.body.at("/totals/indexed_sources").asInt());assertEquals(1,stats.body.at("/totals/future_sources").asInt());assertEquals(1,stats.body.at("/totals/undated_sources").asInt());assertEquals(1,stats.body.at("/totals/empty_sources").asInt());assertEquals(1,stats.body.at("/totals/diary_days").asInt());assertEquals(2,stats.body.at("/monthly/0/diaries").asInt());
    }
    @Test void connectorPauseSurvivesRecreationAndManualScanDoesNotResume()throws Exception {
        var configured=new VaultScanner(vault.toString(),vaultWriter,connector);
        Files.writeString(vault.resolve("2026.9.20.md"),"暂停测试");
        String op=key();var paused=call("PUT","/vault/control",Map.of("paused",true),op,"\"1\"");assertEquals(200,paused.status);
        assertEquals(paused.body,call("PUT","/vault/control",Map.of("paused",true),op,"\"1\"").body);
        configured.scheduled();assertEquals(0,db.queryForObject("SELECT count(*) FROM source_documents",Integer.class));
        var recreated=new VaultScanner(vault.toString(),vaultWriter,connector);assertEquals("paused",recreated.status().get("state"));
        recreated.scanConfigured();assertEquals(1,db.queryForObject("SELECT count(*) FROM source_documents",Integer.class));assertEquals("paused",recreated.status().get("state"));assertNotNull(recreated.status().get("last_success"));
        assertEquals(412,call("PUT","/vault/control",Map.of("paused",false),key(),"\"1\"").status);
        assertEquals(200,call("PUT","/vault/control",Map.of("paused",false),key(),"\"2\"").status);
        Files.writeString(vault.resolve("2026.9.20.md"),"恢复后的内容");recreated.scheduled();assertEquals("恢复后的内容",db.queryForObject("SELECT body FROM source_documents",String.class));
        var failed=new VaultScanner(vault.resolve("missing").toString(),vaultWriter,connector);assertThrows(cn.djlife.platform.ApiException.class,failed::scanConfigured);
        assertEquals("error",failed.status().get("state"));assertNotNull(failed.status().get("last_success"));assertEquals(1,db.queryForObject("SELECT count(*) FROM source_documents WHERE present",Integer.class));
        recreated.scanConfigured();assertEquals("ready",recreated.status().get("state"));assertNull(recreated.status().get("last_error"));
    }
    DatabaseBackups backupService(Path directory){return new DatabaseBackups(dataSource,json,"jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos",System.getenv("LIFEOS_DB_PASSWORD"),System.getenv("LIFEOS_PROJECT_ROOT"),directory.toString());}
    Map<String,Object> awaitBackup(DatabaseBackups backups,UUID id)throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(60);
        while(System.nanoTime()<deadline){var m=backups.read(id);if(!Set.of("creating","verifying").contains(m.get("status")))return m;Thread.sleep(100);}
        fail("Backup did not finish");return null;
    }
    @Test void databaseBackupRestoresHistoryLinksAndRejectsDamage()throws Exception {
        Path directory=vault.resolve("backups");var backups=backupService(directory);UUID id=UUID.randomUUID();
        String captureId=capture("备份原文",key()).body.at("/item/id").asText();call("PATCH","/captures/"+captureId,Map.of("content","修订后的正文"),key(),"\"1\"");call("POST","/captures/"+captureId+"/delete",Map.of(),key(),"\"2\"");
        Files.writeString(vault.resolve("2026.9.20.md"),"备份来源");scanner.scan(vault);
        String sourceId=db.queryForObject("SELECT id::text FROM source_documents",String.class);var entry=collection("设备","device");entry.put("source_document_id",sourceId);
        String parent=call("POST","/collections",entry,key(),null).body.at("/item/id").asText();var box=collection("盒子","box");box.put("parent_id",parent);call("POST","/collections",box,key(),null);
        UUID reviewBatch=financeDayBatch(),reviewGroup=UUID.randomUUID();financeDayGroup(reviewBatch,reviewGroup,"backup-review","2026-09-20 10:00:00","退款成功","商户消费");
        assertEquals(200,call("PUT","/finance/groups/"+reviewGroup+"/review",Map.of("status","deferred","notes","隔离测试：待找原支付"),key(),"\"0\"").status);
        var account=call("POST","/finance/accounts",Map.of("platform","wechat","name","隔离备份账户","owner","self","notes","","active",true),key(),null);
        assertEquals(200,account.status);String accountId=account.body.at("/item/id").asText();
        var sourceAccounts=call("GET","/finance/source-accounts?batch="+reviewBatch,null,null,null);
        assertEquals(1,sourceAccounts.body.at("/items").size());assertTrue(sourceAccounts.body.at("/items/0/binding").isNull());
        String sourceKey=sourceAccounts.body.at("/items/0/source_key").asText();
        assertEquals(200,call("PUT","/finance/source-accounts",Map.of("batch_id",reviewBatch.toString(),"source_key",sourceKey,"account_id",accountId),key(),"\"0\"").status);
        var accountExport=call("GET","/export",null,null,null);
        assertEquals(1,accountExport.body.at("/finance_accounts").size());assertEquals(1,accountExport.body.at("/finance_source_accounts").size());
        int beforeCopies=db.queryForObject("SELECT count(*) FROM pg_database WHERE datname LIKE 'lifeos_verify_%'",Integer.class);
        try{
            backups.start(id);assertEquals(id.toString(),backups.start(id).get("id"));var completed=awaitBackup(backups,id);assertEquals("verified",completed.get("status"),completed.toString());
            assertEquals(beforeCopies,db.queryForObject("SELECT count(*) FROM pg_database WHERE datname LIKE 'lifeos_verify_%'",Integer.class));
            Path archive=backups.download(id);assertTrue(Files.size(archive)>0);try(var zip=new java.util.zip.ZipFile(archive.toFile())){assertNotNull(zip.getEntry("database.dump"));assertNotNull(zip.getEntry("manifest.json"));}
            String restored=backups.restoreCopy(id);assertTrue(restored.matches("lifeos_restore_[a-f0-9]{32}"));
            try(var c=java.sql.DriverManager.getConnection("jdbc:postgresql://127.0.0.1:54339/"+restored,"lifeos",System.getenv("LIFEOS_DB_PASSWORD"))){
                c.setAutoCommit(false);var expected=json.convertValue(completed.get("tables"),json.getTypeFactory().constructCollectionType(List.class,DatabaseBackups.Fingerprint.class));assertEquals(expected,DatabaseBackups.fingerprints(c));c.rollback();
            }finally{db.execute("DROP DATABASE "+restored+" WITH (FORCE)");}
            assertEquals(1,db.queryForObject("SELECT count(*) FROM captures WHERE deleted_at IS NOT NULL",Integer.class));
            Files.writeString(archive,"damaged",StandardOpenOption.APPEND);assertThrows(cn.djlife.platform.ApiException.class,()->backups.download(id));
            backups.verify(id);assertEquals("verified",awaitBackup(backups,id).get("status"));assertTrue(Files.size(backups.download(id))>0);
            Files.writeString(directory.resolve(id.toString()).resolve("database.dump"),"damaged",StandardOpenOption.APPEND);
            assertThrows(Exception.class,()->backups.restoreCopy(id));backups.verify(id);assertEquals("failed",awaitBackup(backups,id).get("status"));
            assertEquals(beforeCopies,db.queryForObject("SELECT count(*) FROM pg_database WHERE datname LIKE 'lifeos_verify_%'",Integer.class));
        }finally{backups.close();}
    }
    Map<String,Object> acceptBody(){return new HashMap<>(Map.of("title","相机","kind","device","notes","核对后登记","occurred_on",LocalDate.now(ZoneId.of("Asia/Shanghai")).toString(),"amount",1200,"confirmed_purchase",true));}
    @Test void rulesPreserveExactEvidenceAndAvoidInventingAmounts(){
        String text="😀 今天买了相机，花了1200元。\n想买游戏机。没有买耳机。申请退款。原本想买电脑，后来买了手机。昨天买了键盘，支付89.90元。买了鼠标，花了10美元。买了屏幕，原价200元，实付180元。";
        var suggestions=cn.djlife.candidate.RuleExtractor.extract(text);assertEquals(8,suggestions.size());
        assertEquals(List.of("purchase","plan","negated","refund","uncertain","purchase","purchase","purchase"),suggestions.stream().map(cn.djlife.candidate.RuleExtractor.Suggestion::classification).toList());
        for(var s:suggestions)assertEquals(s.quote(),text.substring(s.start(),s.end()));
        assertEquals(new java.math.BigDecimal("1200"),suggestions.get(0).amount());assertEquals("相机",suggestions.get(0).title());
        assertTrue(suggestions.get(5).relativeDate());assertEquals(new java.math.BigDecimal("89.90"),suggestions.get(5).amount());assertNull(suggestions.get(6).amount());assertNull(suggestions.get(7).amount());
        for(String amount:List.of("1,200元","-100元","约100元","1200元5角","100港元"))assertNull(cn.djlife.candidate.RuleExtractor.extract("买了相机，花了"+amount+"。").get(0).amount(),amount);
    }
    @Test void candidateAcceptanceIsAtomicIdempotentAndEntersExistingStatistics()throws Exception{
        String id=capture("买了相机，花了1200元。想买耳机。",key()).body.at("/item/id").asText();var input=Map.of("source_type","capture","source_id",id,"source_revision",1);String op=key();
        var extracted=call("POST","/candidates/extract",input,op,null);assertEquals(200,extracted.status);assertEquals(2,extracted.body.at("/created").asInt());assertEquals(extracted.body,call("POST","/candidates/extract",input,op,null).body);assertEquals(0,call("POST","/candidates/extract",input,key(),null).body.at("/created").asInt());
        assertEquals(0,db.queryForObject("SELECT count(*) FROM collections",Integer.class));String candidate=db.queryForObject("SELECT id::text FROM record_candidates WHERE classification='purchase'",String.class);
        var unconfirmed=acceptBody();unconfirmed.put("confirmed_purchase",false);assertEquals(400,call("POST","/candidates/"+candidate+"/accept",unconfirmed,key(),"\"1\"").status);
        String project=call("POST","/projects",Map.of("title","摄影","description","","status","active"),key(),null).body.at("/item/id").asText();var body=acceptBody();body.put("project_id",project);String acceptKey=key();
        var accepted=call("POST","/candidates/"+candidate+"/accept",body,acceptKey,"\"1\"");assertEquals(200,accepted.status);assertEquals(accepted.body,call("POST","/candidates/"+candidate+"/accept",body,acceptKey,"\"1\"").body);
        assertEquals(412,call("POST","/candidates/"+candidate+"/accept",body,key(),"\"1\"").status);assertEquals(1,db.queryForObject("SELECT count(*) FROM collections",Integer.class));
        String date=LocalDate.now(ZoneId.of("Asia/Shanghai")).toString();var stats=call("GET","/insights?from="+date+"&to="+date,null,null,null);assertEquals(1200,stats.body.at("/projects/0/recorded_amount").asInt());
        var collections=call("GET","/collections",null,null,null);assertEquals(candidate,collections.body.at("/items/0/source_candidate_id").asText());assertFalse(collections.body.at("/items/0/evidence_stale").asBoolean());
        call("PATCH","/captures/"+id,Map.of("content","买了相机，花了1200元。补充说明。"),key(),"\"1\"");assertTrue(call("GET","/candidates?status=accepted",null,null,null).body.at("/items/0/stale").asBoolean());
        assertTrue(call("GET","/collections",null,null,null).body.at("/items/0/evidence_stale").asBoolean());assertEquals(1,db.queryForObject("SELECT count(*) FROM collections",Integer.class));
        call("POST","/candidates/extract",Map.of("source_type","capture","source_id",id,"source_revision",2),key(),null);String newer=db.queryForObject("SELECT id::text FROM record_candidates WHERE source_revision=2",String.class);
        assertEquals(409,call("POST","/candidates/"+newer+"/accept",body,key(),"\"1\"").status);
        String collectionId=accepted.body.at("/item/accepted_collection_id").asText();call("POST","/collections/"+collectionId+"/delete",Map.of(),key(),"\"1\"");assertEquals(0,call("GET","/insights?from="+date+"&to="+date,null,null,null).body.at("/projects/0/recorded_amount").asInt());
        assertEquals(2,call("GET","/history/candidate/"+candidate,null,null,null).body.at("/items").size());
    }
    @Test void staleCandidatesCannotRegisterAndDismissCanBeReopened()throws Exception{
        Path note=vault.resolve("2026.9.21.md");Files.writeString(note,"买了电脑，花了5000元。");scanner.scan(vault);String sourceId=db.queryForObject("SELECT id::text FROM source_documents",String.class);
        var input=Map.of("source_type","source","source_id",sourceId,"source_revision",1);assertEquals(200,call("POST","/candidates/extract",input,key(),null).status);String candidate=db.queryForObject("SELECT id::text FROM record_candidates",String.class);
        Files.writeString(note,"没有买电脑。");scanner.scan(vault);assertEquals(409,call("POST","/candidates/extract",input,key(),null).status);assertEquals(409,call("POST","/candidates/"+candidate+"/accept",acceptBody(),key(),"\"1\"").status);assertEquals(0,db.queryForObject("SELECT count(*) FROM collections",Integer.class));
        String dismissKey=key();var dismissed=call("POST","/candidates/"+candidate+"/dismiss",Map.of(),dismissKey,"\"1\"");assertEquals(200,dismissed.status);assertEquals(dismissed.body,call("POST","/candidates/"+candidate+"/dismiss",Map.of(),dismissKey,"\"1\"").body);
        assertEquals(200,call("POST","/candidates/"+candidate+"/reopen",Map.of(),key(),"\"2\"").status);assertTrue(call("GET","/candidates",null,null,null).body.at("/items/0/stale").asBoolean());
        call("POST","/candidates/extract",Map.of("source_type","source","source_id",sourceId,"source_revision",2),key(),null);Files.delete(note);scanner.scan(vault);
        String newer=db.queryForObject("SELECT id::text FROM record_candidates WHERE source_revision=2",String.class);assertEquals(409,call("POST","/candidates/"+newer+"/accept",acceptBody(),key(),"\"1\"").status);assertEquals(0,db.queryForObject("SELECT count(*) FROM collections",Integer.class));
        assertEquals(400,call("GET","/candidates?status=unknown",null,null,null).status);
    }
    void financeFixture()throws Exception{
        Path folder=financeRoot.resolve("2026-09-21"),original=folder.resolve("originals");Files.createDirectories(original);
        var files=new ArrayList<Object>();for(String file:List.of("微信样本.csv","支付宝样本.csv")){Files.writeString(original.resolve(file),"isolated test fixture");files.add(Map.of("relative_path",file,"sha256",DatabaseBackups.hash(original.resolve(file))));}
        Files.writeString(folder.resolve("manifest.json"),json.writeValueAsString(Map.of("files",files)));
        var observations=new ArrayList<Object>();
        for(int n=0;n<4;n++){
            String file=n==3?"支付宝样本.csv":"微信样本.csv";
            var data=new LinkedHashMap<String,Object>();data.put("交易时间",n==0?"2026/9/20 10:30":"2026-09-20 10:30:25");data.put("交易单号",n==2?"transaction2":"transaction1");data.put("交易对方","测试妈妈");data.put("收/支",n==2?"支出":"收入");data.put("金额(元)","100.00");data.put("当前状态","交易成功");data.put("_row",n+2);
            observations.add(Map.of("file",file,"sheet","Sheet1","data",data));
        }
        Files.writeString(folder.resolve("platform-rows.json"),json.writeValueAsString(observations));
    }
    @Test void financePreviewStagesOnceAndPreservesVariantEvidence()throws Exception{
        financeFixture();String op=key();var first=call("POST","/finance/batches/2026-09-21/stage",Map.of(),op,null);assertEquals(200,first.status);assertEquals(4,first.body.at("/item/observation_count").asInt());assertEquals(3,first.body.at("/item/group_count").asInt());
        assertEquals(first.body,call("POST","/finance/batches/2026-09-21/stage",Map.of(),op,null).body);assertEquals(first.body.at("/item/id"),call("POST","/finance/batches/2026-09-21/stage",Map.of(),key(),null).body.at("/item/id"));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM finance_batches",Integer.class));assertEquals(3,db.queryForObject("SELECT count(*) FROM finance_groups",Integer.class));assertEquals(0,db.queryForObject("SELECT count(*) FROM collections",Integer.class));
        String batch=first.body.at("/item/id").asText();var groups=call("GET","/finance/groups?batch="+batch+"&filter=variants",null,null,null);assertEquals(1,groups.body.at("/total").asInt());assertEquals(2,groups.body.at("/items/0/observation_count").asInt());
        String group=groups.body.at("/items/0/id").asText();var detail=call("GET","/finance/groups/"+group,null,null,null);assertEquals(2,detail.body.at("/item/observations").size());assertEquals("2026/9/20 10:30",detail.body.at("/item/observations/0/raw/交易时间").asText());assertEquals("2026-09-20 10:30:00",detail.body.at("/item/observations/0/normalized/time").asText());
        Files.writeString(financeRoot.resolve("2026-09-21/originals/微信样本.csv"),"changed");assertEquals(409,call("POST","/finance/batches/2026-09-21/stage",Map.of(),key(),null).status);
        assertEquals(2,call("GET","/finance/groups/"+group,null,null,null).body.at("/item/observations").size());
        assertEquals(400,call("GET","/finance/groups?batch="+batch+"&filter=bad",null,null,null).status);
    }
    @Test void financePartyHintsRespectPlatformDirectionAndRevision()throws Exception{
        financeFixture();String batch=call("POST","/finance/batches/2026-09-21/stage",Map.of(),key(),null).body.at("/item/id").asText();
        var body=new HashMap<String,Object>(Map.of("platform","wechat","alias","测试妈妈","relationship","mother","notes","仅测试","active",true));String op=key();
        var created=call("POST","/finance/parties",body,op,null);assertEquals(200,created.status);assertEquals(created.body,call("POST","/finance/parties",body,op,null).body);assertEquals(409,call("POST","/finance/parties",body,key(),null).status);
        var all=call("GET","/finance/groups?batch="+batch,null,null,null);for(var item:all.body.at("/items")){
            if(item.path("platform").asText().equals("alipay"))assertEquals(0,item.path("hints").size());
            else if(item.path("direction").asText().equals("收入"))assertTrue(item.at("/hints/0/text").asText().startsWith("家庭支持入账线索"));
            else assertTrue(item.at("/hints/0/text").asText().contains("不能按此判为家庭支持入账"));
        }
        String id=created.body.at("/item/id").asText();body.put("active",false);assertEquals(200,call("PATCH","/finance/parties/"+id,body,key(),"\"1\"").status);assertEquals(412,call("PATCH","/finance/parties/"+id,body,key(),"\"1\"").status);
        for(var item:call("GET","/finance/groups?batch="+batch,null,null,null).body.at("/items"))assertEquals(0,item.path("hints").size());
        assertEquals(2,call("GET","/history/finance_party/"+id,null,null,null).body.at("/items").size());assertEquals(1,call("GET","/export",null,null,null).body.at("/finance_parties").size());
    }
    UUID financeDayBatch() {
        UUID id=UUID.randomUUID();
        db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,?,?,?,?,?)",
            id,id.toString(),"test-hash-"+id,0,0,0);
        return id;
    }
    void financeDayGroup(UUID batch,UUID group,String transaction,String time,String status,String type) throws Exception {
        var raw=new LinkedHashMap<String,Object>();raw.put("交易时间",time);raw.put("当前状态",status);raw.put("交易类型",type);
        var observation=Map.of("file","测试账单.csv","sheet","Sheet1","row",2,"raw",raw,"counterparty","测试商户",
            "normalized",Map.of("time",time,"amount","12.00","status",status,"direction","支出"));
        String payload=json.writeValueAsString(Map.of("observations",List.of(observation),"parties",List.of()));
        db.update("INSERT INTO finance_groups(id,batch_id,platform,transaction_id,direction,observation_count,variant_count,last_time,search_text,payload) VALUES(?,?,?,?,?,?,?,?,?,?)",
            group,batch,"wechat",transaction,"支出",1,1,time,transaction,payload);
    }
    @Test void financeDaysAndContextDeduplicateGroupAndStayWithinSelectedBatch()throws Exception {
        financeFixture();String batch=call("POST","/finance/batches/2026-09-21/stage",Map.of(),key(),null).body.at("/item/id").asText();
        var calendar=call("GET","/finance/days?batch="+batch,null,null,null);
        assertEquals(200,calendar.status);assertEquals(batch,calendar.body.at("/batch_id").asText());
        assertEquals(1,calendar.body.at("/total_days").asInt());assertEquals("2026-09-20",calendar.body.at("/from").asText());
        assertEquals(3,calendar.body.at("/items/0/group_count").asInt());assertEquals(0,calendar.body.at("/items/0/ambiguous_count").asInt());
        var plain=call("GET","/context/day?date=2026-09-20",null,null,null);
        assertTrue(plain.body.at("/finance").isNull());assertEquals(0,plain.body.at("/evidence").size());
        var context=call("GET","/context/day?date=2026-09-20&finance_batch="+batch,null,null,null);
        assertEquals(3,context.body.at("/finance/total").asInt());assertEquals(3,context.body.at("/finance/shown").asInt());
        assertFalse(context.body.at("/finance/truncated").asBoolean());assertEquals(3,context.body.at("/evidence").size());
        Set<String> ids=new HashSet<>();for(var item:context.body.at("/evidence")){
            assertTrue(ids.add(item.at("/finance_group_id").asText()));assertEquals("finance_observation",item.at("/source_type").asText());
            assertEquals("账单线索 · 未确认",item.at("/label").asText());assertTrue(item.at("/reference").asText().contains("@"));
            assertTrue(item.at("/text").asText().contains("100.00元"));
            assertTrue(item.at("/title").asText().contains("测试妈妈"));
            assertFalse(item.at("/title").asText().contains("transaction1"));
        }
        UUID other=financeDayBatch();financeDayGroup(other,UUID.randomUUID(),"other","2026-09-20 10:00:00","交易成功","消费");
        assertEquals(3,call("GET","/context/day?date=2026-09-20&finance_batch="+batch,null,null,null).body.at("/finance/total").asInt());
        assertEquals(1,call("GET","/context/day?date=2026-09-20&finance_batch="+other,null,null,null).body.at("/finance/total").asInt());
        assertEquals(0,call("GET","/context/day?date=2026-09-19&finance_batch="+batch,null,null,null).body.at("/finance/total").asInt());
        assertEquals(0,db.queryForObject("SELECT count(*) FROM journals",Integer.class));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM collections",Integer.class));
        assertEquals(2,call("GET","/finance/groups/"+ids.stream().filter(id->callFinanceGroupHasTwo(id)).findFirst().orElseThrow(),null,null,null).body.at("/item/observations").size());
    }
    boolean callFinanceGroupHasTwo(String id) {return db.queryForObject("SELECT observation_count FROM finance_groups WHERE id=?",Integer.class,UUID.fromString(id))==2;}
    @Test void financeDayFlagsAmbiguousDatesRefundAndTransferWithoutCreatingFacts()throws Exception {
        UUID batch=financeDayBatch(),group=UUID.randomUUID();
        financeDayGroup(batch,group,"refund","2026-09-19 23:00:00","退款中","转账退款");
        String before=db.queryForObject("SELECT payload FROM finance_groups WHERE id=?",String.class,group);
        var second=json.readTree(before).deepCopy();
        ((com.fasterxml.jackson.databind.node.ArrayNode)second.path("observations")).addObject()
            .put("file","测试账单.csv").put("row",3).put("counterparty","测试商户")
            .set("normalized",json.valueToTree(Map.of("time","2026-09-20 00:10:00","amount","13.00","status","交易成功","direction","支出")));
        ((com.fasterxml.jackson.databind.node.ObjectNode)second.path("observations").get(1))
            .set("raw",json.valueToTree(Map.of("交易时间","2026-09-20 00:10:00","当前状态","交易成功","交易类型","转账退款","商品名称","测试商品")));
        db.update("UPDATE finance_groups SET payload=?,observation_count=2,variant_count=2 WHERE id=?",json.writeValueAsString(second),group);
        String stored=db.queryForObject("SELECT payload FROM finance_groups WHERE id=?",String.class,group);
        var days=call("GET","/finance/days?batch="+batch,null,null,null);
        assertEquals(2,days.body.at("/total_days").asInt());assertEquals("2026-09-19",days.body.at("/items/0/date").asText());
        for(var item:days.body.at("/items")){assertEquals(1,item.path("group_count").asInt());assertEquals(1,item.path("ambiguous_count").asInt());}
        for(String date:List.of("2026-09-19","2026-09-20")){
            var context=call("GET","/context/day?date="+date+"&finance_batch="+batch,null,null,null);
            assertEquals(1,context.body.at("/finance/total").asInt());assertEquals(1,context.body.at("/evidence").size());
            var evidence=context.body.at("/evidence/0");assertEquals(2,evidence.at("/event_dates").size());
            String flags=evidence.at("/review_flags").toString();assertTrue(flags.contains("退款"));assertTrue(flags.contains("资金往来"));
            assertTrue(flags.contains("状态差异"));assertTrue(flags.contains("金额差异"));assertTrue(flags.contains("跨日期"));
            assertTrue(evidence.at("/text").asText().contains("测试商品"));assertTrue(evidence.at("/text").asText().contains("保留2份原始来源"));
            assertFalse(evidence.at("/text").asText().contains("测试账单.csv"));
            assertFalse(evidence.at("/text").asText().contains("已购物"));
        }
        assertEquals(stored,db.queryForObject("SELECT payload FROM finance_groups WHERE id=?",String.class,group));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM journals",Integer.class));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM collections",Integer.class));
        UUID empty=financeDayBatch();var noDates=call("GET","/finance/days?batch="+empty,null,null,null);
        assertEquals(0,noDates.body.at("/total_days").asInt());assertTrue(noDates.body.at("/from").isNull());assertTrue(noDates.body.at("/to").isNull());
        assertEquals(404,call("GET","/finance/days?batch="+UUID.randomUUID(),null,null,null).status);
        assertEquals(400,call("GET","/finance/days?batch=invalid",null,null,null).status);
        assertEquals(400,call("GET","/finance/days",null,null,null).status);
        assertEquals(404,call("GET","/context/day?date=2026-09-19&finance_batch="+UUID.randomUUID(),null,null,null).status);
    }
    @Test void financeDayLimitReportsTrueTotalAndKeepsTimeOrder()throws Exception {
        UUID batch=financeDayBatch();
        financeDayGroup(batch,UUID.randomUUID(),"first","2026-09-20 09:00:00","交易成功","消费");
        for(int i=0;i<199;i++)financeDayGroup(batch,UUID.randomUUID(),"middle-"+i,"2026-09-20 10:00:00","交易成功","消费");
        financeDayGroup(batch,UUID.randomUUID(),"last","2026-09-20 11:00:00","交易成功","消费");
        var first=call("GET","/context/day?date=2026-09-20&finance_batch="+batch,null,null,null);
        assertEquals(201,first.body.at("/finance/total").asInt());assertEquals(200,first.body.at("/finance/shown").asInt());
        assertTrue(first.body.at("/finance/truncated").asBoolean());assertEquals(200,first.body.at("/evidence").size());
        assertTrue(first.body.at("/evidence/0/text").asText().contains("09:00:00"));
        assertTrue(first.body.at("/evidence/199/text").asText().contains("10:00:00"));
        assertEquals(first.body.at("/evidence"),call("GET","/context/day?date=2026-09-20&finance_batch="+batch,null,null,null).body.at("/evidence"));
        assertEquals(201,call("GET","/finance/days?batch="+batch,null,null,null).body.at("/items/0/group_count").asInt());
    }
    @Test void undatedFinanceObservationsDoNotBreakDayViewsOrAcquireInventedDates()throws Exception {
        UUID batch=financeDayBatch();
        financeDayGroup(batch,UUID.randomUUID(),"missing-date","","交易成功","消费");
        financeDayGroup(batch,UUID.randomUUID(),"bad-date","2026-99-99 10:00:00","交易成功","消费");
        financeDayGroup(batch,UUID.randomUUID(),"dated","2026-09-20 10:00:00","交易成功","消费");

        var days=call("GET","/finance/days?batch="+batch,null,null,null);
        assertEquals(200,days.status);
        assertEquals(1,days.body.at("/total_days").asInt());
        assertEquals("2026-09-20",days.body.at("/items/0/date").asText());
        assertEquals(1,days.body.at("/items/0/group_count").asInt());

        var dated=call("GET","/context/day?date=2026-09-20&finance_batch="+batch,null,null,null);
        assertEquals(200,dated.status);
        assertEquals(1,dated.body.at("/finance/total").asInt());
        assertEquals(1,dated.body.at("/evidence").size());
        var unrelated=call("GET","/context/day?date=2026-09-21&finance_batch="+batch,null,null,null);
        assertEquals(200,unrelated.status);
        assertEquals(0,unrelated.body.at("/finance/total").asInt());
        assertEquals(3,db.queryForObject("SELECT count(*) FROM finance_groups WHERE batch_id=?",Integer.class,batch));
    }
    Map<String,Object> collection(String title,String kind){return new HashMap<>(Map.of("title",title,"kind",kind,"notes","","occurred_on",LocalDate.now(ZoneId.of("Asia/Shanghai")).toString()));}
    @Test void collectionLinksAreVersionedIdempotentAndCannotCycle()throws Exception {
        var device=collection("相机","device");device.put("amount",1200);String op=key();var a=call("POST","/collections",device,op,null);
        assertEquals(201,a.status);assertEquals(a.body,call("POST","/collections",device,op,null).body);
        String deviceId=a.body.at("/item/id").asText();var box=collection("相机包装盒","box");box.put("parent_id",deviceId);
        var b=call("POST","/collections",box,key(),null);assertEquals(201,b.status);String boxId=b.body.at("/item/id").asText();
        device.put("parent_id",boxId);assertEquals(409,call("PATCH","/collections/"+deviceId,device,key(),"\"1\"").status);
        device.remove("parent_id");device.put("title","我的相机");assertEquals(200,call("PATCH","/collections/"+deviceId,device,key(),"\"1\"").status);
        assertEquals(412,call("PATCH","/collections/"+deviceId,device,key(),"\"1\"").status);
        assertEquals(200,call("POST","/collections/"+deviceId+"/delete",Map.of(),key(),"\"2\"").status);
        assertEquals(1,call("GET","/collections",null,null,null).body.at("/items").size());
        assertEquals(200,call("POST","/collections/"+deviceId+"/restore",Map.of(),key(),"\"3\"").status);
    }
    @Test void projectAmountAndTasksDoNotMultiplyFromJoiningMultipleRecords()throws Exception {
        String date=LocalDate.now(ZoneId.of("Asia/Shanghai")).toString();
        String p=call("POST","/projects",Map.of("title","摄影","description","","status","active"),key(),null).body.at("/item/id").asText();
        for(int i=0;i<2;i++)assertEquals(201,call("POST","/tasks",Map.of("title","任务"+i,"notes","","status","done","project_id",p),key(),null).status);
        for(int amount:List.of(100,25)){var body=collection("记录"+amount,"device");body.put("amount",amount);body.put("project_id",p);assertEquals(201,call("POST","/collections",body,key(),null).status);}
        var undated=collection("未标日期的条目","other");undated.remove("occurred_on");undated.put("amount",999);undated.put("project_id",p);call("POST","/collections",undated,key(),null);
        var stats=call("GET","/insights?from="+date+"&to="+date,null,null,null);
        assertEquals(2,stats.body.at("/projects/0/completed_tasks").asInt());assertEquals(2,stats.body.at("/projects/0/items").asInt());assertEquals(125,stats.body.at("/projects/0/recorded_amount").asInt());
    }
    @Test void dailyContextUsesCurrentSourceRevisionAndExcludesMissingSources()throws Exception {
        Path note=vault.resolve("2026.2.15.md");Files.writeString(note,"计划买相机，尚未购买");scanner.scan(vault);
        String id=db.queryForObject("SELECT id::text FROM source_documents",String.class);
        var entry=collection("待整理条目","other");entry.put("source_document_id",id);entry.put("occurred_on","2026-02-15");assertEquals(201,call("POST","/collections",entry,key(),null).status);
        var context=call("GET","/context/day?date=2026-02-15",null,null,null);assertEquals("evidence_only",context.body.at("/mode").asText());assertEquals(2,context.body.at("/evidence").size());assertTrue(context.body.at("/evidence/0/reference").asText().endsWith("@1"));
        Files.writeString(note,"修改后的计划");scanner.scan(vault);context=call("GET","/context/day?date=2026-02-15",null,null,null);assertTrue(context.body.at("/evidence/0/reference").asText().endsWith("@2"));
        Files.delete(note);scanner.scan(vault);context=call("GET","/context/day?date=2026-02-15",null,null,null);assertEquals(1,context.body.at("/evidence").size());assertEquals("collection",context.body.at("/evidence/0/source_type").asText());
    }
    @Test void financeReviewRulesInspectRefundColumnsAndKeepPlainDuplicatesOutOfAttention() throws Exception {
        UUID batch=financeDayBatch(),refund=UUID.randomUUID(),plain=UUID.randomUUID();
        financeDayGroup(batch,refund,"refund-column","2026-09-20 10:00:00","交易成功","商户消费");
        financeDayGroup(batch,plain,"ordinary","2026-09-20 09:00:00","支付成功","商户消费");
        var payload=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(db.queryForObject("SELECT payload FROM finance_groups WHERE id=?",String.class,refund));
        ((com.fasterxml.jackson.databind.node.ObjectNode)payload.at("/observations/0/raw")).put("成功退款（元）","1.25").put("服务费（元）","0.50").put("商品","退款专用包装盒");
        ((com.fasterxml.jackson.databind.node.ArrayNode)payload.path("observations")).add(payload.at("/observations/0").deepCopy());
        db.update("UPDATE finance_groups SET payload=?,observation_count=2 WHERE id=?",payload.toString(),refund);
        var plainPayload=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(db.queryForObject("SELECT payload FROM finance_groups WHERE id=?",String.class,plain));
        ((com.fasterxml.jackson.databind.node.ObjectNode)plainPayload.at("/observations/0/raw")).put("商品","退款 转账 基金").put("成功退款（元）","0");
        ((com.fasterxml.jackson.databind.node.ArrayNode)plainPayload.path("observations")).add(plainPayload.at("/observations/0").deepCopy());
        db.update("UPDATE finance_groups SET payload=?,observation_count=2 WHERE id=?",plainPayload.toString(),plain);
        var queue=call("GET","/finance/review-queue?batch="+batch,null,null,null);assertEquals(200,queue.status);assertEquals(1,queue.body.path("total").asInt());
        assertEquals(1,queue.body.at("/reason_counts/refund").asInt());assertEquals(1,queue.body.at("/reason_counts/fee").asInt());assertEquals(2,queue.body.at("/reason_counts/repeated").asInt());assertEquals(0,queue.body.at("/reason_counts/transfer").asInt());
        assertEquals(1,queue.body.at("/summary/pending_attention").asInt());
        assertEquals(2,call("GET","/finance/review-queue?batch="+batch+"&reason=repeated&status=all",null,null,null).body.path("total").asInt());
        assertEquals(0,call("GET","/finance/review-queue?batch="+batch+"&q=absent",null,null,null).body.path("total").asInt());
        var day=call("GET","/context/day?date=2026-09-20&finance_batch="+batch,null,null,null);assertTrue(day.body.toString().contains("退款线索待核对"));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM finance_reviews",Integer.class));
    }
    @Test void financeReviewPersistsRevisionAndChangesDailyContextWithoutChangingSources() throws Exception {
        UUID batch=financeDayBatch(),group=UUID.randomUUID();financeDayGroup(batch,group,"review-target","2026-09-20 10:00:00","退款成功","商户消费");
        String original=db.queryForObject("SELECT payload FROM finance_groups WHERE id=?",String.class,group),url="/finance/groups/"+group+"/review";
        var body=Map.of("status","reviewed","notes","已对照两份来源，退款仍待原支付配对");String op=key();
        assertTrue(call("GET",url,null,null,null).body.path("item").isNull());
        assertEquals(428,call("PUT",url,body,key(),null).status);
        assertEquals(400,call("PUT",url,Map.of("status","reviewed","notes","  "),key(),"\"0\"").status);
        var first=call("PUT",url,body,op,"\"0\"");assertEquals(200,first.status);assertEquals(1,first.body.at("/item/revision").asInt());
        var byNote=call("GET","/finance/review-queue?batch="+batch+"&reason=all&status=all&q=%E5%B7%B2%E5%AF%B9%E7%85%A7",null,null,null);
        assertEquals(1,byNote.body.path("total").asInt());assertEquals(group.toString(),byNote.body.at("/items/0/id").asText());
        assertEquals(first.body,call("PUT",url,body,op,"\"0\"").body);
        assertEquals(412,call("PUT",url,body,key(),"\"0\"").status);
        var queue=call("GET","/finance/review-queue?batch="+batch,null,null,null);assertEquals(0,queue.body.path("total").asInt());assertEquals(1,queue.body.at("/summary/states/reviewed").asInt());
        var day=call("GET","/context/day?date=2026-09-20&finance_batch="+batch,null,null,null);assertEquals("reviewed",day.body.at("/evidence/0/review/status").asText());assertTrue(day.body.at("/evidence/0/review_reference").asText().endsWith("@1"));
        assertEquals(200,call("PUT",url,Map.of("status","deferred","notes","先找原支付来源"),key(),"\"1\"").status);
        assertEquals(2,call("GET","/history/finance_review/"+group,null,null,null).body.path("items").size());
        assertEquals(1,call("GET","/export",null,null,null).body.path("finance_reviews").size());
        assertEquals(original,db.queryForObject("SELECT payload FROM finance_groups WHERE id=?",String.class,group));
        db.update("UPDATE finance_reviews SET rule_version=0 WHERE id=?",group);
        assertEquals(1,call("GET","/finance/review-queue?batch="+batch,null,null,null).body.path("total").asInt());
        assertTrue(call("GET","/context/day?date=2026-09-20&finance_batch="+batch,null,null,null).body.at("/evidence/0/review_stale").asBoolean());
        assertEquals(200,call("PUT",url,Map.of("status","pending","notes",""),key(),"\"2\"").status);
    }
    @Test void financeReviewQueueHasStablePaginationBatchIsolationAndValidatesFilters() throws Exception {
        UUID batch=financeDayBatch();for(int i=0;i<51;i++)financeDayGroup(batch,UUID.randomUUID(),"queue-"+i,"2026-09-20 10:00:00","退款成功","消费");
        UUID other=financeDayBatch();financeDayGroup(other,UUID.randomUUID(),"other","2026-09-20 10:00:00","退款成功","消费");
        String url="/finance/review-queue?batch="+batch;var a=call("GET",url,null,null,null);var b=call("GET",url+"&offset=50",null,null,null);
        assertEquals(51,a.body.path("total").asInt());assertEquals(50,a.body.path("items").size());assertEquals(1,b.body.path("items").size());
        var ids=new HashSet<String>();for(var row:a.body.path("items"))ids.add(row.path("id").asText());assertTrue(ids.add(b.body.at("/items/0/id").asText()));
        assertEquals(a.body,call("GET",url,null,null,null).body);
        for(String suffix:List.of("&reason=bad","&status=bad","&offset=-1"))assertEquals(400,call("GET",url+suffix,null,null,null).status);
        assertEquals(404,call("GET","/finance/review-queue?batch="+UUID.randomUUID(),null,null,null).status);
    }

}
