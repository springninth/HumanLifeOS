package cn.djlife.activity;

import cn.djlife.platform.ApiException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.web.bind.annotation.*;

import java.security.MessageDigest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

@RestController
@RequestMapping("/api/v1/manictime")
public class ManicTimeController {
    private static final String SOURCE_ID="local-manic-time-reports";
    private static final String NOTE="ManicTime 应用前台观测，不等于人的主动注意力或 Steam 游戏时长。";
    private static final String HOUR_OVERAGE_NOTE="来源小时汇总含最多5秒误差，未截断。";
    private static final int MAX_HOURLY_SECONDS=3605;
    private static final DateTimeFormatter HOUR=DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withResolverStyle(ResolverStyle.STRICT);
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final AtomicBoolean webCheckStarting=new AtomicBoolean(false);

    public ManicTimeController(JdbcTemplate db,ObjectMapper json){this.db=db;this.json=json;}

    private Path projectRoot(){return Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();}
    private Path syncStatusPath(){return projectRoot().resolve(".runtime").resolve("run").resolve("manictime-sync-status.json");}

    @GetMapping("/sync-status")
    @Transactional(readOnly=true)
    public Map<String,Object> syncStatus(){
        Map<String,Object> result=new LinkedHashMap<>();
        Map<String,Object> receipt=new LinkedHashMap<>();
        receipt.put("state","not_started");
        receipt.put("message","尚未取得同步回执；启动 LifeOS 后会先检查一次。");
        try{
            Path status=syncStatusPath();
            if(Files.isRegularFile(status))receipt=json.readValue(Files.readString(status),new TypeReference<LinkedHashMap<String,Object>>(){});
        }catch(Exception e){
            receipt=new LinkedHashMap<>();
            receipt.put("state","unreadable");
            receipt.put("message","同步回执暂时无法读取；已同步的数据会保留。");
        }
        Map<String,Object> stored=db.queryForMap("SELECT count(*) AS synced_days,min(activity_date) AS first_date,max(activity_date) AS last_date,max(imported_at) AS last_imported_at FROM manictime_days");
        result.put("receipt",receipt);
        result.put("stored_coverage",stored);
        result.put("check_starting",webCheckStarting.get());
        return result;
    }

