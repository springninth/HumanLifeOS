package cn.djlife.finance;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.MOCK,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
@AutoConfigureMockMvc
class FinanceImportIntegrationTest {
    static final Path financeRoot=Path.of(System.getProperty("user.dir"),".runtime","finance-upload-test-"+UUID.randomUUID()).toAbsolutePath();
    @DynamicPropertySource static void config(DynamicPropertyRegistry registry){
        registry.add("lifeos.finance-root",()->financeRoot.toString());
        registry.add("lifeos.project-root",()->System.getenv().getOrDefault("LIFEOS_PROJECT_ROOT",
            Path.of(System.getProperty("user.dir"),"../..").toAbsolutePath().normalize().toString()));
    }
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    static final byte[] CSV=("微信支付账单明细\n交易时间,交易类型,交易对方,商品,收/支,金额(元),当前状态,交易单号\n"
        +"2026-09-28 12:00:00,商户消费,商店,午饭,支出,18.00,支付成功,wx-1\n"
        +"2026-10-01 15:00:00,商户消费,商店,晚饭,支出,21.00,支付成功,wx-2\n")
        .getBytes(StandardCharsets.UTF_8);

    @BeforeEach void reset(){
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
        db.execute("TRUNCATE finance_reviews,finance_groups,finance_batches,changes,revisions,operations CASCADE");
    }

    @Test void uploadDuplicateStageAndFindBothOriginalTransactionDays() throws Exception {
        var file=new MockMultipartFile("files","微信支付账单.csv","text/csv",CSV);
        var response=mvc.perform(multipart("/api/v1/finance/imports").file(file)).andReturn().getResponse();
        assertEquals(200,response.getStatus(),response.getContentAsString());
        var body=json.readTree(response.getContentAsString());String name=body.path("batch_name").asText();
        assertEquals("2026-09-28",body.path("from").asText());
        assertEquals("2026-10-01",body.path("to").asText());
        assertEquals(2,body.path("row_count").asInt());
        assertArrayEquals(CSV,Files.readAllBytes(financeRoot.resolve(name).resolve("originals/微信支付账单.csv")));
        var duplicate=mvc.perform(multipart("/api/v1/finance/imports").file(file)).andReturn().getResponse();
        assertEquals(200,duplicate.getStatus());
        assertEquals(name,json.readTree(duplicate.getContentAsString()).path("batch_name").asText());
        assertTrue(json.readTree(duplicate.getContentAsString()).path("duplicate").asBoolean());
        var stage=mvc.perform(post("/api/v1/finance/imports/{name}/stage",name)
            .header("Idempotency-Key",UUID.randomUUID().toString())).andReturn().getResponse();
        assertEquals(200,stage.getStatus(),stage.getContentAsString());
        assertEquals(2,db.queryForObject("SELECT count(*) FROM finance_groups",Integer.class));
        var day=mvc.perform(get("/api/v1/finance/day-batches").param("date","2026-09-28")).andReturn().getResponse();
        assertEquals(200,day.getStatus());
        assertEquals(1,json.readTree(day.getContentAsString()).path("items").size());
        assertEquals(1,json.readTree(day.getContentAsString()).at("/items/0/day_group_count").asInt());
    }

    @Test void rejectUnsupportedAndMalformedWithoutPublishingBatch() throws Exception {
        var zip=mvc.perform(multipart("/api/v1/finance/imports").file(
            new MockMultipartFile("files","微信账单.zip","application/zip",new byte[]{1,2}))).andReturn().getResponse();
        assertEquals(415,zip.getStatus());
        var malformed=mvc.perform(multipart("/api/v1/finance/imports").file(
            new MockMultipartFile("files","微信账单.csv","text/csv","hello".getBytes(StandardCharsets.UTF_8)))).andReturn().getResponse();
        assertEquals(422,malformed.getStatus(),malformed.getContentAsString());
        try(var stream=Files.list(financeRoot)){
            assertEquals(0,stream.filter(p->Files.exists(p.resolve("manifest.json"))).count());
        }
    }
}
