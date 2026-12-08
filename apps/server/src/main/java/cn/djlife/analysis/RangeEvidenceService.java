package cn.djlife.analysis;

import cn.djlife.memory.MemoryContextService;
import cn.djlife.finance.FinanceDayService;
import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import cn.djlife.platform.RecordLinkService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
public class RangeEvidenceService {
    private static final int MAX_CONTEXT = 15000, MAX_PER_KIND_DAY = 20, MAX_ITEM = 650;
    private final JdbcTemplate db;
    private final FinanceDayService finance;
    private final MemoryContextService memory;
    private final RecordLinkService recordLinks;
    private final cn.djlife.knowledge.KnowledgeAccess knowledge;

    public RangeEvidenceService(JdbcTemplate db, FinanceDayService finance, MemoryContextService memory,RecordLinkService recordLinks,cn.djlife.knowledge.KnowledgeAccess knowledge) {
        this.db = db; this.finance = finance; this.memory=memory;this.recordLinks=recordLinks;this.knowledge=knowledge;
    }

    public static void check(LocalDate from, LocalDate to) {
        if (from == null || to == null || from.isAfter(to) || ChronoUnit.DAYS.between(from,to) > 30)
            throw new ApiException(400,"INVALID_DATE_RANGE","请选择连续 1 至 31 天的闭区间。");
    }

