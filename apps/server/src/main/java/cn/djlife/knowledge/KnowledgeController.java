package cn.djlife.knowledge;

import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/v1/knowledge")
public class KnowledgeController {
    private final KnowledgeAccess knowledge;
    public KnowledgeController(KnowledgeAccess knowledge) { this.knowledge=knowledge; }
    @GetMapping("/capabilities") Map<String,Object> capabilities() { return knowledge.capabilities(); }
    @PostMapping("/query") Map<String,Object> query(@RequestBody KnowledgeAccess.Query query) { return knowledge.query(query); }
    @PostMapping("/relations") Map<String,Object> relations(@RequestBody KnowledgeAccess.Relations input){return knowledge.relations(input);}
    @PostMapping("/versions") Map<String,Object> versions(@RequestBody KnowledgeAccess.Reference input){return knowledge.versions(input);}
    @PostMapping("/read") Map<String,Object> read(@RequestBody KnowledgeAccess.Read read) { return knowledge.read(read); }
    @PostMapping("/context") Map<String,Object> context(@RequestBody KnowledgeAccess.Context context) { return knowledge.context(context); }
}
