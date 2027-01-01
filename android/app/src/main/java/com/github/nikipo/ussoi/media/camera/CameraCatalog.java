package com.github.nikipo.ussoi.media.camera;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.MediaCodec;
import android.os.Build;
import android.os.Handler;
import android.util.Range;
import android.util.Size;
import android.util.SizeF;

import androidx.annotation.NonNull;

import com.github.nikipo.ussoi.media.MediaLog;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

import ussoi.v1.Camera;
import ussoi.v1.CameraSet;
import ussoi.v1.MultiCamera;
import ussoi.v1.VideoSize;

/**
 * The phone's own cameras and the USB ones that Android lists: what each can deliver to a video encoder, and which may
 * be open together. A camera that was unplugged stays in the list. Read once, and again after {@link #watch} when
 * Android reports a change. Safe on any thread, but the first call is slow.
 * A size or rate is listed only if both the camera and an encoder of {@link AvcCodecs} can do it.
 * {@link #sensorOrientation}, {@link #isFront} and the methods for the engine need the id of a camera in this catalog.
 */
public final class CameraCatalog implements CameraInfo {
    /** Frames per second offered in a normal session. High-speed rates come from the camera. */
    private static final int[] NORMAL_RATES = {15, 24, 30, 60};
    /** Pixels. Smaller sizes are not offered. */
    private static final int MIN_WIDTH = 320;

    /** One camera: Android's description, and the message the browser gets, still without its label. */
    private static final class Entry {
        final CameraCharacteristics characteristics;
        final Camera camera;

        Entry(CameraCharacteristics characteristics, Camera camera) {
            this.characteristics = characteristics;
            this.camera = camera;
        }
    }

    /** Hears from Android about cameras. It also reports each one that opens or closes, in every app. */
    private final CameraManager.AvailabilityCallback availability = new CameraManager.AvailabilityCallback() {
        @Override
        public void onCameraAvailable(@NonNull String cameraId) {
            refresh();
            tellFree(cameraId);
        }

        @Override
        public void onCameraUnavailable(@NonNull String cameraId) {
            refresh();
        }
    };
    private final CameraManager manager;
    /** Android can work with cameras on USB. */
    private final boolean takesExternal;
    /** {@code null} until the cameras were read. Replaced as a whole, so that readers never wait. */
    private volatile SeenCameras<Entry> seen;
    /** Set before {@link #seen}, and never changed after it. */
    private volatile CameraCombinations combinations = new CameraCombinations(Collections.emptySet());
    private Handler listenerHandler;
    private Runnable listener;
    private Consumer<String> freeListener;

