package cn.djlife.memory;

import cn.djlife.platform.CommandBus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** Deterministic, evidence-linked memory selection shared by exports and model packets. */
@Service
public class MemoryContextService {
    private static String observationNote(Map<String,Object> memory){if(!(memory.get("observation_range") instanceof Map<?,?> range))return "";return " | 原文观察 "+range.get("from")+" 至 "+range.get("to")+"（"+range.get("independent_sources")+"份独立来源；非状态生效期）";}
    static final String FIELDS="m.*, CASE WHEN s.revision IS NULL THEN 'missing' " +
        "WHEN s.deleted_at IS NOT NULL THEN 'deleted' " +
        "WHEN s.revision <> m.source_revision THEN 'changed' " +
        "WHEN m.source_type='daily_event' AND s.upstream_revision IS NOT NULL " +
        "AND (s.upstream_deleted IS NOT NULL OR s.upstream_current_revision IS NULL " +
        "OR s.upstream_revision <> s.upstream_current_revision) THEN 'upstream_changed' " +
        "ELSE 'current' END AS source_review_state, s.revision AS source_current_revision,s.deleted_at AS source_deleted_at,s.upstream_revision,s.upstream_deleted,s.upstream_current_revision,"+
        "s.source_date,s.source_title";
    static final String FROM=" FROM memory_items m LEFT JOIN LATERAL (" +
        "SELECT d.revision,d.deleted_at,COALESCE(d.source_capture_revision,d.source_journal_revision) AS upstream_revision," +
        "COALESCE(c.deleted_at,j.deleted_at) AS upstream_deleted,COALESCE(c.revision,j.revision) AS upstream_current_revision," +
        "d.event_date AS source_date,d.title AS source_title " +
        "FROM daily_events d LEFT JOIN captures c ON c.id=d.source_capture_id LEFT JOIN journals j ON j.id=d.source_journal_id " +
        "WHERE m.source_type='daily_event' AND d.id=m.source_id " +
        "UNION ALL SELECT c.revision,c.deleted_at,NULL::bigint,NULL::timestamptz,NULL::bigint,"+
        "c.occurred_on,COALESCE(NULLIF(c.source_label,''),left(c.content,100)) " +
        "FROM captures c WHERE m.source_type='capture' AND c.id=m.source_id " +
        "UNION ALL SELECT j.revision,j.deleted_at,NULL::bigint,NULL::timestamptz,NULL::bigint,"+
        "j.journal_date,('日记 '||j.journal_date::text) " +
        "FROM journals j WHERE m.source_type='journal' AND j.id=m.source_id UNION ALL SELECT d.revision,CASE WHEN d.present THEN NULL::timestamptz ELSE d.updated_at END,NULL::bigint,NULL::timestamptz,NULL::bigint,d.document_date,d.title FROM source_documents d WHERE m.source_type='source' AND d.id=m.source_id" +
        ") s ON true";

    private final JdbcTemplate db;
    private final MemoryEvidence evidence;
    public MemoryContextService(JdbcTemplate db,MemoryEvidence evidence) { this.db=db;this.evidence=evidence; }

    /** All active claims whose evidence is no longer current; no model-context window cap. */
    public List<Map<String,Object>> needsReview() {
        return db.queryForList("SELECT "+FIELDS+FROM+" WHERE m.status='active' ORDER BY m.created_at DESC,m.id")
            .stream().map(CommandBus::normalize).map(evidence::decorate)
            .filter(row->!"current".equals(row.get("source_review_state"))).toList();
    }

    public record Snapshot(List<Map<String,Object>> items, int estimatedTokens,
                           int excludedNeedsReview, int omittedBudgetOrLimit,
                           boolean candidateWindowTruncated) {}

