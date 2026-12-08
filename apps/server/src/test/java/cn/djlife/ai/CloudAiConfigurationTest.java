package cn.djlife.ai;

import org.junit.jupiter.api.Test;
import org.springframework.core.env.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.ResourcePropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import cn.djlife.platform.ApiException;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class CloudAiConfigurationTest {
 private StandardEnvironment cloud(Map<String,Object> overrides)throws Exception {
  var env=new StandardEnvironment();env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
  env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
  env.getPropertySources().addFirst(new MapPropertySource("explicit-env",overrides));
  env.getPropertySources().addLast(new ResourcePropertySource(new ClassPathResource("application-cloud.properties")));
  return env;
 }
 @Test void cloudDefaultExecutionAndWorkersStayOff()throws Exception {
  var env=cloud(Map.of());
  for(String key:new String[]{"lifeos.ai-execution-enabled","lifeos.understanding.worker-enabled","lifeos.history-answers.worker-enabled","lifeos.health.worker-enabled","lifeos.knowledge.semantic-worker-enabled"})assertEquals("false",env.getProperty(key),key);
 }
 @Test void explicitAiFlagsDoNotEnableHealthOrSemantic()throws Exception {
  var env=cloud(Map.of("LIFEOS_AI_EXECUTION_ENABLED","true","LIFEOS_UNDERSTANDING_WORKER_ENABLED","true","LIFEOS_HISTORY_ANSWERS_WORKER_ENABLED","true"));
  for(String key:new String[]{"lifeos.ai-execution-enabled","lifeos.understanding.worker-enabled","lifeos.history-answers.worker-enabled"})assertEquals("true",env.getProperty(key),key);
  assertEquals("false",env.getProperty("lifeos.health.worker-enabled"));assertEquals("false",env.getProperty("lifeos.knowledge.semantic-worker-enabled"));
 }
 @Test void disabledGateNeverReadsSettingsOrAccountAndDoesNotAcquireWorkerSlot(){
  var gate=new AiCallGate(null,null);ReflectionTestUtils.setField(gate,"executionEnabled",false);
  assertEquals("deployment_disabled",gate.reason(true));assertNull(gate.worker(true));assertThrows(ApiException.class,gate::begin);
 }
}
