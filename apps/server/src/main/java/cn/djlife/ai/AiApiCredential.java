package cn.djlife.ai;
import cn.djlife.platform.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;

/** API credential stays outside database, logs, command payloads and call snapshots. */
@Service
public class AiApiCredential {
 private final Path file;
 public AiApiCredential(@Value("${lifeos.ai.api-key-file:${user.home}/.lifeos/ai-api-key}") String path){file=Path.of(path).toAbsolutePath();}
 public synchronized String read(){try{return Files.exists(file)?Files.readString(file,StandardCharsets.UTF_8):null;}catch(Exception e){throw new ApiException(503,"AI_API_KEY_UNAVAILABLE","无法读取服务端 API 密钥。");}}
 public synchronized boolean configured(){String key=read();return key!=null&&!key.isBlank();}
 public static void validate(String key){if(key==null||key.isBlank()||key.length()>4096||key.chars().anyMatch(c->c<33||c>126))throw new ApiException(400,"AI_API_KEY_INVALID","API 密钥格式无效。");}
 public synchronized void save(String key){
  validate(key);
  try {
   Path dir=file.getParent();Files.createDirectories(dir);Path tmp=Files.createTempFile(dir,".ai-key-",".tmp");
   try {
    if(Files.getFileStore(tmp).supportsFileAttributeView("posix"))Files.setPosixFilePermissions(tmp,PosixFilePermissions.fromString("rw-------"));
    else if(Files.getFileStore(tmp).supportsFileAttributeView("acl")){
     var acl=Files.getFileAttributeView(tmp,AclFileAttributeView.class);var owner=Files.getOwner(tmp);
     acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner).setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
    } else throw new IllegalStateException("private permissions unavailable");
    Files.writeString(tmp,key,StandardCharsets.UTF_8,StandardOpenOption.TRUNCATE_EXISTING);
    try{Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}catch(AtomicMoveNotSupportedException e){throw new IllegalStateException("atomic credential replacement unavailable");}
   } finally {Files.deleteIfExists(tmp);}
  }catch(Exception e){throw new ApiException(503,"AI_API_KEY_UNAVAILABLE","无法安全保存服务端 API 密钥。");}
 }
}
