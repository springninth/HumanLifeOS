package cn.djlife.memory;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Reading and downloading the same live memory documents without selecting evidence by hand. */
@RestController
@RequestMapping("/api/v1/memories/documents")
public class MemoryDocumentController {
    private final MemoryDocuments documents;
    public MemoryDocumentController(MemoryDocuments documents){this.documents=documents;}

    @GetMapping
    Map<String,Object> index(){return Map.of("documents",documents.index());}

    @GetMapping(value="/{id}.md",produces="text/markdown")
    ResponseEntity<String> markdown(@PathVariable String id){
        var rendered=documents.render(id);
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType("text/markdown;charset=UTF-8"))
            .header(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(rendered.file().name(),StandardCharsets.UTF_8).build().toString())
            .header(HttpHeaders.CACHE_CONTROL,"private, no-store")
            .body(rendered.markdown());
    }
}
