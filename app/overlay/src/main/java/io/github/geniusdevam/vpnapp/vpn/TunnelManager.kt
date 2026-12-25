package io.github.geniusdevam.vpnapp.vpn

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import de.blinkt.openvpn.VpnProfile
import de.blinkt.openvpn.core.ConfigParser
import de.blinkt.openvpn.core.ConnectionStatus
import de.blinkt.openvpn.core.IOpenVPNServiceInternal
import de.blinkt.openvpn.core.LogItem
import de.blinkt.openvpn.core.OpenVPNService
import de.blinkt.openvpn.core.ProfileManager
import de.blinkt.openvpn.core.VPNLaunchHelper
import de.blinkt.openvpn.core.VpnStatus
import de.blinkt.openvpn.core.keepVPNAlive
import io.github.geniusdevam.vpnapp.data.Settings
import io.github.geniusdevam.vpnapp.engine.CipherPolicy
import io.github.geniusdevam.vpnapp.engine.ConfigSanitizer
import io.github.geniusdevam.vpnapp.engine.ConnectResult
import io.github.geniusdevam.vpnapp.engine.DropReason
import io.github.geniusdevam.vpnapp.engine.FailureKind
import io.github.geniusdevam.vpnapp.engine.SanitizeResult
import io.github.geniusdevam.vpnapp.engine.Server
import io.github.geniusdevam.vpnapp.engine.ServerAuthPolicy
import io.github.geniusdevam.vpnapp.engine.TunnelController
import io.github.geniusdevam.vpnapp.net.AndroidRoots
import java.io.StringReader
import android.os.SystemClock
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class TunnelState(
    val level: ConnectionStatus = ConnectionStatus.LEVEL_NOTCONNECTED,
    val stateName: String = "",
    val message: String? = null,
    val server: Server? = null,
    /** The data-channel cipher the engine reported. Null = not observed; it is never filled in from what the relay's profile claims. */
    val cipher: String? = null,
    val cipherVerified: Boolean = false,
    val connectedAtMs: Long? = null,
    val rxRate: Long = 0,
    val txRate: Long = 0,
)

/**
 * Health of the current session's link, for the connection supervisor (Session). Times are elapsed-realtime milliseconds.
 * [server] is non-null while a session exists (established once, possibly reconnecting now).
 */
data class LinkHealth(
    val server: Server? = null,
    /** When the tunnel last went down; null while it is up. */
    val downSinceMs: Long? = null,
    /** Why it went down, as far as the engine's log says. */
    val lastDropReason: DropReason? = null,
    /** Drops in this session (a reconnect after each). */
    val drops: Int = 0,
    /** The engine stopped altogether (not just reconnecting): nothing will bring this session back by itself. */
    val engineStopped: Boolean = false,
)

/**
 * Drives the embedded OpenVPN engine (ics-openvpn), which runs in this app's process: builds a profile from a sanitized config,
 * starts it, and turns the engine's status callbacks into suspend-friendly results.
 */
