package cn.djlife.work;

import cn.djlife.platform.CommandBus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Exact record reads for deep links and cross-module navigation. */
@RestController
@RequestMapping("/api/v1")
public class ObjectReadController {
    private final JdbcTemplate db;
    private final CommandBus commands;
    private final cn.djlife.understanding.AssociationUnderstanding associations;

    public ObjectReadController(JdbcTemplate db, CommandBus commands, cn.djlife.understanding.AssociationUnderstanding associations) {
        this.db = db;
        this.commands = commands;this.associations=associations;
    }

    @GetMapping("/projects/{id}")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String,Object> project(@PathVariable UUID id) {
        var item = commands.one("SELECT * FROM projects WHERE id=?", id);
        List<Map<String,Object>> tasks = db.queryForList("SELECT * FROM tasks WHERE project_id=? ORDER BY created_at,id", id)
            .stream().map(CommandBus::normalize).toList();
        List<Map<String,Object>> events = db.queryForList("SELECT id, event_date, category, title, body, status FROM daily_events WHERE project_id=? AND deleted_at IS NULL ORDER BY event_date DESC, created_at DESC LIMIT 50", id)
            .stream().map(CommandBus::normalize).toList();
        List<Map<String,Object>> collections = db.queryForList("SELECT id, title, kind, occurred_on, amount FROM collections WHERE project_id=? AND deleted_at IS NULL ORDER BY occurred_on DESC NULLS LAST, created_at DESC LIMIT 50", id)
            .stream().map(CommandBus::normalize).toList();
        var response=new java.util.LinkedHashMap<String,Object>();response.put("item",item);response.put("tasks",tasks);response.put("events",events);response.put("collections",collections);response.putAll(associations.sourcePage("project",id));return response;
    }

    @GetMapping("/tasks/{id}")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String,Object> task(@PathVariable UUID id) {
        var item = commands.one("SELECT * FROM tasks WHERE id=?", id);
        Object projectId = item.get("project_id");
        Map<String,Object> project = projectId == null ? null
            : commands.one("SELECT * FROM projects WHERE id=?", UUID.fromString(projectId.toString()));
        var response=nullableRelation(item, project);response.putAll(associations.sourcePage("task",id));return response;
    }

    @GetMapping("/collections/{id}")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String,Object> collection(@PathVariable UUID id) {
        // Include deleted records so a saved link can show its explicit deleted_at state.
        var item = commands.one("SELECT a.*,k.label AS kind_label,k.archived_at AS kind_archived_at,"
            + "c.id AS source_candidate_id,c.quote AS evidence_quote,c.source_type AS evidence_type,"
            + "c.source_id AS evidence_id,c.source_revision AS evidence_revision,"
            + "CASE WHEN c.id IS NULL THEN false WHEN c.source_type='source' "
            + "THEN s.id IS NULL OR NOT s.present OR s.revision<>c.source_revision "
            + "ELSE p.id IS NULL OR p.deleted_at IS NOT NULL OR p.revision<>c.source_revision END AS evidence_stale "
            + "FROM collections a JOIN collection_categories k ON k.code=a.kind "
            + "LEFT JOIN record_candidates c ON c.accepted_collection_id=a.id "
            + "LEFT JOIN source_documents s ON c.source_type='source' AND s.id=c.source_id "
            + "LEFT JOIN captures p ON c.source_type='capture' AND p.id=c.source_id WHERE a.id=?", id);
        Object projectId = item.get("project_id");
        Map<String,Object> project = projectId == null ? null
            : commands.one("SELECT * FROM projects WHERE id=?", UUID.fromString(projectId.toString()));
        return nullableRelation(item, project);
    }

    private static Map<String,Object> nullableRelation(Map<String,Object> item, Map<String,Object> project) {
        var response = new java.util.LinkedHashMap<String,Object>();
        response.put("item", item);
        response.put("project", project);
        return response;
    }
}
