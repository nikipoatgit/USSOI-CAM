package com.github.nikipo.ussoi.media.camera;

import com.github.nikipo.ussoi.media.Completion;
import com.github.nikipo.ussoi.media.MediaException;
import com.github.nikipo.ussoi.media.camera.CameraEngine.Output;
import com.github.nikipo.ussoi.media.camera.CameraEngine.Role;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import ussoi.v1.Error;
import ussoi.v1.ErrorCode;

/**
 * Decides in which order cameras open and close, one change at a time. A camera that may not stay open beside a wanted
 * one is closed first, but never one that records: then the change is refused.
 * Android wants all built-in cameras of a combination open before the first one is set up. So when one joins others that
 * only stream, those close for a moment and open again together with it. Beside one that records it is tried without.
 * A single picture never closes a camera for itself, and gives way to everything else.
 * {@link Cameras} owns it and carries out what it says. Without Android code, so tests can use it. Not safe for
 * threads: everything runs on the camera thread.
 */
final class CameraScheduler {

    /** Drives the engine of each camera. */
    interface Engines {
        /** Opens a camera that gets its output next. Does nothing if it is open. */
        void open(String cameraId, String requestId, Completion completion);

        /** See {@link CameraEngine#attach}. */
        void attach(Role role, Output output, String requestId, Completion completion);

        /** See {@link CameraEngine#detach}. */
        void detach(Role role, String cameraId, String requestId, Runnable done);
    }

    /** Hears about an output that lost its camera to another one. */
    interface EndListener {
        /** The output is no longer attached. */
        void onEnded(Output output, Role role, Error error);
    }

    private final CameraRules rules;
    private final Engines engines;
    private final EndListener ends;
    private final ArrayDeque<Runnable> changes = new ArrayDeque<>();
    /** A change is being carried out, so the next one waits in {@link #changes}. */
    private boolean changing;
    /** The attached outputs by camera. A camera without any is not in it. */
    private final Map<String, Map<Role, Output>> inUse = new LinkedHashMap<>();

    CameraScheduler(CameraRules rules, Engines engines, EndListener ends) {
        this.rules = rules;
        this.engines = engines;
        this.ends = ends;
    }

    /**
     * Attaches the outputs, each to its own camera. One that fails does not stop the others.
     *
     * @param from the camera whose stream output is replaced, or {@code null}. It is closed first, and gets its output
     *             back if the change fails
     */
    void attach(Role role, List<Output> outputs, String from, String requestId, Cameras.Results results) {
        enqueue(() -> new Attach(role, outputs, from, requestId, results).start());
    }

    /** Never fails: after {@code done} the camera no longer uses the output's surface. */
    void detach(Role role, String cameraId, String requestId, Runnable done) {
        enqueue(() -> detachEach(role, Collections.singletonList(cameraId).iterator(), requestId, done));
    }

    /** Like {@link #detach} for every camera that has an output in this role when its turn comes. */
    void detachAll(Role role, String requestId, Runnable done) {
        enqueue(() -> {
            List<String> ids = new ArrayList<>();
            for (String id : inUse.keySet()) if (output(id, role) != null) ids.add(id);
            detachEach(role, ids.iterator(), requestId, done);
        });
    }

    private void detachEach(Role role, Iterator<String> ids, String requestId, Runnable done) {
        if (!ids.hasNext()) {
            done.run();
            continueWithNext();
            return;
        }
        String id = ids.next();
        engines.detach(role, id, requestId, () -> {
            remove(id, role);
            detachEach(role, ids, requestId, done);
        });
    }

    /**
     * The camera of this output has ended by itself.
     *
     * @return false if the output is not attached any more, so that nobody needs to hear about it
     */
    boolean ended(Output output, Role role) {
        if (output(output.cameraId(), role) != output) return false;
        remove(output.cameraId(), role);
        return true;
    }

    private void enqueue(Runnable change) {
        changes.add(change);
        if (!changing) continueWithNext();
    }

