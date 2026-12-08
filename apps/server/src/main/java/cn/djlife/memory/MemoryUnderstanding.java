package cn.djlife.memory;

import cn.djlife.platform.*;
import com.fasterxml.jackson.databind.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Model proposals are separate from the sole human-confirmed memory fact table. */
@Service
public class MemoryUnderstanding {
    public record Selection(UUID candidate_id,long revision,String action,String claim,Long expected_replaced_memory_revision) {public Selection(UUID candidate_id,long revision,String action,String claim){this(candidate_id,revision,action,claim,null);}}
    public static Map<String,Object> selectionPayload(Selection selection){if(selection==null)return null;var payload=new LinkedHashMap<String,Object>();payload.put("candidate_id",selection.candidate_id());payload.put("revision",selection.revision());payload.put("action",selection.action());payload.put("claim",selection.claim());if(selection.expected_replaced_memory_revision()!=null)payload.put("expected_replaced_memory_revision",selection.expected_replaced_memory_revision());return payload;}
    private final ObjectMapper json=new ObjectMapper();
    private final JdbcTemplate db;private final CommandBus commands;private final MemoryFacts facts;private final MemoryComparison comparison;private final AutomaticMemory automatic;
    @Autowired public MemoryUnderstanding(JdbcTemplate db,CommandBus commands,MemoryFacts facts,MemoryComparison comparison,AutomaticMemory automatic){this.db=db;this.commands=commands;this.facts=facts;this.comparison=comparison;this.automatic=automatic;}
    public MemoryUnderstanding(JdbcTemplate db,CommandBus commands,MemoryFacts facts,MemoryComparison comparison){this(db,commands,facts,comparison,null);}
    public MemoryComparison comparison(){return comparison;}
    private static ApiException invalid(String message){return new ApiException(400,"INVALID_UNDERSTANDING_OUTPUT",message);}
    private static String hash(String value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(Exception ex){throw new IllegalStateException(ex);}}
    public void suggest(Map<String,Object> job,JsonNode output,String key) {
        if(!output.isArray()||output.size()>4)throw invalid("记忆建议最多4条。");String original=job.get("source_text").toString();var dedupe=new HashSet<String>();
        for(JsonNode candidate:output) {
            if(!candidate.isObject())throw invalid("记忆建议格式无效。");var fields=new HashSet<String>();candidate.fieldNames().forEachRemaining(fields::add);var expected=new HashSet<>(Set.of("quote","claim","kind","reason","basis"));if(job.get("chunk_id")!=null)expected.add("quote_occurrence");if(candidate.has("change_proposal"))expected.add("change_proposal");boolean auto=Boolean.TRUE.equals(job.get("automatic_memory"))&&automatic!=null;if(auto){expected.add("automation");if(candidate.has("temporal_scope"))expected.add("temporal_scope");}if(!fields.equals(expected))throw invalid("记忆建议字段不完整。");if(auto&&candidate.has("temporal_scope")&&!candidate.path("temporal_scope").isNull()&&!Set.of("current_self_report","current_synthesis").contains(candidate.path("temporal_scope").asText()))throw invalid("认识时间语境无效。");
            String quote=candidate.path("quote").asText(),claim=MemoryFacts.claim(candidate.path("claim").asText()),kind=candidate.path("kind").asText(),reason=candidate.path("reason").asText().strip();MemoryFacts.kind(kind);
            if(!(candidate.path("basis").asText().equals("explicit")||auto&&candidate.path("basis").asText().equals("inferred"))||reason.isEmpty()||reason.length()>500||quote.isBlank()||quote.length()>4000)throw invalid("记忆必须来自明确原话及理由，不能推断。");
            Integer located=cn.djlife.understanding.ChunkEvidence.start(job,candidate);if(located==null)continue;int start=located;String identity=hash(start+":"+(start+quote.length())+":"+kind+":"+MemoryFacts.normalizedClaim(claim));if(!dedupe.add(identity))throw invalid("同一记忆建议重复。");
            Map<String,Object> autoMetadata=auto?automatic.prepare(job,candidate,quote,start):null;
            if(autoMetadata!=null&&Set.of("refine","conflict","evolve").contains(Objects.toString(autoMetadata.get("action"),""))&&autoMetadata.get("target") instanceof Map<?,?> target&&Set.of("fact","preference").contains(kind)&&!MemoryFacts.normalizedClaim(claim).equals(MemoryFacts.normalizedClaim(target.get("claim").toString()))){var copy=candidate.deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)copy).set("change_proposal",json.valueToTree(Map.of("replaces",Map.of("type","memory","id",target.get("id"),"version",target.get("version")),"reason",Objects.toString(autoMetadata.get("reason"),reason))));candidate=copy;}
            UUID replaces=null;Long replacesRevision=null;
            if(candidate.hasNonNull("change_proposal")){var change=candidate.get("change_proposal");if(!Set.of("fact","preference").contains(kind)||!change.isObject()||change.size()!=2||!change.path("replaces").isObject()||change.path("replaces").size()!=3||!"memory".equals(change.path("replaces").path("type").asText()))throw invalid("变化建议格式或类别无效。");
                try{replaces=UUID.fromString(change.path("replaces").path("id").asText());replacesRevision=Long.parseLong(change.path("replaces").path("version").asText());}catch(Exception ex){throw invalid("旧记忆身份无效。");}
                var option=comparison.option(job,replaces,replacesRevision);if(option==null||!kind.equals(option.path("kind").asText())||MemoryFacts.normalizedClaim(claim).equals(MemoryFacts.normalizedClaim(option.path("claim").asText())))throw invalid("变化建议未指向本轮同类别旧记忆或新主张相同。");
                reason=change.path("reason").asText().strip();if(reason.isEmpty()||reason.length()>500)throw invalid("变化理由无效。");
            }
            UUID id=UUID.randomUUID();db.update("INSERT INTO memory_understanding_candidates(id,job_id,source_type,source_id,source_revision,source_hash,quote,quote_start,quote_end,claim,kind,reason,dedupe_key,chunk_id,replaces_memory_id,replaces_memory_revision,basis,automation) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb)",id,UUID.fromString(job.get("id").toString()),job.get("source_type"),UUID.fromString(job.get("source_id").toString()),job.get("source_revision"),job.get("source_hash"),quote,start,start+quote.length(),claim,kind,reason,identity,job.get("chunk_id")==null?null:UUID.fromString(job.get("chunk_id").toString()),replaces,replacesRevision,candidate.path("basis").asText(),autoMetadata==null?null:commands.encode(autoMetadata));
            commands.record("memory_candidate",commands.one("SELECT * FROM memory_understanding_candidates WHERE id=?",id),"suggested",key);
        }
    }
    public List<Map<String,Object>> view(UUID job,String jobStatus,long currentRevision,boolean available) {
        var result=new ArrayList<Map<String,Object>>();for(var row:db.queryForList("SELECT c.*,k.status AS chunk_status,k.chunk_index,k.attempt AS chunk_attempt FROM memory_understanding_candidates c LEFT JOIN understanding_chunks k ON k.id=c.chunk_id WHERE c.job_id=? ORDER BY c.quote_start,c.id",job))result.add(render(CommandBus.normalize(row),jobStatus,currentRevision,available));return result;
    }
    private Map<String,Object> render(Map<String,Object> row,String jobStatus,long currentRevision,boolean available) {
        var result=new LinkedHashMap<>(row);result.put("origin","model_suggested");boolean stale=!available||currentRevision!=((Number)row.get("source_revision")).longValue()||!(row.get("chunk_id")!=null?"succeeded".equals(row.get("chunk_status"))&&!Set.of("stale","cancelled").contains(jobStatus):jobStatus.equals("succeeded"));result.put("stale",stale);
        var existing=facts.exact(row.get("claim").toString(),row.get("kind").toString());result.put("existing_memory",existing==null?null:summary(existing));
        boolean active=existing!=null&&"active".equals(existing.get("status"));
        result.put("confirmation_effect",!active?"create_memory":facts.evidence().equivalent(existing,row)==null?"add_evidence":"reuse_evidence");
        var change=comparison.proposal(row);result.put("change_proposal",change);if(change!=null)result.put("confirmation_effect","replace_memory");result.put("replace_confirmable",!stale&&"pending".equals(row.get("status"))&&comparison.replaceable(row));
        result.put("confirmable",!stale&&row.get("status").equals("pending"));result.put("candidate_kind","memory");
        if(row.get("automation")!=null&&"inferred".equals(row.get("basis"))){var meta=json.valueToTree(row.get("automation"));boolean enough=meta.path("independent_sources").asInt()>=2;result.put("confirmable",!stale&&row.get("status").equals("pending")&&enough);result.put("replace_confirmable",Boolean.TRUE.equals(result.get("replace_confirmable"))&&enough);if(!enough)result.put("reason","推断目前不足两份有效独立依据，保留例外待核对，不作为可信背景。");}
        if(existing!=null&&existing.get("status").equals("retired"))result.put("reason","同句历史记忆已归档；这次确认将建立新项。");return result;
    }
    private static Map<String,Object> summary(Map<String,Object> item){var summary=new LinkedHashMap<String,Object>();for(String field:List.of("id","revision","claim","kind","status","observed_on","observed_basis","observation_range","source_review_state","primary_source_review_state","evidence_summary","context_source_reference","origin"))summary.put(field,item.get(field));return summary;}
    public List<Map<String,Object>> receipts(UUID job) {
        var result=new ArrayList<Map<String,Object>>();
        for(var raw:db.queryForList("SELECT * FROM memory_understanding_candidates WHERE job_id=? AND status<>'pending' ORDER BY quote_start,id",job)) {
            var row=CommandBus.normalize(raw);var receipt=new LinkedHashMap<String,Object>();receipt.put("candidate_id",row.get("id"));receipt.put("status",row.get("status"));receipt.put("created",row.get("created_memory"));receipt.put("transition_direction",row.get("transition_direction"));receipt.put("operation_origin",json.valueToTree(row.get("automation")).path("decision").asText().equals("automatic")?"automatic":"human");receipt.put("target",null);
            var sourceRef=Map.of("type",row.get("source_type"),"id",row.get("source_id"),"version",row.get("source_revision").toString());
            receipt.put("source_reference",sourceRef);receipt.put("evidence_id",null);receipt.put("evidence_added",null);receipt.put("confirmation_effect","rejected".equals(row.get("status"))?"rejected":"legacy_reused");
            var audits=db.queryForList("SELECT snapshot FROM revisions WHERE object_type='memory_candidate' AND object_id=? AND revision=?",UUID.fromString(row.get("id").toString()),row.get("revision"));
            if(!audits.isEmpty()){var audit=commands.decode(audits.get(0).get("snapshot").toString());if(audit.get("evidence_operation") instanceof Map<?,?> operation)for(String field:List.of("confirmation_effect","source_reference","evidence_id","evidence_added","replacement"))receipt.put(field,operation.get(field));}
            if(row.get("accepted_memory_id")!=null) {
                UUID id=UUID.fromString(row.get("accepted_memory_id").toString());var current=facts.item(id);long revision=((Number)row.get("accepted_memory_revision")).longValue();
                var saved=db.queryForList("SELECT snapshot FROM revisions WHERE object_type='memory_item' AND object_id=? AND revision=?",id,revision);Map<String,Object> item=null;
                if(!saved.isEmpty()){item=commands.decode(saved.get(0).get("snapshot").toString());item.putAll(facts.evidence().summary(item,true));item.remove("evidence_snapshot");item.remove("replacement_snapshot");item.remove("evidence_operation");}
                if("legacy_reused".equals(receipt.get("confirmation_effect"))&&Boolean.TRUE.equals(row.get("created_memory"))){receipt.put("confirmation_effect","create_memory");receipt.put("evidence_id","primary:"+id);receipt.put("evidence_added",true);}
                var target=new LinkedHashMap<String,Object>();target.put("type","memory");target.put("id",id.toString());target.put("revision",revision);target.put("current_revision",current.get("revision"));target.put("version_current",((Number)current.get("revision")).longValue()==revision);target.put("item",item);target.put("available","active".equals(current.get("status"))&&"current".equals(current.get("source_review_state"))&&MemoryFacts.normalizedClaim(current.get("claim").toString()).equals(MemoryFacts.normalizedClaim(row.get("claim").toString()))&&Objects.equals(current.get("kind"),row.get("kind")));receipt.put("target",target);
                if(Boolean.TRUE.equals(row.get("replacement_applied"))&&receipt.get("replacement") instanceof Map<?,?> stored){var replacement=new LinkedHashMap<String,Object>();replacement.put("candidate_id",row.get("id"));replacement.put("transition_direction",row.get("transition_direction"));replacement.put("operation_origin",receipt.get("operation_origin"));for(String side:List.of("old_memory","new_memory")){var frozen=(Map<?,?>)stored.get(side);var live=facts.item(UUID.fromString(frozen.get("id").toString()));var detail=new LinkedHashMap<String,Object>();frozen.forEach((k,v)->detail.put(k.toString(),v));for(String field:List.of("claim","observed_on","observed_basis"))detail.putIfAbsent(field,live.get(field));long pinned=((Number)frozen.get(side.equals("old_memory")?"revision_after":"revision")).longValue();detail.put("current_revision",live.get("revision"));detail.put("version_current",((Number)live.get("revision")).longValue()==pinned);detail.put("current_status",live.get("status"));if(side.equals("new_memory"))detail.put("available",target.get("available"));replacement.put(side,detail);}receipt.put("replacement",replacement);}
            }
            result.add(receipt);
        }return result;
    }
    /** Must be called inside the encompassing source/record CommandBus transaction. */
    public void confirm(String type,UUID sourceId,long sourceRevision,List<Selection> selections,String key) {
        if(selections==null)return;if(selections.size()>4)throw new ApiException(400,"INVALID_REQUEST","记忆建议最多4条。");var source=facts.source(type,sourceId,sourceRevision);String original=source.get(type.equals("capture")?"content":"body").toString();var seen=new HashSet<UUID>();preflightReplacements(selections);
        for(var selection:selections) {
            if(selection==null||selection.candidate_id()==null||!seen.add(selection.candidate_id())||selection.revision()<1||!Set.of("accept","reject","replace").contains(Objects.toString(selection.action(),"")))throw new ApiException(400,"INVALID_REQUEST","记忆候选编号/版本/操作无效。");
            var row=commands.one("SELECT c.*,j.status AS job_status,k.status AS chunk_status FROM memory_understanding_candidates c JOIN understanding_jobs j ON j.id=c.job_id LEFT JOIN understanding_chunks k ON k.id=c.chunk_id WHERE c.id=? FOR UPDATE OF c",selection.candidate_id());
            if(!row.get("source_type").equals(type)||!row.get("source_id").equals(sourceId.toString())||((Number)row.get("source_revision")).longValue()!=sourceRevision||!row.get("source_hash").equals(hash(original))||!(row.get("chunk_id")!=null?"succeeded".equals(row.get("chunk_status"))&&!Set.of("stale","cancelled").contains(row.get("job_status")):row.get("job_status").equals("succeeded")))throw new ApiException(412,"SOURCE_REVISION_MISMATCH","记忆建议不属于当前原文版本。");
            if(!row.get("status").equals("pending")) {
                String wanted=selection.action().equals("reject")?"rejected":"accepted";if(selection.action().equals("replace")!=Boolean.TRUE.equals(row.get("replacement_applied"))&&!selection.action().equals("reject"))throw new ApiException(409,"ALREADY_REVIEWED","已处理的记忆操作不同，不能用旧选择覆盖。");if(selection.action().equals("replace")&&!Objects.equals(selection.expected_replaced_memory_revision(),((Number)row.get("replaces_memory_revision")).longValue()))throw new ApiException(409,"ALREADY_REVIEWED","替代目标版本不同。");if(!row.get("status").equals(wanted)||selection.claim()!=null&&!MemoryFacts.claim(selection.claim()).equals(row.get("claim")))throw new ApiException(409,"ALREADY_REVIEWED","该记忆建议已处理，不能覆盖。");long live=((Number)row.get("revision")).longValue();if(selection.revision()!=live&&selection.revision()!=live-1)commands.expect("\""+selection.revision()+"\"",row);continue;
            }
            commands.expect("\""+selection.revision()+"\"",row);
            int start=((Number)row.get("quote_start")).intValue(),end=((Number)row.get("quote_end")).intValue();if(start<0||end>original.length()||!original.substring(start,end).equals(row.get("quote")))throw new ApiException(412,"SOURCE_REVISION_MISMATCH","记忆原文依据已变化。");
            String claim=selection.claim()==null?row.get("claim").toString():MemoryFacts.claim(selection.claim());
            var operation=new LinkedHashMap<String,Object>();operation.put("source_reference",Map.of("type",type,"id",sourceId.toString(),"version",Long.toString(sourceRevision)));operation.put("evidence_id",null);operation.put("evidence_added",false);operation.put("confirmation_effect","rejected");
            if(selection.action().equals("replace")){replace(row,claim,selection,key);continue;}
            if(selection.action().equals("reject"))db.update("UPDATE memory_understanding_candidates SET status='rejected',revision=revision+1,updated_at=now() WHERE id=?",selection.candidate_id());
            else {
                var existing=facts.exact(claim,row.get("kind").toString());boolean reused=existing!=null&&"active".equals(existing.get("status"));
                if(reused){existing=facts.lock(UUID.fromString(existing.get("id").toString()));if(!"active".equals(existing.get("status"))||!MemoryFacts.normalizedClaim(claim).equals(MemoryFacts.normalizedClaim(existing.get("claim").toString()))||!row.get("kind").equals(existing.get("kind")))throw new ApiException(409,"MEMORY_CHANGED","记忆已变化，请刷新后再确认。");}
                var memory=reused?existing:facts.create(claim,row.get("kind").toString(),type,sourceId,sourceRevision,row.get("quote").toString(),selection.candidate_id(),"understanding_confirmed");
                if(automatic!=null)automatic.humanMetadata(row,memory,!reused);
                UUID memoryId=UUID.fromString(memory.get("id").toString());String equivalent=reused?facts.evidence().equivalent(memory,row):null;boolean added=!reused||equivalent==null;
                String effect=!reused?"create_memory":added?"add_evidence":"reuse_evidence";
                if(reused&&added)db.update("UPDATE memory_items SET revision=revision+1,updated_at=now() WHERE id=?",memoryId);
                long acceptedRevision=((Number)memory.get("revision")).longValue()+(reused&&added?1:0);
                db.update("UPDATE memory_understanding_candidates SET status='accepted',claim=?,accepted_memory_id=?,accepted_memory_revision=?,created_memory=?,revision=revision+1,updated_at=now() WHERE id=?",claim,memoryId,acceptedRevision,!reused,selection.candidate_id());
                operation.put("confirmation_effect",effect);operation.put("evidence_added",added);operation.put("evidence_id",!reused?"primary:"+memoryId:added?facts.evidence().candidateIdentity(memory,row):equivalent);
                if(added){var snapshot=facts.snapshot(memoryId);snapshot.put("evidence_operation",operation);commands.record("memory_item",snapshot,reused?"evidence_added":"created_from_understanding",key);}
            }
            var candidateSnapshot=commands.one("SELECT * FROM memory_understanding_candidates WHERE id=?",selection.candidate_id());candidateSnapshot.put("evidence_operation",operation);commands.record("memory_candidate",candidateSnapshot,selection.action(),key);
        }
    }
    private void preflightReplacements(List<Selection> selections){
        var oldIds=new HashSet<UUID>();var locks=new TreeSet<UUID>();var newIds=new HashSet<UUID>();
        for(var selection:selections)if(selection!=null&&"replace".equals(selection.action())){
            if(selection.candidate_id()==null||selection.expected_replaced_memory_revision()==null)throw invalid("替代确认需要旧记忆版本。");
            var row=commands.one("SELECT * FROM memory_understanding_candidates WHERE id=?",selection.candidate_id());if(row.get("replaces_memory_id")==null)throw invalid("这条候选没有可替代目标。");UUID old=UUID.fromString(row.get("replaces_memory_id").toString());
            if(!oldIds.add(old))throw invalid("同批不能对同一旧记忆确认两条替代建议。");locks.add(old);
            String claim=selection.claim()==null?row.get("claim").toString():MemoryFacts.claim(selection.claim());var existing=facts.exact(claim,row.get("kind").toString());if(existing!=null&&"active".equals(existing.get("status"))){UUID id=UUID.fromString(existing.get("id").toString());newIds.add(id);locks.add(id);}
        }
        for(UUID id:newIds)if(oldIds.contains(id))throw invalid("同批替代不能形成自替代或互相退役链。");for(UUID id:locks)facts.lock(id);
    }
    private void replace(Map<String,Object> row,String claim,Selection selection,String key){
        if(row.get("replaces_memory_id")==null||selection.expected_replaced_memory_revision()==null||selection.expected_replaced_memory_revision().longValue()!=((Number)row.get("replaces_memory_revision")).longValue())throw new ApiException(412,"MEMORY_REVISION_MISMATCH","请核对旧认识版本后明确确认替代。");
        UUID oldId=UUID.fromString(row.get("replaces_memory_id").toString());long oldRevision=((Number)row.get("replaces_memory_revision")).longValue();var pinned=comparison.option(row,oldId,oldRevision);var old=facts.lock(oldId);
        if(pinned==null||!comparison.replaceable(row)||!Set.of("fact","preference").contains(row.get("kind").toString())||!row.get("kind").equals(old.get("kind")))throw new ApiException(412,"MEMORY_REVISION_MISMATCH","旧认识或其依据已变化，请重新核对。");
        if(MemoryFacts.normalizedClaim(claim).equals(MemoryFacts.normalizedClaim(old.get("claim").toString())))throw invalid("相同认识只能补充依据，不能替代自己。");
        var existing=facts.exact(claim,row.get("kind").toString());boolean reused=existing!=null&&"active".equals(existing.get("status"));if(reused){existing=facts.lock(UUID.fromString(existing.get("id").toString()));if(!"active".equals(existing.get("status"))||!row.get("kind").equals(existing.get("kind"))||!MemoryFacts.normalizedClaim(claim).equals(MemoryFacts.normalizedClaim(existing.get("claim").toString())))throw new ApiException(409,"MEMORY_CHANGED","新认识已变化，请刷新再确认。");}
        var memory=reused?existing:facts.create(claim,row.get("kind").toString(),row.get("source_type").toString(),UUID.fromString(row.get("source_id").toString()),((Number)row.get("source_revision")).longValue(),row.get("quote").toString(),selection.candidate_id(),"understanding_confirmed");
        if(automatic!=null)automatic.humanMetadata(row,memory,!reused);
        UUID newId=UUID.fromString(memory.get("id").toString());if(newId.equals(oldId))throw invalid("不能替代自身。");String equivalent=reused?facts.evidence().equivalent(memory,row):null;boolean evidenceAdded=!reused||equivalent==null;
        long newRevision=((Number)memory.get("revision")).longValue()+(reused?1:0);
        var priorSnapshot=facts.snapshot(oldId);
        if(reused)db.update("UPDATE memory_items SET revision=revision+1,updated_at=now() WHERE id=?",newId);
        db.update("UPDATE memory_items SET status='retired',revision=revision+1,updated_at=now() WHERE id=?",oldId);
        db.update("UPDATE memory_understanding_candidates SET status='accepted',claim=?,accepted_memory_id=?,accepted_memory_revision=?,created_memory=?,replacement_applied=true,revision=revision+1,updated_at=now() WHERE id=?",claim,newId,newRevision,!reused,selection.candidate_id());
        var replacement=Map.of("candidate_id",selection.candidate_id().toString(),"old_memory",Map.of("id",oldId.toString(),"revision_before",oldRevision,"revision_after",oldRevision+1,"status","retired"),"new_memory",Map.of("id",newId.toString(),"revision",newRevision,"status","active"));
        var operation=new LinkedHashMap<String,Object>();operation.put("confirmation_effect","replace_memory");operation.put("source_reference",Map.of("type",row.get("source_type"),"id",row.get("source_id"),"version",row.get("source_revision").toString()));operation.put("evidence_id",!reused?"primary:"+newId:evidenceAdded?facts.evidence().candidateIdentity(memory,row):equivalent);operation.put("evidence_added",evidenceAdded);operation.put("replacement",replacement);
        var oldSnapshot=facts.snapshot(oldId);oldSnapshot.put("evidence_operation",operation);commands.record("memory_item",oldSnapshot,"replaced",key);var newSnapshot=facts.snapshot(newId);newSnapshot.put("evidence_operation",operation);commands.record("memory_item",newSnapshot,"replacement_confirmed",key);
        var audit=commands.one("SELECT * FROM memory_understanding_candidates WHERE id=?",selection.candidate_id());audit.put("evidence_operation",operation);audit.put("replaced_memory_snapshot",priorSnapshot);commands.record("memory_candidate",audit,"replace",key);
    }
    public List<Map<String,Object>> inbox() {
        var result=new ArrayList<Map<String,Object>>();cn.djlife.understanding.PendingSuggestions.scan(db,"SELECT c.*,j.purpose,j.status AS job_status,k.status AS chunk_status,k.chunk_index,k.attempt AS chunk_attempt,r.source_revision AS live_revision,r.available,r.source_date AS date,r.body AS live_text FROM memory_understanding_candidates c JOIN understanding_jobs j ON j.id=c.job_id LEFT JOIN understanding_chunks k ON k.id=c.chunk_id JOIN understanding_sources r ON r.source_type=c.source_type AND r.source_id=c.source_id WHERE c.status='pending' AND (j.status='succeeded' OR (j.schema_version=3 AND k.status='succeeded' AND j.status NOT IN ('stale','cancelled')))","c", row -> {if(row.get("live_revision")==null||!Boolean.TRUE.equals(row.get("available"))||((Number)row.get("source_revision")).longValue()!=((Number)row.get("live_revision")).longValue())return;if(!row.get("source_hash").equals(hash(Objects.toString(row.get("live_text"),""))))return;var rendered=render(row,row.get("job_status").toString(),((Number)row.get("live_revision")).longValue(),true);rendered.put("source_current_revision",row.get("live_revision"));if(Boolean.TRUE.equals(rendered.get("confirmable")))result.add(rendered);});return result;
    }
}
