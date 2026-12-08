package cn.djlife.understanding;

import cn.djlife.platform.*;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.util.*;
import java.util.function.BiConsumer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Persistence and bounded execution of long jobs; the record service owns candidate/fact rules. */
@Service
public class ChunkJobs {
    private final JdbcTemplate db;private final CommandBus commands;private final cn.djlife.memory.AutomaticMemoryPolicy automaticPolicy;
    public ChunkJobs(JdbcTemplate db,CommandBus commands){this.db=db;this.commands=commands;this.automaticPolicy=new cn.djlife.memory.AutomaticMemoryPolicy(db);}
    private static String hash(String text){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
    private static String text(String type,Map<String,Object> source){return SourceRecord.text(type,source);}
    private Map<String,Object> source(String type,UUID id){return SourceRecord.read(commands,type,id,false);}
    @Transactional(readOnly=true)
    public Map<String,Object> plan(String type,UUID id,Map<String,Object> source) {
        String original=text(type,source);var segments=ChunkPlanner.plan(original);var prior=db.queryForList("SELECT schema_version,status FROM understanding_jobs WHERE source_type=? AND source_id=? AND source_revision=? AND purpose='record'",type,id,source.get("revision"));boolean legacy=!prior.isEmpty()&&((Number)prior.get(0).get("schema_version")).intValue()<3&&prior.get(0).get("status").equals("succeeded");
        int calls=legacy?0:segments.size();if(!prior.isEmpty()&&((Number)prior.get(0).get("schema_version")).intValue()==3)calls=db.queryForObject("SELECT count(*) FROM understanding_chunks k JOIN understanding_jobs j ON j.id=k.job_id WHERE j.source_type=? AND j.source_id=? AND j.source_revision=? AND j.purpose='record' AND k.status<>'succeeded'",Integer.class,type,id,source.get("revision"));
        return Map.of("source_revision",source.get("revision"),"source_hash",hash(original),"total_chars",original.length(),"mode",legacy?"legacy":original.length()>12000?"chunked":"single","chunk_count",segments.size(),"estimated_calls",calls,"default_call_budget",2,"max_chunk_chars",12000,"chunks",segments);
    }
    /** Called inside the source generate/save transaction. Automatic long records have zero permission. */
    public void start(String type,UUID id,Map<String,Object> source,Object references,String model,JsonNode budget,boolean automatic) {start(type,id,source,references,model,budget,automatic,false);}
    public void start(String type,UUID id,Map<String,Object> source,Object references,String model,JsonNode budget,boolean automatic,boolean compareMemories) {start(type,id,source,references,model,budget,automatic,compareMemories,"record");}
    public void start(String type,UUID id,Map<String,Object> source,Object references,String model,JsonNode budget,boolean automatic,boolean compareMemories,String purpose) {
        String original=text(type,source);var segments=ChunkPlanner.plan(original);var rows=db.queryForList("SELECT * FROM understanding_jobs WHERE source_type=? AND source_id=? AND source_revision=? AND purpose=? FOR UPDATE",type,id,source.get("revision"),purpose);UUID job;
        if(rows.isEmpty()) {
            job=UUID.randomUUID();java.time.LocalDate date=SourceRecord.date(type,source);
            db.update("INSERT INTO understanding_jobs(id,source_type,source_id,source_revision,source_hash,source_text,source_date,linked_context,model,trigger_type,purpose,schema_version,association_supported,fact_reference_supported,status,coverage,error_code,message) VALUES(?,?,?,?,?,?,?,?::jsonb,?,?,?,3,true,true,'paused','none','LONG_RECORD_AUTH_REQUIRED','长正文等待明确分段授权')",job,type,id,source.get("revision"),hash(original),original,date,commands.encode(references),model,automatic?"auto":"manual",purpose);
        } else {
            var prior=rows.get(0);job=(UUID)prior.get("id");if(prior.get("status").equals("succeeded"))return;
            if(Set.of("queued","running").contains(prior.get("status"))) {if(automatic)return;throw new ApiException(409,"UNDERSTANDING_ALREADY_RUNNING","当前授权仍在执行，请等待本轮结束。");}
            if(!prior.get("source_hash").equals(hash(original)))throw new ApiException(412,"SOURCE_REVISION_MISMATCH","正文已变化，请刷新来源版本。");
            db.update("UPDATE understanding_jobs SET schema_version=3,association_supported=true,fact_reference_supported=true,source_text=?,linked_context=?::jsonb,coverage=CASE WHEN schema_version<3 THEN 'none' ELSE coverage END WHERE id=?",original,commands.encode(references),job);
        }
        if(db.queryForObject("SELECT count(*) FROM understanding_chunks WHERE job_id=?",Integer.class,job)==0)for(var segment:segments)db.update("INSERT INTO understanding_chunks(id,job_id,chunk_index,core_start,core_end,input_start,input_end,input_hash,boundary_warning) VALUES(?,?,?,?,?,?,?,?,?)",UUID.randomUUID(),job,segment.index(),segment.core_start(),segment.core_end(),segment.input_start(),segment.input_end(),hash(original.substring(segment.input_start(),segment.input_end())),segment.boundary_warning());
        if(automatic)return;
        int remaining=db.queryForObject("SELECT count(*) FROM understanding_chunks WHERE job_id=? AND status<>'succeeded'",Integer.class,job),granted=2;
        if(budget!=null&&!budget.isNull()){if(budget.isTextual()&&budget.asText().equals("all"))granted=remaining;else if(budget.isIntegralNumber()&&budget.canConvertToInt()&&budget.asInt()>0)granted=budget.asInt();else throw new ApiException(400,"INVALID_REQUEST","call_budget须为正整数或all。");}
        granted=Math.min(granted,remaining);if(granted==0)return;
        db.update("UPDATE understanding_jobs SET memory_comparison_context=?::jsonb WHERE id=?",commands.encode(cn.djlife.memory.MemoryComparison.grant(compareMemories)),job);
        db.update("UPDATE understanding_chunks SET status='pending',lease_token=NULL,lease_until=NULL,error_code=NULL,message='等待本轮授权' WHERE job_id=? AND status<>'succeeded'",job);
        db.update("UPDATE understanding_jobs SET status='queued',trigger_type='manual',calls_granted=?,calls_remaining=?,calls_used=0,error_code=NULL,message='分段排队，按本轮预算执行',updated_at=now() WHERE id=?",granted,granted,job);
    }
    @Transactional
    public Map<String,Object> claim(String model) {return claim(model,"record");}
    @Transactional public Map<String,Object> claim(String model,String purpose) {
        automaticPolicy.beginClaim();expire(null);
        var parents=db.queryForList("SELECT * FROM understanding_jobs WHERE schema_version=3 AND status='queued' AND calls_remaining>0 AND purpose=? AND (purpose='record' OR "+cn.djlife.memory.HistoryMemory.inScopeSql("understanding_jobs")+") ORDER BY created_at,id FOR UPDATE SKIP LOCKED LIMIT 1",purpose);if(parents.isEmpty())return null;
        var parent=CommandBus.normalize(parents.get(0));UUID id=UUID.fromString(parent.get("id").toString());if(!current(parent)){invalidateParent(id);return null;}
        var children=db.queryForList("SELECT * FROM understanding_chunks WHERE job_id=? AND status='pending' ORDER BY chunk_index FOR UPDATE LIMIT 1",id);if(children.isEmpty()){finish(id);return null;}
        if(!automaticPolicy.reserve(parent))return null;
        var child=CommandBus.normalize(children.get(0));UUID token=UUID.randomUUID(),chunk=UUID.fromString(child.get("id").toString());
        db.update("UPDATE understanding_chunks SET status='running',attempt=attempt+1,lease_token=?,lease_until=now()+interval '240 seconds',message='正在理解本段',updated_at=now() WHERE id=?",token,chunk);
        db.update("UPDATE understanding_jobs SET status='running',calls_remaining=calls_remaining-1,calls_used=calls_used+1,model=?,updated_at=now() WHERE id=?",model,id);
        parent.put("chunk_id",chunk.toString());parent.put("chunk_index",child.get("chunk_index"));for(String field:List.of("core_start","core_end","input_start","input_end"))parent.put(field,child.get(field));parent.put("chunk_attempt",((Number)child.get("attempt")).intValue()+1);parent.put("lease_token",token.toString());String original=parent.get("source_text").toString();parent.put("chunk_text",original.substring(((Number)child.get("input_start")).intValue(),((Number)child.get("input_end")).intValue()));return parent;
    }
    /** Shared worker/manual stop rule. Never grants calls or queues retries. Parent-first locks match completion. */
    public void expire(UUID selected){
        String scope=selected==null?"":" AND j.id=?";
        String sql="SELECT j.id FROM understanding_jobs j WHERE j.status NOT IN ('stale','cancelled') AND ((j.schema_version<3 AND j.status='running' AND j.lease_until<now()) OR EXISTS(SELECT 1 FROM understanding_chunks k WHERE k.job_id=j.id AND k.status='running' AND k.lease_until<now()))"+scope+" ORDER BY j.id FOR UPDATE OF j"+(selected==null?" SKIP LOCKED":"");
        var parents=selected==null?db.queryForList(sql):db.queryForList(sql,selected);
        for(var parent:parents){Object id=parent.get("id");
            int shortExpired=db.update("UPDATE understanding_jobs SET status='failed',calls_remaining=0,lease_token=NULL,lease_until=NULL,error_code='WORKER_LEASE_EXPIRED',message='执行中断，已停止；请主动重新授权',updated_at=now() WHERE id=? AND schema_version<3 AND status='running' AND lease_until<now()",id);if(shortExpired>0)automaticPolicy.defer((UUID)id,"WORKER_LEASE_EXPIRED");
            int changed=db.update("UPDATE understanding_chunks SET status='failed',error_code='WORKER_LEASE_EXPIRED',message='段执行中断，需重新授权',lease_token=NULL,lease_until=NULL,updated_at=now() WHERE job_id=? AND status='running' AND lease_until<now()",id);
            if(changed>0){db.update("UPDATE understanding_jobs SET status='paused',calls_remaining=0,error_code='WORKER_LEASE_EXPIRED',message='段执行中断，需重新授权',updated_at=now() WHERE id=? AND status NOT IN ('stale','cancelled')",id);finishCoverage((UUID)id);automaticPolicy.defer((UUID)id,"WORKER_LEASE_EXPIRED");}
        }
    }
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void preserve(Map<String,Object> run,UUID token,JsonNode output) {
        if(output==null||!output.isObject()||output.toString().getBytes(StandardCharsets.UTF_8).length>200000)throw new ApiException(502,"CODEX_INVALID_OUTPUT","段结构输出无效或超过审计限制。");
        db.update("UPDATE understanding_chunks SET output_json=?::jsonb WHERE id=? AND job_id=? AND status='running' AND lease_token=?",output.toString(),UUID.fromString(run.get("chunk_id").toString()),UUID.fromString(run.get("id").toString()),token);
    }
    public void complete(Map<String,Object> run,UUID token,JsonNode output,BiConsumer<Map<String,Object>,JsonNode> store) {
        UUID id=UUID.fromString(run.get("id").toString()),chunk=UUID.fromString(run.get("chunk_id").toString());String key="chunk-complete-"+chunk+"-"+token;
        commands.execute(key,"understanding.chunk.complete",Map.of("chunk",chunk,"token",token,"output",output),null,()->{
            var parent=commands.one("SELECT * FROM understanding_jobs WHERE id=? FOR UPDATE",id);expire(id);var child=commands.one("SELECT * FROM understanding_chunks WHERE id=? FOR UPDATE",chunk);
            if(!child.get("status").equals("running")||!token.toString().equals(child.get("lease_token")))return new LinkedHashMap<>(Map.of("stale",true));
            if(!current(parent)){invalidateParent(id);return new LinkedHashMap<>(Map.of("stale",true));}
            if(!"running".equals(parent.get("status")))return new LinkedHashMap<>(Map.of("stale",true));
            store.accept(run,output);
            db.update("UPDATE understanding_chunks SET status='succeeded',lease_token=NULL,lease_until=NULL,error_code=NULL,message='本段完成',updated_at=now() WHERE id=?",chunk);finish(id);return new LinkedHashMap<>(Map.of("completed",true));
        });
    }
    @Transactional
    public void failed(Map<String,Object> run,UUID token,String code,String message) {
        UUID id=UUID.fromString(run.get("id").toString()),chunk=UUID.fromString(run.get("chunk_id").toString());
        var parents=db.queryForList("SELECT status FROM understanding_jobs WHERE id=? FOR UPDATE",id);
        if(parents.isEmpty()||Set.of("stale","cancelled").contains(parents.get(0).get("status")))return;
        int changed=db.update("UPDATE understanding_chunks SET status='failed',error_code=?,message=?,lease_token=NULL,lease_until=NULL WHERE id=? AND status='running' AND lease_token=?",code,message==null?"本段失败，请明确授权继续":message.substring(0,Math.min(500,message.length())),chunk,token);
        if(changed>0){db.update("UPDATE understanding_jobs SET status='paused',calls_remaining=0,error_code=?,message='本轮暂停；已成功段保留，请授权继续',updated_at=now() WHERE id=? AND status NOT IN ('stale','cancelled')",code,id);finishCoverage(id);automaticPolicy.defer(id,code);}
    }
    private boolean current(Map<String,Object> job) {try{var live=source(job.get("source_type").toString(),UUID.fromString(job.get("source_id").toString()));return Boolean.TRUE.equals(live.get("available"))&&((Number)live.get("revision")).longValue()==((Number)job.get("source_revision")).longValue()&&hash(text(job.get("source_type").toString(),live)).equals(job.get("source_hash"));}catch(ApiException e){return false;}}
    private void invalidateParent(UUID id){db.update("UPDATE understanding_jobs SET status='stale',calls_remaining=0,error_code='SOURCE_CHANGED',message='原文已变化，所有分段结果仅供审计' WHERE id=?",id);db.update("UPDATE understanding_chunks SET status='stale',lease_token=NULL,lease_until=NULL WHERE job_id=?",id);}
    public void invalidate(String type,UUID sourceId,long revision,boolean deleted){db.update("UPDATE understanding_chunks SET status='stale',lease_token=NULL,lease_until=NULL WHERE job_id IN (SELECT id FROM understanding_jobs WHERE schema_version=3 AND source_type=? AND source_id=? AND (? OR source_revision<>?))",type,sourceId,deleted,revision);}
    private void finishCoverage(UUID id){db.update("UPDATE understanding_jobs SET coverage=CASE WHEN NOT EXISTS(SELECT 1 FROM understanding_chunks WHERE job_id=? AND status<>'succeeded') THEN 'full' WHEN EXISTS(SELECT 1 FROM understanding_chunks WHERE job_id=? AND status='succeeded') THEN 'partial' ELSE 'none' END WHERE id=?",id,id,id);}
    private void finish(UUID id){finishCoverage(id);db.update("UPDATE understanding_jobs SET status=CASE WHEN coverage='full' THEN 'succeeded' WHEN calls_remaining>0 THEN 'queued' ELSE 'paused' END,message=CASE WHEN coverage='full' THEN '全文核心区间已处理；候选待核对' WHEN calls_remaining>0 THEN '继续本轮下一段' ELSE '本轮预算结束，成功段保留，可授权继续' END,updated_at=now() WHERE id=?",id);automaticPolicy.continueLater(id);}
    public List<Map<String,Object>> children(UUID id){return db.queryForList("SELECT id,model,model_effort,model_settings_revision,chunk_index AS index,status,attempt,lease_until,core_start,core_end,input_start,input_end,error_code,message,boundary_warning,association_context,memory_comparison_context,observation_context,automatic_memory_context,output_json IS NOT NULL AS output_persisted FROM understanding_chunks WHERE job_id=? ORDER BY chunk_index",id).stream().map(CommandBus::normalize).toList();}
    public List<Map<String,Object>> progressChildren(UUID id){return db.queryForList("SELECT id,model,model_effort,model_settings_revision,chunk_index AS index,status,attempt,lease_until,core_start,core_end,boundary_warning FROM understanding_chunks WHERE job_id=? ORDER BY chunk_index",id).stream().map(CommandBus::normalize).toList();}
    public Map<String,Object> metadata(Map<String,Object> parent,List<Map<String,Object>> children) {
        int success=0,failed=0,pending=0,running=0,processed=0,attempts=0;var warnings=new ArrayList<Map<String,Object>>();for(var child:children){String status=child.get("status").toString();if(status.equals("succeeded")){success++;processed+=((Number)child.get("core_end")).intValue()-((Number)child.get("core_start")).intValue();}else if(status.equals("failed"))failed++;else if(status.equals("running"))running++;else if(status.equals("pending"))pending++;attempts+=((Number)child.get("attempt")).intValue();if(child.get("boundary_warning")!=null)warnings.add(Map.of("index",child.get("index"),"reason",child.get("boundary_warning")));}
        return Map.of("progress",Map.of("total_chunks",children.size(),"succeeded_chunks",success,"failed_chunks",failed,"pending_chunks",pending,"running_chunks",running,"processed_chars",processed,"total_chars",(parent.get("total_chars") instanceof Number total?total.intValue():parent.get("source_text").toString().length())),"budget",Map.of("last_granted",parent.get("calls_granted"),"remaining",parent.get("calls_remaining"),"used",parent.get("calls_used"),"total_attempts",attempts),"coverage_boundaries",warnings,"continuable",success<children.size()&&!Set.of("running","queued","stale","cancelled").contains(parent.get("status")));
    }
}
