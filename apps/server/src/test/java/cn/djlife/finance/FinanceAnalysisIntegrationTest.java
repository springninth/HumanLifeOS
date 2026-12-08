package cn.djlife.finance;

import cn.djlife.platform.CommandBus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test", "lifeos.vault-path="})
class FinanceAnalysisIntegrationTest {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired CommandBus commands;
    @Autowired ObjectMapper json;

    @BeforeEach void reset() {
        assertEquals("lifeos_test", db.queryForObject("SELECT current_database()", String.class));
        db.execute("TRUNCATE finance_reviews,finance_groups,finance_batches,changes,revisions,operations CASCADE");
    }

    @Test void apiReturnsTraceableAggregatesWithoutChangingStagedEvidence() throws Exception {
        UUID batch = UUID.randomUUID();
        db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,?,?,?,?,?)",
            batch, batch.toString(), "hash", 1, 3, 4);
        UUID meal = add(batch, "meal", "支出", "2026-09-10", "18.00", "交易成功", "午餐", 2);
        UUID transfer = add(batch, "transfer", "支出", "2026-09-10", "50.00", "交易成功", "转账", 1);
        UUID refund = add(batch, "refund", "收入", "2026-09-11", "5.00", "退款成功", "退款", 1);
        String before = db.queryForObject("SELECT string_agg(payload,'|' ORDER BY id) FROM finance_groups", String.class);
        var response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(
            "http://127.0.0.1:" + port + "/api/v1/finance/analysis?batch=" + batch + "&from=2026-09-01&to=2026-09-30"))
            .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        JsonNode body = json.readTree(response.body());
        assertEquals(0, new java.math.BigDecimal(body.at("/summary/candidate_expense").asText())
            .compareTo(new java.math.BigDecimal("18.00")));
        assertEquals(4, body.at("/summary/source_count").asInt());
        assertEquals(3, body.at("/summary/dedup_group_count").asInt());
        assertEquals(1, body.at("/summary/duplicate_observation_count").asInt());
        assertEquals(meal.toString(), body.at("/monthly/0/group_ids/0").asText());
        assertEquals("餐饮", body.at("/categories/0/key").asText());
        assertEquals("2026-09-10", body.at("/daily/0/key").asText());
        assertEquals(transfer.toString(), body.at("/exclusions/1/group_ids/0").asText());
        assertEquals(refund.toString(), body.at("/exclusions/2/group_ids/0").asText());
        assertEquals(before, db.queryForObject("SELECT string_agg(payload,'|' ORDER BY id) FROM finance_groups", String.class));
        assertEquals(0L, db.queryForObject("SELECT count(*) FROM finance_reviews", Long.class));
    }

    private UUID add(UUID batch, String transaction, String direction, String date, String amount,
                     String status, String type, int copies) {
        UUID id = UUID.randomUUID();
        Map<String,Object> observation = Map.of("normalized", Map.of("time", date + " 12:00:00", "amount", amount,
            "status", status, "direction", direction), "raw", Map.of("交易类型", type), "counterparty", "测试商户");
        db.update("INSERT INTO finance_groups(id,batch_id,platform,transaction_id,direction,observation_count,variant_count,last_time,search_text,payload) VALUES(?,?,?,?,?,?,?,?,?,?)",
            id, batch, "alipay", transaction, direction, copies, 1, date + " 12:00:00", transaction,
            commands.encode(Map.of("observations", java.util.Collections.nCopies(copies, observation), "parties", List.of())));
        return id;
    }
}
