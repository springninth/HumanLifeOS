package cn.djlife.memory;

import cn.djlife.knowledge.KnowledgeAccess;
import cn.djlife.platform.*;
import com.fasterxml.jackson.databind.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Pattern;

/** The actual bounded memory whitelist and original-history passages sent in the existing model call. */
@Service
public class AutomaticMemoryContext {
    static final List<String> TYPES=List.of("capture","journal","source","daily_event","collection","finance_manual_record","finance_ledger_event","project","task","manual_activity","manictime","steam");
    private static final Set<String> TEXT_HASH_TYPES=Set.of("capture","journal","source","daily_event");
    private final JdbcTemplate db;private final CommandBus commands;private final ObjectMapper json;private final KnowledgeAccess knowledge;private final MemoryRecall recall;private final MemoryFacts facts;
    public AutomaticMemoryContext(JdbcTemplate db,CommandBus commands,ObjectMapper json,KnowledgeAccess knowledge,MemoryRecall recall,MemoryFacts facts){this.db=db;this.commands=commands;this.json=json;this.knowledge=knowledge;this.recall=recall;this.facts=facts;}
    static String hash(String text){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
    static String prefix(String text,int max){int end=Math.min(text.length(),Math.max(0,max));if(end>0&&end<text.length()&&Character.isHighSurrogate(text.charAt(end-1))&&Character.isLowSurrogate(text.charAt(end)))end--;return text.substring(0,end);}
    @SuppressWarnings("unchecked") static Map<String,Object> map(Object value){return (Map<String,Object>)value;}
    private JsonNode tree(Object value){if(value==null)return json.nullNode();if(value instanceof JsonNode node)return node;return json.valueToTree(value);}
    static List<String> keywords(String text){
        var windows=new ArrayList<String>();if(text.length()<=1200)windows.add(text);else{windows.add(prefix(text,400));int middle=text.length()/2;if(middle>0&&Character.isLowSurrogate(text.charAt(middle)))middle--;windows.add(prefix(text.substring(middle),400));int tail=Math.max(0,text.length()-400);if(tail>0&&Character.isLowSurrogate(text.charAt(tail)))tail--;windows.add(text.substring(tail));}
        var lists=new ArrayList<List<String>>();String stop="今天明天昨天最近继续自己这个那个我们他们然后因为所以一个已经觉得希望准备可能一直时候";String common="我你他她它的了在和就还也都很会要想做今天明昨";
        for(String window:windows){var words=new LinkedHashSet<String>();var english=Pattern.compile("[A-Za-z]{3,24}").matcher(window);while(english.find())if(!Set.of("the","and","with","from","that","this","about","have").contains(english.group().toLowerCase(Locale.ROOT)))words.add(english.group());var chinese=Pattern.compile("[\\p{IsHan}]{2,}").matcher(window);while(chinese.find()){String phrase=chinese.group();for(int at=0;at+2<=phrase.length();at++){String word=phrase.substring(at,at+2);if(!stop.contains(word)&&common.indexOf(word.charAt(0))<0&&common.indexOf(word.charAt(1))<0)words.add(word);}}lists.add(new ArrayList<>(words));}
        var result=new LinkedHashSet<String>();for(int index=0;index<12&&result.size()<6;index++)for(var words:lists)if(index<words.size()&&result.size()<6)result.add(words.get(index));return new ArrayList<>(result);
    }
    static int historyStart(Map<String,Object> hit){if(hit.get("match") instanceof Map<?,?> match&&"text_span".equals(match.get("scope"))&&match.get("start") instanceof Number start)return start.intValue();if(hit.get("reference") instanceof Map<?,?> ref&&ref.get("start") instanceof Number start)return start.intValue();return 0;}
    static List<String> topicQueries(String text){
        var windows=new ArrayList<String>();if(text.length()<=1200)windows.add(text);else{windows.add(prefix(text,400));windows.add(text.substring(Math.max(0,text.length()/2-200),Math.min(text.length(),text.length()/2+200)));windows.add(text.substring(Math.max(0,text.length()-400)));}
        var picked=new LinkedHashSet<String>();for(String window:windows){var words=keywords(window);for(String word:words)if(picked.stream().noneMatch(prior->prior.equals(word)||prior.length()==2&&word.length()==2&&(prior.charAt(1)==word.charAt(0)||word.charAt(1)==prior.charAt(0)))){picked.add(word);break;}}
        if(picked.size()<3)for(String word:keywords(text))if(picked.size()<3&&picked.stream().noneMatch(prior->prior.equals(word)||prior.length()==2&&word.length()==2&&(prior.charAt(1)==word.charAt(0)||word.charAt(1)==prior.charAt(0))))picked.add(word);
        return new ArrayList<>(picked).subList(0,Math.min(3,picked.size()));
    }
    private static List<String> topicQueries(String text,List<Map<String,Object>> memories){
        var sourceTerms=new LinkedHashSet<>(keywords(text));var selected=new LinkedHashSet<String>();
        for(var memory:memories)for(String term:keywords(Objects.toString(memory.get("claim"),"")))if(sourceTerms.contains(term)&&selected.size()<2)selected.add(term);
        for(String term:topicQueries(text))if(selected.size()<3)selected.add(term);
        return new ArrayList<>(selected);
    }
    private static String lineage(Map<String,Object> ref,Map<String,Object> item){
        var fields=map(item.get("fields"));for(String type:List.of("capture","journal")){Object id=fields.get("source_"+type+"_id");if(id!=null)return type+":"+id;}
        return ref.get("type")+":"+ref.get("id");
    }
    private String independentKey(Map<String,Object> ref,Map<String,Object> item,String sourceLineage){
        var fields=map(item.get("fields"));for(String type:List.of("capture","journal")){
            Object id=fields.get("source_"+type+"_id"),revision=fields.get("source_"+type+"_revision");
            if(id!=null&&revision!=null)try{var upstream=map(knowledge.read(new KnowledgeAccess.Read(type,id.toString(),revision.toString(),0,1)).get("item"));if(upstream.get("content_hash")!=null)return upstream.get("content_hash").toString();}catch(RuntimeException ignored){return sourceLineage;}
        }
        return TEXT_HASH_TYPES.contains(ref.get("type"))?Objects.toString(item.get("content_hash"),sourceLineage):sourceLineage;
    }
    private static List<Map<String,Object>> varied(Collection<Map<String,Object>> hits){
        var selected=new ArrayList<Map<String,Object>>();var dates=new HashSet<String>();
        for(var hit:hits){String date=Objects.toString(hit.get("date"),"");if(!date.isBlank()&&dates.add(date))selected.add(hit);}
        for(var hit:hits)if(!selected.contains(hit))selected.add(hit);
        return selected;
    }
    public static Map<String,Object> historyView(JsonNode frozen,boolean outputPersisted){
        if(frozen==null||!frozen.isObject())return null;
        var items=new ArrayList<Map<String,Object>>();var dates=new HashSet<String>();
        for(JsonNode packet:frozen.path("evidence")){
            if(!packet.path("evidence_id").asText().startsWith("history:"))continue;JsonNode ref=packet.path("reference");if(!ref.isObject()||ref.path("type").asText().equals("memory"))continue;
            var identity=Map.of("type",ref.path("type").asText(),"id",ref.path("id").asText(),"version",ref.path("version").asText());var item=new LinkedHashMap<String,Object>();item.put("reference",identity);
            String date=packet.path("date").isTextual()?packet.path("date").asText():null;if(date!=null)dates.add(date);item.put("date",date);item.put("date_basis",packet.path("date_basis").isTextual()?packet.path("date_basis").asText():null);item.put("title",packet.path("title").asText(""));item.put("excerpt",packet.path("text").asText(""));items.add(item);
        }
        JsonNode source=frozen.path("coverage");var coverage=new LinkedHashMap<String,Object>();coverage.put("partial",source.path("partial").asBoolean(true));coverage.put("included_sources",items.size());coverage.put("dated_days",dates.size());coverage.put("candidate_sources",source.path("candidate_sources").asInt(items.size()));coverage.put("omitted_budget",source.path("omitted_budget").asInt());return Map.of("state",outputPersisted?"used":"prepared","items",items,"coverage",coverage);
    }
    public Map<String,Object> freeze(Map<String,Object> job,int budget){
        String sourceText=job.get(job.get("chunk_id")==null?"source_text":"chunk_text").toString();var snapshot=new LinkedHashMap<String,Object>();snapshot.put("enabled",true);snapshot.put("policy_revision",job.get("memory_policy_revision"));snapshot.put("partial",true);
        var memories=new ArrayList<Map<String,Object>>();var evidence=new ArrayList<Map<String,Object>>();snapshot.put("memories",memories);snapshot.put("evidence",evidence);var coverage=new LinkedHashMap<String,Object>();coverage.put("supported_types",TYPES);coverage.put("unsupported_evidence_types",List.of("memory","source_file"));coverage.put("partial",true);coverage.put("omitted_budget",0);snapshot.put("coverage",coverage);
        var current=new LinkedHashMap<String,Object>();current.put("evidence_id","current");current.put("reference",Map.of("type",job.get("source_type"),"id",job.get("source_id"),"version",job.get("source_revision").toString()));current.put("scope","current_source");current.put("source_hash",hash(job.get("source_text").toString()));current.put("independent_key",current.get("source_hash"));evidence.add(current);
        MemoryRecall.Result recalled=recall.retrieve(sourceText,job.get("input_start") instanceof Number n?n.intValue():0,true);var compactRecall=new LinkedHashMap<String,Object>();for(String key:List.of("effective_match","state","error_code"))compactRecall.put(key,recalled.retrieval().get(key));coverage.put("memory_retrieval",compactRecall);
        var memoryOptions=new ArrayList<Map<String,Object>>();for(var option:recalled.items()){var checked=recall.revalidate(option,true);if(checked==null)continue;var memory=facts.item(UUID.fromString(checked.get("id").toString()));var item=new LinkedHashMap<>(checked);item.put("origin",memory.get("origin"));item.put("basis",memory.get("basis"));memoryOptions.add(item);if(memoryOptions.size()==8)break;}
        var hits=new LinkedHashMap<String,Map<String,Object>>();String method="hybrid_plus_literal";int readOmissions=0;
        try{collect(hits,knowledge.query(new KnowledgeAccess.Query(prefix(recalled.query(),200),TYPES,null,null,true,false,null,6,12000,"hybrid")));}catch(RuntimeException e){method="bounded_lexical";coverage.put("semantic_error",e instanceof ApiException api?api.code:"HISTORY_RECALL_FAILED");}
        var literalSources=new HashSet<String>();var queries=topicQueries(sourceText,memoryOptions);for(String word:queries)try{collectLiteral(hits,literalSources,knowledge.query(new KnowledgeAccess.Query(word,TYPES,null,null,true,false,null,6,10000,"literal")));}catch(RuntimeException e){readOmissions++;}
        coverage.put("history_method",method);coverage.put("queries",queries);coverage.put("candidate_sources",hits.size());coverage.put("history_query_count",1+queries.size());
        var seenHashes=new HashSet<String>();seenHashes.add(hash(job.get("source_text").toString()));var seenLineages=new HashSet<String>();seenLineages.add(job.get("source_type")+":"+job.get("source_id"));var excerptSources=new HashMap<String,String>();
        for(var hit:varied(hits.values())){if(evidence.size()>=3&&!memoryOptions.isEmpty()&&memories.isEmpty())break;var ref=map(hit.get("reference"));if(ref.get("type").equals(job.get("source_type"))&&ref.get("id").equals(job.get("source_id")))continue;
            try{int start=historyStart(hit);var read=knowledge.read(new KnowledgeAccess.Read(ref.get("type").toString(),ref.get("id").toString(),ref.get("version").toString(),start,700));var item=map(read.get("item"));String text=Objects.toString(item.get("text"),"");String scope="text_span";
                if(text.isBlank()||ref.get("type").equals("manictime")){scope="structured_fields";text=fields(item);start=0;}if(text.isBlank())continue;
                var guard=knowledge.read(new KnowledgeAccess.Read(ref.get("type").toString(),ref.get("id").toString(),null,0,2));var live=map(guard.get("item"));if(!Objects.equals(live.get("version"),ref.get("version")))continue;
                String contentHash=TEXT_HASH_TYPES.contains(ref.get("type"))?Objects.toString(item.get("content_hash"),""):"";String sourceLineage=lineage(ref,item);String independent=independentKey(ref,item,sourceLineage);if(!contentHash.isBlank()&&seenHashes.contains(contentHash)||seenHashes.contains(independent)||seenLineages.contains(sourceLineage))continue;
                var packet=new LinkedHashMap<String,Object>();packet.put("evidence_id","history:"+evidence.size());packet.put("reference",ref);packet.put("scope",scope);packet.put("start",start);packet.put("source_hash",item.get("content_hash"));packet.put("source_guard",guard.get("as_of"));packet.put("independent_key",independent);for(String key:List.of("title","date","date_basis","evidence_class"))packet.put(key,item.get(key));
                boolean fits=false;for(int chars:evidence.size()<3?new int[]{140}:new int[]{220,140}){packet.put("text",prefix(text,chars));evidence.add(packet);int reserve=evidence.size()<=3?0:Math.min(700,budget/4);fits=commands.encode(snapshot).length()<=budget-reserve;if(fits)break;evidence.remove(evidence.size()-1);}
                if(!fits){coverage.put("omitted_budget",((Number)coverage.get("omitted_budget")).intValue()+1);continue;}
                if(!contentHash.isBlank())seenHashes.add(contentHash);seenHashes.add(independent);seenLineages.add(sourceLineage);excerptSources.put(packet.get("evidence_id").toString(),text);
                if(evidence.size()==3){
                    if(!memoryOptions.isEmpty()){memories.add(memoryOptions.get(0));if(commands.encode(snapshot).length()>budget){coverage.remove("memory_retrieval");coverage.remove("queries");}if(commands.encode(snapshot).length()>budget)memories.clear();}
                    for(int n=1;n<evidence.size();n++){var prior=evidence.get(n);String full=excerptSources.get(prior.get("evidence_id").toString()),shortText=prior.get("text").toString();for(int chars:new int[]{320,220}){prior.put("text",prefix(full,chars));if(commands.encode(snapshot).length()<=budget)break;prior.put("text",shortText);}}
                }
                if(evidence.size()>4)break;
            }catch(RuntimeException e){readOmissions++;}
        }
        for(var item:memoryOptions){if(memories.contains(item))continue;memories.add(item);if(commands.encode(snapshot).length()>budget){memories.remove(memories.size()-1);break;}}
        // Persist the same target set in the comparison seam so existing manual conflict confirmation can use it.
        var comparison=Map.of("requested",true,"performed",false,"items",memories,"partial",true,"global_policy",true);
        coverage.put("read_omissions",readOmissions);coverage.put("history_sources",evidence.size()-1);
        // The full retrieval audit may be larger than the model packet; remove optional statistics first.
        if(commands.encode(snapshot).length()>budget)coverage.remove("memory_retrieval");if(commands.encode(snapshot).length()>budget)coverage.remove("queries");
        while(commands.encode(snapshot).length()>budget&&evidence.size()>1)evidence.remove(evidence.size()-1);while(commands.encode(snapshot).length()>budget&&!memories.isEmpty())memories.remove(memories.size()-1);
        coverage.put("history_sources",evidence.size()-1);snapshot.put("coverage",coverage);persist(job,"automatic_memory_context",snapshot);persist(job,"memory_comparison_context",comparison);return snapshot;
    }
    static void collect(Map<String,Map<String,Object>> target,Map<String,Object> result){for(Object raw:(List<?>)result.getOrDefault("items",List.of())){var item=map(raw);var ref=map(item.get("reference"));String key=ref.get("type")+":"+ref.get("id");if(target.size()<24)target.putIfAbsent(key,item);}}
    static void collectLiteral(Map<String,Map<String,Object>> target,Set<String> literalSources,Map<String,Object> result){for(Object raw:(List<?>)result.getOrDefault("items",List.of())){var item=map(raw);var ref=map(item.get("reference"));String key=ref.get("type")+":"+ref.get("id");if(literalSources.contains(key)||(!target.containsKey(key)&&target.size()>=24))continue;if(!(item.get("match") instanceof Map<?,?> match)||!"text_span".equals(match.get("scope"))||!(match.get("start") instanceof Number start)||start.longValue()<0){target.putIfAbsent(key,item);continue;}target.put(key,item);literalSources.add(key);}}
    public String fields(Map<String,Object> item){var fields=map(item.get("fields"));var selected=new LinkedHashMap<String,Object>();for(String key:List.of("title","name","status","kind","category","amount","event_date","occurred_on","planned_date","activity_date"))if(fields.get(key)!=null)selected.put(key,fields.get(key));if(item.get("observations") instanceof List<?> observations)selected.put("observations",observations.subList(0,Math.min(6,observations.size())));for(String key:List.of("account_name","playtime_forever_minutes","last_played_at","observed_at","total_seconds"))if(fields.get(key)!=null)selected.put(key,fields.get(key));return selected.isEmpty()?"":commands.encode(selected);}
    private void persist(Map<String,Object> job,String column,Object value){boolean chunk=job.get("chunk_id")!=null;db.update("UPDATE "+(chunk?"understanding_chunks":"understanding_jobs")+" SET "+column+"=?::jsonb WHERE id=? AND status='running' AND lease_token=?",commands.encode(value),UUID.fromString(job.get(chunk?"chunk_id":"id").toString()),UUID.fromString(job.get("lease_token").toString()));}
    public JsonNode snapshot(Map<String,Object> row){boolean chunk=row.get("chunk_id")!=null;var values=db.queryForList("SELECT automatic_memory_context FROM "+(chunk?"understanding_chunks":"understanding_jobs")+" WHERE id=?",UUID.fromString(row.get(chunk?"chunk_id":"job_id").toString()));return values.isEmpty()?json.nullNode():tree(CommandBus.normalize(values.get(0)).get("automatic_memory_context"));}
    public boolean current(Map<String,Object> evidence){try{var ref=map(evidence.get("source_reference"));var current=knowledge.read(new KnowledgeAccess.Read(ref.get("type").toString(),ref.get("id").toString(),null,0,2));var item=map(current.get("item"));if(!Boolean.TRUE.equals(item.get("available"))||!ref.get("version").equals(item.get("version")))return false;if(evidence.get("source_hash")!=null&&!Objects.equals(evidence.get("source_hash"),item.get("content_hash")))return false;String quote=Objects.toString(evidence.get("quote"),"");if("structured_fields".equals(evidence.get("scope")))return fields(item).contains(quote);int start=((Number)evidence.get("quote_start")).intValue();var read=map(knowledge.read(new KnowledgeAccess.Read(ref.get("type").toString(),ref.get("id").toString(),ref.get("version").toString(),start,Math.max(1,quote.length()))).get("item"));return quote.equals(read.get("text"));}catch(RuntimeException e){return false;}}
    public Map<String,Object> prepare(Map<String,Object> job,JsonNode candidate,String primaryQuote,int primaryStart){
        var row=new LinkedHashMap<String,Object>(job);row.put("job_id",job.get("id"));JsonNode frozen=snapshot(row),proposed=candidate.path("automation");var result=new LinkedHashMap<String,Object>();
        for(String key:List.of("action","reliability","significance","reason"))result.put(key,proposed.path(key).asText(""));result.put("temporal_scope",candidate.path("temporal_scope").isTextual()?candidate.path("temporal_scope").asText():null);result.put("proposed_claim",candidate.path("claim").asText());result.put("policy_revision",job.get("memory_policy_revision"));result.put("decision","pending");
        var supported=new ArrayList<Map<String,Object>>();result.put("evidence",supported);String exception=null;
        var primary=new LinkedHashMap<String,Object>();primary.put("source_reference",Map.of("type",job.get("source_type"),"id",job.get("source_id"),"version",job.get("source_revision").toString()));primary.put("quote",primaryQuote);primary.put("quote_start",primaryStart);primary.put("quote_end",primaryStart+primaryQuote.length());primary.put("source_hash",hash(job.get("source_text").toString()));primary.put("independent_key",primary.get("source_hash"));primary.put("scope","text_span");supported.add(primary);
        if(!proposed.isObject()||!Set.of("create","reinforce","refine","conflict","evolve").contains(proposed.path("action").asText()))exception="INVALID_AUTOMATION_ACTION";
        if("current_synthesis".equals(result.get("temporal_scope"))&&(!"inferred".equals(candidate.path("basis").asText())||!"fact".equals(candidate.path("kind").asText())))exception="SYNTHESIS_SCOPE_REQUIRES_REVIEW";
        if("evolve".equals(proposed.path("action").asText())&&!Set.of("current_self_report","current_synthesis").contains(Objects.toString(result.get("temporal_scope"),"")))exception="TEMPORAL_SCOPE_REQUIRES_REVIEW";
        if(proposed.hasNonNull("target")){JsonNode target=proposed.get("target"),allowed=null;for(var option:frozen.path("memories"))if(option.path("id").asText().equals(target.path("id").asText())&&option.path("version").asText().equals(target.path("version").asText()))allowed=option;if(allowed==null)exception="TARGET_NOT_IN_CONTEXT";else result.put("target",json.convertValue(allowed,new com.fasterxml.jackson.core.type.TypeReference<LinkedHashMap<String,Object>>(){}));}
        for(var requested:proposed.path("evidence")){String identity=requested.path("evidence_id").asText(),quote=requested.path("quote").asText();if(quote.isBlank()){exception="UNVERIFIED_EVIDENCE";continue;}if(identity.equals("current")){if(quote.equals(primaryQuote))continue;String window=job.get(job.get("chunk_id")==null?"source_text":"chunk_text").toString();int found=window.indexOf(quote);if(found<0||found!=window.lastIndexOf(quote)){exception="UNVERIFIED_EVIDENCE";continue;}var item=new LinkedHashMap<>(primary);int offset=job.get("input_start") instanceof Number n?n.intValue():0;item.put("quote",quote);item.put("quote_start",offset+found);item.put("quote_end",offset+found+quote.length());supported.add(item);continue;}
            JsonNode packet=null;for(var value:frozen.path("evidence"))if(identity.equals(value.path("evidence_id").asText()))packet=value;if(packet==null){exception="UNVERIFIED_EVIDENCE";continue;}String text=packet.path("text").asText();int start=text.indexOf(quote);if(start<0||start!=text.lastIndexOf(quote)){exception="UNVERIFIED_EVIDENCE";continue;}
            var item=new LinkedHashMap<String,Object>();item.put("source_reference",json.convertValue(packet.path("reference"),Map.class));for(String key:List.of("source_hash","source_guard","independent_key","scope"))item.put(key,json.convertValue(packet.path(key),Object.class));item.put("quote",quote);boolean span=packet.path("scope").asText().equals("text_span");item.put("quote_start",span?packet.path("start").asInt()+start:null);item.put("quote_end",span?packet.path("start").asInt()+start+quote.length():null);supported.add(item);
        }
        result.put("exception_reason",exception);return result;
    }
}
