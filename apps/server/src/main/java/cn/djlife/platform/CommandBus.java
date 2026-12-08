package cn.djlife.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Supplier;

@Service
public class CommandBus {
    // Default JSON-tree parsing has no application-specific configuration. Freeze
    // this mapper before first use so concurrent row reads can reuse its caches.
    private static final ObjectMapper PG_JSON = new ObjectMapper();
    private final JdbcTemplate db;
    private final ObjectMapper json;
    public CommandBus(JdbcTemplate db,ObjectMapper json) { this.db=db; this.json=json; }
    public String encode(Object value) { try { return json.writeValueAsString(value); } catch(Exception e) { throw new IllegalStateException(e); } }
    public Map<String,Object> decode(String value) { try { return json.readValue(value,new TypeReference<>(){}); } catch(Exception e) { throw new IllegalStateException(e); } }
    @Transactional
    public Map<String,Object> execute(String key,String route,Object payload,String version,Supplier<Map<String,Object>> mutation) {
        if(key==null || !key.matches("[a-zA-Z0-9_-]{8,100}")) throw new ApiException(400,"INVALID_REQUEST","缺少有效的操作编号。");
        String hash;
        try { hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(encode(List.of(route,payload,version==null?"":version)).getBytes(StandardCharsets.UTF_8))); }
        catch(Exception e) { throw new IllegalStateException(e); }
        db.queryForObject("SELECT value FROM change_clock WHERE id=1 FOR UPDATE",Long.class);
        var previous=db.queryForList("SELECT request_hash,response FROM operations WHERE id=?",key);
        if(!previous.isEmpty()) {
            if(!previous.get(0).get("request_hash").equals(hash)) throw new ApiException(409,"IDEMPOTENCY_KEY_REUSED","同一个操作编号不能用于不同内容。");
            return decode((String)previous.get(0).get("response"));
        }
        var result=mutation.get();
        result.put("committed_change_cursor",db.queryForObject("SELECT value FROM change_clock WHERE id=1",Long.class));
        result.put("operation_id",key);
        db.update("INSERT INTO operations(id,request_hash,response) VALUES(?,?,?)",key,hash,encode(result));
        return result;
    }
    public Map<String,Object> record(String type,Map<String,Object> item,String action,String key) {
        long cursor=db.queryForObject("UPDATE change_clock SET value=value+1 WHERE id=1 RETURNING value",Long.class);
        UUID id=UUID.fromString(item.get("id").toString()); long revision=((Number)item.get("revision")).longValue();
        db.update("INSERT INTO changes(cursor,object_type,object_id,revision,action,operation_id) VALUES(?,?,?,?,?,?)",cursor,type,id,revision,action,key);
        db.update("INSERT INTO revisions(object_type,object_id,revision,snapshot) VALUES(?,?,?,?)",type,id,revision,encode(item));
        return new LinkedHashMap<>(Map.of("item",item));
    }
    public void expect(String value,Map<String,Object> current) {
        if(value==null) throw new ApiException(428,"PRECONDITION_REQUIRED","修改时需要原记录版本。");
        if(!value.matches("\"[1-9][0-9]*\"")) throw new ApiException(400,"INVALID_REQUEST","版本格式无效。");
        if(!value.equals("\""+current.get("revision")+"\"")) throw new ApiException(412,"REVISION_MISMATCH","记录已在其他页面修改。你的内容已保留，请比较后再保存。",Map.of("current",current));
    }
    public Map<String,Object> one(String sql,Object... args) {
        var rows=db.queryForList(sql,args);
        if(rows.isEmpty()) throw new ApiException(404,"NOT_FOUND","没有找到这条记录。");
        return normalize(rows.get(0));
    }
    private static Object parsePg(Object value) { try { String type=(String)value.getClass().getMethod("getType").invoke(value); return Set.of("json","jsonb").contains(type)?PG_JSON.readTree(value.toString()):value; } catch(Exception e) { throw new IllegalStateException(e); } }
    public static Map<String,Object> normalize(Map<String,Object> row) {
        var result=new LinkedHashMap<String,Object>();
        row.forEach((k,v)-> result.put(k, v!=null && v.getClass().getName().equals("org.postgresql.util.PGobject")?parsePg(v):v instanceof java.sql.Timestamp t?t.toInstant().toString():v instanceof UUID || v instanceof java.sql.Date?v.toString():v));
        return result;
    }
}
