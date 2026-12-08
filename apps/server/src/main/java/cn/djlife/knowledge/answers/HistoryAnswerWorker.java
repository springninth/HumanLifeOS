package cn.djlife.knowledge.answers;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
@Component
public class HistoryAnswerWorker {
 private final cn.djlife.memory.MemoryProfileService profiles;
 private final HistoryAnswerService service;private final boolean enabled;private final AtomicBoolean running=new AtomicBoolean();
 private final ExecutorService executor=Executors.newSingleThreadExecutor(r->{var t=new Thread(r,"lifeos-history-answer");t.setDaemon(true);return t;});
 public HistoryAnswerWorker(HistoryAnswerService service,cn.djlife.memory.MemoryProfileService profiles,@Value("${lifeos.history-answers.worker-enabled:true}") boolean enabled){this.service=service;this.profiles=profiles;this.enabled=enabled;}
 @Scheduled(initialDelay=4000,fixedDelay=1500) public void poll(){if(enabled&&running.compareAndSet(false,true))executor.submit(()->{try{service.runOne();}catch(RuntimeException e){org.slf4j.LoggerFactory.getLogger(getClass()).error("History answer worker failed",e);}finally{running.set(false);}});}
 @Scheduled(initialDelay=15000,fixedDelay=120000)
 public void discover(){if(enabled)service.discoverAutomaticTopics();}
 @Scheduled(initialDelay=20000,fixedDelay=120000)
 public void updateProfile(){
  if(!enabled||!running.compareAndSet(false,true))return;
  executor.submit(()->{try{profiles.runOnce();}catch(RuntimeException failure){
   org.slf4j.LoggerFactory.getLogger(getClass()).error("Memory profile worker failed",failure);
  }finally{running.set(false);}});
 }
 @PreDestroy void close(){executor.shutdownNow();}
}
