package cn.djlife.finance;

import cn.djlife.platform.ApiException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Receives local platform exports without trusting a client supplied manifest or preview. */
@Service
public class FinanceImportService {
    private static final long MAX_FILE=12_000_000, MAX_TOTAL=48_000_000;
    private final BillPreview preview;
    private final ObjectMapper json;
    private final JdbcTemplate db;
    private final Path project;
    private final String python;

    public FinanceImportService(BillPreview preview,ObjectMapper json,JdbcTemplate db,
        @Value("${lifeos.project-root:.}") String project,
        @Value("${lifeos.python-command:python}") String python) {
        this.preview=preview;this.json=json;this.db=db;
        this.project=Path.of(project).toAbsolutePath().normalize();this.python=python;
    }

    public synchronized Map<String,Object> receive(MultipartFile[] files) {
        if(files==null||files.length==0||files.length>10)
            throw new ApiException(400,"BILL_FILES_INVALID","请选择 1 至 10 个微信或支付宝账单文件。");
        long total=0;Set<String> names=new HashSet<>();
        for(MultipartFile file:files){
            String name=file.getOriginalFilename();
            if(name==null||name.isBlank()||name.contains("/")||name.contains("\\")||name.equals(".")||name.equals("..")||name.length()>180||!names.add(name))
                throw new ApiException(400,"BILL_FILENAME_INVALID","账单文件名无效或本次上传包含重名文件。");
            String extension=name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
            if(!Set.of("csv","xlsx").contains(extension))
                throw new ApiException(415,"BILL_FORMAT_UNSUPPORTED","当前只接收微信、支付宝的 CSV 或 XLSX 导出；PDF、ZIP 和其他格式暂不支持。");
            if(!(name.startsWith("微信")||name.startsWith("支付宝")))
                throw new ApiException(415,"BILL_PLATFORM_UNSUPPORTED","文件名需以“微信”或“支付宝”开头，才能识别账单来源。");
            if(file.isEmpty()||file.getSize()>MAX_FILE||(total+=file.getSize())>MAX_TOTAL)
                throw new ApiException(413,"BILL_TOO_LARGE","文件为空或超过上传上限：单件 12 MB，本批 48 MB。");
        }
        Path root=preview.root();Path temporary=null;Path destination=null;
        try {
            Files.createDirectories(root);
            temporary=Files.createTempDirectory(root,".upload-");
            Path originals=Files.createDirectory(temporary.resolve("originals"));
            List<Map<String,Object>> manifestFiles=new ArrayList<>();List<String> hashes=new ArrayList<>();
            for(MultipartFile file:files){
                String name=file.getOriginalFilename();Path path=originals.resolve(name);
                try(var input=file.getInputStream()){Files.copy(input,path);}
                String hash=hash(path);hashes.add((name.startsWith("微信")?"wechat":"alipay")+":"+hash);
                manifestFiles.add(Map.of("relative_path",name,"bytes",Files.size(path),"sha256",hash));
            }
            Collections.sort(hashes);String fingerprint=hash(String.join("\n",hashes).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            for(String existing:preview.available()){
                Path summary=root.resolve(existing).resolve("import-summary.json");
                if(!Files.isRegularFile(summary))continue;
                JsonNode record=json.readTree(summary.toFile());
                if(fingerprint.equals(record.path("fingerprint").asText())){
                    var duplicate=new LinkedHashMap<String,Object>(json.convertValue(record,Map.class));
                    duplicate.remove("fingerprint");duplicate.put("duplicate",true);
                    duplicate.put("staged",staged(existing));
                    return duplicate;
                }
            }
            Path script=project.resolve("scripts/inspect-bills.py");
            if(!Files.isRegularFile(script))throw new ApiException(503,"BILL_INSPECTOR_UNAVAILABLE","本机账单预检程序不可用。");
            Process process=new ProcessBuilder(python,script.toString(),"--batch-dir",temporary.toString())
                .redirectErrorStream(true).redirectOutput(temporary.resolve("inspection.log").toFile()).start();
            if(!process.waitFor(90,TimeUnit.SECONDS)){process.destroyForcibly();throw new ApiException(504,"BILL_INSPECTION_TIMEOUT","账单预检超时，请分批上传。");}
            if(process.exitValue()!=0)throw new ApiException(422,"BILL_INSPECTION_FAILED","本机无法解析账单，请检查 CSV/XLSX 格式或预检依赖。");
            JsonNode inventory=json.readTree(temporary.resolve("inventory.json").toFile());
            JsonNode rows=json.readTree(temporary.resolve("platform-rows.json").toFile());
            if(!inventory.isArray()||inventory.size()!=files.length||!rows.isArray())
                throw new ApiException(422,"BILL_INSPECTION_INVALID","账单预检结果无效，请检查导出文件。");
            for(JsonNode item:inventory){
                if(item.has("error")||!"platform_export".equals(item.path("kind").asText())&&
                    !item.path("sheets").isArray())
                    throw new ApiException(422,"BILL_FORMAT_INVALID","有文件无法识别交易表，请使用微信或支付宝的原始导出账单。");
            }
            if(rows.isEmpty())throw new ApiException(422,"BILL_NO_ROWS","未找到可识别的交易行，请检查导出文件。");
            String from=null,to=null;
            for(JsonNode row:rows){
                String raw=row.path("data").path("交易时间").asText(row.path("data").path("交易创建时间").asText());
                if(raw.length()<10)continue;
                String day=raw.substring(0,10).replace('/','-');
                try{LocalDate.parse(day);}catch(Exception e){continue;}
                if(from==null||day.compareTo(from)<0)from=day;
                if(to==null||day.compareTo(to)>0)to=day;
            }
            String name=LocalDate.now().toString()+"-"+UUID.randomUUID().toString().replace("-","").substring(0,12);
            json.writeValue(temporary.resolve("manifest.json").toFile(),Map.of("origin","web_upload","files",manifestFiles));
            Map<String,Object> summary=new LinkedHashMap<>();summary.put("batch_name",name);
            summary.put("files",manifestFiles.stream().map(f->f.get("relative_path")).toList());
            summary.put("file_count",files.length);summary.put("row_count",rows.size());
            summary.put("from",from);summary.put("to",to);
            summary.put("warnings",List.of("这些记录是账单来源线索；跨批相同交易尚未自动去重。"));
            summary.put("stage_ready",true);summary.put("fingerprint",fingerprint);
            json.writeValue(temporary.resolve("import-summary.json").toFile(),summary);
            destination=root.resolve(name);
            Files.move(temporary,destination,StandardCopyOption.ATOMIC_MOVE);
            temporary=null;
            preview.load(name); // Verify the server-created manifest and rows through the staging parser.
            Map<String,Object> response=new LinkedHashMap<>(summary);response.remove("fingerprint");
            response.put("duplicate",false);response.put("staged",false);
            return response;
        } catch(ApiException e){if(destination!=null)removeTree(destination);throw e;}
        catch(InterruptedException e){Thread.currentThread().interrupt();if(destination!=null)removeTree(destination);throw new ApiException(503,"BILL_INSPECTION_INTERRUPTED","账单预检已中断，请重试。");}
        catch(Exception e){if(destination!=null)removeTree(destination);throw new ApiException(503,"BILL_IMPORT_FAILED","账单接收暂未完成，请保留原文件并重试。");}
        finally{if(temporary!=null)removeTree(temporary);}
    }

    private boolean staged(String name){return db.queryForObject("SELECT EXISTS(SELECT 1 FROM finance_batches WHERE source_batch=?)",Boolean.class,name);}
    private static String hash(Path path)throws Exception{return hash(Files.readAllBytes(path));}
    private static String hash(byte[] bytes)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
    private static void removeTree(Path path){
        if(path==null||!Files.exists(path))return;
        try(var stream=Files.walk(path)){stream.sorted(Comparator.reverseOrder()).forEach(p->{try{Files.deleteIfExists(p);}catch(IOException ignored){}});}
        catch(IOException ignored){}
    }
}
