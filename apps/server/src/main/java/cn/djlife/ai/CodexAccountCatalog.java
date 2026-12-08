package cn.djlife.ai;

import cn.djlife.analysis.AiFailure;
import cn.djlife.platform.CommandBus;
import com.fasterxml.jackson.databind.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** Only three read RPCs; responses are reduced to a whitelist before any persistence or display. */
@Service
public class CodexAccountCatalog {
 @org.springframework.beans.factory.annotation.Value("${lifeos.ai-execution-enabled:true}") private boolean executionEnabled=true;
 private final JdbcTemplate db;private final ObjectMapper json;private Map<String,Object> cached;private long loaded;private final ThreadLocal<Long> probeDeadline=new ThreadLocal<>();
 public CodexAccountCatalog(JdbcTemplate db,ObjectMapper json){this.db=db;this.json=json;}
 private static Map<String,Object> section(String source){var item=new LinkedHashMap<String,Object>();item.put("state","unknown");item.put("source",source);item.put("as_of",null);item.put("error_code",null);return item;}
 public static Map<String,Object> unknown(){var result=new LinkedHashMap<String,Object>();result.put("connection",section("codex_app_server"));var catalog=section("codex_app_server_model_list");catalog.put("models",List.of());catalog.put("authorization_guaranteed",false);result.put("catalog",catalog);var limits=section("codex_app_server_rate_limits");limits.put("buckets",List.of());limits.put("exhausted",false);limits.put("waiting_for_refresh",false);result.put("limits",limits);var cache=new LinkedHashMap<String,Object>();cache.put("ttl_seconds",60);cache.put("as_of",null);result.put("cache",cache);return result;}
 @SuppressWarnings("unchecked") static Map<String,Object> map(Object value){return (Map<String,Object>)value;}
 public synchronized Map<String,Object> read(boolean refresh,boolean pendingWork){
  if(!executionEnabled)return unknown();
  if(cached==null){var row=db.queryForList("SELECT last_runtime FROM ai_runtime_settings WHERE id=1");if(!row.isEmpty()&&row.get(0).get("last_runtime")!=null)cached=json.convertValue(CommandBus.normalize(row.get(0)).get("last_runtime"),Map.class);}
  if(!refresh&&(!pendingWork||cached!=null&&System.currentTimeMillis()-loaded<60000))return cached==null?unknown():copy(cached);
  var previous=cached;Map<String,Object> value;
  try{value=probe();}catch(Exception failure){value=unknown();String code=safeCode(failure);for(String key:List.of("connection","catalog","limits"))map(value.get(key)).put("error_code",code);}
  var limits=map(value.get("limits"));if(!"available".equals(limits.get("state"))&&previous!=null){var old=map(previous.get("limits"));if(Boolean.TRUE.equals(old.get("exhausted"))){limits.put("exhausted",true);limits.put("waiting_for_refresh",true);limits.put("buckets",old.getOrDefault("buckets",List.of()));limits.put("as_of",old.get("as_of"));}}
  value.put("cache",Map.of("ttl_seconds",60,"as_of",Instant.now().toString()));cached=value;loaded=System.currentTimeMillis();db.update("UPDATE ai_runtime_settings SET last_runtime=?::jsonb WHERE id=1",encode(value));return copy(value);
 }
 private Map<String,Object> copy(Map<String,Object> value){return json.convertValue(value,Map.class);}
 private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException(e);}}
 protected Map<String,Object> probe()throws Exception{
  probeDeadline.set(System.nanoTime()+TimeUnit.SECONDS.toNanos(25));
  var process=new ProcessBuilder("codex","app-server","--stdio").redirectError(ProcessBuilder.Redirect.DISCARD).start();var lines=new LinkedBlockingQueue<String>();var executor=Executors.newSingleThreadExecutor(r->{var t=new Thread(r,"codex-account-metadata");t.setDaemon(true);return t;});
  executor.submit(()->{try(var input=new BufferedReader(new InputStreamReader(process.getInputStream(),StandardCharsets.UTF_8))){String line;while((line=input.readLine())!=null){if(line.length()>2000000)break;lines.offer(line);}}catch(IOException ignored){}});
  try(var output=new BufferedWriter(new OutputStreamWriter(process.getOutputStream(),StandardCharsets.UTF_8))){
   rpc(output,lines,1,"initialize",Map.of("clientInfo",Map.of("name","lifeos_account_metadata","title","LifeOS metadata","version","1"),"capabilities",Map.of()));output.write("{\"method\":\"initialized\"}\n");output.flush();var result=unknown();String now=Instant.now().toString();
   try{var response=rpc(output,lines,2,"account/read",Map.of("refreshToken",false));var connection=map(result.get("connection"));connection.put("state","chatgpt".equals(response.path("account").path("type").asText())?"connected":"disconnected");connection.put("as_of",now);}catch(Exception e){map(result.get("connection")).put("error_code",safeCode(e));}
   try{var models=new ArrayList<Map<String,Object>>();String cursor=null;int id=10;for(int page=0;page<3;page++){var params=new LinkedHashMap<String,Object>();params.put("limit",50);params.put("includeHidden",false);if(cursor!=null)params.put("cursor",cursor);var response=rpc(output,lines,id++,"model/list",params);for(var item:response.path("data")){String slug=item.path("model").asText(item.path("id").asText());if(!slug.matches("[A-Za-z0-9_.:/-]{1,160}"))continue;var model=new LinkedHashMap<String,Object>();model.put("slug",slug);model.put("display_name",item.path("displayName").asText(slug));model.put("default_effort",item.path("defaultReasoningEffort").asText());model.put("supported_efforts",new ArrayList<String>());for(var effort:item.path("supportedReasoningEfforts")){String value=effort.path("reasoningEffort").asText();if(value.matches("[a-z]{1,20}"))((List<String>)model.get("supported_efforts")).add(value);}model.put("is_default",item.path("isDefault").asBoolean());models.add(model);}cursor=response.path("nextCursor").isTextual()?response.path("nextCursor").asText():null;if(cursor==null)break;}var catalog=map(result.get("catalog"));catalog.put("state","available");catalog.put("as_of",now);catalog.put("models",models);catalog.put("has_more",cursor!=null);}catch(Exception e){map(result.get("catalog")).put("error_code",safeCode(e));}
   try{var response=rpc(output,lines,20,"account/rateLimits/read",Map.of());var buckets=new ArrayList<Map<String,Object>>();var byId=response.path("rateLimitsByLimitId");if(byId.isObject())byId.fields().forEachRemaining(entry->{if(entry.getKey().matches("[A-Za-z0-9_.-]{1,100}"))buckets.add(bucket(entry.getKey(),entry.getValue()));});if(buckets.isEmpty()&&response.path("rateLimits").isObject())buckets.add(bucket("codex",response.path("rateLimits")));var limits=map(result.get("limits"));Map<String,Object> applicable=null;for(var item:buckets)if("codex".equals(item.get("id")))applicable=item;if(applicable==null&&response.path("rateLimits").isObject())applicable=bucket("codex",response.path("rateLimits"));boolean known=false,exhausted=false;if(applicable!=null)for(String name:List.of("primary","secondary"))if(applicable.get(name) instanceof Map<?,?> window&&window.get("used_percent") instanceof Number used){known=true;if(used.doubleValue()>=100)exhausted=true;}limits.put("state",known?"available":"unknown");limits.put("applicable_bucket",known?"codex":null);limits.put("as_of",now);limits.put("buckets",buckets);limits.put("exhausted",exhausted);limits.put("waiting_for_refresh",exhausted);}catch(Exception e){map(result.get("limits")).put("error_code",safeCode(e));}
   return result;
  }finally{process.destroyForcibly();executor.shutdownNow();probeDeadline.remove();}
 }
 private JsonNode rpc(BufferedWriter output,BlockingQueue<String> lines,int id,String method,Object params)throws Exception{output.write(encode(Map.of("id",id,"method",method,"params",params))+"\n");output.flush();long deadline=Math.min(System.nanoTime()+TimeUnit.SECONDS.toNanos(12),probeDeadline.get()==null?Long.MAX_VALUE:probeDeadline.get());while(System.nanoTime()<deadline){String line=lines.poll(Math.max(1,TimeUnit.NANOSECONDS.toMillis(deadline-System.nanoTime())),TimeUnit.MILLISECONDS);if(line==null)break;var message=json.readTree(line);if(message.path("id").asInt(-1)!=id)continue;if(message.has("error")){String code=AiFailure.diagnostic(message.path("error").path("message").asText());throw new cn.djlife.platform.ApiException(503,code.isBlank()?"CODEX_UNAVAILABLE":code,"Metadata unavailable");}return message.path("result");}throw new TimeoutException();}
 private static String safeCode(Exception e){return e instanceof cn.djlife.platform.ApiException api?api.code:e instanceof TimeoutException?"CODEX_TIMEOUT":"CODEX_UNAVAILABLE";}
 private static Map<String,Object> bucket(String id,JsonNode value){var result=new LinkedHashMap<String,Object>();result.put("id",id);for(String name:List.of("primary","secondary")){var node=value.path(name);if(!node.isObject()){result.put(name,null);continue;}var window=new LinkedHashMap<String,Object>();window.put("used_percent",node.path("usedPercent").isNumber()?node.path("usedPercent").doubleValue():null);window.put("window_minutes",node.path("windowDurationMins").isNumber()?node.path("windowDurationMins").longValue():null);window.put("resets_at",node.path("resetsAt").isNumber()?node.path("resetsAt").longValue():null);result.put(name,window);}return result;}
}
