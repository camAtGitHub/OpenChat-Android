package au.org.openchat.voice;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** Version 1: magic/version, salt, nonce, encrypted UTF-8 JSON, GCM tag. */
final class BackupFile {
    private static final byte[] MAGIC = {'O', 'C', 'H', 'A', 'T', 1};
    private static final int SALT = 16, NONCE = 12, TAG = 16;
    private static final int HEADER = MAGIC.length + SALT + NONCE;
    private static final int MAX_BYTES = 8 * 1024 * 1024 + HEADER + TAG;
    private static final int ITERATIONS = 600_000;

    static final class TooLarge extends IOException {
        private static final long serialVersionUID = 1L;
    }

    static byte[] read(InputStream input) throws IOException {
        if (input == null) throw new IOException();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] block = new byte[16384];
        int n;
        while ((n = input.read(block)) != -1) {
            if (n > MAX_BYTES - buffer.size()) throw new TooLarge();
            buffer.write(block, 0, n);
        }
        return buffer.toByteArray();
    }

    static byte[] seal(Backup backup, char[] password) throws Exception {
        byte[] plain = backup.encode().getBytes(StandardCharsets.UTF_8);
        try {
            if (plain.length > MAX_BYTES - HEADER - TAG) throw new TooLarge();
            byte[] salt = new byte[SALT], nonce = new byte[NONCE];
            SecureRandom random = new SecureRandom();
            random.nextBytes(salt);
            random.nextBytes(nonce);
            byte[] result = new byte[HEADER + plain.length + TAG];
            ByteBuffer.wrap(result).put(MAGIC).put(salt).put(nonce);
            Cipher cipher = cipher(Cipher.ENCRYPT_MODE, password, salt, nonce, result);
            cipher.doFinal(plain, 0, plain.length, result, HEADER);
            return result;
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    static Backup open(byte[] file, char[] password) throws Exception {
        if (file.length > MAX_BYTES) throw new TooLarge();
        if (file.length <= HEADER + TAG || !Arrays.equals(MAGIC, Arrays.copyOf(file, MAGIC.length))) {
            throw new IOException("Invalid OpenChat backup");
        }
        byte[] salt = new byte[SALT], nonce = new byte[NONCE];
        ByteBuffer.wrap(file, MAGIC.length, SALT + NONCE).get(salt).get(nonce);
        Cipher cipher = cipher(Cipher.DECRYPT_MODE, password, salt, nonce, file);
        byte[] plain = cipher.doFinal(file, HEADER, file.length - HEADER);
        try {
            return Backup.decode(new String(plain, StandardCharsets.UTF_8));
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    private static Cipher cipher(int mode, char[] password, byte[] salt, byte[] nonce, byte[] header)
            throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(password, salt, ITERATIONS, 256);
        byte[] key = null;
        try {
            key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG * 8, nonce));
            cipher.updateAAD(header, 0, HEADER);
            return cipher;
        } finally {
            spec.clearPassword();
            if (key != null) Arrays.fill(key, (byte) 0);
        }
    }
}
