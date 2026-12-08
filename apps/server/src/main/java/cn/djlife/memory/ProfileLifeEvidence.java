package cn.djlife.memory;

import cn.djlife.activity.ManicTimeController;
import cn.djlife.analysis.StatisticsWorkspaceController;
import cn.djlife.health.HealthService;
import cn.djlife.finance.FinanceDayService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

/** Read-only, aggregate evidence for profile synthesis. Missing observations stay missing. */
@Service
public class ProfileLifeEvidence {
    private final StatisticsWorkspaceController statistics;
    private final ManicTimeController manicTime;
    private final HealthService health;
    private final JdbcTemplate db;
    private final FinanceDayService financeDays;

    public ProfileLifeEvidence(StatisticsWorkspaceController statistics, ManicTimeController manicTime,
                               HealthService health, JdbcTemplate db, FinanceDayService financeDays) {
        this.statistics=statistics; this.manicTime=manicTime; this.health=health; this.db=db; this.financeDays=financeDays;
    }

    public List<Map<String,Object>> collect(LocalDate from, LocalDate to) {
        if (from==null || to==null || to.isBefore(from) || to.toEpochDay()-from.toEpochDay()>=730)
            throw new IllegalArgumentException("证据日期范围须为 1 至 730 天");
        var batches=db.queryForList("SELECT id FROM finance_batches ORDER BY created_at DESC,id DESC LIMIT 1", UUID.class);
        String batch=batches.isEmpty()?null:batches.get(0).toString();
        Map<String,Object> data=statistics.read(from,to,batch);
        @SuppressWarnings("unchecked") List<Map<String,Object>> days=(List<Map<String,Object>>)data.get("days");
        var result=new ArrayList<Map<String,Object>>();

        addFinance(result,days,from,to,batch);

        var policy=health.knowledgePolicy();
        if(Boolean.TRUE.equals(policy.get("enabled"))) {
            @SuppressWarnings("unchecked") List<String> allowed=(List<String>)policy.get("allowed_metrics");
            var h=new LinkedHashMap<String,Object>(); var fields=new ArrayList<String>();
            if(allowed.contains("activity")) metric(h,fields,days,"steps","设备步数",false);
            if(allowed.contains("sleep")) metric(h,fields,days,"sleep_minutes","睡眠分钟",false);
            if(allowed.contains("heart_rate")) metric(h,fields,days,"heart_rate_avg_bpm","每日心率样本均值",false);
            if(allowed.contains("spo2")) metric(h,fields,days,"spo2_avg_pct","每日血氧样本均值",false);
            if(allowed.contains("stress")) metric(h,fields,days,"stress_avg_score","每日设备压力分数均值",false);
            if(allowed.contains("workouts")) metric(h,fields,days,"workout_minutes","专项运动分钟",false);
            if(!h.isEmpty()) {
                h.put("说明","仅包含已授权的设备观测；缺失日期未补零，日均按有观测的日期计算，不作诊断。");
                var last=lastDate(days,fields);
                add(result,"health","健康设备记录",from,to,last,h,"#health?from="+from+"&to="+to+"&date="+last);
            }
        }
        var trend=manicTime.trend(from,to);
        @SuppressWarnings("unchecked") List<Map<String,Object>> computerDays=(List<Map<String,Object>>)trend.get("daily");
        if(!computerDays.isEmpty()) {
            var summary=new LinkedHashMap<String,Object>();
            addMetric(summary,computerDays,"total_seconds","前台应用观测秒数",true);
            @SuppressWarnings("unchecked") List<Map<String,Object>> apps=(List<Map<String,Object>>)trend.get("applications");
            var top=new ArrayList<Map<String,Object>>();
            for(var app:apps.subList(0,Math.min(8,apps.size()))) top.add(Map.of("名称",app.get("name"),"秒数",app.get("seconds")));
            if(!top.isEmpty())summary.put("主要应用",top);
            summary.put("说明","ManicTime 前台应用观测，不等于注意力或实际工作时长；只覆盖已采集日期。");
            add(result,"computer","电脑前台活动",from,to,computerDays.get(computerDays.size()-1).get("date").toString(),summary,
                "#analytics?from="+from+"&to="+to);
        }
        addRecordedObjects(result,from,to);
        return result;
    }

