package ussoi.db;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class DatabaseTest {
    @Test
    void oldDatabaseIsKeptAsideAndDataSurvivesReopening(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("users.db"), "old");
        try (Database db = new Database()) {
            db.open(dir);
            assertTrue(new DeviceStore(db).addRoom(new DeviceStore.Room("r", "Room", "h")).join());
        }
        assertEquals("old", Files.readString(dir.resolve("users.db.v2-backup")));
        assertFalse(Files.exists(dir.resolve("users.db")));
        try (Database db = new Database()) {
            db.open(dir);
            assertEquals(1, new DeviceStore(db).rooms().join().size());
        }
    }

    @Test
    void removingARoomRemovesItsDevicesAndTunnels(@TempDir Path dir) throws Exception {
        try (Database db = new Database()) {
            db.open(dir);
            DeviceStore store = new DeviceStore(db);
            store.addRoom(new DeviceStore.Room("r", "Room", "h")).join();
            assertFalse(store.enroll("d", "nowhere", "Phone", "t").join());
            assertTrue(store.enroll("d", "r", "Phone", "t1").join());
            String token = store.ensureTunnel("d", "usb-0", "first").join().orElseThrow().token();
            assertTrue(store.enroll("d", "r", "Phone", "t2").join());
            assertEquals(token, store.ensureTunnel("d", "usb-0", "second").join().orElseThrow().token());
            assertTrue(store.deviceByToken("t1").join().isEmpty());

            assertEquals(List.of("d"), store.removeRoom("r").join().orElseThrow());
            assertTrue(store.devices().join().isEmpty());
            assertTrue(store.tunnelByToken("first").join().isEmpty());
        }
    }

    @Test
    void oldEventsArePruned(@TempDir Path dir) throws Exception {
        try (Database db = new Database()) {
            db.open(dir);
            EventLog events = new EventLog(db);
            events.add(EventLog.Level.INFO, "test", "new", null, null, null);
            long old = System.currentTimeMillis() - EventLog.KEEP.toMillis() - TimeUnit.MINUTES.toMillis(1);
            db.call(c -> Sql.update(c, "INSERT INTO events(at,level,component,message) VALUES(?,'INFO','test','old')", old)).join();
            events.prune();
            assertEquals(List.of("new"),
                    db.call(c -> Sql.list(c, rs -> rs.getString(1), "SELECT message FROM events")).join());
        }
    }
}
