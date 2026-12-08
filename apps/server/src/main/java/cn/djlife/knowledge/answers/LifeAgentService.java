package cn.djlife.knowledge.answers;

import cn.djlife.platform.CommandBus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/** Autonomous multi-step Personal Life Agent ("问我的生活") tool loop. */
@Service
public class LifeAgentService {
    public static final int MAX_STEPS = 6;
    public static final int MAX_TRANSCRIPT_CHARS = 100000;
    public static final int MAX_TOOL_RESULT_CHARS = 28000;
    private static final int MAX_HISTORY_CHARS = 6000;
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    @FunctionalInterface
    public interface StepInvoker {
        JsonNode invoke(int step, String inputJson) throws Exception;
    }

    @FunctionalInterface
    public interface ProgressUpdater {
        void update(String stage, String message);
    }

    public record AgentOutcome(Map<String, Object> plan, Map<String, Object> evidence, ObjectNode answer) {}

    private final JdbcTemplate db;
    private final CommandBus commands;
    private final ObjectMapper json;
    private final LifeAgentTools tools;

    public LifeAgentService(JdbcTemplate db, CommandBus commands, ObjectMapper json, LifeAgentTools tools) {
        this.db = db;
        this.commands = commands;
        this.json = json;
        this.tools = tools;
    }

    public boolean developerMode(UUID conversationId, String question) {
        // A name in user-controlled conversation text is not authentication. Developer tools
        // are intentionally unavailable from the Life Agent until a server-side capability exists.
        return false;
    }

    public AgentOutcome run(
            UUID conversationId,
            UUID turnId,
            String question,
            Map<String, Object> parentContext,
            StepInvoker invokeStep,
            ProgressUpdater progressUpdater) throws Exception {
        var collector = new LifeAgentTools.EvidenceCollector();
        boolean devMode = developerMode(conversationId, question);
        var history = recentHistory(conversationId, turnId);

        var coverageResult = tools.execute("inspect_data_coverage", json.createObjectNode(), devMode, collector);
        var transcript = new ArrayList<Map<String, Object>>();
        var trace = new ArrayList<Map<String, Object>>();
        var actionsTaken = new ArrayList<Map<String, Object>>();

        JsonNode finalResponse = null;
        int stepsExecuted = 0;

        for (int step = 1; step <= MAX_STEPS; step++) {
            stepsExecuted = step;
            notifyProgress(progressUpdater, "plan", "第 " + step + " 轮思考与检索…");
            String stepInput = buildStepInput(step, false, question, parentContext, devMode, history,
                coverageResult.data(), transcript, collector);
            JsonNode response = invokeStep.invoke(step, stepInput);
            String mode = response.path("mode").asText("final");
            String thought = response.path("thought").asText("");
            JsonNode toolCalls = response.path("tool_calls");
            String text = response.path("text").asText("");

            if ("tool_calls".equals(mode) && toolCalls.isArray() && !toolCalls.isEmpty()) {
                var executedResults = executeToolCalls(step, toolCalls, devMode, collector, trace, actionsTaken, progressUpdater);
                var stepRecord = new LinkedHashMap<String, Object>();
                stepRecord.put("step", step);
                stepRecord.put("thought", thought);
                stepRecord.put("tool_results", executedResults);
                transcript.add(stepRecord);

                if (step < MAX_STEPS) {
                    continue;
                }
                if (text.isBlank()) {
                    stepsExecuted = step + 1;
                    notifyProgress(progressUpdater, "answer", "已完成多轮探索，正在综合证据生成最终回答…");
                    String synthesisInput = buildStepInput(stepsExecuted, true, question, parentContext, devMode, history,
                        coverageResult.data(), transcript, collector);
                    finalResponse = invokeStep.invoke(stepsExecuted, synthesisInput);
                    break;
                }
            }
            finalResponse = response;
            break;
        }

        if (finalResponse == null) {
            finalResponse = json.createObjectNode();
        }
        String finalText = finalResponse.path("text").asText("").strip();
        if (finalText.isBlank()) {
            finalText = buildFallbackSummary(finalResponse.path("thought").asText(""), trace);
        }

        var validatedCitations = validateCitations(finalResponse.path("citations"), collector);
        var limitations = normalizeLimitations(finalResponse.path("limitations"));

        ObjectNode answer = json.createObjectNode();
        answer.put("text", finalText);
        answer.set("citations", validatedCitations);
        answer.set("limitations", limitations);
        answer.put("developer_mode", devMode);
        answer.set("agent_trace", json.valueToTree(trace));
        answer.set("actions_taken", json.valueToTree(actionsTaken));

        var items = collector.items();
        String contextText = encodeContextText(items);
        var evidenceCoverage = new LinkedHashMap<String, Object>();
        evidenceCoverage.put("agent_mode", true);
        evidenceCoverage.put("steps", stepsExecuted);
        evidenceCoverage.put("developer_mode", devMode);
        evidenceCoverage.put("tool_calls_count", trace.size());
        evidenceCoverage.put("included_sources", items.size());

        var evidence = new LinkedHashMap<String, Object>();
        evidence.put("items", items);
        evidence.put("paths", List.of());
        evidence.put("coverage", evidenceCoverage);
        evidence.put("context_text", contextText);
        evidence.put("context_hash", sha256(contextText));

        var plan = new LinkedHashMap<String, Object>();
        plan.put("queries", List.of());
        plan.put("relation_hops", 0);
        plan.put("reason", "agent_autonomous_loop");
        plan.put("steps", stepsExecuted);
        plan.put("developer_mode", devMode);

        return new AgentOutcome(plan, evidence, answer);
    }

