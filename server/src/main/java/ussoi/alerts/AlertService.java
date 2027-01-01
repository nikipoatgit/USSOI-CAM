package ussoi.alerts;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ussoi.auth.RateLimiter;
import ussoi.auth.Tokens;
import ussoi.db.EventLog;
import ussoi.db.PushStore;
import ussoi.http.ApiResponse;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Keeps what the rules of a phone noticed and tells the browsers of everybody who may see that phone. May be called
 * from any thread and never blocks.
 */
public final class AlertService {
    /** Alerts of one phone that are sent in {@link #WINDOW_MS}. More are only kept, so that nobody is flooded. */
    private static final int MAX_SENT = 20;
    private static final long WINDOW_MS = TimeUnit.MINUTES.toMillis(10);
    /** A phone may report what happened while it was offline. An older or a future time comes from a wrong clock. */
    private static final long OLDEST_MS = TimeUnit.DAYS.toMillis(7);
    private static final Logger log = LoggerFactory.getLogger("ussoi.Alerts");

    private final EventLog events;
    private final PushStore subscriptions;
    private final WebPush push;
    private final RateLimiter limit = new RateLimiter(MAX_SENT, WINDOW_MS, System::currentTimeMillis);

    public AlertService(EventLog events, PushStore subscriptions, WebPush push) {
        this.events = events;
        this.subscriptions = subscriptions;
        this.push = push;
    }

    /**
     * Keeps an alert and sends it.
     *
     * @param happenedAt in ms since 1970, by the clock of the phone
     * @param message a sentence for people
     * @param withSound whether the notification makes a sound and stays until somebody reads it
     */
    public void raise(String deviceId, long happenedAt, String message, boolean withSound) {
        long now = System.currentTimeMillis();
        long at = happenedAt > now || happenedAt < now - OLDEST_MS ? now : happenedAt;
        events.addAlert(at, message, deviceId);
        // The hash, because the limiter would take an id with a colon for an address.
        if (!limit.tryAcquire(Tokens.hash(deviceId))) {
            log.warn("{}: too many alerts, this one is kept but not sent", deviceId);
            return;
        }
        subscriptions.forDevice(deviceId).whenComplete((found, e) -> {
            if (e != null) {
                log.warn("cannot find who gets an alert: {}", e.getMessage());
                return;
            }
            for (PushStore.Target target : found) {
                byte[] payload = ApiResponse.object().put("title", target.deviceName()).put("body", message)
                        .put("deviceId", deviceId).put("timestamp", at).put("sound", withSound).toString().getBytes(StandardCharsets.UTF_8);
                push.send(target.subscription(), payload, () -> subscriptions.remove(target.subscription().endpoint()));
            }
        });
    }
}
