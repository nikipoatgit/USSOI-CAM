package com.github.nikipo.ussoi.events;

import com.google.protobuf.InvalidProtocolBufferException;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.EventArea;
import ussoi.v1.EventPoint;
import ussoi.v1.EventRule;
import ussoi.v1.EventRules;
import ussoi.v1.EventSupport;
import ussoi.v1.EventTrigger;

/** The rules of this phone, those of the app first. It checks each change and stores it at once. Control thread only. */
final class EventRuleBook {

    static final int MAX_RULES = 50;
    private static final int MAX_NAME = 40;
    private static final int MIN_CORNERS = 3;
    private static final int MAX_CORNERS = 20;
    private static final int MIN_RADIUS_M = 20;
    private static final int MAX_RADIUS_M = 1_000_000;
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final EventSupport support;
    private final Consumer<byte[]> store;
    private final List<EventRule> rules = new ArrayList<>();

    /**
     * @param saved what {@code store} got last, in this or an older version of the app. Empty at the first start
     * @param store keeps the rules for the next start
     */
    EventRuleBook(byte[] saved, EventSupport support, Consumer<byte[]> store) {
        this.support = support;
        this.store = store;
        List<EventRule> known = read(saved);
        for (EventRule rule : builtIn()) {
            // The saved one wins, because the user may have changed it. New ones of an update are added.
            EventRule mine = find(known, rule.getRuleId());
            rules.add(mine == null ? rule : mine.toBuilder().setBuiltIn(true).setTrigger(rule.getTrigger()).build());
        }
        for (EventRule rule : known) {
            if (find(rules, rule.getRuleId()) == null) rules.add(rule.toBuilder().setBuiltIn(false).build());
        }
    }

    private static List<EventRule> read(byte[] saved) {
        try {
            return EventRules.parseFrom(saved).getRulesList();
        } catch (InvalidProtocolBufferException e) {
            return new ArrayList<>();
        }
    }

    /** What every phone begins with. Never change an id: phones have them stored. */
    private static List<EventRule> builtIn() {
        List<EventRule> all = new ArrayList<>();
        all.add(builtIn("phone-offline", EventTrigger.EVENT_TRIGGER_PHONE_OFFLINE, 0, true));
        all.add(builtIn("battery-low", EventTrigger.EVENT_TRIGGER_BATTERY_LOW, 20, true));
        all.add(builtIn("battery-hot", EventTrigger.EVENT_TRIGGER_BATTERY_HOT, 45, true));
        all.add(builtIn("charger-unplugged", EventTrigger.EVENT_TRIGGER_CHARGER_UNPLUGGED, 0, false));
        return all;
    }

    private static EventRule builtIn(String id, EventTrigger trigger, int threshold, boolean enabled) {
        return EventRule.newBuilder().setRuleId(id).setTrigger(trigger).setThreshold(threshold).setEnabled(enabled)
                .setBuiltIn(true).build();
    }

    EventRules all() {
        return EventRules.newBuilder().addAllRules(rules).build();
    }

    /** Adds the rule, or replaces the one with its id. Returns why not, or {@code null} if it is done. */
    Error save(EventRule wanted) {
        EventRule old = find(rules, wanted.getRuleId());
        String problem = problem(wanted, old);
        if (problem != null) return error(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, problem);
        if (old == null && rules.size() >= MAX_RULES) {
            return error(ErrorCode.ERROR_CODE_INVALID_STATE, "The phone keeps at most " + MAX_RULES + " events. Remove one first.");
        }
        EventRule rule = wanted.toBuilder().setBuiltIn(old != null && old.getBuiltIn()).build();
        if (old == null) rules.add(rule);
        else rules.set(rules.indexOf(old), rule);
        store.accept(all().toByteArray());
        return null;
    }

    /** Removes a rule. Returns why not, or {@code null} if it is gone, also when it was before. */
    Error remove(String ruleId) {
        EventRule old = find(rules, ruleId);
        if (old == null) return null;
        if (old.getBuiltIn()) {
            return error(ErrorCode.ERROR_CODE_INVALID_ARGUMENT, "This event comes with the app. It can only be switched off.");
        }
        rules.remove(old);
        store.accept(all().toByteArray());
        return null;
    }

    private String problem(EventRule rule, EventRule old) {
        if (!ID.matcher(rule.getRuleId()).matches()) return "The event has no valid id.";
        EventTrigger trigger = rule.getTrigger();
        if (!support.getTriggersList().contains(trigger)) return "This phone cannot watch for that.";
        if (old != null && old.getTrigger() != trigger) return "The kind of an event cannot be changed.";
        boolean alarm = rule.getAlarmSound() || rule.getAlarmLight();
        if (alarm && trigger == EventTrigger.EVENT_TRIGGER_PHONE_OFFLINE) return "A phone that is offline cannot give an alarm.";
        int highest = highestLimit(trigger);
        if (highest > 0 && (rule.getThreshold() < 1 || rule.getThreshold() > highest)) return "The limit must be from 1 to " + highest + ".";
        boolean hasArea = trigger == EventTrigger.EVENT_TRIGGER_AREA_LEFT || trigger == EventTrigger.EVENT_TRIGGER_AREA_ENTERED;
        return hasArea && !isValid(rule.getArea()) ? "The area is not valid. Choose it on the map." : null;
    }

    /** The highest threshold, or 0 for a trigger that has none. */
    private static int highestLimit(EventTrigger trigger) {
        switch (trigger) {
            case EVENT_TRIGGER_BATTERY_LOW:
            case EVENT_TRIGGER_BATTERY_HOT:
            case EVENT_TRIGGER_BATTERY_CHARGED:
                return 100;
            case EVENT_TRIGGER_SPEED_HIGH:
            case EVENT_TRIGGER_STORAGE_LOW:
                return 1_000;
            default:
                return 0;
        }
    }

    private static boolean isValid(EventArea area) {
        int corners = area.getCornersCount();
        if (corners > 0 && (corners < MIN_CORNERS || corners > MAX_CORNERS)) return false;
        for (EventPoint corner : area.getCornersList()) {
            if (!isPlace(corner.getLatitude(), corner.getLongitude())) return false;
        }
        return isPlace(area.getLatitude(), area.getLongitude())
                && area.getRadiusM() >= MIN_RADIUS_M && area.getRadiusM() <= MAX_RADIUS_M
                && area.getName().length() <= MAX_NAME;
    }

    /** False for NaN too. */
    private static boolean isPlace(double latitude, double longitude) {
        return Math.abs(latitude) <= 90 && Math.abs(longitude) <= 180;
    }

    private static EventRule find(List<EventRule> rules, String id) {
        for (EventRule rule : rules) {
            if (rule.getRuleId().equals(id)) return rule;
        }
        return null;
    }

    private static Error error(ErrorCode code, String message) {
        return Error.newBuilder().setCode(code).setMessage(message).build();
    }
}
