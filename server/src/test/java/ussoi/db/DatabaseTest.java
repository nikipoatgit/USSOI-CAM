package ussoi.db;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ussoi.auth.Role;
import ussoi.auth.Tokens;
import ussoi.db.DeviceStore.Enrollment;
import ussoi.db.SettingsStore.AddResult;
import ussoi.db.SettingsStore.TurnServerConfig;
import ussoi.db.UserStore.User;
import ussoi.v1.Notification;
import ussoi.v1.NotificationList;
import ussoi.v1.Telemetry;
import ussoi.v1.TextMessage;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.*;

class DatabaseTest {
    @Test
    void oldDatabaseIsKeptAsideAndDataSurvivesReopening(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("users.db"), "old");
        try (Database db = new Database()) {
            db.open(dir);
            assertTrue(new DeviceStore(db).addRoom("r", "Room", "h").join());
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
            store.addRoom("r", "Room", "h").join();
            assertEquals(Enrollment.ROOM_GONE, store.enroll("d", "nowhere", "Phone", "t", null).join());
            assertEquals(Enrollment.DONE, store.enroll("d", key(store, "r"), "Phone", "t1", null).join());
            store.ensureTunnel("d", "usb-0").join().orElseThrow();
            User user = new User("u", "User", Role.OPERATOR, 0, "h");
            UserStore users = new UserStore(db);
            users.add(user, UserStore.Rooms.ALL).join();
            users.addSession(user, "s", Long.MAX_VALUE).join();
            String token = store.tunnels("d", "s").join().getFirst().token();
            assertTrue(store.tunnels("d", "ended").join().isEmpty());

            assertEquals(Enrollment.DONE, store.enroll("d", key(store, "r"), "Phone", "t2", null).join());
            store.ensureTunnel("d", "usb-0").join().orElseThrow();
            assertEquals(token, store.tunnels("d", "s").join().getFirst().token(), "the address stays the same");
            assertEquals("u", store.tunnelByToken(token).join().orElseThrow().userId());
            assertTrue(store.deviceByToken("t1").join().isEmpty());

            store.addRoom("other", "Other", "h").join();
            assertEquals(Enrollment.IN_OTHER_ROOM, store.enroll("d", key(store, "other"), "Impostor", "t3", null).join());
            assertTrue(store.deviceByToken("t2").join().isPresent());

            assertEquals(List.of("d"), store.removeRoom(key(store, "r")).join().orElseThrow());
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
            long old = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(SettingsStore.DEFAULT_LOG_SETTINGS.retentionDays()) - TimeUnit.MINUTES.toMillis(1);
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
            store.addRoom("r", "Room", "h").join();
            store.enroll("d", key(store, "r"), "Phone", "t", null).join();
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
            settings.setLogSettings(new SettingsStore.LogSettings(false, 7)).join();
            log.add("d", now, Telemetry.getDefaultInstance());
            log.prune();
            db.call(c -> null).join();
            db.call(c -> null).join();
            assertEquals(2, log.read("d", 0, now + 1, 100).join().size());
            SettingsStore reopened = settings(db);
            reopened.load();
            assertEquals(new SettingsStore.LogSettings(false, 7), reopened.logSettings());

            store.removeDevice("d").join();
            assertTrue(log.read("d", 0, now, 100).join().isEmpty());
        }
    }

    @Test
    void aPhoneWithItsAppInstalledAgainIsKnownByItsAndroidId(@TempDir Path dir) throws Exception {
        try (Database db = new Database()) {
            db.open(dir);
            DeviceStore store = new DeviceStore(db);
            store.addRoom("r", "Room", "h").join();
            String room = key(store, "r");
            store.enroll("z-first", room, "Phone", "t1", "a").join();
            store.enroll("other", room, "Phone", "t2", null).join();
            store.enroll("old app", room, "Phone", "t3", null).join();
            assertEquals(Map.of(), store.replacedDevices().join(), "unknown ids are not the same phone");
            store.enroll("b-second", room, "Phone", "t4", "a").join();
            store.enroll("a-third", room, "Phone", "t5", "a").join();
            store.enroll("z-first", room, "Phone", "t6", null).join();
            assertEquals(Map.of("z-first", "a-third", "b-second", "a-third"), store.replacedDevices().join());
        }
    }

    @Test
    void aPathLeavesOutWhatAddsNothing(@TempDir Path dir) throws Exception {
        try (Database db = new Database()) {
            db.open(dir);
            TelemetryLog log = new TelemetryLog(db, settings(db));
            DeviceStore store = new DeviceStore(db);
            store.addRoom("r", "Room", "h").join();
            store.enroll("d", key(store, "r"), "Phone", "t", null).join();
            // Still for 40 s, then 0.001 degrees (111 m) north; the last fix is sent twice. One reading has no location.
            for (int s = 0; s <= 40; s += 2) log.add("d", 1000 * s + 1, located(1000 * s + 1, 10));
            log.add("d", 42_001, Telemetry.getDefaultInstance());
            log.add("d", 44_001, located(44_001, 10.001));
            log.add("d", 46_001, located(44_001, 10.001));
            TelemetryLog.LocationHistory all = log.locations("d", 0, 100_000, 100).join();
            assertEquals(List.of(1L, 30_001L, 40_001L, 44_001L), all.locations().stream().map(TelemetryLog.LocationPoint::timestamp).toList());
            assertEquals(46_002, all.nextFrom());
            assertFalse(all.hasMore());
            assertTrue(log.locations("d", 0, 100_000, 3).join().hasMore());
            assertEquals(new TelemetryLog.LocationHistory(List.of(), 90_000, false), log.locations("d", 90_000, 100_000, 3).join());
        }
    }

    private static Telemetry located(long fixAt, double latitude) {
        return Telemetry.newBuilder().setLocation(ussoi.v1.Location.newBuilder().setFixAtMs(fixAt).setLatitude(latitude)).build();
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
            assertEquals(new SettingsStore.LogSettings(false, 30), settings.logSettings());
            assertEquals(List.of(new TurnServerConfig(2, "TURN 2", List.of("turn:a"), "joe", "p"), new TurnServerConfig(7, "TURN 7", List.of("turn:b"), "", "s")),
                    settings.turnServers().join());
            assertEquals("TURN 7", settings.removeTurnServer(7).join().orElseThrow());
            assertEquals(AddResult.DONE, settings.addTurnServers(List.of(new TurnServerConfig(0, "new", List.of("turn:c"), "", "s")), 5).join());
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

            assertEquals(AddResult.DONE, mine.addTurnServers(List.of(new TurnServerConfig(0, "Home", List.of("turn:a"), "", "s")), 1).join());
            assertEquals(AddResult.NAME_TAKEN, mine.addTurnServers(List.of(new TurnServerConfig(0, "hOME", List.of("turn:b"), "", "s")), 5).join());
            assertEquals(AddResult.TOO_MANY, mine.addTurnServers(List.of(new TurnServerConfig(0, "Two", List.of("turn:b"), "", "s")), 1).join());
            assertTrue(other.turnServers().join().isEmpty());
            assertEquals(AddResult.DONE, other.addTurnServers(List.of(new TurnServerConfig(0, "Home", List.of("turn:c"), "", "s")), 1).join());
            assertTrue(other.removeTurnServer(mine.turnServers().join().getFirst().id()).join().isEmpty());
            assertEquals(1, mine.turnServers().join().size());

            other.setLogSettings(new SettingsStore.LogSettings(false, 3)).join();
            mine.setLogSettings(new SettingsStore.LogSettings(true, 5)).join();
            other.load();
            assertEquals(new SettingsStore.LogSettings(false, 3), other.logSettings());
        }
    }

    private static SettingsStore settings(Database db) {
        return new SettingsStore(db, db.currentWorkspace().join());
    }

    @Test
    void aRemovedTurnPasswordIsInNoFile(@TempDir Path dir) throws Exception {
        try (Database db = new Database()) {
            db.open(dir);
            SettingsStore settings = settings(db);
            settings.addTurnServers(List.of(new TurnServerConfig(0, "a", List.of("turn:a"), "joe", "relay-password-1")), 5).join();
            assertTrue(anyFileContains(dir, "relay-password-1"));
            settings.removeTurnServer(settings.turnServers().join().getFirst().id()).join();
            assertFalse(anyFileContains(dir, "relay-password-1"));
        }
    }

    private static boolean anyFileContains(Path dir, String text) throws Exception {
        for (String file : List.of("ussoi.db", "ussoi.db-wal")) {
            if (new String(Files.readAllBytes(dir.resolve(file)), StandardCharsets.ISO_8859_1).contains(text)) return true;
        }
        return false;
    }

    private static String key(DeviceStore store, String roomId) {
        return store.room(roomId).join().orElseThrow().roomKey();
    }

    /** Databases of older servers were made with these. For a new schema add an entry to both lists. */
    @Test
    void migrationsThatWereUsedAreNeverChanged() {
        assertEquals(List.of("fa3ebf85d411", "490dd4395d20", "1c84f62dd59e", "477eda751f9b", 
                "5740ba0db33b", "95f9cde81a54", "58f1f161b494", "594aacb2f932", "b07fee707845", "e3b0c44298fc", "6a9703a561bb", "35df242bc978", "37862a9a44a5", "a6ee2333d9ac"), Database.MIGRATIONS.stream().map(sql -> Tokens.hash(sql).substring(0, 12)).toList());
    }

    @Test
    void anUpdateKeepsACopyOfTheOldDatabaseForAMonth(@TempDir Path dir) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("ussoi.db")); Statement st = c.createStatement()) {
            for (String sql : String.join("", Database.MIGRATIONS.subList(0, 3)).split(";")) if (!sql.isBlank()) st.execute(sql);
            st.execute("INSERT INTO rooms VALUES('a','Field','h')");
            st.execute("PRAGMA user_version=3");
        }
        try (Database db = new Database()) {
            db.open(dir);
        }
        Path copy = dir.resolve("ussoi-schema-3.db");
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(copy)));
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + copy); Statement st = c.createStatement()) {
            assertEquals(3, st.executeQuery("PRAGMA user_version").getInt(1));
            assertEquals("Field", st.executeQuery("SELECT name FROM rooms WHERE room_id='a'").getString(1));
        }
        for (int days : new int[]{29, 31}) {
            Files.setLastModifiedTime(copy, FileTime.from(Instant.now().minus(Duration.ofDays(days))));
            try (Database db = new Database()) {
                db.open(dir);
            }
            assertEquals(days == 29, Files.exists(copy), "nothing to update, so no new copy");
        }
    }

    @Test
    void aFailedUpdateChangesNothing(@TempDir Path dir) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("ussoi.db")); Statement st = c.createStatement()) {
            for (String sql : String.join("", Database.MIGRATIONS.subList(0, 3)).split(";")) if (!sql.isBlank()) st.execute(sql);
            st.execute("CREATE TABLE saved_lists (in_the_way TEXT)");  // makes the sixth entry fail
            st.execute("PRAGMA user_version=3");
        }
        try (Database db = new Database()) {
            assertThrows(java.sql.SQLException.class, () -> db.open(dir));
        }
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("ussoi.db")); Statement st = c.createStatement()) {
            assertEquals(3, st.executeQuery("PRAGMA user_version").getInt(1));
            assertEquals(0, st.executeQuery("SELECT count(*) FROM sqlite_master WHERE name='workspaces'").getInt(1));
        }
    }

    @Test
    void aNewerDatabaseIsNotTouched(@TempDir Path dir) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("ussoi.db")); Statement st = c.createStatement()) {
            st.execute("PRAGMA user_version=999");
        }
        try (Database db = new Database()) {
            assertTrue(assertThrows(java.sql.SQLException.class, () -> db.open(dir)).getMessage().contains("newer server"));
        }
    }

    @Test
    void roomsGetKeysAndKeepTheirPhones(@TempDir Path dir) throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("ussoi.db")); Statement st = c.createStatement()) {
            for (String sql : String.join("", Database.MIGRATIONS.subList(0, 3)).split(";")) if (!sql.isBlank()) st.execute(sql);
            st.execute("INSERT INTO rooms VALUES('a','Field','h'),('b','field','h'),('c','field (b)','h')");
            st.execute("INSERT INTO devices(device_id,room_id,name,token_hash,last_seen_at) VALUES('d','b','Phone','t',1)");
            st.execute("INSERT INTO telemetry VALUES('d',5,x'')");
            st.execute("INSERT INTO users VALUES('u','User','h','viewer',0)");
            st.execute("PRAGMA user_version=3");
        }
        try (Database db = new Database()) {
            db.open(dir);
            DeviceStore store = new DeviceStore(db);
            List<DeviceStore.Room> rooms = store.rooms().join();
            assertEquals(3, rooms.stream().map(r -> r.name().toLowerCase()).distinct().count());
            assertTrue(rooms.stream().allMatch(r -> r.roomKey().length() == 32));
            assertEquals(key(store, "b"), store.deviceOf("u", "d").join().orElseThrow().roomKey(), "old users keep all rooms");
            assertEquals(1, new TelemetryLog(db, settings(db)).read("d", 0, 9, 9).join().size(), "nothing was deleted");
            assertTrue(db.call(c -> Sql.list(c, rs -> 1, "PRAGMA foreign_key_check")).join().isEmpty());
        }
    }

    @Test
    void largeTablesUseNumbersAndLoseNothing(@TempDir Path dir) throws Exception {
        byte[] large = new byte[9000];
        Arrays.fill(large, (byte) 7);
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("ussoi.db")); Statement st = c.createStatement()) {
            for (String sql : String.join("", Database.MIGRATIONS.subList(0, 6)).split(";")) if (!sql.isBlank()) st.execute(sql);
            st.execute("INSERT INTO rooms(room_key,room_id,name,password_hash) VALUES('k','r','Room','h')");
            st.execute("INSERT INTO devices(device_id,room_key,name,token_hash,last_seen_at)"
                    + " VALUES('d2','k','Two','t2',1),('d1','k','One','t1',1),('empty','k','None','t0',1)");
            st.execute("INSERT INTO telemetry VALUES('d1',5,x'1832'),('d1',6,x''),('d2',5,x'1833')");
            st.execute("INSERT INTO saved_lists VALUES('d1','folder','/a',x'0801',x'02',9)");
            Sql.update(c, "INSERT INTO saved_items VALUES('d1','message',1,10,4,0,?),('d1','message',1,11,4,0,x'0801'),"
                    + "('d1','notification',1,10,0,1,x'0801'),('d2','message',1,10,4,0,x'0802')", large);
            st.execute("PRAGMA user_version=6");
        }
        try (Database db = new Database()) {
            db.open(dir);
            assertEquals(List.of("d1|5|1832", "d1|6|", "d2|5|1833"), db.call(c -> Sql.list(c, rs -> rs.getString(1),
                    "SELECT device_id||'|'||at||'|'||hex(reading) FROM telemetry JOIN device_numbers ON nr=device_nr ORDER BY 1")).join());
            assertEquals(List.of("d1|message|1|10|4|0|9000", "d1|message|1|11|4|0|2", "d1|notification|1|10|0|1|2", "d2|message|1|10|4|0|2"),
                    db.call(c -> Sql.list(c, rs -> rs.getString(1), "SELECT device_id||'|'||kind||'|'||id||'|'||at||'|'||group_id||'|'||showing"
                            + "||'|'||length(data) FROM saved_items JOIN device_numbers ON nr=device_nr ORDER BY 1")).join());
            assertArrayEquals(large, db.call(c -> Sql.one(c, rs -> rs.getBytes(1),
                    "SELECT data FROM saved_items WHERE length(data)=9000")).join().orElseThrow());
            assertTrue(db.call(c -> Sql.list(c, rs -> 1, "PRAGMA foreign_key_check")).join().isEmpty());
            assertEquals(0, count(db, "SELECT freelist_count FROM pragma_freelist_count"), "the freed space is given back");

            DeviceStore store = new DeviceStore(db);
            SavedDataStore saved = new SavedDataStore(db, SavedDataCipher.open(dir));
            TelemetryLog log = new TelemetryLog(db, settings(db));
            assertEquals(50, log.read("d1", 0, 9, 9).join().getFirst().telemetry().getBatteryPercent());
            long number = count(db, "SELECT nr FROM device_numbers WHERE device_id='d1'");
            assertEquals(Enrollment.DONE, store.enroll("d1", "k", "One", "t3", null).join());
            assertEquals(number, count(db, "SELECT nr FROM device_numbers WHERE device_id='d1'"), "a new login changes nothing");
            assertEquals(2, log.read("d1", 0, 9, 9).join().size());
            assertTrue(saved.list("d1", SavedDataStore.FOLDER, "/a").join().isPresent());

            long newest = count(db, "SELECT max(nr) FROM device_numbers");
            for (String phone : List.of("d1", "d2", "empty")) assertTrue(store.removeDevice(phone).join());
            log.add("d1", 7, Telemetry.getDefaultInstance());
            saved.saveMessages("d1", List.of(TextMessage.newBuilder().setId(3).build()));
            for (String table : List.of("device_numbers", "telemetry", "saved_items", "saved_lists")) {
                assertEquals(0, count(db, "SELECT count(*) FROM " + table), table);
            }
            store.enroll("d1", "k", "One", "t4", null).join();
            assertTrue(count(db, "SELECT nr FROM device_numbers") > newest, "a number is not used again");
            log.add("d1", 7, Telemetry.getDefaultInstance());
            saved.saveMessages("d1", List.of(TextMessage.newBuilder().setId(3).build()));
            store.removeRoom("k").join();
            assertEquals(0, count(db, "SELECT (SELECT count(*) FROM telemetry)+(SELECT count(*) FROM saved_items)"));
        }
    }

    @Test
    void savedEntriesAreWrittenOnlyWhenTheyChange(@TempDir Path dir) throws Exception {
        try (Database db = new Database()) {
            db.open(dir);
            DeviceStore store = new DeviceStore(db);
            store.addRoom("r", "Room", "h").join();
            store.enroll("d", key(store, "r"), "Phone", "t", null).join();
            SavedDataStore saved = new SavedDataStore(db, SavedDataCipher.open(dir));
            Notification first = Notification.newBuilder().setId(1).setTimestampMs(5).setIsActive(true).build();
            Notification second = Notification.newBuilder().setId(2).setTimestampMs(6).setIsActive(true).build();
            NotificationList both = NotificationList.newBuilder().addNotifications(first).addNotifications(second)
                    .addActiveIds(1).addActiveIds(2).build();
            saved.saveNotifications("d", both, true);
            long changes = count(db, "SELECT total_changes()");
            saved.saveNotifications("d", both, true);
            assertEquals(changes, count(db, "SELECT total_changes()"));

            saved.saveNotifications("d", NotificationList.newBuilder().addActiveIds(2).build(), true);
            saved.saveNotification("d", second.toBuilder().setTitle("new").build());
            List<Notification> now = saved.notifications("d", SavedDataStore.Cursor.NEWEST, 9).join();
            assertEquals(List.of("new", ""), now.stream().map(Notification::getTitle).toList());
            assertEquals(List.of(true, false), now.stream().map(Notification::getIsActive).toList());
            assertEquals(new SavedDataStore.Cursor(6, 2), saved.lastNotification("d").join().orElseThrow());
        }
    }

    @Test
    void savedDataIsEncryptedAlsoWhatWasThereBefore(@TempDir Path dir) throws Exception {
        TextMessage message = TextMessage.newBuilder().setId(1).setTimestampMs(5).setConversationId(4).setText("private-text").build();
        byte[] folder = "\nprivate-folder".getBytes();
        try (Database db = new Database()) {
            db.open(dir);
            DeviceStore store = new DeviceStore(db);
            store.addRoom("r", "Room", "h").join();
            store.enroll("d", key(store, "r"), "Phone", "t", null).join();
            SavedDataStore saved = new SavedDataStore(db, SavedDataCipher.open(dir));
            // As an older server saved it, more than are encrypted in one go, and one empty value.
            db.callAtomic(c -> {
                for (int i = 1; i <= 1100; i++) Sql.update(c, "INSERT INTO saved_items SELECT nr,'message',?,5,4,0,? FROM device_numbers", i, message.toBuilder().setId(i).build().toByteArray());
                Sql.update(c, "INSERT INTO saved_items SELECT nr,'call',1,5,0,0,x'' FROM device_numbers");
                return Sql.update(c, "INSERT INTO saved_lists VALUES('d','folder','/a',?,x'02',9)", folder);
            }).join();
            assertEquals(1, saved.messages("d", 4, SavedDataStore.Cursor.NEWEST, 1).join().size(), "readable before");
            assertEquals(1102, saved.encryptOld().join());
            assertEquals(0, saved.encryptOld().join());
            assertEquals(1100, saved.messages("d", 4, SavedDataStore.Cursor.NEWEST, 2000).join().size());
            assertEquals(message, saved.messages("d", 4, new SavedDataStore.Cursor(5, 2), 1).join().getFirst());
            assertEquals(1, saved.calls("d", SavedDataStore.Cursor.NEWEST, 9).join().size());
            assertArrayEquals(folder, saved.list("d", SavedDataStore.FOLDER, "/a").join().orElseThrow().data());

            saved.saveMessages("d", List.of(message.toBuilder().setId(2000).setText("private-new").build()));
            db.call(c -> Sql.update(c, "UPDATE saved_items SET data=(SELECT data FROM saved_items WHERE id=2) WHERE id=3")).join();
            db.call(c -> Sql.update(c, "UPDATE saved_lists SET data=data||x'00'")).join();
            List<TextMessage> left = saved.messages("d", 4, SavedDataStore.Cursor.NEWEST, 2000).join();
            assertEquals(1100, left.size(), "one that was moved to another row is left out");
            assertTrue(left.stream().noneMatch(m -> m.getId() == 3));
            assertTrue(saved.list("d", SavedDataStore.FOLDER, "/a").join().isEmpty(), "a changed one");
        }
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : files.toList()) assertFalse(Files.readString(file, StandardCharsets.ISO_8859_1).contains("private-"), file.toString());
        }
    }

    @Test
    void theKeyOfSavedDataIsKeptPrivateAndNeverReplaced(@TempDir Path dir) throws Exception {
        byte[] stored = SavedDataCipher.open(dir).seal("a", new byte[]{7});
        assertArrayEquals(new byte[]{7}, SavedDataCipher.open(dir).open("a", stored), "after a restart");
        assertThrows(GeneralSecurityException.class, () -> SavedDataCipher.open(dir).open("b", stored));
        Path file = dir.resolve("saved-data.key");
        if (file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        }
        Files.write(file, new byte[5]);
        assertThrows(IOException.class, () -> SavedDataCipher.open(dir));
        assertEquals(5, Files.size(file));
    }

    private static long count(Database db, String sql) {
        return db.call(c -> Sql.one(c, rs -> rs.getLong(1), sql)).join().orElseThrow();
    }

    @Test
    void alertsGoOnlyToUsersWhoMaySeeThePhone(@TempDir Path dir) throws Exception {
        try (Database db = new Database()) {
            db.open(dir);
            UserStore users = new UserStore(db);
            PushStore push = new PushStore(db);
            DeviceStore devices = new DeviceStore(db);
            devices.addRoom("r", "Room", "h").join();
            String room = devices.rooms().join().get(0).roomKey();
            devices.enroll("phone", room, "Phone", "t", null).join();
            for (String id : List.of("in", "out")) {
                users.add(new UserStore.User(id, id, Role.VIEWER, 0, "h"), new UserStore.Rooms(false, id.equals("in") ? List.of(room) : List.of())).join();
                push.add(id, new PushStore.Subscription("https://" + id, "k", "a")).join();
            }
            assertEquals(List.of(new PushStore.Target(new PushStore.Subscription("https://in", "k", "a"), "Phone")), push.forDevice("phone").join());
            users.setPassword("in", "h2", "").join();
            assertEquals(List.of(), push.forDevice("phone").join(), "a new password ends them");
        }
    }
}
