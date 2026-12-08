package cn.djlife.journal;

import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import cn.djlife.platform.ComposedFacts;
import cn.djlife.platform.RecordLinkService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

/** One user action may establish an event, its collection context, and an independently dated money fact. */
@RestController
@RequestMapping("/api/v1/composed-records")
public class ComposedRecordController {
    record Event(LocalDate event_date, String category, String title, String body, String status, UUID project_id) {}
    record Collection(String title, String kind, String notes, LocalDate occurred_on) {}
    record Finance(LocalDate event_date, String title, String kind, BigDecimal amount,
                   String category, String note, UUID account_id) {}
    record Input(Event event, UUID collection_id, Collection collection, Finance finance) {}

    private static final Set<String> EVENT_STATUSES=Set.of("occurred","planned","changed","cancelled","unknown");
    private final JdbcTemplate db;
    private final CommandBus commands;
    private final RecordLinkService links;
    private final ComposedFacts facts;

    public ComposedRecordController(JdbcTemplate db,CommandBus commands,RecordLinkService links,ComposedFacts facts) {
        this.db=db;this.commands=commands;this.links=links;this.facts=facts;
    }

    @PostMapping @ResponseStatus(HttpStatus.CREATED)
    Map<String,Object> create(@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestBody Input input) {
        if(input==null) invalid("请填写每日事件。");
        return commands.execute(key,"composed-record.create",input,null,()->{
            if(input.event()==null) invalid("请填写每日事件。");
            if(input.collection_id()!=null && input.collection()!=null) invalid("已有条目与新建条目只能选择其一。");
            Event event=input.event();
            if(event.event_date()==null || event.body()==null || event.body().length()>20000) invalid("事件日期或正文无效。");
            String eventCategory=readable(event.category(),80,"事件分类");
            String eventTitle=readable(event.title(),200,"事件标题");
            String status=event.status()==null?"unknown":event.status();
            if(!EVENT_STATUSES.contains(status)) invalid("事件状态无效。");
            if(event.project_id()!=null) commands.one("SELECT id FROM projects WHERE id=?",event.project_id());

            UUID collectionId=input.collection_id();
            Map<String,Object> collection=null;
            if(collectionId!=null) {
                collection=commands.one("SELECT * FROM collections WHERE id=? AND deleted_at IS NULL",collectionId);
            } else if(input.collection()!=null) {
                Collection requested=input.collection();
                collection=facts.collection(new ComposedFacts.CollectionInput(requested.title(),requested.kind(),requested.notes(),requested.occurred_on()),event.event_date(),event.project_id(),key);
                collectionId=UUID.fromString(collection.get("id").toString());
            }

            UUID eventId=UUID.randomUUID();
            db.update("INSERT INTO daily_events(id,event_date,category,title,body,status,project_id,collection_id) VALUES(?,?,?,?,?,?,?,?)",
                eventId,event.event_date(),eventCategory,eventTitle,event.body(),status,event.project_id(),collectionId);
            Map<String,Object> item=commands.one("SELECT "+DailyEventSource.FIELDS+DailyEventSource.FROM+" WHERE d.id=?",eventId);
            commands.record("daily_event",item,"created",key);

            Map<String,Object> finance=null,link=null;
            if(input.finance()!=null) {
                Finance requested=input.finance();
                finance=facts.finance(new ComposedFacts.FinanceInput(requested.event_date(),requested.title(),requested.kind(),requested.amount(),requested.category(),requested.note(),requested.account_id()),collectionId,key);
                UUID financeId=UUID.fromString(finance.get("id").toString());
                UUID linkId=UUID.randomUUID();
                db.update("INSERT INTO record_links(id,left_type,left_id,right_type,right_id) VALUES(?,'event',?,'finance_manual_record',?)",
                    linkId,eventId,financeId);
                link=links.item(linkId);
                commands.record("record_link",link,"created",key);
            }
            Map<String,Object> response=new LinkedHashMap<>();
            response.put("item",item);response.put("collection",collection);
            response.put("finance",finance);response.put("link",link);
            return response;
        });
    }

    private static String readable(String value,int max,String name) {
        String result=trimmed(value,max,name,true);
        if(result.codePoints().anyMatch(Character::isISOControl)) invalid(name+"应为 1 至 "+max+" 个可读字符。");
        return result;
    }
    private static String trimmed(String value,int max,String name,boolean readable) {
        if(value==null) invalid(name+"无效。");
        String result=value.strip();
        if(result.isEmpty() || result.length()>max) invalid(name+(readable?"应为 1 至 "+max+" 个可读字符。":"长度无效。"));
        return result;
    }
    private static void invalid(String message) { throw new ApiException(400,"INVALID_REQUEST",message); }
}
