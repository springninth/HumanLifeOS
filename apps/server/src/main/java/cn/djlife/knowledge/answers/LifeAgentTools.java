package cn.djlife.knowledge.answers;

import cn.djlife.ai.AiRuntimeSettings;
import cn.djlife.analysis.StatisticsWorkspaceController;
import cn.djlife.finance.FinanceAnalysisController;
import cn.djlife.finance.FinanceDayService;
import cn.djlife.health.HealthService;
import cn.djlife.knowledge.KnowledgeAccess;
import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import cn.djlife.understanding.RecordUnderstandingService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** Bounded, audited tool suite for the autonomous personal life agent. */
@Service
public class LifeAgentTools {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final List<String> ALL_HEALTH_METRICS = List.of("sleep", "heart_rate", "activity", "spo2", "stress", "workouts");
    private static final List<String> DEFAULT_BROWSE_TYPES = List.of(
        "capture", "journal", "source", "daily_event", "finance_manual_record",
        "finance_ledger_event", "collection", "project", "task");
    private static final List<String> DESCRIPTION_KEYS = List.of(
        "商品名称", "商品", "商品说明", "商品描述", "付款说明", "交易说明", "交易备注", "备注");
    private static final List<String> CATEGORY_KEYS = List.of(
        "交易分类", "交易类型", "业务类型", "类型", "分类");
    public record ToolResult(boolean ok, boolean mutated, String summary, Object data) {}

    /** Per-turn registry of citable evidence items (E1..E80) compatible with HistoryAnswerEvidence. */
    public static final class EvidenceCollector {
        private static final int MAX_ITEMS = 80;
        private final List<Map<String, Object>> items = new ArrayList<>();
        private final Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        private final Map<String, String> keyToId = new LinkedHashMap<>();

        public List<Map<String, Object>> items() {
            return List.copyOf(items);
        }

        public Map<String, Map<String, Object>> byId() {
            return Collections.unmodifiableMap(byId);
        }

        public List<Map<String, Object>> indexSummary() {
            var list = new ArrayList<Map<String, Object>>(items.size());
            for (var item : items) {
                var entry = new LinkedHashMap<String, Object>();
                entry.put("evidence_id", item.get("evidence_id"));
                entry.put("reference", item.get("reference"));
                entry.put("title", item.get("title"));
                entry.put("date", item.get("date"));
                entry.put("scope", item.get("scope"));
                entry.put("text_preview", HistoryAnswerEvidence.prefix(Objects.toString(item.get("text"), ""), 160));
                list.add(entry);
            }
            return list;
        }

        public String registerRead(Map<String, Object> readResponse, CommandBus commands) {
            if (readResponse == null || !(readResponse.get("item") instanceof Map<?, ?> rawItem)) return null;
            @SuppressWarnings("unchecked")
            Map<String, Object> item = (Map<String, Object>) rawItem;
            String asOf = Objects.toString(readResponse.get("as_of"), null);
            return registerStructured(item, asOf, commands, true);
        }

        public String registerQueryHit(Map<String, Object> queryItem, String asOf, CommandBus commands) {
            if (queryItem == null) return null;
            return registerStructured(queryItem, asOf, commands, false);
        }

        @SuppressWarnings("unchecked")
        public String registerStructured(Map<String, Object> source, String asOf, CommandBus commands, boolean isRead) {
            if (!(source.get("reference") instanceof Map<?, ?> rawRef)) return null;
            Map<String, Object> ref = new LinkedHashMap<>();
            rawRef.forEach((k, v) -> ref.put(String.valueOf(k), v));
            String type = Objects.toString(ref.get("type"), "");
            String id = Objects.toString(ref.get("id"), "");
            String version = Objects.toString(ref.get("version"), "1");
            if (type.isBlank() || id.isBlank()) return null;
            String key = type + ":" + id + "@" + version;

            String scope = Set.of("capture", "journal", "source", "memory").contains(type) ? "text_span"
                : Set.of("manictime", "manictime_app", "steam", "health_day").contains(type) ? "observation_summary"
                : "structured_fields";
            String rawText = Objects.toString(isRead ? source.get("text") : source.get("excerpt"), "");
            if (rawText.isBlank()) {
                rawText = Objects.toString(source.get("text"), Objects.toString(source.get("excerpt"), ""));
            }
            String text = rawText;
            if (!"text_span".equals(scope)) {
                var selected = new LinkedHashMap<String, Object>();
                if (source.get("fields") instanceof Map<?, ?> fields) {
                    for (String field : List.of("title", "name", "status", "kind", "amount", "category",
                        "planned_date", "event_date", "occurred_on", "activity_date", "common_id",
                        "seconds", "total_seconds", "total_day_seconds", "source_id", "source_version",
                        "account_name", "playtime_forever_minutes", "last_played_at", "observed_at", "basis", "origin")) {
                        if (fields.get(field) != null) selected.put(field, fields.get(field));
                    }
                } else {
                    if (source.get("title") != null) selected.put("title", source.get("title"));
                    if (source.get("date") != null) selected.put("date", source.get("date"));
                }
                if (source.get("observations") instanceof List<?> obs && !obs.isEmpty()) {
                    selected.put("observations", obs.subList(0, Math.min(6, obs.size())));
                }
                String prefix = selected.isEmpty() || commands == null ? "" : commands.encode(selected);
                text = prefix.isBlank() ? rawText : (rawText.isBlank() ? prefix : prefix + "\n" + rawText);
            }
            if (text.isBlank()) {
                text = Objects.toString(source.get("title"), type + ":" + id);
            }
            text = HistoryAnswerEvidence.prefix(text, 8000);

            String existingId = keyToId.get(key);
            if (existingId != null) {
                var existing = byId.get(existingId);
                if (existing != null && text.length() > Objects.toString(existing.get("text"), "").length()) {
                    existing.put("text", text);
                    if (isRead && "text_span".equals(scope)) {
                        int start = source.get("start") instanceof Number n ? n.intValue() : 0;
                        existing.put("actual_span", Map.of("start", start, "end", start + text.length()));
                    }
                }
                return existingId;
            }
            if (items.size() >= MAX_ITEMS) return null;

            String evidenceId = "E" + (items.size() + 1);
            var item = new LinkedHashMap<String, Object>();
            item.put("evidence_id", evidenceId);
            item.put("reference", Map.of("type", type, "id", id, "version", version));
            item.put("title", Objects.toString(source.get("title"), type + ":" + id));
            item.put("date", source.get("date"));
            item.put("date_basis", Objects.toString(source.get("date_basis"), "unknown"));
            item.put("evidence_class", Objects.toString(source.get("evidence_class"), "structured_fields"));
            item.put("scope", scope);
            item.put("text", text);
            if ("text_span".equals(scope)) {
                int start = source.get("start") instanceof Number n ? n.intValue() : 0;
                item.put("actual_span", Map.of("start", start, "end", start + text.length()));
            }
            String contentHash = Objects.toString(source.get("content_hash"), null);
            if (contentHash == null) contentHash = sha256(text);
            item.put("source_guard", asOf != null ? asOf : sha256(key));
            item.put("source_hash", contentHash);
            item.put("guard_read", Map.of("start", 0, "max_chars", 2));
            item.put("truncated", Boolean.TRUE.equals(source.get("truncated")));
            items.add(item);
            byId.put(evidenceId, item);
            keyToId.put(key, evidenceId);
            return evidenceId;
        }
    }

