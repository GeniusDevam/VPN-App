package de.blinkt.openvpn.core;

import android.content.Context;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;

import io.github.geniusdevam.vpnapp.data.SecureVault;

/**
 * Encrypts the profile that upstream's ProfileManager saves (the last server, and the apps that skip the VPN) with the app's own
 * Keystore key. It replaces the stand-in of upstream's skeleton flavour, which stores profiles as plain files.
 * ProfileManager wants file streams, so these two hold the content in memory and encrypt or decrypt it as a whole.
 */
class ProfileEncryption {
    static void initMasterCryptAlias(Context context) {
        // The key is created on first use (SecureVault).
    }

    static boolean encryptionEnabled() {
        return true;
    }

    static FileInputStream getEncryptedVpInput(Context context, File file) throws GeneralSecurityException, IOException {
        byte[] plain = SecureVault.INSTANCE.decrypt(contentName(file), readAll(file));
        if (plain == null) throw new GeneralSecurityException("saved profile cannot be decrypted");
        return new DecryptedInput(file, plain);
    }

    static FileOutputStream getEncryptedVpOutput(Context context, File file) throws GeneralSecurityException, IOException {
        return new EncryptedOutput(file);
    }

    /** ProfileManager renames x.cp to x.cpold while it writes a new one, so the content is bound to the name without its ending. */
    private static String contentName(File file) {
        String n = file.getName();
        int dot = n.lastIndexOf('.');
        return "profile:" + (dot > 0 ? n.substring(0, dot) : n);
    }

    private static byte[] readAll(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static final class DecryptedInput extends FileInputStream {
        private final ByteArrayInputStream plain;

        DecryptedInput(File file, byte[] content) throws IOException {
            super(file);
            plain = new ByteArrayInputStream(content);
        }

        @Override public int read() { return plain.read(); }
        @Override public int read(byte[] b) { return plain.read(b, 0, b.length); }
        @Override public int read(byte[] b, int off, int len) { return plain.read(b, off, len); }
        @Override public long skip(long n) { return plain.skip(n); }
        @Override public int available() { return plain.available(); }
    }

    private static final class EncryptedOutput extends FileOutputStream {
        private final File file;
        private final ByteArrayOutputStream plain = new ByteArrayOutputStream();
        private boolean closed = false;

        EncryptedOutput(File file) throws IOException {
            super(file);
            this.file = file;
        }

        @Override public void write(int b) { plain.write(b); }
        @Override public void write(byte[] b) { plain.write(b, 0, b.length); }
        @Override public void write(byte[] b, int off, int len) { plain.write(b, off, len); }

        /**
         * If the Keystore cannot encrypt, nothing is saved. ProfileManager would otherwise fall back to a plain file. The connection
         * itself uses the profile in memory; only Always-on VPN would then have nothing to start from after a reboot.
         */
        @Override
        public void close() throws IOException {
            if (closed) return;
            closed = true;
            boolean saved = false;
            try {
                byte[] sealed = SecureVault.INSTANCE.encrypt(contentName(file), plain.toByteArray());
                super.write(sealed, 0, sealed.length);
                saved = true;
            } catch (Exception e) {
                VpnStatus.logInfo("The VPN profile could not be encrypted and was not saved: " + e.getClass().getSimpleName());
            } finally {
                super.close();
                if (!saved) file.delete();
            }
        }
    }
}
