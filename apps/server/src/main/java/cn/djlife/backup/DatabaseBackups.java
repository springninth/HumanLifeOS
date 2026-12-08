package cn.djlife.backup;

import cn.djlife.platform.ApiException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import javax.sql.DataSource;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.sql.*;
import java.net.URI;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;
import java.io.*;

@Service
public class DatabaseBackups {
    public record Fingerprint(String name,long rows,String sha256) {}
    private final DataSource source; private final ObjectMapper json;
    private final Path root,bin; private final String url,user,password,host,database; private final int port;
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r->{var t=new Thread(r,"database-backup");t.setDaemon(true);return t;});
    private volatile UUID active;
    @Value("${lifeos.postgres-bin:}") private String postgresBin="";
    public DatabaseBackups(DataSource source,ObjectMapper json,@Value("${spring.datasource.url}") String url,
        @Value("${spring.datasource.username}") String user,@Value("${spring.datasource.password}") String password,
        @Value("${lifeos.project-root:.}") String project,@Value("${lifeos.backup-root:backups}") String directory){
        this.source=source;this.json=json;this.url=url;this.user=user;this.password=password;
        var base=Path.of(project).toAbsolutePath().normalize();var path=Path.of(directory);
        root=(path.isAbsolute()?path:base.resolve(path)).normalize();bin=base.resolve(".runtime/pgsql/bin");
        var uri=URI.create(url.substring(5));host=uri.getHost();port=uri.getPort()==-1?5432:uri.getPort();database=uri.getPath().substring(1);
        if(!Set.of("127.0.0.1","localhost","::1").contains(host))throw new IllegalArgumentException("Backup requires a local database");
    }
    @PreDestroy public void close(){worker.shutdownNow();}
    public static String scope(){return "包含数据库中的记录、日记索引、账单预览及身份映射、藏品上传图片及正文图片和编辑器附件的字节、来源登记元数据与引用、版本、关联、派生个人历史问答会话与固定证据快照和接入设置；不包含来源接收目录的原件字节、Obsidian 原文件、账单接收目录原文件、其他外部照片文件或浏览器待发送草稿。";}
    public synchronized Map<String,Object> start(UUID id){
        if(Files.exists(folder(id).resolve("manifest.json")))return read(id);
        checkIdle();var m=new LinkedHashMap<String,Object>();m.put("id",id.toString());m.put("format",1);m.put("created_at",Instant.now().toString());m.put("database",database);m.put("scope",scope());m.put("status","creating");
        active=id;try{write(id,m);}catch(RuntimeException e){active=null;throw e;}
        var response=new LinkedHashMap<>(m);worker.submit(()->run(id,m,true));return response;
    }
    public synchronized Map<String,Object> verify(UUID id){
        checkIdle();var m=read(id);if(!m.containsKey("dump_sha256"))throw new ApiException(409,"NO_DUMP","导出未完成，请新建备份。");
        m.put("status","verifying");m.remove("error");active=id;try{write(id,m);}catch(RuntimeException e){active=null;throw e;}
        var response=new LinkedHashMap<>(m);worker.submit(()->run(id,m,false));return response;
    }
    private void checkIdle(){if(active!=null)throw new ApiException(409,"BACKUP_BUSY","已有备份正在处理，请稍后再试。");}
    public List<Map<String,Object>> list(){
        if(!Files.isDirectory(root))return List.of();
        try(var dirs=Files.list(root)){
            return dirs.filter(Files::isDirectory).map(p->{try{return UUID.fromString(p.getFileName().toString());}catch(IllegalArgumentException e){return null;}})
                .filter(Objects::nonNull).map(id->{try{return read(id);}catch(RuntimeException e){return new LinkedHashMap<String,Object>(Map.of("id",id.toString(),"status","failed","error","备份清单无法读取"));}})
                .sorted(Comparator.comparing((Map<String,Object> m)->String.valueOf(m.getOrDefault("created_at",""))).reversed()).toList();
        }catch(IOException e){throw new ApiException(500,"BACKUP_IO","无法读取备份目录。");}
    }
    public Map<String,Object> read(UUID id){
        try{
            var m=json.readValue(Files.readAllBytes(folder(id).resolve("manifest.json")),json.getTypeFactory().constructMapType(LinkedHashMap.class,String.class,Object.class));
            @SuppressWarnings("unchecked") var result=(Map<String,Object>)m;
            if(("creating".equals(result.get("status"))||"verifying".equals(result.get("status")))&&!id.equals(active)){result.put("status","interrupted");result.put("error","上次处理被中断，可重新验证或新建备份。");}
            return result;
        }catch(IOException e){throw new ApiException(404,"BACKUP_NOT_FOUND","备份清单不存在或无法读取。");}
    }
    public Path download(UUID id){
        var m=read(id);if(!"verified".equals(m.get("status")))throw new ApiException(409,"NOT_VERIFIED","备份尚未通过恢复验证。");
        try{checkDump(id,m);var zip=folder(id).resolve("backup.zip");if(!hash(zip).equals(m.get("bundle_sha256")))throw new IOException("CHECKSUM_MISMATCH");return zip;}
        catch(Exception e){throw new ApiException(409,"BACKUP_DAMAGED","备份校验失败，请重新验证或创建备份。");}
    }
    private void run(UUID id,Map<String,Object> m,boolean create){
        try{
            if(create)export(id,m);
            m.put("status","verifying");write(id,m);restore(id,m,false);
            m.put("status","verified");m.put("verified_at",Instant.now().toString());m.remove("error");bundle(id,m);write(id,m);
        }catch(Exception e){m.put("status","failed");m.put("error",e.getMessage()!=null&&e.getMessage().contains("CHECKSUM_MISMATCH")?"备份文件校验失败；请新建备份。":"导出或恢复验证未完成；请查看备份目录中的运行日志。");try{write(id,m);}catch(Exception ignored){}}
        finally{active=null;}
    }
    private void export(UUID id,Map<String,Object> m)throws Exception{
        try(var c=source.getConnection()){
            c.setReadOnly(true);c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);c.setAutoCommit(false);
            try{
                String snapshot;try(var s=c.createStatement();var r=s.executeQuery("SELECT pg_export_snapshot()")){r.next();snapshot=r.getString(1);}
                m.put("tables",fingerprints(c));
                command(id,"pg_dump",List.of("--format=custom","--no-owner","--no-acl","--snapshot="+snapshot,"--file="+folder(id).resolve("database.dump"),"--dbname="+database),"export.log");
            }finally{c.rollback();}
        }
        var dump=folder(id).resolve("database.dump");m.put("dump_sha256",hash(dump));m.put("bytes",Files.size(dump));
    }
    public String restoreCopy(UUID id)throws Exception{return restore(id,read(id),true);}
    private String restore(UUID id,Map<String,Object> m,boolean keep)throws Exception{
        checkDump(id,m);String target=(keep?"lifeos_restore_":"lifeos_verify_")+UUID.randomUUID().toString().replace("-","");
        boolean created=false,matched=false;String prefix="jdbc:postgresql://"+(host.contains(":")?"["+host+"]":host)+":"+port+"/";
        try(var admin=DriverManager.getConnection(prefix+"postgres",user,password)){
            try{
                try(var s=admin.createStatement()){s.executeUpdate("CREATE DATABASE "+target+" TEMPLATE template0 ENCODING 'UTF8'");created=true;}
                command(id,"pg_restore",List.of("--exit-on-error","--no-owner","--no-acl","--dbname="+target,folder(id).resolve("database.dump").toString()),"restore.log");
                try(var c=DriverManager.getConnection(prefix+target,user,password)){
                    c.setReadOnly(true);c.setAutoCommit(false);
                    var expected=json.convertValue(m.get("tables"),json.getTypeFactory().constructCollectionType(List.class,Fingerprint.class));
                    if(!fingerprints(c).equals(expected))throw new IOException("CONTENT_MISMATCH");c.rollback();matched=true;
                }
            }finally{if(created&&(!keep||!matched))try(var s=admin.createStatement()){s.executeUpdate("DROP DATABASE "+target+" WITH (FORCE)");}}
        }
        return target;
    }
    private void checkDump(UUID id,Map<String,Object> m)throws Exception{if(!hash(folder(id).resolve("database.dump")).equals(m.get("dump_sha256")))throw new IOException("CHECKSUM_MISMATCH");}
    public static List<Fingerprint> fingerprints(Connection c)throws Exception{
        try(var s=c.createStatement()){s.execute("SET LOCAL TIME ZONE 'UTC'");s.execute("SET LOCAL statement_timeout='120s'");}
        var names=new ArrayList<String>();try(var s=c.createStatement();var r=s.executeQuery("SELECT tablename FROM pg_tables WHERE schemaname='public' ORDER BY tablename COLLATE \"C\"")){while(r.next())names.add(r.getString(1));}
        var results=new ArrayList<Fingerprint>();
        for(String name:names){
            var digest=MessageDigest.getInstance("SHA-256");long rows=0;
            try(var s=c.createStatement()){
                s.setFetchSize(500);s.setQueryTimeout(120);
                try(var r=s.executeQuery("SELECT to_jsonb(t)::text AS row FROM public.\""+name.replace("\"","\"\"")+"\" t ORDER BY to_jsonb(t)::text COLLATE \"C\"")){
                    while(r.next()){byte[] bytes=r.getString(1).getBytes(StandardCharsets.UTF_8);digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());digest.update(bytes);rows++;}
                }
            }
            results.add(new Fingerprint(name,rows,HexFormat.of().formatHex(digest.digest())));
        }return results;
    }
    private void command(UUID id,String executable,List<String> options,String log)throws Exception{
        var args=new ArrayList<String>();args.add(toolCommand(executable,postgresBin,bin,System.getProperty("os.name")));args.addAll(List.of("--host="+host,"--port="+port,"--username="+user,"--no-password"));args.addAll(options);
        var builder=new ProcessBuilder(args).redirectErrorStream(true).redirectOutput(folder(id).resolve(log).toFile());
        builder.environment().put("PGPASSWORD",password);builder.environment().put("PGCLIENTENCODING","UTF8");builder.environment().put("PGCONNECT_TIMEOUT","10");
        var process=builder.start();try{if(!process.waitFor(180,TimeUnit.SECONDS))throw new IOException("Backup process timed out");if(process.exitValue()!=0)throw new IOException("See "+log);}
        finally{if(process.isAlive())process.destroyForcibly();}
    }
    static String toolCommand(String executable,String configuredBin,Path windowsBin,String osName){
        if(!Set.of("pg_dump","pg_restore").contains(executable))throw new IllegalArgumentException("Unsupported PostgreSQL tool");
        boolean windows=osName.toLowerCase(Locale.ROOT).startsWith("windows");
        String name=executable+(windows?".exe":"");
        if(configuredBin!=null&&!configuredBin.isBlank())return Path.of(configuredBin).resolve(name).toString();
        return windows?windowsBin.resolve(name).toString():name;
    }
    private void bundle(UUID id,Map<String,Object> m)throws Exception{
        var file=folder(id).resolve("backup.zip");var embedded=new LinkedHashMap<>(m);embedded.remove("bundle_sha256");
        try(var z=new ZipOutputStream(Files.newOutputStream(file))){
            z.putNextEntry(new ZipEntry("database.dump"));Files.copy(folder(id).resolve("database.dump"),z);z.closeEntry();
            z.putNextEntry(new ZipEntry("manifest.json"));z.write(json.writerWithDefaultPrettyPrinter().writeValueAsBytes(embedded));z.closeEntry();
            z.putNextEntry(new ZipEntry("README.txt"));z.write(("DJlife_OS 数据库备份\n"+scope()+"\n将 ZIP 解压到项目 backups/"+id+" 目录，运行 scripts/restore-copy.ps1 -BackupId "+id+"。恢复会新建数据库并核对全部表，不会覆盖正在使用的数据库。需要本项目 Java 17 与 PostgreSQL 17 运行环境。\n").getBytes(StandardCharsets.UTF_8));z.closeEntry();
        }m.put("bundle_sha256",hash(file));
    }
    private Path folder(UUID id){return root.resolve(id.toString());}
    private void write(UUID id,Map<String,Object> m){try{Files.createDirectories(folder(id));Path temp=folder(id).resolve("manifest.tmp");Files.write(temp,json.writerWithDefaultPrettyPrinter().writeValueAsBytes(m));Files.move(temp,folder(id).resolve("manifest.json"),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}catch(IOException e){throw new ApiException(500,"BACKUP_IO","无法写入备份目录。");}}
    public static String hash(Path p)throws Exception{var d=MessageDigest.getInstance("SHA-256");try(var in=Files.newInputStream(p)){byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)d.update(b,0,n);}return HexFormat.of().formatHex(d.digest());}
}
