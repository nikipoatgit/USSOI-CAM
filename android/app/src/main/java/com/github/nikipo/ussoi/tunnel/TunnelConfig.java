package com.github.nikipo.ussoi.tunnel;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import ussoi.v1.TunnelState;

/** A serial device the user selected, described so that it can be found again after a restart. */
public final class TunnelConfig {

    public final String id;
    public final String name;
    public final TunnelState.Kind kind;
    /** Bluetooth only. */
    public final String address;
    /** USB only, like the fields below. */
    public final int vendorId;
    public final int productId;
    /** Empty if the device has none. */
    public final String serialNumber;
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

    public static TunnelConfig bluetooth(String address, String name) {
        return new TunnelConfig("bt-" + address.replace(":", ""), name, TunnelState.Kind.KIND_BLUETOOTH, address,
                0, 0, "", 0);
    }

    /** Takes the first free "usb-N", so that existing tunnels keep their id. */
    public static TunnelConfig usb(List<TunnelConfig> existing, String name, int vendorId, int productId,
                                   String serialNumber, int baudRate) {
        int number = 0;
        while (contains(existing, "usb-" + number)) number++;
        return new TunnelConfig("usb-" + number, name, TunnelState.Kind.KIND_USB, "",
                vendorId, productId, serialNumber == null ? "" : serialNumber, baudRate);
    }

    public static boolean contains(List<TunnelConfig> tunnels, String id) {
        for (TunnelConfig tunnel : tunnels) if (tunnel.id.equals(id)) return true;
        return false;
    }

    public static String listToJson(List<TunnelConfig> tunnels) {
        try {
            JSONArray array = new JSONArray();
            for (TunnelConfig t : tunnels) {
                array.put(new JSONObject()
                        .put("id", t.id)
                        .put("name", t.name)
                        .put("kind", t.kind.name())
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

    public static List<TunnelConfig> listFromJson(String json) {
        List<TunnelConfig> tunnels = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.getJSONObject(i);
                tunnels.add(new TunnelConfig(o.getString("id"), o.getString("name"),
                        TunnelState.Kind.valueOf(o.getString("kind")), o.getString("address"),
                        o.getInt("vendorId"), o.getInt("productId"), o.getString("serialNumber"),
                        o.getInt("baudRate")));
            }
            return tunnels;
        } catch (JSONException e) {
            throw new IllegalStateException("The saved tunnel list is damaged", e);
        }
    }
}
