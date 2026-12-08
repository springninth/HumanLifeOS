package cn.djlife.platform;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

/** Shared fact writers; callers must run inside one CommandBus transaction. */
@Service
public class ComposedFacts {
    public record CollectionInput(String title,String kind,String notes,LocalDate occurred_on) {}
    public record FinanceInput(LocalDate event_date,String title,String kind,BigDecimal amount,String category,String note,UUID account_id) {}
    private final JdbcTemplate db;
    private final CommandBus commands;
    public ComposedFacts(JdbcTemplate db,CommandBus commands) { this.db=db;this.commands=commands; }
    public Map<String,Object> collection(CollectionInput input,LocalDate defaultDate,UUID projectId,String key) {
        if(input==null || input.notes()==null || input.notes().length()>10000) throw invalid("物品备注无效。");
        String title=readable(input.title(),200),kind=readable(input.kind(),64);
        var categories=db.queryForList("SELECT archived_at FROM collection_categories WHERE code=?",kind);
        if(categories.isEmpty()) throw new ApiException(400,"UNKNOWN_CATEGORY","分类不存在。");
        if(categories.get(0).get("archived_at")!=null) throw new ApiException(409,"CATEGORY_ARCHIVED","分类已归档，请选择其他分类。");
        if(projectId!=null) commands.one("SELECT id FROM projects WHERE id=?",projectId);
        UUID id=UUID.randomUUID();
        db.update("INSERT INTO collections(id,title,kind,notes,occurred_on,amount,project_id) VALUES(?,?,?,?,?,NULL,?)",id,title,kind,input.notes(),input.occurred_on()==null?defaultDate:input.occurred_on(),projectId);
        var item=commands.one("SELECT * FROM collections WHERE id=?",id);
        commands.record("collection",item,"created",key);
        return item;
    }
    public Map<String,Object> finance(FinanceInput input,UUID collectionId,String key) {
        if(input==null || input.event_date()==null || input.kind()==null || !Set.of("expense","income","transfer","refund").contains(input.kind()) || input.amount()==null || input.amount().signum()<=0 || input.amount().scale()>2 || input.amount().compareTo(new BigDecimal("999999999999.99"))>0)
            throw new ApiException(400,"INVALID_MANUAL_FINANCE","日期、类型或金额无效；金额最多 12 位整数和 2 位小数。");
        String title=input.title()==null?"":input.title().strip(),category=input.category()==null || input.category().isBlank()?"其他":input.category().strip(),note=input.note()==null?"":input.note();
        if(title.isBlank() || title.length()>200 || category.length()>80 || note.length()>4000) throw new ApiException(400,"INVALID_MANUAL_FINANCE","标题、分类或备注长度无效。");
        if(input.account_id()!=null && db.queryForList("SELECT id FROM finance_accounts WHERE id=? AND active=true",input.account_id()).isEmpty()) throw new ApiException(400,"INVALID_ACCOUNT","请选择有效且启用的财务账户。");
        if(collectionId!=null) commands.one("SELECT id FROM collections WHERE id=? AND deleted_at IS NULL",collectionId);
        UUID id=UUID.randomUUID();
        db.update("INSERT INTO finance_manual_records(id,event_date,title,kind,amount,category,note,account_id,collection_id) VALUES(?,?,?,?,?,?,?,?,?)",id,input.event_date(),title,input.kind(),input.amount(),category,note,input.account_id(),collectionId);
        var item=commands.one("SELECT * FROM finance_manual_records WHERE id=?",id);
        commands.record("finance_manual_record",item,"created",key);
        return item;
    }
    private static String readable(String value,int max) {
        if(value==null || value.strip().isEmpty() || value.strip().length()>max || value.strip().codePoints().anyMatch(Character::isISOControl)) throw invalid("标题或分类无效。");
        return value.strip();
    }
    private static ApiException invalid(String text) { return new ApiException(400,"INVALID_REQUEST",text); }
}
