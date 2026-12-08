package cn.djlife.memory;

import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Exact words deliberately kept by the user; separate from inferred or evidence-linked memories. */
@RestController
@RequestMapping("/api/v1/memories/focus-notes")
public class FocusNoteController {
    record Input(@NotBlank @Size(max=1000) String body) {}

    private final JdbcTemplate db;
    private final CommandBus commands;

    public FocusNoteController(JdbcTemplate db,CommandBus commands) {
        this.db=db;
        this.commands=commands;
    }

    private Map<String,Object> item(UUID id) {
        return commands.one("SELECT id,body,created_at FROM memory_focus_notes WHERE id=?",id);
    }

    @GetMapping
    Map<String,Object> list() {
        List<Map<String,Object>> items=db.queryForList(
                "SELECT id,body,created_at FROM memory_focus_notes ORDER BY created_at DESC,id DESC")
            .stream().map(CommandBus::normalize).toList();
        return Map.of("items",items);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Map<String,Object> create(@RequestHeader(value="Idempotency-Key",required=false) String key,
                              @Valid @RequestBody Input input) {
        return commands.execute(key,"memory.focus-note.create",input,null,()->{
            UUID id=UUID.randomUUID();
            // Validation uses the trimmed view only to reject blank input. Store the exact submitted wording.
            db.update("INSERT INTO memory_focus_notes(id,body) VALUES(?,?)",id,input.body());
            var result=new java.util.LinkedHashMap<String,Object>();
            result.put("item",item(id));
            return result;
        });
    }

    @DeleteMapping("/{id}")
    @Transactional
    Map<String,Object> delete(@PathVariable UUID id) {
        if(db.update("DELETE FROM memory_focus_notes WHERE id=?",id)==0)
            throw new ApiException(404,"NOT_FOUND","没有找到这条关注便笺。");
        return Map.of("deleted",true);
    }
}
