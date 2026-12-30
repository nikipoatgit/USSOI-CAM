package com.github.nikipo.ussoi.media.camera;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import ussoi.v1.Camera;
import ussoi.v1.MultiCamera;
import ussoi.v1.VideoSize;

/**
 * A phone with the cameras "back", "front", "usb1" and "usb2". Back and front cannot run together. All have 1280x720 at
 * 15 and 30 fps; back also has 1920x1080 and, as high speed, 1280x720 at 120 fps.
 */
public class FakeCameras implements CameraInfo {
    public final Set<String> unplugged = new HashSet<>();
    /** {@code null} for a phone that uses one camera at a time, as in version 3.0.0. */
    public MultiCamera limits = MultiCamera.newBuilder().setMaxViewCameras(3).setMaxRecordings(3).build();

    @Override
    public List<Camera> allCameras() {
        List<Camera> cameras = new ArrayList<>();
        for (String id : List.of("back", "front", "usb1", "usb2")) {
            Camera.Builder camera = Camera.newBuilder().setCameraId(id).setLabel(label(id))
                    .setDisconnected(unplugged.contains(id));
            if (id.equals("back")) {
                camera.addSizes(size(1920, 1080, 30)).addHighSpeedSizes(size(1280, 720, 120));
            }
            cameras.add(camera.addSizes(size(1280, 720, 15, 30)).build());
        }
        return cameras;
    }

    private static VideoSize size(int width, int height, Integer... fps) {
        return VideoSize.newBuilder().setWidth(width).setHeight(height).addAllFps(List.of(fps)).build();
    }

    @Override
    public MultiCamera multiCamera() {
        return limits;
    }

    @Override
    public boolean canEncode(int width, int height, int fps) {
        return width <= 1920 && fps <= 60;
    }

    @Override
    public boolean isConnected(String cameraId) {
        return find(cameraId) != null && !unplugged.contains(cameraId);
    }

    @Override
    public boolean mayRunTogether(Collection<String> cameraIds) {
        return !cameraIds.containsAll(List.of("back", "front"));
    }

    @Override
    public boolean isExternal(String cameraId) {
        return cameraId.startsWith("usb");
    }

    @Override
    public String label(String cameraId) {
        return cameraId.toUpperCase(java.util.Locale.ROOT);
    }

    @Override
    public boolean supports(String cameraId, int width, int height, int fps, boolean highSpeed) {
        Camera camera = find(cameraId);
        if (camera == null) return false;
        for (VideoSize size : highSpeed ? camera.getHighSpeedSizesList() : camera.getSizesList()) {
            if (size.getWidth() == width && size.getHeight() == height && size.getFpsList().contains(fps)) return true;
        }
        return false;
    }
}
