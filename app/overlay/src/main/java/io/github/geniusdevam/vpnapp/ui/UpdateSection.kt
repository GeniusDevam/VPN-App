package io.github.geniusdevam.vpnapp.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.geniusdevam.vpnapp.update.UpdateState
import io.github.geniusdevam.vpnapp.update.Updater

/** Settings > App: version and "Check for updates" (see update/Updater.kt). */
@Composable
fun UpdateSection() {
    val ctx = LocalContext.current
    val s by Updater.state.collectAsState()
    val label = remember { Updater.versionLabel(ctx) }
    val busy = s is UpdateState.Checking || s is UpdateState.Downloading || s is UpdateState.Verifying || s is UpdateState.Installing
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("VPN App $label", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("app_version"))
        Button(onClick = { Updater.checkAndUpdate(ctx) }, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("check_updates")) {
            Text("Check for updates")
        }
        val status = Modifier.testTag("update_status")
        when (val st = s) {
            UpdateState.Idle -> Text(
                "Updates come from this app's releases on GitHub. Each download is checked against the release's checksums and the " +
                    "project's signing key before Android installs it. Nothing is checked unless you tap the button.",
                style = MaterialTheme.typography.bodySmall, modifier = status,
            )
            UpdateState.Checking -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text("Checking for updates…", modifier = status)
            }
            is UpdateState.Downloading -> {
                // Without GitHub's API the size is not known in advance: the bar then runs without a fixed end.
                Text(
                    if (st.total > 0) "Downloading ${st.tag}: ${megabytesOne(st.done)} of ${megabytesOne(st.total)}"
                    else "Downloading ${st.tag}: ${megabytesOne(st.done)}",
                    modifier = status,
                )
                if (st.total > 0) {
                    val frac = (st.done.toFloat() / st.total).coerceIn(0f, 1f)
                    LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                OutlinedButton(onClick = { Updater.cancel() }, modifier = Modifier.testTag("cancel_update")) { Text("Cancel") }
            }
            UpdateState.Verifying -> Text("Verifying the download (checksum, signing key, version)…", modifier = status)
            is UpdateState.Installing -> Text("Opening Android's installer for ${st.tag}…", modifier = status)
            is UpdateState.AwaitingConfirmation -> {
                Text("${st.tag} is downloaded and verified. Confirm the update in Android's install screen.", modifier = status)
                Button(onClick = { Updater.showConfirmation(ctx) }) { Text("Install") }
            }
            is UpdateState.NeedsPermission -> {
                Text(
                    "${st.tag} is downloaded and verified. To install it, allow VPN App to install apps (Android asks this once), " +
                        "then come back and tap Install.",
                    modifier = status,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { openInstallPermission(ctx) }) { Text("Allow") }
                    Button(onClick = { Updater.install(ctx) }) { Text("Install") }
                }
            }
            is UpdateState.UpToDate -> Text(st.message, modifier = status)
            is UpdateState.Failed -> {
                Text(st.message, color = MaterialTheme.colorScheme.error, modifier = status)
                st.link?.let { link -> TextButton(onClick = { openLink(ctx, link) }) { Text("Open the releases page") } }
            }
        }
        Text(
            "Installing an update restarts the app, which ends the VPN connection for a moment. With Android's Always-on VPN it " +
                "reconnects by itself; otherwise connect again afterwards.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

private fun megabytesOne(b: Long): String = if (b < 0) "?" else "%.1f MB".format(b / 1048576.0)

private fun openInstallPermission(ctx: Context) {
    if (Build.VERSION.SDK_INT < 26) return // before Android 8.0 the "Unknown sources" switch is global and already on for sideloaded apps
    try {
        ctx.startActivity(
            Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    } catch (_: Exception) {
        ctx.startActivity(Intent(AndroidSettings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

private fun openLink(ctx: Context, url: String) {
    try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
}

/** Third-party code in this app and its licences (GPL v2 requires telling users where the source is). */
@Composable
fun LicencesText() {
    Text(
        "VPN App is free software under the GNU General Public License v2; source code: github.com/GeniusDevam/VPN-App " +
            "(each release names the exact commit it was built from).\n\n" +
            "• OpenVPN for Android (ics-openvpn), Arne Schwabe — GPL v2\n" +
            "• OpenVPN 2 — GPL v2\n" +
            "• OpenSSL — Apache License 2.0\n" +
            "• LZO — GPL v2; LZ4 — BSD 2-clause\n" +
            "• AndroidX, Jetpack Compose, Material 3 — Apache License 2.0\n" +
            "• Kotlin standard library and kotlinx.coroutines — Apache License 2.0\n" +
            "• Java library desugaring (desugar_jdk_libs) — GPL v2 with the Classpath Exception\n" +
            "• Let's Encrypt ISRG root certificates (bundled for Android 6.0-7.0)\n\n" +
            "Servers: VPN Gate Academic Experiment, University of Tsukuba. The full licence texts are in the source repository and at " +
            "gnu.org/licenses/gpl-2.0.html and apache.org/licenses/LICENSE-2.0.",
        style = MaterialTheme.typography.bodySmall,
    )
}
