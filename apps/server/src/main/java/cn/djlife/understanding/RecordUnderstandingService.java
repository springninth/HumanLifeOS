package cn.djlife.understanding;

import cn.djlife.platform.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import cn.djlife.memory.AutomaticMemory;
import cn.djlife.memory.AutomaticMemoryPolicy;

@Service
public class RecordUnderstandingService {
    public record GenerateInput(long source_revision,JsonNode call_budget,Boolean compare_memories) {public GenerateInput(long source_revision,JsonNode call_budget){this(source_revision,call_budget,null);}}
    public record Selection(UUID candidate_id,long revision,JsonNode proposal) {}
    public record ConfirmInput(long source_revision,List<Selection> selections,List<cn.djlife.memory.MemoryUnderstanding.Selection> memory_selections,List<AssociationUnderstanding.Selection> association_selections,List<PlannedTasks.Selection> task_selections) {
        public ConfirmInput(long source_revision,List<Selection> selections,List<cn.djlife.memory.MemoryUnderstanding.Selection> memory_selections,List<AssociationUnderstanding.Selection> association_selections){this(source_revision,selections,memory_selections,association_selections,null);}
        public ConfirmInput(long source_revision,List<Selection> selections,List<cn.djlife.memory.MemoryUnderstanding.Selection> memory_selections){this(source_revision,selections,memory_selections,null,null);}
    }
    public record SettingsInput(Boolean auto_enabled,Boolean auto_memory_enabled,Integer memory_daily_attempt_limit,Integer memory_record_daily_attempt_limit,Integer memory_retry_cooldown_seconds,JsonNode history_memory) {public SettingsInput(Boolean auto_enabled){this(auto_enabled,null,null,null,null,null);}public SettingsInput(Boolean auto_enabled,Boolean auto_memory_enabled,Integer daily,Integer record,Integer cooldown){this(auto_enabled,auto_memory_enabled,daily,record,cooldown,null);}}
    public record Target(String type,UUID id) {}
    private final SourceRecord sources;private cn.djlife.memory.HistoryMemory history;
    @Autowired public void history(cn.djlife.memory.HistoryMemory value){history=value;}
    private final JdbcTemplate db;
    private final CommandBus commands;
    private final ObjectMapper json;
    private final ComposedFacts facts;
    private final UnderstandingProvider provider;
    private final cn.djlife.memory.MemoryUnderstanding memories; private final ChunkJobs chunks; private final AssociationUnderstanding associations;private final PlannedTasks plannedTasks;private final AutomaticMemory automaticMemory;private final AutomaticMemoryPolicy automaticPolicy;
    private ObservationContext observations;
    @Autowired public void observations(ObservationContext value){observations=value;}
    private static final int MAX_INPUT=12000,MAX_CANDIDATES=12;
    public RecordUnderstandingService(JdbcTemplate db,CommandBus commands,ObjectMapper json,ComposedFacts facts,UnderstandingProvider provider,cn.djlife.memory.MemoryUnderstanding memories,ChunkJobs chunks,AssociationUnderstanding associations){this(db,commands,json,facts,provider,memories,chunks,associations,null);}
    @Autowired public RecordUnderstandingService(JdbcTemplate db,CommandBus commands,ObjectMapper json,ComposedFacts facts,UnderstandingProvider provider,cn.djlife.memory.MemoryUnderstanding memories,ChunkJobs chunks,AssociationUnderstanding associations,AutomaticMemory automaticMemory) {
        this.sources=new SourceRecord(db,commands,json);this.db=db;this.commands=commands;this.json=json;this.facts=facts;this.provider=provider;this.memories=memories;this.chunks=chunks;this.associations=associations;this.plannedTasks=new PlannedTasks(db,commands,json);this.automaticMemory=automaticMemory;this.automaticPolicy=automaticMemory==null?new AutomaticMemoryPolicy(db):automaticMemory.policy();
    }
    public Map<String,Object> settings() {
        var result=new LinkedHashMap<String,Object>(Map.of("auto_enabled",db.queryForObject("SELECT auto_enabled FROM understanding_settings",Boolean.class),"provider","codex_chatgpt","model",provider.model(),"limits",Map.of("max_input_chars",200000,"max_chunk_chars",12000,"default_call_budget",2,"max_context_chars",32000,"max_candidates",MAX_CANDIDATES,"max_memory_candidates",4,"max_selections",16,"max_association_candidates",4,"max_association_selections",4,"max_total_selections",20),"long_term_memory",false,"memory_candidates",true));result.putAll(automaticPolicy.view());if(history!=null)result.put("history_memory",history.options());return result;
    }
    public Map<String,Object> settings(SettingsInput input,String key) {
        if(input==null||(input.auto_enabled()==null&&input.auto_memory_enabled()==null&&input.memory_daily_attempt_limit()==null&&input.memory_record_daily_attempt_limit()==null&&input.memory_retry_cooldown_seconds()==null&&input.history_memory()==null))throw invalid("请选择自动理解或自动记忆策略。");
        var payload=new LinkedHashMap<String,Object>();if(input.auto_enabled()!=null)payload.put("auto_enabled",input.auto_enabled());if(input.auto_memory_enabled()!=null)payload.put("auto_memory_enabled",input.auto_memory_enabled());if(input.memory_daily_attempt_limit()!=null)payload.put("memory_daily_attempt_limit",input.memory_daily_attempt_limit());if(input.memory_record_daily_attempt_limit()!=null)payload.put("memory_record_daily_attempt_limit",input.memory_record_daily_attempt_limit());if(input.memory_retry_cooldown_seconds()!=null)payload.put("memory_retry_cooldown_seconds",input.memory_retry_cooldown_seconds());
        if(input.history_memory()!=null)payload.put("history_memory",input.history_memory());
        return commands.execute(key,"understanding.settings",payload,null,()->{
            var current=CommandBus.normalize(db.queryForList("SELECT * FROM understanding_settings FOR UPDATE").get(0));int daily=input.memory_daily_attempt_limit()==null?((Number)current.get("memory_daily_attempt_limit")).intValue():input.memory_daily_attempt_limit(),record=input.memory_record_daily_attempt_limit()==null?((Number)current.get("memory_record_daily_attempt_limit")).intValue():input.memory_record_daily_attempt_limit(),cooldown=input.memory_retry_cooldown_seconds()==null?((Number)current.get("memory_retry_cooldown_seconds")).intValue():input.memory_retry_cooldown_seconds();
            if(daily<1||daily>100||record<1||record>20||record>daily||cooldown<60||cooldown>86400)throw invalid("自动记忆预算或重试间隔无效。");
            db.update("UPDATE understanding_settings SET auto_enabled=coalesce(?,auto_enabled),auto_memory_enabled=coalesce(?,auto_memory_enabled),memory_daily_attempt_limit=?,memory_record_daily_attempt_limit=?,memory_retry_cooldown_seconds=?,revision=revision+1,updated_at=now()",input.auto_enabled(),input.auto_memory_enabled(),daily,record,cooldown);
            if(Boolean.FALSE.equals(input.auto_enabled()))db.update("UPDATE understanding_jobs SET status='cancelled',calls_remaining=0,lease_token=NULL,lease_until=NULL,error_code='AUTO_DISABLED',message='已关闭自动理解，本任务取消；可主动理解该版本。',updated_at=now() WHERE trigger_type='auto' AND NOT automatic_memory AND status IN ('queued','running')");
            if(Boolean.FALSE.equals(input.auto_memory_enabled()))db.update("UPDATE understanding_jobs SET status='paused',calls_remaining=0,memory_next_attempt_at=NULL,error_code='AUTO_MEMORY_DISABLED',message='自动记忆已关闭，成功结果保留' WHERE automatic_memory AND status='queued'");
            if(Boolean.TRUE.equals(input.auto_memory_enabled())&&automaticMemory!=null)automaticMemory.enableLocalIndex(key);
            if(Boolean.TRUE.equals(input.auto_memory_enabled()))db.update("UPDATE understanding_jobs SET memory_next_attempt_at=now() WHERE automatic_memory AND status='paused' AND error_code='AUTO_MEMORY_DISABLED'");
            if(input.history_memory()!=null&&history!=null)history.configure(input.history_memory());
            if(input.memory_daily_attempt_limit()!=null||input.memory_record_daily_attempt_limit()!=null)automaticPolicy.wakeBudgetWaits();
            commands.record("understanding_settings",commands.one("SELECT * FROM understanding_settings"),"updated",key);return settings();
        });
    }
    /** Called within source-save transaction. Never invokes a model or scans old records. */
    public void saved(String type,UUID id,long revision) {
        invalidate(type,id,revision,false);
        if(Boolean.TRUE.equals(db.queryForObject("SELECT auto_enabled FROM understanding_settings",Boolean.class))||automaticPolicy.enabled()) {
            Map<String,Object> source=source(type,id);
            String text=text(source,type);
            if(text.length()>MAX_INPUT && !text.isBlank()) { chunks.start(type,id,source,blockReferences(tree(source.get("content_doc"))),provider.model(),null,true);automaticPolicy.enroll(type,id,revision);return; }
            if(text.isBlank()) {
                // Saving is never blocked by AI limits. A visible blocked job carries full-coverage failure.
                insertBlocked(type,id,revision,source,text.length()>MAX_INPUT?"UNDERSTANDING_INPUT_LIMIT":"UNDERSTANDING_EMPTY_SOURCE",text.length()>MAX_INPUT?"正文超过12000字符，本段不截断理解。":"正文为空，暂无可理解内容。");
            } else {enqueue(type,id,source,true);automaticPolicy.enroll(type,id,revision);}
        }
    }
    public void invalidate(String type,UUID id,long revision,boolean deleted) {
        db.update("UPDATE understanding_jobs SET status=?,calls_remaining=0,lease_token=NULL,lease_until=NULL,error_code='SOURCE_CHANGED',message=?,updated_at=now() WHERE source_type=? AND source_id=? AND "+(deleted?"status<>'cancelled'":"source_revision<>? AND status NOT IN ('stale','cancelled')"),
            deleted?new Object[]{"cancelled","来源已删除，理解结果不可确认。",type,id}:new Object[]{"stale","原文版本已变化，请理解新版本。",type,id,revision});
        chunks.invalidate(type,id,revision,deleted);
    }
    public Map<String,Object> generate(String type,UUID id,GenerateInput input,String key) {checkPurpose(type,"record");
        if(input==null || input.source_revision()<1)throw invalid("请提交已保存的正文版本。");
        var payload=new LinkedHashMap<String,Object>();payload.put("source_revision",input.source_revision());if(input.call_budget()!=null)payload.put("call_budget",input.call_budget());if(input.compare_memories()!=null)payload.put("compare_memories",input.compare_memories());
        return commands.execute(key,"understanding.generate/"+type+"/"+id,payload,null,()->{
            db.queryForList("SELECT id FROM "+sourceTable(type)+" WHERE id=? FOR UPDATE",id);var source=source(type,id);expectSource(source,input.source_revision());
            String text=text(source,type);
            var prior=db.queryForList("SELECT * FROM understanding_jobs WHERE source_type=? AND source_id=? AND source_revision=? AND purpose='record' FOR UPDATE",type,id,input.source_revision());
            if(!prior.isEmpty()){
                if(!Objects.equals(prior.get(0).get("source_hash"),hash(text)))throw new ApiException(409,"SOURCE_CHANGED","来源文本已改变，请刷新。");
                chunks.expire((UUID)prior.get(0).get("id"));
                prior=db.queryForList("SELECT * FROM understanding_jobs WHERE id=? FOR UPDATE",prior.get(0).get("id"));
            }
            if(!automaticPolicy.enabled()&&!prior.isEmpty()&&Boolean.TRUE.equals(prior.get(0).get("automatic_memory"))&&Set.of("failed","blocked","cancelled","paused").contains(prior.get(0).get("status")))db.update("UPDATE understanding_jobs SET automatic_memory=false,memory_next_attempt_at=NULL WHERE id=?",prior.get(0).get("id"));
            if(text.length()>MAX_INPUT){invalidate(type,id,input.source_revision(),false);chunks.start(type,id,source,blockReferences(tree(source.get("content_doc"))),provider.model(),input.call_budget(),false,Boolean.TRUE.equals(input.compare_memories()));return view(type,id);}
            if(text.isBlank())throw invalid("正文为空，暂无可理解内容。");
            invalidate(type,id,input.source_revision(),false);
            boolean newlyQueued=prior.isEmpty();
            if(prior.isEmpty())enqueue(type,id,source,false);
            else if(Set.of("failed","blocked","cancelled","paused").contains(prior.get(0).get("status"))) {
                newlyQueued=true;
                if(!prior.get(0).get("source_hash").equals(hash(text)))throw new ApiException(409,"SOURCE_CHANGED","来源文本已改变，请刷新。");
                db.update("UPDATE understanding_jobs SET status='queued',trigger_type='manual',calls_granted=1,calls_remaining=1,calls_used=0,schema_version=2,association_supported=true,fact_reference_supported=true,error_code=NULL,message='排队等待理解',updated_at=now() WHERE id=?",prior.get(0).get("id"));
            }
            if(newlyQueued)db.update("UPDATE understanding_jobs SET memory_comparison_context=?::jsonb WHERE source_type=? AND source_id=? AND source_revision=? AND purpose='record'",commands.encode(cn.djlife.memory.MemoryComparison.grant(Boolean.TRUE.equals(input.compare_memories()))),type,id,input.source_revision());
            return view(type,id);
        });
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> view(String type,UUID id){return view(type,id,"record",null);}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> view(String type,UUID id,String purpose,UUID selectedJob) {
        checkPurpose(type,purpose);
        var source=source(type,id);long revision=((Number)source.get("revision")).longValue();
        var response=new LinkedHashMap<String,Object>();response.put("source",sources.view(type,source));if(purpose.equals("memory_history"))response.put("capabilities",Map.of("manual_generate",false,"business_confirmation",false,"memory_confirmation",true));
        var jobs=selectedJob==null?db.queryForList("SELECT * FROM understanding_jobs WHERE source_type=? AND source_id=? AND purpose=? ORDER BY source_revision DESC,created_at DESC LIMIT 1",type,id,purpose):db.queryForList("SELECT * FROM understanding_jobs WHERE id=? AND source_type=? AND source_id=? AND purpose=?",selectedJob,type,id,purpose);if(selectedJob!=null&&jobs.isEmpty())throw new ApiException(404,"NOT_FOUND","没有该用途的来源任务。");
        Map<String,Object> job=jobs.isEmpty()?null:CommandBus.normalize(jobs.get(0));if(job!=null)job.put("stored_status",job.get("status"));
        if(job!=null && (((Number)job.get("source_revision")).longValue()!=revision || !Boolean.TRUE.equals(source.get("available")) || !Objects.equals(job.get("source_hash"),hash(text(source,type))))) { job.put("status",Boolean.TRUE.equals(source.get("available"))?"stale":"cancelled");job.put("message","原文已变化或不可用，旧建议不可确认。");job.put("error_code","SOURCE_CHANGED"); }
        var children=job!=null && ((Number)job.get("schema_version")).intValue()==3?chunks.children(UUID.fromString(job.get("id").toString())):List.<Map<String,Object>>of();
        var renderedJob=job==null?null:projectJob(job,children);
        var comparisonCoverage=memories.comparison().jobCoverage(job==null?null:job.get("memory_comparison_context"),children);
        for(var child:children){var associationContext=child.remove("association_context");child.put("association_coverage",associations.coverage(associationContext));child.put("fact_reference_coverage",associations.coverage(associationContext).get("fact_coverage"));child.put("memory_comparison",memories.comparison().coverage(child.remove("memory_comparison_context")));child.put("history_context",cn.djlife.memory.AutomaticMemoryContext.historyView((JsonNode)child.remove("automatic_memory_context"),Boolean.TRUE.equals(child.remove("output_persisted"))));child.put("attempt_scope","cumulative_execution_attempts_legacy_may_be_incomplete");child.put("recovery",cn.djlife.analysis.AiFailure.forState("SOURCE_CHANGED".equals(job.get("error_code"))?job.get("status").toString():child.get("status").toString(),"SOURCE_CHANGED".equals(job.get("error_code"))?"SOURCE_CHANGED":Objects.toString(child.get("error_code"),null)));}response.put("chunks",children);if(renderedJob!=null)renderedJob.put("memory_comparison",comparisonCoverage);response.put("job",renderedJob);
        List<Map<String,Object>> candidates=new ArrayList<>(),receipts=new ArrayList<>();
        if(job!=null)for(var row:db.queryForList("SELECT c.*,k.status AS chunk_status,k.chunk_index,k.attempt AS chunk_attempt FROM understanding_candidates c LEFT JOIN understanding_chunks k ON k.id=c.chunk_id WHERE c.job_id=? ORDER BY c.quote_start,c.id",UUID.fromString(job.get("id").toString()))) {
            var candidate=renderCandidate(CommandBus.normalize(row),source,Objects.toString(job.get("status")));
            candidates.add(candidate);
            if(candidate.get("status").equals("accepted")&&!plannedTasks.createdTask(CommandBus.normalize(row)))receipts.add(Map.of("candidate_id",candidate.get("id"),"targets",resolve(targets(tree(row.get("accepted_targets"))))));
        }
        response.put("association_candidates",job==null?List.of():associations.view(UUID.fromString(job.get("id").toString())));response.put("association_receipts",job==null?List.of():associations.receipts(UUID.fromString(job.get("id").toString())));response.put("candidates",candidates);response.put("receipts",receipts);response.put("task_receipts",job==null?List.of():plannedTasks.receipts(UUID.fromString(job.get("id").toString())));response.put("memory_candidates",job==null?List.of():memories.view(UUID.fromString(job.get("id").toString()),job.get("status").toString(),revision,Boolean.TRUE.equals(source.get("available"))));response.put("memory_receipts",job==null?List.of():memories.receipts(UUID.fromString(job.get("id").toString())));return response;
    }
    /** The same read-only effective state feeds the source panel and global progress list. */
    private Map<String,Object> projectJob(Map<String,Object> job,List<Map<String,Object>> children){
        UnderstandingJobState.observe(job,children);var result=jobView(job);if(Boolean.TRUE.equals(job.get("automatic_memory")))result.put("automatic_memory",automaticPolicy.summary(job));
        if(((Number)job.get("schema_version")).intValue()==3)result.putAll(chunks.metadata(job,children));
        if("cancelled".equals(job.get("status"))&&!"SOURCE_CHANGED".equals(job.get("error_code")))result.put("can_retry",true);
        return result;
    }
    public List<Map<String,Object>> progressJobs(){
        var result=new ArrayList<Map<String,Object>>();
        String sql="SELECT j.* FROM understanding_jobs j JOIN understanding_sources r ON r.source_type=j.source_type AND r.source_id=j.source_id AND r.source_revision=j.source_revision WHERE r.available";
        PendingSuggestions.scan(db,sql,"j",row->{
            String type=row.get("source_type").toString();UUID id=UUID.fromString(row.get("source_id").toString());var live=source(type,id);
            if(!Boolean.TRUE.equals(live.get("available"))||!Objects.equals(row.get("source_hash"),hash(text(live,type))))return;
            row.put("total_chars",text(live,type).length());
            var children=((Number)row.get("schema_version")).intValue()==3?chunks.progressChildren(UUID.fromString(row.get("id").toString())):List.<Map<String,Object>>of();
            var entry=new LinkedHashMap<String,Object>();entry.put("source",inboxSource(type,live));var projected=projectJob(row,children);for(String key:List.of("linked_context_partial","linked_context_omitted_groups","linked_context_omitted_targets","association_coverage","fact_reference_coverage"))projected.remove(key);entry.put("job",projected);entry.put("locator",Map.of("source_type",type,"source_id",id.toString(),"purpose",row.get("purpose"),"job_id",row.get("id")));result.add(entry);
        });return result;
    }
    private static String inboxPrefix(String text,int max){int end=Math.min(text.length(),max);if(end>0&&end<text.length()&&Character.isHighSurrogate(text.charAt(end-1))&&Character.isLowSurrogate(text.charAt(end)))end--;return text.substring(0,end);}
    public Map<String,Object> inboxSource(String type,UUID id) {
        return inboxSource(type,source(type,id));
    }
    private Map<String,Object> inboxSource(String type,Map<String,Object> row){
        var display=ReviewSourceText.display(text(row,type),tree(row.get("content_doc")));
        var item=new LinkedHashMap<String,Object>();item.put("type",type);item.put("id",row.get("id").toString());
        item.put("revision",row.get("revision"));item.put("date",sourceDate(row,type));item.put("available",row.get("available"));
        item.put("title",display.title());item.put("excerpt",inboxPrefix(display.body(),240));return item;
    }
    public List<Map<String,Object>> inbox() {
        var result=new ArrayList<Map<String,Object>>();
        String eligible="c.status='pending' AND (j.status='succeeded' OR (j.schema_version=3 AND k.status='succeeded' AND j.status NOT IN ('stale','cancelled'))) AND ((c.source_type='capture' AND p.deleted_at IS NULL AND p.revision=c.source_revision) OR (c.source_type='journal' AND s.deleted_at IS NULL AND s.revision=c.source_revision)) AND (c.classification='planned' OR (c.classification='occurred' AND (jsonb_typeof(c.proposal->'event')='object' OR jsonb_typeof(c.proposal->'finance')='object' OR jsonb_typeof(c.proposal->'collection')='object')))";
        PendingSuggestions.scan(db,"SELECT c.*,j.purpose,j.status AS job_status,k.status AS chunk_status,k.chunk_index,k.attempt AS chunk_attempt FROM understanding_candidates c JOIN understanding_jobs j ON j.id=c.job_id LEFT JOIN understanding_chunks k ON k.id=c.chunk_id LEFT JOIN captures p ON c.source_type='capture' AND p.id=c.source_id LEFT JOIN journals s ON c.source_type='journal' AND s.id=c.source_id WHERE "+eligible,"c", row -> {
            Map<String,Object> candidate=CommandBus.normalize(row);String type=candidate.get("source_type").toString();UUID id=UUID.fromString(candidate.get("source_id").toString());
            try {
                var s=source(type,id);
                if(!UnderstandingInbox.actionable(Objects.toString(candidate.get("status")),Objects.toString(candidate.get("classification")),tree(candidate.get("proposal")),candidate.get("chunk_id")!=null && "succeeded".equals(candidate.get("chunk_status"))?"succeeded":Objects.toString(candidate.get("job_status")),Boolean.TRUE.equals(s.get("available")),((Number)s.get("revision")).longValue(),((Number)candidate.get("source_revision")).longValue()) || !candidate.get("source_hash").equals(hash(text(s,type))))return;
                var rendered=renderCandidate(candidate,s,Objects.toString(candidate.get("job_status")));if("planned".equals(candidate.get("classification"))&&!PlannedTasks.reviewable((Map<?,?>)rendered.get("task_conversion")))return;rendered.put("source_type",type);rendered.put("source_id",id.toString());rendered.put("source_revision",candidate.get("source_revision"));rendered.put("source_current_revision",s.get("revision"));rendered.put("date",sourceDate(s,type));rendered.put("candidate_kind","record");rendered.put("purpose",candidate.get("purpose"));rendered.put("job_id",candidate.get("job_id"));result.add(rendered);
            }
            catch(ApiException e) { /* Missing sources are not available suggestions. */ }
        });
        result.addAll(memories.inbox());result.addAll(associations.inbox());for(var item:result)if(item.get("purpose")==null)item.put("purpose","record");return result;
    }
    /** One atomic confirmation creates original domain facts plus provenance, never changes prose. */
    public Map<String,Object> confirm(String type,UUID id,ConfirmInput input,String key){return confirm(type,id,input,key,"record",null);}
    public Map<String,Object> confirm(String type,UUID id,ConfirmInput input,String key,String purpose,UUID selectedJob) {
        checkPurpose(type,purpose);
        if(purpose.equals("memory_history")&&input!=null){if(input.selections()!=null&&!input.selections().isEmpty()||input.task_selections()!=null&&!input.task_selections().isEmpty()||input.association_selections()!=null&&!input.association_selections().isEmpty())throw invalid("历史用途只能核对记忆，不能登记业务事实。");}

        if(input==null)throw invalid("请选择建议。");var selections=input.selections()==null?List.<Selection>of():input.selections();var memorySelections=input.memory_selections()==null?List.<cn.djlife.memory.MemoryUnderstanding.Selection>of():input.memory_selections();var associationSelections=input.association_selections()==null?List.<AssociationUnderstanding.Selection>of():input.association_selections();var taskSelections=input.task_selections()==null?List.<PlannedTasks.Selection>of():input.task_selections();
        if(selections.size()+taskSelections.size()>12||memorySelections.size()>4||associationSelections.size()>4||selections.size()+taskSelections.size()+memorySelections.size()+associationSelections.size()<1)throw invalid("业务与待办合计最多12条、记忆最多4条、关联最多4条，总共1至20条。");
        var businessIds=new HashSet<UUID>();for(var selection:selections)if(selection!=null)businessIds.add(selection.candidate_id());for(var selection:taskSelections)if(selection!=null&&businessIds.contains(selection.candidate_id()))throw invalid("同一候选不能同时登记业务与待办。");
        var legacyPayload=new LinkedHashMap<String,Object>();legacyPayload.put("source_revision",input.source_revision());legacyPayload.put("selections",input.selections());
        var memoryPayload=new LinkedHashMap<String,Object>(legacyPayload);memoryPayload.put("memory_selections",input.memory_selections()==null?null:input.memory_selections().stream().map(cn.djlife.memory.MemoryUnderstanding::selectionPayload).toList());
        var associationPayload=new LinkedHashMap<String,Object>(memoryPayload);associationPayload.put("association_selections",input.association_selections());
        var taskPayload=new LinkedHashMap<String,Object>(associationPayload);taskPayload.put("task_selections",input.task_selections());
        return commands.execute(key,"understanding.confirm/"+type+"/"+id+(purpose.equals("record")?"":"/memory_history"),taskSelections.isEmpty()?(associationSelections.isEmpty()?(memorySelections.isEmpty()?legacyPayload:memoryPayload):associationPayload):taskPayload,null,()->{
            sources.read(type,id,true);var source=source(type,id);expectSource(source,input.source_revision());
            for(var selection:memorySelections){var candidate=commands.one("SELECT c.job_id,j.purpose FROM memory_understanding_candidates c JOIN understanding_jobs j ON j.id=c.job_id WHERE c.id=?",selection.candidate_id());if(!purpose.equals(candidate.get("purpose"))||selectedJob!=null&&!selectedJob.toString().equals(candidate.get("job_id")))throw invalid("记忆建议不属于本次用途或任务。");}
            String text=text(source,type);Set<UUID> seen=new HashSet<>();List<Map<String,Object>> checked=new ArrayList<>();
            for(Selection selection:selections) {
                if(selection==null || selection.candidate_id()==null || selection.revision()<1 || !seen.add(selection.candidate_id()))throw invalid("候选编号重复或版本无效。");
                var candidate=commands.one("SELECT c.*,j.status AS job_status,k.status AS chunk_status FROM understanding_candidates c JOIN understanding_jobs j ON j.id=c.job_id LEFT JOIN understanding_chunks k ON k.id=c.chunk_id WHERE c.id=? FOR UPDATE OF c",selection.candidate_id());
                if(!candidate.get("source_type").equals(type) || !candidate.get("source_id").equals(id.toString()) || ((Number)candidate.get("source_revision")).longValue()!=input.source_revision() || !candidate.get("source_hash").equals(hash(text)) || !(candidate.get("chunk_id")!=null?"succeeded".equals(candidate.get("chunk_status"))&&!Set.of("stale","cancelled").contains(candidate.get("job_status")):candidate.get("job_status").equals("succeeded")))throw new ApiException(412,"SOURCE_REVISION_MISMATCH","建议不属于当前已保存版本，请重新理解。");
                if(candidate.get("status").equals("accepted")) {
                    if(plannedTasks.createdTask(candidate))throw new ApiException(409,"ALREADY_REVIEWED","此计划已记为待办，不能当作已发生业务重复确认。");
                    long currentRevision=((Number)candidate.get("revision")).longValue();
                    if(selection.revision()!=currentRevision && selection.revision()!=currentRevision-1)commands.expect("\""+selection.revision()+"\"",candidate);
                    if(selection.proposal()!=null && !selection.proposal().isNull() && !selection.proposal().equals(tree(candidate.get("proposal"))))throw new ApiException(409,"ALREADY_REVIEWED","这条建议已登记，不能用旧确认改写正式事实。");
                    continue;
                }
                commands.expect("\""+selection.revision()+"\"",candidate);
                if(Boolean.TRUE.equals(candidate.get("reference_review_required")))throw new ApiException(409,"REFERENCE_NEEDS_REVIEW","正文标签位置无法明确对应，请先核对来源关联。");
                if(!candidate.get("classification").equals("occurred"))throw new ApiException(409,"CANDIDATE_NOT_CONFIRMABLE","计划、否定或不确定表达不能直接确认为已发生事实。");
                int start=((Number)candidate.get("quote_start")).intValue(),end=((Number)candidate.get("quote_end")).intValue();
                if(start<0 || end>text.length() || !text.substring(start,end).equals(candidate.get("quote")))throw new ApiException(412,"SOURCE_REVISION_MISMATCH","原文片段已变化。");
                JsonNode proposal=selection.proposal()==null || selection.proposal().isNull()?tree(candidate.get("proposal")):selection.proposal();
                validateProposal(proposal,false);
                List<Target> existing=existingForQuote(type,id,text,candidate.get("quote").toString(),tree(source.get("content_doc")),candidate.get("chunk_id")!=null?start:null);
                if(existing.stream().anyMatch(t->!available(t)))throw new ApiException(409,"REFERENCE_UNAVAILABLE","本段曾关联的记录已删除或不可用，请先复核已有记录。");
                for(Target target:existing) {
                    String field=target.type().equals("event")?"event":target.type().equals("collection")?"collection":"finance";
                    if(proposal.hasNonNull(field))throw new ApiException(409,"FACT_REFERENCE_CONFLICT","这段原文已有该类登记，请引用或编辑已有记录，不能重复新增。");
                }
                var prepared=new LinkedHashMap<String,Object>();prepared.put("candidate",candidate);prepared.put("proposal",proposal);prepared.put("existing",existingForQuote(type,id,text,candidate.get("quote").toString(),tree(source.get("content_doc")),candidate.get("chunk_id")!=null?start:null,false));checked.add(prepared);
            }
            // Reject two selected quotes from the same source segment offering the same fact class.
            List<Map<String,Object>> batchClaims=new ArrayList<>();
            for(var prepared:checked) {
                @SuppressWarnings("unchecked") var candidate=(Map<String,Object>)prepared.get("candidate");JsonNode proposal=(JsonNode)prepared.get("proposal");
                for(String field:List.of("event","finance","collection"))if(proposal.hasNonNull(field)) {
                    int start=((Number)candidate.get("quote_start")).intValue(),end=((Number)candidate.get("quote_end")).intValue();
                    for(var prior:batchClaims)if(prior.get("field").equals(field) && start<(Integer)prior.get("end") && (Integer)prior.get("start")<end)throw new ApiException(409,"DUPLICATE_PROPOSAL","两条建议的原文片段重叠且都要新增同类事实，请只选一条核对。");
                    batchClaims.add(Map.of("start",start,"end",end,"field",field));
                }
            }
            for(var prepared:checked) {
                @SuppressWarnings("unchecked") var candidate=(Map<String,Object>)prepared.get("candidate");JsonNode proposal=(JsonNode)prepared.get("proposal");
                @SuppressWarnings("unchecked") List<Target> existing=(List<Target>)prepared.get("existing");List<Target> result=new ArrayList<>(existing);
                UUID collectionId=existing.stream().filter(t->t.type().equals("collection")).map(Target::id).findFirst().orElse(null);
                if(proposal.hasNonNull("collection")) { var item=facts.collection(convert(proposal.get("collection"),ComposedFacts.CollectionInput.class),sourceDate(source,type),null,key);collectionId=UUID.fromString(item.get("id").toString());result.add(new Target("collection",collectionId)); }
                if(proposal.hasNonNull("finance")) { var item=facts.finance(convert(proposal.get("finance"),ComposedFacts.FinanceInput.class),collectionId,key);result.add(new Target("finance_manual_record",UUID.fromString(item.get("id").toString()))); }
                UUID eventId=null;
                if(proposal.hasNonNull("event")) {
                    JsonNode event=proposal.get("event");eventId=UUID.randomUUID();
                    db.update("INSERT INTO daily_events(id,event_date,category,title,body,status,collection_id,source_capture_id,source_capture_revision,source_excerpt,source_journal_id,source_journal_revision) VALUES(?,?,?,?,?,'occurred',?,?,?,?,?,?)",eventId,date(event.get("event_date")),event.path("category").asText().strip(),event.path("title").asText().strip(),event.path("body").asText(),collectionId,type.equals("capture")?id:null,type.equals("capture")?input.source_revision():null,candidate.get("quote"),type.equals("journal")?id:null,type.equals("journal")?input.source_revision():null);
                    commands.record("daily_event",commands.one("SELECT * FROM daily_events WHERE id=?",eventId),"created_from_understanding",key);result.add(new Target("event",eventId));
                }
                if(eventId!=null)for(Target target:result)if(target.type().equals("finance_manual_record")) {
                    UUID linkId=UUID.randomUUID();db.update("INSERT INTO record_links(id,left_type,left_id,right_type,right_id) VALUES(?,'event',?,'finance_manual_record',?) ON CONFLICT DO NOTHING",linkId,eventId,target.id());
                    commands.record("record_link",commands.one("SELECT * FROM record_links WHERE id=?",linkId),"created",key);
                }
                UUID candidateId=UUID.fromString(candidate.get("id").toString());
                for(Target target:result)db.update("INSERT INTO understanding_record_links(candidate_id,source_type,source_id,source_revision,target_type,target_id) VALUES(?,?,?,?,?,?)",candidateId,type,id,input.source_revision(),target.type(),target.id());
                db.update("UPDATE understanding_candidates SET status='accepted',accepted_targets=?::jsonb,proposal=?::jsonb,revision=revision+1,updated_at=now() WHERE id=?",commands.encode(result),proposal.toString(),candidateId);
                commands.record("understanding_candidate",commands.one("SELECT * FROM understanding_candidates WHERE id=?",candidateId),"accepted",key);
            }
            plannedTasks.confirm(type,id,source,taskSelections,associationSelections,key);
            memories.confirm(type,id,input.source_revision(),memorySelections,key);
            associations.confirm(type,id,input.source_revision(),associationSelections,key);
            return view(type,id,purpose,selectedJob);
        });
    }
    @Transactional
    public Map<String,Object> claim() {
        automaticPolicy.beginClaim();automaticPolicy.prepareDue();
        var segmented=chunks.claim(provider.model(),"record");if(segmented!=null)return segmented;
        db.update("UPDATE understanding_jobs SET status='cancelled',calls_remaining=0,error_code='AUTO_DISABLED',message='已关闭自动理解，本任务取消。',updated_at=now() WHERE status='queued' AND trigger_type='auto' AND NOT automatic_memory AND NOT (SELECT auto_enabled FROM understanding_settings)");
        var rows=db.queryForList("SELECT * FROM understanding_jobs WHERE schema_version<3 AND purpose='record' AND status='queued' AND calls_remaining>0 ORDER BY created_at,id FOR UPDATE SKIP LOCKED LIMIT 1");
        if(rows.isEmpty()){var historical=chunks.claim(provider.model(),"memory_history");if(historical!=null)return historical;rows=db.queryForList("SELECT * FROM understanding_jobs j WHERE schema_version<3 AND purpose='memory_history' AND status='queued' AND calls_remaining>0 AND "+cn.djlife.memory.HistoryMemory.inScopeSql("j")+" ORDER BY created_at,id FOR UPDATE SKIP LOCKED LIMIT 1");}
        if(rows.isEmpty())return null;
        var row=rows.get(0);boolean current=false;try{var live=source(row.get("source_type").toString(),UUID.fromString(row.get("source_id").toString()));current=Boolean.TRUE.equals(live.get("available"))&&live.get("revision").toString().equals(row.get("source_revision").toString())&&Objects.equals(row.get("source_hash"),hash(text(live,row.get("source_type").toString())));}catch(ApiException ignored){}
        if(!current){db.update("UPDATE understanding_jobs SET status='stale',calls_remaining=0,error_code='SOURCE_CHANGED',message='来源已变化，未执行旧版本理解',updated_at=now() WHERE id=?",row.get("id"));return null;}
        if(!automaticPolicy.reserve(CommandBus.normalize(row)))return null;
        UUID token=UUID.randomUUID();
        db.update("UPDATE understanding_jobs SET status='running',attempt=attempt+1,calls_remaining=calls_remaining-1,calls_used=calls_used+1,model=?,lease_token=?,lease_until=now()+interval '240 seconds',message='正在理解已保存正文',updated_at=now() WHERE id=?",provider.model(),token,row.get("id"));
        return commands.one("SELECT * FROM understanding_jobs WHERE id=?",row.get("id"));
    }
    public void complete(UUID id,UUID token,JsonNode output) {
        String operationKey="understanding-complete-"+id+"-"+token;
        commands.execute(operationKey,"understanding.complete",Map.of("job",id,"token",token,"output",output),null,()->{
            commands.one("SELECT * FROM understanding_jobs WHERE id=? FOR UPDATE",id);chunks.expire(id);
            var job=commands.one("SELECT * FROM understanding_jobs WHERE id=?",id);
            if(!job.get("status").equals("running") || !token.toString().equals(job.get("lease_token")))return new LinkedHashMap<>(Map.of("stale",true));
            Map<String,Object> source;
            try { source=source(job.get("source_type").toString(),UUID.fromString(job.get("source_id").toString())); }
            catch(ApiException e) { stale(id);return new LinkedHashMap<>(Map.of("stale",true)); }
            String text=job.get("source_text").toString();
            if(!Boolean.TRUE.equals(source.get("available")) || ((Number)source.get("revision")).longValue()!=((Number)job.get("source_revision")).longValue() || !job.get("source_hash").equals(hash(text(source,job.get("source_type").toString())))) { stale(id);return new LinkedHashMap<>(Map.of("stale",true)); }
            int created=storeOutput(job,output,operationKey,source);
            db.update("UPDATE understanding_jobs SET status='succeeded',error_code=NULL,lease_token=NULL,lease_until=NULL,message=?,updated_at=now() WHERE id=?","理解完成，"+created+"条建议待核对。",id);
            return new LinkedHashMap<>(Map.of("created",created));
        });
    }
    private int storeOutput(Map<String,Object> job,JsonNode output,String operationKey,Map<String,Object> source) {
        String text=job.get("source_text").toString();
            boolean memorySchema=((Number)job.get("schema_version")).intValue()>=2;fields(output,memorySchema?Set.of("candidates","memory_candidates","association_candidates"):Set.of("candidates"));if(memorySchema&&!output.has("memory_candidates"))throw invalid("schema2缺少记忆建议数组。");JsonNode candidates=output.path("candidates");if("memory_history".equals(job.get("purpose"))&&(!candidates.isArray()||!candidates.isEmpty()||!output.path("association_candidates").isArray()||!output.path("association_candidates").isEmpty()))throw invalid("历史用途不得输出业务或关联建议。");
            if(!candidates.isArray() || candidates.size()>MAX_CANDIDATES)throw invalid("模型候选数组无效或超过12条。");
            Set<String> keys=new HashSet<>();int created=0;
            for(JsonNode proposalCandidate:candidates) {
                fields(proposalCandidate,job.get("chunk_id")==null?Set.of("quote","classification","event","finance","collection","project_suggestion"):Set.of("quote","classification","event","finance","collection","project_suggestion","quote_occurrence"));
                for(String field:List.of("quote","classification","event","finance","collection"))if(!proposalCandidate.has(field))throw invalid("模型候选缺少结构字段。");
                String quote=textValue(proposalCandidate.get("quote"),4000),classification=proposalCandidate.path("classification").asText();
                if(quote.isBlank())throw invalid("模型原文片段为空。");
                if(!Set.of("occurred","planned","negated","uncertain").contains(classification))throw invalid("模型事实分类无效。");
                Integer located=ChunkEvidence.start(job,proposalCandidate);if(located==null)continue;int start=located;
                ObjectNode proposal=json.createObjectNode();for(String field:List.of("event","finance","collection"))proposal.set(field,proposalCandidate.path(field).isMissingNode()?json.nullNode():proposalCandidate.get(field));
                if(proposalCandidate.hasNonNull("project_suggestion"))proposal.set("project_suggestion",proposalCandidate.get("project_suggestion"));
                if(proposal.hasNonNull("finance") && proposal.get("finance").isObject()) {
                    ObjectNode finance=proposal.get("finance").deepCopy();String amount=UnderstandingMoney.normalize(finance.get("amount"));
                    if(amount==null)finance.putNull("amount");else finance.put("amount",amount);
                    proposal.set("finance",finance);
                }
                validateProposal(proposal,true);
                List<Target> existing=existingForQuote(job.get("source_type").toString(),UUID.fromString(job.get("source_id").toString()),text,quote,tree(source.get("content_doc")),job.get("chunk_id")!=null?start:null);
                for(Target target:existing)proposal.putNull(target.type().equals("event")?"event":target.type().equals("collection")?"collection":"finance");
                String dedupe=hash(start+":"+(start+quote.length()));
                if(!keys.add(dedupe))throw invalid("模型对同一原文片段重复输出建议。");
                boolean ambiguous=RichSpanReferences.resolve(text,tree(source.get("content_doc")),start,start+quote.length(),quote).ambiguous();
                UUID candidateId=UUID.randomUUID();
                db.update("INSERT INTO understanding_candidates(id,job_id,source_type,source_id,source_revision,source_hash,quote_start,quote_end,quote,classification,proposal,existing_targets,dedupe_key,chunk_id,reference_review_required) VALUES(?,?,?,?,?,?,?,?,?,?,?::jsonb,?::jsonb,?,?,?)",candidateId,UUID.fromString(job.get("id").toString()),job.get("source_type"),UUID.fromString(job.get("source_id").toString()),job.get("source_revision"),job.get("source_hash"),start,start+quote.length(),quote,classification,proposal.toString(),commands.encode(existingForQuote(job.get("source_type").toString(),UUID.fromString(job.get("source_id").toString()),text,quote,tree(source.get("content_doc")),job.get("chunk_id")!=null?start:null,false)),dedupe,job.get("chunk_id")==null?null:UUID.fromString(job.get("chunk_id").toString()),ambiguous);
                commands.record("understanding_candidate",commands.one("SELECT * FROM understanding_candidates WHERE id=?",candidateId),"suggested",operationKey);created++;
            }
            if(memorySchema)memories.suggest(job,output.path("memory_candidates"),operationKey);
            if(memorySchema&&!"memory_history".equals(job.get("purpose")))associations.suggest(job,output,operationKey);
        return created;
    }
    @Transactional(readOnly=true) public Map<String,Object> plan(String type,UUID id,long revision) {checkPurpose(type,"record");var live=source(type,id);expectSource(live,revision);return chunks.plan(type,id,live);}
    public void preserveChunk(Map<String,Object> run,UUID token,JsonNode output){chunks.preserve(run,token,output);if(observations!=null)observations.markUsed(run);if(memories.comparison()!=null)memories.comparison().performed(run,token);}
    public void completeChunk(Map<String,Object> run,UUID token,JsonNode output){chunks.complete(run,token,output,(job,value)->storeOutput(job,value,"chunk-store-"+job.get("chunk_id")+"-"+token,source(job.get("source_type").toString(),UUID.fromString(job.get("source_id").toString()))));}
    public void failedChunk(Map<String,Object> run,UUID token,String code,String message){chunks.failed(run,token,code,message);}
    /** Commits before business validation, so an invalid proposal remains auditable at its source version. */
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void preserveOutput(UUID id,UUID token,JsonNode output) {
        if(output==null || !output.isObject() || output.toString().getBytes(StandardCharsets.UTF_8).length>200000)throw new ApiException(502,"CODEX_INVALID_OUTPUT","结构输出无效或超过审计限制，未保存建议。");
        db.update("UPDATE understanding_jobs SET output_json=?::jsonb,updated_at=now() WHERE id=? AND status='running' AND lease_token=?",output.toString(),id,token);
        if(observations!=null)observations.markUsed(Map.of("id",id,"lease_token",token));
        if(memories.comparison()!=null)memories.comparison().performed(Map.of("id",id),token);
    }
    @Transactional
    public void failed(UUID id,UUID token,String code,String message,boolean blocked) {
        db.update("UPDATE understanding_jobs SET status=?,calls_remaining=0,error_code=?,message=?,lease_token=NULL,lease_until=NULL,updated_at=now() WHERE id=? AND status='running' AND lease_token=?",blocked || isPreflightFailure(code)?"blocked":"failed",code,message==null?"理解失败，请检查配置后再试。":message.substring(0,Math.min(500,message.length())),id,token);automaticPolicy.defer(id,code);
    }
    public static boolean isPreflightFailure(String code) { return cn.djlife.analysis.AiFailure.blocked(code); }
    public String modelContext(Map<String,Object> job) {
        var context=new LinkedHashMap<String,Object>();context.put("purpose",Objects.toString(job.get("purpose"),"record"));context.put("source_type",job.get("source_type"));context.put("source_id",job.get("source_id"));context.put("source_revision",job.get("source_revision"));context.put("source_date",Objects.toString(job.get("source_date"),"unknown"));context.put("existing_inline_references",contextSummary(tree(job.get("linked_context")),Boolean.TRUE.equals(job.get("automatic_memory"))?4000:6000));context.put("association_options","memory_history".equals(job.get("purpose"))?Map.of("items",List.of(),"partial",false):associations.context(job,Boolean.TRUE.equals(job.get("automatic_memory"))?10000:12000));
        if(job.get("chunk_id")!=null){int left=((Number)job.get("input_start")).intValue();context.put("chunk_window",Map.of("index",job.get("chunk_index"),"core_start",((Number)job.get("core_start")).intValue()-left,"core_end",((Number)job.get("core_end")).intValue()-left));}
        if(observations!=null){int available=32000-commands.encode(context).length()-(Boolean.TRUE.equals(job.get("automatic_memory"))?1100:300);var observed="record".equals(Objects.toString(job.get("purpose"),"record"))?observations.prepare(job,Math.min(4000,Math.max(0,available))):null;observations.persist(job,observed);if(observed!=null)context.put("observation_context",observed);}
        if(Boolean.TRUE.equals(job.get("automatic_memory"))&&automaticMemory!=null){context.put("automatic_memory",Map.of());context.put("automatic_memory",automaticMemory.context(job,Math.max(0,32000-commands.encode(context).length()+2)));}
        else if(memories.comparison()!=null){context.put("memory_comparison",Map.of());int remaining=32000-commands.encode(context).length()+2;var comparison=memories.comparison().freeze(job,remaining);if(remaining>=2)context.put("memory_comparison",comparison);else context.remove("memory_comparison");}
        String encoded=commands.encode(context);if(encoded.length()>32000)throw new ApiException(400,"UNDERSTANDING_CONTEXT_LIMIT","理解上下文超过32000字符，未调用模型。");return encoded;
    }
    public void discoverHistory(){if(history!=null)history.discover();}
    public Map<String,Object> historyPage(Integer offset,Integer limit){return history.page(offset,limit);}
    @Transactional public UUID enrollHistory(String type,UUID id){var source=sources.read(type,id,true);String original=text(source,type);long revision=((Number)source.get("revision")).longValue();if(original.length()>ChunkPlanner.MAX_SOURCE||original.isBlank())throw invalid("历史正文为空或超出本段完整处理上限。");
        if(original.length()>MAX_INPUT)chunks.start(type,id,source,List.of(),provider.model(),null,true,false,"memory_history");
        else db.update("INSERT INTO understanding_jobs(id,source_type,source_id,source_revision,source_hash,source_text,source_date,model,trigger_type,schema_version,purpose,status,message,calls_granted,calls_remaining) VALUES(?,?,?,?,?,?,?,?,'auto',2,'memory_history','queued','历史认识按原资源策略排队',1,1) ON CONFLICT(source_type,source_id,source_revision,purpose) DO NOTHING",UUID.randomUUID(),type,id,revision,hash(original),original,sourceDate(source,type),provider.model());
        var job=commands.one("SELECT * FROM understanding_jobs WHERE source_type=? AND source_id=? AND source_revision=? AND purpose='memory_history' FOR UPDATE",type,id,revision);if(!job.get("status").equals("succeeded")){db.update("UPDATE understanding_jobs SET automatic_memory=true,memory_policy_revision=(SELECT revision FROM understanding_settings),status=CASE WHEN status IN ('cancelled','paused') THEN 'queued' ELSE status END,calls_granted=CASE WHEN calls_remaining=0 THEN 1 ELSE calls_granted END,calls_remaining=CASE WHEN calls_remaining=0 THEN 1 ELSE calls_remaining END,error_code=NULL WHERE id=?",UUID.fromString(job.get("id").toString()));db.update("UPDATE understanding_chunks SET status='pending',lease_token=NULL,lease_until=NULL WHERE job_id=? AND status='stale'",UUID.fromString(job.get("id").toString()));}return UUID.fromString(job.get("id").toString());}
    public boolean pendingAiWork(){return automaticPolicy.hasPendingWork();}
    @Transactional public void freezeAiRuntime(Map<String,Object> run,cn.djlife.ai.AiRuntimeSettings.Selection selected){
        UUID id=UUID.fromString(run.get("id").toString()),token=UUID.fromString(run.get("lease_token").toString());commands.one("SELECT id FROM understanding_jobs WHERE id=? FOR UPDATE",id);
        int changed;if(run.get("chunk_id")!=null){changed=db.update("UPDATE understanding_chunks SET model=?,model_effort=?,model_settings_revision=? WHERE id=? AND status='running' AND lease_token=? AND lease_until>now()",selected.model(),selected.effort(),selected.settings_revision(),UUID.fromString(run.get("chunk_id").toString()),token);if(changed>0)db.update("UPDATE understanding_jobs SET model=?,model_effort=?,model_settings_revision=?,provider=? WHERE id=? AND status='running'",selected.model(),selected.effort(),selected.settings_revision(),selected.provider(),id);}
        else changed=db.update("UPDATE understanding_jobs SET model=?,model_effort=?,model_settings_revision=?,provider=? WHERE id=? AND status='running' AND lease_token=? AND lease_until>now()",selected.model(),selected.effort(),selected.settings_revision(),selected.provider(),id,token);
        if(changed==0)throw new ApiException(409,"SOURCE_CHANGED","任务已失去本次执行租约，未调用模型。");
    }
    @Transactional public void deferAi(Map<String,Object> run,String code){UUID id=UUID.fromString(run.get("id").toString()),token=UUID.fromString(run.get("lease_token").toString());commands.one("SELECT id FROM understanding_jobs WHERE id=? FOR UPDATE",id);if(run.get("chunk_id")!=null){int changed=db.update("UPDATE understanding_chunks SET status='pending',lease_token=NULL,lease_until=NULL WHERE id=? AND status='running' AND lease_token=?",UUID.fromString(run.get("chunk_id").toString()),token);if(changed>0)db.update("UPDATE understanding_jobs SET status='queued',calls_remaining=calls_remaining+1,calls_used=greatest(0,calls_used-1),message='等待AI控制恢复，不新增授权' WHERE id=? AND status='running'",id);}else db.update("UPDATE understanding_jobs SET status='queued',calls_remaining=calls_remaining+1,calls_used=greatest(0,calls_used-1),lease_token=NULL,lease_until=NULL,message='等待AI控制恢复，不新增授权' WHERE id=? AND status='running' AND lease_token=?",id,token);}
    public boolean recoverAutomatic(){if(automaticMemory!=null&&automaticMemory.resumeOne())return true;return associations.resumeAutomatic();}
    public void applyAutomatic(Map<String,Object> run){if(!Boolean.TRUE.equals(run.get("automatic_memory")))return;UUID job=UUID.fromString(run.get("id").toString()),chunk=run.get("chunk_id")==null?null:UUID.fromString(run.get("chunk_id").toString());try{if(automaticMemory!=null)automaticMemory.apply(job,chunk);}finally{associations.applyAutomatic(job,chunk);}}
    /** Deduplicated identity hints have their own character budget; full source prose is never truncated. */
    private Map<String,Object> contextSummary(JsonNode snapshot){return contextSummary(snapshot,3200);}
    private Map<String,Object> contextSummary(JsonNode snapshot,int budget) {
        Map<String,Set<Target>> grouped=new LinkedHashMap<>();
        if(snapshot!=null && snapshot.isArray())for(JsonNode block:snapshot)grouped.computeIfAbsent(block.path("text").asText(),ignored->new LinkedHashSet<>()).addAll(targets(block.get("targets")));
        List<Map<String,Object>> items=new ArrayList<>();int omittedGroups=0,omittedTargets=0;boolean partial=false;
        for(var group:grouped.entrySet()) {
            String text=group.getKey();if(text.length()>160) { text=text.substring(0,160);partial=true; }
            List<Target> selected=new ArrayList<>();Map<String,Object> item=new LinkedHashMap<>();item.put("text",text);item.put("targets",selected);items.add(item);
            if(commands.encode(items).length()>budget) { items.remove(items.size()-1);omittedGroups++;omittedTargets+=group.getValue().size();partial=true;continue; }
            for(Target target:group.getValue()) {
                selected.add(target);
                if(commands.encode(items).length()>budget) { selected.remove(selected.size()-1);omittedTargets++;partial=true; }
            }
            if(selected.isEmpty()) { items.remove(items.size()-1);omittedGroups++;partial=true; }
        }
        return Map.of("items",items,"partial",partial,"omitted_groups",omittedGroups,"omitted_targets",omittedTargets,"selection","deduplicated sentence hints; identity only; source prose remains full");
    }
    private void enqueue(String type,UUID id,Map<String,Object> source,boolean automatic) {
        String text=text(source,type);UUID job=UUID.randomUUID();
        db.update("INSERT INTO understanding_jobs(id,source_type,source_id,source_revision,source_hash,source_text,source_date,linked_context,model,trigger_type,schema_version,association_supported,fact_reference_supported,calls_granted,calls_remaining,calls_used,status,message) VALUES(?,?,?,?,?,?,?,?::jsonb,?,?,2,true,true,1,1,0,'queued','排队等待理解') ON CONFLICT(source_type,source_id,source_revision,purpose) DO NOTHING",job,type,id,source.get("revision"),hash(text),text,sourceDate(source,type),commands.encode(blockReferences(tree(source.get("content_doc")))),provider.model(),automatic?"auto":"manual");
    }
    private void insertBlocked(String type,UUID id,long revision,Map<String,Object> source,String code,String message) {
        db.update("INSERT INTO understanding_jobs(id,source_type,source_id,source_revision,source_hash,source_text,source_date,model,schema_version,status,error_code,message) VALUES(?,?,?,?,?,'',?,?,2,'blocked',?,?) ON CONFLICT(source_type,source_id,source_revision,purpose) DO NOTHING",UUID.randomUUID(),type,id,revision,hash(text(source,type)),sourceDate(source,type),provider.model(),code,message);
    }
    private Map<String,Object> source(String type,UUID id){return sources.read(type,id,false);}
    private static String sourceTable(String type){return SourceRecord.table(type);}
    private static String text(Map<String,Object> source,String type){return SourceRecord.text(type,source);}
    private static LocalDate sourceDate(Map<String,Object> source,String type){return SourceRecord.date(type,source);}
    private static void checkPurpose(String type,String purpose){if(!Set.of("record","memory_history").contains(Objects.toString(purpose,""))||type.equals("source")&&!purpose.equals("memory_history"))throw invalid("该来源只支持历史记忆用途。");}
    private static void expectSource(Map<String,Object> source,long revision) { if(!Boolean.TRUE.equals(source.get("available")) || ((Number)source.get("revision")).longValue()!=revision)throw new ApiException(412,"SOURCE_REVISION_MISMATCH","原文已修改或删除，请先保存并理解当前版本。"); }
    private Map<String,Object> jobView(Map<String,Object> job) { var result=new LinkedHashMap<String,Object>();for(String field:List.of("id","purpose","source_revision","status","attempt","error_code","message","coverage","model","model_effort","model_settings_revision","provider","schema_version","stored_status","lease_state","lease_until","pause_reason","task_group","updated_at","observation_context"))result.put(field,job.get(field));result.put("history_context",cn.djlife.memory.AutomaticMemoryContext.historyView((JsonNode)job.get("automatic_memory_context"),job.get("output_json")!=null));var recovery=cn.djlife.analysis.AiFailure.forState(job.get("status").toString(),Objects.toString(job.get("error_code"),null));result.put("recovery",recovery);result.put("can_retry",recovery!=null&&Boolean.TRUE.equals(recovery.get("retryable"))&&Set.of("failed","blocked","paused").contains(job.get("status")));if(((Number)job.get("schema_version")).intValue()<3){result.put("attempt_scope","cumulative_execution_attempts_legacy_may_be_incomplete");result.put("budget",Map.of("last_granted",job.get("calls_granted"),"remaining",job.get("calls_remaining"),"used",job.get("calls_used"),"total_attempts",job.get("attempt")));}result.put("change_supported",true);result.put("association_supported",Boolean.TRUE.equals(job.get("association_supported")));result.put("fact_reference_supported",Boolean.TRUE.equals(job.get("fact_reference_supported")));result.put("fact_reference_coverage",associations.coverage(job.get("association_context")).get("fact_coverage"));result.put("association_coverage",associations.coverage(job.get("association_context")));result.put("memory_supported",((Number)job.get("schema_version")).intValue()>=2);var summary=contextSummary(tree(job.get("linked_context")));result.put("linked_context_partial",summary.get("partial"));result.put("linked_context_omitted_groups",summary.get("omitted_groups"));result.put("linked_context_omitted_targets",summary.get("omitted_targets"));return result; }
    private Map<String,Object> renderCandidate(Map<String,Object> row,Map<String,Object> source,String jobStatus) {
        var result=new LinkedHashMap<String,Object>();for(String field:List.of("id","revision","status","classification","quote","quote_start","quote_end","chunk_id","chunk_index","chunk_attempt"))result.put(field,row.get(field));
        JsonNode proposal=tree(row.get("proposal"));result.put("proposal",proposal);
        List<Target> existing=new ArrayList<>(targets(tree(row.get("existing_targets"))));if(((Number)source.get("revision")).longValue()==((Number)row.get("source_revision")).longValue())for(var reference:associations.activeFactTargets(row.get("source_type").toString(),UUID.fromString(row.get("source_id").toString()),((Number)row.get("source_revision")).longValue(),((Number)row.get("quote_start")).intValue(),((Number)row.get("quote_end")).intValue())){var target=new Target(reference.get("type").toString(),UUID.fromString(reference.get("id").toString()));if(!existing.contains(target))existing.add(target);}result.put("existing_targets",resolve(existing));
        String reason=null;
        if(!Boolean.TRUE.equals(source.get("available")) || ((Number)source.get("revision")).longValue()!=((Number)row.get("source_revision")).longValue() || !(row.get("chunk_id")!=null?"succeeded".equals(row.get("chunk_status"))&&!Set.of("stale","cancelled").contains(jobStatus):jobStatus.equals("succeeded")))reason="原文版本已变化，旧建议不可确认。";
        else if(!row.get("status").equals("pending"))reason="已确认登记。";
        else if(Boolean.TRUE.equals(row.get("reference_review_required")))reason="正文标签与重复句的位置不能可靠核对，请先复核引用。";
        else if(!row.get("classification").equals("occurred"))reason="计划、否定或不确定表达，请保留为原文，不直接登记已发生事实。";
        else if(existing.stream().anyMatch(t->!available(t)))reason="已有登记不可用，请先复核原记录。";
        else if(existing.stream().anyMatch(t->proposal.hasNonNull(t.type().equals("event")?"event":t.type().equals("collection")?"collection":"finance")))reason="这段原文已有同类登记，请保留已有引用，避免重复新增。";
        else try { validateProposal(proposal,false); } catch(ApiException e) { reason=e.getMessage(); }
        result.put("confirmable",reason==null);result.put("reason",reason);if("planned".equals(row.get("classification"))){result.put("optional_task",true);result.put("task_conversion",plannedTasks.conversion(row,source,jobStatus));}return result;
    }
    private void validateProposal(JsonNode proposal,boolean draft) {
        fields(proposal,Set.of("event","finance","collection","project_suggestion"));
        if(proposal.hasNonNull("project_suggestion")){var suggestion=proposal.get("project_suggestion");fields(suggestion,Set.of("title"));requiredText(suggestion.get("title"),200);}
        boolean any=false;
        for(String field:List.of("event","finance","collection"))if(proposal.hasNonNull(field)) {
            any=true;JsonNode input=proposal.get(field);
            if(field.equals("event")) {
                fields(input,Set.of("event_date","category","title","body","status"));requiredText(input.get("category"),80);requiredText(input.get("title"),200);textValue(input.get("body"),20000);String status=input.path("status").asText();
                if(!Set.of("occurred","planned","unknown","cancelled").contains(status))throw invalid("事项状态无效。");
                if(!draft && !status.equals("occurred"))throw new ApiException(409,"CANDIDATE_NOT_CONFIRMABLE","事项尚未明确为已发生。");
                if(!input.hasNonNull("event_date")) { if(!draft)throw new ApiException(409,"CANDIDATE_NOT_CONFIRMABLE","事项实际日期未知，请核对日期后确认。"); } else date(input.get("event_date"));
            } else if(field.equals("finance")) {
                fields(input,Set.of("event_date","title","kind","amount","category","note","account_id"));requiredText(input.get("title"),200);textValue(input.get("category"),80);textValue(input.get("note"),4000);
                if(!Set.of("expense","income","transfer","refund").contains(input.path("kind").asText()))throw invalid("收支类型无效。");
                if(!input.hasNonNull("event_date")) { if(!draft)throw new ApiException(409,"CANDIDATE_NOT_CONFIRMABLE","收支日期未知，请补全后确认。"); } else date(input.get("event_date"));
                if(!input.hasNonNull("amount")) { if(!draft)throw new ApiException(409,"CANDIDATE_NOT_CONFIRMABLE","实际金额未知，请补全后确认。"); }
                else { BigDecimal amount;try { amount=new BigDecimal(input.get("amount").asText()); }catch(Exception e) { throw invalid("模型金额格式无效。"); }if(amount.signum()<=0 || amount.scale()>2 || amount.compareTo(new BigDecimal("999999999999.99"))>0)throw invalid("金额应为正数，最多12位整数和2位小数。"); }
                if(input.hasNonNull("account_id"))EditorReferences.uuid(input.get("account_id"));
            } else {
                fields(input,Set.of("title","kind","notes","occurred_on"));requiredText(input.get("title"),200);requiredText(input.get("kind"),64);textValue(input.get("notes"),10000);
                if(input.hasNonNull("occurred_on"))date(input.get("occurred_on"));
                else if(!draft)throw new ApiException(409,"CANDIDATE_NOT_CONFIRMABLE","物品发生日期未知，请补全后确认。");
            }
        }
        if(!any && !draft)throw new ApiException(409,"CANDIDATE_NOT_CONFIRMABLE","这段内容已有登记或没有可新增事实，请查看已有记录。");
    }
    private List<Target> existingForQuote(String type,UUID id,String sourceText,String quote,JsonNode doc,Integer explicitStart) {
        return existingForQuote(type,id,sourceText,quote,doc,explicitStart,true);
    }
    private List<Target> existingForQuote(String type,UUID id,String sourceText,String quote,JsonNode doc,Integer explicitStart,boolean includeAssociations) {
        int start=explicitStart==null?sourceText.indexOf(quote):explicitStart,end=start+quote.length();Set<Target> existing=new LinkedHashSet<>();
        var rich=RichSpanReferences.resolve(sourceText,doc,start,end,quote);for(JsonNode target:rich.targets())existing.addAll(targets(json.valueToTree(List.of(target))));
        long revision=((Number)source(type,id).get("revision")).longValue();
        for(var row:db.queryForList("SELECT c.accepted_targets,c.source_revision,c.quote_start,c.quote_end,j.source_text AS old_text,j.source_date AS old_date FROM understanding_candidates c JOIN understanding_jobs j ON j.id=c.job_id WHERE c.source_type=? AND c.source_id=? AND c.status='accepted' AND ((c.source_revision=? AND c.quote_start<? AND c.quote_end>?) OR (c.source_revision<>? AND c.quote=?))",type,id,revision,end,start,revision,quote)) {
            boolean same=((Number)row.get("source_revision")).longValue()==revision;
            String old=Objects.toString(row.get("old_text"),"");
            if(same||QuoteLineage.sameUniqueQuote(sourceText,old,quote,sourceDate(source(type,id),type),row.get("old_date")))existing.addAll(targets(tree(row.get("accepted_targets"))));
        }
        if(includeAssociations)for(var reference:associations.activeFactTargets(type,id,revision,start,end))existing.add(new Target(reference.get("type").toString(),UUID.fromString(reference.get("id").toString())));
        return existing.stream().filter(target->!target.type().equals("task")).toList();
    }
    private List<Map<String,Object>> blockReferences(JsonNode doc) { List<Map<String,Object>> result=new ArrayList<>();if(doc!=null && !doc.isNull())blocks(doc,result);return result; }
    private void blocks(JsonNode node,List<Map<String,Object>> result) {
        if(Set.of("paragraph","heading").contains(node.path("type").asText())) {
            StringBuilder text=new StringBuilder();List<Map<String,Object>> references=new ArrayList<>();flatten(node,text,references);
            var matcher=java.util.regex.Pattern.compile("[^。！？!?；;\\r\\n]+[。！？!?；;]?").matcher(text);
            List<int[]> spans=new ArrayList<>();while(matcher.find())spans.add(new int[]{matcher.start(),matcher.end()});
            for(var reference:references) {
                int position=(Integer)reference.get("position");int[] selected=null;
                for(int[] span:spans)if(position>=span[0] && position<=span[1]) { selected=span;break; }
                if(selected==null && !spans.isEmpty())selected=position<=spans.get(0)[0]?spans.get(0):spans.get(spans.size()-1);
                if(selected!=null)result.add(Map.of("text",text.substring(selected[0],selected[1]),"targets",reference.get("targets")));
            }
        } else if(node.has("content"))for(JsonNode child:node.get("content"))blocks(child,result);
    }
    private void flatten(JsonNode node,StringBuilder text,List<Map<String,Object>> references) {
        if(node.path("type").asText().equals("lifeReference"))references.add(Map.of("position",text.length(),"targets",targets(node.path("attrs").path("targets"))));
        else if(node.path("type").asText().equals("text"))text.append(node.path("text").asText());
        else if(node.path("type").asText().equals("hardBreak"))text.append('\n');
        else if(node.has("content"))for(JsonNode child:node.get("content"))flatten(child,text,references);
    }
    private void collectTargets(JsonNode node,Set<Target> output) { if(node.path("type").asText().equals("lifeReference"))output.addAll(targets(node.path("attrs").path("targets")));if(node.has("content"))for(JsonNode child:node.get("content"))collectTargets(child,output); }
    private static String plain(JsonNode node) { if(node.path("type").asText().equals("text"))return node.path("text").asText();if(node.path("type").asText().equals("lifeReference"))return "〔"+node.path("attrs").path("label").asText()+"〕";StringBuilder text=new StringBuilder();if(node.has("content"))for(JsonNode child:node.get("content"))text.append(plain(child));return text.toString(); }
    private static String normalized(String text) { return text.replaceAll("〔[^〕]{0,160}〕","").replaceAll("[*_~`\\s]",""); }
    private List<Map<String,Object>> resolve(List<Target> targets) { List<Map<String,Object>> result=new ArrayList<>();for(Target target:targets) { var rows=db.queryForList("SELECT * FROM "+targetTable(target.type())+" WHERE id=?",target.id());Map<String,Object> item=rows.isEmpty()?null:CommandBus.normalize(rows.get(0));var entry=new LinkedHashMap<String,Object>();entry.put("type",target.type());entry.put("id",target.id().toString());entry.put("item",item);entry.put("available",available(target,item));result.add(entry); }return result; }
    private boolean available(Target target) { var rows=db.queryForList("SELECT * FROM "+targetTable(target.type())+" WHERE id=?",target.id());return !rows.isEmpty() && available(target,rows.get(0)); }
    private static boolean available(Target target,Map<String,Object> item) { return item!=null && (target.type().equals("finance_ledger_event")?Boolean.TRUE.equals(item.get("active")):item.get("deleted_at")==null); }
    private static String targetTable(String type) { return switch(type) { case "event"->"daily_events";case "collection"->"collections";case "finance_manual_record"->"finance_manual_records";case "finance_ledger_event"->"finance_ledger_events";case "task"->"tasks";default->throw invalid("已有关联的类型无效。"); }; }
    private List<Target> targets(JsonNode value) { List<Target> result=new ArrayList<>();if(value==null || value.isNull())return result;if(!value.isArray())throw invalid("目标身份格式无效。");for(JsonNode node:value) { String type=node.path("type").asText();targetTable(type);result.add(new Target(type,EditorReferences.uuid(node.get("id")))); }return result; }
    private JsonNode tree(Object value) { if(value==null)return null;if(value instanceof JsonNode node)return node;if(value.getClass().getName().equals("org.postgresql.util.PGobject"))try{return json.readTree(value.toString());}catch(Exception e){throw new IllegalStateException(e);}return json.valueToTree(value); }
    private void stale(UUID id) { db.update("UPDATE understanding_jobs SET status='stale',lease_token=NULL,lease_until=NULL,error_code='SOURCE_CHANGED',message='原文已变化，未采纳旧模型输出。',updated_at=now() WHERE id=?",id); }
    private <T>T convert(JsonNode input,Class<T> type) { try{return json.treeToValue(input,type);}catch(Exception e){throw invalid("建议字段格式无效。");} }
    private static LocalDate date(JsonNode node) { try { if(node==null || !node.isTextual())throw new IllegalArgumentException();return LocalDate.parse(node.asText()); }catch(Exception e){throw invalid("建议日期格式无效。");} }
    private static String requiredText(JsonNode node,int max) { String text=textValue(node,max);if(text.isBlank() || text.codePoints().anyMatch(Character::isISOControl))throw invalid("建议标题或原文片段为空或不可读。");return text; }
    private static String textValue(JsonNode node,int max) { if(node==null || !node.isTextual() || node.asText().length()>max)throw invalid("建议文字字段格式或长度无效。");return node.asText(); }
    private static void fields(JsonNode node,Set<String> fields) { if(node==null || !node.isObject())throw invalid("结构输出对象无效。");node.fieldNames().forEachRemaining(field->{if(!fields.contains(field))throw invalid("结构输出包含未知字段。");}); }
    public static String hash(String value) { try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);} }
    private static ApiException invalid(String message) { return new ApiException(400,"INVALID_UNDERSTANDING_OUTPUT",message); }
}