    private final JdbcTemplate db;
    private final CommandBus commands;
    private final ObjectMapper json;
    private final KnowledgeAccess knowledge;
    private final FinanceAnalysisController financeAnalysis;
    private final FinanceDayService financeDays;
    private final HealthService health;
    private final AiRuntimeSettings aiSettings;
    private final RecordUnderstandingService understanding;
    private final StatisticsWorkspaceController statistics;

    public LifeAgentTools(
            JdbcTemplate db,
            CommandBus commands,
            ObjectMapper json,
            KnowledgeAccess knowledge,
            FinanceAnalysisController financeAnalysis,
            FinanceDayService financeDays,
            HealthService health,
            AiRuntimeSettings aiSettings,
            RecordUnderstandingService understanding,
            StatisticsWorkspaceController statistics) {
        this.db = db;
        this.commands = commands;
        this.json = json;
        this.knowledge = knowledge;
        this.financeAnalysis = financeAnalysis;
        this.financeDays = financeDays;
        this.health = health;
        this.aiSettings = aiSettings;
        this.understanding = understanding;
        this.statistics = statistics;
    }

    public ToolResult execute(String tool, JsonNode args, boolean developerMode, EvidenceCollector collector) {
        String name = tool == null ? "" : tool.strip();
        JsonNode safeArgs = args == null || args.isNull() ? json.createObjectNode() : args;
        EvidenceCollector safeCollector = collector != null ? collector : new EvidenceCollector();
        try {
            return switch (name) {
                case "inspect_data_coverage" -> inspectDataCoverage();
                case "query_finance" -> queryFinance(safeArgs, safeCollector);
                case "aggregate_finance" -> aggregateFinance(safeArgs);
                case "browse_by_date" -> browseByDate(safeArgs, safeCollector);
                case "search_records" -> searchRecords(safeArgs, safeCollector);
                case "read_record" -> readRecord(safeArgs, safeCollector);
                case "query_health_and_activity" -> queryHealthAndActivity(safeArgs);
                case "query_projects_and_tasks" -> queryProjectsAndTasks(safeArgs);
                case "read_memories" -> readMemories(safeArgs, safeCollector);
                case "get_system_config" -> getSystemConfig();
                default -> new ToolResult(false, false, "未知工具: " + name, Map.of("error", "UNKNOWN_TOOL"));
            };
        } catch (ApiException e) {
            return new ToolResult(false, false, e.getMessage(), Map.of("error_code", e.code, "message", e.getMessage()));
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return new ToolResult(false, false, "工具执行失败: " + msg, Map.of("error", msg));
        }
    }

    private ToolResult inspectDataCoverage() {
        var data = new LinkedHashMap<String, Object>();
        data.put("today", LocalDate.now(SHANGHAI).toString());

        var batches = db.queryForList("""
            SELECT b.id, b.source_batch, b.created_at, b.file_count, b.group_count, b.observation_count,
                   count(g.id) AS actual_groups, min(g.last_time) AS min_time, max(g.last_time) AS max_time
            FROM finance_batches b
            LEFT JOIN finance_groups g ON g.batch_id=b.id
            GROUP BY b.id
            ORDER BY b.created_at DESC, b.id DESC
            LIMIT 10
            """).stream().map(CommandBus::normalize).toList();
        data.put("finance_batches", batches);
        data.put("finance_groups", singleRow("SELECT count(*) AS count, min(last_time) AS min_time, max(last_time) AS max_time FROM finance_groups"));
        data.put("finance_ledger_events", singleRow("SELECT count(*) AS active_count, min(event_date) AS min_date, max(event_date) AS max_date FROM finance_ledger_events WHERE active"));
        data.put("finance_manual_records", singleRow("SELECT count(*) AS count, min(event_date) AS min_date, max(event_date) AS max_date FROM finance_manual_records WHERE deleted_at IS NULL"));
        data.put("captures", singleRow("SELECT count(*) AS count, count(*) FILTER (WHERE occurred_on IS NOT NULL) AS dated_count, min(occurred_on) AS min_date, max(occurred_on) AS max_date FROM captures WHERE deleted_at IS NULL"));
        data.put("journals", singleRow("SELECT count(*) AS count, min(journal_date) AS min_date, max(journal_date) AS max_date FROM journals WHERE deleted_at IS NULL"));
        data.put("source_documents", singleRow("SELECT count(*) AS count, min(document_date) AS min_date, max(document_date) AS max_date FROM source_documents WHERE present"));
        data.put("daily_events", singleRow("SELECT count(*) AS count, min(event_date) AS min_date, max(event_date) AS max_date FROM daily_events WHERE deleted_at IS NULL"));
        data.put("projects", singleRow("SELECT count(*) FILTER (WHERE status='active') AS active_count, count(*) FILTER (WHERE status='completed') AS completed_count, count(*) FILTER (WHERE status='paused') AS paused_count, count(*) FILTER (WHERE status='archived') AS archived_count, min(start_date) AS min_start_date, max(start_date) AS max_start_date FROM projects"));
        data.put("tasks", singleRow("SELECT count(*) FILTER (WHERE status IN ('todo','doing')) AS open_count, count(*) FILTER (WHERE status='done') AS done_count, min(planned_date) AS min_planned_date, max(planned_date) AS max_planned_date FROM tasks"));
        data.put("collections", singleRow("SELECT count(*) AS count, min(occurred_on) AS min_date, max(occurred_on) AS max_date FROM collections WHERE deleted_at IS NULL"));

        var healthPolicy = health.knowledgePolicy();
        data.put("health_observations", Map.of("ai_access_enabled",healthPolicy.get("enabled"),
            "allowed_metrics",healthPolicy.get("allowed_metrics")));

        data.put("manictime_days", singleRow("SELECT count(*) AS count, min(activity_date) AS min_date, max(activity_date) AS max_date FROM manictime_days"));
        data.put("steam_local_games", singleRow("SELECT count(*) AS total_rows, count(DISTINCT appid) AS distinct_games FROM steam_local_games"));
        data.put("memory_items", singleRow("SELECT count(*) AS active_count FROM memory_items WHERE status='active'"));

        return new ToolResult(true, false, "已扫描全库各领域数据覆盖与日期跨度（" + batches.size() + " 个账单批次）", data);
    }

