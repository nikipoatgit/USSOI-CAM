package com.github.nikipo.ussoi.network;

import android.content.Context;

import org.webrtc.PeerConnectionFactory;

/** Loads the WebRTC library, which video and tunnels share. */
public final class RtcLibrary {

    private static boolean loaded;

    private RtcLibrary() {
    }

    /** Loads the library at the first call, which takes a moment. Safe to call from any thread. */
    public static synchronized void load(Context context) {
        if (loaded) return;
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions
                .builder(context.getApplicationContext()).createInitializationOptions());
        loaded = true;
    }
}
