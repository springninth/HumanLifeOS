package cn.djlife.memory;

import cn.djlife.ai.AiCallGate;
import cn.djlife.analysis.AiFailure;
import cn.djlife.knowledge.answers.HistoryAnswerProvider;
import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.*;

@Service
public class MemoryProfileService {
    private final JdbcTemplate db;
    private final CommandBus commands;
    private final MemoryFacts facts;
    private final AiCallGate gate;
    private final HistoryAnswerProvider provider;
    private final TransactionTemplate tx;
    private final ProfileLifeEvidence lifeEvidence;

    public MemoryProfileService(JdbcTemplate db, CommandBus commands, MemoryFacts facts, AiCallGate gate,
                                HistoryAnswerProvider provider, TransactionTemplate tx, ProfileLifeEvidence lifeEvidence) {
        this.db=db;
        this.commands=commands;
        this.facts=facts;
        this.gate=gate;
        this.provider=provider;
        this.tx=tx;
        this.lifeEvidence=lifeEvidence;
    }

    @org.springframework.web.bind.annotation.RestController
    @org.springframework.web.bind.annotation.RequestMapping("/api/v1/memories/profile")
    static class Reading {
        private final MemoryProfileService profiles;
        Reading(MemoryProfileService profiles){this.profiles=profiles;}
        @org.springframework.web.bind.annotation.GetMapping
        Map<String,Object> read(){return Collections.singletonMap("item",profiles.current());}
    }

    public Map<String,Object> current() {
        var stored=db.queryForList("""
            SELECT revision,as_of,profile,input_references,generated_at FROM memory_profile_runs
            WHERE status='succeeded' ORDER BY revision DESC LIMIT 1
            """);
        if(stored.isEmpty())return null;
        var row=CommandBus.normalize(stored.get(0));
        var profile=commands.decode(row.get("profile").toString());
        var references=(JsonNode)row.get("input_references");
        boolean outdated=false;
        for (JsonNode ref:references) {
            try {
                var live=facts.item(UUID.fromString(ref.path("id").asText()));
                if(!currentEvidence(live) || !live.get("revision").toString().equals(ref.path("revision").asText())) {
                    outdated=true;
                    break;
                }
            } catch(ApiException unavailable) {
                outdated=true;
                break;
            }
        }
        profile.put("revision",row.get("revision"));
        profile.put("as_of",row.get("as_of"));
        profile.put("generated_at",row.get("generated_at"));
        profile.put("needs_review",outdated);
        return profile;
    }

    public boolean runOnce() {
        LocalDate today=MemoryChronology.today();
        Long scope=availableScope(today);
        if(scope==null)return false;
        var packet=select();
        LocalDate lastCompleteDay=today.minusDays(1);
        var observations=new ArrayList<>(lifeEvidence.collect(lastCompleteDay.minusDays(41),lastCompleteDay.minusDays(21)));
        observations.addAll(lifeEvidence.collect(lastCompleteDay.minusDays(20),lastCompleteDay));
        if(packet.stream().map(m->m.get("source")).distinct().count()+observations.size()<2)return false;
        var input=Map.of("memories",packet,"life_evidence",observations);
        var observedChanges=observations.stream().map(item->List.of(item.get("domain"),
            Objects.toString(item.get("observed_to"),""),item.get("summary"))).toList();
        String fingerprint=scope+":narrative:"+fingerprint(Map.of("memories",packet,"observations",observedChanges));
        var latest=db.queryForList("SELECT fingerprint FROM memory_profile_runs WHERE status='succeeded' ORDER BY revision DESC LIMIT 1");
        if(!latest.isEmpty()&&fingerprint.equals(latest.get(0).get("fingerprint")))return false;
        try(var permit=gate.worker(true)){
            if(permit==null)return false;
            Long revision=tx.execute(status->reserve(today,scope,fingerprint,packet));
            if(revision==null)return false;
            try{
                var modelPacket=new LinkedHashMap<String,Object>(input);
                modelPacket.put("today",today.toString());
                JsonNode output=provider.invoke("profile",commands.encode(modelPacket));
                var available=byId(packet);
                var life=byId(observations);
                var result=validate(output,available,life);
                var refs=result.references().stream().map(available::get).map(MemoryProfileService::reference).toList();
                var dated=new ArrayList<LocalDate>();
                for(String id:result.references())dated.add(LocalDate.parse(available.get(id).get("date").toString()));
                for(String id:result.lifeReferences()){
                    Object last=life.get(id).get("observed_to");
                    if(last!=null)dated.add(LocalDate.parse(last.toString()));
                }
                LocalDate asOf=dated.stream().max(Comparator.naturalOrder()).orElse(today);
                db.update("""
                    UPDATE memory_profile_runs SET status='succeeded',error_code=NULL,profile=?::jsonb,input_references=?::jsonb,
                        as_of=?,generated_at=now()
                    WHERE revision=? AND (SELECT auto_memory_enabled AND history_memory->>'enabled'='true'
                                          AND history_scope_revision=? FROM understanding_settings)
                    """,commands.encode(result.profile()),commands.encode(refs),asOf,revision,scope);
            }catch(Exception failure){
                String code=AiFailure.code(failure);
                db.update("UPDATE memory_profile_runs SET status='failed',error_code=? WHERE revision=?",code,revision);
                LoggerFactory.getLogger(getClass()).warn("Memory profile generation failed, revision {}: {}",revision,code);
                if(failure instanceof InterruptedException)Thread.currentThread().interrupt();
            }
            return true;
        }
    }