    private ToolResult queryFinance(JsonNode args, EvidenceCollector collector) {
        LocalDate from = optDate(args, "from");
        LocalDate to = optDate(args, "to");
        validateDateOrder(from, to);
        String keyword = optText(args, "keyword");
        String layer = optText(args, "layer");
        if (layer == null || layer.isBlank()) layer = "all";
        String direction = optText(args, "direction");
        if (direction == null || direction.isBlank()) direction = "all";
        UUID requestedBatch = optUuid(args, "batch_id");
        boolean allBatches = args.path("all_batches").asBoolean(false);
        BigDecimal minAmount = optDecimal(args, "min_amount");
        BigDecimal maxAmount = optDecimal(args, "max_amount");
        int limit = boundInt(args, "limit", 50, 1, 100);
        int offset = boundInt(args, "offset", 0, 0, 10000);

        var out = new LinkedHashMap<String, Object>();
        var batches = db.queryForList("SELECT id, source_batch, created_at, group_count FROM finance_batches ORDER BY created_at DESC, id DESC LIMIT 20")
            .stream().map(CommandBus::normalize).toList();
        out.put("available_batches", batches);

        boolean includeRaw = "all".equals(layer) || "raw".equals(layer);
        boolean includeLedger = "all".equals(layer) || "ledger".equals(layer);
        boolean includeManual = "all".equals(layer) || "manual".equals(layer);

        int rawMatchedCount = 0;
        if (includeRaw) {
            List<UUID> targetBatches = resolveRawBatches(batches, requestedBatch, allBatches);
            var rawItems = new ArrayList<Map<String, Object>>();
            var checkedBatches = new ArrayList<String>();
            for (UUID batchId : targetBatches) {
                checkedBatches.add(batchId.toString());
                var matched = scanRawBatch(batchId, from, to, keyword, direction, minAmount, maxAmount);
                rawItems.addAll(matched);
                if (!allBatches && requestedBatch == null && !rawItems.isEmpty()) {
                    break;
                }
            }
            rawItems.sort(Comparator.comparing((Map<String, Object> m) -> Objects.toString(m.get("time"), "")).reversed()
                .thenComparing(m -> Objects.toString(m.get("id"), "")));
            rawMatchedCount = rawItems.size();
            int end = Math.min(rawItems.size(), offset + limit);
            var slice = offset >= rawItems.size() ? List.<Map<String, Object>>of() : rawItems.subList(offset, end);
            out.put("raw", Map.of(
                "layer", "raw_imported_bills",
                "note", "原始导入账单线索，非最终确认消费",
                "batches_checked", checkedBatches,
                "total_matched", rawMatchedCount,
                "offset", offset,
                "limit", limit,
                "items", slice
            ));
        }

        int ledgerMatchedCount = 0;
        if (includeLedger) {
            var ledgerResult = queryLedgerRows(requestedBatch, from, to, keyword, direction, minAmount, maxAmount, limit, offset, collector);
            ledgerMatchedCount = ((Number) ledgerResult.get("total_matched")).intValue();
            out.put("ledger", ledgerResult);
        }

        int manualMatchedCount = 0;
        if (includeManual) {
            var manualResult = queryManualRows(from, to, keyword, direction, minAmount, maxAmount, limit, offset, collector);
            manualMatchedCount = ((Number) manualResult.get("total_matched")).intValue();
            out.put("manual", manualResult);
        }

        String summary = String.format("账单检索完成：原始账单命中 %d 笔，正式台账命中 %d 笔，手工记账命中 %d 笔",
            rawMatchedCount, ledgerMatchedCount, manualMatchedCount);
        return new ToolResult(true, false, summary, out);
    }

    private ToolResult aggregateFinance(JsonNode args) {
        LocalDate from = optDate(args, "from");
        LocalDate to = optDate(args, "to");
        validateDateOrder(from, to);
        String keyword = optText(args, "keyword");
        UUID requestedBatch = optUuid(args, "batch_id");

        var batches = db.queryForList("SELECT id, source_batch, created_at, group_count FROM finance_batches ORDER BY created_at DESC, id DESC LIMIT 20")
            .stream().map(CommandBus::normalize).toList();

        var out = new LinkedHashMap<String, Object>();
        out.put("scope", Map.of(
            "from", from == null ? "all" : from.toString(),
            "to", to == null ? "all" : to.toString(),
            "keyword", keyword == null ? "" : keyword
        ));
        out.put("note", "三层财务口径独立统计（raw_imported 原始导入线索 / formal_ledger 正式台账 / manual_records 手工记账），禁止盲目相加。");
        out.put("available_batches", batches);

        // Layer 1: Raw imported batch
        UUID selectedBatch = requestedBatch;
        List<Map<String, Object>> rawMatched = List.of();
        if (selectedBatch != null) {
            rawMatched = scanRawBatch(selectedBatch, from, to, keyword, "all", null, null);
        } else {
            for (var batch : batches) {
                UUID candidate = UUID.fromString(batch.get("id").toString());
                var found = scanRawBatch(candidate, from, to, keyword, "all", null, null);
                if (!found.isEmpty() || selectedBatch == null) {
                    selectedBatch = candidate;
                    rawMatched = found;
                    if (!found.isEmpty()) break;
                }
            }
        }

        var rawSummary = new LinkedHashMap<String, Object>();
        rawSummary.put("batch_id", selectedBatch == null ? null : selectedBatch.toString());
        if (selectedBatch != null && (keyword == null || keyword.isBlank())) {
            try {
                var analysis = financeAnalysis.analysis(selectedBatch, from == null ? null : from.toString(), to == null ? null : to.toString());
                rawSummary.put("provisional_analysis_summary", analysis.get("summary"));
            } catch (RuntimeException ignored) {
                // Keep direct raw aggregation even if analysis fails on malformed rows.
            }
        }
        rawSummary.putAll(aggregateRawItems(rawMatched));
        out.put("raw_imported", rawSummary);

        // Layer 2: Formal ledger (finance_ledger_events)
        out.put("formal_ledger", aggregateLedger(requestedBatch, from, to, keyword));

        // Layer 3: Manual records (finance_manual_records)
        out.put("manual_records", aggregateManual(from, to, keyword));

        String summary = String.format("已完成三层财务聚合（原始导入 %d 笔，正式台账 %d 笔，手工记账 %d 笔）",
            rawMatched.size(),
            ((Number) ((Map<?, ?>) out.get("formal_ledger")).get("transaction_count")).intValue(),
            ((Number) ((Map<?, ?>) out.get("manual_records")).get("transaction_count")).intValue());
        return new ToolResult(true, false, summary, out);
    }

    private ToolResult browseByDate(JsonNode args, EvidenceCollector collector) {
        LocalDate from = optDate(args, "from");
        LocalDate to = optDate(args, "to");
        validateDateOrder(from, to);
        List<String> types = optStringList(args, "types");
        if (types.isEmpty()) types = DEFAULT_BROWSE_TYPES;
        int limit = boundInt(args, "limit", 30, 1, 50);

        var result = knowledge.query(new KnowledgeAccess.Query("", types, from, to, false, false, null, limit, 40000, "literal"));
        String asOf = Objects.toString(result.get("as_of"), null);
        var items = registerQueryResults(result, asOf, collector);
        var out = new LinkedHashMap<String, Object>();
        out.put("total", result.get("total"));
        out.put("counts", result.get("counts"));
        out.put("has_more", result.get("has_more"));
        out.put("items", items);
        return new ToolResult(true, false, "按日期浏览命中 " + items.size() + " 条记录（总计 " + result.get("total") + "）", out);
    }

    private ToolResult searchRecords(JsonNode args, EvidenceCollector collector) {
        String q = optText(args, "q");
        if (q == null) q = "";
        LocalDate from = optDate(args, "from");
        LocalDate to = optDate(args, "to");
        validateDateOrder(from, to);
        List<String> types = optStringList(args, "types");
        if (types.isEmpty()) types = new ArrayList<>(HistoryAnswerEvidence.TYPES);
        String requestedMatch = optText(args, "match");
        if (!"hybrid".equals(requestedMatch) && !"literal".equals(requestedMatch)) requestedMatch = "hybrid";
        int limit = boundInt(args, "limit", 20, 1, 50);

        String effectiveMatch = requestedMatch;
        Map<String, Object> result;
        try {
            result = knowledge.query(new KnowledgeAccess.Query(q, types, from, to, true, false, null, limit, 40000, requestedMatch));
        } catch (RuntimeException failure) {
            if ("literal".equals(requestedMatch)) throw failure;
            effectiveMatch = "literal";
            result = knowledge.query(new KnowledgeAccess.Query(q, types, from, to, true, false, null, limit, 40000, "literal"));
        }
        String asOf = Objects.toString(result.get("as_of"), null);
        var items = registerQueryResults(result, asOf, collector);
        var out = new LinkedHashMap<String, Object>();
        out.put("requested_match", requestedMatch);
        out.put("effective_match", effectiveMatch);
        out.put("total", result.get("total"));
        out.put("counts", result.get("counts"));
        out.put("has_more", result.get("has_more"));
        out.put("items", items);
        return new ToolResult(true, false, "检索命中 " + items.size() + " 条记录（match=" + effectiveMatch + "）", out);
    }

