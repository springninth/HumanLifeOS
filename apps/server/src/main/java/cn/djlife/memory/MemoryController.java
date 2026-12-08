package cn.djlife.memory;

import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.*;

/** Human curated, evidence-linked memories. No model inference is performed here. */
@RestController
@RequestMapping("/api/v1/memories")
public class MemoryController {
    record Input(@NotBlank @Size(max=2000) String claim, @NotBlank String kind,
                 @NotBlank String source_type, @NotNull UUID source_id,
                 Long expected_source_revision) {}

    private static final Set<String> KINDS=Set.of("fact","experience","preference");
    private static final Set<String> SOURCES=Set.of("daily_event","capture","journal","source");
    private static final String FIELDS=MemoryContextService.FIELDS;
    private static final String FROM=MemoryContextService.FROM;

    private final JdbcTemplate db;
    private final CommandBus commands;
    private final MemoryContextService contextService; private final MemoryFacts facts;
    public MemoryController(JdbcTemplate db,CommandBus commands,MemoryContextService contextService,MemoryFacts facts){
        this.db=db;this.commands=commands;this.contextService=contextService;this.facts=facts;
    }

    private Map<String,Object> item(UUID id){return facts.item(id);}
    private List<Map<String,Object>> items(String sql,Object... args){
        return db.queryForList(sql,args).stream().map(CommandBus::normalize).map(facts.evidence()::decorate).map(MemoryChronology::decorate).toList();
    }
    private String claim(String text){return MemoryFacts.claim(text);}
    private long sourceRevision(Input input){return facts.sourceRevision(input.kind(),input.source_type(),input.source_id(),input.expected_source_revision());}


    /**
     * Full memory-document reading window. Existing callers still receive items with the
     * original 100-row default; document readers can page and query the canonical records.
     */
    @GetMapping
    Map<String,Object> list(@RequestParam(defaultValue="") String q,
                            @RequestParam(defaultValue="false") boolean include_retired,
                            @RequestParam(defaultValue="") String status,
                            @RequestParam(defaultValue="") String kind,
                            @RequestParam(defaultValue="false") boolean review_only,
                            @RequestParam(defaultValue="false") boolean historical_topics,
                            @RequestParam(defaultValue="0") int offset,
                            @RequestParam(defaultValue="100") int limit){
        String state=status.isBlank()?(include_retired?"all":"active"):status;
        if(q.length()>200||offset<0||offset>1_000_000_000||limit<1||limit>100||
            !Set.of("all","active","retired").contains(state)||
            !(kind.isBlank()||KINDS.contains(kind)))
            throw new ApiException(400,"INVALID_REQUEST","认识查询条件或分页范围无效。");

        StringBuilder where=new StringBuilder(" WHERE true");
        var args=new ArrayList<Object>();
        if(!state.equals("all")){where.append(" AND m.status=?");args.add(state);}
        if(!kind.isBlank()){where.append(" AND m.kind=?");args.add(kind);}
        if(historical_topics)where.append(" AND m.automation->>'temporal_scope'='historical_topic'");
        String term=q.strip();
        if(!term.isEmpty()){
            where.append(" AND (position(lower(?) in lower(m.claim))>0")
                .append(" OR position(lower(?) in lower(coalesce(s.source_title,'')))>0")
                .append(" OR position(lower(?) in lower(coalesce(m.evidence_quote,'')))>0)");
            args.add(term);args.add(term);args.add(term);
        }

        String order=MemoryChronology.ORDER;
        if(review_only){
            // Supplementary evidence review state is evaluated by MemoryEvidence, not a
            // duplicated SQL approximation. This cost is paid only for the review filter.
            var matches=items("SELECT "+FIELDS+FROM+where+order,args.toArray()).stream()
                .filter(row->!"current".equals(row.get("primary_source_review_state"))||
                    !"current".equals(row.get("source_review_state"))||
                    ((Map<?,?>)row.get("evidence_summary")).get("needs_review") instanceof Number needs && needs.intValue()>0||
                    ((Map<?,?>)row.get("evidence_summary")).get("unavailable") instanceof Number unavailable && unavailable.intValue()>0)
                .toList();
            int start=Math.min(offset,matches.size()),end=Math.min(start+limit,matches.size());
            return page(matches.subList(start,end),matches.size(),offset);
        }

        long total=db.queryForObject("SELECT count(*)"+FROM+where,Long.class,args.toArray());
        var pageArgs=new ArrayList<>(args);
        pageArgs.add(limit);pageArgs.add(offset);
        var result=items("SELECT "+FIELDS+FROM+where+order+" LIMIT ? OFFSET ?",pageArgs.toArray());
        var page=page(result,total,offset);
        if(historical_topics){
            var pending=db.queryForList("""
                SELECT t.parent_context->>'memory_topic' AS topic,
                    CASE WHEN t.status='running' THEN 'running'
                         WHEN s.memory_usage_day=(now() AT TIME ZONE 'Asia/Shanghai')::date
                              AND s.memory_attempts_today>=s.memory_daily_attempt_limit THEN 'waiting_budget'
                         ELSE 'queued' END AS state
                FROM knowledge_answer_turns t CROSS JOIN understanding_settings s
                WHERE t.status IN ('queued','running') AND jsonb_exists(t.parent_context,'automatic_topic')
                    AND s.auto_memory_enabled AND s.history_memory->>'enabled'='true'
                    AND t.parent_context->'automatic_topic'->>'scope_revision'=s.history_scope_revision::text
                ORDER BY t.created_at LIMIT 1
                """);
            page.put("pending_topic",pending.isEmpty()?null:pending.get(0));
        }
        return page;
    }

