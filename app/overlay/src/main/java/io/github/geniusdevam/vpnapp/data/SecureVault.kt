package io.github.geniusdevam.vpnapp.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.github.geniusdevam.vpnapp.engine.AtomicFiles
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Everything the app stores (server list, settings, history, reputation) goes through here:
 * AES-256-GCM with a non-exportable key held in the Android Keystore (hardware-backed where available).
 * Each file is bound to its name as additional authenticated data, so files cannot be swapped.
 */
object SecureVault {
    private const val ALIAS = "vpnapp_vault_v1"
    private const val PIECE = 32 * 1024

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun file(ctx: Context, name: String): File {
        val dir = File(ctx.filesDir, "vault")
        dir.mkdirs()
        return File(dir, "$name.bin")
    }

    private fun seal(name: String, data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        c.updateAAD(name.toByteArray())
        val ct = c.inPieces(data, 0)
        val iv = c.iv
        val out = ByteArray(1 + iv.size + ct.size)
        out[0] = iv.size.toByte()
        System.arraycopy(iv, 0, out, 1, iv.size)
        System.arraycopy(ct, 0, out, 1 + iv.size, ct.size)
        return out
    }

    /**
     * Puts [data] from [from] on through the cipher in pieces of [PIECE] bytes. Given more than 64 KB at once, the Keystore ciphers of
     * older Android versions (measured on 7.0) return only the first and the last 64 KB block of the result, without an error. Up to
     * v1.0.3 the saved server list (about 1 MB) was therefore cut short on every save there and could not be read after a restart.
     */
    private fun Cipher.inPieces(data: ByteArray, from: Int): ByteArray {
        val out = ByteArrayOutputStream(data.size - from + 16)
        var at = from
        while (data.size - at > PIECE) {
            update(data, at, PIECE)?.let { out.write(it) }
            at += PIECE
        }
        doFinal(data, at, data.size - at)?.let { out.write(it) }
        return out.toByteArray()
    }

    /** Encrypts and stores [data]. */
    @Synchronized
    fun write(ctx: Context, name: String, data: ByteArray) {
        // fsync'd temp file + atomic rename: the previous file is never deleted first (finding C7).
        AtomicFiles.replace(file(ctx, name), encrypt(name, data))
    }

    /**
     * Encrypts [data], bound to [name]. If the Keystore key cannot be used (some devices lose or corrupt Keystore entries, for example
     * after a system update), writing would otherwise fail for good and nothing would be saved until the app's data was cleared.
     * So after a second failed attempt the key is replaced. Files written under the old key were unreadable already (they read as
     * missing), and this key protects only the app's own settings and history, never anything a user typed in.
     */
    @Synchronized
    fun encrypt(name: String, data: ByteArray): ByteArray =
        try {
            seal(name, data)
        } catch (e: Exception) {
            if (!isKeyFailure(e)) throw e
            try {
                seal(name, data) // a passing Keystore hiccup is not a broken key
            } catch (e2: Exception) {
                if (!isKeyFailure(e2)) throw e2
                resetKey()
                seal(name, data)
            }
        }

    /** Keystore and cipher-setup failures (the key or the Keystore entry), as opposed to I/O problems. */
    private fun isKeyFailure(e: Exception) = e is java.security.GeneralSecurityException || e is java.security.ProviderException

    private fun resetKey() {
        try {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS)
        } catch (_: Exception) {
            // If even deleting fails, key() below tries to generate over the broken entry; the write then fails as before.
        }
    }

    /** Null if the file is missing, corrupt, or the key is gone (e.g. after a device reset). */
    @Synchronized
    fun read(ctx: Context, name: String): ByteArray? {
        return try {
            val f = file(ctx, name)
            if (!f.exists()) null else decrypt(name, f.readBytes())
        } catch (_: Exception) {
            null
        }
    }

    /** What [encrypt] made of a content, back in the clear. Null if it is damaged, was made for another name, or the key is gone. */
    @Synchronized
    fun decrypt(name: String, raw: ByteArray): ByteArray? {
        return try {
            val ivLen = raw[0].toInt()
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 1, ivLen))
            c.updateAAD(name.toByteArray())
            c.inPieces(raw, 1 + ivLen)
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun deleteAll(ctx: Context) {
        File(ctx.filesDir, "vault").deleteRecursively()
    }
}
