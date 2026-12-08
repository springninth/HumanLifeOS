package cn.djlife.understanding;

import cn.djlife.analysis.CodexDayAnalysisService;
import cn.djlife.platform.*;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Transport fixtures validate actual resources and arguments without a CLI or database call. */
class CodexUnderstandingProviderTest {
    @TempDir Path temporary;
    final ObjectMapper json=new ObjectMapper();
    @Test void actualSchemaIsParseableAndPassedToBoundedStructuredTransport() throws Exception {
        List<List<String>> calls=new ArrayList<>();
        var provider=new CodexUnderstandingProvider(json,"fixture-model",temporary,directory->(command,prompt,seconds)->{
            calls.add(command);
            if(command.equals(List.of("codex","login","status")))return new CodexDayAnalysisService.Result(0,"Logged in using ChatGPT",false,false);
            assertEquals(directory.toString(),Path.of(command.get(command.indexOf("--output-schema")+1)).getParent().toString());
            JsonNode schema=json.readTree(Files.readString(Path.of(command.get(command.indexOf("--output-schema")+1))));
            assertEquals("object",schema.path("type").asText());assertEquals(12,schema.at("/properties/candidates/maxItems").asInt());
            assertEquals(5,schema.at("/properties/candidates/items/required").size());
            for(String part:List.of("event","finance","collection"))assertEquals(2,schema.at("/properties/candidates/items/properties/"+part+"/anyOf").size());
            JsonNode money=schema.at("/properties/candidates/items/properties/finance/anyOf/1/properties/amount");
            assertEquals(15,money.path("maxLength").asInt());assertTrue("20.00".matches(money.path("pattern").asText()));assertFalse("20元".matches(money.path("pattern").asText()));
            assertTrue(command.contains("--json"));assertTrue(command.contains("--ignore-user-config"));assertTrue(command.contains("--sandbox"));assertTrue(command.contains("shell_tool"));assertTrue(command.contains("apps"));assertEquals(180,seconds);
            assertTrue(command.contains("web_search=\"disabled\""));assertTrue(command.contains("shell_snapshot"));assertFalse(command.contains("web_search_cached"));assertFalse(command.contains("web_search_request"));
            assertTrue(prompt.contains("合成正文。"));
            assertTrue(prompt.contains("20.00"));assertTrue(prompt.contains("纯人民币十进制字符串"));
            String event=json.writeValueAsString(Map.of("type","item.completed","item",Map.of("type","agent_message","text","{\"candidates\":[]}")));
            return new CodexDayAnalysisService.Result(0,event,false,false);
        });
        assertTrue(provider.understand("合成正文。","合成上下文").path("candidates").isArray());assertEquals(2,calls.size());
    }
    @Test void schemaOrCliConfigurationRefusalHasSafeDiagnosisAndDoesNotCountAsModelAttempt() {
        var provider=new CodexUnderstandingProvider(json,"fixture-model",temporary,directory->(command,prompt,seconds)->{
            if(command.equals(List.of("codex","login","status")))return new CodexDayAnalysisService.Result(0,"Logged in using ChatGPT",false,false);
            return new CodexDayAnalysisService.Result(1,"",false,false,"CODEX_SCHEMA_INVALID");
        });
        ApiException failure=assertThrows(ApiException.class,()->provider.understand("合成正文。",""));assertEquals("CODEX_SCHEMA_INVALID",failure.code);assertTrue(RecordUnderstandingService.isPreflightFailure(failure.code));assertFalse(failure.getMessage().contains(temporary.toString()));
        assertEquals("CODEX_SCHEMA_INVALID",CodexDayAnalysisService.ProcessRunner.diagnostic("Output schema file PRIVATE_PATH is not valid JSON: expected ',' or '}'"));
        assertEquals("CODEX_CONFIGURATION_UNSUPPORTED",CodexDayAnalysisService.ProcessRunner.diagnostic("error: unrecognized feature flag PRIVATE_CONFIG"));
        assertFalse(RecordUnderstandingService.isPreflightFailure("CODEX_TIMEOUT"));
    }
    @Test void tokenRefreshFailuresAreClassifiedWithoutExposingCredentials() {
        assertEquals("CODEX_NOT_CONNECTED",CodexDayAnalysisService.ProcessRunner.diagnostic("Your access token could not be refreshed because you have since logged out or signed in to another account. Please sign in again."));
        assertEquals("CODEX_NOT_CONNECTED",CodexDayAnalysisService.ProcessRunner.diagnostic("refresh_token_reused"));
        assertTrue(RecordUnderstandingService.isPreflightFailure("CODEX_NOT_CONNECTED"));
    }
    @Test void toolEventsAreRejectedEvenWhenAFinalJsonMessageExists() {
        var provider=new CodexUnderstandingProvider(json,"fixture-model",temporary,directory->(command,prompt,seconds)->{
            if(command.equals(List.of("codex","login","status")))return new CodexDayAnalysisService.Result(0,"Logged in using ChatGPT",false,false);
            return new CodexDayAnalysisService.Result(0,"{\"type\":\"item.started\",\"item\":{\"type\":\"command_execution\"}}\n{\"type\":\"item.completed\",\"item\":{\"type\":\"agent_message\",\"text\":\"{\\\"candidates\\\":[]}\"}}",false,false);
        });
        assertEquals("CODEX_TOOL_OUTPUT_REJECTED",assertThrows(ApiException.class,()->provider.understand("合成正文。","")).code);
    }
    @Test void observedDeprecationErrorItemsAreMetadataAndDoNotDiscardStructuredFinalMessage() throws Exception {
        var provider=new CodexUnderstandingProvider(json,"fixture-model",temporary,directory->(command,prompt,seconds)->{
            if(command.equals(List.of("codex","login","status")))return new CodexDayAnalysisService.Result(0,"Logged in using ChatGPT",false,false);
            List<String> lines=new ArrayList<>();
            for(String flag:List.of("web_search_cached","web_search_request"))lines.add(json.writeValueAsString(Map.of("type","item.completed","item",Map.of("type","error","message","[features]."+flag+" is deprecated because web search is enabled by default. Set web_search to disabled at top level."))));
            lines.add(json.writeValueAsString(Map.of("type","item.completed","item",Map.of("type","agent_message","text","准备整理合成正文。"))));
            lines.add(json.writeValueAsString(Map.of("type","item.completed","item",Map.of("type","agent_message","text","{\"candidates\":[]}"))));
            return new CodexDayAnalysisService.Result(0,String.join("\n",lines),false,false);
        });
        assertEquals(0,provider.understand("合成正文。","").path("candidates").size());
    }
    @Test void unknownNonToolItemsHaveAFormatDiagnosisRatherThanAToolAccusation() {
        var provider=new CodexUnderstandingProvider(json,"fixture-model",temporary,directory->(command,prompt,seconds)->{
            if(command.equals(List.of("codex","login","status")))return new CodexDayAnalysisService.Result(0,"Logged in using ChatGPT",false,false);
            return new CodexDayAnalysisService.Result(0,"{\"type\":\"item.completed\",\"item\":{\"type\":\"new_cli_metadata\"}}",false,false);
        });
        ApiException error=assertThrows(ApiException.class,()->provider.understand("合成正文。",""));assertEquals("CODEX_EVENT_FORMAT_UNSUPPORTED",error.code);assertTrue(error.getMessage().contains("new_cli_metadata"));assertTrue(RecordUnderstandingService.isPreflightFailure(error.code));
    }
    @Test void repeatedInlineContextsAreDeduplicatedAndLargeHintsReportPartialWithinBudget() throws Exception {
        JdbcTemplate db=mock(JdbcTemplate.class);var commands=new CommandBus(db,json);
        UnderstandingProvider provider=mock(UnderstandingProvider.class);var service=new RecordUnderstandingService(db,commands,json,mock(ComposedFacts.class),provider,mock(cn.djlife.memory.MemoryUnderstanding.class),mock(ChunkJobs.class),mock(AssociationUnderstanding.class));
        var target=Map.of("type","collection","id",UUID.randomUUID().toString());
        var repeated=Map.of("text","已经登记游戏。","targets",List.of(target));
        var job=new LinkedHashMap<String,Object>(Map.of("source_type","capture","source_id",UUID.randomUUID().toString(),"source_revision",1,"source_date","2026-10-01","linked_context",json.valueToTree(Collections.nCopies(100,repeated))));
        var small=json.readTree(service.modelContext(job));assertEquals(1,small.at("/existing_inline_references/items").size());assertEquals(1,small.at("/existing_inline_references/items/0/targets").size());assertFalse(small.at("/existing_inline_references/partial").asBoolean());
        List<Map<String,Object>> large=new ArrayList<>();for(int i=0;i<100;i++)large.add(Map.of("text",i+"多字原文".repeat(1000),"targets",List.of(Map.of("type","collection","id",UUID.randomUUID().toString()))));
        job.put("linked_context",json.valueToTree(large));String context=service.modelContext(job);assertTrue(context.length()<=8000);var bounded=json.readTree(context);assertTrue(bounded.at("/existing_inline_references/partial").asBoolean());assertTrue(bounded.at("/existing_inline_references/omitted_groups").asInt()>0);verifyNoInteractions(db);
    }
    @Test void schemaTwoUsesOneStructuredCallAndExplicitMemoryPolicy() throws Exception {
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var provider=new CodexUnderstandingProvider(json,"fixture-model",temporary,directory->(command,prompt,seconds)->{
            if(command.equals(List.of("codex","login","status")))return new CodexDayAnalysisService.Result(0,"Logged in using ChatGPT",false,false);
            calls.incrementAndGet();var schema=json.readTree(Files.readString(Path.of(command.get(command.indexOf("--output-schema")+1))));assertEquals(Set.of("candidates","memory_candidates","association_candidates"),json.convertValue(schema.path("required"),Set.class));assertEquals(4,schema.at("/properties/memory_candidates/maxItems").asInt());assertEquals("explicit",schema.at("/properties/memory_candidates/items/properties/basis/enum/0").asText());assertFalse(schema.at("/properties/association_candidates/items/properties").has("automation"));
            for(String instruction:List.of("不把普通购买复制为记忆","不从单次行为猜偏好","未来帮助要求","不额外读取或发送全部Memory","阶段自述归fact"))assertTrue(prompt.contains(instruction));
            return new CodexDayAnalysisService.Result(0,json.writeValueAsString(Map.of("type","item.completed","item",Map.of("type","agent_message","text","{\"candidates\":[],\"memory_candidates\":[],\"association_candidates\":[]}"))),false,false);
        });
        assertTrue(provider.understand("合成正文。","",2).path("memory_candidates").isArray());assertEquals(1,calls.get());
    }
    @Test void schemaThreeRequiresOccurrenceAndReceivesOnlyProvidedWindow() throws Exception {
        var provider=new CodexUnderstandingProvider(json,"fixture-model",temporary,directory->(command,prompt,seconds)->{
            if(command.equals(List.of("codex","login","status")))return new CodexDayAnalysisService.Result(0,"Logged in using ChatGPT",false,false);
            var schema=json.readTree(Files.readString(Path.of(command.get(command.indexOf("--output-schema")+1))));for(String section:List.of("candidates","memory_candidates")){var item=schema.at("/properties/"+section+"/items");assertEquals(section.equals("memory_candidates")?Set.of("quote","claim","kind","reason","basis","change_proposal","quote_occurrence"):Set.of("quote","classification","event","finance","collection","project_suggestion","quote_occurrence"),json.convertValue(item.path("required"),Set.class));assertEquals("integer",item.at("/properties/quote_occurrence/type").asText());}assertTrue(prompt.contains("window"));assertTrue(prompt.contains("输入片段。"));assertFalse(prompt.contains("没有提供的全文。"));
            return new CodexDayAnalysisService.Result(0,json.writeValueAsString(Map.of("type","item.completed","item",Map.of("type","agent_message","text","{\"candidates\":[],\"memory_candidates\":[],\"association_candidates\":[]}"))),false,false);
        });
        assertTrue(provider.understand("输入片段。","",3).path("candidates").isArray());
    }
    @Test void automaticPolicySelectsActualStructuredSchemaWithoutChangingLegacySchemaNumbers() throws Exception {
        for(int version:List.of(2,3)){
            var provider=new CodexUnderstandingProvider(json,"fixture-model",temporary,directory->(command,prompt,seconds)->{
                if(command.equals(List.of("codex","login","status")))return new CodexDayAnalysisService.Result(0,"Logged in using ChatGPT",false,false);
                var schema=json.readTree(Files.readString(Path.of(command.get(command.indexOf("--output-schema")+1))));var item=schema.at("/properties/memory_candidates/items");assertEquals(4,schema.at("/properties/memory_candidates/maxItems").asInt());assertTrue(item.path("properties").has("automation"));assertEquals("inferred",item.at("/properties/basis/enum/1").asText());var association=schema.at("/properties/association_candidates/items");assertTrue(association.path("required").toString().contains("automation"));assertEquals("high",association.at("/properties/automation/properties/reliability/enum/0").asText());assertEquals("explicit_context",association.at("/properties/automation/properties/basis/enum/0").asText());assertTrue(prompt.contains("仅共享关键词"));assertTrue(prompt.contains("至少两份独立原记录"));assertTrue(prompt.contains("不因项目重要或target为空选择conflict"));assertTrue(prompt.contains("身份/健康等高影响推断"));assertTrue(prompt.contains("Steam累计快照不是当天游玩"));
                return new CodexDayAnalysisService.Result(0,json.writeValueAsString(Map.of("type","item.completed","item",Map.of("type","agent_message","text","{\"candidates\":[],\"memory_candidates\":[],\"association_candidates\":[]}"))),false,false);
            });
            assertTrue(provider.understand("isolated synthetic text", "{\"automatic_memory\":{\"enabled\":true}}", version).path("memory_candidates").isArray());
        }
    }

