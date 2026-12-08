package cn.djlife.source;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import cn.djlife.platform.ApiException;
import static org.junit.jupiter.api.Assertions.*;
class VaultScanDisabledTest {
 @Test void disabledScanNeverTouchesDirectoryOrDatabase(){
  var scanner=new VaultScanner("nonexistent-isolated-vault",null,null);
  ReflectionTestUtils.setField(scanner,"scanEnabled",false);
  assertDoesNotThrow(scanner::scheduled);
  assertThrows(ApiException.class,scanner::scanConfigured);
 }
}
