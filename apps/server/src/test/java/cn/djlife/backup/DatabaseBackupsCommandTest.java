package cn.djlife.backup;

import org.junit.jupiter.api.Test;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class DatabaseBackupsCommandTest {
    @Test void linuxUsesPathUnlessConfigured(){
        var bundled=Path.of("project/.runtime/pgsql/bin");
        assertEquals("pg_dump",DatabaseBackups.toolCommand("pg_dump","",bundled,"Linux"));
        assertEquals("pg_restore",DatabaseBackups.toolCommand("pg_restore","",bundled,"Linux"));
        assertEquals(Path.of("/usr/lib/postgresql/17/bin/pg_dump").toString(),DatabaseBackups.toolCommand("pg_dump","/usr/lib/postgresql/17/bin",bundled,"Linux"));
    }
    @Test void windowsKeepsBundledExecutable(){
        var bundled=Path.of("project/.runtime/pgsql/bin");
        assertEquals(bundled.resolve("pg_dump.exe").toString(),DatabaseBackups.toolCommand("pg_dump","",bundled,"Windows 11"));
        assertEquals(Path.of("custom/bin/pg_restore.exe").toString(),DatabaseBackups.toolCommand("pg_restore","custom/bin",bundled,"Windows 11"));
    }
}
