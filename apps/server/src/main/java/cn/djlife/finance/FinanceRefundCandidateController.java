package cn.djlife.finance;

import cn.djlife.platform.CommandBus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/finance")
public class FinanceRefundCandidateController {
    private static final int LIMIT = 20;
    private final JdbcTemplate db;
    private final CommandBus commands;

    public FinanceRefundCandidateController(JdbcTemplate db, CommandBus commands) {
        this.db = db;
        this.commands = commands;
    }

    @GetMapping("/groups/{id}/refund-candidates")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String,Object> candidates(@PathVariable UUID id) {
        var source = commands.one("SELECT id,batch_id,platform,transaction_id,payload FROM finance_groups WHERE id=?", id);
        UUID batch = UUID.fromString(String.valueOf(source.get("batch_id")));
        String platform = source.get("platform").toString();
        List<?> sourceObservations = observations(source);
        String reason;
        var items = new ArrayList<Map<String,Object>>();
        int count = 0;
        if (!Boolean.TRUE.equals(FinanceRefundEvidence.of(sourceObservations).get("has_hint"))) {
            reason = "not_refund_hint";
        } else {
            Set<String> sourceOrders = merchantOrders(platform, sourceObservations);
            if (sourceOrders.isEmpty()) {
                reason = "no_merchant_order";
            } else {
                var rows = db.queryForList("SELECT id,batch_id,platform,transaction_id,last_time,direction,observation_count,payload "
                    + "FROM finance_groups WHERE batch_id=? AND platform=? AND direction='支出' AND id<>? AND transaction_id<>? "
                    + "ORDER BY last_time DESC,id", batch, platform, id, source.get("transaction_id"));
                for (var row : rows) {
                    List<?> observations = observations(row);
                    if (merchantOrders(platform, observations).stream().noneMatch(sourceOrders::contains)) continue;
                    count++;
                    if (items.size() < LIMIT) items.add(item(row, observations));
                }
                reason = count == 0 ? "no_match" : "matched";
            }
        }
        var result = new LinkedHashMap<String,Object>();
        result.put("mode", "same_merchant_order_hint_only");
        result.put("group_id", id);
        result.put("batch_id", batch);
        result.put("reason", reason);
        result.put("summary", Map.of("candidate_count", count, "shown", items.size(), "truncated", count > items.size()));
        result.put("items", items);
        return result;
    }

    private List<?> observations(Map<String,Object> row) {
        Object value = commands.decode(row.get("payload").toString()).get("observations");
        return value instanceof List<?> list ? list : List.of();
    }

    private Set<String> merchantOrders(String platform, List<?> observations) {
        var result = new TreeSet<String>();
        List<String> columns = "alipay".equals(platform) ? List.of("商家订单号")
            : "wechat".equals(platform) ? List.of("商户单号", "商家订单号") : List.of();
        for (Object observation : observations) {
            if (!(observation instanceof Map<?,?> source) || !(source.get("raw") instanceof Map<?,?> raw)) continue;
            for (String column : columns) {
                String value = validOrder(raw.get(column));
                if (value != null) result.add(value);
            }
        }
        return result;
    }

    private String validOrder(Object raw) {
        if (raw == null) return null;
        String value = raw.toString().replaceAll("^[\\s\\p{Z}]+|[\\s\\p{Z}]+$", "");
        String lowered = value.toLowerCase(Locale.ROOT);
        if (Set.of("无", "暂无", "null", "none", "n/a", "na", "未提供").contains(lowered)) return null;
        if (value.length() < 6 || value.isBlank() || value.codePoints().allMatch(c -> Character.isWhitespace(c)
            || Character.isSpaceChar(c) || c == '/' || c == '-' || c == '—' || c == '–' || c == '－' || c == '﹣')) return null;
        return value;
    }

    private Map<String,Object> item(Map<String,Object> row, List<?> observations) {
        var amounts = new TreeSet<String>();
        var statuses = new TreeSet<String>();
        for (Object observation : observations) {
            if (!(observation instanceof Map<?,?> source) || !(source.get("normalized") instanceof Map<?,?> normalized)) continue;
            if (normalized.get("amount") != null) amounts.add(normalized.get("amount").toString());
            if (normalized.get("status") != null) statuses.add(normalized.get("status").toString());
        }
        var result = new LinkedHashMap<String,Object>();
        for (String key : List.of("id", "batch_id", "platform", "transaction_id", "last_time", "direction", "observation_count"))
            result.put(key.equals("id") ? "group_id" : key, row.get(key));
        result.put("amounts", amounts);
        result.put("statuses", statuses);
        result.put("match_kind", "same_merchant_order");
        return result;
    }
}
