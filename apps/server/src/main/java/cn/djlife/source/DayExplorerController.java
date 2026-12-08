package cn.djlife.source;

import cn.djlife.activity.ManicTimeController;
import cn.djlife.finance.FinanceDayService;
import cn.djlife.health.HealthService;
import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** One local read model for the visible date rail, selected original evidence and period statistics. */
@RestController
@RequestMapping("/api/v1/day-explorer")
public class DayExplorerController {
    private static final List<String> KINDS=List.of("source_diaries","manual_journals","captures","daily_events",
        "planned_tasks","completed_tasks","collections","finance_manual_records","finance_groups","app_activity");
    private final JdbcTemplate db;
    private final InsightController insight;
    private final FinanceDayService finance;
    private final ManicTimeController manicTime;
    private final HealthService health;
    public DayExplorerController(JdbcTemplate db,InsightController insight,FinanceDayService finance,
            ManicTimeController manicTime,HealthService health) {
        this.db=db;this.insight=insight;this.finance=finance;this.manicTime=manicTime;this.health=health;
    }
    private static Map<String,Object> map(Object... parts) {
        var result=new LinkedHashMap<String,Object>();
        for(int i=0;i<parts.length;i+=2)result.put((String)parts[i],parts[i+1]);
        return result;
    }
    private static long count(Object value){return value instanceof Number n?n.longValue():0L;}
    private static BigDecimal money(Object value){return value instanceof BigDecimal n?n:BigDecimal.ZERO;}
    private static String date(Object value){return value.toString();}
    private static void validate(LocalDate from,LocalDate to,LocalDate selectedFrom,LocalDate selectedTo,int offset,int limit) {
        if(from==null||to==null||selectedFrom==null||selectedTo==null||to.isBefore(from)||selectedTo.isBefore(selectedFrom)
            || ChronoUnit.DAYS.between(from,to)>30 || ChronoUnit.DAYS.between(selectedFrom,selectedTo)>30
            || selectedFrom.isBefore(from)||selectedTo.isAfter(to)||offset<0||limit<1||limit>100)
            throw new ApiException(400,"DAY_EXPLORER_RANGE_INVALID","请选择窗口内连续 1 至 31 天，且每页最多 100 条。");
    }
    @GetMapping
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> readHttp(@RequestParam LocalDate from,@RequestParam LocalDate to,
            @RequestParam(name="selected_from") LocalDate selectedFrom,
            @RequestParam(name="selected_to") LocalDate selectedTo,
            @RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="50") int limit,
            jakarta.servlet.http.HttpServletResponse response) {
        var timings=new LinkedHashMap<String,Long>();
        var result=readTimed(from,to,selectedFrom,selectedTo,offset,limit,timings);
        response.setHeader("Server-Timing",timings.entrySet().stream().map(e->e.getKey()+";dur="+String.format(java.util.Locale.ROOT,"%.3f",e.getValue()/1_000_000.0)).collect(java.util.stream.Collectors.joining(", ")));
        return result;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> read(LocalDate from,LocalDate to,LocalDate selectedFrom,LocalDate selectedTo,int offset,int limit) {
        return readTimed(from,to,selectedFrom,selectedTo,offset,limit,new LinkedHashMap<>());
    }
    private static void timed(Map<String,Long> timings,String name,long start){timings.put(name,System.nanoTime()-start);}
    private Map<String,Object> readTimed(LocalDate from,LocalDate to,LocalDate selectedFrom,LocalDate selectedTo,int offset,int limit,Map<String,Long> timings) {
        validate(from,to,selectedFrom,selectedTo,offset,limit);
        long phase=System.nanoTime();
        UUID batch=db.query("SELECT id FROM finance_batches ORDER BY created_at DESC,id DESC LIMIT 1",
            rs->rs.next()?(UUID)rs.getObject(1):null);
        var financeRead=batch==null?null:finance.readBatch(batch,from,to);
        timed(timings,"finance",phase);phase=System.nanoTime();
        @SuppressWarnings("unchecked") List<Map<String,Object>> coverageDays=
            (List<Map<String,Object>>)insight.contextRange(from,to,batch,financeRead).get("days");
        timed(timings,"context_range",phase);phase=System.nanoTime();
        @SuppressWarnings("unchecked") List<Map<String,Object>> healthDays=
            (List<Map<String,Object>>)health.railRange(from,to,timings).get("days");
        timed(timings,"health",phase);phase=System.nanoTime();
        List<Map<String,Object>> computerDays=manicTime.dailyTotals(from,to);
        timed(timings,"manic",phase);phase=System.nanoTime();
        var healthByDay=new HashMap<String,Map<String,Object>>();
        for(var item:healthDays)healthByDay.put(date(item.get("date")),item);
        var computerByDay=new HashMap<String,Map<String,Object>>();
        for(var item:computerDays)computerByDay.put(date(item.get("date")),item);
        var summaries=summaries(from,to);
        timed(timings,"summaries",phase);phase=System.nanoTime();
        var covers=covers(from,to);
        timed(timings,"covers",phase);
        var railDays=new ArrayList<Map<String,Object>>();
        var totals=new LinkedHashMap<String,Long>();for(String kind:KINDS)totals.put(kind,0L);
        long recordTotal=0,computerTotal=0,sleepTotal=0,stepsTotal=0;
        int computerCovered=0,sleepCovered=0,stepsCovered=0;
        for(var item:coverageDays) {
            String day=date(item.get("date"));
            var counts=new LinkedHashMap<String,Long>();long recordCount=0;
            for(String kind:KINDS) {
                long n=count(item.get(kind));counts.put(kind,n);
                if(!kind.equals("app_activity"))recordCount+=n;
                if(day.compareTo(selectedFrom.toString())>=0&&day.compareTo(selectedTo.toString())<=0)
                    totals.put(kind,totals.get(kind)+n);
            }
            var h=healthByDay.get(day);var c=computerByDay.get(day);
            Object sleep=h==null?null:h.get("sleep_minutes"),steps=h==null?null:h.get("steps");
            railDays.add(map("date",day,"counts",counts,"record_count",recordCount,
                "summary",summaries.get(day),"cover",covers.get(day),
                "health",map("sleep_minutes",sleep,"steps",steps,"coverage",h==null?"none":h.get("coverage")),
                "computer",map("total_seconds",c==null?null:c.get("total_seconds"),"available",c!=null)));
            if(day.compareTo(selectedFrom.toString())>=0&&day.compareTo(selectedTo.toString())<=0) {
                recordTotal+=recordCount;
                if(c!=null){computerCovered++;computerTotal+=count(c.get("total_seconds"));}
                if(sleep instanceof Number n){sleepCovered++;sleepTotal+=n.longValue();}
                if(steps instanceof Number n){stepsCovered++;stepsTotal+=n.longValue();}
            }
        }
        // Include every date that can contribute context evidence, including empty
        // documents, health-only days and links whose endpoints were deleted.
        phase=System.nanoTime();
        var evidenceDates=evidenceDates(selectedFrom,selectedTo);
        timed(timings,"evidence_dates",phase);
        for(var item:coverageDays) if(count(item.get("finance_groups"))>0) {
            var day=LocalDate.parse(date(item.get("date")));
            if(!day.isBefore(selectedFrom)&&!day.isAfter(selectedTo))evidenceDates.add(day);
        }
        phase=System.nanoTime();
        var allEvidence=new ArrayList<Map<String,Object>>();
        for(LocalDate day:evidenceDates) {
            @SuppressWarnings("unchecked") List<Map<String,Object>> evidence=(List<Map<String,Object>>)insight.context(day,batch,financeRead).get("evidence");
            for(var item:evidence){var dated=new LinkedHashMap<>(item);dated.put("date",day.toString());allEvidence.add(dated);}
        }
        timed(timings,"day_context",phase);
        int total=allEvidence.size(),start=Math.min(offset,total),end=Math.min(total,start+limit);
        var manual=db.queryForMap("SELECT count(*) FILTER (WHERE kind='expense') AS n,coalesce(sum(amount) FILTER (WHERE kind='expense'),0) AS amount FROM finance_manual_records WHERE deleted_at IS NULL AND event_date BETWEEN ? AND ?",selectedFrom,selectedTo);
        BigDecimal candidate=BigDecimal.ZERO;long candidateCount=0;
        if(batch!=null)for(LocalDate day=selectedFrom;!day.isAfter(selectedTo);day=day.plusDays(1)) {
            var counts=railDays.get((int)ChronoUnit.DAYS.between(from,day)).get("counts");
            @SuppressWarnings("unchecked") long groups=count(((Map<String,Object>)counts).get("finance_groups"));
            if(groups==0)continue;
            @SuppressWarnings("unchecked") Map<String,Object> summary=(Map<String,Object>)financeRead.daySummary(day).get("summary");
            candidate=candidate.add(money(summary.get("candidate_expense")));
            candidateCount+=count(summary.get("candidate_expense_group_count"));
        }
        var stats=map("records",map("total",recordTotal,"by_type",totals),
            "spending",map("manual_expense_amount",manual.get("amount"),"manual_count",count(manual.get("n")),
                "candidate_expense_amount",batch==null?null:candidate,"candidate_count",batch==null?null:candidateCount,
                "batch_id",batch==null?null:batch.toString(),"mode","separate_not_additive"),
            "computer",map("total_seconds",computerCovered==0?null:computerTotal,"covered_days",computerCovered),
            "sleep",map("total_asleep_minutes",sleepCovered==0?null:sleepTotal,"covered_days",sleepCovered),
            "steps",map("total",stepsCovered==0?null:stepsTotal,"covered_days",stepsCovered));
        return map("rail",map("from",from.toString(),"to",to.toString(),"days",railDays),
            "selection",map("from",selectedFrom.toString(),"to",selectedTo.toString(),"items",allEvidence.subList(start,end),
                "total",total,"offset",offset,"limit",limit,"has_more",end<total),"stats",stats);
    }
    private SortedSet<LocalDate> evidenceDates(LocalDate from,LocalDate to) {
        String sql="SELECT day FROM ("+
            "SELECT document_date AS day FROM source_documents WHERE present=true "+
            "UNION SELECT journal_date FROM journals WHERE deleted_at IS NULL "+
            "UNION SELECT coalesce(occurred_on,(created_at AT TIME ZONE 'Asia/Shanghai')::date) FROM captures WHERE deleted_at IS NULL "+
            "UNION SELECT event_date FROM daily_events WHERE deleted_at IS NULL "+
            "UNION SELECT planned_date FROM tasks "+
            "UNION SELECT (completed_at AT TIME ZONE 'Asia/Shanghai')::date FROM tasks WHERE status='done' "+
            "UNION SELECT occurred_on FROM collections WHERE deleted_at IS NULL "+
            "UNION SELECT event_date FROM finance_manual_records WHERE deleted_at IS NULL "+
            "UNION SELECT o.observed_date FROM health_observations o CROSS JOIN health_knowledge_policy p WHERE p.enabled AND ((o.metric='sleep' AND p.allow_sleep) OR (o.metric='heart_rate' AND p.allow_heart_rate) OR (o.metric='daily_activity' AND p.allow_activity) OR (o.metric='spo2' AND p.allow_spo2) OR (o.metric='stress' AND p.allow_stress) OR (o.metric='workouts' AND p.allow_workouts)) "+
            "UNION SELECT e.event_date FROM record_links l JOIN daily_events e ON e.id=l.left_id JOIN finance_manual_records f ON f.id=l.right_id WHERE l.deleted_at IS NULL "+
            "UNION SELECT f.event_date FROM record_links l JOIN daily_events e ON e.id=l.left_id JOIN finance_manual_records f ON f.id=l.right_id WHERE l.deleted_at IS NULL"+
            ") dates WHERE day BETWEEN ? AND ? ORDER BY day";
        var result=new TreeSet<LocalDate>();
        for(var row:db.queryForList(sql,from,to))result.add(((java.sql.Date)row.get("day")).toLocalDate());
        return result;
    }
    private Map<String,Map<String,Object>> summaries(LocalDate from,LocalDate to) {
        String sql="SELECT day,source_type,id,revision,left(btrim(body),1600) AS text FROM (SELECT DISTINCT ON (day) day,source_type,id,revision,body FROM ("+
            "SELECT document_date AS day,'source' AS source_type,id,revision,body,1 AS priority FROM source_documents WHERE present=true AND document_date BETWEEN ? AND ? AND length(btrim(body))>0 "+
            "UNION ALL SELECT journal_date,'journal',id,revision,body,2 FROM journals WHERE deleted_at IS NULL AND journal_date BETWEEN ? AND ? AND length(btrim(body))>0 "+
            "UNION ALL SELECT coalesce(occurred_on,(created_at AT TIME ZONE 'Asia/Shanghai')::date),'capture',id,revision,content,3 FROM captures WHERE deleted_at IS NULL AND coalesce(occurred_on,(created_at AT TIME ZONE 'Asia/Shanghai')::date) BETWEEN ? AND ? AND length(btrim(content))>0 "+
            "UNION ALL SELECT event_date,'daily_event',id,revision,body,4 FROM daily_events WHERE deleted_at IS NULL AND event_date BETWEEN ? AND ? AND length(btrim(body))>0"+
            ") entries ORDER BY day,priority,id) selected ORDER BY day";
        var result=new HashMap<String,Map<String,Object>>();
        for(var row:db.queryForList(sql,from,to,from,to,from,to,from,to)) {
            String day=row.get("day").toString(),type=row.get("source_type").toString();
            result.putIfAbsent(day,map("text",row.get("text"),"source_type",type,
                "reference",type+":"+row.get("id")+"@"+row.get("revision")));
        }
        return result;
    }
    private Map<String,Map<String,Object>> covers(LocalDate from,LocalDate to) {
        String sql="SELECT DISTINCT ON (c.occurred_on) c.occurred_on AS day,c.id AS collection_id,i.id AS image_id FROM collections c JOIN collection_images i ON i.collection_id=c.id AND i.deleted_at IS NULL WHERE c.deleted_at IS NULL AND c.occurred_on BETWEEN ? AND ? ORDER BY c.occurred_on,c.created_at,c.id,i.created_at,i.id";
        var result=new HashMap<String,Map<String,Object>>();
        for(var row:db.queryForList(sql,from,to)) {
            String collection=row.get("collection_id").toString(),image=row.get("image_id").toString();
            result.put(row.get("day").toString(),map("collection_id",collection,"image_id",image,
                "url","/api/v1/collections/"+collection+"/images/"+image+"/content"));
        }
        return result;
    }
}
