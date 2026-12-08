package cn.djlife.source;

import cn.djlife.platform.*;
import cn.djlife.finance.FinanceDayService;
import cn.djlife.journal.DailyEventSource;
import org.springframework.web.bind.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.*;
import java.time.*;
import java.util.*;

@RestController @RequestMapping("/api/v1")
public class InsightController {
    private final JdbcTemplate db;private final CommandBus commands;private final VaultScanner scanner;private final FinanceDayService financeDays;private final RecordLinkService recordLinks;private final cn.djlife.understanding.WorkAssociationDay workAssociations;private final cn.djlife.knowledge.KnowledgeAccess knowledge;
    public InsightController(JdbcTemplate db,CommandBus commands,VaultScanner scanner,FinanceDayService financeDays,RecordLinkService recordLinks,cn.djlife.understanding.WorkAssociationDay workAssociations,cn.djlife.knowledge.KnowledgeAccess knowledge){this.db=db;this.commands=commands;this.scanner=scanner;this.financeDays=financeDays;this.recordLinks=recordLinks;this.workAssociations=workAssociations;this.knowledge=knowledge;}
    private List<Map<String,Object>> rows(String sql,Object...args){return db.queryForList(sql,args).stream().map(CommandBus::normalize).toList();}
    @GetMapping("/vault/status") Map<String,Object> status(){return scanner.status();}
    @PostMapping("/vault/scan") Map<String,Object> scan(){return scanner.scanConfigured();}
    record ControlInput(@jakarta.validation.constraints.NotNull Boolean paused){}
    @PutMapping("/vault/control") Map<String,Object> control(@jakarta.validation.Valid @RequestBody ControlInput input,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestHeader(value="If-Match",required=false) String revision){return scanner.setPaused(input.paused(),key,revision);}
    @GetMapping("/sources") Map<String,Object> sources(@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="0") int offset){
        if(q.length()>200||offset<0)throw new ApiException(400,"INVALID_REQUEST","搜索或页码无效。");
        String where="present=true AND position(lower(?) in lower(title||' '||body))>0";
        return Map.of("items",rows("SELECT id,relative_path,title,document_date,revision,updated_at,length(body) AS characters,left(body,160) AS preview FROM source_documents WHERE "+where+" ORDER BY document_date DESC NULLS LAST,relative_path LIMIT 100 OFFSET ?",q,offset),
                      "total",db.queryForObject("SELECT count(*) FROM source_documents WHERE "+where,Long.class,q),"status",scanner.status());
    }
    @GetMapping("/sources/{id}") Map<String,Object> source(@PathVariable UUID id){return Map.of("item",commands.one("SELECT * FROM source_documents WHERE id=?",id));}
    @GetMapping("/insights") @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> insights(@RequestParam LocalDate from,@RequestParam LocalDate to){
        if(from.isAfter(to)||java.time.temporal.ChronoUnit.DAYS.between(from,to)>730)throw new ApiException(400,"INVALID_REQUEST","统计范围请选择两年以内。");
        // Date is the document/event date, not the time the source file was imported.
        var monthly=rows("WITH events AS (SELECT document_date AS day,1 AS diary,0 AS capture,0 AS task,0 AS item,0 AS daily_event FROM source_documents WHERE present=true AND length(btrim(body))>0 UNION ALL SELECT journal_date,1,0,0,0,0 FROM journals WHERE deleted_at IS NULL AND length(btrim(body))>0 UNION ALL SELECT COALESCE(occurred_on,(created_at AT TIME ZONE 'Asia/Shanghai')::date),0,1,0,0,0 FROM captures WHERE deleted_at IS NULL UNION ALL SELECT (completed_at AT TIME ZONE 'Asia/Shanghai')::date,0,0,1,0,0 FROM tasks WHERE status='done' UNION ALL SELECT occurred_on,0,0,0,1,0 FROM collections WHERE deleted_at IS NULL UNION ALL SELECT event_date,0,0,0,0,1 FROM daily_events WHERE deleted_at IS NULL) SELECT to_char(day,'YYYY-MM') AS month,sum(diary) AS diaries,sum(capture) AS captures,sum(task) AS tasks,sum(item) AS items,sum(daily_event) AS daily_events FROM events WHERE day BETWEEN ? AND ? GROUP BY month ORDER BY month",from,to);
        var totals=commands.one("SELECT (SELECT count(*) FROM source_documents WHERE present=true) AS indexed_sources,(SELECT count(*) FROM source_documents WHERE present=true AND document_date>?) AS future_sources,(SELECT count(*) FROM source_documents WHERE present=true AND document_date IS NULL) AS undated_sources,(SELECT count(*) FROM source_documents WHERE present=true AND length(btrim(body))=0) AS empty_sources,(SELECT count(*) FROM collections WHERE deleted_at IS NULL AND occurred_on IS NULL) AS undated_items,(SELECT count(DISTINCT day) FROM (SELECT document_date AS day FROM source_documents WHERE present=true AND length(btrim(body))>0 UNION SELECT journal_date FROM journals WHERE deleted_at IS NULL AND length(btrim(body))>0) days WHERE day BETWEEN ? AND ?) AS diary_days",LocalDate.now(ZoneId.of("Asia/Shanghai")),from,to);
        var projects=rows("SELECT p.id,p.title,(SELECT count(*) FROM tasks t WHERE t.project_id=p.id AND t.status='done' AND (t.completed_at AT TIME ZONE 'Asia/Shanghai')::date BETWEEN ? AND ?) AS completed_tasks,(SELECT COALESCE(sum(c.amount),0) FROM collections c WHERE c.project_id=p.id AND c.deleted_at IS NULL AND c.occurred_on BETWEEN ? AND ?) AS recorded_amount,(SELECT count(c.amount) FROM collections c WHERE c.project_id=p.id AND c.deleted_at IS NULL AND c.occurred_on BETWEEN ? AND ?) AS known_amount_count,(SELECT count(*) FROM collections c WHERE c.project_id=p.id AND c.deleted_at IS NULL AND c.occurred_on BETWEEN ? AND ?) AS items FROM projects p ORDER BY p.created_at DESC",from,to,from,to,from,to,from,to);
        return Map.of("from",from,"to",to,"monthly",monthly,"totals",totals,"categories",rows("SELECT kind,count(*) AS count,count(amount) AS known_amount_count,COALESCE(sum(amount),0) AS recorded_amount FROM collections WHERE deleted_at IS NULL AND occurred_on BETWEEN ? AND ? GROUP BY kind ORDER BY count(*) DESC,kind",from,to),"projects",projects,"definitions",Map.of("diaries","非空日记文档数量；同一天多篇可计多篇，日记天数另行去重。","amount","条目上填写的人民币金额，不是完整账本。仅填写实际发生的一笔支出一次。","tasks","当前处于已完成状态的任务，按最近完成日期计数；重开后不计入。"));
    }
    @GetMapping("/context/day") @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> context(@RequestParam LocalDate date,@RequestParam(name="finance_batch",required=false) UUID financeBatch){
        return context(date,financeBatch,null);
    }
    Map<String,Object> context(LocalDate date,UUID financeBatch,FinanceDayService.BatchRead financeRead){
        var evidence=new ArrayList<Map<String,Object>>();
        append(evidence,"source","原始日记",rows("SELECT id,revision,body AS text,relative_path AS title FROM source_documents WHERE present=true AND document_date=? ORDER BY relative_path",date));
        append(evidence,"journal","人工日记",rows("SELECT id,revision,body AS text,journal_date::text AS title FROM journals WHERE deleted_at IS NULL AND journal_date=?",date));
        append(evidence,"capture","用户记录",rows("SELECT id,revision,content AS text,CASE WHEN source_label IS NULL THEN '随手记' ELSE source_label END AS title,occurred_on,date_basis,source_label,CASE WHEN source_label IS NULL THEN 'direct' ELSE 'imported' END AS record_origin FROM captures WHERE deleted_at IS NULL AND COALESCE(occurred_on,(created_at AT TIME ZONE 'Asia/Shanghai')::date)=? ORDER BY created_at",date));
        var events=rows("SELECT "+DailyEventSource.FIELDS+",d.body AS text"+DailyEventSource.FROM+" WHERE d.deleted_at IS NULL AND d.event_date=? ORDER BY d.created_at,d.id",date);
        recordLinks.enrichEvents(events);
        append(evidence,"daily_event","每日事件",events);
        append(evidence,"record_link","同一经历关联",recordLinks.dayRelations(date));
        append(evidence,"planned_task","计划任务",rows("SELECT t.id,t.revision,t.notes AS text,t.title,t.status,t.planned_date,t.project_id,p.title AS project_title FROM tasks t LEFT JOIN projects p ON p.id=t.project_id WHERE t.planned_date=? ORDER BY t.title,t.id",date));
        append(evidence,"task","任务状态",rows("SELECT t.id,t.revision,t.notes AS text,t.title,t.status,t.planned_date,t.project_id,p.title AS project_title FROM tasks t LEFT JOIN projects p ON p.id=t.project_id WHERE t.status='done' AND (t.completed_at AT TIME ZONE 'Asia/Shanghai')::date=? ORDER BY t.completed_at",date));
        append(evidence,"collection","登记条目",rows("SELECT c.id,c.revision,c.notes AS text,c.title,c.kind,k.label AS kind_label,c.amount,c.source_document_id,c.parent_id,c.project_id,(SELECT count(*) FROM collection_images i WHERE i.collection_id=c.id AND i.deleted_at IS NULL) AS image_count,(SELECT i.id FROM collection_images i WHERE i.collection_id=c.id AND i.deleted_at IS NULL ORDER BY i.created_at,i.id LIMIT 1) AS cover_image_id FROM collections c JOIN collection_categories k ON k.code=c.kind WHERE c.deleted_at IS NULL AND c.occurred_on=? ORDER BY c.created_at",date));
        append(evidence,"finance_manual_record","手工财务记录",rows("SELECT id,revision,title,kind,amount,category,note,note AS text,account_id,collection_id,event_date FROM finance_manual_records WHERE deleted_at IS NULL AND event_date=? ORDER BY created_at,id",date));
        appendHealth(date,evidence);
        workAssociations.enrich(evidence);
        Map<String,Object> result=new LinkedHashMap<>();result.put("date",date);result.put("evidence",evidence);result.put("mode","evidence_only");
        result.put("health_refs",evidence.stream().filter(item->"health_day".equals(item.get("source_type"))).map(item->Map.of("id",item.get("id").toString(),"version",item.get("revision").toString())).toList());
        result.put("note",financeBatch==null?"自动汇集已有素材，未调用 AI。日记中的想法、计划不能直接当作已经发生的事件；引用的来源版本可用于后续记忆溯源。":"自动汇集已有素材，未调用 AI。日记中的想法、计划和账单线索不能直接当作已经发生的事件；引用的来源版本可用于后续记忆溯源。");
        result.put("finance",financeBatch==null?null:financeRead==null?financeDays.dayEvidence(date,financeBatch,evidence):financeRead.dayEvidence(date,evidence));return result;
    }
    @SuppressWarnings("unchecked") private void appendHealth(LocalDate date,List<Map<String,Object>> evidence){
        // The authorized day view supplies the same policy-scoped identity/version as
        // knowledge.query, without hashing the entire knowledge corpus for a cursor
        // this day read never consumes. Keep the authoritative scoped read unchanged.
        try{for(var identity:db.queryForList("SELECT id,version FROM health_knowledge_days WHERE observed_date=?",date)){var read=(Map<String,Object>)knowledge.read(new cn.djlife.knowledge.KnowledgeAccess.Read("health_day",identity.get("id").toString(),identity.get("version").toString(),0,2000)).get("item");var item=new LinkedHashMap<String,Object>();item.put("id",identity.get("id"));item.put("revision",identity.get("version"));item.put("title",read.get("title"));item.put("text",read.get("text"));item.put("fields",read.get("fields"));append(evidence,"health_day","健康设备日摘要",List.of(item));}}
        catch(ApiException error){if(!Set.of("HEALTH_KNOWLEDGE_DISABLED","KNOWLEDGE_NOT_FOUND").contains(error.code))throw error;}
    }
    @GetMapping("/context/range") @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> contextRange(@RequestParam LocalDate from,@RequestParam LocalDate to,@RequestParam(name="finance_batch",required=false) UUID financeBatch){
        return contextRange(from,to,financeBatch,null);
    }
    Map<String,Object> contextRange(LocalDate from,LocalDate to,UUID financeBatch,FinanceDayService.BatchRead financeRead){
        if(from.isAfter(to)||java.time.temporal.ChronoUnit.DAYS.between(from,to)>365)
            throw new ApiException(400,"INVALID_REQUEST","时间范围最多选择连续 366 天。");
        String sql="WITH events AS ("+
            "SELECT document_date AS day,'source_diaries' AS kind FROM source_documents WHERE present=true AND length(btrim(body))>0 "+
            "UNION ALL SELECT journal_date,'manual_journals' FROM journals WHERE deleted_at IS NULL AND length(btrim(body))>0 "+
            "UNION ALL SELECT COALESCE(occurred_on,(created_at AT TIME ZONE 'Asia/Shanghai')::date),'captures' FROM captures WHERE deleted_at IS NULL "+
            "UNION ALL SELECT planned_date,'planned_tasks' FROM tasks WHERE planned_date IS NOT NULL "+
            "UNION ALL SELECT (completed_at AT TIME ZONE 'Asia/Shanghai')::date,'completed_tasks' FROM tasks WHERE status='done' AND completed_at IS NOT NULL "+
            "UNION ALL SELECT occurred_on,'collections' FROM collections WHERE deleted_at IS NULL AND occurred_on IS NOT NULL "+
            "UNION ALL SELECT event_date,'daily_events' FROM daily_events WHERE deleted_at IS NULL "+
            "UNION ALL SELECT event_date,'finance_manual_records' FROM finance_manual_records WHERE deleted_at IS NULL "+
            "UNION ALL SELECT activity_date,'app_activity' FROM manictime_days) "+
            "SELECT day,kind,count(*) AS count FROM events WHERE day BETWEEN ? AND ? GROUP BY day,kind ORDER BY day,kind";
        SortedMap<LocalDate,Map<String,Object>> byDay=new TreeMap<>();
        List<String> kinds=List.of("source_diaries","manual_journals","captures","daily_events","planned_tasks","completed_tasks","collections","finance_manual_records","finance_groups","app_activity");
        Map<String,Object> totals=new LinkedHashMap<>();for(String kind:kinds)totals.put(kind,0L);
        for(LocalDate day=from;!day.isAfter(to);day=day.plusDays(1)){
            Map<String,Object> item=new LinkedHashMap<>();item.put("date",day.toString());for(String kind:kinds)item.put(kind,0L);byDay.put(day,item);
        }
        for(var row:db.queryForList(sql,from,to)){
            LocalDate day=((java.sql.Date)row.get("day")).toLocalDate();
            byDay.get(day).put(row.get("kind").toString(),((Number)row.get("count")).longValue());
        }
        if(financeBatch!=null){
            @SuppressWarnings("unchecked") List<Map<String,Object>> financeItems=(List<Map<String,Object>>)(financeRead==null?financeDays.days(financeBatch):financeRead.days()).get("items");
            for(var item:financeItems){Map<String,Object> target=byDay.get(LocalDate.parse(item.get("date").toString()));
                if(target!=null)target.put("finance_groups",((Number)item.get("group_count")).longValue());}
        }
        long evidenceDays=0;
        for(var item:byDay.values()){
            boolean any=false;for(String kind:kinds){long count=((Number)item.get(kind)).longValue();totals.put(kind,((Number)totals.get(kind)).longValue()+count);any|=count>0;}
            if(any)evidenceDays++;
        }
        totals.put("evidence_days",evidenceDays);
        Map<String,Object> result=new LinkedHashMap<>();result.put("mode","evidence_coverage_only");result.put("from",from);result.put("to",to);
        result.put("totals",totals);result.put("days",new ArrayList<>(byDay.values()));return result;
    }
    private void append(List<Map<String,Object>> target,String type,String label,List<Map<String,Object>> items){for(var item:items){item.put("source_type",type);item.put("label",label);item.put("reference",type+":"+item.get("id")+"@"+item.get("revision"));target.add(item);}}
}
