package com.github.nikipo.ussoi.browse;

import static org.junit.Assert.assertEquals;

import android.provider.CallLog;

import org.junit.Test;

import ussoi.v1.Call;

public class CallReaderTest {

    @Test
    public void knowsTheTypesOfAndroid() {
        assertEquals(Call.Type.TYPE_MISSED, CallReader.type(CallLog.Calls.MISSED_TYPE));
        assertEquals(Call.Type.TYPE_OUTGOING, CallReader.type(CallLog.Calls.OUTGOING_TYPE));
        assertEquals(Call.Type.TYPE_UNSPECIFIED, CallReader.type(99));
    }
}
