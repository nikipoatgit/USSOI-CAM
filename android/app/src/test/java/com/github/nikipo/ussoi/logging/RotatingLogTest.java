package com.github.nikipo.ussoi.logging;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;

public class RotatingLogTest {

    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void keepsTheNewestFilesWithinTheLimits() throws IOException {
        FileLogStore store = new FileLogStore(temp.getRoot());
        RotatingLog log = new RotatingLog(store, 3, 100);
        for (int i = 0; i < 40; i++) log.write("line " + (100 + i), 1_000L * i);
        log.close();
        List<String> names = store.names();
        assertEquals(3, names.size());
        for (String name : names) assertTrue(store.size(name) <= 100);
        List<String> last = Files.readAllLines(new File(temp.getRoot(), names.get(2)).toPath());
        assertEquals("line 139", last.get(last.size() - 1));
    }

    @Test
    public void continuesTheNewestFileAfterARestart() throws IOException {
        FileLogStore store = new FileLogStore(temp.getRoot());
        RotatingLog first = new RotatingLog(store, 3, 100);
        first.write("one", 0);
        first.close();
        RotatingLog second = new RotatingLog(store, 3, 100);
        second.write("two", 5_000);
        second.close();
        assertEquals(1, store.names().size());
        assertEquals(8, store.size(store.names().get(0)));
    }
}
