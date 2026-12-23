package ussoi.db;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ussoi.auth.Role;
import ussoi.db.DeviceStore.Enrollment;
import ussoi.db.SettingsStore.Adding;
import ussoi.db.SettingsStore.Turn;
import ussoi.db.UserStore.User;
import ussoi.v1.Telemetry;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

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
            assertEquals(Enrollment.ROOM_GONE, store.enroll("d", "nowhere", "Phone", "t").join());
            assertEquals(Enrollment.DONE, store.enroll("d", "r", "Phone", "t1").join());
            store.ensureTunnel("d", "usb-0").join().orElseThrow();
            User user = new User("u", "User", Role.OPERATOR, 0, "h");
            UserStore users = new UserStore(db);
            users.add(user).join();
            users.addSession(user, "s", Long.MAX_VALUE).join();
            String token = store.tunnels("d", "s").join().getFirst().token();
            assertTrue(store.tunnels("d", "ended").join().isEmpty());

            assertEquals(Enrollment.DONE, store.enroll("d", "r", "Phone", "t2").join());
            store.ensureTunnel("d", "usb-0").join().orElseThrow();
            assertEquals(token, store.tunnels("d", "s").join().getFirst().token(), "the address stays the same");
            assertEquals("u", store.tunnelByToken(token).join().orElseThrow().userId());
            assertTrue(store.deviceByToken("t1").join().isEmpty());

            store.addRoom(new DeviceStore.Room("other", "Other", "h")).join();
            assertEquals(Enrollment.IN_OTHER_ROOM, store.enroll("d", "other", "Impostor", "t3").join());
            assertTrue(store.deviceByToken("t2").join().isPresent());

            assertEquals(List.of("d"), store.removeRoom("r").join().orElseThrow());
            assertTrue(store.devices().join().isEmpty());
            assertTrue(store.tunnelByToken(token).join().isEmpty());
        }
    }

    @Test
    void oldEventsArePruned(@TempDir Path dir) throws Exception {
        try (Database db = new Database()) {
            db.open(dir);
            SettingsStore settings = settings(db);
            EventLog events = new EventLog(db, settings);
            events.add(EventLog.Level.INFO, "test", "new", null, null, null);
            long old = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(SettingsStore.DEFAULT_LOGS.keepDays()) - TimeUnit.MINUTES.toMillis(1);
            db.call(c -> Sql.update(c, "INSERT INTO events(at,level,component,message) VALUES(?,'INFO','test','old')", old)).join();
            events.prune();
            assertEquals(List.of("new"),
                    db.call(c -> Sql.list(c, rs -> rs.getString(1), "SELECT message FROM events")).join());
        }
    }

    @Test
    void telemetryIsKeptUntilItIsOldOrItsPhoneIsRemoved(@TempDir Path dir) throws Exception {
        try (Database db = new Database()) {
            db.open(dir);
            SettingsStore settings = settings(db);
            TelemetryLog log = new TelemetryLog(db, settings);
            DeviceStore store = new DeviceStore(db);
            store.addRoom(new DeviceStore.Room("r", "Room", "h")).join();
            store.enroll("d", "r", "Phone", "t").join();
            long now = System.currentTimeMillis();
            long day = TimeUnit.DAYS.toMillis(1);
            for (long at : new long[]{now - 20 * day, now - 10 * day, now - 2, now - 1}) {
                log.add("d", at, Telemetry.newBuilder().setBatteryPercent(50).build());
            }
            log.add("unknown", now, Telemetry.getDefaultInstance());
            assertEquals(4, log.read("d", 0, now, 100).join().size());
            assertEquals(2, log.read("d", 0, now, 2).join().size());
            assertEquals(3, log.sample("d", now - 20 * day, now, 4).join().size(), "one for each part that has any");

            log.prune();
            db.call(c -> null).join();
            db.call(c -> null).join();
            assertEquals(3, log.read("d", 0, now, 100).join().size());
            settings.setLogs(new SettingsStore.Logs(false, 7)).join();
            log.add("d", now, Telemetry.getDefaultInstance());
            log.prune();
            db.call(c -> null).join();
            db.call(c -> null).join();
            assertEquals(2, log.read("d", 0, now + 1, 100).join().size());
            SettingsStore reopened = settings(db);
            reopened.load();
            assertEquals(new SettingsStore.Logs(false, 7), reopened.logs());

            store.removeDevice("d").join();
            assertTrue(log.read("d", 0, now, 100).join().isEmpty());
        }
    }

    @Test
    void anOldDatabaseKeepsItsSettingsAndTurnServers(@TempDir Path dir) throws Exception {
        try (Connection old = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("ussoi.db")); Statement st = old.createStatement()) {
            for (String sql : Database.MIGRATIONS.stream().limit(3).flatMap(m -> Stream.of(m.split(";"))).toList()) {
                if (!sql.isBlank()) st.execute(sql);
            }
            st.execute("INSERT INTO settings VALUES('log.telemetry','false'),('log.keepDays','30')");
            st.execute("INSERT INTO turn_servers VALUES(2,'turn:a','joe','p'),(7,'turn:b','','s')");
            st.execute("PRAGMA user_version=3");
        }
        try (Database db = new Database()) {
            db.open(dir);
            SettingsStore settings = settings(db);
            settings.load();
            assertEquals(new SettingsStore.Logs(false, 30), settings.logs());
            assertEquals(List.of(new Turn(2, "TURN 2", "turn:a", "joe", "p"), new Turn(7, "TURN 7", "turn:b", "", "s")),
                    settings.turnServers().join());
            assertEquals("TURN 7", settings.removeTurnServer(7).join().orElseThrow());
            assertEquals(Adding.DONE, settings.addTurnServer("new", "turn:c", "", "s", 5).join());
            assertEquals(8, settings.turnServers().join().getLast().id(), "a removed id is not used again");
        }
    }

    @Test
    void workspacesDoNotSeeEachOther(@TempDir Path dir) throws Exception {
        try (Database db = new Database()) {
            db.open(dir);
            SettingsStore mine = settings(db);
            db.call(c -> Sql.update(c, "INSERT INTO workspaces(id) VALUES(2)")).join();
            SettingsStore other = new SettingsStore(db, 2);
            assertEquals(1, db.currentWorkspace().join());

            assertEquals(Adding.DONE, mine.addTurnServer("Home", "turn:a", "", "s", 1).join());
            assertEquals(Adding.NAME_TAKEN, mine.addTurnServer("hOME", "turn:b", "", "s", 5).join());
            assertEquals(Adding.TOO_MANY, mine.addTurnServer("Two", "turn:b", "", "s", 1).join());
            assertTrue(other.turnServers().join().isEmpty());
            assertEquals(Adding.DONE, other.addTurnServer("Home", "turn:c", "", "s", 1).join());
            assertTrue(other.removeTurnServer(mine.turnServers().join().getFirst().id()).join().isEmpty());
            assertEquals(1, mine.turnServers().join().size());

            other.setLogs(new SettingsStore.Logs(false, 3)).join();
            mine.setLogs(new SettingsStore.Logs(true, 5)).join();
            other.load();
            assertEquals(new SettingsStore.Logs(false, 3), other.logs());
        }
    }

    private static SettingsStore settings(Database db) {
        return new SettingsStore(db, db.currentWorkspace().join());
    }
}
