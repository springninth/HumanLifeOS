package cn.djlife.work;

import cn.djlife.platform.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

@RestController @RequestMapping("/api/v1")
public class WorkController {
    record ProjectInput(@NotBlank @Size(max=200) String title,@NotNull @Size(max=10000) String description,@NotNull @Pattern(regexp="active|paused|completed|archived") String status,LocalDate start_date,LocalDate end_date) {}
    record TaskInput(@NotBlank @Size(max=200) String title,@NotNull @Size(max=10000) String notes,UUID project_id,@NotNull @Pattern(regexp="todo|doing|done") String status,LocalDate planned_date) {}
    private static final ZoneId SHANGHAI=ZoneId.of("Asia/Shanghai");
    private final JdbcTemplate db; private final CommandBus commands; private final TaskFacts taskFacts;
    public WorkController(JdbcTemplate db,CommandBus commands) { this.db=db; this.commands=commands;this.taskFacts=new TaskFacts(db,commands); }
    private Map<String,Object> project(UUID id) { return commands.one("SELECT * FROM projects WHERE id=?",id); }
    private Map<String,Object> task(UUID id) { return commands.one("SELECT * FROM tasks WHERE id=?",id); }
    private static void validateProjectDates(ProjectInput input) {
        if(input.start_date()!=null && input.end_date()!=null && input.end_date().isBefore(input.start_date())) {
            throw new ApiException(400,"INVALID_DATE_RANGE","结束日期不能早于开始日期。");
        }
    }
    @PostMapping("/projects") @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    Map<String,Object> createProject(@RequestHeader(value="Idempotency-Key",required=false) String key,@Valid @RequestBody ProjectInput input) {
        validateProjectDates(input);
        return commands.execute(key,"project.create",input,null,()-> {
            UUID id=UUID.randomUUID();
            LocalDate endDate=input.end_date()==null && "completed".equals(input.status()) ? LocalDate.now(SHANGHAI) : input.end_date();
            db.update("INSERT INTO projects(id,title,description,status,start_date,end_date,completed_at) VALUES(?,?,?,?,?,?,CASE WHEN ?='completed' THEN now() ELSE NULL END)",
                id,input.title(),input.description(),input.status(),input.start_date(),endDate,input.status());
            return commands.record("project",project(id),"created",key);
        });
    }
    @PatchMapping("/projects/{id}") Map<String,Object> updateProject(@PathVariable UUID id,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestHeader(value="If-Match",required=false) String rev,@Valid @RequestBody ProjectInput input) {
        validateProjectDates(input);
        return commands.execute(key,"project.update/"+id,input,rev,()-> {
            var current=project(id);
            commands.expect(rev,current);
            LocalDate endDate=input.end_date();
            if(endDate==null && "completed".equals(input.status())) {
                Object existingEnd=current.get("end_date");
                endDate=existingEnd!=null ? LocalDate.parse(existingEnd.toString()) : LocalDate.now(SHANGHAI);
            }
            db.update("UPDATE projects SET title=?,description=?,status=?,start_date=?,end_date=?,completed_at=CASE WHEN ?='completed' THEN COALESCE(completed_at,now()) ELSE NULL END,revision=revision+1,updated_at=now() WHERE id=?",
                input.title(),input.description(),input.status(),input.start_date(),endDate,input.status(),id);
            return commands.record("project",project(id),input.status().equals("completed")?"completed":"updated",key);
        });
    }
    @PostMapping("/tasks") @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    Map<String,Object> createTask(@RequestHeader(value="Idempotency-Key",required=false) String key,@Valid @RequestBody TaskInput input) {
        return commands.execute(key,"task.create",input,null,()-> {
            return Map.of("item",taskFacts.create(new TaskFacts.Input(input.title(),input.notes(),input.project_id(),input.status(),input.planned_date()),key,false));
        });
    }
    @PatchMapping("/tasks/{id}") Map<String,Object> updateTask(@PathVariable UUID id,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestHeader(value="If-Match",required=false) String rev,@Valid @RequestBody TaskInput input) {
        return commands.execute(key,"task.update/"+id,input,rev,()-> {
            commands.expect(rev,task(id)); if(input.project_id()!=null) project(input.project_id());
            db.update("UPDATE tasks SET title=?,notes=?,project_id=?,planned_date=?,completed_at=CASE WHEN ?='done' THEN COALESCE(completed_at,now()) ELSE NULL END,status=?,revision=revision+1,updated_at=now() WHERE id=?",input.title(),input.notes(),input.project_id(),input.planned_date(),input.status(),input.status(),id);
            return commands.record("task",task(id),input.status().equals("done")?"completed":"updated",key);
        });
    }
}
