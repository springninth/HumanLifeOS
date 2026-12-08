package cn.djlife.analysis;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import cn.djlife.platform.ApiException;
import java.time.LocalDate;
import static org.junit.jupiter.api.Assertions.*;
class CloudAiDisabledTest {
 @Test void disabledMetadataRefreshReturnsBeforeDatabaseOrProcess(){
  var catalog=new cn.djlife.ai.CodexAccountCatalog(null,new com.fasterxml.jackson.databind.ObjectMapper());
  ReflectionTestUtils.setField(catalog,"executionEnabled",false);
  assertEquals(cn.djlife.ai.CodexAccountCatalog.unknown(),catalog.read(true,true));
 }
 @Test void disabledProviderAndDraftNeverSpawnCodex(){
  var service=new CodexDayAnalysisService((command,input,seconds)->{throw new AssertionError("Codex must not start");});
  ReflectionTestUtils.setField(service,"executionEnabled",false);
  assertEquals(false,service.provider().get("connected"));
  assertEquals("AI_DISABLED",service.provider().get("error_code"));
  assertEquals(java.util.Map.of("retryable",false,"category","deployment_disabled","next_action","configure_execution_environment","requires_new_grant",false),service.provider().get("recovery"));
  assertThrows(ApiException.class,()->service.draft(LocalDate.of(2026,11,3),"isolated test"));
 }
}
