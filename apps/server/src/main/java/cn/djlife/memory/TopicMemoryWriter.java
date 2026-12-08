package cn.djlife.memory;

import cn.djlife.platform.*;
import cn.djlife.understanding.SourceRecord;
import com.fasterxml.jackson.databind.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Writes a historical topic conclusion to the canonical memory, with pinned source evidence. */
@Service
public class TopicMemoryWriter {
    private final JdbcTemplate db; private final CommandBus commands; private final MemoryFacts facts; private final ObjectMapper json;
    public TopicMemoryWriter(JdbcTemplate db,CommandBus commands,MemoryFacts facts,ObjectMapper json){this.db=db;this.commands=commands;this.facts=facts;this.json=json;}
    private ApiException invalid(){return new ApiException(409,"TOPIC_EVIDENCE_INSUFFICIENT","专题记忆需要至少两份不同日期、仍然有效的独立原文依据。");}
    @Transactional
    public UUID save(String topic,JsonNode validated,Map<String,Object> frozen,UUID turnId){
        String name=Objects.toString(topic,"").strip();if(name.isBlank()||name.length()>200||turnId==null)throw invalid();
        String claim=MemoryFacts.claim(validated.path("text").asText().replaceAll("[\\r\\n]+"," "));
        db.queryForObject("SELECT pg_advisory_xact_lock(hashtext(?))",Object.class,"topic-memory:"+name);
        var prior=db.queryForList("SELECT object_id FROM revisions WHERE object_type='memory_item' AND CAST(snapshot AS jsonb)->'automation'->>'topic_turn_id'=? ORDER BY revision DESC LIMIT 1",turnId.toString());
        if(!prior.isEmpty())return (UUID)prior.get(0).get("object_id");
        Map<String,JsonNode> items=new HashMap<>();JsonNode snapshot=json.valueToTree(frozen);for(JsonNode item:snapshot.path("items"))items.put(item.path("evidence_id").asText(),item);
        var evidence=new ArrayList<Map<String,Object>>();var keys=new HashSet<String>();
        for(JsonNode citation:validated.path("citations")){
            JsonNode item=items.get(citation.path("evidence_id").asText());if(item==null)throw invalid();JsonNode ref=item.path("reference"),span=citation.path("actual_span");String type=ref.path("type").asText(),quote=citation.path("quote").asText();
            if(!Set.of("capture","journal","source","daily_event").contains(type)||!"text_span".equals(item.path("scope").asText())||quote.isBlank()||!span.path("start").canConvertToInt()||!span.path("end").canConvertToInt()||!ref.equals(citation.path("reference")))continue;
            UUID sourceId;long revision;try{sourceId=UUID.fromString(ref.path("id").asText());revision=Long.parseLong(ref.path("version").asText());}catch(RuntimeException e){throw invalid();}
            var source=facts.source(type,sourceId,revision);String body=SourceRecord.text(type,source);int start=span.path("start").asInt(),end=span.path("end").asInt();
            if(start<0||end<=start||end>body.length()||!body.substring(start,end).equals(quote))throw invalid();
            var date=MemoryFacts.observedOn(type,source);if(date==null||!date.toString().equals(item.path("date").asText()))throw invalid();
            var ev=new LinkedHashMap<String,Object>();ev.put("source_reference",Map.of("type",type,"id",sourceId.toString(),"version",Long.toString(revision)));ev.put("quote",quote);ev.put("quote_start",start);ev.put("quote_end",end);ev.put("source_hash",item.path("source_hash").asText());ev.put("independent_key",item.path("source_hash").asText());
            if(ev.get("source_hash").toString().isBlank()||!facts.evidence().isCurrentEvidence(ev))throw invalid();
            if(keys.add(ev.get("independent_key").toString()))evidence.add(ev);
        }
        Map<String,Object> range=facts.evidence().candidateObservationRange(evidence);if(evidence.size()<2||range==null)throw invalid();
        var existing=db.queryForList("""
            SELECT * FROM memory_items
            WHERE origin='automatic' AND basis='inferred' AND kind='experience' AND status='active'
              AND automation->>'temporal_scope'='historical_topic' AND automation->>'topic'=?
            ORDER BY created_at,id FOR UPDATE
            """,name);
        if(existing.isEmpty())existing=db.queryForList("""
            SELECT m.* FROM memory_items m
            WHERE m.origin='automatic' AND m.basis='inferred' AND m.kind='experience' AND m.status='active'
              AND NOT jsonb_exists(coalesce(m.automation,'{}'::jsonb),'topic')
              AND EXISTS(SELECT 1 FROM knowledge_answer_turns t WHERE t.status='succeeded'
                    AND t.parent_context->>'memory_topic'=? AND t.answer->>'memory_id'=m.id::text)
            ORDER BY m.created_at,m.id FOR UPDATE
            """,name);
        if(existing.size()>1)throw new ApiException(409,"TOPIC_MEMORY_CONFLICT","专题存在多条自动记忆，请先核对。");
        var first=evidence.get(0);var ref=(Map<?,?>)first.get("source_reference");UUID id;boolean created=existing.isEmpty();
        var meta=new LinkedHashMap<String,Object>(Map.of("decision","automatic","temporal_scope","historical_topic","topic",name,"topic_turn_id",turnId.toString(),"topic_evidence",evidence,"observation_range",range,"required_sources",2,"independent_sources",evidence.size()));
        if(validated.path("life_evidence").isArray())meta.put("life_evidence",validated.path("life_evidence"));
        if(created){var row=facts.create(claim,"experience",ref.get("type").toString(),UUID.fromString(ref.get("id").toString()),Long.parseLong(ref.get("version").toString()),first.get("quote").toString(),null,"automatic");id=UUID.fromString(row.get("id").toString());db.update("UPDATE memory_items SET basis='inferred',automation=?::jsonb,observed_on=?::date,observed_basis='source_date' WHERE id=?",commands.encode(meta),range.get("to"),id);}
        else{id=(UUID)existing.get(0).get("id");db.update("UPDATE memory_items SET claim=?,source_type=?,source_id=?,source_revision=?,evidence_quote=?,source_hash=?,automation=?::jsonb,observed_on=?::date,observed_basis='source_date',revision=revision+1,updated_at=now() WHERE id=?",claim,ref.get("type"),UUID.fromString(ref.get("id").toString()),Long.parseLong(ref.get("version").toString()),first.get("quote"),first.get("source_hash"),commands.encode(meta),range.get("to"),id);}
        commands.record("memory_item",facts.snapshot(id),created?"topic_created":"topic_updated","topic-memory-"+turnId);return id;
    }
}
