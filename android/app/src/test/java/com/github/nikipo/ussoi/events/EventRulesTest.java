package com.github.nikipo.ussoi.events;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import ussoi.v1.EventArea;
import ussoi.v1.EventPoint;
import ussoi.v1.EventRule;
import ussoi.v1.EventSupport;
import ussoi.v1.EventTrigger;
import ussoi.v1.Location;
import ussoi.v1.Telemetry;

public class EventRulesTest {

    private static final EventSupport ALL = EventSupport.newBuilder().addAllTriggers(Arrays.asList(
            EventTrigger.EVENT_TRIGGER_PHONE_OFFLINE, EventTrigger.EVENT_TRIGGER_BATTERY_LOW,
            EventTrigger.EVENT_TRIGGER_MOVED, EventTrigger.EVENT_TRIGGER_AREA_LEFT)).build();

    private byte[] saved = new byte[0];
    private final List<String> fired = new ArrayList<>();

    private EventRuleBook book() {
        return new EventRuleBook(saved, ALL, bytes -> saved = bytes);
    }

    private static EventRule.Builder rule(String id, EventTrigger trigger) {
        return EventRule.newBuilder().setRuleId(id).setTrigger(trigger).setEnabled(true);
    }

    private static EventRule.Builder area(EventTrigger trigger) {
        return rule("area", trigger).setArea(EventArea.newBuilder().setLatitude(10).setLongitude(20).setRadiusM(100));
    }

    private EventEvaluator evaluator(EventRule.Builder rule) {
        return new EventEvaluator(Collections.singletonList(rule.build()), (r, message) -> fired.add(message));
    }

    private static Telemetry battery(int percent) {
        return Telemetry.newBuilder().setBatteryPercent(percent).build();
    }

    /** @param meters to the north of the middle of the area */
    private static Telemetry at(double meters, float accuracy) {
        return Telemetry.newBuilder().setLocation(Location.newBuilder().setLatitude(10 + meters / 111_195).setLongitude(20)
                .setAccuracyM(accuracy)).build();
    }

    @Test
    public void rulesAreKeptForTheNextStart() {
        EventRuleBook first = book();
        assertEquals(4, first.all().getRulesCount());
        assertNull(first.save(first.all().getRules(1).toBuilder().setEnabled(false).setThreshold(10).setBuiltIn(false).build()));
        assertNull(first.save(rule("mine", EventTrigger.EVENT_TRIGGER_MOVED).setBuiltIn(true).build()));

        EventRuleBook next = book();
        assertEquals(first.all(), next.all());
        assertFalse(next.all().getRules(1).getEnabled());
        assertTrue("only the app decides that", next.all().getRules(1).getBuiltIn());
        assertFalse(next.all().getRules(4).getBuiltIn());
        assertNotNull(next.remove("battery-low"));
        assertNull(next.remove("mine"));
        assertNull("again", next.remove("mine"));
        assertEquals(4, book().all().getRulesCount());
    }

    @Test
    public void refusesWhatMakesNoSense() {
        EventRuleBook book = book();
        EventTrigger left = EventTrigger.EVENT_TRIGGER_AREA_LEFT;
        for (EventRule.Builder bad : Arrays.asList(
                rule("", EventTrigger.EVENT_TRIGGER_MOVED), rule("a b", EventTrigger.EVENT_TRIGGER_MOVED),
                rule("x", EventTrigger.EVENT_TRIGGER_SCREEN_ON), rule("x", EventTrigger.EVENT_TRIGGER_BATTERY_LOW),
                rule("battery-low", EventTrigger.EVENT_TRIGGER_MOVED), rule("x", left),
                rule("phone-offline", EventTrigger.EVENT_TRIGGER_PHONE_OFFLINE).setAlarmSound(true),
                rule("x", left).setArea(EventArea.newBuilder().setLatitude(Double.NaN).setRadiusM(100)))) {
            assertNotNull(bad.toString(), book.save(bad.build()));
        }
        assertEquals(0, saved.length);
        for (int i = 4; i < EventRuleBook.MAX_RULES; i++) assertNull(book.save(rule("r" + i, EventTrigger.EVENT_TRIGGER_MOVED).build()));
        assertNotNull(book.save(rule("more", EventTrigger.EVENT_TRIGGER_MOVED).build()));
        assertNull("a change still works", book.save(rule("r4", EventTrigger.EVENT_TRIGGER_MOVED).setEnabled(false).build()));
    }

    @Test
    public void aLowBatteryFiresOnceUntilItWasCharged() {
        EventEvaluator evaluator = evaluator(rule("b", EventTrigger.EVENT_TRIGGER_BATTERY_LOW).setThreshold(20));
        for (int percent : new int[]{21, 20, 19, 21, 20}) evaluator.read(battery(percent), -1);
        evaluator.read(Telemetry.getDefaultInstance(), -1);
        assertEquals(Collections.singletonList("The battery is low: 20 %."), fired);
        evaluator.read(battery(23), -1);
        evaluator.read(battery(20), -1);
        assertEquals(2, fired.size());
    }

    @Test
    public void leavingCountsOnlyBeyondTheAccuracy() {
        EventEvaluator evaluator = evaluator(area(EventTrigger.EVENT_TRIGGER_AREA_LEFT));
        evaluator.read(at(50, 10), -1);
        evaluator.read(at(150, 80), -1);
        assertEquals(0, fired.size());
        evaluator.read(at(150, 10), -1);
        evaluator.read(at(300, 10), -1);
        assertEquals(1, fired.size());
        evaluator.read(at(50, 10), -1);
        evaluator.read(at(300, 10), -1);
        assertEquals(2, fired.size());
    }

