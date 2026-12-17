package land.otter.reeler

import org.junit.Assert.*
import org.junit.Test

class ProvisionPolicyTest {
    @Test fun android12AndNewerUseNearbyDevicesNotLocation(){
        for(sdk in listOf(31,32,33,34,35)){
            val steps=ProvisionPolicy.required(sdk,true,true,true)
            assertTrue(steps.containsAll(listOf(ProvisionStep.ACCESSIBILITY,ProvisionStep.OVERLAY,ProvisionStep.CAMERA,
                ProvisionStep.SCAN,ProvisionStep.CONNECT,ProvisionStep.ADVERTISE,ProvisionStep.BLUETOOTH,ProvisionStep.BATTERY)))
            assertFalse(steps.any { it in setOf(ProvisionStep.LOCATION,ProvisionStep.FINE,ProvisionStep.COARSE,ProvisionStep.BACKGROUND) })
            assertEquals(sdk>=33,ProvisionStep.NOTIFICATIONS in steps)
            assertTrue(steps.indexOf(ProvisionStep.CONNECT)<steps.indexOf(ProvisionStep.BLUETOOTH))
            assertTrue(steps.indexOf(ProvisionStep.BLE_SCAN_POLICY) in 1 until steps.indexOf(ProvisionStep.BLUETOOTH))
        }
    }
    @Test fun olderAndroidUsesLocationInDependencyOrder(){
        for(sdk in 28..30){
            val steps=ProvisionPolicy.required(sdk,true,true,true)
            assertFalse(steps.any { it in setOf(ProvisionStep.SCAN,ProvisionStep.CONNECT,ProvisionStep.ADVERTISE) })
            assertTrue(ProvisionStep.BLE_SCAN_POLICY !in steps)
            assertTrue(steps.indexOf(ProvisionStep.COARSE)<steps.indexOf(ProvisionStep.FINE))
            assertTrue(steps.indexOf(ProvisionStep.LOCATION)<steps.indexOf(ProvisionStep.BLUETOOTH))
            if(sdk>=29)assertTrue(steps.indexOf(ProvisionStep.BACKGROUND)>steps.indexOf(ProvisionStep.FINE))
            else assertFalse(ProvisionStep.BACKGROUND in steps)
        }
    }
    @Test fun scanPolicyChecksAreBoundedAndFailuresRemainVisible(){
        val state=BlePolicyVerification()
        assertFalse(state.verified);assertTrue(state.due(0))
        state.record(100,true)
        assertTrue(state.verified);assertFalse(state.due(300099));assertTrue(state.due(300100))
        state.record(300100,false)
        assertFalse(state.verified);assertFalse(state.due(330099));assertTrue(state.due(330100))
        state.record(330100,true)
        assertTrue(state.verified);assertFalse(state.due(330101))
    }
    @Test fun onlyMissingApplicableFeaturesAreRepaired(){
        val steps=ProvisionPolicy.required(34,false,false,false)
        assertEquals(listOf(ProvisionStep.ACCESSIBILITY,ProvisionStep.NOTIFICATIONS,ProvisionStep.BATTERY),steps)
        assertEquals(listOf(ProvisionStep.BATTERY),ProvisionPolicy.missing(steps){it!=ProvisionStep.BATTERY})
        assertTrue(ProvisionPolicy.missing(steps){true}.isEmpty())
        assertEquals(steps,ProvisionPolicy.missing(steps){false})
        assertEquals(steps.size,steps.distinct().size)
    }
}
