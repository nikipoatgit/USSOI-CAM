package com.github.nikipo.ussoi.media.camera;

import android.content.Context;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.MediaCodec;
import android.util.Range;
import android.util.Size;
import android.util.SizeF;

import com.github.nikipo.ussoi.media.MediaLog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import ussoi.v1.Camera;
import ussoi.v1.VideoSize;

/**
 * What each camera can deliver to a video encoder. Read once, then cached. Safe on any thread, but the first call is
 * slow. A size or rate is listed only if both the camera and an encoder of {@link AvcCodecs} can do it.
 * Except for {@link #cameras} and {@link #supports}, the methods need the id of a camera in this catalog.
 */
public final class CameraCatalog implements CameraPlan.Capabilities {
    /** Frames per second offered in a normal session. High-speed rates come from the camera. */
    private static final int[] NORMAL_RATES = {15, 24, 30, 60};
    /** Pixels. Smaller sizes are not offered. */
    private static final int MIN_WIDTH = 320;

    /** One camera: Android's description, and the message the browser gets. */
    private static final class Entry {
        final CameraCharacteristics characteristics;
        final Camera camera;

        Entry(CameraCharacteristics characteristics, Camera camera) {
            this.characteristics = characteristics;
            this.camera = camera;
        }
    }

    private final CameraManager manager;
    /** By camera id. {@code null} until the cameras were read. */
    private Map<String, Entry> entries;

    public CameraCatalog(Context context) {
        manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
    }

    /**
     * The usable cameras with their sizes and rates, for {@code DeviceHello}. Empty if Android cannot list them; the
     * next call tries again.
     */
    public synchronized List<Camera> cameras() {
        List<Camera> cameras = new ArrayList<>();
        for (Entry entry : entries().values()) cameras.add(entry.camera);
        return cameras;
    }

    @Override
    public synchronized boolean supports(String cameraId, int width, int height, int fps, boolean highSpeed) {
        Entry entry = entries().get(cameraId);
        if (entry == null) return false;
        for (VideoSize size : highSpeed ? entry.camera.getHighSpeedSizesList() : entry.camera.getSizesList()) {
            if (size.getWidth() == width && size.getHeight() == height) return size.getFpsList().contains(fps);
        }
        return false;
    }

    /** Clockwise angle the sensor is mounted at, which the system applies to texture outputs. */
    public synchronized int sensorOrientation(String cameraId) {
        Integer degrees = entries().get(cameraId).characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
        return degrees == null ? 0 : degrees;
    }

    /** Whether the camera faces the user. An external camera does not count as front. */
    public synchronized boolean isFront(String cameraId) {
        Integer facing = entries().get(cameraId).characteristics.get(CameraCharacteristics.LENS_FACING);
        return facing != null && facing == CameraMetadata.LENS_FACING_FRONT;
    }

    /**
     * The steadiest range that reaches {@code fps}: of all ranges that end there, the one with the highest start.
     *
     * @return {@code null} if the camera has no range that ends at {@code fps}
     */
    synchronized Range<Integer> fpsRange(String cameraId, int fps) {
        return bestRange(entries().get(cameraId).characteristics, fps);
    }

    /** Whether the camera can keep a moving picture in focus by itself. */
    synchronized boolean hasContinuousFocus(String cameraId) {
        int[] modes = entries().get(cameraId).characteristics
                .get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
        return contains(modes, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
    }

    private Map<String, Entry> entries() {
        if (entries != null) return entries;
        try {
            entries = readEntries();
            return entries;
        } catch (CameraAccessException | RuntimeException e) {
            // Not cached, so the next call tries again.
            MediaLog.e("camera", "", "Cannot list cameras", e);
            return Collections.emptyMap();
        }
    }

    /** Leaves out cameras that cannot be used in the normal way, such as depth sensors. */
    private Map<String, Entry> readEntries() throws CameraAccessException {
        Map<String, CameraCharacteristics> usable = new LinkedHashMap<>();
        List<CameraLabels.Lens> lenses = new ArrayList<>();
        for (String id : manager.getCameraIdList()) {
            CameraCharacteristics c = manager.getCameraCharacteristics(id);
            if (c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) == null || !hasCapability(c,
                    CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE)) continue;
            usable.put(id, c);
            lenses.add(new CameraLabels.Lens(side(c), fieldOfView(c)));
        }
        Iterator<String> labels = CameraLabels.label(lenses).iterator();
        Map<String, Entry> result = new LinkedHashMap<>();
        for (Map.Entry<String, CameraCharacteristics> each : usable.entrySet()) {
            CameraCharacteristics c = each.getValue();
            result.put(each.getKey(), new Entry(c, describe(each.getKey(), labels.next(), c)));
        }
        return result;
    }

