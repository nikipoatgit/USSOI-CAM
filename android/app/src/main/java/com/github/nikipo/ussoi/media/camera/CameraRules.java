package com.github.nikipo.ussoi.media.camera;

import com.github.nikipo.ussoi.media.MediaException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

import ussoi.v1.ErrorCode;

/** Which cameras are there and which may be open together. {@link CameraCatalog} answers it in the app. */
public interface CameraRules {
    /** Whether the camera is there now. False for an unknown one. */
    boolean isConnected(String cameraId);

    /** Whether these cameras may be open at the same time. */
    boolean mayRunTogether(Collection<String> cameraIds);

    /** Whether this is a USB camera. False for an unknown one. */
    boolean isExternal(String cameraId);

    /** The name for the operator. */
    String label(String cameraId);

    /** Names the first of these cameras that cannot run beside {@code other}, for a text to the operator. */
    default String labelOfConflict(Collection<String> cameraIds, String other) {
        for (String id : cameraIds) if (!mayRunTogether(Arrays.asList(id, other))) return label(id);
        return "these cameras";
    }

    /**
     * Refuses cameras that cannot run beside each other or beside those that record.
     *
     * @param recording cameras that must not close. They may be among the wanted ones
     * @throws MediaException with a text for the operator
     */
    default void requireTogether(List<String> wanted, Collection<String> recording) throws MediaException {
        if (wanted.isEmpty()) return;
        if (!mayRunTogether(wanted)) {
            for (int i = 1; i < wanted.size(); i++) {
                for (String id : wanted.subList(0, i)) {
                    if (mayRunTogether(Arrays.asList(id, wanted.get(i)))) continue;
                    throw new MediaException(ErrorCode.ERROR_CODE_UNSUPPORTED, "This phone cannot run "
                            + label(id) + " and " + label(wanted.get(i)) + " at the same time.");
                }
            }
            throw new MediaException(ErrorCode.ERROR_CODE_UNSUPPORTED,
                    "This phone cannot run these cameras at the same time.");
        }
        List<String> together = new ArrayList<>(wanted);
        for (String id : recording) {
            if (wanted.contains(id)) continue;
            together.add(id);
            if (!mayRunTogether(together)) {
                throw new MediaException(ErrorCode.ERROR_CODE_INVALID_STATE, label(id)
                        + " is recording, and this phone cannot run " + labelOfConflict(wanted, id)
                        + " at the same time. Stop that recording first.");
            }
        }
    }
}