    @Test void sharedRuntimeSelectionChangesActualStructuredCommandModelAndEffort()throws Exception{
        var gate=mock(cn.djlife.ai.AiCallGate.class);var call=mock(cn.djlife.ai.AiCallGate.Call.class);var selected=new cn.djlife.ai.AiRuntimeSettings.Selection("gpt-6-luna","high",9);when(gate.begin()).thenReturn(call);when(gate.configured()).thenReturn(selected);when(call.selection()).thenReturn(selected);
        var provider=new CodexUnderstandingProvider(json,"legacy-fixture-model",temporary,directory->(command,prompt,seconds)->{if(command.equals(List.of("codex","login","status")))return new CodexDayAnalysisService.Result(0,"Logged in using ChatGPT",false,false);assertEquals("gpt-6-luna",command.get(command.indexOf("--model")+1));assertTrue(command.contains("model_reasoning_effort=\"high\""));return new CodexDayAnalysisService.Result(0,json.writeValueAsString(Map.of("type","item.completed","item",Map.of("type","agent_message","text","{\"candidates\":[],\"memory_candidates\":[],\"association_candidates\":[]}"))),false,false);});provider.control(gate);assertEquals("gpt-6-luna",provider.model());provider.understand("isolated source","{}",2);verify(call).close();
    }

