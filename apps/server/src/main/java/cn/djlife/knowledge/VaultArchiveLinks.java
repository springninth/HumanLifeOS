package cn.djlife.knowledge;

import com.fasterxml.jackson.databind.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;

/** Export-only explicit Vault references. No source writes, basename search, or network access. */
@Service
public class VaultArchiveLinks {
    @Value("${lifeos.vault.identity-key:}") private String identityKey="";
    public record Result(List<Map<String,Object>> links,String document) {}
    private record Edit(int start,int end,String text) {}
    private final String configured;private final ObjectMapper json;
    public VaultArchiveLinks(@Value("${lifeos.vault-path:}") String configured,ObjectMapper json){this.configured=configured;this.json=json;}
    public static final class Session {
        Path root;String key,folder,configurationProblem;boolean initialized;
    }
    public Session session(){return new Session();}
    public Map<String,Long> counts(){var result=new LinkedHashMap<String,Long>();for(String key:List.of("parsed","local","included","missing","changed","unavailable","excluded","ambiguous","rejected","unsupported","external","anchors","historical_unretained"))result.put(key,0L);return result;}
    private void initialize(Session session)throws IOException{
        if(session.initialized){if(session.root==null)throw new IOException("Vault unavailable");return;}session.initialized=true;if(configured.isBlank())throw new IOException("Vault not configured");Path root=Path.of(configured).toRealPath();if(!Files.isDirectory(root))throw new IOException("Vault unavailable");session.root=root;session.key=identityKey.isBlank()?ArchiveAssets.sha(root.toString().getBytes(StandardCharsets.UTF_8)):identityKey;
        Path settings=root.resolve(".obsidian/app.json");if(Files.exists(settings,LinkOption.NOFOLLOW_LINKS))try{if(Files.isSymbolicLink(root.resolve(".obsidian"))||Files.isSymbolicLink(settings)||Files.size(settings)>1048576)throw new IOException("unsafe attachment configuration");JsonNode value=json.readTree(Files.readString(settings,StandardCharsets.UTF_8)).get("attachmentFolderPath");if(value!=null&&!value.isNull()){if(!value.isTextual())throw new IOException("invalid attachment configuration");session.folder=value.asText().replace('\\','/');}}catch(Exception e){session.configurationProblem="附件目录配置不可安全读取，本次未猜测配置目录";}
    }
    private static boolean absolute(String value){return value.startsWith("/")||value.startsWith("\\")||value.matches("(?is)^[a-z][a-z0-9+.-]*:.*");}
    private static String decode(String value){var buffer=new StringBuilder();for(int at=0;at<value.length();at++){char c=value.charAt(at);if(c=='\\'&&at+1<value.length()){char next=value.charAt(at+1);if(next>=33&&next<=47||next>=58&&next<=64||next>=91&&next<=96||next>=123&&next<=126){buffer.append(next);at++;continue;}}buffer.append(c);}String unescaped=buffer.toString().replace("&amp;","&").replace("&quot;","\"").replace("&#39;","'").replace("&lt;","<").replace("&gt;",">");return URLDecoder.decode(unescaped.replace("+","%2B"),StandardCharsets.UTF_8).replace('\\','/');}
    private static int fragmentAt(String value){for(int at=0;at<value.length();at++)if(value.charAt(at)=='#'){int slash=0,n=at;while(n>0&&value.charAt(--n)=='\\')slash++;if(slash%2==0)return at;}return -1;}
    private static String href(String path,String fragment){return path+(fragment==null?"":"#"+URLEncoder.encode(fragment,StandardCharsets.UTF_8).replace("+","%20"));}
    private static String label(String value){return value.replace("\\","\\\\").replace("[","\\[").replace("]","\\]").replace('\n',' ');}
    private static void add(Map<String,Long> counts,String key){counts.compute(key,(k,v)->v+1);}
    private static void issue(Consumer<Map<String,Object>> writer,Map<String,Object> reference,VaultLinkParser.Link link,String status,String explanation){var issue=new LinkedHashMap<String,Object>();issue.put("code","VAULT_LINK_"+status.toUpperCase(Locale.ROOT));issue.put("reference",reference);issue.put("locator",link.target());issue.put("start",link.start());issue.put("end",link.end());issue.put("message",explanation);writer.accept(issue);}
    private static Path checked(Session session,Path candidate)throws IOException{
        Path path=candidate.toAbsolutePath().normalize();if(!path.startsWith(session.root))throw new SecurityException("outside Vault");Path walk=session.root;for(Path part:session.root.relativize(path)){walk=walk.resolve(part);if(Files.isSymbolicLink(walk))throw new SecurityException("symbolic link");}if(!Files.exists(path,LinkOption.NOFOLLOW_LINKS))return null;Path real=path.toRealPath();if(!real.startsWith(session.root)||!Files.isRegularFile(real,LinkOption.NOFOLLOW_LINKS))throw new SecurityException("not an ordinary Vault file");return real;
    }
    private Map<String,Object> observe(Session session,Path file,Path directory,boolean include)throws Exception{
        String relative=session.root.relativize(file).toString().replace('\\','/');var result=new LinkedHashMap<String,Object>();result.put("kind","vault_attachment");result.put("id",session.key+":"+relative);result.put("relative_path",relative);result.put("name",file.getFileName().toString());result.put("mime_type",null);result.put("sha256",null);result.put("bytes",null);result.put("archive_path",null);result.put("observed_at",null);result.put("evidence_basis","export_observation");result.put("historical_evidence",false);if(!include){result.put("status","excluded");return result;}
        Path temporary=directory.resolve("vault-link-copy.tmp");String status="included";
        try{var before=Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);Files.copy(file,temporary,StandardCopyOption.REPLACE_EXISTING);var after=Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);String sha=ArchiveAssets.sha(temporary);long bytes=Files.size(temporary);result.put("sha256",sha);result.put("bytes",bytes);result.put("observed_at",Instant.now().toString());result.put("mime_type",Files.probeContentType(file));
            if(bytes!=before.size()||bytes!=after.size()||!before.lastModifiedTime().equals(after.lastModifiedTime())||!Objects.equals(before.fileKey(),after.fileKey())||!Objects.equals(checked(session,file),file))status="changed";
            else{String path="assets/"+sha;Path output=directory.resolve(path);Files.createDirectories(output.getParent());if(Files.exists(output))Files.delete(temporary);else Files.move(temporary,output);result.put("archive_path",path);}
        }catch(NoSuchFileException e){status="missing";}catch(IOException|SecurityException e){status="unavailable";}finally{Files.deleteIfExists(temporary);}result.put("status",status);return result;
    }
    public Result process(Session session,Map<String,Object> record,boolean historical,Path directory,boolean include,Map<String,Map<String,Object>> assets,Consumer<Map<String,Object>> registerAsset,Consumer<Map<String,Object>> issues,Map<String,Long> counts)throws Exception{
        String text=record.get("text").toString();@SuppressWarnings("unchecked")var reference=(Map<String,Object>)record.get("reference");@SuppressWarnings("unchecked")var fields=(Map<String,Object>)record.get("fields");var result=new ArrayList<Map<String,Object>>();var edits=new TreeMap<Integer,Edit>();
        for(var link:VaultLinkParser.parse(text)){
            var mapping=new LinkedHashMap<String,Object>();mapping.put("source_reference",reference);mapping.put("syntax",link.syntax());mapping.put("raw",text.substring(link.start(),link.end()));mapping.put("raw_target",link.target());mapping.put("start",link.start());mapping.put("end",link.end());for(String field:List.of("resolved_path","asset_id","archive_path","observed_at","fragment","offline_href"))mapping.put(field,null);mapping.put("alias",link.alias());result.add(mapping);
            if(historical){mapping.put("status","historical_unretained");add(counts,"historical_unretained");issue(issues,reference,link,"historical_unretained","旧修订仅保留链接；未保存当时附件字节，不以今天文件替代历史证明");continue;}
            add(counts,"parsed");String raw=link.target().strip(),status=link.problem(),fragment=null,path=null;int anchor=fragmentAt(raw);if(anchor>=0){String encodedFragment=raw.substring(anchor+1);raw=raw.substring(0,anchor);try{fragment=URLDecoder.decode(encodedFragment.replace("+","%2B"),StandardCharsets.UTF_8);}catch(IllegalArgumentException e){status="unsupported";}}mapping.put("fragment",fragment);
            try{path=decode(raw);}catch(IllegalArgumentException e){status="unsupported";}
            if(status==null&&path!=null&&path.matches("(?is)^(?:https?|ftp|mailto|data):.*")){mapping.put("status","external");add(counts,"external");continue;}
            if(status==null&&path!=null&&path.isEmpty()&&fragment!=null){mapping.put("status","anchor");mapping.put("offline_href",href("",fragment));add(counts,"anchors");if(link.syntax().equals("wiki"))edits.put(link.start(),new Edit(link.start(),link.end(),"["+label(Objects.toString(link.alias(),fragment))+"]("+href("",fragment)+")"));continue;}
            add(counts,"local");Path file=null;
            if(status==null){
                if(path==null||path.isBlank()||absolute(path)||path.indexOf('\0')>=0)status="rejected";
                else try{initialize(session);if(!session.key.equals(Objects.toString(fields.get("vault_key"),""))||!Boolean.TRUE.equals(record.get("current_available")))status="unavailable";
                    else{Path note=session.root.resolve(Objects.toString(fields.get("relative_path"),"")).normalize();if(!note.startsWith(session.root)||note.getParent()==null)throw new SecurityException("note outside Vault");var bases=new LinkedHashMap<Path,String>();bases.put(note.getParent(),"note_directory");
                        if(link.syntax().equals("wiki")&&!path.startsWith("./")&&!path.startsWith("../")){bases.put(session.root,"vault_root");if(session.configurationProblem!=null)issue(issues,reference,link,"configuration_unavailable",session.configurationProblem);if(session.folder!=null){String folder=session.folder;if(folder.equals("/"))folder="";Path base=folder.startsWith("./")?note.getParent().resolve(folder.substring(2)):session.root.resolve(folder);if(absolute(folder)||!base.normalize().startsWith(session.root))issue(issues,reference,link,"configuration_rejected","附件目录配置越出Vault，已忽略，未读取根外文件");else bases.put(base.normalize(),"configured_attachment_folder");}}
                        var candidates=new LinkedHashMap<Path,String>();boolean rejected=false;for(var base:bases.entrySet()){var paths=new ArrayList<Path>();paths.add(base.getKey().resolve(path));if(link.syntax().equals("wiki")&&!Path.of(path).getFileName().toString().contains("."))paths.add(base.getKey().resolve(path+".md"));for(Path candidate:paths)try{Path ready=checked(session,candidate);if(ready!=null)candidates.putIfAbsent(ready,base.getValue());}catch(SecurityException e){rejected=true;}}
                        if(candidates.size()>1)status="ambiguous";else if(candidates.isEmpty())status=rejected?"rejected":"missing";else{file=candidates.keySet().iterator().next();mapping.put("resolved_path",session.root.relativize(file).toString().replace('\\','/'));mapping.put("resolution_basis",candidates.get(file));}
                    }
                }catch(SecurityException|InvalidPathException e){status="rejected";}catch(IOException e){status="unavailable";}
            }
            if(status==null){String assetId=session.key+":"+session.root.relativize(file).toString().replace('\\','/'),key="vault_attachment:"+assetId;var asset=assets.get(key);if(asset==null){asset=observe(session,file,directory,include);assets.put(key,asset);registerAsset.accept(asset);}status=asset.get("status").toString();mapping.put("asset_id",assetId);mapping.put("archive_path",asset.get("archive_path"));mapping.put("observed_at",asset.get("observed_at"));if(status.equals("included")){String target=href("../../"+asset.get("archive_path"),fragment);mapping.put("offline_href",target);if(link.syntax().equals("wiki")){String alias=link.alias();if(alias==null||alias.isBlank()||link.image()&&alias.matches("[0-9]+(?:x[0-9]+)?"))alias=file.getFileName().toString();edits.put(link.start(),new Edit(link.start(),link.end(),(link.image()?"!":"")+"["+label(alias)+"]("+target+")"));}else edits.put(link.destinationStart(),new Edit(link.destinationStart(),link.destinationEnd(),target));}}
            mapping.put("status",status);add(counts,status);if(!status.equals("included")&&!status.equals("excluded"))issue(issues,reference,link,status,"本地链接附件未携带："+status+"；没有猜测路径或读取Vault根外目标");
        }
        var rewritten=new StringBuilder(text);int last=text.length()+1;for(var edit:edits.descendingMap().values()){if(edit.end()>last)continue;rewritten.replace(edit.start(),edit.end(),edit.text());last=edit.start();}return new Result(result,rewritten.toString());
    }
}
