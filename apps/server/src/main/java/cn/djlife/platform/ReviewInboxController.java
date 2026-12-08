package cn.djlife.platform;

import cn.djlife.candidate.CandidateController;
import cn.djlife.finance.FinanceReviewController;
import cn.djlife.memory.MemoryContextService;
import cn.djlife.understanding.RecordUnderstandingService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.time.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Cross-domain attention decisions, kept separate from the underlying reviews. */
@RestController @RequestMapping("/api/v1/review-inbox")
public class ReviewInboxController {
    private static final int LIMIT=30;
    private final JdbcTemplate db;
    private final CandidateController candidates;
    private final FinanceReviewController finance;
    private final MemoryContextService memory;
    private final CommandBus commands;
    private final RecordUnderstandingService understanding;
    private static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");

    public ReviewInboxController(JdbcTemplate db,CandidateController candidates,
                                 FinanceReviewController finance,MemoryContextService memory,CommandBus commands,RecordUnderstandingService understanding){
        this.db=db;this.candidates=candidates;this.finance=finance;this.memory=memory;this.commands=commands;this.understanding=understanding;
    }

    @GetMapping @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> list(@RequestParam(defaultValue="all") String kind,
                                   @RequestParam(defaultValue="0") int offset,
                                   @RequestParam(required=false) UUID batch,
                                   @RequestParam(defaultValue="open") String state){
        return listInternal(kind,offset,batch,state,false);
    }
    private Map<String,Object> listInternal(String kind,int offset,UUID batch,String state,boolean includeInternal){
        if(!Set.of("all","collection","finance","memory","understanding").contains(kind)||offset<0||!Set.of("open","snoozed","dismissed").contains(state))
            throw new ApiException(400,"INVALID_REQUEST","待处理筛选条件无效。");
        UUID selected=batch;
        if(selected==null){
            var latest=db.queryForList("SELECT id FROM finance_batches ORDER BY created_at DESC,id DESC LIMIT 1",UUID.class);
            if(!latest.isEmpty())selected=latest.get(0);
        }else if(db.queryForList("SELECT id FROM finance_batches WHERE id=?",UUID.class,selected).isEmpty())
            throw new ApiException(404,"NOT_FOUND","账单批次不存在。");

        var collectionItems=new ArrayList<Map<String,Object>>();
        for(var row:candidates.pendingForInbox()){
            var item=base("collection",row.get("id"),row.get("suggested_title"),row.get("quote"),
                date(row.get("suggested_date")),Boolean.TRUE.equals(row.get("stale")),
                Boolean.TRUE.equals(row.get("stale"))?"来源已改变或不可用，请先核对原文。":"待确认是否登记为藏品。");
            item.put("_evidence",evidence(row,"revision","status","source_type","source_id","source_revision","quote","classification","suggested_title","suggested_date","source_current_revision","source_present","source_deleted_at","source_content_hash"));
            collectionItems.add(item);
        }

        var financeItems=new ArrayList<Map<String,Object>>();
        if(selected!=null)for(var row:finance.pendingAttention(selected)){
            @SuppressWarnings("unchecked") var reasons=(List<Map<String,Object>>)row.get("reasons");
            var labels=reasons.stream().filter(r->!"repeated".equals(r.get("code")))
                .map(r->Objects.toString(r.get("label"))).toList();
            String parties=joinValues(row.get("parties"));
            String title=parties.isBlank()?"待核对账单记录":parties;
            boolean stale=Boolean.TRUE.equals(row.get("review_stale"));
            String platform="wechat".equals(row.get("platform"))?"微信":"alipay".equals(row.get("platform"))?"支付宝":Objects.toString(row.get("platform"),"账单");
            String detail=platform+" · "+Objects.toString(row.get("direction"),"")+" · "+joinValues(row.get("amounts"));
            var item=base("finance",row.get("id"),title,
                detail,date(row.get("last_time")),stale,
                stale?"核对规则已更新，请重新审核；"+String.join("、",labels):String.join("、",labels));
            item.put("_evidence",evidence(row,"batch_id","evidence_payload","review_revision","review_status","review_rule_version","current_rule_version"));
            item.put("batch_id",selected.toString());financeItems.add(item);
        }

        var memoryItems=new ArrayList<Map<String,Object>>();
        for(var row:memory.needsReview()){
            String claim=Objects.toString(row.get("claim"),"");
            String sourceState=Objects.toString(row.get("source_review_state"),"missing");
            var item=base("memory",row.get("id"),claim,Objects.toString(row.get("source_title"),"来源不可用"),
                date(row.get("source_date")),true,memoryReason(sourceState));
            item.put("_evidence",evidence(row,"revision","status","claim","kind","source_type","source_id","source_revision","source_current_revision","source_deleted_at","upstream_revision","upstream_deleted","upstream_current_revision","source_review_state","primary_source_review_state","evidence_summary","context_source_reference"));
            memoryItems.add(item);
        }

        var understandingItems=understandingItems();
        var every=new ArrayList<Map<String,Object>>();every.addAll(collectionItems);every.addAll(financeItems);every.addAll(memoryItems);every.addAll(understandingItems);
        annotateAttention(every);
        var stateCounts=new LinkedHashMap<String,Integer>();for(String st:List.of("open","snoozed","dismissed"))stateCounts.put(st,0);
        var counts=new LinkedHashMap<String,Integer>();for(String k:List.of("collection","finance","memory","understanding"))counts.put(k,0);
        for(var item:every){String actual=item.get("attention_state").toString();stateCounts.compute(actual,(k,v)->v+1);if(actual.equals(state))counts.compute(item.get("kind").toString(),(k,v)->v+1);}
        var all=new ArrayList<Map<String,Object>>();
        for(var item:every)if(item.get("attention_state").equals(state)&&(kind.equals("all")||kind.equals(item.get("kind"))))all.add(item);
        all.sort(Comparator.<Map<String,Object>,Boolean>comparing(i->Boolean.TRUE.equals(i.get("stale"))).reversed()
            .thenComparing(i->Objects.toString(i.get("date"),""),Comparator.reverseOrder())
            .thenComparing(i->i.get("kind").toString()).thenComparing(i->i.get("id").toString()));
        int total=all.size();
        var result=new LinkedHashMap<String,Object>();
        var page=new ArrayList<Map<String,Object>>();
        for(var item:all.subList(Math.min(offset,total),(int)Math.min((long)offset+LIMIT,total))){
            var visible=new LinkedHashMap<>(item);visible.remove("_evidence");page.add(visible);
        }
        result.put("items",page);
        result.put("total",total);result.put("counts",counts);
        result.put("state_counts",stateCounts);
        result.put("batch_id",selected==null?null:selected.toString());result.put("limit",LIMIT);
        if(includeInternal)result.put("_all",every);
        return result;
    }