    @PostMapping("/sync-check")
    public Map<String,Object> startSyncCheck(){
        if(!webCheckStarting.compareAndSet(false,true)){
            return Map.of("accepted",false,"state","starting","message","已在请求检查新增记录，请稍候刷新状态。");
        }
        try{
            Path root=projectRoot();
            Path script=root.resolve("scripts").resolve("run_manictime_sync.py");
            if(!Files.isRegularFile(script))throw new IllegalStateException("本机同步脚本不可用。");
            Process process=new ProcessBuilder(System.getProperty("lifeos.python","python"),"-u",script.toString(),"--once")
                .directory(root.toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            Thread watcher=new Thread(()->{
                try{process.waitFor();}catch(InterruptedException e){Thread.currentThread().interrupt();}
                finally{webCheckStarting.set(false);}
            },"lifeos-manictime-check");
            watcher.setDaemon(true);
            watcher.start();
            return Map.of("accepted",true,"state","starting","message","已请求检查 ManicTime 新增记录；完成后会更新此处回执。");
        }catch(Exception e){
            webCheckStarting.set(false);
            throw new ApiException(503,"MANICTIME_SYNC_UNAVAILABLE","暂时无法启动本机 ManicTime 检查；已同步的数据仍保留。");
        }
    }

    public record ImportRequest(LocalDate date,@JsonProperty("source_id") String sourceId,
                                @JsonProperty("source_version") String sourceVersion,List<Observation> observations){}
    public record Observation(@JsonProperty("report_id") Integer reportId,
                              @JsonProperty("hour_local") String hourLocal,
                              @JsonProperty("common_id") Integer commonId,
                              String application,Integer seconds){}
    private record Row(int reportId,LocalDateTime hourLocal,int commonId,String application,int seconds){}

    private ApiException invalid(){return new ApiException(400,"INVALID_REQUEST","ManicTime 单日观测格式或时长无效。");}

    @PostMapping("/day-import")
    @Transactional
    public Map<String,Object> importDay(@RequestBody ImportRequest input){
        if(input==null||input.date()==null||!SOURCE_ID.equals(input.sourceId())||input.sourceVersion()==null||
            input.sourceVersion().isBlank()||input.sourceVersion().length()>100||input.observations()==null||
            input.observations().isEmpty()||input.observations().size()>5000)throw invalid();
        List<Row> rows=new ArrayList<>(input.observations().size());
        Set<String> keys=new HashSet<>();
        Map<LocalDateTime,Integer> hourly=new HashMap<>();
        for(Observation observation:input.observations()){
            if(observation==null||observation.reportId()==null||observation.commonId()==null||
                observation.hourLocal()==null||observation.application()==null||observation.application().isBlank()||
                observation.application().length()>200||observation.seconds()==null||
                observation.seconds()<0||observation.seconds()>3600)throw invalid();
            LocalDateTime hour;
            try{hour=LocalDateTime.parse(observation.hourLocal(),HOUR);}catch(Exception e){throw invalid();}
            if(!hour.toLocalDate().equals(input.date())||hour.getMinute()!=0||hour.getSecond()!=0)throw invalid();
            String key=observation.reportId()+"|"+hour+"|"+observation.commonId();
            if(!keys.add(key))throw invalid();
            int sum=hourly.merge(hour,observation.seconds(),Integer::sum);
            if(sum>MAX_HOURLY_SECONDS)throw invalid();
            rows.add(new Row(observation.reportId(),hour,observation.commonId(),observation.application(),observation.seconds()));
        }
        rows.sort(Comparator.comparing(Row::hourLocal).thenComparingInt(Row::reportId).thenComparingInt(Row::commonId));
        String digest=digest(input.date(),input.sourceId(),input.sourceVersion(),rows);
        int total=hourly.values().stream().mapToInt(Integer::intValue).sum();
        // The day row is a per-day write lock. Concurrent imports cannot interleave their children.
        db.update("INSERT INTO manictime_days(activity_date,source_id,source_version,digest,total_seconds) VALUES(?,?,?,?,?) ON CONFLICT (activity_date) DO NOTHING",
            input.date(),input.sourceId(),input.sourceVersion(),digest,total);
        String previous=db.queryForObject("SELECT digest FROM manictime_days WHERE activity_date=? FOR UPDATE",String.class,input.date());
        boolean changed=!digest.equals(previous);
        // A newly inserted row has this digest but still needs its observations.
        Integer existing=db.queryForObject("SELECT count(*) FROM manictime_observations WHERE activity_date=?",Integer.class,input.date());
        if(changed||existing==0){
            db.update("DELETE FROM manictime_observations WHERE activity_date=?",input.date());
            db.update("UPDATE manictime_days SET source_id=?,source_version=?,digest=?,total_seconds=?,imported_at=now() WHERE activity_date=?",
                input.sourceId(),input.sourceVersion(),digest,total,input.date());
            for(Row row:rows)db.update("INSERT INTO manictime_observations(activity_date,report_id,hour_local,common_id,application,seconds) VALUES(?,?,?,?,?,?)",
                input.date(),row.reportId(),row.hourLocal(),row.commonId(),row.application(),row.seconds());
        }
        Map<String,Object> result=new LinkedHashMap<>(day(input.date()));
        result.put("changed",changed||existing==0);
        return result;
    }

    private String digest(LocalDate date,String sourceId,String version,List<Row> rows){
        try{
            MessageDigest sha=MessageDigest.getInstance("SHA-256");
            // JSON array encoding preserves boundaries between every field.
            sha.update(json.writeValueAsBytes(List.of(date.toString(),sourceId,version,rows.stream()
                .map(r->List.of(r.reportId(),r.hourLocal().format(HOUR),r.commonId(),r.application(),r.seconds())).toList())));
            return HexFormat.of().formatHex(sha.digest());
        }catch(Exception e){throw new IllegalStateException("Cannot hash ManicTime snapshot",e);}
    }

    @GetMapping("/day")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> day(@RequestParam LocalDate date){
        List<Map<String,Object>> metadata=db.queryForList("SELECT total_seconds,imported_at,source_version FROM manictime_days WHERE activity_date=?",date);
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("date",date.toString());result.put("available",!metadata.isEmpty());
        result.put("total_seconds",metadata.isEmpty()?0:metadata.get(0).get("total_seconds"));
        result.put("applications",db.queryForList("SELECT common_id,application AS name,sum(seconds) AS seconds FROM manictime_observations WHERE activity_date=? GROUP BY common_id,application ORDER BY seconds DESC,name,common_id",date));
        List<Map<String,Object>> hours=db.queryForList("SELECT to_char(hour_local,'YYYY-MM-DD HH24:MI:SS') AS hour_local,sum(seconds) AS seconds FROM manictime_observations WHERE activity_date=? GROUP BY hour_local ORDER BY hour_local",date);
        result.put("hours",hours);
        result.put("imported_at",metadata.isEmpty()?null:metadata.get(0).get("imported_at"));
        result.put("source_version",metadata.isEmpty()?null:metadata.get(0).get("source_version"));
        result.put("note",hours.stream().anyMatch(hour->((Number)hour.get("seconds")).longValue()>3600)
            ? NOTE+" "+HOUR_OVERAGE_NOTE:NOTE);
        return result;
    }

    @GetMapping("/trend")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> trend(@RequestParam LocalDate from,@RequestParam LocalDate to){
        List<Map<String,Object>> daily=dailyTotals(from,to);
        List<Map<String,Object>> monthly=db.queryForList(
            "SELECT to_char(activity_date,'YYYY-MM') AS month,count(*) AS recorded_days,sum(total_seconds) AS total_seconds " +
            "FROM manictime_days WHERE activity_date BETWEEN ? AND ? " +
            "GROUP BY to_char(activity_date,'YYYY-MM') ORDER BY month",from,to);
        List<Map<String,Object>> applications=db.queryForList(
            "SELECT common_id,(array_agg(application ORDER BY activity_date DESC,hour_local DESC,report_id DESC,application))[1] AS name," +
            "sum(seconds) AS seconds FROM manictime_observations WHERE activity_date BETWEEN ? AND ? " +
            "GROUP BY common_id ORDER BY seconds DESC,name,common_id",from,to);
        long total=daily.stream().mapToLong(row->((Number)row.get("total_seconds")).longValue()).sum();
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("from",from.toString());result.put("to",to.toString());
        result.put("recorded_days",daily.size());result.put("total_seconds",total);
        result.put("monthly",monthly);result.put("daily",daily);result.put("applications",applications);
        return result;
    }

    /** Daily read model for callers that do not need application or monthly breakdowns. */
    public List<Map<String,Object>> dailyTotals(LocalDate from,LocalDate to){
        if(from==null||to==null||to.isBefore(from)||to.toEpochDay()-from.toEpochDay()>=730)
            throw new ApiException(400,"INVALID_DATE_RANGE","ManicTime 趋势日期范围必须为 1 至 730 天。");
        return db.queryForList(
            "SELECT to_char(activity_date,'YYYY-MM-DD') AS date,total_seconds " +
            "FROM manictime_days WHERE activity_date BETWEEN ? AND ? ORDER BY activity_date",from,to);
    }
}
