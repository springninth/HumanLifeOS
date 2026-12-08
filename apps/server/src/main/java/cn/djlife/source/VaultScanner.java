package cn.djlife.source;

import cn.djlife.platform.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import java.io.IOException;

@Service
public class VaultScanner {
    @Value("${lifeos.vault.scan-enabled:true}") private boolean scanEnabled=true;
    private static final Pattern DATE=Pattern.compile("(?<!\\d)(\\d{4})[.\\-年](\\d{1,2})[.\\-月](\\d{1,2})(?!\\d)");
    private final String configured; private final VaultWriter writer;private final ConnectorState control;
    public VaultScanner(@Value("${lifeos.vault-path:}") String configured,VaultWriter writer,ConnectorState control){this.configured=configured;this.writer=writer;this.control=control;}
    public Map<String,Object> status(){
        var state=new LinkedHashMap<>(control.current());
        String phase=configured.isBlank()?"disabled":(!scanEnabled||Boolean.TRUE.equals(state.get("paused")))?"paused":state.get("last_error")!=null?"error":state.get("last_success")!=null?"ready":"waiting";
        state.put("state",phase);state.put("last_scan",state.get("last_success"));
        state.put("message",switch(phase){case "disabled"->"尚未连接日记目录";case "paused"->"自动读取已暂停 · 已接入日记仍可阅读";case "error"->state.get("last_error");case "ready"->"自动读取已开启 · 每分钟检查一次";default->"等待首次扫描";});
        state.put("scope","根目录中的日期 Markdown，以及日记子目录中的 Markdown");return state;
    }
    @Scheduled(initialDelay=1500,fixedDelay=60000)
    public synchronized void scheduled(){try{if(scanEnabled&&!configured.isBlank()&&!control.paused())scanConfigured();}catch(Exception ignored){/* Status is exposed to the UI; original files are never written. */}}
    public synchronized Map<String,Object> setPaused(boolean paused,String key,String revision){return control.setPaused(paused,key,revision);}
    public synchronized Map<String,Object> scanConfigured(){
        if(!scanEnabled)throw new ApiException(503,"VAULT_SCAN_DISABLED","当前部署仅允许读取原件，未启用目录扫描。");
        if(configured.isBlank())return status();
        long start=System.nanoTime();control.started();
        try {
            var result=scan(Path.of(configured));control.succeeded(result,(System.nanoTime()-start)/1_000_000);return status();
        }catch(Exception e){control.failed();throw new ApiException(503,"VAULT_UNAVAILABLE",control.current().get("last_error").toString());}
    }
    // Caller supplies paths only from server configuration or isolated integration tests.
    public synchronized Map<String,Object> scan(Path input) throws IOException {
        Path root=input.toRealPath();
        if(!Files.isDirectory(root))throw new IOException("Vault directory unavailable");
        List<VaultWriter.Document> documents=new ArrayList<>();
        Files.walkFileTree(root,new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path path,BasicFileAttributes attrs){
                return !path.equals(root)&&path.getFileName().toString().startsWith(".")?FileVisitResult.SKIP_SUBTREE:FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path path,BasicFileAttributes attrs) throws IOException {
                if(!attrs.isRegularFile()||!path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".md"))return FileVisitResult.CONTINUE;
                String relative=root.relativize(path).toString().replace('\\','/');
                String name=path.getFileName().toString();var matcher=DATE.matcher(name);
                boolean dated=matcher.find();
                if(!relative.startsWith("日记/")&&!(path.getParent().equals(root)&&dated))return FileVisitResult.CONTINUE;
                if(attrs.size()>2_000_000)throw new IOException("Diary exceeds index limit");
                byte[] bytes=Files.readAllBytes(path);
                String body=StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
                if(body.startsWith("\uFEFF"))body=body.substring(1);
                LocalDate date=null;
                if(dated)try{date=LocalDate.of(Integer.parseInt(matcher.group(1)),Integer.parseInt(matcher.group(2)),Integer.parseInt(matcher.group(3)));}catch(DateTimeException ignored){}
                documents.add(new VaultWriter.Document(relative,name.substring(0,name.length()-3),body,hash(bytes),date,attrs.lastModifiedTime().toInstant()));
                return FileVisitResult.CONTINUE;
            }
        });
        return writer.apply(hash(root.toString().getBytes(StandardCharsets.UTF_8)),documents);
    }
    private static String hash(byte[] bytes){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(Exception e){throw new IllegalStateException(e);}}
}
