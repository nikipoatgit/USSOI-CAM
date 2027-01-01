package com.github.nikipo.ussoi.events;

import ussoi.v1.EventArea;
import ussoi.v1.EventPoint;
import ussoi.v1.Location;

/** Tells how far a location is outside of an area. The web UI does the same in {@code core/area.js}. */
final class AreaMath {

    private static final double METERS_PER_DEGREE = Math.toRadians(1) * 6_371_000;

    private AreaMath() {}

    /** @return in meters, negative inside. Around the area the earth counts as flat, which is good for some 100 km */
    static double metersBeyond(EventArea area, Location at) {
        double px = east(area, at.getLongitude());
        double py = north(area, at.getLatitude());
        int count = area.getCornersCount();
        if (count == 0) return Math.hypot(px, py) - area.getRadiusM();
        boolean inside = false;
        double nearest = Double.MAX_VALUE;
        EventPoint last = area.getCorners(count - 1);
        for (EventPoint corner : area.getCornersList()) {
            double x1 = east(area, corner.getLongitude());
            double y1 = north(area, corner.getLatitude());
            double dx = east(area, last.getLongitude()) - x1;
            double dy = north(area, last.getLatitude()) - y1;
            // A line from the phone to the east crosses the fence an odd number of times if the phone is inside.
            if ((y1 > py) != (y1 + dy > py) && px < dx * (py - y1) / dy + x1) inside = !inside;
            double length = dx * dx + dy * dy;
            double along = length == 0 ? 0 : Math.min(1, Math.max(0, ((px - x1) * dx + (py - y1) * dy) / length));
            nearest = Math.min(nearest, Math.hypot(px - x1 - along * dx, py - y1 - along * dy));
            last = corner;
        }
        return inside ? -nearest : nearest;
    }

    /** From the middle of the area to the east, in meters, the short way around the earth. */
    private static double east(EventArea area, double longitude) {
        double degrees = ((longitude - area.getLongitude() + 540) % 360 + 360) % 360 - 180;
        return degrees * METERS_PER_DEGREE * Math.cos(Math.toRadians(area.getLatitude()));
    }

    private static double north(EventArea area, double latitude) {
        return (latitude - area.getLatitude()) * METERS_PER_DEGREE;
    }
}
