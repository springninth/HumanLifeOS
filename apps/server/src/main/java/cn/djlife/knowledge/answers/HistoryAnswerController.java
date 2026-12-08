package cn.djlife.knowledge.answers;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import java.util.*;
@RestController @RequestMapping("/api/v1/knowledge/conversations")
public class HistoryAnswerController {
 private final HistoryAnswerService service;
 public HistoryAnswerController(HistoryAnswerService service){this.service=service;}
 @PostMapping @ResponseStatus(HttpStatus.CREATED) Map<String,Object> create(@RequestBody(required=false) HistoryAnswerService.Create input,@RequestHeader("Idempotency-Key") String key){return service.create(input,key);}
 @GetMapping Map<String,Object> list(@RequestParam(required=false) Integer offset,@RequestParam(required=false) Integer limit){return service.list(offset,limit);}
 @GetMapping("/{id}") Map<String,Object> turns(@PathVariable UUID id,@RequestParam(required=false) Integer offset,@RequestParam(required=false) Integer limit){return service.turns(id,offset,limit);}
 @PostMapping("/{id}/turns") @ResponseStatus(HttpStatus.ACCEPTED) Map<String,Object> ask(@PathVariable UUID id,@RequestBody HistoryAnswerService.Question input,@RequestHeader("Idempotency-Key") String key){return service.ask(id,input,key);}
 @GetMapping("/{id}/turns/{turn}") Map<String,Object> get(@PathVariable UUID id,@PathVariable UUID turn){return service.get(id,turn);}
 @PostMapping("/{id}/turns/{turn}/retry") @ResponseStatus(HttpStatus.ACCEPTED) Map<String,Object> retry(@PathVariable UUID id,@PathVariable UUID turn,@RequestBody(required=false) Map<String,Object> input,@RequestHeader("Idempotency-Key") String key){if(input!=null&&!input.isEmpty())throw new cn.djlife.platform.ApiException(400,"INVALID_REQUEST","恢复请求不接受额外参数。");return service.retry(id,turn,key);}
}
