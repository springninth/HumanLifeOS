package cn.djlife.ai;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiCallGateTest {
 @Test void freezeFailureClearsThreadLocalCredentialAndReleasesSlot(){
  var settings=mock(AiRuntimeSettings.class);var catalog=mock(CodexAccountCatalog.class);var credential=mock(AiApiCredential.class);
  when(settings.selection()).thenReturn(new AiRuntimeSettings.Selection("fixture",null,1,"openai_compatible","http://127.0.0.1/v1"));
  when(credential.configured()).thenReturn(true);when(credential.read()).thenReturn("fixture-secret");
  var gate=new AiCallGate(settings,catalog,credential);
  assertThrows(IllegalStateException.class,()->gate.begin(selected->{throw new IllegalStateException("freeze failed");}));
  assertNull(gate.apiKey());
  try(var next=gate.begin()){assertEquals("fixture-secret",gate.apiKey());}
  assertNull(gate.apiKey());
 }
}
