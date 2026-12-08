package cn.djlife.finance;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.*;

/** Read-only clues from already grouped source observations. No accounting effects. */
final class FinanceRelationshipCandidates {
    private FinanceRelationshipCandidates() {}
    record Group(UUID batch, UUID id, String platform, String transaction, String direction, List<?> observations) {}
    private record Entry(Group group, LocalDateTime time, BigDecimal amount, String status, String signal,
                         String counterparty, Set<String> orders, boolean refund, boolean transfer) {}
    private record Key(String platform, String order) {}
    private record AmountDay(BigDecimal amount, java.time.LocalDate day) {}
    private record Candidate(String kind, Entry left, Entry right, String reason) {
        java.time.LocalDate occurredOn() {
            return ("refund_link".equals(kind) ? (left.refund ? left.time : right.time)
                : left.time.isBefore(right.time) ? left.time : right.time).toLocalDate();
        }
        Map<String,Object> output() {
            Map<String,Object> item = new LinkedHashMap<>();
            item.put("kind", kind);
            item.put("group_refs", List.of(ref(left), ref(right)));
            item.put("occurred_on", occurredOn().toString());
            item.put("amount", left.amount.toPlainString());
            item.put("reason", reason);
            item.put("confidence", "weak");
            item.put("review_required", true);
            item.put("net_effect", "none");
            return item;
        }
        private static Map<String,Object> ref(Entry entry) {
            return Map.of("batch_id", entry.group.batch.toString(), "group_id", entry.group.id.toString());
        }
    }
    private static final List<String> KINDS = List.of("refund_link", "transfer_pair", "cross_platform_same_amount");
    private static final int PAGE_SIZE = 20;
    private static final int MAX_NEAR_MATCHES = 3;
    private static final int MAX_WINDOW_ROWS_PER_SIDE = 40;

