package com.github.nikipo.ussoi.media.camera;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Names cameras for people, such as "Back", "Back wide", "Front" and "USB".
 * The first camera on a side is the main one; the others are compared with it. {@link CameraCatalog} uses it.
 */
final class CameraLabels {
    /** Lenses whose fields of view differ by less than this factor get the same name. */
    private static final double CLEARLY_DIFFERENT = 1.15;

    /** What the name of a camera depends on. */
    static final class Lens {
        final String side;
        final double fieldOfView;

        /** @param fieldOfView horizontal, in radians, 0 when unknown */
        Lens(String side, double fieldOfView) {
            this.side = side;
            this.fieldOfView = fieldOfView;
        }
    }

    private CameraLabels() {
    }

    /**
     * Gives every camera a different name. Equal names get a number from the second one on, as in "Back 2".
     *
     * @param lenses in the order of Android's camera list
     * @return one name for each lens, in the same order
     */
    static List<String> label(List<Lens> lenses) {
        Map<String, Lens> mains = new HashMap<>();
        Map<String, Integer> uses = new HashMap<>();
        List<String> labels = new ArrayList<>();
        for (Lens lens : lenses) {
            Lens main = mains.get(lens.side);
            String label = lens.side;
            if (main == null) {
                mains.put(lens.side, lens);
            } else if (lens.fieldOfView > main.fieldOfView * CLEARLY_DIFFERENT && main.fieldOfView > 0) {
                label += " wide";
            } else if (lens.fieldOfView > 0 && lens.fieldOfView < main.fieldOfView / CLEARLY_DIFFERENT) {
                label += " telephoto";
            }
            int use = uses.containsKey(label) ? uses.get(label) + 1 : 1;
            uses.put(label, use);
            labels.add(use == 1 ? label : label + " " + use);
        }
        return labels;
    }
}
