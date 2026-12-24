package com.github.nikipo.ussoi.tunnel;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothSocket;
import android.content.Context;

import java.io.IOException;
import java.util.UUID;

import ussoi.v1.ErrorCode;

/**
 * Classic Bluetooth serial (SPP) to a device that is already paired in Android's settings.
 * {@link TunnelManager} makes one for each attempt of a Bluetooth tunnel. The baud rate is not set here, because the
 * Bluetooth device decides it.
 */
final class BluetoothLink implements SerialLink {

    /** The standard service id of the Serial Port Profile. */
    private static final UUID SERIAL_PORT = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private final Context context;
    private final String address;
    /** Null until {@link #open} made it. Set by the reader thread, closed from any thread. */
    private volatile BluetoothSocket socket;
    /** Set by {@link #close}, so that an {@link #open} that runs at the same time ends too. */
    private volatile boolean closed;

    /** @param address the MAC address of the paired device */
    BluetoothLink(Context context, String address) {
        this.context = context;
        this.address = address;
    }

    @Override
    public void open() throws LinkException {
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null) {
            throw new LinkException(ErrorCode.ERROR_CODE_UNSUPPORTED, "This phone has no Bluetooth.");
        }
        try {
            if (!adapter.isEnabled()) {
                throw new LinkException(ErrorCode.ERROR_CODE_INVALID_STATE, "Bluetooth is off on the phone.");
            }
            socket = adapter.getRemoteDevice(address).createRfcommSocketToServiceRecord(SERIAL_PORT);
            if (closed) close();
            socket.connect();
        } catch (SecurityException e) {
            throw new LinkException(ErrorCode.ERROR_CODE_ANDROID_PERMISSION,
                    "The app may not use Bluetooth. Allow \"Nearby devices\" on the phone.");
        } catch (LinkException e) {
            throw e;
        } catch (IOException e) {
            close();
            throw new LinkException(ErrorCode.ERROR_CODE_NOT_FOUND,
                    "The Bluetooth device did not answer. Check that it is on, near and paired.");
        }
    }

    @Override
    public int read(byte[] buffer) throws IOException {
        return socket.getInputStream().read(buffer);
    }

    @Override
    public void write(byte[] bytes) throws IOException {
        socket.getOutputStream().write(bytes);
    }

    @Override
    public void close() {
        closed = true;
        BluetoothSocket open = socket;
        if (open == null) return;
        try {
            open.close();
        } catch (IOException ignored) {
            // Already gone.
        }
    }
}
