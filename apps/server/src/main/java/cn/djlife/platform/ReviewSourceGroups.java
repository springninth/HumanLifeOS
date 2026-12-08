package cn.djlife.platform;

import cn.djlife.knowledge.HumanRecordText;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;

/** Summary-only projection after the shared candidate eligibility and attention rules. */
final class ReviewSourceGroups {
    private static final List<String> STATES=List.of("open","snoozed","dismissed");
    private ReviewSourceGroups() {}
    static Map<String,Object> page(List<Map<String,Object>> items,String state,int offset,int limit,String expected,
                                  BiFunction<String,String,Map<String,Object>> sources,Function<Object,String> digest){
        var summaries=new TreeMap<String,Map<String,Object>>();
        var groups=new LinkedHashMap<String,LinkedHashMap<String,List<Map<String,Object>>>>();
        for(String st:STATES)groups.put(st,new LinkedHashMap<>());
        items.sort(Comparator.comparing(i->i.get("id").toString()));
        var fingerprints=new ArrayList<Object>();
        for(var item:items){
            String type=item.get("source_type").toString(),id=item.get("source_id").toString();
            String key=type+":"+id+":"+item.get("source_revision");
            summaries.computeIfAbsent(key,k->sources.apply(type,id));
            groups.get(item.get("attention_state").toString()).computeIfAbsent(key,k->new ArrayList<>()).add(item);
            fingerprints.add(Arrays.asList(key,item.get("id"),item.get("_evidence"),item.get("review_token"),item.get("attention_state"),item.get("quote_start"),item.get("quote_end"),item.get("chunk_id")));
        }
        String snapshot=digest.apply(List.of(fingerprints,summaries));
        if(expected!=null&&!expected.equals(snapshot))throw new ApiException(409,"REVIEW_INBOX_CHANGED","待核对记录已变化，已停止拼接旧分页，请刷新首屏。");
        var stateCounts=new LinkedHashMap<String,Object>();
        for(String st:STATES){var selected=groups.get(st);int n=selected.values().stream().mapToInt(List::size).sum();stateCounts.put(st,Map.of("sources",selected.size(),"candidates",n));}
        var rows=new ArrayList<Map<String,Object>>();var totals=counts();
        for(var entry:groups.get(state).entrySet()){
            var candidates=entry.getValue();var source=new LinkedHashMap<>(summaries.get(entry.getKey()));
            candidates.sort(Comparator.<Map<String,Object>,Integer>comparing(i->i.get("quote_start") instanceof Number n?n.intValue():Integer.MAX_VALUE)
                .thenComparing(i->Objects.toString(i.get("candidate_kind"),"record")).thenComparing(i->i.get("id").toString()));
            var first=candidates.stream().filter(c->"memory_history".equals(c.get("purpose"))).findFirst().orElse(candidates.get(0));var counts=counts();var chunks=new HashSet<String>();
            for(var item:candidates){String kind=Objects.toString(item.get("candidate_kind"),"record");counts.compute(kind,(k,v)->v+1);counts.compute("total",(k,v)->v+1);if(item.get("chunk_id")!=null)chunks.add(item.get("chunk_id").toString());}
            for(String k:counts.keySet())totals.put(k,totals.get(k)+counts.get(k));
            String title=Objects.toString(source.get("title"),"");String excerpt=Objects.toString(source.remove("excerpt"),"");
            // Imported provenance is retained in the source, but should not monopolize its review summary.
            if(technical(title))title=HumanRecordText.display(Objects.toString(first.get("detail"),""),null,"").title();
            if(excerpt.isBlank()||technical(excerpt))excerpt=HumanRecordText.display(Objects.toString(first.get("detail"),""),null,"").body();
            if(excerpt.isBlank())excerpt=Objects.toString(first.get("detail"),"");
            source.put("title",prefix(title,120));var row=new LinkedHashMap<String,Object>();row.put("source",source);
            row.put("source_title",source.get("title"));row.put("source_excerpt",prefix(excerpt,240));row.put("source_date",source.get("date"));
            row.put("counts",counts);row.put("optional_task_count",candidates.stream().filter(item->Boolean.TRUE.equals(item.get("optional_task"))).count());row.put("pending_chunk_count",chunks.size());var candidate=new LinkedHashMap<String,Object>();
            for(String k:List.of("id","candidate_kind","quote_start","quote_end","chunk_id","chunk_index"))candidate.put(k,first.get(k));
            candidate.put("revision",first.get("candidate_revision"));candidate.put("optional_task",Boolean.TRUE.equals(first.get("optional_task")));row.put("first_candidate",candidate);var locator=new LinkedHashMap<String,Object>();for(String field:List.of("source_type","source_id","purpose","job_id"))locator.put(field,first.get(field));locator.put("source_date",source.get("date"));row.put("locator",locator);rows.add(row);
        }
        rows.sort(Comparator.<Map<String,Object>,String>comparing(r->Objects.toString(r.get("source_date"),""),Comparator.reverseOrder())
            .thenComparing(r->source(r).get("type").toString()).thenComparing(r->source(r).get("id").toString())
            .thenComparingLong(r->((Number)source(r).get("revision")).longValue()));
        int total=rows.size(),end=(int)Math.min((long)offset+limit,total);var result=new LinkedHashMap<String,Object>();
        result.put("items",rows.subList(Math.min(offset,total),end));result.put("total_sources",total);result.put("total_candidates",totals.get("total"));
        result.put("counts",totals);result.put("state_counts",stateCounts);result.put("state",state);result.put("offset",offset);result.put("limit",limit);
        result.put("has_more",end<total);result.put("next_offset",end<total?end:null);result.put("as_of",snapshot);
        result.put("coverage",Map.of("complete",true,"scope","current_pending_understanding_candidates_in_attention_state","strategy","full_pending_batched","batch_size",100));return result;
    }
    @SuppressWarnings("unchecked") private static Map<String,Object> source(Map<String,Object> row){return (Map<String,Object>)row.get("source");}
    private static LinkedHashMap<String,Integer> counts(){var result=new LinkedHashMap<String,Integer>();for(String k:List.of("record","memory","association","total"))result.put(k,0);return result;}
    private static boolean technical(String text){String value=text.stripLeading();return cn.djlife.understanding.ReviewSourceText.technical(value);}
    static String prefix(String text,int max){int end=Math.min(text.length(),max);if(end>0&&end<text.length()&&Character.isHighSurrogate(text.charAt(end-1))&&Character.isLowSurrogate(text.charAt(end)))end--;return text.substring(0,end);}
}