class TunnelManager(
    private val app: Application,
    private val settings: () -> Settings,
    private val authPolicy: () -> ServerAuthPolicy = { AndroidRoots.policy() },
) : TunnelController, VpnStatus.StateListener, VpnStatus.LogListener, VpnStatus.ByteCountListener {

    private class Pending(val uuid: String, val deferred: CompletableDeferred<ConnectResult>) {
        @Volatile var cipher: String? = null
    }

    private val _state = MutableStateFlow(TunnelState())
    val state: StateFlow<TunnelState> = _state

    @Volatile private var pending: Pending? = null
    @Volatile override var currentServerId: String? = null
        private set

    /** Called once per connected session when it ends. `unexpected` is false when the app or the user ended it. */
    @Volatile var onSessionEnded: ((server: Server, durationMs: Long, unexpected: Boolean) -> Unit)? = null
    @Volatile private var sessionServer: Server? = null
    @Volatile private var sessionStartedAt = 0L
    @Volatile private var sessionStartedElapsed = 0L

    /** When the engine was last asked to start (elapsed realtime); see [stopEngine]. */
    @Volatile private var launchedAt = 0L

    private val _link = MutableStateFlow(LinkHealth())
    /** See [LinkHealth]. Updated from the engine's callbacks. */
    val link: StateFlow<LinkHealth> = _link

    /** A relay started with [startPersistent]: the engine keeps retrying it; the session opens when it connects. */
    private class Persistent(val server: Server, val uuid: String, val startedAt: Long) { @Volatile var cipher: String? = null }
    @Volatile private var persistent: Persistent? = null

    /** Called just before the engine is started with a profile, so that the session can be recognised later (see [adopt]). */
    @Volatile var onLaunch: ((server: Server, profileId: String) -> Unit)? = null
    /** The server of a profile saved through [onLaunch] by an earlier process of this app, or null if it is not known. */
    @Volatile var savedServer: ((profileId: String) -> Server?)? = null
    /** The profile this app last started the engine with, at [launchedAt]. */
    @Volatile private var launchedId: String? = null

    /** Completed when the engine reports that its process ended (state NOPROCESS); see [stopEngine]. */
    @Volatile private var engineExited: CompletableDeferred<Unit>? = null

    @Volatile private var lastReason: DropReason? = null
    @Volatile private var lastReasonAt = 0L

    init {
        VpnStatus.addStateListener(this)
        VpnStatus.addLogListener(this)
        VpnStatus.addByteCountListener(this)
    }

    // ---- engine callbacks (arbitrary threads) ----

    override fun updateState(state: String, logmessage: String?, resid: Int, level: ConnectionStatus, intent: Intent?) {
        if (level == ConnectionStatus.LEVEL_NOTCONNECTED) engineExited?.complete(Unit)
        val p = pending
        _state.update { it.copy(level = level, stateName = state, message = logmessage) }
        if (p != null) {
            when {
                level == ConnectionStatus.LEVEL_CONNECTED && VpnStatus.getLastConnectedVPNProfile() == p.uuid ->
                    p.deferred.complete(ConnectResult.connected(p.cipher))
                level == ConnectionStatus.LEVEL_AUTH_FAILED ->
                    p.deferred.complete(ConnectResult.failed(FailureKind.AUTH, "Authentication failed"))
            }
            return
        }
        onLevel(level)
    }

    /** What a state change means for an open (or persistently retried) session. Not used while a [connect] attempt is pending. */
    private fun onLevel(level: ConnectionStatus) {
        val now = SystemClock.elapsedRealtime()
        when (level) {
            ConnectionStatus.LEVEL_CONNECTED -> {
                val pers = persistent
                if (sessionServer == null && pers != null && VpnStatus.getLastConnectedVPNProfile() == pers.uuid) {
                    openSession(pers.server, pers.cipher) // a relay started with startPersistent() came up
                } else if (sessionServer != null) {
                    _link.update { if (it.downSinceMs != null) it.copy(downSinceMs = null) else it } // recovered
                }
            }
            ConnectionStatus.LEVEL_NOTCONNECTED -> {
                // A relay just restarted in the background: a "stopped" notice this early belongs to the engine it replaced.
                val pers = persistent
                if (sessionServer == null && pers != null && now - pers.startedAt < PERSISTENT_GRACE_MS) return
                // The engine stopped a tunnel we did not ask to stop (relay refused us after a reconnect, process ended).
                val had = sessionServer ?: pers?.server
                val drops = _link.value.drops
                endSession(unexpected = true)
                clearConnected()
                persistent = null
                if (had != null) {
                    val why = recentReason(now) ?: DropReason.OTHER
                    _link.value = LinkHealth(had, now, why, drops + 1, engineStopped = true)
                }
            }
            // AUTH_FAILED on a reconnect: the relay refused for now; with auth-retry nointeract the engine tries again by itself.
            ConnectionStatus.LEVEL_CONNECTING_NO_SERVER_REPLY_YET, ConnectionStatus.LEVEL_CONNECTING_SERVER_REPLIED,
            ConnectionStatus.LEVEL_NONETWORK, ConnectionStatus.LEVEL_VPNPAUSED, ConnectionStatus.LEVEL_AUTH_FAILED -> {
                if (sessionServer != null) {
                    val why = when (level) {
                        ConnectionStatus.LEVEL_NONETWORK -> DropReason.NO_NETWORK
                        ConnectionStatus.LEVEL_AUTH_FAILED -> DropReason.REFUSED
                        else -> recentReason(now) ?: DropReason.OTHER
                    }
                    _link.update { if (it.downSinceMs == null) it.copy(downSinceMs = now, lastDropReason = why, drops = it.drops + 1) else it }
                }
            }
            else -> Unit
        }
    }

    /** The reason classified from a log line in the last few seconds, if any. */
    private fun recentReason(now: Long): DropReason? = lastReason?.takeIf { now - lastReasonAt < REASON_WINDOW_MS }

    /** The engine is starting with the profile [uuid]. */
    override fun setConnectedVPN(uuid: String?) {
        if (uuid != null) adopt(uuid)
    }

    /**
     * Android started the engine by itself, with the last profile: Always-on VPN after a reboot, the service restarted after the app's
     * process ended, or upstream's keep-alive job (every 15 minutes with Always-on VPN). The engine then retries that one server for ever, and nobody watched it: no server on screen, no switch when
     * the server is gone (with "Block connections without VPN" the phone stayed offline). So it is treated like a server started with
     * [startPersistent]: the session opens when it connects, and until then the supervisor counts it as down.
     */
    @Synchronized
    private fun adopt(uuid: String) {
        if (pending != null || persistent != null || sessionServer != null) return
        val now = SystemClock.elapsedRealtime()
        // The service can take up a start of this app's own a moment after the attempt was given up; [stopEngine] deals with that one.
        if (uuid == launchedId && now - launchedAt < OWN_START_MS) return
        val server = savedServer?.invoke(uuid) ?: return
        persistent = Persistent(server, uuid, now)
        _state.update { it.copy(server = server) }
        _link.value = LinkHealth(server, now, DropReason.OTHER, 0)
        dbg("adopted ${server.id}: started by Android")
    }

    /** For an engine that Android started before this object was listening: catches up on what was missed. */
    fun adoptRunning() {
        if (!VpnStatus.isVPNActive()) return
        adopt(VpnStatus.getLastConnectedVPNProfile() ?: return)
        if (persistent != null) onLevel(_state.value.level) // it may be connected already
    }

    private fun launch(server: Server, vp: VpnProfile) {
        onLaunch?.invoke(server, vp.getUUIDString())
        ProfileManager.setTemporaryProfile(app, vp)
        launchedId = vp.getUUIDString()
        launchedAt = SystemClock.elapsedRealtime()
        VPNLaunchHelper.startOpenVpn(vp, app, "VPN App", true)
    }

    /** Upstream's message when Android takes the VPN away (OpenVPNService.onRevoke). */
    private val revokedText by lazy { runCatching { app.getString(de.blinkt.openvpn.R.string.permission_revoked) }.getOrNull() }

    private fun dbg(msg: String) {
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, msg)
    }

    override fun newLog(logItem: LogItem) {
        val p = pending
        val pers = persistent
        if (p == null && pers == null && sessionServer == null) return
        val msg = try { logItem.getString(app) } catch (_: Exception) { return } ?: return
        // Only a short allowlist of engine verdicts is ever logged, only when the debug tag is switched on (never in normal use),
        // and with addresses masked. No configs, no credentials, no traffic details.
        if (Log.isLoggable(TAG, Log.DEBUG) && ENGINE_LOG_ALLOW.containsMatchIn(msg)) Log.d(TAG, "engine: " + IPV4.replace(msg, "$1.$2.x.x"))
        if (p == null) {
            if (pers != null && pers.cipher == null) (DATA_CHANNEL_RE.find(msg) ?: OUTGOING_RE.find(msg))?.let { pers.cipher = it.groupValues[1].uppercase() }
            // The engine names the cipher a moment after it reports "connected". [connect] waits for that; a session that opened without
            // it (one Android or [startPersistent] started) would otherwise be shown as "not verified" for as long as it lasts.
            if (sessionServer != null && _state.value.cipher == null) {
                (DATA_CHANNEL_RE.find(msg) ?: OUTGOING_RE.find(msg))?.let { m ->
                    _state.update { it.copy(cipher = m.groupValues[1].uppercase(), cipherVerified = true) }
                }
            }
            classify(msg)?.let { why ->
                val now = SystemClock.elapsedRealtime()
                lastReason = why
                lastReasonAt = now
                // The state change can arrive just before the log line that explains it: refine a fresh, unexplained drop.
                _link.update { l ->
                    val d = l.downSinceMs
                    if (d != null && now - d < REASON_WINDOW_MS && (l.lastDropReason == DropReason.OTHER || l.lastDropReason == null)) l.copy(lastDropReason = why) else l
                }
            }
            return
        }
        if (p.cipher == null) {
            (DATA_CHANNEL_RE.find(msg) ?: OUTGOING_RE.find(msg))?.let { p.cipher = it.groupValues[1].uppercase() }
        }
        when {
            msg.contains(NO_VERIFY_WARNING) -> {
                // Regression guard: identity checks must always be on. Refuse rather than connect unauthenticated.
                p.deferred.complete(ConnectResult.failed(FailureKind.CERTIFICATE, "Server identity checks were not enabled"))
            }
            VERIFY_FAIL_RE.containsMatchIn(msg) -> {
                dbg("certificate verification failed")
                p.deferred.complete(ConnectResult.failed(FailureKind.CERTIFICATE, "Server certificate rejected"))
            }
        }
    }

    /** Maps the engine's restart messages to a [DropReason]. */
    private fun classify(msg: String): DropReason? {
        SIGNAL_RE.find(msg)?.let { m ->
            val r = m.groupValues[1]
            return when {
                r.startsWith("ping-restart") -> DropReason.KEEPALIVE_TIMEOUT
                r.startsWith("connection-reset") -> DropReason.CONNECTION_RESET
                r.startsWith("network-change") -> DropReason.NETWORK_CHANGE
                r.startsWith("tls-error") -> DropReason.TLS_ERROR
                r.startsWith("auth-failure") -> DropReason.REFUSED
                else -> DropReason.OTHER
            }
        }
        return when {
            msg == revokedText -> DropReason.REVOKED
            msg.startsWith("Inactivity timeout") -> DropReason.KEEPALIVE_TIMEOUT
            msg.startsWith("Connection reset") -> DropReason.CONNECTION_RESET
            msg.startsWith("TLS Error") -> DropReason.TLS_ERROR
            else -> null
        }
    }

    override fun updateByteCount(inBytes: Long, outBytes: Long, diffIn: Long, diffOut: Long) {
        _state.update { it.copy(rxRate = diffIn / BYTECOUNT_INTERVAL_S, txRate = diffOut / BYTECOUNT_INTERVAL_S) }
    }

    private fun clearConnected() {
        currentServerId = null
        _state.update { it.copy(server = null, cipher = null, cipherVerified = false, connectedAtMs = null, rxRate = 0, txRate = 0) }
    }

    private fun endSession(unexpected: Boolean) {
        val (s, dur) = synchronized(this) {
            val ended = sessionServer ?: return
            sessionServer = null
            _link.value = LinkHealth()
            ended to (SystemClock.elapsedRealtime() - sessionStartedElapsed)
        }
        // Outside the lock: the callback records the session (network fingerprint, ledger, a save) and often runs on the engine's
        // own callback thread, which should not wait on it while holding this object.
        onSessionEnded?.invoke(s, dur, unexpected)
    }

    @Synchronized
    private fun openSession(server: Server, cipher: String?) {
        persistent = null
        currentServerId = server.id
        sessionServer = server
        sessionStartedAt = System.currentTimeMillis() // shown to the user as the time of connection
        sessionStartedElapsed = SystemClock.elapsedRealtime() // for the session's length, which a clock change must not distort
        _link.value = LinkHealth(server)
        _state.update { it.copy(server = server, cipher = cipher, cipherVerified = cipher != null, connectedAtMs = sessionStartedAt) }
    }

    // ---- TunnelController ----

    override suspend fun connect(server: Server, timeoutMs: Long): ConnectResult {
        val s = settings()
        val sanitized = ConfigSanitizer.sanitize(server.config, s.encryption, server.ip, authPolicy())
        if (sanitized is SanitizeResult.Rejected) return ConnectResult.failed(FailureKind.CONFIG_REJECTED, sanitized.reason)
        val vp = try {
            buildProfile((sanitized as SanitizeResult.Ok).config, s, server)
        } catch (e: IllegalStateException) {
            // One of the app's own final checks on the generated profile failed: an app fault, not the relay's. Never a hard
            // strike against the server (a regression here once made every relay look broken).
            return ConnectResult.failed(FailureKind.OTHER, "Internal profile check failed: ${e.message}")
        } catch (e: Exception) {
            return ConnectResult.failed(FailureKind.CONFIG_REJECTED, "Config error: ${e.message}")
        }
        dbg("connect ${server.id} ${server.transport}")
        val check = vp.checkProfile(app)
        if (check != de.blinkt.openvpn.R.string.no_error_found) {
            return ConnectResult.failed(FailureKind.CONFIG_REJECTED, "Profile rejected: ${app.getString(check)}")
        }

        val p = Pending(vp.getUUIDString(), CompletableDeferred())
        pending?.deferred?.cancel()
        pending = p
        persistent = null
        endSession(unexpected = false) // replacing a live tunnel is our own decision
        clearConnected()
        try {
            launch(server, vp)
            val r = try {
                withTimeoutOrNull(timeoutMs) { p.deferred.await() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Either we were cancelled (propagate) or a newer connect() cancelled this attempt's result.
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) { stopEngine() }
                return ConnectResult.failed(FailureKind.CANCELLED, "Superseded by a newer connection attempt")
            }
            dbg("connect ${server.id} -> ${if (r == null) "timeout after ${timeoutMs}ms" else if (r.success) "up" else r.kind}")
            if (r == null) {
                stopEngine()
                return ConnectResult.failed(FailureKind.TIMEOUT, "Timed out")
            }
            if (!r.success) {
                stopEngine()
                return r
            }
            // Only what the engine reported counts as the negotiated cipher. If it reported nothing, the connection is
            // marked unverified; the relay's own claim is never substituted.
            // The cipher line travels through a separate asynchronous log channel and can trail the CONNECTED state by a moment.
            // Give it a short, bounded grace period; if it never shows, the tunnel is reported as unverified (never guessed).
            var cipher = r.cipher ?: p.cipher
            if (cipher == null) {
                val until = SystemClock.elapsedRealtime() + CIPHER_GRACE_MS
                while (p.cipher == null && _state.value.level == ConnectionStatus.LEVEL_CONNECTED && SystemClock.elapsedRealtime() < until) delay(50)
                cipher = p.cipher
            }
            // While this attempt is pending, updateState() does not treat state changes as drops. If the engine stopped in the moment
            // since it reported "connected", this attempt failed: say so instead of opening a session on a tunnel that is gone.
            if (_state.value.level == ConnectionStatus.LEVEL_NOTCONNECTED) {
                stopEngine(launchMayBePending = false) // this engine started and has stopped: no launch left to wait for
                return ConnectResult.failed(FailureKind.NETWORK, "The connection closed right after it was established")
            }
            openSession(server, cipher)
            if (pending === p) pending = null // from here on, state changes are drops of this session
            // A change that arrived while the attempt was still pending (the relay already restarting the tunnel, or the engine
            // stopping just now) is applied as it would have been, so supervision sees it.
            _state.value.level.takeIf { it != ConnectionStatus.LEVEL_CONNECTED }?.let { onLevel(it) }
            return ConnectResult.connected(cipher)
        } catch (e: kotlinx.coroutines.CancellationException) {
            withContext(NonCancellable) { stopEngine() }
            throw e
        } finally {
            if (pending === p) pending = null
        }
    }

    /**
     * Starts [server] and returns at once, leaving the engine to keep (re)trying it for as long as it takes. Used only when a
     * switch to another relay found nothing better: the VPN stays up in "reconnecting" (traffic blocked, nothing leaks
     * around it) instead of being torn down. Returns false if the profile could not even be built.
     */
    fun startPersistent(server: Server): Boolean {
        val s = settings()
        val sanitized = ConfigSanitizer.sanitize(server.config, s.encryption, server.ip, authPolicy())
        if (sanitized !is SanitizeResult.Ok) return false
        val vp = try { buildProfile(sanitized.config, s, server) } catch (_: Exception) { return false }
        if (vp.checkProfile(app) != de.blinkt.openvpn.R.string.no_error_found) return false
        pending?.deferred?.cancel()
        pending = null
        endSession(unexpected = false)
        clearConnected()
        persistent = Persistent(server, vp.getUUIDString(), SystemClock.elapsedRealtime())
        _link.value = LinkHealth(server, SystemClock.elapsedRealtime(), DropReason.OTHER, 0)
        launch(server, vp)
        return true
    }

    /** The app has dealt with an engine that stopped by itself (and will not switch relays): forget that session. */
    fun forgetStoppedSession() {
        if (_link.value.engineStopped) _link.value = LinkHealth()
    }

    override suspend fun abort() {
        if (pending != null) {
            pending?.deferred?.cancel()
            pending = null
            stopEngine()
        }
    }

    override suspend fun disconnect() {
        pending?.deferred?.cancel()
        pending = null
        persistent = null
        endSession(unexpected = false)
        _link.value = LinkHealth()
        stopEngine()
        clearConnected()
        // With Always-on VPN, upstream leaves its keep-alive job scheduled when the engine stops, and the job would start the VPN again
        // within 15 minutes. A disconnect that was asked for stays one.
        try { keepVPNAlive.unscheduleKeepVPNAliveJobService(app) } catch (_: Exception) {}
    }

    // ---- helpers ----

    private fun buildProfile(config: String, s: Settings, server: Server): VpnProfile {
        val policy = authPolicy()
        val cp = ConfigParser()
        cp.parseConfig(StringReader(config))
        val vp = cp.convertProfile()
        vp.mName = "VPN App"
        vp.mProfileCreator = app.packageName
        // VPN Gate's public relays use the shared credentials vpn / vpn.
        vp.mUsername = "vpn"
        vp.mPassword = "vpn"
        // A config with neither a client certificate nor auth-user-pass would default to a (non-existent)
        // Android keystore certificate and be rejected. VPN Gate relays accept the shared vpn/vpn login.
        if (vp.mAuthenticationType == VpnProfile.TYPE_KEYSTORE || vp.mAuthenticationType == VpnProfile.TYPE_USERPASS_KEYSTORE) {
            vp.mAuthenticationType = VpnProfile.TYPE_USERPASS
        }
        // Server identity, enforced here as well as in the sanitized text. ConfigParser.convertProfile() clears these
        // flags, which is why earlier builds logged "No server certificate verification method has been enabled".
        vp.mExpectTLSCert = true // remote-cert-tls server: the peer must present a server certificate
        vp.mCheckRemoteCN = true
        vp.mRemoteCN = policy.expectedName
        vp.mX509AuthType = VpnProfile.X509_VERIFY_TLSREMOTE_RDN // verify-x509-name <name> name
        vp.mUseLzo = false // no compression, ever
        vp.mPersistTun = true // keep the interface up while reconnecting, so nothing leaks (this is NOT a kill switch, see docs/SECURITY.md)
        vp.mBlockUnusedAddressFamilies = true // e.g. IPv6 is blocked if the server has none
        vp.mUseDefaultRoute = true
        vp.mUseDefaultRoutev6 = true
        vp.mOverrideDNS = true // ignore DNS pushed by an unknown volunteer
        vp.mDNS1 = s.dns.primary
        vp.mDNS2 = s.dns.secondary
        // Reconnect timing (measured in the stability lab, docs/STABILITY.md). VPN Gate's relays (SoftEther) push "ping 3,
        // ping-restart 10" and delete a session that sends them nothing for 10 s, so after a stall longer than that the session is
        // gone whatever the client does; what the client controls is how fast it comes back. The engine's defaults wait up to
        // 300 s between attempts (doubling after the 5th failure) and up to 120 s for one TCP connect; here: at most 5 s between
        // attempts and 10 s per connect, so the tunnel is back within seconds of the network or the relay returning, and a
        // relay that is gone is noticed quickly (the app then switches relays, see ConnectionSupervisor).
        vp.mConnectRetry = "1"
        vp.mConnectRetryMaxTime = "5"
        // Live relays answer AUTH_FAILED now and then (CI job `stability`) and accept the same client seconds later. By default the
        // engine then exits for good; with nointeract it retries. The engine itself writes this line only for username/password
        // profiles, and VPN Gate's profiles authenticate with a certificate, so it is added below for every profile.
        vp.mAuthRetry = VpnProfile.AUTH_RETRY_NOINTERACT
        vp.mConnections?.forEach { it.mConnectTimeout = CONNECT_TIMEOUT_S }
        vp.mUseCustomConfig = true
        // VPN Gate's servers (SoftEther) cannot negotiate ciphers, so the client must be told the one cipher to use.
        // The engine then refuses anything outside --data-ciphers, which is built from the encryption policy and never
        // contains a weak cipher; the observed cipher is additionally checked after connecting (ConnectionGate).
        val cipher = vp.mCipher?.takeIf { it.isNotBlank() && !CipherPolicy.isWeak(it) }
        vp.mDataCiphers = CipherPolicy.dataCiphers(s.encryption, cipher)
        vp.mCustomConfigOptions = buildString {
            append("tls-version-min 1.2\n")
            append("auth-retry nointeract\n")
            append("allow-compression no\n")
            if (cipher != null) append("cipher ").append(cipher).append("\n").append("data-ciphers-fallback ").append(cipher).append("\n")
        }
        if (s.excludedApps.isNotEmpty()) {
            vp.mAllowedAppsVpn = HashSet(s.excludedApps)
            vp.mAllowedAppsVpnAreDisallowed = true
        }
        // Final check on the text the engine will actually run: identity checks present, compression absent.
        val text = vp.getConfigFile(app, false)
        val lines = text.lineSequence().map { it.trim() }.toSet()
        check("remote-cert-tls server" in lines) { "profile lacks remote-cert-tls server" }
        check("verify-x509-name ${policy.expectedName} name" in lines) { "profile lacks verify-x509-name" }
        check(lines.none { it.startsWith("comp-lzo") || it.startsWith("compress") }) { "profile enables compression" }
        check(lines.contains("remote ${server.ip} ${server.port}") || lines.any { it.startsWith("remote ${server.ip} ") }) { "profile does not dial the vetted address" }
        check("connect-retry 1 5" in lines) { "profile lacks the fast reconnect setting" }
        check("auth-retry nointeract" in lines) { "profile lacks auth-retry nointeract" }
        check(lines.any { it.replace(Regex("\\s+"), " ") == "connect-timeout $CONNECT_TIMEOUT_S" }) { "profile lacks the connect timeout" }
        return vp
    }

    /**
     * Asks the engine service to stop and waits (at most [SERVICE_BIND_TIMEOUT_MS] + [STOP_WAIT_MS] + [STOP_GRACE_MS]) until it has.
     * The wait matters: upstream reports "no process" and then, on the same thread, calls stopSelf(). A new connection started
     * before that stopSelf() is killed with it, and Android then crashes the app ("startForegroundService() did not then call
     * startForeground()": CI runs 54 and 57, when Best Connect moved from a timed-out server to the next).
     */
    private suspend fun stopEngine(launchMayBePending: Boolean = true) {
        val launching = launchMayBePending && SystemClock.elapsedRealtime() - launchedAt < LAUNCH_SETTLE_MS
        if (!engineMayRun() && !launching) return
        val exited = CompletableDeferred<Unit>().also { engineExited = it }
        // Just after a launch the engine may not have taken the start request yet (its status still says "not connected", from
        // before), or may not be listening for commands yet (stopVPN() then returns false and does nothing). Either way the start
        // would go ahead after this stop and bring up a tunnel nothing tracks (a cancel or disconnect right after a tap). So keep
        // asking until the engine accepts, reports that it stopped, or the launch has had time to settle. Otherwise: one request.
        val until = if (launching) launchedAt + LAUNCH_SETTLE_MS else 0L
        var accepted = false
        while (true) {
            withService { accepted = it.stopVPN(false) }
            if (accepted || exited.isCompleted || SystemClock.elapsedRealtime() >= until) break
            delay(STOP_RETRY_MS)
        }
        if (accepted || engineMayRun()) withTimeoutOrNull(STOP_WAIT_MS) { exited.await() }
        delay(STOP_GRACE_MS)
        if (engineExited === exited) engineExited = null
    }

    /**
     * Whether the engine may still be running. Upstream's isVPNActive() says no after AUTH_FAILED, because by default the engine then
     * exits; with "auth-retry nointeract" (set for every profile here) it retries instead, and could still connect later. A stop that
     * trusted isVPNActive() at that moment was skipped, leaving an engine retrying in the background that nothing tracked.
     */
    private fun engineMayRun(): Boolean = VpnStatus.isVPNActive() || _state.value.level == ConnectionStatus.LEVEL_AUTH_FAILED

    private suspend fun withService(block: (IOpenVPNServiceInternal) -> Unit) {
        withTimeoutOrNull(SERVICE_BIND_TIMEOUT_MS) {
            suspendCancellableCoroutine<Unit> { cont ->
                val intent = Intent(app, OpenVPNService::class.java).setAction(OpenVPNService.START_SERVICE)
                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                        try { block(IOpenVPNServiceInternal.Stub.asInterface(binder)) } catch (_: Exception) {}
                        try { app.unbindService(this) } catch (_: Exception) {}
                        if (cont.isActive) cont.resume(Unit)
                    }
                    override fun onServiceDisconnected(name: ComponentName?) {}
                }
                if (!app.bindService(intent, conn, Context.BIND_AUTO_CREATE)) {
                    if (cont.isActive) cont.resume(Unit)
                }
                cont.invokeOnCancellation { try { app.unbindService(conn) } catch (_: Exception) {} }
            }
        }
    }

    companion object {
        private const val TAG = "VPNAPP"
        /** "Data Channel: cipher 'AES-128-CBC', auth 'SHA1'" is printed once the data channel is up (seen in OpenVPN 2.7-icsopenvpn). */
        private val DATA_CHANNEL_RE = Regex("""Data Channel: cipher '([A-Za-z0-9._-]+)'""")
        private val OUTGOING_RE = Regex("""Outgoing Data Channel: Cipher '([A-Za-z0-9._-]+)' initialized""")
        private val VERIFY_FAIL_RE = Regex("""VERIFY (X509NAME )?ERROR|certificate verify failed|VERIFY KU ERROR|VERIFY EKU ERROR""")
        private val ENGINE_LOG_ALLOW = Regex("""^(VERIFY |Data Channel: cipher|Outgoing Data Channel: Cipher|Control Channel: TLS|Initialization Sequence Completed|AUTH_FAILED|WARNING: No server certificate|TLS Error|OpenVPN 2|library versions)""")
        private val IPV4 = Regex("""\b(\d{1,3})\.(\d{1,3})\.\d{1,3}\.\d{1,3}\b""")
        private const val NO_VERIFY_WARNING = "No server certificate verification method has been enabled"
        private const val BYTECOUNT_INTERVAL_S = 2L
        private const val SERVICE_BIND_TIMEOUT_MS = 3_000L
        private const val CIPHER_GRACE_MS = 1_500L
        private const val REASON_WINDOW_MS = 5_000L
        private const val CONNECT_TIMEOUT_S = 10
        private const val PERSISTENT_GRACE_MS = 5_000L
        private const val STOP_WAIT_MS = 4_000L
        private const val STOP_GRACE_MS = 400L
        /** How long after a launch the engine may still be taking it up (see [stopEngine]), and how often a stop is repeated meanwhile. */
        private const val LAUNCH_SETTLE_MS = 6_000L
        private const val STOP_RETRY_MS = 200L
        /** An engine start this soon after the app's own last start is that start (see [adopt]). */
        private const val OWN_START_MS = 20_000L
        /** OpenVPN's restart notice, e.g. "SIGUSR1[soft,ping-restart] received, process restarting". */
        private val SIGNAL_RE = Regex("""SIGUSR1\[soft,([a-z_-]+)\]""")
    }
}
