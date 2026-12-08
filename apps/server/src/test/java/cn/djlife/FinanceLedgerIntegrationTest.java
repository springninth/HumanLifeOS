package cn.djlife;

import cn.djlife.finance.FinanceLedgerController;
import cn.djlife.platform.ApiException;
import cn.djlife.platform.CommandBus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
class FinanceLedgerIntegrationTest {
    @Autowired JdbcTemplate db;
    @Autowired CommandBus bus;
    @Autowired FinanceLedgerController ledger;

    @BeforeEach void reset() {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE finance_ledger_events,finance_ledger_relations,finance_groups,finance_batches,changes,revisions,operations CASCADE");
    }
    @Test void strictMaterializationIsIdempotentAndKeepsUncertainBillsPending() {
        UUID batch=batch();
        group(batch,"wechat","支出","支付成功","商户消费","2026-09-20 10:00:00","12.00","SIMPLE-1");
        group(batch,"alipay","支出","交易成功","消费","2026-09-20 11:00:00","15.00","SIMPLE-2");
        assertEquals(1L,ledger.preview(batch).get("eligible_count"));
        var command=new FinanceLedgerController.BatchInput(batch);
        var first=ledger.materialize(command,"ledger-materialize-001");
        assertEquals(1,first.get("created_count"));
        var repeated=ledger.materialize(command,"ledger-materialize-001");
        assertEquals(first.get("operation_id"),repeated.get("operation_id"));
        assertEquals(((Number)first.get("committed_change_cursor")).longValue(),((Number)repeated.get("committed_change_cursor")).longValue());
        assertEquals(0,ledger.materialize(command,"ledger-materialize-002").get("created_count"));
        var result=ledger.ledger(batch,null,null);
        assertEquals(new BigDecimal("12.00"),((Map<?,?>)result.get("summary")).get("gross_expense"));
        assertEquals(1L,((Map<?,?>)result.get("summary")).get("pending_group_count"));
        assertEquals("rules_wechat_merchant_v1",((Map<?,?>)((List<?>)result.get("items")).get(0)).get("origin"));
    }
    @Test void partialRefundsAreBoundedAndReversibleInEitherOrder() {
        for(boolean reverse:List.of(false,true)) {
            reset();UUID batch=batch();
            UUID expense=group(batch,"alipay","支出","交易成功","消费","2026-09-20 10:00:00","20.00","ORDER-001");
            UUID first=group(batch,"alipay","收入","退款成功","退款","2026-09-21 10:00:00","8.00","ORDER-001");
            UUID second=group(batch,"alipay","收入","退款成功","退款","2026-09-22 10:00:00","7.00","ORDER-001");
            UUID excessive=group(batch,"alipay","收入","退款成功","退款","2026-09-23 10:00:00","6.00","ORDER-001");
            UUID r1=UUID.fromString(((Map<?,?>)ledger.relate(new FinanceLedgerController.RelationInput(batch,"refund_link",List.of(expense,first),null,"first"),"ledger-refund-001").get("item")).get("id").toString());
            UUID r2=UUID.fromString(((Map<?,?>)ledger.relate(new FinanceLedgerController.RelationInput(batch,"refund_link",List.of(expense,second),null,"second"),"ledger-refund-002").get("item")).get("id").toString());
            assertThrows(ApiException.class,()->ledger.relate(new FinanceLedgerController.RelationInput(batch,"refund_link",List.of(expense,excessive),null,"excess"),"ledger-refund-003"));
            assertEquals(new BigDecimal("5.00"),((Map<?,?>)ledger.ledger(batch,null,null).get("summary")).get("net_expense"));
            UUID earlier=reverse?r2:r1,later=reverse?r1:r2;
            ledger.revoke(earlier,new FinanceLedgerController.RevokeInput("undo"),"\"1\"","ledger-revoke-001");
            assertEquals(new BigDecimal(reverse?"12.00":"13.00"),((Map<?,?>)ledger.ledger(batch,null,null).get("summary")).get("net_expense"));
            ledger.revoke(later,new FinanceLedgerController.RevokeInput("undo"),"\"1\"","ledger-revoke-002");
            assertEquals(0,((Map<?,?>)ledger.ledger(batch,null,null).get("summary")).get("event_count"));
        }
    }
    @Test void transferCountsOneMovementAndDuplicateKeepsOneExpense() {
        UUID batch=batch();
        UUID outbound=group(batch,"wechat","支出","支付成功","转账","2026-09-20 10:00:00","30.00","TRANSFER-1");
        UUID inbound=group(batch,"alipay","收入","交易成功","转账","2026-09-20 10:03:00","30.00","TRANSFER-2");
        UUID left=group(batch,"wechat","支出","支付成功","商户消费","2026-09-21 11:00:00","12.00","PURCHASE-1");
        UUID right=group(batch,"alipay","支出","交易成功","消费","2026-09-21 11:02:00","12.00","PURCHASE-2");
        assertEquals(0L,ledger.preview(batch).get("eligible_count"));
        var transfer=ledger.relate(new FinanceLedgerController.RelationInput(batch,"transfer_pair",List.of(outbound,inbound),null,"same account"),"ledger-transfer-001");
        ledger.relate(new FinanceLedgerController.RelationInput(batch,"cross_platform_same_amount",List.of(left,right),left,"same payment"),"ledger-duplicate-001");
        var summary=(Map<?,?>)ledger.ledger(batch,null,null).get("summary");
        assertEquals(new BigDecimal("30.00"),summary.get("own_transfer_amount"));
        assertEquals(new BigDecimal("12.00"),summary.get("gross_expense"));
        assertEquals(new BigDecimal("12.00"),summary.get("duplicate_excluded_amount"));
        assertThrows(ApiException.class,()->ledger.relate(new FinanceLedgerController.RelationInput(batch,"cross_platform_same_amount",List.of(left,right),right,"conflict"),"ledger-duplicate-002"));
        UUID relation=UUID.fromString(((Map<?,?>)transfer.get("item")).get("id").toString());
        ledger.revoke(relation,new FinanceLedgerController.RevokeInput("undo"),"\"1\"","ledger-transfer-revoke-001");
        assertEquals(BigDecimal.ZERO,((Map<?,?>)ledger.ledger(batch,null,null).get("summary")).get("own_transfer_amount"));
    }
    private UUID batch() {
        UUID id=UUID.randomUUID();db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,?,?,?,?,?)",id,id.toString(),"hash",1,0,0);return id;
    }
    private UUID group(UUID batch,String platform,String direction,String status,String type,String time,String amount,String order) {
        UUID id=UUID.randomUUID();String orderKey="alipay".equals(platform)?"商家订单号":"商户单号";
        var observation=Map.of("normalized",Map.of("time",time,"amount",amount,"status",status,"direction",direction),
            "raw",Map.of("交易类型",type,orderKey,order,"商品名称","测试商家"));
        db.update("INSERT INTO finance_groups(id,batch_id,platform,transaction_id,direction,observation_count,variant_count,last_time,search_text,payload) VALUES(?,?,?,?,?,?,?,?,?,?)",
            id,batch,platform,id.toString(),direction,1,1,time,"test",bus.encode(Map.of("observations",List.of(observation))));return id;
    }
}
