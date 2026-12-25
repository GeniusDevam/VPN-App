package io.github.geniusdevam.vpnapp.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ConnectionSupervisorTest {
    private val cfg = SupervisorConfig(recoverWithinMs = 20_000, flapDrops = 3, flapWindowMs = 600_000, backoffMs = 60_000, maxBackoffMs = 600_000)

    @Test fun `a short drop that recovers never switches`() {
        val s = ConnectionSupervisor(cfg)
        s.up("a", 0)
        s.down(DropReason.KEEPALIVE_TIMEOUT, 1_000)
        assertNull(s.check(10_000, true))
        s.up("a", 12_000)
        assertNull(s.check(40_000, true))
    }

    @Test fun `a drop that does not recover switches after the grace period`() {
        val s = ConnectionSupervisor(cfg)
        s.up("a", 0)
        s.down(DropReason.CONNECTION_RESET, 1_000)
        assertNull(s.check(20_999, true))
        assertEquals(SwitchReason.NOT_RECOVERING, s.check(21_000, true))
    }

    @Test fun `without a network nothing is decided and the grace period restarts`() {
        val s = ConnectionSupervisor(cfg)
        s.up("a", 0)
        s.down(DropReason.NO_NETWORK, 1_000)
        assertNull(s.check(60_000, false))
        assertNull(s.check(70_000, true)) // network back at 60 s: grace runs to 80 s
        assertEquals(SwitchReason.NOT_RECOVERING, s.check(80_000, true))
    }

    @Test fun `the third drop in the window switches at once, a working tunnel is never interrupted`() {
        val s = ConnectionSupervisor(cfg)
        s.up("a", 0)
        s.down(DropReason.KEEPALIVE_TIMEOUT, 10_000); s.up("a", 13_000)
        s.down(DropReason.CONNECTION_RESET, 100_000); s.up("a", 103_000)
        assertNull(s.check(150_000, true)) // up: nothing to do even after two drops
        s.down(DropReason.KEEPALIVE_TIMEOUT, 200_000)
        assertEquals(SwitchReason.KEEPS_DROPPING, s.check(200_500, true))
    }

    @Test fun `old drops leave the window and network changes do not count`() {
        val s = ConnectionSupervisor(cfg)
        s.up("a", 0)
        s.down(DropReason.KEEPALIVE_TIMEOUT, 0); s.up("a", 2_000)
        s.down(DropReason.NETWORK_CHANGE, 50_000); s.up("a", 52_000)
        s.down(DropReason.NETWORK_CHANGE, 60_000); s.up("a", 62_000)
        s.down(DropReason.KEEPALIVE_TIMEOUT, 700_000) // the first drop is now outside the 10-minute window
        assertNull(s.check(700_500, true))
    }

    @Test fun `failed switches back off, doubling, and the old relay stays supervised`() {
        val s = ConnectionSupervisor(cfg)
        s.up("a", 0)
        s.down(DropReason.CONNECTION_RESET, 0)
        assertEquals(SwitchReason.NOT_RECOVERING, s.check(20_000, true))
        s.switched(false, 25_000)
        assertNull(s.check(84_999, true))
        assertEquals(SwitchReason.NOT_RECOVERING, s.check(85_000, true))
        s.switched(false, 85_000)
        assertNull(s.check(204_999, true)) // 120 s back-off after the second failure
        assertEquals(SwitchReason.NOT_RECOVERING, s.check(205_000, true))
    }

    @Test fun `ending the session stops supervision, a new relay starts clean`() {
        val s = ConnectionSupervisor(cfg)
        s.up("a", 0)
        s.down(DropReason.CONNECTION_RESET, 0)
        s.ended()
        assertNull(s.check(100_000, true))
        s.up("b", 100_000)
        s.down(DropReason.KEEPALIVE_TIMEOUT, 101_000)
        assertNull(s.check(110_000, true))
    }

    @Test fun `drop tracking in the ledger decays and feeds the ranking penalty`() {
        var now = 0L
        val l = ServerLedger { now }
        l.tunnelDropped("a", "net", DropReason.KEEPALIVE_TIMEOUT)
        l.tunnelDropped("a", "net", DropReason.CONNECTION_RESET)
        l.tunnelDropped("a", "net", DropReason.NETWORK_CHANGE) // not the relay's fault: ignored
        assertEquals(2, l.record("a")!!.drops)
        assertEquals(50.0, l.stabilityPenaltyMs("a"), 0.01)
        now = ServerLedger.DROP_HALF_LIFE_MS
        assertEquals(25.0, l.stabilityPenaltyMs("a"), 0.01)
        repeat(10) { l.tunnelDropped("a", "net", DropReason.KEEPALIVE_TIMEOUT) }
        assertEquals(ServerLedger.MAX_STABILITY_PENALTY_MS, l.stabilityPenaltyMs("a"), 0.01)
        // survives a save/load round trip
        val back = ServerLedger { now }.also { it.restore(Codec.ledgerFromJson(Codec.ledgerToJson(l.snapshot()))) }
        assertEquals(12, back.record("a")!!.drops)
        assertEquals(l.stabilityPenaltyMs("a"), back.stabilityPenaltyMs("a"), 0.01)
    }

    @Test fun `an engine that stopped switches at once, a background restart is not a drop`() {
        val s = ConnectionSupervisor(cfg)
        s.up("a", 0)
        s.engineStopped(5_000)
        assertEquals(SwitchReason.NOT_RECOVERING, s.check(5_000, true))
        s.switched(false, 6_000)
        s.up("a", 7_000) // the old relay was restarted in the background...
        s.down(DropReason.OTHER, 7_000, count = false) // ...and is not up yet
        assertNull(s.check(60_000, true)) // back-off after the failed switch
        assertEquals(SwitchReason.NOT_RECOVERING, s.check(66_000, true))
    }

    @Test fun `seven-day blocks from AUTH_FAILED are lifted on load, user blocks are kept`() {
        val now = 10L * 24 * 3_600_000
        val l = ServerLedger { now }
        l.connectFailed("refused", "fp", FailureKind.AUTH, 5)
        l.recordFailure("refused", hard = true) // what 1.0.0 did for AUTH_FAILED
        l.blockLong("reported") // the user's "Report & avoid"
        val back = ServerLedger { now }.also { it.restore(Codec.ledgerFromJson(Codec.ledgerToJson(l.snapshot()))) }
        kotlin.test.assertFalse(back.isBlocked("refused"))
        kotlin.test.assertTrue(back.isBlocked("reported"))
        // from now on an AUTH failure is soft: one does not block, two in a row block for 30 minutes only
        back.recordFailure("refused", FailureKind.AUTH.hard)
        kotlin.test.assertFalse(back.isBlocked("refused"))
        back.recordFailure("refused", FailureKind.AUTH.hard)
        kotlin.test.assertTrue(back.isBlocked("refused"))
        kotlin.test.assertTrue(back.record("refused")!!.blockedUntilMs - now <= ServerLedger.SOFT_BLOCK_MS)
    }
}
