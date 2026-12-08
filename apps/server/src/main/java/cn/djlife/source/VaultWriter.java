package cn.djlife.source;

import cn.djlife.platform.CommandBus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.*;

@Service
public class VaultWriter {
    public record Document(String path,String title,String body,String hash,LocalDate date,Instant modified) {}
    private final JdbcTemplate db; private final CommandBus commands;
    public VaultWriter(JdbcTemplate db,CommandBus commands){this.db=db;this.commands=commands;}
    @Transactional
    public Map<String,Object> apply(String vault,List<Document> documents) {
        db.queryForObject("SELECT value FROM change_clock WHERE id=1 FOR UPDATE",Long.class);
        String operation="vault-"+UUID.randomUUID(); int changed=0,missing=0;
        Set<String> seen=new HashSet<>();
        for(var d:documents) {
            seen.add(d.path());
            var rows=db.queryForList("SELECT * FROM source_documents WHERE vault_key=? AND relative_path=?",vault,d.path());
            UUID id;
            if(rows.isEmpty()) {
                id=UUID.randomUUID();
                db.update("INSERT INTO source_documents(id,vault_key,relative_path,title,body,content_hash,document_date,source_modified_at) VALUES(?,?,?,?,?,?,?,?)",id,vault,d.path(),d.title(),d.body(),d.hash(),d.date(),java.sql.Timestamp.from(d.modified()));
            } else {
                var old=rows.get(0);id=(UUID)old.get("id");
                if(d.hash().equals(old.get("content_hash"))&&Boolean.TRUE.equals(old.get("present")))continue;
                db.update("UPDATE source_documents SET title=?,body=?,content_hash=?,document_date=?,source_modified_at=?,present=true,revision=revision+1,updated_at=now() WHERE id=?",d.title(),d.body(),d.hash(),d.date(),java.sql.Timestamp.from(d.modified()),id);
            }
            commands.record("source",commands.one("SELECT * FROM source_documents WHERE id=?",id),"indexed",operation);changed++;
        }
        for(var old:db.queryForList("SELECT id,relative_path FROM source_documents WHERE vault_key=? AND present=true",vault)) {
            if(seen.contains(old.get("relative_path")))continue;
            db.update("UPDATE source_documents SET present=false,revision=revision+1,updated_at=now() WHERE id=?",old.get("id"));
            commands.record("source",commands.one("SELECT * FROM source_documents WHERE id=?",old.get("id")),"source_missing",operation);missing++;
        }
        return Map.of("scanned",documents.size(),"changed",changed,"missing",missing);
    }
}
