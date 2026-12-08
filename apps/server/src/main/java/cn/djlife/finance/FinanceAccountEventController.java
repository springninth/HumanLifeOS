package cn.djlife.finance;

import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

@RestController
@RequestMapping("/api/v1/finance/account-events")
public class FinanceAccountEventController {
    private static final Set<String> FILTERS=Set.of("all","repeated","variants","refund");
    private final JdbcTemplate db;
    private final CommandBus commands;

    public FinanceAccountEventController(JdbcTemplate db, CommandBus commands) {
        this.db=db;
        this.commands=commands;
    }

    @GetMapping
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> list(@RequestParam UUID account,
                            @RequestParam(defaultValue="all") String filter,
                            @RequestParam(defaultValue="") String q,
                            @RequestParam(defaultValue="0") int offset) {
        if(!FILTERS.contains(filter)||offset<0||q.length()>500)
            throw new ApiException(400,"INVALID_REQUEST","筛选、搜索或分页参数无效。");
        Projection projection=projection(account);
        String needle=q.strip().toLowerCase(Locale.ROOT);
        List<Event> selected=projection.events().stream()
            .filter(e->filter.equals("all")||filter.equals("repeated")&&e.observations().size()>1||filter.equals("variants")&&e.variantCount()>1||filter.equals("refund")&&Boolean.TRUE.equals(refundEvidence(e).get("has_hint")))
            .filter(e->needle.isEmpty()||e.search().contains(needle)).toList();
        List<Map<String,Object>> items=selected.stream().skip(offset).limit(50).map(e->item(e,false)).toList();
        var result=new LinkedHashMap<String,Object>();
        result.put("account",accountView(projection.account()));
        result.put("summary",summary(projection.events()));
        result.put("items",items);
        result.put("total",selected.size());
        result.put("mode","source_events_only");
        return result;
    }

    @GetMapping("/{eventKey}")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> detail(@PathVariable String eventKey,@RequestParam UUID account) {
        if(!eventKey.matches("[0-9a-f]{64}"))throw new ApiException(400,"INVALID_REQUEST","事件编号格式无效。");
        Projection projection=projection(account);
        Event event=projection.events().stream().filter(e->e.key().equals(eventKey)).findFirst()
            .orElseThrow(()->new ApiException(404,"NOT_FOUND","没有找到此账户的来源事件。"));
        return Map.of("item",item(event,true));
    }

    private Projection projection(UUID accountId) {
        List<Map<String,Object>> accounts=rows("SELECT id,name,platform,owner,active FROM finance_accounts WHERE id=?",accountId);
        if(accounts.isEmpty())throw new ApiException(404,"NOT_FOUND","账户不存在。");
        Map<String,Object> account=accounts.get(0);
        if(!Boolean.TRUE.equals(account.get("active"))||!"self".equals(account.get("owner")))
            throw new ApiException(409,"ACCOUNT_INELIGIBLE","只能查看启用且归属为本人的账户来源事件。");
        String platform=text(account.get("platform"));
        Map<String,Boolean> bindings=new HashMap<>();
        for(Map<String,Object> row:rows("SELECT batch_id,source_key FROM finance_source_accounts WHERE account_id=?",accountId))
            bindings.put(row.get("batch_id")+"\u0000"+row.get("source_key"),Boolean.TRUE);

        Map<String,EventBuilder> events=new HashMap<>();
        for(Map<String,Object> row:rows("SELECT g.id,g.batch_id,g.platform,g.transaction_id,g.direction,g.payload,b.source_batch,b.content_hash " +
            "FROM finance_groups g JOIN finance_batches b ON b.id=g.batch_id WHERE g.platform=? ORDER BY g.id",platform)) {
            Map<String,Object> payload=commands.decode(text(row.get("payload")));
            Object rawObservations=payload.get("observations");
            if(!(rawObservations instanceof List<?> observations))continue;
            for(Object value:observations) {
                if(!(value instanceof Map<?,?> observation))continue;
                String file=text(observation.get("file")),sheet=text(observation.get("sheet"));
                String sourceKey=FinanceSourceKey.of(commands,platform,file,sheet);
                String batchId=text(row.get("batch_id"));
                if(!bindings.containsKey(batchId+"\u0000"+sourceKey))continue;
                String transactionId=text(row.get("transaction_id")),direction=text(row.get("direction"));
                String key=eventKey(accountId,platform,transactionId,direction);
                EventBuilder event=events.computeIfAbsent(key,k->new EventBuilder(k,accountId.toString(),platform,transactionId,direction));
                event.add(observation,row,sourceKey);
            }
        }
        List<Event> result=events.values().stream().map(EventBuilder::build)
            .sorted(Comparator.comparing(Event::lastTime).reversed().thenComparing(Event::key)).toList();
        return new Projection(account,result);
    }

