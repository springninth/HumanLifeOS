package cn.djlife.ai;
import cn.djlife.platform.ApiException;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;
/** One local execution slot. Waiting work stays in its original durable queue. */
@Service
public class AiCallGate {
 @org.springframework.beans.factory.annotation.Value("${lifeos.ai-execution-enabled:true}") private boolean executionEnabled=true;
 private final AiRuntimeSettings settings;private final CodexAccountCatalog catalog;private final AiApiCredential credential;private AntigravityCliTransport antigravity;private final ThreadLocal<String> activeKey=new ThreadLocal<>();private final Semaphore slot=new Semaphore(1,true);private final ThreadLocal<Boolean> worker=new ThreadLocal<>();private final ThreadLocal<AiRuntimeSettings.Selection> active=new ThreadLocal<>(),last=new ThreadLocal<>();
 @org.springframework.beans.factory.annotation.Autowired public void antigravity(AntigravityCliTransport value){this.antigravity=value;}
 @org.springframework.beans.factory.annotation.Autowired public AiCallGate(AiRuntimeSettings settings,CodexAccountCatalog catalog,AiApiCredential credential){this.settings=settings;this.catalog=catalog;this.credential=credential;}
 public AiCallGate(AiRuntimeSettings settings,CodexAccountCatalog catalog){this(settings,catalog,null);}
 public static boolean waiting(String code){return Set.of("AI_PAUSED","AI_QUOTA_WAIT","AI_BUSY","AI_API_NOT_CONFIGURED").contains(code);}
 public String reason(boolean pending){if(!executionEnabled)return "deployment_disabled";if(settings.paused())return "paused";String provider=settings.selection().provider();if("openai_compatible".equals(provider))return settings.selection().base_url().isBlank()||credential==null||!credential.configured()?"api_not_configured":null;if("antigravity_cli".equals(provider))return antigravity==null||!antigravity.configured()?"antigravity_not_connected":null;var runtime=catalog.read(false,pending);return Boolean.TRUE.equals(CodexAccountCatalog.map(runtime.get("limits")).get("exhausted"))?"quota_wait":null;}
 public void check(){if(!executionEnabled)throw new ApiException(503,"AI_DISABLED","当前部署未启用 AI 执行。");String reason=reason(true);if(reason!=null)throw new ApiException(503,reason.equals("paused")?"AI_PAUSED":reason.equals("api_not_configured")?"AI_API_NOT_CONFIGURED":reason.equals("antigravity_not_connected")?"CODEX_NOT_CONNECTED":"AI_QUOTA_WAIT",reason.equals("paused")?"AI已全局暂停，已有任务保留。":reason.equals("api_not_configured")?"API 地址或密钥尚未配置，已有任务保留。":reason.equals("antigravity_not_connected")?"Antigravity CLI 尚未登录连接；请先完成授权登录。":"已知账户额度耗尽，等待只读刷新确认恢复。",Map.of("queued",false,"reason",reason));}
 public Permit worker(boolean pending){if(!pending||reason(true)!=null||!slot.tryAcquire())return null;worker.set(true);return new Permit(()->{worker.remove();slot.release();});}
 public Call begin(){return begin(null);}
 public Call begin(Consumer<AiRuntimeSettings.Selection> freeze){if(active.get()!=null)return new Call(active.get(),()->{});last.remove();check();boolean own=!Boolean.TRUE.equals(worker.get());if(own&&!slot.tryAcquire())throw new ApiException(503,"AI_BUSY","另一个AI调用正在执行，请稍后主动生成。",Map.of("queued",false));try{var selected=settings.selection();if("openai_compatible".equals(selected.provider())){String key=credential.read();if(key==null||key.isBlank()||selected.base_url().isBlank())throw new ApiException(503,"AI_API_NOT_CONFIGURED","API 地址或密钥尚未配置。");activeKey.set(key);}if(freeze!=null)freeze.accept(selected);active.set(selected);last.set(selected);return new Call(selected,()->{active.remove();activeKey.remove();if(own)slot.release();});}catch(RuntimeException e){activeKey.remove();active.remove();if(own)slot.release();throw e;}}
 public boolean apiConfigured(){return !settings.selection().base_url().isBlank()&&credential!=null&&credential.configured();}
 public String apiKey(){return activeKey.get();}
 public AiRuntimeSettings.Selection last(){return last.get();}
 public AiRuntimeSettings.Selection configured(){return settings.selection();}
 public static class Permit implements AutoCloseable {private final Runnable release;private boolean closed;Permit(Runnable release){this.release=release;}public void close(){if(!closed){closed=true;release.run();}}}
 public static class Call extends Permit {private final AiRuntimeSettings.Selection selection;Call(AiRuntimeSettings.Selection selection,Runnable release){super(release);this.selection=selection;}public AiRuntimeSettings.Selection selection(){return selection;}}
}