    private List<Map<String, Object>> executeToolCalls(
            int step,
            JsonNode toolCalls,
            boolean devMode,
            LifeAgentTools.EvidenceCollector collector,
            List<Map<String, Object>> trace,
            List<Map<String, Object>> actionsTaken,
            ProgressUpdater progressUpdater) {
        var names = new ArrayList<String>();
        for (JsonNode call : toolCalls) {
            String toolName = call.path("tool").asText("").strip();
            if (!toolName.isBlank()) names.add(toolName);
        }
        if (!names.isEmpty()) {
            notifyProgress(progressUpdater, "evidence", "第 " + step + " 轮探索：调用 " + String.join("、", names));
        }

        var results = new ArrayList<Map<String, Object>>();
        for (JsonNode call : toolCalls) {
            String toolName = call.path("tool").asText("").strip();
            String argsJsonStr = call.path("arguments_json").asText("{}");
            JsonNode argsNode;
            LifeAgentTools.ToolResult res;
            try {
                argsNode = argsJsonStr.isBlank() ? json.createObjectNode() : json.readTree(argsJsonStr);
                res = tools.execute(toolName, argsNode, devMode, collector);
            } catch (Exception parseError) {
                argsNode = json.createObjectNode();
                res = new LifeAgentTools.ToolResult(false, false,
                    "工具参数 JSON 解析失败: " + parseError.getMessage(),
                    Map.of("error_code", "INVALID_ARGUMENTS_JSON", "raw", HistoryAnswerEvidence.prefix(argsJsonStr, 500)));
            }

            var traceEntry = new LinkedHashMap<String, Object>();
            traceEntry.put("step", step);
            traceEntry.put("tool", toolName);
            traceEntry.put("arguments", argsNode);
            traceEntry.put("ok", res.ok());
            traceEntry.put("summary", res.summary());
            traceEntry.put("mutated", res.mutated());
            trace.add(traceEntry);

            if (res.mutated()) {
                actionsTaken.add(Map.of("step", step, "tool", toolName, "summary", res.summary()));
            }

            var stepResult = new LinkedHashMap<String, Object>();
            stepResult.put("tool", toolName);
            stepResult.put("ok", res.ok());
            stepResult.put("mutated", res.mutated());
            stepResult.put("summary", res.summary());
            stepResult.put("data", boundToolData(res.data()));
            results.add(stepResult);
        }
        return results;
    }

