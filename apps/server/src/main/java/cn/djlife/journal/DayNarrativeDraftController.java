package cn.djlife.journal;

import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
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
@RequestMapping("/api/v1/day-narrative-drafts")
public class DayNarrativeDraftController {
    record Input(@NotBlank @Size(max=50000) String body,
                 @Size(max=50000) String context_text,
                 @NotBlank @Pattern(regexp="规则提纲|人工编辑") String source_label) {}

    private final JdbcTemplate db;
    private final CommandBus commands;

    public DayNarrativeDraftController(JdbcTemplate db, CommandBus commands) {
        this.db = db;
        this.commands = commands;
    }

    @GetMapping("/{date}")
    Map<String,Object> read(@PathVariable LocalDate date) {
        var rows = db.queryForList("SELECT * FROM day_narrative_drafts WHERE draft_date=?", date);
        var result = new LinkedHashMap<String,Object>();
        result.put("item", rows.isEmpty() ? null : CommandBus.normalize(rows.get(0)));
        return result;
    }

    @PutMapping("/{date}")
    Map<String,Object> save(@PathVariable LocalDate date,
                            @RequestHeader(value="Idempotency-Key",required=false) String key,
                            @RequestHeader(value="If-Match",required=false) String revision,
                            @Valid @RequestBody Input input) {
        return commands.execute(key,"day-narrative-draft.save/"+date,input,revision,()-> {
            var rows = db.queryForList("SELECT * FROM day_narrative_drafts WHERE draft_date=?", date);
            UUID id;
            if (rows.isEmpty()) {
                if (!"\"0\"".equals(revision))
                    throw new ApiException(revision==null?428:412,
                        revision==null?"PRECONDITION_REQUIRED":"REVISION_MISMATCH",
                        "新草稿需要基线版本0。");
                id = UUID.randomUUID();
                db.update("INSERT INTO day_narrative_drafts(id,draft_date,body,context_text,source_label) VALUES(?,?,?,?,?)",
                    id,date,input.body(),input.context_text()==null?"":input.context_text(),input.source_label());
            } else {
                var current = CommandBus.normalize(rows.get(0));
                if ("\"0\"".equals(revision))
                    throw new ApiException(412,"REVISION_MISMATCH","这一天的草稿已保存，请刷新后比较。",Map.of("current",current));
                commands.expect(revision,current);
                id = UUID.fromString(current.get("id").toString());
                db.update("UPDATE day_narrative_drafts SET body=?,context_text=?,source_label=?,revision=revision+1,updated_at=now() WHERE id=?",
                    input.body(),input.context_text()==null?"":input.context_text(),input.source_label(),id);
            }
            return commands.record("day_narrative_draft",commands.one("SELECT * FROM day_narrative_drafts WHERE id=?",id),"saved",key);
        });
    }
}
