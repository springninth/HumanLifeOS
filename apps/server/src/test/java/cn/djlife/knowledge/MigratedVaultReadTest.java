package cn.djlife.knowledge;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class MigratedVaultReadTest {
 @TempDir Path temporary;
 @Test void migratedIdentityReadsExactOriginalWithoutDatabaseWrites() throws Exception {
  Path vault=Files.createDirectory(temporary.resolve("vault"));byte[] bytes="isolated original".getBytes(java.nio.charset.StandardCharsets.UTF_8);
  Files.write(vault.resolve("note.md"),bytes);Path output=Files.createDirectory(temporary.resolve("output"));
  var reader=new ArchiveAssets(null,new com.fasterxml.jackson.databind.ObjectMapper(),temporary.toString(),vault.toString(),temporary.toString(),temporary.toString());
  var asset=new LinkedHashMap<String,Object>(Map.of("kind","vault_original","id","isolated","relative_path","note.md","vault_key","historical-key","sha256",ArchiveAssets.sha(bytes)));
  assertEquals("unavailable",reader.include(asset,output,true,true,issue->{}).get("status"));
  ReflectionTestUtils.setField(reader,"identityKey","historical-key");
  assertEquals("included",reader.include(asset,output,true,true,issue->{}).get("status"));
  assertArrayEquals(bytes,Files.readAllBytes(output.resolve("assets/"+ArchiveAssets.sha(bytes))));
 }
}
