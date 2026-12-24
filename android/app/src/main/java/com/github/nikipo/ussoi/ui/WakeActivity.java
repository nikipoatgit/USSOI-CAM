package com.github.nikipo.ussoi.ui;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;

import com.github.nikipo.ussoi.service.UssoiService;

/**
 * Shows nothing for a moment. Android then lets the restarted service use the camera, sound and location again.
 * {@link UssoiService} opens it from Android 11 on, after a restart in the background. This needs the permission to
 * display over other apps.
 */
public final class WakeActivity extends Activity {

    /** Android looks at whether the app is visible when the service handles the request, not when it is sent. */
    private static final long VISIBLE_MS = 1_500;

    @Override
    protected void onResume() {
        super.onResume();
        if (UssoiService.isRunning()) UssoiService.refresh(this);
        new Handler(Looper.getMainLooper()).postDelayed(this::finish, VISIBLE_MS);
    }
}
