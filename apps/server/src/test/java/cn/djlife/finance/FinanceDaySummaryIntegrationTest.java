package cn.djlife.finance;

import cn.djlife.platform.CommandBus;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
@AutoConfigureMockMvc
class FinanceDaySummaryIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired CommandBus commands;
    @Autowired ObjectMapper json;

    @BeforeEach void reset() {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE finance_reviews,finance_groups,finance_batches,changes,revisions,operations CASCADE");
    }

    @Test void candidateTotalsExcludeTransfersAndRefundsAndPreserveEvidence() throws Exception {
        UUID batch=batch();
        UUID meal=add(batch,"meal","支出","2026-09-10","18.00","交易成功","午餐");
        Map<String,Object> mealObservation=Map.of("normalized",Map.of("time","2026-09-10 12:00:00","amount","18.00",
            "status","交易成功","direction","支出"),"raw",Map.of("交易类型","午餐","商品名称","双层牛肉堡"),
            "counterparty","测试商户");
        db.update("UPDATE finance_groups SET payload=? WHERE id=?",
            commands.encode(Map.of("observations",List.of(mealObservation),"parties",List.of())),meal);
        add(batch,"transfer","支出","2026-09-10","50.00","交易成功","转账");
        add(batch,"refund","收入","2026-09-10","5.00","退款成功","退款");
        String before=db.queryForObject("SELECT string_agg(payload,'|' ORDER BY id) FROM finance_groups",String.class);
        var response=mvc.perform(get("/api/v1/finance/day-summary").param("date","2026-09-10"))
            .andReturn().getResponse();
        assertEquals(200,response.getStatus(),response.getContentAsString());
        var body=json.readTree(response.getContentAsString());
        assertEquals(batch.toString(),body.path("batch_id").asText());
        assertTrue(body.path("available").asBoolean());
        assertEquals(0,new java.math.BigDecimal(body.at("/summary/candidate_expense").asText())
            .compareTo(new java.math.BigDecimal("18.00")));
        assertTrue(body.at("/summary/confirmed_expense").isNull());
        assertEquals(1,body.at("/summary/candidate_expense_group_count").asInt());
        assertEquals(2,body.at("/summary/excluded_group_count").asInt());
        assertEquals("餐饮",body.at("/categories/0/key").asText());
        assertEquals("测试商户",body.at("/merchants/0/key").asText());
        assertEquals(meal.toString(),body.at("/merchants/0/group_ids/0").asText());
        var mealItem=java.util.stream.StreamSupport.stream(body.path("items").spliterator(),false)
            .filter(item -> meal.toString().equals(item.path("id").asText())).findFirst().orElseThrow();
        assertEquals("双层牛肉堡",mealItem.path("description").asText());
        assertEquals("商品名称",mealItem.path("description_source").asText());
        assertTrue(java.util.stream.StreamSupport.stream(body.path("items").spliterator(),false)
            .filter(item -> !meal.toString().equals(item.path("id").asText()))
            .allMatch(item -> item.path("description").isNull()));
        assertEquals(3,body.path("total").asInt());
        assertTrue(body.path("note").asText().contains("候选支出不是已确认消费"));
        assertEquals(before,db.queryForObject("SELECT string_agg(payload,'|' ORDER BY id) FROM finance_groups",String.class));
    }

    @Test void emptyDateAndMissingBatchReturnUsableZeroState() throws Exception {
        var noBatch=mvc.perform(get("/api/v1/finance/day-summary").param("date","2026-09-12"))
            .andReturn().getResponse();
        assertEquals(200,noBatch.getStatus());
        var empty=json.readTree(noBatch.getContentAsString());
        assertTrue(empty.path("batch_id").isNull());
        assertFalse(empty.path("available").asBoolean());
        assertEquals(0,empty.at("/summary/candidate_expense").asInt());
        assertEquals(0,empty.path("total").asInt());
        assertTrue(empty.path("items").isEmpty());

        UUID batch=batch();
        var noDay=mvc.perform(get("/api/v1/finance/day-summary").param("date","2026-09-12")
            .param("batch",batch.toString())).andReturn().getResponse();
        assertEquals(200,noDay.getStatus());
        var day=json.readTree(noDay.getContentAsString());
        assertEquals(batch.toString(),day.path("batch_id").asText());
        assertFalse(day.path("available").asBoolean());
        assertEquals(0,day.path("total").asInt());
        assertEquals(404,mvc.perform(get("/api/v1/finance/day-summary").param("date","2026-09-12")
            .param("batch",UUID.randomUUID().toString())).andReturn().getResponse().getStatus());
    }

    @Test void itemCapDoesNotTruncateTotalsOrMerchantBuckets() throws Exception {
        UUID batch=batch();
        for(int i=0;i<205;i++) add(batch,"meal-"+i,"支出","2026-09-10","1.00","交易成功","午餐");
        var response=mvc.perform(get("/api/v1/finance/day-summary").param("date","2026-09-10")
            .param("batch",batch.toString())).andReturn().getResponse();
        assertEquals(200,response.getStatus(),response.getContentAsString());
        var body=json.readTree(response.getContentAsString());
        assertEquals(205,body.path("total").asInt());
        assertEquals(200,body.path("shown").asInt());
        assertTrue(body.path("truncated").asBoolean());
        assertEquals(205,body.at("/summary/candidate_expense").asInt());
        assertEquals(205,body.at("/merchants/0/group_count").asInt());
        assertEquals(205,body.at("/categories/0/group_count").asInt());
    }

    @Test void conflictingGroupDatesStayVisibleAsAmbiguousOnBothDays() throws Exception {
        UUID batch=batch();
        UUID id=add(batch,"date-conflict","支出","2026-09-10","18.00","交易成功","午餐");
        Map<String,Object> first=Map.of("normalized",Map.of("time","2026-09-10 12:00:00","amount","18.00",
            "status","交易成功","direction","支出"),"raw",Map.of("交易类型","午餐"),"counterparty","测试商户");
        Map<String,Object> second=Map.of("normalized",Map.of("time","2026-09-11 12:00:00","amount","18.00",
            "status","交易成功","direction","支出"),"raw",Map.of("交易类型","午餐"),"counterparty","测试商户");
        db.update("UPDATE finance_groups SET payload=?,observation_count=2 WHERE id=?",
            commands.encode(Map.of("observations",List.of(first,second),"parties",List.of())),id);
        for(String day:List.of("2026-09-10","2026-09-11")) {
            var response=mvc.perform(get("/api/v1/finance/day-summary").param("date",day)
                .param("batch",batch.toString())).andReturn().getResponse();
            assertEquals(200,response.getStatus(),response.getContentAsString());
            var body=json.readTree(response.getContentAsString());
            assertEquals(1,body.path("total").asInt());
            assertEquals(0,body.at("/summary/candidate_expense").asInt());
            assertEquals("ambiguous",body.at("/items/0/reason").asText());
        }
    }

    @Test void longSourceDescriptionIsCappedWithoutGuessing() throws Exception {
        UUID batch=batch();
        UUID id=add(batch,"long-description","支出","2026-09-10","18.00","交易成功","午餐");
        Map<String,Object> observation=Map.of("normalized",Map.of("time","2026-09-10 12:00:00","amount","18.00",
            "status","交易成功","direction","支出"),"raw",Map.of("商品说明","麦".repeat(200)),"counterparty","测试商户");
        db.update("UPDATE finance_groups SET payload=? WHERE id=?",
            commands.encode(Map.of("observations",List.of(observation),"parties",List.of())),id);
        var response=mvc.perform(get("/api/v1/finance/day-summary").param("date","2026-09-10")
            .param("batch",batch.toString())).andReturn().getResponse();
        assertEquals(200,response.getStatus());
        var item=json.readTree(response.getContentAsString()).at("/items/0");
        assertEquals(160,item.path("description").asText().codePointCount(0,item.path("description").asText().length()));
        assertTrue(item.path("description").asText().endsWith("…"));
        assertEquals("商品说明",item.path("description_source").asText());
    }

    private UUID batch() {
        UUID id=UUID.randomUUID();
        db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,?,?,?,?,?)",
            id,id.toString(),"hash",1,0,0);
        return id;
    }

    private UUID add(UUID batch,String transaction,String direction,String date,String amount,String status,String type) {
        UUID id=UUID.randomUUID();
        Map<String,Object> observation=Map.of("normalized",Map.of("time",date+" 12:00:00","amount",amount,
            "status",status,"direction",direction),"raw",Map.of("交易类型",type),"counterparty","测试商户");
        db.update("INSERT INTO finance_groups(id,batch_id,platform,transaction_id,direction,observation_count,variant_count,last_time,search_text,payload) VALUES(?,?,?,?,?,?,?,?,?,?)",
            id,batch,"alipay",transaction,direction,1,1,date+" 12:00:00",transaction,
            commands.encode(Map.of("observations",List.of(observation),"parties",List.of())));
        return id;
    }
}
