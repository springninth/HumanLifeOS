package cn.djlife.collection;

import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.security.MessageDigest;
import java.util.*;

@RestController
@RequestMapping("/api/v1/collections/{collectionId}/images")
public class CollectionImageController {
    private static final int MAX_BYTES=12*1024*1024;
    private final JdbcTemplate db;
    private final CommandBus commands;

    public CollectionImageController(JdbcTemplate db,CommandBus commands) { this.db=db; this.commands=commands; }

    @GetMapping
    Map<String,Object> list(@PathVariable UUID collectionId) {
        collection(collectionId);
        return Map.of("items",db.queryForList("SELECT id,filename,content_type,bytes,created_at FROM collection_images WHERE collection_id=? AND deleted_at IS NULL ORDER BY created_at,id",collectionId)
            .stream().map(CommandBus::normalize).toList());
    }

    @PostMapping(consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    Map<String,Object> upload(@PathVariable UUID collectionId,
                              @RequestHeader(value="Idempotency-Key",required=false) String key,
                              @RequestPart("file") MultipartFile file) {
        if(file.isEmpty() || file.getSize()>MAX_BYTES) throw invalid("图片大小必须在 1 字节至 12 MB 之间。");
        byte[] content;
        try { content=file.getBytes(); } catch(Exception e) { throw invalid("无法读取上传图片。"); }
        if(content.length==0 || content.length>MAX_BYTES) throw invalid("图片大小必须在 1 字节至 12 MB 之间。");
        String type=ImageFormat.detect(content);
        if(type==null) throw new ApiException(415,"UNSUPPORTED_IMAGE","只支持 JPEG、PNG、WebP 或 GIF 图片。");
        String filename=file.getOriginalFilename();
        if(filename==null || filename.isBlank()) filename="image";
        filename=filename.replace('\\','/'); filename=filename.substring(filename.lastIndexOf('/')+1).strip();
        if(filename.isBlank()) filename="image";
        if(filename.length()>255) throw invalid("图片文件名过长。");
        String sha;
        try { sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)); }
        catch(Exception e) { throw new IllegalStateException(e); }
        final String safeName=filename;
        return commands.execute(key,"collection.image.upload/"+collectionId,Map.of("filename",safeName,"sha256",sha,"bytes",content.length),null,()->{
            collection(collectionId);
            var existing=db.queryForList("SELECT id,filename,content_type,bytes,created_at FROM collection_images WHERE collection_id=? AND sha256=? AND deleted_at IS NULL",collectionId,sha);
            if(!existing.isEmpty()) return new LinkedHashMap<>(Map.of("item",CommandBus.normalize(existing.get(0))));
            int count=db.queryForObject("SELECT count(*) FROM collection_images WHERE collection_id=? AND deleted_at IS NULL",Integer.class,collectionId);
            if(count>=12) throw new ApiException(409,"IMAGE_LIMIT","每件藏品最多保留 12 张图片。");
            UUID id=UUID.randomUUID();
            db.update("INSERT INTO collection_images(id,collection_id,filename,content_type,content,bytes,sha256) VALUES(?,?,?,?,?,?,?)",id,collectionId,safeName,type,content,content.length,sha);
            change(id,"created",1,key);
            return new LinkedHashMap<>(Map.of("item",image(collectionId,id)));
        });
    }

    @GetMapping("/{imageId}/content")
    ResponseEntity<byte[]> content(@PathVariable UUID collectionId,@PathVariable UUID imageId) {
        collection(collectionId);
        var rows=db.queryForList("SELECT content,content_type FROM collection_images WHERE collection_id=? AND id=? AND deleted_at IS NULL",collectionId,imageId);
        if(rows.isEmpty()) throw new ApiException(404,"NOT_FOUND","没有找到这张图片。");
        var row=rows.get(0);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType((String)row.get("content_type")))
            .header(HttpHeaders.CONTENT_DISPOSITION,"inline").header("X-Content-Type-Options","nosniff")
            .body((byte[])row.get("content"));
    }

    @DeleteMapping("/{imageId}")
    Map<String,Object> delete(@PathVariable UUID collectionId,@PathVariable UUID imageId,
                              @RequestHeader(value="Idempotency-Key",required=false) String key) {
        return commands.execute(key,"collection.image.delete/"+collectionId+"/"+imageId,Map.of(),null,()->{
            collection(collectionId);
            var item=image(collectionId,imageId);
            db.update("UPDATE collection_images SET deleted_at=now() WHERE collection_id=? AND id=? AND deleted_at IS NULL",collectionId,imageId);
            change(imageId,"deleted",2,key);
            return new LinkedHashMap<>(Map.of("item",item));
        });
    }

    private void collection(UUID id) {
        commands.one("SELECT id FROM collections WHERE id=? AND deleted_at IS NULL",id);
    }
    private Map<String,Object> image(UUID collectionId,UUID imageId) {
        return commands.one("SELECT id,filename,content_type,bytes,created_at FROM collection_images WHERE collection_id=? AND id=? AND deleted_at IS NULL",collectionId,imageId);
    }
    private void change(UUID id,String action,int revision,String key) {
        long cursor=db.queryForObject("UPDATE change_clock SET value=value+1 WHERE id=1 RETURNING value",Long.class);
        db.update("INSERT INTO changes(cursor,object_type,object_id,revision,action,operation_id) VALUES(?,'collection_image',?,?,?,?)",cursor,id,revision,action,key);
    }
    private static ApiException invalid(String message) { return new ApiException(400,"INVALID_REQUEST",message); }
}
