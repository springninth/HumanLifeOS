package cn.djlife;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.datasource.url=jdbc:postgresql://127.0.0.1:54339/lifeos_test","lifeos.vault-path="})
class CollectionContextIntegrationTest {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    final HttpClient client=HttpClient.newHttpClient();
    final List<UUID> links=new ArrayList<>(),events=new ArrayList<>(),finance=new ArrayList<>(),collections=new ArrayList<>();

    record Response(int status,JsonNode body) {}

    @AfterEach void cleanup() {
        for (UUID id:links) db.update("DELETE FROM record_links WHERE id=?",id);
        for (UUID id:events) db.update("DELETE FROM daily_events WHERE id=?",id);
        for (UUID id:finance) db.update("DELETE FROM finance_manual_records WHERE id=?",id);
        for (UUID id:collections) db.update("DELETE FROM collections WHERE id=?",id);
    }

    private void isolatedDatabase() {
        assertEquals("lifeos_test",db.queryForObject("SELECT current_database()",String.class));
    }
    private UUID collection() {
        UUID id=UUID.randomUUID();
        db.update("INSERT INTO collections(id,title,kind,notes) VALUES(?,'context test','other','')",id);
        collections.add(id);
        return id;
    }
    private UUID event(UUID collection,String date,String title,boolean deleted) {
        UUID id=UUID.randomUUID();
        db.update("INSERT INTO daily_events(id,event_date,category,title,body,status,collection_id,deleted_at) " +
            "VALUES(?,?::date,'生活',?,'真实事件','occurred',?,CASE WHEN ? THEN now() ELSE NULL END)",id,date,title,collection,deleted);
        events.add(id);
        return id;
    }
    private UUID money(UUID collection,String date,String title,boolean deleted) {
        UUID id=UUID.randomUUID();
        db.update("INSERT INTO finance_manual_records(id,event_date,title,kind,amount,category,note,collection_id,deleted_at) " +
            "VALUES(?,?::date,?,'expense',38.50,'日常','手工事实',?,CASE WHEN ? THEN now() ELSE NULL END)",id,date,title,collection,deleted);
        finance.add(id);
        return id;
    }
    private void link(UUID event,UUID money,boolean deleted) {
        UUID id=UUID.randomUUID();
        db.update("INSERT INTO record_links(id,left_type,left_id,right_type,right_id,deleted_at) " +
            "VALUES(?,'event',?,'finance_manual_record',?,CASE WHEN ? THEN now() ELSE NULL END)",id,event,money,deleted);
        links.add(id);
    }
    private Response get(UUID id,String query) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/collections/"+id+"/context"+query)).GET().build();
        var response=client.send(request,HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(),json.readTree(response.body()));
    }
    private JsonNode item(JsonNode items,UUID id) {
        for (var item:items) if (id.toString().equals(item.path("id").asText())) return item;
        fail("Missing "+id+" in "+items); return null;
    }

    @Test void explicitRelationsDeduplicateAndExcludeSoftDeletedRows() throws Exception {
        isolatedDatabase();
        UUID collection=collection(),other=collection();
        UUID recent=event(collection,"2026-10-10","近期事件",false);
        UUID earlier=event(collection,"2026-10-09","较早事件",false);
        UUID deletedEvent=event(collection,"2026-10-11","已删除事件",true);
        UUID outside=event(other,"2026-10-12","其他集合事件",false);
        UUID direct=money(collection,"2026-10-11","直接关联",false);
        UUID linked=money(null,"2026-10-10","经事件关联",false);
        UUID both=money(collection,"2026-10-09","两种路径关联",false);
        UUID deletedMoney=money(collection,"2026-10-12","已删除财务",true);
        UUID unavailable=money(null,"2026-10-08","仅失效路径",false);
        link(recent,linked,false);
        link(earlier,linked,false);
        link(recent,both,false);
        link(recent,deletedMoney,false);
        link(deletedEvent,unavailable,false);
        link(earlier,unavailable,true);
        link(outside,unavailable,false);

        var eventsResult=get(collection,"?kind=events&offset=0&limit=1");
        assertEquals(200,eventsResult.status(),eventsResult.body().toString());
        assertEquals("events",eventsResult.body().path("kind").asText());
        assertEquals(2,eventsResult.body().path("total").asInt());
        assertEquals(1,eventsResult.body().path("limit").asInt());
        assertEquals(recent.toString(),eventsResult.body().at("/items/0/id").asText());
        assertEquals(collection.toString(),eventsResult.body().at("/items/0/collection_id").asText());
        assertEquals("occurred",eventsResult.body().at("/items/0/status").asText());
        assertEquals("真实事件",eventsResult.body().at("/items/0/body").asText());
        assertEquals(earlier.toString(),get(collection,"?kind=events&offset=1&limit=1").body().at("/items/0/id").asText());

        var first=get(collection,"?kind=finance&offset=0&limit=2");
        assertEquals(200,first.status(),first.body().toString());
        assertEquals(3,first.body().path("total").asInt());
        assertEquals(0,first.body().path("offset").asInt());
        assertEquals(direct.toString(),first.body().at("/items/0/id").asText());
        assertEquals(linked.toString(),first.body().at("/items/1/id").asText());
        assertTrue(first.body().at("/items/0/directly_linked").asBoolean());
        assertEquals(0,first.body().at("/items/0/related_events").size());
        assertFalse(first.body().at("/items/1/directly_linked").asBoolean());
        assertEquals(0,new java.math.BigDecimal("38.50").compareTo(first.body().at("/items/1/amount").decimalValue()));
        assertEquals(2,first.body().at("/items/1/related_events").size());
        assertEquals(recent.toString(),first.body().at("/items/1/related_events/0/id").asText());
        assertEquals(earlier.toString(),first.body().at("/items/1/related_events/1/id").asText());
        assertEquals("近期事件",first.body().at("/items/1/related_events/0/title").asText());
        assertEquals("2026-10-10",first.body().at("/items/1/related_events/0/event_date").asText());
        var second=get(collection,"?kind=finance&offset=2&limit=2").body();
        assertEquals(3,second.path("total").asInt());
        assertEquals(1,second.path("items").size());
        assertEquals(both.toString(),second.at("/items/0/id").asText());
        assertTrue(second.at("/items/0/directly_linked").asBoolean());
        assertEquals(recent.toString(),second.at("/items/0/related_events/0/id").asText());
        assertEquals(1,second.at("/items/0/related_events").size());
        assertEquals(0,get(collection,"?kind=finance&offset=3&limit=2").body().path("items").size());
    }

    @Test void archivedAndEmptyCollectionsRemainReadableAndInputsAreValidated() throws Exception {
        isolatedDatabase();
        UUID archived=collection(),empty=collection(),activeEvent=event(archived,"2026-10-09","仍有效",false);
        money(archived,"2026-10-09","仍有效金额",false);
        db.update("UPDATE collections SET deleted_at=now() WHERE id=?",archived);
        assertEquals(activeEvent.toString(),get(archived,"?kind=events").body().at("/items/0/id").asText());
        assertEquals(1,get(archived,"?kind=finance").body().path("total").asInt());
        var noItems=get(empty,"?kind=events");
        assertEquals(200,noItems.status());
        assertEquals(0,noItems.body().path("total").asInt());
        assertEquals(0,noItems.body().path("items").size());
        assertEquals(404,get(UUID.randomUUID(),"?kind=events").status());
        for (String query:List.of("?kind=unknown","?kind=finance&offset=-1","?kind=events&limit=0",
            "?kind=events&limit=51","?kind=finance&offset=abc","?offset=0"))
            assertEquals(400,get(empty,query).status(),query);
    }
}
