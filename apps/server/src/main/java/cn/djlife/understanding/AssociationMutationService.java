package cn.djlife.understanding;

import cn.djlife.knowledge.KnowledgeAccess;
import cn.djlife.platform.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.util.*;

/** Explicit user corrections; original model columns and source evidence are immutable. */
@Service
public class AssociationMutationService {
    public record RevokeInput(String reason) {}
    public record TargetInput(String type,UUID id,String version,String project_version) {}
    public record RebindInput(long source_revision,TargetInput target,String reason) {}
    private final AssociationUnderstanding associations;private final JdbcTemplate db;private final CommandBus commands;private final KnowledgeAccess knowledge;
    public AssociationMutationService(AssociationUnderstanding associations,JdbcTemplate db,CommandBus commands,KnowledgeAccess knowledge){this.associations=associations;this.db=db;this.commands=commands;this.knowledge=knowledge;}
    private Map<String,Object> row(UUID id,boolean lock){return commands.one(AssociationUnderstanding.SELECT+"WHERE a.id=?"+(lock?" FOR UPDATE OF a":""),id);}
    private static String reason(String value){if(value!=null&&value.length()>800)throw new ApiException(400,"INVALID_ASSOCIATION","更正说明最多800字符。");return value==null?"":value;}
    private Map<String,Object> response(Map<String,Object> row){var result=new LinkedHashMap<String,Object>();result.put("item",associations.render(row));result.put("receipt",row.get("status").equals("pending")?null:associations.receipt(row));return result;}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> read(UUID id){return response(row(id,false));}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> options(String q,List<String> types,String cursor,int limit){
        if(types==null||types.isEmpty())types=List.of("project","task");if(!types.stream().allMatch(type->AssociationUnderstanding.TARGET_TYPES.contains(type))||limit<1||limit>25)throw new ApiException(400,"INVALID_ASSOCIATION","仅支持已登记目标，单页最多25条。");
        var query=knowledge.query(new KnowledgeAccess.Query(q,types,null,null,true,false,cursor,limit,2000));var result=new LinkedHashMap<String,Object>(query);var items=new ArrayList<Map<String,Object>>();int unavailable=0;
        if(query.get("items") instanceof List<?> values)for(Object value:values){if(!(value instanceof Map<?,?> item))continue;var target=associations.target(item.get("type").toString(),UUID.fromString(item.get("id").toString()));if(target==null||!Boolean.TRUE.equals(target.get("available"))){unavailable++;continue;}items.add(target);}
        result.put("items",items);result.put("unavailable_omitted",unavailable);result.put("limit",limit);result.put("budget_chars",2000);result.put("coverage",Map.of("scope","Knowledge query matching registered target identities","budget_scope","search excerpts; target summaries additionally bounded by page limit25","total_scope","matching query rows before unavailable target/parent filtering"));return result;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> sources(String type,UUID id){if(!AssociationUnderstanding.TARGET_TYPES.contains(type))throw new ApiException(400,"INVALID_ASSOCIATION","不支持的关联目标。");return associations.sourcePage(type,id);}
    public Map<String,Object> revoke(UUID id,RevokeInput input,String key,String version){
        RevokeInput payload=input==null?new RevokeInput(null):input;String explanation=reason(payload.reason());
        return commands.execute(key,"association.revoke/"+id,payload,version,()->{
            var row=row(id,true);commands.expect(version,row);if(!Set.of("accepted","revoked").contains(row.get("status")))throw new ApiException(409,"ASSOCIATION_NOT_ACCEPTED","仅已确认的关联可以取消。");
            if(row.get("status").equals("accepted")){db.update("UPDATE understanding_associations SET status='revoked',manual_reason=?,revision=revision+1,updated_at=now() WHERE id=?",explanation,id);commands.record("association_candidate",commands.one("SELECT * FROM understanding_associations WHERE id=?",id),"revoked",key);}return response(row(id,false));
        });
    }
    public Map<String,Object> rebind(UUID id,RebindInput input,String key,String version){
        if(input==null||input.source_revision()<1||input.target()==null||input.target().id()==null||input.target().type()==null||!AssociationUnderstanding.TARGET_TYPES.contains(input.target().type())||input.target().version()==null||!input.target().version().matches("[1-9][0-9]{0,18}")||input.target().project_version()!=null&&!input.target().project_version().matches("[1-9][0-9]{0,18}"))throw new ApiException(400,"INVALID_ASSOCIATION","请主动选择已有目标及当前版本。");String explanation=reason(input.reason());
        return commands.execute(key,"association.rebind/"+id,input,version,()->{
            var row=row(id,true);commands.expect(version,row);if(!Set.of("pending","accepted","revoked").contains(row.get("status")))throw new ApiException(409,"ALREADY_REVIEWED","已拒绝的建议不能改绑。");
            String sourceType=row.get("source_type").toString();db.queryForList("SELECT id FROM "+(sourceType.equals("capture")?"captures":"journals")+" WHERE id=? FOR UPDATE",UUID.fromString(row.get("source_id").toString()));
            if(!row.get("source_revision").toString().equals(Long.toString(input.source_revision()))||!associations.canRebind(row))throw new ApiException(412,"SOURCE_REVISION_MISMATCH","只有当前有效原文及成功片段才可改绑，请先核对来源。");
            var targetInput=input.target();if(!Objects.equals(row.get("fact_slot"),AssociationUnderstanding.factSlot(targetInput.type())))throw new ApiException(400,"INVALID_ASSOCIATION","只能改绑为同类引用目标。");associations.lockTarget(Map.of("target_type",targetInput.type(),"target_id",targetInput.id()));var target=associations.target(targetInput.type(),targetInput.id());
            if(target==null||!Boolean.TRUE.equals(target.get("available")))throw new ApiException(409,"TARGET_UNAVAILABLE","所选目标或所属项目已归档或不可用。");
            if(!targetInput.version().equals(target.get("version"))||!Objects.equals(targetInput.project_version(),target.get("project_version")))throw new ApiException(409,"TARGET_REVISION_MISMATCH","所选目标或所属项目已更新，请重新选择当前版本。");associations.ensureNoDuplicate(row,target);
            db.update("UPDATE understanding_associations SET bound_target_type=?,bound_target_id=?,bound_target_version=?,bound_target_snapshot=?::jsonb,binding_origin='manual',acceptance_origin='human',automation=CASE WHEN automation IS NULL THEN NULL ELSE jsonb_set(automation,'{decision}','\"human\"'::jsonb) END,manual_reason=?,status='accepted',revision=revision+1,updated_at=now() WHERE id=?",targetInput.type(),targetInput.id(),((Number)target.get("revision")).longValue(),commands.encode(target),explanation,id);
            commands.record("association_candidate",commands.one("SELECT * FROM understanding_associations WHERE id=?",id),"manually_rebound",key);return response(row(id,false));
        });
    }
}