    private List<Map<String,Object>> understandingItems(){
        var understandingItems=new ArrayList<Map<String,Object>>();
        for(var row:understanding.inbox()) {
            String quote=Objects.toString(row.get("quote"),"");
            boolean stale=!Objects.equals(row.get("source_revision"),row.get("source_current_revision"));
            var item=base("understanding",row.get("id"),ReviewSourceGroups.prefix(quote,80),quote,date(row.get("date")),stale,Objects.toString(row.get("reason"),"正文理解建议，待你确认后登记。"));
            for(String field:List.of("source_type","source_id","source_revision","purpose","job_id","candidate_kind","claim","basis","chunk_id","chunk_index","chunk_attempt","target","quote_start","quote_end","optional_task","task_conversion"))item.put(field,row.get(field));
            if("memory".equals(row.get("candidate_kind")))item.put("memory_kind",row.get("kind"));
            item.put("candidate_revision",row.get("revision"));item.put("confirmable",row.get("confirmable"));item.put("classification",row.get("classification"));
            item.put("_evidence",evidence(row,"revision","status","source_type","source_id","source_revision","source_current_revision","quote","classification","proposal","existing_targets","candidate_kind","claim","kind","basis","source_hash","target"));
            var locator=new LinkedHashMap<String,Object>();for(String field:List.of("source_type","source_id","purpose","job_id"))locator.put(field,row.get(field));locator.put("source_date",date(row.get("date")));item.put("locator",locator);understandingItems.add(item);
        }
        return understandingItems;
    }

