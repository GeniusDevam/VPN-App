package io.github.geniusdevam.vpnapp.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/** Longest one speed test may take, everything included. A normal test takes 10-15 s (download up to 6 s, upload up to 3 s, setup). */
const val SPEED_TEST_DEADLINE_MS = 45_000L

/**
 * Runs one speed test with a hard deadline, and stops it early when [stopEarly] turns true ("connect to the leader now").
 * A test that times out or is stopped counts as "no result" (null), so a relay that stalls mid-test simply loses its turn instead
 * of holding up the whole run (seen in CI: a Best Connect run on Android TV sat 25 minutes in one test).
 *
 * The test runs outside the caller's scope and is never waited for once it is cancelled. Cancelling asks the tester to stop (it
 * closes its connections), but blocking network I/O can ignore that. Until 13 December 2026 the test was a child of the caller,
 * whose scope waited for it to finish. The Android TV image showed the result: a test that ignored the cancel held up the deadline,
 * "Connect to the leader now" and even Cancel for 25 minutes (CI build 48 and run 70). Now the caller moves on at once, and a stuck
 * test finishes by itself in the background when its network call finally fails.
 */
suspend fun boundedSpeedTest(
    tester: ThroughputTester,
    server: Server,
    limits: TestLimits,
    deadlineMs: Long = SPEED_TEST_DEADLINE_MS,
    stopEarly: () -> Boolean = { false },
): ThroughputStats? {
    // Same dispatcher as the caller (so tests keep virtual time), but not its child: nothing waits for it.
    val detached = CoroutineScope(currentCoroutineContext().minusKey(Job) + SupervisorJob())
    val test = detached.async { tester.run(server, limits) }
    val stopped = CompletableDeferred<Unit>()
    try {
        return coroutineScope {
            val watcher = launch {
                while (isActive) {
                    if (stopEarly()) { stopped.complete(Unit); test.cancel(); break }
                    delay(250)
                }
            }
            try {
                // Whichever comes first: the result, a stop request, or the deadline. Waiting on the test alone would wait for a
                // stuck test to actually end, even after it was cancelled.
                withTimeoutOrNull(deadlineMs) {
                    select<ThroughputStats?> {
                        test.onAwait { it }
                        stopped.onAwait { null }
                    }
                }
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive() // the caller was cancelled: propagate
                null // the test was stopped early
            } finally {
                watcher.cancel()
            }
        }
    } finally {
        test.cancel() // ask it to stop; deliberately not joined
    }
}
