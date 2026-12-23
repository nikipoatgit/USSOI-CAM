package com.github.nikipo.ussoi.ui;

import android.app.Dialog;
import android.content.Context;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Bundle;
import android.widget.ArrayAdapter;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;

import com.github.nikipo.ussoi.R;
import com.github.nikipo.ussoi.databinding.DialogUsbTunnelBinding;
import com.github.nikipo.ussoi.storage.Settings;
import com.github.nikipo.ussoi.tunnel.TunnelConfig;
import com.github.nikipo.ussoi.tunnel.UsbPermission;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.hoho.android.usbserial.driver.UsbSerialDriver;
import com.hoho.android.usbserial.driver.UsbSerialProber;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Adds a USB serial adapter to the selected tunnels. */
public final class UsbTunnelDialog extends DialogFragment {

    static final String TAG = "usb-tunnel";
    private static final Integer[] BAUD_RATES = {2400, 4800, 9600, 19200, 38400, 57600, 115200, 230400, 460800,
            500000, 921600, 1000000, 1500000};

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle state) {
        UsbManager usb = (UsbManager) requireContext().getSystemService(Context.USB_SERVICE);
        List<UsbDevice> devices = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (UsbSerialDriver driver : UsbSerialProber.getDefaultProber().findAllDrivers(usb)) {
            devices.add(driver.getDevice());
            names.add(nameOf(driver.getDevice()));
        }
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.add_usb)
                .setNegativeButton(android.R.string.cancel, null);
        if (devices.isEmpty()) return dialog.setMessage(R.string.no_usb_devices).create();

        DialogUsbTunnelBinding view = DialogUsbTunnelBinding.inflate(getLayoutInflater());
        view.device.setAdapter(adapter(names));
        view.baudRate.setAdapter(adapter(Arrays.asList(BAUD_RATES)));
        if (state == null) view.baudRate.setSelection(Arrays.asList(BAUD_RATES).indexOf(115200));
        return dialog.setView(view.getRoot())
                .setPositiveButton(R.string.add, (d, which) -> {
                    int chosen = view.device.getSelectedItemPosition();
                    String name = String.valueOf(view.name.getText()).trim();
                    add(usb, devices.get(chosen), name.isEmpty() ? names.get(chosen) : name,
                            (Integer) view.baudRate.getSelectedItem());
                })
                .create();
    }

    private void add(UsbManager usb, UsbDevice device, String name, int baudRate) {
        boolean allowed = usb.hasPermission(device);
        Settings settings = Settings.get(requireContext());
        List<TunnelConfig> tunnels = settings.tunnels();
        tunnels.add(TunnelConfig.usb(tunnels, name, device.getVendorId(), device.getProductId(),
                allowed ? device.getSerialNumber() : "", baudRate));
        settings.setTunnels(tunnels);
        if (!allowed) new UsbPermission(requireContext().getApplicationContext()).request(device);
        ((MainActivity) requireActivity()).showTunnels();
    }

    private <T> ArrayAdapter<T> adapter(List<T> items) {
        return new ArrayAdapter<>(requireContext(), android.R.layout.simple_spinner_dropdown_item, items);
    }

    private static String nameOf(UsbDevice device) {
        if (device.getProductName() != null) return device.getProductName();
        return String.format("USB %04X:%04X", device.getVendorId(), device.getProductId());
    }
}
