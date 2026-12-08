package cn.djlife.knowledge;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class KnowledgeSemanticWorker {
    private final KnowledgeSemanticIndex index;private final boolean allowed;private final AtomicBoolean running=new AtomicBoolean();
    private final ExecutorService executor=Executors.newSingleThreadExecutor(r->{var t=new Thread(r,"knowledge-semantic-index");t.setDaemon(true);return t;});
    public KnowledgeSemanticWorker(KnowledgeSemanticIndex index,@Value("${lifeos.knowledge.semantic-worker-enabled:true}") boolean allowed){this.index=index;this.allowed=allowed;}
    @EventListener(ApplicationReadyEvent.class) public void recover(){if(allowed)index.recover();}
    @Scheduled(initialDelay=7000,fixedDelay=5000) public void poll(){if(allowed&&running.compareAndSet(false,true))executor.submit(()->{long revision=-1;try{revision=((Number)index.settings().get("revision")).longValue();index.runPass();}catch(Exception ex){org.slf4j.LoggerFactory.getLogger(getClass()).error("Knowledge semantic index pass failed",ex);try{index.scanFailed(revision);}catch(Exception statusError){org.slf4j.LoggerFactory.getLogger(getClass()).error("Knowledge semantic failure status could not be saved",statusError);}}finally{running.set(false);}});}
    @PreDestroy public void close(){executor.shutdownNow();}
}
