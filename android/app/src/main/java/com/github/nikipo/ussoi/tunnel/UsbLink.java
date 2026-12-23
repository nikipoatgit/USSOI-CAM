package com.github.nikipo.ussoi.tunnel;

import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;

import com.hoho.android.usbserial.driver.UsbSerialDriver;
import com.hoho.android.usbserial.driver.UsbSerialPort;
import com.hoho.android.usbserial.driver.UsbSerialProber;

import java.io.IOException;

import ussoi.v1.ErrorCode;

final class UsbLink implements SerialLink {

    private static final int WRITE_CHUNK = 256;

    private final UsbManager manager;
    private final UsbPermission permission;
    private final TunnelConfig config;
    private volatile UsbSerialPort port;
    private volatile boolean closed;

    UsbLink(UsbManager manager, UsbPermission permission, TunnelConfig config) {
        this.manager = manager;
        this.permission = permission;
        this.config = config;
    }

    @Override
    public void open() throws LinkException {
        UsbDevice device = findDevice();
        if (device == null) throw new LinkException(ErrorCode.ERROR_CODE_NOT_FOUND, "The USB device is not plugged in.");
        if (!manager.hasPermission(device)) {
            permission.requestOnce(device);
            throw new LinkException(ErrorCode.ERROR_CODE_PERMISSION,
                    "The phone asks whether the app may use the USB device. Accept it on the phone.");
        }
        UsbSerialDriver driver = UsbSerialProber.getDefaultProber().probeDevice(device);
        if (driver == null) {
            throw new LinkException(ErrorCode.ERROR_CODE_UNSUPPORTED, "This USB device is not a known serial adapter.");
        }
        UsbDeviceConnection connection = manager.openDevice(device);
        if (connection == null) {
            throw new LinkException(ErrorCode.ERROR_CODE_NOT_FOUND, "The USB device could not be opened.");
        }
        UsbSerialPort opening = driver.getPorts().get(0);
        try {
            opening.open(connection);
            opening.setParameters(config.baudRate, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE);
        } catch (IOException | RuntimeException e) {
            // Not every driver closes the connection when opening fails.
            closeQuietly(opening);
            connection.close();
            throw new LinkException(ErrorCode.ERROR_CODE_INTERNAL,
                    "The USB serial port did not start: " + e.getMessage());
        }
        port = opening;
        if (closed) close();
    }

    @Override
    public int read(byte[] buffer) throws IOException {
        // Without a timeout, because on many devices a timed read loses the bytes of a transfer it cuts off.
        return port.read(buffer, 0);
    }

    @Override
    public void write(byte[] bytes) throws IOException {
        for (int from = 0; from < bytes.length; from += WRITE_CHUNK) {
            byte[] chunk = java.util.Arrays.copyOfRange(bytes, from, Math.min(bytes.length, from + WRITE_CHUNK));
            // Ten bits per byte, with generous room for a device that is still sending the bytes before.
            int timeoutMs = 2_000 + chunk.length * 10 * 1000 * 4 / config.baudRate;
            port.write(chunk, timeoutMs);
        }
    }

    @Override
    public void close() {
        closed = true;
        UsbSerialPort open = port;
        if (open != null) closeQuietly(open);
    }

    private static void closeQuietly(UsbSerialPort port) {
        try {
            port.close();
        } catch (IOException | RuntimeException ignored) {
            // Already closed or unplugged.
        }
    }

    private UsbDevice findDevice() {
        UsbDevice sameModel = null;
        for (UsbDevice device : manager.getDeviceList().values()) {
            if (device.getVendorId() != config.vendorId || device.getProductId() != config.productId) continue;
            if (config.serialNumber.isEmpty()) return device;
            if (!manager.hasPermission(device)) sameModel = device; // its serial number cannot be read yet
            else if (config.serialNumber.equals(device.getSerialNumber())) return device;
        }
        return sameModel;
    }
}
