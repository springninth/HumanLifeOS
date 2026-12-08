package cn.djlife.ai;

import cn.djlife.analysis.AiFailure;
import cn.djlife.analysis.CodexDayAnalysisService;
import cn.djlife.platform.ApiException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Stateless subprocess transport for Google Antigravity CLI (agy) headless mode. */
@Service
public class AntigravityCliTransport {
    private static final int MAX_OUTPUT_BYTES = 2_000_000;
    private static final long CACHE_TTL_SECONDS = 60;

    public interface Runner {
        CodexDayAnalysisService.Result run(List<String> command, Path workDir, int timeoutSeconds) throws IOException, InterruptedException;
    }

    private final ObjectMapper json;
    private final String binary;
    private final Path baseDir;
    private final Path tokenFile;
    private final Runner runner;
    private volatile Map<String, Object> cachedRuntime;
    private volatile Instant cachedAt = Instant.EPOCH;

    @Autowired
    public AntigravityCliTransport(
            ObjectMapper json,
            @Value("${lifeos.antigravity.bin:${LIFEOS_ANTIGRAVITY_BIN:agy}}") String binary,
            @Value("${lifeos.antigravity.home:${HOME:}}") String homeDir) {
        this(json, binary,
                Path.of(System.getProperty("user.dir"), ".runtime", "antigravity-cli"),
                resolveTokenFile(homeDir),
                AntigravityCliTransport::execProcess);
    }

    AntigravityCliTransport(ObjectMapper json, String binary, Path baseDir, Path tokenFile, Runner runner) {
        this.json = json;
        this.binary = (binary == null || binary.isBlank()) ? "agy" : binary.trim();
        this.baseDir = baseDir;
        this.tokenFile = tokenFile;
        this.runner = runner;
    }

    private static Path resolveTokenFile(String homeDir) {
        String base = (homeDir != null && !homeDir.isBlank()) ? homeDir : System.getProperty("user.home", "");
        if (base == null || base.isBlank()) return Path.of(".gemini", "antigravity-cli", "antigravity-oauth-token");
        return Path.of(base, ".gemini", "antigravity-cli", "antigravity-oauth-token");
    }

    public boolean configured() {
        var rt = runtime(false);
        var conn = CodexAccountCatalog.map(rt.get("connection"));
        return "connected".equals(conn.get("state"));
    }

    public synchronized Map<String, Object> runtime(boolean refresh) {
        Instant now = Instant.now();
        if (!refresh && cachedRuntime != null && now.isBefore(cachedAt.plusSeconds(CACHE_TTL_SECONDS))) {
            return cachedRuntime;
        }
        String asOf = now.toString();
        boolean hasToken = tokenFile != null && Files.isRegularFile(tokenFile);
        List<Map<String, Object>> models = new ArrayList<>();
        String connState = hasToken ? "connected" : "disconnected";
        String connErr = hasToken ? null : "CODEX_NOT_CONNECTED";
        String catalogState = "unknown";
        String catalogErr = null;
        try {
            Path workDir = createEmptyWorkDir();
            try {
                var result = runner.run(List.of(binary, "models"), workDir, 25);
                if (result.timedOut()) {
                    catalogErr = "CODEX_TIMEOUT";
                    if (!hasToken) { connState = "unknown"; connErr = "CODEX_TIMEOUT"; }
                } else if (result.exitCode() != 0) {
                    String diag = diagnose(result.output());
                    catalogErr = diag.isBlank() ? "CODEX_FAILED" : diag;
                    if ("CODEX_NOT_CONNECTED".equals(catalogErr)) {
                        connState = "disconnected";
                        connErr = "CODEX_NOT_CONNECTED";
                    }
                } else {
                    models = parseModels(result.output());
                    if (!models.isEmpty()) {
                        catalogState = "available";
                        connState = "connected";
                        connErr = null;
                    } else {
                        String diag = diagnose(result.output());
                        catalogErr = diag.isBlank() ? "CODEX_INVALID_OUTPUT" : diag;
                        if ("CODEX_NOT_CONNECTED".equals(catalogErr)) {
                            connState = "disconnected";
                            connErr = "CODEX_NOT_CONNECTED";
                        }
                    }
                }
            } finally {
                deleteQuietly(workDir);
            }
        } catch (IOException e) {
            String code = AiFailure.code(e);
            connState = "disconnected";
            connErr = code;
            catalogErr = code;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            connState = "unknown";
            connErr = "CODEX_INTERRUPTED";
            catalogErr = "CODEX_INTERRUPTED";
        }

        var connection = new LinkedHashMap<String, Object>();
        connection.put("state", connState);
        connection.put("source", "antigravity_cli");
        connection.put("as_of", asOf);
        connection.put("error_code", connErr);

        var catalog = new LinkedHashMap<String, Object>();
        catalog.put("state", catalogState);
        catalog.put("source", "antigravity_cli");
        catalog.put("as_of", asOf);
        catalog.put("error_code", catalogErr);
        catalog.put("models", models);
        catalog.put("authorization_guaranteed", false);

        var limits = new LinkedHashMap<String, Object>();
        limits.put("state", "unknown");
        limits.put("source", "antigravity_cli");
        limits.put("as_of", asOf);
        limits.put("error_code", null);
        limits.put("buckets", List.of());
        limits.put("exhausted", false);
        limits.put("waiting_for_refresh", false);

        var cache = new LinkedHashMap<String, Object>();
        cache.put("ttl_seconds", CACHE_TTL_SECONDS);
        cache.put("as_of", asOf);

        var out = new LinkedHashMap<String, Object>();
        out.put("connection", connection);
        out.put("catalog", catalog);
        out.put("limits", limits);
        out.put("cache", cache);
        cachedRuntime = out;
        cachedAt = now;
        return out;
    }