    private static void addFinance(List<Map<String,Object>> result,List<Map<String,Object>> days,
                                   LocalDate from,LocalDate to,String batch) {
        var finance=new LinkedHashMap<String,Object>();
        addMetric(finance,days,"manual_expense","手工记录支出",true);
        addMetric(finance,days,"ledger_expense","最新导入批次已整理流水毛支出",true);
        addMetric(finance,days,"candidate_expense","最新导入批次待核候选支出",true);
        if(!finance.isEmpty()) {
            finance.put("说明","手工、已整理流水与候选账单分别统计，可能重复，不能相加；候选并非确认消费，批次不代表完整收支。");
            add(result,"finance","财务记录",from,to,lastDate(days,List.of("manual_expense","ledger_expense","candidate_expense")),finance,
                "#analytics?from="+from+"&to="+to+(batch==null?"":"&batch="+batch));
        }

    }

    private void addRecordedObjects(List<Map<String,Object>> result,LocalDate from,LocalDate to) {
        var activeProjects=db.queryForList("""
            SELECT title,start_date::text AS start_date FROM projects
            WHERE status='active' ORDER BY start_date DESC NULLS LAST,updated_at DESC,id LIMIT 30
            """);
        var completedProjects=db.queryForList("""
            SELECT title,start_date::text AS start_date,
                coalesce(end_date,(completed_at AT TIME ZONE 'Asia/Shanghai')::date)::text AS end_date
            FROM projects
            WHERE status='completed' AND coalesce(end_date,(completed_at AT TIME ZONE 'Asia/Shanghai')::date) BETWEEN ? AND ?
            ORDER BY coalesce(end_date,(completed_at AT TIME ZONE 'Asia/Shanghai')::date) DESC,updated_at DESC,id LIMIT 30
            """,from,to);
        var startedProjects=db.queryForList("""
            SELECT title,status,start_date::text AS start_date,end_date::text AS end_date
            FROM projects WHERE status<>'archived' AND start_date BETWEEN ? AND ?
            ORDER BY start_date DESC,updated_at DESC,id LIMIT 30
            """,from,to);
        var task=db.queryForMap("""
            SELECT count(*) AS completed,count(DISTINCT project_id) AS projects,
                max((completed_at AT TIME ZONE 'Asia/Shanghai')::date)::text AS observed_to
            FROM tasks WHERE status='done' AND (completed_at AT TIME ZONE 'Asia/Shanghai')::date BETWEEN ? AND ?
            """,from,to);
        var linked=db.queryForMap("""
            SELECT count(*) AS linked_count,max(j.source_date)::text AS observed_to
            FROM understanding_associations a JOIN understanding_jobs j ON j.id=a.job_id
            WHERE a.status='accepted' AND coalesce(a.bound_target_type,a.target_type) IN ('project','task')
              AND j.source_date BETWEEN ? AND ?
            """,from,to);
        long completedTasks=task.get("completed") instanceof Number n?n.longValue():0L;
        long linkedCount=linked.get("linked_count") instanceof Number n?n.longValue():0L;
        if(!activeProjects.isEmpty()||!completedProjects.isEmpty()||!startedProjects.isEmpty()||completedTasks>0) {
            var summary=new LinkedHashMap<String,Object>();
            if(!activeProjects.isEmpty()) {
                var items=new ArrayList<Map<String,Object>>();
                for(var row:activeProjects) {
                    var item=new LinkedHashMap<String,Object>();
                    item.put("名称",row.get("title"));
                    if(row.get("start_date")!=null)item.put("开始日期",row.get("start_date"));
                    items.add(item);
                }
                summary.put("进行中项目",items);
            }
            if(!completedProjects.isEmpty()) {
                var items=new ArrayList<Map<String,Object>>();
                for(var row:completedProjects) {
                    var item=new LinkedHashMap<String,Object>();
                    item.put("名称",row.get("title"));
                    if(row.get("start_date")!=null)item.put("开始日期",row.get("start_date"));
                    item.put("结束日期",row.get("end_date"));
                    items.add(item);
                }
                summary.put("期内完成项目",items);
            }
            if(!startedProjects.isEmpty()) {
                var items=new ArrayList<Map<String,Object>>();
                for(var row:startedProjects) {
                    var item=new LinkedHashMap<String,Object>();
                    item.put("名称",row.get("title"));
                    item.put("状态",row.get("status"));
                    item.put("开始日期",row.get("start_date"));
                    if(row.get("end_date")!=null)item.put("结束日期",row.get("end_date"));
                    items.add(item);
                }
                summary.put("期内开始项目",items);
            }
            summary.put("有完成时间的任务",completedTasks);
            summary.put("任务所属项目数",task.get("projects"));
            summary.put("期内关联记录数",linkedCount);
            String observed=null;
            for(Object candidate:List.of(
                Objects.toString(task.get("observed_to"),""),
                Objects.toString(linked.get("observed_to"),""),
                completedProjects.stream().map(r->Objects.toString(r.get("end_date"),"")).max(String::compareTo).orElse(""),
                startedProjects.stream().map(r->Objects.toString(r.get("start_date"),"")).max(String::compareTo).orElse("")
            )) {
                String value=candidate.toString();
                if(!value.isBlank()&&(observed==null||value.compareTo(observed)>0))observed=value;
            }
            add(result,"projects","项目与任务",from,to,observed,summary,"#projects");
        }
        var objects=db.queryForList("""
            SELECT kind,count(*) AS count,max(occurred_on)::text AS observed_to FROM collections
            WHERE deleted_at IS NULL AND occurred_on BETWEEN ? AND ? GROUP BY kind ORDER BY kind
            """,from,to);
        var labels=Map.of("device","设备","box","盒或包装","game","游戏藏品","photo","照片记录",
            "ticket","票据","trip","出行","other","其他");
        if(!objects.isEmpty()) {
            var grouped=new LinkedHashMap<String,Object>();
            for(var row:objects)grouped.put(labels.getOrDefault(row.get("kind").toString(),"其他"),row.get("count"));
            String last=objects.stream().map(row->row.get("observed_to").toString()).max(String::compareTo).orElseThrow();
            add(result,"objects","物品与足迹",from,to,last,grouped,"#collections");
        }
        var games=db.queryForMap("""
            SELECT count(DISTINCT g.appid) AS games,max((g.last_played_at AT TIME ZONE 'Asia/Shanghai')::date)::text AS observed_to
            FROM steam_local_games g JOIN steam_local_snapshots s ON s.id=g.snapshot_id
            WHERE s.id=(SELECT max(id) FROM steam_local_snapshots WHERE account_name=s.account_name)
              AND (g.last_played_at AT TIME ZONE 'Asia/Shanghai')::date BETWEEN ? AND ?
            """,from,to);
        if(games.get("observed_to")!=null) {
            add(result,"games","Steam 最近游玩线索",from,to,games.get("observed_to").toString(),
                Map.of("有最近游玩时间的游戏数",games.get("games"),"说明","镜像中的最近时间只作线索，不推算游玩时长或次数。"),"#steam");
        }
    }