    private void annotateAttention(List<Map<String,Object>> every){
        var decisions=new HashMap<String,Map<String,Object>>();
        for(var decision:db.queryForList("SELECT * FROM inbox_decisions"))decisions.put(decision.get("kind")+":"+decision.get("target_id"),decision);
        LocalDate today=LocalDate.now(ZONE);
        for(var item:every){
            String key=item.get("kind")+":"+item.get("id");var decision=decisions.get(key);
            String fingerprint=(String)item.get("_evidence");
            boolean changed=decision!=null&&!fingerprint.equals(decision.get("evidence_token"));
            LocalDate until=decision==null||decision.get("snoozed_until")==null?null:LocalDate.parse(decision.get("snoozed_until").toString());
            boolean expired=until!=null&&!until.isAfter(today);
            String actual=decision==null||changed||expired||"restore".equals(decision.get("decision"))?"open":
                "snooze".equals(decision.get("decision"))?"snoozed":"dismissed";
            item.put("attention_state",actual);item.put("snoozed_until",actual.equals("snoozed")?until.toString():null);
            item.put("resurfaced",changed||expired);
            item.put("review_token",hash(fingerprint+":"+(decision==null?0:decision.get("revision"))));
        }
    }

    @GetMapping("/sources") @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> sources(@RequestParam(defaultValue="open") String state,
                                     @RequestParam(defaultValue="0") int offset,
                                     @RequestParam(defaultValue="20") int limit,
                                     @RequestParam(required=false) String as_of){
        if(!Set.of("open","snoozed","dismissed").contains(state)||offset<0||limit<1||limit>50||as_of!=null&&!as_of.matches("[a-f0-9]{64}"))
            throw new ApiException(400,"INVALID_REQUEST","原记录筛选或分页条件无效。");
        var items=understandingItems();annotateAttention(items);
        return ReviewSourceGroups.page(items,state,offset,limit,as_of,
            (type,id)->understanding.inboxSource(type,UUID.fromString(id)),value->hash(commands.encode(value)));
    }

    @GetMapping("/progress") @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> progress(@RequestParam(defaultValue="needs_action") String filter,
                                      @RequestParam(defaultValue="0") int offset,
                                      @RequestParam(defaultValue="20") int limit,
                                      @RequestParam(required=false) String as_of){
        if(!Set.of("needs_action","active","completed","all").contains(filter)||offset<0||limit<1||limit>50||as_of!=null&&!as_of.matches("[a-f0-9]{64}"))
            throw new ApiException(400,"INVALID_REQUEST","整理进度筛选或分页条件无效。");
        var candidates=understandingItems();annotateAttention(candidates);
        return ReviewProgress.page(understanding.progressJobs(),candidates,filter,offset,limit,as_of,value->hash(commands.encode(value)));
    }

    record DecisionItem(String kind,UUID id,String review_token){}
    record DecisionInput(List<DecisionItem> items,String action,LocalDate until,UUID batch){}

