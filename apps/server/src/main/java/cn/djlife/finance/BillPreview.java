package cn.djlife.finance;

import cn.djlife.platform.ApiException;
import cn.djlife.backup.DatabaseBackups;
import com.fasterxml.jackson.databind.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Pattern;
import java.math.BigDecimal;

/** Converts the local read-only inspection output to immutable preview snapshots. */
@Service
public class BillPreview {
    public record Group(UUID id,String platform,String transactionId,String direction,String time,String search,List<Map<String,Object>> observations,int variants,Set<String> parties){}
    public record Batch(String name,String hash,int files,int observations,List<Group> groups){}
    private final Path root;private final ObjectMapper json;
    public BillPreview(ObjectMapper json,@Value("${lifeos.project-root:.}") String project,@Value("${lifeos.finance-root:data/finance/incoming}") String directory){
        this.json=json;Path path=Path.of(directory);root=(path.isAbsolute()?path:Path.of(project).resolve(path)).toAbsolutePath().normalize();
    }
    Path root(){return root;}
    private static boolean validName(String name){return name.matches("\\d{4}-\\d{2}-\\d{2}(?:-[a-f0-9]{12})?");}
    public List<String> available(){if(!Files.isDirectory(root))return List.of();try(var dirs=Files.list(root)){return dirs.filter(Files::isDirectory).map(p->p.getFileName().toString()).filter(BillPreview::validName).filter(n->Files.exists(root.resolve(n).resolve("manifest.json"))).sorted(Comparator.reverseOrder()).toList();}catch(Exception e){throw new ApiException(503,"BILL_FILES_UNAVAILABLE","账单目录暂不可读。");}}
    public Batch load(String name){
        if(!validName(name))throw new ApiException(400,"INVALID_BATCH","批次编号无效。");
        Path folder=root.resolve(name),originals=folder.resolve("originals");
        try{
            byte[] manifestBytes=Files.readAllBytes(folder.resolve("manifest.json"));JsonNode manifest=json.readTree(manifestBytes);
            Set<String> verified=new HashSet<>();
            for(var file:manifest.path("files")){
                String relative=file.path("relative_path").asText().replace('\\','/');Path path=originals.resolve(relative).normalize();
                if(!path.startsWith(originals)||!path.toRealPath().startsWith(originals.toRealPath())||!DatabaseBackups.hash(path).equalsIgnoreCase(file.path("sha256").asText()))throw new ApiException(409,"BILL_SOURCE_CHANGED","账单副本与接收清单不符，请重新检查来源；当前资料未被覆盖。");
                verified.add(relative);
            }
            Path rowsFile=folder.resolve("platform-rows.json");if(Files.size(rowsFile)>64_000_000)throw new ApiException(413,"BILL_TOO_LARGE","本批预检数据超过当前上限，请分批接收。");
            byte[] rowBytes=Files.readAllBytes(rowsFile);JsonNode rows=json.readTree(rowBytes);if(!rows.isArray())throw new IllegalArgumentException();
            Map<String,List<Map<String,Object>>> buckets=new LinkedHashMap<>();Map<String,List<String>> keys=new HashMap<>();
            for(var row:rows){
                String file=row.path("file").asText().replace('\\','/');if(!verified.contains(file))throw new IllegalArgumentException("Unverified file");
                String base=Path.of(file).getFileName().toString();String platform=base.startsWith("微信")?"wechat":base.startsWith("支付宝")?"alipay":null;
                if(platform==null)continue;
                JsonNode data=row.path("data");String id=pick(data,"交易单号","交易订单号","交易号").replaceAll("^'+|'+$","");
                if(id.isBlank()||id.matches("(?i).*\\d\\.\\d+e[+-]\\d+.*"))throw new ApiException(409,"BILL_ID_INVALID","交易编号缺失或疑似科学计数，保留原文件并先修正预检。");
                String direction=pick(data,"收/支"),time=timestamp(pick(data,"交易时间","交易创建时间")),status=pick(data,"当前状态","交易状态");
                String amount=new BigDecimal(pick(data,"金额(元)","金额（元）","金额").replaceAll("[¥￥,]","")).setScale(2,java.math.RoundingMode.UNNECESSARY).toPlainString();
                String key=platform+"\u0000"+id+"\u0000"+direction;keys.put(key,List.of(platform,id,direction));
                var observation=new LinkedHashMap<String,Object>();observation.put("file",file);observation.put("sheet",row.path("sheet").isNull()?null:row.path("sheet").asText());observation.put("row",data.path("_row").asInt());
                if(data.path("_row").asInt()<1)throw new IllegalArgumentException("Invalid source row");
                observation.put("normalized",Map.of("time",time,"amount",amount,"status",status,"direction",direction));
                observation.put("counterparty",pick(data,"交易对方"));observation.put("raw",json.convertValue(data,Map.class));buckets.computeIfAbsent(key,k->new ArrayList<>()).add(observation);
            }
            List<Group> groups=new ArrayList<>();int count=0;
            for(var entry:buckets.entrySet()){
                var k=keys.get(entry.getKey());var observations=entry.getValue();Set<String> variants=new HashSet<>(),parties=new TreeSet<>();String last="";StringBuilder search=new StringBuilder(k.get(1));
                for(var o:observations){var normalized=(Map<?,?>)o.get("normalized");variants.add(json.writeValueAsString(new TreeMap<>(normalized)));String time=normalized.get("time").toString();if(time.compareTo(last)>0)last=time;String party=o.get("counterparty").toString();if(!party.isBlank())parties.add(party);search.append(' ').append(json.writeValueAsString(o.get("raw")));}
                UUID id=UUID.nameUUIDFromBytes((name+"\u0000"+entry.getKey()).getBytes(StandardCharsets.UTF_8));groups.add(new Group(id,k.get(0),k.get(1),k.get(2),last,search.toString(),observations,variants.size(),parties));count+=observations.size();
            }
            var digest=MessageDigest.getInstance("SHA-256");digest.update(manifestBytes);digest.update(rowBytes);return new Batch(name,HexFormat.of().formatHex(digest.digest()),verified.size(),count,groups);
        }catch(ApiException e){throw e;}catch(Exception e){throw new ApiException(409,"BILL_PREVIEW_INVALID","账单预检文件缺失或格式不匹配，请先完成本地接收检查。当前资料保持不变。");}
    }
    private static String pick(JsonNode d,String...keys){for(String k:keys){String value=d.path(k).asText("").strip();if(!value.isBlank())return value;}return "";}
    private static String timestamp(String value){var m=Pattern.compile("\\d+").matcher(value);List<Integer> digits=new ArrayList<>();while(m.find())digits.add(Integer.valueOf(m.group()));if(digits.size()<3||digits.size()>6)throw new IllegalArgumentException();while(digits.size()<6)digits.add(0);return LocalDateTime.of(digits.get(0),digits.get(1),digits.get(2),digits.get(3),digits.get(4),digits.get(5)).toString().replace('T',' ')+ (digits.get(5)==0?":00":"");}
}