    public CameraCatalog(Context context) {
        manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        takesExternal = context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_EXTERNAL);
    }

    /**
     * Follows cameras that are plugged in or out, until {@link #close}. Call it once.
     *
     * @param handler   where the list is read again, which may take a moment, and where {@code onChanged} runs
     * @param onChanged the lists of this catalog are different now
     * @param onFree    nobody uses the camera with this id any more. Also after this app has closed it, or has failed to
     *                  open it
     */
    public synchronized void watch(Handler handler, Runnable onChanged, Consumer<String> onFree) {
        listenerHandler = handler;
        freeListener = onFree;
        listener = onChanged;
        manager.registerAvailabilityCallback(availability, handler);
    }

    /** Ends {@link #watch}. The lists can still be read. */
    public synchronized void close() {
        listener = null;
        freeListener = null;
        manager.unregisterAvailabilityCallback(availability);
    }

    /**
     * The usable cameras that are connected, with their sizes and rates, for {@code DeviceHello}. Empty if Android
     * cannot list them; the next call tries again.
     */
    public List<Camera> cameras() {
        List<Camera> cameras = allCameras();
        cameras.removeIf(Camera::getDisconnected);
        return cameras;
    }

    @Override
    public List<Camera> allCameras() {
        SeenCameras<Entry> now = seen();
        List<CameraLabels.Lens> lenses = new ArrayList<>();
        for (Entry entry : now.all().values()) {
            lenses.add(new CameraLabels.Lens(side(entry.characteristics), fieldOfView(entry.characteristics)));
        }
        List<String> labels = CameraLabels.label(lenses); // a later camera does not change the names before it
        List<Camera> cameras = new ArrayList<>();
        for (Entry entry : now.all().values()) {
            cameras.add(entry.camera.toBuilder().setLabel(labels.get(cameras.size()))
                    .setDisconnected(!now.isConnected(entry.camera.getCameraId())).build());
        }
        return cameras;
    }

    @Override
    public boolean canEncode(int width, int height, int fps) {
        return AvcCodecs.find(width, height, fps) != null;
    }

    @Override
    public MultiCamera multiCamera() {
        List<String> builtIn = new ArrayList<>();
        Map<String, Entry> all = seen().all();
        for (String id : all.keySet()) if (!isExternal(id)) builtIn.add(id);
        MultiCamera limits = MultiCameraLimits.of(builtIn.size(), combinations.most(builtIn),
                all.size() - builtIn.size(), takesExternal, AvcCodecs.maxInstances());
        if (limits == null) return null;
        MultiCamera.Builder result = limits.toBuilder();
        for (List<String> ids : combinations.among(builtIn)) {
            result.addCombinations(CameraSet.newBuilder().addAllCameraIds(ids));
        }
        return result.build();
    }

    @Override
    public boolean isConnected(String cameraId) {
        return seen().isConnected(cameraId);
    }

    @Override
    public boolean mayRunTogether(Collection<String> cameraIds) {
        List<String> builtIn = new ArrayList<>(cameraIds);
        builtIn.removeIf(this::isExternal);
        return combinations.allow(builtIn);
    }

    /** The name of the camera, also when it is gone. A plain word for an unknown one. */
    @Override
    public String label(String cameraId) {
        Camera camera = find(cameraId);
        return camera == null ? "The camera" : camera.getLabel();
    }

    @Override
    public boolean isExternal(String cameraId) {
        Entry entry = seen().all().get(cameraId);
        return entry != null && entry.camera.getKind() == Camera.Kind.KIND_USB;
    }

    /**
     * Stands for the time since the camera was last plugged in: another object after it was gone, also when it came back
     * at once. {@code null} while it is not there.
     */
    Object connection(String cameraId) {
        SeenCameras<Entry> now = seen();
        return now.isConnected(cameraId) ? now.all().get(cameraId) : null;
    }

    /** True also for a camera that is gone, if it could do this. */
    @Override
    public boolean supports(String cameraId, int width, int height, int fps, boolean highSpeed) {
        Entry entry = seen().all().get(cameraId);
        if (entry == null) return false;
        for (VideoSize size : highSpeed ? entry.camera.getHighSpeedSizesList() : entry.camera.getSizesList()) {
            if (size.getWidth() == width && size.getHeight() == height) return size.getFpsList().contains(fps);
        }
        return false;
    }

    /** Clockwise angle the sensor is mounted at, which the system applies to texture outputs. */
    public int sensorOrientation(String cameraId) {
        Integer degrees = seen().all().get(cameraId).characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION);
        return degrees == null ? 0 : degrees;
    }

    /** Whether the camera faces the user. An external camera does not count as front. */
    public boolean isFront(String cameraId) {
        Integer facing = seen().all().get(cameraId).characteristics.get(CameraCharacteristics.LENS_FACING);
        return facing != null && facing == CameraMetadata.LENS_FACING_FRONT;
    }

    /**
     * The steadiest range that reaches {@code fps}: of all ranges that end there, the one with the highest start.
     *
     * @return {@code null} if the camera has no range that ends at {@code fps}
     */
    Range<Integer> fpsRange(String cameraId, int fps) {
        return bestRange(seen().all().get(cameraId).characteristics, fps);
    }

    /**
     * The part of the sensor that fills the picture at this zoom, from its middle.
     *
     * @return {@code null} if the camera does not tell its size; then it cannot zoom
     */
    Rect zoomed(String cameraId, float zoom) {
        Rect whole = seen().all().get(cameraId).characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        if (whole == null) return null;
        int width = Math.round(whole.width() / zoom);
        int height = Math.round(whole.height() / zoom);
        int left = (whole.width() - width) / 2;
        int top = (whole.height() - height) / 2;
        return new Rect(left, top, left + width, top + height);
    }

    /** Whether the camera can keep a moving picture in focus by itself. */
    boolean hasContinuousFocus(String cameraId) {
        int[] modes = seen().all().get(cameraId).characteristics
                .get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
        return contains(modes, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
    }

    private SeenCameras<Entry> seen() {
        if (seen == null) load();
        SeenCameras<Entry> now = seen;
        return now == null ? new SeenCameras<>() : now;
    }

    private synchronized void load() {
        if (seen == null) refresh();
    }

    /**
     * Asks Android which cameras are there now, and tells the listener if that changed or was read for the first time. Android does not report by
     * itself that a camera in use was unplugged, so {@link Cameras} calls this when one stops.
     */
    synchronized void refresh() {
        SeenCameras<Entry> before = seen;
        try {
            if (before == null) combinations = new CameraCombinations(readCombinations());
            SeenCameras<Entry> after = (before == null ? new SeenCameras<Entry>() : before)
                    .update(Arrays.asList(manager.getCameraIdList()), this::read);
            if (after == before) return;
            seen = after;
        } catch (CameraAccessException | RuntimeException e) {
            // Nothing is changed, so the next call tries again.
            MediaLog.e("camera", "", "Cannot list cameras", e);
            return;
        }
        MediaLog.i("camera", "", "cameras changed, now connected: " + cameras().size());
        Runnable target = listener;
        if (target != null) listenerHandler.post(target);
    }

    private synchronized void tellFree(String cameraId) {
        Consumer<String> target = freeListener;
        if (target != null) listenerHandler.post(() -> target.accept(cameraId));
    }

    private Set<Set<String>> readCombinations() throws CameraAccessException {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ? manager.getConcurrentCameraIds()
                : Collections.emptySet();
    }

    /** Returns {@code null} for cameras that cannot be used in the normal way, such as depth sensors. */
    private Entry read(String id) {
        try {
            CameraCharacteristics c = manager.getCameraCharacteristics(id);
            if (c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) == null || !hasCapability(c,
                    CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE)) return null;
            return new Entry(c, describe(id, c));
        } catch (CameraAccessException | RuntimeException e) {
            if (seen == null) throw new IllegalStateException("Cannot read camera " + id, e);
            // A new one may not be ready yet. It must not hide the others, and the next refresh tries again.
            MediaLog.w("camera", "", "Cannot read camera " + id, e);
            return null;
        }
    }

    /** Builds the message for one camera. High-speed sizes are empty if the camera has no such mode. */
    private static Camera describe(String id, CameraCharacteristics c) {
        StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Camera.Builder camera = Camera.newBuilder().setCameraId(id).addAllSizes(normalSizes(c, map))
                .setKind(isUsb(c) ? Camera.Kind.KIND_USB : Camera.Kind.KIND_BUILT_IN);
        camera.setHasLight(Boolean.TRUE.equals(c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE)));
        Float zoom = c.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
        camera.setMaxZoom(zoom == null ? 1 : Math.max(1, zoom));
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

    private static boolean isUsb(CameraCharacteristics c) {
        Integer facing = c.get(CameraCharacteristics.LENS_FACING);
        return facing != null && facing == CameraMetadata.LENS_FACING_EXTERNAL;
    }

    /** "Front", "Back" or "USB", the first word of the camera's label. */
    private static String side(CameraCharacteristics c) {
        if (isUsb(c)) return "USB";
        Integer facing = c.get(CameraCharacteristics.LENS_FACING);
        return facing != null && facing == CameraMetadata.LENS_FACING_FRONT ? "Front" : "Back";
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
