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

import ussoi.v1.RecordingState;
import ussoi.v1.StreamState;
import ussoi.v1.TunnelState;

/** What the screen shows while the service runs. */
final class StatusView {

    /** For states that need no colour. */
    private static final int PLAIN = 0;

    private final ActivityMainBinding view;
    private final Context context;

    StatusView(ActivityMainBinding view) {
        this.view = view;
        this.context = view.getRoot().getContext();
    }

    void show(SessionStatus status, Settings settings) {
        view.state.setText(StateText.of(status.state));
        dot(view.state, colorOf(status.state));
        Screens.showOrHide(view.problem, status.problem);
        String address = Objects.toString(ServerAddress.parse(settings.server()), "").replaceAll("/$", "");
        boolean named = !settings.serverName().isEmpty();
        view.serverName.setText(named ? settings.serverName() : address);
        Screens.showOrHide(view.serverAddress, named ? address.replace("http://", "") : "");
        view.activities.removeAllViews();
        addRecording(status.device.getRecording());
        addVideo(status.device.getStream());
        for (TunnelState tunnel : status.device.getTunnelsList()) addTunnel(tunnel);
    }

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

    private void addRecording(RecordingState recording) {
        String error = recording.getError().getMessage();
        switch (recording.getPhase()) {
            case PHASE_STARTING:
                add(R.string.recording, R.string.activity_starting, PLAIN, error);
                break;
            case PHASE_ON:
                RowActivityBinding row = add(R.string.recording, R.string.recording, R.color.error, error);
                row.value.setTypeface(Typeface.DEFAULT_BOLD);
                row.value.setTextColor(context.getColor(R.color.error));
                row.value.setFormat(context.getString(R.string.recording_since));
                row.value.setBase(SystemClock.elapsedRealtime()
                        - Math.max(0, System.currentTimeMillis() - recording.getStartedAtMs()));
                row.value.start();
                break;
            case PHASE_STOPPING:
                add(R.string.recording, R.string.activity_saving, PLAIN, error);
                break;
            case PHASE_FAILED:
                add(R.string.recording, R.string.activity_failed, R.color.error, error);
                break;
            default:
                add(R.string.recording, R.string.activity_off, PLAIN, error);
        }
    }

    private void addVideo(StreamState stream) {
        String error = stream.getError().getMessage();
        switch (stream.getPhase()) {
            case PHASE_STARTING:
                add(R.string.video, R.string.activity_starting, PLAIN, error);
                break;
            case PHASE_WAITING_PEER:
                add(R.string.video, R.string.activity_waiting, PLAIN, error);
                break;
            case PHASE_LIVE:
                if (stream.getPaused()) add(R.string.video, R.string.activity_paused, PLAIN, error);
                else add(R.string.video, R.string.activity_live, R.color.live, error);
                break;
            case PHASE_STOPPING:
                add(R.string.video, R.string.activity_stopping, PLAIN, error);
                break;
            case PHASE_FAILED:
                add(R.string.video, R.string.activity_failed, R.color.error, error);
                break;
            default:
                add(R.string.video, R.string.activity_off, PLAIN, error);
        }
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

    private RowActivityBinding add(int name, int value, int color, String error) {
        return add(context.getString(name), value, color, error);
    }

    private RowActivityBinding add(String name, int value, int color, String error) {
        RowActivityBinding row = RowActivityBinding.inflate(LayoutInflater.from(context), view.activities, true);
        row.name.setText(name);
        row.value.setText(value);
        row.value.setTextColor(context.getColor(color == PLAIN ? R.color.text_secondary : R.color.text));
        dot(row.value, color);
        Screens.showOrHide(row.error, error);
        return row;
    }

    private void dot(TextView text, int color) {
        Drawable dot = null;
        if (color != PLAIN) {
            dot = context.getDrawable(R.drawable.dot).mutate();
            dot.setTint(context.getColor(color));
        }
        text.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null);
    }
}
