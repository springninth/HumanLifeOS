package cn.djlife.finance;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;

/** A provisional view of staged bill evidence. One platform transaction group contributes at most once. */
final class FinanceAnalysis {
    private FinanceAnalysis() {}

    record Group(String id, String direction, List<?> observations) {}
    private record Entry(String id, LocalDate day, BigDecimal amount, String category) {}
    private static final List<String> REASONS = List.of("duplicate_observations", "transfer", "refund", "failed_or_unsettled", "ambiguous");
    private static final Map<String,String> LABELS = Map.of(
        "duplicate_observations", "重复导出来源（已按交易归组）",
        "transfer", "转账、充值或资金往来线索",
        "refund", "退款或退回线索",
        "failed_or_unsettled", "失败、未完成或非支出状态",
        "ambiguous", "金额、日期或状态冲突或缺失");

    static Map<String,Object> analyze(UUID batch, LocalDate from, LocalDate to, List<Group> groups) {
        List<Entry> included = new ArrayList<>();
        Map<String,List<Entry>> excluded = new LinkedHashMap<>();
        for (String reason : REASONS) excluded.put(reason, new ArrayList<>());
        int duplicateObservations = 0, sourceCount = 0, scopedGroupCount = 0;
        List<String> duplicateGroupIds = new ArrayList<>();
        int outsideRange = 0;
        for (Group group : groups) {
            if (group.observations().isEmpty()) continue;
            Set<String> amounts = new HashSet<>(), dates = new HashSet<>(), statuses = new HashSet<>(), rawCategories = new HashSet<>();
            StringBuilder evidence = new StringBuilder();
            for (Object value : group.observations()) {
                if (!(value instanceof Map<?,?> observation)) continue;
                Map<?,?> normalized = map(observation.get("normalized")), raw = map(observation.get("raw"));
                amounts.add(text(normalized.get("amount")));
                String time = text(normalized.get("time"));
                dates.add(time.length() >= 10 ? time.substring(0, 10) : "");
                statuses.add(text(normalized.get("status")));
                String rawCategory = text(raw.get("交易分类"));
                if (!rawCategory.isBlank()) rawCategories.add(rawCategory);
                for (String key : List.of("交易类型", "交易分类", "业务类型", "类型", "分类", "商品名称", "商品", "商品说明", "商品描述", "付款说明"))
                    evidence.append(' ').append(text(raw.get(key)));
                evidence.append(' ').append(text(observation.get("counterparty")));
            }
            LocalDate day = null;
            try { day = LocalDate.parse(dates.isEmpty() ? "" : dates.iterator().next()); } catch (DateTimeParseException ignored) {}
            if (day != null && ((from != null && day.isBefore(from)) || (to != null && day.isAfter(to)))) {
                outsideRange++;
                continue;
            }
            BigDecimal amount = null;
            if (amounts.size() == 1) {
                try { amount = new BigDecimal(amounts.iterator().next()); } catch (NumberFormatException ignored) {}
            }
            sourceCount += group.observations().size();
            scopedGroupCount++;
            duplicateObservations += group.observations().size() - 1;
            if (group.observations().size() > 1) duplicateGroupIds.add(group.id());
            String status = statuses.isEmpty() ? "" : statuses.iterator().next();
            String signal = status + " " + evidence;
            Map<String,Object> refundEvidence = FinanceRefundEvidence.of(group.observations());
            boolean hasRefundAmount = !((List<?>)refundEvidence.get("refund_amounts")).isEmpty();
            boolean invalidRefundAmount = !((List<?>)refundEvidence.get("unparseable_refund_values")).isEmpty();
            String reason;
            if (amounts.size() != 1 || dates.size() != 1 || statuses.size() != 1 || day == null || amount == null || amount.signum() <= 0 || invalidRefundAmount)
                reason = "ambiguous";
            else if (hasRefundAmount || has(signal, "退款", "退货", "退回", "退费", "退还", "refund")) reason = "refund";
            else if (has(signal, "转账", "转入", "转出", "充值", "提现", "零钱", "余额", "理财", "基金", "投资", "证券", "储蓄", "红包", "信用借还", "还款", "transfer")) reason = "transfer";
            else if (!"支出".equals(group.direction()) || !has(status, "交易成功", "支付成功", "付款成功", "已支付", "已完成", "支付完成")) reason = "failed_or_unsettled";
            else reason = null;
            Entry entry = new Entry(group.id(), day, amount, category(evidence.toString(), rawCategories));
            if (reason == null) included.add(entry); else excluded.get(reason).add(entry);
        }
        Comparator<Entry> ordering = Comparator.comparing(Entry::id);
        included.sort(ordering);
        for (List<Entry> entries : excluded.values()) entries.sort(ordering);
        List<Map<String,Object>> exclusions = new ArrayList<>();
        duplicateGroupIds.sort(String::compareTo);
        exclusions.add(Map.of("reason", "duplicate_observations", "label", LABELS.get("duplicate_observations"), "observation_count", duplicateObservations,
            "group_count", duplicateGroupIds.size(), "amount", BigDecimal.ZERO, "group_ids", duplicateGroupIds));
        for (String reason : REASONS.subList(1, REASONS.size())) exclusions.add(Map.of(
            "reason", reason, "label", LABELS.get(reason), "group_count", excluded.get(reason).size(), "amount", sum(excluded.get(reason)),
            "amount_known_group_count", excluded.get(reason).stream().filter(entry -> entry.amount() != null).count(),
            "group_ids", excluded.get(reason).stream().map(Entry::id).toList()));
        Map<String,Object> summary = new LinkedHashMap<>();
        summary.put("candidate_expense", sum(included));
        summary.put("candidate_expense_group_count", included.size());
        summary.put("candidate_expense_group_ids", included.stream().map(Entry::id).toList());
        summary.put("duplicate_observation_count", duplicateObservations);
        summary.put("source_count", sourceCount);
        summary.put("dedup_group_count", scopedGroupCount);
        summary.put("outside_range_group_count", outsideRange);
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("batch_id", batch.toString());
        result.put("mode", "provisional_source_analysis");
        result.put("scope", Map.of("from", from == null ? "" : from.toString(), "to", to == null ? "" : to.toString()));
        result.put("summary", summary);
        result.put("monthly", buckets(included, entry -> entry.day().toString().substring(0, 7)));
        result.put("categories", buckets(included, Entry::category));
        result.put("daily", buckets(included, entry -> entry.day().toString()));
        result.put("exclusions", exclusions);
        return result;
    }

