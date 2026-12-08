package cn.djlife.memory;

import cn.djlife.platform.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.*;

/** Persistent attempt windows for the existing job queue. No model, token estimate or hidden retry loop. */
@Service
public class AutomaticMemoryPolicy {
    private final JdbcTemplate db;
    public AutomaticMemoryPolicy(JdbcTemplate db){this.db=db;}
    public Map<String,Object> settings(){return CommandBus.normalize(db.queryForList("SELECT * FROM understanding_settings").get(0));}
    public void beginClaim(){db.queryForList("SELECT id FROM understanding_settings FOR UPDATE");}
    public boolean enabled(){return Boolean.TRUE.equals(settings().get("auto_memory_enabled"));}
    private static LocalDate today(){return LocalDate.now(ZoneId.of("Asia/Shanghai"));}
    public Map<String,Object> view(){var settings=settings();int used=today().toString().equals(Objects.toString(settings.get("memory_usage_day"),""))?((Number)settings.get("memory_attempts_today")).intValue():0;var result=new LinkedHashMap<String,Object>();for(String key:List.of("auto_memory_enabled","memory_daily_attempt_limit","memory_record_daily_attempt_limit","memory_retry_cooldown_seconds"))result.put(key,settings.get(key));result.put("memory_policy_revision",settings.get("revision"));result.put("memory_usage",Map.of("date",today().toString(),"attempts",used,"remaining",Math.max(0,((Number)settings.get("memory_daily_attempt_limit")).intValue()-used)));return result;}
    public void enroll(String type,UUID id,long revision){if(!enabled())return;var settings=settings();db.update("UPDATE understanding_jobs SET automatic_memory=true,memory_policy_revision=?,status=CASE WHEN status='paused' AND error_code='LONG_RECORD_AUTH_REQUIRED' THEN 'queued' ELSE status END,calls_granted=CASE WHEN schema_version=3 THEN 1 ELSE calls_granted END,calls_remaining=CASE WHEN schema_version=3 AND status='paused' AND error_code='LONG_RECORD_AUTH_REQUIRED' THEN 1 ELSE calls_remaining END,error_code=CASE WHEN error_code='LONG_RECORD_AUTH_REQUIRED' THEN NULL ELSE error_code END,message=CASE WHEN status='paused' AND error_code='LONG_RECORD_AUTH_REQUIRED' THEN '已获全局记忆授权，按资源策略分段整理' ELSE message END WHERE source_type=? AND source_id=? AND source_revision=? AND status NOT IN ('succeeded','stale','cancelled') AND NOT automatic_memory AND purpose='record'",settings.get("revision"),type,id,revision);}
    private static final String SHANGHAI_DAY = "(now() AT TIME ZONE 'Asia/Shanghai')::date";
    private static String budgetCanResume(String job) {
        return job + ".status='paused' AND " + job + ".error_code IN ('AUTO_MEMORY_DAILY_LIMIT','AUTO_MEMORY_RECORD_LIMIT')"
            + " AND EXISTS(SELECT 1 FROM understanding_settings cfg WHERE cfg.auto_memory_enabled"
            + " AND (cfg.memory_usage_day IS DISTINCT FROM " + SHANGHAI_DAY + " OR cfg.memory_attempts_today<cfg.memory_daily_attempt_limit)"
            + " AND coalesce((SELECT sum(other.memory_attempts_today) FROM understanding_jobs other"
            + " WHERE other.source_type=" + job + ".source_type AND other.source_id=" + job + ".source_id"
            + " AND other.memory_attempt_day=" + SHANGHAI_DAY + "),0)<cfg.memory_record_daily_attempt_limit)"
            + " AND (" + job + ".purpose='record' OR " + HistoryMemory.inScopeSql(job) + ")";
    }
    public boolean hasPendingWork() {
        return Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM understanding_jobs j WHERE
                (j.status='queued' AND j.calls_remaining>0)
                OR (j.automatic_memory AND (
                    (j.status IN ('paused','failed','blocked') AND j.memory_next_attempt_at<=now()
                        AND (SELECT auto_memory_enabled FROM understanding_settings))
                    OR (""" + " " + budgetCanResume("j") + "))))", Boolean.class));
    }
    /** Recheck both limits together and retain all attempt counters and completed chunks. */
    public void wakeBudgetWaits() {
        db.update("""
            UPDATE understanding_jobs j SET status='queued',calls_granted=1,calls_remaining=1,calls_used=0,
                error_code=NULL,message='自动整理已恢复，等待后台执行',memory_next_attempt_at=NULL,updated_at=now()
            WHERE j.automatic_memory AND """ + " " + budgetCanResume("j"));
    }
    /** Called only by the worker, never by GET. Restores one attempt window, not successful chunks. */
    public void prepareDue(){if(!enabled())return;wakeBudgetWaits();db.update("UPDATE understanding_jobs SET status='queued',calls_granted=1,calls_remaining=1,calls_used=0,error_code=NULL,message='按全局记忆策略等待下一次整理',updated_at=now() WHERE id IN (SELECT id FROM understanding_jobs WHERE automatic_memory AND status IN ('paused','failed','blocked') AND memory_next_attempt_at<=now() AND (purpose='record' OR "+HistoryMemory.inScopeSql("understanding_jobs")+") ORDER BY CASE WHEN purpose='record' THEN 0 ELSE 1 END,memory_next_attempt_at,created_at,id LIMIT 1) AND status IN ('paused','failed','blocked')");
        db.update("UPDATE understanding_chunks SET status='pending',lease_token=NULL,lease_until=NULL WHERE status='failed' AND job_id IN (SELECT id FROM understanding_jobs WHERE automatic_memory AND status='queued' AND calls_remaining>0)");}
    /** The worker holds the parent job lock; reserve global and per-source attempts atomically. */
    public boolean reserve(Map<String,Object> job){if(!Boolean.TRUE.equals(job.get("automatic_memory")))return true;var settings=CommandBus.normalize(db.queryForList("SELECT * FROM understanding_settings FOR UPDATE").get(0));UUID id=UUID.fromString(job.get("id").toString());if(!Boolean.TRUE.equals(settings.get("auto_memory_enabled"))){db.update("UPDATE understanding_jobs SET status='paused',calls_remaining=0,error_code='AUTO_MEMORY_DISABLED',memory_next_attempt_at=NULL,message='自动记忆已关闭，成功结果保留' WHERE id=?",id);return false;}
        LocalDate day=today();int used=day.toString().equals(Objects.toString(settings.get("memory_usage_day"),""))?((Number)settings.get("memory_attempts_today")).intValue():0;
        int recordUsed=db.queryForObject("SELECT coalesce(sum(memory_attempts_today),0)::integer FROM understanding_jobs WHERE source_type=? AND source_id::text=? AND memory_attempt_day=?",Integer.class,job.get("source_type"),job.get("source_id").toString(),day);
        String code=used>=((Number)settings.get("memory_daily_attempt_limit")).intValue()?"AUTO_MEMORY_DAILY_LIMIT":recordUsed>=((Number)settings.get("memory_record_daily_attempt_limit")).intValue()?"AUTO_MEMORY_RECORD_LIMIT":null;
        if(code!=null){db.update("UPDATE understanding_jobs SET status='paused',calls_remaining=0,error_code=?,memory_next_attempt_at=((now() AT TIME ZONE 'Asia/Shanghai')::date+1)::timestamp AT TIME ZONE 'Asia/Shanghai',message=? WHERE id=?",code,code.equals("AUTO_MEMORY_DAILY_LIMIT")?"今日自动整理总额度已用完。":"这条记录的今日整理额度已用完。",id);return false;}
        db.update("UPDATE understanding_settings SET memory_usage_day=?,memory_attempts_today=?",day,used+1);
        db.update("UPDATE understanding_jobs SET memory_attempt_day=?,memory_attempts_today=CASE WHEN memory_attempt_day=? THEN memory_attempts_today+1 ELSE 1 END,memory_next_attempt_at=NULL WHERE id=?",day,day,id);return true;}
    public void defer(UUID id,String code){var settings=settings();int seconds=((Number)settings.get("memory_retry_cooldown_seconds")).intValue();if(Set.of("rate_limit","authentication","configuration").contains(cn.djlife.analysis.AiFailure.category(code)))seconds=Math.max(seconds,3600);db.update("UPDATE understanding_jobs SET memory_next_attempt_at=now()+(? * interval '1 second') WHERE id=? AND automatic_memory AND status IN ('paused','failed','blocked')",seconds,id);}
    public void continueLater(UUID id){db.update("UPDATE understanding_jobs SET memory_next_attempt_at=now() WHERE id=? AND automatic_memory AND status='paused' AND (error_code IS NULL OR error_code='')",id);}
    public Map<String,Object> summary(Map<String,Object> job){var settings=settings();var counts=db.queryForList("SELECT coalesce(automation->>'effect','exception') AS effect,count(*) AS n FROM memory_understanding_candidates WHERE job_id=? AND automation IS NOT NULL GROUP BY coalesce(automation->>'effect','exception')",UUID.fromString(job.get("id").toString()));var effects=new LinkedHashMap<String,Long>();for(String key:List.of("created","reinforced","refined","exceptions"))effects.put(key,0L);for(var row:counts){String key=switch(row.get("effect").toString()){case "create"->"created";case "reinforce"->"reinforced";case "refine","successor","predecessor"->"refined";default->"exceptions";};effects.merge(key,((Number)row.get("n")).longValue(),Long::sum);}String code=Objects.toString(job.get("error_code"),"");String state=!Boolean.TRUE.equals(settings.get("auto_memory_enabled"))?"disabled":"succeeded".equals(job.get("status"))?"completed":code.startsWith("AUTO_MEMORY_")?"waiting_budget":Set.of("failed","blocked","paused").contains(job.get("status"))?"waiting_retry":"processing";var result=new LinkedHashMap<String,Object>();result.put("enabled",Boolean.TRUE.equals(job.get("automatic_memory")));result.put("policy_revision",job.get("memory_policy_revision"));result.put("state",state);result.put("next_attempt_at",job.get("memory_next_attempt_at"));result.put("attempts_today",today().toString().equals(Objects.toString(job.get("memory_attempt_day"),""))?job.get("memory_attempts_today"):0);result.put("daily_limit",settings.get("memory_daily_attempt_limit"));result.put("per_record_daily_limit",settings.get("memory_record_daily_attempt_limit"));result.put("effects",effects);return result;}
}
