package com.github.nikipo.ussoi.tunnel;

import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;

import com.github.nikipo.ussoi.logging.AppLog;
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver;
import com.hoho.android.usbserial.driver.UsbSerialDriver;
import com.hoho.android.usbserial.driver.UsbSerialPort;
import com.hoho.android.usbserial.driver.UsbSerialProber;

import java.io.IOException;
import java.util.Arrays;
import java.util.Map;

import ussoi.v1.ErrorCode;

final class UsbLink implements SerialLink {

    private static final int WRITE_CHUNK = 256;

    private final UsbManager manager;
    private final UsbPermission permission;
    private final Map<String, UsbLink> inUse;
    private final TunnelConfig config;
    private volatile UsbSerialPort port;
    private volatile boolean closed;

    /** @param inUse shared by all links, so that two tunnels never open the same device */
    UsbLink(UsbManager manager, UsbPermission permission, Map<String, UsbLink> inUse, TunnelConfig config) {
        this.manager = manager;
        this.permission = permission;
        this.inUse = inUse;
        this.config = config;
    }

    @Override
    public void open() throws LinkException {
        UsbDevice device = findDevice();
        if (device == null) {
            throw new LinkException(ErrorCode.ERROR_CODE_NOT_FOUND,
                    "The USB device is not plugged in, or another tunnel uses it.");
        }
        if (!manager.hasPermission(device)) {
            permission.requestOnce(device);
            throw new LinkException(ErrorCode.ERROR_CODE_PERMISSION,
                    "The phone asks whether the app may use the USB device. Accept it on the phone.");
        }
        UsbSerialDriver driver = UsbSerialProber.getDefaultProber().probeDevice(device);
        if (driver == null) {
            throw new LinkException(ErrorCode.ERROR_CODE_UNSUPPORTED, "This USB device is not a known serial adapter.");
        }
        if (inUse.putIfAbsent(device.getDeviceName(), this) != null) {
            throw new LinkException(ErrorCode.ERROR_CODE_NOT_FOUND, "Another tunnel uses this USB device.");
        }
        try {
            port = openPort(device, driver);
        } catch (LinkException | RuntimeException e) {
            inUse.values().remove(this);
            throw e;
        }
        if (closed) close();
    }

    private UsbSerialPort openPort(UsbDevice device, UsbSerialDriver driver) throws LinkException {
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
        if (driver instanceof CdcAcmSerialDriver) announceReader(opening);
        return opening;
    }

    @Override
    public int read(byte[] buffer) throws IOException {
        // Without a timeout, because on many devices a timed read loses the bytes of a transfer it cuts off.
        return port.read(buffer, 0);
    }

    @Override
    public void write(byte[] bytes) throws IOException {
        for (int from = 0; from < bytes.length; from += WRITE_CHUNK) {
            byte[] chunk = Arrays.copyOfRange(bytes, from, Math.min(bytes.length, from + WRITE_CHUNK));
            // Ten bits per byte, with generous room for a device that is still sending the bytes before.
            int timeoutMs = 2_000 + chunk.length * 10 * 1000 * 4 / config.baudRate;
            port.write(chunk, timeoutMs);
        }
    }

    @Override
    public void close() {
        closed = true;
        UsbSerialPort open = port;
        if (open == null) return;
        closeQuietly(open);
        inUse.values().remove(this);
    }

    /**
     * Many devices with their own USB port send nothing before DTR tells them that somebody listens. On adapters with
     * a separate UART chip DTR is a real wire that may reset the board behind it, so those are left alone.
     */
    private void announceReader(UsbSerialPort opening) {
        try {
            opening.setDTR(true);
        } catch (IOException | RuntimeException e) {
            AppLog.i("tunnel." + config.id, "the device does not take DTR: " + e.getMessage());
        }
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
            if (inUse.containsKey(device.getDeviceName())) continue;
            if (config.serialNumber.isEmpty()) return device;
            if (!manager.hasPermission(device)) sameModel = device; // its serial number cannot be read yet
            else if (config.serialNumber.equals(device.getSerialNumber())) return device;
        }
        return sameModel;
    }
}
