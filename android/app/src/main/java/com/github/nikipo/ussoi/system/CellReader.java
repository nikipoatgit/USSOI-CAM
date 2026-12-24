package com.github.nikipo.ussoi.system;

import android.os.Build;
import android.telephony.CellIdentityGsm;
import android.telephony.CellIdentityLte;
import android.telephony.CellIdentityNr;
import android.telephony.CellIdentityWcdma;
import android.telephony.CellInfoGsm;
import android.telephony.CellInfoLte;
import android.telephony.CellInfoNr;
import android.telephony.CellInfoWcdma;
import android.telephony.CellSignalStrengthLte;
import android.telephony.CellSignalStrengthNr;

import ussoi.v1.CellInfo;

/**
 * Turns Android's cell records into the proto form. Unknown metrics are left out: Android marks them with
 * {@code Integer.MAX_VALUE}. Used by {@link DeviceDetails} and {@link RadioReader}.
 */
final class CellReader {

    private CellReader() {
    }

    /**
     * The signal strength of a cell.
     *
     * @return in dBm; {@code Integer.MAX_VALUE} if unknown
     */
    static int dbm(android.telephony.CellInfo cell) {
        if (cell instanceof CellInfoLte) return ((CellInfoLte) cell).getCellSignalStrength().getDbm();
        if (cell instanceof CellInfoWcdma) return ((CellInfoWcdma) cell).getCellSignalStrength().getDbm();
        if (cell instanceof CellInfoGsm) return ((CellInfoGsm) cell).getCellSignalStrength().getDbm();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && cell instanceof CellInfoNr) {
            return ((CellInfoNr) cell).getCellSignalStrength().getDbm();
        }
        return Integer.MAX_VALUE;
    }

    /**
     * Reads one cell with its ids and signal values.
     *
     * @return null for technologies that are not reported
     */
    static CellInfo read(android.telephony.CellInfo cell) {
        CellInfo.Builder out = CellInfo.newBuilder().setServing(cell.isRegistered());
        put(out, "dbm", dbm(cell));
        if (cell instanceof CellInfoLte) {
            CellIdentityLte id = ((CellInfoLte) cell).getCellIdentity();
            CellSignalStrengthLte signal = ((CellInfoLte) cell).getCellSignalStrength();
            out.setTechnology("LTE");
            put(out, "tac", id.getTac());
            put(out, "pci", id.getPci());
            put(out, "earfcn", id.getEarfcn());
            put(out, "ta", signal.getTimingAdvance());
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                put(out, "rsrp", signal.getRsrp());
                put(out, "rsrq", signal.getRsrq());
                put(out, "snr", signal.getRssnr());
            }
        } else if (cell instanceof CellInfoWcdma) {
            CellIdentityWcdma id = ((CellInfoWcdma) cell).getCellIdentity();
            out.setTechnology("WCDMA");
            put(out, "cid", id.getCid());
            put(out, "lac", id.getLac());
            put(out, "psc", id.getPsc());
            put(out, "uarfcn", id.getUarfcn());
        } else if (cell instanceof CellInfoGsm) {
            CellIdentityGsm id = ((CellInfoGsm) cell).getCellIdentity();
            out.setTechnology("GSM");
            put(out, "cid", id.getCid());
            put(out, "lac", id.getLac());
            put(out, "arfcn", id.getArfcn());
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && cell instanceof CellInfoNr) {
            CellIdentityNr id = (CellIdentityNr) ((CellInfoNr) cell).getCellIdentity();
            CellSignalStrengthNr signal = (CellSignalStrengthNr) ((CellInfoNr) cell).getCellSignalStrength();
            out.setTechnology("NR");
            put(out, "tac", id.getTac());
            put(out, "pci", id.getPci());
            put(out, "nrarfcn", id.getNrarfcn());
            if (id.getNci() != Long.MAX_VALUE) out.putMetrics("nci", id.getNci());
            put(out, "rsrp", signal.getSsRsrp());
            put(out, "rsrq", signal.getSsRsrq());
            put(out, "snr", signal.getSsSinr());
        } else {
            return null;
        }
        return out.build();
    }

    /** Adds the value unless Android does not know it. */
    private static void put(CellInfo.Builder out, String name, int value) {
        if (value != Integer.MAX_VALUE) out.putMetrics(name, value);
    }
}
