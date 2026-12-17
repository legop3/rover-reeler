package land.otter.reeler

import org.junit.Assert.*
import org.junit.Test

class DisplayCycleTest {
    @Test fun asleepPressIsWakeOnlyAndPreparationNeverQueuesActions(){
        val cycle=DisplayCycle();cycle.reset(1000,false,false)
        assertEquals(DisplayCycle.Input.WAKE,cycle.input(2000,2000,false,false))
        assertEquals(DisplayCycle.Phase.WAKING,cycle.phase)
        cycle.observe(2050,true)
        assertEquals(DisplayCycle.Input.WAIT,cycle.input(2100,2100,true,false))
        cycle.prepared(3000)
        assertEquals(DisplayCycle.Input.WAIT,cycle.input(3010,2990,true,false))
        assertEquals(DisplayCycle.Input.ACTION,cycle.input(3020,3020,true,false))
    }
    @Test fun remoteWakeAndRemoteActivityRenewIdleDeadline(){
        val cycle=DisplayCycle();cycle.reset(0,false,true);cycle.prepared(0)
        assertTrue(cycle.shouldSleep(10000,10000,true,false))
        cycle.sleeping();cycle.observe(10001,false)
        cycle.touch(20000);cycle.wake(20000);cycle.observe(20020,true)
        assertFalse(cycle.shouldSleep(20021,10000,true,false))
        cycle.prepared(20030)
        assertFalse(cycle.shouldSleep(40000,10000,true,true))
        cycle.touch(40000)
        assertFalse(cycle.shouldSleep(40001,10000,true,false))
        assertTrue(cycle.shouldSleep(50000,10000,true,false))
    }
    @Test fun recoveryDoesNotEnterMaintenanceOrAdmitStaleActions(){
        val cycle=DisplayCycle();cycle.reset(0,false,true)
        repeat(5){cycle.failed(1000L*it,true)}
        assertEquals(DisplayCycle.Phase.RECOVERING,cycle.phase)
        assertTrue(cycle.retryAt>4000)
        assertEquals(DisplayCycle.Input.WAIT,cycle.input(5000,5000,true,false))
        cycle.failed(6000,false);assertTrue(cycle.blocked)
        cycle.prepared(9000)
        assertEquals(DisplayCycle.Input.ACTION,cycle.input(9001,9001,true,false))
    }
    @Test fun screenPresentationFollowsRealLifecycleAndIdleDeadline(){
        val c=DisplayCycle();c.reset(0,false,true);c.prepared(0)
        assertNull(c.presentation(1000,15000,true,false,false))
        assertEquals("Sleeping in 8s",c.presentation(7000,15000,true,false,false)?.heading)
        assertEquals("Sleeping in 1s",c.presentation(14500,15000,true,false,false)?.heading)
        assertFalse(c.shouldSleep(14500,15000,true,false))
        assertNull(c.presentation(14500,15000,true,true,false))
        assertNull(c.presentation(14500,15000,true,false,true))
        c.touch(14500);assertNull(c.presentation(14501,15000,true,false,false))
        c.sleeping();assertEquals("Going to sleep",c.presentation(30000,15000,true,false,false)?.heading)
        c.observe(30001,false);assertNull(c.presentation(30001,15000,false,false,false))
        c.wake(31000);assertNull(c.presentation(31000,15000,false,false,false))
        c.observe(31001,true);assertEquals("Getting ready",c.presentation(31001,15000,true,false,false)?.heading)
        c.failed(31002,true);assertEquals("Restoring activity",c.presentation(31002,15000,true,false,false)?.heading)
        c.failed(31003,false);assertEquals("Activity needs attention",c.presentation(31003,15000,true,false,false)?.heading)
        c.prepared(31004);assertNull(c.presentation(31004,15000,true,false,false))
        c.reset(31005,true,true);assertNull(c.presentation(31005,15000,true,false,false))
    }
    @Test fun wakeDuringSleepIsNotLost(){
        val cycle=DisplayCycle();cycle.reset(0,false,true);cycle.prepared(0);cycle.sleeping()
        assertEquals(DisplayCycle.Input.WAKE,cycle.input(10000,10000,true,false))
        assertFalse(cycle.observe(10001,false));assertTrue(cycle.wantsWake)
        cycle.observe(10010,true)
        assertEquals(DisplayCycle.Phase.PREPARING,cycle.phase)
    }
}