    @PostMapping("/decisions")
    public Map<String,Object> decide(@RequestBody DecisionInput input,@RequestHeader(value="Idempotency-Key",required=false) String key){
        if(input==null||input.items()==null||input.items().isEmpty()||input.items().size()>LIMIT||
            input.action()==null||!Set.of("snooze","dismiss","restore").contains(input.action()))
            throw new ApiException(400,"INVALID_REQUEST","请选择 1 至 30 条记录与有效操作。");
        var distinct=new HashSet<String>();
        for(var i:input.items())if(i==null||i.id()==null||i.kind()==null||!Set.of("collection","finance","memory","understanding").contains(i.kind())||
            i.review_token()==null||!i.review_token().matches("[a-f0-9]{64}")||!distinct.add(i.kind()+":"+i.id()))
            throw new ApiException(400,"INVALID_REQUEST","待处理项或核对令牌无效，或包含重复项。");
        LocalDate today=LocalDate.now(ZONE);
        if(input.action().equals("snooze")?(input.until()==null||!input.until().isAfter(today)||input.until().isAfter(today.plusYears(1))):input.until()!=null)
            throw new ApiException(400,"INVALID_REQUEST","暂缓日期须晚于今天且不超过一年；其他操作不填写日期。");
        return commands.execute(key,"review-inbox.decisions",input,null,()->{
            var sorted=new ArrayList<>(input.items());sorted.sort(Comparator.comparing((DecisionItem i)->i.kind()).thenComparing(i->i.id().toString()));
            for(var i:sorted)lockEvidence(i);
            @SuppressWarnings("unchecked") var current=(List<Map<String,Object>>)listInternal("all",0,input.batch(),"open",true).get("_all");
            // The list endpoint pages after deriving all states; use the same single aggregate for validation.
            return applyDecisions(input,key,current);
        });
    }

    private Map<String,Object> applyDecisions(DecisionInput input,String key,List<Map<String,Object>> current){
        var byKey=new HashMap<String,Map<String,Object>>();for(var item:current)byKey.put(item.get("kind")+":"+item.get("id"),item);
        for(var i:input.items()){
            var item=byKey.get(i.kind()+":"+i.id());
            if(item==null||!i.review_token().equals(item.get("review_token")))
                throw new ApiException(412,"REVIEW_INBOX_CHANGED","待处理依据或状态已变化，请刷新列表后重试；本次未保存任何项。");
            if(input.batch()!=null&&i.kind().equals("finance")&&!input.batch().toString().equals(item.get("batch_id")))
                throw new ApiException(412,"REVIEW_INBOX_CHANGED","账单批次已变化，请刷新后重试；本次未保存任何项。");
        }
        var changed=new ArrayList<Map<String,Object>>();
        for(var i:input.items()){
            var item=byKey.get(i.kind()+":"+i.id());
            String fp=(String)item.get("_evidence");
            var prior=db.queryForList("SELECT * FROM inbox_decisions WHERE kind=? AND target_id=?",i.kind(),i.id());
            UUID decisionId;
            if(prior.isEmpty()){
                decisionId=UUID.randomUUID();
                db.update("INSERT INTO inbox_decisions(id,kind,target_id,decision,snoozed_until,evidence_token) VALUES(?,?,?,?,?,?)",decisionId,i.kind(),i.id(),input.action(),input.until(),fp);
            }else{
                decisionId=(UUID)prior.get(0).get("id");
                db.update("UPDATE inbox_decisions SET decision=?,snoozed_until=?,evidence_token=?,revision=revision+1,updated_at=now() WHERE id=?",input.action(),input.until(),fp,decisionId);
            }
            commands.record("inbox_decision",commands.one("SELECT * FROM inbox_decisions WHERE id=?",decisionId),input.action(),key);
            var result=new LinkedHashMap<String,Object>();result.put("kind",i.kind());result.put("id",i.id().toString());
            result.put("attention_state",input.action().equals("restore")?"open":input.action().equals("snooze")?"snoozed":"dismissed");
            result.put("snoozed_until",input.until()==null?null:input.until().toString());changed.add(result);
        }
        var response=new LinkedHashMap<String,Object>();response.put("items",changed);response.put("changed",changed.size());return response;
    }