    public String completeText(String model, String effort, String prompt, int timeoutSeconds) throws IOException, InterruptedException {
        JsonNode result = execute(model, effort, prompt, null, timeoutSeconds);
        String text = result.path("response").asText("");
        if (text.isBlank()) throw AiFailure.exception("CODEX_INVALID_OUTPUT");
        return text;
    }

    public JsonNode completeJson(String model, String effort, String prompt, Path schemaFile, int timeoutSeconds) throws IOException, InterruptedException {
        JsonNode result = execute(model, effort, prompt, schemaFile, timeoutSeconds);
        JsonNode structured = result.path("structured_output");
        if (structured != null && !structured.isMissingNode() && !structured.isNull()) {
            return structured;
        }
        String text = result.path("response").asText("").trim();
        if (text.isBlank()) throw AiFailure.exception("CODEX_INVALID_OUTPUT");
        try {
            return json.readTree(stripJsonFences(text));
        } catch (Exception e) {
            throw AiFailure.exception("CODEX_INVALID_OUTPUT");
        }
    }

    private JsonNode execute(String model, String effort, String prompt, Path schemaFile, int timeoutSeconds) throws IOException, InterruptedException {
        if (prompt == null || prompt.isBlank()) {
            throw new ApiException(400, "INVALID_REQUEST", "模型输入为空。");
        }
        Path workDir = createEmptyWorkDir();
        try {
            var command = new ArrayList<String>();
            command.add(binary);
            command.add("--print");
            command.add(prompt);
            if (model != null && !model.isBlank()) {
                command.add("--model");
                command.add(model.trim());
            }
            if (effort != null && !effort.isBlank()) {
                command.add("--effort");
                command.add(effort.trim());
            }
            command.add("--output-format");
            command.add("stream-json");
            command.add("--disable-slash-commands");
            command.add("--print-timeout");
            command.add(Math.max(15, timeoutSeconds) + "s");
            if (schemaFile != null) {
                command.add("--json-schema");
                command.add(schemaFile.toAbsolutePath().toString());
            }

            var runResult = runner.run(command, workDir, timeoutSeconds + 20);
            if (runResult.timedOut()) throw AiFailure.exception("CODEX_TIMEOUT");
            if (runResult.oversized()) throw AiFailure.exception("CODEX_OUTPUT_TOO_LARGE");

            JsonNode terminal = null;
            for (String line : runResult.output().split("\\R")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || !trimmed.startsWith("{")) continue;
                JsonNode event;
                try {
                    event = json.readTree(trimmed);
                } catch (Exception ignored) {
                    continue;
                }
                String kind = event.path("event").asText("");
                if ("step_update".equals(kind)) {
                    String stepType = event.path("step_update").path("step_type").asText("");
                    if ("tool".equals(stepType)) {
                        throw new ApiException(502, "CODEX_TOOL_OUTPUT_REJECTED",
                                "模型调用过程中出现未授权工具调用，本次输出未被采纳。");
                    }
                } else if ("result".equals(kind) && event.path("result").isObject()) {
                    terminal = event.path("result");
                } else if (event.has("status") && event.has("response")) {
                    terminal = event;
                }
            }

            if (terminal != null) {
                String status = terminal.path("status").asText("");
                if (!"SUCCESS".equalsIgnoreCase(status)) {
                    String errText = terminal.path("error").asText(runResult.output());
                    String code = diagnose(errText);
                    throw AiFailure.exception(code.isBlank() ? "CODEX_FAILED" : code);
                }
                return terminal;
            }
            if (runResult.exitCode() != 0) {
                String code = diagnose(runResult.output());
                throw AiFailure.exception(code.isBlank() ? "CODEX_FAILED" : code);
            }
            throw AiFailure.exception("CODEX_INVALID_OUTPUT");
        } finally {
            deleteQuietly(workDir);
        }
    }

    static List<Map<String, Object>> parseModels(String output) {
        List<Map<String, Object>> list = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        if (output == null) return list;
        for (String line : output.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || !trimmed.contains("\t")) continue;
            String[] parts = trimmed.split("\\t+", 2);
            String slug = parts[0].trim();
            String display = parts.length > 1 ? parts[1].trim() : slug;
            if (!slug.matches("[A-Za-z0-9_.:/-]{1,160}") || !seen.add(slug)) continue;
            var item = new LinkedHashMap<String, Object>();
            item.put("slug", slug);
            item.put("display_name", display.isEmpty() ? slug : display);
            item.put("default_effort", null);
            item.put("supported_efforts", List.of());
            item.put("is_default", slug.equals("gemini-4-neon-high"));
            list.add(item);
        }
        return list;
    }

    static String diagnose(String raw) {
        String text = Objects.toString(raw, "").toLowerCase(Locale.ROOT);
        if (text.contains("resource_exhausted") || text.contains("429") || text.contains("quota") || text.contains("rate limit")) {
            return "CODEX_RATE_LIMITED";
        }
        if (text.contains("authentication required") || text.contains("authentication failed") || text.contains("not logged in") || text.contains("unauthorized")) {
            return "CODEX_NOT_CONNECTED";
        }
        return AiFailure.diagnostic(raw);
    }

    private static String stripJsonFences(String text) {
        String t = text.trim();
        if (t.startsWith("```")) {
            int firstNewline = t.indexOf('\n');
            int lastFence = t.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                return t.substring(firstNewline + 1, lastFence).trim();
            }
        }
        return t;
    }

    private Path createEmptyWorkDir() throws IOException {
        Files.createDirectories(baseDir);
        Path dir = baseDir.resolve(UUID.randomUUID().toString());
        Files.createDirectories(dir);
        return dir;
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null) return;
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try { Files.deleteIfExists(path); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
    }

    private static CodexDayAnalysisService.Result execProcess(List<String> command, Path workDir, int timeoutSeconds)
            throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(workDir.toFile());
        pb.redirectErrorStream(true);
        Process process = pb.start();
        process.getOutputStream().close();
        var reader = CompletableFuture.supplyAsync(() -> readBounded(process.getInputStream()));
        boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            process.waitFor(5, TimeUnit.SECONDS);
            return new CodexDayAnalysisService.Result(-1, "", false, true, "CODEX_TIMEOUT");
        }
        BoundedOutput out = reader.join();
        String text = out.bytes.toString(StandardCharsets.UTF_8);
        return new CodexDayAnalysisService.Result(process.exitValue(), text, out.oversized, false, diagnose(text));
    }

    private record BoundedOutput(ByteArrayOutputStream bytes, boolean oversized) {}

    private static BoundedOutput readBounded(InputStream input) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        boolean oversized = false;
        byte[] buf = new byte[8192];
        try (input) {
            int n;
            while ((n = input.read(buf)) >= 0) {
                if (out.size() + n > MAX_OUTPUT_BYTES) {
                    oversized = true;
                    break;
                }
                out.write(buf, 0, n);
            }
        } catch (IOException ignored) {}
        return new BoundedOutput(out, oversized);
    }
}
