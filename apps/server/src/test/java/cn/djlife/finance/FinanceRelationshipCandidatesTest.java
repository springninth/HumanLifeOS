package cn.djlife.finance;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FinanceRelationshipCandidatesTest {
    private static final UUID BATCH = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private FinanceRelationshipCandidates.Group group(int id, String platform, String direction, String time,
                                                       String amount, String status, String type, String order, int copies) {
        Map<String,Object> observation = Map.of(
            "normalized", Map.of("time", time, "amount", amount, "status", status),
            "raw", Map.of(platform.equals("alipay") ? "商家订单号" : "商户单号", order, "交易类型", type));
        return new FinanceRelationshipCandidates.Group(BATCH,
            UUID.fromString("00000000-0000-0000-0000-" + String.format("%012d", id)), platform, "TX-" + id,
            direction, java.util.Collections.nCopies(copies, observation));
    }

    @Test void repeatedExportsYieldOneRefundClueAndNoAccountingEffect() {
        var payment = group(1, "alipay", "支出", "2026-09-21 10:00:00", "20.00", "交易成功", "消费", "ORDER-001", 3);
        var refund = group(2, "alipay", "收入", "2026-09-22 10:00:00", "8.00", "退款成功", "退款", "ORDER-001", 2);
        var result = FinanceRelationshipCandidates.analyze(BATCH, "all", 0, List.of(payment, refund));
        assertEquals(1, result.get("total"));
        var item = ((List<Map<String,Object>>)result.get("items")).get(0);
        assertEquals("refund_link", item.get("kind"));
        assertEquals("2026-09-22", item.get("occurred_on"));
        assertEquals("weak", item.get("confidence"));
        assertEquals(true, item.get("review_required"));
        assertEquals("none", item.get("net_effect"));
        assertEquals(1, ((Map<?,?>)result.get("summary")).get("candidate_count"));
    }

    @Test void distinctAmountsOrConflictingObservationDoNotMatch() {
        var a = group(1, "alipay", "支出", "2026-09-21 10:00:00", "20.00", "交易成功", "消费", "ORDER-001", 1);
        var b = group(2, "wechat", "支出", "2026-09-21 10:01:00", "21.00", "交易成功", "消费", "ORDER-002", 1);
        assertEquals(0, FinanceRelationshipCandidates.analyze(BATCH, "all", 0, List.of(a, b)).get("total"));
        Map<String,Object> conflict = Map.of("normalized", Map.of("time", "2026-09-21 10:00:00", "amount", "99.00", "status", "交易成功"));
        var inconsistent = new FinanceRelationshipCandidates.Group(BATCH, a.id(), a.platform(), a.transaction(), a.direction(),
            List.of(a.observations().get(0), conflict));
        assertEquals(0, FinanceRelationshipCandidates.analyze(BATCH, "all", 0, List.of(inconsistent, b)).get("total"));
    }

    @Test void transferNeedsBothSignalsAndOppositeDirections() {
        var out = group(1, "alipay", "支出", "2026-09-21 10:00:00", "50.00", "交易成功", "转账", "ORDER-001", 1);
        var in = group(2, "wechat", "收入", "2026-09-21 10:03:00", "50.00", "交易成功", "转入", "ORDER-002", 1);
        var ordinary = group(3, "wechat", "收入", "2026-09-21 10:03:00", "50.00", "交易成功", "收款", "ORDER-003", 1);
        assertEquals(1, FinanceRelationshipCandidates.analyze(BATCH, "transfer_pair", 0, List.of(out, in, ordinary)).get("total"));
        assertEquals(0, FinanceRelationshipCandidates.analyze(BATCH, "transfer_pair", 0, List.of(out, ordinary)).get("total"));
    }
}
