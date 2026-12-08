package cn.djlife.understanding;

import cn.djlife.platform.*;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** No database/model calls: money boundaries and independent audit-write ordering. */
class UnderstandingMoneyAuditTest {
    final ObjectMapper json=new ObjectMapper();
    @Test void normalizesOnlyUnambiguousDecimalOrRmbFormatting() {
        for(String amount:List.of("20","20.0","20.00","20元","人民币20元","¥20.00","￥20.0","CNY 20"," 20 块 "))assertEquals("20.00",UnderstandingMoney.normalize(json.valueToTree(amount)),amount);
        assertEquals("20.00",UnderstandingMoney.normalize(json.valueToTree(20)));
        assertNull(UnderstandingMoney.normalize(json.nullNode()));
        for(String amount:List.of("约20元","20元左右","预算20","二十元","20美元","$20","20元或30元","-20元","0","0.001元","1234567890123","NaN",""))assertThrows(ApiException.class,()->UnderstandingMoney.normalize(json.valueToTree(amount)),amount);
    }
    @Test void businessValidationFailureOccursAfterIndependentStructuredSnapshotWrite() {
        var service=mock(RecordUnderstandingService.class);var provider=mock(UnderstandingProvider.class);
        UUID id=UUID.randomUUID(),token=UUID.randomUUID();JsonNode raw=json.valueToTree(Map.of("candidates",List.of(Map.of("finance",Map.of("amount","二十元")))));
        when(service.claim()).thenReturn(Map.of("id",id.toString(),"lease_token",token.toString(),"source_text","合成测试正文。","schema_version",1));when(service.modelContext(anyMap())).thenReturn("synthetic context");
        try { when(provider.understand(anyString(),anyString(),eq(1))).thenReturn(raw); }catch(Exception e){throw new IllegalStateException(e);}
        doThrow(new ApiException(400,"INVALID_UNDERSTANDING_OUTPUT","模型金额无效")).when(service).complete(id,token,raw);
        var worker=new RecordUnderstandingWorker(service,provider,false);
        try { assertTrue(worker.runOne());var order=inOrder(service);order.verify(service).claim();order.verify(service).modelContext(anyMap());order.verify(service).preserveOutput(id,token,raw);order.verify(service).complete(id,token,raw);order.verify(service).failed(id,token,"INVALID_UNDERSTANDING_OUTPUT","模型金额无效",false); }
        finally { worker.close(); }
    }
    @Test void auditWriteIsSourceJobAndLeaseScopedAndRejectsNonStructuredOrOversizedData() throws Exception {
        JdbcTemplate db=mock(JdbcTemplate.class);var service=new RecordUnderstandingService(db,new CommandBus(db,json),json,mock(ComposedFacts.class),mock(UnderstandingProvider.class),mock(cn.djlife.memory.MemoryUnderstanding.class),mock(ChunkJobs.class),mock(AssociationUnderstanding.class));
        UUID id=UUID.randomUUID(),token=UUID.randomUUID();JsonNode raw=json.valueToTree(Map.of("candidates",List.of(Map.of("finance",Map.of("amount","20元")))));
        service.preserveOutput(id,token,raw);verify(db).update("UPDATE understanding_jobs SET output_json=?::jsonb,updated_at=now() WHERE id=? AND status='running' AND lease_token=?",raw.toString(),id,token);
        var annotation=RecordUnderstandingService.class.getMethod("preserveOutput",UUID.class,UUID.class,JsonNode.class).getAnnotation(Transactional.class);assertEquals(Propagation.REQUIRES_NEW,annotation.propagation());
        clearInvocations(db);assertThrows(ApiException.class,()->service.preserveOutput(id,token,json.valueToTree("not structured")));assertThrows(ApiException.class,()->service.preserveOutput(id,token,json.valueToTree(Map.of("large","测".repeat(70000)))));verifyNoInteractions(db);
    }
}
