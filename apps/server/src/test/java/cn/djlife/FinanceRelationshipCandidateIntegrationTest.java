package cn.djlife;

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
class FinanceRelationshipCandidateIntegrationTest {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired CommandBus commands;
    @Autowired ObjectMapper json;

    @BeforeEach void reset() {
        assertEquals("lifeos_test", db.queryForObject("SELECT current_database()", String.class));
        db.execute("TRUNCATE finance_reviews,finance_groups,finance_batches,changes,revisions,operations CASCADE");
    }

    @Test void endpointIsReadOnlyAndSummaryCoversAllPages() throws Exception {
        UUID batch = UUID.randomUUID();
        db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,?,?,?,?,?)",
            batch, batch.toString(), "hash", 1, 0, 0);
        group(batch, "alipay", "收入", "退款成功", "退款", "2026-09-22 10:00:00", "8.00", "ORDER-001");
        group(batch, "alipay", "支出", "交易成功", "消费", "2026-09-21 10:00:00", "20.00", "ORDER-001");
        group(batch, "wechat", "支出", "交易成功", "消费", "2026-09-21 10:01:00", "20.00", "OTHER-001");
        long before = db.queryForObject("SELECT count(*) FROM finance_reviews", Long.class);
        JsonNode page = get(batch, 0);
        assertEquals("relationship_candidates_only", page.path("mode").asText());
        assertEquals(2, page.path("total").asInt());
        assertEquals(2, page.at("/summary/candidate_count").asInt());
        assertEquals(1, page.at("/summary/by_kind/refund_link").asInt());
        assertEquals(1, page.at("/summary/by_kind/cross_platform_same_amount").asInt());
        assertEquals("none", page.at("/items/0/net_effect").asText());
        JsonNode beyond = get(batch, 100);
        assertEquals(2, beyond.at("/summary/candidate_count").asInt());
        assertEquals(0, beyond.path("items").size());
        assertEquals(page, get(batch, 0));
        assertEquals(before, db.queryForObject("SELECT count(*) FROM finance_reviews", Long.class));
    }

    private UUID group(UUID batch, String platform, String direction, String status, String type,
                       String time, String amount, String order) {
        UUID id = UUID.randomUUID();
        String orderColumn = platform.equals("alipay") ? "商家订单号" : "商户单号";
        Map<String,Object> observation = Map.of("normalized", Map.of("time", time, "amount", amount, "status", status),
            "raw", Map.of(orderColumn, order, "交易类型", type));
        db.update("INSERT INTO finance_groups(id,batch_id,platform,transaction_id,direction,observation_count,variant_count,last_time,search_text,payload) VALUES(?,?,?,?,?,?,?,?,?,?)",
            id, batch, platform, id.toString(), direction, 2, 1, time, "synthetic",
            commands.encode(Map.of("observations", List.of(observation, observation), "parties", List.of())));
        return id;
    }

    private JsonNode get(UUID batch, int offset) throws Exception {
        String url = "http://127.0.0.1:" + port + "/api/v1/finance/relationship-candidates?batch=" + batch + "&offset=" + offset;
        var response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
            HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return json.readTree(response.body());
    }
}
