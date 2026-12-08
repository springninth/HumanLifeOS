package cn.djlife.source;

import cn.djlife.platform.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

@Service
public class ConnectorState {
    private final JdbcTemplate db;private final CommandBus commands;
    public ConnectorState(JdbcTemplate db,CommandBus commands){this.db=db;this.commands=commands;}
    public Map<String,Object> current(){return commands.one("SELECT * FROM connector_state WHERE name='vault'");}
    public boolean paused(){return Boolean.TRUE.equals(current().get("paused"));}
    public void started(){db.update("UPDATE connector_state SET last_attempt=now() WHERE name='vault'");}
    public void succeeded(Map<String,Object> result,long duration){db.update("UPDATE connector_state SET last_success=now(),last_error=NULL,scanned=?,changed=?,missing=?,duration_ms=? WHERE name='vault'",result.get("scanned"),result.get("changed"),result.get("missing"),duration);}
    public void failed(){db.update("UPDATE connector_state SET last_error='日记读取未完成，保留上次索引。请检查目录和文件是否可读取。' WHERE name='vault'");}
    public Map<String,Object> setPaused(boolean paused,String key,String revision){
        return commands.execute(key,"vault.control",Map.of("paused",paused),revision,()->{
            commands.expect(revision,current());
            db.update("UPDATE connector_state SET paused=?,revision=revision+1,updated_at=now() WHERE name='vault'",paused);
            return commands.record("connector",current(),paused?"paused":"resumed",key);
        });
    }
}
