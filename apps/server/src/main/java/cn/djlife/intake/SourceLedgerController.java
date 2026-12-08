package cn.djlife.intake;

import cn.djlife.collection.ImageFormat;
import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;

@RestController
@RequestMapping("/api/v1/intake")
public class SourceLedgerController {
    public record SourceInput(String relative_path, String expected_sha256, OffsetDateTime source_created_at) {}
    public record SourceBatch(@NotEmpty @Size(max=100) List<@Valid SourceInput> items) {}
    public record ReferenceInput(UUID source_id, String locator) {}
    public record ReferenceBatch(@NotEmpty @Size(max=100) List<@Valid ReferenceInput> items) {}
    private record Verified(Path path, String sha256, long bytes, Instant modified) {}

    private final JdbcTemplate db;
    private final CommandBus commands;
    private final Path root;

    public SourceLedgerController(JdbcTemplate db, CommandBus commands,
                                  @Value("${lifeos.source-root:data/life_sources/incoming}") String root) {
        this.db = db;
        this.commands = commands;
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    @PostMapping("/batches/{batch}/sources")
    Map<String,Object> register(@PathVariable String batch,
                                @RequestHeader(value="Idempotency-Key",required=false) String key,
                                @Valid @RequestBody SourceBatch input) {
        batchPath(batch);
        for (SourceInput item : input.items()) validateSource(item);
        return commands.execute(key,"intake.sources/"+batch,input,null,()-> {
            var results = new ArrayList<Map<String,Object>>();
            var seen = new HashSet<String>();
            // Verify every file before the first write; the surrounding command transaction remains atomic.
            var verified = new ArrayList<Verified>();
            for (SourceInput item : input.items()) {
                if (!seen.add(item.relative_path())) throw invalid("批次中有重复的相对路径。");
                Verified file = verify(batch,item.relative_path());
                if (!file.sha256().equalsIgnoreCase(item.expected_sha256()))
                    throw new ApiException(409,"SOURCE_HASH_MISMATCH","来源文件与声明的 SHA-256 不一致。");
                verified.add(file);
            }
            for (int i=0; i<input.items().size(); i++) {
                SourceInput item=input.items().get(i);
                Verified file=verified.get(i);
                var existing=db.queryForList("SELECT l.id,l.asset_sha256,l.source_created_at,a.bytes FROM intake_source_locations l JOIN intake_assets a ON a.sha256=l.asset_sha256 WHERE l.batch=? AND l.relative_path=?",batch,item.relative_path());
                if (!existing.isEmpty()) {
                    var row=existing.get(0);
                    if (!row.get("asset_sha256").toString().equals(file.sha256()) ||
                        ((Number)row.get("bytes")).longValue()!=file.bytes() ||
                        !Objects.equals(asInstant(row.get("source_created_at")), item.source_created_at()==null?null:item.source_created_at().toInstant()))
                        throw new ApiException(409,"SOURCE_LOCATION_CONFLICT","这个来源位置已经登记为其他内容或元数据。");
                } else {
                    db.update("INSERT INTO intake_assets(sha256,bytes) VALUES(?,?) ON CONFLICT(sha256) DO NOTHING",file.sha256(),file.bytes());
                    UUID id=UUID.randomUUID();
                    db.update("INSERT INTO intake_source_locations(id,asset_sha256,batch,relative_path,source_created_at,file_modified_at) VALUES(?,?,?,?,?,?)",
                        id,file.sha256(),batch,item.relative_path(),item.source_created_at(),file.modified().atOffset(ZoneOffset.UTC));
                    long cursor=db.queryForObject("UPDATE change_clock SET value=value+1 WHERE id=1 RETURNING value",Long.class);
                    db.update("INSERT INTO changes(cursor,object_type,object_id,revision,action,operation_id) VALUES(?,'intake_source',?,1,'registered',?)",cursor,id,key);
                }
                results.add(source(db.queryForMap("SELECT l.id,l.batch,l.relative_path,l.source_created_at,a.sha256,a.bytes FROM intake_source_locations l JOIN intake_assets a ON a.sha256=l.asset_sha256 WHERE l.batch=? AND l.relative_path=?",batch,item.relative_path()),"verified"));
            }
            var result=new LinkedHashMap<String,Object>(); result.put("items",results); return result;
        });
    }

    @PostMapping("/captures/{captureId}/references")
    Map<String,Object> link(@PathVariable UUID captureId,
                            @RequestHeader(value="Idempotency-Key",required=false) String key,
                            @Valid @RequestBody ReferenceBatch input) {
        for (ReferenceInput ref:input.items()) {
            if(ref==null || ref.source_id()==null || ref.locator()!=null && ref.locator().length()>1000)
                throw invalid("来源关联内容无效。");
        }
        return commands.execute(key,"intake.references/"+captureId,input,null,()-> {
            commands.one("SELECT id FROM captures WHERE id=?",captureId);
            for (ReferenceInput ref:input.items()) {
                commands.one("SELECT id FROM intake_source_locations WHERE id=?",ref.source_id());
                String locator=ref.locator()==null?"":ref.locator();
                int inserted=db.update("INSERT INTO intake_capture_references(id,capture_id,source_id,locator) VALUES(?,?,?,?) ON CONFLICT(capture_id,source_id,locator) DO NOTHING",UUID.randomUUID(),captureId,ref.source_id(),locator);
                if(inserted>0) {
                    UUID id=db.queryForObject("SELECT id FROM intake_capture_references WHERE capture_id=? AND source_id=? AND locator=?",UUID.class,captureId,ref.source_id(),locator);
                    long cursor=db.queryForObject("UPDATE change_clock SET value=value+1 WHERE id=1 RETURNING value",Long.class);
                    db.update("INSERT INTO changes(cursor,object_type,object_id,revision,action,operation_id) VALUES(?,'intake_reference',?,1,'linked',?)",cursor,id,key);
                }
            }
            var result=new LinkedHashMap<String,Object>(); result.put("items",references(captureId)); return result;
        });
    }

    @GetMapping("/captures/{captureId}/references")
    Map<String,Object> read(@PathVariable UUID captureId) {
        commands.one("SELECT id FROM captures WHERE id=?",captureId);
        return Map.of("items",references(captureId));
    }

    @GetMapping("/sources/{sourceId}/download")
    ResponseEntity<StreamingResponseBody> download(@PathVariable UUID sourceId) {
        return sourceFile(sourceId,false);
    }

    @GetMapping("/sources/{sourceId}/preview")
    ResponseEntity<StreamingResponseBody> preview(@PathVariable UUID sourceId) {
        return sourceFile(sourceId,true);
    }

    private ResponseEntity<StreamingResponseBody> sourceFile(UUID sourceId,boolean preview) {
        var row=commands.one("SELECT l.batch,l.relative_path,a.sha256,a.bytes FROM intake_source_locations l JOIN intake_assets a ON a.sha256=l.asset_sha256 WHERE l.id=?",sourceId);
        Verified file=verify((String)row.get("batch"),(String)row.get("relative_path"));
        if (!file.sha256().equals(row.get("sha256")) || file.bytes()!=((Number)row.get("bytes")).longValue())
            throw new ApiException(409,"SOURCE_CHANGED","已登记来源的文件内容发生变化。");
        Path snapshot=null;
        try {
            snapshot=Files.createTempFile("lifeos-source-", ".download");
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            long size=0;
            try(InputStream input=Files.newInputStream(file.path()); OutputStream output=Files.newOutputStream(snapshot)) {
                byte[] buffer=new byte[65536]; int n;
                while((n=input.read(buffer))!=-1) { digest.update(buffer,0,n); output.write(buffer,0,n); size+=n; }
            }
            String hash=HexFormat.of().formatHex(digest.digest());
            if(size!=file.bytes() || !hash.equals(file.sha256()))
                throw new ApiException(409,"SOURCE_CHANGED","下载期间来源文件发生变化。");
            String imageType=null;
            if(preview) {
                byte[] header=new byte[12];
                try(InputStream input=Files.newInputStream(snapshot)) {
                    int n=input.read(header);
                    imageType=ImageFormat.detect(n<0?new byte[0]:Arrays.copyOf(header,n));
                }
                if(imageType==null) throw new ApiException(415,"UNSUPPORTED_IMAGE","来源文件不是可预览的 JPEG、PNG、WebP 或 GIF 图片。");
            }
            String filename=file.path().getFileName().toString();
            Path ready=snapshot;
            StreamingResponseBody body=output->{
                try(InputStream input=Files.newInputStream(ready)) { input.transferTo(output); }
                finally { Files.deleteIfExists(ready); }
            };
            return ResponseEntity.ok().contentLength(size).contentType(preview?MediaType.parseMediaType(imageType):MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION,(preview?ContentDisposition.inline():ContentDisposition.attachment()).filename(filename,StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options","nosniff").body(body);
        } catch(ApiException e) { if(snapshot!=null) deleteQuietly(snapshot); throw e; }
        catch(Exception e) { if(snapshot!=null) deleteQuietly(snapshot); throw new ApiException(409,"SOURCE_UNAVAILABLE","来源文件无法读取。"); }
    }

    private List<Map<String,Object>> references(UUID captureId) {
        var rows=db.queryForList("SELECT r.id,r.source_id,r.locator,l.batch,l.relative_path,l.source_created_at,a.sha256,a.bytes FROM intake_capture_references r JOIN intake_source_locations l ON l.id=r.source_id JOIN intake_assets a ON a.sha256=l.asset_sha256 WHERE r.capture_id=? ORDER BY r.created_at,r.id",captureId);
        var result=new ArrayList<Map<String,Object>>();
        for(var row:rows) {
            String status;
            try {
                Verified file=verify((String)row.get("batch"),(String)row.get("relative_path"));
                status=file.sha256().equals(row.get("sha256")) && file.bytes()==((Number)row.get("bytes")).longValue()?"verified":"changed";
            } catch(ApiException e) { status="missing"; }
            var item=source(row,status); item.put("source_id",row.get("source_id").toString()); item.put("locator",row.get("locator"));
            result.add(item);
        }
        return result;
    }

    private static Map<String,Object> source(Map<String,Object> row,String status) {
        var item=new LinkedHashMap<String,Object>();
        item.put("id",row.get("id").toString());
        item.put("source_id",row.containsKey("source_id")?row.get("source_id").toString():row.get("id").toString());
        item.put("batch",row.get("batch")); item.put("relative_path",row.get("relative_path"));
        item.put("sha256",row.get("sha256")); item.put("bytes",row.get("bytes"));
        Object created=row.get("source_created_at"); item.put("source_created_at",created==null?null:asInstant(created).toString());
        item.put("status",status); return item;
    }

    private static void validateSource(SourceInput item) {
        if(item==null || item.relative_path()==null || item.relative_path().length()>1000 ||
           item.expected_sha256()==null || !item.expected_sha256().matches("[0-9a-fA-F]{64}"))
            throw invalid("来源路径或 SHA-256 无效。");
        relative(item.relative_path());
    }
    private static Path relative(String name) {
        if(name.isBlank() || name.contains("\\") || name.startsWith("/") || name.endsWith("/") || name.contains(":"))
            throw invalid("相对路径无效。");
        for(String part:name.split("/",-1)) if(part.isBlank() || part.equals(".") || part.equals("..")) throw invalid("相对路径无效。");
        return Path.of(name);
    }
    private Path batchPath(String batch) {
        if(batch==null || !batch.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,119}") || batch.equals(".") || batch.equals(".."))
            throw invalid("批次名称无效。");
        return root.resolve(batch);
    }
    private Verified verify(String batch,String name) {
        Path path=batchPath(batch).resolve(relative(name)).normalize();
        if(!path.startsWith(batchPath(batch))) throw invalid("相对路径越界。");
        try {
            Path base=root.toRealPath();
            Path batchReal=batchPath(batch).toRealPath();
            if(Files.isSymbolicLink(batchPath(batch)) || !batchReal.startsWith(base) || !Files.isDirectory(batchReal))
                throw invalid("批次目录无效。");
            Path walk=batchPath(batch);
            for(Path part:relative(name)) {
                walk=walk.resolve(part);
                if(Files.isSymbolicLink(walk)) throw invalid("来源路径不能含符号链接。");
            }
            Path real=path.toRealPath();
            if(!real.startsWith(batchReal) || !Files.isRegularFile(real)) throw invalid("来源文件无效。");
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            long size=0;
            try(InputStream stream=Files.newInputStream(real)) {
                byte[] buffer=new byte[65536]; int n;
                while((n=stream.read(buffer))!=-1) { digest.update(buffer,0,n); size+=n; }
            }
            return new Verified(real,HexFormat.of().formatHex(digest.digest()),size,Files.getLastModifiedTime(real).toInstant());
        } catch(ApiException e) { throw e; }
        catch(NoSuchFileException e) { throw new ApiException(404,"SOURCE_MISSING","来源文件不存在。"); }
        catch(Exception e) { throw new ApiException(409,"SOURCE_UNAVAILABLE","来源文件无法读取。"); }
    }
    private static Instant asInstant(Object value) {
        if(value==null) return null;
        if(value instanceof java.sql.Timestamp timestamp) return timestamp.toInstant();
        if(value instanceof OffsetDateTime date) return date.toInstant();
        return Instant.parse(value.toString());
    }
    private static ApiException invalid(String message) { return new ApiException(400,"INVALID_REQUEST",message); }
    private static void deleteQuietly(Path path) { try { Files.deleteIfExists(path); } catch(Exception ignored) {} }
}
