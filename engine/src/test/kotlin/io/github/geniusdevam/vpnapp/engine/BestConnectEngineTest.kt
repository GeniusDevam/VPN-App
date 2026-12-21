package io.github.geniusdevam.vpnapp.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest

class BestConnectEngineTest {
    private fun TestScope.clock() = Clock { testScheduler.currentTime }

    private val rtt = { s: Server -> 20.0 + s.id.drop(1).toInt() }

    @Test fun picksHighestThroughputNotLowestLatency() = runTest {
        val servers = (1..8).map { srv("s$it", "JP") }
        // s1 has the lowest latency but s5 is by far the fastest.
        val down = mapOf("s1" to 40.0, "s2" to 60.0, "s3" to 55.0, "s4" to 70.0, "s5" to 300.0, "s6" to 80.0, "s7" to 50.0, "s8" to 45.0)
        val tunnel = FakeTunnel()
        val tester = FakeTester { tp(down.getValue(it.id)) }
        val e = BestConnectEngine(FakeCatalog(servers), FakeProber(rtt), tunnel, tester, clock = clock())
        val out = e.run(Scope.Any)
        assertIs<BestOutcome.Connected>(out)
        assertEquals("s5", out.report.winner.id)
        assertEquals("s5", tunnel.currentServerId)
    }

    @Test fun stopsEarlyWhenLaterCandidatesKeepLosing() = runTest {
        val servers = (1..12).map { srv("s$it", "JP") }
        val down = servers.associate { it.id to if (it.id == "s1") 500.0 else 50.0 }
        val tester = FakeTester { tp(down.getValue(it.id)) }
        val e = BestConnectEngine(FakeCatalog(servers), FakeProber(rtt), FakeTunnel(), tester, clock = clock())
        val out = e.run(Scope.Any)
        assertIs<BestOutcome.Connected>(out)
        assertEquals("s1", out.report.winner.id)
        assertTrue(out.report.testedCount < 10, "tested ${out.report.testedCount}")
    }

    @Test fun honoursCountryScope() = runTest {
        val servers = (1..6).map { srv("s$it", if (it <= 3) "JP" else "KR") }
        val tunnel = FakeTunnel()
        val tester = FakeTester { tp(if (it.countryCode == "JP") 1000.0 else 100.0) }
        val e = BestConnectEngine(FakeCatalog(servers), FakeProber(rtt), tunnel, tester, clock = clock())
        val out = e.run(Scope.Country("KR"))
        assertIs<BestOutcome.Connected>(out)
        assertEquals("KR", out.report.winner.countryCode)
        assertTrue(tunnel.connectLog.all { it in setOf("s4", "s5", "s6") })
    }

    @Test fun respectsRunDataCap() = runTest {
        val servers = (1..10).map { srv("s$it") }
        val tester = FakeTester { tp(100.0 + it.id.drop(1).toInt(), bytes = 40_000_000) }
        val cfg = BestConfig(runCapBytes = 100_000_000, perCandidateBytes = 50_000_000)
        val e = BestConnectEngine(FakeCatalog(servers), FakeProber(rtt), FakeTunnel(), tester, clock = clock(), cfg = cfg)
        val out = e.run(Scope.Any)
        assertIs<BestOutcome.Connected>(out)
        assertTrue(out.report.bytesUsed <= 120_000_000, "used ${out.report.bytesUsed}")
        assertTrue(tester.runs.size <= 4)
    }

    @Test fun finishNowConnectsToCurrentLeader() = runTest {
        val servers = (1..10).map { srv("s$it") }
        val tester = FakeTester { tp(if (it.id == "s2") 400.0 else 100.0) }
        val control = BestControl()
        val tunnel = FakeTunnel()
        val e = BestConnectEngine(FakeCatalog(servers), FakeProber(rtt), tunnel, tester, clock = clock())
        var result: BestOutcome? = null
        val events = ArrayList<EngineEvent>()
        val job = launch {
            result = e.run(Scope.Any, control = control) {
                events.add(it)
                if (it is EngineEvent.Leaderboard && it.tested >= 2) control.finishNow()
            }
        }
        job.join()
        val out = result
        assertIs<BestOutcome.Connected>(out)
        assertTrue(out.report.testedCount <= 3)
        assertNotNull(tunnel.currentServerId)
    }

    @Test fun cancelStopsAndAbortsTunnelAttempt() = runTest {
        val servers = (1..10).map { srv("s$it") }
        val tunnel = FakeTunnel()
        val e = BestConnectEngine(FakeCatalog(servers), FakeProber(rtt), tunnel, FakeTester { tp(100.0) }, clock = clock())
        val job = launch { e.run(Scope.Any) }
        advanceTimeBy(10_000)
        job.cancel(CancellationException("user cancelled"))
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(1, tunnel.aborted)
    }

    @Test fun usesLowestLatencyIfNoSpeedTestCanRun() = runTest {
        val servers = (1..5).map { srv("s$it") }
        val e = BestConnectEngine(FakeCatalog(servers), FakeProber(rtt), FakeTunnel(), FakeTester { null }, clock = clock())
        val out = e.run(Scope.Any)
        assertIs<BestOutcome.Connected>(out)
        assertEquals("s1", out.report.winner.id)
    }

