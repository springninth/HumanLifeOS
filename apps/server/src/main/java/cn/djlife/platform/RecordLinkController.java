package cn.djlife.platform;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/v1/record-links")
public class RecordLinkController {
    private final JdbcTemplate db;private final CommandBus commands;private final RecordLinkService links;
    public RecordLinkController(JdbcTemplate db,CommandBus commands,RecordLinkService links) { this.db=db;this.commands=commands;this.links=links; }
    record Input(String left_type,UUID left_id,String right_type,UUID right_id) {}
    @GetMapping @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> list(@RequestParam String type,@RequestParam UUID id) { return Map.of("items",links.list(type,id),"scope","same_experience"); }
    @GetMapping("/options")
    Map<String,Object> options(@RequestParam String type,@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="20") int limit) { return Map.of("items",links.options(type,q,limit)); }
    @PostMapping
    Map<String,Object> create(@RequestBody Input input,@RequestHeader(value="Idempotency-Key",required=false) String key) {
        if(input==null)throw new ApiException(400,"INVALID_RECORD_LINK","请选择两条有效记录。");
        RecordLinkService.checkType(input.left_type());RecordLinkService.checkType(input.right_type());
        if(input.left_type().equals(input.right_type()) || input.left_id()==null || input.right_id()==null)
            throw new ApiException(400,"INVALID_RECORD_LINK","请选择一条每日事件和一条手工财务记录。");
        Input canonical=input.left_type().equals("event")?input:new Input(input.right_type(),input.right_id(),input.left_type(),input.left_id());
        return commands.execute(key,"record-link.create",canonical,null,()->{
            links.requireActive("event",canonical.left_id());links.requireActive("finance_manual_record",canonical.right_id());
            var existing=db.queryForList("SELECT id FROM record_links WHERE left_id=? AND right_id=? AND deleted_at IS NULL",canonical.left_id(),canonical.right_id());
            if(!existing.isEmpty())return new LinkedHashMap<>(Map.of("item",links.item((UUID)existing.get(0).get("id"))));
            UUID id=UUID.randomUUID();
            db.update("INSERT INTO record_links(id,left_type,left_id,right_type,right_id) VALUES(?,'event',?,'finance_manual_record',?)",id,canonical.left_id(),canonical.right_id());
            return commands.record("record_link",links.item(id),"created",key);
        });
    }
    @DeleteMapping("/{id}")
    Map<String,Object> delete(@PathVariable UUID id,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestHeader(value="If-Match",required=false) String revision) {
        return commands.execute(key,"record-link.delete/"+id,Map.of("id",id),revision,()->{
            var current=links.item(id);commands.expect(revision,current);
            if(current.get("deleted_at")!=null)throw new ApiException(409,"LINK_REMOVED","这条关联已解除。");
            db.update("UPDATE record_links SET deleted_at=now(),revision=revision+1,updated_at=now() WHERE id=?",id);
            return commands.record("record_link",links.item(id),"deleted",key);
        });
    }
}
