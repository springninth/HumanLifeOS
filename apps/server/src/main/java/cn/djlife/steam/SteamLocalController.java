package cn.djlife.steam;

import com.fasterxml.jackson.databind.ObjectMapper;
import cn.djlife.platform.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

@RestController
@RequestMapping("/api/v1/steam/local")
public class SteamLocalController {
    private static final String SOURCE = "steam_local";
    private static final String NOTE = "Steam 本机资料提供游戏安装状态与账号累计时长快照；不能据此推算哪一天玩了多久。";
    private static final String DAY_NOTE = "仅按 Steam 本机格式中各游戏最新的最近游玩时间推断当日线索；后续游玩会覆盖旧日期，因此这不是完整历史、游玩会话或分钟数，也不能据此计算当天玩了多久。";
    private static final List<String> ACCOUNTS = List.of("zijiang666", "bigorange");
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private final SteamLocalReader reader;
    private final JdbcTemplate db;
    private final ObjectMapper json;

    public SteamLocalController(SteamLocalReader reader, JdbcTemplate db, ObjectMapper json) {
        this.reader = reader;
        this.db = db;
        this.json = json;
    }

    public record SyncRequest(Integer selection_index) {}

    @GetMapping("/status")
    public Map<String, Object> status() {
        SteamLocalReader.Scan scan;
        try { scan = reader.inspect(null); }
        catch (IOException exception) { scan = new SteamLocalReader.Scan("error", "读取 Steam 本机资料失败，请稍后重试。", List.of(), null, List.of()); }
        return statusResult(scan, false, false);
    }

    @PostMapping("/sync")
    @Transactional
    public Map<String, Object> sync(@RequestBody(required = false) SyncRequest request) {
        Integer selection = request == null ? null : request.selection_index();
        SteamLocalReader.Scan scan;
        try { scan = reader.inspect(selection); }
        catch (IOException exception) { return statusResult(new SteamLocalReader.Scan("error",
            "读取 Steam 本机资料失败，已保留上次成功快照。", List.of(), null, List.of()), false, false); }
        if (!"ready".equals(scan.availability())) return statusResult(scan, false, false);
        SteamLocalReader.Profile profile = scan.profiles().stream()
            .filter(candidate -> candidate.selectionIndex() == scan.selectedProfileIndex()).findFirst().orElseThrow();
        Instant observedAt = Instant.now();
        String profileKey = key(profile.internalKey());
        String digest = digest(profileKey, scan.games());
        List<Map<String, Object>> previous = db.queryForList(
            "SELECT id,profile_key,content_digest FROM steam_local_snapshots WHERE account_name=? AND profile_key=? ORDER BY id DESC LIMIT 1", profile.accountName(), profileKey);
        if (!previous.isEmpty() && profileKey.equals(previous.get(0).get("profile_key")) &&
            digest.equals(previous.get(0).get("content_digest"))) {
            db.update("UPDATE steam_local_snapshots SET observed_at=?, imported_at=now() WHERE id=?",
                OffsetDateTime.ofInstant(observedAt, ZoneOffset.UTC), previous.get(0).get("id"));
            return statusResult(scan, true, false);
        }
        long id = db.queryForObject("INSERT INTO steam_local_snapshots(account_name,profile_key,content_digest,observed_at,game_count,installed_count,playtime_known_count,source_kind) " +
                "VALUES(?,?,?,?,?,?,?,?) RETURNING id", Long.class, profile.accountName(), profileKey, digest,
            OffsetDateTime.ofInstant(observedAt, ZoneOffset.UTC), scan.games().size(),
            scan.games().stream().filter(SteamLocalReader.Game::installed).count(),
            scan.games().stream().filter(game -> game.playtimeForeverMinutes() != null).count(), SOURCE);
        for (SteamLocalReader.Game game : scan.games())
            db.update("INSERT INTO steam_local_games(snapshot_id,appid,name,installed,playtime_forever_minutes,last_played_at) VALUES(?,?,?,?,?,?)",
                id, game.appid(), game.name(), game.installed(), game.playtimeForeverMinutes(),
                game.lastPlayedAt() == null ? null : OffsetDateTime.ofInstant(game.lastPlayedAt(), ZoneOffset.UTC));
        return statusResult(scan, true, true);
    }