    @Test fun scoringProfilesWeightLatencyDifferently() {
        val a = Composite.Sample(srv("a"), LatencyStats(20.0, 1.0, 0.0, 5, ProbeMethod.NONE), listOf(tp(200.0, loaded = 300.0, idle = 30.0)), null)
        val b = Composite.Sample(srv("b"), LatencyStats(20.0, 1.0, 0.0, 5, ProbeMethod.NONE), listOf(tp(120.0, loaded = 40.0, idle = 25.0)), null)
        assertEquals("a", Composite.score(listOf(a, b), OptimizeFor.DOWNLOAD).first().server.id)
        assertEquals("b", Composite.score(listOf(a, b), OptimizeFor.LOW_LATENCY).first().server.id)
    }

    /** A tester that never finishes for [stuck] (models an upload write blocked on a stalled tunnel). */
    private class StuckTester(private val stuck: Set<String>, private val stats: (Server) -> ThroughputStats) : ThroughputTester {
        val cancelled = ArrayList<String>()
        override suspend fun run(server: Server, limits: TestLimits): ThroughputStats? {
            if (server.id in stuck) {
                try { kotlinx.coroutines.awaitCancellation() } finally { cancelled.add(server.id) }
            }
            kotlinx.coroutines.delay(5_000)
            return stats(server)
        }
    }

    @Test fun aStuckSpeedTestCannotHoldUpTheRun() = runTest {
        val servers = (1..8).map { srv("s$it", "JP") }
        val tester = StuckTester(setOf("s1", "s3")) { tp(50.0 + it.id.drop(1).toInt()) }
        val e = BestConnectEngine(FakeCatalog(servers), FakeProber(rtt), FakeTunnel(), tester, clock = clock(), cfg = BestConfig(testDeadlineMs = 45_000))
        val t0 = testScheduler.currentTime
        val out = e.run(Scope.Any)
        assertIs<BestOutcome.Connected>(out)
        assertTrue(out.report.winner.id !in setOf("s1", "s3"))
        assertEquals(listOf("s1", "s3"), tester.cancelled) // both stuck tests were abandoned, not waited for
        assertTrue(testScheduler.currentTime - t0 < 10 * 60_000, "run took ${testScheduler.currentTime - t0} ms")
    }

    /**
     * Real blocking I/O ignores coroutine cancellation (a write on a stalled tunnel that closing the connection did not interrupt).
     * The deadline and "connect to the leader now" must not wait for such a test (CI build 48 and run 70: Android TV, 25 minutes).
     * Before the test ran detached, this hung until the latch was released.
     */
    @Test fun aSpeedTestThatIgnoresCancellationIsNotWaitedFor() = runTest {
        val release = java.util.concurrent.CountDownLatch(1)
        val tester = object : ThroughputTester {
            override suspend fun run(server: Server, limits: TestLimits): ThroughputStats? =
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { release.await(); tp(10.0) }
        }
        try {
            val t0 = testScheduler.currentTime
            kotlin.test.assertNull(boundedSpeedTest(tester, srv("x", "JP"), TestLimits(1L shl 20), deadlineMs = 45_000))
            assertEquals(45_000L, testScheduler.currentTime - t0)
            var stop = false
            val t1 = testScheduler.currentTime
            val r = backgroundScope.async { boundedSpeedTest(tester, srv("y", "JP"), TestLimits(1L shl 20), 45_000) { stop } }
            advanceTimeBy(1_000)
            stop = true
            kotlin.test.assertNull(r.await())
            assertTrue(testScheduler.currentTime - t1 < 2_000, "stopping early took ${testScheduler.currentTime - t1} ms")
        } finally {
            release.countDown()
        }
    }

    @Test fun finishNowInterruptsARunningSpeedTest() = runTest {
        val servers = (1..8).map { srv("s$it", "JP") }
        val tester = StuckTester(setOf("s2")) { tp(100.0) }
        val control = BestControl()
        val e = BestConnectEngine(FakeCatalog(servers), FakeProber(rtt), FakeTunnel(), tester, clock = clock(), cfg = BestConfig(testDeadlineMs = 600_000))
        var out: BestOutcome? = null
        val job = launch { out = e.run(Scope.Any, control = control) }
        // run until the engine is stuck in s2's test, then ask for the leader
        while (!tester.cancelled.contains("s2") && testScheduler.currentTime < 120_000 && out == null) {
            advanceTimeBy(1_000)
            if (testScheduler.currentTime > 30_000) control.finishNow()
        }
        job.join()
        val o = out
        assertIs<BestOutcome.Connected>(o)
        assertEquals(BestClaim.EARLY_FINISH, o.report.claim)
        assertTrue(testScheduler.currentTime < 120_000, "finish-now took until ${testScheduler.currentTime} ms")
    }

    @Test fun recentDropsLowerAServersBestConnectScore() {
        val a = srv("a"); val b = srv("b")
        val lat = LatencyStats(30.0, 1.0, 0.0, 4, ProbeMethod.OPENVPN_UDP_RESET)
        val samples = listOf(Composite.Sample(a, lat, listOf(tp(100.0)), "AES-128-CBC"), Composite.Sample(b, lat, listOf(tp(90.0)), "AES-128-CBC"))
        assertEquals("a", Composite.score(samples, OptimizeFor.BALANCED).first().server.id)
        val flappy = Composite.score(samples, OptimizeFor.BALANCED) { id -> if (id == "a") 100.0 else 0.0 }
        assertEquals("b", flappy.first().server.id)
    }
}
