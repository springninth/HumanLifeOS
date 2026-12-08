package cn.djlife.knowledge;

import cn.djlife.platform.CommandBus;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Consumer;

/** Only registered DB assets and configured indexed files; external sources are never modified. */
@Service
public class ArchiveAssets {
    @Value("${lifeos.vault.identity-key:}") private String identityKey="";
    private final JdbcTemplate db;private final Path sourceRoot,financeRoot;private final String vault;private final com.fasterxml.jackson.databind.ObjectMapper json;
    public ArchiveAssets(JdbcTemplate db,com.fasterxml.jackson.databind.ObjectMapper json,@Value("${lifeos.source-root:data/life_sources/incoming}") String root,@Value("${lifeos.vault-path:}") String vault,@Value("${lifeos.project-root:.}") String project,@Value("${lifeos.finance-root:data/finance/incoming}") String finance){this.db=db;this.json=json;sourceRoot=Path.of(root).toAbsolutePath().normalize();this.vault=vault;Path path=Path.of(finance);financeRoot=(path.isAbsolute()?path:Path.of(project).resolve(path)).toAbsolutePath().normalize();}
    static String sha(byte[] bytes){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(Exception e){throw new IllegalStateException(e);}}
    static String sha(Path file)throws Exception{MessageDigest digest=MessageDigest.getInstance("SHA-256");try(InputStream input=Files.newInputStream(file)){byte[] buffer=new byte[65536];int n;while((n=input.read(buffer))!=-1)digest.update(buffer,0,n);}return HexFormat.of().formatHex(digest.digest());}
    private List<Map<String,Object>> rows(String sql,Object...args){return db.queryForList(sql,args).stream().map(CommandBus::normalize).toList();}
    private static UUID uuid(String id){return UUID.fromString(id);}
    private static void docAssets(JsonNode node,Set<String> ids){if(node==null)return;if(node.path("attrs").path("assetId").isTextual())ids.add(node.path("attrs").path("assetId").asText());for(JsonNode child:node.path("content"))docAssets(child,ids);}
    public List<Map<String,Object>> candidates(String type,String id,JsonNode doc,boolean historical,boolean includeHistory,boolean includeDeleted,Object batchId,Map<String,List<Map<String,Object>>> batches){
        var result=new ArrayList<Map<String,Object>>();var editor=new LinkedHashSet<String>();docAssets(doc,editor);
        if(!historical&&(type.equals("capture")||type.equals("journal")))for(var ref:rows("SELECT asset_id FROM editor_asset_links WHERE type=? AND record_id=?",type,uuid(id)))editor.add(ref.get("asset_id").toString());
        for(String asset:editor){var found=rows("SELECT id,name,mime_type,size AS bytes,sha256 FROM editor_assets WHERE id=?",uuid(asset));var row=found.isEmpty()?new LinkedHashMap<String,Object>(Map.of("id",asset,"name",asset,"missing",true)):found.get(0);row.put("kind","editor_asset");result.add(row);}
        if(!historical&&type.equals("collection"))for(var row:rows("SELECT id,filename AS name,content_type AS mime_type,bytes,sha256,deleted_at,created_at FROM collection_images WHERE collection_id=?"+(includeHistory||includeDeleted?"":" AND deleted_at IS NULL")+" ORDER BY id",uuid(id))){row.put("kind","collection_image");result.add(row);}
        if(!historical&&type.equals("source_file"))for(var row:rows("SELECT l.id,l.batch,l.relative_path,l.relative_path AS name,a.sha256,a.bytes FROM intake_source_locations l JOIN intake_assets a ON a.sha256=l.asset_sha256 WHERE l.id=?",uuid(id))){row.put("kind","intake_original");result.add(row);}
        if(!historical&&type.equals("source"))for(var row:rows("SELECT id,relative_path,relative_path AS name,vault_key,content_hash AS sha256 FROM source_documents WHERE id=?",uuid(id))){row.put("kind","vault_original");result.add(row);}
        if(type.equals("finance_ledger_event")&&batchId!=null)result.addAll(batches.computeIfAbsent(batchId.toString(),this::financeCandidates));
        return result;
    }
    private Path safe(Path root,String relative)throws IOException{
        Path base=root.toRealPath(),candidate=base.resolve(relative).normalize();if(!candidate.startsWith(base))throw new IOException("path boundary");Path walk=base;for(Path component:base.relativize(candidate)){walk=walk.resolve(component);if(Files.isSymbolicLink(walk))throw new IOException("symbolic source");}Path real=candidate.toRealPath();if(!real.startsWith(base)||!Files.isRegularFile(real,LinkOption.NOFOLLOW_LINKS))throw new IOException("source unavailable");return real;
    }
    private List<Map<String,Object>> financeCandidates(String id){
        var result=new ArrayList<Map<String,Object>>();var found=rows("SELECT * FROM finance_batches WHERE id=?",uuid(id));var batch=found.isEmpty()?new LinkedHashMap<String,Object>():found.get(0);String name=Objects.toString(batch.get("source_batch"),"");var failure=new LinkedHashMap<String,Object>();failure.put("kind","finance_original");failure.put("id",id+":batch");failure.put("name","财务批次 "+name);failure.put("batch",batch);
        try{
            if(!name.matches("\\d{4}-\\d{2}-\\d{2}(?:-[a-f0-9]{12})?"))throw new IOException("unregistered finance batch");
            Path manifest=safe(financeRoot,name+"/manifest.json"),rowsFile=safe(financeRoot,name+"/platform-rows.json");byte[] bytes=Files.readAllBytes(manifest);var combined=MessageDigest.getInstance("SHA-256");combined.update(bytes);var rowDigest=MessageDigest.getInstance("SHA-256");try(InputStream in=Files.newInputStream(rowsFile)){byte[] buffer=new byte[65536];int n;while((n=in.read(buffer))!=-1){combined.update(buffer,0,n);rowDigest.update(buffer,0,n);}}
            if(!HexFormat.of().formatHex(combined.digest()).equalsIgnoreCase(Objects.toString(batch.get("content_hash"),""))){failure.put("problem","changed");return List.of(failure);}
            var manifestAsset=new LinkedHashMap<String,Object>(Map.of("kind","finance_original","id",id+":manifest","name","manifest.json","role","batch_manifest","finance_relative",name+"/manifest.json","sha256",sha(bytes),"bytes",bytes.length,"batch",batch));result.add(manifestAsset);
            result.add(new LinkedHashMap<>(Map.of("kind","finance_original","id",id+":platform_rows","name","platform-rows.json","role","platform_rows","finance_relative",name+"/platform-rows.json","sha256",HexFormat.of().formatHex(rowDigest.digest()),"bytes",Files.size(rowsFile),"batch",batch)));
            for(JsonNode file:json.readTree(bytes).path("files")){String relative=file.path("relative_path").asText().replace('\\','/');var asset=new LinkedHashMap<String,Object>();asset.put("kind","finance_original");asset.put("id",id+":"+relative);asset.put("name",relative);asset.put("role","original");asset.put("finance_relative",name+"/originals/"+relative);asset.put("sha256",file.path("sha256").asText().toLowerCase(Locale.ROOT));asset.put("bytes",file.path("bytes").isNumber()?file.path("bytes").asLong():null);asset.put("batch",batch);asset.put("raw_is_not_consumption",true);result.add(asset);}return result;
        }catch(NoSuchFileException e){failure.put("problem","missing");}catch(Exception e){failure.put("problem","unavailable");}return List.of(failure);
    }
    public Map<String,Object> include(Map<String,Object> candidate,Path directory,boolean attachments,boolean originals,Consumer<Map<String,Object>> issue)throws Exception{
        var asset=new LinkedHashMap<String,Object>(candidate);asset.putIfAbsent("mime_type",null);asset.putIfAbsent("sha256",null);asset.putIfAbsent("bytes",null);asset.put("archive_path",null);String kind=asset.get("kind").toString(),id=asset.get("id").toString();boolean external=kind.endsWith("original");
        if(!(external?originals:attachments)){asset.put("status","excluded");return asset;}
        if(asset.containsKey("problem")){String problem=asset.remove("problem").toString();asset.put("status",problem);issue.accept(Map.of("code","FINANCE_SOURCE_"+problem.toUpperCase(Locale.ROOT),"asset_id",id,"message","已登记账单批次清单/预检文件缺失、变更或不可读；未伪造原件"));return asset;}
        if(Boolean.TRUE.equals(asset.remove("missing"))){asset.put("status","missing");issue.accept(Map.of("code","ASSET_MISSING","asset_id",id,"message","历史正文引用的附件记录未保留"));return asset;}
        Path temporary=directory.resolve("asset-copy.tmp");String status="included";
        try{
            if(!external){String table=kind.equals("editor_asset")?"editor_assets":"collection_images";var found=db.queryForList("SELECT content FROM "+table+" WHERE id=?",uuid(id));if(found.isEmpty()){status="missing";}else{byte[] bytes=(byte[])found.get(0).get("content");if(!sha(bytes).equals(asset.get("sha256"))||bytes.length!=((Number)asset.get("bytes")).longValue())status="changed";else Files.write(temporary,bytes);}}
            else{Path path;if(kind.equals("finance_original")){if("original".equals(asset.get("role"))){var batch=(Map<?,?>)asset.get("batch");path=safe(financeRoot.resolve(batch.get("source_batch").toString()).resolve("originals"),asset.get("name").toString());}else path=safe(financeRoot,asset.get("finance_relative").toString());}else if(kind.equals("intake_original"))path=safe(sourceRoot,asset.get("batch")+"/"+asset.get("relative_path"));else{if(vault.isBlank())throw new IOException("vault not configured");Path base=Path.of(vault).toRealPath();if(!(identityKey.isBlank()?sha(base.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)):identityKey).equals(asset.get("vault_key")))throw new IOException("vault key mismatch");path=safe(base,asset.get("relative_path").toString());}
                var before=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);Files.copy(path,temporary,StandardCopyOption.REPLACE_EXISTING);var after=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);long size=Files.size(temporary);String hash=sha(temporary);if(before.size()!=after.size()||!before.lastModifiedTime().equals(after.lastModifiedTime())||!Objects.equals(before.fileKey(),after.fileKey())||!hash.equals(asset.get("sha256"))||asset.get("bytes")!=null&&size!=((Number)asset.get("bytes")).longValue())status="changed";else asset.put("bytes",size);
            }
            if(status.equals("included")){String relative="assets/"+asset.get("sha256");Path output=directory.resolve(relative);Files.createDirectories(output.getParent());if(Files.exists(output))Files.deleteIfExists(temporary);else Files.move(temporary,output);asset.put("archive_path",relative);}
        }catch(NoSuchFileException e){status="missing";}catch(IOException|SecurityException e){status="unavailable";}finally{Files.deleteIfExists(temporary);}
        asset.put("status",status);if(!status.equals("included"))issue.accept(Map.of("code","ASSET_"+status.toUpperCase(Locale.ROOT),"asset_id",id,"message","原件缺失、已变更或无法读取；未将当前字节冒充登记版本"));return asset;
    }
}
