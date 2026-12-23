package com.github.nikipo.ussoi.tunnel;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ByteQueueTest {

    @Test
    public void refusesWhatDoesNotFit() throws InterruptedException {
        ByteQueue queue = new ByteQueue(4);
        assertTrue(queue.offer(new byte[]{1, 2, 3}));
        assertFalse(queue.offer(new byte[]{4, 5}));
        assertArrayEquals(new byte[]{1, 2, 3}, queue.take());
        assertTrue(queue.offer(new byte[]{4, 5}));
        assertArrayEquals(new byte[]{4, 5}, queue.take());
    }

    @Test(timeout = 5_000)
    public void closeWakesTheWaitingWriter() throws InterruptedException {
        ByteQueue queue = new ByteQueue(4);
        Thread closer = new Thread(queue::close);
        closer.start();
        assertNull(queue.take());
    }
}
