package cn.djlife.platform;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.time.LocalDate;
import java.util.*;

/** Links express context only; they never move or sum money facts. */
@Service
public class RecordLinkService {
    private final JdbcTemplate db;
    private final CommandBus commands;
    public RecordLinkService(JdbcTemplate db,CommandBus commands) { this.db=db;this.commands=commands; }
    public static void checkType(String type) {
        if(!Set.of("event","finance_manual_record").contains(Objects.toString(type,"")))
            throw new ApiException(400,"INVALID_RECORD_LINK","这里只支持每日事件与手工财务记录的同一经历关联。");
    }
    private List<Map<String,Object>> rows(String sql,Object... args) {
        return db.queryForList(sql,args).stream().map(CommandBus::normalize).toList();
    }
    public Map<String,Object> item(UUID id) { return commands.one("SELECT * FROM record_links WHERE id=?",id); }
    public void requireActive(String type,UUID id) {
        checkType(type);
        if(id==null)throw new ApiException(400,"INVALID_RECORD_LINK","请选择两条有效记录。");
        String table=type.equals("event")?"daily_events":"finance_manual_records";
        if(rows("SELECT id FROM "+table+" WHERE id=? AND deleted_at IS NULL",id).isEmpty())
            throw new ApiException(409,"RECORD_UNAVAILABLE","关联对象不存在或已在回收站，请重新选择。");
    }
    public List<Map<String,Object>> list(String type,UUID id) {
        checkType(type);
        String target=type.equals("event")?"f":"e";
        String targetType=type.equals("event")?"finance_manual_record":"event";
        String extras=type.equals("event")?"NULL::text AS target_status,f.amount AS target_amount,f.kind AS target_kind,f.note AS target_note":"e.status AS target_status,NULL::numeric AS target_amount,NULL::text AS target_kind,e.body AS target_note";
        return rows("SELECT l.id,l.revision,l.left_type,l.left_id,l.right_type,l.right_id,'"+targetType+"' AS target_type,"+
            target+".id AS target_id,"+target+".title AS target_title,"+target+".event_date AS target_date,("+target+".id IS NOT NULL AND "+target+".deleted_at IS NULL) AS target_available,"+extras+
            " FROM record_links l LEFT JOIN daily_events e ON e.id=l.left_id LEFT JOIN finance_manual_records f ON f.id=l.right_id WHERE l.deleted_at IS NULL AND l."+
            (type.equals("event")?"left_id":"right_id")+"=? ORDER BY "+target+".event_date DESC,l.id",id);
    }
    public List<Map<String,Object>> options(String type,String q,int limit) {
        checkType(type);
        if(q==null || q.length()>100 || limit<1 || limit>50)throw new ApiException(400,"INVALID_REQUEST","搜索最多 100 字符，候选数量应为 1 至 50。");
        String table=type.equals("event")?"daily_events":"finance_manual_records";
        String fields=type.equals("event")?"id,title,event_date,status,body AS note":"id,title,event_date,amount,kind,note";
        return rows("SELECT "+fields+" FROM "+table+" WHERE deleted_at IS NULL AND position(lower(?) in lower(title))>0 ORDER BY event_date DESC,id LIMIT ?",q,limit);
    }
    /** Active links remain inspectable when an endpoint was trashed; unavailable endpoints are not facts. */
    public List<Map<String,Object>> dayRelations(LocalDate day) {
        var found=rows("SELECT l.id,l.revision,l.relation_type,l.left_type,l.left_id,l.right_type,l.right_id,e.title AS event_title,e.event_date,e.revision AS event_revision,e.status AS event_status,(e.deleted_at IS NULL) AS event_available,f.title AS finance_title,f.event_date AS finance_date,(f.deleted_at IS NULL) AS finance_available,f.revision AS finance_revision,f.amount AS finance_amount,f.kind AS finance_kind FROM record_links l JOIN daily_events e ON e.id=l.left_id JOIN finance_manual_records f ON f.id=l.right_id WHERE l.deleted_at IS NULL AND (e.event_date=? OR f.event_date=?) ORDER BY l.id",day,day);
        for(var item:found) {
            String money;
            if(Boolean.TRUE.equals(item.get("finance_available"))) {
                money="实际手工金额 "+item.get("finance_amount")+"；类型 "+item.get("finance_kind");
            } else {
                money="已失效，不是有效金额事实";
                item.put("finance_amount",null);item.put("finance_kind",null);
            }
            item.put("title","同一经历关联");
            item.put("text",money+"；手工财务版本 "+item.get("finance_revision")+"；事件状态 "+item.get("event_status")+"；event:"+item.get("left_id")+"@"+item.get("event_revision")+"（"+item.get("event_title")+"；日期 "+item.get("event_date")+"；可用 "+item.get("event_available")+
                "）与 finance_manual_record:"+item.get("right_id")+"@"+item.get("finance_revision")+"（"+item.get("finance_title")+"；日期 "+item.get("finance_date")+"；可用 "+item.get("finance_available")+
                "）由用户关联为同一经历；只提供语境，不新增财务事实或金额汇总。已删除对象不得当作有效事实。");
        }
        return found;
    }
    public void enrichEvents(List<Map<String,Object>> events) {
        var ids=new LinkedHashSet<UUID>();
        for(var item:events) {
            UUID id=UUID.fromString(item.get("id").toString());
            ids.add(id);
            item.put("related_manual_finance",new ArrayList<Map<String,Object>>());
        }
        if(ids.isEmpty())return;
        String placeholders=String.join(",",Collections.nCopies(ids.size(),"?"));
        var related=rows("SELECT l.left_id AS event_id,l.id AS link_id,l.revision AS link_revision,l.relation_type,f.id,f.revision,f.title,f.event_date,f.kind,f.amount,f.category,f.note FROM record_links l JOIN finance_manual_records f ON f.id=l.right_id WHERE l.deleted_at IS NULL AND l.left_id IN ("+placeholders+") AND f.deleted_at IS NULL ORDER BY f.event_date DESC,l.id",ids.toArray());
        var byEvent=new HashMap<UUID,List<Map<String,Object>>>();
        for(var row:related) {
            UUID eventId=UUID.fromString(row.remove("event_id").toString());
            byEvent.computeIfAbsent(eventId,ignored->new ArrayList<>()).add(row);
        }
        for(var item:events)item.put("related_manual_finance",byEvent.getOrDefault(UUID.fromString(item.get("id").toString()),List.of()));
    }
}