    static Map<String,Object> analyze(UUID batch, String kind, int offset, List<Group> groups) {
        List<Entry> entries = groups.stream().map(FinanceRelationshipCandidates::entry).filter(Objects::nonNull)
            .sorted(Comparator.comparing((Entry e) -> e.time).thenComparing(e -> e.group.id.toString())).toList();
        Map<Key,List<Entry>> byOrder = new HashMap<>();
        Map<AmountDay,List<Entry>> byAmountDay = new HashMap<>();
        for (Entry entry : entries) {
            for (String order : entry.orders) byOrder.computeIfAbsent(new Key(entry.group.platform, order), ignored -> new ArrayList<>()).add(entry);
            byAmountDay.computeIfAbsent(new AmountDay(entry.amount, entry.time.toLocalDate()), ignored -> new ArrayList<>()).add(entry);
        }
        Comparator<Entry> byTime = Comparator.comparing((Entry e) -> e.time).thenComparing(e -> e.group.id.toString());
        byAmountDay.values().forEach(bucket -> bucket.sort(byTime));
        Map<String,Candidate> unique = new HashMap<>();
        for (Entry entry : entries) {
            if (entry.refund && "收入".equals(entry.group.direction)) {
                for (String order : entry.orders) for (Entry other : byOrder.getOrDefault(new Key(entry.group.platform, order), List.of())) {
                    if (other == entry || !"支出".equals(other.group.direction) || other.refund ||
                        entry.group.transaction.equals(other.group.transaction) || other.time.isAfter(entry.time) ||
                        Duration.between(other.time, entry.time).toDays() > 90 || other.amount.compareTo(entry.amount) < 0) continue;
                    add(unique, "refund_link", entry, other, "同平台商家订单号相同；退款金额不超过原支出，需核对原交易与退款状态");
                }
            }
            if (!("收入".equals(entry.group.direction) || "支出".equals(entry.group.direction))) continue;
            List<Entry> nearby = nearby(byAmountDay, entry);
            nearby.stream().filter(other -> other != entry && entry.group.id.toString().compareTo(other.group.id.toString()) < 0)
                .filter(other -> Duration.between(entry.time, other.time).abs().compareTo(Duration.ofMinutes(10)) <= 0)
                .filter(other -> entry.transfer && other.transfer && !entry.refund && !other.refund &&
                    !entry.group.direction.equals(other.group.direction))
                .sorted(Comparator.comparing((Entry other) -> Duration.between(entry.time, other.time).abs())
                    .thenComparing(other -> other.group.id.toString())).limit(MAX_NEAR_MATCHES)
                .forEach(other -> add(unique, "transfer_pair", entry, other,
                    "双方均有明确资金往来词，一入一出且金额相同、时间接近；需核对账户归属"));
            nearby.stream().filter(other -> other != entry && entry.group.id.toString().compareTo(other.group.id.toString()) < 0)
                .filter(other -> Duration.between(entry.time, other.time).abs().compareTo(Duration.ofMinutes(5)) <= 0)
                .filter(other -> !entry.group.platform.equals(other.group.platform) &&
                    "支出".equals(entry.group.direction) && "支出".equals(other.group.direction) &&
                    !entry.refund && !other.refund && !entry.transfer && !other.transfer)
                .sorted(Comparator.comparing((Entry other) -> Duration.between(entry.time, other.time).abs())
                    .thenComparing(other -> other.group.id.toString())).limit(MAX_NEAR_MATCHES)
                .forEach(other -> add(unique, "cross_platform_same_amount", entry, other,
                    "跨平台支出金额相同且时间接近，可能同笔支付；需核对商户和支付渠道"));
        }
        List<Candidate> all = unique.values().stream().sorted(Comparator
            .comparing(Candidate::occurredOn).reversed()
            .thenComparing(c -> KINDS.indexOf(c.kind))
            .thenComparing(c -> c.left.group.id.toString())
            .thenComparing(c -> c.right.group.id.toString())).toList();
        List<Candidate> selected = "all".equals(kind) ? all : all.stream().filter(c -> c.kind.equals(kind)).toList();
        int end = (int)Math.min(selected.size(), (long)offset + PAGE_SIZE);
        List<Map<String,Object>> page = offset >= selected.size() ? List.of() : selected.subList(offset, end).stream().map(Candidate::output).toList();
        Map<String,Object> byKind = new LinkedHashMap<>();
        for (String name : KINDS) byKind.put(name, all.stream().filter(c -> c.kind.equals(name)).count());
        Map<String,Object> summary = new LinkedHashMap<>();
        summary.put("candidate_count", all.size()); summary.put("by_kind", byKind);
        summary.put("shown", page.size()); summary.put("truncated", end < selected.size());
        summary.put("review_required", true); summary.put("net_effect", "none");
        Map<String,Object> response = new LinkedHashMap<>();
        response.put("batch_id", batch.toString()); response.put("mode", "relationship_candidates_only");
        response.put("summary", summary); response.put("items", page); response.put("total", selected.size()); response.put("offset", offset);
        return response;
    }

    private static List<Entry> nearby(Map<AmountDay,List<Entry>> index, Entry entry) {
        List<Entry> result = new ArrayList<>();
        for (int day = -1; day <= 1; day++) {
            List<Entry> bucket = index.getOrDefault(new AmountDay(entry.amount, entry.time.toLocalDate().plusDays(day)), List.of());
            LocalDateTime lower = entry.time.minusMinutes(10), upper = entry.time.plusMinutes(10);
            int low = 0, high = bucket.size();
            while (low < high) {
                int mid = (low + high) >>> 1;
                if (bucket.get(mid).time.isBefore(lower)) low = mid + 1; else high = mid;
            }
            int first = low;
            while (first < bucket.size() && !bucket.get(first).time.isAfter(upper) && bucket.get(first).time.isBefore(entry.time)) first++;
            for (int i = Math.max(low, first - MAX_WINDOW_ROWS_PER_SIDE); i < Math.min(bucket.size(), first + MAX_WINDOW_ROWS_PER_SIDE)
                && !bucket.get(i).time.isAfter(upper); i++) result.add(bucket.get(i));
        }
        return result;
    }

