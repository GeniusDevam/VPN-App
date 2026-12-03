package io.github.geniusdevam.vpnapp.engine

fun interface Clock { fun nowMs(): Long }

object MonotonicClock : Clock { override fun nowMs(): Long = System.nanoTime() / 1_000_000 }

interface Catalog {
    /** Returns the current server list. Implementations serve a cache if the network is slow. */
    suspend fun servers(maxAgeMs: Long, fetchTimeoutMs: Long): List<Server>
}

interface LatencyProber {
    /** One round-trip measurement. Must return within about [timeoutMs]. Never throws for network errors. */
    suspend fun probe(server: Server, timeoutMs: Long): ProbeSample
}

interface TunnelController {
    /** Id of the server we are connected to right now, if any. */
    val currentServerId: String?
    /** Connect (replacing any current tunnel). Must be cancellable. */
    suspend fun connect(server: Server, timeoutMs: Long): ConnectResult
    /** Stop an in-progress connection attempt; keeps nothing half-open. */
    suspend fun abort()
    suspend fun disconnect()
}

interface ThroughputTester {
    /** Measure through the tunnel, which is currently connected to [server]. Null if the test could not run. */
    suspend fun run(server: Server, limits: TestLimits): ThroughputStats?
}

interface History {
    /** Last known median RTT for this server on this network, however old. Combine with [priorWeight]. */
    fun latencyPrior(serverId: String, fingerprint: String): Double?
    /** 0..1: how much to trust [latencyPrior] (1 = fresh, decays with age but is never deleted for being old). */
    fun priorWeight(serverId: String, fingerprint: String): Double = if (latencyPrior(serverId, fingerprint) != null) 1.0 else 0.0
    /** Score bonus in ms (0..15) for servers that recently performed well. */
    fun throughputBonusMs(serverId: String, fingerprint: String): Double
    /** Score bonus in ms (0..10) for servers with a good connection and stability record. */
    fun reliabilityBonusMs(serverId: String): Double = 0.0
    /** Score penalty in ms (0..100) for servers whose tunnels recently kept dropping. */
    fun stabilityPenaltyMs(serverId: String): Double = 0.0
    fun recordLatency(serverId: String, fingerprint: String, stats: LatencyStats)
    fun recordThroughput(serverId: String, fingerprint: String, stats: ThroughputStats)
}

interface Reputation {
    fun isBlocked(serverId: String): Boolean
    fun penaltyMs(serverId: String): Double
    fun recordFailure(serverId: String, hard: Boolean)
    fun recordSuccess(serverId: String)
}

object NoHistory : History {
    override fun latencyPrior(serverId: String, fingerprint: String): Double? = null
    override fun throughputBonusMs(serverId: String, fingerprint: String): Double = 0.0
    override fun recordLatency(serverId: String, fingerprint: String, stats: LatencyStats) {}
    override fun recordThroughput(serverId: String, fingerprint: String, stats: ThroughputStats) {}
}

object NoReputation : Reputation {
    override fun isBlocked(serverId: String) = false
    override fun penaltyMs(serverId: String) = 0.0
    override fun recordFailure(serverId: String, hard: Boolean) {}
    override fun recordSuccess(serverId: String) {}
}

/**
 * Receives one record per connection attempt, for the permanent local history. Implementations must be cheap
 * and thread-safe; they run on the connecting coroutine.
 */
interface AttemptRecorder {
    fun connectSucceeded(serverId: String, fingerprint: String, connectMs: Long, cipher: String?, cipherVerified: Boolean)
    fun connectFailed(serverId: String, fingerprint: String, kind: FailureKind, connectMs: Long)
    /** A connected session ended. [unexpected] is true when the user did not ask for it (network loss, relay dropped us). */
    fun sessionEnded(serverId: String, fingerprint: String, durationMs: Long, unexpected: Boolean)
    /** A connected tunnel went down without being asked to and the engine is reconnecting (or gave up). */
    fun tunnelDropped(serverId: String, fingerprint: String, reason: DropReason) {}
}

/** Why a connected tunnel went down, as far as the engine's log says. */
enum class DropReason(val countsAgainstRelay: Boolean) {
    /** Nothing arrived from the relay for the keepalive period. */
    KEEPALIVE_TIMEOUT(true),
    /** The relay closed or reset the connection (it restarted, or dropped us). */
    CONNECTION_RESET(true),
    /** TLS renegotiation or handshake failure on a running tunnel. */
    TLS_ERROR(true),
    /** The phone switched networks (Wi-Fi/mobile); a reconnect is unavoidable and not the relay's fault. */
    NETWORK_CHANGE(false),
    /** The phone had no network at all. */
    NO_NETWORK(false),
    /** The relay refused the reconnection (AUTH_FAILED); the engine retries it. */
    REFUSED(true),
    OTHER(true),
}

object NoRecorder : AttemptRecorder {
    override fun connectSucceeded(serverId: String, fingerprint: String, connectMs: Long, cipher: String?, cipherVerified: Boolean) {}
    override fun connectFailed(serverId: String, fingerprint: String, kind: FailureKind, connectMs: Long) {}
    override fun sessionEnded(serverId: String, fingerprint: String, durationMs: Long, unexpected: Boolean) {}
}
