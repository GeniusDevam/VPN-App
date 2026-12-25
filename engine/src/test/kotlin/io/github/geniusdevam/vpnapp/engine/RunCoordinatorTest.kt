package io.github.geniusdevam.vpnapp.engine

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/** Mirrors Session: a run connects, and on cancellation restores the previous server only if the coordinator allows. */
class RunCoordinatorTest {
    private class Recorder : TunnelController {
        override var currentServerId: String? = null
        val events = ArrayList<String>()
        private var now: () -> Long = { 0 }
        fun clock(f: () -> Long) { now = f }
        override suspend fun connect(server: Server, timeoutMs: Long): ConnectResult {
            events.add("connect:${server.id}@${now()}")
            delay(2_000)
            currentServerId = server.id
            events.add("connected:${server.id}@${now()}")
            return ConnectResult.connected("AES-256-GCM")
        }
        override suspend fun abort() { events.add("abort") }
        override suspend fun disconnect() { events.add("disconnect@${now()}"); currentServerId = null }
    }

    private fun TestScope.setup(): Triple<RunCoordinator, Recorder, CoroutineScope> {
        val rec = Recorder().also { r -> r.clock { testScheduler.currentTime } }
        val sc = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        return Triple(RunCoordinator(sc, rec), rec, sc)
    }

    private val prev = srv("prev")
    private val next = srv("next")