    @GetMapping("/games")
    @Transactional(readOnly = true)
    public Map<String, Object> games(@RequestParam String account) {
        String normalizedAccount = account.toLowerCase(java.util.Locale.ROOT);
        if (!Set.of("zijiang666", "bigorange").contains(normalizedAccount))
            throw new ApiException(400, "INVALID_REQUEST", "未知 Steam 账号。");
        List<Map<String, Object>> latest = lastSnapshot(normalizedAccount);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("available", !latest.isEmpty());
        response.put("observed_at", latest.isEmpty() ? null : latest.get(0).get("observed_at"));
        response.put("source", SOURCE);
        response.put("account", normalizedAccount);
        response.put("games", latest.isEmpty() ? List.of() : db.queryForList(
            "SELECT appid,name,installed,playtime_forever_minutes," +
                "to_char(last_played_at AT TIME ZONE 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') AS last_played_at," +
                "to_char(s.observed_at AT TIME ZONE 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') AS observed_at," +
                "s.source_kind AS source FROM steam_local_games g JOIN steam_local_snapshots s ON s.id=g.snapshot_id " +
                "WHERE snapshot_id=? ORDER BY installed DESC, name, appid", latest.get(0).get("id")));
        response.put("note", NOTE);
        return response;
    }

    @GetMapping("/day")
    @Transactional(readOnly = true)
    public Map<String, Object> day(@RequestParam("date") String date) {
        LocalDate requested = date(date);
        boolean available = false;
        List<Map<String, Object>> items = new ArrayList<>();
        for (String account : ACCOUNTS) {
            List<Map<String, Object>> latest = lastSnapshot(account);
            if (latest.isEmpty()) continue;
            available = true;
            Map<String, Object> snapshot = latest.get(0);
            for (Map<String, Object> game : snapshotGames(snapshot.get("id"))) {
                Instant lastPlayedAt = Instant.parse(game.get("last_played_at").toString());
                if (!lastPlayedAt.atZone(SHANGHAI).toLocalDate().equals(requested)) continue;
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("account", account);
                item.put("appid", game.get("appid"));
                item.put("name", game.get("name"));
                item.put("last_played_at", game.get("last_played_at"));
                item.put("observed_at", snapshot.get("observed_at"));
                items.add(item);
            }
        }
        items.sort(Comparator.comparing(item -> item.get("last_played_at").toString()));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("date", requested.toString());
        result.put("available", available);
        result.put("items", items);
        result.put("note", DAY_NOTE);
        return result;
    }

    @GetMapping("/days")
    @Transactional(readOnly = true)
    public Map<String, Object> days(@RequestParam("from") String from, @RequestParam("to") String to) {
        LocalDate first = date(from);
        LocalDate last = date(to);
        long span = ChronoUnit.DAYS.between(first, last);
        if (span < 0 || span > 365)
            throw new ApiException(400, "INVALID_REQUEST", "日期范围必须正序且最多包含 366 天。");
        boolean available = false;
        Map<LocalDate, Integer> counts = new TreeMap<>();
        for (String account : ACCOUNTS) {
            List<Map<String, Object>> latest = lastSnapshot(account);
            if (latest.isEmpty()) continue;
            available = true;
            for (Map<String, Object> game : snapshotGames(latest.get(0).get("id"))) {
                LocalDate playedOn = Instant.parse(game.get("last_played_at").toString()).atZone(SHANGHAI).toLocalDate();
                if (playedOn.isBefore(first) || playedOn.isAfter(last)) continue;
                counts.merge(playedOn, 1, Integer::sum);
            }
        }
        List<Map<String, Object>> items = counts.entrySet().stream()
            .map(entry -> Map.<String, Object>of("date", entry.getKey().toString(), "count", entry.getValue())).toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("from", first.toString());
        result.put("to", last.toString());
        result.put("available", available);
        result.put("items", items);
        result.put("note", DAY_NOTE);
        return result;
    }

