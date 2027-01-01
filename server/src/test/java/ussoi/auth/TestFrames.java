package ussoi.auth;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** The other end of a {@link FrameCipher}: what the phone or the browser does. */
public final class TestFrames {
    private final byte[] key;
    private long sent;
    private long received;

    public TestFrames(byte[] key) {
        this.key = key;
    }

    public byte[] seal(byte[] message) throws Exception {
        return run(Cipher.ENCRYPT_MODE, nonce(1, sent++), message);
    }

    public byte[] open(byte[] frame) throws Exception {
        return run(Cipher.DECRYPT_MODE, nonce(2, received++), frame);
    }

    /** Opens what {@link FrameCipher#sealSaved} made. */
    public byte[] openSaved(byte[] box) throws Exception {
        assert box[0] == 3;
        return run(Cipher.DECRYPT_MODE, Arrays.copyOf(box, 12), Arrays.copyOfRange(box, 12, box.length));
    }

    private static byte[] nonce(int use, long number) {
        return ByteBuffer.allocate(12).put(0, (byte) use).putLong(4, number).array();
    }

    private byte[] run(int mode, byte[] nonce, byte[] input) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        return cipher.doFinal(input);
    }
}
