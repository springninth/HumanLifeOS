package cn.djlife.finance;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FinanceAnalysisTest {
    private Map<String,Object> observation(String day, String amount, String status, String type, String item) {
        return Map.of("normalized", Map.of("time", day + " 12:00:00", "amount", amount, "status", status),
            "raw", Map.of("交易类型", type, "商品名称", item), "counterparty", "测试商户");
    }

    private FinanceAnalysis.Group group(String id, String direction, Map<String,Object>... observations) {
        return new FinanceAnalysis.Group(id, direction, List.of(observations));
    }

    @SuppressWarnings("unchecked")
    @Test void countsOneTransactionPerGroupAndExcludesNonSpendingEvidence() {
        var meal = observation("2026-09-01", "18.00", "交易成功", "商户消费", "午餐");
        var ride = observation("2026-09-02", "7.50", "支付成功", "商户消费", "地铁票");
        var groups = List.of(
            group("meal", "支出", meal, meal),
            group("ride", "支出", ride),
            group("transfer", "支出", observation("2026-09-02", "100.00", "交易成功", "转账", "")),
            group("refund", "收入", observation("2026-09-02", "5.00", "退款成功", "退款", "")),
            group("failed", "支出", observation("2026-09-02", "30.00", "交易关闭", "商户消费", "")),
            group("conflict", "支出", observation("2026-09-02", "9.00", "交易成功", "商户消费", ""),
                observation("2026-09-02", "10.00", "交易成功", "商户消费", "")),
            group("other-month", "支出", observation("2026-08-31", "99.00", "交易成功", "商户消费", "")));
        Map<String,Object> result = FinanceAnalysis.analyze(UUID.randomUUID(), LocalDate.parse("2026-09-01"),
            LocalDate.parse("2026-09-30"), groups);
        Map<String,Object> summary = (Map<String,Object>)result.get("summary");
        assertEquals(new BigDecimal("25.50"), summary.get("candidate_expense"));
        assertEquals(2, summary.get("candidate_expense_group_count"));
        assertEquals(8, summary.get("source_count"));
        assertEquals(6, summary.get("dedup_group_count"));
        assertEquals(2, summary.get("duplicate_observation_count"));
        assertEquals(1, summary.get("outside_range_group_count"));
        var months = (List<Map<String,Object>>)result.get("monthly");
        assertEquals(1, months.size());
        assertEquals("2026-09", months.get(0).get("key"));
        assertEquals(List.of("meal", "ride"), months.get(0).get("group_ids"));
        var categories = (List<Map<String,Object>>)result.get("categories");
        assertEquals(List.of("交通", "餐饮"), categories.stream().map(bucket -> bucket.get("key")).toList());
        var exclusions = (List<Map<String,Object>>)result.get("exclusions");
        assertEquals(List.of("duplicate_observations", "transfer", "refund", "failed_or_unsettled", "ambiguous"),
            exclusions.stream().map(e -> e.get("reason")).toList());
        assertEquals(1, exclusions.get(1).get("group_count"));
        assertEquals(new BigDecimal("100.00"), exclusions.get(1).get("amount"));
        assertEquals(List.of("conflict"), exclusions.get(4).get("group_ids"));
    }

    @SuppressWarnings("unchecked")
    @Test void usesExplicitBillCategoryAndRecognizableMerchantAsCategoryClues() {
        var alipay = Map.<String,Object>of("normalized", Map.of("time", "2026-09-02 12:00:00", "amount", "23.80", "status", "交易成功"),
            "raw", Map.of("交易分类", "日用百货", "商品说明", "某商户"), "counterparty", "某商户");
        var wechat = Map.<String,Object>of("normalized", Map.of("time", "2026-09-02 13:00:00", "amount", "7.00", "status", "交易成功"),
            "raw", Map.of("交易类型", "商户消费", "商品", "昆明地铁"), "counterparty", "昆明地铁运营");
        var game = Map.<String,Object>of("normalized", Map.of("time", "2026-09-02 14:00:00", "amount", "19.00", "status", "交易成功"),
            "raw", Map.of("交易类型", "商户消费", "商品", "Steam Purchase"), "counterparty", "Valve");
        Map<String,Object> result = FinanceAnalysis.analyze(UUID.randomUUID(), null, null,
            List.of(group("alipay", "支出", alipay), group("wechat", "支出", wechat), group("game", "支出", game)));
        var categories = (List<Map<String,Object>>)result.get("categories");
        assertEquals(List.of("交通", "文娱", "日常购物"), categories.stream().map(bucket -> bucket.get("key")).toList());
    }

    @SuppressWarnings("unchecked")
    @Test void excludesSuccessfulPaymentsWithRefundAmountsWithoutEstimatingNetSpending() {
        var partiallyRefunded = Map.<String,Object>of(
            "normalized", Map.of("time", "2026-09-02 12:00:00", "amount", "30.00", "status", "交易成功"),
            "raw", Map.of("交易类型", "商户消费", "商品名称", "午餐", "成功退款（元）", "5.00"));
        var fullyRefunded = Map.<String,Object>of(
            "normalized", Map.of("time", "2026-09-02 12:30:00", "amount", "20.00", "status", "交易成功"),
            "raw", Map.of("交易类型", "商户消费", "成功退款(元)", "￥20.00"));
        var noRefund = Map.<String,Object>of(
            "normalized", Map.of("time", "2026-09-02 13:00:00", "amount", "10.00", "status", "交易成功"),
            "raw", Map.of("交易类型", "商户消费", "退款金额", "0.00"));
        var invalidRefund = Map.<String,Object>of(
            "normalized", Map.of("time", "2026-09-02 14:00:00", "amount", "40.00", "status", "交易成功"),
            "raw", Map.of("交易类型", "商户消费", "退款金额（元）", "待核对"));
        var result = FinanceAnalysis.analyze(UUID.randomUUID(), null, null, List.of(
            group("partial", "支出", partiallyRefunded, partiallyRefunded),
            group("full", "支出", fullyRefunded),
            group("zero", "支出", noRefund),
            group("unknown", "支出", invalidRefund)));
        var summary = (Map<String,Object>)result.get("summary");
        assertEquals(new BigDecimal("10.00"), summary.get("candidate_expense"));
        assertEquals(List.of("zero"), summary.get("candidate_expense_group_ids"));
        var exclusions = (List<Map<String,Object>>)result.get("exclusions");
        assertEquals(List.of("full", "partial"), exclusions.get(2).get("group_ids"));
        assertEquals(new BigDecimal("50.00"), exclusions.get(2).get("amount"));
        assertEquals(List.of("unknown"), exclusions.get(4).get("group_ids"));
    }
}
