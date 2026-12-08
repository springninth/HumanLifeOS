package cn.djlife.work;

import cn.djlife.platform.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.LocalDate;
import java.util.*;

/** Shared task creation inside the caller's CommandBus transaction; never makes a second HTTP call. */
public final class TaskFacts {
    public record Input(String title,String notes,UUID project_id,String status,LocalDate planned_date) {}
    private final JdbcTemplate db;private final CommandBus commands;
    public TaskFacts(JdbcTemplate db,CommandBus commands){this.db=db;this.commands=commands;}
    public Map<String,Object> create(Input input,String key,boolean requireAvailableProject){
        if(input==null||input.title()==null||input.title().isBlank()||input.title().length()>200||input.notes()==null||input.notes().length()>10000||!Set.of("todo","doing","done").contains(Objects.toString(input.status(),"")))throw new ApiException(400,"INVALID_REQUEST","待办标题、说明或状态无效。");
        if(input.project_id()!=null){var project=commands.one("SELECT * FROM projects WHERE id=?"+(requireAvailableProject?" FOR SHARE":""),input.project_id());if(requireAvailableProject&&"archived".equals(project.get("status")))throw new ApiException(409,"PROJECT_UNAVAILABLE","所选项目已归档，请核对后重新选择。");}
        UUID id=UUID.randomUUID();db.update("INSERT INTO tasks(id,title,notes,project_id,status,planned_date,completed_at) VALUES(?,?,?,?,?,?,CASE WHEN ?='done' THEN now() ELSE NULL END)",id,input.title(),input.notes(),input.project_id(),input.status(),input.planned_date(),input.status());
        var item=commands.one("SELECT * FROM tasks WHERE id=?",id);commands.record("task",item,"created",key);return item;
    }
}
