package com.github.nikipo.ussoi.browse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.rules.Timeout;

import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import ussoi.v1.Notification;

public class NotificationHistoryTest {

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();
    @Rule
    public final Timeout timeout = Timeout.seconds(20);

    private final BlockingQueue<Notification> later = new LinkedBlockingQueue<>();
    private File file;
    private NotificationHistory history;

    @Before
    public void setUp() {
        file = new File(folder.getRoot(), "notifications");
        history = new NotificationHistory(file, 10);
    }

    private static NotificationHistory.Posted posted(String key, String text, long at) {
        return new NotificationHistory.Posted(key, "App", "Title", text, at);
    }

    private List<Notification> all() throws InterruptedException {
        return history.listen(n -> { });
    }

    @Test
    public void keepsWhatWasDismissedNewestFirst() throws Exception {
        history.posted(posted("a", "one", 1));
        history.posted(posted("b", "two", 2));
        history.removed("a");
        List<Notification> all = all();
        assertEquals("two", all.get(0).getText());
        assertTrue(all.get(0).getIsActive());
        assertEquals("one", all.get(1).getText());
        assertFalse(all.get(1).getIsActive());
    }

    @Test
    public void ignoresRepeatsAndKeepsTheOldTextOfAChange() throws Exception {
        history.listen(later::add);
        history.posted(posted("a", "one", 1));
        history.posted(posted("a", "one", 2));
        history.posted(posted("a", "two", 3));
        assertEquals(2, all().size());
        Notification first = later.poll(5, TimeUnit.SECONDS);
        Notification hidden = later.poll(5, TimeUnit.SECONDS);
        assertEquals(first.getId(), hidden.getId());
        assertFalse(hidden.getIsActive());
        assertEquals("two", later.poll(5, TimeUnit.SECONDS).getText());
        assertTrue(later.isEmpty());
    }

    @Test
    public void keepsOnlyTheLatest() throws Exception {
        for (int i = 0; i < NotificationHistory.MAX + 5; i++) history.posted(posted("k" + i, "t" + i, i));
        List<Notification> all = all();
        assertEquals(NotificationHistory.MAX, all.size());
        assertEquals("t5", all.get(all.size() - 1).getText());
    }

    @Test
    public void forgetsTheKeysOfWhatIsNoLongerKept() throws Exception {
        history.posted(posted("a", "one", 1));
        for (int i = 0; i < NotificationHistory.MAX; i++) history.posted(posted("k" + i, "t" + i, i));
        history.listen(later::add);
        history.removed("a");
        history.posted(posted("a", "one", 1));
        assertEquals("one", all().get(0).getText());
        assertTrue(later.take().getIsActive());
        assertTrue(later.isEmpty());
    }

    @Test
    public void hidesOnlyWhatIsActiveOldestFirst() throws Exception {
        history.posted(posted("a", "one", 1));
        history.posted(posted("b", "two", 2));
        history.posted(posted("a", "three", 3));
        history.listen(later::add);
        history.setActive(Arrays.asList());
        all();
        assertEquals("two", later.take().getText());
        assertEquals("three", later.take().getText());
        assertTrue(later.isEmpty());
        assertTrue(all().stream().noneMatch(Notification::getIsActive));
    }

    @Test
    public void survivesARestartWithTheSameIds() throws Exception {
        history.posted(posted("a", "one", 1));
        history.posted(posted("b", "two", 2));
        List<Notification> before = all();
        while (!file.exists()) Thread.sleep(5);
        history = new NotificationHistory(file, 10);
        assertEquals(before, all());
        // "a" was dismissed meanwhile, "c" is new.
        history.setActive(Arrays.asList(posted("c", "three", 3), posted("b", "two", 2)));
        List<Notification> after = all();
        assertEquals(3, after.size());
        assertEquals(before.get(0), after.get(1));
        assertFalse(after.get(2).getIsActive());
        assertTrue(after.get(0).getId() > before.get(0).getId());
    }

    @Test
    public void neverUsesAnIdAgainAfterItWasDeleted() throws Exception {
        history.posted(posted("a", "one", 1));
        long old = all().get(0).getId();
        history.clear();
        all();
        Thread.sleep(5);
        history = new NotificationHistory(file, 10);
        history.posted(posted("a", "two", 2));
        assertTrue(all().get(0).getId() > old);
    }

    @Test
    public void isDeletedWhenTurnedOff() throws Exception {
        history.posted(posted("a", "one", 1));
        while (!file.exists()) Thread.sleep(5);
        history.clear();
        assertTrue(all().isEmpty());
        assertFalse(file.exists());
    }
}
