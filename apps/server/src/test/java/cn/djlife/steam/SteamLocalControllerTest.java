package cn.djlife.steam;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SteamLocalControllerTest {
    @Test void daysAggregatesLatestSnapshotsWithoutFillingEmptyDates() {
        SteamLocalReader reader = mock(SteamLocalReader.class);
        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.queryForList(contains("FROM steam_local_snapshots WHERE account_name=?"), eq("zijiang666")))
            .thenReturn(List.of(Map.of("id", 30L, "observed_at", "2026-09-30T03:00:00Z",
                "game_count", 2, "installed_count", 2, "playtime_known_count", 2)));
        when(db.queryForList(contains("FROM steam_local_snapshots WHERE account_name=?"), eq("bigorange")))
            .thenReturn(List.of(Map.of("id", 40L, "observed_at", "2026-09-30T04:00:00Z",
                "game_count", 1, "installed_count", 1, "playtime_known_count", 1)));
        when(db.queryForList(contains("FROM steam_local_games WHERE snapshot_id=?"), eq(30L))).thenReturn(List.of(
            Map.of("appid", 1, "name", "A", "last_played_at", "2026-09-29T16:00:00Z"),
            Map.of("appid", 2, "name", "B", "last_played_at", "2026-10-01T12:00:00Z")));
        when(db.queryForList(contains("FROM steam_local_games WHERE snapshot_id=?"), eq(40L))).thenReturn(List.of(
            Map.of("appid", 3, "name", "C", "last_played_at", "2026-09-30T15:59:59Z")));

        Map<String, Object> result = new SteamLocalController(reader, db, new ObjectMapper())
            .days("2026-09-29", "2026-10-02");
        assertEquals(true, result.get("available"));
        assertEquals(List.of(Map.of("date", "2026-09-30", "count", 2),
            Map.of("date", "2026-10-01", "count", 1)), result.get("items"));
        assertFalse(result.toString().contains("account"));
    }

    @Test void daysRejectsInvalidOrOversizedRangesAndNeverFallsBackToOldSnapshot() {
        SteamLocalReader reader = mock(SteamLocalReader.class);
        JdbcTemplate db = mock(JdbcTemplate.class);
        SteamLocalController controller = new SteamLocalController(reader, db, new ObjectMapper());
        assertEquals(400, assertThrows(cn.djlife.platform.ApiException.class,
            () -> controller.days("2026-10-02", "2026-10-01")).status);
        assertEquals(400, assertThrows(cn.djlife.platform.ApiException.class,
            () -> controller.days("2026-01-01", "2027-01-02")).status);
        assertEquals(400, assertThrows(cn.djlife.platform.ApiException.class,
            () -> controller.days("2026-02-30", "2026-03-01")).status);

        when(db.queryForList(contains("FROM steam_local_snapshots WHERE account_name=?"), eq("zijiang666")))
            .thenReturn(List.of(Map.of("id", 51L, "observed_at", "2026-09-30T03:00:00Z",
                "game_count", 0, "installed_count", 0, "playtime_known_count", 0)));
        when(db.queryForList(contains("FROM steam_local_snapshots WHERE account_name=?"), eq("bigorange")))
            .thenReturn(List.of());
        when(db.queryForList(contains("FROM steam_local_games WHERE snapshot_id=?"), eq(51L))).thenReturn(List.of());
        assertEquals(List.of(), controller.days("2026-09-01", "2026-09-30").get("items"));
        verify(db, never()).queryForList(contains("FROM steam_local_games WHERE snapshot_id=?"), eq(50L));
    }

    @Test void dayUsesShanghaiBoundaryAndKeepsAccountsSeparate() {
        SteamLocalReader reader = mock(SteamLocalReader.class);
        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.queryForList(contains("FROM steam_local_snapshots WHERE account_name=?"), eq("zijiang666")))
            .thenReturn(List.of(Map.of("id", 10L, "observed_at", "2026-09-30T03:00:00Z",
                "game_count", 2, "installed_count", 2, "playtime_known_count", 2)));
        when(db.queryForList(contains("FROM steam_local_snapshots WHERE account_name=?"), eq("bigorange")))
            .thenReturn(List.of(Map.of("id", 20L, "observed_at", "2026-09-30T04:00:00Z",
                "game_count", 1, "installed_count", 1, "playtime_known_count", 1)));
        when(db.queryForList(contains("FROM steam_local_games WHERE snapshot_id=?"), eq(10L))).thenReturn(List.of(
            Map.of("appid", 1, "name", "Before boundary", "last_played_at", "2026-09-29T15:59:59Z"),
            Map.of("appid", 2, "name", "Shanghai day", "last_played_at", "2026-09-29T16:00:00Z")));
        when(db.queryForList(contains("FROM steam_local_games WHERE snapshot_id=?"), eq(20L))).thenReturn(List.of(
            Map.of("appid", 3, "name", "Other account", "last_played_at", "2026-09-30T15:59:59Z")));

        Map<String, Object> result = new SteamLocalController(reader, db, new ObjectMapper()).day("2026-09-30");
        assertEquals(true, result.get("available"));
        List<?> items = (List<?>) result.get("items");
        assertEquals(2, items.size());
        assertEquals("zijiang666", ((Map<?, ?>) items.get(0)).get("account"));
        assertEquals("bigorange", ((Map<?, ?>) items.get(1)).get("account"));
        assertFalse(result.toString().contains("Before boundary"));
        verify(db).queryForList(contains("FROM steam_local_games WHERE snapshot_id=?"), eq(10L));
        verify(db).queryForList(contains("FROM steam_local_games WHERE snapshot_id=?"), eq(20L));
    }

    @Test void dayUsesOnlyLatestSnapshotPerAccountAndCanReturnNoMatches() {
        SteamLocalReader reader = mock(SteamLocalReader.class);
        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.queryForList(contains("FROM steam_local_snapshots WHERE account_name=?"), eq("zijiang666")))
            .thenReturn(List.of(Map.of("id", 99L, "observed_at", "2026-09-30T08:00:00Z",
                "game_count", 0, "installed_count", 0, "playtime_known_count", 0)));
        when(db.queryForList(contains("FROM steam_local_snapshots WHERE account_name=?"), eq("bigorange")))
            .thenReturn(List.of());
        when(db.queryForList(contains("FROM steam_local_games WHERE snapshot_id=?"), eq(99L))).thenReturn(List.of());

        Map<String, Object> result = new SteamLocalController(reader, db, new ObjectMapper()).day("2026-09-30");
        assertEquals(true, result.get("available"));
        assertEquals(List.of(), result.get("items"));
        verify(db, never()).queryForList(contains("FROM steam_local_games WHERE snapshot_id=?"), eq(98L));
        assertThrows(cn.djlife.platform.ApiException.class,
            () -> new SteamLocalController(reader, db, new ObjectMapper()).day("2026-02-30"));
        assertThrows(cn.djlife.platform.ApiException.class,
            () -> new SteamLocalController(reader, db, new ObjectMapper()).day("2026-9-30"));
    }

    @Test void savedAccountSnapshotRemainsReadableWithoutSteamFiles() {
        SteamLocalReader reader = mock(SteamLocalReader.class);
        JdbcTemplate db = mock(JdbcTemplate.class);
        when(db.queryForList(contains("FROM steam_local_snapshots WHERE account_name=?"), eq("bigorange")))
            .thenReturn(List.of(Map.of("id", 7L, "observed_at", "2026-09-30T00:00:00Z",
                "game_count", 1, "installed_count", 0, "playtime_known_count", 1)));
        when(db.queryForList(contains("FROM steam_local_games g JOIN steam_local_snapshots s"), eq(7L)))
            .thenReturn(List.of(Map.of("appid", 42, "name", "Example", "installed", false,
                "playtime_forever_minutes", 30L)));
        SteamLocalController controller = new SteamLocalController(reader, db, new ObjectMapper());
        Map<String, Object> result = controller.games("bigorange");
        assertEquals(true, result.get("available"));
        assertEquals(1, ((List<?>) result.get("games")).size());
        verifyNoInteractions(reader);
    }

    @Test void rejectsUnapprovedAccountBeforeReadingSnapshots() {
        SteamLocalReader reader = mock(SteamLocalReader.class);
        JdbcTemplate db = mock(JdbcTemplate.class);
        SteamLocalController controller = new SteamLocalController(reader, db, new ObjectMapper());
        cn.djlife.platform.ApiException error = assertThrows(cn.djlife.platform.ApiException.class,
            () -> controller.games("other"));
        assertEquals(400, error.status);
        verifyNoInteractions(reader, db);
    }

    @Test void repeatedSyncKeepsOneSnapshotAndDoesNotExposeProfileIdentity() throws Exception {
        SteamLocalReader reader = mock(SteamLocalReader.class);
        JdbcTemplate db = mock(JdbcTemplate.class);
        SteamLocalReader.Profile profile = new SteamLocalReader.Profile(1, "zijiang666", "123456789", 1,
            Instant.parse("2026-09-01T12:00:00Z"), Path.of("localconfig.vdf"));
        SteamLocalReader.Scan scan = new SteamLocalReader.Scan("ready", "ready", List.of(profile), 1,
            List.of(new SteamLocalReader.Game(42, "Example", true, 120L,
                Instant.parse("2026-09-01T12:00:00Z"))));
        when(reader.inspect(null)).thenReturn(scan);
        AtomicReference<Map<String, Object>> previous = new AtomicReference<>();
        when(db.queryForList(contains("profile_key,content_digest"), anyString(), anyString())).thenAnswer(invocation ->
            previous.get() == null ? List.of() : List.of(previous.get()));
        when(db.queryForList(contains("game_count,installed_count"), anyString())).thenAnswer(invocation ->
            previous.get() == null ? List.of() : List.of(Map.of("id", 1L, "observed_at", "2026-09-30T00:00:00Z",
                "game_count", 1, "installed_count", 1, "playtime_known_count", 1)));
        AtomicInteger inserts = new AtomicInteger();
        when(db.queryForObject(contains("RETURNING id"), eq(Long.class), any(Object[].class))).thenAnswer(invocation -> {
            previous.set(Map.of("id", 1L, "profile_key", invocation.getArgument(3),
                "content_digest", invocation.getArgument(4)));
            inserts.incrementAndGet();
            return 1L;
        });
        SteamLocalController controller = new SteamLocalController(reader, db, new ObjectMapper());
        Map<String, Object> first = controller.sync(null);
        Map<String, Object> repeat = controller.sync(null);
        assertEquals(1, inserts.get());
        assertEquals(true, first.get("changed"));
        assertEquals(false, repeat.get("changed"));
        assertFalse(first.toString().contains("123456789"));
        assertEquals(1, mockingDetails(db).getInvocations().stream()
            .filter(invocation -> invocation.getMethod().getName().equals("update") &&
                invocation.getArgument(0).toString().contains("INSERT INTO steam_local_games")).count());
    }
}
