package cn.djlife.platform;

import cn.djlife.collection.ImageFormat;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

@RestController @RequestMapping("/api/v1/editor-assets")
public class EditorAssetController {
    private final JdbcTemplate db; private final CommandBus commands;
    public EditorAssetController(JdbcTemplate db,CommandBus commands) { this.db=db; this.commands=commands; }
    @GetMapping Map<String,Object> list(@RequestParam(defaultValue="image") String kind,@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="0") int offset) {
        if(!"image".equals(kind)||q.length()>100||offset<0)throw invalid();
        var rows=db.queryForList("SELECT DISTINCT a.id,a.name,a.size FROM editor_assets a JOIN editor_asset_links l ON l.asset_id=a.id WHERE a.kind='image' AND ((l.type='capture' AND EXISTS(SELECT 1 FROM captures c WHERE c.id=l.record_id AND c.deleted_at IS NULL)) OR (l.type='journal' AND EXISTS(SELECT 1 FROM journals j WHERE j.id=l.record_id AND j.deleted_at IS NULL))) AND position(lower(?) in lower(a.name))>0 ORDER BY a.name,a.id LIMIT 26 OFFSET ?",q,offset);
        boolean more=rows.size()>25;if(more)rows=rows.subList(0,25);
        var items=rows.stream().map(CommandBus::normalize).peek(item->item.put("url","/api/v1/editor-assets/"+item.get("id")+"/content")).toList();
        return Map.of("items",items,"offset",offset,"has_more",more);
    }
    @PostMapping(consumes=MediaType.MULTIPART_FORM_DATA_VALUE) @ResponseStatus(HttpStatus.CREATED)
    Map<String,Object> upload(@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestPart("file") MultipartFile file) {
        if(file.isEmpty() || file.getSize()>20*1024*1024) throw invalid();
        byte[] bytes; try { bytes=file.getBytes(); } catch(Exception e) { throw invalid(); }
        if(bytes.length==0 || bytes.length>20*1024*1024) throw invalid();
        String image=ImageFormat.detect(bytes);
        if(image!=null && bytes.length>12*1024*1024) throw new ApiException(400,"INVALID_REQUEST","图片大小不能超过 12 MiB。");
        if(image==null && file.getContentType()!=null && file.getContentType().startsWith("image/")) throw new ApiException(415,"UNSUPPORTED_IMAGE","只支持 JPEG、PNG、WebP 或 GIF 图片。");
        String name=Optional.ofNullable(file.getOriginalFilename()).orElse("attachment").replace('\\','/');
        name=name.substring(name.lastIndexOf('/')+1).strip(); if(name.isBlank()) name="attachment";
        name=name.replaceAll("[\\p{Cntrl}]",""); if(name.isBlank() || name.length()>255) throw invalid();
        String sha; try { sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); } catch(Exception e) { throw new IllegalStateException(e); }
        String safeName=name, mime=image==null?"application/octet-stream":image, kind=image==null?"file":"image";
        return commands.execute(key,"editor.asset.upload",Map.of("name",safeName,"sha256",sha,"size",bytes.length),null,()-> {
            var rows=db.queryForList("SELECT id FROM editor_assets WHERE sha256=?",sha);
            UUID id;
            if(rows.isEmpty()) {
                id=UUID.randomUUID();
                db.update("INSERT INTO editor_assets(id,name,mime_type,size,kind,sha256,content) VALUES(?,?,?,?,?,?,?)",id,safeName,mime,bytes.length,kind,sha,bytes);
                long cursor=db.queryForObject("UPDATE change_clock SET value=value+1 WHERE id=1 RETURNING value",Long.class);
                db.update("INSERT INTO changes(cursor,object_type,object_id,revision,action,operation_id) VALUES(?,'editor_asset',?,1,'created',?)",cursor,id,key);
            } else id=(UUID)rows.get(0).get("id");
            return new LinkedHashMap<>(Map.of("item",metadata(id)));
        });
    }
    @GetMapping("/{id}") Map<String,Object> read(@PathVariable UUID id) { return Map.of("item",metadata(id)); }
    @GetMapping("/{id}/content") ResponseEntity<byte[]> content(@PathVariable UUID id) {
        var row=commands.one("SELECT name,mime_type,kind,content FROM editor_assets WHERE id=?",id);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType((String)row.get("mime_type")))
            .header(HttpHeaders.CONTENT_DISPOSITION,(row.get("kind").equals("image")?ContentDisposition.inline():ContentDisposition.attachment()).filename((String)row.get("name"),StandardCharsets.UTF_8).build().toString())
            .header("X-Content-Type-Options","nosniff").body((byte[])row.get("content"));
    }
    private Map<String,Object> metadata(UUID id) {
        var row=commands.one("SELECT id,name,mime_type,size,kind,created_at FROM editor_assets WHERE id=?",id);
        row.put("url","/api/v1/editor-assets/"+id+"/content"); return row;
    }
    private static ApiException invalid() { return new ApiException(400,"INVALID_REQUEST","附件大小必须为 1 字节至 20 MB，文件名不能超过255字符。"); }
}