    private void lockEvidence(DecisionItem i){
        String table=switch(i.kind()){case "collection"->"record_candidates";case "finance"->"finance_groups";case "understanding"->"understanding_candidates";default->"memory_items";};
        var rows=db.queryForList("SELECT * FROM "+table+" WHERE id=? FOR UPDATE",i.id());
        if(rows.isEmpty() && i.kind().equals("understanding"))rows=db.queryForList("SELECT * FROM memory_understanding_candidates WHERE id=? FOR UPDATE",i.id());
        if(rows.isEmpty() && i.kind().equals("understanding"))rows=db.queryForList("SELECT * FROM understanding_associations WHERE id=? FOR UPDATE",i.id());
        if(rows.isEmpty())return;
        var row=rows.get(0);String type=Objects.toString(row.get("source_type"),"");Object source=row.get("source_id");
        if(i.kind().equals("finance")){
            db.queryForList("SELECT id FROM finance_batches WHERE id=? FOR SHARE",row.get("batch_id"));
            db.queryForList("SELECT id FROM finance_reviews WHERE id=? FOR SHARE",i.id());
        }else if(source!=null){
            String sourceTable=switch(type){case "source"->"source_documents";case "capture"->"captures";case "daily_event"->"daily_events";case "journal"->"journals";default->null;};
            if(sourceTable!=null){
                var sources=db.queryForList("SELECT * FROM "+sourceTable+" WHERE id=? FOR SHARE",source);
                if(type.equals("daily_event")&&!sources.isEmpty()&&sources.get(0).get("source_capture_id")!=null)
                    db.queryForList("SELECT id FROM captures WHERE id=? FOR SHARE",sources.get(0).get("source_capture_id"));
            }
        }
    }

    @GetMapping("/history") @Transactional(readOnly=true)
    public Map<String,Object> history(@RequestParam String kind,@RequestParam UUID id){
        if(!Set.of("collection","finance","memory","understanding").contains(kind))throw new ApiException(400,"INVALID_REQUEST","待处理类型无效。");
        var rows=db.queryForList("SELECT r.revision,r.created_at,c.action,r.snapshot FROM inbox_decisions d JOIN revisions r ON r.object_type='inbox_decision' AND r.object_id=d.id LEFT JOIN changes c ON c.object_type='inbox_decision' AND c.object_id=d.id AND c.revision=r.revision WHERE d.kind=? AND d.target_id=? ORDER BY r.revision DESC LIMIT 50",kind,id);
        var items=new ArrayList<Map<String,Object>>();
        for(var row:rows){var item=CommandBus.normalize(row);item.put("snapshot",commands.decode((String)item.get("snapshot")));items.add(item);}
        return Map.of("items",items,"total",items.size(),"limit",50);
    }

    private String evidence(Map<String,Object> row,String... fields){
        var values=new ArrayList<Object>();for(String field:fields)values.add(Objects.toString(row.get(field),"<null>"));
        return hash(commands.encode(values));
    }
    private static String hash(String content){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception e){throw new IllegalStateException(e);}
    }

    private static Map<String,Object> base(String kind,Object id,Object title,Object detail,
                                            String date,boolean stale,String reason){
        var item=new LinkedHashMap<String,Object>();
        item.put("kind",kind);item.put("id",Objects.toString(id));
        item.put("title",Objects.toString(title,""));item.put("detail",Objects.toString(detail,""));
        item.put("date",date);item.put("stale",stale);item.put("reason",reason);
        return item;
    }
    private static String date(Object value){
        if(value==null)return null;
        String text=value.toString();return text.length()>=10?text.substring(0,10):null;
    }
    private static String joinValues(Object value){
        if(value instanceof Collection<?> values)return String.join("、",values.stream().map(Objects::toString).toList());
        return Objects.toString(value,"");
    }
    private static String memoryReason(String state){
        return switch(state){
            case "changed"->"来源内容已变更，请核对记忆。";
            case "deleted"->"来源已删除，请核对记忆。";
            case "upstream_changed"->"上游记录已变更，请核对记忆。";
            default->"来源不可用，请核对记忆。";
        };
    }
}
