package cn.djlife.finance;

import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Batch-scoped, recorded economic decisions over immutable imported bill groups. */
@RestController
@RequestMapping("/api/v1/finance/ledger")
public class FinanceLedgerController {
    private final JdbcTemplate db;
    private final CommandBus bus;
    public FinanceLedgerController(JdbcTemplate db, CommandBus bus) { this.db=db; this.bus=bus; }

    public record BatchInput(UUID batch_id) {}
    public record RelationInput(UUID batch_id, String kind, List<UUID> group_ids, UUID keep_group_id, String note) {}
    public record RevokeInput(String note) {}
    private record Source(UUID id, String direction, String platform, String transaction, List<?> observations,
                          LocalDate date, BigDecimal amount, String title, String category) {}

    private void batch(UUID id) {
        if (id==null) throw new ApiException(400,"INVALID_REQUEST","请选择账单批次。");
        bus.one("SELECT id FROM finance_batches WHERE id=?",id);
    }
    private Map<UUID,Source> sources(UUID batch) {
        var result=new LinkedHashMap<UUID,Source>();
        for(var row:db.queryForList("SELECT id,direction,platform,transaction_id,payload FROM finance_groups WHERE batch_id=? ORDER BY id",batch)) {
            UUID id=UUID.fromString(row.get("id").toString());
            var observations=(List<?>)bus.decode(row.get("payload").toString()).getOrDefault("observations",List.of());
            var amounts=new HashSet<String>(); var dates=new HashSet<String>(); var titles=new TreeSet<String>();
            for(var object:observations) if(object instanceof Map<?,?> observation) {
                var norm=map(observation.get("normalized")); var raw=map(observation.get("raw"));
                amounts.add(str(norm.get("amount")));
                String time=str(norm.get("time")); dates.add(time.length()>=10?time.substring(0,10):"");
                for(String key:List.of("商品名称","商品","商品说明","付款说明","交易分类","交易类型")) {
                    String value=str(raw.get(key)); if(!value.isBlank()) { titles.add(value); break; }
                }
            }
            LocalDate date=null; BigDecimal amount=null;
            try { if(dates.size()==1) date=LocalDate.parse(dates.iterator().next()); } catch(RuntimeException ignored) {}
            try { if(amounts.size()==1) amount=new BigDecimal(amounts.iterator().next()).setScale(2,RoundingMode.UNNECESSARY); } catch(RuntimeException ignored) {}
            String title=titles.isEmpty()?row.get("transaction_id").toString():titles.first();
            result.put(id,new Source(id,str(row.get("direction")),str(row.get("platform")),str(row.get("transaction_id")),observations,
                date,amount,title,"其他/待判"));
        }
        // Reuse the provisional rule's categories, without copying its classification heuristic.
        var groups=result.values().stream().map(s->new FinanceAnalysis.Group(s.id.toString(),s.direction,s.observations)).toList();
        var analysis=FinanceAnalysis.analyze(batch,null,null,groups);
        var categories=(List<?>)analysis.get("categories");
        var byId=new HashMap<UUID,String>();
        for(Object object:categories) if(object instanceof Map<?,?> bucket) for(Object group:(List<?>)bucket.get("group_ids"))
            byId.put(UUID.fromString(group.toString()),str(bucket.get("key")));
        result.replaceAll((id,s)->new Source(s.id,s.direction,s.platform,s.transaction,s.observations,s.date,s.amount,s.title,byId.getOrDefault(id,s.category)));
        return result;
    }
    private Set<UUID> eligible(UUID batch, Map<UUID,Source> sources) {
        var groups=sources.values().stream().map(s->new FinanceAnalysis.Group(s.id.toString(),s.direction,s.observations)).toList();
        var result=FinanceAnalysis.analyze(batch,null,null,groups);
        var summary=(Map<?,?>)result.get("summary");
        var ids=new LinkedHashSet<UUID>();
        for(Object id:(List<?>)summary.get("candidate_expense_group_ids")) ids.add(UUID.fromString(id.toString()));
        // Candidate pairs require an explicit user decision before economic recording.
        var pairGroups=candidateGroups(batch,sources);
        ids.removeAll(pairGroups);
        ids.removeIf(id->!strictWechatMerchant(sources.get(id)));
        return ids;
    }
    private static boolean strictWechatMerchant(Source s) {
        if(!"wechat".equals(s.platform)||!"支出".equals(s.direction)||s.date==null||s.amount==null||s.amount.signum()<=0||s.observations.isEmpty()) return false;
        var times=new HashSet<String>();var amounts=new HashSet<String>();var statuses=new HashSet<String>();var directions=new HashSet<String>();
        for(Object object:s.observations) {
            if(!(object instanceof Map<?,?> observation)) return false;
            var normalized=map(observation.get("normalized"));var raw=map(observation.get("raw"));
            if(!"商户消费".equals(str(raw.get("交易类型")))) return false;
            times.add(str(normalized.get("time")));amounts.add(str(normalized.get("amount")));
            statuses.add(str(normalized.get("status")));directions.add(str(normalized.get("direction")));
        }
        return times.size()==1&&!times.contains("")&&amounts.size()==1&&statuses.equals(Set.of("支付成功"))&&directions.equals(Set.of("支出"));
    }
    private Set<UUID> candidateGroups(UUID batch,Map<UUID,Source> sources) {
        var groups=sources.values().stream().map(s->new FinanceRelationshipCandidates.Group(batch,s.id,s.platform,s.transaction,s.direction,s.observations)).toList();
        var ids=new HashSet<UUID>();
        for(int offset=0;;offset+=20) {
            var page=FinanceRelationshipCandidates.analyze(batch,"all",offset,groups);
            for(Object object:(List<?>)page.get("items")) for(Object ref:(List<?>)((Map<?,?>)object).get("group_refs"))
                ids.add(UUID.fromString(((Map<?,?>)ref).get("group_id").toString()));
            if(offset+20>=((Number)page.get("total")).intValue()) break;
        }
        return ids;
    }
    private boolean candidate(UUID batch,String kind,UUID a,UUID b,Map<UUID,Source> sources) {
        var groups=sources.values().stream().map(s->new FinanceRelationshipCandidates.Group(batch,s.id,s.platform,s.transaction,s.direction,s.observations)).toList();
        for(int offset=0;;offset+=20) {
            var page=FinanceRelationshipCandidates.analyze(batch,kind,offset,groups);
            for(Object object:(List<?>)page.get("items")) {
                var refs=(List<?>)((Map<?,?>)object).get("group_refs");
                var ids=new HashSet<UUID>();
                for(Object ref:refs) ids.add(UUID.fromString(((Map<?,?>)ref).get("group_id").toString()));
                if(ids.equals(Set.of(a,b))) return true;
            }
            if(offset+20>=((Number)page.get("total")).intValue()) return false;
        }
    }
    private Set<UUID> relationLocked(UUID batch, boolean refundAllowance) {
        var locked=new HashSet<UUID>();
        for(var r:db.queryForList("SELECT r.kind,r.left_group_id,r.right_group_id,gl.direction AS left_direction,gr.direction AS right_direction FROM finance_ledger_relations r JOIN finance_groups gl ON gl.id=r.left_group_id JOIN finance_groups gr ON gr.id=r.right_group_id WHERE r.batch_id=? AND r.active",batch)) {
            // A purchase can have several refunds; every other decision locks both source sides.
            if(!refundAllowance||!"refund_link".equals(r.get("kind"))||"收入".equals(r.get("left_direction"))) locked.add(UUID.fromString(r.get("left_group_id").toString()));
            if(!refundAllowance||!"refund_link".equals(r.get("kind"))||"收入".equals(r.get("right_direction"))) locked.add(UUID.fromString(r.get("right_group_id").toString()));
        }
        return locked;
    }
    @GetMapping("/preview")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> preview(@RequestParam UUID batch) {
        batch(batch); var sources=sources(batch); var eligible=eligible(batch,sources); var locked=relationLocked(batch,false);
        eligible.removeAll(locked);
        var recorded=new HashSet<UUID>();
        for(var row:db.queryForList("SELECT group_id FROM finance_ledger_events WHERE batch_id=?",batch)) recorded.add(UUID.fromString(row.get("group_id").toString()));
        long existing=eligible.stream().filter(recorded::contains).count();
        BigDecimal amount=eligible.stream().filter(id->!recorded.contains(id)).map(id->sources.get(id).amount).reduce(BigDecimal.ZERO,BigDecimal::add);
        return Map.of("batch_id",batch,"eligible_count",eligible.size()-existing,"eligible_amount",amount,
            "already_recorded_count",existing,"pending_count",sources.size()-db.queryForObject("SELECT count(*) FROM finance_ledger_events WHERE batch_id=? AND active",Integer.class,batch),"rule_version",1);
    }
    @PostMapping("/materialize")
    public Map<String,Object> materialize(@RequestBody BatchInput input,@RequestHeader("Idempotency-Key") String key) {
        if(input==null) throw new ApiException(400,"INVALID_REQUEST","请选择账单批次。");
        return bus.execute(key,"finance.ledger.materialize",input,"1",()->{
            batch(input.batch_id); var sources=sources(input.batch_id); var ids=eligible(input.batch_id,sources); ids.removeAll(relationLocked(input.batch_id,false));
            var existing=new HashSet<UUID>();
            for(var row:db.queryForList("SELECT group_id FROM finance_ledger_events WHERE batch_id=?",input.batch_id)) existing.add(UUID.fromString(row.get("group_id").toString()));
            int created=0;
            for(UUID id:ids) if(!existing.contains(id)) { writeEvent(input.batch_id,sources.get(id),"expense","rules_wechat_merchant_v1",null,key); created++; }
            var result=new LinkedHashMap<String,Object>(); result.put("batch_id",input.batch_id);result.put("created_count",created);
            result.put("skipped_count",ids.size()-created);return result;
        });
    }
    private Map<String,Object> writeEvent(UUID batch,Source source,String kind,String origin,UUID relation,String key) {
        if(source.date==null||source.amount==null||source.amount.signum()<=0) throw new ApiException(409,"SOURCE_CONFLICT","来源日期或金额不一致。");
        var old=db.queryForList("SELECT * FROM finance_ledger_events WHERE batch_id=? AND group_id=?",batch,source.id);
        if(old.isEmpty()) {
            UUID id=UUID.nameUUIDFromBytes(("finance-ledger:"+batch+":"+source.id).getBytes(StandardCharsets.UTF_8));
            db.update("INSERT INTO finance_ledger_events(id,batch_id,group_id,kind,event_date,amount,title,category,origin,relation_id) VALUES(?,?,?,?,?,?,?,?,?,?)",
                id,batch,source.id,kind,source.date,source.amount,source.title,source.category,origin,relation);
            var item=bus.one("SELECT * FROM finance_ledger_events WHERE id=?",id);bus.record("finance_ledger_event",item,"create",key);return item;
        }
        var prior=old.get(0); UUID id=UUID.fromString(prior.get("id").toString());
        // Preserve a rules-based expense as the baseline when a relation temporarily changes its economics.
        String retainedOrigin="rules_wechat_merchant_v1".equals(prior.get("origin"))?"rules_wechat_merchant_v1":origin;
        db.update("UPDATE finance_ledger_events SET kind=?,origin=?,relation_id=?,active=true,revision=revision+1,updated_at=now() WHERE id=?",
            kind,retainedOrigin,relation,id);
        var item=bus.one("SELECT * FROM finance_ledger_events WHERE id=?",id);bus.record("finance_ledger_event",item,"update",key);return item;
    }
    @PostMapping("/relations")
    public Map<String,Object> relate(@RequestBody RelationInput input,@RequestHeader("Idempotency-Key") String key) {
        if(input==null||input.batch_id==null||input.kind==null||input.group_ids==null||input.group_ids.size()!=2||input.group_ids.get(0)==null||input.group_ids.get(1)==null||input.group_ids.get(0).equals(input.group_ids.get(1))||
            !Set.of("refund_link","transfer_pair","cross_platform_same_amount").contains(input.kind))
            throw new ApiException(400,"INVALID_REQUEST","关系来源或类型无效。");
        if("cross_platform_same_amount".equals(input.kind) != (input.keep_group_id!=null) ||
            input.keep_group_id!=null&&!input.group_ids.contains(input.keep_group_id))
            throw new ApiException(400,"INVALID_REQUEST","重复交易必须指定保留的原交易。");
        return bus.execute(key,"finance.ledger.relation",input,"1",()->{
            batch(input.batch_id);var sources=sources(input.batch_id);UUID a=input.group_ids.get(0),b=input.group_ids.get(1);
            if(!sources.containsKey(a)||!sources.containsKey(b)||!candidate(input.batch_id,input.kind,a,b,sources))
                throw new ApiException(409,"CANDIDATE_CHANGED","来源已不符合可确认的关系候选，请刷新。");
            var locked=relationLocked(input.batch_id,"refund_link".equals(input.kind));if(locked.contains(a)||locked.contains(b)) throw new ApiException(409,"RELATION_CONFLICT","来源已经参与其他有效关系。");
            if("refund_link".equals(input.kind)) {
                Source refund="收入".equals(sources.get(a).direction)?sources.get(a):sources.get(b);
                Source expense=refund.id.equals(a)?sources.get(b):sources.get(a);
                BigDecimal prior=BigDecimal.ZERO;
                for(var row:db.queryForList("SELECT e.amount FROM finance_ledger_relations r JOIN finance_ledger_events e ON e.relation_id=r.id AND e.kind='refund' AND e.active WHERE r.batch_id=? AND r.active AND r.kind='refund_link' AND (r.left_group_id=? OR r.right_group_id=?)",input.batch_id,expense.id,expense.id)) prior=prior.add((BigDecimal)row.get("amount"));
                if(prior.add(refund.amount).compareTo(expense.amount)>0) throw new ApiException(409,"REFUND_EXCEEDS_EXPENSE","累计退款超过原支出。");
            }
            UUID relation=UUID.randomUUID();UUID left=a.toString().compareTo(b.toString())<0?a:b,right=left.equals(a)?b:a;
            db.update("INSERT INTO finance_ledger_relations(id,batch_id,kind,left_group_id,right_group_id,keep_group_id,note) VALUES(?,?,?,?,?,?,?)",
                relation,input.batch_id,input.kind,left,right,input.keep_group_id,str(input.note));
            var events=new ArrayList<Map<String,Object>>();
            for(UUID group:List.of(a,b)) {
                Source source=sources.get(group);String kind=switch(input.kind) {
                    case "refund_link" -> "收入".equals(source.direction)?"refund":"expense";
                    case "transfer_pair" -> "own_transfer";
                    default -> group.equals(input.keep_group_id)?"expense":"duplicate";
                };
                events.add(writeEvent(input.batch_id,source,kind,"user_relation",relation,key));
            }
            var item=bus.one("SELECT * FROM finance_ledger_relations WHERE id=?",relation);bus.record("finance_ledger_relation",item,"create",key);
            var result=new LinkedHashMap<String,Object>();result.put("item",relationOutput(item));result.put("events",events);return result;
        });
    }
    @PostMapping("/relations/{id}/revoke")
    public Map<String,Object> revoke(@PathVariable UUID id,@RequestBody RevokeInput input,@RequestHeader("If-Match") String version,
                                     @RequestHeader("Idempotency-Key") String key) {
        return bus.execute(key,"finance.ledger.revoke",Map.of("id",id,"note",input==null?"":str(input.note)),version,()->{
            var current=bus.one("SELECT * FROM finance_ledger_relations WHERE id=?",id);bus.expect(version,current);
            if(!Boolean.TRUE.equals(current.get("active"))) throw new ApiException(409,"ALREADY_REVOKED","关系已撤销。");
            UUID batch=UUID.fromString(current.get("batch_id").toString());
            db.update("UPDATE finance_ledger_relations SET active=false,note=?,revision=revision+1,updated_at=now() WHERE id=?",input==null?"":str(input.note),id);
            var updated=bus.one("SELECT * FROM finance_ledger_relations WHERE id=?",id);bus.record("finance_ledger_relation",updated,"update",key);
            var events=new ArrayList<Map<String,Object>>();
            for(var row:db.queryForList("SELECT * FROM finance_ledger_events WHERE batch_id=? AND group_id IN (?,?)",batch,
                UUID.fromString(current.get("left_group_id").toString()),UUID.fromString(current.get("right_group_id").toString()))) {
                UUID eventId=UUID.fromString(row.get("id").toString());UUID group=UUID.fromString(row.get("group_id").toString());
                boolean hasOtherRefund=db.queryForObject("SELECT EXISTS(SELECT 1 FROM finance_ledger_relations r WHERE r.batch_id=? AND r.active AND r.kind='refund_link' AND (r.left_group_id=? OR r.right_group_id=?))",Boolean.class,batch,group,group);
                boolean restore="rules_wechat_merchant_v1".equals(row.get("origin"))||hasOtherRefund;
                UUID retainedRelation=null;
                if(hasOtherRefund) retainedRelation=db.queryForObject("SELECT id FROM finance_ledger_relations WHERE batch_id=? AND active AND kind='refund_link' AND (left_group_id=? OR right_group_id=?) ORDER BY created_at DESC,id DESC LIMIT 1",UUID.class,batch,group,group);
                db.update("UPDATE finance_ledger_events SET kind=?,relation_id=?,active=?,revision=revision+1,updated_at=now() WHERE id=?",
                    "expense",retainedRelation,restore,eventId);
                var event=bus.one("SELECT * FROM finance_ledger_events WHERE id=?",eventId);bus.record("finance_ledger_event",event,"update",key);events.add(event);
            }
            var result=new LinkedHashMap<String,Object>();result.put("item",relationOutput(updated));result.put("events",events);return result;
        });
    }
    @GetMapping
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> ledger(@RequestParam UUID batch,@RequestParam(required=false) String from,@RequestParam(required=false) String to) {
        batch(batch);LocalDate first=date(from),last=date(to);if(first!=null&&last!=null&&first.isAfter(last)) throw new ApiException(400,"INVALID_DATE_RANGE","起始日期不能晚于结束日期。");
        var items=new ArrayList<Map<String,Object>>();var monthly=new TreeMap<String,BigDecimal[]>();var categories=new TreeMap<String,BigDecimal>();
        BigDecimal gross=BigDecimal.ZERO,refund=BigDecimal.ZERO,transfer=BigDecimal.ZERO,duplicate=BigDecimal.ZERO;
        for(var row:db.queryForList("SELECT * FROM finance_ledger_events WHERE batch_id=? AND active ORDER BY event_date,id",batch)) {
            var date=(java.sql.Date)row.get("event_date");LocalDate day=date.toLocalDate();if(first!=null&&day.isBefore(first)||last!=null&&day.isAfter(last)) continue;
            var item=bus.normalize(row);items.add(item);BigDecimal amount=(BigDecimal)row.get("amount");String kind=str(row.get("kind"));
            var bucket=monthly.computeIfAbsent(day.toString().substring(0,7),ignored->new BigDecimal[]{BigDecimal.ZERO,BigDecimal.ZERO});
            switch(kind) {
                case "expense" -> {gross=gross.add(amount);bucket[0]=bucket[0].add(amount);categories.merge(str(row.get("category")),amount,BigDecimal::add);}
                case "refund" -> {refund=refund.add(amount);bucket[1]=bucket[1].add(amount);}
                case "own_transfer" -> { if(!"收入".equals(db.queryForObject("SELECT direction FROM finance_groups WHERE id=?",String.class,row.get("group_id")))) transfer=transfer.add(amount); }
                case "duplicate" -> duplicate=duplicate.add(amount);
            }
        }
        var relationItems=new ArrayList<Map<String,Object>>();
        for(var row:db.queryForList("SELECT * FROM finance_ledger_relations WHERE batch_id=? AND active ORDER BY created_at,id",batch)) relationItems.add(relationOutput(bus.normalize(row)));
        var months=new ArrayList<Map<String,Object>>();monthly.forEach((name,b)->months.add(Map.of("key",name,"gross_expense",b[0],"refund_income",b[1],"net_expense",b[0].subtract(b[1]))));
        var cats=new ArrayList<Map<String,Object>>();categories.forEach((name,value)->cats.add(Map.of("key",name,"amount",value)));
        long pending=db.queryForObject("SELECT count(*) FROM finance_groups g WHERE g.batch_id=? AND NOT EXISTS(SELECT 1 FROM finance_ledger_events e WHERE e.batch_id=g.batch_id AND e.group_id=g.id AND e.active)",Long.class,batch);
        var summary=new LinkedHashMap<String,Object>();summary.put("gross_expense",gross);summary.put("refund_income",refund);summary.put("net_expense",gross.subtract(refund));summary.put("own_transfer_amount",transfer);
        summary.put("duplicate_excluded_amount",duplicate);summary.put("event_count",items.size());summary.put("pending_group_count",pending);
        var output=new LinkedHashMap<String,Object>();output.put("batch_id",batch);output.put("mode","recorded_economic_events");output.put("scope",Map.of("from",first==null?"":first.toString(),"to",last==null?"":last.toString()));
        output.put("summary",summary);output.put("monthly",months);output.put("categories",cats);output.put("items",items);output.put("relations",relationItems);return output;
    }
    private static Map<String,Object> relationOutput(Map<String,Object> row) {
        var item=new LinkedHashMap<String,Object>();item.put("id",row.get("id"));item.put("batch_id",row.get("batch_id"));item.put("kind",row.get("kind"));
        item.put("group_refs",List.of(Map.of("batch_id",row.get("batch_id"),"group_id",row.get("left_group_id")),Map.of("batch_id",row.get("batch_id"),"group_id",row.get("right_group_id"))));
        item.put("keep_group_id",row.get("keep_group_id"));item.put("note",row.get("note"));item.put("revision",row.get("revision"));item.put("active",row.get("active"));return item;
    }
    private static LocalDate date(String value) { if(value==null||value.isBlank()) return null;try{return LocalDate.parse(value);}catch(DateTimeParseException e){throw new ApiException(400,"INVALID_DATE","日期请使用 YYYY-MM-DD。");} }
    private static Map<?,?> map(Object value){return value instanceof Map<?,?> m?m:Map.of();}
    private static String str(Object value){return value==null?"":value.toString().strip();}
}
