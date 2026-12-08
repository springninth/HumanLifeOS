package cn.djlife.understanding;
import cn.djlife.platform.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.time.LocalDate;
import java.util.*;
/** The sole source identity adapter: no copied Capture, filesystem writes or guessed event dates. */
@Service
public class SourceRecord {
 private final JdbcTemplate db;private final CommandBus commands;private final ObjectMapper json;
 public SourceRecord(JdbcTemplate db,CommandBus commands,ObjectMapper json){this.db=db;this.commands=commands;this.json=json;}
 public static String table(String type){return switch(Objects.toString(type,"")){case "capture"->"captures";case "journal"->"journals";case "source"->"source_documents";default->throw new ApiException(400,"INVALID_REQUEST","不支持该原文来源。");};}
 public Map<String,Object> read(String type,UUID id,boolean lock){return read(commands,type,id,lock);}
 public static Map<String,Object> read(CommandBus commands,String type,UUID id,boolean lock){return commands.one("SELECT *,"+(type.equals("capture")||type.equals("journal")?"deleted_at IS NULL":type.equals("source")?"present":"true")+" AS available FROM "+table(type)+" WHERE id=?"+(lock?" FOR UPDATE":""),id);}
 public static String text(String type,Map<String,Object> source){return Objects.toString(source.get(type.equals("capture")?"content":"body"),"");}
 public static LocalDate date(String type,Map<String,Object> source){Object value=source.get(type.equals("capture")?"occurred_on":type.equals("source")?"document_date":"journal_date");return value==null?null:LocalDate.parse(value.toString());}
 public Map<String,Object> view(String type,Map<String,Object> source){var display=ReviewSourceText.display(text(type,source),source.get("content_doc")==null?null:json.valueToTree(source.get("content_doc")));var result=new LinkedHashMap<String,Object>();result.put("type",type);result.put("id",source.get("id"));result.put("revision",source.get("revision"));result.put("date",date(type,source));result.put("title",display.title());result.put("available",source.get("available"));result.put("date_basis",type.equals("source")?"filename_date":type.equals("journal")?"journal_date":source.get("date_basis"));result.put("reference",Map.of("type",type,"id",source.get("id"),"version",source.get("revision").toString()));return result;}
}
