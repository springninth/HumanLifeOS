package cn.djlife.collection;

import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/v1/collection-categories")
public class CollectionCategoryController {
    record Input(@NotBlank @Size(max=50) String label) {}

    private final JdbcTemplate db;
    private final CommandBus commands;

    public CollectionCategoryController(JdbcTemplate db, CommandBus commands) {
        this.db=db;
        this.commands=commands;
    }

    private String label(String raw) {
        String value=raw.strip().replaceAll("\\s+", " ");
        if(value.isEmpty() || value.length()>50 || value.codePoints().anyMatch(Character::isISOControl))
            throw new ApiException(400,"INVALID_CATEGORY_LABEL","分类名称应为 1 至 50 个可读字符。");
        return value;
    }

    private void available(String label,String exceptCode) {
        Integer count=db.queryForObject("SELECT count(*) FROM collection_categories WHERE archived_at IS NULL AND lower(label)=lower(?) AND code<>?",Integer.class,label,exceptCode);
        if(count!=null && count>0) throw new ApiException(409,"CATEGORY_LABEL_EXISTS","已有同名分类。");
    }

    private Map<String,Object> item(String code) {
        return commands.one("SELECT c.*, (SELECT count(*) FROM collections a WHERE a.kind=c.code AND a.deleted_at IS NULL) AS item_count FROM collection_categories c WHERE c.code=?",code);
    }

    @GetMapping
    Map<String,Object> list() {
        var rows=db.queryForList("SELECT c.*, (SELECT count(*) FROM collections a WHERE a.kind=c.code AND a.deleted_at IS NULL) AS item_count FROM collection_categories c ORDER BY c.sort_order,c.created_at,c.code");
        return Map.of("items",rows.stream().map(CommandBus::normalize).toList());
    }

    @PostMapping @ResponseStatus(HttpStatus.CREATED)
    Map<String,Object> create(@RequestHeader(value="Idempotency-Key",required=false) String key,@Valid @RequestBody Input input) {
        return commands.execute(key,"collection-category.create",input,null,()->{
            String name=label(input.label());
            available(name,"");
            String code="user:"+UUID.randomUUID();
            Integer order=db.queryForObject("SELECT coalesce(max(sort_order),0)+10 FROM collection_categories",Integer.class);
            db.update("INSERT INTO collection_categories(code,id,label,sort_order) VALUES(?,?,?,?)",code,UUID.randomUUID(),name,order);
            return commands.record("collection-category",item(code),"created",key);
        });
    }

    @PatchMapping("/{code}")
    Map<String,Object> update(@PathVariable String code,@RequestHeader(value="Idempotency-Key",required=false) String key,
                              @RequestHeader(value="If-Match",required=false) String revision,@Valid @RequestBody Input input) {
        return commands.execute(key,"collection-category.update/"+code,input,revision,()->{
            var current=item(code);
            commands.expect(revision,current);
            String name=label(input.label());
            available(name,code);
            db.update("UPDATE collection_categories SET label=?,revision=revision+1,updated_at=now() WHERE code=?",name,code);
            return commands.record("collection-category",item(code),"updated",key);
        });
    }

    @PostMapping("/{code}/archive")
    Map<String,Object> archive(@PathVariable String code,@RequestHeader(value="Idempotency-Key",required=false) String key,
                               @RequestHeader(value="If-Match",required=false) String revision) {
        return transition(code,key,revision,true);
    }

    @PostMapping("/{code}/restore")
    Map<String,Object> restore(@PathVariable String code,@RequestHeader(value="Idempotency-Key",required=false) String key,
                               @RequestHeader(value="If-Match",required=false) String revision) {
        return transition(code,key,revision,false);
    }

    private Map<String,Object> transition(String code,String key,String revision,boolean archive) {
        String action=archive?"archive":"restore";
        return commands.execute(key,"collection-category."+action+"/"+code,Map.of(),revision,()->{
            var current=item(code);
            commands.expect(revision,current);
            if(archive && current.get("archived_at")!=null) throw new ApiException(409,"ALREADY_ARCHIVED","分类已归档。");
            if(!archive && current.get("archived_at")==null) throw new ApiException(409,"NOT_ARCHIVED","分类未归档。");
            if(!archive) available(current.get("label").toString(),code);
            db.update("UPDATE collection_categories SET archived_at="+(archive?"now()":"NULL")+",revision=revision+1,updated_at=now() WHERE code=?",code);
            return commands.record("collection-category",item(code),archive?"archived":"restored",key);
        });
    }
}
