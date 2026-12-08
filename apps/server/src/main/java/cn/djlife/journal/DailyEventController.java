package cn.djlife.journal;

import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

@RestController
@RequestMapping("/api/v1/daily-events")
public class DailyEventController {
    record Input(@NotNull LocalDate event_date,
                 @NotBlank @Size(max=80) String category,
                 @NotBlank @Size(max=200) String title,
                 @NotNull @Size(max=20000) String body,
                 String status, UUID project_id, UUID source_capture_id, UUID collection_id,
                 @Size(max=4000) String source_excerpt, @Min(1) Long expected_source_revision) {}

    private static final Set<String> STATUSES=Set.of("occurred","planned","changed","cancelled","unknown");
    private final JdbcTemplate db;
    private final CommandBus commands;

    public DailyEventController(JdbcTemplate db,CommandBus commands){this.db=db;this.commands=commands;}

    private Map<String,Object> item(UUID id){return commands.one("SELECT "+DailyEventSource.FIELDS+DailyEventSource.FROM+" WHERE d.id=?",id);}

    private String readable(String raw,int max,String name){
        String value=raw.strip();
        if(value.isEmpty() || value.length()>max || value.codePoints().anyMatch(Character::isISOControl))
            throw new ApiException(400,"INVALID_REQUEST",name+"应为 1 至 "+max+" 个可读字符。");
        return value;
    }

    private String status(String raw){
        String value=raw==null?"unknown":raw;
        if(!STATUSES.contains(value))throw new ApiException(400,"INVALID_REQUEST","事件状态无效。");
        return value;
    }

    private void validateLinks(Input input){
        if(input.project_id()!=null)commands.one("SELECT id FROM projects WHERE id=?",input.project_id());
        if(input.collection_id()!=null)commands.one("SELECT id FROM collections WHERE id=? AND deleted_at IS NULL",input.collection_id());
    }

    private Long liveCaptureRevision(UUID id,Long expected){
        if(id==null)return null;
        var capture=commands.one("SELECT revision,deleted_at FROM captures WHERE id=? FOR UPDATE",id);
        if(capture.get("deleted_at")!=null)throw new ApiException(409,"SOURCE_IN_TRASH","来源记录已删除，请选择有效来源。");
        long live=((Number)capture.get("revision")).longValue();
        if(expected!=null && expected!=live)throw new ApiException(412,"SOURCE_REVISION_MISMATCH","来源记录已修改，请重新查看后再确认。",Map.of("source_current_revision",live));
        return live;
    }

    @GetMapping
    Map<String,Object> list(@RequestParam(required=false) LocalDate date,
                            @RequestParam(required=false) LocalDate from,
                            @RequestParam(required=false) LocalDate to,
                            @RequestParam(required=false) UUID source_capture_id,
                            @RequestParam(defaultValue="") String q,
                            @RequestParam(defaultValue="false") boolean trash){
        if(q.length()>200)throw new ApiException(400,"INVALID_REQUEST","搜索内容过长。");
        if(date!=null && (from!=null || to!=null))throw new ApiException(400,"INVALID_REQUEST","单日与日期范围不能同时指定。");
        if((from==null)!=(to==null) || from!=null && (from.isAfter(to) || ChronoUnit.DAYS.between(from,to)>365))
            throw new ApiException(400,"INVALID_REQUEST","请选择连续 366 天以内的日期范围。");
        String predicate="d.deleted_at IS "+(trash?"NOT ":"")+"NULL AND position(lower(?) in lower(d.title||' '||d.category||' '||d.body))>0";
        List<Object> params=new ArrayList<>();
        params.add(q);
        if(source_capture_id!=null){predicate+=" AND d.source_capture_id=?";params.add(source_capture_id);}
        List<Map<String,Object>> rows;
        String sql="SELECT "+DailyEventSource.FIELDS+DailyEventSource.FROM+" WHERE "+predicate;
        if(date!=null){params.add(date);rows=db.queryForList(sql+" AND d.event_date=? ORDER BY d.created_at,d.id",params.toArray());}
        else if(from!=null){params.add(from);params.add(to);rows=db.queryForList(sql+" AND d.event_date BETWEEN ? AND ? ORDER BY d.event_date,d.created_at,d.id",params.toArray());}
        else rows=db.queryForList(sql+" ORDER BY d.event_date DESC,d.created_at DESC,d.id"+(source_capture_id==null?" LIMIT 200":""),params.toArray());
        return Map.of("items",rows.stream().map(CommandBus::normalize).toList());
    }

    @GetMapping("/{id}")
    Map<String,Object> get(@PathVariable UUID id){return Map.of("item",item(id));}

    @PostMapping @ResponseStatus(HttpStatus.CREATED)
    Map<String,Object> create(@RequestHeader(value="Idempotency-Key",required=false) String key,
                              @Valid @RequestBody Input input){
        return commands.execute(key,"daily-event.create",input,null,()->{
            String category=readable(input.category(),80,"分类");
            String title=readable(input.title(),200,"标题");
            String status=status(input.status());
            validateLinks(input);
            Long sourceRevision=liveCaptureRevision(input.source_capture_id(),input.expected_source_revision());
            UUID id=UUID.randomUUID();
            db.update("INSERT INTO daily_events(id,event_date,category,title,body,status,project_id,source_capture_id,collection_id,source_capture_revision,source_excerpt) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                id,input.event_date(),category,title,input.body(),status,input.project_id(),input.source_capture_id(),input.collection_id(),sourceRevision,
                sourceRevision==null?null:input.source_excerpt());
            return commands.record("daily_event",item(id),"created",key);
        });
    }

