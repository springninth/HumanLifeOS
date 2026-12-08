package cn.djlife.steam;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SteamLocalReaderTest {
    @TempDir Path temp;

    @AfterEach void clearOverride() { System.clearProperty("lifeos.steam.root"); }

    @Test void requiresProfileChoiceAndNeverMergesPlaytimes() throws Exception {
        fixture();
        SteamLocalReader reader = new SteamLocalReader();
        SteamLocalReader.Scan undecided = reader.inspect(null);
        assertEquals("ambiguous", undecided.availability());
        assertEquals(2, undecided.profiles().size());
        assertEquals(List.of("zijiang666", "bigorange"), undecided.profiles().stream().map(SteamLocalReader.Profile::accountName).toList());
        assertTrue(undecided.games().isEmpty());

        SteamLocalReader.Scan first = reader.inspect(1);
        SteamLocalReader.Scan second = reader.inspect(2);
        assertEquals("ready", first.availability());
        assertEquals(1, first.games().stream().filter(game -> game.appid() == 42).count());
        assertEquals(120, first.games().stream().filter(game -> game.appid() == 42).findFirst().orElseThrow().playtimeForeverMinutes());
        assertEquals(600, second.games().stream().filter(game -> game.appid() == 42).findFirst().orElseThrow().playtimeForeverMinutes());
        assertTrue(first.games().stream().anyMatch(game -> game.appid() == 99 && game.installed()));
        assertFalse(first.games().stream().anyMatch(game -> game.appid() == 77));
    }

    @Test void acceptsExactlyOneMatchingMostRecentProfile() throws Exception {
        fixture();
        Files.createDirectories(temp.resolve("config"));
        Files.writeString(temp.resolve("config/loginusers.vdf"), "\"users\" { \"76561197960265829\" { \"AccountName\" \"zijiang666\" \"MostRecent\" \"1\" } \"76561197960265930\" { \"PersonaName\" \"BiGORanGe\" } }");
        SteamLocalReader.Scan scan = new SteamLocalReader().inspect(null);
        assertEquals("ready", scan.availability());
        assertEquals(1, scan.selectedProfileIndex());
    }

    private void fixture() throws Exception {
        System.setProperty("lifeos.steam.root", temp.toString());
        Files.createDirectories(temp.resolve("steamapps"));
        Files.createDirectories(temp.resolve("config"));
        Files.writeString(temp.resolve("config/loginusers.vdf"), "\"users\" { \"76561197960265829\" { \"AccountName\" \"zijiang666\" } \"76561197960265930\" { \"PersonaName\" \"BiGORanGe\" } }");
        Files.createDirectories(temp.resolve("userdata/101/config"));
        Files.createDirectories(temp.resolve("userdata/202/config"));
        Files.createDirectories(temp.resolve("userdata/303/config"));
        Files.writeString(temp.resolve("userdata/303/config/localconfig.vdf"), "\"UserLocalConfigStore\" { \"Software\" { \"Valve\" { \"Steam\" { \"apps\" { \"77\" { \"Playtime\" \"999\" } } } } } }");
        Files.writeString(temp.resolve("userdata/101/config/localconfig.vdf"),
            "\"UserLocalConfigStore\" { \"Software\" { \"Valve\" { \"Steam\" { \"apps\" { \"42\" { \"Playtime\" \"120\" \"LastPlayed\" \"1700000000\" } } } } } }");
        Files.writeString(temp.resolve("userdata/202/config/localconfig.vdf"),
            "\"UserLocalConfigStore\" { \"Software\" { \"Valve\" { \"Steam\" { \"apps\" { \"42\" { \"Playtime\" \"600\" } } } } } }");
        Files.writeString(temp.resolve("steamapps/appmanifest_99.acf"),
            "\"AppState\" { \"appid\" \"99\" \"name\" \"Installed Game\" }");
    }
}
