package land.otter.reeler

import org.junit.Assert.*
import org.junit.Test

class ActionDiagnosticsTest {
    @Test fun failureDescribesStepAndActualReason(){
        assertEquals("Step 2 (Click 'Like'): Android rejected the click",
            ActionDiagnostics.step(1,ActionStep(StepKind.CLICK,"Like"),"Android rejected the click"))
        assertEquals("Step 1 (Swipe): Android cancelled the gesture",
            ActionDiagnostics.step(0,ActionStep(StepKind.SWIPE),"Android cancelled the gesture"))
        assertEquals("Step 1 (Key 66): Android operation failed",
            ActionDiagnostics.step(0,ActionStep(StepKind.KEY),"Android operation failed"))
        assertEquals("Selected app is not foreground",ActionDiagnostics.surfaceReason(Surface.OTHER))
    }
    @Test fun onlySustainedRecoveryProducesOneNotice(){
        val notice=RecoveryNotice()
        assertFalse(notice.failed(100))
        assertFalse(notice.failed(5099))
        assertTrue(notice.failed(5100))
        assertFalse(notice.failed(50000))
        notice.reset()
        assertFalse(notice.failed(60000))
        notice.reset()
        assertFalse(notice.failed(100000,true))
        assertFalse(notice.failed(110000))
    }
}
