package com.github.nikipo.ussoi.events;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import ussoi.v1.EventArea;
import ussoi.v1.EventRule;
import ussoi.v1.EventTrigger;
import ussoi.v1.Location;
import ussoi.v1.Telemetry;

/**
 * Decides when a rule fires. Each cause fires once, and again only after it was gone. Control thread only.
 */
final class EventEvaluator {

    /** How far a value must come back before its rule can fire again, in percent or degrees. */
    private static final int MARGIN = 3;
    private static final double EARTH_M = 6_371_000;

    /** Gets the rule that fired and what happened, as a sentence for people. */
    private final BiConsumer<EventRule, String> onFired;
    private List<EventRule> rules;
    /** The rules whose cause is there now. By rule and not by id, so that a changed rule starts afresh. */
    private final Set<EventRule> active = new HashSet<>();
    /** Whether the phone is outside of the area of a rule. Nothing until a location says so clearly. */
    private final Map<EventRule, Boolean> outside = new HashMap<>();

    private boolean hadWifi;
    private int readingsWithoutWifi;

    EventEvaluator(List<EventRule> rules, BiConsumer<EventRule, String> onFired) {
        this.rules = rules;
        this.onFired = onFired;
    }

    /** Takes the rules after a change. Those that stayed the same keep what they know. */
    void setRules(List<EventRule> rules) {
        this.rules = rules;
        active.retainAll(rules);
        outside.keySet().retainAll(rules);
    }

    /** Whether a rule with this trigger is switched on. */
    boolean watches(EventTrigger trigger) {
        for (EventRule rule : rules) {
            if (rule.getEnabled() && rule.getTrigger() == trigger) return true;
        }
        return false;
    }

    /** Something happened at this moment that is not a value, such as the screen going on. */
    void happened(EventTrigger trigger, String message) {
        for (EventRule rule : rules) {
            if (rule.getEnabled() && rule.getTrigger() == trigger) onFired.accept(rule, message);
        }
    }

    /**
     * Compares the phone with the rules. Values that are unknown change nothing.
     *
     * @param freeGb free storage, below 0 if unknown
     */
    void read(Telemetry now, double freeGb) {
        boolean onWifi = now.getNetworkType().equals("Wi-Fi");
        // Two readings, because a change between two Wi-Fi stations takes a moment.
        readingsWithoutWifi = onWifi ? 0 : readingsWithoutWifi + 1;
        hadWifi |= onWifi;
        for (EventRule rule : rules) {
            if (!rule.getEnabled()) continue;
            switch (rule.getTrigger()) {
                case EVENT_TRIGGER_BATTERY_LOW:
                    if (!now.hasBatteryPercent()) break;
                    int percent = now.getBatteryPercent();
                    compare(rule, percent <= rule.getThreshold(), percent >= rule.getThreshold() + MARGIN,
                            "The battery is low: " + percent + " %.");
                    break;
                case EVENT_TRIGGER_BATTERY_HOT:
                    if (!now.hasBatteryTemperatureC()) break;
                    float degrees = now.getBatteryTemperatureC();
                    compare(rule, degrees >= rule.getThreshold(), degrees <= rule.getThreshold() - MARGIN,
                            "The battery is hot: " + Math.round(degrees) + " °C.");
                    break;
                case EVENT_TRIGGER_BATTERY_CHARGED:
                    if (!now.hasBatteryPercent()) break;
                    int charge = now.getBatteryPercent();
                    compare(rule, charge >= rule.getThreshold(), charge <= rule.getThreshold() - MARGIN,
                            "The battery is charged: " + charge + " %.");
                    break;
                case EVENT_TRIGGER_SPEED_HIGH:
                    if (!now.getLocation().hasSpeedMps()) break;
                    double kmh = now.getLocation().getSpeedMps() * 3.6;
                    compare(rule, kmh >= rule.getThreshold(), kmh <= Math.max(0.5, rule.getThreshold() - MARGIN),
                            "The phone moves fast: " + Math.round(kmh) + " km/h.");
                    break;
                case EVENT_TRIGGER_STORAGE_LOW:
                    if (freeGb < 0) break;
                    compare(rule, freeGb <= rule.getThreshold(), freeGb >= rule.getThreshold() + 1,
                            String.format(Locale.ROOT, "The storage is almost full: %.1f GB free.", freeGb));
                    break;
                case EVENT_TRIGGER_WIFI_LOST:
                    compare(rule, hadWifi && readingsWithoutWifi >= 2, onWifi, "The phone lost the Wi-Fi.");
                    break;
                case EVENT_TRIGGER_AREA_LEFT:
                case EVENT_TRIGGER_AREA_ENTERED:
                    if (now.hasLocation()) locate(rule, now.getLocation());
                    break;
                default:
            }
        }
    }

    private void compare(EventRule rule, boolean isThere, boolean isGone, String message) {
        if (isThere && active.add(rule)) onFired.accept(rule, message);
        else if (isGone) active.remove(rule);
    }

    /** A rule for leaving also fires when the phone is outside from the start, because it may have left before. */
    private void locate(EventRule rule, Location at) {
        EventArea area = rule.getArea();
        double beyond = meters(area, at) - area.getRadiusM();
        boolean isOutside = beyond > 0;
        // What the accuracy can explain is no change.
        if (isOutside && beyond <= at.getAccuracyM()) return;
        Boolean before = outside.put(rule, isOutside);
        String place = area.getName().isEmpty() ? "its area" : area.getName();
        if (rule.getTrigger() == EventTrigger.EVENT_TRIGGER_AREA_LEFT) {
            if (isOutside && !Boolean.TRUE.equals(before)) onFired.accept(rule, "The phone is outside of " + place + ".");
        } else if (!isOutside && Boolean.TRUE.equals(before)) {
            onFired.accept(rule, "The phone has entered " + place + ".");
        }
    }

    private static double meters(EventArea a, Location b) {
        double lat1 = Math.toRadians(a.getLatitude());
        double lat2 = Math.toRadians(b.getLatitude());
        double dLat = Math.sin((lat2 - lat1) / 2);
        double dLon = Math.sin(Math.toRadians(b.getLongitude() - a.getLongitude()) / 2);
        double h = dLat * dLat + Math.cos(lat1) * Math.cos(lat2) * dLon * dLon;
        return 2 * EARTH_M * Math.asin(Math.min(1, Math.sqrt(h)));
    }
}
