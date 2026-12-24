package com.github.nikipo.ussoi.network;

import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Handler;

import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;

import com.github.nikipo.ussoi.logging.AppLog;

import java.net.InetAddress;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Finds the address behind a service name, in the way the Android version offers. Main thread only.
 * {@link ServerDiscovery} makes one for each search.
 */
interface ServiceResolver {

    /** Gets the results, on the main thread. */
    interface Listener {
        /**
         * The address of a service is known or has changed.
         *
         * @param key  the key given to {@link #add}
         * @param info the full answer, with port and TXT record
         */
        void onAddress(String key, List<InetAddress> hosts, NsdServiceInfo info);

        /** The service is no longer there. */
        void onGone(String key);
    }

    /**
     * Starts to look for the address of a service.
     *
     * @param key names the service in all later calls
     */
    void add(String key, NsdServiceInfo service);

    /** The service is gone, so its address is no longer of use. */
    void remove(String key);

    /** Nothing is reported afterwards. */
    void close();

    /** Picks {@link Watching} from Android 14 on and {@link Asking} before. */
    static ServiceResolver create(NsdManager nsd, Handler main, Listener listener) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
                ? new Watching(nsd, main, listener) : new Asking(nsd, main, listener);
    }

    /** Keeps following each service, so a changed address arrives by itself. */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    final class Watching implements ServiceResolver {

        private final NsdManager nsd;
        private final Handler main;
        private final Listener listener;
        private final Map<String, NsdManager.ServiceInfoCallback> watched = new HashMap<>();

        Watching(NsdManager nsd, Handler main, Listener listener) {
            this.nsd = nsd;
            this.main = main;
            this.listener = listener;
        }

        @Override
        public void add(String key, NsdServiceInfo service) {
            if (watched.containsKey(key)) return;
            NsdManager.ServiceInfoCallback callback = new NsdManager.ServiceInfoCallback() {
                @Override
                public void onServiceInfoCallbackRegistrationFailed(int error) {
                    AppLog.w("finder", "Following a server failed: " + error);
                    watched.remove(key, this);
                }

                @Override
                public void onServiceUpdated(@NonNull NsdServiceInfo info) {
                    if (watched.get(key) == this) listener.onAddress(key, info.getHostAddresses(), info);
                }

                @Override
                public void onServiceLost() {
                    if (watched.get(key) == this) listener.onGone(key);
                }

                @Override
                public void onServiceInfoCallbackUnregistered() {
                }
            };
            watched.put(key, callback);
            nsd.registerServiceInfoCallback(service, main::post, callback);
        }

        @Override
        public void remove(String key) {
            NsdManager.ServiceInfoCallback callback = watched.remove(key);
            if (callback != null) unregister(callback);
        }

        @Override
        public void close() {
            for (NsdManager.ServiceInfoCallback callback : watched.values()) unregister(callback);
            watched.clear();
        }

        private void unregister(NsdManager.ServiceInfoCallback callback) {
            try {
                nsd.unregisterServiceInfoCallback(callback);
            } catch (IllegalArgumentException e) {
                // The registration failed and the message about it is still on its way.
            }
        }
    }

    /** Asks once for each service, one after the other through {@link ResolveQueue}. For Android before 14. */
    final class Asking implements ServiceResolver, ResolveQueue.Worker<NsdServiceInfo> {

        private final NsdManager nsd;
        private final Handler main;
        private final Listener listener;
        private final ResolveQueue<NsdServiceInfo> queue = new ResolveQueue<>(this);

        Asking(NsdManager nsd, Handler main, Listener listener) {
            this.nsd = nsd;
            this.main = main;
            this.listener = listener;
        }

        @Override
        public void add(String key, NsdServiceInfo service) {
            queue.add(key, service);
        }

        @Override
        public void remove(String key) {
            queue.remove(key);
        }

        @Override
        public void close() {
            queue.close();
        }

        @Override
        public void later(long delayMs, Runnable task) {
            main.postDelayed(task, delayMs);
        }

        @Override
        @SuppressWarnings("deprecation") // The replacement needs Android 14.
        public void resolve(String key, NsdServiceInfo service) {
            nsd.resolveService(service, new NsdManager.ResolveListener() {
                @Override
                public void onResolveFailed(NsdServiceInfo info, int error) {
                    main.post(() -> queue.failed(error == NsdManager.FAILURE_ALREADY_ACTIVE));
                }

                @Override
                public void onServiceResolved(NsdServiceInfo info) {
                    main.post(() -> {
                        if (queue.succeeded()) listener.onAddress(key, Collections.singletonList(info.getHost()), info);
                    });
                }
            });
        }
    }
}