    private ToolResult readRecord(JsonNode args, EvidenceCollector collector) {
        String type = reqText(args, "type", "缺少记录类型 type");
        String id = reqText(args, "id", "缺少记录 id");
        String version = optText(args, "version");
        int start = boundInt(args, "start", 0, 0, Integer.MAX_VALUE);
        int maxChars = boundInt(args, "max_chars", 12000, 1, 25000);

        var read = knowledge.read(new KnowledgeAccess.Read(type, id, version, start, maxChars));
        String evidenceId = collector.registerRead(read, commands);
        var out = new LinkedHashMap<>(read);
        if (evidenceId != null) out.put("evidence_id", evidenceId);
        return new ToolResult(true, false, "已读取 " + type + ":" + id + (evidenceId != null ? "（证据 " + evidenceId + "）" : ""), out);
    }

    @SuppressWarnings("unchecked")
    private ToolResult queryHealthAndActivity(JsonNode args) {
        LocalDate today = LocalDate.now(SHANGHAI);
        LocalDate to = optDate(args, "to");
        LocalDate from = optDate(args, "from");
        if (to == null) to = today;
        if (from == null) from = to.minusDays(13);
        validateDateOrder(from, to);
        if (ChronoUnit.DAYS.between(from, to) > 730) {
            return new ToolResult(false, false, "单次健康与电脑活动查询范围最多 731 天，请分段查询。", Map.of("error_code", "RANGE_TOO_WIDE"));
        }

        var policy = health.knowledgePolicy();
        boolean healthEnabled = Boolean.TRUE.equals(policy.get("enabled"));
        Set<String> allowed = new LinkedHashSet<>();
        if (policy.get("allowed_metrics") instanceof List<?> list) {
            for (Object item : list) allowed.add(String.valueOf(item));
        }

        var out = new LinkedHashMap<String, Object>();
        out.put("from", from.toString());
        out.put("to", to.toString());
        out.put("health_ai_access_disabled", !healthEnabled);
        out.put("health_allowed_metrics", new ArrayList<>(allowed));

        if (!healthEnabled) {
            out.put("health_note", "健康数据 AI 访问权限当前未开启（health_knowledge_policy.enabled=false）；未读取任何健康指标数值。");
        } else {
            var workspace = statistics.read(from, to, null);
            var rawDays = (List<Map<String, Object>>) workspace.getOrDefault("days", List.of());
            var filteredDays = new ArrayList<Map<String, Object>>();
            int sleepDays = 0, stepsDays = 0, hrDays = 0, spo2Days = 0, stressDays = 0, workoutDays = 0;
            long sleepSum = 0, stepsSum = 0, workoutMinutesSum = 0, workoutCountSum = 0;
            double hrSum = 0, spo2Sum = 0, stressSum = 0;

            for (var day : rawDays) {
                var item = new LinkedHashMap<String, Object>();
                item.put("date", day.get("date"));
                boolean any = false;
                if (allowed.contains("sleep") && day.get("sleep_minutes") instanceof Number n) {
                    item.put("sleep_minutes", n.intValue());
                    sleepDays++;
                    sleepSum += n.longValue();
                    any = true;
                }
                if (allowed.contains("activity") && day.get("steps") instanceof Number n) {
                    item.put("steps", n.intValue());
                    stepsDays++;
                    stepsSum += n.longValue();
                    any = true;
                }
                if (allowed.contains("heart_rate") && day.get("heart_rate_avg_bpm") instanceof Number n) {
                    item.put("heart_rate_avg_bpm", n.doubleValue());
                    item.put("heart_rate_samples", day.get("heart_rate_samples"));
                    hrDays++;
                    hrSum += n.doubleValue();
                    any = true;
                }
                if (allowed.contains("spo2") && day.get("spo2_avg_pct") instanceof Number n) {
                    item.put("spo2_avg_pct", n.doubleValue());
                    item.put("spo2_samples", day.get("spo2_samples"));
                    spo2Days++;
                    spo2Sum += n.doubleValue();
                    any = true;
                }
                if (allowed.contains("stress") && day.get("stress_avg_score") instanceof Number n) {
                    item.put("stress_avg_score", n.doubleValue());
                    item.put("stress_samples", day.get("stress_samples"));
                    stressDays++;
                    stressSum += n.doubleValue();
                    any = true;
                }
                if (allowed.contains("workouts") && day.get("workout_count") instanceof Number c && c.longValue() > 0) {
                    item.put("workout_count", c.longValue());
                    item.put("workout_minutes", day.get("workout_minutes"));
                    workoutDays++;
                    workoutCountSum += c.longValue();
                    if (day.get("workout_minutes") instanceof Number wm) workoutMinutesSum += wm.longValue();
                    any = true;
                }
                if (any) filteredDays.add(item);
            }

            var healthSummary = new LinkedHashMap<String, Object>();
            healthSummary.put("note", "仅汇总已授权指标；无记录为缺失（null），不补零。");
            if (allowed.contains("sleep")) {
                healthSummary.put("sleep", Map.of("days_with_data", sleepDays,
                    "avg_sleep_minutes", sleepDays == 0 ? 0 : Math.round((sleepSum * 10.0) / sleepDays) / 10.0));
            }
            if (allowed.contains("activity")) {
                healthSummary.put("activity", Map.of("days_with_data", stepsDays,
                    "total_steps", stepsSum,
                    "avg_steps", stepsDays == 0 ? 0 : Math.round((stepsSum * 1.0) / stepsDays)));
            }
            if (allowed.contains("heart_rate")) {
                healthSummary.put("heart_rate", Map.of("days_with_data", hrDays,
                    "avg_bpm", hrDays == 0 ? 0 : Math.round((hrSum * 10.0) / hrDays) / 10.0));
            }
            if (allowed.contains("spo2")) {
                healthSummary.put("spo2", Map.of("days_with_data", spo2Days,
                    "avg_pct", spo2Days == 0 ? 0 : Math.round((spo2Sum * 10.0) / spo2Days) / 10.0));
            }
            if (allowed.contains("stress")) {
                healthSummary.put("stress", Map.of("days_with_data", stressDays,
                    "avg_score", stressDays == 0 ? 0 : Math.round((stressSum * 10.0) / stressDays) / 10.0));
            }
            if (allowed.contains("workouts")) {
                healthSummary.put("workouts", Map.of("days_with_data", workoutDays,
                    "total_sessions", workoutCountSum, "total_minutes", workoutMinutesSum));
            }
            out.put("health_summary", healthSummary);
            int maxDaily = 35;
            out.put("health_daily", filteredDays.size() > maxDaily
                ? filteredDays.subList(filteredDays.size() - maxDaily, filteredDays.size())
                : filteredDays);
            out.put("health_daily_truncated", filteredDays.size() > maxDaily);
        }

        // ManicTime foreground observations
        var mtDays = db.queryForList(
            "SELECT activity_date, total_seconds FROM manictime_days WHERE activity_date BETWEEN ? AND ? ORDER BY activity_date DESC",
            from, to).stream().map(CommandBus::normalize).toList();
        var topApps = db.queryForList("""
            SELECT application, sum(seconds)::bigint AS total_seconds, count(DISTINCT activity_date) AS active_days
            FROM manictime_observations
            WHERE activity_date BETWEEN ? AND ?
            GROUP BY application
            ORDER BY total_seconds DESC, application
            LIMIT 15
            """, from, to).stream().map(CommandBus::normalize).toList();
        long totalMtSeconds = 0;
        for (var d : mtDays) totalMtSeconds += ((Number) d.get("total_seconds")).longValue();

        out.put("manictime", Map.of(
            "note", "ManicTime 为电脑前台应用观测累计秒数，不等于工作效率或 Steam 游玩时长。",
            "days_with_data", mtDays.size(),
            "total_seconds", totalMtSeconds,
            "top_applications", topApps,
            "daily", mtDays.size() > 35 ? mtDays.subList(0, 35) : mtDays
        ));

        return new ToolResult(true, false,
            "已查询 " + from + " 至 " + to + " 的健康与活动（health_enabled=" + healthEnabled + "，ManicTime " + mtDays.size() + " 天）", out);
    }