    private static List<Map<String,Object>> buckets(List<Entry> entries, java.util.function.Function<Entry,String> key) {
        SortedMap<String,List<Entry>> buckets = new TreeMap<>();
        for (Entry entry : entries) buckets.computeIfAbsent(key.apply(entry), unused -> new ArrayList<>()).add(entry);
        List<Map<String,Object>> result = new ArrayList<>();
        buckets.forEach((name, values) -> result.add(Map.of("key", name, "amount", sum(values),
            "group_count", values.size(), "group_ids", values.stream().map(Entry::id).toList())));
        return result;
    }

    private static BigDecimal sum(List<Entry> values) {
        return values.stream().map(Entry::amount).filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static String category(String evidence, Set<String> rawCategories) {
        // Alipay provides its own broad category. Keep it as a clue, not a confirmed user category.
        if (rawCategories.size() == 1) {
            String explicit = rawCategories.iterator().next();
            String mapped = switch (explicit) {
                case "餐饮美食" -> "餐饮";
                case "日用百货" -> "日常购物";
                case "交通出行" -> "交通";
                case "文化休闲" -> "文娱";
                case "生活服务", "商业服务", "公共服务" -> "生活服务";
                case "酒店旅游" -> "旅行住宿";
                case "美容美发" -> "美容美发";
                case "数码电器" -> "数码";
                case "服饰装扮" -> "服饰";
                case "教育培训" -> "学习";
                case "运动户外" -> "运动";
                case "公益捐赠" -> "捐赠";
                case "爱车养车" -> "交通";
                default -> null;
            };
            if (mapped != null) return mapped;
        }
        if (has(evidence, "云南中医药大学微信缴费")) return "校园缴费";
        if (has(evidence, "驾校", "驾驶员培训")) return "驾驶培训";
        if (has(evidence, "报名费", "教育部教育考试院", "蓝桥教育", "考试费")) return "学习/考试";
        if (has(evidence, "餐饮", "餐厅", "食堂", "早餐", "午餐", "晚餐", "奶茶", "咖啡")) return "餐饮";
        if (has(evidence, "麦当劳", "肯德基", "蜜雪冰城", "瑞幸", "霸王茶姬", "外卖", "火锅", "烧烤", "小吃")) return "餐饮";
        if (has(evidence, "地铁", "公交", "打车", "出租车", "火车票", "高铁票", "机票", "交通出行", "12306", "高德打车", "花小猪", "共享单车", "米骑", "佳骑", "星羲共享", "9号共享")) return "交通";
        if (has(evidence, "去哪儿网", "携程旅行", "同程旅行", "智行", "电竞酒店")) return "出行/住宿平台";
        if (has(evidence, "书籍", "图书", "课程", "学费", "教育培训")) return "学习";
        if (has(evidence, "药店", "医院", "诊所", "医疗")) return "医疗";
        if (has(evidence, "Valve", "Steam", "网易BUFF", "Escape from Tarkov", "电影票", "演出票", "游戏充值", "娱乐")) return "文娱";
        if (has(evidence, "房租", "物业费", "水电费")) return "居住";
        if (has(evidence, "优衣库", "UNIQLO", "H&M", "服装", "服饰")) return "服饰";
        if (has(evidence, "OPPO", "数码电器")) return "数码";
        if (has(evidence, "超市", "零食很忙", "零食很能嗨", "便利店", "7-11", "拼多多", "京东", "淘宝", "云中医和合屋")) return "日常购物";
        if (has(evidence, "U净", "洗衣", "小净共享", "洗浴")) return "生活服务";
        if (has(evidence, "中国电信", "中国移动", "中国联通", "话费")) return "通信";
        if (has(evidence, "美团平台商户", "美团订单", "抖音生活服务商家", "抖音电商商家")) return "平台消费待细分";
        return "其他/待判";
    }

    private static Map<?,?> map(Object value) { return value instanceof Map<?,?> map ? map : Map.of(); }
    private static String text(Object value) { return value == null ? "" : value.toString().strip(); }
    private static boolean has(String value, String... words) {
        String lower = value.toLowerCase(Locale.ROOT);
        for (String word : words) if (lower.contains(word.toLowerCase(Locale.ROOT))) return true;
        return false;
    }
}
