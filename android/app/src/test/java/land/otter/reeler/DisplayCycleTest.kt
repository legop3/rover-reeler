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
    @Test fun wakeDuringSleepIsNotLost(){
        val cycle=DisplayCycle();cycle.reset(0,false,true);cycle.prepared(0);cycle.sleeping()
        assertEquals(DisplayCycle.Input.WAKE,cycle.input(10000,10000,true,false))
        assertFalse(cycle.observe(10001,false));assertTrue(cycle.wantsWake)
        cycle.observe(10010,true)
        assertEquals(DisplayCycle.Phase.PREPARING,cycle.phase)
    }
}
