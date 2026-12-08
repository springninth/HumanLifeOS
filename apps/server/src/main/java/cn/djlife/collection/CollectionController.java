package cn.djlife.collection;

import cn.djlife.platform.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

@RestController @RequestMapping("/api/v1/collections")
public class CollectionController {
    record Input(@NotBlank @Size(max=200) String title,@NotBlank @Size(max=64) String kind,
                 @NotNull @Size(max=10000) String notes,LocalDate occurred_on,@DecimalMin("0") @Digits(integer=12,fraction=2) BigDecimal amount,
                 UUID project_id,UUID source_document_id,UUID parent_id){}
    private final JdbcTemplate db;private final CommandBus commands;
    public CollectionController(JdbcTemplate db,CommandBus commands){this.db=db;this.commands=commands;}
    private Map<String,Object> item(UUID id){return commands.one("SELECT * FROM collections WHERE id=?",id);}
    private void validateKind(String kind,String previous) {
        var rows=db.queryForList("SELECT archived_at FROM collection_categories WHERE code=?",kind);
        if(rows.isEmpty()) throw new ApiException(400,"UNKNOWN_CATEGORY","分类不存在。");
        if(rows.get(0).get("archived_at")!=null && !kind.equals(previous))
            throw new ApiException(409,"CATEGORY_ARCHIVED","分类已归档，请选择其他分类。");
    }
    private void validateLinks(Input i,UUID id){
        if(i.project_id()!=null)commands.one("SELECT id FROM projects WHERE id=?",i.project_id());
        if(i.source_document_id()!=null)commands.one("SELECT id FROM source_documents WHERE id=?",i.source_document_id());
        if(i.parent_id()!=null){
            commands.one("SELECT id FROM collections WHERE id=? AND deleted_at IS NULL",i.parent_id());
            if(id!=null) {
                Boolean cycle=db.queryForObject("WITH RECURSIVE ancestors AS (SELECT id,parent_id FROM collections WHERE id=? UNION SELECT c.id,c.parent_id FROM collections c JOIN ancestors a ON c.id=a.parent_id) SELECT EXISTS(SELECT 1 FROM ancestors WHERE id=?)",Boolean.class,i.parent_id(),id);
                if(Boolean.TRUE.equals(cycle))throw new ApiException(409,"CYCLIC_RELATION","关联不能形成循环。");
            }
        }
    }
    @GetMapping Map<String,Object> list(@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="false") boolean trash){
        if(q.length()>200)throw new ApiException(400,"INVALID_REQUEST","搜索内容过长。");
        var rows=db.queryForList("SELECT a.*,k.label AS kind_label,k.archived_at AS kind_archived_at,c.id AS source_candidate_id,c.quote AS evidence_quote,c.source_type AS evidence_type,c.source_id AS evidence_id,c.source_revision AS evidence_revision,CASE WHEN c.id IS NULL THEN false WHEN c.source_type='source' THEN s.id IS NULL OR NOT s.present OR s.revision<>c.source_revision ELSE p.id IS NULL OR p.deleted_at IS NOT NULL OR p.revision<>c.source_revision END AS evidence_stale FROM collections a JOIN collection_categories k ON k.code=a.kind LEFT JOIN record_candidates c ON c.accepted_collection_id=a.id LEFT JOIN source_documents s ON c.source_type='source' AND s.id=c.source_id LEFT JOIN captures p ON c.source_type='capture' AND p.id=c.source_id WHERE a.deleted_at IS "+(trash?"NOT ":"")+"NULL AND position(lower(?) in lower(a.title||' '||a.notes))>0 ORDER BY a.created_at DESC,a.id",q);
        return Map.of("items",rows.stream().map(CommandBus::normalize).toList());
    }
    @PostMapping @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    Map<String,Object> create(@RequestHeader(value="Idempotency-Key",required=false) String key,@Valid @RequestBody Input input){
        return commands.execute(key,"collection.create",input,null,()->{
            validateKind(input.kind(),null);validateLinks(input,null);UUID id=UUID.randomUUID();
            db.update("INSERT INTO collections(id,title,kind,notes,occurred_on,amount,project_id,source_document_id,parent_id) VALUES(?,?,?,?,?,?,?,?,?)",id,input.title(),input.kind(),input.notes(),input.occurred_on(),input.amount(),input.project_id(),input.source_document_id(),input.parent_id());
            return commands.record("collection",item(id),"created",key);
        });
    }
    @PatchMapping("/{id}") Map<String,Object> update(@PathVariable UUID id,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestHeader(value="If-Match",required=false) String revision,@Valid @RequestBody Input input){
        return commands.execute(key,"collection.update/"+id,input,revision,()->{
            var current=item(id);commands.expect(revision,current);if(current.get("deleted_at")!=null)throw new ApiException(409,"IN_TRASH","请先恢复条目。");validateKind(input.kind(),current.get("kind").toString());validateLinks(input,id);
            db.update("UPDATE collections SET title=?,kind=?,notes=?,occurred_on=?,amount=?,project_id=?,source_document_id=?,parent_id=?,revision=revision+1,updated_at=now() WHERE id=?",input.title(),input.kind(),input.notes(),input.occurred_on(),input.amount(),input.project_id(),input.source_document_id(),input.parent_id(),id);
            return commands.record("collection",item(id),"updated",key);
        });
    }
    @PostMapping("/{id}/{action}") Map<String,Object> trash(@PathVariable UUID id,@PathVariable String action,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestHeader(value="If-Match",required=false) String revision){
        if(!Set.of("delete","restore").contains(action))throw new ApiException(404,"NOT_FOUND","操作不存在。");
        return commands.execute(key,"collection."+action+"/"+id,Map.of(),revision,()->{
            commands.expect(revision,item(id));
            db.update("UPDATE collections SET deleted_at="+(action.equals("delete")?"now()":"NULL")+",revision=revision+1,updated_at=now() WHERE id=?",id);
            return commands.record("collection",item(id),action,key);
        });
    }
}
