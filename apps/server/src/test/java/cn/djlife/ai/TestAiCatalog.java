package cn.djlife.ai;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import java.util.*;
/** No process, credentials, network or model call in target fixtures. */
@TestConfiguration
public class TestAiCatalog {
 public static class Catalog extends CodexAccountCatalog {
  public int probes;public boolean fail,exhausted,unknown;
  public Catalog(JdbcTemplate db,ObjectMapper json){super(db,json);}
  @Override protected Map<String,Object> probe(){probes++;if(fail)throw new IllegalStateException("isolated unavailable metadata");var result=CodexAccountCatalog.unknown();var connection=map(result.get("connection"));connection.put("state","connected");var catalog=map(result.get("catalog"));catalog.put("state","available");var models=new ArrayList<Object>();for(String slug:List.of("gpt-6-sol","gpt-6-luna"))models.add(Map.of("slug",slug,"display_name",slug,"default_effort","medium","supported_efforts",List.of("low","medium","high"),"is_default",slug.equals("gpt-6-sol")));catalog.put("models",models);var limits=map(result.get("limits"));limits.put("state",unknown?"unknown":"available");limits.put("exhausted",!unknown&&exhausted);limits.put("waiting_for_refresh",!unknown&&exhausted);if(!unknown)limits.put("buckets",List.of(Map.of("id","codex","primary",Map.of("used_percent",exhausted?100:40,"window_minutes",300,"resets_at",1))));return result;}
 }
 @Bean @Primary Catalog testAccountCatalog(JdbcTemplate db,ObjectMapper json){return new Catalog(db,json);}
}
