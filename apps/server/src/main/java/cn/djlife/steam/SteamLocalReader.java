package cn.djlife.steam;

import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

@Component
final class SteamLocalReader {
    private static final Pattern DIGITS = Pattern.compile("[0-9]+");
    private static final Pattern MANIFEST = Pattern.compile("appmanifest_[0-9]+\\.acf");
    private static final BigInteger STEAM_ID_BASE = new BigInteger("76561197960265728");
    private static final int MAX_VDF_BYTES = 8_000_000;

    record Game(int appid, String name, boolean installed, Long playtimeForeverMinutes, Instant lastPlayedAt) {}
    record Profile(int selectionIndex, String accountName, String internalKey, int gameCount, Instant latestPlayedAt, Path config) {}
    record Scan(String availability, String message, List<Profile> profiles, Integer selectedProfileIndex,
                List<Game> games) {}

    Scan inspect(Integer requestedIndex) throws IOException {
        Path root = findSteamRoot();
        if (root == null) return new Scan("unavailable", "未找到本机 Steam 安装目录。", List.of(), null, List.of());
        Path userdata = root.resolve("userdata");
        if (!Files.isDirectory(userdata)) return new Scan("unavailable", "Steam 本机用户资料目录不存在。", List.of(), null, List.of());
        List<Profile> profiles = readProfiles(root, userdata);
        if (profiles.isEmpty()) return new Scan("unavailable", "未能在 Steam 登录资料中精确匹配账号 zijiang666 或 bigorange；未读取其他账号。", List.of(), null, List.of());

        Integer selected = requestedIndex;
        if (selected == null) selected = mostRecentProfile(root, profiles);
        if (selected == null && profiles.size() == 1) selected = profiles.get(0).selectionIndex();
        Profile chosen = null;
        if (selected != null) for (Profile profile : profiles)
            if (profile.selectionIndex() == selected) { chosen = profile; break; }
        if (chosen == null) return new Scan("ambiguous", "检测到多个 Steam 本机资料，请选择要查看的资料。", profiles, null, List.of());

        Map<Integer, Game> games = new LinkedHashMap<>();
        Map<String, Object> apps = apps(readVdf(chosen.config()));
        for (var entry : apps.entrySet()) {
            Integer appid = positiveId(entry.getKey());
            if (appid == null || !(entry.getValue() instanceof Map<?, ?>)) continue;
            Map<String, Object> detail = Vdf.child(apps, entry.getKey());
            Long playtime = nonnegativeLong(Vdf.string(detail, "Playtime"));
            Instant played = playedAt(Vdf.string(detail, "LastPlayed"));
            if (playtime == null && played == null) continue;
            games.put(appid, new Game(appid, "Steam App " + appid, false, playtime, played));
        }
        for (var entry : installedGames(root).entrySet()) {
            Game previous = games.get(entry.getKey());
            games.put(entry.getKey(), new Game(entry.getKey(), entry.getValue(), true,
                previous == null ? null : previous.playtimeForeverMinutes(),
                previous == null ? null : previous.lastPlayedAt()));
        }
        List<Game> sorted = games.values().stream().sorted(Comparator.comparing(Game::installed).reversed()
            .thenComparing(Game::name, String.CASE_INSENSITIVE_ORDER).thenComparingInt(Game::appid)).toList();
        return new Scan("ready", "已读取本机 Steam 游戏资料。累计时长是资料快照，不代表某天游玩。",
            profiles, chosen.selectionIndex(), sorted);
    }

    private Path findSteamRoot() {
        List<String> candidates = new ArrayList<>();
        String configured = System.getProperty("lifeos.steam.root", System.getenv("LIFEOS_STEAM_ROOT"));
        if (configured != null && !configured.isBlank()) candidates.add(configured);
        String programFilesX86 = System.getenv("ProgramFiles(x86)");
        String programFiles = System.getenv("ProgramFiles");
        if (programFilesX86 != null) candidates.add(Path.of(programFilesX86, "Steam").toString());
        if (programFiles != null) candidates.add(Path.of(programFiles, "Steam").toString());
        candidates.add("D:\\app\\steam");
        for (String candidate : candidates) {
            try {
                Path root = Path.of(candidate).toAbsolutePath().normalize();
                if (Files.isDirectory(root.resolve("steamapps")) && Files.isDirectory(root.resolve("userdata"))) return root;
            } catch (RuntimeException ignored) { /* Bad optional path; inspect the next candidate. */ }
        }
        return null;
    }

