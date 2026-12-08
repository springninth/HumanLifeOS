package cn.djlife.knowledge.answers;

import cn.djlife.memory.HistoryMemory;
import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.*;

/** Discovers named history across days and enrolls it in the existing answer queue. */
@Service
public class AutomaticTopicMemory {
    private static final String TODAY = "(now() AT TIME ZONE 'Asia/Shanghai')::date";
    static final String AUTO = "jsonb_exists(parent_context,'automatic_topic')";
    private static final String DISCOVERY_LOCK = "automatic-history-topic";
    private static final int MAX_EVIDENCE = 12;
    private final JdbcTemplate db;
    private final CommandBus commands;

    public AutomaticTopicMemory(JdbcTemplate db, CommandBus commands) {
        this.db = db;
        this.commands = commands;
    }

    private record Source(String type, UUID id, long revision, LocalDate date) {
        Map<String, Object> reference() {
            return Map.of("type", type, "id", id.toString(), "version", Long.toString(revision));
        }
    }

    @Transactional
    public void discover(String model) {
        db.queryForObject("SELECT pg_advisory_xact_lock(hashtext(?))", Object.class, DISCOVERY_LOCK);
        Long scope = db.queryForObject("""
            SELECT max(history_scope_revision) FROM understanding_settings
            WHERE auto_memory_enabled AND history_memory->>'enabled'='true'
            """, Long.class);
        db.update("""
            UPDATE knowledge_answer_turns SET status='interrupted', error_code='HISTORY_SCOPE_CHANGED',
                message='历史积累范围已改变或任务已超时', lease_token=NULL, lease_until=NULL,
                updated_at=now(), revision=revision+1
            WHERE jsonb_exists(parent_context,'automatic_topic')
                AND ((status='queued' AND (parent_context->'automatic_topic'->>'scope_revision') IS DISTINCT FROM ?)
                    OR (status='running' AND lease_until<=now()))
            """, Objects.toString(scope, null));
        if (scope == null || Boolean.TRUE.equals(db.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM knowledge_answer_turns WHERE " + AUTO +
                " AND status IN ('queued','running'))", Boolean.class))) return;
        if (requeueSavedAnswer(scope)) return;