    private Long availableScope(LocalDate today) {
        return db.queryForObject("""
            SELECT max(history_scope_revision) FROM understanding_settings
                WHERE auto_memory_enabled AND history_memory->>'enabled'='true'
                    AND (memory_usage_day IS DISTINCT FROM ? OR memory_attempts_today<memory_daily_attempt_limit)
                AND NOT EXISTS(SELECT 1 FROM memory_profile_runs WHERE attempt_day=?
                  AND NOT (status='failed' AND coalesce(error_code,'')='CODEX_TIMEOUT' AND attempt_count=1))
            """,Long.class,today,today);
    }

    private List<Map<String,Object>> select() {
        var rows=db.queryForList("SELECT "+MemoryContextService.FIELDS+MemoryContextService.FROM+
            " WHERE m.status='active' AND "+MemoryChronology.DATE+"<="+MemoryChronology.TODAY+
            " AND "+HistoryMemory.inScopeSql("m")+MemoryChronology.ORDER+" LIMIT 100");
        var groups=new LinkedHashMap<String,List<Map<String,Object>>>();
        for(String group:List.of("fact","experience","preference","topic"))groups.put(group,new ArrayList<>());
        for(var raw:rows){
            var item=facts.evidence().decorate(CommandBus.normalize(raw));
            if(!currentEvidence(item))continue;
            var automation=item.get("automation") instanceof JsonNode metadata?metadata:com.fasterxml.jackson.databind.node.NullNode.getInstance();
            String scope=automation.path("temporal_scope").asText("");
            String group=scope.equals("historical_topic")?"topic":item.get("kind").toString();
            var context=(Map<?,?>)item.get("context_source_reference");
            if(context==null)continue;
            String date=MemoryChronology.date(item);
            String claim=MemoryChronology.readingClaim(item);
            var entry=new LinkedHashMap<String,Object>();
            entry.put("id",item.get("id"));entry.put("revision",item.get("revision"));entry.put("kind",item.get("kind"));
            entry.put("date",date);entry.put("basis",item.get("basis"));entry.put("scope",scope);
            entry.put("source",context.get("type")+":"+context.get("id"));
            entry.put("claim",claim.length()<=600?claim:claim.substring(0,claim.offsetByCodePoints(0,Math.min(550,claim.codePointCount(0,claim.length())))));
            if(item.get("observation_range")!=null)entry.put("observation_range",item.get("observation_range"));
            var values=groups.get(group);
            if(values.size()<8)values.add(entry);
        }
        return groups.values().stream().flatMap(Collection::stream).toList();
    }

    private static boolean currentEvidence(Map<String,Object> memory){
        return "active".equals(memory.get("status"))&&"current".equals(memory.get("source_review_state"));
    }