    private Map<String,Object> page(List<Map<String,Object>> values,long total,int offset){
        long next=(long)offset+values.size();
        var result=new LinkedHashMap<String,Object>();
        result.put("items",values);
        result.put("total",total);
        result.put("has_more",next<total);
        result.put("next_offset",next<total?next:null);
        return result;
    }

    @GetMapping("/{id}") Map<String,Object> get(@PathVariable UUID id){return Map.of("item",MemoryChronology.decorate(item(id)));}

    @GetMapping("/{id}/evidence")
    Map<String,Object> evidence(@PathVariable UUID id,@RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="20") int limit){return facts.evidence().page(item(id),offset,limit);}

    private Map<String,Object> record(UUID id,String action,String key){commands.record("memory_item",facts.snapshot(id),action,key);var result=new LinkedHashMap<String,Object>();result.put("item",item(id));return result;}

    @PostMapping @ResponseStatus(HttpStatus.CREATED)
    Map<String,Object> create(@RequestHeader(value="Idempotency-Key",required=false) String key,
                              @Valid @RequestBody Input input){
        return commands.execute(key,"memory.create",input,null,()->{
            String claim=claim(input.claim());
            long sourceRevision=sourceRevision(input);
            var created=facts.create(claim,input.kind(),input.source_type(),input.source_id(),sourceRevision,null,null,"manual");
            return record(UUID.fromString(created.get("id").toString()),"created",key);
        });
    }

    @PatchMapping("/{id}")
    Map<String,Object> edit(@PathVariable UUID id,
                            @RequestHeader(value="Idempotency-Key",required=false) String key,
                            @RequestHeader(value="If-Match",required=false) String revision,
                            @Valid @RequestBody Input input){
        return commands.execute(key,"memory.edit/"+id,input,revision,()->{
            var current=item(id);
            commands.expect(revision,current);
            if(!"active".equals(current.get("status")))throw new ApiException(409,"MEMORY_RETIRED","已归档记忆不可修改。");
            String claim=claim(input.claim());
            long sourceRevision=sourceRevision(input);
            var edited=facts.edit(id,claim,input.kind(),input.source_type(),input.source_id(),sourceRevision);
            return record(id,"updated",key);
        });
    }

    @PostMapping("/{id}/retire")
    Map<String,Object> retire(@PathVariable UUID id,
                              @RequestHeader(value="Idempotency-Key",required=false) String key,
                              @RequestHeader(value="If-Match",required=false) String revision){
        return commands.execute(key,"memory.retire/"+id,Map.of(),revision,()->{
            var current=item(id);
            commands.expect(revision,current);
            if(!"active".equals(current.get("status")))throw new ApiException(409,"MEMORY_RETIRED","记忆已归档。");
            db.update("UPDATE memory_items SET status='retired',revision=revision+1,updated_at=now() WHERE id=?",id);
            return record(id,"retired",key);
        });
    }

    @GetMapping("/status")
    Map<String,Object> status(){
        var all=items("SELECT "+FIELDS+FROM);
        long active=all.stream().filter(i->"active".equals(i.get("status"))).count();
        long current=all.stream().filter(i->"active".equals(i.get("status")) &&
            "current".equals(i.get("source_review_state"))).count();
        return Map.of("automatic_candidates","record_understanding_explicit","evidence_linked_memory","available", "current_profile","evidence_linked_synthesis",
            "context_export","available", "persisted_context_bundle","not_implemented",
            "counts",Map.of("total",all.size(),"active",active,"current",current,
                "needs_review",active-current,"retired",all.size()-active));
    }

    /** A portable, deterministic snapshot for a user to hand to any model. */
    @GetMapping("/context")
    Map<String,Object> context(@RequestParam(defaultValue="") String q,
                               @RequestParam(defaultValue="1024") int budget_tokens,
                               @RequestParam(defaultValue="20") int limit){
        if(q.length()>200 || budget_tokens<64 || budget_tokens>4096 || limit<1 || limit>50)
            throw new ApiException(400,"INVALID_REQUEST","查询或上下文预算超出范围。");
        var snapshot=contextService.select(q,budget_tokens,limit);
        var result=new LinkedHashMap<String,Object>();
        result.put("format_version",1);
        result.put("query",q);
        result.put("as_of",Instant.now().toString());
        result.put("budget_tokens",budget_tokens);
        result.put("estimated_tokens",snapshot.estimatedTokens());
        result.put("items",snapshot.items());
        result.put("excluded_needs_review",snapshot.excludedNeedsReview());
        result.put("omitted_budget_or_limit",snapshot.omittedBudgetOrLimit());
        result.put("candidate_window_truncated",snapshot.candidateWindowTruncated());
        result.put("selection","active/current only; created_at,id ascending; case-insensitive substring");
        return result;
    }
}
