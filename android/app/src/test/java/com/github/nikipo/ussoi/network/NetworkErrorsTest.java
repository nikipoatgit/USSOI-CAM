package com.github.nikipo.ussoi.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import mockwebserver3.MockWebServer;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;

public class NetworkErrorsTest {

    /** LoginClient depends on this: a call that ran out of time looks cancelled, but nobody cancelled it. */
    @Test
    public void callTimeoutIsATimeoutThoughTheCallCountsAsCancelled() throws IOException {
        try (MockWebServer silent = new MockWebServer()) {
            silent.start();
            Call call = new OkHttpClient.Builder().callTimeout(200, TimeUnit.MILLISECONDS).build()
                    .newCall(new Request.Builder().url(silent.url("/")).build());
            IOException error = assertThrows(IOException.class, call::execute);
            assertTrue(call.isCanceled());
            assertEquals("The server did not answer in time.", NetworkErrors.describe(error));
        }
    }
}
