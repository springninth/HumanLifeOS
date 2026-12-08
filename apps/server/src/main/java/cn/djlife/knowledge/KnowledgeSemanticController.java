package cn.djlife.knowledge;

import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController @RequestMapping("/api/v1/knowledge/semantic")
public class KnowledgeSemanticController {
    private final KnowledgeSemanticIndex index;
    public KnowledgeSemanticController(KnowledgeSemanticIndex index){this.index=index;}
    @GetMapping("/status") Map<String,Object> status(){return index.status();}
    @PostMapping("/control") Map<String,Object> control(@RequestBody KnowledgeSemanticIndex.Control input,@RequestHeader(value="Idempotency-Key",required=false) String key){return index.control(input,key);}
}
