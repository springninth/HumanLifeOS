package cn.djlife.understanding;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/v1/record-understanding")
public class RecordUnderstandingController {
    private final RecordUnderstandingService service;
    public RecordUnderstandingController(RecordUnderstandingService service) { this.service=service; }
    @GetMapping("/settings") Map<String,Object> settings() { return service.settings(); }
    @PutMapping("/settings") Map<String,Object> settings(@RequestBody RecordUnderstandingService.SettingsInput input,@RequestHeader(value="Idempotency-Key",required=false) String key) { return service.settings(input,key); }
    @GetMapping("/history-memory") Map<String,Object> history(@RequestParam(required=false) Integer offset,@RequestParam(required=false) Integer limit){return service.historyPage(offset,limit);}
    @GetMapping("/{sourceType}/{id}") Map<String,Object> view(@PathVariable String sourceType,@PathVariable UUID id,@RequestParam(defaultValue="record") String purpose,@RequestParam(required=false) UUID job_id) { return service.view(sourceType,id,purpose,job_id); }
    @GetMapping("/{sourceType}/{id}/plan") Map<String,Object> plan(@PathVariable String sourceType,@PathVariable UUID id,@RequestParam long source_revision){return service.plan(sourceType,id,source_revision);}
    @PostMapping("/{sourceType}/{id}/generate") @ResponseStatus(HttpStatus.ACCEPTED)
    Map<String,Object> generate(@PathVariable String sourceType,@PathVariable UUID id,@RequestBody RecordUnderstandingService.GenerateInput input,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestParam(defaultValue="record") String purpose) { if(!purpose.equals("record"))throw new cn.djlife.platform.ApiException(400,"INVALID_REQUEST","历史认识由全局资源策略继续，无需逐篇授权。");return service.generate(sourceType,id,input,key); }
    @PostMapping("/{sourceType}/{id}/confirm") Map<String,Object> confirm(@PathVariable String sourceType,@PathVariable UUID id,@RequestBody RecordUnderstandingService.ConfirmInput input,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestParam(defaultValue="record") String purpose,@RequestParam(required=false) UUID job_id) { return service.confirm(sourceType,id,input,key,purpose,job_id); }
}
