package io.github.geniusdevam.vpnapp.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import io.github.geniusdevam.vpnapp.engine.Updates
import io.github.geniusdevam.vpnapp.net.LegacyTls
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val message: String) : UpdateState
    data class Downloading(val tag: String, val done: Long, val total: Long) : UpdateState
    data object Verifying : UpdateState
    /** Android 8.0+: the user has not yet allowed this app to install apps. */
    data class NeedsPermission(val tag: String) : UpdateState
    data class Installing(val tag: String) : UpdateState
    /** Android's install screen is (or should be) showing; the UI offers to open it again. */
    data class AwaitingConfirmation(val tag: String) : UpdateState
    data class Failed(val message: String, val link: String? = null) : UpdateState
}

/**
 * "Check for updates": asks GitHub for the latest release, downloads the APK for this device, verifies it (see [Updates]) and hands it
 * to Android's installer. Android shows its own install confirmation; it cannot be skipped for apps from outside a store (on Android 12+
 * a later self-update may be allowed without it). Runs only when the user taps the button: nothing is checked in the background.
 */
object Updater {
    private const val ACTION_STATUS = "io.github.geniusdevam.vpnapp.update.INSTALL_STATUS"
    private const val MAX_TEXT_BYTES = 1L shl 20

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var job: Job? = null
    @Volatile private var installJob: Job? = null
    /** The download in progress, so that [cancel] can interrupt a read that is waiting on the network. */
    @Volatile private var conn: HttpURLConnection? = null

    private class Ready(val file: File, val offer: Updates.Decision.Available)
    @Volatile private var ready: Ready? = null
    @Volatile private var confirm: Intent? = null

    // ------------------------------------------------------------------ public API (UI)

    /** "1.0.2 (build 1057)". */
    fun versionLabel(ctx: Context): String = try {
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        "${(info.versionName ?: "?").removeSuffix("-o2")} (build ${PackageInfoCompat.getLongVersionCode(info)})"
    } catch (_: Exception) { "?" }

    fun checkAndUpdate(ctx: Context) {
        if (job?.isActive == true) return
        val app = ctx.applicationContext
        job = scope.launch {
            try {
                checkNow(app)
            } catch (e: CancellationException) {
                _state.value = UpdateState.Idle // cancelled by the user (see cancel()); the partial download is already deleted
                throw e
            } catch (e: IOException) {
                val limited = e.message?.startsWith("GitHub is limiting") == true
                _state.value = UpdateState.Failed(
                    if (limited) "GitHub is limiting update checks from this network right now. Try again in an hour."
                    else "Could not reach GitHub to check for updates (${e.javaClass.simpleName}). Check your connection and try again.",
                )
            } catch (e: Exception) {
                _state.value = UpdateState.Failed("Could not check for updates: ${e.javaClass.simpleName}.", Updates.RELEASES_PAGE)
            }
        }
    }

    /** Stops a check or download in progress. The partial file is deleted; nothing is installed. */
    fun cancel() {
        val j = job ?: return
        if (!j.isActive) return
        j.cancel()
        conn?.disconnect() // a read waiting on the network would otherwise notice the cancellation only after its timeout
    }

