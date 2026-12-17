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