    /** Builds the message for one camera. High-speed sizes are empty if the camera has no such mode. */
    private static Camera describe(String id, String label, CameraCharacteristics c) {
        StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Camera.Builder camera = Camera.newBuilder().setCameraId(id).setLabel(label).addAllSizes(normalSizes(c, map));
        if (hasCapability(c, CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO)) {
            camera.addAllHighSpeedSizes(highSpeedSizes(map));
        }
        return camera.build();
    }

    private static boolean hasCapability(CameraCharacteristics c, int capability) {
        return contains(c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES), capability);
    }

    /** Sizes for a normal session, largest first, each with the rates that camera and encoder reach. */
    private static List<VideoSize> normalSizes(CameraCharacteristics c, StreamConfigurationMap map) {
        List<Integer> rates = new ArrayList<>();
        for (int fps : NORMAL_RATES) if (bestRange(c, fps) != null) rates.add(fps);
        List<VideoSize> result = new ArrayList<>();
        for (Size size : largestFirst(map.getOutputSizes(MediaCodec.class))) {
            long minFrameNs = map.getOutputMinFrameDuration(MediaCodec.class, size);
            VideoSize.Builder builder = size(size);
            for (int fps : rates) {
                // Drivers round 1/60 s both ways, hence the 1 % margin.
                boolean fastEnough = minFrameNs <= 1_010_000_000L / fps;
                if (fastEnough && AvcCodecs.find(size.getWidth(), size.getHeight(), fps) != null) builder.addFps(fps);
            }
            if (builder.getFpsCount() > 0) result.add(builder.build());
        }
        return result;
    }

    /** Sizes for a constrained high-speed session, largest first, with their rates. */
    private static List<VideoSize> highSpeedSizes(StreamConfigurationMap map) {
        List<VideoSize> result = new ArrayList<>();
        for (Size size : largestFirst(map.getHighSpeedVideoSizes())) {
            TreeSet<Integer> rates = new TreeSet<>();
            for (Range<Integer> range : map.getHighSpeedVideoFpsRangesFor(size)) {
                // Only a fixed range may feed an encoder.
                if (range.getLower().equals(range.getUpper())
                        && AvcCodecs.find(size.getWidth(), size.getHeight(), range.getUpper()) != null) {
                    rates.add(range.getUpper());
                }
            }
            if (!rates.isEmpty()) result.add(size(size).addAllFps(rates).build());
        }
        return result;
    }

    /** Drops sizes below {@link #MIN_WIDTH}. {@code sizes} may be {@code null}. */
    private static List<Size> largestFirst(Size[] sizes) {
        List<Size> list = new ArrayList<>();
        if (sizes != null) {
            for (Size size : sizes) if (size.getWidth() >= MIN_WIDTH) list.add(size);
        }
        list.sort(Comparator.comparingInt((Size s) -> s.getWidth() * s.getHeight()).reversed());
        return list;
    }

    private static VideoSize.Builder size(Size size) {
        return VideoSize.newBuilder().setWidth(size.getWidth()).setHeight(size.getHeight());
    }

    private static Range<Integer> bestRange(CameraCharacteristics c, int fps) {
        Range<Integer>[] ranges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
        if (ranges == null) return null;
        Range<Integer> best = null;
        for (Range<Integer> range : ranges) {
            if (range.getUpper() == fps && (best == null || range.getLower() > best.getLower())) best = range;
        }
        return best;
    }

    /** "Front", "Back" or "External", the first word of the camera's label. */
    private static String side(CameraCharacteristics c) {
        Integer facing = c.get(CameraCharacteristics.LENS_FACING);
        if (facing == null || facing == CameraMetadata.LENS_FACING_EXTERNAL) return "External";
        return facing == CameraMetadata.LENS_FACING_FRONT ? "Front" : "Back";
    }

    /** Horizontal, in radians, at the first focal length. 0 when unknown. */
    private static double fieldOfView(CameraCharacteristics c) {
        SizeF sensor = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
        float[] focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
        if (sensor == null || focal == null || focal.length == 0 || focal[0] <= 0) return 0;
        return 2 * Math.atan(sensor.getWidth() / (2 * focal[0]));
    }

    private static boolean contains(int[] values, int wanted) {
        if (values != null) for (int value : values) if (value == wanted) return true;
        return false;
    }
}
