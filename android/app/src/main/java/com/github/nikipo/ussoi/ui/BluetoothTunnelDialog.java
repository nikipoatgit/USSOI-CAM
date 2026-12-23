package com.github.nikipo.ussoi.ui;

import android.annotation.SuppressLint;
import android.app.Dialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;

import com.github.nikipo.ussoi.R;
import com.github.nikipo.ussoi.storage.Settings;
import com.github.nikipo.ussoi.tunnel.TunnelConfig;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.List;

/** Adds a paired Bluetooth serial device to the selected tunnels. Pairing itself is left to Android. */
public final class BluetoothTunnelDialog extends DialogFragment {

    static final String TAG = "bluetooth-tunnel";

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle state) {
        List<TunnelConfig> choices = paired();
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.add_bluetooth)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.pair_device, (d, which) ->
                        startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)));
        if (choices.isEmpty()) return dialog.setMessage(R.string.no_bluetooth_devices).create();
        CharSequence[] names = new CharSequence[choices.size()];
        for (int i = 0; i < names.length; i++) names[i] = choices.get(i).name;
        return dialog.setItems(names, (d, which) -> add(choices.get(which))).create();
    }

    /** Paired devices that are not selected yet. Empty if Bluetooth is off or not allowed. */
    @SuppressLint("MissingPermission")
    private List<TunnelConfig> paired() {
        List<TunnelConfig> choices = new ArrayList<>();
        BluetoothManager manager = (BluetoothManager) requireContext().getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null) return choices;
        List<TunnelConfig> selected = Settings.get(requireContext()).tunnels();
        try {
            for (BluetoothDevice device : adapter.getBondedDevices()) {
                String name = device.getName() == null ? device.getAddress() : device.getName();
                TunnelConfig choice = TunnelConfig.bluetooth(device.getAddress(), name);
                if (!TunnelConfig.contains(selected, choice.id)) choices.add(choice);
            }
        } catch (SecurityException e) {
            // The permission was taken back since the button was pressed; the empty list says what to check.
            choices.clear();
        }
        return choices;
    }

    private void add(TunnelConfig choice) {
        Settings settings = Settings.get(requireContext());
        List<TunnelConfig> tunnels = settings.tunnels();
        tunnels.add(choice);
        settings.setTunnels(tunnels);
        ((SettingsActivity) requireActivity()).showTunnels();
    }
}
