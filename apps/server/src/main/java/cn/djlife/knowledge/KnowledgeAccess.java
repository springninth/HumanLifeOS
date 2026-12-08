package cn.djlife.knowledge;

import java.time.LocalDate;
import java.util.*;

/** One read-only interface for internal consumers and HTTP/local-tool adapters. */
public interface KnowledgeAccess {
    record Reference(String type,String id,String version,Integer start,Integer end) {public Reference(String type,String id,String version){this(type,id,version,null,null);}}
    record Query(String q,List<String> types,LocalDate from,LocalDate to,Boolean include_undated,Boolean include_unavailable,String cursor,Integer limit,Integer budget_chars,String match) {public Query(String q,List<String> types,LocalDate from,LocalDate to,Boolean include_undated,Boolean include_unavailable,String cursor,Integer limit,Integer budget_chars){this(q,types,from,to,include_undated,include_unavailable,cursor,limit,budget_chars,null);}}
    record Relations(Reference anchor,String direction,List<String> types,Boolean include_unavailable,Integer limit,String cursor) {}
    record Read(String type,String id,String version,Integer start,Integer max_chars) {}
    record Context(List<Reference> references,Integer budget_chars) {}
    Map<String,Object> capabilities();
    Map<String,Object> query(Query query);
    default Map<String,Object> relations(Relations input){throw new cn.djlife.platform.ApiException(400,"KNOWLEDGE_RELATIONS_UNSUPPORTED","此适配暂不支持显式关系分页。");}
    default Map<String,Object> versions(Reference reference){throw new cn.djlife.platform.ApiException(400,"KNOWLEDGE_VERSION_UNAVAILABLE","此适配无法列出历史版本。");}
    Map<String,Object> read(Read read);
    Map<String,Object> context(Context context);
    /** Bounded title matching for record understanding; returns identities, never all project prose. */
    default Map<String,Object> relatedWork(String text) { return Map.of("items",List.of(),"partial",true,"reason","unsupported"); }
}