    private List<Profile> readProfiles(Path root, Path userdata) throws IOException {
        Path loginUsers = root.resolve("config/loginusers.vdf");
        if (!Files.isRegularFile(loginUsers)) return List.of();
        Map<String, Object> users = Vdf.child(readVdf(loginUsers), "users");
        Map<String, String> accountByLocalId = new HashMap<>();
        Map<String, Integer> matchesByName = new HashMap<>();
        for (var entry : users.entrySet()) {
            if (!(entry.getValue() instanceof Map<?, ?>)) continue;
            Map<String, Object> user = Vdf.child(users, entry.getKey());
            String accountName = Vdf.string(user, "AccountName");
            String personaName = Vdf.string(user, "PersonaName");
            for (String allowed : List.of("zijiang666", "bigorange")) {
                boolean match = allowed.equalsIgnoreCase(accountName == null ? "" : accountName.strip()) ||
                    allowed.equalsIgnoreCase(personaName == null ? "" : personaName.strip());
                if (!match) continue;
                try {
                    BigInteger id = new BigInteger(entry.getKey()).subtract(STEAM_ID_BASE);
                    if (id.signum() > 0 && id.bitLength() <= 32) {
                        String localId = id.toString();
                        matchesByName.merge(allowed, 1, Integer::sum);
                        accountByLocalId.put(localId, allowed);
                    }
                } catch (NumberFormatException ignored) { }
            }
        }
        for (String allowed : List.of("zijiang666", "bigorange")) {
            if (matchesByName.getOrDefault(allowed, 0) != 1) accountByLocalId.entrySet().removeIf(entry -> entry.getValue().equals(allowed));
        }
        List<Path> configs = new ArrayList<>();
        try (DirectoryStream<Path> dirs = Files.newDirectoryStream(userdata)) {
            for (Path dir : dirs) {
                if (!Files.isDirectory(dir) || positiveId(dir.getFileName().toString()) == null) continue;
                Path config = dir.resolve("config").resolve("localconfig.vdf");
                if (Files.isRegularFile(config)) configs.add(config);
                if (configs.size() > 100) throw new IOException("Too many Steam local profiles");
            }
        }
        configs.sort(Comparator.comparing(path -> path.getParent().getParent().getFileName().toString()));
        List<Profile> profiles = new ArrayList<>();
        int index = 0;
        for (Path config : configs) {
            String localId = config.getParent().getParent().getFileName().toString();
            String accountName = accountByLocalId.get(localId);
            if (accountName == null) continue;
            index++;
            Map<String, Object> apps = apps(readVdf(config));
            int count = 0;
            Instant latest = null;
            for (var entry : apps.entrySet()) {
                if (positiveId(entry.getKey()) == null || !(entry.getValue() instanceof Map<?, ?>)) continue;
                Map<String, Object> details = Vdf.child(apps, entry.getKey());
                if (nonnegativeLong(Vdf.string(details, "Playtime")) == null &&
                    playedAt(Vdf.string(details, "LastPlayed")) == null) continue;
                count++;
                Instant played = playedAt(Vdf.string(details, "LastPlayed"));
                if (played != null && (latest == null || played.isAfter(latest))) latest = played;
            }
            profiles.add(new Profile(index, accountName, localId, count, latest, config));
        }
        return profiles;
    }

    private Integer mostRecentProfile(Path root, List<Profile> profiles) throws IOException {
        Path loginUsers = root.resolve("config").resolve("loginusers.vdf");
        if (!Files.isRegularFile(loginUsers)) return null;
        Map<String, Object> users = Vdf.child(readVdf(loginUsers), "users");
        Set<String> recent = new TreeSet<>();
        for (var entry : users.entrySet()) {
            if (!(entry.getValue() instanceof Map<?, ?>)) continue;
            if (!"1".equals(Vdf.string(Vdf.child(users, entry.getKey()), "MostRecent"))) continue;
            try {
                BigInteger id = new BigInteger(entry.getKey()).subtract(STEAM_ID_BASE);
                if (id.signum() > 0 && id.bitLength() <= 32) recent.add(id.toString());
            } catch (NumberFormatException ignored) { /* Non-account key. */ }
        }
        if (recent.size() != 1) return null;
        String account = recent.iterator().next();
        for (Profile profile : profiles) if (profile.internalKey().equals(account)) return profile.selectionIndex();
        return null;
    }

