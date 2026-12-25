package io.github.geniusdevam.vpnapp.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Serialises the user's commands (connect runs, cancel, disconnect) so an older operation's cleanup can never
 * undo a newer decision.
 *
 * The bug this prevents: `disconnect()` cancelled the active run and, separately, started `tunnel.disconnect()`.
 * The cancelled run's cleanup ("restore the previous connection") runs under NonCancellable and could reconnect
 * the old server AFTER the user had asked to disconnect.
 *
 * Rules:
 *  - Every [start] and [disconnect] takes a new epoch. A run may restore the previous connection only while its
 *    own epoch is still current ([Handle.mayRestore]); a plain [cancel] does not change the epoch, so cancelling a
 *    connection attempt still brings back the previous connection, as before.
 *  - [disconnect] waits for the cancelled run (and its cleanup) to finish, then disconnects, as one job. Disconnects
 *    queue behind each other.
 *  - [start] waits for any pending disconnect and runs the new body afterwards, so the body sees the true state.
 *  - Only one run at a time: [start] returns false while a run (including its cleanup after a cancel) is still active, unless a
 *    disconnect was requested since: then the new run waits for it.
 *  - What the UI shows belongs to the latest command: the end of an older run or disconnect never touches it ([start], [disconnect]).
 */
class RunCoordinator(private val scope: CoroutineScope, private val tunnel: TunnelController) {
    private val lock = Any()
    private var epoch = 0L
    private var job: Job? = null
    private var jobEpoch = 0L // the epoch of [job]
    private var tail: Job? = null // the latest queued disconnect

    class Handle internal constructor(private val c: RunCoordinator, val epoch: Long) {
        /** True only while no explicit disconnect or newer run has superseded this one. */
        fun mayRestore(): Boolean = c.currentEpoch() == epoch
    }

    internal fun currentEpoch(): Long = synchronized(lock) { epoch }

    /** True while a run is active, including its cleanup after a cancel, and no disconnect has superseded it. */
    val isRunning: Boolean get() = synchronized(lock) { busy() }

    // Not Job.isActive: that turns false the moment a job is cancelled, while its cleanup may still be reconnecting the old server.
    private fun busy(): Boolean = job?.isCompleted == false && jobEpoch == epoch

    /**
     * Starts [body] unless a run is already active. [body] must call [Handle.mayRestore] before restoring anything.
     *
     * [onAccepted] runs only if this run is accepted, before [body] can start, and atomically with the decision: use it to show
     * the run (e.g. set the UI's "running" state). Setting that state before calling [start] let a refused start clear the state
     * of the run that won (an automatic server switch racing a tap), and setting it after could overwrite a run that already ended.
     */
    fun start(body: suspend (Handle) -> Unit): Boolean = start({}, {}, body)

    /**
     * As [start], running [onAccepted] (see above) when the run is accepted, and [onEnded] once it is over: finished, cancelled and
     * cleaned up, or cancelled before [body] even started (while it waited for a disconnect). [onEnded] is skipped if a newer command
     * has taken over, because the UI is that command's by then.
     */
    fun start(onAccepted: () -> Unit, onEnded: () -> Unit = {}, body: suspend (Handle) -> Unit): Boolean = synchronized(lock) {
        if (busy()) return false
        val h = Handle(this, ++epoch)
        val wait = tail
        onAccepted()
        val j = scope.launch {
            wait?.join() // a pending disconnect finishes first, so `body` reads the real state
            if (h.mayRestore()) body(h)
        }
        job = j
        jobEpoch = h.epoch
        j.invokeOnCompletion { synchronized(lock) { if (epoch == h.epoch) onEnded() } }
        true
    }

    /** User cancelled the current attempt. The previous connection (if any) is restored by the run's own cleanup. */
    fun cancel() {
        synchronized(lock) { job }?.cancel(CancellationException("cancelled by user"))
    }

    /**
     * Explicit disconnect. Nothing queued or running before this call can reconnect afterwards. Returns the job that completes when the
     * tunnel is down. [after] then updates the UI, unless a newer command (a connect tapped meanwhile) has taken over.
     */
    fun disconnect(after: () -> Unit = {}): Job = synchronized(lock) {
        val mine = ++epoch
        val older = job
        val previousTail = tail
        older?.cancel(CancellationException("disconnect requested"))
        val d = scope.launch {
            previousTail?.join()
            older?.join() // let the old run finish its cleanup; it is no longer allowed to restore
            tunnel.disconnect()
            synchronized(lock) { if (epoch == mine) after() }
        }
        tail = d
        d
    }
}
