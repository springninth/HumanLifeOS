package cn.djlife.capture;

import cn.djlife.platform.*;
import cn.djlife.understanding.RecordUnderstandingService;
import org.springframework.web.bind.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.*;

@RestController @RequestMapping("/api/v1/captures")
public class CaptureController {
    record Input(@NotBlank @Size(max=200000) String content, LocalDate occurred_on,
                 @Pattern(regexp="user_supplied|source_date") String date_basis,
                 @Size(max=255) String source_label, List<LocalDate> phase_dates,
                 JsonNode content_doc,JsonNode reference_operations) {}
    private final JdbcTemplate db; private final CommandBus commands; private final EditorDocuments editor; private final EditorReferences references;
    private final RecordUnderstandingService understanding;
    private final ObjectMapper json;
    public CaptureController(JdbcTemplate db,CommandBus commands,EditorDocuments editor,EditorReferences references,RecordUnderstandingService understanding,ObjectMapper json) { this.db=db; this.commands=commands; this.editor=editor;this.references=references;this.understanding=understanding;this.json=json; }
    private Map<String,Object> get(UUID id) { return commands.one("SELECT * FROM captures WHERE id=?",id); }
    @GetMapping("/{id}") Map<String,Object> read(@PathVariable UUID id) { return Map.of("item",get(id)); }
    @PostMapping @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    Map<String,Object> create(@RequestHeader(value="Idempotency-Key",required=false) String key,@Valid @RequestBody Input input) {
        var payload=new LinkedHashMap<String,Object>();
        payload.put("content",input.content()); payload.put("occurred_on",input.occurred_on());
        payload.put("date_basis",input.date_basis()); payload.put("source_label",input.source_label());
        if(input.phase_dates()!=null) payload.put("phase_dates",input.phase_dates());
        if(input.content_doc()!=null && !input.content_doc().isNull()) payload.put("content_doc",input.content_doc());
        if(input.reference_operations()!=null && !input.reference_operations().isNull()) payload.put("reference_operations",input.reference_operations());
        return commands.execute(key,"capture.create",payload,null,()-> {
            validateDate(input.occurred_on(),input.date_basis());
            var prepared=references.prepare(input.content_doc(),input.reference_operations(),null,input.occurred_on(),key);
            String doc=editor.validate(prepared.doc());
            var phaseDates=phaseDates(input.phase_dates(),input.occurred_on());
            UUID id=UUID.randomUUID();
            db.update("INSERT INTO captures(id,content,original_content,occurred_on,date_basis,source_label,content_doc,phase_dates) VALUES(?,?,?,?,?,?,?::jsonb,?::jsonb)",
                id,input.content(),input.content(),input.occurred_on(),input.date_basis(),input.source_label(),doc,phaseDatesJson(phaseDates));
            editor.links("capture",id,prepared.doc());
            queue(id,1);
            understanding.saved("capture",id,1);
            var result=commands.record("capture",get(id),"created",key);
            if(!prepared.receipts().isEmpty())result.put("reference_receipts",prepared.receipts());
            return result;
        });
    }
    @PatchMapping("/{id}") Map<String,Object> update(@PathVariable UUID id,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestHeader(value="If-Match",required=false) String rev,@RequestBody JsonNode input) {
        return commands.execute(key,"capture.update/"+id,input,rev,()-> {
            var current=get(id); commands.expect(rev,current);
            if(current.get("deleted_at")!=null) throw new ApiException(409,"BUSINESS_CONFLICT","请先恢复这条记录。");
            String content=textField(input,"content",false,200000);
            if(content==null || content.isBlank()) throw new ApiException(400,"INVALID_REQUEST","请输入记录内容。");
            LocalDate occurredOn=input.has("occurred_on")?dateField(input.get("occurred_on")):asDate(current.get("occurred_on"));
            String dateBasis=input.has("date_basis")?textField(input,"date_basis",true,20):(String)current.get("date_basis");
            String sourceLabel=input.has("source_label")?textField(input,"source_label",true,255):(String)current.get("source_label");
            if(dateBasis!=null && !Set.of("user_supplied","source_date").contains(dateBasis))
                throw new ApiException(400,"INVALID_REQUEST","日期依据无效。");
            validateDate(occurredOn,dateBasis);
            List<LocalDate> phaseDates=input.has("phase_dates")?phaseDates(input.get("phase_dates"),occurredOn):phaseDates(current.get("phase_dates"),occurredOn);
            var previous=current.get("content_doc") instanceof JsonNode node?node:null;
            var prepared=references.prepare(input.get("content_doc"),input.get("reference_operations"),previous,occurredOn,key);
            String doc=editor.validate(prepared.doc());
            db.update("UPDATE captures SET content=?,content_doc=?::jsonb,occurred_on=?,date_basis=?,source_label=?,phase_dates=?::jsonb,revision=revision+1,updated_at=now() WHERE id=?",
                content,doc,occurredOn,dateBasis,sourceLabel,phaseDatesJson(phaseDates),id);
            editor.links("capture",id,prepared.doc());
            db.update("UPDATE jobs SET status='superseded',reason='SOURCE_CHANGED' WHERE object_id=? AND status='blocked'",id);
            var item=get(id); queue(id,((Number)item.get("revision")).longValue());
            understanding.saved("capture",id,((Number)item.get("revision")).longValue());
            var result=commands.record("capture",item,"updated",key);
            if(!prepared.receipts().isEmpty())result.put("reference_receipts",prepared.receipts());
            return result;
        });
    }
    @PostMapping("/{id}/{action:delete|restore}") Map<String,Object> archive(@PathVariable UUID id,@PathVariable String action,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestHeader(value="If-Match",required=false) String rev) {
        return commands.execute(key,"capture."+action+"/"+id,Map.of(),rev,()-> {
            var current=get(id); commands.expect(rev,current);
            boolean deleting=action.equals("delete");
            if(deleting==(current.get("deleted_at")!=null)) throw new ApiException(409,"BUSINESS_CONFLICT","记录状态已经改变，请刷新。");
            db.update("UPDATE captures SET deleted_at="+(deleting?"now()":"NULL")+",revision=revision+1,updated_at=now() WHERE id=?",id);
            db.update("UPDATE jobs SET status='cancelled',reason='SOURCE_CHANGED' WHERE object_id=? AND status='blocked'",id);
            var item=get(id); if(!deleting) queue(id,((Number)item.get("revision")).longValue());
            if(deleting)understanding.invalidate("capture",id,((Number)item.get("revision")).longValue(),true);
            else understanding.saved("capture",id,((Number)item.get("revision")).longValue());
            return commands.record("capture",item,deleting?"deleted":"restored",key);
        });
    }
    private void queue(UUID id,long revision) {
        db.update("INSERT INTO jobs(id,object_id,source_revision,kind) VALUES(?,?,?,'capture.enrich')",UUID.randomUUID(),id,revision);
    }
    private static LocalDate asDate(Object value){
        return value==null?null:LocalDate.parse(value.toString());
    }
    private static LocalDate dateField(JsonNode node){
        if(node==null || node.isNull()) return null;
        if(!node.isTextual()) throw new ApiException(400,"INVALID_REQUEST","记录日期格式无效。");
        try{return LocalDate.parse(node.asText());}
        catch(java.time.format.DateTimeParseException e){throw new ApiException(400,"INVALID_REQUEST","记录日期格式无效。");}
    }
    private static String textField(JsonNode input,String field,boolean nullable,int max){
        JsonNode node=input.get(field);
        if(node==null || node.isNull()){
            if(nullable)return null;
            throw new ApiException(400,"INVALID_REQUEST","缺少记录内容。");
        }
        if(!node.isTextual() || node.asText().length()>max)
            throw new ApiException(400,"INVALID_REQUEST",field+" 无效或过长。");
        return node.asText();
    }
    private static void validateDate(LocalDate date,String basis){
        if((date==null)!=(basis==null)) throw new ApiException(400,"INVALID_REQUEST","记录日期和日期依据需要同时填写。");
    }
    private static List<LocalDate> phaseDates(List<LocalDate> values,LocalDate occurredOn){
        if(values==null)return List.of();
        return normalizedPhaseDates(values,occurredOn);
    }
    private static List<LocalDate> phaseDates(JsonNode value,LocalDate occurredOn){
        if(value==null||!value.isArray())throw new ApiException(400,"INVALID_REQUEST","阶段关联日期应为日期数组。");
        var values=new ArrayList<LocalDate>();
        for(JsonNode item:value){
            if(!item.isTextual())throw new ApiException(400,"INVALID_REQUEST","阶段关联日期应为 ISO 日期。");
            try{values.add(LocalDate.parse(item.asText()));}
            catch(Exception error){throw new ApiException(400,"INVALID_REQUEST","阶段关联日期应为 ISO 日期。");}
        }
        return normalizedPhaseDates(values,occurredOn);
    }
    private static List<LocalDate> phaseDates(Object value,LocalDate occurredOn){
        if(value instanceof JsonNode node)return phaseDates(node,occurredOn);
        if(!(value instanceof List<?> values))throw new IllegalStateException("Invalid stored phase dates");
        var dates=new ArrayList<LocalDate>();
        for(Object item:values)try{dates.add(LocalDate.parse(item.toString()));}
        catch(Exception error){throw new IllegalStateException("Invalid stored phase dates",error);}
        return normalizedPhaseDates(dates,occurredOn);
    }
    private static List<LocalDate> normalizedPhaseDates(Collection<LocalDate> values,LocalDate occurredOn){
        var unique=new TreeSet<LocalDate>();
        for(LocalDate value:values)if(value!=null&&!value.equals(occurredOn))unique.add(value);
        if(unique.size()>31)throw new ApiException(400,"INVALID_REQUEST","阶段关联日期最多 31 天。");
        return List.copyOf(unique);
    }
    private String phaseDatesJson(List<LocalDate> dates){try{return json.writeValueAsString(dates.stream().map(LocalDate::toString).toList());}
        catch(Exception error){throw new IllegalStateException("Cannot encode phase dates",error);}}
}