    private LocalDate date(String value) {
        if (value == null || !value.matches("\\d{4}-\\d{2}-\\d{2}"))
            throw new ApiException(400, "INVALID_REQUEST", "日期格式必须为 YYYY-MM-DD。");
        try { return LocalDate.parse(value); }
        catch (DateTimeParseException exception) { throw new ApiException(400, "INVALID_REQUEST", "日期无效。"); }
    }

    private List<Map<String, Object>> snapshotGames(Object snapshotId) {
        return db.queryForList(
            "SELECT appid,name,to_char(last_played_at AT TIME ZONE 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') AS last_played_at " +
                "FROM steam_local_games WHERE snapshot_id=? AND last_played_at IS NOT NULL ORDER BY last_played_at,appid",
            snapshotId);
    }

    private Map<String, Object> statusResult(SteamLocalReader.Scan scan, boolean synced, boolean changed) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("availability", scan.availability());
        result.put("message", scan.message());
        result.put("source", SOURCE);
        result.put("synced", synced);
        result.put("changed", changed);
        result.put("selected_profile_index", scan.selectedProfileIndex());
        List<Map<String, Object>> profiles = new ArrayList<>();
        for (SteamLocalReader.Profile profile : scan.profiles()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("selection_index", profile.selectionIndex());
            item.put("account", profile.accountName());
            item.put("game_count", profile.gameCount());
            item.put("latest_played_at", profile.latestPlayedAt() == null ? null : profile.latestPlayedAt().toString());
            profiles.add(item);
        }
        result.put("profiles", profiles);
        List<Map<String, Object>> previous = scan.selectedProfileIndex() == null ? List.of() : scan.profiles().stream()
            .filter(profile -> profile.selectionIndex() == scan.selectedProfileIndex()).findFirst()
            .map(profile -> lastSnapshot(profile.accountName())).orElse(List.of());
        result.put("last_snapshot", previous.isEmpty() ? null : summary(previous.get(0)));
        result.put("note", NOTE);
        return result;
    }

    private List<Map<String, Object>> lastSnapshot(String accountName) {
        return db.queryForList("SELECT id,game_count,installed_count,playtime_known_count," +
            "to_char(observed_at AT TIME ZONE 'UTC','YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') AS observed_at " +
            "FROM steam_local_snapshots WHERE account_name=? ORDER BY id DESC LIMIT 1", accountName);
    }

    private Map<String, Object> summary(Map<String, Object> row) {
        return Map.of("observed_at", row.get("observed_at"), "game_count", row.get("game_count"),
            "installed_count", row.get("installed_count"), "playtime_known_count", row.get("playtime_known_count"));
    }

    private String key(String localProfile) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                .digest(localProfile.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (Exception exception) { throw new IllegalStateException("Cannot identify Steam local profile", exception); }
    }

    private String digest(String profileKey, List<SteamLocalReader.Game> games) {
        try {
            List<List<Object>> rows = new ArrayList<>();
            games.stream().sorted(Comparator.comparingInt(SteamLocalReader.Game::appid)).forEach(game ->
                rows.add(Arrays.asList(game.appid(), game.name(), game.installed(),
                    game.playtimeForeverMinutes(), game.lastPlayedAt() == null ? null : game.lastPlayedAt().toString())));
            byte[] payload = json.writeValueAsBytes(List.of(profileKey, rows));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
        } catch (Exception exception) { throw new IllegalStateException("Cannot compare Steam local snapshots", exception); }
    }
}