    public Snapshot select(String q, int budgetTokens, int limit) {
        var candidates=db.queryForList("SELECT "+FIELDS+FROM+" WHERE m.status='active' AND " +
            "position(lower(?) in lower(m.claim))>0 AND ("+MemoryChronology.DATE+" IS NULL OR "+MemoryChronology.DATE+"<="+MemoryChronology.TODAY+")"+MemoryChronology.ORDER+" LIMIT 201",q)
            .stream().map(CommandBus::normalize).map(evidence::decorate).toList();
        var selected=new ArrayList<Map<String,Object>>();
        int used=0,stale=0,omitted=0;
        for(var candidate:candidates.subList(0,Math.min(candidates.size(),200))) {
            if(!"current".equals(candidate.get("source_review_state"))) { stale++; continue; }
            var contextRef=(Map<?,?>)candidate.get("context_source_reference");
            String ref=contextRef.get("type")+":"+contextRef.get("id")+"@"+contextRef.get("version");
            String memoryRef="memory_item:"+candidate.get("id")+"@"+candidate.get("revision");
            int estimated=candidate.get("claim").toString().getBytes(StandardCharsets.UTF_8).length+
                ref.getBytes(StandardCharsets.UTF_8).length+memoryRef.length()+observationNote(candidate).getBytes(StandardCharsets.UTF_8).length+24;
            if(selected.size()>=limit || used+estimated>budgetTokens) { omitted++; continue; }
            used+=estimated;
            var entry=new LinkedHashMap<String,Object>();entry.put("claim",candidate.get("claim"));entry.put("kind",candidate.get("kind"));entry.put("memory_reference",memoryRef);entry.put("source_reference",ref);entry.put("knowledge_reference",Map.of("type","memory","id",candidate.get("id"),"version",candidate.get("revision").toString()));entry.put("source_knowledge_reference",contextRef);for(String field:List.of("context_source_reference","evidence_summary","primary_source_review_state","origin","basis","automation","observation_range","observed_on","observed_basis"))entry.put(field,candidate.get(field));selected.add(entry);
        }
        return new Snapshot(List.copyOf(selected),used,stale,omitted,candidates.size()>200);
    }

    public Map<String,Object> modelContext() {
        Snapshot snapshot=select("",12000,60);
        StringBuilder section=new StringBuilder("\n[当前有效记忆；区分人工/自动和明确自述/模型推断并关联来源，仅作背景证据；不代表在所选日期已存在或发生，不得新增为当日事项]\n");
        for(var item:snapshot.items()) section.append(item.get("memory_reference")).append(" | ")
            .append(item.get("source_reference")).append(" | ").append(item.get("kind"))
            .append(" | ").append(item.get("origin")).append("/").append(item.get("basis")).append(" | ").append(item.get("claim")).append(observationNote(item)).append('\n');
        section.append("[记忆结束；需复核 ").append(snapshot.excludedNeedsReview())
            .append(" 条，预算省略 ").append(snapshot.omittedBudgetOrLimit()).append(" 条]\n");
        var projects=db.queryForList("""
            SELECT title,status,start_date,end_date,(completed_at AT TIME ZONE 'Asia/Shanghai')::date AS completed_date
            FROM projects WHERE status IN ('active','completed')
            ORDER BY (status='active') DESC,coalesce(end_date,(completed_at AT TIME ZONE 'Asia/Shanghai')::date,start_date,updated_at::date) DESC,updated_at DESC,id
            LIMIT 15
            """).stream().map(CommandBus::normalize).toList();
        if(!projects.isEmpty()) {
            section.append("\n[当前项目概览]\n");
            for(var project:projects) {
                section.append("- ").append(project.get("title")).append("（").append(project.get("status"));
                if(project.get("start_date")!=null)section.append("，开始 ").append(project.get("start_date"));
                Object endDate=project.get("end_date")!=null?project.get("end_date"):project.get("completed_date");
                if("completed".equals(project.get("status"))&&endDate!=null)section.append("，完成 ").append(endDate);
                else if(project.get("end_date")!=null)section.append("，结束 ").append(project.get("end_date"));
                section.append("）\n");
            }
            section.append("[项目概览结束]\n");
        }
        return Map.of("context_text",section.toString(),"items",snapshot.items(),
            "selected_count",snapshot.items().size(),"excluded_needs_review",snapshot.excludedNeedsReview(),
            "omitted_budget_or_limit",snapshot.omittedBudgetOrLimit(),
            "candidate_window_truncated",snapshot.candidateWindowTruncated());
    }
}
