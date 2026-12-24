package ussoi.lan;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Keeps one announcement per LAN address and follows changes of the network, such as a hotspot that is switched on
 * later. All work happens on one thread of its own. Problems are logged and never reach the server.
 */
public final class LanAnnouncer {
    /** Time between two looks at the network. */
    private static final int LOOK_S = 10;
    private static final Logger log = LoggerFactory.getLogger(LanAnnouncer.class);

    private final Callable<Set<Inet4Address>> addresses;
    private final Announcement.Starter starter;
    private final ScheduledExecutorService thread = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("lan").daemon().factory());
    /** Used only on {@link #thread}, like {@link #warned}. */
    private final Map<Inet4Address, Announcement> running = new HashMap<>();
    /** What has been warned about, so that a lasting problem is not logged at every look. */
    private final Set<Object> warned = new HashSet<>();

    /**
     * @param bind the address the server listens on, may be the wildcard
     * @param name the name phones show for this server
     * @param port the real HTTP port, not 0
     */
    public LanAnnouncer(InetAddress bind, String name, int port) {
        this(() -> LanAddresses.find(bind), address -> new MdnsAnnouncement(address, name, port));
    }

    LanAnnouncer(Callable<Set<Inet4Address>> addresses, Announcement.Starter starter) {
        this.addresses = addresses;
        this.starter = starter;
    }

    /** Starts announcing and returns at once. Call it once. */
    public void start() {
        thread.scheduleWithFixedDelay(this::look, 0, LOOK_S, TimeUnit.SECONDS);
    }

    /** Compares the network with what is announced: ends what is gone or broken and starts what is missing. */
    void look() {
        Set<Inet4Address> wanted;
        try {
            wanted = addresses.call();
            warned.remove("network");
        } catch (Exception e) {
            warn("network", "cannot read the network interfaces, so phones may not find this server by themselves", e);
            return;
        }
        warned.removeIf(about -> about instanceof Inet4Address && !wanted.contains(about));
        for (Inet4Address address : List.copyOf(running.keySet())) {
            boolean gone = !wanted.contains(address);
            if (!gone && running.get(address).works()) continue;
            log.info("announcement on {} ended, {}", address.getHostAddress(),
                    gone ? "the address is gone" : "starting it again");
            close(address, running.remove(address));
        }
        for (Inet4Address address : wanted) {
            if (running.containsKey(address)) continue;
            try {
                running.put(address, starter.start(address));
                warned.remove(address);
                log.info("announcing this server on {}", address.getHostAddress());
            } catch (Exception e) {
                warn(address, "cannot announce this server on " + address.getHostAddress()
                        + ", so phones there need its address typed in. Trying again every " + LOOK_S + " s", e);
            }
        }
    }

    /** Starts saying goodbye and returns at once. */
    public void stop() {
        thread.execute(() -> {
            // At the same time, because each takes a second or more.
            List<Thread> closing = running.entrySet().stream().map(e -> Thread.ofPlatform().name("lan-stop").daemon()
                    .start(() -> close(e.getKey(), e.getValue()))).toList();
            for (Thread t : closing) {
                try {
                    t.join();
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
        thread.shutdown();
    }

    /** Waits until the goodbyes are out, but not longer than the given time. */
    public void awaitStopped(long timeout, TimeUnit unit) {
        try {
            if (!thread.awaitTermination(timeout, unit)) log.debug("stopped before the announcements had ended");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void close(Inet4Address address, Announcement announcement) {
        try {
            announcement.close();
        } catch (Exception e) {
            log.debug("ending the announcement on {} failed", address.getHostAddress(), e);
        }
    }

    /**
     * Logs a problem once, until it is solved and comes back.
     *
     * @param about what the problem concerns: an address, or "network"
     */
    private void warn(Object about, String message, Exception e) {
        if (warned.add(about)) log.warn("{} ({})", message, e.toString());
    }
}