    private List<Map<String,Object>> rows(String sql, Object... args) {
        return db.queryForList(sql,args).stream().map(CommandBus::normalize).toList();
    }

    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> build(LocalDate from, LocalDate to, UUID batch) {
        check(from,to);
        if (batch != null && rows("SELECT id FROM finance_batches WHERE id=?",batch).isEmpty())
            throw new ApiException(404,"NOT_FOUND","所选账单批次不存在。");
        var text = new StringBuilder("多日分析证据；日期范围 " + from + " 至 " + to + "；账单批次 " + (batch==null?"未选择":batch) + "。\n日记可能包含计划和想法；原始账单是未确认线索；财务流水仅覆盖该批次已整理来源，不代表完整账户收支。手工财务记录是用户输入的独立事实，可能与导入账单指向同一交易，在建立对账关系前金额不得相加。财务流水与原始账单线索可能引用同一来源组，不得相加；已登记组以财务流水为准，其余账单仅作待核线索。ManicTime 是前台观测；Steam 最近游玩时间不是完整历史或时长。\n");
        var fingerprints = new StringBuilder();
        if(batch!=null) {
            fingerprints.append(rows("SELECT content_hash FROM finance_batches WHERE id=?",batch));
            fingerprints.append(rows("SELECT id,revision,active FROM finance_ledger_relations WHERE batch_id=? ORDER BY id",batch));
            fingerprints.append(rows("SELECT id,revision,active FROM finance_ledger_events WHERE batch_id=? ORDER BY id",batch));
        }
        var days = new ArrayList<Map<String,Object>>();
        var omissions = new ArrayList<Map<String,Object>>();
        for (LocalDate day=from; !day.isAfter(to); day=day.plusDays(1)) {
            var evidence = new ArrayList<Map<String,Object>>();
            var entry = new LinkedHashMap<String,Object>();
            entry.put("date",day.toString()); entry.put("evidence",evidence); days.add(entry);
            add(day,"source","原始日记", "SELECT id,revision,relative_path AS title,body AS text FROM source_documents WHERE present=true AND document_date=? ORDER BY relative_path,id",evidence,text,omissions,fingerprints,day);
            add(day,"journal","人工日记", "SELECT id,revision,journal_date::text AS title,body AS text FROM journals WHERE deleted_at IS NULL AND journal_date=? ORDER BY id",evidence,text,omissions,fingerprints,day);
            add(day,"capture","用户记录", "SELECT id,revision,COALESCE(source_label,'随手记') AS title,content AS text,date_basis,source_label FROM captures WHERE deleted_at IS NULL AND COALESCE(occurred_on,(created_at AT TIME ZONE 'Asia/Shanghai')::date)=? ORDER BY created_at,id",evidence,text,omissions,fingerprints,day);
            add(day,"daily_event","每日事件", "SELECT "+cn.djlife.journal.DailyEventSource.FIELDS+",d.body AS text"+cn.djlife.journal.DailyEventSource.FROM+" WHERE d.deleted_at IS NULL AND d.event_date=? ORDER BY d.created_at,d.id",evidence,text,omissions,fingerprints,day);
            addRecordLinks(day,evidence,text,omissions,fingerprints);
            add(day,"planned_task","计划任务", "SELECT id,revision,title,notes AS text,status FROM tasks WHERE planned_date=? ORDER BY title,id",evidence,text,omissions,fingerprints,day);
            add(day,"task","完成任务", "SELECT id,revision,title,notes AS text,status FROM tasks WHERE status='done' AND (completed_at AT TIME ZONE 'Asia/Shanghai')::date=? ORDER BY completed_at,id",evidence,text,omissions,fingerprints,day);
            add(day,"collection","登记条目", "SELECT id,revision,title,notes AS text,kind,amount,source_document_id FROM collections WHERE deleted_at IS NULL AND occurred_on=? ORDER BY created_at,id",evidence,text,omissions,fingerprints,day);
            add(day,"finance_manual_record","手工财务记录", "SELECT id,revision,title,note,note AS text,kind,amount,category,account_id,collection_id FROM finance_manual_records WHERE deleted_at IS NULL AND event_date=? ORDER BY created_at,id",evidence,text,omissions,fingerprints,day);
            add(day,"manual_activity","人工活动", "SELECT id,revision,name AS title,note AS text,kind,duration_seconds,start_local,end_local,reconciliation,steam_account_id,steam_app_id FROM manual_activities WHERE deleted_at IS NULL AND activity_date=? ORDER BY created_at,id",evidence,text,omissions,fingerprints,day);
            add(day,"manictime","前台应用观测", "SELECT d.source_id||':'||o.common_id AS id,d.digest AS revision,o.application AS title,sum(o.seconds)::text||' 秒前台观测' AS text,d.source_version FROM manictime_observations o JOIN manictime_days d ON d.activity_date=o.activity_date WHERE o.activity_date=? GROUP BY d.source_id,d.digest,d.source_version,o.common_id,o.application ORDER BY sum(o.seconds) DESC,o.application",evidence,text,omissions,fingerprints,day);
            add(day,"steam","Steam 最近游玩线索", "SELECT s.id::text||':'||g.appid AS id,s.content_digest AS revision,g.name AS title,'最近游玩时间 '||to_char(g.last_played_at AT TIME ZONE 'Asia/Shanghai','YYYY-MM-DD HH24:MI')||'；不能推断当日时长' AS text,s.account_name FROM steam_local_games g JOIN steam_local_snapshots s ON s.id=g.snapshot_id WHERE s.id=(SELECT max(id) FROM steam_local_snapshots WHERE account_name=s.account_name) AND (g.last_played_at AT TIME ZONE 'Asia/Shanghai')::date=? ORDER BY g.last_played_at,g.appid",evidence,text,omissions,fingerprints,day);
            addHealth(day,evidence,text,omissions,fingerprints);
            if (batch != null) {
                addLedger(day,batch,evidence,text,omissions,fingerprints);
                try {
                    var financeEvidence = new ArrayList<Map<String,Object>>();
                    Map<String,Object> meta = finance.dayEvidence(day,batch,financeEvidence);
                    for (var item:financeEvidence) { fingerprints.append(day).append(item).append('\n'); include(day,"finance",item,evidence,text,omissions); }
                    long hidden=((Number)meta.get("total")).longValue()-financeEvidence.size();
                    if(hidden>0) omission(omissions,day,"finance","source_limit",hidden);
                } catch (RuntimeException ex) { omission(omissions,day,"finance","read_failed",-1); }
            }
        }
        // Preserve complete structured omissions in the response; summarize them within the model budget.
        var memoryContext=memory.modelContext();
        String memorySection=memoryContext.get("context_text").toString();
        var registerBuilder=new StringBuilder("\n省略与读取失败：");
        int registered=0;
        for(var row:omissions) {
            String part=row.get("date")+"/"+row.get("source_type")+":"+row.get("reason")+"="+row.get("count")+"; ";
            if(registerBuilder.length()+part.length()>2500) break;
            registerBuilder.append(part);registered++;
        }
        if(registered<omissions.size())registerBuilder.append("其余 ").append(omissions.size()-registered).append(" 条省略详情超出模型上下文预算，见接口 omissions；不得视作已分析。 ");
        String register=registerBuilder.append('\n').toString();
        String digest = "来源摘要 SHA-256 " + hash(fingerprints.toString()) + "。\n";
        text.insert(0,digest);
        text.append(memorySection);
        if(text.length()+register.length()>MAX_CONTEXT) {
            register="\n[省略详情超出模型上下文预算，请查看接口 omissions]\n";
        }
        text.append(register);
        String context=text.toString();
        var result=new LinkedHashMap<String,Object>();
        result.put("from",from.toString()); result.put("to",to.toString());
        result.put("finance_batch",batch==null?null:batch.toString());
        result.put("days",days); result.put("omissions",omissions);
        result.put("context_text",context); result.put("context_hash",hash(context));
        result.put("memory_context",Map.of("context_hash",hash(memorySection),
            "selected_count",memoryContext.get("selected_count"),
            "excluded_needs_review",memoryContext.get("excluded_needs_review"),
            "omitted_budget_or_limit",memoryContext.get("omitted_budget_or_limit"),
            "candidate_window_truncated",memoryContext.get("candidate_window_truncated")));
        result.put("mode","evidence_only"); result.put("character_limit",MAX_CONTEXT);
        return result;
    }