    /** Every change must end here once, or all later ones wait forever. */
    private void continueWithNext() {
        Runnable next = changes.poll();
        changing = next != null;
        if (next != null) next.run();
    }

    private Output output(String cameraId, Role role) {
        Map<Role, Output> outputs = inUse.get(cameraId);
        return outputs == null ? null : outputs.get(role);
    }

    private void put(Role role, Output output) {
        inUse.computeIfAbsent(output.cameraId(), id -> new EnumMap<>(Role.class)).put(role, output);
    }

    private void remove(String cameraId, Role role) {
        Map<Role, Output> outputs = inUse.get(cameraId);
        if (outputs == null) return;
        outputs.remove(role);
        if (outputs.isEmpty()) inUse.remove(cameraId);
    }

    /** One change that attaches outputs: close what is in the way, open, attach, report, give back. */
    private final class Attach {
        final Role role;
        final List<Output> outputs;
        final String from;
        final String requestId;
        final Cameras.Results results;
        /** Stream outputs whose camera was closed for this change. */
        final List<Output> closed = new ArrayList<>();
        /** Cameras that close only to open again together with the new ones. */
        final List<String> reopening = new ArrayList<>();
        /** Why cameras of this change do not run, by id. */
        final Map<String, Error> failures = new LinkedHashMap<>();

        Attach(Role role, List<Output> outputs, String from, String requestId, Cameras.Results results) {
            this.role = role;
            this.outputs = outputs;
            this.from = from;
            this.requestId = requestId;
            this.results = results;
        }

        void start() {
            List<String> wanted = new ArrayList<>();
            for (Output output : outputs) {
                String id = output.cameraId();
                if (rules.isConnected(id)) wanted.add(id);
                else failures.put(id, cameraError(rules.label(id) + " is not connected."));
            }
            try {
                List<String> closing = inTheWay(wanted);
                reopening.addAll(toReopen(wanted, closing));
                closing.addAll(reopening);
                close(closing.iterator());
            } catch (MediaException e) {
                for (String id : wanted) failures.put(id, e.toProto());
                finish();
            }
        }

        /** The cameras to close first. They only stream. */
        private List<String> inTheWay(List<String> wanted) throws MediaException {
            List<String> closing = new ArrayList<>();
            if (wanted.isEmpty()) return closing;
            List<String> recording = new ArrayList<>();
            for (String id : inUse.keySet()) if (output(id, Role.RECORDING) != null) recording.add(id);
            rules.requireTogether(wanted, recording);
            List<String> staying = new ArrayList<>(wanted);
            for (String id : recording) if (!wanted.contains(id)) staying.add(id);
            if (role == Role.PICTURE) {
                List<String> all = new ArrayList<>(inUse.keySet());
                for (String id : wanted) if (!all.contains(id)) all.add(id);
                if (rules.mayRunTogether(all)) return closing;
                throw new MediaException(ErrorCode.ERROR_CODE_CAMERA_ERROR, "This phone cannot run this camera beside the one that is in use now.");
            }
            for (String id : inUse.keySet()) {
                if (id.equals(from)) {
                    closing.add(id);
                } else if (!staying.contains(id)) {
                    staying.add(id);
                    if (rules.mayRunTogether(staying)) continue;
                    staying.remove(id);
                    closing.add(id);
                }
            }
            return closing;
        }

        /** The built-in cameras that stream now and get a new built-in one beside them. None if one of them records. */
        private List<String> toReopen(List<String> wanted, List<String> closing) {
            if (role == Role.PICTURE) return Collections.emptyList();
            List<String> running = new ArrayList<>();
            for (String id : inUse.keySet()) {
                if (rules.isExternal(id) || closing.contains(id)) continue;
                if (output(id, Role.RECORDING) != null) return Collections.emptyList();
                running.add(id);
            }
            for (String id : wanted) if (!rules.isExternal(id) && !inUse.containsKey(id)) return running;
            return Collections.emptyList();
        }

