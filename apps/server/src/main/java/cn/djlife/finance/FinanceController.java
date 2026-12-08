package cn.djlife.finance;

import cn.djlife.platform.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import java.time.LocalDate;

@RestController @RequestMapping("/api/v1/finance")
public class FinanceController {
    record PartyInput(@NotNull @Pattern(regexp="wechat|alipay") String platform,@NotBlank @Size(max=200) String alias,
        @NotNull @Pattern(regexp="self|father|mother|employer|other|unknown") String relationship,@NotNull @Size(max=1000) String notes,boolean active){}
    private final JdbcTemplate db;private final CommandBus commands;private final BillPreview preview;private final FinanceImportService imports;private final FinanceDayService financeDays;
    public FinanceController(JdbcTemplate db,CommandBus commands,BillPreview preview,FinanceImportService imports,FinanceDayService financeDays){this.db=db;this.commands=commands;this.preview=preview;this.imports=imports;this.financeDays=financeDays;}
    private List<Map<String,Object>> rows(String sql,Object...args){return db.queryForList(sql,args).stream().map(CommandBus::normalize).toList();}
    @GetMapping("/batches") Map<String,Object> batches(){return Map.of("available",preview.available(),"items",rows("SELECT * FROM finance_batches ORDER BY created_at DESC"),"mode","preview_only");}
    @PostMapping(value="/imports",consumes="multipart/form-data") Map<String,Object> receive(@RequestPart(value="files",required=false) MultipartFile[] files){return imports.receive(files);}
    @PostMapping("/imports/{name}/stage") Map<String,Object> stageImport(@PathVariable String name,@RequestHeader(value="Idempotency-Key",required=false) String key){return stage(name,key);}
    @GetMapping("/day-batches") @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> dayBatches(@RequestParam LocalDate date){
        List<Map<String,Object>> result=new ArrayList<>();String requested=date.toString();
        for(var batch:rows("SELECT id,source_batch,file_count,group_count,created_at FROM finance_batches ORDER BY created_at DESC,id DESC")){
            UUID batchId=UUID.fromString(batch.get("id").toString());
            // Skip payload decoding only when every strict last_time proves that
            // this immutable batch ends before the requested day. Unknown bounds
            // fall back to the original full observation scan.
            if(financeDays.batchEndsBefore(batchId,date))continue;
            int count=0;
            for(var group:db.queryForList("SELECT payload FROM finance_groups WHERE batch_id=?",batchId)){
                var payload=commands.decode(group.get("payload").toString());boolean contains=false;
                for(Object value:(List<?>)payload.get("observations")){
                    var observation=(Map<?,?>)value;var normalized=(Map<?,?>)observation.get("normalized");
                    String time=String.valueOf(normalized.get("time"));
                    if(time.startsWith(requested)){contains=true;break;}
                }
                if(contains)count++;
            }
            if(count>0){batch.put("day_group_count",count);result.add(batch);}
        }
        return Map.of("date",requested,"items",result,"cross_batch_deduplicated",false,
            "note","同一日期可能出现在多个接收批次；当前按批查看，跨批相同交易尚未自动合并。");
    }
    @PostMapping("/batches/{name}/stage") Map<String,Object> stage(@PathVariable String name,@RequestHeader(value="Idempotency-Key",required=false) String key){
        var batch=preview.load(name);
        return commands.execute(key,"finance.stage/"+name,Map.of("hash",batch.hash()),null,()->{
            var existing=rows("SELECT * FROM finance_batches WHERE source_batch=?",name);
            if(!existing.isEmpty()){
                if(!existing.get(0).get("content_hash").equals(batch.hash()))throw new ApiException(409,"BATCH_CHANGED","本批来源或预检结果已改变，请另建接收批次，旧预览保持不变。");
                return new LinkedHashMap<>(Map.of("item",existing.get(0)));
            }
            UUID id=UUID.randomUUID();db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,?,?,?,?,?)",id,name,batch.hash(),batch.files(),batch.groups().size(),batch.observations());
            List<Object[]> inserts=new ArrayList<>();
            for(var g:batch.groups()){
                String payload=commands.encode(Map.of("observations",g.observations(),"parties",g.parties()));
                inserts.add(new Object[]{g.id(),id,g.platform(),g.transactionId(),g.direction(),g.observations().size(),g.variants(),g.time(),g.search(),payload});
            }
            db.batchUpdate("INSERT INTO finance_groups(id,batch_id,platform,transaction_id,direction,observation_count,variant_count,last_time,search_text,payload) VALUES(?,?,?,?,?,?,?,?,?,?)",inserts);
            return commands.record("finance_batch",commands.one("SELECT * FROM finance_batches WHERE id=?",id),"staged",key);
        });
    }
    @GetMapping("/groups") @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> groups(@RequestParam UUID batch,@RequestParam(defaultValue="all") String platform,@RequestParam(defaultValue="all") String filter,@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="0") int offset){
        if(!Set.of("all","wechat","alipay").contains(platform)||!Set.of("all","repeated","variants").contains(filter)||q.length()>200||offset<0)throw new ApiException(400,"INVALID_REQUEST","筛选条件无效。");
        commands.one("SELECT id FROM finance_batches WHERE id=?",batch);
        String where="batch_id=? AND (?='all' OR platform=?) AND position(lower(?) in lower(search_text))>0"+(filter.equals("repeated")?" AND observation_count>1":filter.equals("variants")?" AND variant_count>1":"");
        var parties=rows("SELECT * FROM finance_parties WHERE active=true");
        var records=rows("SELECT id,platform,transaction_id,direction,observation_count,variant_count,last_time,payload FROM finance_groups WHERE "+where+" ORDER BY last_time DESC,id LIMIT 50 OFFSET ?",batch,platform,platform,q,offset);
        for(var record:records){var payload=commands.decode(record.remove("payload").toString());record.put("parties",payload.get("parties"));record.put("hints",hints(record,payload,parties));
            var amounts=new TreeSet<String>();var statuses=new TreeSet<String>();for(var o:(List<?>)payload.get("observations")){var normalized=(Map<?,?>)((Map<?,?>)o).get("normalized");amounts.add(normalized.get("amount").toString());statuses.add(normalized.get("status").toString());}record.put("amounts",amounts);record.put("statuses",statuses);
        }
        return Map.of("items",records,"total",db.queryForObject("SELECT count(*) FROM finance_groups WHERE "+where,Long.class,batch,platform,platform,q),"mode","preview_only");
    }
    @GetMapping("/groups/{id}") Map<String,Object> detail(@PathVariable UUID id){
        var group=commands.one("SELECT id,batch_id,platform,transaction_id,direction,observation_count,variant_count,last_time,payload FROM finance_groups WHERE id=?",id);
        var payload=commands.decode(group.remove("payload").toString());group.putAll(payload);group.put("hints",hints(group,payload,rows("SELECT * FROM finance_parties WHERE active=true")));return Map.of("item",group);
    }
    private List<Map<String,Object>> hints(Map<String,Object> group,Map<String,Object> payload,List<Map<String,Object>> mappings){
        var result=new ArrayList<Map<String,Object>>();boolean incoming="收入".equals(group.get("direction"));
        for(Object alias:(List<?>)payload.get("parties"))for(var mapping:mappings){
            if(!mapping.get("platform").equals(group.get("platform"))||!mapping.get("alias").equals(alias))continue;
            String relation=mapping.get("relationship").toString();String hint=switch(relation){case "self"->"本人账户资金移动线索，尚未匹配另一侧";case "father","mother"->incoming?"家庭支持入账线索，仍需核对用途和状态":"父母往来，不能按此判为家庭支持入账";case "employer"->incoming?"单位入账线索，工资/勤工助学仍需摘要支持":"单位往来，尚未确定用途";default->"已记录对方身份，尚未确定收支分类";};
            result.add(Map.of("alias",alias,"relationship",relation,"mapping_id",mapping.get("id"),"mapping_revision",mapping.get("revision"),"text",hint));
        }return result;
    }
    @GetMapping("/parties") Map<String,Object> parties(){return Map.of("items",rows("SELECT * FROM finance_parties ORDER BY updated_at DESC,id"));}
    @PostMapping("/parties") Map<String,Object> create(@Valid @RequestBody PartyInput input,@RequestHeader(value="Idempotency-Key",required=false) String key){return save(null,input,key,null);}
    @PatchMapping("/parties/{id}") Map<String,Object> update(@PathVariable UUID id,@Valid @RequestBody PartyInput input,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestHeader(value="If-Match",required=false) String revision){return save(id,input,key,revision);}
    private Map<String,Object> save(UUID id,PartyInput input,String key,String revision){
        return commands.execute(key,"finance.party/"+(id==null?"create":id),input,revision,()->{
            if(id!=null){var old=commands.one("SELECT * FROM finance_parties WHERE id=?",id);commands.expect(revision,old);}
            var duplicates=rows("SELECT id FROM finance_parties WHERE platform=? AND alias=?",input.platform(),input.alias().strip());
            if(!duplicates.isEmpty()&&!duplicates.get(0).get("id").toString().equals(String.valueOf(id)))throw new ApiException(409,"PARTY_EXISTS","此平台昵称已有映射（可能已停用），请编辑原映射。");
            UUID target=id==null?UUID.randomUUID():id;
            if(id==null)db.update("INSERT INTO finance_parties(id,platform,alias,relationship,notes,active) VALUES(?,?,?,?,?,?)",target,input.platform(),input.alias().strip(),input.relationship(),input.notes(),input.active());
            else db.update("UPDATE finance_parties SET platform=?,alias=?,relationship=?,notes=?,active=?,revision=revision+1,updated_at=now() WHERE id=?",input.platform(),input.alias().strip(),input.relationship(),input.notes(),input.active(),id);
            return commands.record("finance_party",commands.one("SELECT * FROM finance_parties WHERE id=?",target),id==null?"created":"updated",key);
        });
    }
}
