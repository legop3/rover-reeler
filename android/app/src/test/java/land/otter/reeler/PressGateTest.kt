package land.otter.reeler

import org.junit.Assert.*
import org.junit.Test

class PressGateTest {
    @Test fun onePendingPhysicalRequestSurvivesWakeAndIsConsumedOnce() {
        val gate = PressGate()
        assertTrue(gate.offer(Control.NEXT, 1000))
        assertFalse(gate.offer(Control.NEXT, 1050))
        assertFalse(gate.offer(Control.LIKE, 1200))
        assertEquals(Control.NEXT, gate.take(5000)?.control)
        assertNull(gate.take(5001))
        assertFalse(gate.offer(Control.LIKE, 5100))
        assertTrue(gate.offer(Control.PREVIOUS, 5500))
        assertEquals(Control.PREVIOUS, gate.take(5501)?.control)
    }
    @Test fun slowStartupKeepsFirstPressButNeverReplaysOrExtendsForever() {
        val gate=PressGate()
        assertTrue(gate.offer(Control.NEXT,1000))
        gate.allowPreparation(1100)
        assertFalse(gate.expire(25000))
        gate.allowPreparation(59000)
        assertEquals(Control.NEXT,gate.take(60000)?.control)
        assertNull(gate.take(60001))
        assertTrue(gate.offer(Control.LIKE,61000))
        gate.allowPreparation(62000)
        gate.allowPreparation(120000)
        assertTrue(gate.expire(121000))
        assertNull(gate.take(121001))
    }
    @Test fun preflightFailureCanRestoreOnlyTheOriginalUnstartedRequest() {
        val gate=PressGate()
        assertTrue(gate.offer(Control.NEXT,1000))
        val first=gate.take(1200)!!
        assertTrue(gate.restore(first,1300))
        assertEquals(Control.NEXT,gate.take(1400)?.control)
        assertTrue(gate.offer(Control.LIKE,1800))
        assertFalse(gate.restore(first,1900))
        gate.reset()
        assertFalse(gate.restore(first,22000))
    }
    @Test fun staleActionsAndMaintenanceCannotReplay() {
        val gate = PressGate()
        assertTrue(gate.offer(Control.LIKE, 1000))
        assertTrue(gate.expire(21000))
        assertNull(gate.take(22000))
        assertTrue(gate.offer(Control.NEXT, 23000))
        gate.reset()
        assertNull(gate.take(24000))
        assertTrue(gate.offer(Control.PREVIOUS, 25000))
        assertNull(gate.take(45000))
    }
}
