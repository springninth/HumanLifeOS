package cn.djlife.analysis;

import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.DateTimeException;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** A saved filter for a previously viewed date range; no source data is copied. */
@RestController
@RequestMapping("/api/v1/analytics/views")
public class AnalyticsViewController {
    private static final String FIELDS="id,name,from_date,to_date,finance_batch_id,selected_day,revision,created_at,updated_at,deleted_at";
    private final JdbcTemplate db;
    private final CommandBus commands;

    public AnalyticsViewController(JdbcTemplate db,CommandBus commands) {
        this.db=db;
        this.commands=commands;
    }

    record Input(String name,LocalDate from_date,LocalDate to_date,UUID finance_batch_id,LocalDate selected_day) {}

    private Input parse(JsonNode body) {
        if(body==null || !body.isObject() || !body.has("name") || !body.has("from_date") ||
            !body.has("to_date") || !body.has("finance_batch_id") || !body.has("selected_day") ||
            body.size()!=5 ||
            !body.get("name").isTextual() || !body.get("from_date").isTextual() || !body.get("to_date").isTextual())
            throw invalid("请填写名称、日期范围、账单批次和选中日期（后两项可为 null）。");
        String name=body.get("name").asText().strip();
        if(name.isEmpty() || name.length()>80 || name.codePoints().anyMatch(Character::isISOControl))
            throw invalid("名称应为 1 至 80 个可读字符。");
        try {
            LocalDate from=LocalDate.parse(body.get("from_date").asText());
            LocalDate to=LocalDate.parse(body.get("to_date").asText());
            if(to.isBefore(from) || ChronoUnit.DAYS.between(from,to)>729)
                throw invalid("日期范围需包含 1 至 730 天。");
            JsonNode batchNode=body.get("finance_batch_id"),dayNode=body.get("selected_day");
            if(!batchNode.isNull() && !batchNode.isTextual() || !dayNode.isNull() && !dayNode.isTextual())
                throw invalid("账单批次或选中日期格式无效。");
            UUID batch=batchNode.isNull()?null:UUID.fromString(batchNode.asText());
            LocalDate day=dayNode.isNull()?null:LocalDate.parse(dayNode.asText());
            if(day!=null && (day.isBefore(from) || day.isAfter(to)))
                throw invalid("选中日期必须在保存的范围内。");
            return new Input(name,from,to,batch,day);
        } catch(IllegalArgumentException | DateTimeException e) {
            throw invalid("日期或账单批次格式无效。");
        }
    }

    private ApiException invalid(String message) { return new ApiException(400,"INVALID_REQUEST",message); }
    private void checkBatch(UUID id) {
        if(id!=null && db.queryForList("SELECT id FROM finance_batches WHERE id=?",UUID.class,id).isEmpty())
            throw new ApiException(404,"NOT_FOUND","账单批次不存在。");
    }
    private Map<String,Object> item(UUID id) {
        return commands.one("SELECT "+FIELDS+" FROM analytics_views WHERE id=? FOR UPDATE",id);
    }
    private Map<String,Object> result(UUID id,String action,String key) {
        return commands.record("analytics_view",item(id),action,key);
    }

    @GetMapping
    public Map<String,Object> list(@RequestParam(defaultValue="false") boolean trash) {
        var rows=db.queryForList("SELECT "+FIELDS+" FROM analytics_views WHERE deleted_at IS "+
            (trash?"NOT NULL":"NULL")+" ORDER BY updated_at DESC,id DESC");
        return Map.of("items",rows.stream().map(CommandBus::normalize).toList());
    }

    @PostMapping
    public Map<String,Object> create(@RequestHeader(value="Idempotency-Key",required=false) String key,
                                     @RequestBody JsonNode body) {
        Input input=parse(body);
        return commands.execute(key,"analytics-view.create",input,null,()->{
            checkBatch(input.finance_batch_id());
            UUID id=UUID.randomUUID();
            db.update("INSERT INTO analytics_views(id,name,from_date,to_date,finance_batch_id,selected_day) VALUES(?,?,?,?,?,?)",
                id,input.name(),input.from_date(),input.to_date(),input.finance_batch_id(),input.selected_day());
            return result(id,"created",key);
        });
    }

    @PutMapping("/{id}")
    public Map<String,Object> update(@PathVariable UUID id,
                                     @RequestHeader(value="Idempotency-Key",required=false) String key,
                                     @RequestHeader(value="If-Match",required=false) String revision,
                                     @RequestBody JsonNode body) {
        Input input=parse(body);
        return commands.execute(key,"analytics-view.update/"+id,input,revision,()->{
            var current=item(id);
            commands.expect(revision,current);
            if(current.get("deleted_at")!=null) throw new ApiException(409,"IN_TRASH","已删除视图不能修改。");
            checkBatch(input.finance_batch_id());
            db.update("UPDATE analytics_views SET name=?,from_date=?,to_date=?,finance_batch_id=?,selected_day=?,"+
                "revision=revision+1,updated_at=now() WHERE id=?",
                input.name(),input.from_date(),input.to_date(),input.finance_batch_id(),input.selected_day(),id);
            return result(id,"updated",key);
        });
    }

    @DeleteMapping("/{id}")
    public Map<String,Object> delete(@PathVariable UUID id,
                                     @RequestHeader(value="Idempotency-Key",required=false) String key,
                                     @RequestHeader(value="If-Match",required=false) String revision) {
        return commands.execute(key,"analytics-view.delete/"+id,Map.of(),revision,()->{
            var current=item(id);
            commands.expect(revision,current);
            if(current.get("deleted_at")!=null) throw new ApiException(409,"IN_TRASH","视图已删除。");
            db.update("UPDATE analytics_views SET deleted_at=now(),revision=revision+1,updated_at=now() WHERE id=?",id);
            return result(id,"deleted",key);
        });
    }

    @PostMapping("/{id}/restore")
    public Map<String,Object> restore(@PathVariable UUID id,
                                      @RequestHeader(value="Idempotency-Key",required=false) String key,
                                      @RequestHeader(value="If-Match",required=false) String revision,
                                      @RequestBody JsonNode body) {
        if(body==null || !body.isObject() || body.size()!=0) throw invalid("恢复请求应为空对象。");
        return commands.execute(key,"analytics-view.restore/"+id,Map.of(),revision,()->{
            var current=item(id);
            commands.expect(revision,current);
            if(current.get("deleted_at")==null) throw new ApiException(409,"NOT_IN_TRASH","视图未删除。");
            db.update("UPDATE analytics_views SET deleted_at=NULL,revision=revision+1,updated_at=now() WHERE id=?",id);
            return result(id,"restored",key);
        });
    }
}
