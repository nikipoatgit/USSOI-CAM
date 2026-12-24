package com.github.nikipo.ussoi.ui;

import android.content.Intent;
import android.graphics.Rect;
import android.os.Bundle;
import android.text.method.PasswordTransformationMethod;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModelProvider;

import com.github.nikipo.ussoi.R;
import com.github.nikipo.ussoi.control.ConnectionFsm.State;
import com.github.nikipo.ussoi.control.SessionConfig;
import com.github.nikipo.ussoi.databinding.ActivityMainBinding;
import com.github.nikipo.ussoi.network.ServerDiscovery;
import com.github.nikipo.ussoi.service.ServiceRestartReceiver;
import com.github.nikipo.ussoi.service.SessionStatus;
import com.github.nikipo.ussoi.service.UssoiService;
import com.github.nikipo.ussoi.storage.Settings;
import com.github.nikipo.ussoi.system.Permissions;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/**
 * Start and stop. Stopped it asks where to connect, running it shows what is going on.
 * It is the first screen of the app. It follows {@link SessionStatus} and passes the work to {@link UssoiService},
 * {@link ServerPicker} and {@link StatusView}.
 */
public final class MainActivity extends AppCompatActivity {

    private static final String START_AFTER_PERMISSIONS = "startAfterPermissions";
    private static final String TYPING_ADDRESS = "typingAddress";

    private ActivityMainBinding view;
    private Settings settings;
    private ServerDiscovery discovery;
    private ServerPicker picker;
    private StatusView statusView;
    /** Between {@code onStart} and {@code onStop}. The search for servers runs only then. */
    private boolean visible;
    /** Whether a session runs, from the last {@link SessionStatus}. */
    private boolean running;
    /** The user pressed Start and Android's permission questions are open. Survives a rotation. */
    private boolean startAfterPermissions;

    private final ActivityResultLauncher<String[]> permissions = registerForActivityResult(
            new ActivityResultContracts.RequestMultiplePermissions(), answers -> onPermissionsAnswered());

    @Override
    protected void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        EdgeToEdge.enable(this);
        view = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(view.getRoot());
        ScreenUtils.keepClearOfSystemBars(view.getRoot());
        settings = Settings.getOrReset(this);
        startAfterPermissions = state != null && state.getBoolean(START_AFTER_PERMISSIONS);

        picker = new ServerPicker(view, settings, state != null && state.getBoolean(TYPING_ADDRESS));
        statusView = new StatusView(view);
        bind(view.room, settings.room(), view.roomError, settings::setRoom);
        bind(view.password, settings.password(), view.passwordError, settings::setPassword);
        view.showPassword.setOnClickListener(v -> togglePassword());
        view.openSettings.setOnClickListener(v -> openSettings());
        view.attention.setOnClickListener(v -> openSettings());
        view.startStop.setOnClickListener(v -> onStartStop());

        discovery = new ViewModelProvider(this).get(ServerDiscoveryViewModel.class).discovery;
        discovery.servers().observe(this, picker::showFound);
        discovery.onWifi().observe(this, on -> view.searching.setText(on ? R.string.searching : R.string.no_wifi));
        SessionStatus.current().observe(this, this::showStatus);
    }

    @Override
    protected void onStart() {
        super.onStart();
        visible = true;
        if (!UssoiService.isRunning() && ServiceRestartReceiver.isWanted(this)) UssoiService.resume(this);
        searchIfUseful();
    }

    @Override
    protected void onStop() {
        super.onStop();
        visible = false;
        if (!isChangingConfigurations()) discovery.stop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ScreenUtils.keepScreenOn(this, settings.keepScreenOn());
        showAttention();
        // Only a visible app may add the camera, microphone and location to a running service.
        if (running) UssoiService.refresh(this);
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean(START_AFTER_PERMISSIONS, startAfterPermissions);
        state.putBoolean(TYPING_ADDRESS, picker.isTyping());
    }

    /** Switches between the setup and the running view. */
    private void showStatus(SessionStatus status) {
        running = status.isRunning();
        view.setup.setVisibility(running ? View.GONE : View.VISIBLE);
        view.status.setVisibility(running ? View.VISIBLE : View.GONE);
        if (running) statusView.show(status, settings);
        else ScreenUtils.showOrHide(view.stopReason, status.problem);
        view.startStop.setText(running ? R.string.stop : R.string.start);
        view.startStop.setEnabled(status.state != State.STOPPING);
        searchIfUseful();
    }

    /** Searches for servers only while the user can see the list. */
    private void searchIfUseful() {
        if (visible && !running) discovery.start();
        else discovery.stop();
    }

    /** Shows how many things need attention, as a link to the settings. */
    private void showAttention() {
        int count = SetupIssues.of(this).count();
        view.attention.setText(getResources().getQuantityString(R.plurals.attention, count, count));
        view.attention.setVisibility(count == 0 ? View.GONE : View.VISIBLE);
    }

    private void openSettings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    /** Stops a running session. Otherwise checks the fields, asks for missing permissions and then starts. */
    private void onStartStop() {
        if (running) {
            UssoiService.stop(this);
            return;
        }
        SessionConfig.Missing missing = SessionConfig.missing(settings);
        if (missing != null) {
            showMissing(missing);
            return;
        }
        List<String> names = new ArrayList<>();
        for (Permissions.Need need : Permissions.missing(this, settings.tunnels())) {
            names.addAll(Arrays.asList(need.names));
        }
        if (names.isEmpty()) {
            UssoiService.start(this);
        } else {
            startAfterPermissions = true;
            permissions.launch(names.toArray(new String[0]));
        }
    }

    /** Shows what is missing next to its field. */
    private void showMissing(SessionConfig.Missing missing) {
        switch (missing) {
            case ROOM:
                showMissing(missing, view.roomError, view.room);
                break;
            case PASSWORD:
                showMissing(missing, view.passwordError, view.password);
                break;
            default:
                showMissing(missing, view.serverError, picker.isTyping() ? view.server : view.servers);
        }
    }

    private static void showMissing(SessionConfig.Missing missing, TextView error, View field) {
        ScreenUtils.showOrHide(error, missing.message);
        field.requestFocus();
        error.post(() -> error.requestRectangleOnScreen(new Rect(0, 0, error.getWidth(),
                error.getHeight())));
    }

    private void onPermissionsAnswered() {
        settings.setAskedPermissions();
        showAttention();
        if (!startAfterPermissions) return;
        // What was refused only disables its own feature, and the settings say so.
        startAfterPermissions = false;
        UssoiService.start(this);
    }

    private void togglePassword() {
        boolean hidden = view.password.getTransformationMethod() != null;
        int cursor = view.password.getSelectionEnd();
        view.password.setTransformationMethod(hidden ? null : PasswordTransformationMethod.getInstance());
        view.password.setSelection(cursor);
        view.showPassword.setText(hidden ? R.string.hide : R.string.show);
    }

    /** Fills a field, saves every change and hides its error while the user types. */
    private static void bind(EditText field, String value, TextView error, Consumer<String> save) {
        ScreenUtils.bind(field, value, text -> {
            error.setVisibility(View.GONE);
            save.accept(text);
        });
    }
}
