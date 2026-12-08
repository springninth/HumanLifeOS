package cn.djlife.health;

import jakarta.annotation.PreDestroy;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Component
public class HealthWorker {
    private final HealthService service;
    private final boolean enabled;
    private final AtomicBoolean working=new AtomicBoolean();
    private final ExecutorService executor=Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"lifeos-health-sync");t.setDaemon(true);return t;});
    public HealthWorker(HealthService service,@Value("${lifeos.health.worker-enabled:true}") boolean enabled){
        this.service=service;this.enabled=enabled;
    }
    @PostConstruct void recover(){if(enabled)service.recoverRunning();}
    @Scheduled(initialDelay=5000,fixedDelay=60000)
    public void poll(){
        if(!enabled||!working.compareAndSet(false,true))return;
        executor.submit(()->{try{service.scheduleIfDue();service.runOne();}finally{working.set(false);}});
    }
    public boolean runOne(){return service.runOne();}
    @PreDestroy void close(){executor.shutdownNow();}
}