    /** The Session run body: connect `next`, restore `prev` on cancellation only if allowed. */
    private fun body(rec: Recorder, previous: Server?): suspend (RunCoordinator.Handle) -> Unit = { h ->
        try {
            rec.connect(next, 10_000)
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                rec.abort()
                if (h.mayRestore() && previous != null) rec.connect(previous, 10_000)
            }
            throw e
        }
    }

    @Test fun cancelRestoresPreviousConnection() = runTest {
        val (c, rec, _) = setup()
        rec.currentServerId = "prev"
        c.start(body(rec, prev)); advanceTimeBy(500)
        c.cancel(); advanceTimeBy(10_000)
        assertEquals("prev", rec.currentServerId)
        assertTrue(rec.events.any { it.startsWith("connect:prev") })
    }

    @Test fun explicitDisconnectCannotBeUndoneByTheCancelledRunsCleanup() = runTest {
        val (c, rec, _) = setup()
        rec.currentServerId = "prev"
        c.start(body(rec, prev)); advanceTimeBy(500)
        c.disconnect(); advanceTimeBy(30_000)
        assertNull(rec.currentServerId, "events=${rec.events}")
        assertFalse(rec.events.any { it.startsWith("connect:prev") }, "previous was restored after disconnect: ${rec.events}")
        assertEquals("disconnect", rec.events.last().substringBefore('@'))
    }

    @Test fun disconnectDuringTheRestoreItselfStillWins() = runTest {
        val (c, rec, _) = setup()
        rec.currentServerId = "prev"
        c.start(body(rec, prev)); advanceTimeBy(500)
        c.cancel(); advanceTimeBy(1_000) // cleanup is now connecting `prev`
        c.disconnect(); advanceTimeBy(30_000)
        assertNull(rec.currentServerId, "events=${rec.events}")
        assertEquals("disconnect", rec.events.last().substringBefore('@'))
    }

    @Test fun repeatedDisconnectsQueueAndEndDisconnected() = runTest {
        val (c, rec, _) = setup()
        c.start(body(rec, prev)); advanceTimeBy(100)
        c.disconnect(); c.disconnect(); c.disconnect(); advanceTimeBy(30_000)
        assertNull(rec.currentServerId)
        assertFalse(c.isRunning)
    }

    @Test fun startAfterDisconnectRunsAfterItAndSeesRealState() = runTest {
        val (c, rec, _) = setup()
        rec.currentServerId = "prev"
        var sawAtStart: String? = "unset"
        c.disconnect()
        c.start { sawAtStart = rec.currentServerId; rec.connect(next, 1000) }
        advanceTimeBy(30_000)
        assertNull(sawAtStart, "run body must observe the completed disconnect")
        assertEquals("next", rec.currentServerId)
    }

    @Test fun onlyOneRunAtATime() = runTest {
        val (c, rec, _) = setup()
        assertTrue(c.start(body(rec, null)))
        assertFalse(c.start(body(rec, null)))
        advanceTimeBy(10_000)
        assertTrue(c.start(body(rec, null)))
    }

    /**
     * The UI shows a run through onAccepted. A refused start (an automatic switch racing a tap) must not touch it, and an accepted
     * one shows its run before its body starts, so the body's own "run ended" always comes last.
     */
    @Test fun onAcceptedRunsOnlyForTheAcceptedRunAndBeforeItsBody() = runTest {
        val (c, rec, _) = setup()
        val shown = ArrayList<String>()
        assertTrue(c.start({ shown.add("tap") }) { shown.add("tap body"); rec.connect(next, 10_000); shown.add("tap ended") })
        assertFalse(c.start({ shown.add("switch") }) { shown.add("switch body") })
        advanceTimeBy(10_000)
        assertEquals(listOf("tap", "tap body", "tap ended"), shown)
        assertTrue(c.start({ shown.add("switch") }) { shown.add("switch body") })
        advanceTimeBy(1_000)
        assertEquals(listOf("tap", "tap body", "tap ended", "switch", "switch body"), shown)
    }

    /**
     * Connect tapped right after Disconnect. The run waits for the disconnect; when that finished, its "show as disconnected" step used
     * to wipe the waiting run off the screen, which then connected (or speed-tested for minutes) unseen and without its service.
     */
    @Test fun aFinishingDisconnectDoesNotHideTheRunStartedAfterIt() = runTest {
        val (c, rec, _) = setup()
        rec.currentServerId = "prev"
        var shown: String? = null
        c.disconnect { shown = null }
        assertTrue(c.start({ shown = "run" }) { rec.connect(next, 10_000) })
        advanceTimeBy(1_000) // the disconnect is done, the run is connecting
        assertEquals("run", shown)
    }

    /** Cancelled while it still waits for the disconnect, the run's body never starts; the run must leave the screen all the same. */
    @Test fun aRunCancelledBeforeItsBodyStartsStillEnds() = runTest {
        val (c, rec, _) = setup()
        var shown: String? = null
        var bodyRan = false
        c.disconnect { shown = null }
        c.start({ shown = "run" }, { shown = null }) { bodyRan = true; rec.connect(next, 10_000) }
        c.cancel(); advanceTimeBy(1_000)
        assertFalse(bodyRan)
        assertNull(shown)
        assertFalse(c.isRunning)
    }

    /** onEnded comes once, after the clean-up, and not at all when a newer command owns the screen. */
    @Test fun onEndedComesAfterTheCleanUpAndOnlyForTheLatestCommand() = runTest {
        val (c, rec, _) = setup()
        rec.currentServerId = "prev"
        val log = ArrayList<String>()
        c.start({ log.add("shown 1") }, { log.add("ended 1 at ${rec.currentServerId}") }, body(rec, prev)); advanceTimeBy(500)
        c.cancel(); advanceTimeBy(10_000)
        assertEquals(listOf("shown 1", "ended 1 at prev"), log)
        c.start({ log.add("shown 2") }, { log.add("ended 2") }, body(rec, prev)); advanceTimeBy(500)
        c.disconnect { log.add("disconnected") }
        assertTrue(c.start({ log.add("shown 3") }, { log.add("ended 3") }) { rec.connect(next, 10_000) })
        advanceTimeBy(30_000)
        assertEquals(listOf("shown 1", "ended 1 at prev", "shown 2", "shown 3", "ended 3"), log)
        assertEquals("next", rec.currentServerId)
    }

    @Test fun aDisconnectThatIsTheLastCommandUpdatesTheScreen() = runTest {
        val (c, rec, _) = setup()
        var shown: String? = "run"
        c.start(body(rec, prev)); advanceTimeBy(500)
        c.disconnect { shown = null }; advanceTimeBy(30_000)
        assertNull(shown)
    }

    /** After a cancel the run is still reconnecting the previous server. A second run beside it would fight over the one tunnel. */
    @Test fun noRunStartsWhileACancelledOneIsStillCleaningUp() = runTest {
        val (c, rec, _) = setup()
        rec.currentServerId = "prev"
        c.start(body(rec, prev)); advanceTimeBy(500)
        c.cancel(); advanceTimeBy(500) // now reconnecting `prev`
        assertTrue(c.isRunning)
        assertFalse(c.start(body(rec, null)), "a second run started during the clean-up: ${rec.events}")
        advanceTimeBy(10_000)
        assertFalse(c.isRunning)
        assertTrue(c.start(body(rec, null)))
    }

    /** Random command streams: after the last disconnect completes, nothing issued earlier may reconnect anything. */
    @Test fun randomInterleavingsNeverReconnectAfterADisconnect() {
        repeat(500) { seed ->
            val rnd = Random(seed)
            runTest {
                val (c, rec, _) = setup()
                if (rnd.nextBoolean()) rec.currentServerId = "prev"
                var lastDisconnectIssuedAt = -1L
                var runsStartedAfter = 0
                repeat(rnd.nextInt(1, 8)) {
                    when (rnd.nextInt(4)) {
                        0, 1 -> {
                            val t = testScheduler.currentTime
                            val started = c.start { h ->
                                if (t > lastDisconnectIssuedAt && lastDisconnectIssuedAt >= 0) runsStartedAfter++
                                body(rec, if (rnd.nextBoolean()) prev else null)(h)
                            }
                            if (started && t > lastDisconnectIssuedAt && lastDisconnectIssuedAt >= 0) Unit
                        }
                        2 -> c.cancel()
                        else -> { lastDisconnectIssuedAt = testScheduler.currentTime; c.disconnect() }
                    }
                    advanceTimeBy(rnd.nextLong(0, 3_000))
                }
                if (lastDisconnectIssuedAt < 0) { c.disconnect(); lastDisconnectIssuedAt = testScheduler.currentTime }
                val finalDisconnect = c.disconnect()
                advanceTimeBy(60_000)
                assertTrue(finalDisconnect.isCompleted, "seed $seed")
                assertNull(rec.currentServerId, "seed $seed: ${rec.events}")
                // Nothing connected after the final disconnect completed.
                val lastDisc = rec.events.indexOfLast { it.startsWith("disconnect") }
                assertTrue(rec.events.drop(lastDisc + 1).none { it.startsWith("connect") }, "seed $seed: ${rec.events}")
            }
        }
    }
}
