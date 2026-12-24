package com.github.nikipo.ussoi.tunnel;

import com.github.nikipo.ussoi.logging.AppLog;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import ussoi.v1.TunnelState;

/**
 * A serial device the user selected, described so that it can be found again after a restart.
 * The settings screen makes them and {@code Settings} keeps the list as JSON. It never changes once made.
 */
public final class TunnelConfig {

    /** How the kind is saved. Never change these: phones have them stored. */
    private static final String USB = "KIND_USB";
    private static final String BLUETOOTH = "KIND_BLUETOOTH";

    /** "bt-" and the address without colons, or "usb-N". The server and the browser use it to name the tunnel. */
    public final String id;
    /** What people see: the name of the device, or the one the user typed. */
    public final String name;
    public final TunnelState.Kind kind;
    /** The MAC address. Bluetooth only, empty for USB. */
    public final String address;
    /** USB only, like the fields below. They are 0 or empty for Bluetooth. */
    public final int vendorId;
    public final int productId;
    /** Empty if the device has none. */
    public final String serialNumber;
    /** In bits per second. */
    public final int baudRate;

    private TunnelConfig(String id, String name, TunnelState.Kind kind, String address,
                         int vendorId, int productId, String serialNumber, int baudRate) {
        this.id = id;
        this.name = name;
        this.kind = kind;
        this.address = address;
        this.vendorId = vendorId;
        this.productId = productId;
        this.serialNumber = serialNumber;
        this.baudRate = baudRate;
    }

    /** Describes a paired Bluetooth device. The same address always gives the same id. */
    public static TunnelConfig bluetooth(String address, String name) {
        return new TunnelConfig("bt-" + address.replace(":", ""), name, TunnelState.Kind.KIND_BLUETOOTH, address,
                0, 0, "", 0);
    }

    /**
     * Describes a USB serial adapter. Takes the first free "usb-N", so that existing tunnels keep their id.
     *
     * @param existing     the tunnels that are already selected
     * @param serialNumber null if the adapter has none
     * @param baudRate     in bits per second
     */
    public static TunnelConfig usb(List<TunnelConfig> existing, String name, int vendorId, int productId,
                                   String serialNumber, int baudRate) {
        int number = 0;
        while (contains(existing, "usb-" + number)) number++;
        return new TunnelConfig("usb-" + number, name, TunnelState.Kind.KIND_USB, "",
                vendorId, productId, serialNumber == null ? "" : serialNumber, baudRate);
    }

    /** Whether a tunnel with this id is in the list. */
    public static boolean contains(List<TunnelConfig> tunnels, String id) {
        for (TunnelConfig tunnel : tunnels) if (tunnel.id.equals(id)) return true;
        return false;
    }

    /** Turns the list into the text that the settings keep. {@link #listFromJson} reads it. */
    public static String listToJson(List<TunnelConfig> tunnels) {
        try {
            JSONArray array = new JSONArray();
            for (TunnelConfig t : tunnels) {
                array.put(new JSONObject()
                        .put("id", t.id)
                        .put("name", t.name)
                        .put("kind", t.kind == TunnelState.Kind.KIND_USB ? USB : BLUETOOTH)
                        .put("address", t.address)
                        .put("vendorId", t.vendorId)
                        .put("productId", t.productId)
                        .put("serialNumber", t.serialNumber)
                        .put("baudRate", t.baudRate));
            }
            return array.toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Reads what {@link #listToJson} wrote, also in another version of the app. A device that cannot be read is left
     * out, so that the others still work.
     *
     * @return a new list that the caller may change
     */
    public static List<TunnelConfig> listFromJson(String json) {
        List<TunnelConfig> tunnels = new ArrayList<>();
        JSONArray array;
        try {
            array = new JSONArray(json);
        } catch (JSONException e) {
            AppLog.e("tunnel", "The saved serial devices cannot be read", e);
            return tunnels;
        }
        for (int i = 0; i < array.length(); i++) {
            try {
                JSONObject o = array.getJSONObject(i);
                tunnels.add(new TunnelConfig(o.getString("id"), o.getString("name"), kindOf(o.getString("kind")),
                        o.getString("address"), o.getInt("vendorId"), o.getInt("productId"),
                        o.getString("serialNumber"), o.getInt("baudRate")));
            } catch (JSONException e) {
                AppLog.w("tunnel", "A saved serial device cannot be read and is left out: " + e.getMessage());
            }
        }
        return tunnels;
    }

    private static TunnelState.Kind kindOf(String saved) throws JSONException {
        switch (saved) {
            case USB:
                return TunnelState.Kind.KIND_USB;
            case BLUETOOTH:
                return TunnelState.Kind.KIND_BLUETOOTH;
            default:
                throw new JSONException("unknown kind " + saved);
        }
    }
}
