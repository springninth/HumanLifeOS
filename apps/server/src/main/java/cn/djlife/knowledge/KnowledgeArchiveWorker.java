package cn.djlife.knowledge;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class KnowledgeArchiveWorker {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(KnowledgeArchiveWorker.class);
    private final KnowledgeArchiveJobs jobs;private final KnowledgeArchiveExporter exporter;private final boolean enabled;
    private final AtomicBoolean running=new AtomicBoolean();private final ExecutorService executor=Executors.newSingleThreadExecutor(r->{var thread=new Thread(r,"lifeos-knowledge-archive");thread.setDaemon(true);return thread;});
    public KnowledgeArchiveWorker(KnowledgeArchiveJobs jobs,KnowledgeArchiveExporter exporter,@Value("${lifeos.knowledge-archives.worker-enabled:true}") boolean enabled){this.jobs=jobs;this.exporter=exporter;this.enabled=enabled;}
    @EventListener(ApplicationReadyEvent.class) public void recover(){if(enabled)jobs.recover();}
    @Scheduled(initialDelay=5000,fixedDelay=2500) public void poll(){if(enabled&&running.compareAndSet(false,true))executor.submit(()->{UUID id=null;try{var job=jobs.claim();if(job==null)return;id=UUID.fromString(job.get("id").toString());var result=exporter.export(job);jobs.ready(id,result.manifest(),result.bytes(),result.sha256());}catch(Exception e){log.error("Knowledge archive job {} failed",id,e);if(id!=null)jobs.failed(id);if(e instanceof InterruptedException)Thread.currentThread().interrupt();}finally{running.set(false);}});}
    @PreDestroy void close(){executor.shutdownNow();}
}
