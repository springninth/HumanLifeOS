package cn.djlife.ai;

import cn.djlife.analysis.CodexDayAnalysisService;
import cn.djlife.platform.ApiException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class AntigravityCliTransportTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void parsesModelCatalogAndReportsConnected(@TempDir Path temp) throws Exception {
        Path token = temp.resolve("antigravity-oauth-token");
        Files.writeString(token, "present");
        var transport = new AntigravityCliTransport(json, "agy", temp.resolve("work"), token, (cmd, dir, sec) -> {
            assertEquals("models", cmd.get(1));
            String out = """
                    Fetching available models...
                    gemini-4-neon-high\tGemini 4 Neon (High)
                    claude-sonnet-5-5-high\tClaude Sonnet 5.5 (High)
                    """;
            return new CodexDayAnalysisService.Result(0, out, false, false, "");
        });

        var runtime = transport.runtime(true);
        assertEquals("connected", CodexAccountCatalog.map(runtime.get("connection")).get("state"));
        var catalog = CodexAccountCatalog.map(runtime.get("catalog"));
        assertEquals("available", catalog.get("state"));
        var models = (java.util.List<?>) catalog.get("models");
        assertEquals(2, models.size());
        assertEquals("gemini-4-neon-high", CodexAccountCatalog.map(models.get(0)).get("slug"));
    }

    @Test
    void completesTextAndStructuredJsonAndRejectsToolCalls(@TempDir Path temp) throws Exception {
        Path schema = temp.resolve("schema.json");
        Files.writeString(schema, "{\"type\":\"object\"}");

        var textTransport = new AntigravityCliTransport(json, "agy", temp.resolve("w1"), temp.resolve("tok"), (cmd, dir, sec) -> {
            assertTrue(cmd.contains("--disable-slash-commands"));
            assertTrue(cmd.contains("stream-json"));
            String ndjson = """
                    {"event":"init","init":{"cwd":"/tmp"}}
                    {"event":"step_update","step_update":{"step_type":"agent_response","state":"DONE","text_delta":"你好"}}
                    {"event":"result","result":{"status":"SUCCESS","response":"整理后的中文分析"}}
                    """;
            return new CodexDayAnalysisService.Result(0, ndjson, false, false, "");
        });
        assertEquals("整理后的中文分析", textTransport.completeText("gemini-4-neon-high", null, "请分析", 60));

        var jsonTransport = new AntigravityCliTransport(json, "agy", temp.resolve("w2"), temp.resolve("tok"), (cmd, dir, sec) -> {
            assertTrue(cmd.contains("--json-schema"));
            String ndjson = """
                    {"event":"result","result":{"status":"SUCCESS","response":"{\\"ok\\":true}","structured_output":{"ok":true,"note":"ready"}}}
                    """;
            return new CodexDayAnalysisService.Result(0, ndjson, false, false, "");
        });
        JsonNode parsed = jsonTransport.completeJson("gemini-4-neon-high", null, "返回结构", schema, 60);
        assertTrue(parsed.path("ok").asBoolean());
        assertEquals("ready", parsed.path("note").asText());

        var toolTransport = new AntigravityCliTransport(json, "agy", temp.resolve("w3"), temp.resolve("tok"), (cmd, dir, sec) -> {
            String ndjson = """
                    {"event":"step_update","step_update":{"step_type":"tool","tool_name":"run_command","state":"DONE"}}
                    {"event":"result","result":{"status":"SUCCESS","response":"ok"}}
                    """;
            return new CodexDayAnalysisService.Result(0, ndjson, false, false, "");
        });
        ApiException toolErr = assertThrows(ApiException.class, () -> toolTransport.completeText("gemini-4-neon-high", null, "测试", 60));
        assertEquals("CODEX_TOOL_OUTPUT_REJECTED", toolErr.code);

        var quotaTransport = new AntigravityCliTransport(json, "agy", temp.resolve("w4"), temp.resolve("tok"), (cmd, dir, sec) -> {
            String ndjson = """
                    {"event":"result","result":{"status":"ERROR","response":"","error":"RESOURCE_EXHAUSTED (code 429): quota reached"}}
                    """;
            return new CodexDayAnalysisService.Result(1, ndjson, false, false, "");
        });
        ApiException quotaErr = assertThrows(ApiException.class, () -> quotaTransport.completeText("gemini-4-neon-high", null, "测试", 60));
        assertEquals("CODEX_RATE_LIMITED", quotaErr.code);
    }
}
