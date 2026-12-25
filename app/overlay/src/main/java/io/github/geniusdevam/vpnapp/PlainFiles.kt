package io.github.geniusdevam.vpnapp

import android.content.Context
import de.blinkt.openvpn.core.ProfileManager
import java.io.File

/**
 * Versions up to 1.0.3 left two files of the VPN engine unencrypted in the app's private storage: the last server's profile (which
 * includes the list of apps that skip the VPN) and a cache of the engine's log. Both are dealt with at the source now (the profile is
 * encrypted by ProfileEncryption, the log cache is switched off in tools/prepare.sh); this removes what an earlier version left behind.
 */
object PlainFiles {
    fun remove(ctx: Context) {
        try {
            File(ctx.cacheDir, "logcache.dat").delete()
            val plain = ctx.getFileStreamPath("temporary-vpn-profile.vp")
            if (!plain.exists()) return
            // Always-on VPN starts from this profile after a reboot, so if it is the last one used it is saved again, encrypted.
            runCatching { ProfileManager.getLastConnectedProfile(ctx)?.let { ProfileManager.setTemporaryProfile(ctx, it) } }
            plain.delete()
        } catch (_: Exception) {
            // Nothing here may keep the app from starting.
        }
    }
}
