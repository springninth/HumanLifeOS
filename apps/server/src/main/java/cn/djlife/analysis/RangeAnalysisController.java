package cn.djlife.analysis;

import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/api/v1/range-analyses")
public class RangeAnalysisController {
    record Input(@NotBlank @Size(max=50000) String body,
                 @NotBlank @Size(max=15000) String context_text,
                 @NotBlank @Pattern(regexp="ChatGPT 手动整理|Codex · ChatGPT|API · 兼容通道|Antigravity · Google") String source_label,JsonNode generation_context) {Input(String body,String context_text,String source_label){this(body,context_text,source_label,null);}}
    record DraftInput(@Size(max=1000) String question,Boolean include_history) {}
    private final JdbcTemplate db;
    private final CommandBus commands;
    private final RangeEvidenceService evidence;
    private final CodexDayAnalysisService codex;
    private final AnalysisHistoryRecall history;

    public RangeAnalysisController(JdbcTemplate db,CommandBus commands,RangeEvidenceService evidence,CodexDayAnalysisService codex,AnalysisHistoryRecall history) {
        this.db=db;this.commands=commands;this.evidence=evidence;this.codex=codex;this.history=history;
    }

    @GetMapping("/context")
    Map<String,Object> context(@RequestParam("from") LocalDate from,@RequestParam("to") LocalDate to,
        @RequestParam(name="finance_batch",required=false) UUID batch) { return evidence.build(from,to,batch); }

    @GetMapping
    Map<String,Object> read(@RequestParam("from") LocalDate from,@RequestParam("to") LocalDate to,
        @RequestParam(name="finance_batch",required=false) UUID batch) {
        RangeEvidenceService.check(from,to);
        var rows=find(from,to,batch);
        var result=new LinkedHashMap<String,Object>();
        if(rows.isEmpty()) { result.put("item",null); result.put("possibly_stale",false);result.putAll(history.current(null)); return result; }
        var item=CommandBus.normalize(rows.get(0));
        var current=evidence.build(from,to,batch);
        result.put("item",item);
        Object baseline=item.get("context_hash");if(item.get("generation_context") instanceof JsonNode metadata&&metadata.hasNonNull("base_context_hash"))baseline=metadata.path("base_context_hash").asText();result.put("possibly_stale",!baseline.equals(current.get("context_hash")));result.putAll(history.current(item.get("generation_context")));
        result.put("current_context_hash",current.get("context_hash"));
        return result;
    }

    @PostMapping("/draft")
    Map<String,Object> draft(@RequestParam("from") LocalDate from,@RequestParam("to") LocalDate to,
        @RequestParam(name="finance_batch",required=false) UUID batch,@Valid @RequestBody(required=false) DraftInput input) {
        var current=evidence.build(from,to,batch);
        var result=new LinkedHashMap<>(codex.draftRange(from,to,current.get("context_text").toString(),input==null?null:input.question(),input==null?null:input.include_history(),current.get("context_hash").toString()));
        result.put("context_hash",current.get("context_hash"));
        result.put("omissions",current.get("omissions"));
        return result;
    }

    @PutMapping
    Map<String,Object> save(@RequestParam("from") LocalDate from,@RequestParam("to") LocalDate to,
        @RequestParam(name="finance_batch",required=false) UUID batch,
        @RequestHeader(value="Idempotency-Key",required=false) String key,
        @RequestHeader(value="If-Match",required=false) String revision,
        @Valid @RequestBody Input input) {
        RangeEvidenceService.check(from,to);
        String route="range-analysis.save/"+from+"/"+to+"/"+batch;
        var metadata=history.validate(input.generation_context(),from,to,input.context_text());var payload=new LinkedHashMap<String,Object>();payload.put("body",input.body());payload.put("context_text",input.context_text());payload.put("source_label",input.source_label());if(metadata!=null)payload.put("generation_context",metadata);
        return commands.execute(key,route,payload,revision,()-> {
            var rows=find(from,to,batch);
            UUID id;
            String hash=RangeEvidenceService.hash(input.context_text());
            if(rows.isEmpty()) {
                if(!"\"0\"".equals(revision)) throw new ApiException(revision==null?428:412,
                    revision==null?"PRECONDITION_REQUIRED":"REVISION_MISMATCH","新分析需要基线版本0。");
                id=UUID.randomUUID();
                db.update("INSERT INTO range_analyses(id,from_date,to_date,finance_batch,body,context_text,context_hash,source_label,generation_context) VALUES(?,?,?,?,?,?,?,?,?::jsonb)",
                    id,from,to,batch,input.body(),input.context_text(),hash,input.source_label(),metadata==null?null:commands.encode(metadata));
            } else {
                var current=CommandBus.normalize(rows.get(0));
                if("\"0\"".equals(revision)) throw new ApiException(412,"REVISION_MISMATCH","这段范围已有分析，请刷新后比较。",Map.of("current",current));
                commands.expect(revision,current);
                id=UUID.fromString(current.get("id").toString());
                db.update("UPDATE range_analyses SET body=?,context_text=?,context_hash=?,source_label=?,generation_context=?::jsonb,revision=revision+1,updated_at=now() WHERE id=?",
                    input.body(),input.context_text(),hash,input.source_label(),metadata==null?null:commands.encode(metadata),id);
            }
            return commands.record("range_analysis",commands.one("SELECT * FROM range_analyses WHERE id=?",id),"saved",key);
        });
    }

    private List<Map<String,Object>> find(LocalDate from,LocalDate to,UUID batch) {
        return db.queryForList("SELECT * FROM range_analyses WHERE from_date=? AND to_date=? AND finance_batch IS NOT DISTINCT FROM ?::uuid",from,to,batch);
    }
}
