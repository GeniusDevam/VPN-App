package io.github.geniusdevam.vpnapp.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Receives Android's installer progress for an in-app update (see [Updater.install]). Not exported: only the PendingIntent the app
 * hands to Android's installer can reach it.
 */
class InstallStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Updater.onStatus(context, intent)
    }
}
