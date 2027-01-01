package ussoi.db;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Encrypts what {@link SavedDataStore} keeps of the phones, so that a copy of the database alone does not give it away.
 * The key is in a file beside the database: someone who has both can read everything.
 * A value is stored as the byte 1, a nonce of 12 bytes, then the output of AES-256-GCM with its tag.
 */
public final class SavedDataCipher {
    private static final String FILE = "saved-data.key";
    private static final int KEY_BYTES = 32;
    /** No protobuf message begins with this byte, so it tells encrypted values from those of older servers. */
    private static final byte ENCRYPTED = 1;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKeySpec key;

    private SavedDataCipher(byte[] key) {
        this.key = new SecretKeySpec(key, "AES");
    }

    /**
     * Reads the key, or makes one at the first start.
     *
     * @param dataDir the folder of the database, which must exist
     * @throws IOException also if the file is damaged. It is never replaced, because what was saved needs it
     */
    public static SavedDataCipher open(Path dataDir) throws IOException {
        Path file = dataDir.resolve(FILE);
        if (!Files.exists(file)) create(file);
        byte[] key = Files.readAllBytes(file);
        if (key.length != KEY_BYTES) {
            throw new IOException(file + " is damaged. Bring it back from a backup. Without one, delete it: then what was"
                    + " saved of the phones so far cannot be read any more.");
        }
        return new SavedDataCipher(key);
    }

    /** Writes a new key to a second file first, so that a stop in between leaves no half key. */
    private static void create(Path file) throws IOException {
        byte[] key = new byte[KEY_BYTES];
        RANDOM.nextBytes(key);
        Path fresh = file.resolveSibling(FILE + ".new");
        Files.deleteIfExists(fresh);
        boolean posix = file.getFileSystem().supportedFileAttributeViews().contains("posix");
        FileAttribute<?>[] ownerOnly = !posix ? new FileAttribute<?>[0]
                : new FileAttribute<?>[]{PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))};
        Files.createFile(fresh, ownerOnly);
        Files.write(fresh, key);
        if (Files.exists(file)) throw new FileAlreadyExistsException(file.toString());
        Files.move(fresh, file);
    }

    /** Whether a stored value is encrypted. Older servers did not do that. */
    static boolean isEncrypted(byte[] stored) {
        return stored.length > 0 && stored[0] == ENCRYPTED;
    }

    /**
     * Encrypts a value.
     *
     * @param place names the row that it is for. It opens only with the same name, so it cannot be moved to another row
     */
    byte[] seal(String place, byte[] value) {
        byte[] head = new byte[1 + NONCE_BYTES];
        RANDOM.nextBytes(head);
        head[0] = ENCRYPTED;
        try {
            byte[] sealed = run(Cipher.ENCRYPT_MODE, head, place, value, 0);
            byte[] stored = Arrays.copyOf(head, head.length + sealed.length);
            System.arraycopy(sealed, 0, stored, head.length, sealed.length);
            return stored;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-GCM does not work", e);
        }
    }

    /**
     * Decrypts a value. One of an older server comes back as it is.
     *
     * @throws GeneralSecurityException if it was changed, or saved for another row or with another key
     */
    byte[] open(String place, byte[] stored) throws GeneralSecurityException {
        if (!isEncrypted(stored)) return stored;
        if (stored.length < 1 + NONCE_BYTES) throw new GeneralSecurityException("too short");
        return run(Cipher.DECRYPT_MODE, stored, place, stored, 1 + NONCE_BYTES);
    }

    /** @param head holds the nonce from its second byte on */
    private byte[] run(int mode, byte[] head, String place, byte[] input, int from) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, head, 1, NONCE_BYTES));
        cipher.updateAAD(place.getBytes(UTF_8));
        return cipher.doFinal(input, from, input.length - from);
    }
}