    private Map<Integer, String> installedGames(Path root) throws IOException {
        Set<Path> libraries = new TreeSet<>(Comparator.comparing(Path::toString));
        libraries.add(root);
        Path folders = root.resolve("steamapps").resolve("libraryfolders.vdf");
        if (Files.isRegularFile(folders)) {
            Map<String, Object> libraryFolders = Vdf.child(readVdf(folders), "libraryfolders");
            for (var entry : libraryFolders.entrySet()) {
                if (!DIGITS.matcher(entry.getKey()).matches()) continue;
                Map<String, Object> details = Vdf.child(libraryFolders, entry.getKey());
                String location = details.isEmpty() ? Vdf.string(libraryFolders, entry.getKey()) : Vdf.string(details, "path");
                if (location == null || location.isBlank()) continue;
                try {
                    Path path = Path.of(location).toAbsolutePath().normalize();
                    if (Files.isDirectory(path.resolve("steamapps"))) libraries.add(path);
                } catch (RuntimeException ignored) { /* Ignore a stale Steam library path. */ }
            }
        }
        Map<Integer, String> installed = new HashMap<>();
        for (Path library : libraries) {
            Path steamapps = library.resolve("steamapps");
            if (!Files.isDirectory(steamapps)) continue;
            try (DirectoryStream<Path> manifests = Files.newDirectoryStream(steamapps, "appmanifest_*.acf")) {
                for (Path manifest : manifests) {
                    if (!Files.isRegularFile(manifest) || !MANIFEST.matcher(manifest.getFileName().toString()).matches()) continue;
                    Map<String, Object> state = Vdf.child(readVdf(manifest), "AppState");
                    Integer appid = positiveId(Vdf.string(state, "appid"));
                    String name = Vdf.string(state, "name");
                    if (appid == null) continue;
                    installed.put(appid, name == null || name.isBlank() ? "Steam App " + appid : name.strip());
                    if (installed.size() > 100_000) throw new IOException("Too many Steam manifests");
                }
            }
        }
        return installed;
    }

    private Map<String, Object> readVdf(Path file) throws IOException {
        if (Files.size(file) > MAX_VDF_BYTES) throw new IOException("Steam metadata file exceeds read limit");
        try { return Vdf.parse(Files.readString(file, StandardCharsets.UTF_8)); }
        catch (IllegalArgumentException exception) { throw new IOException("Could not parse Steam metadata", exception); }
    }

    private Map<String, Object> apps(Map<String, Object> config) {
        return Vdf.child(Vdf.child(Vdf.child(Vdf.child(config, "UserLocalConfigStore"), "Software"), "Valve"), "Steam")
            .isEmpty() ? Map.of() : Vdf.child(Vdf.child(Vdf.child(Vdf.child(Vdf.child(config,
                "UserLocalConfigStore"), "Software"), "Valve"), "Steam"), "apps");
    }

    private static Integer positiveId(String text) {
        if (text == null || !DIGITS.matcher(text).matches()) return null;
        try { int id = Integer.parseInt(text); return id > 0 ? id : null; }
        catch (NumberFormatException ignored) { return null; }
    }

    private static Long nonnegativeLong(String text) {
        if (text == null || !DIGITS.matcher(text).matches()) return null;
        try { return Long.parseLong(text); }
        catch (NumberFormatException ignored) { return null; }
    }

    private static Instant playedAt(String text) {
        Long epoch = nonnegativeLong(text);
        if (epoch == null || epoch < 946684800L || epoch > Instant.now().plusSeconds(86400).getEpochSecond()) return null;
        return Instant.ofEpochSecond(epoch);
    }
}