    @Test
    public void enteringNeedsToHaveBeenOutside() {
        EventEvaluator evaluator = evaluator(area(EventTrigger.EVENT_TRIGGER_AREA_ENTERED));
        evaluator.read(at(0, 5), -1);
        assertEquals(0, fired.size());
        evaluator.read(at(300, 5), -1);
        evaluator.read(at(0, 5), -1);
        assertEquals(1, fired.size());
    }

    @Test
    public void onlyRulesThatAreOnFire() {
        EventEvaluator evaluator = evaluator(rule("m", EventTrigger.EVENT_TRIGGER_MOVED).setEnabled(false));
        assertFalse(evaluator.watches(EventTrigger.EVENT_TRIGGER_MOVED));
        evaluator.happened(EventTrigger.EVENT_TRIGGER_MOVED, "moved");
        evaluator.setRules(Collections.singletonList(rule("m", EventTrigger.EVENT_TRIGGER_MOVED).build()));
        evaluator.happened(EventTrigger.EVENT_TRIGGER_MOVED, "moved");
        assertEquals(1, fired.size());
    }

    @Test
    public void aMovementCountsOnceUntilThePhoneLayStill() {
        MotionDetector detector = new MotionDetector();
        long now = 0;
        for (; now < 5_000; now += 200) assertFalse("noise", detector.add(now, 0.1 * (now / 200 % 2), 0, 9.8));
        assertFalse("one knock", detector.add(now += 200, 4, 0, 9.8));
        for (int i = 0; i < 20; i++) assertFalse(detector.add(now += 200, 0, 0, 9.8));
        int begins = 0;
        for (int i = 0; i < 50; i++) if (detector.add(now += 200, i % 2 * 5, 0, 9.8)) begins++;
        assertEquals(1, begins);
        for (int i = 0; i < 400; i++) assertFalse(detector.add(now += 200, 0, 0, 9.8));
        for (int i = 0; i < 50; i++) if (detector.add(now += 200, i % 2 * 5, 0, 9.8)) begins++;
        assertEquals(2, begins);
    }

    @Test
    public void wifiIsLostOnlyAfterItWasThere() {
        EventEvaluator evaluator = evaluator(rule("w", EventTrigger.EVENT_TRIGGER_WIFI_LOST));
        Telemetry wifi = Telemetry.newBuilder().setNetworkType("Wi-Fi").build();
        Telemetry other = Telemetry.newBuilder().setNetworkType("LTE").build();
        for (Telemetry now : Arrays.asList(other, other, other, wifi, other, wifi)) evaluator.read(now, -1);
        assertEquals("one reading is a change of station", 0, fired.size());
        for (Telemetry now : Arrays.asList(other, other, other)) evaluator.read(now, -1);
        assertEquals(1, fired.size());
    }

    @Test
    public void speedStorageAndChargeHaveLimits() {
        EventEvaluator speed = evaluator(rule("s", EventTrigger.EVENT_TRIGGER_SPEED_HIGH).setThreshold(50));
        for (float mps : new float[]{13, 14, 15}) {
            speed.read(Telemetry.newBuilder().setLocation(Location.newBuilder().setSpeedMps(mps)).build(), -1);
        }
        assertEquals(Collections.singletonList("The phone moves fast: 50 km/h."), fired);
        EventEvaluator storage = evaluator(rule("g", EventTrigger.EVENT_TRIGGER_STORAGE_LOW).setThreshold(2));
        for (double free : new double[]{-1, 2.5, 1.9, 1.5}) storage.read(Telemetry.getDefaultInstance(), free);
        assertEquals("The storage is almost full: 1.9 GB free.", fired.get(1));
        EventEvaluator charged = evaluator(rule("c", EventTrigger.EVENT_TRIGGER_BATTERY_CHARGED).setThreshold(100));
        for (int percent : new int[]{99, 100, 99, 100}) charged.read(battery(percent), -1);
        assertEquals(3, fired.size());
    }

    /** A triangle with its base in the south: 1,000 m wide and as high, its middle at 10, 20. */
    private static EventArea.Builder triangle() {
        double d = 500 / 111_195.0;
        double e = d / Math.cos(Math.toRadians(10));
        return EventArea.newBuilder().setLatitude(10).setLongitude(20).setRadiusM(708)
                .addCorners(EventPoint.newBuilder().setLatitude(10 + d).setLongitude(20))
                .addCorners(EventPoint.newBuilder().setLatitude(10 - d).setLongitude(20 + e))
                .addCorners(EventPoint.newBuilder().setLatitude(10 - d).setLongitude(20 - e));
    }

    private static double beyond(double northM, double eastM) {
        return AreaMath.metersBeyond(triangle().build(), Location.newBuilder().setLatitude(10 + northM / 111_195)
                .setLongitude(20 + eastM / 111_195 / Math.cos(Math.toRadians(10))).build());
    }

    @Test
    public void aFenceCountsItsSidesAndNotItsCircle() {
        assertEquals(100, beyond(600, 0), 1);
        assertEquals(-100, beyond(-400, 0), 1);
        assertEquals(200, beyond(-700, 300), 1);
        assertEquals("beside the top, inside of the circle", 312, beyond(400, 400), 2);
        EventRuleBook book = book();
        EventTrigger left = EventTrigger.EVENT_TRIGGER_AREA_LEFT;
        assertNull(book.save(rule("f", left).setArea(triangle()).build()));
        assertNotNull(book.save(rule("g", left).setArea(triangle().removeCorners(0)).build()));
        assertNotNull(book.save(rule("g", left).setArea(triangle().setCorners(0, EventPoint.newBuilder().setLatitude(91))).build()));
    }
}