    private ToolResult queryProjectsAndTasks(JsonNode args) {
        String status = optText(args, "status");
        UUID projectId = optUuid(args, "project_id");
        boolean includeTasks = !args.has("include_tasks") || args.path("include_tasks").asBoolean(true);

        String projectStatusFilter = status != null && Set.of("active", "paused", "completed", "archived").contains(status) ? status : null;
        String taskStatusFilter = status != null && Set.of("todo", "doing", "done").contains(status) ? status : null;

        var projects = db.queryForList("""
            SELECT p.id, p.title, p.description, p.status, p.start_date, p.end_date, p.completed_at, p.revision, p.updated_at,
                   (SELECT count(*) FROM tasks t WHERE t.project_id=p.id) AS tasks_total,
                   (SELECT count(*) FROM tasks t WHERE t.project_id=p.id AND t.status='done') AS tasks_done,
                   (SELECT count(*) FROM understanding_associations a
                    WHERE a.status='accepted'
                      AND coalesce(a.bound_target_type, a.target_type)='project'
                      AND coalesce(a.bound_target_id, a.target_id)=p.id) AS linked_records_count
            FROM projects p
            WHERE (?::text IS NULL OR p.status = ?)
              AND (?::uuid IS NULL OR p.id = ?)
            ORDER BY (p.status='active') DESC, (p.status='paused') DESC, p.updated_at DESC, p.id
            LIMIT 100
            """, projectStatusFilter, projectStatusFilter, projectId, projectId)
            .stream().map(CommandBus::normalize).toList();

        var out = new LinkedHashMap<String, Object>();
        out.put("projects", projects);

        List<Map<String, Object>> tasks = List.of();
        if (includeTasks) {
            tasks = db.queryForList("""
                SELECT t.id, t.title, t.notes, t.project_id, p.title AS project_title,
                       t.status, t.planned_date, t.completed_at, t.revision, t.updated_at
                FROM tasks t
                LEFT JOIN projects p ON p.id=t.project_id
                WHERE (?::uuid IS NULL OR t.project_id = ?)
                  AND (?::text IS NULL OR t.status = ?)
                ORDER BY (t.status='doing') DESC, (t.status='todo') DESC, t.planned_date ASC NULLS LAST, t.updated_at DESC, t.id
                LIMIT 200
                """, projectId, projectId, taskStatusFilter, taskStatusFilter)
                .stream().map(CommandBus::normalize).toList();
            out.put("tasks", tasks);
        }

        return new ToolResult(true, false, "已读取 " + projects.size() + " 个项目" + (includeTasks ? "、" + tasks.size() + " 条待办" : ""), out);
    }

    private ToolResult readMemories(JsonNode args, EvidenceCollector collector) {
        String q = optText(args, "q");
        String kind = optText(args, "kind");
        int limit = boundInt(args, "limit", 40, 1, 100);

        var sql = new StringBuilder("""
            SELECT id, claim, kind, status, source_type, source_id, source_revision,
                   origin, basis, observed_on, observed_basis, revision, created_at, updated_at
            FROM memory_items
            WHERE status='active'
            """);
        var params = new ArrayList<Object>();
        if (kind != null && !kind.isBlank()) {
            sql.append(" AND kind=?");
            params.add(kind);
        }
        if (q != null && !q.isBlank()) {
            sql.append(" AND claim ILIKE ?");
            params.add("%" + q + "%");
        }
        sql.append(" ORDER BY observed_on DESC NULLS LAST, created_at DESC, id LIMIT ?");
        params.add(limit);

        var rows = db.queryForList(sql.toString(), params.toArray()).stream().map(CommandBus::normalize).toList();
        if (rows.size() <= 20) {
            for (var row : rows) {
                registerDirectItem("memory", row, row.get("claim"), row.get("observed_on"),
                    Objects.toString(row.get("observed_basis"), "unknown"), "human_confirmed_claim", collector);
            }
        }
        return new ToolResult(true, false, "已读取 " + rows.size() + " 条 active 长期记忆", Map.of("items", rows));
    }

    private ToolResult getSystemConfig() {
        var sel = aiSettings.selection();
        var aiRuntime = new LinkedHashMap<String, Object>();
        aiRuntime.put("provider", sel.provider());
        aiRuntime.put("model", sel.model());
        aiRuntime.put("effort", sel.effort());
        aiRuntime.put("paused", aiSettings.paused());
        aiRuntime.put("revision", sel.settings_revision());

        var data = new LinkedHashMap<String, Object>();
        data.put("ai_runtime", aiRuntime);
        data.put("understanding", understanding.settings());
        data.put("health_policy", health.knowledgePolicy());
        return new ToolResult(true, false, "已读取系统配置（ai_runtime / understanding / health_policy）", data);
    }

    private List<UUID> resolveRawBatches(List<Map<String, Object>> batches, UUID requestedBatch, boolean allBatches) {
        if (requestedBatch != null) return List.of(requestedBatch);
        var ids = new ArrayList<UUID>(batches.size());
        for (var b : batches) ids.add(UUID.fromString(b.get("id").toString()));
        return ids;
    }

