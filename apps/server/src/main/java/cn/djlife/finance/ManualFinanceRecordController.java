package cn.djlife.finance;

import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** User-entered money facts, kept separate from replaceable imported bill evidence. */
@RestController
@RequestMapping("/api/v1/finance/manual-records")
public class ManualFinanceRecordController {
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("999999999999.99");
    private static final List<String> KINDS = List.of("expense", "income", "transfer", "refund");
    private static final String FIELDS = "id,event_date,title,kind,amount,category,note,account_id,collection_id,revision,deleted_at,created_at,updated_at";
    private final JdbcTemplate db;
    private final CommandBus commands;

    public ManualFinanceRecordController(JdbcTemplate db, CommandBus commands) {
        this.db = db;
        this.commands = commands;
    }

    record Input(LocalDate event_date, String title, String kind, BigDecimal amount,
                 String category, String note, UUID account_id, UUID collection_id) {}

    @GetMapping
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String,Object> list(@RequestParam LocalDate from, @RequestParam LocalDate to,
                                   @RequestParam(defaultValue = "false") boolean trash) {
        if (from.isAfter(to) || ChronoUnit.DAYS.between(from,to)>365)
            throw new ApiException(400,"INVALID_DATE_RANGE","请选择连续 1 至 366 天的闭区间。");
        var items = db.queryForList("SELECT " + FIELDS + " FROM finance_manual_records WHERE event_date BETWEEN ? AND ? AND deleted_at IS " +
            (trash ? "NOT NULL" : "NULL") + " ORDER BY event_date DESC,created_at DESC,id DESC",from,to)
            .stream().map(CommandBus::normalize).toList();
        var totals = new LinkedHashMap<String,Object>();
        var amounts = new LinkedHashMap<String,BigDecimal>();
        for (String kind : KINDS) amounts.put(kind,new BigDecimal("0.00"));
        if (!trash) for (var item : items) {
            String kind = (String)item.get("kind");
            amounts.put(kind,amounts.get(kind).add((BigDecimal)item.get("amount")));
        }
        totals.putAll(amounts);
        totals.put("net_expense",amounts.get("expense").subtract(amounts.get("refund")));
        totals.put("count",trash ? 0 : items.size());
        var result = new LinkedHashMap<String,Object>();
        result.put("items",items);
        result.put("summary",totals);
        result.put("scope","manual_only");
        return result;
    }

    @PostMapping
    public Map<String,Object> create(@RequestBody Input input,
                                     @RequestHeader(value="Idempotency-Key",required=false) String key) {
        return commands.execute(key,"finance.manual-record/create",input,null,()->{
            Validated value=validate(input);
            UUID id=UUID.randomUUID();
            db.update("INSERT INTO finance_manual_records(id,event_date,title,kind,amount,category,note,account_id,collection_id) VALUES(?,?,?,?,?,?,?,?,?)",
                id,input.event_date(),value.title(),input.kind(),input.amount(),value.category(),value.note(),input.account_id(),input.collection_id());
            return commands.record("finance_manual_record",item(id),"created",key);
        });
    }

    @PatchMapping("/{id}")
    public Map<String,Object> update(@PathVariable UUID id,@RequestBody Input input,
                                     @RequestHeader(value="Idempotency-Key",required=false) String key,
                                     @RequestHeader(value="If-Match",required=false) String revision) {
        return commands.execute(key,"finance.manual-record/update/"+id,input,revision,()->{
            var current=active(id);
            commands.expect(revision,current);
            Validated value=validate(input);
            db.update("UPDATE finance_manual_records SET event_date=?,title=?,kind=?,amount=?,category=?,note=?,account_id=?,collection_id=?,revision=revision+1,updated_at=now() WHERE id=?",
                input.event_date(),value.title(),input.kind(),input.amount(),value.category(),value.note(),input.account_id(),input.collection_id(),id);
            return commands.record("finance_manual_record",item(id),"updated",key);
        });
    }

    @DeleteMapping("/{id}")
    public Map<String,Object> delete(@PathVariable UUID id,
                                     @RequestHeader(value="Idempotency-Key",required=false) String key,
                                     @RequestHeader(value="If-Match",required=false) String revision) {
        return commands.execute(key,"finance.manual-record/delete/"+id,Map.of("id",id),revision,()->{
            commands.expect(revision,active(id));
            db.update("UPDATE finance_manual_records SET deleted_at=now(),revision=revision+1,updated_at=now() WHERE id=?",id);
            return commands.record("finance_manual_record",item(id),"deleted",key);
        });
    }

    @PostMapping("/{id}/restore")
    public Map<String,Object> restore(@PathVariable UUID id,
                                      @RequestHeader(value="Idempotency-Key",required=false) String key,
                                      @RequestHeader(value="If-Match",required=false) String revision) {
        return commands.execute(key,"finance.manual-record/restore/"+id,Map.of("id",id),revision,()->{
            var current=item(id);
            if (current.get("deleted_at")==null) throw new ApiException(409,"NOT_IN_TRASH","这条记录未在回收站。");
            commands.expect(revision,current);
            validateLinks((UUID)db.queryForObject("SELECT account_id FROM finance_manual_records WHERE id=?",UUID.class,id),
                (UUID)db.queryForObject("SELECT collection_id FROM finance_manual_records WHERE id=?",UUID.class,id));
            db.update("UPDATE finance_manual_records SET deleted_at=NULL,revision=revision+1,updated_at=now() WHERE id=?",id);
            return commands.record("finance_manual_record",item(id),"restored",key);
        });
    }

    private record Validated(String title,String category,String note) {}
    private Validated validate(Input input) {
        if (input==null || input.event_date()==null || input.title()==null || input.kind()==null ||
            !KINDS.contains(input.kind()) || input.amount()==null || input.amount().signum()<=0 ||
            input.amount().scale()>2 || input.amount().compareTo(MAX_AMOUNT)>0)
            throw new ApiException(400,"INVALID_MANUAL_FINANCE","日期、类型或金额无效；金额最多 12 位整数和 2 位小数。");
        String title=input.title().strip();
        String category=input.category()==null || input.category().isBlank() ? "其他" : input.category().strip();
        String note=input.note()==null ? "" : input.note();
        if (title.isBlank() || title.length()>200 || category.length()>80 || note.length()>4000)
            throw new ApiException(400,"INVALID_MANUAL_FINANCE","标题、分类或备注长度无效。");
        validateLinks(input.account_id(),input.collection_id());
        return new Validated(title,category,note);
    }

    private void validateLinks(UUID account,UUID collection) {
        if (account!=null && db.queryForList("SELECT id FROM finance_accounts WHERE id=? AND active=true",account).isEmpty())
            throw new ApiException(400,"INVALID_ACCOUNT","请选择有效且启用的财务账户。");
        if (collection!=null && db.queryForList("SELECT id FROM collections WHERE id=? AND deleted_at IS NULL",collection).isEmpty())
            throw new ApiException(400,"INVALID_COLLECTION","请选择有效的登记条目。");
    }

    private Map<String,Object> active(UUID id) {
        var current=item(id);
        if (current.get("deleted_at")!=null) throw new ApiException(404,"NOT_FOUND","这条记录已在回收站。");
        return current;
    }

    private Map<String,Object> item(UUID id) {
        return commands.one("SELECT " + FIELDS + " FROM finance_manual_records WHERE id=?",id);
    }
}
