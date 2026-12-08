package cn.djlife.collection;

import cn.djlife.journal.DailyEventSource;
import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/collections/{id}/context")
public class CollectionContextController {
    private static final String FINANCE_MATCH = "f.collection_id=? OR EXISTS (" +
        "SELECT 1 FROM record_links l JOIN daily_events e ON e.id=l.left_id " +
        "WHERE l.right_id=f.id AND l.relation_type='same_experience' AND l.deleted_at IS NULL " +
        "AND e.deleted_at IS NULL AND e.collection_id=?)";
    private final JdbcTemplate db;

    public CollectionContextController(JdbcTemplate db) { this.db=db; }

    @GetMapping
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Map<String,Object> context(@PathVariable UUID id, @RequestParam String kind,
                                      @RequestParam(defaultValue="0") int offset,
                                      @RequestParam(defaultValue="20") int limit) {
        if (!"events".equals(kind) && !"finance".equals(kind))
            throw new ApiException(400,"INVALID_REQUEST","kind 应为 events 或 finance。");
        if (offset<0 || limit<1 || limit>50)
            throw new ApiException(400,"INVALID_REQUEST","offset 应不小于 0，limit 应为 1 至 50。");
        // A trashed collection remains readable so its surviving explicit context can be inspected.
        if (db.queryForList("SELECT id FROM collections WHERE id=?",id).isEmpty())
            throw new ApiException(404,"NOT_FOUND","没有找到这条记录。");

        int total;
        List<Map<String,Object>> items;
        if (kind.equals("events")) {
            total=db.queryForObject("SELECT count(*) FROM daily_events d WHERE d.collection_id=? AND d.deleted_at IS NULL",Integer.class,id);
            items=rows("SELECT "+DailyEventSource.FIELDS+DailyEventSource.FROM+
                " WHERE d.collection_id=? AND d.deleted_at IS NULL ORDER BY d.event_date DESC,d.id LIMIT ? OFFSET ?",id,limit,offset);
        } else {
            String where="f.deleted_at IS NULL AND ("+FINANCE_MATCH+")";
            total=db.queryForObject("SELECT count(*) FROM finance_manual_records f WHERE "+where,Integer.class,id,id);
            items=rows("SELECT f.id,f.event_date,f.title,f.kind,f.amount,f.category,f.note,f.collection_id,f.revision,"+
                "COALESCE(f.collection_id=?,false) AS directly_linked FROM finance_manual_records f WHERE "+where+
                " ORDER BY f.event_date DESC,f.id LIMIT ? OFFSET ?",id,id,id,limit,offset);
            enrichRelatedEvents(id,items);
        }
        return Map.of("kind",kind,"items",items,"total",total,"offset",offset,"limit",limit);
    }

    private List<Map<String,Object>> rows(String sql,Object... args) {
        return db.queryForList(sql,args).stream().map(CommandBus::normalize).toList();
    }

    private void enrichRelatedEvents(UUID collectionId,List<Map<String,Object>> finance) {
        if (finance.isEmpty()) return;
        var byFinance=new LinkedHashMap<UUID,List<Map<String,Object>>>();
        for (var item:finance) {
            UUID id=UUID.fromString(item.get("id").toString());
            var related=new ArrayList<Map<String,Object>>();
            byFinance.put(id,related);
            item.put("related_events",related);
        }
        String placeholders=String.join(",",java.util.Collections.nCopies(byFinance.size(),"?"));
        var args=new ArrayList<Object>();
        args.add(collectionId);
        args.addAll(byFinance.keySet());
        for (var row:rows("SELECT DISTINCT l.right_id AS finance_id,e.id,e.title,e.event_date FROM record_links l " +
            "JOIN daily_events e ON e.id=l.left_id WHERE e.collection_id=? AND e.deleted_at IS NULL " +
            "AND l.relation_type='same_experience' AND l.deleted_at IS NULL AND l.right_id IN ("+placeholders+") " +
            "ORDER BY e.event_date DESC,e.id",args.toArray())) {
            UUID financeId=UUID.fromString(row.remove("finance_id").toString());
            byFinance.get(financeId).add(row);
        }
    }
}