    private List<Map<String, Object>> scanRawBatch(
            UUID batchId,
            LocalDate from,
            LocalDate to,
            String keyword,
            String directionFilter,
            BigDecimal minAmount,
            BigDecimal maxAmount) {
        var rows = db.queryForList(
            "SELECT id, batch_id, platform, transaction_id, direction, last_time, search_text, payload FROM finance_groups WHERE batch_id=? ORDER BY last_time DESC, id",
            batchId);
        var matched = new ArrayList<Map<String, Object>>();
        String kw = keyword == null ? "" : keyword.strip().toLowerCase(Locale.ROOT);
        for (var row : rows) {
            Map<String, Object> payload = commands.decode(Objects.toString(row.get("payload"), "{}"));
            List<?> observations = payload.get("observations") instanceof List<?> list ? list : List.of();
            String time = "";
            String status = "";
            String amountStr = "";
            String obsDirection = Objects.toString(row.get("direction"), "");
            StringBuilder counterparties = new StringBuilder();
            String description = "";
            String rawCategory = "";
            var rawText = new StringBuilder();

            for (Object rawObs : observations) {
                if (!(rawObs instanceof Map<?, ?> obs)) continue;
                Map<?, ?> norm = obs.get("normalized") instanceof Map<?, ?> m ? m : Map.of();
                Map<?, ?> raw = obs.get("raw") instanceof Map<?, ?> m ? m : Map.of();
                if (time.isBlank()) time = Objects.toString(norm.get("time"), "").strip();
                if (status.isBlank()) status = Objects.toString(norm.get("status"), "").strip();
                if (amountStr.isBlank()) amountStr = Objects.toString(norm.get("amount"), "").strip();
                if (obsDirection.isBlank()) obsDirection = Objects.toString(norm.get("direction"), "").strip();

                String cp = Objects.toString(obs.get("counterparty"), "").strip();
                if (!cp.isBlank() && counterparties.indexOf(cp) < 0) {
                    if (!counterparties.isEmpty()) counterparties.append("、");
                    counterparties.append(cp);
                }
                if (description.isBlank()) {
                    for (String k : DESCRIPTION_KEYS) {
                        String val = Objects.toString(raw.get(k), "").replaceAll("\\s+", " ").strip();
                        if (!val.isBlank()) {
                            description = val;
                            break;
                        }
                    }
                }
                if (rawCategory.isBlank()) {
                    for (String k : CATEGORY_KEYS) {
                        String val = Objects.toString(raw.get(k), "").strip();
                        if (!val.isBlank()) {
                            rawCategory = val;
                            break;
                        }
                    }
                }
                rawText.append(' ').append(cp).append(' ').append(raw);
            }
            if (time.isBlank()) time = Objects.toString(row.get("last_time"), "").strip();
            LocalDate date = parsePrefixDate(time);
            if (from != null && (date == null || date.isBefore(from))) continue;
            if (to != null && (date == null || date.isAfter(to))) continue;

            BigDecimal amount = parseDecimal(amountStr);
            if (minAmount != null && (amount == null || amount.compareTo(minAmount) < 0)) continue;
            if (maxAmount != null && (amount == null || amount.compareTo(maxAmount) > 0)) continue;

            String classifiedDir = classifyRawDirection(obsDirection, status, rawCategory + " " + description);
            if (!"all".equals(directionFilter) && !directionFilter.equals(classifiedDir)) continue;

            String merchant = counterparties.isEmpty() ? "" : counterparties.toString();
            if (!kw.isEmpty()) {
                String haystack = (merchant + " " + description + " " + rawCategory + " " + row.get("platform") + " " + status + " " + row.get("transaction_id") + " " + Objects.toString(row.get("search_text"), "") + " " + rawText)
                    .toLowerCase(Locale.ROOT);
                if (!haystack.contains(kw)) continue;
            }

            var item = new LinkedHashMap<String, Object>();
            item.put("id", row.get("id").toString());
            item.put("batch_id", row.get("batch_id").toString());
            item.put("platform", row.get("platform"));
            item.put("transaction_id", row.get("transaction_id"));
            item.put("time", time);
            item.put("date", date == null ? null : date.toString());
            item.put("amount", amount);
            item.put("merchant", merchant);
            item.put("description", description);
            item.put("category", rawCategory);
            item.put("direction", obsDirection);
            item.put("classified_direction", classifiedDir);
            item.put("status", status);
            matched.add(item);
        }
        return matched;
    }

    private Map<String, Object> queryLedgerRows(
            UUID batchId,
            LocalDate from,
            LocalDate to,
            String keyword,
            String directionFilter,
            BigDecimal minAmount,
            BigDecimal maxAmount,
            int limit,
            int offset,
            EvidenceCollector collector) {
        var where = new StringBuilder(" WHERE active AND kind<>'duplicate'");
        var params = new ArrayList<Object>();
        if (batchId != null) {
            where.append(" AND batch_id=?");
            params.add(batchId);
        }
        if (from != null) {
            where.append(" AND event_date>=?");
            params.add(from);
        }
        if (to != null) {
            where.append(" AND event_date<=?");
            params.add(to);
        }
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (title ILIKE ? OR category ILIKE ?)");
            params.add("%" + keyword.strip() + "%");
            params.add("%" + keyword.strip() + "%");
        }
        if ("expense".equals(directionFilter)) where.append(" AND kind='expense'");
        else if ("refund".equals(directionFilter)) where.append(" AND kind='refund'");
        else if ("transfer".equals(directionFilter)) where.append(" AND kind='own_transfer'");
        else if ("income".equals(directionFilter)) where.append(" AND false");

        if (minAmount != null) {
            where.append(" AND amount>=?");
            params.add(minAmount);
        }
        if (maxAmount != null) {
            where.append(" AND amount<=?");
            params.add(maxAmount);
        }

        Long totalObj = db.queryForObject("SELECT count(*) FROM finance_ledger_events" + where, Long.class, params.toArray());
        long total = totalObj == null ? 0L : totalObj;

        var pageParams = new ArrayList<>(params);
        pageParams.add(limit);
        pageParams.add(offset);
        var rows = db.queryForList(
            "SELECT id, batch_id, group_id, kind, event_date, amount, title, category, origin, revision FROM finance_ledger_events"
                + where + " ORDER BY event_date DESC, id LIMIT ? OFFSET ?",
            pageParams.toArray()).stream().map(CommandBus::normalize).toList();