    private Object boundToolData(Object data) {
        if (data == null) return null;
        String encoded = commands.encode(data);
        if (encoded.length() <= MAX_TOOL_RESULT_CHARS) return data;
        return Map.of(
            "truncated", true,
            "original_chars", encoded.length(),
            "preview", HistoryAnswerEvidence.prefix(encoded, MAX_TOOL_RESULT_CHARS - 200)
        );
    }

    private String buildStepInput(
            int step,
            boolean forceFinal,
            String question,
            Map<String, Object> parentContext,
            boolean devMode,
            List<Map<String, Object>> history,
            Object dataCoverage,
            List<Map<String, Object>> transcript,
            LifeAgentTools.EvidenceCollector collector) {
        var trimmedTranscript = trimTranscript(transcript);
        var input = new LinkedHashMap<String, Object>();
        input.put("today", LocalDate.now(SHANGHAI).toString());
        input.put("timezone", "Asia/Shanghai");
        input.put("developer_mode", devMode);
        input.put("step", step);
        input.put("max_steps", MAX_STEPS);
        input.put("available_tools", List.of(
            "inspect_data_coverage", "query_finance", "aggregate_finance", "browse_by_date",
            "search_records", "read_record", "query_health_and_activity",
            "query_projects_and_tasks", "read_memories", "get_system_config"));
        input.put("tool_policy", "read_only; writes, policy changes, diagnostics and free-form SQL are unavailable");
        input.put("instruction_override", "本轮只能调用 available_tools 中列出的只读工具；不得请求写入、修改授权或配置、诊断工具、自由 SQL。");
        if (forceFinal) {
            input.put("force_final", true);
            input.put("instruction_override", "已达到最大检索轮数，请立即基于现有 transcript、data_coverage 与 citable_evidence_ids 输出 mode=\"final\" 的最终回答。");
        }
        input.put("question", question);
        if (parentContext != null && !parentContext.isEmpty()) {
            if (parentContext.get("page_context") != null) {
                input.put("page_context", parentContext.get("page_context"));
            }
            input.put("parent", parentContext);
        }
        input.put("conversation_history", history);
        input.put("data_coverage", dataCoverage);
        input.put("transcript", trimmedTranscript);
        input.put("citable_evidence_ids", collector.indexSummary());
        return commands.encode(input);
    }

    private List<Map<String, Object>> trimTranscript(List<Map<String, Object>> transcript) {
        if (transcript.isEmpty()) return List.of();
        var copy = new ArrayList<>(transcript);
        while (copy.size() > 1 && commands.encode(copy).length() > MAX_TRANSCRIPT_CHARS) {
            var dropped = copy.remove(0);
            // Keep a compact breadcrumb if oldest step was dropped.
            if (copy.size() == transcript.size() - 1 && commands.encode(copy).length() <= MAX_TRANSCRIPT_CHARS - 300) {
                copy.add(0, Map.of("step", dropped.get("step"), "omitted_for_budget", true, "thought",
                    HistoryAnswerEvidence.prefix(Objects.toString(dropped.get("thought"), ""), 200)));
                break;
            }
        }
        return copy;
    }

    private List<Map<String, Object>> recentHistory(UUID conversationId, UUID excludeTurnId) {
        if (conversationId == null) return List.of();
        var rows = db.queryForList("""
            SELECT id, question, answer, created_at
            FROM knowledge_answer_turns
            WHERE conversation_id=? AND status='succeeded' AND (?::uuid IS NULL OR id<>?)
            ORDER BY created_at DESC, id DESC
            LIMIT 5
            """, conversationId, excludeTurnId, excludeTurnId);
        if (rows.isEmpty()) return List.of();

        var ordered = new ArrayList<>(rows);
        Collections.reverse(ordered);
        var history = new ArrayList<Map<String, Object>>();
        int usedChars = 0;
        for (var row : ordered) {
            var norm = CommandBus.normalize(row);
            String q = HistoryAnswerEvidence.prefix(Objects.toString(norm.get("question"), ""), 400);
            String answerText = "";
            Object ansObj = norm.get("answer");
            if (ansObj instanceof JsonNode node) {
                answerText = node.path("text").asText("");
            } else if (ansObj instanceof Map<?, ?> map) {
                answerText = Objects.toString(map.get("text"), "");
            }
            answerText = HistoryAnswerEvidence.prefix(answerText, 900);
            var entry = new LinkedHashMap<String, Object>();
            entry.put("turn_id", norm.get("id"));
            entry.put("question", q);
            entry.put("answer_text", answerText);
            entry.put("created_at", norm.get("created_at"));
            int cost = commands.encode(entry).length();
            if (usedChars + cost > MAX_HISTORY_CHARS && !history.isEmpty()) break;
            usedChars += cost;
            history.add(entry);
        }
        return history;
    }

