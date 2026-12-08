package cn.djlife.memory;

import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Markdown documents derived from the canonical memory_items table.
 * There is no second store to reconcile: automatic memory, manual corrections,
 * retirement, and evidence changes are reflected on the next read or export.
 */
@Service
public class MemoryDocuments {
    public record File(String id, String name, String title, String kind, String status) {}
    public record Rendered(File file, int count, String markdown) {}
    private static final List<File> FILES=List.of(
        new File("all","全部认识.md","全部认识",null,"active"),
        new File("experience","经历与变化.md","经历与变化","experience","active"),
        new File("preference","习惯与偏好.md","习惯与偏好","preference","active"),
        new File("fact","事实与近况.md","事实与近况","fact","active"),
        new File("history","过去的认识.md","过去的认识",null,"retired")
    );

    private final JdbcTemplate db;
    public MemoryDocuments(JdbcTemplate db){this.db=db;}

    public List<File> files(){return FILES;}

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public List<Map<String,Object>> index(){
        var counts=new HashMap<String,Long>();
        for(var row:db.queryForList("SELECT status,kind,count(*) AS total FROM memory_items GROUP BY status,kind")){
            counts.put(row.get("status")+":"+row.get("kind"),((Number)row.get("total")).longValue());
        }
        var result=new ArrayList<Map<String,Object>>();
        for(var file:FILES){
            long count=0;
            for(var kind:List.of("fact","experience","preference"))
                if(file.kind()==null||file.kind().equals(kind))
                    count+=counts.getOrDefault(file.status()+":"+kind,0L);
            result.add(Map.of("id",file.id(),"title",file.title(),"file_name",file.name(),"count",count));
        }
        return result;
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Rendered render(String id){
        var file=FILES.stream().filter(entry->entry.id().equals(id)).findFirst()
            .orElseThrow(()->new ApiException(404,"MEMORY_DOCUMENT_NOT_FOUND","认识文档不存在。"));
        String where=" WHERE m.status=?"+(file.kind()==null?"":" AND m.kind=?");
        Object[] args=file.kind()==null?new Object[]{file.status()}:new Object[]{file.status(),file.kind()};
        var rows=db.queryForList("SELECT "+MemoryContextService.FIELDS+MemoryContextService.FROM+
            where+MemoryChronology.ORDER,args);
        var text=new StringBuilder("# ").append(file.title()).append("\n\n");
        for(var raw:rows){
            var item=CommandBus.normalize(raw);
            String claim=Objects.toString(item.get("claim"),"").strip();
            if(claim.isEmpty())continue;
            for(var line:claim.split("\\R",-1))text.append("> ").append(line).append('\n');
            text.append("\n");
            String source=item.get("source_type")+":"+item.get("source_id")+"@"+item.get("source_revision");
            text.append("来源：`").append(source).append("` · 认识：`memory:")
                .append(item.get("id")).append('@').append(item.get("revision")).append("`");
            if(item.get("observed_on")!=null)text.append(" · 记录日期：").append(item.get("observed_on"));
            if(!"current".equals(item.get("source_review_state")))
                text.append(" · 来源需复核");
            if("automatic".equals(item.get("origin")))text.append(" · 自动提炼");
            else if("manual".equals(item.get("origin")))text.append(" · 手动维护");
            else if("understanding_confirmed".equals(item.get("origin")))text.append(" · 已确认建议");
            if("inferred".equals(item.get("basis")))text.append(" · 归纳");
            text.append("\n\n---\n\n");
        }
        if(rows.isEmpty())text.append("暂无记录。\n");
        return new Rendered(file,rows.size(),text.toString());
    }
}
