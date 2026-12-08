package cn.djlife.platform;

import java.util.*;
import java.util.function.Function;

/** A live summary of started current-source jobs; candidate attention remains a separate axis. */
final class ReviewProgress {
    private ReviewProgress() {}
    @SuppressWarnings("unchecked") private static Map<String,Object> map(Object value){return (Map<String,Object>)value;}
    private static String sourceKey(Map<String,Object> source){return source.get("type")+":"+source.get("id")+":"+source.get("revision");}
    private static String candidateKey(Map<String,Object> item){return item.get("source_type")+":"+item.get("source_id")+":"+item.get("source_revision");}
    static Map<String,Object> page(List<Map<String,Object>> jobs,List<Map<String,Object>> candidates,String filter,int offset,int limit,String expected,Function<Object,String> digest){
        var bySource=new HashMap<String,List<Map<String,Object>>>();for(var item:candidates)bySource.computeIfAbsent(candidateKey(item),key->new ArrayList<>()).add(item);
        var counts=new LinkedHashMap<String,Integer>();for(String group:List.of("needs_action","active","completed","all"))counts.put(group,0);
        var all=new ArrayList<Map<String,Object>>();var tokens=new ArrayList<Object>();
        for(var entry:jobs){var source=new LinkedHashMap<>(map(entry.get("source")));var job=map(entry.get("job"));String group=job.get("task_group").toString();counts.compute(group,(k,v)->v+1);counts.compute("all",(k,v)->v+1);
            var pending=new LinkedHashMap<String,Integer>();for(String kind:List.of("record","memory","association","total"))pending.put(kind,0);
            var attention=new LinkedHashMap<String,Integer>();for(String state:List.of("open","snoozed","dismissed"))attention.put(state,0);
            var matching=new ArrayList<>(bySource.getOrDefault(sourceKey(source),List.of()));matching.removeIf(item->item.get("job_id")!=null&&!item.get("job_id").toString().equals(job.get("id").toString()));matching.sort(Comparator.comparing(i->i.get("id").toString()));
            for(var item:matching){pending.compute(item.get("candidate_kind").toString(),(k,v)->v+1);pending.compute("total",(k,v)->v+1);attention.compute(item.get("attention_state").toString(),(k,v)->v+1);tokens.add(Arrays.asList(item.get("id"),item.get("review_token"),item.get("attention_state")));}
            var row=new LinkedHashMap<String,Object>();String excerpt=Objects.toString(source.remove("excerpt"),"");row.put("source",source);row.put("source_title",source.get("title"));row.put("source_date",source.get("date"));row.put("source_excerpt",excerpt);row.put("job",job);row.put("locator",entry.get("locator"));row.put("pending_counts",pending);row.put("attention_counts",attention);row.put("optional_task_count",matching.stream().filter(item->Boolean.TRUE.equals(item.get("optional_task"))).count());all.add(row);
        }
        all.sort(Comparator.<Map<String,Object>,String>comparing(row->Objects.toString(row.get("source_date"),""),Comparator.reverseOrder()).thenComparing(row->map(row.get("source")).get("type").toString()).thenComparing(row->map(row.get("source")).get("id").toString()));
        String snapshot=digest.apply(List.of(all,tokens));if(expected!=null&&!expected.equals(snapshot))throw new ApiException(409,"REVIEW_INBOX_CHANGED","整理进度已变化，请刷新首屏后继续查看。");
        var selected=all.stream().filter(row->filter.equals("all")||filter.equals(map(row.get("job")).get("task_group"))).toList();int total=selected.size(),end=(int)Math.min((long)offset+limit,total);
        var result=new LinkedHashMap<String,Object>();result.put("items",selected.subList(Math.min(offset,total),end));result.put("total",total);result.put("counts",counts);result.put("filter",filter);result.put("offset",offset);result.put("limit",limit);result.put("has_more",end<total);result.put("next_offset",end<total?end:null);result.put("as_of",snapshot);
        result.put("coverage",Map.of("complete",true,"scope","started_jobs_for_available_current_source_revision_and_hash","candidate_scope","current_pending_understanding_candidates_all_attention_states","strategy","full_started_jobs_batched","batch_size",100));return result;
    }
}
