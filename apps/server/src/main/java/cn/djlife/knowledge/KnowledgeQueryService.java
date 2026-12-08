package cn.djlife.knowledge;

import cn.djlife.platform.ApiException;
import cn.djlife.memory.MemoryEvidence;
import cn.djlife.platform.CommandBus;
import cn.djlife.health.HealthService;
import com.fasterxml.jackson.databind.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Bounded SQL selection over authoritative tables; no materialized second fact store. */
@Service
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class KnowledgeQueryService implements KnowledgeAccess {
    private record Source(String table,String id,String date,String title,String body,String version,String available,String basis,String evidence,String history) {}
    private static final Map<String,Source> SOURCES=new LinkedHashMap<>();
    static {
        put("capture","captures","id::text","occurred_on","''",richTextSearch("content"),"revision::text","deleted_at IS NULL","date_basis","source_text","capture");
        put("journal","journals","id::text","journal_date","''",richTextSearch("body"),"revision::text","deleted_at IS NULL","'journal_date'","source_text","journal");
        put("source","source_documents","id::text","document_date","title","body","revision::text","present","'filename_date'","source_text","source");
        put("daily_event","daily_events","id::text","event_date","title","body","revision::text","deleted_at IS NULL","'event_date'","user_fact","event");
        put("finance_manual_record","finance_manual_records","id::text","event_date","title","note","revision::text","deleted_at IS NULL","'event_date'","manual_finance","finance_manual_record");
        put("finance_ledger_event","finance_ledger_events","id::text","event_date","title","category","revision::text","active","'event_date'","ledger_fact","finance_ledger_event");
        put("collection","collections","id::text","occurred_on","title","notes","revision::text","deleted_at IS NULL","'occurred_on'","registered_item","collection");
        put("memory","memory_items","id::text","NULL::date","claim","claim","revision::text","status='active'","'unknown'","human_confirmed_claim","memory_item");
        put("project","projects","id::text","coalesce(start_date, (created_at AT TIME ZONE 'Asia/Shanghai')::date)","title","description","revision::text","status<>'archived'","'project_start_date'","project","project");
        put("task","tasks","id::text","planned_date","title","notes","revision::text","true","'planned_date'","task_plan","task");
        put("manual_activity","manual_activities","id::text","activity_date","name","coalesce(note,'')","revision::text","deleted_at IS NULL","'activity_date'","manual_activity","manual_activity");
        put("source_file","intake_source_locations","id::text","(source_created_at AT TIME ZONE 'Asia/Shanghai')::date","relative_path","batch||' '||relative_path","md5(asset_sha256||relative_path||coalesce(source_created_at::text,'')||file_modified_at::text)","true","'file_created_at'","file_metadata",null);
        put("manictime","manictime_days","activity_date::text","activity_date","'ManicTime 前台观测'","source_id||' '||coalesce((SELECT string_agg(DISTINCT o.application,' ' ORDER BY o.application) FROM manictime_observations o WHERE o.activity_date=manictime_days.activity_date),'')","md5(digest||coalesce((SELECT string_agg(row_to_json(o)::text,'' ORDER BY report_id,hour_local,common_id) FROM manictime_observations o WHERE o.activity_date=manictime_days.activity_date),''))","true","'observation_day'","foreground_observation",null);
        put("manictime_app","manictime_app_days","id","activity_date","title","body","version","true","'observation_day'","foreground_observation",null);
        put("steam","steam_local_games g JOIN (SELECT * FROM steam_local_snapshots WHERE account_name IN ('zijiang666','bigorange')) s ON s.id=g.snapshot_id","snapshot_id::text||':'||appid::text","(observed_at AT TIME ZONE 'Asia/Shanghai')::date","name","account_name","md5(to_jsonb(g)::text||to_jsonb(s)::text)","true","'snapshot_observed_at'","steam_snapshot",null);
        put("health_day","health_knowledge_days","id","observed_date","title","body","version","true","'device_observed_date'","device_health_summary",null);
    }
    private static void put(String type,String table,String id,String date,String title,String body,String version,String available,String basis,String evidence,String history) { SOURCES.put(type,new Source(table,id,date,title,body,version,available,basis,evidence,history)); }
    private static String richTextSearch(String original) {
        // Include rich-document text nodes even when the legacy Markdown projection differs.
        return original+"||' '||coalesce((SELECT string_agg(v.text_value#>>'{}',' ') FROM jsonb_path_query(coalesce(content_doc,'{}'::jsonb),'$.**.text') AS v(text_value)),'')";
    }
    private static String markdownSearchProjection(String sqlValue) {
        // CommonMark escapes only ASCII punctuation: !-/, :-@, [-`, {-~.
        // chr(92) makes SQL independent of standard_conforming_strings configuration.
        return "regexp_replace("+sqlValue+",chr(92)||chr(92)||'([!-/:-@'||chr(92)||'[-`{-~])',chr(92)||'1','g')";
    }
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final MemoryEvidence memoryEvidence;
    private final KnowledgeRelations relations;
    private final HealthService health;
    public KnowledgeQueryService(JdbcTemplate db,ObjectMapper json,MemoryEvidence memoryEvidence,HealthService health) { this.db=db;this.json=json;this.memoryEvidence=memoryEvidence;this.health=health;this.relations=new KnowledgeRelations(db,json,this::relationEndpoint,memoryEvidence); }
    private List<Map<String,Object>> rows(String sql,Object... args) { return db.queryForList(sql,args).stream().map(CommandBus::normalize).toList(); }
    private Source source(String type) { var s=SOURCES.get(type);if(s==null)throw fail(400,"KNOWLEDGE_TYPE_UNSUPPORTED","不支持的资料类型。");return s; }
    private static ApiException fail(int status,String code,String message) { return new ApiException(status,code,message); }
    private static int bound(Integer value,int fallback,int low,int high) { int n=value==null?fallback:value;if(n<low||n>high)throw fail(400,"KNOWLEDGE_LIMIT","读取范围超限。");return n; }
    private String encoded(Object value) { try{return json.writeValueAsString(value);}catch(Exception ex){throw new IllegalStateException(ex);} }
    private Map<String,Object> decode(String value) { try{return json.readerFor(new com.fasterxml.jackson.core.type.TypeReference<LinkedHashMap<String,Object>>(){}).with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readValue(value);}catch(Exception ex){throw fail(400,"KNOWLEDGE_INVALID_INPUT","无效的资料请求。");} }
    private static String hash(String value) { try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(Exception ex){throw new IllegalStateException(ex);} }
    private String union(List<String> types) {
        var parts=new ArrayList<String>();
        for(String type:types) {var s=source(type);parts.add("SELECT '"+type+"' AS type,"+s.id+" AS id,"+s.date+" AS day,"+s.title+" AS title,"+s.body+" AS body,"+s.version+" AS version,("+s.available+") AS available,"+s.basis+" AS basis FROM "+s.table);}
        return String.join(" UNION ALL ",parts);
    }
    private static String aggregateGuard(String from,String where){return "(SELECT md5(coalesce(string_agg(h,'' ORDER BY h),'')) FROM (SELECT md5(to_jsonb(l)::text) AS h FROM "+from+" l WHERE "+where+") guard_rows)";}
    private String relationGuard(String type,String id){var parts=new ArrayList<String>();
        if(type.equals("capture")||type.equals("journal")){parts.add(aggregateGuard("editor_record_links","l.record_type='"+type+"' AND l.record_id::text="+id));parts.add(aggregateGuard("editor_asset_links","l.type='"+type+"' AND l.record_id::text="+id));parts.add(aggregateGuard("understanding_record_links","l.source_type='"+type+"' AND l.source_id::text="+id));}
        if(Set.of("capture","journal","project","task","finance_manual_record","finance_ledger_event","collection").contains(type))parts.add(aggregateGuard("understanding_associations",type.equals("capture")||type.equals("journal")?"l.job_id IN (SELECT j.id FROM understanding_jobs j WHERE j.source_type='"+type+"' AND j.source_id::text="+id+")":"(coalesce(l.bound_target_type,l.target_type)='"+type+"' AND coalesce(l.bound_target_id,l.target_id)::text="+id+")"));
        if(type.equals("memory"))parts.add(aggregateGuard("memory_understanding_candidates","(l.accepted_memory_id::text="+id+" OR l.replaces_memory_id::text="+id+") AND l.status='accepted'"));
        if(type.equals("daily_event"))parts.add(aggregateGuard("record_links","l.left_id::text="+id));if(type.equals("finance_manual_record"))parts.add(aggregateGuard("record_links","l.right_id::text="+id));
        if(type.equals("capture"))parts.add(aggregateGuard("intake_capture_references","l.capture_id::text="+id));
        return parts.isEmpty()?"''":String.join("||",parts);
    }
    /** Scalar identities/fingerprints only: no whole corpus prose is loaded into Java. */
    String semanticCatalogSql(List<String> requested){var parts=new ArrayList<String>();for(String type:requested){var s=source(type);String id=type.equals("steam")?s.id:s.table+"."+s.id;String payload=type.equals("steam")?"to_jsonb(g)::text||to_jsonb(s)::text":"to_jsonb("+s.table+")::text";parts.add("SELECT '"+type+"' AS type,"+s.id+" AS id,"+s.version+" AS version,"+s.date+" AS day,("+s.available+") AS available,md5("+payload+"||("+s.version+")||"+relationGuard(type,id)+") AS source_hash FROM "+s.table);}return String.join(" UNION ALL ",parts);}
    List<String> semanticTypes(){return new ArrayList<>(SOURCES.keySet());}
    public List<Map<String,Object>> semanticInventory(String afterType,String afterId,int limit){
        var keys=rows("SELECT type,id FROM ("+union(semanticTypes())+") k WHERE (type,id)>(?,?) ORDER BY type,id LIMIT ?",afterType,afterId,limit);var grouped=new LinkedHashMap<String,List<String>>();for(var key:keys)grouped.computeIfAbsent(key.get("type").toString(),ignored->new ArrayList<>()).add(key.get("id").toString());var result=new ArrayList<Map<String,Object>>();
        for(var group:grouped.entrySet())result.addAll(rows("SELECT * FROM ("+semanticCatalogSql(List.of(group.getKey()))+") k WHERE id IN ("+String.join(",",Collections.nCopies(group.getValue().size(),"?"))+")",group.getValue().toArray()));result.sort(Comparator.comparing((Map<String,Object> row)->row.get("type").toString()).thenComparing(row->row.get("id").toString()));return result;
    }
    public Map<String,Object> semanticIdentity(String type,String id){var result=rows("SELECT * FROM ("+semanticCatalogSql(List.of(type))+") k WHERE id=?",id);return result.isEmpty()?null:result.get(0);}
    public String semanticSnapshot(){return snapshot();}
    public Map<String,Object> semanticDocument(String type,String id,String expectedVersion){
        var row=load(type,id);if(!version(type,row).equals(expectedVersion))throw fail(409,"KNOWLEDGE_CURSOR_STALE","资料已变化，等待索引更新。");var first=identity(type,id,row);var result=new LinkedHashMap<String,Object>();result.put("title",first.get("title"));String text=body(type,row);
        if(type.equals("steam")||type.equals("source_file"))text="";
        if(type.equals("manictime")){text="";row=new LinkedHashMap<>(row);row.put("applications",rows("SELECT application,sum(seconds)::bigint AS seconds FROM manictime_observations WHERE activity_date::text=? GROUP BY application ORDER BY application",id));}
        if(type.equals("manictime_app"))text=manicTimeSummary(row);
        result.put("text",text);var fields=new LinkedHashMap<String,Object>();for(String key:List.of("title","name","kind","status","event_date","occurred_on","activity_date","planned_date","start_date","end_date","completed_at","amount","category","origin","total_seconds","applications","account_name","appid","playtime_forever_minutes","last_played_at","observed_at","relative_path","batch","source_created_at"))if(row.get(key)!=null)fields.put(key,row.get(key));
        if(type.equals("health_day"))fields.putAll(row);
        if(type.equals("manictime_app"))for(String key:List.of("common_id","seconds","total_day_seconds","source_id","source_version"))fields.put(key,row.get(key));
        result.put("fields",fields);result.put("field_scope",Set.of("manictime","manictime_app","steam","health_day").contains(type)?"observation_summary":type.equals("source_file")?"file_metadata":"structured_fields");return result;
    }
    /** Full-row DB digests detect edits/deletes and importers that do not use change_clock.
     * O(indexed data size), but only scalar hashes leave SQL; pages never load all records into Java. */
    private final ThreadLocal<String> archiveSnapshot=new ThreadLocal<>();
    public void beginArchiveSnapshot(){if(archiveSnapshot.get()!=null)throw new IllegalStateException("nested archive snapshot");archiveSnapshot.set(snapshot());}
    public void endArchiveSnapshot(){archiveSnapshot.remove();}
    private String snapshot() {
        String cached=archiveSnapshot.get();if(cached!=null)return cached;
        var tables=new LinkedHashSet<String>();for(var s:SOURCES.values())if(!s.table.contains(" JOIN "))tables.add(s.table);
        tables.addAll(List.of("steam_local_snapshots","steam_local_games","manictime_observations","editor_record_links","understanding_record_links","understanding_associations","record_links","revisions","editor_asset_links","intake_assets","intake_source_locations","intake_capture_references"));
        // Query semantics also belong to the snapshot: a release must not reuse
        // a cursor whose membership was computed with a different projection.
        var digest=new StringBuilder("memory_evidence_v1").append(SOURCES.toString()).append(markdownSearchProjection("body"));
        for(String table:tables)digest.append(table).append(db.queryForObject("SELECT md5(coalesce(string_agg(h,'' ORDER BY h),'')) FROM (SELECT md5(row_to_json(t)::text) h FROM "+table+" t) d",String.class));
        digest.append(db.queryForObject("SELECT md5(coalesce(string_agg(h,'' ORDER BY h),'')) FROM (SELECT md5(row_to_json(t)::text) h FROM (SELECT * FROM memory_understanding_candidates WHERE status='accepted') t) d",String.class));
        digest.append(db.queryForObject("SELECT md5(coalesce(string_agg(h,'' ORDER BY h),'')) FROM (SELECT md5(row_to_json(t)::text) h FROM (SELECT id,name,mime_type,size,kind,sha256 FROM editor_assets) t) d",String.class));
        return hash(digest.toString());
    }
    public Map<String,Object> capabilities() {
        var types=new ArrayList<Map<String,Object>>();
        for(var entry:SOURCES.entrySet()) {var counts=rows("SELECT count(*) AS count,count(*) FILTER(WHERE available) AS available_count FROM ("+union(List.of(entry.getKey()))+") k").get(0);var item=new LinkedHashMap<>(counts);item.put("type",entry.getKey());item.put("label",entry.getKey());item.put("supported",true);item.put("coverage","persisted_index");types.add(item);}
        var result=new LinkedHashMap<String,Object>();result.put("schema_version",1);result.put("mode","local_read_only");result.put("types",types);result.put("unsupported",List.of("unindexed_files","file_ocr","offline_archive","raw_finance_consumption","portable_archive_health_day"));result.put("snapshot_cost","full_row_database_digest");result.put("relations",Map.of("supported",true,"scope","current_explicit_links","history","unavailable","max_limit",50));return result;
    }
    public Map<String,Object> relations(KnowledgeAccess.Relations input){
        if(input==null||input.anchor()==null)throw fail(400,"KNOWLEDGE_INVALID_INPUT","缺少关系起点。");
        source(input.anchor().type());if(input.types()!=null)input.types().forEach(this::source);
        if(input.anchor().version()!=null&&input.anchor().version().isBlank())throw fail(400,"KNOWLEDGE_INVALID_INPUT","固定版本不可为空。");
        return relations.page(input);
    }
    /** Current metadata and a genuinely retained pinned version, without recursive read/relations calls. */
    private Map<String,Object> relationEndpoint(String type,String id,String pinned){
        source(type);Map<String,Object> current=null;try{current=load(type,id);}catch(ApiException e){if(e.status!=404)throw e;}
        String currentVersion=current==null?null:version(type,current),selected=pinned==null?currentVersion:pinned;
        Map<String,Object> snapshot=current;boolean historical=current!=null&&!Objects.equals(selected,currentVersion);
        if(historical){snapshot=null;var schema=source(type);if(schema.history!=null){var retained=rows("SELECT snapshot FROM revisions WHERE object_type=? AND object_id::text=? AND revision::text=?",schema.history,id,selected);if(retained.size()==1)snapshot=decode(retained.get(0).get("snapshot").toString());}}
        var result=new LinkedHashMap<String,Object>();var reference=new LinkedHashMap<String,Object>();reference.put("type",type);reference.put("id",id);reference.put("version",selected);result.put("reference",reference);
        result.put("current_reference",current==null?null:Map.of("type",type,"id",id,"version",currentVersion));result.put("current_available",current!=null&&available(type,current));result.put("version_current",current!=null&&Objects.equals(selected,currentVersion));result.put("version_basis",pinned==null?"current_lookup":"recorded");result.put("recorded_version",pinned);
        if(snapshot!=null){var item=identity(type,id,snapshot,historical);for(String field:List.of("title","date","date_basis"))result.put(field,item.get(field));result.put("available",current!=null&&available(type,current)&&available(type,snapshot));result.put("source_review_state",historical?"needs_review":item.get("source_review_state"));}
        else{result.put("title",historical?"历史版本未留存":"资料不可用");result.put("date",null);result.put("date_basis","unknown");result.put("available",false);result.put("source_review_state","unavailable");}
        result.put("_current_content_hash",current==null?null:hash(body(type,current)));result.put("_guard",hash(encoded(Arrays.asList(current,snapshot))));return result;
    }
    public long[] archiveEdges(Set<String> selectedIdentities,Set<String> selectedVersions,java.util.function.Consumer<Map<String,Object>> consumer){return relations.export(selectedIdentities,selectedVersions,consumer);}
    public Map<String,Object> relatedWork(String text) {
        if(text==null || text.length()>24000)throw fail(400,"KNOWLEDGE_LIMIT","关联检索输入最多24000字符。");
        String scoreSql="CASE WHEN length(needle)>=2 AND position(needle in haystack)>0 AND (left(needle,1)!~'[a-z0-9]' OR position(needle in haystack)=1 OR substr(haystack,position(needle in haystack)-1,1)!~'[a-z0-9]') AND (right(needle,1)!~'[a-z0-9]' OR substr(haystack,position(needle in haystack)+length(needle),1)!~'[a-z0-9]') THEN 1000 ELSE 0 END + "
            +"(SELECT count(*) FROM generate_series(1,greatest(length(title)-1,0)) n WHERE position(lower(substr(title,n,2)) in lower(?))>0)";
        String projectSql="WITH prepared AS (SELECT id,title,status,start_date,end_date,left(description,120) AS summary,revision,updated_at,regexp_replace(lower(title),'[[:space:]]+','','g') AS needle,regexp_replace(lower(?),'[[:space:]]+','','g') AS haystack FROM projects WHERE status IN ('active','paused','completed')) "
            +"SELECT 'project' AS type,id::text AS id,title,status,start_date,end_date,summary,revision::text AS version,("+scoreSql+") AS score FROM prepared ORDER BY score DESC,(status='active') DESC,(status='paused') DESC,updated_at DESC,id LIMIT 31";
        String taskSql="WITH prepared AS (SELECT t.id,t.title,t.status,t.project_id,t.planned_date,t.revision,t.updated_at,p.status AS project_status,regexp_replace(lower(t.title),'[[:space:]]+','','g') AS needle,regexp_replace(lower(?),'[[:space:]]+','','g') AS haystack FROM tasks t LEFT JOIN projects p ON p.id=t.project_id WHERE t.status IN ('todo','doing')), "
            +"scored AS (SELECT 'task' AS type,id::text AS id,title,status,project_id::text AS project_id,planned_date,revision::text AS version,project_status,updated_at,("+scoreSql.replace("length(title)","length(prepared.title)").replace("substr(title","substr(prepared.title")+") AS score FROM prepared) "
            +"SELECT type,id,title,status,project_id,planned_date,version,score FROM scored WHERE score>0 OR project_status='active' ORDER BY score DESC,planned_date ASC NULLS LAST,updated_at DESC,id LIMIT 26";
        var projectRows=rows(projectSql,text,text);
        var taskRows=rows(taskSql,text,text);
        boolean partial=projectRows.size()>30||taskRows.size()>25;
        int omitted=(projectRows.size()>30?1:0)+(taskRows.size()>25?1:0);
        var combined=new ArrayList<Map<String,Object>>(projectRows.subList(0,Math.min(30,projectRows.size())));
        combined.addAll(taskRows.subList(0,Math.min(25,taskRows.size())));
        combined.sort(Comparator.comparingLong((Map<String,Object> row)->((Number)row.get("score")).longValue()).reversed().thenComparingInt(row->"project".equals(row.get("type"))?0:1));
        if(combined.size()>45){partial=true;omitted+=combined.size()-45;}
        var items=new ArrayList<Map<String,Object>>();int used=0;
        for(var item:combined.subList(0,Math.min(45,combined.size()))) {int cost=encoded(item).length();if(used+cost>12000){partial=true;omitted++;continue;}used+=cost;items.add(item);}
        return Map.of("items",items,"partial",partial,"omitted_at_least",omitted,"limit",45,"budget_chars",12000,"coverage","all non-archived projects and relevant tasks");
    }
    public Map<String,Object> query(Query input) {
        if(input==null)throw fail(400,"KNOWLEDGE_INVALID_INPUT","缺少查询。");
        String q=input.q()==null?"":input.q().strip();if(q.length()>200)throw fail(400,"KNOWLEDGE_LIMIT","关键词最多200字符。");
        if(input.from()!=null&&input.to()!=null&&input.from().isAfter(input.to()))throw fail(400,"INVALID_DATE_RANGE","日期范围无效。");
        var types=input.types()==null||input.types().isEmpty()?new ArrayList<>(SOURCES.keySet()):new ArrayList<>(new TreeSet<>(input.types()));types.forEach(this::source);
        int limit=bound(input.limit(),20,1,50),budget=bound(input.budget_chars(),12000,256,50000),offset=0;
        boolean includeUndated=!Boolean.FALSE.equals(input.include_undated());
        String filter=hash(encoded(Arrays.asList(q,types,input.from(),input.to(),includeUndated,Boolean.TRUE.equals(input.include_unavailable())))),asOf=snapshot();
        if(input.cursor()!=null) {Map<String,Object> cursor;try{cursor=decode(new String(Base64.getUrlDecoder().decode(input.cursor()),StandardCharsets.UTF_8));}catch(Exception ex){throw fail(400,"KNOWLEDGE_INVALID_CURSOR","游标无效。");}
            if(!filter.equals(cursor.get("filter")))throw fail(400,"KNOWLEDGE_INVALID_CURSOR","游标与筛选不一致。");
            if(!asOf.equals(cursor.get("as_of")))throw fail(409,"KNOWLEDGE_CURSOR_STALE","资料已变化，请重新查询。");
            try{offset=Integer.parseInt(cursor.get("offset").toString());if(offset<0)throw new IllegalArgumentException();}catch(Exception ex){throw fail(400,"KNOWLEDGE_INVALID_CURSOR","游标无效。");}}
        var args=new ArrayList<Object>();String where=" WHERE true";
        if(!Boolean.TRUE.equals(input.include_unavailable()))where+=" AND available";
        if(!includeUndated)where+=" AND day IS NOT NULL";
        if(!q.isEmpty()){where+=" AND (position(lower(?) in lower(title||' '||body))>0 OR position(lower(?) in lower("+markdownSearchProjection("title||' '||body")+"))>0)";args.add(q);args.add(q);}
        if(input.from()!=null){where+=" AND (day>=?"+(includeUndated?" OR day IS NULL":"")+")";args.add(input.from());}
        if(input.to()!=null){where+=" AND (day<=?"+(includeUndated?" OR day IS NULL":"")+")";args.add(input.to());}
        String selection=" FROM ("+union(types)+") k"+where;
        var counts=new LinkedHashMap<String,Object>();long total=0;for(var row:rows("SELECT type,count(*) n"+selection+" GROUP BY type",args.toArray())){counts.put(row.get("type").toString(),row.get("n"));total+=((Number)row.get("n")).longValue();}
        var pageArgs=new ArrayList<>(args);pageArgs.add(limit);pageArgs.add(offset);
        var page=rows("SELECT type,id,day,version"+selection+" ORDER BY day DESC NULLS LAST,type,id LIMIT ? OFFSET ?",pageArgs.toArray());
        var items=new ArrayList<Map<String,Object>>();int used=0,consumed=0;
        for(var row:page) {var item=identity(row.get("type").toString(),row.get("id").toString(),load(row.get("type").toString(),row.get("id").toString()));String excerpt=Objects.toString(item.get("excerpt"),"");int remaining=Math.max(0,budget-used);
            if(remaining==0&&!items.isEmpty())break;String snippet=UnicodeSlices.prefix(excerpt,remaining);int keep=snippet.length();item.put("excerpt",snippet);item.put("truncated",Boolean.TRUE.equals(item.get("truncated"))||keep<excerpt.length());items.add(item);used+=keep;consumed++;}
        int next=offset+consumed;boolean more=next<total;var result=new LinkedHashMap<String,Object>();result.put("as_of",asOf);result.put("items",items);result.put("total",total);result.put("counts",counts);result.put("has_more",more);result.put("next_cursor",more?Base64.getUrlEncoder().withoutPadding().encodeToString(encoded(Map.of("filter",filter,"as_of",asOf,"offset",next)).getBytes(StandardCharsets.UTF_8)):null);result.put("omitted_budget",page.size()-consumed);result.put("coverage",Map.of("scope","persisted_index","match","case-insensitive substring","budget_scope","excerpt_characters"));return result;
    }
    private Map<String,Object> load(String type,String id) {
        var s=source(type);String select=type.equals("steam")?"to_jsonb(g)||to_jsonb(s)||jsonb_build_object('id',snapshot_id::text||':'||appid::text)":"to_jsonb(t)";
        String from=type.equals("steam")||type.equals("manictime")?s.table:s.table+" t";
        if(type.equals("manictime"))select="to_jsonb(manictime_days)";
        var result=rows("SELECT ("+select+")::text AS data,"+s.version+" AS knowledge_version FROM "+from+" WHERE "+s.id+"=?",id);
        if(result.isEmpty()){if(type.equals("health_day"))health.knowledgeDay(java.time.LocalDate.parse(id));throw fail(404,"KNOWLEDGE_NOT_FOUND","资料不存在。");}var data=decode(result.get(0).get("data").toString());if(Set.of("steam","manictime","manictime_app","source_file","health_day").contains(type))data.put("_knowledge_version",result.get(0).get("knowledge_version"));
        if(type.equals("health_day")){var detail=health.knowledgeDay(java.time.LocalDate.parse(id));data.putAll(detail);data.put("body",healthSummary(detail));}
        if(type.equals("source_file")){data.put("bytes",db.queryForObject("SELECT bytes FROM intake_assets WHERE sha256=?",Long.class,data.get("asset_sha256")));data.put("read_url","/api/v1/intake/sources/"+id+"/download");data.put("file_availability","not_checked");}
        return data;
    }
    private static String body(String type,Map<String,Object> row) {return Objects.toString(row.get(switch(type){case "capture"->"content";case "source","journal","daily_event","health_day","manictime_app"->"body";case "collection","task"->"notes";case "memory"->"claim";case "project"->"description";case "manual_activity","finance_manual_record"->"note";default->"title";}),"");}
    private static String manicTimeSummary(Map<String,Object> row){return Objects.toString(row.get("title"),"应用")+" 于 "+row.get("activity_date")+" 前台观测 "+row.get("seconds")+" 秒；当日全部应用前台观测 "+row.get("total_day_seconds")+" 秒；来源 "+row.get("source_id")+"，版本 "+row.get("source_version")+"。不是注意力、人工活动或游戏时长。";}
    private static String version(String type,Map<String,Object> row){return Objects.toString(row.get(Set.of("steam","manictime","manictime_app","source_file","health_day").contains(type)?"_knowledge_version":"revision"),"").strip();}
    @SuppressWarnings("unchecked") private static String healthSummary(Map<String,Object> row){
        var lines=new ArrayList<String>();
        if(row.get("activity") instanceof Map<?,?> activity){var values=new ArrayList<String>();addHealthValue(values,"步数",activity.get("steps"),"步");addHealthValue(values,"距离",activity.get("distance_m"),"米");addHealthValue(values,"步行卡路里",activity.get("step_calories_kcal"),"千卡");addHealthValue(values,"设备卡路里",activity.get("device_calories_kcal"),"千卡");if(!values.isEmpty())lines.add("活动："+String.join("，",values));}
        if(row.get("sleep") instanceof Map<?,?> sleep){var values=new ArrayList<String>();addHealthValue(values,"总睡眠",sleep.get("total_asleep_minutes"),"分钟");if(sleep.get("sessions") instanceof List<?> sessions)for(Object value:sessions)if(value instanceof Map<?,?> session){var part=new ArrayList<String>();if(session.get("start_at")!=null&&session.get("end_at")!=null)part.add("时段 "+session.get("start_at")+" 至 "+session.get("end_at"));addHealthValue(part,"持续",session.get("duration_minutes"),"分钟");addHealthValue(part,"睡着",session.get("time_asleep_minutes"),"分钟");addHealthValue(part,"清醒",session.get("time_awake_minutes"),"分钟");addHealthValue(part,"评分",session.get("sleep_score"),"");if(Boolean.TRUE.equals(session.get("is_nap")))part.add("小睡");if(!part.isEmpty())values.add(String.join("，",part));}if(!values.isEmpty())lines.add("睡眠："+String.join("；",values));}
        if(row.get("heart_rate") instanceof Map<?,?> heart){var values=new ArrayList<String>();addHealthValue(values,"样本",heart.get("sample_count"),"个");addHealthValue(values,"平均",heart.get("avg_bpm"),"次/分");addHealthValue(values,"最低",heart.get("min_bpm"),"次/分");addHealthValue(values,"最高",heart.get("max_bpm"),"次/分");addHealthValue(values,"静息",heart.get("resting_bpm"),"次/分");if(!values.isEmpty())lines.add("心率："+String.join("，",values));}
        if(row.get("spo2") instanceof Map<?,?> oxygen){var values=new ArrayList<String>();addHealthValue(values,"样本",oxygen.get("sample_count"),"个");addHealthValue(values,"平均",oxygen.get("avg_pct"),"%");addHealthValue(values,"最低",oxygen.get("min_pct"),"%");addHealthValue(values,"最高",oxygen.get("max_pct"),"%");if(!values.isEmpty())lines.add("血氧观测："+String.join("，",values));}
        if(row.get("stress") instanceof Map<?,?> stress){var values=new ArrayList<String>();addHealthValue(values,"样本",stress.get("sample_count"),"个");addHealthValue(values,"平均分",stress.get("avg_score"),"");addHealthValue(values,"最低分",stress.get("min_score"),"");addHealthValue(values,"最高分",stress.get("max_score"),"");if(!values.isEmpty())lines.add("设备压力分数："+String.join("，",values));}
        if(row.get("workouts") instanceof Map<?,?> workouts){var values=new ArrayList<String>();addHealthValue(values,"专项运动",workouts.get("session_count"),"次");addHealthValue(values,"来源时长",workouts.get("total_duration_minutes"),"分钟");addHealthValue(values,"距离",workouts.get("distance_m"),"米");addHealthValue(values,"来源热量",workouts.get("calories_kcal"),"千卡");if(workouts.get("sessions") instanceof List<?> sessions)for(Object value:sessions)if(value instanceof Map<?,?> session){var part=new ArrayList<String>();if(session.get("activity_type")!=null)part.add("类型 "+session.get("activity_type"));if(session.get("start_at")!=null&&session.get("end_at")!=null)part.add("时段 "+session.get("start_at")+" 至 "+session.get("end_at"));addHealthValue(part,"来源时长",session.get("duration_minutes"),"分钟");addHealthValue(part,"平均心率",session.get("avg_heart_rate_bpm"),"次/分");addHealthValue(part,"最高心率",session.get("max_heart_rate_bpm"),"次/分");if(!part.isEmpty())values.add(String.join("，",part));}if(Boolean.TRUE.equals(workouts.get("sessions_truncated")))values.add("仅列出前10次运动");if(!values.isEmpty())lines.add("专项运动："+String.join("；",values));}
        return "设备健康日摘要（"+row.get("date")+"，Asia/Shanghai）；不是疾病诊断，缺失不补零。"+(lines.isEmpty()?"":" "+String.join(" ",lines));
    }
    private static void addHealthValue(List<String> target,String label,Object value,String unit){if(value!=null)target.add(label+" "+value+unit);}
    private static boolean available(String type,Map<String,Object> row) {if(row.get("deleted_at")!=null)return false;return switch(type){case "source"->Boolean.TRUE.equals(row.get("present"));case "finance_ledger_event"->Boolean.TRUE.equals(row.get("active"));case "memory"->"active".equals(row.get("status"));case "project"->!"archived".equals(row.get("status"));default->true;};}
    private Map<String,Object> identity(String type,String id,Map<String,Object> row) {return identity(type,id,row,false);}
    private Map<String,Object> identity(String type,String id,Map<String,Object> row,boolean historical) {
        var s=source(type);String raw=body(type,row),fallback=Objects.toString(row.get(type.equals("manual_activity")||type.equals("steam")?"name":"title"),"");if(type.equals("capture")||type.equals("journal"))fallback="";
        JsonNode doc=row.get("content_doc")==null?null:json.valueToTree(row.get("content_doc"));var display=HumanRecordText.display(raw,doc,fallback);
        // A heading in an item's notes is not the name of that item. Text records
        // use their document heading; structured objects keep their own name.
        if(!Set.of("capture","journal","source").contains(type)&&!fallback.isBlank())
            display=new HumanRecordText.Display(UnicodeSlices.prefix(fallback,120),display.body());
        if(type.equals("manictime"))display=new HumanRecordText.Display("应用前台 · "+row.get("activity_date"),"前台观测 "+row.get("total_seconds")+" 秒；不是注意力或人工确认活动。");
        if(type.equals("manictime_app"))display=new HumanRecordText.Display(Objects.toString(row.get("title"),"应用前台观测"),manicTimeSummary(row));
        if(type.equals("steam"))display=new HumanRecordText.Display(Objects.toString(row.get("name"),"Steam"),"账户 "+row.get("account_name")+"；累计分钟 "+Objects.toString(row.get("playtime_forever_minutes"),"未知")+"；最近线索 "+Objects.toString(row.get("last_played_at"),"未知")+"；不是每日时长。");
        if(type.equals("source_file"))display=new HumanRecordText.Display(row.get("relative_path").toString(),"原文件登记；批次 "+row.get("batch")+"；"+row.get("bytes")+" 字节；正文/OCR未索引。");
        if(type.equals("health_day"))display=new HumanRecordText.Display("健康设备日摘要 · "+id,body(type,row));
        String dateField=switch(type){case "capture","collection"->"occurred_on";case "journal"->"journal_date";case "source"->"document_date";case "manual_activity","manictime","manictime_app"->"activity_date";case "health_day"->"date";case "task"->"planned_date";case "project"->"start_date";default->"event_date";};
        Object date=row.get(dateField);if(type.equals("steam"))date=java.time.OffsetDateTime.parse(row.get("observed_at").toString()).atZoneSameInstant(java.time.ZoneId.of("Asia/Shanghai")).toLocalDate().toString();
        if(type.equals("project")&&date==null&&row.get("created_at")!=null)date=java.time.OffsetDateTime.parse(row.get("created_at").toString()).atZoneSameInstant(java.time.ZoneId.of("Asia/Shanghai")).toLocalDate().toString();
        if(type.equals("source_file")&&row.get("source_created_at")!=null)date=java.time.OffsetDateTime.parse(row.get("source_created_at").toString()).atZoneSameInstant(java.time.ZoneId.of("Asia/Shanghai")).toLocalDate().toString();
        String v=version(type,row);var result=new LinkedHashMap<String,Object>();result.put("type",type);result.put("id",id);result.put("version",v);result.put("reference",Map.of("type",type,"id",id,"version",v));result.put("title",UnicodeSlices.prefix(display.title(),120));result.put("excerpt",UnicodeSlices.prefix(display.body(),500));result.put("date",date);result.put("date_basis",date==null?"unknown":type.equals("capture")?Objects.toString(row.get("date_basis"),"unknown"):s.basis.replace("'",""));result.put("available",available(type,row));result.put("evidence_class",type.equals("memory")&&"automatic".equals(row.get("origin"))?("inferred".equals(row.get("basis"))?"system_derived_claim":"system_extracted_claim"):s.evidence);result.put("content_hash",hash(raw));result.put("source_review_state",type.equals("memory")?null:review(type,row));result.put("source_locator",Map.of("table",s.table,"id",id));result.put("truncated",display.body().length()>500);if(type.equals("memory"))result.putAll(memoryEvidence.summary(row,historical));return result;
    }
    private String review(String type,Map<String,Object> row) {
        if(type.equals("memory"))return memoryEvidence.summary(row,false).get("source_review_state").toString();
        // Connector identifiers (for example ManicTime source_id) are not record UUIDs.
        if(!type.equals("memory")&&!type.equals("daily_event"))return "current";
        String upstream=Objects.toString(row.get("source_type"),"");Object id=row.get("source_id"),rev=row.get("source_revision");
        if(type.equals("daily_event")){upstream=row.get("source_journal_id")!=null?"journal":"capture";id=row.get(upstream.equals("journal")?"source_journal_id":"source_capture_id");rev=row.get(upstream.equals("journal")?"source_journal_revision":"source_capture_revision");}
        if(id==null)return "current";
        if(!SOURCES.containsKey(upstream))return "unknown";
        try {
            var source=load(upstream,id.toString());
            if(!available(upstream,source))return "unavailable";
            if(type.equals("memory")&&upstream.equals("daily_event")) {
                String eventReview=review("daily_event",source);
                if(eventReview.equals("unavailable"))return "unavailable";
                if(!eventReview.equals("current"))return "needs_review";
            }
            return rev==null?"unknown":version(upstream,source).equals(rev.toString())?"current":"needs_review";
        }catch(ApiException ex){return "unavailable";}
    }
    public Map<String,Object> versions(Reference reference){
        if(reference==null||reference.id()==null)throw fail(400,"KNOWLEDGE_INVALID_INPUT","缺少资料身份。");var config=source(reference.type());var current=load(reference.type(),reference.id());var items=new ArrayList<Map<String,Object>>();
        if(config.history!=null)for(var row:rows("SELECT revision::text AS version,created_at FROM revisions WHERE object_type=? AND object_id::text=? ORDER BY revision DESC LIMIT 21",config.history,reference.id()))items.add(row);
        boolean more=items.size()>20;if(more)items.remove(20);return Map.of("current_reference",Map.of("type",reference.type(),"id",reference.id(),"version",version(reference.type(),current)),"items",items,"has_more",more,"coverage","retained_revisions_only");
    }
    public Map<String,Object> read(Read input) {var item=readItem(input);return Map.of("item",item,"as_of",hash(encoded(item)),"as_of_scope","selected_read");}
    private Map<String,Object> readItem(Read input) {
        if(input==null||input.id()==null)throw fail(400,"KNOWLEDGE_INVALID_INPUT","缺少资料身份。");var s=source(input.type());int start=bound(input.start(),0,0,Integer.MAX_VALUE),max=bound(input.max_chars(),12000,1,50000);
        var current=load(input.type(),input.id());var row=current;boolean historical=false;
        if(input.version()!=null&&!input.version().equals(version(input.type(),current))) {
            if(s.history==null)throw fail(409,"KNOWLEDGE_VERSION_UNAVAILABLE","该历史版本未保留。");
            var found=rows("SELECT snapshot FROM revisions WHERE object_type=? AND object_id::text=? AND revision::text=?",s.history,input.id(),input.version());
            if(found.isEmpty())throw fail(409,"KNOWLEDGE_VERSION_UNAVAILABLE","该历史版本未保留。");row=decode(found.get(0).get("snapshot").toString());historical=true;
        }
        String raw=body(input.type(),row);
        if(input.type().equals("manictime")){row=new LinkedHashMap<>(row);row.put("observations",rows("SELECT report_id,hour_local,common_id,application,seconds FROM manictime_observations WHERE activity_date::text=? ORDER BY hour_local,report_id,common_id",input.id()));raw=encoded(row.get("observations"));}
        if(input.type().equals("manictime_app"))raw=manicTimeSummary(row);
        if(input.type().equals("steam"))raw="Steam snapshot metadata; cumulative minutes and last_played_at are not daily session duration. "+encoded(row);
        if(input.type().equals("source_file"))raw="File registration metadata; original content is not indexed. "+encoded(row);
        String fragment=UnicodeSlices.read(raw,start,max);int end=start+fragment.length();
        var item=identity(input.type(),input.id(),row,historical);item.put("current_available",available(input.type(),current));item.put("version_state",historical?"historical":"current");var fields=new LinkedHashMap<>(row);for(String key:List.of("body","content","original_content","content_doc","notes","description","claim","note","observations","evidence_quote","evidence_snapshot","replacement_snapshot","evidence_operation"))fields.remove(key);if(input.type().equals("memory")){fields.put("observed_on",item.get("observed_on"));fields.put("observed_basis",item.get("observed_basis"));}
        if(input.type().equals("memory"))fields.putAll(memoryEvidence.summary(row,historical));
        item.put("fields",fields);item.put("content_doc",row.get("content_doc"));item.put("text",fragment);item.put("projection",fragment);item.put("start",start);item.put("next_start",end<raw.length()?end:null);item.put("total_chars",raw.length());item.put("truncated",end<raw.length());item.put("related_references",related(input.type(),input.id(),row,!historical));item.put("association_coverage",historical?Map.of("total",0,"returned",0,"has_more",false,"complete",false,"version_scope","snapshot_only","reason","relation_history_not_retained"):associationCoverage(input.type(),input.id(),row));item.put("related_references_coverage",Map.of("complete",false,"version_scope",historical?"snapshot_only":"current_preview","paged_endpoint","/api/v1/knowledge/relations"));item.put("assets",!historical?assets(input.type(),input.id()):List.of());
        if(input.type().equals("manictime")){var grouped=rows("SELECT application,common_id,sum(seconds)::bigint AS seconds FROM manictime_observations WHERE activity_date::text=? GROUP BY application,common_id ORDER BY sum(seconds) DESC,application,common_id",input.id());item.put("observations",grouped.subList(0,Math.min(200,grouped.size())));item.put("observations_total",grouped.size());item.put("observations_truncated",grouped.size()>200);}
        if(input.type().equals("source_file")){item.put("text_scope","metadata_snapshot");item.put("assets",List.of(Map.of("id",input.id(),"sha256",row.get("asset_sha256"),"size",row.get("bytes"),"read_url",row.get("read_url"),"availability","not_checked")));}
        if(input.type().equals("source_file"))item.put("content_hash",row.get("asset_sha256"));
        return item;
    }
    private List<Map<String,Object>> related(String type,String id,Map<String,Object> row,boolean current) {
        var refs=new ArrayList<Map<String,Object>>();
        if(type.equals("capture")||type.equals("journal")) {
            if(current)refs.addAll(rows("SELECT target_type AS type,target_id::text AS id,reference_id::text AS ref_id FROM editor_record_links WHERE record_type=? AND record_id::text=? ORDER BY reference_id,target_type,target_id",type,id));
            else documentReferences(json.valueToTree(row.get("content_doc")),refs);
            if(current)refs.addAll(rows("SELECT CASE WHEN target_type='event' THEN 'daily_event' ELSE target_type END AS type,target_id::text AS id,candidate_id::text AS candidate_id,source_revision FROM understanding_record_links WHERE source_type=? AND source_id::text=? AND source_revision<=? ORDER BY source_revision,target_type,target_id",type,id,Long.parseLong(version(type,row))));
        }
        if(current&&(type.equals("capture")||type.equals("journal")))refs.addAll(rows("SELECT coalesce(a.bound_target_type,a.target_type) AS type,coalesce(a.bound_target_id,a.target_id)::text AS id,coalesce(a.bound_target_version,a.target_version)::text AS version,a.id::text AS candidate_id,a.acceptance_origin,a.binding_origin,CASE WHEN a.acceptance_origin='automatic' THEN 'automatic_association' ELSE 'confirmed_association' END AS relationship,CASE WHEN a.acceptance_origin='automatic' THEN 'system_derived' ELSE 'human_confirmed' END AS evidence_class,j.source_revision,CASE WHEN j.source_revision=? THEN 'current_source_version' ELSE 'historical_source_version' END AS evidence_state FROM understanding_associations a JOIN understanding_jobs j ON j.id=a.job_id WHERE a.status='accepted' AND j.source_type=? AND j.source_id::text=? AND j.source_revision<=? ORDER BY j.source_revision DESC,a.created_at DESC,a.id LIMIT 50",Long.parseLong(version(type,row)),type,id,Long.parseLong(version(type,row))));
        if(current&&Set.of("project","task","finance_manual_record","finance_ledger_event","collection").contains(type))refs.addAll(rows("SELECT j.source_type AS type,j.source_id::text AS id,j.source_revision::text AS version,a.id::text AS candidate_id,a.quote,a.quote_start,a.quote_end,a.acceptance_origin,a.binding_origin,CASE WHEN a.acceptance_origin='automatic' THEN 'automatic_association' ELSE 'confirmed_association' END AS relationship,CASE WHEN a.acceptance_origin='automatic' THEN 'system_derived' ELSE 'human_confirmed' END AS evidence_class,CASE WHEN j.source_type='capture' THEN p.deleted_at IS NOT NULL OR p.id IS NULL OR p.revision<>j.source_revision OR p.content IS DISTINCT FROM j.source_text ELSE s.id IS NULL OR s.deleted_at IS NOT NULL OR s.revision<>j.source_revision OR s.body IS DISTINCT FROM j.source_text END AS stale FROM understanding_associations a JOIN understanding_jobs j ON j.id=a.job_id LEFT JOIN captures p ON j.source_type='capture' AND p.id=j.source_id LEFT JOIN journals s ON j.source_type='journal' AND s.id=j.source_id WHERE a.status='accepted' AND coalesce(a.bound_target_type,a.target_type)=? AND coalesce(a.bound_target_id,a.target_id)::text=? AND coalesce(a.bound_target_version,a.target_version)<=? ORDER BY a.created_at DESC,a.id LIMIT 50",type,id,Long.parseLong(version(type,row))));
        if(current&&type.equals("capture"))refs.addAll(rows("SELECT 'source_file' AS type,s.id::text AS id,s.asset_sha256 AS content_hash,s.relative_path,s.source_created_at,'source_created_at' AS date_basis,r.locator,'/api/v1/intake/sources/'||s.id||'/download' AS read_url FROM intake_capture_references r JOIN intake_source_locations s ON s.id=r.source_id WHERE r.capture_id::text=? ORDER BY s.id,r.id",id));
        if(current&&type.equals("daily_event"))refs.addAll(rows("SELECT right_type AS type,right_id::text AS id,'same_experience' AS relationship FROM record_links WHERE left_id::text=? AND deleted_at IS NULL ORDER BY id",id));
        if(current&&type.equals("finance_manual_record"))refs.addAll(rows("SELECT 'daily_event' AS type,left_id::text AS id,'same_experience' AS relationship FROM record_links WHERE right_id::text=? AND deleted_at IS NULL ORDER BY id",id));
        var links=Map.of("source_capture_id","capture","source_journal_id","journal","source_document_id","source","collection_id","collection","project_id","project");links.forEach((field,target)->{if(row.get(field)!=null){var reference=new LinkedHashMap<String,Object>();reference.put("type",target);reference.put("id",row.get(field).toString());Object recorded=row.get(field.replace("_id","_revision"));if(recorded!=null)reference.put("version",recorded.toString());refs.add(reference);}});
        if(type.equals("memory")){var summary=memoryEvidence.summary(row,!current);if(summary.get("context_source_reference") instanceof Map<?,?> reference){var selected=new LinkedHashMap<String,Object>();reference.forEach((key,value)->selected.put(key.toString(),value));selected.put("relationship","context_evidence");refs.add(selected);}Object replacementRefs=summary.get("replacement_relations");if(replacementRefs instanceof List<?> relations)for(Object value:relations){var relation=(Map<?,?>)value;var selected=new LinkedHashMap<String,Object>();((Map<?,?>)relation.get("reference")).forEach((key,field)->selected.put(key.toString(),field));selected.put("relationship",relation.get("relationship"));selected.put("candidate_id",relation.get("candidate_id"));refs.add(selected);}}
        return refs;
    }
    private Map<String,Object> associationCoverage(String type,String id,Map<String,Object> row) {
        long total=0;if(type.equals("capture")||type.equals("journal"))total=db.queryForObject("SELECT count(*) FROM understanding_associations a JOIN understanding_jobs j ON j.id=a.job_id WHERE a.status='accepted' AND j.source_type=? AND j.source_id::text=? AND j.source_revision<=?",Long.class,type,id,Long.parseLong(version(type,row)));
        else if(Set.of("project","task","finance_manual_record","finance_ledger_event","collection").contains(type))total=db.queryForObject("SELECT count(*) FROM understanding_associations WHERE status='accepted' AND coalesce(bound_target_type,target_type)=? AND coalesce(bound_target_id,target_id)::text=? AND coalesce(bound_target_version,target_version)<=?",Long.class,type,id,Long.parseLong(version(type,row)));
        return Map.of("total",total,"returned",Math.min(50,total),"has_more",total>50,"limit",50);
    }
    private static void documentReferences(JsonNode node,List<Map<String,Object>> refs) {
        if(node==null)return;
        if("lifeReference".equals(node.path("type").asText()))for(JsonNode target:node.path("attrs").path("targets"))refs.add(Map.of("type",target.path("type").asText(),"id",target.path("id").asText(),"ref_id",node.path("attrs").path("refId").asText()));
        if(node.path("content").isArray())for(JsonNode child:node.get("content"))documentReferences(child,refs);
    }
    private List<Map<String,Object>> assets(String type,String id) {
        if(!type.equals("capture")&&!type.equals("journal"))return List.of();
        return rows("SELECT a.id,a.name,a.mime_type,a.size,a.kind,a.sha256,'/api/v1/editor-assets/'||a.id||'/content' AS read_url FROM editor_asset_links l JOIN editor_assets a ON a.id=l.asset_id WHERE l.type=? AND l.record_id::text=? ORDER BY a.id",type,id);
    }
    /** Archive enrichment shares the same authoritative loaders, in the caller's fixed snapshot. */
    public Map<String,Object> archiveDetails(String type,String id) {
        var row=load(type,id);var fields=new LinkedHashMap<String,Object>(row);for(String key:List.of("body","content","content_doc","notes","description","claim","note","evidence_snapshot","replacement_snapshot","evidence_operation"))fields.remove(key);
        var relations=new ArrayList<Map<String,Object>>(related(type,id,row,true));
        if(type.equals("memory")){fields.putAll(memoryEvidence.summary(row,false));relations.clear();relations.addAll(memoryEvidence.all(row,false));relations.addAll(memoryEvidence.replacements(row,false));}
        if(type.equals("capture")||type.equals("journal"))relations.addAll(rows("SELECT a.*,j.source_type,j.source_id,j.source_revision,j.source_hash,'understanding_association' AS relationship FROM understanding_associations a JOIN understanding_jobs j ON j.id=a.job_id WHERE j.source_type=? AND j.source_id::text=? AND a.status IN ('accepted','revoked') ORDER BY a.id",type,id));
        if(Set.of("project","task","finance_manual_record","finance_ledger_event","collection").contains(type))relations.addAll(rows("SELECT a.*,j.source_type,j.source_id,j.source_revision,j.source_hash,'understanding_association' AS relationship FROM understanding_associations a JOIN understanding_jobs j ON j.id=a.job_id WHERE (coalesce(a.bound_target_type,a.target_type)=? AND coalesce(a.bound_target_id,a.target_id)::text=?) OR (a.target_type=? AND a.target_id::text=?) ORDER BY a.id",type,id,type,id));
        for(var relation:relations)if("understanding_association".equals(relation.get("relationship"))){relation.put("audit_revisions",rows("SELECT revision,snapshot,created_at FROM revisions WHERE object_type='association_candidate' AND object_id::text=? ORDER BY revision",relation.get("id")));relation.put("evidence_kind","accepted".equals(relation.get("status"))?("automatic".equals(relation.get("acceptance_origin"))?"automatic_association":"confirmed_association"):"association_audit");relation.put("evidence_class","automatic".equals(relation.get("acceptance_origin"))?"system_derived":"human_confirmed");try{String origin=relation.get("source_type").toString();var live=load(origin,relation.get("source_id").toString());boolean stale=!available(origin,live)||!version(origin,live).equals(relation.get("source_revision").toString())||!hash(body(origin,live)).equals(relation.get("source_hash"));relation.put("stale",stale);relation.put("source_current_revision",live.get("revision"));relation.put("source_review_state",stale?"needs_review":"current");}catch(ApiException e){relation.put("stale",true);relation.put("source_review_state","unavailable");}}

        var result=new LinkedHashMap<String,Object>();result.put("fields",fields);result.put("relations",relations);result.put("relations_complete",false);result.put("relations_scope","legacy_record_audit_current_edges_in_edges_jsonl");if(type.equals("memory"))result.put("retired_related_memories_may_be_excluded",true);
        result.putAll(rows("SELECT title||' '||body AS query_search_text,"+markdownSearchProjection("title||' '||body")+" AS query_search_unescaped FROM ("+union(List.of(type))+") archive_source WHERE id=?",id).get(0));
        if(type.equals("manictime")){var observations=rows("SELECT application,common_id,sum(seconds)::bigint AS seconds FROM manictime_observations WHERE activity_date::text=? GROUP BY application,common_id ORDER BY sum(seconds) DESC,application,common_id",id);result.put("observations",observations);result.put("observations_total",observations.size());result.put("observations_truncated",false);}
        return result;
    }
    public List<Map<String,Object>> archiveHistory(String type,String id) {
        var s=source(type);if(s.history==null)return List.of();var aliases=new LinkedHashSet<String>();aliases.add(s.history);if(type.equals("daily_event"))aliases.add("daily_event");String placeholders=String.join(",",Collections.nCopies(aliases.size(),"?"));var args=new ArrayList<Object>(aliases);args.add(id);
        var result=new ArrayList<Map<String,Object>>();for(var revision:rows("SELECT object_type,revision,snapshot,created_at FROM revisions WHERE object_type IN ("+placeholders+") AND object_id::text=? ORDER BY revision,object_type",args.toArray())) {
            var snapshot=decode(revision.get("snapshot").toString());String version=revision.get("revision").toString();var item=identity(type,id,snapshot,true);item.put("reference",Map.of("type",type,"id",id,"version",version));item.put("version",version);item.put("text",body(type,snapshot));item.put("content_doc",snapshot.get("content_doc"));var fields=new LinkedHashMap<String,Object>(snapshot);for(String key:List.of("body","content","content_doc","notes","description","claim","note","evidence_snapshot","replacement_snapshot","evidence_operation"))fields.remove(key);item.put("fields",fields);item.put("related_references",List.of());item.put("relations",List.of());item.put("assets",List.of());item.put("source_review_state",Map.of("state","historical_snapshot","relation_history","only snapshot fields are authoritative"));if(type.equals("memory")){item.putAll(memoryEvidence.summary(snapshot,true));fields.putAll(memoryEvidence.summary(snapshot,true));var evidence=new ArrayList<Map<String,Object>>(memoryEvidence.all(snapshot,true));evidence.addAll(memoryEvidence.replacements(snapshot,true));item.put("relations",evidence);item.put("retired_related_memories_may_be_excluded",true);item.put("related_references",related(type,id,snapshot,false));}item.put("version_state","historical");item.put("snapshot",snapshot);item.put("recorded_at",revision.get("created_at"));item.put("history_object_type",revision.get("object_type"));item.put("total_chars",body(type,snapshot).length());item.put("start",0);item.put("next_start",null);item.put("truncated",false);result.add(item);
        }return result;
    }
    public Map<String,Object> context(Context input) {
        if(input==null||input.references()==null||input.references().size()>50)throw fail(400,"KNOWLEDGE_LIMIT","证据引用最多50条。");int budget=bound(input.budget_chars(),12000,256,50000);var items=new ArrayList<Map<String,Object>>();var omissions=new ArrayList<Map<String,Object>>();var coverageNotes=new ArrayList<Map<String,Object>>();var text=new StringBuilder();
        for(var ref:input.references()) {if(ref.version()==null)throw fail(400,"KNOWLEDGE_VERSION_REQUIRED","证据包需要固定版本。");try{boolean span=ref.start()!=null||ref.end()!=null;if(span&&(ref.start()==null||ref.end()==null||ref.start()<0||ref.end()<=ref.start()))throw fail(400,"KNOWLEDGE_INVALID_SPAN","原文片段位置无效。");
            if(span)readItem(new Read(ref.type(),ref.id(),ref.version(),ref.end(),2));
            int requestedStart=span?ref.start():0,requestedWidth=span?Math.min(50000,ref.end()-ref.start()):50000;
            var item=readItem(new Read(ref.type(),ref.id(),ref.version(),requestedStart,requestedWidth));
            if(span){if(ref.end()>((Number)item.get("total_chars")).intValue()||ref.end()-ref.start()<=50000&&item.get("text").toString().length()!=ref.end()-ref.start())throw fail(400,"KNOWLEDGE_INVALID_SPAN","片段超出原文或截在Unicode字符中间。");item.put("requested_span",Map.of("start",ref.start(),"end",ref.end()));item.put("actual_span",Map.of("start",requestedStart,"end",requestedStart+item.get("text").toString().length()));}if(!Boolean.TRUE.equals(item.get("available"))||!Boolean.TRUE.equals(item.get("current_available"))){omissions.add(Map.of("reference",ref,"reason","unavailable"));continue;}
            var metadata=new LinkedHashMap<String,Object>();for(String key:List.of("reference","requested_span","actual_span","title","date","date_basis","evidence_class","source_review_state","primary_source_review_state","observed_on","observed_basis","observation_range","evidence_summary","context_source_reference","evidence_scope","replacement_relations","replacement_coverage","replacement_scope","version_state","fields","related_references","association_coverage","assets","observations","observations_total","observations_truncated"))if(item.containsKey(key))metadata.put(key,item.get(key));
            String header=encoded(metadata)+"\n";
            int remaining=budget-text.length();if(header.length()+1>remaining){omissions.add(Map.of("reference",ref,"reason","budget"));continue;}
            boolean summary=ref.type().equals("manictime")&&!span;String raw=summary?"应用汇总是前台观测，不是人工活动事实；完整小时观测可用固定版本read分段读取。":item.get("text").toString();String fragment=UnicodeSlices.prefix(raw,remaining-header.length()-1);int keep=fragment.length();if(span){metadata.put("actual_span",Map.of("start",requestedStart,"end",requestedStart+keep));header=encoded(metadata)+"\n";}text.append(header).append(fragment).append('\n');boolean truncated=summary?keep<raw.length()||Boolean.TRUE.equals(item.get("observations_truncated")):keep<(span?ref.end()-ref.start():((Number)item.get("total_chars")).intValue());var packed=new LinkedHashMap<String,Object>();for(String key:List.of("reference","requested_span","actual_span","title","date","date_basis","evidence_class","available","source_review_state","primary_source_review_state","observed_on","observed_basis","observation_range","evidence_summary","context_source_reference","evidence_scope","replacement_relations","replacement_coverage","replacement_scope","version_state","fields","association_coverage","observations","observations_total","observations_truncated"))if(item.containsKey(key))packed.put(key,item.get(key));if(span)packed.put("actual_span",Map.of("start",requestedStart,"end",requestedStart+keep));packed.put("text",fragment);packed.put("truncated",truncated);if(summary){packed.put("coverage","application_summary");coverageNotes.add(Map.of("reference",ref,"reason","hourly_observations_summarized"));}items.add(packed);if(truncated)omissions.add(Map.of("reference",ref,"reason","truncated"));
        }catch(ApiException ex){String code=(ref.start()!=null||ref.end()!=null)&&Set.of("KNOWLEDGE_INVALID_INPUT","KNOWLEDGE_INVALID_TEXT_BOUNDARY","KNOWLEDGE_CHAR_LIMIT").contains(ex.code)?"KNOWLEDGE_INVALID_SPAN":ex.code;omissions.add(Map.of("reference",ref,"reason",code));}}
        return Map.of("references",input.references(),"items",items,"context_text",text.toString(),"used_chars",text.length(),"budget_chars",budget,"omissions",omissions,"coverage_notes",coverageNotes,"context_hash",hash(text.toString()),"as_of",snapshot());
    }
}
