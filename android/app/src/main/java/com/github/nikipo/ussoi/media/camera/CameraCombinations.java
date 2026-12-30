package com.github.nikipo.ussoi.media.camera;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Which cameras may be open at the same time. Immutable, and without Android code, so tests can use it.
 * Android says it only for the phone's own cameras. An external camera may always be tried beside others, because
 * nothing but opening it can tell whether it works. {@link CameraCatalog} makes one.
 */
final class CameraCombinations {
    private final Set<Set<String>> combinations;

    /** @param combinations sets of cameras that Android can run together. Empty means one built-in camera at a time */
    CameraCombinations(Set<Set<String>> combinations) {
        this.combinations = combinations;
    }

    /** Whether these built-in cameras may be open together. One alone always may. */
    boolean allow(Collection<String> builtIn) {
        Set<String> wanted = new HashSet<>(builtIn);
        if (wanted.size() <= 1) return true;
        for (Set<String> combination : combinations) if (combination.containsAll(wanted)) return true;
        return false;
    }

    /** The combinations of two or more of these built-in cameras, always in the same order, for the browsers. */
    List<List<String>> among(Collection<String> builtIn) {
        List<List<String>> result = new ArrayList<>();
        for (Set<String> combination : combinations) {
            Set<String> usable = new TreeSet<>(builtIn);
            usable.retainAll(combination);
            List<String> ids = new ArrayList<>(usable);
            if (ids.size() > 1 && !result.contains(ids)) result.add(ids);
        }
        result.sort((a, b) -> a.toString().compareTo(b.toString()));
        return result;
    }

    /** How many of these built-in cameras can be open together at best. */
    int most(Collection<String> builtIn) {
        int most = Math.min(1, builtIn.size());
        for (Set<String> combination : combinations) {
            Set<String> usable = new HashSet<>(builtIn);
            usable.retainAll(combination);
            most = Math.max(most, usable.size());
        }
        return most;
    }
}
