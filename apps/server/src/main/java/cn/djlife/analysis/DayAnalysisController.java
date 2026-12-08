package cn.djlife.analysis;

import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/day-analyses")
public class DayAnalysisController {
    record Input(@NotBlank @Size(max=50000) String body,
                 @NotNull @Size(max=50000) String context_text,
                 @NotBlank @Pattern(regexp="ChatGPT 手动整理|Codex · ChatGPT|API · 兼容通道|Antigravity · Google") String source_label,JsonNode generation_context) {Input(String body,String context_text,String source_label){this(body,context_text,source_label,null);}}

    private final JdbcTemplate db;
    private final CommandBus commands;
    private final AnalysisHistoryRecall history;

    public DayAnalysisController(JdbcTemplate db, CommandBus commands,AnalysisHistoryRecall history) {
        this.db = db;
        this.commands = commands;this.history=history;
    }

    @GetMapping("/{date}")
    Map<String,Object> read(@PathVariable LocalDate date) {
        var rows = db.queryForList("SELECT * FROM day_analyses WHERE analysis_date=?", date);
        var result = new LinkedHashMap<String,Object>();
        var item=rows.isEmpty()?null:CommandBus.normalize(rows.get(0));result.put("item",item);result.putAll(history.current(item==null?null:item.get("generation_context")));
        return result;
    }

    @PutMapping("/{date}")
    Map<String,Object> save(@PathVariable LocalDate date,
                            @RequestHeader(value="Idempotency-Key",required=false) String key,
                            @RequestHeader(value="If-Match",required=false) String revision,
                            @Valid @RequestBody Input input) {
        var metadata=history.validate(input.generation_context(),date,date,input.context_text());var payload=new LinkedHashMap<String,Object>();payload.put("body",input.body());payload.put("context_text",input.context_text());payload.put("source_label",input.source_label());if(metadata!=null)payload.put("generation_context",metadata);
        return commands.execute(key,"day-analysis.save/"+date,payload,revision,()-> {
            var rows = db.queryForList("SELECT * FROM day_analyses WHERE analysis_date=?", date);
            UUID id;
            if (rows.isEmpty()) {
                if (!"\"0\"".equals(revision))
                    throw new ApiException(revision==null?428:412,
                        revision==null?"PRECONDITION_REQUIRED":"REVISION_MISMATCH",
                        "新分析需要基线版本0。");
                id = UUID.randomUUID();
                db.update("INSERT INTO day_analyses(id,analysis_date,body,context_text,source_label,generation_context) VALUES(?,?,?,?,?,?::jsonb)",
                    id,date,input.body(),input.context_text(),input.source_label(),metadata==null?null:commands.encode(metadata));
            } else {
                var current = CommandBus.normalize(rows.get(0));
                if ("\"0\"".equals(revision))
                    throw new ApiException(412,"REVISION_MISMATCH","这一天的分析已保存，请刷新后比较。",Map.of("current",current));
                commands.expect(revision,current);
                id = UUID.fromString(current.get("id").toString());
                db.update("UPDATE day_analyses SET body=?,context_text=?,source_label=?,generation_context=?::jsonb,revision=revision+1,updated_at=now() WHERE id=?",
                    input.body(),input.context_text(),input.source_label(),metadata==null?null:commands.encode(metadata),id);
            }
            return commands.record("day_analysis",commands.one("SELECT * FROM day_analyses WHERE id=?",id),"saved",key);
        });
    }
}