    @SuppressWarnings("unchecked") private void addHealth(LocalDate day,List<Map<String,Object>> evidence,StringBuilder text,List<Map<String,Object>> omissions,StringBuilder fingerprints){
        try{var page=knowledge.query(new cn.djlife.knowledge.KnowledgeAccess.Query("",List.of("health_day"),day,day,false,false,null,1,2500));for(Object raw:(List<?>)page.getOrDefault("items",List.of())){var identity=(Map<String,Object>)raw;var read=(Map<String,Object>)knowledge.read(new cn.djlife.knowledge.KnowledgeAccess.Read("health_day",identity.get("id").toString(),identity.get("version").toString(),0,2500)).get("item");var item=new LinkedHashMap<String,Object>();item.put("id",identity.get("id"));item.put("revision",identity.get("version"));item.put("title",identity.get("title"));item.put("text",read.get("text"));item.put("fields",read.get("fields"));fingerprints.append(day).append("health_day").append(identity.get("version")).append('\n');include(day,"health_day",item,evidence,text,omissions);}}
        catch(ApiException error){if(!Set.of("HEALTH_KNOWLEDGE_DISABLED","KNOWLEDGE_NOT_FOUND").contains(error.code))omission(omissions,day,"health_day","read_failed",-1);}
    }

    private void addLedger(LocalDate day,UUID batch,List<Map<String,Object>> evidence,StringBuilder text,
                           List<Map<String,Object>> omissions,StringBuilder fingerprints) {
        try {
            var found=rows("SELECT id,group_id,relation_id,revision,title,kind,amount,category,origin,event_date FROM finance_ledger_events " +
                "WHERE batch_id=? AND active AND event_date=? ORDER BY id",batch,day);
            BigDecimalTotals totals=new BigDecimalTotals();
            for(var row:found) {
                fingerprints.append(day).append("finance_ledger_event").append(row).append('\n');
                totals.add(row);
            }
            if(!found.isEmpty()) {
                var summary=new LinkedHashMap<String,Object>();summary.put("id",batch+":"+day);summary.put("revision",hash(fingerprints.toString()));
                summary.put("title","已整理财务流水当日摘要");summary.put("text","支出 "+totals.expense+"；关联退款 "+totals.refund+
                    "；净支出 "+totals.expense.subtract(totals.refund)+"；仅覆盖本批次已记录经济事件，不是账户完整收支。");
                include(day,"finance_ledger_summary",summary,evidence,text,omissions);
            }
            int shown=Math.min(found.size(),MAX_PER_KIND_DAY);
            for(int i=0;i<shown;i++) {
                var row=new LinkedHashMap<>(found.get(i));row.put("text","已整理经济事件；来源组 "+row.get("group_id")+"；金额 "+row.get("amount")+
                    "；类别 "+row.get("category")+"；来源规则 "+row.get("origin"));
                include(day,"finance_ledger_event",row,evidence,text,omissions);
            }
            if(found.size()>shown) omission(omissions,day,"finance_ledger_event","source_limit",found.size()-shown);
        } catch(RuntimeException ex) { omission(omissions,day,"finance_ledger_event","read_failed",-1); }
    }

    private void addRecordLinks(LocalDate day,List<Map<String,Object>> evidence,StringBuilder text,
                                List<Map<String,Object>> omissions,StringBuilder fingerprints) {
        var found=recordLinks.dayRelations(day);
        for(var row:found)fingerprints.append(day).append("record_link").append(row).append('\n');
        int shown=Math.min(found.size(),MAX_PER_KIND_DAY);
        for(int i=0;i<shown;i++) {
            var item=new LinkedHashMap<>(found.get(i));
            include(day,"record_link",item,evidence,text,omissions);
        }
        if(found.size()>shown)omission(omissions,day,"record_link","source_limit",found.size()-shown);
    }

