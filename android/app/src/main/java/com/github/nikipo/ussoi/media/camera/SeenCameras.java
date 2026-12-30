package com.github.nikipo.ussoi.media.camera;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * All cameras seen since the app started, and which of them are there now. A camera that is gone keeps its place.
 * Immutable, and without Android code, so tests can use it.
 *
 * @param <T> what is known about one camera
 */
final class SeenCameras<T> {
    private final Map<String, T> all;
    private final Set<String> connected;

    /** Starts with no camera. */
    SeenCameras() {
        this(Collections.emptyMap(), Collections.emptySet());
    }

    private SeenCameras(Map<String, T> all, Set<String> connected) {
        this.all = all;
        this.connected = connected;
    }

    /** By camera id, in the order in which they were first seen. */
    Map<String, T> all() {
        return Collections.unmodifiableMap(all);
    }

    /** Whether the camera is there now. False for an unknown one. */
    boolean isConnected(String cameraId) {
        return connected.contains(cameraId);
    }

    /**
     * Compares with the cameras that are there now.
     *
     * @param present ids from Android
     * @param read    reads a camera that is new or came back, because another one can get the id of an old one.
     *                {@code null} leaves it out
     * @return this object if nothing changed
     */
    SeenCameras<T> update(Collection<String> present, Function<String, T> read) {
        Map<String, T> nextAll = new LinkedHashMap<>(all);
        Set<String> nextConnected = new LinkedHashSet<>();
        for (String id : present) {
            T camera = isConnected(id) ? all.get(id) : read.apply(id);
            if (camera == null) continue;
            nextAll.put(id, camera);
            nextConnected.add(id);
        }
        return nextConnected.equals(connected) ? this : new SeenCameras<>(nextAll, nextConnected);
    }
}
