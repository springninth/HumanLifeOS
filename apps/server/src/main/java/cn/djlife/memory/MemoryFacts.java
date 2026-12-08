package cn.djlife.memory;

import cn.djlife.platform.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** The shared fact writer and source boundary for manual and model-confirmed memories. */
@Service
public class MemoryFacts {
    private final JdbcTemplate db;
    private final CommandBus commands;
    private final MemoryEvidence evidence;
    public MemoryFacts(JdbcTemplate db,CommandBus commands,MemoryEvidence evidence){this.db=db;this.commands=commands;this.evidence=evidence;}
    public MemoryEvidence evidence(){return evidence;}
    public Map<String,Object> snapshot(UUID id){return evidence.snapshot(item(id));}
    public Map<String,Object> lock(UUID id){commands.one("SELECT * FROM memory_items WHERE id=? FOR UPDATE",id);return item(id);}
    public static String claim(String input) {
        String value=input==null?"":input.strip();
        if(value.isEmpty()||value.length()>2000||value.codePoints().anyMatch(Character::isISOControl))throw new ApiException(400,"INVALID_REQUEST","记忆内容应为1至2000个可读字符。");
        return value;
    }
    public static void kind(String kind) {if(!Set.of("fact","experience","preference").contains(Objects.toString(kind,"")))throw new ApiException(400,"INVALID_REQUEST","记忆类别无效。");}
    public static String normalizedClaim(String value){return claim(value).replaceAll("\\s+"," ");}
    private static String hash(String value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(Exception ex){throw new IllegalStateException(ex);}}
    public Map<String,Object> item(UUID id){return evidence.decorate(commands.one("SELECT "+MemoryContextService.FIELDS+MemoryContextService.FROM+" WHERE m.id=?",id));}
    public Map<String,Object> exact(String claim,String kind) {
        var found=db.queryForList("SELECT * FROM (SELECT "+MemoryContextService.FIELDS+MemoryContextService.FROM+") memory WHERE regexp_replace(btrim(claim),'[[:space:]]+',' ','g')=? AND kind=? ORDER BY (status='active') DESC,(source_review_state='current') DESC,created_at,id LIMIT 1",normalizedClaim(claim),kind);
        return found.isEmpty()?null:evidence.decorate(CommandBus.normalize(found.get(0)));
    }
    public Map<String,Object> source(String type,UUID id,Long expected) {
        String table=Objects.equals(type,"daily_event")?"daily_events":cn.djlife.understanding.SourceRecord.table(type);
        var source=type.equals("daily_event")?commands.one("SELECT * FROM "+table+" WHERE id=? FOR UPDATE",id):cn.djlife.understanding.SourceRecord.read(commands,type,id,true);
        if(source.get("deleted_at")!=null||Boolean.FALSE.equals(source.get("present")))throw new ApiException(409,"SOURCE_IN_TRASH","来源记录已删除。");
        long live=((Number)source.get("revision")).longValue();
        if(expected!=null&&expected.longValue()!=live)throw new ApiException(412,"SOURCE_REVISION_MISMATCH","来源已修改，请重新核对。",Map.of("source_current_revision",live));
        if(type.equals("daily_event"))for(String upstream:List.of("capture","journal"))if(source.get("source_"+upstream+"_id")!=null) {
            var rows=db.queryForList("SELECT revision,deleted_at"+" FROM "+(upstream.equals("capture")?"captures":"journals")+" WHERE id=? FOR UPDATE",UUID.fromString(source.get("source_"+upstream+"_id").toString()));
            Object pinned=source.get("source_"+upstream+"_revision");
            if(rows.isEmpty()||rows.get(0).get("deleted_at")!=null||pinned==null||((Number)pinned).longValue()!=((Number)rows.get(0).get("revision")).longValue())throw new ApiException(409,"SOURCE_NEEDS_REVIEW","事项的原始正文已变化，请先复核事项。");
        }
        return source;
    }
    private static String sourceText(String type,Map<String,Object> source){return cn.djlife.understanding.SourceRecord.text(type,source);}
    public long sourceRevision(String kind,String type,UUID id,Long expected){kind(kind);return ((Number)source(type,id,expected).get("revision")).longValue();}
    public Map<String,Object> create(String claim,String kind,String type,UUID sourceId,long expected,String quote,UUID candidate,String origin) {
        kind(kind);String clean=claim(claim);var source=source(type,sourceId,expected);String original=sourceText(type,source);
        if(quote!=null&&!original.contains(quote))throw new ApiException(412,"SOURCE_REVISION_MISMATCH","记忆原文依据已变化。");
        java.time.LocalDate observed=observedOn(type,source);
        UUID id=UUID.randomUUID();db.update("INSERT INTO memory_items(id,claim,kind,source_type,source_id,source_revision,origin,basis,evidence_quote,source_hash,understanding_candidate_id,observed_on,observed_basis) VALUES(?,?,?,?,?,?,?,'explicit',?,?,?,?,?)",id,clean,kind,type,sourceId,expected,origin,quote,hash(original),candidate,observed,observed==null?"unknown":"source_date");
        return item(id);
    }
    public static java.time.LocalDate observedOn(String type,Map<String,Object> source){Object value=source.get(switch(type){case "capture"->"occurred_on";case "journal"->"journal_date";case "source"->"document_date";case "daily_event"->"event_date";default->throw new ApiException(400,"INVALID_REQUEST","不支持的记忆来源。");});return value==null?null:java.time.LocalDate.parse(value.toString());}
    public Map<String,Object> edit(UUID id,String claim,String kind,String type,UUID sourceId,long expected) {
        kind(kind);String clean=claim(claim);var source=source(type,sourceId,expected);var old=item(id);String original=sourceText(type,source),quote=Objects.toString(old.get("evidence_quote"),null);
        if(quote!=null&&!original.contains(quote))quote=null;
        java.time.LocalDate observed=observedOn(type,source);
        db.update("UPDATE memory_items SET claim=?,kind=?,source_type=?,source_id=?,source_revision=?,origin='manual',basis='explicit',automation=NULL,evidence_quote=?,source_hash=?,observed_on=?,observed_basis=?,revision=revision+1,updated_at=now() WHERE id=?",clean,kind,type,sourceId,expected,quote,hash(original),observed,observed==null?"unknown":"source_date",id);return item(id);
    }
}
