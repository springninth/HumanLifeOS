package cn.djlife.analysis;

import cn.djlife.platform.ApiException;
import cn.djlife.memory.MemoryContextService;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CodexDayAnalysisServiceTest {
    static final LocalDate DAY = LocalDate.of(2026, 9, 28);
    static class FakeRunner implements CodexDayAnalysisService.Runner {
        final List<List<String>> commands = new ArrayList<>();
        final List<String> inputs = new ArrayList<>();
        String login = "Logged in using ChatGPT";
        CodexDayAnalysisService.Result draft = new CodexDayAnalysisService.Result(0, "分析草稿\n", false, false);
        @Override public CodexDayAnalysisService.Result run(List<String> command, String stdin, int seconds) throws IOException {
            commands.add(command); inputs.add(stdin);
            return command.contains("status") ? new CodexDayAnalysisService.Result(0, login, false, false) : draft;
        }
    }

    @Test void chatGptLoginProducesUnsavedDraftThroughFixedReadOnlyModel() {
        var fake = new FakeRunner();
        var service = new CodexDayAnalysisService(fake);
        var result = service.draft(DAY, "当天资料");
        assertEquals("分析草稿", result.get("body"));
        assertEquals("当天资料", result.get("context_text"));
        assertEquals("Codex · ChatGPT", result.get("source_label"));
        assertEquals("gpt-6-sol", result.get("model"));
        assertEquals(List.of("codex", "exec", "--ephemeral", "--ignore-user-config", "--ignore-rules",
            "--sandbox", "read-only", "--skip-git-repo-check", "--model", "gpt-6-sol", "-"), fake.commands.get(1));
        assertFalse(fake.commands.get(1).contains("当天资料"));
        assertTrue(fake.inputs.get(1).contains("当天资料"));
        assertEquals("", fake.inputs.get(0));
    }

    @Test void explicitDayDraftUsesBoundedMemorySnapshotAndReturnsActualPacket() {
        var fake=new FakeRunner();
        var memory=mock(MemoryContextService.class);
        String section="\n[当前有效记忆；背景证据]\nmemory_item:1@1 | capture:2@1 | fact | 核对过的长期事实\n";
        when(memory.modelContext()).thenReturn(java.util.Map.of("context_text",section,"selected_count",1));
        var service=new CodexDayAnalysisService(memory,fake);
        var result=service.draft(DAY,"当天资料");
        assertEquals("当天资料"+section,result.get("context_text"));
        assertTrue(fake.inputs.get(1).contains("当天资料"+section));
        assertEquals(1,result.get("memory_selected_count"));
        assertEquals(RangeEvidenceService.hash(section),result.get("memory_context_hash"));
        String full="x".repeat(15000);
        String bounded=CodexDayAnalysisService.combine(full,section);
        assertEquals(15000,bounded.length());
        assertTrue(bounded.endsWith(section));
        assertTrue(bounded.contains("截断"));
    }

    @Test void apiKeyLoginCannotSpendSeparatelyBilledApi() {
        var fake = new FakeRunner(); fake.login = "Logged in using an API key";
        var service = new CodexDayAnalysisService(fake);
        assertEquals(false, service.provider().get("connected"));
        ApiException error = assertThrows(ApiException.class, () -> service.draft(DAY, "资料"));
        assertEquals("CODEX_NOT_CONNECTED", error.code);
        assertEquals(0, fake.commands.stream().filter(c -> c.contains("exec")).count());
    }

    @Test void failedOrOversizedRunsReturnNoDraft() {
        var fake = new FakeRunner();
        var service = new CodexDayAnalysisService(fake);
        fake.draft = new CodexDayAnalysisService.Result(1, "", false, false);
        assertEquals("CODEX_FAILED", assertThrows(ApiException.class, () -> service.draft(DAY, "资料")).code);
        fake.draft = new CodexDayAnalysisService.Result(-1, "", false, true);
        assertEquals("CODEX_TIMEOUT", assertThrows(ApiException.class, () -> service.draft(DAY, "资料")).code);
        fake.draft = new CodexDayAnalysisService.Result(-1, "", true, false);
        assertEquals("CODEX_OUTPUT_TOO_LARGE", assertThrows(ApiException.class, () -> service.draft(DAY, "资料")).code);
    }

    @Test void rejectsInvalidContextBeforeCliInvocation() {
        var fake = new FakeRunner();
        var service = new CodexDayAnalysisService(fake);
        assertEquals("INVALID_REQUEST", assertThrows(ApiException.class, () -> service.draft(DAY, " ")).code);
        assertEquals("INVALID_REQUEST", assertThrows(ApiException.class, () -> service.draft(DAY, "x".repeat(15001))).code);
        assertTrue(fake.commands.isEmpty());
    }
    @Test void sharedRuntimeSelectionControlsDayAndRangeCommandsAndActualResponse(){
        var gate=mock(cn.djlife.ai.AiCallGate.class);var call=mock(cn.djlife.ai.AiCallGate.Call.class);var selected=new cn.djlife.ai.AiRuntimeSettings.Selection("gpt-6-luna","high",11);when(gate.begin()).thenReturn(call);when(gate.configured()).thenReturn(selected);when(gate.last()).thenReturn(selected);when(call.selection()).thenReturn(selected);var fake=new FakeRunner();var service=new CodexDayAnalysisService(fake);service.control(gate);
        var day=service.draft(DAY,"isolated day evidence");var range=service.draftRange(DAY,DAY.plusDays(1),"isolated range evidence");assertEquals("gpt-6-luna",day.get("model"));assertEquals("gpt-6-luna",range.get("model"));assertEquals("high",((java.util.Map<?,?>)day.get("model_runtime")).get("effort"));for(var command:fake.commands)if(command.contains("exec")){assertEquals("gpt-6-luna",command.get(command.indexOf("--model")+1));assertTrue(command.contains("model_reasoning_effort=\"high\""));}verify(gate,times(2)).begin();
    }

}
