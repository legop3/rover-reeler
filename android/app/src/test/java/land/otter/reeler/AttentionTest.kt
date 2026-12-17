package land.otter.reeler

import org.junit.Assert.*
import org.junit.Test

class AttentionTest {
    @Test fun boundedRunsCooldownAndAudienceGate(){
        val s=AttentionSettings(attract=true)
        val c=AttentionCycle()
        assertFalse(c.due(0,s,Audience()))
        assertTrue(c.due(0,s,Audience(drivers=1,connected=true,activeRovers=listOf(AudienceRover("r","Rover","",false)),driverAssignments=listOf(AudienceDriver("s","Driver","r")))))
        assertTrue(c.start(AttentionKind.BEACON,0,true,s))
        assertFalse(c.start(AttentionKind.BEACON,500,true,s))
        assertFalse(c.run!!.expired(29999))
        assertTrue(c.run!!.expired(30000))
        assertTrue(c.stop()!!.wasAsleep)
        assertFalse(c.start(AttentionKind.BEACON,59999,true,s))
        assertTrue(c.start(AttentionKind.BEACON,60000,true,s))
        assertEquals(s,AttentionSettings.parse(s.json()))
        assertEquals("beacon",publicCommand("reeler beacon","reeler"))
    }
    @Test fun audienceUsesVisibleAssignments(){
        val node=com.fasterxml.jackson.databind.ObjectMapper().readTree("""{"roster":[{"id":"r"}],"users":[{"role":"driver","roverId":"r"},{"role":"spectator","roverId":"r"},{"role":"driver","roverId":"private"}]}""")
        assertEquals(1,Audience.from(node).drivers)
        assertEquals(1,Audience.from(node).undockedDrivers)
        assertEquals(3,Audience.from(node).users)
        assertFalse(Audience.from(null).connected)
    }
}
