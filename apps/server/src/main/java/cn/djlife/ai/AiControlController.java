package cn.djlife.ai;
import org.springframework.web.bind.annotation.*;
import java.util.*;
@RestController @RequestMapping("/api/v1/ai")
public class AiControlController {
 private final AiRuntimeSettings settings;private final CodexAccountCatalog catalog;private final AiQueue queue;private final AntigravityCliTransport antigravity;
 public AiControlController(AiRuntimeSettings settings,CodexAccountCatalog catalog,AiQueue queue,AntigravityCliTransport antigravity){this.settings=settings;this.catalog=catalog;this.queue=queue;this.antigravity=antigravity;}
 @GetMapping("/settings") Map<String,Object> settings(){return settings.view();}
 @PutMapping("/settings") Map<String,Object> save(@RequestBody AiRuntimeSettings.Input input,@RequestHeader(value="If-Match",required=false) String revision,@RequestHeader("Idempotency-Key") String key){return settings.save(input,revision,key);}
 @GetMapping("/runtime") Map<String,Object> runtime(@RequestParam(defaultValue="false") boolean refresh){return catalog.read(refresh,false);}
 @GetMapping("/antigravity/runtime") Map<String,Object> antigravityRuntime(@RequestParam(defaultValue="false") boolean refresh){return antigravity.runtime(refresh);}
 @GetMapping("/queue") Map<String,Object> queue(@RequestParam(required=false) Integer offset,@RequestParam(required=false) Integer limit){return queue.page(offset,limit);}
}
