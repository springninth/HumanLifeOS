package cn.djlife.journal;

import cn.djlife.ai.AiCallGate;
import cn.djlife.analysis.CodexDayAnalysisService;
import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import jakarta.annotation.PreDestroy;

@RestController
@RequestMapping("/api/v1/day-writing/{date}/polish")
public class DayWritingPolishController {
    private final JdbcTemplate db; private final DayWritingController writing; private final ObjectMapper json;
    private final AiCallGate gate; private final CodexDayAnalysisService model;
    public DayWritingPolishController(JdbcTemplate db,DayWritingController writing,ObjectMapper json,AiCallGate gate,CodexDayAnalysisService model){this.db=db;this.writing=writing;this.json=json;this.gate=gate;this.model=model;}
    record Input(Boolean force){}
    private record Snapshot(String encoded,String hash,String body){}
    private Snapshot snapshot(LocalDate date){
        var projection=writing.read(date);String body=projection.get("body").toString();
        try{String encoded=json.writeValueAsString(projection.get("entries"));String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(encoded.getBytes(StandardCharsets.UTF_8)));return new Snapshot(encoded,hash,body);}
        catch(Exception e){throw new IllegalStateException("Cannot encode writing snapshot",e);}
    }
    private Map<String,Object> item(LocalDate date,String where){
        var rows=db.queryForList("SELECT id,writing_date,source_hash,status,body,error_code,message,model,model_effort,model_settings_revision,created_at,updated_at FROM day_writing_polishes WHERE writing_date=? "+where+" ORDER BY sequence_id DESC LIMIT 1",date);
        return rows.isEmpty()?null:CommandBus.normalize(rows.get(0));
    }
    @GetMapping public Map<String,Object> read(@PathVariable LocalDate date){
        var result=item(date,"AND status='succeeded'");var response=new LinkedHashMap<String,Object>();response.put("item",item(date,""));response.put("result",result);response.put("stale",result!=null&&!Objects.equals(result.get("source_hash"),snapshot(date).hash()));return response;
    }
    @PostMapping @Transactional public Map<String,Object> create(@PathVariable LocalDate date,@RequestBody(required=false) Input input){
        db.queryForObject("SELECT pg_advisory_xact_lock(hashtext(?))",Object.class,"day-writing-polish:"+date);
        Snapshot source=snapshot(date);
        if(source.body().isBlank()||source.body().length()>15000)throw new ApiException(400,"WRITING_INPUT_INVALID","当天原文为空或超过 15000 字，未调用模型。");
        var active=item(date,"AND status IN ('queued','running')");
        if(active!=null)return read(date);
        boolean force=input!=null&&Boolean.TRUE.equals(input.force());
        var cached=item(date,"AND status='succeeded'");
        if(!force&&cached!=null&&source.hash().equals(cached.get("source_hash")))return read(date);
        db.update("INSERT INTO day_writing_polishes(id,writing_date,source_hash,source_snapshot,source_body,status) VALUES(?,?,?,?::jsonb,?,'queued')",UUID.randomUUID(),date,source.hash(),source.encoded(),source.body());
        return read(date);
    }
    private final AtomicBoolean working=new AtomicBoolean();
    private final ExecutorService executor=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"lifeos-day-writing-polish");t.setDaemon(true);return t;});
    @Scheduled(initialDelay=5000,fixedDelay=5000)
    public void poll(){
        if(!working.compareAndSet(false,true))return;
        executor.submit(()->{try{work();}finally{working.set(false);}});
    }
    @PreDestroy void close(){executor.shutdownNow();}
    public void work(){
        db.update("UPDATE day_writing_polishes SET status='failed',error_code='WORKER_LEASE_EXPIRED',message='执行中断，请重新整理',lease_until=NULL,updated_at=now() WHERE status='running' AND lease_until<now()");
        boolean pending=Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM day_writing_polishes WHERE status='queued' AND (next_attempt_at IS NULL OR next_attempt_at<=now()))",Boolean.class));
        try(var permit=gate.worker(pending)){
            if(permit==null)return;
            var rows=db.queryForList("UPDATE day_writing_polishes SET status='running',lease_until=now()+interval '240 seconds',updated_at=now() WHERE id=(SELECT id FROM day_writing_polishes WHERE status='queued' AND (next_attempt_at IS NULL OR next_attempt_at<=now()) ORDER BY sequence_id FOR UPDATE SKIP LOCKED LIMIT 1) RETURNING id,writing_date,source_body");
            if(rows.isEmpty())return;
            var job=rows.get(0);UUID id=(UUID)job.get("id");LocalDate date=((java.sql.Date)job.get("writing_date")).toLocalDate();
            try{
                var result=model.polishWriting(date,job.get("source_body").toString());
                @SuppressWarnings("unchecked") var runtime=(Map<String,Object>)result.get("model_runtime");
                db.update("UPDATE day_writing_polishes SET status='succeeded',error_code=NULL,message=NULL,next_attempt_at=NULL,body=?,model=?,model_effort=?,model_settings_revision=?,lease_until=NULL,updated_at=now() WHERE id=? AND status='running'",result.get("body"),result.get("model"),runtime==null?null:runtime.get("effort"),runtime==null?null:runtime.get("settings_revision"),id);
            }catch(Exception error){if(Thread.currentThread().isInterrupted())Thread.currentThread().interrupt();String code=error instanceof ApiException api?api.code:"WRITING_MODEL_FAILED";String status=(AiCallGate.waiting(code)||code.equals("CODEX_RATE_LIMITED"))?"queued":"failed";db.update("UPDATE day_writing_polishes SET status=?,error_code=?,message=?,next_attempt_at=CASE WHEN ?='queued' THEN now()+interval '15 minutes' ELSE NULL END,lease_until=NULL,updated_at=now() WHERE id=? AND status='running'",status,code,status.equals("queued")?"等待 AI 可用":"整理失败，请重试",status,id);}
        }
    }
}