    @Test void historicalPurposeUsesMemoryOnlySchemasWithoutRewritingOldRecordSchema()throws Exception{
        for(int version:List.of(2,3)){var provider=new CodexUnderstandingProvider(json,"fixture-model",temporary,directory->(command,prompt,seconds)->{if(command.equals(List.of("codex","login","status")))return new CodexDayAnalysisService.Result(0,"Logged in using ChatGPT",false,false);var schema=json.readTree(Files.readString(Path.of(command.get(command.indexOf("--output-schema")+1))));assertEquals(0,schema.at("/properties/candidates/maxItems").asInt());assertEquals(0,schema.at("/properties/association_candidates/maxItems").asInt());assertFalse(schema.at("/properties/association_candidates/items/properties").has("automation"));assertEquals(4,schema.at("/properties/memory_candidates/maxItems").asInt());assertTrue(prompt.contains("不追补多年消费"));return new CodexDayAnalysisService.Result(0,json.writeValueAsString(Map.of("type","item.completed","item",Map.of("type","agent_message","text","{\"candidates\":[],\"association_candidates\":[],\"memory_candidates\":[]}"))),false,false);});provider.understand("合成历史原话。","{\"purpose\":\"memory_history\",\"automatic_memory\":{\"enabled\":true}}",version);}
    }

}
