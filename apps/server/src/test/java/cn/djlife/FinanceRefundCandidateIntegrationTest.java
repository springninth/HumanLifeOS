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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test", "lifeos.vault-path="})
class FinanceRefundCandidateIntegrationTest {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired CommandBus commands;
    @Autowired ObjectMapper json;
    final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach void reset() {
        assertEquals("lifeos_test", db.queryForObject("SELECT current_database()", String.class));
        db.execute("TRUNCATE finance_reviews,finance_groups,finance_batches,changes,revisions,operations CASCADE");
    }

    UUID batch() {
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO finance_batches(id,source_batch,content_hash,file_count,group_count,observation_count) VALUES(?,?,?,?,?,?)",
            id, id.toString(), "hash", 1, 0, 0);
        return id;
    }

    Map<String,Object> observation(String platform, String merchant, String status, String amount) {
        String column = platform.equals("alipay") ? "商家订单号" : "商户单号";
        return Map.of("raw", Map.of(column, merchant), "normalized", Map.of("status", status, "amount", amount));
    }

    UUID group(UUID batch, String platform, String transaction, String time, List<Map<String,Object>> observations) {
        return group(batch, platform, transaction, time, "支出", observations);
    }

    UUID group(UUID batch, String platform, String transaction, String time, String direction, List<Map<String,Object>> observations) {
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO finance_groups(id,batch_id,platform,transaction_id,direction,observation_count,variant_count,last_time,search_text,payload) VALUES(?,?,?,?,?,?,?,?,?,?)",
            id, batch, platform, transaction, direction, observations.size(), 1, time, "synthetic",
            commands.encode(Map.of("observations", observations, "parties", List.of())));
        return id;
    }

    JsonNode get(UUID id) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/finance/groups/" + id + "/refund-candidates")).GET().build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return json.readTree(response.body());
    }

    long count(String table) { return db.queryForObject("SELECT count(*) FROM " + table, Long.class); }

    @Test void deduplicatesCopiesAndExcludesPlaceholdersIncomeOtherBatchesAndPlatforms() throws Exception {
        UUID batch = batch(), otherBatch = batch();
        UUID refund = group(batch, "alipay", "refund", "2026-09-23 12:00", List.of(
            observation("alipay", " ORDER-1 ", "退款成功", "8.00"), observation("alipay", "ORDER-1", "退款成功", "8.00")));
        UUID candidate = group(batch, "alipay", "payment", "2026-09-22 12:00", List.of(
            observation("alipay", "ORDER-1", "交易成功", "20.00"), observation("alipay", "ORDER-1", "交易成功", "20.00")));
        group(batch, "alipay", "incoming-red-packet", "2026-09-22 13:00", "收入",
            List.of(observation("alipay", "ORDER-1", "交易成功", "20.00")));
        UUID hintedExpense = group(batch, "alipay", "expense-with-refund-status", "2026-09-22 11:00", "支出",
            List.of(observation("alipay", "ORDER-1", "退款成功", "20.00")));
        group(otherBatch, "alipay", "other-batch", "2026-09-22 11:00", List.of(observation("alipay", "ORDER-1", "交易成功", "20.00")));
        group(batch, "wechat", "other-platform", "2026-09-22 11:00", List.of(observation("wechat", "ORDER-1", "交易成功", "20.00")));
        group(batch, "alipay", "same-native", "2026-09-22 11:00", List.of(observation("alipay", "ORDER-1", "交易成功", "20.00")));
        // A matching native ID must be excluded even if a different group direction allows it in storage.
        db.update("UPDATE finance_groups SET transaction_id='refund',direction='收入' WHERE transaction_id='same-native'");
        for (String placeholder : List.of("/", "-", "--", "—", " \u3000 ", "无", "暂无", "0", "1"))
            group(batch, "alipay", "placeholder-" + UUID.randomUUID(), "2026-09-22 10:00", List.of(observation("alipay", placeholder, "交易成功", "20.00")));
        String before = db.queryForObject("SELECT string_agg(payload, '|' ORDER BY id) FROM finance_groups", String.class);
        long changes = count("changes"), reviews = count("finance_reviews");
        JsonNode result = get(refund);
        assertEquals("same_merchant_order_hint_only", result.path("mode").asText());
        assertEquals("matched", result.path("reason").asText());
        assertEquals(refund.toString(), result.path("group_id").asText());
        assertEquals(batch.toString(), result.path("batch_id").asText());
        assertEquals(2, result.at("/summary/candidate_count").asInt());
        assertEquals(2, result.at("/summary/shown").asInt());
        assertFalse(result.at("/summary/truncated").asBoolean());
        assertEquals(candidate.toString(), result.at("/items/0/group_id").asText());
        assertEquals(hintedExpense.toString(), result.at("/items/1/group_id").asText());
        assertEquals(2, result.at("/items/0/observation_count").asInt());
        assertEquals(1, result.at("/items/0/amounts").size());
        assertEquals("same_merchant_order", result.at("/items/0/match_kind").asText());
        assertFalse(result.toString().contains("ORDER-1"));
        assertEquals(before, db.queryForObject("SELECT string_agg(payload, '|' ORDER BY id) FROM finance_groups", String.class));
        assertEquals(changes, count("changes"));
        assertEquals(reviews, count("finance_reviews"));
    }

    @Test void distinguishesNoHintNoOrderAndNoMatchAndCapsStableCandidates() throws Exception {
        UUID batch = batch();
        UUID noHint = group(batch, "wechat", "ordinary", "2026-09-23", List.of(observation("wechat", "MERCHANT-001", "交易成功", "1.00")));
        UUID noOrder = group(batch, "wechat", "refund-no-order", "2026-09-23", List.of(observation("wechat", "暂无", "退款", "1.00")));
        UUID shortOrder = group(batch, "wechat", "refund-short-order", "2026-09-23", List.of(observation("wechat", "1", "退款", "1.00")));
        UUID noMatch = group(batch, "wechat", "refund-no-match", "2026-09-23", List.of(observation("wechat", "UNKNOWN", "退款", "1.00")));
        assertEquals("not_refund_hint", get(noHint).path("reason").asText());
        assertEquals("no_merchant_order", get(noOrder).path("reason").asText());
        assertEquals("no_merchant_order", get(shortOrder).path("reason").asText());
        assertEquals("no_match", get(noMatch).path("reason").asText());
        UUID refund = group(batch, "wechat", "refund-many", "2026-09-23", List.of(observation("wechat", "MERCHANT-001", "退款", "1.00")));
        var expected = new ArrayList<UUID>();
        for (int i = 0; i < 24; i++) expected.add(group(batch, "wechat", "payment-" + i, String.format("2026-09-%02d", i + 1),
            List.of(observation("wechat", "MERCHANT-001", "交易成功", "1.00"))));
        JsonNode result = get(refund);
        assertEquals("matched", result.path("reason").asText());
        assertEquals(25, result.at("/summary/candidate_count").asInt()); // includes the ordinary group
        assertEquals(20, result.at("/summary/shown").asInt());
        assertTrue(result.at("/summary/truncated").asBoolean());
        assertEquals(20, result.path("items").size());
        assertEquals(expected.get(23).toString(), result.at("/items/0/group_id").asText());
        assertEquals(result, get(refund));
    }

    @Test void wechatMerchantAliasMatchesButPlatformTransactionNumberDoesNot() throws Exception {
        UUID batch = batch();
        UUID refund = group(batch, "wechat", "refund-native", "2026-09-23", List.of(observation("wechat", " MERCHANT-001 ", "退款", "3.00")));
        UUID alias = group(batch, "wechat", "payment-native", "2026-09-22", List.of(Map.of(
            "raw", Map.of("商家订单号", "MERCHANT-001", "微信交易单号", "other"),
            "normalized", Map.of("status", "交易成功", "amount", "3.00"))));
        group(batch, "wechat", "native-only", "2026-09-21", List.of(Map.of(
            "raw", Map.of("商家订单号", "/", "微信交易单号", "MERCHANT-001"),
            "normalized", Map.of("status", "交易成功", "amount", "3.00"))));
        JsonNode result = get(refund);
        assertEquals(1, result.at("/summary/candidate_count").asInt());
        assertEquals(alias.toString(), result.at("/items/0/group_id").asText());
    }
}
