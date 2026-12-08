package cn.djlife.understanding;

import cn.djlife.platform.CommandBus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

/** A single bounded read for source-side work links shown next to original Day records. */
@Service
public class WorkAssociationDay {
    private final JdbcTemplate db;
    public WorkAssociationDay(JdbcTemplate db){this.db=db;}
    public void enrich(List<Map<String,Object>> evidence){
        var sources=new LinkedHashMap<String,Map<String,Object>>();
        for(var item:evidence)if(Set.of("capture","journal").contains(item.get("source_type"))) {
            item.put("work_associations",new LinkedHashMap<>(Map.of("items",new ArrayList<Map<String,Object>>(),"total",0,"has_more",false)));
            sources.put(item.get("source_type")+":"+item.get("id"),item);
        }
        if(sources.isEmpty())return;
        String placeholders=String.join(",",Collections.nCopies(sources.size(),"?"));
        var ids=new ArrayList<Object>();for(var item:sources.values())ids.add(UUID.fromString(item.get("id").toString()));
        String sql="SELECT a.id AS candidate_id,a.quote,a.quote_start,a.quote_end,a.acceptance_origin,a.binding_origin,"
            +"j.source_type,j.source_id,j.source_revision,j.source_text,"
            +"coalesce(a.bound_target_type,a.target_type) AS target_type,coalesce(a.bound_target_id,a.target_id) AS target_id,"
            +"coalesce(a.bound_target_version,a.target_version) AS target_version,"
            +"coalesce(a.bound_target_snapshot,a.target_snapshot) AS target_snapshot,"
            +"coalesce(p.title,t.title) AS target_title,coalesce(p.status,t.status) AS target_status,"
            +"coalesce(p.revision,t.revision) AS current_target_version,t.project_id AS current_project_id,tp.revision AS current_project_version "
            +"FROM understanding_associations a JOIN understanding_jobs j ON j.id=a.job_id "
            +"LEFT JOIN projects p ON coalesce(a.bound_target_type,a.target_type)='project' AND p.id=coalesce(a.bound_target_id,a.target_id) "
            +"LEFT JOIN tasks t ON coalesce(a.bound_target_type,a.target_type)='task' AND t.id=coalesce(a.bound_target_id,a.target_id) "
            +"LEFT JOIN projects tp ON tp.id=t.project_id "
            +"WHERE a.status='accepted' AND j.source_type IN ('capture','journal') AND j.source_id IN ("+placeholders+") "
            +"AND coalesce(a.bound_target_type,a.target_type) IN ('project','task') "
            +"AND ((p.id IS NOT NULL AND p.status<>'archived') OR (t.id IS NOT NULL AND t.status<>'archived' AND (t.project_id IS NULL OR (tp.id IS NOT NULL AND tp.status<>'archived')))) "
            +"ORDER BY j.source_type,j.source_id,a.created_at DESC,a.id";
        for(var raw:db.queryForList(sql,ids.toArray())){
            var row=CommandBus.normalize(raw);var source=sources.get(row.get("source_type")+":"+row.get("source_id"));
            if(source==null||!Objects.equals(row.get("source_revision").toString(),source.get("revision").toString())||!Objects.equals(row.get("source_text"),source.get("text")))continue;
            @SuppressWarnings("unchecked") var summary=(Map<String,Object>)source.get("work_associations");
            int total=((Number)summary.get("total")).intValue()+1;summary.put("total",total);
            @SuppressWarnings("unchecked") var items=(List<Map<String,Object>>)summary.get("items");if(items.size()>=3){summary.put("has_more",true);continue;}
            com.fasterxml.jackson.databind.JsonNode snapshot=(com.fasterxml.jackson.databind.JsonNode)row.get("target_snapshot");Object projectVersion=snapshot==null||snapshot.path("project_revision").isNull()||snapshot.path("project_revision").isMissingNode()?null:snapshot.path("project_revision").asText();Object projectId=snapshot==null||snapshot.path("project_id").isNull()||snapshot.path("project_id").isMissingNode()?null:snapshot.path("project_id").asText();
            boolean current=row.get("current_target_version")!=null&&row.get("target_version").toString().equals(row.get("current_target_version").toString())
                &&Objects.equals(Objects.toString(projectVersion,null),Objects.toString(row.get("current_project_version"),null))
                &&Objects.equals(Objects.toString(projectId,null),Objects.toString(row.get("current_project_id"),null));
            var target=new LinkedHashMap<String,Object>();for(String field:List.of("type","id","version"))target.put(field,row.get("target_"+field));target.put("version",row.get("target_version").toString());target.put("title",row.get("target_title"));target.put("status",row.get("target_status"));target.put("version_current",current);
            var link=new LinkedHashMap<String,Object>();for(String field:List.of("candidate_id","quote","quote_start","quote_end","acceptance_origin","binding_origin"))link.put(field,row.get(field));link.put("target",target);items.add(link);
        }
    }
}
