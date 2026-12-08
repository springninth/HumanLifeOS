package cn.djlife.health;

import cn.djlife.platform.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/health")
public class HealthController {
    private final HealthService service;
    public HealthController(HealthService service){this.service=service;}
    public record QrStart(String region){}
    public record QrPoll(UUID qr_session_id){}
    public record SyncInput(LocalDate start_date,LocalDate end_date){}
    public record Settings(boolean auto_sync_enabled){}
    public record KnowledgePolicy(Boolean enabled,java.util.List<String> allowed_metrics){}
    @GetMapping("/status") public Map<String,Object> status(){return service.status();}
    @PostMapping("/qr/start") public Map<String,Object> qrStart(@RequestBody(required=false) QrStart input){
        return service.qrStart(input==null?null:input.region());
    }
    @PostMapping("/qr/poll") public Map<String,Object> qrPoll(@RequestBody QrPoll input){
        if(input==null||input.qr_session_id()==null)throw new ApiException(400,"INVALID_REQUEST","缺少扫码会话编号。");
        return service.qrPoll(input.qr_session_id());
    }
    @PostMapping("/sync") public ResponseEntity<Map<String,Object>> sync(@RequestBody(required=false) SyncInput input){
        var queued=service.queue(input==null?null:input.start_date(),input==null?null:input.end_date());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(queued);
    }
    @PatchMapping("/settings") public Map<String,Object> settings(@RequestBody Settings input){
        if(input==null)throw new ApiException(400,"INVALID_REQUEST","缺少自动同步设置。");
        return service.settings(input.auto_sync_enabled());
    }
    @GetMapping("/knowledge-policy") public Map<String,Object> knowledgePolicy(){return service.knowledgePolicy();}
    @PatchMapping("/knowledge-policy") public Map<String,Object> knowledgePolicy(@RequestBody KnowledgePolicy input,
            @RequestHeader(value="Idempotency-Key",required=false) String key,
            @RequestHeader(value="If-Match",required=false) String revision){
        return service.knowledgePolicy(input==null?null:input.enabled(),input==null?null:input.allowed_metrics(),key,revision);
    }
    @PostMapping("/disconnect") public Map<String,Object> disconnect(){return service.disconnect();}
    @GetMapping("/day") public Map<String,Object> day(@RequestParam LocalDate date){return service.day(date);}
    @GetMapping("/range") public Map<String,Object> range(@RequestParam("from") LocalDate start,@RequestParam("to") LocalDate end){
        return service.range(start,end);
    }
}
