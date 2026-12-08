package cn.djlife.finance;

import cn.djlife.platform.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController @RequestMapping("/api/v1/finance")
public class FinanceAccountController {
    private final JdbcTemplate db; private final CommandBus commands;
    public FinanceAccountController(JdbcTemplate db,CommandBus commands){this.db=db;this.commands=commands;}
    record AccountInput(@NotNull @Pattern(regexp="wechat|alipay") String platform,@NotNull String name,
        @NotNull @Pattern(regexp="self|other|unknown") String owner,@NotNull String notes,boolean active){}
    record BindingInput(@NotNull UUID batch_id,@NotBlank String source_key,UUID account_id){}
    record BulkBindingItem(@NotBlank String source_key,@NotNull @Min(0) Long revision){}
    record BulkBindingInput(@NotNull UUID batch_id,@NotNull UUID account_id,
        @NotNull @Size(min=1,max=100) List<@NotNull @Valid BulkBindingItem> items){}
    private List<Map<String,Object>> rows(String sql,Object... args){return db.queryForList(sql,args).stream().map(CommandBus::normalize).toList();}
    private String name(AccountInput input){String value=input.name().strip();if(value.isEmpty()||value.length()>120||input.notes().length()>1000)throw new ApiException(400,"INVALID_REQUEST","账户名称或备注长度无效。");return value;}
    @GetMapping("/accounts") Map<String,Object> accounts(){return Map.of("items",rows("SELECT * FROM finance_accounts ORDER BY created_at,id"));}
    @PostMapping("/accounts") Map<String,Object> create(@Valid @RequestBody AccountInput input,@RequestHeader(value="Idempotency-Key",required=false) String key){return save(null,input,key,null);}
    @PatchMapping("/accounts/{id}") Map<String,Object> update(@PathVariable UUID id,@Valid @RequestBody AccountInput input,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestHeader(value="If-Match",required=false) String revision){return save(id,input,key,revision);}
    private Map<String,Object> save(UUID id,AccountInput input,String key,String revision){
        String accountName=name(input);
        return commands.execute(key,"finance.account/"+(id==null?"create":id),input,revision,()->{
            if(id!=null){var old=commands.one("SELECT * FROM finance_accounts WHERE id=?",id);commands.expect(revision,old);
                if(!old.get("platform").equals(input.platform())&&(!rows("SELECT id FROM finance_source_accounts WHERE account_id=? LIMIT 1",id).isEmpty()
                    ||!rows("SELECT object_id AS id FROM revisions WHERE object_type='finance_source_account' AND snapshot::jsonb->>'account_id'=? LIMIT 1",id.toString()).isEmpty()))throw new ApiException(409,"ACCOUNT_PLATFORM_BOUND","该账户已有来源绑定历史，不能更换平台。");}
            if(!rows("SELECT id FROM finance_accounts WHERE platform=? AND lower(name)=lower(?) AND id<>?",input.platform(),accountName,id==null?new UUID(0,0):id).isEmpty())throw new ApiException(409,"ACCOUNT_EXISTS","此平台已有同名账户。");
            UUID target=id==null?UUID.randomUUID():id;
            if(id==null)db.update("INSERT INTO finance_accounts(id,platform,name,owner,notes,active) VALUES(?,?,?,?,?,?)",target,input.platform(),accountName,input.owner(),input.notes(),input.active());
            else db.update("UPDATE finance_accounts SET platform=?,name=?,owner=?,notes=?,active=?,revision=revision+1,updated_at=now() WHERE id=?",input.platform(),accountName,input.owner(),input.notes(),input.active(),id);
            return commands.record("finance_account",commands.one("SELECT * FROM finance_accounts WHERE id=?",target),id==null?"created":"updated",key);
        });
    }
    private record Source(String key,String platform,String file,String sheet,int observations,int groups){}
    private Map<String,Source> sources(UUID batch){
        commands.one("SELECT id FROM finance_batches WHERE id=?",batch);
        var found=new LinkedHashMap<String,Source>();
        for(var row:rows("SELECT platform,payload FROM finance_groups WHERE batch_id=? ORDER BY id",batch)){
            String platform=row.get("platform").toString();var payload=commands.decode(row.get("payload").toString());
            var seen=new HashSet<String>();
            for(Object raw:(List<?>)payload.get("observations")){
                var observation=(Map<?,?>)raw;
                String file=Objects.toString(observation.get("file"),"");String sheet=Objects.toString(observation.get("sheet"),"");
                String key=FinanceSourceKey.of(commands,platform,file,sheet);Source old=found.get(key);
                found.put(key,new Source(key,platform,file,sheet,(old==null?0:old.observations())+1,(old==null?0:old.groups())+(seen.add(key)?1:0)));
            }
        }
        return found;
    }
    @GetMapping("/source-accounts") @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Map<String,Object> sourceAccounts(@RequestParam UUID batch){
        var sourceMap=sources(batch);var bindings=new HashMap<String,Map<String,Object>>();
        for(var binding:rows("SELECT * FROM finance_source_accounts WHERE batch_id=?",batch))bindings.put(binding.get("source_key").toString(),binding);
        var accounts=new HashMap<String,Map<String,Object>>();for(var account:rows("SELECT * FROM finance_accounts"))accounts.put(account.get("id").toString(),account);
        int assigned=0,eligible=0;var items=new ArrayList<Map<String,Object>>();
        for(Source source:sourceMap.values()){
            var binding=bindings.get(source.key());var account=binding==null||binding.get("account_id")==null?null:accounts.get(binding.get("account_id").toString());
            boolean hasAccount=binding!=null&&binding.get("account_id")!=null;
            boolean usable=account!=null&&Boolean.TRUE.equals(account.get("active"))&&"self".equals(account.get("owner"))&&source.platform().equals(account.get("platform"));
            if(hasAccount)assigned++;if(usable)eligible++;
            var item=new LinkedHashMap<String,Object>();item.put("source_key",source.key());item.put("platform",source.platform());item.put("file",source.file());item.put("sheet",source.sheet());item.put("observation_count",source.observations());item.put("group_count",source.groups());item.put("binding",binding);item.put("account",account);item.put("eligible",usable);items.add(item);
        }
        return Map.of("items",items,"summary",Map.of("total",items.size(),"assigned",assigned,"eligible",eligible,"unassigned",items.size()-assigned,"ineligible",assigned-eligible));
    }
    @PutMapping("/source-accounts") Map<String,Object> bind(@Valid @RequestBody BindingInput input,@RequestHeader(value="Idempotency-Key",required=false) String key,@RequestHeader(value="If-Match",required=false) String revision){
        return commands.execute(key,"finance.source-account/"+input.batch_id()+"/"+input.source_key(),input,revision,()->{
            var source=sources(input.batch_id()).get(input.source_key());if(source==null)throw new ApiException(400,"INVALID_SOURCE","该批次不存在此账单来源。");
            if(input.account_id()!=null){var candidates=rows("SELECT * FROM finance_accounts WHERE id=?",input.account_id());if(candidates.isEmpty())throw new ApiException(400,"INVALID_ACCOUNT","账户不存在。");var account=candidates.get(0);
                if(!Boolean.TRUE.equals(account.get("active")))throw new ApiException(409,"ACCOUNT_INACTIVE","账户已停用，不能新增来源绑定。");
                if(!source.platform().equals(account.get("platform")))throw new ApiException(400,"ACCOUNT_PLATFORM_MISMATCH","账户平台与账单来源不一致。");}
            var existing=rows("SELECT * FROM finance_source_accounts WHERE batch_id=? AND source_key=?",input.batch_id(),input.source_key());UUID target;
            if(existing.isEmpty()){
                if(revision==null)throw new ApiException(428,"PRECONDITION_REQUIRED","需要绑定记录版本。");
                if(!"\"0\"".equals(revision))throw new ApiException(412,"REVISION_MISMATCH","绑定记录已变化，请重新读取。");
                target=UUID.randomUUID();db.update("INSERT INTO finance_source_accounts(id,batch_id,source_key,account_id) VALUES(?,?,?,?)",target,input.batch_id(),input.source_key(),input.account_id());
            }else{
                target=UUID.fromString(existing.get(0).get("id").toString());
                if("\"0\"".equals(revision))throw new ApiException(412,"REVISION_MISMATCH","绑定记录已创建，请重新读取。",Map.of("current",existing.get(0)));
                commands.expect(revision,existing.get(0));db.update("UPDATE finance_source_accounts SET account_id=?,revision=revision+1,updated_at=now() WHERE id=?",input.account_id(),target);
            }
            return commands.record("finance_source_account",commands.one("SELECT * FROM finance_source_accounts WHERE id=?",target),existing.isEmpty()?"created":"updated",key);
        });
    }
    @PostMapping("/source-accounts/bulk") Map<String,Object> bindBulk(@Valid @RequestBody BulkBindingInput input,
        @RequestHeader(value="Idempotency-Key",required=false) String key){
        return commands.execute(key,"finance.source-account/bulk",input,null,()->{
            var accountRows=rows("SELECT * FROM finance_accounts WHERE id=?",input.account_id());
            if(accountRows.isEmpty())throw new ApiException(400,"INVALID_ACCOUNT","账户不存在。");
            var account=accountRows.get(0);
            if(!Boolean.TRUE.equals(account.get("active")))throw new ApiException(409,"ACCOUNT_INACTIVE","账户已停用，不能新增来源绑定。");
            var sourceMap=sources(input.batch_id());
            var selected=new HashSet<String>();
            var existingByKey=new LinkedHashMap<String,Map<String,Object>>();
            for(var item:input.items()){
                if(!selected.add(item.source_key()))throw new ApiException(400,"DUPLICATE_SOURCE","一次提交中有重复的账单来源。");
                var source=sourceMap.get(item.source_key());
                if(source==null)throw new ApiException(400,"INVALID_SOURCE","该批次不存在此账单来源。");
                if(!source.platform().equals(account.get("platform")))throw new ApiException(400,"ACCOUNT_PLATFORM_MISMATCH","账户平台与账单来源不一致。");
                var existing=rows("SELECT * FROM finance_source_accounts WHERE batch_id=? AND source_key=?",input.batch_id(),item.source_key());
                if(existing.isEmpty()){
                    if(item.revision()!=0)throw new ApiException(412,"REVISION_MISMATCH","绑定记录已变化，请重新读取。");
                }else{
                    var current=existing.get(0);
                    if(current.get("account_id")!=null)throw new ApiException(409,"SOURCE_ASSIGNED","账单来源已有账户归属，请逐条修改。");
                    if(item.revision()!=((Number)current.get("revision")).longValue())
                        throw new ApiException(412,"REVISION_MISMATCH","绑定记录已变化，请重新读取。",Map.of("current",current));
                    existingByKey.put(item.source_key(),current);
                }
            }
            var saved=new ArrayList<Map<String,Object>>();
            for(var item:input.items()){
                var existing=existingByKey.get(item.source_key());
                UUID target;
                if(existing==null){
                    target=UUID.randomUUID();
                    db.update("INSERT INTO finance_source_accounts(id,batch_id,source_key,account_id) VALUES(?,?,?,?)",target,input.batch_id(),item.source_key(),input.account_id());
                }else{
                    target=UUID.fromString(existing.get("id").toString());
                    db.update("UPDATE finance_source_accounts SET account_id=?,revision=revision+1,updated_at=now() WHERE id=?",input.account_id(),target);
                }
                var binding=commands.one("SELECT * FROM finance_source_accounts WHERE id=?",target);
                commands.record("finance_source_account",binding,existing==null?"created":"updated",key);
                saved.add(binding);
            }
            var result=new LinkedHashMap<String,Object>();
            result.put("count",saved.size());result.put("items",saved);
            return result;
        });
    }
}
