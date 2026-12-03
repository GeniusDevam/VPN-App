package io.github.geniusdevam.vpnapp.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Longest one speed test may take, everything included. A normal test takes 10-15 s (download up to 6 s, upload up to 3 s, setup). */
const val SPEED_TEST_DEADLINE_MS = 45_000L

/**
 * Runs one speed test with a hard deadline, and stops it early when [stopEarly] turns true ("connect to the leader now").
 * A test that times out or is stopped counts as "no result" (null), so a relay that stalls mid-test simply loses its turn instead
 * of holding up the whole run (seen in CI: a Best Connect run on Android TV sat 25 minutes in one test). The tester must give up
 * promptly when cancelled; [ThroughputTester] implementations close their connections to guarantee that.
 */
suspend fun boundedSpeedTest(
    tester: ThroughputTester,
    server: Server,
    limits: TestLimits,
    deadlineMs: Long = SPEED_TEST_DEADLINE_MS,
    stopEarly: () -> Boolean = { false },
): ThroughputStats? = coroutineScope {
    val test = async { tester.run(server, limits) }
    val watcher = launch {
        while (isActive) {
            if (stopEarly()) { test.cancel(); break }
            delay(250)
        }
    }
    try {
        withTimeoutOrNull(deadlineMs) { test.await() }
    } catch (e: CancellationException) {
        currentCoroutineContext().ensureActive() // the caller was cancelled: propagate
        null // the test was stopped early
    } finally {
        watcher.cancel()
        test.cancel()
    }
}
