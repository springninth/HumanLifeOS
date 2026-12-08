package cn.djlife.analysis;

import cn.djlife.finance.FinanceAnalysisController;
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

/** Daily read projection; existing financial classification and health normalization remain authoritative. */
@RestController
@RequestMapping("/api/v1/statistics-workspace")
public class StatisticsWorkspaceController {
    private final JdbcTemplate db;
    private final FinanceAnalysisController financeAnalysis;
    private final FinanceDayService financeDays;
    private final HealthService health;
    public StatisticsWorkspaceController(JdbcTemplate db,FinanceAnalysisController financeAnalysis,
            FinanceDayService financeDays,HealthService health) {
        this.db=db;this.financeAnalysis=financeAnalysis;this.financeDays=financeDays;this.health=health;
    }
    private static Map<String,Object> map(Object... parts) {
        var out=new LinkedHashMap<String,Object>();
        for(int i=0;i<parts.length;i+=2)out.put((String)parts[i],parts[i+1]);
        return out;
    }
    private static long count(Object value){return value instanceof Number n?n.longValue():0L;}
    private static BigDecimal money(Object value){return value instanceof BigDecimal n?n:BigDecimal.ZERO;}
    private static UUID batch(String raw) {
        if(raw==null||raw.isBlank())return null;
        try{return UUID.fromString(raw);}catch(IllegalArgumentException e){throw new ApiException(400,"INVALID_FINANCE_BATCH","账单批次编号无效。");}
    }
    @GetMapping
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> read(@RequestParam LocalDate from,@RequestParam LocalDate to,
            @RequestParam(required=false) String batch) {
        if(from==null||to==null||to.isBefore(from)||ChronoUnit.DAYS.between(from,to)>730)
            throw new ApiException(400,"STATISTICS_RANGE_INVALID","统计范围最多连续 731 天。");
        UUID batchId=batch(batch);
        if(batchId!=null && !Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM finance_batches WHERE id=?)",Boolean.class,batchId)))
            throw new ApiException(404,"FINANCE_BATCH_NOT_FOUND","找不到指定账单批次。");
        var records=recordCounts(from,to);
        var manual=manualFinance(from,to);
        var manictime=manicTime(from,to);
        var healthDays=healthDays(from,to);
        var candidateAmounts=new HashMap<String,Map<String,Object>>();
        var candidateCoverage=new HashMap<String,Map<String,Object>>();
        var ledger=new HashMap<String,Map<String,Object>>();
        if(batchId!=null) {
            @SuppressWarnings("unchecked") List<Map<String,Object>> daily=(List<Map<String,Object>>)financeAnalysis.analysis(batchId,from.toString(),to.toString()).get("daily");
            for(var row:daily)candidateAmounts.put(row.get("key").toString(),row);
            @SuppressWarnings("unchecked") List<Map<String,Object>> groups=(List<Map<String,Object>>)financeDays.days(batchId).get("items");
            for(var row:groups)candidateCoverage.put(row.get("date").toString(),row);
            for(var row:db.queryForList("SELECT event_date::text AS date,count(*) AS event_count,count(*) FILTER (WHERE kind='expense') AS expense_count,coalesce(sum(amount) FILTER (WHERE kind='expense'),0) AS expense FROM finance_ledger_events WHERE batch_id=? AND active AND event_date BETWEEN ? AND ? GROUP BY event_date",batchId,from,to))
                ledger.put(row.get("date").toString(),row);
        }
        var days=new ArrayList<Map<String,Object>>();
        var coverage=map("days",(int)ChronoUnit.DAYS.between(from,to)+1,"record_days",0,"manual_expense_days",0,
            "candidate_expense_days",0,"ledger_expense_days",0,"manictime_days",0,"sleep_days",0,
            "heart_rate_days",0,"steps_days",0,"spo2_days",0,"stress_days",0,"workouts_days",0);
        for(LocalDate day=from;!day.isAfter(to);day=day.plusDays(1)) {
            String key=day.toString();var m=manual.get(key);var c=candidateCoverage.get(key);
            var ca=candidateAmounts.get(key);var l=ledger.get(key);var mt=manictime.get(key);var h=healthDays.get(key);
            long recordCount=records.getOrDefault(key,0L),hrSamples=h==null?0:count(h.get("heart_rate_samples")),spo2Samples=h==null?0:count(h.get("spo2_samples")),stressSamples=h==null?0:count(h.get("stress_samples")),workoutCount=h==null?0:count(h.get("workout_count"));
            Object sleep=h==null?null:h.get("sleep_minutes"),steps=h==null?null:h.get("steps");
            boolean manualCovered=m!=null,candidateCovered=batchId!=null&&c!=null,ledgerCovered=batchId!=null&&l!=null,
                computerCovered=mt!=null,sleepCovered=sleep instanceof Number,heartCovered=hrSamples>0,stepsCovered=steps instanceof Number,
                spo2Covered=spo2Samples>0,stressCovered=stressSamples>0,workoutsCovered=workoutCount>0;
            Map<String,Object> covered=map("records",true,"manual_expense",manualCovered,
                "candidate_expense",candidateCovered,"ledger_expense",ledgerCovered,"manictime",computerCovered,
                "sleep",sleepCovered,"heart_rate",heartCovered,"steps",stepsCovered,
                "spo2",spo2Covered,"stress",stressCovered,"workouts",workoutsCovered);
            for(var field:List.of("records","manual_expense","candidate_expense","ledger_expense","manictime","sleep","heart_rate","steps","spo2","stress","workouts"))
                if(Boolean.TRUE.equals(covered.get(field)) && (!field.equals("records") || recordCount>0)) {
                    String counter=field.equals("records")?"record_days":field+"_days";
                    coverage.put(counter,count(coverage.get(counter))+1);
                }
            var samples=map("records",recordCount,"manual_expense_records",m==null?0:count(m.get("expense_count")),
                "candidate_groups",batchId==null?null:c==null?0:count(c.get("group_count")),
                "ledger_events",batchId==null?null:l==null?0:count(l.get("event_count")),
                "manictime_day",computerCovered?1:0,"sleep_day",sleepCovered?1:0,
                "heart_rate_samples",heartCovered?hrSamples:null,"steps_day",stepsCovered?1:0,
                "spo2_samples",spo2Samples,"stress_samples",stressSamples,"workout_sessions",workoutCount);
            days.add(map("date",key,"record_count",recordCount,
                "manual_expense",manualCovered?m.get("expense"):null,
                "candidate_expense",candidateCovered?(ca==null?BigDecimal.ZERO:money(ca.get("amount"))):null,
                "ledger_expense",ledgerCovered?l.get("expense"):null,
                "manictime_seconds",computerCovered?mt.get("total_seconds"):null,
                "sleep_minutes",sleep,"heart_rate_avg_bpm",heartCovered?h.get("heart_rate_avg_bpm"):null,
                "heart_rate_samples",heartCovered?hrSamples:null,"steps",steps,
                "spo2_avg_pct",spo2Covered?h.get("spo2_avg_pct"):null,"spo2_samples",spo2Samples,
                "stress_avg_score",stressCovered?h.get("stress_avg_score"):null,"stress_samples",stressSamples,
                "workout_minutes",workoutsCovered?h.get("workout_minutes"):null,"workout_count",workoutCount,
                "covered",covered,"sample_counts",samples));
        }
        var definitions=map("record_count","当前已索引的日期证据条目数；0 不证明当天没有生活活动。",
            "manual_expense","手工财务记录的支出合计；没有手工记录时为缺值。",
            "candidate_expense","指定导入批次规则筛选的候选支出；不是确认消费。空批次不读取。",
            "ledger_expense","指定批次已整理且仍有效的 expense 事件毛支出；退款单独记账，不在此抵扣。",
            "manictime_seconds","ManicTime 前台应用观测累计秒数，不是注意力或 Steam 游戏时长。",
            "sleep_minutes","Mi Fitness 有记录的醒来日实际睡眠分钟；同夜快照沿健康投影去重。",
            "heart_rate_avg_bpm","本地已同步心率样本算术平均，仅样本存在时展示。",
            "steps","Mi Fitness 有记录的每日步数。",
            "spo2_avg_pct","Mi Fitness 已同步血氧样本百分数的日均值；无样本为缺值，不作医疗判断。",
            "stress_avg_score","Mi Fitness 已同步压力分数的日均值，0 是有效观测；无样本为缺值，不推断等级。",
            "workout_minutes","Mi Fitness 专项运动按开始日归属，累计来源时长分钟；有记录的 0 与无记录缺值分开。",
            "spo2_samples","当天已同步血氧样本数；0 表示当前没有样本。",
            "stress_samples","当天已同步压力样本数；0 表示当前没有样本。",
            "workout_count","当天按开始日归属的专项运动时段数；0 表示当前没有时段。",
            "finance","手工、候选、已整理账本三种口径分列，不能相加。",
            "covered","按指标表示当天有对应来源观测；记录库每天均可查询，0 仅表示当前没有已索引条目。");
        return map("from",from.toString(),"to",to.toString(),"batch_id",batchId==null?null:batchId.toString(),
            "days",days,"coverage",coverage,"projects",projects(from,to),"definitions",definitions);
    }
    private Map<String,Object> projects(LocalDate from,LocalDate to) {
        long activeCount=count(db.queryForObject("SELECT count(*) FROM projects WHERE status='active'",Long.class));
        long completedInRange=count(db.queryForObject("SELECT count(*) FROM projects WHERE status='completed' AND coalesce(end_date,(completed_at AT TIME ZONE 'Asia/Shanghai')::date) BETWEEN ? AND ?",Long.class,from,to));
        long startedInRange=count(db.queryForObject("SELECT count(*) FROM projects WHERE status<>'archived' AND start_date BETWEEN ? AND ?",Long.class,from,to));
        String sql="""
            SELECT p.id, p.title, p.status, p.start_date, p.end_date, p.completed_at,
                   (SELECT count(*) FROM tasks t WHERE t.project_id=p.id) AS tasks_total,
                   (SELECT count(*) FROM tasks t WHERE t.project_id=p.id AND t.status='done') AS tasks_done,
                   (SELECT count(*) FROM tasks t WHERE t.project_id=p.id AND t.status='done'
                    AND (t.completed_at AT TIME ZONE 'Asia/Shanghai')::date BETWEEN ? AND ?) AS tasks_done_in_range,
                   (SELECT count(*) FROM understanding_associations a JOIN understanding_jobs j ON j.id=a.job_id
                    WHERE a.status='accepted' AND coalesce(a.bound_target_type,a.target_type)='project'
                      AND coalesce(a.bound_target_id,a.target_id)=p.id
                      AND j.source_date BETWEEN ? AND ?) AS linked_records_in_range
            FROM projects p
            WHERE p.status<>'archived'
              AND (
                p.status='active'
                OR (p.start_date IS NOT NULL AND p.start_date<=? AND coalesce(p.end_date,(p.completed_at AT TIME ZONE 'Asia/Shanghai')::date,p.start_date)>=?)
                OR coalesce(p.end_date,(p.completed_at AT TIME ZONE 'Asia/Shanghai')::date) BETWEEN ? AND ?
                OR p.start_date BETWEEN ? AND ?
                OR EXISTS (SELECT 1 FROM tasks t WHERE t.project_id=p.id AND t.status='done' AND (t.completed_at AT TIME ZONE 'Asia/Shanghai')::date BETWEEN ? AND ?)
                OR EXISTS (SELECT 1 FROM understanding_associations a JOIN understanding_jobs j ON j.id=a.job_id WHERE a.status='accepted' AND coalesce(a.bound_target_type,a.target_type)='project' AND coalesce(a.bound_target_id,a.target_id)=p.id AND j.source_date BETWEEN ? AND ?)
              )
            ORDER BY (p.status='active') DESC,(p.status='paused') DESC,
                     coalesce(p.end_date,(p.completed_at AT TIME ZONE 'Asia/Shanghai')::date,p.start_date,p.updated_at::date) DESC,
                     p.updated_at DESC,p.id
            LIMIT 50
            """;
        var items=db.queryForList(sql,from,to,from,to,to,from,from,to,from,to,from,to,from,to)
            .stream().map(CommandBus::normalize).toList();
        return map("active_count",activeCount,"completed_in_range",completedInRange,"started_in_range",startedInRange,"items",items);
    }
    private Map<String,Long> recordCounts(LocalDate from,LocalDate to) {
        String sql="WITH entries AS ("+
            "SELECT document_date AS day FROM source_documents WHERE present=true AND length(btrim(body))>0 "+
            "UNION ALL SELECT journal_date FROM journals WHERE deleted_at IS NULL AND length(btrim(body))>0 "+
            "UNION ALL SELECT coalesce(occurred_on,(created_at AT TIME ZONE 'Asia/Shanghai')::date) FROM captures WHERE deleted_at IS NULL "+
            "UNION ALL SELECT event_date FROM daily_events WHERE deleted_at IS NULL "+
            "UNION ALL SELECT planned_date FROM tasks WHERE planned_date IS NOT NULL "+
            "UNION ALL SELECT (completed_at AT TIME ZONE 'Asia/Shanghai')::date FROM tasks WHERE status='done' AND completed_at IS NOT NULL "+
            "UNION ALL SELECT start_date FROM projects WHERE status<>'archived' AND start_date IS NOT NULL "+
            "UNION ALL SELECT coalesce(end_date,(completed_at AT TIME ZONE 'Asia/Shanghai')::date) FROM projects WHERE status='completed' AND coalesce(end_date,(completed_at AT TIME ZONE 'Asia/Shanghai')::date) IS NOT NULL "+
            "UNION ALL SELECT occurred_on FROM collections WHERE deleted_at IS NULL AND occurred_on IS NOT NULL "+
            "UNION ALL SELECT event_date FROM finance_manual_records WHERE deleted_at IS NULL) "+
            "SELECT day::text AS date,count(*) AS n FROM entries WHERE day BETWEEN ? AND ? GROUP BY day";
        var out=new HashMap<String,Long>();
        for(var row:db.queryForList(sql,from,to))out.put(row.get("date").toString(),count(row.get("n")));
        return out;
    }
    private Map<String,Map<String,Object>> manualFinance(LocalDate from,LocalDate to) {
        var out=new HashMap<String,Map<String,Object>>();
        for(var row:db.queryForList("SELECT event_date::text AS date,count(*) AS record_count,count(*) FILTER (WHERE kind='expense') AS expense_count,coalesce(sum(amount) FILTER (WHERE kind='expense'),0) AS expense FROM finance_manual_records WHERE deleted_at IS NULL AND event_date BETWEEN ? AND ? GROUP BY event_date",from,to))
            out.put(row.get("date").toString(),row);
        return out;
    }
    private Map<String,Map<String,Object>> manicTime(LocalDate from,LocalDate to) {
        var out=new HashMap<String,Map<String,Object>>();
        for(var row:db.queryForList("SELECT activity_date::text AS date,total_seconds FROM manictime_days WHERE activity_date BETWEEN ? AND ?",from,to))
            out.put(row.get("date").toString(),row);
        return out;
    }
    private Map<String,Map<String,Object>> healthDays(LocalDate from,LocalDate to) {
        var out=new HashMap<String,Map<String,Object>>();
        for(LocalDate cursor=from;!cursor.isAfter(to);) {
            LocalDate end=cursor.plusDays(30).isAfter(to)?to:cursor.plusDays(30);
            @SuppressWarnings("unchecked") List<Map<String,Object>> values=(List<Map<String,Object>>)health.range(cursor,end).get("days");
            for(var row:values)out.put(row.get("date").toString(),row);
            cursor=end.plusDays(1);
        }
        return out;
    }
}