    private String fingerprint(Object packet){
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(commands.encode(packet).getBytes(StandardCharsets.UTF_8)));
        } catch(java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Map<String,Object> reference(Map<String,Object> row){
        return Map.of("id",row.get("id"),"revision",row.get("revision"));
    }

    private Long reserve(LocalDate today,long scope,String fingerprint,List<Map<String,Object>> packet) {
        db.queryForList("SELECT id FROM understanding_settings FOR UPDATE");
        if(!Objects.equals(availableScope(today),scope))return null;
        long revision=db.queryForObject("""
            INSERT INTO memory_profile_runs(attempt_day,fingerprint,as_of,status,input_references)
            VALUES(?,?,?,'running',?::jsonb)
            ON CONFLICT (attempt_day) DO UPDATE SET status='running',attempt_count=2,error_code=NULL,
                fingerprint=excluded.fingerprint,input_references=excluded.input_references
            WHERE memory_profile_runs.status='failed' AND memory_profile_runs.error_code='CODEX_TIMEOUT'
                AND memory_profile_runs.attempt_count=1
            RETURNING revision
            """,Long.class,today,fingerprint,today,commands.encode(packet.stream().map(MemoryProfileService::reference).toList()));
        db.update("""
            UPDATE understanding_settings SET memory_usage_day=?,
              memory_attempts_today=CASE WHEN memory_usage_day=? THEN memory_attempts_today+1 ELSE 1 END
            """,today,today);
        return revision;
    }

    private static Map<String,Map<String,Object>> byId(List<Map<String,Object>> rows){
        var indexed=new LinkedHashMap<String,Map<String,Object>>();
        for(var row:rows)indexed.put(row.get("id").toString(),row);
        return indexed;
    }

    record Result(Map<String,Object> profile, Set<String> references, Set<String> lifeReferences) {}

    static Result validate(JsonNode output,Map<String,Map<String,Object>> available,
                           Map<String,Map<String,Object>> life) {
        if(output==null||!output.isObject()||output.size()!=4||!output.path("domains").isArray()
            ||output.path("domains").size()>6)throw AiFailure.exception("CODEX_SCHEMA_INVALID");
        String overview=prose(output.path("overview"),1800);
        var ids=ids(output.path("memory_ids"),available);
        var lifeIds=ids(output.path("life_evidence_ids"),life);
        if(ids.isEmpty()&&lifeIds.isEmpty())throw AiFailure.exception("CODEX_SCHEMA_INVALID");
        var domains=new ArrayList<Map<String,Object>>();
        var referenced=new LinkedHashSet<>(ids);
        var relatedLife=new LinkedHashSet<>(lifeIds);
        var titles=new HashSet<String>();
        for(JsonNode domain:output.path("domains")){
            if(!domain.isObject()||domain.size()!=4)throw AiFailure.exception("CODEX_SCHEMA_INVALID");
            String title=prose(domain.path("title"),40);
            if(!titles.add(title))throw AiFailure.exception("CODEX_SCHEMA_INVALID");
            var linked=ids(domain.path("memory_ids"),available);
            var observed=ids(domain.path("life_evidence_ids"),life);
            if(linked.isEmpty()&&observed.isEmpty())throw AiFailure.exception("CODEX_SCHEMA_INVALID");
            referenced.addAll(linked);
            relatedLife.addAll(observed);
            domains.add(Map.of("title",title,"body",prose(domain.path("body"),900),"memory_ids",linked,
                "life_evidence_ids",observed));
        }
        if(referenced.stream().map(available::get).map(item->item.get("source")).distinct().count()+relatedLife.size()<2)
            throw AiFailure.exception("CODEX_SCHEMA_INVALID");
        var snapshots=relatedLife.stream().map(life::get).toList();
        return new Result(Map.of("overview",overview,"memory_ids",ids,"life_evidence_ids",lifeIds,
            "domains",domains,"life_evidence",snapshots,"composition","narrative"),referenced,relatedLife);
    }

    private static String prose(JsonNode node,int max){
        String value=node.asText("").strip();
        if(!node.isTextual()||value.isEmpty()||value.length()>max||
            value.codePoints().anyMatch(c->Character.isISOControl(c)&&c!='\n'&&c!='\r'))
            throw AiFailure.exception("CODEX_SCHEMA_INVALID");
        return value;
    }

    private static List<String> ids(JsonNode node, Map<String,Map<String,Object>> available){
        if(!node.isArray()||node.size()>12)throw AiFailure.exception("CODEX_SCHEMA_INVALID");
        var ids=new LinkedHashSet<String>();
        for(JsonNode id:node){
            if(!id.isTextual()||!available.containsKey(id.asText()))throw AiFailure.exception("CODEX_SCHEMA_INVALID");
            ids.add(id.asText());
        }
        return List.copyOf(ids);
    }
}
