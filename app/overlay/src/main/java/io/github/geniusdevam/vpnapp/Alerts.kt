package io.github.geniusdevam.vpnapp

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import de.blinkt.openvpn.R

/**
 * Tells the user that the VPN has ended without them asking for it. Inside the app a banner says so; with the app closed or the screen
 * off nothing did, and the phone went on without the VPN unnoticed.
 */
object Alerts {
    private const val CHANNEL = "vpnapp_alerts"
    private const val ID = 4243

    /** True while the user is in the app: the banner is enough then. */
    @Volatile var appVisible = false

    /** [why] is one sentence. Android drops the notification silently if the user did not allow notifications. */
    @SuppressLint("MissingPermission")
    fun vpnEnded(ctx: Context, why: String) {
        if (appVisible) return
        try {
            val nm = NotificationManagerCompat.from(ctx)
            nm.createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_HIGH).setName("VPN stopped").build(),
            )
            val open = PendingIntent.getActivity(ctx, 2, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val text = "$why Unless Android's \u201cBlock connections without VPN\u201d is on, your traffic now goes outside the VPN. Tap to open the app."
            nm.notify(
                ID,
                NotificationCompat.Builder(ctx, CHANNEL)
                    .setSmallIcon(R.drawable.vpnapp_ic_tile)
                    .setContentTitle("The VPN is off")
                    .setContentText(text)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setCategory(NotificationCompat.CATEGORY_STATUS)
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build(),
            )
        } catch (_: Exception) {
            // An alert that cannot be shown must not take the app (and with it a VPN) down.
        }
    }

    fun clear(ctx: Context) {
        try { NotificationManagerCompat.from(ctx).cancel(ID) } catch (_: Exception) {}
    }
}
