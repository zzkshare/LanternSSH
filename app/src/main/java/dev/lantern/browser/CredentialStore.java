package dev.lantern.browser;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Optional, device-bound login material. Only has() is intended for the UI thread. */
public final class CredentialStore {
    private static final Object LOCK = new Object();
    private static final String PROVIDER = "AndroidKeyStore";
    private static final String CIPHER = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12, TAG_BYTES = 16;
    private static final int MAX_SECRET = 64 * 1024, MAX_KEY = 128 * 1024;
    private static final int MIN_RECORD = IV_BYTES + Integer.BYTES + TAG_BYTES;
    private final File directory;

    public CredentialStore(Context context) {
        directory = context.getNoBackupFilesDir();
        if (directory == null) throw new IllegalStateException("无法访问设备上的登录凭据目录");
    }

    public static final class Credentials implements AutoCloseable {
        public final byte[] secret;
        public final byte[] key;

        Credentials(byte[] secret, byte[] key) {
            this.secret = secret;
            this.key = key;
        }

        @Override public void close() {
            Arrays.fill(secret, (byte) 0);
            if (key != null) Arrays.fill(key, (byte) 0);
        }
    }

    private final class Scope {
        final byte[] aad;
        final String alias;
        final AtomicFile file;

        Scope(Profile p) {
            try {
                // Length prefixes keep every identity unambiguous. Names and mappings may change.
                MessageDigest sha = MessageDigest.getInstance("SHA-256");
                sha.update("lantern-login-v1".getBytes(StandardCharsets.US_ASCII));
                for (String field : new String[]{p.id, p.host, p.username}) {
                    byte[] bytes = field.getBytes(StandardCharsets.UTF_8);
                    sha.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
                    sha.update(bytes);
                }
                sha.update(ByteBuffer.allocate(4).putInt(p.port).array());
                aad = sha.digest();
                String token = Base64.getUrlEncoder().withoutPadding().encodeToString(aad);
                alias = "lantern.login." + token;
                file = new AtomicFile(new File(directory, token + ".bin"));
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException("无法识别此连接的登录凭据", e);
            }
        }

        boolean exists() {
            File base = file.getBaseFile();
            // Older AtomicFile versions may restore a .bak on openRead().
            return base.exists() || new File(base.getPath() + ".bak").exists();
        }
    }

    public boolean has(Profile p) {
        return new Scope(p).exists();
    }

    private static KeyStore openStore() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance(PROVIDER);
        store.load(null);
        return store;
    }

    private static SecretKey createKey(String alias) throws GeneralSecurityException {
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER);
        generator.init(new KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(false)
                .build());
        return generator.generateKey();
    }

    /** Caller retains ownership of both arrays. A zero-length passphrase is valid. */
    public void save(Profile p, byte[] secret, byte[] keyOrNull) {
        if (secret == null || secret.length > MAX_SECRET) {
            throw new IllegalStateException("密码或私钥口令不能超过 64 KB");
        }
        if (keyOrNull != null && (keyOrNull.length == 0 || keyOrNull.length > MAX_KEY)) {
            throw new IllegalStateException("私钥文件不能为空或超过 128 KB");
        }
        synchronized (LOCK) {
            Scope scope = new Scope(p);
            byte[] plain = new byte[Integer.BYTES + secret.length + (keyOrNull == null ? 0 : keyOrNull.length)];
            try {
                ByteBuffer payload = ByteBuffer.wrap(plain).putInt(secret.length).put(secret);
                if (keyOrNull != null) payload.put(keyOrNull);
                KeyStore store = openStore();
                Key key = store.getKey(scope.alias, null);
                if (key == null) key = createKey(scope.alias);
                Cipher cipher = Cipher.getInstance(CIPHER);
                cipher.init(Cipher.ENCRYPT_MODE, key); // AndroidKeyStore generates a fresh IV.
                cipher.updateAAD(scope.aad);
                byte[] iv = cipher.getIV();
                if (iv == null || iv.length != IV_BYTES) throw new GeneralSecurityException();
                byte[] encrypted = cipher.doFinal(plain);
                byte[] record = ByteBuffer.allocate(IV_BYTES + encrypted.length).put(iv).put(encrypted).array();
                write(scope.file, record);
            } catch (GeneralSecurityException | IOException | RuntimeException e) {
                throw new IllegalStateException("无法加密保存登录凭据，请检查设备密钥库和存储空间", e);
            } finally {
                Arrays.fill(plain, (byte) 0);
            }
        }
    }

    public Credentials load(Profile p) {
        synchronized (LOCK) {
            Scope scope = new Scope(p);
            byte[] plain = null;
            try {
                if (!directory.canRead()) throw new IOException();
                if (!scope.exists()) return null;
                byte[] record = read(scope.file);
                Key key = openStore().getKey(scope.alias, null);
                if (key == null) throw new GeneralSecurityException();
                Cipher cipher = Cipher.getInstance(CIPHER);
                cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BYTES * 8, record, 0, IV_BYTES));
                cipher.updateAAD(scope.aad);
                plain = cipher.doFinal(record, IV_BYTES, record.length - IV_BYTES);
                int size = ByteBuffer.wrap(plain).getInt();
                if (size < 0 || size > MAX_SECRET) throw new IOException();
                int offset = Integer.BYTES + size;
                if (offset > plain.length || plain.length - offset > MAX_KEY) throw new IOException();
                return new Credentials(Arrays.copyOfRange(plain, Integer.BYTES, offset),
                        offset == plain.length ? null : Arrays.copyOfRange(plain, offset, plain.length));
            } catch (GeneralSecurityException | IOException | RuntimeException e) {
                throw new IllegalStateException("无法解密登录凭据，请清除已保存的凭据后重新登录", e);
            } finally {
                if (plain != null) Arrays.fill(plain, (byte) 0);
            }
        }
    }

    public void forget(Profile p) {
        synchronized (LOCK) {
            Scope scope = new Scope(p);
            try {
                KeyStore store = openStore();
                if (store.containsAlias(scope.alias)) store.deleteEntry(scope.alias);
                scope.file.delete();
                if (scope.exists()) throw new IOException();
            } catch (GeneralSecurityException | IOException | RuntimeException e) {
                throw new IllegalStateException("未能彻底清除此连接的登录凭据，请重试", e);
            }
        }
    }

    private static byte[] read(AtomicFile file) throws IOException {
        try (FileInputStream stream = file.openRead()) {
            long size = stream.getChannel().size();
            if (size < MIN_RECORD || size > MIN_RECORD + MAX_SECRET + MAX_KEY) throw new IOException();
            byte[] bytes = new byte[(int) size];
            new DataInputStream(stream).readFully(bytes);
            if (stream.read() != -1) throw new IOException();
            return bytes;
        }
    }

    private static void write(AtomicFile file, byte[] record) throws IOException {
        FileOutputStream stream = file.startWrite();
        try {
            stream.write(record);
            file.finishWrite(stream);
        } catch (IOException | RuntimeException e) {
            file.failWrite(stream);
            throw e;
        }
        // Some AtomicFile implementations only log a failed rename.
        if (!Arrays.equals(record, read(file))) throw new IOException();
    }
}
