package cn.djlife.finance;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class FinanceRefundEvidenceTest {
    Map<String,Object> observation(String payment,String status,String refund) {
        return Map.of("normalized",Map.of("amount",payment,"status",status),"raw",Map.of("成功退款（元）",refund));
    }
    @Test void fullPartialAndExceedsAreOnlyComparisonsOfSourceAmounts() {
        assertEquals("equal",FinanceRefundEvidence.of(List.of(observation("25","交易成功","25"))).get("amount_relation"));
        assertEquals("partial",FinanceRefundEvidence.of(List.of(observation("25.00","部分退款","5.5"))).get("amount_relation"));
        assertEquals("exceeds",FinanceRefundEvidence.of(List.of(observation("25.00","退款","26"))).get("amount_relation"));
    }
    @Test void zeroOrStatusOnlyDoesNotInventARefundAmount() {
        var evidence=FinanceRefundEvidence.of(List.of(observation("25","已退款","0")));
        assertEquals(true,evidence.get("has_hint"));assertEquals("none",evidence.get("amount_relation"));
        assertEquals(List.of(),evidence.get("refund_amounts"));
        assertEquals(List.of("已退款"),evidence.get("status_values"));
    }
    @Test void versionsAreDeduplicatedAndNeverSummed() {
        var same=FinanceRefundEvidence.of(List.of(observation("25.00","交易关闭","5"),observation("25","退款成功","5.00")));
        assertEquals(List.of("5.00"),same.get("refund_amounts"));assertEquals("partial",same.get("amount_relation"));
        var changed=FinanceRefundEvidence.of(List.of(observation("25","交易成功","5"),observation("25","退款成功","10")));
        assertEquals(List.of("5.00","10.00"),changed.get("refund_amounts"));assertEquals("ambiguous",changed.get("amount_relation"));
        assertEquals(List.of("退款成功"),changed.get("status_values"));
    }
    @Test void invalidColumnsRemainVisibleAndPreventFalseCertainty() {
        var evidence=FinanceRefundEvidence.of(List.of(observation("20","交易成功","abc")));
        assertEquals(true,evidence.get("has_hint"));assertEquals("ambiguous",evidence.get("amount_relation"));
        assertEquals(List.of("成功退款（元）：abc"),evidence.get("unparseable_refund_values"));
        assertEquals("source_hint_only",evidence.get("mode"));
        var zeroPayment=FinanceRefundEvidence.of(List.of(observation("0","退款成功","5")));
        assertEquals(List.of("0.00"),zeroPayment.get("payment_amounts"));
        assertEquals("ambiguous",zeroPayment.get("amount_relation"));
    }
}
