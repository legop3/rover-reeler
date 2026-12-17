package land.otter.reeler

import org.junit.Assert.*
import org.junit.Test

class PressGateTest {
    @Test fun rapidPressesDoNotAccumulateBehindSlowGesture(){
        val gate=PressGate()
        assertTrue(gate.offer(Control.NEXT,1000))
        assertEquals(Control.NEXT,gate.take(1000)?.control)
        assertTrue(gate.offer(Control.NEXT,1070))
        assertFalse(gate.offer(Control.LIKE,1090))
        assertFalse(gate.offer(Control.PREVIOUS,1100))
        assertEquals(1,gate.size)
        assertNull(gate.take(1300))
        assertEquals(1L,gate.expired)
        assertTrue(gate.offer(Control.LIKE,1310))
        assertEquals(Control.LIKE,gate.take(1310)?.control)
    }
    @Test fun recentDistinctEdgeCanFollowGestureWithoutCooldown(){
        val gate=PressGate()
        assertTrue(gate.offer(Control.NEXT,1000))
        assertNotNull(gate.take(1000))
        assertFalse(gate.offer(Control.NEXT,1020))
        assertTrue(gate.offer(Control.LIKE,1030))
        assertEquals(Control.LIKE,gate.take(1150)?.control)
        assertTrue(gate.offer(Control.NEXT,1160))
        assertNotNull(gate.take(1160))
    }
    @Test fun wakeRequestSurvivesAndExtraPressesDoNotReplay(){
        val gate=PressGate()
        assertTrue(gate.offer(Control.NEXT,1000,preparing=true))
        assertFalse(gate.offer(Control.LIKE,1200,preparing=true))
        assertFalse(gate.expire(25000))
        assertEquals(Control.NEXT,gate.take(60000)?.control)
        assertNull(gate.take(60001))
        assertTrue(gate.offer(Control.LIKE,61000,preparing=true))
        assertTrue(gate.expire(121000))
        assertNull(gate.take(121001))
    }
    @Test fun preflightRestoresOnlyOriginalUnexpiredUnstartedEdge(){
        val gate=PressGate()
        assertTrue(gate.offer(Control.NEXT,1000))
        val first=gate.take(1020)!!
        assertTrue(gate.restore(first,1050))
        assertFalse(gate.restore(first,1060))
        assertEquals(Control.NEXT,gate.take(1100)?.control)
        assertTrue(gate.offer(Control.LIKE,1110))
        assertFalse(gate.restore(first,1120))
        gate.reset()
        assertFalse(gate.restore(first,1180))
    }
    @Test fun maintenanceCancelsPendingAndExpiredEdgesCannotReplay(){
        val gate=PressGate()
        assertTrue(gate.offer(Control.LIKE,1000))
        assertTrue(gate.expire(1180))
        assertNull(gate.take(1181))
        assertTrue(gate.offer(Control.NEXT,5000))
        gate.reset()
        assertNull(gate.take(5001))
    }
    @Test fun singleSwipeIsFastWithoutChangingStoredMappingOrSequences(){
        val slow=ActionStep(StepKind.SWIPE,duration=1200)
        val quick=ActionStep(StepKind.SWIPE,duration=70)
        assertEquals(140,ActionStep.interactive(listOf(slow)).single().duration)
        assertEquals(1200,slow.duration)
        assertEquals(listOf(quick),ActionStep.interactive(listOf(quick)))
        val sequence=listOf(slow,ActionStep(StepKind.WAIT,duration=500))
        assertEquals(sequence,ActionStep.interactive(sequence))
    }
}
