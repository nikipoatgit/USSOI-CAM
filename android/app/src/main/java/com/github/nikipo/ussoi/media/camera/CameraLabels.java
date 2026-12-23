package com.github.nikipo.ussoi.media.camera;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Names cameras for people. The first camera on a side is the main one; the others are compared with it. */
final class CameraLabels {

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

    static List<String> label(List<Lens> lenses) {
        Map<String, Lens> mains = new HashMap<>();
        Map<String, Integer> uses = new HashMap<>();
        List<String> labels = new ArrayList<>();
        for (Lens lens : lenses) {
            Lens main = mains.get(lens.side);
            String label = lens.side;
            if (main == null) {
                mains.put(lens.side, lens);
            } else if (lens.fieldOfView > main.fieldOfView * 1.15 && main.fieldOfView > 0) {
                label += " wide";
            } else if (lens.fieldOfView > 0 && lens.fieldOfView < main.fieldOfView / 1.15) {
                label += " telephoto";
            }
            int use = uses.containsKey(label) ? uses.get(label) + 1 : 1;
            uses.put(label, use);
            labels.add(use == 1 ? label : label + " " + use);
        }
        return labels;
    }
}
