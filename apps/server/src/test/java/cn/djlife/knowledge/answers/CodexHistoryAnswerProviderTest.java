package cn.djlife.knowledge.answers;
import cn.djlife.analysis.*;
import cn.djlife.platform.ApiException;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CodexHistoryAnswerProviderTest {
 @TempDir Path root;ObjectMapper json=new ObjectMapper();
 @Test void actualPlanSchemaTypesExactlyMatchEvidenceValidator()throws Exception{
  try(var stream=CodexHistoryAnswerProvider.class.getResourceAsStream("/history-answer-plan-schema.json")){
   assertNotNull(stream);var types=json.readTree(stream).at("/properties/queries/items/properties/types");var values=types.at("/items/enum");assertTrue(values.isArray());var actual=new HashSet<String>();for(var value:values){assertTrue(value.isTextual());assertTrue(actual.add(value.asText()),"Duplicate schema type: "+value.asText());}assertEquals(HistoryAnswerEvidence.TYPES,actual);assertEquals(HistoryAnswerEvidence.TYPES.size(),types.path("maxItems").asInt());
  }
 }
 @Test void bothActualSchemasAndNoToolTransportAreUsedWithoutRealCli()throws Exception{
  var calls=new ArrayList<String>();var provider=new CodexHistoryAnswerProvider(json,"configured-fixture-model",root,dir->(command,prompt,seconds)->{if(command.equals(List.of("codex","login","status")))return new CodexDayAnalysisService.Result(0,"Logged in using ChatGPT",false,false);assertTrue(command.contains("--output-schema"));assertTrue(command.contains("--ignore-user-config"));assertTrue(command.contains("shell_tool"));assertTrue(command.contains("apps"));assertTrue(command.contains("web_search=\"disabled\""));assertTrue(command.contains("configured-fixture-model"));var schema=json.readTree(Files.readString(Path.of(command.get(command.indexOf("--output-schema")+1))));assertFalse(schema.path("additionalProperties").asBoolean());calls.add(prompt);assertEquals(180,seconds);return new CodexDayAnalysisService.Result(0,json.writeValueAsString(Map.of("type","item.completed","item",Map.of("type","agent_message","text","{}"))),false,false);});provider.invoke("plan","synthetic original question");provider.invoke("answer","synthetic fixed evidence");assertEquals(2,calls.size());assertTrue(calls.get(0).contains("最多3条"));assertTrue(calls.get(0).contains("health_day"));assertTrue(calls.get(0).contains("manictime_app"));assertTrue(calls.get(1).contains("前轮AI回答仅对话上下文"));assertTrue(calls.get(1).contains("仅引用真正支撑结论的资料"));assertTrue(calls.get(1).contains("没有足够资料就明确不足"));
 }
 @Test void loginTimeoutAndFailedAnswerNetworkRetainRealFailureClasses(){
  var timeout=new CodexHistoryAnswerProvider(json,"fixture",root,dir->(command,prompt,seconds)->new CodexDayAnalysisService.Result(1,"",false,true));assertEquals("CODEX_TIMEOUT",assertThrows(ApiException.class,()->timeout.invoke("plan","synthetic")).code);
  var network=new CodexHistoryAnswerProvider(json,"fixture",root,dir->(command,prompt,seconds)->command.equals(List.of("codex","login","status"))?new CodexDayAnalysisService.Result(0,"Logged in using ChatGPT",false,false):new CodexDayAnalysisService.Result(1,"",false,false,"CODEX_NETWORK_UNAVAILABLE"));assertEquals("CODEX_NETWORK_UNAVAILABLE",assertThrows(ApiException.class,()->network.invoke("answer","synthetic")).code);
 }
 @Test void actualToolEventsAreRejectedEvenWhenFollowedByJson(){var provider=new CodexHistoryAnswerProvider(json,"fixture",root,dir->(command,prompt,seconds)->command.equals(List.of("codex","login","status"))?new CodexDayAnalysisService.Result(0,"Logged in using ChatGPT",false,false):new CodexDayAnalysisService.Result(0,"{\"type\":\"item.completed\",\"item\":{\"type\":\"command_execution\"}}",false,false));assertEquals("CODEX_TOOL_OUTPUT_REJECTED",assertThrows(ApiException.class,()->provider.invoke("answer","synthetic")).code);}
 @Test void sharedRuntimeSelectionChangesActualPlanAndAnswerCommands()throws Exception{
  var gate=org.mockito.Mockito.mock(cn.djlife.ai.AiCallGate.class);var call=org.mockito.Mockito.mock(cn.djlife.ai.AiCallGate.Call.class);var selected=new cn.djlife.ai.AiRuntimeSettings.Selection("gpt-6-luna","high",10);org.mockito.Mockito.when(gate.begin()).thenReturn(call);org.mockito.Mockito.when(gate.configured()).thenReturn(selected);org.mockito.Mockito.when(call.selection()).thenReturn(selected);var calls=new ArrayList<List<String>>();
  var provider=new CodexHistoryAnswerProvider(json,"legacy-fixture-model",root,dir->(command,prompt,seconds)->{if(command.equals(List.of("codex","login","status")))return new CodexDayAnalysisService.Result(0,"Logged in using ChatGPT",false,false);calls.add(command);assertEquals("gpt-6-luna",command.get(command.indexOf("--model")+1));assertTrue(command.contains("model_reasoning_effort=\"high\""));return new CodexDayAnalysisService.Result(0,json.writeValueAsString(Map.of("type","item.completed","item",Map.of("type","agent_message","text","{}"))),false,false);});provider.control(gate);assertEquals("gpt-6-luna",provider.model());provider.invoke("plan","isolated question");provider.invoke("answer","isolated evidence");assertEquals(2,calls.size());
 }

}
