package cn.djlife.candidate;

import cn.djlife.platform.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;

@RestController @RequestMapping("/api/v1/candidates")
public class CandidateController {
    record ExtractInput(@NotNull @Pattern(regexp="source|capture") String source_type,@NotNull UUID source_id,@Min(1) long source_revision){}
    record AcceptInput(@NotBlank @Size(max=200) String title,@NotNull @Pattern(regexp="device|box|game|photo|ticket|trip|other") String kind,
        @NotNull @Size(max=10000) String notes,LocalDate occurred_on,@DecimalMin("0") @Digits(integer=12,fraction=2) BigDecimal amount,
        UUID project_id,@NotNull @AssertTrue Boolean confirmed_purchase){}
    private final JdbcTemplate db;private final CommandBus commands;
    public CandidateController(JdbcTemplate db,CommandBus commands){this.db=db;this.commands=commands;}
    private Map<String,Object> item(UUID id){return commands.one("SELECT * FROM record_candidates WHERE id=?",id);}
    private Map<String,Object> source(String type,UUID id){
        if(type.equals("source"))return commands.one("SELECT id,revision,body AS text,document_date AS date,present AS available FROM source_documents WHERE id=?",id);
        if(type.equals("capture"))return commands.one("SELECT id,revision,content AS text,(created_at AT TIME ZONE 'Asia/Shanghai')::date AS date,deleted_at IS NULL AS available FROM captures WHERE id=?",id);
        throw new ApiException(400,"INVALID_REQUEST","来源类型无效。");
    }
    private void available(Map<String,Object> s,long revision){if(!Boolean.TRUE.equals(s.get("available"))||((Number)s.get("revision")).longValue()!=revision)throw new ApiException(409,"SOURCE_CHANGED","来源已修改或移除。请重新整理当前版本；已填内容仍保留。");}
    @GetMapping("/sources") Map<String,Object> sources(@RequestParam(defaultValue="") String q){
        if(q.length()>200)throw new ApiException(400,"INVALID_REQUEST","搜索内容过长。");
        String sql="SELECT * FROM (SELECT 'source' AS type,id,revision,title,document_date AS date,updated_at FROM source_documents WHERE present AND length(btrim(body))>0 AND position(lower(?) in lower(title||' '||body))>0 UNION ALL SELECT 'capture',id,revision,left(content,80),(created_at AT TIME ZONE 'Asia/Shanghai')::date,updated_at FROM captures WHERE deleted_at IS NULL AND position(lower(?) in lower(content))>0) s ORDER BY updated_at DESC,id LIMIT 100";
        return Map.of("items",db.queryForList(sql,q,q).stream().map(CommandBus::normalize).toList(),"limit",100);
    }
    @PostMapping("/extract") Map<String,Object> extract(@Valid @RequestBody ExtractInput input,@RequestHeader(value="Idempotency-Key",required=false) String key){
        return commands.execute(key,"candidate.extract",input,null,()->{
            var s=source(input.source_type(),input.source_id());available(s,input.source_revision());
            var suggestions=RuleExtractor.extract((String)s.get("text"));int created=0;
            for(var p:suggestions){
                UUID id=UUID.randomUUID();LocalDate date=s.get("date")==null||p.relativeDate()?null:LocalDate.parse(s.get("date").toString());
                int added=db.update("INSERT INTO record_candidates(id,source_type,source_id,source_revision,quote_start,quote_end,quote,classification,suggested_title,suggested_amount,suggested_date,extractor_version) VALUES(?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(source_type,source_id,source_revision,quote_start,extractor_version) DO NOTHING",id,input.source_type(),input.source_id(),input.source_revision(),p.start(),p.end(),p.quote(),p.classification(),p.title(),p.amount(),date,RuleExtractor.VERSION);
                if(added==1){commands.record("candidate",item(id),"suggested",key);created++;}
            }
            return new LinkedHashMap<>(Map.of("created",created,"matched",suggestions.size(),"limit",200,"extractor",RuleExtractor.VERSION));
        });
    }
    @GetMapping @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> list(@RequestParam(defaultValue="pending") String status,@RequestParam(defaultValue="0") int offset){
        if(!Set.of("pending","accepted","dismissed","all").contains(status)||offset<0)throw new ApiException(400,"INVALID_REQUEST","筛选条件无效。");
        String where=status.equals("all")?"true":"c.status='"+status+"'";
        return Map.of("items",db.queryForList("SELECT "+READ_FIELDS+READ_FROM+" WHERE "+where+" ORDER BY c.created_at DESC,c.id LIMIT 50 OFFSET ?",offset).stream().map(CommandBus::normalize).toList(),"total",db.queryForObject("SELECT count(*) FROM record_candidates c WHERE "+where,Long.class));
    }
    private static final String READ_FROM=" FROM record_candidates c LEFT JOIN source_documents s ON c.source_type='source' AND c.source_id=s.id LEFT JOIN captures p ON c.source_type='capture' AND c.source_id=p.id LEFT JOIN collections a ON a.id=c.accepted_collection_id";
    private static final String READ_FIELDS="c.*,COALESCE(s.title,left(p.content,80),'来源不可用') AS source_title,CASE WHEN c.source_type='source' THEN s.id IS NULL OR NOT s.present OR s.revision<>c.source_revision ELSE p.id IS NULL OR p.deleted_at IS NOT NULL OR p.revision<>c.source_revision END AS stale,COALESCE(s.revision,p.revision) AS source_current_revision,s.present AS source_present,p.deleted_at AS source_deleted_at,s.content_hash AS source_content_hash,a.title AS accepted_title,a.deleted_at AS accepted_deleted_at";
    public List<Map<String,Object>> pendingForInbox(){
        return db.queryForList("SELECT "+READ_FIELDS+READ_FROM+" WHERE c.status='pending' ORDER BY c.created_at DESC,c.id")
            .stream().map(CommandBus::normalize).toList();
    }
    @GetMapping("/{id}") @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> get(@PathVariable UUID id){
        var rows=db.queryForList("SELECT "+READ_FIELDS+READ_FROM+" WHERE c.id=?",id);
        if(rows.isEmpty())throw new ApiException(404,"NOT_FOUND","候选记录不存在。");
        return Map.of("item",CommandBus.normalize(rows.get(0)));
    }
    @PostMapping("/{id}/accept") Map<String,Object> accept(@PathVariable UUID id,@Valid @RequestBody AcceptInput input,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestHeader(value="If-Match",required=false) String revision){
        return commands.execute(key,"candidate.accept/"+id,input,revision,()->{
            var candidate=item(id);commands.expect(revision,candidate);
            if(!candidate.get("status").equals("pending"))throw new ApiException(409,"ALREADY_REVIEWED","这条候选已处理，请查看处理记录。");
            String type=candidate.get("source_type").toString();UUID sourceId=UUID.fromString(candidate.get("source_id").toString());var s=source(type,sourceId);available(s,((Number)candidate.get("source_revision")).longValue());
            String text=s.get("text").toString();int start=((Number)candidate.get("quote_start")).intValue(),end=((Number)candidate.get("quote_end")).intValue();
            if(start<0||end>text.length()||start>end||!text.substring(start,end).equals(candidate.get("quote")))throw new ApiException(409,"SOURCE_CHANGED","证据片段不匹配，请重新整理。");
            if(input.project_id()!=null)commands.one("SELECT id FROM projects WHERE id=?",input.project_id());
            // A changed source can suggest the same occurrence again. Link reviewers to the existing record instead of duplicating it.
            var previous=db.queryForList("SELECT a.id,a.title FROM record_candidates c JOIN collections a ON a.id=c.accepted_collection_id WHERE c.source_type=? AND c.source_id=? AND c.quote=?",type,sourceId,candidate.get("quote"));
            if(!previous.isEmpty())throw new ApiException(409,"ALREADY_REGISTERED","同一来源片段已有登记（可能在回收站），请到藏品页修改或恢复。",Map.of("existing",CommandBus.normalize(previous.get(0))));
            UUID collectionId=UUID.randomUUID();
            db.update("INSERT INTO collections(id,title,kind,notes,occurred_on,amount,project_id,source_document_id) VALUES(?,?,?,?,?,?,?,?)",collectionId,input.title().strip(),input.kind(),input.notes(),input.occurred_on(),input.amount(),input.project_id(),type.equals("source")?sourceId:null);
            commands.record("collection",commands.one("SELECT * FROM collections WHERE id=?",collectionId),"created_from_candidate",key);
            db.update("UPDATE record_candidates SET status='accepted',accepted_collection_id=?,revision=revision+1,updated_at=now() WHERE id=?",collectionId,id);
            return commands.record("candidate",item(id),"accepted",key);
        });
    }
    @PostMapping("/{id}/{action:dismiss|reopen}") Map<String,Object> review(@PathVariable UUID id,@PathVariable String action,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestHeader(value="If-Match",required=false) String revision){
        return commands.execute(key,"candidate."+action+"/"+id,Map.of(),revision,()->{
            var c=item(id);commands.expect(revision,c);String expected=action.equals("dismiss")?"pending":"dismissed";
            if(!c.get("status").equals(expected))throw new ApiException(409,"ALREADY_REVIEWED","状态已改变。已登记内容请到藏品页编辑或移入回收站。");
            db.update("UPDATE record_candidates SET status=?,revision=revision+1,updated_at=now() WHERE id=?",action.equals("dismiss")?"dismissed":"pending",id);
            return commands.record("candidate",item(id),action,key);
        });
    }
}