    private static void add(Map<String,Candidate> unique, String kind, Entry a, Entry b, String reason) {
        Entry left = a.group.id.toString().compareTo(b.group.id.toString()) <= 0 ? a : b;
        Entry right = left == a ? b : a;
        unique.putIfAbsent(kind + ":" + left.group.id + ":" + right.group.id, new Candidate(kind, left, right, reason));
    }

    private static Entry entry(Group group) {
        if (group.observations.isEmpty()) return null;
        Set<String> amounts = new HashSet<>(), times = new HashSet<>(), statuses = new HashSet<>(), directions = new HashSet<>(), orders = new TreeSet<>();
        StringBuilder signal = new StringBuilder();
        Set<String> counterparties = new HashSet<>();
        for (Object value : group.observations) {
            if (!(value instanceof Map<?,?> observation)) return null;
            Map<?,?> normalized = map(observation.get("normalized")), raw = map(observation.get("raw"));
            amounts.add(text(normalized.get("amount"))); times.add(text(normalized.get("time")));
            statuses.add(text(normalized.get("status")));
            if (normalized.containsKey("direction")) directions.add(text(normalized.get("direction")));
            for (String key : List.of("交易类型", "交易分类", "业务类型", "类型", "分类", "商品名称", "商品", "商品说明", "付款说明"))
                signal.append(' ').append(text(raw.get(key)));
            String counterparty = text(observation.get("counterparty"));
            if (!counterparty.isBlank()) counterparties.add(counterparty);
            for (String key : "alipay".equals(group.platform) ? List.of("商家订单号") :
                "wechat".equals(group.platform) ? List.of("商户单号", "商家订单号") : List.<String>of()) {
                String order = text(raw.get(key));
                if (order.length() >= 6 && !Set.of("暂无", "未提供", "null", "none", "n/a").contains(order.toLowerCase(Locale.ROOT))
                    && order.codePoints().anyMatch(Character::isLetterOrDigit)) orders.add(order);
            }
        }
        if (amounts.size() != 1 || times.size() != 1 || statuses.size() != 1 || directions.size() > 1 ||
            !directions.isEmpty() && !directions.contains(group.direction)) return null;
        try {
            BigDecimal amount = new BigDecimal(amounts.iterator().next()).setScale(2);
            if (amount.signum() <= 0) return null;
            LocalDateTime time = LocalDateTime.parse(times.iterator().next().replace(' ', 'T'));
            String status = statuses.iterator().next();
            String words = status + " " + signal + " " + String.join(" ", counterparties);
            boolean refund = contains(words, "退款", "退回", "退货", "退费", "refund") ||
                Boolean.TRUE.equals(FinanceRefundEvidence.of(group.observations).get("has_hint"));
            boolean transfer = contains(words, "转账", "转入", "转出", "转钱", "transfer");
            if (contains(status, "失败", "关闭", "取消", "待付款", "未支付", "退款中", "处理中")) return null;
            if (!refund && !transfer && !contains(status, "交易成功", "支付成功", "付款成功", "已支付", "已完成", "支付完成")) return null;
            return new Entry(group, time, amount, status, words, String.join(" ", counterparties), orders, refund, transfer);
        } catch (NumberFormatException | ArithmeticException | DateTimeParseException ex) { return null; }
    }
    private static Map<?,?> map(Object value) { return value instanceof Map<?,?> map ? map : Map.of(); }
    private static String text(Object value) { return value == null ? "" : value.toString().strip(); }
    private static boolean contains(String value, String... words) {
        String lower = value.toLowerCase(Locale.ROOT);
        for (String word : words) if (lower.contains(word.toLowerCase(Locale.ROOT))) return true;
        return false;
    }
}
