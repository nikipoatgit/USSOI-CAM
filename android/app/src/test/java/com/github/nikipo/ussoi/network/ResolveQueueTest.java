package com.github.nikipo.ussoi.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class ResolveQueueTest {

    private final List<String> asked = new ArrayList<>();
    private final List<Runnable> timers = new ArrayList<>();
    private final ResolveQueue<String> queue = new ResolveQueue<>(new ResolveQueue.Worker<String>() {
        @Override
        public void resolve(String key, String service) {
            asked.add(service);
        }

        @Override
        public void later(long delayMs, Runnable task) {
            timers.add(task);
        }
    });

    @Test
    public void asksOneAtATime() {
        queue.add("a", "A");
        queue.add("b", "B");
        assertEquals(Arrays.asList("A"), asked);
        assertTrue(queue.succeeded());
        assertEquals(Arrays.asList("A", "B"), asked);
        assertTrue(queue.succeeded());
    }

    @Test
    public void triesAgainWhileAndroidIsBusy() {
        queue.add("a", "A");
        for (int i = 0; i < 10; i++) {
            queue.failed(true);
            runTimer();
        }
        assertEquals(11, asked.size());
        assertTrue(queue.succeeded());
    }

    @Test
    public void givesUpOnAServiceThatDoesNotAnswer() {
        queue.add("a", "A");
        queue.add("b", "B");
        for (int i = 0; i < 3; i++) {
            queue.failed(false);
            runTimer();
        }
        assertEquals(Arrays.asList("A", "A", "A", "B"), asked);
    }

    @Test
    public void ignoresTheAnswerOfALostService() {
        queue.add("a", "A");
        queue.add("b", "B");
        queue.remove("a");
        queue.remove("b");
        assertFalse(queue.succeeded());
        assertEquals(Arrays.asList("A"), asked);
    }

    @Test
    public void asksAgainForAServiceThatCameBackMeanwhile() {
        queue.add("a", "old");
        queue.remove("a");
        queue.add("a", "new");
        assertFalse(queue.succeeded());
        assertEquals(Arrays.asList("old", "new"), asked);
        assertTrue(queue.succeeded());
    }

    @Test
    public void staysQuietAfterClose() {
        queue.add("a", "A");
        queue.add("b", "B");
        queue.failed(true);
        queue.close();
        runTimer();
        assertEquals(Arrays.asList("A"), asked);
    }

    private void runTimer() {
        timers.remove(0).run();
    }
}
