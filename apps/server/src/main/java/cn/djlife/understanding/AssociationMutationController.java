package cn.djlife.understanding;

import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/v1/record-associations")
public class AssociationMutationController {
    private final AssociationMutationService service;
    public AssociationMutationController(AssociationMutationService service){this.service=service;}
    @GetMapping("/options") Map<String,Object> options(@RequestParam(defaultValue="") String q,@RequestParam(required=false) List<String> types,@RequestParam(required=false) String cursor,@RequestParam(defaultValue="20") int limit){return service.options(q,types,cursor,limit);}
    @GetMapping("/sources") Map<String,Object> sources(@RequestParam String type,@RequestParam UUID id){return service.sources(type,id);}
    @GetMapping("/{id}") Map<String,Object> read(@PathVariable UUID id){return service.read(id);}
    @PostMapping("/{id}/revoke") Map<String,Object> revoke(@PathVariable UUID id,@RequestBody(required=false) AssociationMutationService.RevokeInput input,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestHeader(value="If-Match",required=false) String version){return service.revoke(id,input,key,version);}
    @PostMapping("/{id}/rebind") Map<String,Object> rebind(@PathVariable UUID id,@RequestBody AssociationMutationService.RebindInput input,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestHeader(value="If-Match",required=false) String version){return service.rebind(id,input,key,version);}
}
