package cn.djlife.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.time.LocalDate;
import java.util.*;

/** Resolves document references into original facts; never stores fact copies. */
@Service
public class EditorReferences {
    public record Target(String type,String id) {}
    public record Prepared(JsonNode doc,List<Map<String,Object>> receipts) {}
    private static final Set<String> TYPES=Set.of("finance_manual_record","finance_ledger_event","collection","project","task","steam","manictime_app");
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final ComposedFacts facts;
    public EditorReferences(JdbcTemplate db,ObjectMapper json,ComposedFacts facts) { this.db=db;this.json=json;this.facts=facts; }

    public Prepared prepare(JsonNode input,JsonNode operations,JsonNode previous,LocalDate defaultDate,String key) {
        JsonNode doc=input==null || input.isNull()?null:input.deepCopy();
        var nodes=references(doc);
        var old=references(previous);
        Map<UUID,JsonNode> requested=new LinkedHashMap<>();
        if(operations!=null && !operations.isNull()) {
            if(!operations.isArray() || operations.size()>100) throw invalid("一次最多保存100组结构引用。");
            for(JsonNode op:operations) {
                fields(op,Set.of("ref_id","finance","collection"));
                UUID ref=uuid(op.path("ref_id"));
                if(requested.putIfAbsent(ref,op)!=null || !nodes.containsKey(ref)) throw invalid("引用操作重复或已从正文移除。");
                if(!op.hasNonNull("finance") && !op.hasNonNull("collection")) throw invalid("请填写引用的收支或物品。");
            }
        }
        List<Map<String,Object>> receipts=new ArrayList<>();
        for(var entry:nodes.entrySet()) {
            UUID ref=entry.getKey(); List<JsonNode> occurrences=entry.getValue();
            JsonNode attrs=occurrences.get(0).path("attrs");
            String label=label(attrs);
            List<Target> supplied=targets(attrs.get("targets"),true);
            for(JsonNode occurrence:occurrences) {
                if(!label.equals(label(occurrence.path("attrs"))) || !supplied.equals(targets(occurrence.path("attrs").get("targets"),true))) throw invalid("同一引用的副本内容不同，请先同步修改。");
            }
            JsonNode op=requested.get(ref);
            List<Target> resolved=new ArrayList<>();
            if(op!=null) {
                List<JsonNode> prior=old.get(ref);
                List<Target> priorTargets=prior==null?List.of():targets(prior.get(0).path("attrs").get("targets"),false);
                for(Target target:supplied) if(Set.of("project","task","steam","manictime_app").contains(target.type())) { if(!priorTargets.contains(target))requireAvailable(target);resolved.add(target); }
                JsonNode collection=op.get("collection"),finance=op.get("finance");
                UUID collectionId=null;
                if(collection!=null && !collection.isNull()) {
                    String mode=mode(collection);
                    if(mode.equals("create")) {
                        fields(collection,Set.of("mode","input"));
                        fields(collection.path("input"),Set.of("title","kind","notes","occurred_on"));
                        var item=facts.collection(convert(collection.path("input"),ComposedFacts.CollectionInput.class),defaultDate,null,key);
                        collectionId=UUID.fromString(item.get("id").toString());
                    } else {
                        fields(collection,Set.of("mode","target_id"));
                        collectionId=uuid(collection.path("target_id"));
                        requireAvailable(new Target("collection",collectionId.toString()));
                    }
                    resolved.add(new Target("collection",collectionId.toString()));
                }
                if(finance!=null && !finance.isNull()) {
                    String mode=mode(finance);
                    if(mode.equals("create")) {
                        fields(finance,Set.of("mode","input"));
                        fields(finance.path("input"),Set.of("event_date","title","kind","amount","category","note","account_id"));
                        var item=facts.finance(convert(finance.path("input"),ComposedFacts.FinanceInput.class),collectionId,key);
                        resolved.add(new Target("finance_manual_record",item.get("id").toString()));
                    } else {
                        fields(finance,Set.of("mode","target_type","target_id"));
                        String type=finance.path("target_type").asText();
                        if(!Set.of("finance_manual_record","finance_ledger_event").contains(type)) throw invalid("已有收支的类型无效。");
                        Target target=new Target(type,uuid(finance.path("target_id")).toString());
                        requireAvailable(target);resolved.add(target);
                    }
                }
                // A resolved draft must not smuggle a different final identity.
                List<Target> suppliedCreated=supplied.stream().filter(target->!Set.of("project","task","steam","manictime_app").contains(target.type())).toList();
                List<Target> resolvedCreated=resolved.stream().filter(target->!Set.of("project","task","steam","manictime_app").contains(target.type())).toList();
                if(!suppliedCreated.isEmpty() && !sameTargets(suppliedCreated,resolvedCreated)) throw invalid("正文引用与提交操作不一致。");
            } else {
                if(supplied.isEmpty()) throw invalid("正文中有尚未填写的结构引用。");
                resolved.addAll(supplied);
                List<JsonNode> prior=old.get(ref);
                boolean retained=prior!=null && sameTargets(targets(prior.get(0).path("attrs").get("targets"),false),resolved);
                if(!retained) for(Target target:resolved) requireAvailable(target);
            }
            for(JsonNode node:occurrences) ((ObjectNode)node.path("attrs")).set("targets",json.valueToTree(resolved));
            receipts.add(receipt(ref,label,resolved));
        }
        return new Prepared(doc,receipts);
    }
    public List<Map<String,Object>> resolve(JsonNode input) {
        fields(input,Set.of("references"));
        JsonNode requested=input.path("references");
        if(!requested.isArray() || requested.size()>100) throw invalid("一次最多读取100组引用。");
        List<Map<String,Object>> result=new ArrayList<>();
        for(JsonNode ref:requested) {
            fields(ref,Set.of("ref_id","targets"));
            result.add(receipt(uuid(ref.path("ref_id")),"",targets(ref.get("targets"),false)));
        }
        return result;
    }
    public Map<String,Object> options(String type,String q,LocalDate date,LocalDate from,LocalDate to,java.math.BigDecimal minAmount,java.math.BigDecimal maxAmount,String category,String source,int offset,String kind,String account) {
        if(!"finance".equals(type))checkType(type);
        if(q==null || q.length()>100 || offset<0) throw invalid("搜索内容最多100字符，分页位置不能为负数。");
        if(date!=null&&(from!=null||to!=null)||from!=null&&to!=null&&from.isAfter(to))throw invalid("日期筛选范围无效。");
        boolean finance=Set.of("finance","finance_manual_record","finance_ledger_event").contains(type);
        if((minAmount!=null&&minAmount.signum()<0)||(maxAmount!=null&&maxAmount.signum()<0)||minAmount!=null&&maxAmount!=null&&minAmount.compareTo(maxAmount)>0)throw invalid("金额筛选范围无效。");
        if(!finance&&(minAmount!=null||maxAmount!=null||category!=null||source!=null))throw invalid("该素材类型不支持财务筛选。");
        if(source!=null&&(!Set.of("manual","ledger").contains(source)||type.equals("finance_manual_record")&&!source.equals("manual")||type.equals("finance_ledger_event")&&!source.equals("ledger")))throw invalid("财务来源筛选与素材类型不一致。");
        if(kind!=null && (!type.equals("collection") || !Set.of("game","non_game").contains(kind)))throw invalid("素材类型筛选无效。");
        if(account!=null && (!type.equals("steam") || !Set.of("zijiang666","bigorange").contains(account)))throw invalid("Steam 账号筛选无效。");
        if(finance)return financeOptions(type,q,date,from,to,minAmount,maxAmount,category,source,offset);
        if(type.equals("manictime_app"))return manicTimeOptions(q,date,from,to,offset);
        String sql;List<Object> args=new ArrayList<>();
        if(type.equals("steam")) {
            sql="WITH latest AS (SELECT DISTINCT ON(account_name) id,account_name,observed_at FROM steam_local_snapshots WHERE account_name IN ('zijiang666','bigorange')"+(account==null?"":" AND account_name=?")+" ORDER BY account_name,id DESC) "+
                "SELECT s.id::text||':'||g.appid::text AS id,g.name AS title,g.name,s.account_name AS account,g.appid,g.installed,g.playtime_forever_minutes AS cumulative_minutes,"+
                "to_char(g.last_played_at AT TIME ZONE 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') AS last_played_at,to_char(s.observed_at AT TIME ZONE 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') AS observed_at,"+
                "'snapshot_observed' AS date_basis,'Steam本机快照' AS source_label,true AS available FROM latest s JOIN steam_local_games g ON g.snapshot_id=s.id WHERE position(lower(?) in lower(g.name))>0"+(date==null?"":" AND (s.observed_at AT TIME ZONE 'Asia/Shanghai')::date=?")+" ORDER BY s.observed_at DESC,s.account_name,g.name,g.appid LIMIT 26 OFFSET ?";
            if(account!=null)args.add(account);args.add(q);
        } else if(type.equals("collection")) { args.add(q);sql="SELECT c.id,c.title,c.occurred_on AS date,'occurred' AS date_basis,c.kind,c.amount,left(c.notes,240) AS notes_summary,left(c.notes,240) AS summary,c.revision,"+
            "(SELECT '/api/v1/collections/'||c.id||'/images/'||i.id||'/content' FROM collection_images i WHERE i.collection_id=c.id AND i.deleted_at IS NULL ORDER BY i.created_at,i.id LIMIT 1) AS image_url,true AS available FROM collections c WHERE c.deleted_at IS NULL AND position(lower(?) in lower(concat_ws(' ',c.title,c.notes)))>0"+(date==null?"":" AND c.occurred_on=?")+(kind==null?"":kind.equals("game")?" AND c.kind='game'":" AND c.kind<>'game'")+" ORDER BY c.occurred_on DESC NULLS LAST,c.id LIMIT 26 OFFSET ?";
        } else if(type.equals("project")) { args.add(q);sql="SELECT id,title,left(description,240) AS summary,status,revision,created_at::date AS date,'created' AS date_basis,true AS available FROM projects WHERE status<>'archived' AND position(lower(?) in lower(concat_ws(' ',title,description)))>0"+(date==null?"":" AND created_at::date=?")+" ORDER BY created_at DESC,id LIMIT 26 OFFSET ?";
        } else { args.add(q);sql="SELECT t.id,t.title,left(t.notes,240) AS summary,t.status,coalesce(t.completed_at::date,t.planned_date) AS date,CASE WHEN t.completed_at IS NOT NULL THEN 'completed' WHEN t.planned_date IS NOT NULL THEN 'planned' END AS date_basis,t.revision,t.project_id,p.title AS project_title,true AS available FROM tasks t LEFT JOIN projects p ON p.id=t.project_id WHERE (p.id IS NULL OR p.status<>'archived') AND position(lower(?) in lower(concat_ws(' ',t.title,t.notes,p.title)))>0"+(date==null?"":" AND coalesce(t.completed_at::date,t.planned_date)=?")+" ORDER BY coalesce(t.completed_at::date,t.planned_date) DESC NULLS LAST,t.id LIMIT 26 OFFSET ?"; }
        if(date!=null)args.add(date);args.add(offset);
        var rows=db.queryForList(sql,args.toArray());boolean more=rows.size()>25;if(more)rows=rows.subList(0,25);
        return Map.of("items",rows.stream().map(CommandBus::normalize).toList(),"offset",offset,"has_more",more);
    }
    private Map<String,Object> financeOptions(String type,String q,LocalDate date,LocalDate from,LocalDate to,java.math.BigDecimal min,java.math.BigDecimal max,String category,String source,int offset){
        String union="WITH finance AS ("+
            "SELECT m.id,'finance_manual_record'::text AS target_type,m.title,m.title AS merchant,m.event_date AS date,'event'::text AS date_basis,m.kind,m.amount,m.category,m.note,left(m.note,240) AS summary,'手动记录'::text AS source_label,'manual'::text AS source,NULL::text AS origin,NULL::text AS platform,NULL::uuid AS batch_id,m.revision,true AS available FROM finance_manual_records m WHERE m.deleted_at IS NULL "+
            "UNION ALL SELECT e.id,'finance_ledger_event'::text AS target_type,e.title,e.title AS merchant,e.event_date AS date,'event'::text AS date_basis,e.kind,e.amount,e.category,''::text AS note,''::text AS summary,'已整理账单'::text AS source_label,'ledger'::text AS source,e.origin,g.platform,e.batch_id,e.revision,true AS available FROM finance_ledger_events e JOIN finance_groups g ON g.id=e.group_id WHERE e.active=true)";
        var args=new ArrayList<Object>();String where=" WHERE position(lower(?) in lower(concat_ws(' ',title,category,note,source_label,origin,platform)))>0";args.add(q);
        String selectedSource=type.equals("finance_manual_record")?"manual":type.equals("finance_ledger_event")?"ledger":source;
        if(selectedSource!=null){where+=" AND source=?";args.add(selectedSource);}
        if(date!=null){where+=" AND date=?";args.add(date);}else{if(from!=null){where+=" AND date>=?";args.add(from);}if(to!=null){where+=" AND date<=?";args.add(to);}}
        if(min!=null){where+=" AND amount>=?";args.add(min);}if(max!=null){where+=" AND amount<=?";args.add(max);}if(category!=null&&!category.isBlank()){where+=" AND lower(category)=lower(?)";args.add(category);}
        long total=db.queryForObject(union+" SELECT count(*) FROM finance"+where,Long.class,args.toArray());var pageArgs=new ArrayList<>(args);pageArgs.add(25);pageArgs.add(offset);var items=db.queryForList(union+" SELECT * FROM finance"+where+" ORDER BY date DESC,id,target_type LIMIT ? OFFSET ?",pageArgs.toArray()).stream().map(CommandBus::normalize).toList();return page(items,offset,total);
    }
    private Map<String,Object> manicTimeOptions(String q,LocalDate date,LocalDate from,LocalDate to,int offset){var args=new ArrayList<Object>();String where=" WHERE position(lower(?) in lower(title))>0";args.add(q);if(date!=null){where+=" AND activity_date=?";args.add(date);}else{if(from!=null){where+=" AND activity_date>=?";args.add(from);}if(to!=null){where+=" AND activity_date<=?";args.add(to);}}long total=db.queryForObject("SELECT count(*) FROM manictime_app_days"+where,Long.class,args.toArray());var pageArgs=new ArrayList<>(args);pageArgs.add(25);pageArgs.add(offset);var items=db.queryForList("SELECT id,title,title AS name,activity_date AS date,'observation_day' AS date_basis,common_id,seconds,total_day_seconds,source_id,source_version,version AS revision,'ManicTime前台观测' AS source_label,body AS note,true AS available FROM manictime_app_days"+where+" ORDER BY activity_date DESC,seconds DESC,title,common_id LIMIT ? OFFSET ?",pageArgs.toArray()).stream().map(CommandBus::normalize).toList();return page(items,offset,total);}
    private static Map<String,Object> page(List<Map<String,Object>> items,int offset,long total){long pages=(total+24)/25;return Map.of("items",items,"offset",offset,"limit",25,"total",total,"page",offset/25+1,"page_count",pages,"has_more",offset+items.size()<total);}
    public void index(String recordType,UUID recordId,JsonNode doc) {
        db.update("DELETE FROM editor_record_links WHERE record_type=? AND record_id=?",recordType,recordId);
        for(var ref:references(doc).entrySet()) for(Target target:targets(ref.getValue().get(0).path("attrs").get("targets"),false))
            db.update("INSERT INTO editor_record_links(record_type,record_id,reference_id,target_type,target_id) VALUES(?,?,?,?,?)",recordType,recordId,ref.getKey(),target.type(),target.id());
    }
    public static List<Target> targets(JsonNode value,boolean draft) {
        if(value==null || value.isNull()) { if(draft)return List.of();throw invalid("引用目标不能为空。"); }
        if(!value.isArray() || value.size()>6 || !draft && value.isEmpty()) throw invalid("一组引用最多包含六个正式目标。");
        List<Target> result=new ArrayList<>(); boolean money=false,collection=false,project=false,task=false,steam=false,manic=false;
        for(JsonNode node:value) {
            fields(node,Set.of("type","id"));String type=node.path("type").asText();checkType(type);
            if(type.equals("collection")) { if(collection)throw invalid("一组引用只能包含一个物品。");collection=true; }
            else if(type.equals("project")) { if(project)throw invalid("一组引用只能包含一个项目。");project=true; }
            else if(type.equals("task")) { if(task)throw invalid("一组引用只能包含一个任务。");task=true; }
            else if(type.equals("steam")) { if(steam)throw invalid("一组引用只能包含一个 Steam 游戏。");steam=true; }
            else if(type.equals("manictime_app")) { if(manic)throw invalid("一组引用只能包含一个 ManicTime 软件观测。");manic=true; }
            else { if(money)throw invalid("一组引用只能包含一笔收支。");money=true; }
            result.add(new Target(type,targetId(type,node.path("id"))));
        }
        return result;
    }
    public static UUID uuid(JsonNode value) {
        try { if(value==null || !value.isTextual())throw new IllegalArgumentException();UUID id=UUID.fromString(value.asText());if(!id.toString().equalsIgnoreCase(value.asText()))throw new IllegalArgumentException();return id; }
        catch(Exception e) { throw invalid("引用编号格式无效。"); }
    }
    private static String targetId(String type,JsonNode value) {
        if(type.equals("manictime_app")){if(value==null||!value.isTextual()||!value.asText().matches("\\d{4}-\\d{2}-\\d{2}:[1-9][0-9]*"))throw invalid("ManicTime 引用编号格式无效。");try{String[] parts=value.asText().split(":",-1);LocalDate.parse(parts[0]);int id=Integer.parseInt(parts[1]);if(id<=0)throw new IllegalArgumentException();return value.asText();}catch(Exception e){throw invalid("ManicTime 引用编号格式无效。");}}
        if(!type.equals("steam"))return uuid(value).toString();
        try { if(value==null||!value.isTextual()||!value.asText().matches("[1-9][0-9]*:[1-9][0-9]*"))throw new IllegalArgumentException();String[] parts=value.asText().split(":",-1);long snapshot=Long.parseLong(parts[0]);int appid=Integer.parseInt(parts[1]);if(snapshot<=0||appid<=0||!(snapshot+":"+appid).equals(value.asText()))throw new IllegalArgumentException();return value.asText(); }
        catch(Exception e){throw invalid("Steam 引用编号格式无效。");}
    }
    public static String label(JsonNode attrs) {
        JsonNode value=attrs.get("label");
        if(value==null || !value.isTextual() || value.asText().isBlank() || value.asText().length()>160 || value.asText().codePoints().anyMatch(Character::isISOControl)) throw invalid("引用标签应为1至160个可读字符。");
        return value.asText();
    }
    private static Map<UUID,List<JsonNode>> references(JsonNode doc) {
        Map<UUID,List<JsonNode>> result=new LinkedHashMap<>();
        if(doc!=null && !doc.isNull()) {
            if(doc.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>2000000) throw invalid("正文格式过大。");
            collect(doc,0,new int[]{0},result);
        }
        if(result.size()>100)throw invalid("一次最多保存100组结构引用。");
        return result;
    }
    private static void collect(JsonNode node,int depth,int[] count,Map<UUID,List<JsonNode>> result) {
        if(depth>40 || ++count[0]>30000 || !node.isObject()) throw invalid("正文结构无效。");
        if(node.path("type").asText().equals("lifeReference")) {
            fields(node.path("attrs"),Set.of("refId","label","targets"));
            UUID ref=uuid(node.path("attrs").path("refId"));label(node.path("attrs"));
            result.computeIfAbsent(ref,ignored->new ArrayList<>()).add(node);
        }
        if(node.has("content")) {
            if(!node.get("content").isArray())throw invalid("正文结构无效。");
            for(JsonNode child:node.get("content"))collect(child,depth+1,count,result);
        }
    }
    private Map<String,Object> receipt(UUID ref,String label,List<Target> targets) {
        List<Map<String,Object>> rendered=new ArrayList<>();
        for(Target target:targets) {
            Map<String,Object> item=load(target);
            var resolved=new LinkedHashMap<String,Object>();resolved.put("type",target.type());resolved.put("id",target.id());resolved.put("item",item);resolved.put("available",available(target.type(),item));rendered.add(resolved);
        }
        return new LinkedHashMap<>(Map.of("ref_id",ref.toString(),"label",label,"targets",rendered));
    }
    private void requireAvailable(Target target) {
        Map<String,Object> item=load(target);
        if(item==null || !available(target.type(),item))throw new ApiException(409,"REFERENCE_UNAVAILABLE","引用目标不存在或已不可用，请重新选择。");
    }
    private Map<String,Object> load(Target target) {
        if(target.type().equals("manictime_app")){var rows=db.queryForList("SELECT id,title,title AS name,activity_date AS date,'observation_day' AS date_basis,common_id,seconds,total_day_seconds,source_id,source_version,version AS revision,'ManicTime前台观测' AS source_label,body AS note FROM manictime_app_days WHERE id=?",target.id());return rows.isEmpty()?null:CommandBus.normalize(rows.get(0));}
        if(target.type().equals("steam")) { String[] id=target.id().split(":");var rows=db.queryForList("SELECT s.id::text||':'||g.appid::text AS id,g.name AS title,g.name,s.account_name AS account,g.appid,g.installed,g.playtime_forever_minutes AS cumulative_minutes,to_char(g.last_played_at AT TIME ZONE 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') AS last_played_at,to_char(s.observed_at AT TIME ZONE 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') AS observed_at,'snapshot_observed' AS date_basis,'Steam本机快照' AS source_label FROM steam_local_snapshots s JOIN steam_local_games g ON g.snapshot_id=s.id WHERE s.account_name IN ('zijiang666','bigorange') AND s.id=? AND g.appid=?",Long.parseLong(id[0]),Integer.parseInt(id[1]));return rows.isEmpty()?null:CommandBus.normalize(rows.get(0)); }
        String sql=target.type().equals("task")?"SELECT t.*,p.title AS project_title,p.status AS project_status FROM tasks t LEFT JOIN projects p ON p.id=t.project_id WHERE t.id=?":"SELECT * FROM "+table(target.type())+" WHERE id=?";
        var rows=db.queryForList(sql,UUID.fromString(target.id()));return rows.isEmpty()?null:CommandBus.normalize(rows.get(0));
    }
    private static boolean available(String type,Map<String,Object> item) { return item!=null && switch(type) { case "finance_ledger_event"->Boolean.TRUE.equals(item.get("active"));case "collection","finance_manual_record"->item.get("deleted_at")==null;case "project"->!"archived".equals(item.get("status"));case "task"->item.get("project_id")==null||!"archived".equals(item.get("project_status"));case "steam","manictime_app"->true;default->false; }; }
    private static String table(String type) { checkType(type);return switch(type) { case "collection"->"collections";case "finance_manual_record"->"finance_manual_records";case "finance_ledger_event"->"finance_ledger_events";case "project"->"projects";case "task"->"tasks";default->throw invalid("结构引用类型无效。"); }; }
    private static void checkType(String type) { if(!TYPES.contains(type))throw invalid("结构引用类型无效。"); }
    private static boolean sameTargets(List<Target> a,List<Target> b) { return new HashSet<>(a).equals(new HashSet<>(b)); }
    private static void fields(JsonNode node,Set<String> allowed) { if(node==null || !node.isObject())throw invalid("引用操作格式无效。");node.fieldNames().forEachRemaining(field->{if(!allowed.contains(field))throw invalid("引用包含未知字段。");}); }
    private static String mode(JsonNode node) { if(!node.isObject() || !Set.of("create","existing").contains(node.path("mode").asText()))throw invalid("请选择新建或引用已有记录。");return node.path("mode").asText(); }
    private <T>T convert(JsonNode node,Class<T> type) { try { if(!node.isObject())throw new IllegalArgumentException();return json.treeToValue(node,type); } catch(Exception e) { throw invalid("待保存事实的字段格式无效。"); } }
    private static ApiException invalid(String text) { return new ApiException(400,"INVALID_EDITOR_REFERENCE",text); }
}
