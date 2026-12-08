package cn.djlife.platform;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read-only search over persisted, current records. All searchable fields are fixed SQL, never user SQL. */
@RestController
@RequestMapping("/api/v1/search")
public class GlobalSearchController {
    private record Source(String type, String label, String table, String title, String body,
                          String day, String where, String order, String extra) {}

    private static final List<Source> SOURCES=List.of(
        new Source("capture","随手记","captures c","left(c.content,80)","c.content",
            "coalesce(c.occurred_on,(c.created_at AT TIME ZONE 'Asia/Shanghai')::date)",
            "c.deleted_at IS NULL","c.created_at DESC,c.id DESC",""),
        new Source("journal","日记","journals j","concat(to_char(j.journal_date,'YYYY-MM-DD'),' 日记')","j.body",
            "j.journal_date","j.deleted_at IS NULL","j.journal_date DESC,j.id DESC",""),
        new Source("event","事项","daily_events e","e.title","e.body",
            "e.event_date","e.deleted_at IS NULL","e.event_date DESC,e.created_at DESC,e.id DESC","e.category"),
        new Source("project","项目","projects p","p.title","p.description",
            "(p.created_at AT TIME ZONE 'Asia/Shanghai')::date","p.status<>'archived'","p.updated_at DESC,p.id DESC","p.status"),
        new Source("task","任务","tasks t","t.title","t.notes",
            "t.planned_date","true","t.updated_at DESC,t.id DESC","t.status"),
        new Source("collection","物品与足迹","collections c","c.title","c.notes",
            "c.occurred_on","c.deleted_at IS NULL","c.updated_at DESC,c.id DESC","c.kind"),
        new Source("source","资料文件","source_documents s","s.title","s.body",
            "s.document_date","s.present=true","s.document_date DESC NULLS LAST,s.id DESC","s.relative_path"),
        new Source("memory","记忆","memory_items m","left(m.claim,80)","m.claim",
            "(m.created_at AT TIME ZONE 'Asia/Shanghai')::date","m.status='active'","m.updated_at DESC,m.id DESC","m.kind"),
        new Source("finance","已整理流水","finance_ledger_events f","f.title","f.category",
            "f.event_date","f.active=true","f.event_date DESC,f.id DESC","f.kind")
    );

    private final JdbcTemplate db;
    public GlobalSearchController(JdbcTemplate db){this.db=db;}

    @GetMapping @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> search(@RequestParam(defaultValue="") String q,
                                     @RequestParam(defaultValue="0") int offset){
        String query=q.strip();
        if(query.length()>200)throw new ApiException(400,"INVALID_REQUEST","搜索词不能超过 200 字符。");
        if(offset<0 || offset>1000)throw new ApiException(400,"INVALID_REQUEST","分页位置应在 0 至 1000 之间。");
        var result=new ArrayList<Map<String,Object>>();
        if(query.isEmpty())return Map.of("q",query,"offset",offset,"groups",result);
        for(Source source:SOURCES){
            String searchable="coalesce("+source.title()+",'')||' '||coalesce("+source.body()+",'')"+
                (source.extra().isEmpty()?"":"||' '||coalesce("+source.extra()+",'')");
            String predicate=source.where()+" AND position(lower(?) in lower("+searchable+"))>0";
            String from=" FROM "+source.table()+" WHERE "+predicate;
            Long total=db.queryForObject("SELECT count(*)"+from,Long.class,query);
            String sql="SELECT id,"+source.title()+" AS title,"+
                "substring("+source.body()+" from greatest(position(lower(?) in lower("+searchable+"))-40,1) for 160) AS excerpt,"+
                source.day()+" AS date"+
                (source.type().equals("finance")?",f.group_id,f.batch_id,concat(CASE f.kind WHEN 'expense' THEN '支出' WHEN 'refund' THEN '退款' WHEN 'own_transfer' THEN '本人账户互转' ELSE '重复流水' END,' · ',f.category,' · ',f.amount) AS detail":
                    source.type().equals("collection")?",concat('金额：',coalesce(c.amount::text,'未记录'),'；备注：',c.notes) AS detail":"")+
                from+" ORDER BY "+source.order()+" LIMIT 20 OFFSET ?";
            var items=db.queryForList(sql,query,query,offset).stream().map(CommandBus::normalize).toList();
            var group=new LinkedHashMap<String,Object>();
            group.put("type",source.type());group.put("label",source.label());group.put("total",total);
            group.put("truncated",total!=null && offset+items.size()<total);group.put("items",items);
            result.add(group);
        }
        return Map.of("q",query,"offset",offset,"groups",result);
    }
}