    /** Adds a bounded selection of dated purchase clues for a stage narrative. */
    public List<Map<String,Object>> collectForTopic(LocalDate from, LocalDate to) {
        var result=collect(from,to);
        var examples=new ArrayList<Map<String,Object>>();
        for(var row:db.queryForList("SELECT event_date::text AS date,title,amount FROM finance_manual_records " +
                "WHERE deleted_at IS NULL AND kind='expense' AND event_date BETWEEN ? AND ? " +
                "ORDER BY event_date DESC,created_at DESC,id DESC LIMIT 60",from,to)) {
            String name=safeName(row.get("title"));
            if(name!=null)examples.add(purchase(row.get("date"),name,row.get("amount"),"manual","用户手工记录"));
            if(examples.size()>=6)break;
        }
        var batches=db.queryForList("SELECT id FROM finance_batches ORDER BY created_at DESC,id DESC LIMIT 1",UUID.class);
        UUID batch=batches.isEmpty()?null:batches.get(0);
        if(batch!=null) {
            var organizedIds=new HashSet<String>();
            var organized=db.queryForList("SELECT group_id::text AS group_id,event_date::text AS date,title,amount,origin " +
                "FROM finance_ledger_events WHERE batch_id=? AND active AND kind='expense' AND event_date BETWEEN ? AND ? " +
                "ORDER BY event_date DESC,created_at DESC,id DESC",batch,from,to);
            for(var row:organized) {
                organizedIds.add(row.get("group_id").toString());
                String name=safeName(row.get("title"));
                if(name!=null && examples.stream().filter(e->"organized".equals(e.get("status"))).count()<6)
                    examples.add(purchase(row.get("date"),name,row.get("amount"),"organized","已整理流水，规则整理不等于用户确认"));
            }
            var read=financeDays.readBatch(batch,from,to);
            @SuppressWarnings("unchecked") List<Map<String,Object>> dates=(List<Map<String,Object>>)read.days().get("items");
            int checked=0, added=0;
            // Recent observed days are bounded to avoid loading an unbounded number of examples.
            for(int i=dates.size()-1;i>=0 && checked<60 && added<8;i--) {
                LocalDate day=LocalDate.parse(dates.get(i).get("date").toString());
                if(day.isAfter(to)||day.isBefore(from))continue;
                checked++;
                @SuppressWarnings("unchecked") List<Map<String,Object>> items=(List<Map<String,Object>>)read.daySummary(day).get("items");
                for(var item:items) {
                    if(!"candidate_expense".equals(item.get("classification")) || organizedIds.contains(Objects.toString(item.get("id"))) || !(item.get("amount") instanceof Number))continue;
                    String source=Objects.toString(item.get("description_source"),"");
                    String name=Set.of("商品名称","商品","商品说明","商品描述").contains(source)?safeName(item.get("description")):null;
                    String kind="商品描述";
                    if(name==null) {name=safeName(item.get("merchant"));kind="交易对方";}
                    if(name==null) {name=safeName(item.get("category"));kind="推测品类";}
                    if(name==null)continue;
                    examples.add(purchase(day.toString(),name,item.get("amount"),"candidate",kind+"；候选账单，尚未确认消费"));
                    if(++added>=8)break;
                }
            }
        }
        if(!examples.isEmpty()) {
            var summary=new LinkedHashMap<String,Object>();
            summary.put("代表性购买线索",examples);
            summary.put("说明","仅选取部分范围内有日期的记录，不代表全部购买；手工、已整理流水和候选分列，可能重复，不能相加。候选名称仅为来源描述、交易对方或推测品类，不应推断具体商品。");
            String observed=examples.stream().map(e->e.get("date").toString()).max(String::compareTo).orElse(null);
            add(result,"finance","阶段购买线索",from,to,observed,summary,
                "#analytics?from="+from+"&to="+to+(batch==null?"":"&batch="+batch));
            result.get(result.size()-1).put("id","finance-purchases:"+from+":"+to);
        }
        return result;
    }
    private static Map<String,Object> purchase(Object date,String name,Object amount,String status,String basis) {
        var result=new LinkedHashMap<String,Object>();
        result.put("date",date.toString());result.put("name",name);result.put("amount",amount);
        result.put("status",status);result.put("basis",basis);return result;
    }
    private static String safeName(Object raw) {
        if(raw==null)return null;
        String value=raw.toString().replaceAll("\\s+"," ").strip();
        if(value.isBlank() || value.length()>80 || value.matches(".*\\d{7,}.*") ||
                value.matches("(?i).*(https?://|@|转账|转入|转出|充值|退款|退货|退回|提现|还款).*" ) ||
                Set.of("交易对方未填","其他/待判","其他","未知","商品","消费","支出").contains(value))return null;
        return value;
    }
    private static void metric(Map<String,Object> target,List<String> fields,List<Map<String,Object>> days,String key,String label,boolean sum) {
        if(addMetric(target,days,key,label,sum))fields.add(key);
    }
    private static boolean addMetric(Map<String,Object> target,List<Map<String,Object>> days,String key,String label,boolean includeSum) {
        BigDecimal total=BigDecimal.ZERO; int count=0;
        for(var day:days) if(day.get(key) instanceof Number n) {total=total.add(new BigDecimal(n.toString()));count++;}
        if(count==0)return false;
        var value=new LinkedHashMap<String,Object>();value.put("有观测天数",count);
        if(includeSum)value.put("合计",total);
        value.put("有观测日均",total.divide(BigDecimal.valueOf(count),2,RoundingMode.HALF_UP));
        target.put(label,value);return true;
    }
    private static String lastDate(List<Map<String,Object>> days,List<String> fields) {
        String last=null;for(var day:days) for(String field:fields) if(day.get(field) instanceof Number) {
            String date=day.get("date").toString();if(last==null||date.compareTo(last)>0)last=date;
        }return last;
    }
    private static void add(List<Map<String,Object>> output,String domain,String label,LocalDate from,LocalDate to,String observed,Map<String,Object> summary,String href) {
        var entry=new LinkedHashMap<String,Object>();entry.put("id",domain+":"+from+":"+to);entry.put("label",label);
        entry.put("domain",domain);entry.put("from",from.toString());entry.put("to",to.toString());
        if(observed!=null)entry.put("observed_to",observed);entry.put("summary",summary);entry.put("href",href);output.add(entry);
    }
}
