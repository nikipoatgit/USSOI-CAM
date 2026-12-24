package com.github.nikipo.ussoi.ui;

import android.app.Dialog;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Bundle;
import android.widget.ArrayAdapter;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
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
import java.util.Locale;

/**
 * Adds a USB serial adapter to the selected tunnels. The user picks one that is plugged in, a baud rate and, if wanted,
 * a name. Only {@link SettingsActivity} can show it.
 */
public final class UsbTunnelDialog extends DialogFragment {

    static final String TAG = "usb-tunnel";
    private static final Integer[] BAUD_RATES = {2400, 4800, 9600, 19200, 38400, 57600, 115200, 230400, 460800,
            500000, 921600, 1000000, 1500000};
    private static final int DEFAULT_BAUD_RATE = 115200;

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle state) {
        UsbManager usb = requireContext().getSystemService(UsbManager.class);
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
        if (state == null) view.baudRate.setSelection(Arrays.asList(BAUD_RATES).indexOf(DEFAULT_BAUD_RATE));
        AlertDialog shown = dialog.setView(view.getRoot()).setPositiveButton(R.string.add, null).create();
        // Set here because a listener given to the builder always closes the dialog.
        shown.setOnShowListener(d -> shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int chosen = view.device.getSelectedItemPosition();
            UsbDevice device = devices.get(chosen);
            if (!usb.hasPermission(device)) {
                // Without access the serial number cannot be read, and it tells two equal adapters apart.
                new UsbPermission(requireContext().getApplicationContext()).request(device);
                Toast.makeText(requireContext(), R.string.usb_allow_first, Toast.LENGTH_LONG).show();
                return;
            }
            String name = String.valueOf(view.name.getText()).trim();
            add(device, name.isEmpty() ? names.get(chosen) : name, (Integer) view.baudRate.getSelectedItem());
            dismiss();
        }));
        return shown;
    }

    private void add(UsbDevice device, String name, int baudRate) {
        List<TunnelConfig> existing = Settings.get(requireContext()).tunnels();
        ((SettingsActivity) requireActivity()).addTunnel(TunnelConfig.usb(existing, name, device.getVendorId(),
                device.getProductId(), device.getSerialNumber(), baudRate));
    }

    private <T> ArrayAdapter<T> adapter(List<T> items) {
        return new ArrayAdapter<>(requireContext(), android.R.layout.simple_spinner_dropdown_item, items);
    }

    /** The name the adapter gives itself, else its vendor and product id. */
    private static String nameOf(UsbDevice device) {
        if (device.getProductName() != null) return device.getProductName();
        return String.format(Locale.ROOT, "USB %04X:%04X", device.getVendorId(), device.getProductId());
    }
}
