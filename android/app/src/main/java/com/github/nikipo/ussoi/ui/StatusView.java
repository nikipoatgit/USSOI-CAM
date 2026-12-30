package com.github.nikipo.ussoi.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.view.LayoutInflater;
import android.widget.TextView;

import com.github.nikipo.ussoi.R;
import com.github.nikipo.ussoi.control.ConnectionFsm.State;
import com.github.nikipo.ussoi.databinding.ActivityMainBinding;
import com.github.nikipo.ussoi.databinding.RowActivityBinding;
import com.github.nikipo.ussoi.network.ServerAddress;
import com.github.nikipo.ussoi.service.SessionStatus;
import com.github.nikipo.ussoi.storage.Settings;

import java.util.Objects;

import ussoi.v1.Camera;
import ussoi.v1.CameraRecordingState;
import ussoi.v1.DeviceState;
import ussoi.v1.RecordingState;
import ussoi.v1.StreamState;
import ussoi.v1.TunnelState;

/**
 * What the screen shows while the service runs: connection, server, recordings, video, tunnels, and whether an admin
 * uses the remote shell or looks at files. {@link MainActivity} makes it and calls {@link #show} on every change.
 */
final class StatusView {

    /** For states that need no colour. */
    private static final int PLAIN = 0;

    private final ActivityMainBinding view;
    private final Context context;

    StatusView(ActivityMainBinding view) {
        this.view = view;
        this.context = view.getRoot().getContext();
    }

    /**
     * Draws everything again. Main thread only.
     *
     * @param settings gives the name and address of the server
     */
    void show(SessionStatus status, Settings settings) {
        view.state.setText(ConnectionStateFormatter.of(status.state));
        dot(view.state, colorOf(status.state));
        ScreenUtils.showOrHide(view.problem, status.problem);
        String address = Objects.toString(ServerAddress.parse(settings.server()), "").replaceAll("/$", "");
        String name = settings.serverName();
        boolean named = !name.isEmpty();
        view.serverName.setText(named ? name : address);
        ScreenUtils.showOrHide(view.serverAddress, named ? address.replace("http://", "") : "");
        view.activities.removeAllViews();
        if (status.device.getCameraRecordingsCount() == 0) {
            addRecording(context.getString(R.string.recording), status.device.getRecording(), false);
        }
        for (CameraRecordingState each : status.device.getCameraRecordingsList()) {
            addRecording(context.getString(R.string.recording_camera, cameraName(status.device, each.getCameraId())),
                    each.getState(), each.getWaitingForCamera());
        }
        addVideo(status.device.getStream());
        for (TunnelState tunnel : status.device.getTunnelsList()) addTunnel(tunnel);
        if (status.device.getShellOpen()) add(context.getString(R.string.remote_shell), R.string.tunnel_open, R.color.attention, "");
        if (status.device.getBrowseSessionOpen()) add(context.getString(R.string.phone_data), R.string.tunnel_open, R.color.attention, "");
    }

    /** @return a colour resource, or {@link #PLAIN} */
    private static int colorOf(State state) {
        switch (state) {
            case ONLINE:
                return R.color.live;
            case BACKOFF:
                return R.color.attention;
            case REJECTED:
                return R.color.error;
            default:
                return PLAIN;
        }
    }

    private static String cameraName(DeviceState device, String cameraId) {
        for (Camera camera : device.getCameraList().getCamerasList()) {
            if (camera.getCameraId().equals(cameraId)) return camera.getLabel();
        }
        return cameraId;
    }

    /** @param waiting the camera was unplugged, and the recording goes on when it is back */
    private void addRecording(String name, RecordingState recording, boolean waiting) {
        int text = R.string.activity_off;
        int color = PLAIN;
        switch (recording.getPhase()) {
            case PHASE_STARTING:
                text = R.string.activity_starting;
                break;
            case PHASE_ON:
                text = waiting ? R.string.activity_waiting_for_camera : R.string.recording;
                color = waiting ? R.color.attention : R.color.error;
                break;
            case PHASE_STOPPING:
                text = R.string.activity_saving;
                break;
            case PHASE_FAILED:
                text = R.string.activity_failed;
                color = R.color.error;
                break;
            default:
        }
        RowActivityBinding row = add(name, text, color, recording.getError().getMessage());
        if (recording.getPhase() == RecordingState.Phase.PHASE_ON && !waiting) showDuration(row, recording.getStartedAtMs());
    }

    /**
     * Shows a running clock in the row.
     *
     * @param startedAtMs start of the recording, in ms since 1970 by the phone's clock
     */
    private void showDuration(RowActivityBinding row, long startedAtMs) {
        row.value.setTypeface(Typeface.DEFAULT_BOLD);
        row.value.setTextColor(context.getColor(R.color.error));
        row.value.setFormat(context.getString(R.string.recording_since));
        row.value.setBase(SystemClock.elapsedRealtime() - Math.max(0, System.currentTimeMillis() - startedAtMs));
        row.value.start();
    }

    private void addVideo(StreamState stream) {
        int text = R.string.activity_off;
        int color = PLAIN;
        switch (stream.getPhase()) {
            case PHASE_STARTING:
                text = R.string.activity_starting;
                break;
            case PHASE_WAITING_FOR_PEER:
                text = R.string.activity_waiting;
                break;
            case PHASE_LIVE:
                text = stream.getPausedByLink() ? R.string.activity_paused_by_link : stream.getPaused() ? R.string.activity_paused : R.string.activity_live;
                color = stream.getPausedByLink() ? R.color.attention : stream.getPaused() ? PLAIN : R.color.live;
                break;
            case PHASE_STOPPING:
                text = R.string.activity_stopping;
                break;
            case PHASE_FAILED:
                text = R.string.activity_failed;
                color = R.color.error;
                break;
            default:
        }
        add(context.getString(R.string.video), text, color, stream.getError().getMessage());
    }

    private void addTunnel(TunnelState tunnel) {
        int text = R.string.tunnel_closed;
        int color = PLAIN;
        switch (tunnel.getPhase()) {
            case PHASE_OPENING:
                text = R.string.tunnel_opening;
                break;
            case PHASE_OPEN:
                text = R.string.tunnel_open;
                color = R.color.live;
                break;
            case PHASE_RETRYING:
                text = R.string.tunnel_retrying;
                color = R.color.attention;
                break;
            case PHASE_FAILED:
                text = R.string.activity_failed;
                color = R.color.error;
                break;
            default:
        }
        add(tunnel.getName(), text, color, tunnel.getError().getMessage());
    }

    /**
     * Adds one row.
     *
     * @param value string resource of the state
     * @param color colour resource of the dot, or {@link #PLAIN} for no dot
     * @param error shown below the row; empty for none
     */
    private RowActivityBinding add(String name, int value, int color, String error) {
        RowActivityBinding row = RowActivityBinding.inflate(LayoutInflater.from(context), view.activities, true);
        row.name.setText(name);
        row.value.setText(value);
        row.value.setTextColor(context.getColor(color == PLAIN ? R.color.text_secondary : R.color.text));
        dot(row.value, color);
        ScreenUtils.showOrHide(row.error, error);
        return row;
    }

    /** Puts a coloured dot before the text, or removes it for {@link #PLAIN}. */
    private void dot(TextView text, int color) {
        Drawable dot = null;
        if (color != PLAIN) {
            dot = context.getDrawable(R.drawable.dot).mutate();
            dot.setTint(context.getColor(color));
        }
        text.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null);
    }
}
