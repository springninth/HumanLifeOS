package cn.djlife.platform;

import org.springframework.web.bind.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import java.time.Instant;
import java.util.*;

@RestController @RequestMapping("/api/v1")
public class QueryController {
    @org.springframework.beans.factory.annotation.Value("${lifeos.deployment-mode:local_only}") private String deploymentMode="local_only";
    @org.springframework.beans.factory.annotation.Value("${lifeos.ai-status:codex_optional}") private String aiStatus="codex_optional";
    private final JdbcTemplate db; private final CommandBus commands;
    private final ObjectProvider<BuildProperties> buildProperties;
    public QueryController(JdbcTemplate db,CommandBus commands,ObjectProvider<BuildProperties> buildProperties) { this.db=db; this.commands=commands; this.buildProperties=buildProperties; }
    private List<Map<String,Object>> rows(String sql,Object... args) { return db.queryForList(sql,args).stream().map(CommandBus::normalize).toList(); }
    @GetMapping("/health") Map<String,Object> health() {
        db.queryForObject("SELECT 1",Integer.class);
        var build=buildProperties.getIfAvailable();
        String version=build==null || build.getVersion()==null || build.getVersion().isBlank()?"dev":build.getVersion();
        return Map.of("app","DJlife_OS","version",version,"status","ok","ai",aiStatus,"mode",deploymentMode);
    }
    @GetMapping("/state") @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> state(@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="false") boolean trash,@RequestParam(defaultValue="0") int offset) {
        if(q.length()>200 || offset<0) throw new ApiException(400,"INVALID_REQUEST","搜索内容过长或页码无效。");
        String where="deleted_at IS "+(trash?"NOT ":"")+"NULL AND position(lower(?) in lower(content))>0";
        var result=new LinkedHashMap<String,Object>();
        result.put("captures",rows("SELECT * FROM captures WHERE "+where+" ORDER BY created_at DESC,id LIMIT 50 OFFSET ?",q,offset));
        result.put("capture_count",db.queryForObject("SELECT count(*) FROM captures WHERE "+where,Long.class,q));
        result.put("projects",rows("SELECT * FROM projects ORDER BY created_at DESC,id"));
        result.put("tasks",rows("SELECT * FROM tasks ORDER BY created_at DESC,id"));
        result.put("journals",rows("SELECT id,journal_date,revision,updated_at,left(body,180) AS preview FROM journals WHERE deleted_at IS NULL ORDER BY journal_date DESC"));
        result.put("cursor",db.queryForObject("SELECT value FROM change_clock WHERE id=1",Long.class));
        result.put("blocked_jobs",db.queryForObject("SELECT count(*) FROM jobs WHERE status='blocked'",Long.class));
        return result;
    }
    @GetMapping("/changes") Map<String,Object> changes(@RequestParam(defaultValue="0") long after) {
        if(after<0) throw new ApiException(400,"INVALID_REQUEST","游标无效。");
        var items=rows("SELECT * FROM changes WHERE cursor>? ORDER BY cursor LIMIT 100",after);
        return Map.of("items",items,"next_cursor",items.isEmpty()?after:items.get(items.size()-1).get("cursor"));
    }
    @GetMapping("/history/{type}/{id}") Map<String,Object> history(@PathVariable String type,@PathVariable UUID id) {
        if(!Set.of("capture","journal","daily_event","day_narrative_draft","task","project","source","collection","connector","candidate","finance_batch","finance_party","finance_review","finance_account","finance_source_account","finance_manual_record","record_link","memory_item","range_analysis","finance_ledger_event","finance_ledger_relation","understanding_candidate","understanding_settings","memory_candidate","association_candidate").contains(type)) throw new ApiException(400,"INVALID_REQUEST","对象类型无效。");
        var items=rows("SELECT revision,snapshot,created_at FROM revisions WHERE object_type=? AND object_id=? ORDER BY revision DESC",type,id);
        for(var item:items) item.put("snapshot",commands.decode(item.get("snapshot").toString()));
        return Map.of("items",items);
    }
    @GetMapping("/export") @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> export() {
        var result=new LinkedHashMap<String,Object>();
        result.put("format","djlife-local-export"); result.put("schema_version",27); result.put("exported_at",Instant.now().toString());
        for(String table:List.of("captures","projects","tasks","journals","day_analyses","day_narrative_drafts","range_analyses","daily_events","manual_activities","memory_items","memory_focus_notes","changes","revisions","operations","jobs","source_documents","collections","collection_categories","connector_state","record_candidates","finance_batches","finance_groups","finance_ledger_events","finance_ledger_relations","finance_manual_records","record_links","finance_parties","finance_reviews","finance_accounts","finance_source_accounts","intake_assets","intake_source_locations","intake_capture_references","collection_images","editor_assets","editor_asset_links","manictime_days","manictime_observations","steam_local_snapshots","steam_local_games")) result.put(table,rows("SELECT * FROM "+table));
        result.put("note","包含回收站、日记来源和历史修订；JSON用于开放数据导出，一键恢复尚未实现。");
        result.put("editor_record_links",rows("SELECT * FROM editor_record_links"));
        for(String table:List.of("understanding_settings","understanding_jobs","understanding_candidates","understanding_record_links","memory_understanding_candidates","understanding_chunks","understanding_associations","knowledge_archive_jobs"))result.put(table,rows("SELECT * FROM "+table));
        return result;
    }
}

