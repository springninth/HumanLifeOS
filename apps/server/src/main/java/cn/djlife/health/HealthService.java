package cn.djlife.health;

import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;

@Service
public class HealthService {
    static final ZoneId DAY_ZONE=ZoneId.of("Asia/Shanghai");
    private static final UUID KNOWLEDGE_POLICY_ID=UUID.fromString("00000000-0000-0000-0000-000000000051");
    private static final Set<String> REGIONS=Set.of("cn","ru","de","sg","us");
    private final JdbcTemplate db;
    private final HealthBridge bridge;
    private final ObjectMapper json;
    private final CommandBus commands;
    public HealthService(JdbcTemplate db,HealthBridge bridge,ObjectMapper json,CommandBus commands) {
        this.db=db;this.bridge=bridge;this.json=json;this.commands=commands;
    }
    private static Map<String,Object> mutable(Object... pairs) {
        var out=new LinkedHashMap<String,Object>();
        for(int i=0;i<pairs.length;i+=2)out.put((String)pairs[i],pairs[i+1]);
        return out;
    }
    private Map<String,Object> connection() {
        var rows=db.queryForList("SELECT * FROM health_connections LIMIT 1");
        return rows.isEmpty()?null:CommandBus.normalize(rows.get(0));
    }
    private static UUID connectionId(Map<String,Object> c){return UUID.fromString(c.get("id").toString());}
    private Map<String,Object> publicConnection(Map<String,Object> c) {
        if(c==null)return null;
        return mutable("id",c.get("id"),"region",c.get("region"),"account_hash",c.get("account_hash"),
            "state",c.get("state"),"authorized_at",c.get("authorized_at"),"last_sync_at",c.get("last_sync_at"));
    }
    public Map<String,Object> status() {
        var c=connection();
        var runs=db.queryForList("SELECT id,state,started_at,finished_at,error_code,added,updated,unchanged,metric_result FROM health_sync_runs ORDER BY created_at DESC LIMIT 1");
        Map<String,Object> sync=runs.isEmpty()?mutable("id",null,"state","idle","started_at",null,"finished_at",null,
            "error_code",null,"added",0,"updated",0,"unchanged",0,"metric_result",Map.of()):CommandBus.normalize(runs.get(0));
        if(sync.get("metric_result") instanceof JsonNode resultNode){var converted=new LinkedHashMap<String,Object>();resultNode.fields().forEachRemaining(entry->{var result=entry.getValue();converted.put(entry.getKey(),result.isObject()?json.convertValue(result,Map.class):mutable("state",result.asText(),"count",null));});sync.put("metric_result",converted);}
        var policy=knowledgePolicy();
        return mutable("connection",publicConnection(c),"sync",sync,"scope",List.of("sleep","heart_rate","daily_activity","spo2","stress","workouts"),
            "ai_access",policy.get("enabled"),"ai_scope",policy.get("allowed_metrics"),"auto_sync",mutable("enabled",c!=null && Boolean.TRUE.equals(c.get("auto_sync_enabled")),
                "interval_minutes",30,"lookback_days",7));
    }
    public Map<String,Object> knowledgePolicy(){
        var p=commands.one("SELECT * FROM health_knowledge_policy WHERE id=?",KNOWLEDGE_POLICY_ID);
        var metrics=new ArrayList<String>();if(Boolean.TRUE.equals(p.get("allow_sleep")))metrics.add("sleep");if(Boolean.TRUE.equals(p.get("allow_heart_rate")))metrics.add("heart_rate");if(Boolean.TRUE.equals(p.get("allow_activity")))metrics.add("activity");if(Boolean.TRUE.equals(p.get("allow_spo2")))metrics.add("spo2");if(Boolean.TRUE.equals(p.get("allow_stress")))metrics.add("stress");if(Boolean.TRUE.equals(p.get("allow_workouts")))metrics.add("workouts");
        var coverage=commands.one("SELECT count(DISTINCT observed_date) AS day_count,min(observed_date) AS from,max(observed_date) AS to FROM health_observations");
        return mutable("enabled",p.get("enabled"),"allowed_metrics",metrics,"revision",p.get("revision"),"coverage",coverage);
    }
    public Map<String,Object> knowledgePolicy(Boolean enabled,List<String> allowed,String key,String revision){
        if(enabled==null||allowed==null)throw new ApiException(400,"HEALTH_POLICY_INVALID","请选择是否授权及允许的健康摘要类型。");
        var unique=new LinkedHashSet<>(allowed);if(unique.size()!=allowed.size()||!Set.of("sleep","heart_rate","activity","spo2","stress","workouts").containsAll(unique)||enabled&&unique.isEmpty())throw new ApiException(400,"HEALTH_POLICY_INVALID","健康摘要类型无效；启用时至少选择一项。");
        var payload=Map.of("enabled",enabled,"allowed_metrics",allowed);
        return commands.execute(key,"health.knowledge-policy",payload,revision,()->{var current=commands.one("SELECT * FROM health_knowledge_policy WHERE id=? FOR UPDATE",KNOWLEDGE_POLICY_ID);commands.expect(revision,current);db.update("UPDATE health_knowledge_policy SET enabled=?,allow_sleep=?,allow_heart_rate=?,allow_activity=?,allow_spo2=?,allow_stress=?,allow_workouts=?,revision=revision+1,updated_at=now() WHERE id=?",enabled,unique.contains("sleep"),unique.contains("heart_rate"),unique.contains("activity"),unique.contains("spo2"),unique.contains("stress"),unique.contains("workouts"),KNOWLEDGE_POLICY_ID);var saved=commands.one("SELECT * FROM health_knowledge_policy WHERE id=?",KNOWLEDGE_POLICY_ID);commands.record("health_knowledge_policy",saved,"updated",key);return knowledgePolicy();});
    }
    private static ApiException invalid(String message){return new ApiException(400,"HEALTH_RANGE_INVALID",message);}
    private static String region(String value) {
        String result=value==null||value.isBlank()?"cn":value.toLowerCase(Locale.ROOT);
        if(!REGIONS.contains(result))throw invalid("健康地区无效。");
        return result;
    }
    public Map<String,Object> qrStart(String requestedRegion) {
        var prior=connection();
        String region=region(requestedRegion);
        if(prior!=null && prior.get("account_hash")!=null && !region.equals(prior.get("region")))
            throw new ApiException(409,"HEALTH_REGION_MISMATCH","重新授权需要使用原来的地区。");
        UUID id=prior==null?UUID.randomUUID():connectionId(prior);
        var response=bridge.qrStart(id,region);
        if(!"waiting".equals(response.get("state")) || !(response.get("qr_image_data_url") instanceof String image))
            throw new ApiException(503,"HEALTH_BRIDGE_UNAVAILABLE","扫码入口暂不可用。");
        long expires=Math.min(600,Math.max(30,number(response.get("expires_in"),300)));
        UUID session=UUID.randomUUID();
        Instant expiresAt=Instant.now().plusSeconds(expires);
        if(prior==null) db.update("INSERT INTO health_connections(id,region,state) VALUES(?,?,'disconnected')",id,region);
        db.update("UPDATE health_qr_sessions SET state='expired' WHERE state='waiting'");
        db.update("INSERT INTO health_qr_sessions(id,connection_id,region,expires_at) VALUES(?,?,?,?)",
            session,id,region,java.sql.Timestamp.from(expiresAt));
        return mutable("qr_session_id",session.toString(),"qr_image_data_url",image,
            "login_url",response.get("login_url"),"expires_at",expiresAt.toString());
    }
    public Map<String,Object> qrPoll(UUID sessionId) {
        var rows=db.queryForList("SELECT * FROM health_qr_sessions WHERE id=?",sessionId);
        if(rows.isEmpty())throw new ApiException(404,"HEALTH_QR_NOT_FOUND","找不到扫码会话。");
        var session=CommandBus.normalize(rows.get(0));
        if(!"waiting".equals(session.get("state")) || Instant.parse(session.get("expires_at").toString()).isBefore(Instant.now()))
            throw new ApiException(410,"HEALTH_QR_EXPIRED","二维码已过期，请重新发起授权。");
        var c=connection();
        if(c==null)throw new ApiException(409,"HEALTH_NOT_AUTHORIZED","健康连接不存在。");
        var response=bridge.qrPoll(connectionId(c),session.get("region").toString(),
            (String)c.get("account_hash"));
        String state=Objects.toString(response.get("state"),"failed");
        if("authorized".equals(state)) {
            db.update("UPDATE health_connections SET state='authorized',account_hash=?,authorized_at=now(),updated_at=now() WHERE id=?",
                response.get("account_hash"),connectionId(c));
            db.update("UPDATE health_qr_sessions SET state='authorized' WHERE id=?",sessionId);
        } else if("failed".equals(state)) {
            db.update("UPDATE health_qr_sessions SET state='failed' WHERE id=?",sessionId);
        }
        return mutable("state",state,"connection",publicConnection(connection()),"error_code",response.get("error_code"));
    }
    public Map<String,Object> settings(boolean enabled) {
        var c=connection();
        if(c==null)throw new ApiException(409,"HEALTH_NOT_AUTHORIZED","尚未连接健康来源。");
        db.update("UPDATE health_connections SET auto_sync_enabled=?,updated_at=now() WHERE id=?",enabled,connectionId(c));
        return status();
    }
    public Map<String,Object> disconnect() {
        var c=connection();
        if(c==null)return status();
        db.update("UPDATE health_connections SET state='disconnected',auto_sync_enabled=false,updated_at=now() WHERE id=?",connectionId(c));
        db.update("UPDATE health_sync_runs SET state='failed',finished_at=now(),error_code='DISCONNECTED' WHERE state='queued'");
        bridge.disconnect(connectionId(c));
        return status();
    }
    public Map<String,Object> queue(LocalDate start,LocalDate end) {
        var c=connection();
        if(c==null || !"authorized".equals(c.get("state")))
            throw new ApiException(409,"HEALTH_NOT_AUTHORIZED","请先授权健康来源。");
        LocalDate today=LocalDate.now(DAY_ZONE);
        if(start==null && end==null){end=today;start=today.minusDays(6);}
        else if(start==null||end==null||end.isBefore(start)||start.plusDays(30).isBefore(end)||end.isAfter(today))
            throw invalid("日期范围需同时提供，最多 31 天，且不能晚于今天。");
        Integer busy=db.queryForObject("SELECT count(*) FROM health_sync_runs WHERE state IN ('queued','running')",Integer.class);
        if(busy!=null && busy>0)throw new ApiException(409,"HEALTH_SYNC_BUSY","已有健康同步正在进行。");
        UUID id=UUID.randomUUID();
        db.update("INSERT INTO health_sync_runs(id,connection_id,state,start_date,end_date) VALUES(?,?,'queued',?,?)",
            id,connectionId(c),start,end);
        return mutable("sync_id",id.toString(),"state","queued","start_date",start.toString(),"end_date",end.toString());
    }
    private static int number(Object value,int fallback){return value instanceof Number n?n.intValue():fallback;}
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException(e);}}
    private static String hash(String value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
        .digest(value.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
    private JsonNode tree(Object value){return json.valueToTree(value);}
    private Instant parseTime(Object value){try{return value==null?null:OffsetDateTime.parse(value.toString()).toInstant();}
        catch(Exception e){return null;}}
    private LocalDate observedDate(String metric,JsonNode norm) {
        String field="sleep".equals(metric)?"end_at":"workouts".equals(metric)?"start_at":"at";
        var time=parseTime(norm.path(field).asText(null));
        if(time==null)throw new IllegalArgumentException("observation time missing");
        return time.atZone(DAY_ZONE).toLocalDate();
    }
    /** One record is committed independently; a later metric failure cannot roll this back. */
    public String record(UUID connectionId,Map<String,Object> item) {
        String metric=Objects.toString(item.get("metric"),"");
        if(!Set.of("sleep","heart_rate","daily_activity","spo2","stress","workouts").contains(metric))throw new IllegalArgumentException("metric");
        String key=Objects.toString(item.get("source_key"),"");
        if(key.isBlank())throw new IllegalArgumentException("source key");
        JsonNode raw=tree(item.get("source_payload")),norm=tree(item.get("normalized"));
        if("spo2".equals(metric)&&(!norm.path("spo2_pct").isIntegralNumber()||norm.path("spo2_pct").asInt()<1||norm.path("spo2_pct").asInt()>100))throw new IllegalArgumentException("spo2 percentage");
        if("stress".equals(metric)&&(!norm.path("score").isIntegralNumber()||norm.path("score").asInt()<0||norm.path("score").asInt()>100))throw new IllegalArgumentException("stress score");
        if("workouts".equals(metric)&&(!norm.path("duration_minutes").isIntegralNumber()||norm.path("duration_minutes").asInt()<0||parseTime(norm.path("end_at").asText(null))==null||parseTime(norm.path("start_at").asText(null))==null||parseTime(norm.path("end_at").asText(null)).isBefore(parseTime(norm.path("start_at").asText(null)))))throw new IllegalArgumentException("workout interval");
        String payload=encode(raw),digest=hash(payload),normalized=encode(norm);
        LocalDate day=observedDate(metric,norm);
        Instant start=parseTime(norm.path(Set.of("sleep","workouts").contains(metric)?"start_at":"at").asText(null));
        Instant finish=Set.of("sleep","workouts").contains(metric)?parseTime(norm.path("end_at").asText(null)):null;
        var old=db.queryForList("SELECT id,source_hash,normalized,source_schema_version FROM health_observations WHERE connection_id=? AND metric=? AND source_key=?",
            connectionId,metric,key);
        if(!old.isEmpty() && digest.equals(old.get(0).get("source_hash"))
                && norm.equals(CommandBus.normalize(old.get(0)).get("normalized"))
                && Objects.equals(item.get("source_schema_version"),old.get(0).get("source_schema_version"))) {
            db.update("UPDATE health_observations SET synced_at=now() WHERE id=?",old.get(0).get("id"));
            return "unchanged";
        }
        Object[] fields={Objects.toString(item.get("identity_basis"),"provider_time"),
            Objects.toString(item.get("source_schema_version"),"mi-fitness-cloud-v1"),payload,normalized,digest,
            item.get("source_time"),item.get("zone_offset"),item.get("zone_name"),
            start==null?null:java.sql.Timestamp.from(start),finish==null?null:java.sql.Timestamp.from(finish),day,
            java.sql.Timestamp.from(Objects.requireNonNullElse(parseTime(item.get("collected_at")),Instant.now()))};
        if(old.isEmpty()) {
            db.update("INSERT INTO health_observations(id,connection_id,metric,source_key,identity_basis,source_schema_version,source_payload,normalized,source_hash,source_time,zone_offset,zone_name,observed_at,ended_at,observed_date,collected_at) VALUES(?,?,?,?,?,?,?::jsonb,?::jsonb,?,?,?,?,?,?,?,?)",
                UUID.randomUUID(),connectionId,metric,key,fields[0],fields[1],fields[2],fields[3],fields[4],fields[5],fields[6],fields[7],fields[8],fields[9],fields[10],fields[11]);
            return "added";
        }
        db.update("UPDATE health_observations SET identity_basis=?,source_schema_version=?,source_payload=?::jsonb,normalized=?::jsonb,source_hash=?,source_time=?,zone_offset=?,zone_name=?,observed_at=?,ended_at=?,observed_date=?,collected_at=?,synced_at=now(),revision=revision+1,updated_at=now() WHERE id=?",
            fields[0],fields[1],fields[2],fields[3],fields[4],fields[5],fields[6],fields[7],fields[8],fields[9],fields[10],fields[11],old.get(0).get("id"));
        return "updated";
    }
    public boolean runOne() {
        var rows=db.queryForList("SELECT r.*,c.region,c.state AS connection_state FROM health_sync_runs r JOIN health_connections c ON c.id=r.connection_id WHERE r.state='queued' ORDER BY r.created_at LIMIT 1");
        if(rows.isEmpty())return false;
        var run=CommandBus.normalize(rows.get(0));
        UUID id=UUID.fromString(run.get("id").toString()),connectionId=UUID.fromString(run.get("connection_id").toString());
        if(!"authorized".equals(run.get("connection_state"))){db.update("UPDATE health_sync_runs SET state='failed',finished_at=now(),error_code='HEALTH_NOT_AUTHORIZED' WHERE id=?",id);return true;}
        int claimed=db.update("UPDATE health_sync_runs SET state='running',started_at=now() WHERE id=? AND state='queued'",id);
        if(claimed==0)return false;
        int[] counts=new int[3];int[] metrics=new int[2];String[] error={null};Map<String,Object> metricResult=new LinkedHashMap<>();Set<String> rejected=new HashSet<>();
        try {
            bridge.sync(connectionId,run.get("region").toString(),LocalDate.parse(run.get("start_date").toString()),
                LocalDate.parse(run.get("end_date").toString()),line->{
                    String kind=Objects.toString(line.get("kind"),"");
                    if("record".equals(kind)) {
                        try{String result=record(connectionId,line);counts["added".equals(result)?0:"updated".equals(result)?1:2]++;}
                        catch(RuntimeException invalid){String name=Objects.toString(line.get("metric"),"unknown");rejected.add(name);metricResult.put(name,mutable("state","error","count",0,"error_code","HEALTH_RECORD_REJECTED"));error[0]="HEALTH_RECORD_REJECTED";}
                    } else if("metric".equals(kind)) {
                        String name=Objects.toString(line.get("metric"),"unknown");boolean failed=rejected.contains(name)||!"ok".equals(line.get("state"));var result=mutable("state",failed?"error":"ok","count",line.get("count"));if(failed)result.put("error_code",rejected.contains(name)?"HEALTH_RECORD_REJECTED":Objects.toString(line.get("error_code"),"METRIC_FAILED"));metricResult.put(name,result);
                        if(!failed)metrics[0]++;else {metrics[1]++;error[0]=Objects.toString(result.get("error_code"));}
                    } else if("fatal".equals(kind)) {
                        error[0]=Objects.toString(line.get("error_code"),"SOURCE_FAILED");metrics[1]++;
                    }
                });
        } catch(Exception e){metrics[1]++;error[0]=e instanceof ApiException a?a.code:"HEALTH_BRIDGE_UNAVAILABLE";}
        String finalState=metrics[1]==0 && metrics[0]==6?"succeeded":metrics[0]>0?"partial":"failed";
        db.update("UPDATE health_sync_runs SET state=?,finished_at=now(),error_code=?,added=?,updated=?,unchanged=?,metric_result=?::jsonb WHERE id=?",
            finalState,error[0],counts[0],counts[1],counts[2],encode(metricResult),id);
        if("AUTH_EXPIRED".equals(error[0]))db.update("UPDATE health_connections SET state='reauth_required',updated_at=now() WHERE id=?",connectionId);
        if(metrics[0]>0)db.update("UPDATE health_connections SET last_sync_at=now(),updated_at=now() WHERE id=?",connectionId);
        return true;
    }
    public void scheduleIfDue() {
        var c=connection();
        if(c==null||!"authorized".equals(c.get("state"))||!Boolean.TRUE.equals(c.get("auto_sync_enabled")))return;
        Integer busy=db.queryForObject("SELECT count(*) FROM health_sync_runs WHERE state IN ('queued','running')",Integer.class);
        if(busy!=null&&busy>0)return;
        var last=db.queryForList("SELECT created_at FROM health_sync_runs ORDER BY created_at DESC LIMIT 1");
        if(!last.isEmpty() && ((java.sql.Timestamp)last.get(0).get("created_at")).toInstant().isAfter(Instant.now().minusSeconds(1800)))return;
        queue(null,null);
    }
    /** A previous process may have stopped mid-run. Per-record upsert makes replay safe. */
    public int recoverRunning() {
        return db.update("UPDATE health_sync_runs SET state='queued',started_at=NULL,finished_at=NULL,error_code=NULL,added=0,updated=0,unchanged=0,metric_result='{}'::jsonb WHERE state='running'");
    }
    private List<Map<String,Object>> observations(LocalDate start,LocalDate end) {return observations(start,end,connection(),null);}
    private List<Map<String,Object>> observations(LocalDate start,LocalDate end,Map<String,Object> c,Map<String,Long> timings) {
        if(c==null)return List.of();
        long clock=System.nanoTime();
        var rows=db.queryForList("SELECT id,metric,revision,normalized,observed_date,CASE WHEN metric='sleep' THEN source_payload ELSE NULL END AS source_payload FROM health_observations WHERE connection_id=? AND observed_date BETWEEN ? AND ? ORDER BY observed_at,id",connectionId(c),start,end);
        if(timings!=null)timings.put("health_sql",System.nanoTime()-clock);clock=System.nanoTime();
        var result=rows.stream().map(CommandBus::normalize).toList();if(timings!=null)timings.put("health_parse",System.nanoTime()-clock);return result;
    }
    /** Range point metrics use daily aggregates; unusual JSON values retain the original Java path. */
    private Map<String,Map<String,Object>> rangePointAggregates(LocalDate start,LocalDate end,Map<String,Object> c,Map<String,Long> timings,boolean railOnly){
        if(c==null)return Map.of();long clock=System.nanoTime();
        String sql="""
            WITH raw AS (
              SELECT observed_date,metric,normalized,
                CASE metric WHEN 'heart_rate' THEN normalized->'bpm'
                  WHEN 'spo2' THEN normalized->'spo2_pct'
                  WHEN 'stress' THEN normalized->'score'
                  WHEN 'daily_activity' THEN normalized->'steps' END AS val
              FROM health_observations
              WHERE connection_id=? AND %s
                AND observed_date BETWEEN ? AND ?
            ), vals AS (
              SELECT observed_date,metric,normalized->>'source_kind' AS kind,
                CASE WHEN metric='daily_activity' AND coalesce(normalized->>'source_kind','')<>'steps' THEN 0
                  WHEN jsonb_typeof(val)='number' AND (val#>>'{}') ~ '^-?[0-9]{1,10}$'
                    THEN CASE WHEN (val#>>'{}')::numeric BETWEEN -2147483648 AND 2147483647
                      THEN (val#>>'{}')::integer ELSE NULL END
                  ELSE NULL END AS value
              FROM raw
            ), marked AS (
              SELECT *,CASE metric WHEN 'heart_rate' THEN value>0
                WHEN 'spo2' THEN value BETWEEN 1 AND 100
                WHEN 'stress' THEN value BETWEEN 0 AND 100
                WHEN 'daily_activity' THEN kind='steps' ELSE false END AS included
              FROM vals
            )
            SELECT observed_date,metric,bool_and(value IS NOT NULL) AS safe,
              count(*) FILTER (WHERE included) AS n,
              sum(value::bigint) FILTER (WHERE included) AS total,
              min(value) FILTER (WHERE included AND metric<>'daily_activity') AS lo,
              max(value) FILTER (WHERE included AND metric<>'daily_activity') AS hi
            FROM marked GROUP BY observed_date,metric
            """.formatted(railOnly?"metric='daily_activity'":"metric IN ('heart_rate','spo2','stress','daily_activity')");
        var result=new HashMap<String,Map<String,Object>>();for(var raw:db.queryForList(sql,connectionId(c),start,end))result.put(raw.get("observed_date").toString()+"|"+raw.get("metric"),raw);
        if(timings!=null)timings.put("health_aggregate_sql",System.nanoTime()-clock);return result;
    }
    private List<Map<String,Object>> rangeSessionObservations(LocalDate start,LocalDate end,Map<String,Object> c,Map<String,Long> timings,boolean railOnly){
        if(c==null)return List.of();long clock=System.nanoTime();
        String metricFilter=railOnly?"metric='sleep'":"metric NOT IN ('heart_rate','daily_activity','spo2','stress')";
        var rows=db.queryForList("SELECT id,metric,revision,normalized,observed_date,CASE WHEN metric='sleep' THEN source_payload ELSE NULL END AS source_payload FROM health_observations WHERE connection_id=? AND observed_date BETWEEN ? AND ? AND "+metricFilter+" ORDER BY observed_at,id",connectionId(c),start,end);
        if(timings!=null)timings.put("health_sql",System.nanoTime()-clock);clock=System.nanoTime();var result=rows.stream().map(CommandBus::normalize).toList();if(timings!=null)timings.put("health_parse",System.nanoTime()-clock);return result;
    }
    private Set<String> allowedMetrics(){var p=knowledgePolicy();if(!Boolean.TRUE.equals(p.get("enabled")))throw new ApiException(403,"HEALTH_KNOWLEDGE_DISABLED","健康摘要访问尚未授权或已撤回。");return new LinkedHashSet<>((List<String>)p.get("allowed_metrics"));}
    public Map<String,Object> knowledgeDay(LocalDate date){
        Set<String> allowed=allowedMetrics();var all=observations(date,date);var rows=all.stream().filter(r->allowed.contains("activity")&&"daily_activity".equals(r.get("metric"))||allowed.contains(r.get("metric").toString())).toList();
        if(rows.isEmpty())throw new ApiException(404,"KNOWLEDGE_NOT_FOUND","该日没有已授权的健康摘要。");
        var parts=summary(date,rows,false);var sleep=(Map<String,Object>)parts.get("sleep");var safeSessions=new ArrayList<Map<String,Object>>();for(Object raw:(List<?>)sleep.get("sessions")){var source=(Map<String,Object>)raw;var safe=new LinkedHashMap<String,Object>();for(String field:List.of("id","start_at","end_at","duration_minutes","time_asleep_minutes","time_awake_minutes","sleep_score","is_nap"))safe.put(field,source.get(field));safeSessions.add(safe);}sleep=new LinkedHashMap<>(sleep);sleep.put("sessions",safeSessions);
        var refs=new ArrayList<Map<String,Object>>();for(String metric:List.of("sleep","daily_activity","heart_rate","spo2","stress","workouts")){int kept=0;for(var row:rows)if(metric.equals(row.get("metric"))&&kept++<10)refs.add(mutable("id",row.get("id"),"metric",row.get("metric"),"revision",row.get("revision")));}
        var heart=new LinkedHashMap<String,Object>((Map<String,Object>)parts.get("heart_rate"));heart.remove("samples");
        var workouts=new LinkedHashMap<String,Object>((Map<String,Object>)parts.get("workouts"));var sessions=(List<?>)workouts.get("sessions");workouts.put("sessions",sessions.subList(0,Math.min(10,sessions.size())));workouts.put("sessions_truncated",sessions.size()>10);
        var notes=new ArrayList<String>();notes.add("设备日摘要，不是疾病诊断；缺失不补零。");if(allowed.contains("sleep")){notes.add("睡眠按来源身份与开始时间去重，优先完整且较新的记录。");notes.add("未经核实的睡眠阶段语义未进入知识摘要。");}if(allowed.contains("heart_rate"))notes.add("心率仅提供日聚合，不提供逐点样本。");if(allowed.contains("spo2")||allowed.contains("stress"))notes.add("血氧和压力仅为设备观测分数。");if(allowed.contains("workouts"))notes.add("专项运动只归属开始日，时长采用来源值。");
        return mutable("date",date.toString(),"timezone","Asia/Shanghai","allowed_metrics",new ArrayList<>(allowed),"activity",allowed.contains("activity")?parts.get("activity"):null,"sleep",allowed.contains("sleep")?sleep:null,"heart_rate",allowed.contains("heart_rate")?heart:null,"spo2",allowed.contains("spo2")?parts.get("spo2"):null,"stress",allowed.contains("stress")?parts.get("stress"):null,"workouts",allowed.contains("workouts")?workouts:null,"coverage",mutable("observation_count",rows.size()),"source_refs",refs,"source_refs_total",rows.size(),"source_refs_truncated",rows.size()>refs.size(),"calculation_notes",notes);
    }
    private static Double decimal(JsonNode n,String name){return n.hasNonNull(name)?n.path(name).asDouble():null;}
    private static Integer integer(JsonNode n,String name){return n.hasNonNull(name)?n.path(name).asInt():null;}
    /** Preserve cloud stage codes without assigning unverified sleep-stage meanings. */
    private static List<Map<String,Object>> sourceStages(JsonNode raw) {
        var result=new ArrayList<Map<String,Object>>();
        JsonNode items=raw==null?null:raw.path("value").path("items");
        if(items==null||!items.isArray())return result;
        for(JsonNode item:items) {
            try {
                long start=Long.parseLong(item.path("start_time").asText());
                long end=Long.parseLong(item.path("end_time").asText());
                long minutes=(end-start)/60;
                if(end<=start||minutes<=0||minutes>Integer.MAX_VALUE)continue;
                String code=item.path("state").asText("").trim();
                result.add(mutable("code",code.isEmpty()?"unknown":code,"minutes",(int)minutes));
            } catch(NumberFormatException ignored) { /* A segment without usable timestamps has no duration. */ }
        }
        return result;
    }
    private Map<String,Object> latestCoverageRun(Map<String,Object> c) {
        if(c==null||c.get("last_sync_at")==null)return null;
        var rows=db.queryForList("SELECT state,start_date,end_date FROM health_sync_runs WHERE state IN ('succeeded','partial') ORDER BY created_at DESC LIMIT 1");
        return rows.isEmpty()?null:rows.get(0);
    }
    private String coverage(LocalDate day,Map<String,Object> c) {return coverageForRun(day,latestCoverageRun(c));}
    private String coverageForRun(LocalDate day,Map<String,Object> run) {
        if(run==null)return "none";
        LocalDate start=((java.sql.Date)run.get("start_date")).toLocalDate(),end=((java.sql.Date)run.get("end_date")).toLocalDate();
        if(day.isBefore(start)||day.isAfter(end))return "stale";
        return "partial".equals(run.get("state"))?"partial":"current";
    }
    private Map<String,Object> summary(LocalDate date,List<Map<String,Object>> rows,boolean includeSamples) {
        int steps=0,stepCount=0,activityCount=0,sleepCount=0,sleepMinutes=0;double distance=0,caloriesSteps=0,caloriesSeparate=0;
        boolean anyCalories=false;List<Object> sessions=new ArrayList<>(),samples=new ArrayList<>();
        int hrCount=0,hrMin=Integer.MAX_VALUE,hrMax=Integer.MIN_VALUE,hrSum=0;Integer resting=null;
        var selectedSleep=new HashMap<String,Map<String,Object>>();
        for(var row:rows) {
            if(!date.toString().equals(row.get("observed_date")) || !"sleep".equals(row.get("metric")))continue;
            JsonNode n=(JsonNode)row.get("normalized"),raw=(JsonNode)row.get("source_payload");
            String sid=raw==null?"":raw.path("sid").asText("");
            String key=sid.isBlank()?row.get("id").toString():sid+"|"+n.path("start_at").asText();
            var prior=selectedSleep.get(key);
            if(prior==null || sleepLater(n,raw,(JsonNode)prior.get("normalized"),(JsonNode)prior.get("source_payload")))selectedSleep.put(key,row);
        }
        for(var row:rows) {
            if(!date.toString().equals(row.get("observed_date")))continue;
            JsonNode n=(JsonNode)row.get("normalized");String metric=row.get("metric").toString();
            if("daily_activity".equals(metric)) {
                activityCount++;String kind=n.path("source_kind").asText();
                if("steps".equals(kind)){stepCount++;steps+=n.path("steps").asInt();distance+=n.path("distance_m").asDouble();caloriesSteps+=n.hasNonNull("step_calories_kcal")?n.path("step_calories_kcal").asDouble():n.path("active_kcal").asDouble();}
                else if("calories".equals(kind)){anyCalories=true;caloriesSeparate+=n.hasNonNull("device_calories_kcal")?n.path("device_calories_kcal").asDouble():n.path("active_kcal").asDouble();}
            } else if("sleep".equals(metric)) {
                JsonNode raw=(JsonNode)row.get("source_payload");
                String sid=raw==null?"":raw.path("sid").asText("");
                String key=sid.isBlank()?row.get("id").toString():sid+"|"+n.path("start_at").asText();
                if(selectedSleep.get(key)!=row)continue;
                sleepCount++;sleepMinutes+=n.path("time_asleep_minutes").asInt();
                var s=mutable("id",row.get("id"),"start_at",n.path("start_at").asText(),"end_at",n.path("end_at").asText(),
                    "duration_minutes",integer(n,"duration_minutes"),"time_asleep_minutes",integer(n,"time_asleep_minutes"),
                    "time_awake_minutes",integer(n,"time_awake_minutes"),"sleep_score",integer(n,"sleep_score"),
                    "is_nap",n.path("is_nap").asBoolean(),"stages",n.path("stages"),
                    "source_stages",sourceStages(raw),"stage_labels_verified",false);
                sessions.add(s);
            } else if("heart_rate".equals(metric)) {
                int bpm=n.path("bpm").asInt();if(bpm<=0)continue;
                hrCount++;hrSum+=bpm;hrMin=Math.min(hrMin,bpm);hrMax=Math.max(hrMax,bpm);
                if("resting".equals(n.path("sample_type").asText()))resting=bpm;
                if(includeSamples)samples.add(mutable("id",row.get("id"),"at",n.path("at").asText(),"bpm",bpm,"sample_type",n.path("sample_type").asText()));
            }
        }
        var activity=activityCount==0?null:mutable("steps",stepCount==0?null:steps,"distance_m",stepCount==0?null:distance,
            "active_kcal",null,"step_calories_kcal",stepCount==0?null:caloriesSteps,
            "device_calories_kcal",anyCalories?caloriesSeparate:null,"source_count",activityCount);
        var sleep=mutable("sessions",sessions,"total_asleep_minutes",sleepCount==0?null:sleepMinutes,"source_count",sleepCount);
        var hr=mutable("sample_count",hrCount,"min_bpm",hrCount==0?null:hrMin,"max_bpm",hrCount==0?null:hrMax,
            "avg_bpm",hrCount==0?null:Math.round(hrSum*10.0/hrCount)/10.0,"resting_bpm",resting,"samples",samples);
        var extended=ExtendedHealthSummary.of(date,rows,includeSamples);
        return mutable("activity",activity,"sleep",sleep,"heart_rate",hr,"spo2",extended.get("spo2"),"stress",extended.get("stress"),"workouts",extended.get("workouts"));
    }
    private static boolean sleepLater(JsonNode candidate,JsonNode candidateRaw,JsonNode prior,JsonNode priorRaw) {
        boolean candidateComplete=!candidateRaw.path("value").path("is_uncomplete").asBoolean(false);
        boolean priorComplete=!priorRaw.path("value").path("is_uncomplete").asBoolean(false);
        if(candidateComplete!=priorComplete)return candidateComplete;
        String end=candidate.path("end_at").asText(),previous=prior.path("end_at").asText();
        int byEnd=OffsetDateTime.parse(end).toInstant().compareTo(OffsetDateTime.parse(previous).toInstant());
        return byEnd>0 || byEnd==0 && candidate.path("time_asleep_minutes").asInt()>prior.path("time_asleep_minutes").asInt();
    }
    public Map<String,Object> day(LocalDate date) {
        if(date==null)throw invalid("缺少日期。");
        var parts=summary(date,observations(date,date),true);var c=connection();
        return mutable("date",date.toString(),"timezone","Asia/Shanghai","activity",parts.get("activity"),
            "sleep",parts.get("sleep"),"heart_rate",parts.get("heart_rate"),"spo2",parts.get("spo2"),"stress",parts.get("stress"),"workouts",parts.get("workouts"),
            "coverage",mutable("last_sync_at",c==null?null:c.get("last_sync_at"),"state",coverage(date,c)));
    }
    public Map<String,Object> range(LocalDate start,LocalDate end) {return range(start,end,null);}
    public Map<String,Object> range(LocalDate start,LocalDate end,Map<String,Long> timings) {return rangeProjection(start,end,timings,false);}
    public Map<String,Object> railRange(LocalDate start,LocalDate end,Map<String,Long> timings) {return rangeProjection(start,end,timings,true);}
    private Map<String,Object> rangeProjection(LocalDate start,LocalDate end,Map<String,Long> timings,boolean railOnly) {
        if(start==null||end==null||end.isBefore(start)||start.plusDays(30).isBefore(end))throw invalid("最多可读取 31 天。");
        long clock=System.nanoTime();var c=connection();if(timings!=null)timings.put("health_connection",System.nanoTime()-clock);
        var rows=rangeSessionObservations(start,end,c,timings,railOnly);var pointAggregates=rangePointAggregates(start,end,c,timings,railOnly);clock=System.nanoTime();var coverageRun=latestCoverageRun(c);if(timings!=null)timings.put("health_coverage",System.nanoTime()-clock);var days=new ArrayList<Object>();clock=System.nanoTime();
        var byDay=new HashMap<String,List<Map<String,Object>>>();
        for(var row:rows)byDay.computeIfAbsent(row.get("observed_date").toString(),ignored->new ArrayList<>()).add(row);
        for(var entry:pointAggregates.entrySet())if(!Boolean.TRUE.equals(entry.getValue().get("safe"))){var parts=entry.getKey().split("\\|",2);var day=LocalDate.parse(parts[0]);for(var raw:db.queryForList("SELECT id,metric,revision,normalized,observed_date,NULL AS source_payload FROM health_observations WHERE connection_id=? AND observed_date=? AND metric=? ORDER BY observed_at,id",connectionId(c),day,parts[1]))byDay.computeIfAbsent(parts[0],ignored->new ArrayList<>()).add(CommandBus.normalize(raw));}
        for(LocalDate d=start;!d.isAfter(end);d=d.plusDays(1)) {
            var part=summary(d,byDay.getOrDefault(d.toString(),List.of()),false);var a=(Map<?,?>)part.get("activity");var s=(Map<?,?>)part.get("sleep");var h=(Map<?,?>)part.get("heart_rate");var o=(Map<?,?>)part.get("spo2");var t=(Map<?,?>)part.get("stress");var w=(Map<?,?>)part.get("workouts");
            var aggregate=pointAggregates.get(d.toString()+"|heart_rate");if(aggregate!=null&&Boolean.TRUE.equals(aggregate.get("safe"))){int n=((Number)aggregate.get("n")).intValue();int sum=aggregate.get("total")==null?0:((Number)aggregate.get("total")).intValue();h=mutable("avg_bpm",n==0?null:Math.round(sum*10.0/n)/10.0,"min_bpm",aggregate.get("lo"),"max_bpm",aggregate.get("hi"),"sample_count",n);}
            var activityAggregate=pointAggregates.get(d.toString()+"|daily_activity");if(activityAggregate!=null&&Boolean.TRUE.equals(activityAggregate.get("safe"))){int count=((Number)activityAggregate.get("n")).intValue();a=mutable("steps",count==0?null:((Number)activityAggregate.get("total")).intValue());}
            var oxygenAggregate=pointAggregates.get(d.toString()+"|spo2");if(oxygenAggregate!=null&&Boolean.TRUE.equals(oxygenAggregate.get("safe"))){int count=((Number)oxygenAggregate.get("n")).intValue();o=mutable("sample_count",count,"avg_pct",count==0?null:Math.round(((Number)oxygenAggregate.get("total")).doubleValue()*10.0/count)/10.0,"min_pct",oxygenAggregate.get("lo"));}
            var stressAggregate=pointAggregates.get(d.toString()+"|stress");if(stressAggregate!=null&&Boolean.TRUE.equals(stressAggregate.get("safe"))){int count=((Number)stressAggregate.get("n")).intValue();t=mutable("sample_count",count,"avg_score",count==0?null:Math.round(((Number)stressAggregate.get("total")).doubleValue()*10.0/count)/10.0);}
            if(railOnly){days.add(mutable("date",d.toString(),"steps",a==null?null:a.get("steps"),"sleep_minutes",s.get("total_asleep_minutes"),"coverage",coverageForRun(d,coverageRun)));continue;}
            days.add(mutable("date",d.toString(),"steps",a==null?null:a.get("steps"),"sleep_minutes",s.get("total_asleep_minutes"),
                "heart_rate_avg_bpm",h.get("avg_bpm"),"heart_rate_min_bpm",h.get("min_bpm"),
                "heart_rate_max_bpm",h.get("max_bpm"),"heart_rate_samples",h.get("sample_count"),"spo2_avg_pct",o.get("avg_pct"),"spo2_min_pct",o.get("min_pct"),"spo2_samples",o.get("sample_count"),"stress_avg_score",t.get("avg_score"),"stress_samples",t.get("sample_count"),"workout_minutes",w.get("total_duration_minutes"),"workout_count",w.get("session_count"),"coverage",coverageForRun(d,coverageRun)));
        }
        if(timings!=null)timings.put("health_summary",System.nanoTime()-clock);
        return mutable("from",start.toString(),"to",end.toString(),"timezone","Asia/Shanghai","days",days,
            "scope",List.of("sleep","heart_rate","daily_activity","spo2","stress","workouts"));
    }
}
