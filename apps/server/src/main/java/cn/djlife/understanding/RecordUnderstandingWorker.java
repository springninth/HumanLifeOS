package cn.djlife.understanding;

import cn.djlife.platform.ApiException;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** One model invocation at a time, outside all database transactions. */
@Component
public class RecordUnderstandingWorker {
    private cn.djlife.ai.AiCallGate control;
    @org.springframework.beans.factory.annotation.Autowired public void control(cn.djlife.ai.AiCallGate value){this.control=value;}
    private final RecordUnderstandingService service;
    private final UnderstandingProvider provider;
    private final boolean enabled;
    private final AtomicBoolean running=new AtomicBoolean();
    private final ExecutorService executor=Executors.newSingleThreadExecutor(r->{Thread thread=new Thread(r,"lifeos-record-understanding");thread.setDaemon(true);return thread;});
    public RecordUnderstandingWorker(RecordUnderstandingService service,UnderstandingProvider provider,@Value("${lifeos.understanding.worker-enabled:true}") boolean enabled) { this.service=service;this.provider=provider;this.enabled=enabled; }
    @Scheduled(initialDelay=3000,fixedDelay=1500)
    public void poll() { if(enabled && running.compareAndSet(false,true))executor.submit(()->{try{runOne();}finally{running.set(false);}}); }
    public boolean runOne() {
        if(service.recoverAutomatic())return true;
        service.discoverHistory();
        try(var permit=control==null?null:control.worker(service.pendingAiWork())){if(control!=null&&permit==null)return false;return runClaimed();}
    }
    private boolean runClaimed(){
        Map<String,Object> job=service.claim();if(job==null)return false;
        UUID id=UUID.fromString(job.get("id").toString()),token=UUID.fromString(job.get("lease_token").toString());
        try(var call=control==null?null:control.begin(selected->service.freezeAiRuntime(job,selected))) { var output=provider.understand(job.get(job.get("chunk_id")==null?"source_text":"chunk_text").toString(),service.modelContext(job),((Number)job.get("schema_version")).intValue());if(job.get("chunk_id")!=null){service.preserveChunk(job,token,output);service.completeChunk(job,token,output);}else{service.preserveOutput(id,token,output);service.complete(id,token,output);}service.applyAutomatic(job); }
        catch(Exception e) { String code=cn.djlife.analysis.AiFailure.code(e);if(cn.djlife.ai.AiCallGate.waiting(code)){service.deferAi(job,code);return true;}String message=e instanceof ApiException?e.getMessage():cn.djlife.analysis.AiFailure.message(code);if(job.get("chunk_id")!=null)service.failedChunk(job,token,code,message);else service.failed(id,token,code,message,RecordUnderstandingService.isPreflightFailure(code));if(e instanceof InterruptedException)Thread.currentThread().interrupt(); }
        return true;
    }
    @PreDestroy void close() { executor.shutdownNow(); }
}