    private Map<String,Object> summary(List<Event> events) {
        Set<String> batches=new HashSet<>(),sources=new HashSet<>();
        int repeated=0,variants=0,observations=0,refundHints=0;
        for(Event event:events) {
            if(event.observations().size()>1)repeated++;
            if(event.variantCount()>1)variants++;
            if(Boolean.TRUE.equals(refundEvidence(event).get("has_hint")))refundHints++;
            observations+=event.observations().size();
            for(Observation observation:event.observations()) {
                batches.add(observation.batchId());
                sources.add(observation.batchId()+"\u0000"+observation.sourceKey());
            }
        }
        var result=new LinkedHashMap<String,Object>();
        result.put("event_count",events.size());result.put("repeated_count",repeated);result.put("variant_count",variants);
        result.put("observation_count",observations);result.put("batch_count",batches.size());result.put("source_count",sources.size());
        result.put("refund_hint_count",refundHints);
        return result;
    }

    private Map<String,Object> item(Event event,boolean detail) {
        var result=new LinkedHashMap<String,Object>();
        result.put("event_key",event.key());result.put("account_id",event.accountId());result.put("platform",event.platform());
        result.put("transaction_id",event.transactionId());result.put("direction",event.direction());
        result.put("first_time",event.firstTime());result.put("last_time",event.lastTime());result.put("dates",event.dates());
        result.put("amounts",event.amounts());result.put("statuses",event.statuses());
        result.put("observation_count",event.observations().size());result.put("batch_count",event.batchCount());
        result.put("source_count",event.sourceCount());result.put("variant_count",event.variantCount());result.put("group_refs",event.groupRefs());
        result.put("refund_evidence",refundEvidence(event));
        if(detail)result.put("observations",event.observations().stream().map(Observation::view).toList());
        return result;
    }

    private Map<String,Object> accountView(Map<String,Object> account) {
        var result=new LinkedHashMap<String,Object>();
        for(String key:List.of("id","name","platform","owner","active"))result.put(key,account.get(key));
        return result;
    }

    private Map<String,Object> refundEvidence(Event event) {
        return FinanceRefundEvidence.of(event.observations().stream().map(o->Map.of("normalized",o.normalized()==null?Map.of():o.normalized(),"raw",o.raw()==null?Map.of():o.raw())).toList());
    }

