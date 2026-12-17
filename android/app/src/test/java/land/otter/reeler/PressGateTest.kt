package land.otter.reeler

import org.junit.Assert.*
import org.junit.Test

class PressGateTest {
    @Test fun rapidDistinctPressesAreQueuedInOrderWithoutDispatchCooldown(){
        val gate=PressGate()
        assertTrue(gate.offer(Control.NEXT,1000))
        assertEquals(Control.NEXT,gate.take(1000)?.control)
        assertTrue(gate.offer(Control.LIKE,1010))
        assertTrue(gate.offer(Control.NEXT,1070))
        assertTrue(gate.offer(Control.PREVIOUS,1080))
        assertEquals(3,gate.size)
        assertEquals(listOf(Control.LIKE,Control.NEXT,Control.PREVIOUS),(1..3).map{gate.take(1300)?.control})
        assertNull(gate.take(1301))
    }
    @Test fun bounceAndQueueOverflowAreBounded(){
        val gate=PressGate()
        assertTrue(gate.offer(Control.NEXT,1000))
        assertFalse(gate.offer(Control.NEXT,1020))
        repeat(3){assertTrue(gate.offer(Control.NEXT,1100L+it*100))}
        assertFalse(gate.offer(Control.LIKE,1400))
        assertEquals(4,gate.size)
        assertEquals(2L,gate.rejected)
    }
    @Test fun wakeRequestSurvivesButOrdinaryQueuedPressesExpire(){
        val gate=PressGate()
        assertTrue(gate.offer(Control.NEXT,1000,preparing=true))
        assertTrue(gate.offer(Control.LIKE,1200,preparing=true))
        assertTrue(gate.expire(25000))
        assertEquals(1L,gate.expired)
        assertEquals(Control.NEXT,gate.take(60000)?.control)
        assertNull(gate.take(60001))
        assertTrue(gate.offer(Control.LIKE,61000,preparing=true))
        assertTrue(gate.expire(121000))
        assertNull(gate.take(121001))
    }
    @Test fun preflightRestoresOriginalRequestAheadOfNewerInputs(){
        val gate=PressGate()
        assertTrue(gate.offer(Control.NEXT,1000))
        val first=gate.take(1200)!!
        assertTrue(gate.offer(Control.LIKE,1250))
        assertTrue(gate.restore(first,1300))
        assertFalse(gate.restore(first,1301))
        assertEquals(Control.NEXT,gate.take(1400)?.control)
        assertEquals(Control.LIKE,gate.take(1401)?.control)
        assertFalse(gate.restore(first,4000))
    }
    @Test fun staleActionsAndMaintenanceCannotReplay(){
        val gate=PressGate()
        assertTrue(gate.offer(Control.LIKE,1000))
        assertTrue(gate.expire(4000))
        assertNull(gate.take(4001))
        assertTrue(gate.offer(Control.NEXT,5000))
        gate.reset()
        assertNull(gate.take(5001))
        assertTrue(gate.offer(Control.PREVIOUS,5100))
        assertNull(gate.take(8100))
    }
}
