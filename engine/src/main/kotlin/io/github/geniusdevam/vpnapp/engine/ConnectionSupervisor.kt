package io.github.geniusdevam.vpnapp.engine

import kotlin.math.min

data class SupervisorConfig(
    /** A drop that has not recovered after this long (while the phone has a network) means the relay is probably gone. */
    val recoverWithinMs: Long = 20_000,
    /** This many drops counted against the relay within [flapWindowMs]: the next drop switches servers instead of reconnecting. */
    val flapDrops: Int = 3,
    val flapWindowMs: Long = 10L * 60_000,
    /** After a switch attempt, wait at least this long before the next one; doubles after each failed attempt. */
    val backoffMs: Long = 60_000,
    val maxBackoffMs: Long = 10L * 60_000,
)

enum class SwitchReason {
    /** The tunnel went down and did not come back within [SupervisorConfig.recoverWithinMs]. */
    NOT_RECOVERING,
    /** The tunnel went down again after dropping repeatedly within [SupervisorConfig.flapWindowMs]. */
    KEEPS_DROPPING,
}

/**
 * Decides when a connection that was already established should be moved to another relay. It never acts by itself; the
 * caller feeds it what the tunnel does and asks [check] what to do.
 *
 * Rules:
 *  - Only an established session is supervised ([up] starts supervision, [ended] stops it).
 *  - A switch happens only while the tunnel is DOWN, so a working tunnel is never interrupted on purpose: either the drop has
 *    lasted [SupervisorConfig.recoverWithinMs], or it is the [SupervisorConfig.flapDrops]-th drop in the window.
 *  - Without a physical network nothing is decided (another relay cannot help), and the recovery clock restarts once the
 *    network is back, so a phone in a tunnel or a lift is given the full grace period again.
 *  - Drops caused by the phone changing networks do not count towards "keeps dropping" (they are not the relay's fault).
 *  - After an attempt, [switched] imposes a back-off, doubling after failures, so an outage of the whole area does not turn
 *    into a loop of attempts.
 */
class ConnectionSupervisor(private val cfg: SupervisorConfig = SupervisorConfig()) {
    private var serverId: String? = null
    private var downSince: Long? = null
    private val drops = ArrayDeque<Long>()
    private var notBefore = 0L
    private var failedAttempts = 0
    private var engineStopped = false

    val supervising: String? get() = serverId
    val isDown: Boolean get() = downSince != null

    /** The tunnel to [id] is up (first connection or a recovery). A different relay starts with a clean slate. */
    fun up(id: String, now: Long) {
        if (serverId != id) {
            drops.clear()
            failedAttempts = 0
            notBefore = 0
        }
        serverId = id
        downSince = null
        engineStopped = false
    }

    /**
     * The supervised tunnel went down at [at]. Repeated calls while it is already down are ignored. [count] false: the tunnel
     * is merely not up yet (a relay restarted in the background), which is not a drop.
     */
    fun down(reason: DropReason, at: Long, count: Boolean = true) {
        if (serverId == null || downSince != null) return
        downSince = at
        if (count && reason.countsAgainstRelay) drops.addLast(at)
    }

    /** The engine stopped altogether: nothing will reconnect by itself, so the next [check] switches (subject to back-off and network). */
    fun engineStopped(now: Long) {
        if (serverId == null) return
        if (downSince == null) downSince = now
        engineStopped = true
    }

    /** The session ended on purpose (user, app) or the engine stopped: stop supervising. */
    fun ended() {
        engineStopped = false
        serverId = null
        downSince = null
        drops.clear()
        failedAttempts = 0
        notBefore = 0
    }

    /** Call regularly (about once a second). Returns why to switch now, or null. */
    fun check(now: Long, networkAvailable: Boolean): SwitchReason? {
        if (serverId == null) return null
        while (drops.isNotEmpty() && now - drops.first() > cfg.flapWindowMs) drops.removeFirst()
        val since = downSince ?: return null
        if (!networkAvailable) {
            downSince = now // the grace period starts again once there is a network
            return null
        }
        if (now < notBefore) return null
        if (engineStopped) return SwitchReason.NOT_RECOVERING
        if (drops.size >= cfg.flapDrops) return SwitchReason.KEEPS_DROPPING
        if (now - since >= cfg.recoverWithinMs) return SwitchReason.NOT_RECOVERING
        return null
    }

    /** The caller acted on [check]. On success the new relay is reported through [up]; on failure the old one stays supervised. */
    fun switched(success: Boolean, now: Long) {
        drops.clear()
        if (success) {
            failedAttempts = 0
            notBefore = now + cfg.backoffMs
        } else {
            failedAttempts++
            val shift = min(failedAttempts - 1, 16)
            notBefore = now + min(cfg.maxBackoffMs, cfg.backoffMs shl shift)
            if (downSince != null) downSince = now
        }
    }
}
