package cn.djlife.knowledge;

import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController @RequestMapping("/api/v1/knowledge-archives")
public class KnowledgeArchiveController {
    private final KnowledgeArchiveJobs jobs;
    public KnowledgeArchiveController(KnowledgeArchiveJobs jobs){this.jobs=jobs;}
    @PostMapping @ResponseStatus(HttpStatus.ACCEPTED) Map<String,Object> create(@RequestBody(required=false) KnowledgeArchiveJobs.Options options,@RequestHeader(value="Idempotency-Key",required=false) String key){return jobs.create(options,key);}
    @GetMapping Map<String,Object> list(@RequestParam(defaultValue="20") int limit){return jobs.list(limit);}
    @GetMapping("/{id}") Map<String,Object> read(@PathVariable UUID id){return jobs.read(id);}
    @PostMapping("/{id}/retry") @ResponseStatus(HttpStatus.ACCEPTED) Map<String,Object> retry(@PathVariable UUID id,@RequestBody(required=false) Map<String,Object> body,@RequestHeader(value="Idempotency-Key",required=false) String key){if(body!=null&&!body.isEmpty())throw new cn.djlife.platform.ApiException(400,"INVALID_REQUEST","重试请求只接受空对象。");return jobs.retry(id,key);}
    @GetMapping("/{id}/download") ResponseEntity<FileSystemResource> download(@PathVariable UUID id){var path=jobs.download(id);return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/zip")).header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename("djlife-knowledge-"+id+".zip").build().toString()).header("X-Content-Type-Options","nosniff").body(new FileSystemResource(path));}
}