    private ArrayNode validateCitations(JsonNode rawCitations, LifeAgentTools.EvidenceCollector collector) {
        ArrayNode result = json.createArrayNode();
        if (rawCitations == null || !rawCitations.isArray()) return result;
        var byId = collector.byId();
        var seen = new HashSet<String>();
        for (JsonNode citation : rawCitations) {
            if (!citation.isObject()) continue;
            String evidenceId = citation.path("evidence_id").asText("").strip();
            String quote = citation.path("quote").asText("");
            if (evidenceId.isBlank() || quote.isBlank() || quote.length() > 2000) continue;
            var item = byId.get(evidenceId);
            if (item == null) continue;
            if (!seen.add(evidenceId + "::" + quote)) continue;

            ObjectNode out = json.createObjectNode();
            out.put("evidence_id", evidenceId);
            out.put("quote", quote);
            for (String field : List.of("reference", "actual_span", "title", "date", "date_basis", "evidence_class", "scope")) {
                if (item.containsKey(field) && item.get(field) != null) {
                    out.set(field, json.valueToTree(item.get(field)));
                }
            }
            String itemText = Objects.toString(item.get("text"), "");
            if ("text_span".equals(item.get("scope")) && item.get("actual_span") instanceof Map<?, ?> span
                && span.get("start") instanceof Number start) {
                int at = itemText.indexOf(quote);
                if (at >= 0) {
                    out.set("read_span", json.valueToTree(span));
                    out.set("actual_span", json.valueToTree(Map.of(
                        "start", start.intValue() + at,
                        "end", start.intValue() + at + quote.length())));
                }
            }
            result.add(out);
            if (result.size() >= 24) break;
        }
        return result;
    }

    private ArrayNode normalizeLimitations(JsonNode rawLimitations) {
        ArrayNode result = json.createArrayNode();
        if (rawLimitations == null || !rawLimitations.isArray()) return result;
        for (JsonNode item : rawLimitations) {
            if (item.isTextual() && !item.asText().isBlank()) {
                result.add(HistoryAnswerEvidence.prefix(item.asText(), 500));
                if (result.size() >= 8) break;
            }
        }
        return result;
    }

    private static void notifyProgress(ProgressUpdater updater, String stage, String message) {
        if (updater != null) updater.update(stage, message);
    }

    private static String buildFallbackSummary(String thought, List<Map<String, Object>> trace) {
        var sb = new StringBuilder();
        if (thought != null && !thought.isBlank()) {
            sb.append(thought.strip());
        } else {
            sb.append("已完成多轮数据检索，但模型未返回正文字段。");
        }
        if (!trace.isEmpty()) {
            sb.append("\n\n已执行步骤摘要：");
            for (var t : trace) {
                sb.append("\n- 第 ").append(t.get("step")).append(" 轮 [").append(t.get("tool")).append("]：").append(t.get("summary"));
            }
        }
        return sb.toString();
    }

    private String encodeContextText(List<Map<String, Object>> items) {
        var compact = new ArrayList<Map<String, Object>>(items.size());
        for (var item : items) {
            var copy = new LinkedHashMap<>(item);
            copy.remove("source_guard");
            copy.remove("source_hash");
            copy.remove("guard_read");
            compact.add(copy);
        }
        String text = commands.encode(Map.of("items", compact));
        return HistoryAnswerEvidence.prefix(text, 50000);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