    private String eventKey(UUID account,String platform,String transaction,String direction) {
        try {
            String encoded=commands.encode(List.of(account.toString(),platform,transaction,direction));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(encoded.getBytes(StandardCharsets.UTF_8)));
        } catch(Exception e) { throw new IllegalStateException(e); }
    }

    private List<Map<String,Object>> rows(String sql,Object...args) {
        return db.queryForList(sql,args).stream().map(CommandBus::normalize).toList();
    }
    private static String text(Object value){return value==null?"":value.toString();}
    private record Projection(Map<String,Object> account,List<Event> events){}
    private record Event(String key,String accountId,String platform,String transactionId,String direction,String firstTime,String lastTime,
                         List<String> dates,List<String> amounts,List<String> statuses,int batchCount,int sourceCount,int variantCount,
                         List<Map<String,Object>> groupRefs,List<Observation> observations,String search){}
    private record Observation(String batchId,String sourceBatch,String contentHash,String groupId,String sourceKey,String file,Object sheet,Object row,
                               Object normalized,Object raw,Object counterparty) {
        Map<String,Object> view(){var value=new LinkedHashMap<String,Object>();value.put("batch_id",batchId);value.put("source_batch",sourceBatch);
            value.put("content_hash",contentHash);value.put("group_id",groupId);value.put("source_key",sourceKey);value.put("file",file);
            value.put("sheet",sheet);value.put("row",row);value.put("normalized",normalized);value.put("raw",raw);value.put("counterparty",counterparty);return value;}
    }
    private static final class EventBuilder {
        final String key,accountId,platform,transactionId,direction;final List<Observation> observations=new ArrayList<>();
        final SortedSet<String> times=new TreeSet<>(),dates=new TreeSet<>(),amounts=new TreeSet<>(),statuses=new TreeSet<>(),variants=new TreeSet<>();
        final Set<String> batches=new HashSet<>(),sources=new HashSet<>(),groupKeys=new HashSet<>();final List<Map<String,Object>> groupRefs=new ArrayList<>();
        final StringBuilder search=new StringBuilder();
        EventBuilder(String key,String accountId,String platform,String transactionId,String direction){this.key=key;this.accountId=accountId;this.platform=platform;this.transactionId=transactionId;this.direction=direction;search.append(transactionId.toLowerCase(Locale.ROOT));}
        void add(Map<?,?> source,Map<String,Object> group,String sourceKey){
            Map<?,?> normalized=source.get("normalized") instanceof Map<?,?> map?map:Map.of();
            String time=text(normalized.get("time")),amount=text(normalized.get("amount")),status=text(normalized.get("status")),variantDirection=text(normalized.get("direction"));
            if(!time.isBlank()){times.add(time);dates.add(time.length()>=10?time.substring(0,10):time);}if(!amount.isBlank())amounts.add(amount);if(!status.isBlank())statuses.add(status);
            variants.add(time+"\u0000"+amount+"\u0000"+status+"\u0000"+variantDirection);
            String batchId=text(group.get("batch_id")),groupId=text(group.get("id"));batches.add(batchId);sources.add(batchId+"\u0000"+sourceKey);
            if(groupKeys.add(batchId+"\u0000"+groupId)){var ref=new LinkedHashMap<String,Object>();ref.put("batch_id",batchId);ref.put("group_id",groupId);groupRefs.add(ref);}
            Object raw=source.get("raw"),counterparty=source.get("counterparty"),sheet=source.get("sheet"),row=source.get("row");String file=text(source.get("file"));
            observations.add(new Observation(batchId,text(group.get("source_batch")),text(group.get("content_hash")),groupId,sourceKey,file,sheet,row,normalized,raw,counterparty));
            search.append(' ').append(file).append(' ').append(text(sheet)).append(' ').append(text(counterparty)).append(' ').append(text(raw));
        }
        Event build(){groupRefs.sort(Comparator.comparing(m->m.get("batch_id")+"\u0000"+m.get("group_id")));
            observations.sort(Comparator.comparing(Observation::batchId).thenComparing(Observation::groupId).thenComparing(o->text(o.row())));
            return new Event(key,accountId,platform,transactionId,direction,times.isEmpty()?"":times.first(),times.isEmpty()?"":times.last(),List.copyOf(dates),List.copyOf(amounts),List.copyOf(statuses),batches.size(),sources.size(),variants.size(),List.copyOf(groupRefs),List.copyOf(observations),search.toString().toLowerCase(Locale.ROOT));}
    }
}
