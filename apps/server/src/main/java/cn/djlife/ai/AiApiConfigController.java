package cn.djlife.ai;
import cn.djlife.platform.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.net.URI;
import java.util.*;
@RestController @RequestMapping("/api/v1/ai")
public class AiApiConfigController {
 record Input(String base_url,String api_key){}
 private final JdbcTemplate db;private final AiApiCredential credential;private final OpenAiCompatibleTransport transport;
 public AiApiConfigController(JdbcTemplate db,AiApiCredential credential,OpenAiCompatibleTransport transport){this.db=db;this.credential=credential;this.transport=transport;}
 private String validate(String value){try{String base=value==null?"":value.strip();URI uri=URI.create(base);if(!Set.of("https","http").contains(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null||uri.getFragment()!=null||uri.getQuery()!=null)throw new IllegalArgumentException();return base.replaceAll("/+$","");}catch(Exception e){throw new ApiException(400,"AI_API_URL_INVALID","API 地址无效。");}}
 @GetMapping("/api-config") public Map<String,Object> view(){return Map.of("base_url",db.queryForObject("SELECT api_base_url FROM ai_runtime_settings WHERE id=1",String.class),"api_key_configured",credential.configured());}
 @PutMapping("/api-config") @Transactional public Map<String,Object> save(@RequestBody Input input){if(input==null)throw new ApiException(400,"INVALID_REQUEST","请提供 API 地址。");String base=validate(input.base_url());db.queryForObject("SELECT revision FROM ai_runtime_settings WHERE id=1 FOR UPDATE",Long.class);if(input.api_key()!=null&&!input.api_key().isBlank())credential.save(input.api_key());db.update("UPDATE ai_runtime_settings SET api_base_url=?,revision=revision+1,updated_at=now() WHERE id=1",base);return view();}
 @PostMapping("/models") public Map<String,Object> models(@RequestBody(required=false) Input input)throws Exception{
  String base=input!=null&&input.base_url()!=null&&!input.base_url().isBlank()?validate(input.base_url()):validate(db.queryForObject("SELECT api_base_url FROM ai_runtime_settings WHERE id=1",String.class));
  String key=input!=null&&input.api_key()!=null&&!input.api_key().isBlank()?input.api_key():credential.read();var response=transport.models(base,key);var items=new ArrayList<Map<String,String>>();
  if(!response.path("data").isArray())throw new ApiException(502,"AI_API_INVALID_OUTPUT","模型目录格式无效。");
  for(var row:response.path("data")){String id=row.path("id").asText("");if(!id.isBlank()&&id.length()<=160)items.add(Map.of("id",id));}
  return Map.of("models",items,"note","目录只列出服务返回的模型标识，不保证可调用或验证底层模型。");
 }
}
