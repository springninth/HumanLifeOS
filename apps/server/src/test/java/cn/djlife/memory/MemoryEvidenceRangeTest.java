package cn.djlife.memory;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class MemoryEvidenceRangeTest {
    @Test void repeatedSourceUsesLatestDateRegardlessOfEvidenceOrder() {
        var older=source("same", "2026-10-22");
        var newer=source("same", "2026-10-28");
        var other=source("other", "2026-10-25");
        var first=MemoryEvidence.observationRange(List.of(older,newer,other));
        var reversed=MemoryEvidence.observationRange(List.of(other,newer,older));
        assertEquals(first,reversed);
        assertEquals("2026-10-25",first.get("from"));
        assertEquals("2026-10-28",first.get("to"));
        assertEquals(2,first.get("independent_sources"));
    }

    private static Map<String,Object> source(String key,String date) {
        return Map.of("source_review_state","current","source_date",date,"source_reference",Map.of("type","capture","id",key),"independent_key",key);
    }
}
