package com.github.nikipo.ussoi.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.SharedPreferences;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;

public class CachedBooleanPreferenceTest {

    private volatile boolean stored;
    private volatile boolean broken;
    private volatile int reads;
    private Runnable whileReading = () -> { };
    private Runnable whileStoring = () -> { };

    private final SharedPreferences.Editor editor = (SharedPreferences.Editor) Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[]{SharedPreferences.Editor.class}, (self, method, args) -> {
                if (method.getName().equals("putBoolean")) {
                    whileStoring.run();
                    if (broken) throw new SecurityException("cannot encrypt");
                    stored = (Boolean) args[1];
                }
                return method.getName().equals("apply") ? null : self;
            });
    private final SharedPreferences prefs = (SharedPreferences) Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[]{SharedPreferences.class}, (self, method, args) -> {
                if (method.getName().equals("edit")) return editor;
                reads++;
                boolean value = stored;
                whileReading.run();
                return value;
            });
    private final CachedBooleanPreference shared = new CachedBooleanPreference(prefs, "key");

    @Test
    public void readsTheStoredValueOnce() {
        stored = true;
        assertTrue(shared.isOn());
        assertTrue(shared.isOn());
        assertEquals(1, reads);
    }

    @Test
    public void aChangeCountsAtOnceAndIsStored() {
        assertFalse(shared.isOn());
        shared.set(true);
        assertTrue(shared.isOn() && stored);
        shared.set(false);
        assertFalse(shared.isOn() || stored);
    }

    @Test
    public void offCountsBeforeItIsStoredAndOnOnlyAfterwards() {
        whileStoring = () -> assertFalse(shared.isOn());
        shared.set(true);
        shared.set(false);
    }

    @Test
    public void whatCannotBeStoredDoesNotTurnOn() {
        broken = true;
        assertThrows(SecurityException.class, () -> shared.set(true));
        assertFalse(shared.isOn());
    }

    @Test(timeout = 5_000)
    public void aSlowFirstReadCannotUndoTurningOff() throws InterruptedException {
        stored = true;
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        whileReading = () -> {
            reading.countDown();
            try {
                goOn.await();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        };
        Thread reader = new Thread(shared::isOn);
        reader.start();
        reading.await();
        Thread off = new Thread(() -> shared.set(false));
        off.start();
        off.join(100);
        goOn.countDown();
        reader.join();
        off.join();
        assertFalse(shared.isOn() || stored);
    }
}