    /** Hands the verified download to Android's installer. Called after the download, and from the UI after installs were allowed. */
    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val r = ready
        if (r == null || !r.file.exists()) {
            // The app was closed or restarted since the download (Android may do that while the user allows installs in Settings).
            // Check again: an intact earlier download is reused and verified again, not downloaded twice.
            checkAndUpdate(app)
            return
        }
        if (Build.VERSION.SDK_INT >= 26 && !app.packageManager.canRequestPackageInstalls()) {
            _state.value = UpdateState.NeedsPermission(r.offer.tag)
            return
        }
        if (installJob?.isActive == true) return // a second tap while the first is still handing over the file
        installJob = scope.launch {
            val installer = app.packageManager.packageInstaller
            var id = -1
            var committed = false
            try {
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(app.packageName)
                params.setSize(r.file.length())
                // Android 12+: once this app has installed itself, later updates may go through without a confirmation.
                if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    r.file.inputStream().use { input ->
                        session.openWrite("base.apk", 0, r.file.length()).use { out ->
                            input.copyTo(out, 64 * 1024)
                            session.fsync(out)
                        }
                    }
                    // Explicit intent to a receiver that is not exported: only Android's installer, through this PendingIntent, reaches it.
                    val status = Intent(app, InstallStatusReceiver::class.java).setAction(ACTION_STATUS)
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    _state.value = UpdateState.Installing(r.offer.tag)
                    session.commit(PendingIntent.getBroadcast(app, id, status, flags).intentSender)
                    committed = true
                }
            } catch (e: Exception) {
                // A session that was opened but never committed keeps its staged copy of the APK on the device until it is abandoned.
                if (id >= 0 && !committed) runCatching { installer.abandonSession(id) }
                _state.value = UpdateState.Failed("Could not start the installation (${e.javaClass.simpleName}).", Updates.RELEASES_PAGE)
            }
        }
    }

    /** Opens Android's install confirmation again (if the user dismissed it, or it could not be shown from the background). */
    fun showConfirmation(ctx: Context) {
        val c = confirm ?: run { install(ctx); return }
        try { ctx.startActivity(Intent(c).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { install(ctx) }
    }

    // ------------------------------------------------------------------ installer callback

    internal fun onStatus(ctx: Context, intent: Intent) {
        if (intent.action != ACTION_STATUS) return
        val tag = ready?.offer?.tag ?: ""
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // Only Android's installer holds the PendingIntent that reaches this (non-exported) receiver, so this is its own
                // confirmation screen.
                val c: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                if (c == null) {
                    _state.value = UpdateState.Failed("Android's installer did not respond as expected. Nothing was installed.", Updates.RELEASES_PAGE)
                    return
                }
                confirm = c
                _state.value = UpdateState.AwaitingConfirmation(tag)
                try { ctx.startActivity(Intent(c).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { /* the UI offers "Install" */ }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                // Usually never seen: Android replaces the app and restarts it.
                cleanup(ctx)
                _state.value = UpdateState.UpToDate("Updated to $tag.")
            }
            PackageInstaller.STATUS_FAILURE_ABORTED ->
                _state.value = UpdateState.Failed("The update was cancelled. Tap Check for updates to try again.")
            else -> {
                val why = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?.take(120) ?: "status $status"
                _state.value = UpdateState.Failed("Android did not install the update ($why).", Updates.RELEASES_PAGE)
            }
        }
    }

    // ------------------------------------------------------------------ the work

    private suspend fun checkNow(app: Context) {
        _state.value = UpdateState.Checking
        ready = null
        confirm = null
        val (release, manifest, sums) = try {
            fromDownloads()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            fromApi() // a release without update.json, or the download addresses failed: ask GitHub's API instead
        }
        val (code, cert) = installed(app)
        when (val d = Updates.decide(release, manifest, sums, code, cert, Build.SUPPORTED_ABIS.toList())) {
            is Updates.Decision.UpToDate -> _state.value = UpdateState.UpToDate(
                if (d.installedIsNewer) "This build ($code) is newer than the latest release (${d.tag}, build ${d.releaseCode})."
                else "You have the latest version (${d.tag}).",
            )
            is Updates.Decision.NotOfficialBuild -> _state.value = UpdateState.Failed(
                "A newer version (${d.tag}) is available, but this copy of the app was not installed from an official release, " +
                    "so Android will not let it be updated in place. Download it from the releases page instead.",
                d.pageUrl,
            )
            is Updates.Decision.Invalid -> _state.value = UpdateState.Failed(d.reason, release.pageUrl)
            is Updates.Decision.Available -> download(app, d, code, cert)
        }
    }

    /**
     * The latest release from its own update.json and SHA256SUMS, through GitHub's release downloads, which have no hourly limit per
     * address (GitHub's API allows 60 requests an hour, which people sharing a VPN Gate relay's address run into).
     */
    private fun fromDownloads(): Triple<Updates.Release, Updates.Manifest?, Map<String, String>?> {
        val manifest = Updates.parseManifest(fetchText(Updates.LATEST_MANIFEST_URL))
        val release = Updates.releaseFromManifest(manifest)
        val sums = Updates.parseSums(fetchText(Updates.downloadUrl(release.tag, Updates.SUMS)))
        return Triple(release, manifest, sums)
    }

    /** The latest release through GitHub's API: also covers releases without update.json, and adds GitHub's own file digests. */
    private fun fromApi(): Triple<Updates.Release, Updates.Manifest?, Map<String, String>?> {
        val release = Updates.parseRelease(fetchText(Updates.LATEST_RELEASE_API, api = true))
        val manifest = release.asset(Updates.MANIFEST)?.let { a -> runCatching { Updates.parseManifest(fetchText(a.url)) }.getOrNull() }
        val sums = release.asset(Updates.SUMS)?.let { a -> Updates.parseSums(fetchText(a.url)) }
        return Triple(release, manifest, sums)
    }

    private suspend fun download(app: Context, offer: Updates.Decision.Available, installedCode: Long, installedCert: String?) {
        val dir = File(app.cacheDir, "updates").apply { mkdirs() }
        val apk = File(dir, offer.apk.name)
        // An intact earlier download of this very file (the app was closed or restarted before it was installed) is reused instead of
        // downloaded again. It is verified below exactly like a fresh one. Everything else in the folder is an old download: removed.
        val cached = if (apk.isFile) runCatching { sha256Of(apk) }.getOrNull()?.takeIf { it == offer.sha256 } else null
        dir.listFiles()?.forEach { if (cached == null || it != apk) it.delete() }
        val sha = cached ?: fetchApk(offer, dir, apk)
        _state.value = UpdateState.Verifying
        val info = archiveInfo(app, apk)
        val file = Updates.DownloadedFile(
            sha256 = sha,
            size = apk.length(),
            packageName = info?.packageName,
            versionCode = info?.let { PackageInfoCompat.getLongVersionCode(it) },
            signerCertSha256 = info?.let { signerCerts(it) } ?: emptyList(),
        )
        val problem = Updates.verifyDownload(offer, file, app.packageName, installedCode, installedCert)
        if (problem != null) {
            apk.delete()
            _state.value = UpdateState.Failed(problem, offer.pageUrl)
            return
        }
        ready = Ready(apk, offer)
        install(app)
    }

    /** Downloads the offered APK to [apk] (through a ".part" file that is deleted on any failure or cancel) and returns its SHA-256. */
    private suspend fun fetchApk(offer: Updates.Decision.Available, dir: File, apk: File): String {
        val part = File(dir, offer.apk.name + ".part")
        val md = MessageDigest.getInstance("SHA-256")
        _state.value = UpdateState.Downloading(offer.tag, 0, offer.apk.size)
        val c = open(offer.apk.url, api = false)
        conn = c
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            c.inputStream.use { input ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var shown = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        md.update(buf, 0, n)
                        done += n
                        if (done > Updates.MAX_APK_BYTES) throw IOException("file too large")
                        if (done - shown >= 256 * 1024) { shown = done; _state.value = UpdateState.Downloading(offer.tag, done, offer.apk.size) }
                    }
                }
            }
            currentCoroutineContext().ensureActive() // a cancel that closed the connection can look like the end of the file
            if (!part.renameTo(apk)) throw IOException("could not store the download")
        } catch (e: Throwable) {
            part.delete()
            currentCoroutineContext().ensureActive() // cancelled: closing the connection made the read fail; report the cancel, not an error
            throw e
        } finally {
            conn = null
            c.disconnect()
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256Of(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun cleanup(ctx: Context) {
        ready = null
        confirm = null
        File(ctx.cacheDir, "updates").listFiles()?.forEach { it.delete() }
    }

    // ------------------------------------------------------------------ package details

    @Suppress("DEPRECATION")
    private fun installed(ctx: Context): Pair<Long, String?> {
        val pm = ctx.packageManager
        val info = if (Build.VERSION.SDK_INT >= 28) pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        else pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES)
        return PackageInfoCompat.getLongVersionCode(info) to signerCerts(info).singleOrNull()
    }

    /** Reads a downloaded APK's package name, version and signers. Some Android versions omit signing data for archives with the newer flag. */
    @Suppress("DEPRECATION")
    private fun archiveInfo(ctx: Context, apk: File): PackageInfo? {
        val pm = ctx.packageManager
        if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)?.let { if (signerCerts(it).isNotEmpty()) return it }
        }
        return pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNATURES)
    }

    @Suppress("DEPRECATION")
    private fun signerCerts(info: PackageInfo): List<String> {
        val sigs: Array<Signature>? =
            if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners ?: info.signatures else info.signatures
        return sigs.orEmpty().map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }
    }

    // ------------------------------------------------------------------ network

    private fun open(url: String, api: Boolean): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        LegacyTls.apply(c)
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.useCaches = false
        c.instanceFollowRedirects = true // GitHub serves release files from its download servers (HTTPS to HTTPS)
        c.setRequestProperty("User-Agent", "VPN-App-updater")
        if (api) c.setRequestProperty("Accept", "application/vnd.github+json")
        return c
    }

    private fun fetchText(url: String, api: Boolean = false): String {
        val c = open(url, api)
        try {
            val code = c.responseCode
            if (code == 403 || code == 429) throw IOException("GitHub is limiting requests from this network; try again in an hour")
            if (code != 200) throw IOException("HTTP $code")
            val bytes = c.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_TEXT_BYTES) throw IOException("response too large")
                }
                out.toByteArray()
            }
            return bytes.decodeToString()
        } finally {
            c.disconnect()
        }
    }
}