        private void close(Iterator<String> ids) {
            if (!ids.hasNext()) {
                openAll();
                return;
            }
            String id = ids.next();
            Output picture = output(id, Role.PICTURE);
            if (picture == null) {
                closeStream(id, ids);
                return;
            }
            engines.detach(Role.PICTURE, id, requestId, () -> {
                if (ended(picture, Role.PICTURE)) ends.onEnded(picture, Role.PICTURE, cameraError("The camera was needed for something else."));
                closeStream(id, ids);
            });
        }

        private void closeStream(String id, Iterator<String> ids) {
            Output output = output(id, Role.STREAM);
            if (output == null) { // a picture only, or "from" when its stream has ended meanwhile
                close(ids);
                return;
            }
            engines.detach(Role.STREAM, id, requestId, () -> {
                // It may have ended by itself while it was being closed. Its owner knows then.
                if (ended(output, Role.STREAM)) closed.add(output);
                close(ids);
            });
        }

        private void openAll() {
            List<Output> again = new ArrayList<>();
            for (Output output : closed) if (reopening.contains(output.cameraId())) again.add(output);
            closed.removeAll(again);
            Runnable next = () -> restore(again.iterator(), () -> attach(outputs.iterator()));
            if (outputs.size() + again.size() < 2) {
                next.run();
                return;
            }
            // A camera that streams and is wanted for a recording too is in both lists. The second open does nothing.
            openEach(again.iterator(), false, () -> openEach(outputs.iterator(), true, next));
        }

        /** @param isWanted whether a failure belongs to the answer. Else the camera is tried again when it is restored */
        private void openEach(Iterator<Output> rest, boolean isWanted, Runnable next) {
            Output output = nextWorking(rest);
            if (output == null) {
                next.run();
                return;
            }
            engines.open(output.cameraId(), requestId, error -> {
                if (error != null && isWanted) failures.put(output.cameraId(), error);
                openEach(rest, isWanted, next);
            });
        }

        /** Gives cameras their stream output back. The owner hears if that fails. */
        private void restore(Iterator<Output> rest, Runnable next) {
            if (!rest.hasNext()) {
                next.run();
                return;
            }
            Output output = rest.next();
            engines.attach(Role.STREAM, output, requestId, error -> {
                if (error == null) put(Role.STREAM, output);
                else ends.onEnded(output, Role.STREAM, error);
                restore(rest, next);
            });
        }

        private void attach(Iterator<Output> rest) {
            Output output = nextWorking(rest);
            if (output == null) {
                finish();
                return;
            }
            engines.attach(role, output, requestId, error -> {
                if (error == null) put(role, output);
                else failures.put(output.cameraId(), error);
                attach(rest);
            });
        }

        private Output nextWorking(Iterator<Output> rest) {
            while (rest.hasNext()) {
                Output output = rest.next();
                if (!failures.containsKey(output.cameraId())) return output;
            }
            return null;
        }

        /** Reports at once, because the server waits only 10 s, and then opens closed cameras again if possible. */
        private void finish() {
            results.done(failures);
            giveBack(closed.iterator());
        }

        private void giveBack(Iterator<Output> rest) {
            if (!rest.hasNext()) {
                continueWithNext();
                return;
            }
            Output output = rest.next();
            String id = output.cameraId();
            boolean replaced = id.equals(from);
            List<String> together = new ArrayList<>(inUse.keySet());
            together.add(id);
            if (replaced ? failures.size() < outputs.size() : !rules.mayRunTogether(together)) {
                if (!replaced) {
                    ends.onEnded(output, Role.STREAM, cameraError(rules.label(id)
                            + " was closed, because this phone cannot run it beside "
                            + rules.labelOfConflict(inUse.keySet(), id) + "."));
                }
                giveBack(rest);
                return;
            }
            restore(Collections.singletonList(output).iterator(), () -> giveBack(rest));
        }
    }

    private static Error cameraError(String message) {
        return MediaException.error(ErrorCode.ERROR_CODE_CAMERA_ERROR, message);
    }
}