    @PatchMapping("/{id}")
    Map<String,Object> update(@PathVariable UUID id,
                              @RequestHeader(value="Idempotency-Key",required=false) String key,
                              @RequestHeader(value="If-Match",required=false) String revision,
                              @Valid @RequestBody Input input){
        return commands.execute(key,"daily-event.update/"+id,input,revision,()->{
            var current=item(id);
            commands.expect(revision,current);
            if(current.get("deleted_at")!=null)throw new ApiException(409,"IN_TRASH","请先恢复事件。");
            String category=readable(input.category(),80,"分类");
            String title=readable(input.title(),200,"标题");
            String status=status(input.status());
            validateLinks(input);
            boolean sameSource=Objects.equals(current.get("source_capture_id"),input.source_capture_id()==null?null:input.source_capture_id().toString());
            Long sourceRevision=sameSource?current.get("source_capture_revision")==null?null:((Number)current.get("source_capture_revision")).longValue():liveCaptureRevision(input.source_capture_id(),input.expected_source_revision());
            String excerpt=sameSource?(String)current.get("source_excerpt"):sourceRevision==null?null:input.source_excerpt();
            db.update("UPDATE daily_events SET event_date=?,category=?,title=?,body=?,status=?,project_id=?,source_capture_id=?,collection_id=?,source_capture_revision=?,source_excerpt=?,revision=revision+1,updated_at=now() WHERE id=?",
                input.event_date(),category,title,input.body(),status,input.project_id(),input.source_capture_id(),input.collection_id(),sourceRevision,excerpt,id);
            return commands.record("daily_event",item(id),"updated",key);
        });
    }

    @PostMapping("/{id}/confirm-source")
    Map<String,Object> confirmSource(@PathVariable UUID id,
                                     @RequestHeader(value="Idempotency-Key",required=false) String key,
                                     @RequestHeader(value="If-Match",required=false) String revision,
                                     @RequestBody(required=false) JsonNode input){
        if(input!=null && !input.isObject())throw new ApiException(400,"INVALID_REQUEST","确认内容应为对象。");
        if(input!=null && input.has("source_excerpt") && !input.get("source_excerpt").isNull() &&
           (!input.get("source_excerpt").isTextual() || input.get("source_excerpt").asText().length()>4000))
            throw new ApiException(400,"INVALID_REQUEST","来源摘录不能超过 4000 字符。");
        if(input!=null && input.has("expected_source_revision") && !input.get("expected_source_revision").isNull() &&
           (!input.get("expected_source_revision").canConvertToLong() || input.get("expected_source_revision").asLong()<1))
            throw new ApiException(400,"INVALID_REQUEST","来源版本无效。");
        JsonNode payload=input==null?com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode():input;
        return commands.execute(key,"daily-event.confirm-source/"+id,payload,revision,()->{
            var current=item(id);
            commands.expect(revision,current);
            if(current.get("deleted_at")!=null)throw new ApiException(409,"IN_TRASH","请先恢复事件。");
            if(current.get("source_capture_id")==null && current.get("source_journal_id")==null)throw new ApiException(409,"SOURCE_NOT_LINKED","事件没有关联来源记录。");
            Long expected=payload.hasNonNull("expected_source_revision")?payload.get("expected_source_revision").asLong():null;
            boolean journal=current.get("source_journal_id")!=null;
            Long sourceRevision;
            if(journal) {
                var linked=commands.one("SELECT revision FROM journals WHERE id=? AND deleted_at IS NULL FOR SHARE",UUID.fromString(current.get("source_journal_id").toString()));
                sourceRevision=((Number)linked.get("revision")).longValue();
                if(expected!=null && expected.longValue()!=sourceRevision.longValue())throw new ApiException(412,"SOURCE_REVISION_MISMATCH","来源日记已修改，请重新核对。");
            } else sourceRevision=liveCaptureRevision(UUID.fromString(current.get("source_capture_id").toString()),expected);
            String excerpt=payload.has("source_excerpt") && !payload.get("source_excerpt").isNull()?payload.get("source_excerpt").asText():
                payload.has("source_excerpt")?null:(String)current.get("source_excerpt");
            db.update("UPDATE daily_events SET "+(journal?"source_journal_revision":"source_capture_revision")+"=?,source_excerpt=?,revision=revision+1,updated_at=now() WHERE id=?",sourceRevision,excerpt,id);
            return commands.record("daily_event",item(id),"source_confirmed",key);
        });
    }

    @PostMapping("/{id}/{action:delete|restore}")
    Map<String,Object> transition(@PathVariable UUID id,@PathVariable String action,
                                  @RequestHeader(value="Idempotency-Key",required=false) String key,
                                  @RequestHeader(value="If-Match",required=false) String revision){
        if(!Set.of("delete","restore").contains(action))throw new ApiException(404,"NOT_FOUND","操作不存在。");
        return commands.execute(key,"daily-event."+action+"/"+id,Map.of(),revision,()->{
            var current=item(id);
            commands.expect(revision,current);
            if(action.equals("delete") && current.get("deleted_at")!=null)throw new ApiException(409,"IN_TRASH","事件已在回收站。");
            if(action.equals("restore") && current.get("deleted_at")==null)throw new ApiException(409,"NOT_IN_TRASH","事件不在回收站。");
            db.update("UPDATE daily_events SET deleted_at="+(action.equals("delete")?"now()":"NULL")+",revision=revision+1,updated_at=now() WHERE id=?",id);
            return commands.record("daily_event",item(id),action,key);
        });
    }
}