        if (rows.size() <= 15) {
            for (var row : rows) {
                String evId = registerDirectItem("finance_ledger_event", row, row.get("title"), row.get("event_date"),
                    "event_date", "ledger_fact", collector);
                if (evId != null) row.put("evidence_id", evId);
            }
        }
        return Map.of(
            "layer", "formal_ledger_events",
            "total_matched", total,
            "offset", offset,
            "limit", limit,
            "items", rows
        );
    }

    private Map<String, Object> queryManualRows(
            LocalDate from,
            LocalDate to,
            String keyword,
            String directionFilter,
            BigDecimal minAmount,
            BigDecimal maxAmount,
            int limit,
            int offset,
            EvidenceCollector collector) {
        var where = new StringBuilder(" WHERE deleted_at IS NULL");
        var params = new ArrayList<Object>();
        if (from != null) {
            where.append(" AND event_date>=?");
            params.add(from);
        }
        if (to != null) {
            where.append(" AND event_date<=?");
            params.add(to);
        }
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (title ILIKE ? OR category ILIKE ? OR note ILIKE ?)");
            String like = "%" + keyword.strip() + "%";
            params.add(like);
            params.add(like);
            params.add(like);
        }
        if (Set.of("expense", "income", "refund", "transfer").contains(directionFilter)) {
            where.append(" AND kind=?");
            params.add(directionFilter);
        }
        if (minAmount != null) {
            where.append(" AND amount>=?");
            params.add(minAmount);
        }
        if (maxAmount != null) {
            where.append(" AND amount<=?");
            params.add(maxAmount);
        }

        Long totalObj = db.queryForObject("SELECT count(*) FROM finance_manual_records" + where, Long.class, params.toArray());
        long total = totalObj == null ? 0L : totalObj;

        var pageParams = new ArrayList<>(params);
        pageParams.add(limit);
        pageParams.add(offset);
        var rows = db.queryForList(
            "SELECT id, event_date, title, kind, amount, category, note, revision FROM finance_manual_records"
                + where + " ORDER BY event_date DESC, id LIMIT ? OFFSET ?",
            pageParams.toArray()).stream().map(CommandBus::normalize).toList();

        if (rows.size() <= 15) {
            for (var row : rows) {
                String evId = registerDirectItem("finance_manual_record", row, row.get("note"), row.get("event_date"),
                    "event_date", "manual_finance", collector);
                if (evId != null) row.put("evidence_id", evId);
            }
        }
        return Map.of(
            "layer", "manual_finance_records",
            "total_matched", total,
            "offset", offset,
            "limit", limit,
            "items", rows
        );
    }

    private Map<String, Object> aggregateRawItems(List<Map<String, Object>> items) {
        BigDecimal expenseTotal = BigDecimal.ZERO;
        BigDecimal incomeTotal = BigDecimal.ZERO;
        BigDecimal refundTotal = BigDecimal.ZERO;
        BigDecimal transferTotal = BigDecimal.ZERO;
        var byMonth = new TreeMap<String, MonthBucket>();
        var byCategory = new HashMap<String, AggBucket>();
        var byMerchant = new HashMap<String, AggBucket>();
        var expenseList = new ArrayList<Map<String, Object>>();

        for (var item : items) {
            BigDecimal amount = item.get("amount") instanceof BigDecimal bd ? bd : BigDecimal.ZERO;
            String dir = Objects.toString(item.get("classified_direction"), "other");
            String date = Objects.toString(item.get("date"), "");
            String month = date.length() >= 7 ? date.substring(0, 7) : "unknown";
            var mb = byMonth.computeIfAbsent(month, k -> new MonthBucket());
            mb.count++;

            if ("expense".equals(dir)) {
                expenseTotal = expenseTotal.add(amount);
                mb.expense = mb.expense.add(amount);
                String cat = Objects.toString(item.get("category"), "");
                if (cat.isBlank()) cat = "未分类";
                byCategory.computeIfAbsent(cat, AggBucket::new).add(amount);
                String merchant = Objects.toString(item.get("merchant"), "");
                if (merchant.isBlank()) merchant = "交易对方未填";
                byMerchant.computeIfAbsent(merchant, AggBucket::new).add(amount);
                expenseList.add(item);
            } else if ("income".equals(dir)) {
                incomeTotal = incomeTotal.add(amount);
                mb.income = mb.income.add(amount);
            } else if ("refund".equals(dir)) {
                refundTotal = refundTotal.add(amount);
                mb.refund = mb.refund.add(amount);
            } else if ("transfer".equals(dir)) {
                transferTotal = transferTotal.add(amount);
            }
        }

        expenseList.sort(Comparator.comparing((Map<String, Object> m) ->
            m.get("amount") instanceof BigDecimal bd ? bd : BigDecimal.ZERO).reversed());

        var result = new LinkedHashMap<String, Object>();
        result.put("expense_total", expenseTotal.setScale(2, RoundingMode.HALF_UP));
        result.put("income_total", incomeTotal.setScale(2, RoundingMode.HALF_UP));
        result.put("refund_total", refundTotal.setScale(2, RoundingMode.HALF_UP));
        result.put("transfer_total", transferTotal.setScale(2, RoundingMode.HALF_UP));
        result.put("transaction_count", items.size());
        result.put("by_month", byMonth.entrySet().stream().map(e -> Map.<String, Object>of(
            "month", e.getKey(),
            "expense", e.getValue().expense.setScale(2, RoundingMode.HALF_UP),
            "income", e.getValue().income.setScale(2, RoundingMode.HALF_UP),
            "refund", e.getValue().refund.setScale(2, RoundingMode.HALF_UP),
            "count", e.getValue().count)).toList());
        result.put("top_categories", topBuckets(byCategory.values(), 15));
        result.put("top_merchants", topBuckets(byMerchant.values(), 15));
        result.put("largest_expenses", expenseList.subList(0, Math.min(10, expenseList.size())));
        return result;
    }

    private Map<String, Object> aggregateLedger(UUID batchId, LocalDate from, LocalDate to, String keyword) {
        var where = new StringBuilder(" WHERE active AND kind<>'duplicate'");
        var params = new ArrayList<Object>();
        if (batchId != null) {
            where.append(" AND batch_id=?");
            params.add(batchId);
        }
        if (from != null) {
            where.append(" AND event_date>=?");
            params.add(from);
        }
        if (to != null) {
            where.append(" AND event_date<=?");
            params.add(to);
        }
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (title ILIKE ? OR category ILIKE ?)");
            params.add("%" + keyword.strip() + "%");
            params.add("%" + keyword.strip() + "%");
        }

        var byKind = db.queryForList(
            "SELECT kind, count(*) AS count, coalesce(sum(amount),0) AS total FROM finance_ledger_events" + where + " GROUP BY kind",
            params.toArray()).stream().map(CommandBus::normalize).toList();
        var byMonth = db.queryForList(
            "SELECT to_char(event_date,'YYYY-MM') AS month, kind, count(*) AS count, coalesce(sum(amount),0) AS total FROM finance_ledger_events"
                + where + " GROUP BY 1, 2 ORDER BY 1, 2",
            params.toArray()).stream().map(CommandBus::normalize).toList();
        var topCats = db.queryForList(
            "SELECT category, count(*) AS count, coalesce(sum(amount),0) AS total FROM finance_ledger_events"
                + where + " AND kind='expense' GROUP BY category ORDER BY total DESC, category LIMIT 15",
            params.toArray()).stream().map(CommandBus::normalize).toList();

        long txCount = 0;
        for (var r : byKind) txCount += ((Number) r.get("count")).longValue();
        return Map.of(
            "transaction_count", txCount,
            "by_kind", byKind,
            "by_month", byMonth,
            "top_categories", topCats
        );
    }

    private Map<String, Object> aggregateManual(LocalDate from, LocalDate to, String keyword) {
        var where = new StringBuilder(" WHERE deleted_at IS NULL");
        var params = new ArrayList<Object>();
        if (from != null) {
            where.append(" AND event_date>=?");
            params.add(from);
        }
        if (to != null) {
            where.append(" AND event_date<=?");
            params.add(to);
        }
        if (keyword != null && !keyword.isBlank()) {
            where.append(" AND (title ILIKE ? OR category ILIKE ? OR note ILIKE ?)");
            String like = "%" + keyword.strip() + "%";
            params.add(like);
            params.add(like);
            params.add(like);
        }

        var byKind = db.queryForList(
            "SELECT kind, count(*) AS count, coalesce(sum(amount),0) AS total FROM finance_manual_records" + where + " GROUP BY kind",
            params.toArray()).stream().map(CommandBus::normalize).toList();
        var byMonth = db.queryForList(
            "SELECT to_char(event_date,'YYYY-MM') AS month, kind, count(*) AS count, coalesce(sum(amount),0) AS total FROM finance_manual_records"
                + where + " GROUP BY 1, 2 ORDER BY 1, 2",
            params.toArray()).stream().map(CommandBus::normalize).toList();
        var topCats = db.queryForList(
            "SELECT category, count(*) AS count, coalesce(sum(amount),0) AS total FROM finance_manual_records"
                + where + " AND kind='expense' GROUP BY category ORDER BY total DESC, category LIMIT 15",
            params.toArray()).stream().map(CommandBus::normalize).toList();

        long txCount = 0;
        for (var r : byKind) txCount += ((Number) r.get("count")).longValue();
        return Map.of(
            "transaction_count", txCount,
            "by_kind", byKind,
            "by_month", byMonth,
            "top_categories", topCats
        );
    }

    private List<Map<String, Object>> registerQueryResults(Map<String, Object> result, String asOf, EvidenceCollector collector) {
        var items = new ArrayList<Map<String, Object>>();
        if (!(result.get("items") instanceof List<?> rawList)) return items;
        for (Object raw : rawList) {
            if (!(raw instanceof Map<?, ?> map)) continue;
            var item = new LinkedHashMap<String, Object>();
            map.forEach((k, v) -> item.put(String.valueOf(k), v));
            String evId = collector.registerQueryHit(item, asOf, commands);
            if (evId != null) item.put("evidence_id", evId);
            items.add(item);
        }
        return items;
    }

    private String registerDirectItem(
            String type,
            Map<String, Object> row,
            Object body,
            Object date,
            String dateBasis,
            String evidenceClass,
            EvidenceCollector collector) {
        String id = Objects.toString(row.get("id"), "");
        if (id.isBlank()) return null;
        try {
            var read = knowledge.read(new KnowledgeAccess.Read(type, id, null, 0, 2000));
            return collector.registerRead(read, commands);
        } catch (RuntimeException ignored) {
            var synthetic = new LinkedHashMap<String, Object>();
            synthetic.put("reference", Map.of("type", type, "id", id, "version", Objects.toString(row.get("revision"), "1")));
            synthetic.put("title", Objects.toString(row.get("title"), Objects.toString(row.get("claim"), type + ":" + id)));
            synthetic.put("date", date == null ? null : date.toString());
            synthetic.put("date_basis", date == null ? "unknown" : dateBasis);
            synthetic.put("evidence_class", evidenceClass);
            synthetic.put("fields", row);
            synthetic.put("text", Objects.toString(body, ""));
            return collector.registerStructured(synthetic, sha256(id), commands, true);
        }
    }

    private Map<String, Object> singleRow(String sql) {
        var rows = db.queryForList(sql);
        return rows.isEmpty() ? new LinkedHashMap<>() : CommandBus.normalize(rows.get(0));
    }

    private static String classifyRawDirection(String direction, String status, String signal) {
        String merged = (status + " " + signal).toLowerCase(Locale.ROOT);
        if (merged.contains("退款") || merged.contains("退货") || merged.contains("退回") || merged.contains("refund")) {
            return "refund";
        }
        if (merged.contains("转账") || merged.contains("提现") || merged.contains("充值") || merged.contains("零钱")
            || merged.contains("还款") || "不计收支".equals(direction)) {
            return "transfer";
        }
        if ("支出".equals(direction)) return "expense";
        if ("收入".equals(direction)) return "income";
        return "other";
    }

    private static List<Map<String, Object>> topBuckets(Collection<AggBucket> buckets, int limit) {
        return buckets.stream()
            .sorted(Comparator.comparing((AggBucket b) -> b.amount).reversed().thenComparing(b -> b.key))
            .limit(limit)
            .map(b -> Map.<String, Object>of(
                "key", b.key,
                "amount", b.amount.setScale(2, RoundingMode.HALF_UP),
                "count", b.count))
            .toList();
    }

    private static final class MonthBucket {
        BigDecimal expense = BigDecimal.ZERO;
        BigDecimal income = BigDecimal.ZERO;
        BigDecimal refund = BigDecimal.ZERO;
        int count;
    }

    private static final class AggBucket {
        final String key;
        BigDecimal amount = BigDecimal.ZERO;
        int count;

        AggBucket(String key) {
            this.key = key;
        }

        void add(BigDecimal v) {
            this.amount = this.amount.add(v);
            this.count++;
        }
    }

    static String stripSqlComments(String sql) {
        var out = new StringBuilder(sql.length());
        boolean inSingle = false;
        boolean inDouble = false;
        int n = sql.length();
        for (int i = 0; i < n; i++) {
            char c = sql.charAt(i);
            char next = i + 1 < n ? sql.charAt(i + 1) : '\0';
            if (!inSingle && !inDouble) {
                if (c == '-' && next == '-') {
                    while (i < n && sql.charAt(i) != '\n') i++;
                    out.append(' ');
                    continue;
                }
                if (c == '/' && next == '*') {
                    i += 2;
                    while (i + 1 < n && !(sql.charAt(i) == '*' && sql.charAt(i + 1) == '/')) i++;
                    i++;
                    out.append(' ');
                    continue;
                }
            }
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble;
            }
            out.append(c);
        }
        return out.toString();
    }

    private static void validateDateOrder(LocalDate from, LocalDate to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new ApiException(400, "INVALID_DATE_RANGE", "起始日期不能晚于结束日期。");
        }
    }

    private static LocalDate optDate(JsonNode args, String field) {
        JsonNode node = args.get(field);
        if (node == null || node.isNull() || node.asText().isBlank()) return null;
        try {
            return LocalDate.parse(node.asText().strip());
        } catch (DateTimeParseException e) {
            throw new ApiException(400, "INVALID_DATE", field + " 日期格式请使用 YYYY-MM-DD。");
        }
    }

    private static LocalDate parsePrefixDate(String value) {
        if (value == null || value.length() < 10) return null;
        try {
            return LocalDate.parse(value.substring(0, 10));
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static LocalDate parseStoredDate(Object value) {
        if (value == null) return null;
        if (value instanceof Date d) return d.toLocalDate();
        return LocalDate.parse(value.toString());
    }

    private static String optText(JsonNode args, String field) {
        JsonNode node = args.get(field);
        return node == null || node.isNull() ? null : node.asText();
    }

    private static String reqText(JsonNode args, String field, String error) {
        String value = optText(args, field);
        if (value == null || value.isBlank()) throw new ApiException(400, "INVALID_REQUEST", error);
        return value.strip();
    }

    private static UUID optUuid(JsonNode args, String field) {
        String text = optText(args, field);
        if (text == null || text.isBlank()) return null;
        try {
            return UUID.fromString(text.strip());
        } catch (IllegalArgumentException e) {
            throw new ApiException(400, "INVALID_REQUEST", field + " UUID 格式无效。");
        }
    }

    private static BigDecimal optDecimal(JsonNode args, String field) {
        JsonNode node = args.get(field);
        if (node == null || node.isNull()) return null;
        if (node.isNumber()) return node.decimalValue();
        String s = node.asText().strip();
        return s.isBlank() ? null : parseDecimal(s);
    }

    private static BigDecimal parseDecimal(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return new BigDecimal(s.replaceAll("[¥￥,]", "").strip());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Boolean optBoolean(JsonNode args, String field) {
        JsonNode node = args.get(field);
        return node == null || node.isNull() ? null : node.asBoolean();
    }

    private static Integer optInt(JsonNode args, String field) {
        JsonNode node = args.get(field);
        return node == null || node.isNull() ? null : node.asInt();
    }

    private static int boundInt(JsonNode args, String field, int fallback, int min, int max) {
        JsonNode node = args.get(field);
        if (node == null || node.isNull()) return fallback;
        int val = node.asInt(fallback);
        return Math.max(min, Math.min(max, val));
    }

    private static List<String> optStringList(JsonNode args, String field) {
        JsonNode node = args.get(field);
        if (node == null || !node.isArray()) return List.of();
        var list = new ArrayList<String>();
        for (JsonNode item : node) {
            if (item.isTextual() && !item.asText().isBlank()) list.add(item.asText().strip());
        }
        return list;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
