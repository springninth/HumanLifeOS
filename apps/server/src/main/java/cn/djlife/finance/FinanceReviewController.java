package cn.djlife.finance;

import cn.djlife.platform.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;

@RestController @RequestMapping("/api/v1/finance")
public class FinanceReviewController {
    private final JdbcTemplate db;private final CommandBus commands;
    public FinanceReviewController(JdbcTemplate db,CommandBus commands){this.db=db;this.commands=commands;}
    record ReviewInput(@NotNull @Pattern(regexp="pending|deferred|reviewed") String status,@NotNull @Size(max=2000) String notes){}
    @GetMapping("/review-queue") @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> queue(@RequestParam UUID batch,@RequestParam(defaultValue="attention") String reason,@RequestParam(defaultValue="pending") String status,@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="0") int offset){
        if(!(Set.of("all","attention").contains(reason)||FinanceReviewRules.LABELS.containsKey(reason))||!Set.of("all","pending","deferred","reviewed").contains(status)||q.length()>200||offset<0)throw new ApiException(400,"INVALID_REQUEST","核对筛选条件无效。");
        var result=assessedQueue(batch,reason,status,q,false);
        @SuppressWarnings("unchecked") var filtered=(List<Map<String,Object>>)result.get("items");
        int total=filtered.size();
        var page=new LinkedHashMap<>(result);
        page.put("items",filtered.subList(Math.min(offset,total),(int)Math.min((long)offset+50,total)));
        page.put("total",total);
        return page;
    }
    private Map<String,Object> assessedQueue(UUID batch,String reason,String status,String q,boolean includeEvidence){
        commands.one("SELECT id FROM finance_batches WHERE id=?",batch);
        var counts=new LinkedHashMap<String,Integer>();FinanceReviewRules.LABELS.keySet().forEach(k->counts.put(k,0));
        var states=new LinkedHashMap<String,Integer>();for(String s:List.of("pending","deferred","reviewed"))states.put(s,0);
        int attention=0,pendingAttention=0;var filtered=new ArrayList<Map<String,Object>>();
        var records=db.queryForList("SELECT g.*,r.status AS review_status,r.notes AS review_notes,r.revision AS review_revision,r.rule_version FROM finance_groups g LEFT JOIN finance_reviews r ON r.id=g.id WHERE g.batch_id=? ORDER BY g.last_time DESC,g.id",batch);
        for(var row:records){
            var payload=commands.decode(row.get("payload").toString());var observations=(List<?>)payload.get("observations");
            var reasons=FinanceReviewRules.assess(observations);var codes=new HashSet<String>();for(var item:reasons){String code=item.get("code").toString();codes.add(code);counts.compute(code,(k,v)->v+1);}
            boolean needs=codes.stream().anyMatch(c->!c.equals("repeated"));if(needs)attention++;
            String state=row.get("review_status")==null?"pending":row.get("review_status").toString();
            boolean stale=row.get("rule_version")!=null&&((Number)row.get("rule_version")).intValue()!=FinanceReviewRules.VERSION;
            if(stale)state="pending";
            states.compute(state,(k,v)->v+1);if(needs&&state.equals("pending"))pendingAttention++;
            if(!status.equals("all")&&!status.equals(state))continue;
            if(reason.equals("attention")&&!needs||!Set.of("all","attention").contains(reason)&&!codes.contains(reason))continue;
            String query=q.toLowerCase(Locale.ROOT);
            if(!row.get("search_text").toString().toLowerCase(Locale.ROOT).contains(query)
                &&!Objects.toString(row.get("review_notes"),"").toLowerCase(Locale.ROOT).contains(query))continue;
            var item=new LinkedHashMap<String,Object>();for(String key:List.of("id","batch_id","platform","last_time","observation_count"))item.put(key,row.get(key).toString());
            item.put("parties",payload.get("parties"));item.put("reasons",reasons);item.put("review_status",state);item.put("review_notes",Objects.toString(row.get("review_notes"),""));item.put("review_stale",stale);
            if(includeEvidence){item.put("evidence_payload",row.get("payload"));item.put("review_revision",row.get("review_revision"));item.put("review_rule_version",row.get("rule_version"));item.put("current_rule_version",FinanceReviewRules.VERSION);}
            var amounts=new TreeSet<String>();for(Object o:observations)amounts.add(((Map<?,?>)((Map<?,?>)o).get("normalized")).get("amount").toString());item.put("amounts",amounts);item.put("direction",row.get("direction"));
            filtered.add(item);
        }
        return Map.of("items",filtered,"summary",Map.of("groups",records.size(),"attention",attention,"pending_attention",pendingAttention,"states",states),"reason_counts",counts,"rule_version",FinanceReviewRules.VERSION);
    }
    /** Complete queue using the same effective review status and attention rules as the finance screen. */
    public List<Map<String,Object>> pendingAttention(UUID batch){
        @SuppressWarnings("unchecked") var items=(List<Map<String,Object>>)assessedQueue(batch,"attention","pending","",true).get("items");
        return items;
    }
    @GetMapping("/groups/{id}/review") @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> review(@PathVariable UUID id){
        var group=commands.one("SELECT payload FROM finance_groups WHERE id=?",id);var reviews=db.queryForList("SELECT * FROM finance_reviews WHERE id=?",id);
        List<?> observations=(List<?>)commands.decode(group.get("payload").toString()).get("observations");
        var result=new LinkedHashMap<String,Object>();result.put("item",reviews.isEmpty()?null:CommandBus.normalize(reviews.get(0)));result.put("reasons",FinanceReviewRules.assess(observations));result.put("refund_evidence",FinanceRefundEvidence.of(observations));result.put("rule_version",FinanceReviewRules.VERSION);return result;
    }
    @PutMapping("/groups/{id}/review") Map<String,Object> save(@PathVariable UUID id,@Valid @RequestBody ReviewInput input,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestHeader(value="If-Match",required=false) String revision){
        if(!input.status().equals("pending")&&input.notes().isBlank())throw new ApiException(400,"INVALID_REQUEST","请留下核对依据或暂缓原因，便于之后继续处理。");
        return commands.execute(key,"finance.review/"+id,input,revision,()->{
            commands.one("SELECT id FROM finance_groups WHERE id=?",id);var existing=db.queryForList("SELECT * FROM finance_reviews WHERE id=?",id);
            if(existing.isEmpty()){
                if(revision==null)throw new ApiException(428,"PRECONDITION_REQUIRED","需要核对记录版本。");
                if(!revision.equals("\"0\""))throw new ApiException(412,"REVISION_MISMATCH","核对记录不存在，请重新打开。");
                db.update("INSERT INTO finance_reviews(id,status,notes,rule_version) VALUES(?,?,?,?)",id,input.status(),input.notes().strip(),FinanceReviewRules.VERSION);
            }else{
                if("\"0\"".equals(revision))throw new ApiException(412,"REVISION_MISMATCH","核对记录已在其他页面创建，请重新读取后比较。",Map.of("current",CommandBus.normalize(existing.get(0))));
                commands.expect(revision,existing.get(0));db.update("UPDATE finance_reviews SET status=?,notes=?,rule_version=?,revision=revision+1,updated_at=now() WHERE id=?",input.status(),input.notes().strip(),FinanceReviewRules.VERSION,id);
            }
            return commands.record("finance_review",commands.one("SELECT * FROM finance_reviews WHERE id=?",id),"updated",key);
        });
    }
}
