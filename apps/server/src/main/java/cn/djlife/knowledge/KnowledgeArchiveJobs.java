package cn.djlife.knowledge;

import cn.djlife.platform.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.nio.file.*;
import java.util.*;

/** Persistent local archive jobs; progress writes use a separate transaction from the read snapshot. */
@Service
public class KnowledgeArchiveJobs {
    public record Options(Boolean include_archived,Boolean include_deleted,Boolean include_history,Boolean include_assets,Boolean include_originals) {
        public Options defaults(){return new Options(Boolean.TRUE.equals(include_archived),Boolean.TRUE.equals(include_deleted),!Boolean.FALSE.equals(include_history),!Boolean.FALSE.equals(include_assets),!Boolean.FALSE.equals(include_originals));}
    }
    private final JdbcTemplate db;private final CommandBus commands;private final Path root;
    public KnowledgeArchiveJobs(JdbcTemplate db,CommandBus commands,@Value("${lifeos.project-root:.}") String root){this.db=db;this.commands=commands;this.root=Path.of(root).toAbsolutePath().normalize().resolve(".runtime/knowledge-archives");}
    Path directory(UUID id){return root.resolve(id.toString());}Path zip(UUID id){return root.resolve(id+".zip");}
    private Map<String,Object> view(Map<String,Object> row){var result=CommandBus.normalize(row);result.put("download_url",row.get("status").equals("ready")?"/api/v1/knowledge-archives/"+row.get("id")+"/download":null);return result;}
    public Map<String,Object> read(UUID id){return Map.of("item",view(commands.one("SELECT * FROM knowledge_archive_jobs WHERE id=?",id)));}
    public Map<String,Object> list(int limit){if(limit<1||limit>50)throw new ApiException(400,"INVALID_REQUEST","单次最多50个档案任务。");return Map.of("items",db.queryForList("SELECT * FROM knowledge_archive_jobs ORDER BY created_at DESC,id LIMIT ?",limit).stream().map(this::view).toList());}
    public Map<String,Object> create(Options input,String key){Options options=(input==null?new Options(null,null,null,null,null):input).defaults();return commands.execute(key,"knowledge.archive.create",options,null,()->{UUID id=UUID.randomUUID();db.update("INSERT INTO knowledge_archive_jobs(id,status,options) VALUES(?,'queued',?::jsonb)",id,commands.encode(options));return new LinkedHashMap<>(read(id));});}
    public Map<String,Object> retry(UUID id,String key){return commands.execute(key,"knowledge.archive.retry/"+id,Map.of(),null,()->{var prior=commands.one("SELECT * FROM knowledge_archive_jobs WHERE id=? FOR UPDATE",id);if(!Set.of("failed","interrupted").contains(prior.get("status")))throw new ApiException(409,"ARCHIVE_NOT_RETRYABLE","仅失败或中断的任务可以重试。");db.update("UPDATE knowledge_archive_jobs SET status='queued',progress=?::jsonb,manifest=NULL,bytes=NULL,sha256=NULL,error_code=NULL,message=NULL,started_at=NULL,finished_at=NULL WHERE id=?",commands.encode(Map.of("phase","queued","records",0,"history",0,"assets",0,"issues",0)),id);return new LinkedHashMap<>(read(id));});}
    @Transactional public void recover(){db.update("UPDATE knowledge_archive_jobs SET status='interrupted',error_code='ARCHIVE_INTERRUPTED',message='服务中断；可主动重新生成新快照',finished_at=now() WHERE status='running'");}
    @Transactional public Map<String,Object> claim(){var rows=db.queryForList("SELECT * FROM knowledge_archive_jobs WHERE status='queued' ORDER BY created_at,id FOR UPDATE SKIP LOCKED LIMIT 1");if(rows.isEmpty())return null;UUID id=(UUID)rows.get(0).get("id");db.update("UPDATE knowledge_archive_jobs SET status='running',started_at=now(),message='正在生成本机知识档案' WHERE id=?",id);return CommandBus.normalize(rows.get(0));}
    @Transactional(propagation=Propagation.REQUIRES_NEW) public void progress(UUID id,Map<String,Object> value){db.update("UPDATE knowledge_archive_jobs SET progress=?::jsonb WHERE id=? AND status='running'",commands.encode(value),id);}
    @Transactional public void ready(UUID id,Map<String,Object> manifest,long bytes,String sha){db.update("UPDATE knowledge_archive_jobs SET status='ready',manifest=?::jsonb,bytes=?,sha256=?,message='档案已生成；请查看覆盖与原件问题说明',finished_at=now() WHERE id=? AND status='running'",commands.encode(manifest),bytes,sha,id);}
    @Transactional public void failed(UUID id){db.update("UPDATE knowledge_archive_jobs SET status='failed',progress=jsonb_set(progress,'{phase}','\"failed\"'::jsonb),error_code='ARCHIVE_FAILED',message='档案生成失败；部分文件不提供下载，可主动重试',finished_at=now() WHERE id=? AND status='running'",id);}
    public Path download(UUID id){var job=commands.one("SELECT status FROM knowledge_archive_jobs WHERE id=?",id);if(!job.get("status").equals("ready")||!Files.isRegularFile(zip(id)))throw new ApiException(409,"ARCHIVE_NOT_READY","档案尚未生成或文件已不可用。");return zip(id);}
}
