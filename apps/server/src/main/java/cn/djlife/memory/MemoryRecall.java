package cn.djlife.memory;

import cn.djlife.knowledge.KnowledgeAccess;
import cn.djlife.platform.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

/** Local retrieval strategy; a failed semantic channel never expands permission or blocks understanding. */
@Service
public class MemoryRecall {
    private final JdbcTemplate db; private final KnowledgeAccess knowledge; private final MemoryFacts facts;
    public MemoryRecall(JdbcTemplate db,KnowledgeAccess knowledge,MemoryFacts facts){this.db=db;this.knowledge=knowledge;this.facts=facts;}
    public record Result(List<Map<String,Object>> items,Map<String,Object> retrieval,String query) {}
    private record Seed(String text,Map<String,Object> sampling) {}
    private static final class Hit {final String id,version; double score; Hit(String id,String version){this.id=id;this.version=version;}}
    private Seed seed(String text,int offset){
        var spans=new ArrayList<Map<String,Object>>();var parts=new ArrayList<String>();
        int[] starts=text.length()<=200?new int[]{0}:new int[]{0,(text.length()-64)/2,Math.max(0,text.length()-64)};
        for(int start:starts){int end=text.length()<=200?text.length():Math.min(text.length(),start+64);if(start>0&&Character.isLowSurrogate(text.charAt(start)))start++;if(end<text.length()&&end>start&&Character.isHighSurrogate(text.charAt(end-1)))end--;parts.add(text.substring(start,end));spans.add(Map.of("start",offset+start,"end",offset+end));}
        String query=String.join(" … ",parts);return new Seed(query,Map.of("method","head_middle_tail_utf16_v1","partial",text.length()>200,"source_chars",text.length(),"query_chars",query.length(),"segments",spans));
    }
    private Map<String,Object> current(String id,String version,boolean includeExperience){
        try{var item=facts.item(UUID.fromString(id));return "active".equals(item.get("status"))&&"current".equals(item.get("source_review_state"))&&(includeExperience?Set.of("fact","preference","experience"):Set.of("fact","preference")).contains(item.get("kind"))&&item.get("revision").toString().equals(version)?item:null;}catch(ApiException|IllegalArgumentException ex){return null;}
    }
    public Map<String,Object> revalidate(Map<String,Object> pinned){return revalidate(pinned,false);}
    public Map<String,Object> revalidate(Map<String,Object> pinned,boolean includeExperience){var live=current(pinned.get("id").toString(),pinned.get("version").toString(),includeExperience);if(live==null||!Objects.equals(live.get("kind"),pinned.get("kind"))||!MemoryFacts.normalizedClaim(live.get("claim").toString()).equals(MemoryFacts.normalizedClaim(pinned.get("claim").toString())))return null;return option(live);}
    private Map<String,Object> option(Map<String,Object> memory){var out=new LinkedHashMap<String,Object>();out.put("type","memory");out.put("id",memory.get("id"));out.put("version",memory.get("revision").toString());for(String key:List.of("claim","kind","observed_on","observed_basis","observation_range","evidence_summary","context_source_reference"))out.put(key,memory.get(key));return out;}
    @SuppressWarnings("unchecked")
    public Result retrieve(String text,int offset){return retrieve(text,offset,false);}
    @SuppressWarnings("unchecked") public Result retrieve(String text,int offset,boolean includeExperience){
        var seed=seed(text,offset);var retrieval=new LinkedHashMap<String,Object>();retrieval.put("requested_match","hybrid");retrieval.put("effective_match","bounded_lexical");retrieval.put("state","partial");retrieval.put("error_code",null);retrieval.put("reason",null);retrieval.put("lexical_supplement",true);retrieval.put("sampling",seed.sampling());var coverage=new LinkedHashMap<String,Object>();retrieval.put("coverage",coverage);
        var hits=new LinkedHashMap<String,Hit>();int fetched=0,excluded=0,lexical=0;
        try{
            var result=knowledge.query(new KnowledgeAccess.Query(seed.text(),List.of("memory"),null,null,true,false,null,40,20000,"hybrid"));
            var rows=(List<Map<String,Object>>)result.getOrDefault("items",List.of());fetched=rows.size();coverage.put("omitted_hybrid_page",Math.max(0,((Number)result.getOrDefault("total",rows.size())).intValue()-rows.size()));int rank=0;
            for(var row:rows){rank++;var ref=(Map<String,Object>)row.getOrDefault("reference",row);String id=String.valueOf(ref.get("id")),version=String.valueOf(ref.get("version"));if(current(id,version,includeExperience)==null){excluded++;continue;}var hit=hits.computeIfAbsent(id+"@"+version,k->new Hit(id,version));hit.score+=1.0/(60+rank);}
            retrieval.put("effective_match","hybrid");var raw=result.get("coverage");if(raw instanceof Map<?,?> stats)for(String key:List.of("index_generation","eligible_records","indexed_records","stale_records","failed_records","rank_window","omitted_rank_window")){Object value=stats.get(key);if(value instanceof Number||value instanceof String||value instanceof Boolean)coverage.put(key,value);}
        }catch(RuntimeException ex){String code=ex instanceof ApiException api?api.code:"MEMORY_RECALL_FAILED";retrieval.put("error_code",code);boolean disabled=code.equals("KNOWLEDGE_SEMANTIC_DISABLED"),unavailable=code.contains("UNAVAILABLE")||code.contains("BUSY");retrieval.put("state",disabled?"disabled":unavailable?"unavailable":"failed");retrieval.put("reason",disabled?"index_disabled":code.equals("KNOWLEDGE_SEMANTIC_UNAVAILABLE")&&ex instanceof ApiException api&&api.status==409?"index_not_ready":"semantic_channel_unavailable");}
        String score="(SELECT count(*) FROM generate_series(1,greatest(length(claim)-1,0)) n WHERE position(lower(substr(claim,n,2)) in lower(?))>0)";
        var matches=db.queryForList("SELECT * FROM (SELECT id,revision,"+score+" AS score FROM memory_items WHERE status='active' AND kind IN ("+(includeExperience?"'fact','preference','experience'":"'fact','preference'")+")) scored WHERE score>0 ORDER BY score DESC,id LIMIT 41",text);int rank=0;
        for(var row:matches.subList(0,Math.min(40,matches.size()))){if(((Number)row.get("score")).intValue()==0)continue;rank++;lexical++;String id=row.get("id").toString(),version=row.get("revision").toString();if(current(id,version,includeExperience)==null){excluded++;continue;}var hit=hits.computeIfAbsent(id+"@"+version,k->new Hit(id,version));hit.score+=1.0/(60+rank);}
        var ordered=new ArrayList<>(hits.values());ordered.sort(Comparator.comparingDouble((Hit h)->h.score).reversed().thenComparing(h->h.id).thenComparing(h->h.version));var items=new ArrayList<Map<String,Object>>();
        for(var hit:ordered){var live=current(hit.id,hit.version,includeExperience);if(live==null){excluded++;continue;}items.add(option(live));}
        coverage.put("fetched_hybrid",fetched);coverage.put("lexical_candidates",lexical);coverage.put("eligible_after_validation",items.size());coverage.put("excluded_validation",excluded);coverage.put("omitted_candidates",matches.size()>40?1:0);return new Result(items,retrieval,seed.text());
    }
}
