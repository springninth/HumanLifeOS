package cn.djlife.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PGobject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class CommandBusJsonNormalizationTest {
    private static PGobject pg(String type,String value) throws Exception {
        var object=new PGobject();object.setType(type);object.setValue(value);return object;
    }

    @Test void jsonAndJsonbKeepDefaultTreeSemanticsForNestedUnicodeNullAndNumbers() throws Exception {
        List<String> documents=List.of(
            "{\"nested\":{\"名称\":\"早餐 🥣\",\"escaped\":\"\\u4e2d\\u6587\",\"empty\":null},\"values\":[true,false,0,-1,2147483648,9223372036854775808,12.50,1.25e3]}",
            "[null,{\"心率\":72},\"日记\"]","null","true","42","12.50","\"你好 🌱\"");
        for(String type:List.of("json","jsonb"))for(String document:documents) {
            JsonNode expected=new ObjectMapper().readTree(document);
            Object actual=CommandBus.normalize(Map.of("payload",pg(type,document))).get("payload");
            assertInstanceOf(JsonNode.class,actual);
            assertEquals(expected,actual,type+": "+document);
        }
    }

    @Test void sqlNullAndNonJsonPgValuesRemainUnchangedAndMalformedJsonStillFails() throws Exception {
        var other=pg("inet","127.0.0.1");
        var row=new LinkedHashMap<String,Object>();row.put("payload",null);row.put("address",other);
        var normalized=CommandBus.normalize(row);
        assertTrue(normalized.containsKey("payload"));assertNull(normalized.get("payload"));
        assertSame(other,normalized.get("address"));
        assertThrows(IllegalStateException.class,()->CommandBus.normalize(Map.of("payload",pg("jsonb","{broken"))));
    }

    @Test void concurrentReadsKeepTheirOwnTreesAndDoNotLeakMutations() throws Exception {
        var executor=Executors.newFixedThreadPool(8);
        try {
            var tasks=new ArrayList<Callable<Void>>();
            for(int worker=0;worker<32;worker++) {
                final int id=worker;
                tasks.add(()->{
                    String document="{\"id\":"+id+",\"nested\":{\"正文\":\"生活 🌱\",\"value\":null},\"numbers\":[1,2147483648,12.5]}";
                    JsonNode expected=new ObjectMapper().readTree(document);
                    PGobject source=pg("jsonb",document);
                    for(int iteration=0;iteration<40;iteration++) {
                        var tree=(ObjectNode)CommandBus.normalize(Map.of("payload",source)).get("payload");
                        assertEquals(expected,tree);
                        tree.put("id",-1);((ObjectNode)tree.get("nested")).put("正文","changed");
                    }
                    return null;
                });
            }
            for(var result:executor.invokeAll(tasks,30,TimeUnit.SECONDS))result.get();
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10,TimeUnit.SECONDS));
        }
    }
}
