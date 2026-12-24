package com.github.nikipo.ussoi.media;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;

import ussoi.v1.ErrorCode;

/** The Android permissions video and sound need. The app asks for them; this class only checks them. */
public final class MediaPermissions {
    private MediaPermissions() {
    }

    /**
     * Checks the camera permission and, for sound, the microphone permission.
     * @param audio whether sound is wanted
     * @throws MediaException with {@code PERMISSION} if one is missing
     */
    public static void require(Context context, boolean audio) throws MediaException {
        if (isMissing(context, Manifest.permission.CAMERA)) {
            throw new MediaException(ErrorCode.ERROR_CODE_ANDROID_PERMISSION,
                    "The app may not use the camera. Allow it in the phone's settings.");
        }
        if (audio && isMissing(context, Manifest.permission.RECORD_AUDIO)) {
            throw new MediaException(ErrorCode.ERROR_CODE_ANDROID_PERMISSION,
                    "The app may not use the microphone. Allow it in the phone's settings, or turn sound off.");
        }
    }

    private static boolean isMissing(Context context, String permission) {
        return context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED;
    }
}
