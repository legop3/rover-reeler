package land.otter.reeler

import org.junit.Assert.*
import org.junit.Test

class ActivityStartupTest {
    private val profile=ActivityProfile("arcade","Arcade","org.example.arcade",
        readyTarget="id:ready",startup=listOf(ActionStep(StepKind.CLICK,"Play")))
    private class Fake {
        var awake=false
        var surface=Surface.OTHER
        var clock=0L
        var launchOk=true
        var launchSurface=Surface.HOME
        var navigationOk=true
        var calls=mutableListOf<String>()
        var allowed=true
        val startup=ActivityStartup({awake},{
            calls+="wake";awake=true;RootAccess.Result(true,"OK")
        },{
            calls+="launch";if(launchOk)surface=launchSurface
            RootAccess.Result(launchOk,if(launchOk)"OK" else "Activity not found")
        },{
            MediaResult(surface,surface.name)
        },{ _,_,guard ->
            check(guard());calls+="navigate"
            if(navigationOk)surface=Surface.READY
            MediaResult(surface,if(navigationOk)"OK" else "Missing element",completed=navigationOk)
        },{clock},{clock+=it})
    }
    @Test fun explicitStartupWakesLaunchesNavigatesAndVerifies() {
        val f=Fake()
        assertTrue(f.startup.prepare(profile,true,true){f.allowed}.ready)
        assertEquals(listOf("wake","launch","navigate"),f.calls)
    }
    @Test fun appOnlyStartupStillLaunchesWithoutActions() {
        val f=Fake().apply { launchSurface=Surface.READY }
        assertTrue(f.startup.prepare(profile.copy(startup=emptyList(),readyTarget=""),true,true){true}.ready)
        assertEquals(listOf("wake","launch"),f.calls)
    }
    @Test fun readyActivityIsNotRelaunchedDuringRecovery() {
        val f=Fake().apply { awake=true;surface=Surface.READY }
        assertTrue(f.startup.prepare(profile,true,false){true}.ready)
        assertTrue(f.calls.isEmpty())
    }
    @Test fun launchFailureIsRetryableButNavigationFailureIsNot() {
        val f=Fake().apply { launchOk=false }
        val failed=f.startup.prepare(profile,true,true){true}
        assertFalse(failed.ready);assertTrue(failed.retryable);assertFalse("navigate" in f.calls)
        val g=Fake().apply { navigationOk=false }
        val bad=g.startup.prepare(profile,true,true){true}
        assertFalse(bad.ready);assertFalse(bad.retryable);assertEquals(1,g.calls.count { it=="navigate" })
    }
    @Test fun blockedOrCancelledNeverNavigates() {
        val f=Fake().apply { awake=true;surface=Surface.BLOCKED }
        assertEquals(Surface.BLOCKED,f.startup.prepare(profile,true,false){true}.result.surface)
        assertTrue(f.calls.isEmpty())
        assertFalse(f.startup.prepare(profile,true,true){false}.ready)
        assertTrue(f.calls.isEmpty())
    }
    @Test fun startupWaitsForForegroundAndDoesNotExecuteOnOtherApp() {
        val f=Fake().apply { launchSurface=Surface.OTHER }
        val result=f.startup.prepare(profile,true,true){true}
        assertTrue(result.retryable);assertFalse(result.ready);assertTrue(f.clock>=8000)
        assertFalse("navigate" in f.calls)
    }
}
