package com.github.nikipo.ussoi.system;

import android.net.TrafficStats;
import android.os.Process;
import android.os.SystemClock;

import ussoi.v1.Telemetry;

/** This app's own traffic since the session started. It counts all traffic of the app, so also video and downloads. */
final class TrafficMeter {

    private long sent = TrafficStats.getUidTxBytes(Process.myUid());
    private long received = TrafficStats.getUidRxBytes(Process.myUid());
    /** Time of the last reading, in ms since the phone started. */
    private long atMs = SystemClock.elapsedRealtime();
    private long total;

    /** Adds the speed since the last call and the total of the session. */
    void read(Telemetry.Builder out) {
        long nowSent = TrafficStats.getUidTxBytes(Process.myUid());
        long nowReceived = TrafficStats.getUidRxBytes(Process.myUid());
        long nowMs = SystemClock.elapsedRealtime();
        long elapsed = Math.max(1, nowMs - atMs);
        // Counters are -1 when unsupported and restart from zero after some network resets.
        long up = Math.max(0, nowSent - sent);
        long down = Math.max(0, nowReceived - received);
        total += up + down;
        out.setUploadBytesPerS((int) (up * 1000 / elapsed));
        out.setDownloadBytesPerS((int) (down * 1000 / elapsed));
        out.setSessionBytes(total);
        sent = nowSent;
        received = nowReceived;
        atMs = nowMs;
    }
}