    private static class BigDecimalTotals {
        java.math.BigDecimal expense=java.math.BigDecimal.ZERO,refund=java.math.BigDecimal.ZERO;
        void add(Map<String,Object> row) {
            java.math.BigDecimal amount=(java.math.BigDecimal)row.get("amount");
            if("expense".equals(row.get("kind"))) expense=expense.add(amount);
            if("refund".equals(row.get("kind"))) refund=refund.add(amount);
        }
    }

    private void add(LocalDate day,String type,String label,String sql,List<Map<String,Object>> evidence,StringBuilder text,List<Map<String,Object>> omissions,StringBuilder fingerprints,Object arg) {
        try {
            var found=rows(sql,arg);
            if(Set.of("capture","journal","source").contains(type))for(var row:found) {
                StringBuilder original=new StringBuilder();Integer next=0;
                while(next!=null) {
                    var response=knowledge.read(new cn.djlife.knowledge.KnowledgeAccess.Read(type,row.get("id").toString(),row.get("revision").toString(),next,50000));
                    @SuppressWarnings("unchecked") var read=(Map<String,Object>)response.get("item");original.append(read.get("text"));next=(Integer)read.get("next_start");
                }
                row.put("text",original.toString());
            }
            if(type.equals("daily_event"))recordLinks.enrichEvents(found);
            for(var row:found) fingerprints.append(day).append(type).append(row).append('\n');
            int shown=Math.min(found.size(),MAX_PER_KIND_DAY);
            for(int i=0;i<shown;i++) {
                var item=new LinkedHashMap<>(found.get(i)); item.put("label",label);
                include(day,type,item,evidence,text,omissions);
            }
            if(found.size()>shown) omission(omissions,day,type,"source_limit",found.size()-shown);
        } catch (RuntimeException ex) { omission(omissions,day,type,"read_failed",-1); }
    }

    private void include(LocalDate day,String type,Map<String,Object> item,List<Map<String,Object>> evidence,StringBuilder text,List<Map<String,Object>> omissions) {
        String reference=Objects.toString(item.get("reference"),type+":"+item.get("id")+"@"+item.get("revision"));
        String detail=Objects.toString(item.get("text"),"").replaceAll("\\s+"," ").strip();
        String title=Objects.toString(item.get("title"),"");
        if(detail.length()>MAX_ITEM){detail=detail.substring(0,MAX_ITEM)+"…";omission(omissions,day,type,"item_text_truncated",1);}
        String line=day+" | "+reference+" | "+title+" | "+detail;
        if(item.containsKey("status"))line+=" | 状态 "+item.get("status");
        if(item.containsKey("kind"))line+=" | 类型 "+item.get("kind");
        if(item.containsKey("amount"))line+=" | 登记金额 "+item.get("amount");
        if(item.containsKey("source_label"))line+=" | 来源标签 "+item.get("source_label");
        if(item.containsKey("duration_seconds"))line+=" | 人工时长秒 "+item.get("duration_seconds")+" | 重叠关系 "+item.get("reconciliation");
        if(item.containsKey("source_capture_id"))line+=" | 来源随手记 "+item.get("source_capture_id");
        if(item.get("source_journal_id")!=null)line+=" | 来源日记 "+item.get("source_journal_id")+"@"+item.get("source_journal_revision");
        if(item.containsKey("source_review_state"))line+=" | 原文版本状态 "+item.get("source_review_state");
        if(item.containsKey("related_manual_finance")) {
            String linked=Objects.toString(item.get("related_manual_finance"));
            if(linked.length()>MAX_ITEM) { linked=linked.substring(0,MAX_ITEM)+"…";omission(omissions,day,type,"linked_context_truncated",1); }
            line+=" | 同一经历手工财务事实 "+linked+"（语境引用，不重复计入金额）";
        }
        if(text.length()+line.length()>MAX_CONTEXT-4000){omission(omissions,day,type,"context_limit",1);return;}
        text.append(line).append('\n');
        var copy=new LinkedHashMap<>(item);copy.put("source_type",type);copy.put("reference",reference);copy.put("text",detail);evidence.add(copy);
    }

    private static void omission(List<Map<String,Object>> target,LocalDate day,String type,String reason,long count) {
        for(var row:target)if(row.get("date").equals(day.toString())&&row.get("source_type").equals(type)&&row.get("reason").equals(reason)){
            if(count>0)row.put("count",((Number)row.get("count")).longValue()+count);return;
        }
        var row=new LinkedHashMap<String,Object>();row.put("date",day.toString());row.put("source_type",type);row.put("reason",reason);row.put("count",count);target.add(row);
    }

    public static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch(Exception ex) { throw new IllegalStateException(ex); }
    }
}
