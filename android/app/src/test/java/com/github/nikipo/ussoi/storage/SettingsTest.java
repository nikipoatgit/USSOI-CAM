package com.github.nikipo.ussoi.storage;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStoreException;
import java.security.ProviderException;

import javax.crypto.AEADBadTagException;

public class SettingsTest {

    /** Stands for the encryption library's own class of this name. */
    private static final class InvalidProtocolBufferException extends IOException {
    }

    @Test
    public void onlyAWrongKeyOrADamagedFileMeansThatTheSettingsAreLost() {
        assertTrue(Settings.contentsAreLost(new AEADBadTagException()));
        assertTrue(Settings.contentsAreLost(new GeneralSecurityException(new AEADBadTagException())));
        assertTrue(Settings.contentsAreLost(new InvalidProtocolBufferException()));
        assertFalse(Settings.contentsAreLost(new KeyStoreException("busy")));
        assertFalse(Settings.contentsAreLost(new ProviderException(new IllegalStateException("restarting"))));
    }
}