        var grouped = new LinkedHashMap<String, Set<LocalDate>>();
        for (var row : db.queryForList("""
            SELECT s.source_date, coalesce(c.source_label, d.title) AS label
            FROM understanding_sources s
            LEFT JOIN captures c ON s.source_type='capture' AND s.source_id=c.id
            LEFT JOIN source_documents d ON s.source_type='source' AND s.source_id=d.id
            WHERE s.source_date IS NOT NULL AND (c.source_label IS NOT NULL OR d.title IS NOT NULL)
                AND """ + " " + HistoryMemory.inScopeSql("s") +
            " ORDER BY s.source_date DESC,s.source_type,s.source_id LIMIT 2000")) {
            String topic = topicLabel((String) row.get("label"));
            if (topic != null) {
                grouped.computeIfAbsent(topic, unused -> new HashSet<>())
                    .add(((java.sql.Date) row.get("source_date")).toLocalDate());
            }
        }
        var topics = grouped.entrySet().stream()
            .filter(entry -> entry.getValue().size() >= 2)
            .sorted(Comparator.<Map.Entry<String, Set<LocalDate>>>comparingInt(entry -> entry.getValue().size())
                .reversed().thenComparing(Map.Entry::getKey))
            .toList();
        for (var entry : topics) {
            if (enroll(entry.getKey(), scope, model)) return;
        }
    }

    static String topicLabel(String value) {
        String lead = value.strip().split("\\s*[·｜|：:]\\s*", 2)[0].strip();
        String label = lead.replaceFirst("(事项|历史资料|导入资料|经历记录|阶段记录)$", "").strip();
        if (label.length() < 2 || label.length() > 40 ||
            !label.matches("[\\p{L}\\p{N}].*") || label.matches(".*[\\p{Cntrl}。！？].*") ||
            Set.of("手动记录", "生活记录", "随手记", "日记", "导入", "导入资料", "原始记录", "ChatGPT 对话", "ChatGPT 对话概述").contains(label)) return null;
        return label;
    }

    private boolean enroll(String topic, long scope, String model) {
        var sources = db.query("""
            SELECT DISTINCT ON (s.source_date) s.source_type,s.source_id,s.source_revision,s.source_date
            FROM understanding_sources s
            WHERE s.source_date IS NOT NULL AND position(lower(?) in lower(s.body))>0 AND """ +
            " " + HistoryMemory.inScopeSql("s") +
            " ORDER BY s.source_date,s.source_type,s.source_id LIMIT 500",
            (row, index) -> new Source(row.getString("source_type"), row.getObject("source_id", UUID.class),
                row.getLong("source_revision"), row.getObject("source_date", LocalDate.class)), topic);
        if (sources.size() < 2) return false;
        int count = Math.min(MAX_EVIDENCE, sources.size());
        var sampled = new ArrayList<Map<String, Object>>();
        sampled.add(sources.get(0).reference());
        sampled.add(sources.get(sources.size() - 1).reference());
        for (int i = 1; i < count - 1; i++) {
            sampled.add(sources.get(i * (sources.size() - 1) / (count - 1)).reference());
        }
        String fingerprint = HistoryAnswerEvidence.hash("phase-life:" + scope + ":" + topic + ":" + sources);
        if (Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM knowledge_answer_turns
                WHERE parent_context->'automatic_topic'->>'fingerprint'=?
                GROUP BY parent_context->'automatic_topic'->>'fingerprint'
                HAVING count(*)>=2 OR bool_or(status IN ('queued','running','succeeded')
                    OR error_code='TOPIC_EVIDENCE_INSUFFICIENT' OR updated_at>now()-interval '1 day'))
            OR EXISTS(SELECT 1 FROM memory_items WHERE status='retired' AND automation->>'topic'=?)
            """, Boolean.class, fingerprint, topic))) return false;

        UUID conversation = UUID.randomUUID();
        UUID turn = UUID.randomUUID();
        db.update("INSERT INTO knowledge_conversations(id,title) VALUES(?,?)", conversation, "历史整理 · " + topic);
        var auto = Map.of("scope_revision", scope, "fingerprint", fingerprint);
        var parent = Map.of("memory_topic", topic, "automatic_topic", auto, "automatic_topic_sources", sampled);
        db.update("""
            INSERT INTO knowledge_answer_turns(id,conversation_id,question,status,stage,model,parent_context,request_key,
                grant_limit,grant_remaining) VALUES(?,?,?,'queued','plan',?,?::jsonb,?,1,1)
            """, turn, conversation, "请根据这些不同日期的原文，写一段关于「" + topic +
            "」的个人阶段回顾，概括本人经历、行动、变化和有证据的结果。区分计划和事实。", model,
            commands.encode(parent), turn.toString());
        return true;
    }

    private boolean requeueSavedAnswer(long scope) {
        return db.update("""
            UPDATE knowledge_answer_turns SET status='queued', error_code=NULL, message=NULL,
                parent_context=jsonb_set(parent_context,'{automatic_topic,replay_saved}','true'::jsonb),
                updated_at=now(), revision=revision+1
            WHERE id=(SELECT id FROM knowledge_answer_turns
                WHERE status='failed' AND stage='answer' AND error_code='INVALID_REQUEST'
                    AND parent_context->'automatic_topic'->>'scope_revision'=?
                    AND parent_context->'automatic_topic'->>'replay_saved' IS DISTINCT FROM 'true'
                    AND answer_output IS NOT NULL AND evidence IS NOT NULL
                    AND position(chr(10) in answer_output->>'text')>0
                ORDER BY updated_at,id LIMIT 1 FOR UPDATE SKIP LOCKED)
            """, Long.toString(scope)) > 0;
    }

    static String savedOutputSql() {
        return "coalesce(parent_context->'automatic_topic'->>'replay_saved'='true' AND answer_output IS NOT NULL,false)";
    }

    static String eligibleSql() {
        return "(NOT coalesce(" + AUTO + ",false) OR EXISTS(SELECT 1 FROM understanding_settings "
            + "WHERE auto_memory_enabled AND history_memory->>'enabled'='true' AND history_scope_revision::text="
            + "parent_context->'automatic_topic'->>'scope_revision' AND (" + savedOutputSql()
            + " OR ((memory_usage_day IS DISTINCT FROM " + TODAY
            + " OR memory_attempts_today<memory_daily_attempt_limit) AND NOT EXISTS(SELECT 1 FROM knowledge_answer_turns attempted "
            + "WHERE jsonb_exists(attempted.parent_context,'automatic_topic') AND attempted.answer_attempts>0 "
            + "AND (attempted.stage_runtimes->'answer'->>'automatic_memory_day')=" + TODAY + "::text)))))";
    }

    // The existing lease transaction calls this immediately before invoking the model.
    void reserve(UUID turn, Map<String, Object> parent) {
        if (!(parent.get("automatic_topic") instanceof Map<?, ?> automatic)) return;
        assertScope(parent);
        var rows = db.queryForList("""
            UPDATE understanding_settings SET memory_usage_day=%1$s,
                memory_attempts_today=CASE WHEN memory_usage_day=%1$s THEN memory_attempts_today+1 ELSE 1 END
            WHERE auto_memory_enabled AND history_memory->>'enabled'='true' AND history_scope_revision=?
                AND (memory_usage_day IS DISTINCT FROM %1$s OR memory_attempts_today<memory_daily_attempt_limit)
            RETURNING memory_usage_day
            """.formatted(TODAY), automatic.get("scope_revision"));
        if (rows.isEmpty()) throw new ApiException(409, "AUTO_MEMORY_DAILY_LIMIT", "等待自动积累预算恢复。");
        db.update("""
            UPDATE knowledge_answer_turns SET stage_runtimes=jsonb_set(stage_runtimes,'{answer,automatic_memory_day}',to_jsonb(?::text),true)
            WHERE id=?
            """, rows.get(0).get("memory_usage_day").toString(), turn);
    }

    void assertScope(Map<String, Object> parent) {
        if (!(parent.get("automatic_topic") instanceof Map<?, ?> automatic)) return;
        if (!Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM understanding_settings
                WHERE auto_memory_enabled AND history_memory->>'enabled'='true' AND history_scope_revision=?)
            """, Boolean.class, automatic.get("scope_revision")))) {
            throw new ApiException(409, "HISTORY_SCOPE_CHANGED", "历史积累已暂停或范围已改变。");
        }
    }
}
