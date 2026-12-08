package cn.djlife.understanding;

import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/** Explicit, source-span-backed human project binding; it never creates an AI job. */
@RestController
@RequestMapping("/api/v1/record-understanding/{sourceType}/{id}/project-association")
public class ManualProjectAssociationController {
    record Input(long source_revision,UUID job_id,int quote_start,int quote_end,String quote,String title,String mode,UUID project_id,String project_version){}
    private final JdbcTemplate db;private final CommandBus commands;private final AssociationUnderstanding associations;
    public ManualProjectAssociationController(JdbcTemplate db,CommandBus commands,AssociationUnderstanding associations){this.db=db;this.commands=commands;this.associations=associations;}
    @PostMapping public Map<String,Object> create(@PathVariable String sourceType,@PathVariable UUID id,@RequestBody Input input,@RequestHeader(value="Idempotency-Key",required=false) String key){
        if(!Set.of("capture","journal").contains(sourceType)||input==null||input.source_revision()<1||input.job_id()==null||input.quote()==null||input.quote().isBlank()||input.quote().length()>4000||input.title()==null||input.title().strip().isBlank()||input.title().strip().length()>200)throw new ApiException(400,"INVALID_ASSOCIATION","请提供已保存来源、准确原文片段及项目名称。");
        return commands.execute(key,"association.manual-project/"+sourceType+"/"+id,input,null,()->{
            String sourceSql=sourceType.equals("capture")?"SELECT revision,content AS body,deleted_at,occurred_on AS source_date FROM captures WHERE id=? FOR UPDATE":"SELECT revision,body,deleted_at,journal_date AS source_date FROM journals WHERE id=? FOR UPDATE";
            var source=commands.one(sourceSql,id);String text=Objects.toString(source.get("body"),"");
            if(source.get("deleted_at")!=null||((Number)source.get("revision")).longValue()!=input.source_revision())throw new ApiException(412,"SOURCE_REVISION_MISMATCH","原记录已变化，请刷新。");
            if(input.quote_start()<0||input.quote_end()>text.length()||input.quote_end()<=input.quote_start()||!text.substring(input.quote_start(),input.quote_end()).equals(input.quote()))throw new ApiException(412,"SOURCE_REVISION_MISMATCH","原文片段已变化，请重新选择。");
            var job=commands.one("SELECT * FROM understanding_jobs WHERE id=? FOR SHARE",input.job_id());
            if(!Objects.equals(job.get("source_type"),sourceType)||!Objects.equals(job.get("source_id"),id.toString())||((Number)job.get("source_revision")).longValue()!=input.source_revision()||!Objects.equals(job.get("source_text"),text)||!Objects.equals(job.get("purpose"),"record")||!Objects.equals(job.get("status"),"succeeded"))throw new ApiException(409,"UNDERSTANDING_NOT_READY","请等待当前版本理解完成，再关联项目。");
            String title=input.title().strip();String mode=input.mode()==null?"auto":input.mode();
            if(!Set.of("auto","existing","new").contains(mode)
                    ||("existing".equals(mode)&&(input.project_id()==null||input.project_version()==null))
                    ||(!"existing".equals(mode)&&(input.project_id()!=null||input.project_version()!=null)))
                throw new ApiException(400,"INVALID_ASSOCIATION","请选择明确的项目关联方式。");
            db.queryForObject("SELECT pg_advisory_xact_lock(hashtext(?))",Object.class,"manual-project:"+title);
            final boolean created;final UUID project;
            if("existing".equals(mode)){
                var chosen=db.queryForList("SELECT * FROM projects WHERE id=? FOR UPDATE",input.project_id());
                if(chosen.isEmpty())throw new ApiException(409,"TARGET_UNAVAILABLE","选定项目已不存在，请重新搜索。");
                var item=chosen.get(0);
                if(!Objects.equals(item.get("title"),title)||"archived".equals(item.get("status")))
                    throw new ApiException(409,"TARGET_UNAVAILABLE","选定项目已改名或归档，请重新搜索。");
                if(!Objects.equals(item.get("revision").toString(),input.project_version()))
                    throw new ApiException(409,"TARGET_REVISION_MISMATCH","选定项目版本已变化，请重新搜索后选择。");
                created=false;project=input.project_id();
            }else{
                var matches=db.queryForList("SELECT * FROM projects WHERE title=? ORDER BY id FOR UPDATE",title);
                if(matches.size()>1||(!matches.isEmpty()&&"archived".equals(matches.get(0).get("status"))))
                    throw new ApiException(409,"PROJECT_TITLE_CONFLICT","同名项目有多个或已归档，请先到工作中核对。");
                if("new".equals(mode)&&!matches.isEmpty()){
                    var sameSpanExisting=db.queryForList("SELECT a.id,a.status FROM understanding_associations a JOIN understanding_jobs j ON j.id=a.job_id WHERE j.source_type=? AND j.source_id=? AND j.source_revision=? AND a.quote_start=? AND a.quote_end=? AND coalesce(a.bound_target_type,a.target_type)='project' AND coalesce(a.bound_target_id,a.target_id)=? ORDER BY a.created_at,a.id",sourceType,id,input.source_revision(),input.quote_start(),input.quote_end(),matches.get(0).get("id"));
                    if(!(sameSpanExisting.size()==1&&"accepted".equals(sameSpanExisting.get(0).get("status"))))
                        throw new ApiException(409,"PROJECT_TITLE_CONFLICT","同名项目已存在，请改为选择已有项目。");
                }
                created=matches.isEmpty();project=created?UUID.randomUUID():(UUID)matches.get(0).get("id");
            }
            if(created){
                LocalDate startDate=source.get("source_date")!=null?LocalDate.parse(source.get("source_date").toString()):LocalDate.now(ZoneId.of("Asia/Shanghai"));
                db.update("INSERT INTO projects(id,title,description,status,start_date) VALUES(?,?,'','active',?)",project,title,startDate);
                commands.record("project",commands.one("SELECT * FROM projects WHERE id=?",project),"created",key);
            }
            var existing=db.queryForList("SELECT a.id,a.status FROM understanding_associations a JOIN understanding_jobs j ON j.id=a.job_id WHERE j.source_type=? AND j.source_id=? AND j.source_revision=? AND a.quote_start=? AND a.quote_end=? AND coalesce(a.bound_target_type,a.target_type)='project' AND coalesce(a.bound_target_id,a.target_id)=? ORDER BY a.created_at,a.id",sourceType,id,input.source_revision(),input.quote_start(),input.quote_end(),project);
            if(!existing.isEmpty()){
                if(existing.stream().anyMatch(row->Set.of("revoked","rejected").contains(row.get("status"))))throw new ApiException(409,"ASSOCIATION_PREVIOUSLY_REVOKED","此关联曾被撤销或拒绝，请先核对已有决定。");
                if(existing.size()!=1||!"accepted".equals(existing.get(0).get("status")))throw new ApiException(409,"ASSOCIATION_ALREADY_PENDING","此关联已有待处理建议，请使用已有建议。");
                var row=commands.one(AssociationUnderstanding.SELECT+"WHERE a.id=?",existing.get(0).get("id"));var response=new LinkedHashMap<String,Object>();response.put("item",associations.render(row));response.put("project",associations.target("project",project));response.put("created",created);return response;
            }
            var target=associations.target("project",project);UUID association=UUID.randomUUID();
            db.update("INSERT INTO understanding_associations(id,job_id,quote_start,quote_end,quote,reason,target_type,target_id,target_version,target_snapshot,status,binding_origin,acceptance_origin,manual_reason) VALUES(?,?,?,?,?,?,'project',?,?,?::jsonb,'accepted','manual','human',?)",association,input.job_id(),input.quote_start(),input.quote_end(),input.quote(),"本人明确关联项目",project,Long.parseLong(target.get("version").toString()),commands.encode(target),"本人明确关联项目");
            commands.record("association_candidate",commands.one("SELECT * FROM understanding_associations WHERE id=?",association),"accepted",key);
            var row=commands.one(AssociationUnderstanding.SELECT+"WHERE a.id=?",association);var response=new LinkedHashMap<String,Object>();response.put("item",associations.render(row));response.put("project",target);response.put("created",created);return response;
        });
    }
}
