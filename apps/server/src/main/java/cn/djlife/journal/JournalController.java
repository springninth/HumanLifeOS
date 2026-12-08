package cn.djlife.journal;

import cn.djlife.platform.*;
import cn.djlife.understanding.RecordUnderstandingService;
import org.springframework.web.bind.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.LocalDate;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

@RestController @RequestMapping("/api/v1/journals")
public class JournalController {
    record Input(@NotNull @Size(max=200000) String body, JsonNode content_doc,JsonNode reference_operations) {}
    private final JdbcTemplate db; private final CommandBus commands; private final EditorDocuments editor;private final EditorReferences references;
    private final RecordUnderstandingService understanding;
    public JournalController(JdbcTemplate db,CommandBus commands,EditorDocuments editor,EditorReferences references,RecordUnderstandingService understanding) { this.db=db; this.commands=commands; this.editor=editor;this.references=references;this.understanding=understanding; }
    @GetMapping("/{date}") Map<String,Object> read(@PathVariable LocalDate date) {
        var rows=db.queryForList("SELECT * FROM journals WHERE journal_date=? AND deleted_at IS NULL",date);
        var result=new LinkedHashMap<String,Object>(); result.put("item",rows.isEmpty()?null:CommandBus.normalize(rows.get(0))); return result;
    }
    @PutMapping("/{date}") Map<String,Object> save(@PathVariable LocalDate date,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestHeader(value="If-Match",required=false) String rev,@Valid @RequestBody Input input) {
        var payload=new LinkedHashMap<String,Object>();payload.put("body",input.body());
        if(input.content_doc()!=null && !input.content_doc().isNull())payload.put("content_doc",input.content_doc());
        if(input.reference_operations()!=null && !input.reference_operations().isNull())payload.put("reference_operations",input.reference_operations());
        return commands.execute(key,"journal.save/"+date,payload,rev,()-> {
            var rows=db.queryForList("SELECT * FROM journals WHERE journal_date=? AND deleted_at IS NULL FOR UPDATE",date);
            UUID id;
            JsonNode previous=null;
            if(rows.isEmpty()) {
                if(!"\"0\"".equals(rev)) throw new ApiException(rev==null?428:412,rev==null?"PRECONDITION_REQUIRED":"REVISION_MISMATCH","新日记需要基线版本0。");
                id=UUID.randomUUID();
            } else {
                var current=CommandBus.normalize(rows.get(0));
                if("\"0\"".equals(rev)) throw new ApiException(412,"REVISION_MISMATCH","这一天的日记已在其他页面创建。",Map.of("current",current));
                commands.expect(rev,current); id=UUID.fromString(current.get("id").toString());
                previous=current.get("content_doc") instanceof JsonNode node?node:null;
            }
            var prepared=references.prepare(input.content_doc(),input.reference_operations(),previous,date,key);
            String doc=editor.validate(prepared.doc());
            if(rows.isEmpty())db.update("INSERT INTO journals(id,journal_date,body,content_doc) VALUES(?,?,?,?::jsonb)",id,date,input.body(),doc);
            else db.update("UPDATE journals SET body=?,content_doc=?::jsonb,revision=revision+1,updated_at=now() WHERE id=?",input.body(),doc,id);
            editor.links("journal",id,prepared.doc());
            var saved=commands.one("SELECT * FROM journals WHERE id=?",id);
            understanding.saved("journal",id,((Number)saved.get("revision")).longValue());
            var result=commands.record("journal",saved,"saved",key);
            if(!prepared.receipts().isEmpty())result.put("reference_receipts",prepared.receipts());
            return result;
        });
    }
    @GetMapping("/trash") Map<String,Object> trash(){return Map.of("items",db.queryForList("SELECT * FROM journals WHERE deleted_at IS NOT NULL ORDER BY deleted_at DESC,id").stream().map(CommandBus::normalize).toList());}
    @GetMapping("/by-id/{id}") Map<String,Object> byId(@PathVariable UUID id){return Map.of("item",commands.one("SELECT * FROM journals WHERE id=?",id));}
    record DateInput(@NotNull LocalDate journal_date,@Size(max=200000) String body,JsonNode content_doc,JsonNode reference_operations) {}
    @PatchMapping("/by-id/{id}") Map<String,Object> move(@PathVariable UUID id,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestHeader(value="If-Match",required=false) String rev,@Valid @RequestBody DateInput input) {
        return commands.execute(key,"journal.move/"+id,input,rev,()->{
            var current=commands.one("SELECT * FROM journals WHERE id=? FOR UPDATE",id);commands.expect(rev,current);
            if(current.get("deleted_at")!=null)throw new ApiException(409,"SOURCE_IN_TRASH","请先恢复日记再修改日期。");
            var conflicts=db.queryForList("SELECT id FROM journals WHERE journal_date=? AND id<>? AND deleted_at IS NULL",input.journal_date(),id);
            if(!conflicts.isEmpty())throw new ApiException(409,"JOURNAL_DATE_OCCUPIED","目标日期已有日记，未覆盖原记录。");
            if(input.body()==null && (input.content_doc()!=null&&!input.content_doc().isNull()||input.reference_operations()!=null&&!input.reference_operations().isNull()))throw new ApiException(400,"INVALID_REQUEST","修改正文引用时请同时提交正文。");
            EditorReferences.Prepared prepared=null;String doc=null;
            if(input.body()!=null){JsonNode previous=current.get("content_doc") instanceof JsonNode node?node:null;prepared=references.prepare(input.content_doc(),input.reference_operations(),previous,input.journal_date(),key);doc=editor.validate(prepared.doc());}
            try{
                if(input.body()==null)db.update("UPDATE journals SET journal_date=?,revision=revision+1,updated_at=now() WHERE id=?",input.journal_date(),id);
                else db.update("UPDATE journals SET journal_date=?,body=?,content_doc=?::jsonb,revision=revision+1,updated_at=now() WHERE id=?",input.journal_date(),input.body(),doc,id);
            }catch(org.springframework.dao.DuplicateKeyException e){throw new ApiException(409,"JOURNAL_DATE_OCCUPIED","目标日期已有日记，未覆盖原记录。");}
            if(prepared!=null)editor.links("journal",id,prepared.doc());
            var saved=commands.one("SELECT * FROM journals WHERE id=?",id);understanding.saved("journal",id,((Number)saved.get("revision")).longValue());var result=commands.record("journal",saved,"date_changed",key);
            if(prepared!=null&&!prepared.receipts().isEmpty())result.put("reference_receipts",prepared.receipts());return result;
        });
    }
    record RestoreInput(LocalDate journal_date) {}
    @PostMapping("/by-id/{id}/{action:delete|restore}") Map<String,Object> archive(@PathVariable UUID id,@PathVariable String action,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestHeader(value="If-Match",required=false) String rev,@RequestBody(required=false) RestoreInput input){
        if("delete".equals(action)&&input!=null&&input.journal_date()!=null)throw new ApiException(400,"INVALID_REQUEST","删除时不能指定恢复日期。");
        var payload=new LinkedHashMap<String,Object>();if(input!=null&&input.journal_date()!=null)payload.put("journal_date",input.journal_date());
        return commands.execute(key,"journal."+action+"/"+id,payload,rev,()->{
            var current=commands.one("SELECT * FROM journals WHERE id=? FOR UPDATE",id);commands.expect(rev,current);boolean deleting="delete".equals(action);
            if(deleting==(current.get("deleted_at")!=null))throw new ApiException(409,"BUSINESS_CONFLICT","日记状态已经改变，请刷新。");
            if(deleting)db.update("UPDATE journals SET deleted_at=now(),revision=revision+1,updated_at=now() WHERE id=?",id);
            else {
                LocalDate target=input!=null&&input.journal_date()!=null?input.journal_date():LocalDate.parse(current.get("journal_date").toString());
                if(!db.queryForList("SELECT id FROM journals WHERE journal_date=? AND deleted_at IS NULL AND id<>?",target,id).isEmpty())throw new ApiException(409,"JOURNAL_DATE_OCCUPIED","目标日期已有日记，请选择其他日期恢复。");
                try{db.update("UPDATE journals SET deleted_at=NULL,journal_date=?,revision=revision+1,updated_at=now() WHERE id=?",target,id);}
                catch(org.springframework.dao.DuplicateKeyException e){throw new ApiException(409,"JOURNAL_DATE_OCCUPIED","目标日期已有日记，请选择其他日期恢复。");}
            }
            var saved=commands.one("SELECT * FROM journals WHERE id=?",id);long revision=((Number)saved.get("revision")).longValue();
            if(deleting)understanding.invalidate("journal",id,revision,true);else understanding.saved("journal",id,revision);
            return commands.record("journal",saved,deleting?"deleted":"restored",key);
        });
    }
}
